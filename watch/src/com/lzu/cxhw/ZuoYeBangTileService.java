package com.lzu.cxhw;

import android.content.Context;
import android.util.Log;

import androidx.concurrent.futures.ResolvableFuture;
import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.ColorBuilders;
import androidx.wear.protolayout.DeviceParametersBuilders;
import androidx.wear.protolayout.DimensionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.EventBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;
import androidx.wear.tiles.TileUpdateRequester;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** 三星 Galaxy Watch 7 负一屏液态玻璃作业卡片（原生规范修复：无嵌套 Clickable、48dp 刷新热区、单例 Updater、异常处理）。 */
public class ZuoYeBangTileService extends TileService {

    private static final String TAG = "ZuoYeBangTile";
    private static final String RESOURCES_VERSION = "3";
    private static final String CLICK_REFRESH = "refresh_sync";
    private static final ExecutorService TILE_EXEC = Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "zyb-tile-sync");
            t.setDaemon(true);
            return t;
        }
    });
    private static final AtomicBoolean TILE_SYNCING = new AtomicBoolean(false);
    private static volatile long lastAttemptAtMs = 0L;
    private static volatile TileUpdateRequester cachedUpdater;

    public static void requestUpdate(Context ctx) {
        try {
            Context app = ctx.getApplicationContext();
            if (cachedUpdater == null) {
                synchronized (ZuoYeBangTileService.class) {
                    if (cachedUpdater == null) {
                        cachedUpdater = TileService.getUpdater(app);
                    }
                }
            }
            cachedUpdater.requestUpdate(ZuoYeBangTileService.class);
        } catch (Throwable t) {
            Log.w(TAG, "requestUpdate failed: " + t);
        }
    }

    @Override
    protected void onTileEnterEvent(EventBuilders.TileEnterEvent requestParams) {
        super.onTileEnterEvent(requestParams);
        final Context app = getApplicationContext();
        long now = System.currentTimeMillis();
        if (now - WatchStore.lastSyncAt(app) > 10L * 60L * 1000L
                && now - lastAttemptAtMs > 60L * 1000L
                && TILE_SYNCING.compareAndSet(false, true)) {
            lastAttemptAtMs = now;
            TILE_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        PhoneSyncClient.SyncResult r = PhoneSyncClient.syncNow(app, true);
                        if (r.ok) {
                            requestUpdate(app);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "enter sync err: " + t);
                    } finally {
                        TILE_SYNCING.set(false);
                    }
                }
            });
        }
    }

    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest requestParams) {
        try {
            if (requestParams != null && requestParams.getCurrentState() != null
                    && CLICK_REFRESH.equals(requestParams.getCurrentState().getLastClickableId())
                    && TILE_SYNCING.compareAndSet(false, true)) {
                final Context app = getApplicationContext();
                lastAttemptAtMs = System.currentTimeMillis();
                TILE_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            PhoneSyncClient.syncNow(app, true);
                            requestUpdate(app);
                        } catch (Throwable t) {
                            Log.w(TAG, "refresh sync err: " + t);
                        } finally {
                            TILE_SYNCING.set(false);
                        }
                    }
                });
            }

            List<WatchStore.Item> items = WatchStore.loadItems(this);
            DeviceParametersBuilders.DeviceParameters dp = requestParams != null ? requestParams.getDeviceConfiguration() : null;
            float sw = (dp != null && dp.getScreenWidthDp() > 100f) ? dp.getScreenWidthDp() : 192f;
            float fs = (dp != null && dp.getFontScale() > 0.5f) ? dp.getFontScale() : 1f;
            float padH = Math.max(18f, sw * 0.095f);
            float padV = Math.max(15f, sw * 0.082f);

            ModifiersBuilders.Clickable openApp = new ModifiersBuilders.Clickable.Builder()
                    .setId("open_main")
                    .setOnClick(new ActionBuilders.LaunchAction.Builder()
                            .setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                                    .setPackageName(getPackageName())
                                    .setClassName(WatchMainActivity.class.getName())
                                    .build())
                            .build())
                    .build();

            ModifiersBuilders.Clickable refreshClick = new ModifiersBuilders.Clickable.Builder()
                    .setId(CLICK_REFRESH)
                    .setMinimumClickableWidth(DimensionBuilders.dp(48f))
                    .setMinimumClickableHeight(DimensionBuilders.dp(48f))
                    .setOnClick(new ActionBuilders.LoadAction.Builder().build())
                    .build();

            LayoutElementBuilders.Column.Builder col = new LayoutElementBuilders.Column.Builder()
                    .setWidth(DimensionBuilders.expand())
                    .setHeight(DimensionBuilders.wrap())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER);

            String badge = items.isEmpty() ? "作业帮 · 已清空" : ("作业帮 · 待交 " + items.size());
            col.addContent(new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.wrap())
                    .setHeight(DimensionBuilders.wrap())
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setClickable(refreshClick)
                            .setSemantics(new ModifiersBuilders.Semantics.Builder()
                                    .setContentDescription(badge + "，轻点刷新")
                                    .build())
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xE66A4FE8))
                                    .setCorner(new ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(14)).build())
                                    .build())
                            .setBorder(new ModifiersBuilders.Border.Builder()
                                    .setWidth(DimensionBuilders.dp(1f))
                                    .setColor(ColorBuilders.argb(0x55FFFFFF))
                                    .build())
                            .setPadding(new ModifiersBuilders.Padding.Builder()
                                    .setStart(DimensionBuilders.dp(10))
                                    .setEnd(DimensionBuilders.dp(10))
                                    .setTop(DimensionBuilders.dp(4))
                                    .setBottom(DimensionBuilders.dp(4))
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Text.Builder()
                            .setText(badge)
                            .setMaxLines(1)
                            .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                            .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(DimensionBuilders.sp(11.5f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                    .setColor(ColorBuilders.argb(0xFFFFFFFF))
                                    .build())
                            .build())
                    .build());

            col.addContent(new LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(7)).build());

            int maxShown = (fs > 1.15f || sw < 185f) ? 1 : 2;
            if (items.isEmpty()) {
                col.addContent(new LayoutElementBuilders.Box.Builder()
                        .setWidth(DimensionBuilders.expand())
                        .setHeight(DimensionBuilders.wrap())
                        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                        .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                                .setClickable(openApp)
                                .setPadding(new ModifiersBuilders.Padding.Builder()
                                        .setTop(DimensionBuilders.dp(12))
                                        .setBottom(DimensionBuilders.dp(12))
                                        .build())
                                .build())
                        .addContent(new LayoutElementBuilders.Text.Builder()
                                .setText(WatchStore.lastSyncAt(this) > 0L ? "近期没有待交作业" : "轻点打开同步手机")
                                .setMaxLines(2)
                                .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                        .setSize(DimensionBuilders.sp(12.5f))
                                        .setColor(ColorBuilders.argb(0xFFE0D9FF))
                                        .build())
                                .build())
                        .build());
            } else {
                int shown = Math.min(maxShown, items.size());
                for (int i = 0; i < shown; i++) {
                    WatchStore.Item it = items.get(i);
                    int accent = WatchStore.urgencyTextColor(it.deadlineMs, true);
                    col.addContent(buildCardRow(i, it, accent));
                    if (i < shown - 1) {
                        col.addContent(new LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(5)).build());
                    }
                }
            }

            col.addContent(new LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(6)).build());
            long last = WatchStore.lastSyncAt(this);
            String foot;
            if (items.size() > maxShown) {
                foot = "还有 " + (items.size() - maxShown) + " 项"
                        + (last > 0L ? (" · " + WatchStore.fmtShortTime(last)) : "");
            } else {
                foot = last > 0L ? ("同步 " + WatchStore.fmtShortTime(last)) : "轻点打开作业帮";
            }
            col.addContent(new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.wrap())
                    .setHeight(DimensionBuilders.wrap())
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setClickable(openApp)
                            .setPadding(new ModifiersBuilders.Padding.Builder()
                                    .setStart(DimensionBuilders.dp(8))
                                    .setEnd(DimensionBuilders.dp(8))
                                    .setTop(DimensionBuilders.dp(2))
                                    .setBottom(DimensionBuilders.dp(2))
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Text.Builder()
                            .setText(foot)
                            .setMaxLines(1)
                            .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                            .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(DimensionBuilders.sp(10f))
                                    .setColor(ColorBuilders.argb(0xFFAFA7D4))
                                    .build())
                            .build())
                    .build());

            LayoutElementBuilders.Box root = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.expand())
                    .setHeight(DimensionBuilders.expand())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF000000))
                                    .build())
                            .setPadding(new ModifiersBuilders.Padding.Builder()
                                    .setStart(DimensionBuilders.dp(padH))
                                    .setEnd(DimensionBuilders.dp(padH))
                                    .setTop(DimensionBuilders.dp(padV))
                                    .setBottom(DimensionBuilders.dp(padV))
                                    .build())
                            .build())
                    .addContent(col.build())
                    .build();

            return immediateTile(root);
        } catch (Throwable t) {
            Log.e(TAG, "onTileRequest error", t);
            LayoutElementBuilders.Box fallback = new LayoutElementBuilders.Box.Builder()
                    .setWidth(DimensionBuilders.expand())
                    .setHeight(DimensionBuilders.expand())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                    .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                            .setBackground(new ModifiersBuilders.Background.Builder()
                                    .setColor(ColorBuilders.argb(0xFF000000))
                                    .build())
                            .build())
                    .addContent(new LayoutElementBuilders.Text.Builder()
                            .setText("作业帮\n轻点打开同步")
                            .setMaxLines(2)
                            .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                            .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                    .setSize(DimensionBuilders.sp(13f))
                                    .setColor(ColorBuilders.argb(0xFFE0D9FF))
                                    .build())
                            .build())
                    .build();
            return immediateTile(fallback);
        }
    }

    private ListenableFuture<TileBuilders.Tile> immediateTile(LayoutElementBuilders.LayoutElement root) {
        TimelineBuilders.Timeline timeline = new TimelineBuilders.Timeline.Builder()
                .addTimelineEntry(new TimelineBuilders.TimelineEntry.Builder()
                        .setLayout(new LayoutElementBuilders.Layout.Builder().setRoot(root).build())
                        .build())
                .build();
        TileBuilders.Tile tile = new TileBuilders.Tile.Builder()
                .setResourcesVersion(RESOURCES_VERSION)
                .setFreshnessIntervalMillis(30L * 60L * 1000L)
                .setTileTimeline(timeline)
                .build();
        ResolvableFuture<TileBuilders.Tile> f = ResolvableFuture.create();
        f.set(tile);
        return f;
    }

    private LayoutElementBuilders.LayoutElement buildCardRow(int index, WatchStore.Item it, int accent) {
        String title = WatchStore.shortTitle(it, 13);
        boolean showCourse = it.course.length() > 0 && !title.equals(it.course);
        String sub = WatchStore.fmtCountdown(it.deadlineMs) + (showCourse ? (" · " + it.course) : "");

        ModifiersBuilders.Clickable openItem = new ModifiersBuilders.Clickable.Builder()
                .setId("item_" + index + "_" + (it.key == null ? "" : it.key))
                .setOnClick(new ActionBuilders.LaunchAction.Builder()
                        .setAndroidActivity(new ActionBuilders.AndroidActivity.Builder()
                                .setPackageName(getPackageName())
                                .setClassName(WatchMainActivity.class.getName())
                                .addKeyToExtraMapping("open_key",
                                        new ActionBuilders.AndroidStringExtra.Builder().setValue(it.key == null ? "" : it.key).build())
                                .build())
                        .build())
                .build();

        LayoutElementBuilders.Column textCol = new LayoutElementBuilders.Column.Builder()
                .setWidth(DimensionBuilders.weight(1f))
                .setHeight(DimensionBuilders.wrap())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_START)
                .addContent(new LayoutElementBuilders.Text.Builder()
                        .setText(title)
                        .setMaxLines(1)
                        .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                        .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                .setSize(DimensionBuilders.sp(12f))
                                .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                .setColor(ColorBuilders.argb(0xFFF7F5FF))
                                .build())
                        .build())
                .addContent(new LayoutElementBuilders.Text.Builder()
                        .setText(sub)
                        .setMaxLines(1)
                        .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                        .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                .setSize(DimensionBuilders.sp(10.5f))
                                .setColor(ColorBuilders.argb(accent))
                                .build())
                        .build())
                .build();

        LayoutElementBuilders.Box bar = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.dp(3.5f))
                .setHeight(DimensionBuilders.dp(26f))
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setBackground(new ModifiersBuilders.Background.Builder()
                                .setColor(ColorBuilders.argb(accent))
                                .setCorner(new ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(2)).build())
                                .build())
                        .build())
                .build();

        return new LayoutElementBuilders.Row.Builder()
                .setWidth(DimensionBuilders.expand())
                .setHeight(DimensionBuilders.wrap())
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setClickable(openItem)
                        .setSemantics(new ModifiersBuilders.Semantics.Builder()
                                .setContentDescription(title + "，" + sub)
                                .build())
                        .setBackground(new ModifiersBuilders.Background.Builder()
                                .setColor(ColorBuilders.argb(0xCC241C44))
                                .setCorner(new ModifiersBuilders.Corner.Builder().setRadius(DimensionBuilders.dp(15)).build())
                                .build())
                        .setBorder(new ModifiersBuilders.Border.Builder()
                                .setWidth(DimensionBuilders.dp(1f))
                                .setColor(ColorBuilders.argb(0x33FFFFFF))
                                .build())
                        .setPadding(new ModifiersBuilders.Padding.Builder()
                                .setStart(DimensionBuilders.dp(9))
                                .setEnd(DimensionBuilders.dp(10))
                                .setTop(DimensionBuilders.dp(6))
                                .setBottom(DimensionBuilders.dp(6))
                                .build())
                        .build())
                .addContent(bar)
                .addContent(new LayoutElementBuilders.Spacer.Builder().setWidth(DimensionBuilders.dp(7)).build())
                .addContent(textCol)
                .build();
    }

    @Override
    protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(RequestBuilders.ResourcesRequest requestParams) {
        ResourceBuilders.Resources res = new ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                .build();
        ResolvableFuture<ResourceBuilders.Resources> f = ResolvableFuture.create();
        f.set(res);
        return f;
    }
}