package com.lzu.cxhw;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import androidx.wear.watchface.complications.data.ColorRamp;
import androidx.wear.watchface.complications.data.ComplicationData;
import androidx.wear.watchface.complications.data.ComplicationText;
import androidx.wear.watchface.complications.data.ComplicationType;
import androidx.wear.watchface.complications.data.CountDownTimeReference;
import androidx.wear.watchface.complications.data.LongTextComplicationData;
import androidx.wear.watchface.complications.data.MonochromaticImage;
import androidx.wear.watchface.complications.data.NoDataComplicationData;
import androidx.wear.watchface.complications.data.PlainComplicationText;
import androidx.wear.watchface.complications.data.RangedValueComplicationData;
import androidx.wear.watchface.complications.data.ShortTextComplicationData;
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText;
import androidx.wear.watchface.complications.data.TimeDifferenceStyle;
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService;
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester;
import androidx.wear.watchface.complications.datasource.ComplicationRequest;

import java.time.Instant;
import java.util.List;

/** 三星 Galaxy Watch 7 表盘复杂功能小组件（原生规范修复：国行 SysUI 广播兜底、onComplicationActivated、防死锁回调、严格范围裁剪）。 */
public class ZuoYeBangComplicationService extends ComplicationDataSourceService {

    private static final String TAG = "ZuoYeBangComp";
    private static final String ACTION_REQ_UPDATE_ALL =
            "android.support.wearable.complications.ACTION_REQUEST_UPDATE_ALL";
    private static final String EXTRA_PROVIDER_COMP =
            "android.support.wearable.complications.EXTRA_PROVIDER_COMPONENT";
    private static final String EXTRA_PENDING_INTENT =
            "android.support.wearable.complications.EXTRA_PENDING_INTENT";

    public static void requestUpdate(Context ctx) {
        try {
            Context app = ctx.getApplicationContext();
            ComponentName cn = new ComponentName(app, ZuoYeBangComplicationService.class);
            ComplicationDataSourceUpdateRequester.create(app, cn).requestUpdateAll();
            // 兼容国行三星 Watch 7 / 非 GMS Wear OS：同时向 clockwork_sysui_package 发送刷新广播
            try {
                String sysUi = Settings.Global.getString(app.getContentResolver(), "clockwork_sysui_package");
                if (sysUi != null && sysUi.length() > 0 && !"com.google.android.wearable.app".equals(sysUi)) {
                    Intent b = new Intent(ACTION_REQ_UPDATE_ALL);
                    b.setPackage(sysUi);
                    b.putExtra(EXTRA_PROVIDER_COMP, cn);
                    b.putExtra(EXTRA_PENDING_INTENT, PendingIntent.getActivity(
                            app, 2002, new Intent(""), PendingIntent.FLAG_IMMUTABLE));
                    app.sendBroadcast(b);
                }
            } catch (Throwable inner) {
                Log.w(TAG, "sysUi broadcast skipped: " + inner);
            }
        } catch (Throwable t) {
            Log.w(TAG, "requestUpdate failed: " + t);
        }
    }

    @Override
    public void onComplicationActivated(int complicationInstanceId, ComplicationType type) {
        super.onComplicationActivated(complicationInstanceId, type);
        try {
            Context app = getApplicationContext();
            ComponentName cn = new ComponentName(app, ZuoYeBangComplicationService.class);
            ComplicationDataSourceUpdateRequester.create(app, cn).requestUpdate(complicationInstanceId);
        } catch (Throwable t) {
            Log.w(TAG, "onComplicationActivated update failed: " + t);
        }
    }

    private PendingIntent tapIntent() {
        Intent it = new Intent(this, WatchMainActivity.class);
        it.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, 2001, it,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private MonochromaticImage icon() {
        return new MonochromaticImage.Builder(
                Icon.createWithResource(this, R.drawable.ic_comp_hw)).build();
    }

    @Override
    public ComplicationData getPreviewData(ComplicationType type) {
        return build(type, "高数作业", "2条",
                new PlainComplicationText.Builder("剩 5 小时").build(), 2f, 5f, false);
    }

    @Override
    public void onComplicationRequest(ComplicationRequest request, ComplicationRequestListener listener) {
        ComplicationData data = null;
        try {
            List<WatchStore.Item> list = WatchStore.loadItems(this);
            int count = list.size();
            String title = count == 0 ? "已清空" : WatchStore.shortTitle(list.get(0), 10);
            String shortText = count == 0 ? "0" : (count + "条");
            ComplicationText longText;
            if (count == 0) {
                longText = new PlainComplicationText.Builder("作业全部完成").build();
            } else {
                long dl = list.get(0).deadlineMs;
                if (dl > System.currentTimeMillis()) {
                    longText = new TimeDifferenceComplicationText.Builder(
                            TimeDifferenceStyle.SHORT_SINGLE_UNIT,
                            new CountDownTimeReference(Instant.ofEpochMilli(dl)))
                            .setText("剩 ^1")
                            .setDisplayAsNow(false)
                            .build();
                } else {
                    longText = new PlainComplicationText.Builder(
                            WatchStore.fmtCountdown(dl)).build();
                }
            }
            float maxVal = Math.max(5f, count);
            data = build(request.getComplicationType(), title, shortText, longText, count, maxVal, true);
        } catch (Throwable t) {
            Log.e(TAG, "onComplicationRequest build error", t);
        }
        try {
            listener.onComplicationData(data != null ? data : new NoDataComplicationData());
        } catch (Throwable t) {
            Log.e(TAG, "listener.onComplicationData failed, sending fallback", t);
            try {
                listener.onComplicationData(new NoDataComplicationData());
            } catch (Throwable ignored) {
            }
        }
    }

    private ComplicationData build(ComplicationType type, String title, String shortText,
                                   ComplicationText longText, float val, float maxVal, boolean withTap) {
        PlainComplicationText desc = new PlainComplicationText.Builder("作业帮待办").build();
        PendingIntent pi = withTap ? tapIntent() : null;
        MonochromaticImage img = icon();
        if (type == ComplicationType.LONG_TEXT) {
            LongTextComplicationData.Builder b = new LongTextComplicationData.Builder(longText, desc)
                    .setTitle(new PlainComplicationText.Builder(title).build())
                    .setMonochromaticImage(img);
            if (pi != null) { b.setTapAction(pi); }
            return b.build();
        }
        if (type == ComplicationType.RANGED_VALUE) {
            float safeMax = Math.max(1f, maxVal);
            float safeVal = Math.max(0f, Math.min(val, safeMax));
            RangedValueComplicationData.Builder b = new RangedValueComplicationData.Builder(safeVal, 0f, safeMax, desc)
                    .setText(new PlainComplicationText.Builder(shortText).build())
                    .setTitle(new PlainComplicationText.Builder("作业").build())
                    .setMonochromaticImage(img);
            if (Build.VERSION.SDK_INT >= 33) {
                try {
                    b.setColorRamp(new ColorRamp(new int[]{0xFF5EEAD4, 0xFFFFC966, 0xFFFF6B7A}, true));
                } catch (Throwable ignored) {}
            }
            if (pi != null) { b.setTapAction(pi); }
            return b.build();
        }
        if (type == ComplicationType.SHORT_TEXT) {
            ShortTextComplicationData.Builder b = new ShortTextComplicationData.Builder(
                    new PlainComplicationText.Builder(shortText).build(), desc)
                    .setTitle(new PlainComplicationText.Builder("作业").build())
                    .setMonochromaticImage(img);
            if (pi != null) { b.setTapAction(pi); }
            return b.build();
        }
        return null;
    }
}