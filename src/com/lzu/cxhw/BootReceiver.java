package com.lzu.cxhw;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            Prefs p = Prefs.get(context);
            if (p.autoSync) {
                SyncJobService.schedule(context);
            }
            CxhwWidget.updateAll(context);
            Nag.rescheduleAll(context);
        } catch (Exception e) {
            Logx.w("boot receiver: " + e);
        }
    }
}
