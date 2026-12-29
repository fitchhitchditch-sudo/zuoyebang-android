package com.lzu.cxhw;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class WatchBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) { return; }
        String act = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(act)) {
            WatchSyncJobService.schedule(context, false);
            WatchStore.notifyWidgets(context);
            WatchRemindScheduler.rescheduleAll(context);
        } else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)) {
            WatchSyncJobService.schedule(context, true);
            WatchStore.notifyWidgets(context);
            WatchRemindScheduler.rescheduleAll(context);
        }
    }
}