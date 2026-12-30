package com.lzu.cxhw;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;

/**
 * 手表端原生通知系统（移植并适配手机端 Notifier.java）：
 * - 渠道 1：「作业截止提醒」（IMPORTANCE_HIGH，振动提醒）
 * - 渠道 2：「到点狂催」（IMPORTANCE_HIGH，紧凑强振动）
 * - 支持 Wear OS 手腕动作按钮：「标为已完成」与「15分钟后再提醒」
 */
public final class WatchNotifier {

    public static final String CHANNEL_REMIND = "zyb_watch_remind";
    public static final String CHANNEL_NAG = "zyb_watch_nag";

    private WatchNotifier() {
    }

    public static boolean hasPermission(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33) {
            return ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    public static void ensureChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) { return; }
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) { return; }
        if (nm.getNotificationChannel(CHANNEL_REMIND) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_REMIND, "作业截止提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("按手机端节奏提前提醒截止与计划写完时间");
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 180, 90, 220});
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CHANNEL_NAG) == null) {
            NotificationChannel nag = new NotificationChannel(CHANNEL_NAG, "到点狂催", NotificationManager.IMPORTANCE_HIGH);
            nag.setDescription("截止前 8 小时内逐步升级的督促提醒");
            nag.enableVibration(true);
            nag.setVibrationPattern(new long[]{0, 220, 80, 220, 80, 320});
            nm.createNotificationChannel(nag);
        }
    }

    public static int notifIdFor(String key, String kind) {
        return Math.abs((kind + "|" + (key == null ? "" : key)).hashCode() % 100000) + 5000;
    }

    public static void showReminder(Context ctx, String channelId, int notifId,
                                    String key, String title, String body) {
        if (!hasPermission(ctx)) { return; }
        try {
            ensureChannels(ctx);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) { return; }

            Intent contentIntent;
            if (key != null && key.length() > 0) {
                contentIntent = new Intent(ctx, WatchDetailActivity.class);
                contentIntent.setData(new Uri.Builder().scheme("zybwatch").authority("task").appendPath(key).build());
                contentIntent.putExtra("key", key);
            } else {
                contentIntent = new Intent(ctx, WatchMainActivity.class);
            }
            contentIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, notifId, contentIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, channelId)
                    : new Notification.Builder(ctx);

            b.setSmallIcon(R.drawable.ic_comp_hw)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setCategory(CHANNEL_NAG.equals(channelId) ? Notification.CATEGORY_ALARM : Notification.CATEGORY_REMINDER)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setWhen(System.currentTimeMillis())
                    .setShowWhen(true)
                    .setOnlyAlertOnce(false)
                    .setAutoCancel(true)
                    .setContentIntent(pi);

            if (key != null && key.length() > 0) {
                Intent doneI = new Intent(ctx, WatchRemindReceiver.class);
                doneI.setAction(WatchRemindReceiver.ACTION_MARK_DONE);
                doneI.setData(new Uri.Builder().scheme("zybwatch").authority("done").appendPath(key).build());
                doneI.putExtra(WatchRemindReceiver.EXTRA_KEY, key);
                doneI.putExtra(WatchRemindReceiver.EXTRA_NOTIF_ID, notifId);
                PendingIntent donePi = PendingIntent.getBroadcast(ctx, notifId + 1, doneI,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                Notification.Action actDone = new Notification.Action.Builder(
                        Icon.createWithResource(ctx, R.drawable.ic_check),
                        "标为已完成", donePi)
                        .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
                        .build();

                Intent snoozeI = new Intent(ctx, WatchRemindReceiver.class);
                snoozeI.setAction(WatchRemindReceiver.ACTION_SNOOZE);
                snoozeI.setData(new Uri.Builder().scheme("zybwatch").authority("snooze").appendPath(key).build());
                snoozeI.putExtra(WatchRemindReceiver.EXTRA_KEY, key);
                snoozeI.putExtra(WatchRemindReceiver.EXTRA_NOTIF_ID, notifId);
                snoozeI.putExtra(WatchRemindReceiver.EXTRA_TITLE, title);
                snoozeI.putExtra(WatchRemindReceiver.EXTRA_BODY, body);
                PendingIntent snoozePi = PendingIntent.getBroadcast(ctx, notifId + 2, snoozeI,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                Notification.Action actSnooze = new Notification.Action.Builder(
                        Icon.createWithResource(ctx, R.drawable.ic_notif_bell),
                        "15分钟后提醒", snoozePi)
                        .setSemanticAction(Notification.Action.SEMANTIC_ACTION_NONE)
                        .build();

                b.addAction(actDone);
                b.addAction(actSnooze);
            }
            nm.notify(key == null ? "zyb" : key, notifId, b.build());
        } catch (Throwable ignored) {
        }
    }

    public static void showTestNotification(Context ctx) {
        showReminder(ctx, CHANNEL_REMIND, 4999, "",
                "作业帮 · 手表提醒已开启",
                "截止前 5/3/2/1 天、3小时、1小时及计划写完时间都会在这里震动提醒你。");
    }

    public static void cancel(Context ctx, String key, int notifId) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(key == null ? "zyb" : key, notifId);
            }
        } catch (Throwable ignored) {}
    }

    public static void cancelForKey(Context ctx, String key) {
        if (key == null || key.length() == 0) { return; }
        cancel(ctx, key, notifIdFor(key, "ms"));
        cancel(ctx, key, notifIdFor(key, "plan"));
        cancel(ctx, key, notifIdFor(key, "nag"));
        cancel(ctx, key, notifIdFor(key, "snz"));
    }
}