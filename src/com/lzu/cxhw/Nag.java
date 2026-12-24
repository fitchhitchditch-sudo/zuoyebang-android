package com.lzu.cxhw;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;

/**
 * 到点狂催：给用户自己设定的那条作业排一串「越来越凶」的通知。
 *
 * 节奏（用户要求）：离截止 ≤8 小时开始，每 15 分钟一条；≤30 分钟每分钟一条；
 * ≤15 分钟每 30 秒一条；到点再给一条「已截止」。一次只排一个闹钟，响完自己排下一个，
 * 这样断电/重启后 rescheduleAll() 还能从当前时间接着算。
 */
public final class Nag {

    static final String ACTION = "com.lzu.cxhw.nag.TICK";
    static final String EXTRA_KEY = "key";
    static final long WINDOW = 8L * 3600 * 1000;

    private Nag() {
    }

    /** 登记/更新一条作业的狂催（同时生成 12 条按梯度升级的文案）。 */
    public static void watch(Context ctx, Prefs p, String key, String course, String name, long deadlineMs) {
        try {
            JSONObject all = load(p);
            JSONObject e = new JSONObject();
            e.put("c", course == null ? "" : course);
            e.put("n", name == null ? "" : name);
            e.put("dl", deadlineMs);
            e.put("i", 0);
            JSONArray ls = new JSONArray();
            for (String s : Summarizer.nagLines(p, course, name, deadlineMs)) {
                ls.put(s);
            }
            e.put("ls", ls);
            all.put(key, e);
            save(p, all);
            scheduleNext(ctx, p, key);
            Logx.i("nag watch: " + key);
        } catch (Throwable t) {
            Logx.w("nag watch failed: " + t);
        }
    }

    static boolean watching(Prefs p, String key) {
        JSONObject entry = load(p).optJSONObject(key);
        return entry != null && !"plan".equals(entry.optString("mode"));
    }

    static void stopWatching(Context ctx, Prefs p, String key) {
        if (watching(p, key)) {
            removeAlarm(ctx, p, key);
        }
    }

    static String planKey(String key) {
        return "plan:" + key;
    }

    static void clearPlan(Context ctx, Prefs p, String key) {
        removeAlarm(ctx, p, planKey(key));
        // 旧版的计划与截止提醒共用作业 key。
        JSONObject legacy = load(p).optJSONObject(key);
        if (legacy != null && "plan".equals(legacy.optString("mode"))) {
            removeAlarm(ctx, p, key);
        }
    }

    public static void forget(Context ctx, Prefs p, String key) {
        removeAlarm(ctx, p, planKey(key));
        removeAlarm(ctx, p, key);
    }

    private static void removeAlarm(Context ctx, Prefs p, String key) {
        try {
            JSONObject all = load(p);
            if (all.remove(key) == null) {
                return;
            }
            save(p, all);
            cancel(ctx, key);
            Logx.i("nag forget: " + key);
        } catch (Throwable t) {
            Logx.w("nag forget failed: " + t);
        }
    }

    public static void forgetAll(Context ctx, Prefs p) {
        try {
            JSONObject all = load(p);
            Iterator<String> it = all.keys();
            ArrayList<String> keys = new ArrayList<String>();
            while (it.hasNext()) {
                keys.add(it.next());
            }
            for (String k : keys) {
                cancel(ctx, k);
            }
            save(p, new JSONObject());
        } catch (Throwable t) {
            Logx.w("nag forgetAll failed: " + t);
        }
    }

    /** 开机/更新后重新排（每个还在窗口内的作业排下一个点）。 */
    public static void rescheduleAll(Context ctx) {
        try {
            Prefs p = Prefs.get(ctx);
            JSONObject all = load(p);
            Iterator<String> it = all.keys();
            ArrayList<String> keys = new ArrayList<String>();
            while (it.hasNext()) {
                keys.add(it.next());
            }
            for (String k : keys) {
                scheduleNext(ctx, p, k);
            }
            Logx.i("nag reschedule: " + keys.size());
        } catch (Throwable t) {
            Logx.w("nag reschedule failed: " + t);
        }
    }

    /** 「预计写完时间」的一次性提醒（不是狂催）。 */
    public static void plan(Context ctx, Prefs p, String key, String course, String name, long planMs) {
        try {
            clearPlan(ctx, p, key);
            if (planMs <= System.currentTimeMillis()) {
                return;
            }
            JSONObject all = load(p);
            JSONObject e = new JSONObject();
            e.put("task", key);
            e.put("c", course == null ? "" : course);
            e.put("n", name == null ? "" : name);
            e.put("dl", planMs);
            e.put("i", 0);
            e.put("mode", "plan");
            JSONArray ls = new JSONArray();
            ls.put("⏱ 到你自己定的写完时间了：现在开始写，别再刷手机。");
            e.put("ls", ls);
            all.put(planKey(key), e);
            save(p, all);
            scheduleNext(ctx, p, planKey(key));
            Logx.i("nag plan: " + key + " at " + Parse.fmtDateTime(planMs));
        } catch (Throwable t) {
            Logx.w("nag plan failed: " + t);
        }
    }

    /** 已过期的条目在 reschedule 时清掉。 */
    static void scheduleNext(Context ctx, Prefs p, String key) {
        try {
            JSONObject all = load(p);
            JSONObject e = all.optJSONObject(key);
            if (e == null) {
                return;
            }
            long dl = e.optLong("dl", 0L);
            long now = System.currentTimeMillis();
            if (dl <= 0L) {
                return;
            }
            if (now > dl + 60000L) {
                all.remove(key);
                save(p, all);
                return;
            }
            boolean planMode = "plan".equals(e.optString("mode", ""));
            long at = planMode ? dl : nextAt(now, dl);
            if (at <= 0L) {
                return;
            }
            Logx.i("nag next: " + key + " at " + Parse.fmtDateTime(at) + " delta=" + (dl - now) / 1000 + "s");
            android.app.AlarmManager am = (android.app.AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            android.content.Intent i = new android.content.Intent(ctx, NagReceiver.class);
            i.setAction(ACTION);
            i.putExtra(EXTRA_KEY, key);
            int req = key.hashCode();
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, req, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            boolean exact = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
            try {
                if (exact) {
                    am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi);
                } else {
                    am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi);
                }
            } catch (SecurityException se) {
                am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Throwable t) {
            Logx.w("nag schedule failed: " + t);
        }
    }

    /** 下一次响的时间；0 = 不用再排。 */
    static long nextAt(long now, long dl) {
        long d = dl - now;
        if (d <= 0L) {
            return 0L;
        }
        if (d <= 15L * 60 * 1000) {
            return Math.min(dl, now + 30000L);
        }
        if (d <= 30L * 60 * 1000) {
            return now + 60000L;
        }
        if (d <= WINDOW) {
            return now + 15L * 60 * 1000;
        }
        return dl - WINDOW;
    }

    /** 离截止时间还剩多久 → 语气档位 0..5（0 最温和，5 最后通牒）。 */
    static int stage(long deltaMs) {
        if (deltaMs <= 5L * 60 * 1000) {
            return 5;
        }
        if (deltaMs <= 15L * 60 * 1000) {
            return 4;
        }
        if (deltaMs <= 30L * 60 * 1000) {
            return 3;
        }
        if (deltaMs <= 60L * 60 * 1000) {
            return 2;
        }
        if (deltaMs <= 3L * 3600 * 1000) {
            return 1;
        }
        return 0;
    }

    static JSONObject load(Prefs p) {
        try {
            String s = p.nagMap == null || p.nagMap.trim().length() == 0 ? "{}" : p.nagMap;
            return new JSONObject(s);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static void save(Prefs p, JSONObject o) {
        p.nagMap = o.toString();
        p.save();
    }

    private static void cancel(Context ctx, String key) {
        try {
            android.app.AlarmManager am = (android.app.AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            android.content.Intent i = new android.content.Intent(ctx, NagReceiver.class);
            i.setAction(ACTION);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, key.hashCode(), i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            am.cancel(pi);
            pi.cancel();
        } catch (Throwable t) {
            Logx.w("nag cancel failed: " + t);
        }
    }
}
