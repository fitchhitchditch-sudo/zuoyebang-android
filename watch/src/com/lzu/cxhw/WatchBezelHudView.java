package com.lzu.cxhw;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** Wear OS 固定视口弧形 HUD（修复返回页面滚动条常驻、越界归一化、BroadcastReceiver 零漂移时钟与快速淡出）。 */
public class WatchBezelHudView extends View {

    private final float density;
    private final boolean isRound;
    private final Paint timePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topScrimPaint = new Paint();
    private final Paint bottomScrimPaint = new Paint();
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();
    private final RectF timeRect = new RectF();
    private final Path timePath = new Path();
    private final Handler hudHandler = new Handler(Looper.getMainLooper());
    private final Date nowDate = new Date();

    private SimpleDateFormat cachedSdf;
    private String cachedSdfKey = "";
    private float timeTextOffset = 0f;
    private float timePathInset = 0f;
    private String timeStr = "";
    private int scrollY = 0;
    private float maxScrollY = 0f;
    private int viewportH = 0;
    private float overscrollNorm = 0f; // [-1, +1] normalized EdgeEffect stretch
    private float barAlpha = 0f;
    private float targetBarAlpha = 0f;
    private long lastScrollAt = 0L;
    private long lastFadeNanos = 0L;
    private boolean fadeLoopRunning = false;
    private boolean windowVisible = false;
    private boolean ambientMode = false;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshTime();
        }
    };

    private final Runnable startFadeOut = new Runnable() {
        @Override
        public void run() {
            if (!isAttachedToWindow() || !windowVisible) { return; }
            targetBarAlpha = 0f;
            ensureFadeLoop();
        }
    };

    private final Choreographer.FrameCallback fadeCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!isAttachedToWindow() || !windowVisible) {
                fadeLoopRunning = false;
                lastFadeNanos = 0L;
                return;
            }
            float dt;
            if (lastFadeNanos == 0L) {
                dt = 0.016f;
            } else {
                dt = (frameTimeNanos - lastFadeNanos) * 1e-9f;
                if (dt < 0.004f) { dt = 0.004f; }
                if (dt > 0.050f) { dt = 0.050f; }
            }
            lastFadeNanos = frameTimeNanos;

            float rate = (targetBarAlpha > barAlpha) ? 22f : 9.0f;
            float factor = 1f - (float) Math.exp(-rate * dt);
            float diff = targetBarAlpha - barAlpha;
            if (Math.abs(diff) > 0.012f) {
                barAlpha += diff * factor;
                invalidate();
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                barAlpha = targetBarAlpha;
                fadeLoopRunning = false;
                lastFadeNanos = 0L;
                invalidate();
                if (targetBarAlpha > 0.5f) {
                    long elapsed = SystemClock.uptimeMillis() - lastScrollAt;
                    long wait = Math.max(80L, 1500L - elapsed);
                    hudHandler.removeCallbacks(startFadeOut);
                    hudHandler.postDelayed(startFadeOut, wait);
                }
            }
        }
    };

    public WatchBezelHudView(Context ctx) {
        super(ctx);
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        density = dm.density;
        isRound = ctx.getResources().getConfiguration().isScreenRound();
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        float cappedScale = Math.min(dm.scaledDensity / Math.max(0.1f, dm.density), 1.12f);
        float textPx = 14.5f * density * cappedScale;
        timePaint.setTypeface(WatchMotion.FONT_MEDIUM);
        timePaint.setTextSize(textPx);
        timePaint.setTextAlign(Paint.Align.CENTER);
        timePaint.setLetterSpacing(0.02f);
        timePaint.setFontFeatureSettings("tnum");
        timePaint.setColor(0xEE2B224A);

        Paint.FontMetrics fm = timePaint.getFontMetrics();
        timeTextOffset = -(fm.ascent + fm.descent) * 0.5f;
        timePathInset = 3.5f * density + (fm.descent - fm.ascent) * 0.5f;

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setStrokeWidth(3.2f * density);
        trackPaint.setColor(0x38261F3E);

        thumbPaint.setStyle(Paint.Style.STROKE);
        thumbPaint.setStrokeCap(Paint.Cap.ROUND);
        thumbPaint.setStrokeWidth(3.4f * density);
        thumbPaint.setColor(0xFF7B6BFF);

        refreshTime();
    }

    public void setAmbientMode(boolean ambient) {
        this.ambientMode = ambient;
        timePaint.setColor(ambient ? 0xAAFFFFFF : 0xEE2B224A);
        invalidate();
    }

    public void refreshTime() {
        Locale loc = Locale.getDefault();
        boolean is24 = DateFormat.is24HourFormat(getContext());
        String tzId = TimeZone.getDefault().getID();
        String key = loc.toLanguageTag() + "|" + is24 + "|" + tzId;
        if (cachedSdf == null || !key.equals(cachedSdfKey)) {
            String pat = DateFormat.getBestDateTimePattern(loc, is24 ? "Hm" : "hm");
            if (pat == null) { pat = is24 ? "HH:mm" : "h:mm"; }
            pat = pat.replaceAll("[^\\p{Alpha}]*a+[^\\p{Alpha}]*", "").trim();
            if (pat.isEmpty()) { pat = is24 ? "HH:mm" : "h:mm"; }
            cachedSdf = new SimpleDateFormat(pat, loc);
            cachedSdf.setTimeZone(TimeZone.getDefault());
            cachedSdfKey = key;
        }
        nowDate.setTime(System.currentTimeMillis());
        timeStr = cachedSdf.format(nowDate);
        invalidate();
    }

    public void updateScroll(int scrollY, float maxScrollY, int viewportH, boolean active, float overscrollNorm) {
        float clampedMax = Math.max(0f, maxScrollY);
        float minScroll = 12f * density;
        boolean scrollable = clampedMax > minScroll && viewportH > 0;
        float clampedOver = scrollable ? Math.max(-1f, Math.min(1f, overscrollNorm)) : 0f;

        boolean changed = (this.scrollY != scrollY)
                || Math.abs(this.maxScrollY - clampedMax) > 0.5f
                || (this.viewportH != viewportH)
                || Math.abs(this.overscrollNorm - clampedOver) > 0.002f;

        this.scrollY = scrollY;
        this.maxScrollY = clampedMax;
        this.viewportH = viewportH;
        this.overscrollNorm = clampedOver;

        if (!scrollable) {
            if (barAlpha > 0f || targetBarAlpha > 0f) {
                hudHandler.removeCallbacks(startFadeOut);
                barAlpha = 0f;
                targetBarAlpha = 0f;
                changed = true;
            }
            if (changed) { invalidate(); }
            return;
        }

        if (active) {
            lastScrollAt = SystemClock.uptimeMillis();
            hudHandler.removeCallbacks(startFadeOut);
            targetBarAlpha = 1f;
            if (barAlpha >= 0.99f) {
                hudHandler.postDelayed(startFadeOut, 1500L);
            } else {
                ensureFadeLoop();
            }
            if (changed) { invalidate(); }
        } else if (changed) {
            invalidate();
        }
    }

    private void ensureFadeLoop() {
        if (!fadeLoopRunning && isAttachedToWindow() && windowVisible) {
            fadeLoopRunning = true;
            lastFadeNanos = 0L;
            Choreographer.getInstance().postFrameCallback(fadeCallback);
        }
    }

    private void registerTimeReceiver() {
        if (receiverRegistered) { return; }
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_TIME_TICK);
            f.addAction(Intent.ACTION_TIME_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            f.addAction(Intent.ACTION_LOCALE_CHANGED);
            getContext().registerReceiver(timeReceiver, f);
            receiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    private void unregisterTimeReceiver() {
        if (!receiverRegistered) { return; }
        try {
            getContext().unregisterReceiver(timeReceiver);
        } catch (Throwable ignored) {}
        receiverRegistered = false;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) { return; }
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float minR = Math.min(w, h) * 0.5f;

        float barR = minR - 6.0f * density;
        arcRect.set(cx - barR, cy - barR, cx + barR, cy + barR);

        float timeR = minR - timePathInset;
        timeRect.set(cx - timeR, cy - timeR, cx + timeR, cy + timeR);
        timePath.reset();
        timePath.addArc(timeRect, 208f, 124f);

        SweepGradient thumbGrad = new SweepGradient(cx, cy,
                new int[]{0xFF58D8FF, 0xFF7C6CF8, 0xFFFF6AB8, 0xFF58D8FF},
                new float[]{0f, 0.08f, 0.16f, 1f});
        Matrix m = new Matrix();
        m.setRotate(-26f, cx, cy);
        thumbGrad.setLocalMatrix(m);
        thumbPaint.setShader(thumbGrad);

        topScrimPaint.setShader(new LinearGradient(0f, 0f, 0f, 34f * density,
                new int[]{0x99F2EEFF, 0x44F5F0FF, 0x00F5F0FF},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        bottomScrimPaint.setShader(new LinearGradient(0f, h - 22f * density, 0f, h,
                new int[]{0x00F2EEFF, 0x55F2EEFF},
                null, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        windowVisible = (getWindowVisibility() == VISIBLE);
        if (windowVisible) {
            refreshTime();
            registerTimeReceiver();
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        windowVisible = (visibility == VISIBLE);
        if (windowVisible) {
            refreshTime();
            registerTimeReceiver();
        } else {
            unregisterTimeReceiver();
            hudHandler.removeCallbacks(startFadeOut);
            fadeLoopRunning = false;
            lastFadeNanos = 0L;
            Choreographer.getInstance().removeFrameCallback(fadeCallback);
            barAlpha = 0f;
            targetBarAlpha = 0f;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        unregisterTimeReceiver();
        hudHandler.removeCallbacksAndMessages(null);
        fadeLoopRunning = false;
        lastFadeNanos = 0L;
        Choreographer.getInstance().removeFrameCallback(fadeCallback);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) { return; }

        float timeFactor = ambientMode ? 1f : (1f - Math.max(0f, Math.min(1f, scrollY / (28f * density))));

        if (!ambientMode) {
            if (timeFactor > 0.02f) {
                topScrimPaint.setAlpha(Math.round(255f * timeFactor));
                canvas.drawRect(0f, 0f, w, 34f * density, topScrimPaint);
            }
            if (maxScrollY > 12f * density) {
                float bFade = Math.max(0f, Math.min(1f, (maxScrollY - scrollY) / (28f * density)));
                if (bFade > 0.02f) {
                    bottomScrimPaint.setAlpha(Math.round(255f * bFade));
                    canvas.drawRect(0f, h - 22f * density, w, h, bottomScrimPaint);
                }
            }
        }

        if (timeFactor > 0.02f && timeStr.length() > 0) {
            timePaint.setAlpha(Math.round((ambientMode ? 0xAA : 0xEE) * timeFactor));
            if (isRound) {
                canvas.drawTextOnPath(timeStr, timePath, 0f, timeTextOffset, timePaint);
            } else {
                canvas.drawText(timeStr, w * 0.5f, 16f * density + timeTextOffset, timePaint);
            }
        }

        if (barAlpha > 0.01f && maxScrollY > 12f * density && viewportH > 0) {
            float ratio = Math.max(0.20f, Math.min(0.65f, viewportH / (viewportH + maxScrollY)));
            float frac = Math.max(0f, Math.min(1f, scrollY / maxScrollY));
            float effOver = ((overscrollNorm > 0f && frac <= 0.01f) || (overscrollNorm < 0f && frac >= 0.99f))
                    ? Math.abs(overscrollNorm) : 0f;

            trackPaint.setAlpha(Math.round(0x38 * barAlpha));
            thumbPaint.setAlpha(Math.round(0xFF * barAlpha));

            if (isRound) {
                float startAngle = -25f;
                float totalSweep = 50f;
                float baseSweep = totalSweep * ratio;
                float thumbSweep = baseSweep * (1f - 0.22f * effOver);
                float thumbStart = startAngle + (totalSweep - thumbSweep) * frac;
                canvas.drawArc(arcRect, startAngle, totalSweep, false, trackPaint);
                canvas.drawArc(arcRect, thumbStart, thumbSweep, false, thumbPaint);
            } else {
                float x = w - 4f * density;
                float top = h * 0.22f;
                float trackH = h * 0.56f;
                float thumbH = trackH * ratio * (1f - 0.22f * effOver);
                float thumbY = top + (trackH - thumbH) * frac;
                canvas.drawLine(x, top, x, top + trackH, trackPaint);
                canvas.drawLine(x, thumbY, x, thumbY + thumbH, thumbPaint);
            }
        }
    }
}