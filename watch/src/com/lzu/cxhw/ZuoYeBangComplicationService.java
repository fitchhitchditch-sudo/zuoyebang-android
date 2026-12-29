package com.lzu.cxhw;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;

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

/** 三星 Galaxy Watch 7 表盘复杂功能小组件（Iter 5：严格类型分发、单色图标、自动倒计时与 ColorRamp）。 */
public class ZuoYeBangComplicationService extends ComplicationDataSourceService {

    public static void requestUpdate(Context ctx) {
        try {
            ComponentName cn = new ComponentName(ctx.getApplicationContext(), ZuoYeBangComplicationService.class);
            ComplicationDataSourceUpdateRequester.create(ctx.getApplicationContext(), cn).requestUpdateAll();
        } catch (Throwable ignored) {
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
                            TimeDifferenceStyle.SHORT_DUAL_UNIT,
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
        } catch (Throwable ignored) {
        }
        try {
            listener.onComplicationData(data != null ? data : new NoDataComplicationData());
        } catch (Throwable ignored) {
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
            RangedValueComplicationData.Builder b = new RangedValueComplicationData.Builder(val, 0f, maxVal, desc)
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