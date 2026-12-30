package com.lzu.cxhw;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 手表端原生定时调度器（完整搬运手机端 remindDays 里程碑 + 计划写完提醒 + 6 档到点狂催）：
 * - 里程碑：手机端配置的提前天数（默认 5/3/2/1 天）+ 3 小时 + 1 小时
 * - 计划时间：plannedMs 一次性提醒
 * - 到点狂催：≤8h 每 15 分钟 → ≤30m 每分钟 → ≤15m 每 30 秒 → 截止终极提醒
 */
public final class WatchRemindScheduler {

    public static final long NAG_WINDOW = 8L * 3600L * 1000L;

    public static final String[] NAG_FALLBACK = {
            "还剩 {left}，现在打开文档还来得及。",
            "还剩 {left}，别人已经动笔了，你还在等什么？",
            "还剩 {left}，再拖下去就真写不完了。",
            "还剩 {left}，别人这门课都预习完了，就你还没开始。",
            "只剩 {left}，你确定要拖到最后一分钟？",
            "只剩 {left}，现在关掉短视频，还来得及。",
            "只剩 {left}，群里在问答案的人不是别人，就是你。",
            "只剩 {left}，你想交还是想挂？自己选。",
            "最后 {left}，别人都交了，你还在看这条通知。",
            "最后 {left}，现在不写，今晚就别睡了。",
            "最后 {left}，立刻打开文档，别再看手机了。",
            "最后 {left}，现在、马上、开始写。"
    };

    private WatchRemindScheduler() {
    }

    public static long nextNagAt(long now, long dl) {
        long d = dl - now;
        if (d <= 0L) { return 0L; }
        // Doze-safe Wear OS cadence (avoids 30s wakeup storms & battery warnings)
        if (d <= 15L * 60L * 1000L) { return Math.min(dl, now + 5L * 60L * 1000L); }
        if (d <= 60L * 60L * 1000L) { return Math.min(dl, now + 10L * 60L * 1000L); }
        if (d <= NAG_WINDOW) { return now + 20L * 60L * 1000L; }
        return dl - NAG_WINDOW;
    }

    public static int nagStage(long deltaMs) {
        if (deltaMs <= 5L * 60L * 1000L) { return 5; }
        if (deltaMs <= 15L * 60L * 1000L) { return 4; }
        if (deltaMs <= 30L * 60L * 1000L) { return 3; }
        if (deltaMs <= 60L * 60L * 1000L) { return 2; }
        if (deltaMs <= 3L * 3600L * 1000L) { return 1; }
        return 0;
    }

    public static void rescheduleAll(Context ctx) {
        Context app = ctx.getApplicationContext();
        Set<String> prevKeys = WatchStore.getScheduledAlarmKeys(app);
        for (String pk : prevKeys) {
            // Preserve user-triggered 15-minute snooze alarms across sync rebuilds!
            cancelOne(app, reqCode(pk, "ms"), WatchRemindReceiver.ACTION_MILESTONE, "ms", pk);
            cancelOne(app, reqCode(pk, "plan"), WatchRemindReceiver.ACTION_PLAN, "plan", pk);
            cancelOne(app, reqCode(pk, "nag"), WatchRemindReceiver.ACTION_NAG, "nag", pk);
        }
        if (!WatchStore.notifyEnabled(app) || !WatchNotifier.hasPermission(app)) {
            WatchStore.setScheduledAlarmKeys(app, new HashSet<String>());
            return;
        }
        List<WatchStore.Item> items = WatchStore.loadItems(app);
        int[] days = WatchStore.remindDays(app);
        long now = System.currentTimeMillis();
        Set<String> active = new HashSet<String>();
        for (WatchStore.Item it : items) {
            if (it.key == null || it.key.length() == 0) { continue; }
            boolean scheduled = false;
            if (scheduleNextMilestone(app, it, days, now)) { scheduled = true; }
            if (schedulePlan(app, it, now)) { scheduled = true; }
            if (WatchStore.isItemNagOn(app, it) && scheduleNextNag(app, it, now)) { scheduled = true; }
            if (scheduled) { active.add(it.key); }
        }
        WatchStore.setScheduledAlarmKeys(app, active);
    }

    public static boolean scheduleNextMilestone(Context ctx, WatchStore.Item it, int[] days, long now) {
        if (it.deadlineMs <= now) { return false; }
        List<long[]> candidates = new ArrayList<long[]>();
        for (int d : days) {
            long at = it.deadlineMs - d * 24L * 3600L * 1000L;
            candidates.add(new long[]{at, d * 24L * 60L});
        }
        candidates.add(new long[]{it.deadlineMs - 3L * 3600L * 1000L, 180L});
        candidates.add(new long[]{it.deadlineMs - 3600L * 1000L, 60L});
        Collections.sort(candidates, new java.util.Comparator<long[]>() {
            @Override public int compare(long[] a, long[] b) { return Long.compare(a[0], b[0]); }
        });

        for (long[] c : candidates) {
            long at = c[0];
            long minsBefore = c[1];
            if (at <= now + 5000L) { continue; }
            String token = it.key + "|" + it.deadlineMs + "|" + minsBefore;
            if (WatchStore.isMilestoneFired(ctx, token)) { continue; }
            Intent i = new Intent(ctx, WatchRemindReceiver.class);
            i.setAction(WatchRemindReceiver.ACTION_MILESTONE);
            i.setData(new Uri.Builder().scheme("zybwatch").authority("ms").appendPath(it.key).build());
            i.putExtra(WatchRemindReceiver.EXTRA_KEY, it.key);
            i.putExtra(WatchRemindReceiver.EXTRA_TOKEN, token);
            i.putExtra(WatchRemindReceiver.EXTRA_MINS_BEFORE, minsBefore);
            setAlarm(ctx, reqCode(it.key, "ms"), at, i);
            return true;
        }
        return false;
    }

    public static boolean schedulePlan(Context ctx, WatchStore.Item it, long now) {
        if (it.plannedMs <= now + 5000L) { return false; }
        String token = "plan|" + it.key + "|" + it.plannedMs;
        if (WatchStore.isMilestoneFired(ctx, token)) { return false; }
        Intent i = new Intent(ctx, WatchRemindReceiver.class);
        i.setAction(WatchRemindReceiver.ACTION_PLAN);
        i.setData(new Uri.Builder().scheme("zybwatch").authority("plan").appendPath(it.key).build());
        i.putExtra(WatchRemindReceiver.EXTRA_KEY, it.key);
        i.putExtra(WatchRemindReceiver.EXTRA_TOKEN, token);
        i.putExtra(WatchRemindReceiver.EXTRA_PLANNED_MS, it.plannedMs);
        setAlarm(ctx, reqCode(it.key, "plan"), it.plannedMs, i);
        return true;
    }

    public static boolean scheduleNextNag(Context ctx, WatchStore.Item it, long now) {
        if (it.deadlineMs <= 0L || now > it.deadlineMs + 60000L) { return false; }
        long at = nextNagAt(now, it.deadlineMs);
        if (at <= 0L) { return false; }
        Intent i = new Intent(ctx, WatchRemindReceiver.class);
        i.setAction(WatchRemindReceiver.ACTION_NAG);
        i.setData(new Uri.Builder().scheme("zybwatch").authority("nag").appendPath(it.key).build());
        i.putExtra(WatchRemindReceiver.EXTRA_KEY, it.key);
        setAlarm(ctx, reqCode(it.key, "nag"), at, i);
        return true;
    }

    public static void scheduleSnooze(Context ctx, String key, String title, String body, long delayMs) {
        Intent i = new Intent(ctx, WatchRemindReceiver.class);
        i.setAction(WatchRemindReceiver.ACTION_SNOOZE_FIRE);
        i.setData(new Uri.Builder().scheme("zybwatch").authority("snz").appendPath(key).build());
        i.putExtra(WatchRemindReceiver.EXTRA_KEY, key);
        i.putExtra(WatchRemindReceiver.EXTRA_TITLE, title);
        i.putExtra(WatchRemindReceiver.EXTRA_BODY, body);
        setAlarm(ctx, reqCode(key, "snz"), System.currentTimeMillis() + delayMs, i);
    }

    public static void cancelForKey(Context ctx, String key) {
        if (key == null || key.length() == 0) { return; }
        cancelAllKinds(ctx, key);
        WatchStore.clearItemReminderState(ctx, key);
    }

    private static void cancelAllKinds(Context ctx, String key) {
        cancelOne(ctx, reqCode(key, "ms"), WatchRemindReceiver.ACTION_MILESTONE, "ms", key);
        cancelOne(ctx, reqCode(key, "plan"), WatchRemindReceiver.ACTION_PLAN, "plan", key);
        cancelOne(ctx, reqCode(key, "nag"), WatchRemindReceiver.ACTION_NAG, "nag", key);
        cancelOne(ctx, reqCode(key, "snz"), WatchRemindReceiver.ACTION_SNOOZE_FIRE, "snz", key);
    }

    private static int reqCode(String key, String kind) {
        return (kind + "|" + key).hashCode();
    }

    private static void setAlarm(Context ctx, int req, long atMs, Intent intent) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) { return; }
            PendingIntent pi = PendingIntent.getBroadcast(ctx, req, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            boolean exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
            try {
                if (exact) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
                }
            } catch (SecurityException se) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void cancelOne(Context ctx, int req, String action, String auth, String key) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) { return; }
            Intent i = new Intent(ctx, WatchRemindReceiver.class);
            i.setAction(action);
            i.setData(new Uri.Builder().scheme("zybwatch").authority(auth).appendPath(key).build());
            PendingIntent pi = PendingIntent.getBroadcast(ctx, req, i,
                    PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
            if (pi != null) {
                am.cancel(pi);
                pi.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}