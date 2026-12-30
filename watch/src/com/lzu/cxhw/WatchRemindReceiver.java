package com.lzu.cxhw;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 处理手表端里程碑提醒、计划写完提醒、到点狂催与手腕按钮操作（标为已完成 / 15分钟后再提醒）。 */
public class WatchRemindReceiver extends BroadcastReceiver {

    public static final String ACTION_MILESTONE = "com.lzu.cxhw.watch.MILESTONE";
    public static final String ACTION_PLAN = "com.lzu.cxhw.watch.PLAN";
    public static final String ACTION_NAG = "com.lzu.cxhw.watch.NAG";
    public static final String ACTION_SNOOZE = "com.lzu.cxhw.watch.SNOOZE";
    public static final String ACTION_SNOOZE_FIRE = "com.lzu.cxhw.watch.SNOOZE_FIRE";
    public static final String ACTION_MARK_DONE = "com.lzu.cxhw.watch.MARK_DONE";

    public static final String EXTRA_KEY = "key";
    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_MINS_BEFORE = "mins_before";
    public static final String EXTRA_PLANNED_MS = "planned_ms";
    public static final String EXTRA_NOTIF_ID = "notif_id";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_BODY = "body";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) { return; }
        String act = intent.getAction();
        String key = intent.getStringExtra(EXTRA_KEY);
        if (key == null || key.length() == 0) { return; }

        if (ACTION_MARK_DONE.equals(act)) {
            final Context app = context.getApplicationContext();
            final int nid = intent.getIntExtra(EXTRA_NOTIF_ID, 0);
            final PendingResult pr = goAsync();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (nid != 0) { WatchNotifier.cancel(app, key, nid); }
                        WatchNotifier.cancelForKey(app, key);
                        WatchRemindScheduler.cancelForKey(app, key);
                        WatchStore.markPendingDone(app, key);
                        PhoneSyncClient.flushPendingDone(app);
                        if (WatchStore.hasPendingDone(app)) {
                            WatchSyncJobService.scheduleFlush(app);
                        }
                    } finally {
                        pr.finish();
                    }
                }
            }, "watch-notif-done");
            t.setDaemon(true);
            t.start();
            return;
        }

        if (ACTION_SNOOZE.equals(act)) {
            int nid = intent.getIntExtra(EXTRA_NOTIF_ID, 0);
            if (nid != 0) { WatchNotifier.cancel(context, key, nid); }
            String title = intent.getStringExtra(EXTRA_TITLE);
            String body = intent.getStringExtra(EXTRA_BODY);
            WatchRemindScheduler.scheduleSnooze(context, key,
                    title == null ? "作业提醒" : title,
                    body == null ? "稍后记得完成" : body,
                    15L * 60L * 1000L);
            return;
        }

        if (!WatchStore.notifyEnabled(context)) { return; }

        WatchStore.Item it = findItem(context, key);
        if (it == null) { return; }
        String who = it.name.length() > 0 ? it.name : (it.course.length() > 0 ? it.course : "作业");
        String prefix = it.course.length() > 0 && !who.equals(it.course) ? (it.course + " · ") : "";

        if (ACTION_SNOOZE_FIRE.equals(act)) {
            String title = intent.getStringExtra(EXTRA_TITLE);
            String body = intent.getStringExtra(EXTRA_BODY);
            WatchNotifier.showReminder(context, WatchNotifier.CHANNEL_REMIND,
                    WatchNotifier.notifIdFor(key, "snz"), key,
                    title == null ? ("⏰ " + prefix + who) : title,
                    body == null ? ("截止 " + WatchStore.fmtShortTime(it.deadlineMs)) : body);
            return;
        }

        if (ACTION_MILESTONE.equals(act)) {
            String token = intent.getStringExtra(EXTRA_TOKEN);
            long mins = intent.getLongExtra(EXTRA_MINS_BEFORE, 60L);
            if (token != null && token.length() > 0) {
                WatchStore.markMilestoneFired(context, token);
            }
            String leftLabel = mins >= 1440L ? ("还剩 " + (mins / 1440L) + " 天")
                    : ("还剩 " + Math.max(1L, mins / 60L) + " 小时");
            WatchNotifier.showReminder(context, WatchNotifier.CHANNEL_REMIND,
                    WatchNotifier.notifIdFor(key, "ms"), key,
                    "作业提醒：" + prefix + who,
                    leftLabel + " · 截止 " + WatchStore.fmtShortTime(it.deadlineMs));
            WatchRemindScheduler.scheduleNextMilestone(context, it, WatchStore.remindDays(context), System.currentTimeMillis());
            return;
        }

        if (ACTION_PLAN.equals(act)) {
            long pm = intent.getLongExtra(EXTRA_PLANNED_MS, 0L);
            if (pm <= 0L || it.plannedMs != pm) { return; }
            String token = intent.getStringExtra(EXTRA_TOKEN);
            if (token != null && token.length() > 0) {
                WatchStore.markMilestoneFired(context, token);
            }
            WatchNotifier.showReminder(context, WatchNotifier.CHANNEL_REMIND,
                    WatchNotifier.notifIdFor(key, "plan"), key,
                    "⏱ 写完时间到了：" + who,
                    "说好的现在写完。写完可直接点「标为已完成」同步手机。");
            return;
        }

        if (ACTION_NAG.equals(act)) {
            if (!WatchStore.isItemNagOn(context, it)) { return; }
            long now = System.currentTimeMillis();
            long dl = it.deadlineMs;
            if (dl > 0L && now >= dl - 1000L) {
                WatchNotifier.showReminder(context, WatchNotifier.CHANNEL_NAG,
                        WatchNotifier.notifIdFor(key, "nag"), key,
                        "⏰ 已经截止了：" + who,
                        "截止时间到了，请尽快提交或联系老师说明情况。");
                return;
            }
            String[] pool = (it.nagLines != null && it.nagLines.length >= 4)
                    ? it.nagLines : WatchRemindScheduler.NAG_FALLBACK;
            int idx = WatchStore.bumpNagStageIndex(context, key);
            int stage = WatchRemindScheduler.nagStage(dl - now);
            int slot = stage * 2 + (idx % 2);
            if (slot >= pool.length) { slot = pool.length - 1; }
            String left = WatchStore.fmtCountdown(dl);
            if (left.startsWith("剩")) { left = left.substring(1); }
            String line = pool[slot].replace("{left}", left);
            WatchNotifier.showReminder(context, WatchNotifier.CHANNEL_NAG,
                    WatchNotifier.notifIdFor(key, "nag"), key,
                    "⏰ " + prefix + who,
                    line + "\n截止 " + WatchStore.fmtShortTime(dl));
            WatchRemindScheduler.scheduleNextNag(context, it, now);
        }
    }

    private WatchStore.Item findItem(Context ctx, String key) {
        for (WatchStore.Item it : WatchStore.loadItems(ctx)) {
            if (key.equals(it.key) || it.aliasKeys.contains(key)) {
                return it;
            }
        }
        return null;
    }
}