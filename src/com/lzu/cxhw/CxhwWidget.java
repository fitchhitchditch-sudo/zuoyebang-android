package com.lzu.cxhw;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.List;

/**
 * 桌面小组件：显示离截止最近的 2 条作业。
 * 数据来自 Prefs.syncMap（同步时写入），点击整块组件打开 App；同步结束/回到前台时刷新。
 */
public class CxhwWidget extends AppWidgetProvider {

    private static final int[] ROW_IDS = {R.id.widgetRow1, R.id.widgetRow2};
    private static final int[] TITLE_IDS = {R.id.widgetRow1Title, R.id.widgetRow2Title};
    private static final int[] META_IDS = {R.id.widgetRow1Meta, R.id.widgetRow2Meta};
    private static final long WINDOW_PAST = 3600000L;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        updateAll(context);
    }

    @Override
    public void onEnabled(Context context) {
        updateAll(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager,
                                          int appWidgetId, android.os.Bundle newOptions) {
        updateAll(context);
    }

    /** 所有组件实例刷新（同步结束、回到前台、开机后调用）。 */
    public static void updateAll(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            ComponentName cn = new ComponentName(ctx, CxhwWidget.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) {
                return;
            }
            RemoteViews rv = build(ctx);
            if (rv != null) {
                mgr.updateAppWidget(cn, rv);
            }
        } catch (Throwable t) {
            Logx.w("widget update failed: " + t);
        }
    }

    private static RemoteViews build(Context ctx) {
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), R.layout.widget_main);
        Prefs p = Prefs.get(ctx);
        List<Item> list = load(p);
        int shown = Math.min(list.size(), 2);
        for (int i = 0; i < 2; i++) {
            if (i < shown) {
                Item it = list.get(i);
                rv.setViewVisibility(ROW_IDS[i], android.view.View.VISIBLE);
                rv.setTextViewText(TITLE_IDS[i], it.title);
                rv.setTextViewText(META_IDS[i], it.meta);
            } else {
                rv.setViewVisibility(ROW_IDS[i], android.view.View.GONE);
            }
        }
        if (shown == 0) {
            rv.setViewVisibility(R.id.widgetEmpty, android.view.View.VISIBLE);
            rv.setTextViewText(R.id.widgetEmpty,
                    p.loggedIn() ? "还没有要交的作业，点这里打开 App 同步。"
                            : "还没登录学习通，点这里打开 App 去登录。");
            rv.setTextViewText(R.id.widgetCount, "");
        } else {
            rv.setViewVisibility(R.id.widgetEmpty, android.view.View.GONE);
            rv.setTextViewText(R.id.widgetCount, "共 " + list.size() + " 条");
        }
        rv.setTextViewText(R.id.widgetCheer,
                Stats.cheerText(p, list.isEmpty() ? 0L : list.get(0).dl));
        rv.setTextViewText(R.id.widgetFooter, footer(p));
        Intent i = new Intent(ctx, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, 1001, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        rv.setOnClickPendingIntent(R.id.widgetRoot, pi);
        return rv;
    }

    private static String footer(Prefs p) {
        if (!p.anyLoggedIn()) {
            return "点这里打开 App 登录学习通";
        }
        if (p.lastSyncAt <= 0L) {
            return "点这里打开 → 点「⚡ 立即同步」";
        }
        return "点这里打开 App · 同步于 " + Parse.fmtDate(p.lastSyncAt) + " " + Parse.fmtTime(p.lastSyncAt);
    }

    private static List<Item> load(Prefs p) {
        ArrayList<Item> out = new ArrayList<Item>();
        long now = System.currentTimeMillis();
        for (Assignment a : CalendarSyncer.pending(p)) {
            if (a.deadlineMs <= 0L || a.deadlineMs < now - WINDOW_PAST) {
                continue;
            }
            Item item = new Item();
            item.title = a.courseName.isEmpty() || a.name.isEmpty()
                    ? a.displayName() : a.courseName + " · " + a.displayName();
            item.dl = a.deadlineMs;
            item.meta = "截止 " + Parse.fmtDate(item.dl) + " " + Parse.fmtTime(item.dl)
                    + " · " + Parse.countdown(item.dl);
            out.add(item);
        }
        return out;
    }

    private static final class Item {
        String title = "";
        String meta = "";
        long dl = 0L;
    }
}
