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
 * 修复：使用框架传入的 manager/appWidgetIds 与 ApplicationContext、onRestored、anyLoggedIn。
 */
public class CxhwWidget extends AppWidgetProvider {

    private static final int[] ROW_IDS = {R.id.widgetRow1, R.id.widgetRow2};
    private static final int[] TITLE_IDS = {R.id.widgetRow1Title, R.id.widgetRow2Title};
    private static final int[] META_IDS = {R.id.widgetRow1Meta, R.id.widgetRow2Meta};
    private static final long WINDOW_PAST = 3600000L;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        if (appWidgetIds != null && appWidgetIds.length > 0 && manager != null) {
            updateIds(context, manager, appWidgetIds);
        } else {
            updateAll(context);
        }
    }

    @Override
    public void onEnabled(Context context) {
        updateAll(context);
    }

    @Override
    public void onRestored(Context context, int[] oldWidgetIds, int[] newWidgetIds) {
        if (newWidgetIds != null && newWidgetIds.length > 0) {
            updateIds(context, AppWidgetManager.getInstance(context.getApplicationContext()), newWidgetIds);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager,
                                          int appWidgetId, android.os.Bundle newOptions) {
        if (manager != null && appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            updateIds(context, manager, new int[]{appWidgetId});
        } else {
            updateAll(context);
        }
    }

    public static void updateAll(Context ctx) {
        if (ctx == null) { return; }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(app);
            ComponentName cn = new ComponentName(app, CxhwWidget.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) { return; }
            updateIds(app, mgr, ids);
        } catch (Throwable t) {
            Logx.w("widget updateAll failed: " + t);
        }
    }

    private static void updateIds(Context ctx, AppWidgetManager mgr, int[] ids) {
        if (ctx == null || mgr == null || ids == null || ids.length == 0) { return; }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            RemoteViews rv = build(app);
            if (rv != null) {
                mgr.updateAppWidget(ids, rv);
            }
        } catch (Throwable t) {
            Logx.w("widget updateIds failed: " + t);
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
                    p.anyLoggedIn() ? "还没有要交的作业，点这里打开 App 同步。"
                            : "还没登录账号，点这里打开 App 去登录。");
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
            return "点这里打开 App 登录账号";
        }
        if (p.lastSyncAt <= 0L) {
            return "点这里打开 → 点「立即同步」";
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