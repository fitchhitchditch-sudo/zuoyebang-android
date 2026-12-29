package com.lzu.cxhw;

import android.content.Context;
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
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 固定在圆形表盘视口最顶层的 Wear OS 原生 HUD 叠层（Iter 3）：
 * - 上下边缘柔和渐变光幕（保护弧形时钟清晰可读，消除白底软件阴影残留）
 * - 顶部弧形 TimeText（13sp FONT_MEDIUM, tnum, letterSpacing 0.08, 尊重系统 12/24 小时制与时区，整分对齐刷新）
 * - 右侧 SweepGradient 霓虹光晕弧形 PositionIndicator（含越界压缩反馈）
 * - 彻底消除 1.4s 静止期 60fps 空转：到达 1.0 后立即停用 Choreographer，改为单次定时触发淡出
 */
public class WatchBezelHudView extends View {

    private final float density;
    private final Paint timePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topScrimPaint = new Paint();
    private final Paint bottomScrimPaint = new Paint();
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();
    private final RectF timeRect = new RectF();
    private final Path timePath = new Path();
    private final Handler hudHandler = new Handler(Looper.getMainLooper());

    private String timeStr = "";
    private int scrollY = 0;
    private float maxScrollY = 0f;
    private int viewportH = 0;
    private float overscroll = 0f;
    private float barAlpha = 0f;
    private float targetBarAlpha = 0f;
    private long lastScrollAt = 0L;
    private long lastFadeNanos = 0L;
    private boolean fadeLoopRunning = false;
    private boolean windowVisible = false;
    private boolean ambientMode = false;

    private final Runnable clockTick = new Runnable() {
        @Override
        public void run() {
            if (!isAttachedToWindow() || !windowVisible) { return; }
            refreshTimeText();
            invalidate();
            scheduleNextClockTick();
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

            float rate = (targetBarAlpha > barAlpha) ? 18f : 4.2f;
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
                    // 到达完全不透明后立刻停止 Choreographer，改为单次定时触发淡出（零空转！）
                    long elapsed = SystemClock.uptimeMillis() - lastScrollAt;
                    long wait = Math.max(80L, 1400L - elapsed);
                    hudHandler.removeCallbacks(startFadeOut);
                    hudHandler.postDelayed(startFadeOut, wait);
                }
            }
        }
    };

    public WatchBezelHudView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        float textPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 13f, ctx.getResources().getDisplayMetrics());
        timePaint.setTypeface(WatchMotion.FONT_MEDIUM);
        timePaint.setTextSize(textPx);
        timePaint.setTextAlign(Paint.Align.CENTER);
        timePaint.setLetterSpacing(0.08f);
        timePaint.setFontFeatureSettings("tnum");
        timePaint.setColor(0xEE2B224A);

        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeCap(Paint.Cap.ROUND);
        rimPaint.setStrokeWidth(4.4f * density);
        rimPaint.setColor(0x1E261F3E);

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setStrokeWidth(3.0f * density);
        trackPaint.setColor(0x66FFFFFF);

        glowPaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint.setStrokeWidth(7.8f * density);
        glowPaint.setColor(0x407C6CF8);

        thumbPaint.setStyle(Paint.Style.STROKE);
        thumbPaint.setStrokeCap(Paint.Cap.ROUND);
        thumbPaint.setStrokeWidth(3.4f * density);
        thumbPaint.setColor(0xFF7B6BFF);

        refreshTimeText();
    }

    public void setAmbientMode(boolean ambient) {
        this.ambientMode = ambient;
        timePaint.setColor(ambient ? 0xAAFFFFFF : 0xEE2B224A);
        invalidate();
    }

    private void refreshTimeText() {
        String pat = DateFormat.is24HourFormat(getContext()) ? "HH:mm" : "h:mm";
        SimpleDateFormat sdf = new SimpleDateFormat(pat, Locale.getDefault());
        sdf.setTimeZone(TimeZone.getDefault());
        timeStr = sdf.format(new Date());
    }

    private void scheduleNextClockTick() {
        hudHandler.removeCallbacks(clockTick);
        long now = System.currentTimeMillis();
        long delay = 60000L - (now % 60000L) + 120L;
        hudHandler.postDelayed(clockTick, delay);
    }

    public void updateScroll(int scrollY, float maxScrollY, int viewportH, boolean active) {
        updateScroll(scrollY, maxScrollY, viewportH, active, 0f);
    }

    public void updateScroll(int scrollY, float maxScrollY, int viewportH, boolean active, float overscroll) {
        this.scrollY = scrollY;
        this.maxScrollY = Math.max(0f, maxScrollY);
        this.viewportH = viewportH;
        this.overscroll = overscroll;
        if (active && this.maxScrollY > 8f) {
            lastScrollAt = SystemClock.uptimeMillis();
            hudHandler.removeCallbacks(startFadeOut);
            targetBarAlpha = 1f;
            if (barAlpha >= 0.99f) {
                hudHandler.postDelayed(startFadeOut, 1400L);
                invalidate();
            } else {
                ensureFadeLoop();
            }
        } else {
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

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) { return; }
        float barInset = 7.5f * density;
        arcRect.set(barInset, barInset, w - barInset, h - barInset);

        float timeInset = 15.5f * density;
        timeRect.set(timeInset, timeInset, w - timeInset, h - timeInset);
        timePath.reset();
        timePath.addArc(timeRect, 208f, 124f);

        SweepGradient thumbGrad = new SweepGradient(w * 0.5f, h * 0.5f,
                new int[]{0xFF58D8FF, 0xFF7C6CF8, 0xFFFF6AB8, 0xFF58D8FF},
                new float[]{0f, 0.08f, 0.16f, 1f});
        Matrix m = new Matrix();
        m.setRotate(-28f, w * 0.5f, h * 0.5f);
        thumbGrad.setLocalMatrix(m);
        thumbPaint.setShader(thumbGrad);

        topScrimPaint.setShader(new LinearGradient(0f, 0f, 0f, 38f * density,
                new int[]{0xCCF2EEFF, 0x66F5F0FF, 0x00F5F0FF},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        bottomScrimPaint.setShader(new LinearGradient(0f, h - 28f * density, 0f, h,
                new int[]{0x00F2EEFF, 0xAAF2EEFF},
                null, Shader.TileMode.CLAMP));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        windowVisible = (getWindowVisibility() == VISIBLE);
        if (windowVisible) {
            refreshTimeText();
            scheduleNextClockTick();
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        windowVisible = (visibility == VISIBLE);
        if (windowVisible) {
            refreshTimeText();
            scheduleNextClockTick();
        } else {
            hudHandler.removeCallbacks(clockTick);
            hudHandler.removeCallbacks(startFadeOut);
            fadeLoopRunning = false;
            lastFadeNanos = 0L;
            Choreographer.getInstance().removeFrameCallback(fadeCallback);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        hudHandler.removeCallbacks(clockTick);
        hudHandler.removeCallbacks(startFadeOut);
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

        // 0. 顶部与底部柔和光幕（Ambient 模式下隐藏以节省 OLED 功耗）
        if (!ambientMode) {
            canvas.drawRect(0f, 0f, w, 38f * density, topScrimPaint);
            canvas.drawRect(0f, h - 28f * density, w, h, bottomScrimPaint);
        }

        // 1. 顶部弧形 TimeText（下滑 0 -> 38dp 平滑淡出）
        float timeFactor = 1f - Math.max(0f, Math.min(1f, scrollY / (38f * density)));
        if (timeFactor > 0.02f && timeStr.length() > 0) {
            timePaint.setAlpha(Math.round((ambientMode ? 0xAA : 0xEE) * timeFactor));
            Paint.FontMetrics fm = timePaint.getFontMetrics();
            float textOffset = -(fm.ascent + fm.descent) * 0.5f;
            canvas.drawTextOnPath(timeStr, timePath, 0f, textOffset, timePaint);
        }

        // 2. 右侧 SweepGradient 光晕弧形 PositionIndicator（带越界压缩反馈）
        if (barAlpha > 0.01f && maxScrollY > 8f && viewportH > 0) {
            float startAngle = -26f;
            float totalSweep = 52f;
            float ratio = Math.max(0.18f, Math.min(0.65f, viewportH / (viewportH + maxScrollY)));
            float frac = Math.max(0f, Math.min(1f, scrollY / maxScrollY));
            float baseSweep = totalSweep * ratio;
            float overFrac = Math.min(1f, Math.abs(overscroll) / (36f * density));
            float thumbSweep = baseSweep * (1f - 0.22f * overFrac);
            float thumbStart;
            if (overscroll > 0.5f) {
                thumbStart = startAngle; // 顶部过冲时锚定上端压缩
            } else if (overscroll < -0.5f) {
                thumbStart = startAngle + totalSweep - thumbSweep; // 底部过冲时锚定下端压缩
            } else {
                thumbStart = startAngle + (totalSweep - thumbSweep) * frac;
            }

            rimPaint.setAlpha(Math.round(0x1E * barAlpha));
            trackPaint.setAlpha(Math.round(0x66 * barAlpha));
            glowPaint.setAlpha(Math.round(0x40 * barAlpha));
            thumbPaint.setAlpha(Math.round(0xFF * barAlpha));

            canvas.drawArc(arcRect, startAngle, totalSweep, false, rimPaint);
            canvas.drawArc(arcRect, startAngle, totalSweep, false, trackPaint);
            canvas.drawArc(arcRect, thumbStart, thumbSweep, false, glowPaint);
            canvas.drawArc(arcRect, thumbStart, thumbSweep, false, thumbPaint);
        }
    }
}