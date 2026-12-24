package com.lzu.cxhw;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 狂催闹钟到点：发一条通知，然后把下一个闹钟排上。
 * 越接近截止语气档位越高（见 {@link Nag#stage(long)}）。
 */
public class NagReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String key = intent == null ? null : intent.getStringExtra(Nag.EXTRA_KEY);
            if (key == null || key.length() == 0) {
                return;
            }
            Prefs p = Prefs.get(context);
            JSONObject all = Nag.load(p);
            JSONObject e = all.optJSONObject(key);
            if (e == null) {
                return;
            }
            long dl = e.optLong("dl", 0L);
            long now = System.currentTimeMillis();
            String name = e.optString("n", "");
            String course = e.optString("c", "");
            String who = name.length() > 0 ? name : (course.length() > 0 ? course : "这条作业");
            boolean planMode = "plan".equals(e.optString("mode", ""));

            // 「预计写完时间」到点：只发一次，让用户去证明自己写完了。
            if (planMode) {
                String taskKey = e.optString("task", key);
                JSONObject task = new JSONObject(p.syncMap).optJSONObject(taskKey);
                all.remove(key);
                Nag.save(p, all);
                if (task == null || task.optLong("pw") != dl) {
                    return;
                }
                Notifier.showNag(context, 8000 + Math.abs(taskKey.hashCode() % 1000),
                        "⏱ 你定的写完时间到了：" + who,
                        "说好的现在写完。写完了就点下面「我已写完」拍照证明；还没写就现在开始，别再刷手机。",
                        taskKey, course, name, task.optLong("dl"));
                Logx.i("nag plan fired: " + taskKey);
                return;
            }

            if (dl > 0L && now >= dl - 1000L) {
                Notifier.showNag(context, 9000 + Math.abs(key.hashCode() % 1000),
                        "⏰ 已经截止了：" + who,
                        "截止时间到了。现在交不了就尽快联系老师说明情况，别直接消失。",
                        key, course, name, dl);
                all.remove(key);
                Nag.save(p, all);
                Logx.i("nag done (deadline passed): " + key);
                return;
            }

            String[] lines = lines(e.optJSONArray("ls"));
            int idx = e.optInt("i", 0);
            int stage = Nag.stage(dl - now);
            int slot = stage * 2 + (idx % 2);
            if (slot >= lines.length) {
                slot = lines.length - 1;
            }
            String line = lines[slot];
            if (line == null || line.length() == 0) {
                line = "还剩 " + Parse.countdown(dl) + "，现在就开始。";
            }
            String left = Parse.countdown(dl);
            if (left.startsWith("还剩 ")) {
                left = left.substring(3);
            }
            line = line.replace("{left}", left);

            String title = "⏰ " + (course.length() > 0 ? course + " · " : "") + who;
            String sub = "还剩 " + left + " · 截止 " + Parse.fmtDateTime(dl);
            Notifier.showNag(context, 4000 + Math.abs(key.hashCode() % 5000), title, line + "\n" + sub,
                    key, course, name, dl);

            e.put("i", idx + 1);
            all.put(key, e);
            Nag.save(p, all);
            Logx.i("nag fired: " + key + " stage=" + stage + " idx=" + idx);
            Nag.scheduleNext(context, p, key);
        } catch (Throwable t) {
            Logx.w("nag fire failed: " + t);
        }
    }

    private static String[] lines(JSONArray a) {
        if (a == null || a.length() == 0) {
            return Summarizer.NAG_FALLBACK;
        }
        String[] out = new String[a.length()];
        for (int i = 0; i < a.length(); i++) {
            out[i] = a.optString(i, "");
        }
        return out;
    }
}
