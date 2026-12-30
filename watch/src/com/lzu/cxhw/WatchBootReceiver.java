package com.lzu.cxhw;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class WatchBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) { return; }
        final String act = intent.getAction();
        final Context app = context.getApplicationContext();
        final boolean isBootOrReplace = Intent.ACTION_BOOT_COMPLETED.equals(act)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(act);
        final boolean isClockOrAlarm = AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED.equals(act)
                || Intent.ACTION_TIME_CHANGED.equals(act)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(act);
        if (!isBootOrReplace && !isClockOrAlarm) { return; }

        final PendingResult pr = goAsync();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (isBootOrReplace) {
                        WatchSyncJobService.schedule(app, Intent.ACTION_MY_PACKAGE_REPLACED.equals(act));
                        WatchNotifier.ensureChannels(app);
                    }
                    WatchStore.notifyWidgets(app);
                    WatchRemindScheduler.rescheduleAll(app);
                } finally {
                    pr.finish();
                }
            }
        }, "watch-boot");
        t.setDaemon(true);
        t.start();
    }
}