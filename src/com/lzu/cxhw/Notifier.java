package com.lzu.cxhw;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;

/** 同步结果通知 + 狂催通知。 */
public final class Notifier {
    public static final String CHANNEL = "cxhw_sync";
    public static final String CHANNEL_NAG = "cxhw_nag";
    public static final int ID_RESULT = 1001;

    private Notifier() {
    }

    public static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "作业同步", NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("作业帮同步结果");
                nm.createNotificationChannel(ch);
            }
            if (nm.getNotificationChannel(CHANNEL_NAG) == null) {
                NotificationChannel nag = new NotificationChannel(CHANNEL_NAG, "到点狂催", NotificationManager.IMPORTANCE_HIGH);
                nag.setDescription("作业截止前的密集提醒（可关闭）");
                nag.enableVibration(true);
                nag.setShowBadge(true);
                nag.setBypassDnd(false);
                nm.createNotificationChannel(nag);
            }
        }
    }

    /** 狂催：一条紧急性高的通知，点开回 App。 */
    public static void showNag(Context c, int id, String title, String text) {
        showNag(c, id, title, text, null, null, null, 0L);
    }

    /** 狂催 + 「我已写完」按钮（点进去是拍照证明页）。 */
    public static void showNag(Context c, int id, String title, String text,
                               String key, String course, String name, long deadline) {
        try {
            ensureChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            Intent i = (key != null && key.length() > 0)
                    ? new Intent(c, ProofActivity.class)
                    : new Intent(c, MainActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (key != null && key.length() > 0) {
                // PendingIntent 判等不比较 extras，需将作业标识加入 Intent 身份。
                i.setData(new Uri.Builder().scheme("cxhw").authority("task").appendPath(key).build());
                i.putExtra(ProofActivity.EXTRA_KEY, key);
                i.putExtra(ProofActivity.EXTRA_COURSE, course == null ? "" : course);
                i.putExtra(ProofActivity.EXTRA_NAME, name == null ? "" : name);
                i.putExtra(ProofActivity.EXTRA_DEADLINE, deadline);
            }
            PendingIntent pi = PendingIntent.getActivity(c, 2001, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(c, CHANNEL_NAG)
                    : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_REMINDER)
                    .setPriority(Notification.PRIORITY_HIGH)
                    .setDefaults(Notification.DEFAULT_ALL)
                    .setContentIntent(pi);
            if (key != null && key.length() > 0) {
                Intent pr = new Intent(i);
                pr.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                PendingIntent pp = PendingIntent.getActivity(c, 2002, pr,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                b.addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(c, android.R.drawable.ic_menu_edit),
                        "我已写完", pp).build());
            }
            nm.notify(key, id, b.build());
        } catch (Exception e) {
            Logx.w("nag notify failed: " + e);
        }
    }

    public static void showResult(Context c, String title, String text) {
        try {
            ensureChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            Intent i = new Intent(c, MainActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 0, i,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE : PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(c, CHANNEL)
                    : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(ID_RESULT, b.build());
        } catch (Exception e) {
            Logx.w("notify failed: " + e);
        }
    }
}
