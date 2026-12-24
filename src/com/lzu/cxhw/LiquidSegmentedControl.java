package com.lzu.cxhw;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.Build;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * 锁 120fps 水晶级 iOS 26 液态玻璃分段滑钮（v2.13 GPU RenderNode + RenderEffect 零 CPU 重绘）：
 * 1. 彻底移除 CPU Bitmap/Canvas 离屏光栅化与 setLayerType(LAYER_TYPE_HARDWARE)，
 *    通过 RenderNode + RenderEffect.createRuntimeShaderEffect 将底层极光、轨道与文字保留在纯 GPU 展示列表；
 * 2. 拖动与弹簧滑行全程零 CPU 重绘、零纹理上传、零 FBO 分配；
 * 3. 舒缓优雅的 iOS 26 流体弹簧 + 单点只震 1 下、滑动每跨一格清脆震 1 下。
 */
public class LiquidSegmentedControl extends View {

    public interface OnTabSelectedListener {
        void onTabSelected(int index);
    }

    private static final class GpuLens {
        final RenderNode trackNode = new RenderNode("segTrack");
        final RenderNode lensNode = new RenderNode("segLens");
        final RuntimeShader shader = new RuntimeShader(LiquidOptics.SHADER_LENS_CLEAR);

        void setSize(int w, int h) {
            trackNode.setPosition(0, 0, w, h);
            lensNode.setPosition(0, 0, w, h);
        }

        void record(LiquidSegmentedControl owner, int w, int h) {
            RecordingCanvas rc = trackNode.beginRecording(w, h);
            rc.drawColor(0xFFF5F1FF);
            if (owner.backdropSource != null
                    && owner.backdropSource.getWidth() > 0
                    && owner.backdropSource.getHeight() > 0) {
                owner.getLocationInWindow(owner.myLoc);
                owner.backdropSource.getLocationInWindow(owner.bgLoc);
                rc.save();
                rc.translate(owner.bgLoc[0] - owner.myLoc[0], owner.bgLoc[1] - owner.myLoc[1]);
                owner.backdropSource.draw(rc);
                rc.restore();
            }
            owner.drawTrackAndLabels(rc, h);
            trackNode.endRecording();

            RecordingCanvas lrc = lensNode.beginRecording(w, h);
            lrc.drawRenderNode(trackNode);
            lensNode.endRecording();
        }

        void drawLens(Canvas canvas, float lensX, float cy, float halfW, float halfH,
                      float cornerR, float glassness, float density, RectF pillRect) {
            shader.setFloatUniform("lensCenter", lensX, cy);
            shader.setFloatUniform("lensHalf", halfW, halfH);
            shader.setFloatUniform("cornerR", cornerR);
            shader.setFloatUniform("glassness", glassness);
            shader.setFloatUniform("density", density);
            lensNode.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"));

            float pad = 3f * density;
            canvas.save();
            canvas.clipRect(pillRect.left - pad, pillRect.top - pad,
                    pillRect.right + pad, pillRect.bottom + pad);
            canvas.drawRenderNode(lensNode);
            canvas.restore();
        }
    }

    private final String[] labels = new String[]{"📅 按日期", "📚 按课程", "🗓 日历"};
    private OnTabSelectedListener listener;
    private View backdropSource;

    private final float density;
    private final Paint trackBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackOuterStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint solidPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint solidPillTopPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackGlassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF pillRect = new RectF();
    private final Matrix shaderMatrix = new Matrix();
    private final int[] myLoc = new int[2];
    private final int[] bgLoc = new int[2];

    private LinearGradient solidPillGrad;
    private LinearGradient solidPillTopGrad;
    private SweepGradient fallbackSweepGrad;
    private GpuLens gpu;
    private boolean contentDirty = true;

    private int selectedIndex = 0;
    private int hoverIndex = 0;
    private boolean dragging = false;
    private boolean moved = false;
    private float downX;

    private float lensX = 0f;
    private float lensVx = 0f;
    private float targetLensX = 0f;

    private float lensScale = 1f;
    private float lensScaleV = 0f;
    private float targetScale = 1f;

    private float glassness = 0f;
    private float targetGlassness = 0f;
    private float velStretch = 0f;

    private boolean animating = false;
    private long lastFrameNanos = 0L;
    private boolean laidOut = false;

    private final Choreographer.FrameCallback ticker = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!animating) {
                return;
            }
            float dt = (lastFrameNanos == 0L)
                    ? (1f / 120f)
                    : Math.min(0.024f, Math.max(0.003f, (frameTimeNanos - lastFrameNanos) * 1e-9f));
            lastFrameNanos = frameTimeNanos;
            LiquidBackdropView.notifyInteraction(120L);
            stepPhysics(dt);
            invalidate();
            if (isSettled() && !dragging) {
                lensX = targetLensX;
                lensVx = 0f;
                lensScale = targetScale;
                lensScaleV = 0f;
                glassness = targetGlassness;
                velStretch = 0f;
                animating = false;
                invalidate();
                return;
            }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    public LiquidSegmentedControl(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    public LiquidSegmentedControl(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    public LiquidSegmentedControl(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    private void init() {
        setHapticFeedbackEnabled(true);
        trackRimPaint.setStyle(Paint.Style.STROKE);
        trackRimPaint.setStrokeWidth(1.2f * density);
        trackRimPaint.setColor(0xF5FFFFFF);

        trackOuterStroke.setStyle(Paint.Style.STROKE);
        trackOuterStroke.setStrokeWidth(0.9f * density);
        trackOuterStroke.setColor(0x2E5D4EC8);

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(13.2f * density);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));

        shadowPaint.setColor(0x1848369E);
        fallbackGlassPaint.setColor(0x3DFFFFFF);
        fallbackRimPaint.setStyle(Paint.Style.STROKE);
        fallbackRimPaint.setStrokeWidth(1.8f * density);

        solidPillGrad = new LinearGradient(
                0f, 0f, 1f, 1f,
                new int[]{0xFFFF88B8, 0xFFB584FF, 0xFF7563F8},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
        solidPillPaint.setShader(solidPillGrad);

        solidPillTopGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0x59FFFFFF, 0x00FFFFFF},
                null, Shader.TileMode.CLAMP);
        solidPillTopPaint.setShader(solidPillTopGrad);

        fallbackSweepGrad = new SweepGradient(
                0f, 0f,
                new int[]{0xF5FFFFFF, 0xCC74D8FF, 0xCC9D7AFF, 0xCCFF82C4, 0xF5FFFFFF},
                null);
        fallbackRimPaint.setShader(fallbackSweepGrad);

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                gpu = new GpuLens();
            } catch (Throwable t) {
                Logx.w("AGSL compile failed: " + t);
                gpu = null;
            }
        }
    }

    public void setBackdropSource(View backdrop) {
        this.backdropSource = backdrop;
        contentDirty = true;
    }

    private void crispHaptic() {
        try {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        } catch (Throwable ignored) {
        }
    }

    public void setOnTabSelectedListener(OnTabSelectedListener l) {
        this.listener = l;
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setSelectedIndex(int idx, boolean animate) {
        idx = Math.max(0, Math.min(2, idx));
        selectedIndex = idx;
        hoverIndex = idx;
        contentDirty = true;
        if (dragging) {
            return;
        }
        targetLensX = cellCenterX(idx);
        if (!animate || !laidOut || Glass.motionOff(getContext())) {
            lensX = targetLensX;
            lensVx = 0f;
            lensScale = 1f;
            lensScaleV = 0f;
            glassness = 0f;
            targetGlassness = 0f;
            velStretch = 0f;
            invalidate();
        } else {
            targetScale = 1f;
            targetGlassness = 0f;
            glassness = Math.max(glassness, 0.96f);
            lensScale = Math.max(lensScale, 1.18f);
            startLoop();
        }
    }

    private float trackPadV() {
        return 10f * density;
    }

    private float trackPadH() {
        return 4f * density;
    }

    private float cellWidth() {
        float innerW = Math.max(1f, getWidth() - trackPadH() * 2f);
        return innerW / 3f;
    }

    private float cellCenterX(int idx) {
        float cw = cellWidth();
        return trackPadH() + cw * (idx + 0.5f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) {
            return;
        }
        float tv = trackPadV();
        trackRect.set(1f * density, tv, w - 1f * density, h - tv);
        trackBgPaint.setShader(new LinearGradient(
                0f, tv, 0f, h - tv,
                new int[]{0xD8FFFFFF, 0xB8F2EEFF},
                null, Shader.TileMode.CLAMP));

        if (Build.VERSION.SDK_INT >= 33 && gpu != null) {
            gpu.setSize(w, h);
        }
        contentDirty = true;

        laidOut = true;
        targetLensX = cellCenterX(selectedIndex);
        if (!dragging && !animating) {
            lensX = targetLensX;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        animating = false;
        Choreographer.getInstance().removeFrameCallback(ticker);
    }

    private void startLoop() {
        if (!animating) {
            animating = true;
            lastFrameNanos = 0L;
            Choreographer.getInstance().postFrameCallback(ticker);
        }
    }

    private void stepPhysics(float dt) {
        float kPos = dragging ? 620f : 122f;
        float cPos = dragging ? 42f : 14.8f;
        float ax = -kPos * (lensX - targetLensX) - cPos * lensVx;
        lensVx += ax * dt;
        lensX += lensVx * dt;

        float kScale = 180f;
        float cScale = 16.0f;
        float as = -kScale * (lensScale - targetScale) - cScale * lensScaleV;
        lensScaleV += as * dt;
        lensScale += lensScaleV * dt;

        float targetStretch = Math.min(0.15f, Math.abs(lensVx) / (1350f * density));
        velStretch += (targetStretch - velStretch) * Math.min(1f, dt * 14f);

        float effectiveTargetG = targetGlassness;
        float rate = (targetGlassness > glassness) ? 12.5f : 4.6f;
        if (!dragging && Math.abs(lensX - targetLensX) > cellWidth() * 0.14f) {
            effectiveTargetG = 0.99f;
            rate = 11f;
        }
        glassness += (effectiveTargetG - glassness) * Math.min(1f, dt * rate);
    }

    private boolean isSettled() {
        return Math.abs(lensX - targetLensX) < 0.35f
                && Math.abs(lensVx) < 3.0f
                && Math.abs(lensScale - targetScale) < 0.002f
                && Math.abs(lensScaleV) < 0.015f
                && Math.abs(glassness - targetGlassness) < 0.005f;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int w = getWidth();
        if (w <= 0) {
            return false;
        }
        float cw = cellWidth();
        float minCx = cellCenterX(0);
        float maxCx = cellCenterX(2);
        int act = ev.getActionMasked();

        if (act == MotionEvent.ACTION_DOWN) {
            downX = ev.getX();
            moved = false;
            dragging = true;
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            targetScale = 1.22f;
            targetGlassness = 1.0f;
            int tapped = Math.max(0, Math.min(2, (int) ((ev.getX() - trackPadH()) / cw)));
            hoverIndex = tapped;
            if (Math.abs(ev.getX() - lensX) <= cw * 0.55f) {
                targetLensX = clampWithRubber(ev.getX(), minCx, maxCx);
            }
            contentDirty = true;
            startLoop();
            return true;
        }
        if (act == MotionEvent.ACTION_MOVE) {
            if (Math.abs(ev.getX() - downX) > 4f * density) {
                moved = true;
            }
            if (moved) {
                targetLensX = clampWithRubber(ev.getX(), minCx, maxCx);
                int hIdx = Math.max(0, Math.min(2, Math.round((targetLensX - minCx) / cw)));
                if (hIdx != hoverIndex) {
                    hoverIndex = hIdx;
                    crispHaptic();
                    contentDirty = true;
                }
            }
            startLoop();
            return true;
        }
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            dragging = false;
            int targetIdx;
            if (act == MotionEvent.ACTION_CANCEL) {
                targetIdx = selectedIndex;
            } else if (moved) {
                targetIdx = Math.max(0, Math.min(2, Math.round((lensX - minCx) / cw)));
            } else {
                targetIdx = Math.max(0, Math.min(2, (int) ((ev.getX() - trackPadH()) / cw)));
            }
            boolean changed = (targetIdx != selectedIndex);
            selectedIndex = targetIdx;
            hoverIndex = targetIdx;
            targetLensX = cellCenterX(targetIdx);
            targetScale = 1.0f;
            targetGlassness = 0.0f;
            if (!moved && act == MotionEvent.ACTION_UP) {
                crispHaptic();
            }
            if (changed && !moved) {
                glassness = Math.max(glassness, 0.92f);
                lensScale = Math.max(lensScale, 1.20f);
            }
            contentDirty = true;
            startLoop();
            if (changed && listener != null) {
                listener.onTabSelected(targetIdx);
            }
            return true;
        }
        return super.onTouchEvent(ev);
    }

    private float clampWithRubber(float x, float lo, float hi) {
        if (x < lo) {
            return lo + (x - lo) * 0.20f;
        }
        if (x > hi) {
            return hi + (x - hi) * 0.20f;
        }
        return x;
    }

    private void drawTrackAndLabels(Canvas canvas, int h) {
        float trackR = trackRect.height() * 0.5f;
        canvas.drawRoundRect(trackRect, trackR, trackR, trackBgPaint);
        canvas.drawRoundRect(trackRect, trackR, trackR, trackOuterStroke);
        canvas.drawRoundRect(trackRect, trackR, trackR, trackRimPaint);

        float cy = h * 0.5f;
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
        textPaint.setAlpha(255);
        for (int i = 0; i < 3; i++) {
            textPaint.setColor(i == hoverIndex ? 0xFF5D46F5 : 0xFF564D75);
            canvas.drawText(labels[i], cellCenterX(i), baseline, textPaint);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        drawTrackAndLabels(canvas, h);

        float cy = h * 0.5f;
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) * 0.5f;

        float baseHalfW = cellWidth() * 0.485f;
        float baseHalfH = (trackRect.height() - 8f * density) * 0.5f;
        float halfW = baseHalfW * (lensScale + velStretch);
        float halfH = baseHalfH * (lensScale - velStretch * 0.28f);
        pillRect.set(lensX - halfW, cy - halfH, lensX + halfW, cy + halfH);
        float pillR = halfH;

        if (glassness > 0.02f) {
            shadowPaint.setAlpha(Math.round(34 * glassness));
            canvas.drawRoundRect(
                    pillRect.left, pillRect.top + 3.5f * density,
                    pillRect.right, pillRect.bottom + 6f * density,
                    pillR, pillR, shadowPaint);
        }

        float solidA = 1f - glassness;
        if (solidA > 0.01f) {
            shaderMatrix.setScale(Math.max(1f, pillRect.width()), Math.max(1f, pillRect.height()));
            shaderMatrix.postTranslate(pillRect.left, pillRect.top);
            solidPillGrad.setLocalMatrix(shaderMatrix);
            solidPillPaint.setAlpha(Math.round(solidA * 255f));
            canvas.drawRoundRect(pillRect, pillR, pillR, solidPillPaint);

            shaderMatrix.setScale(1f, Math.max(1f, pillRect.height() * 0.6f));
            shaderMatrix.postTranslate(0f, pillRect.top);
            solidPillTopGrad.setLocalMatrix(shaderMatrix);
            solidPillTopPaint.setAlpha(Math.round(solidA * 255f));
            canvas.drawRoundRect(pillRect, pillR, pillR, solidPillTopPaint);

            textPaint.setColor(0xFFFFFFFF);
            textPaint.setAlpha(Math.round(solidA * 255f));
            canvas.save();
            canvas.clipRect(pillRect);
            canvas.drawText(labels[selectedIndex], cellCenterX(selectedIndex), baseline, textPaint);
            canvas.restore();
            textPaint.setAlpha(255);
        }

        if (glassness > 0.01f) {
            if (Build.VERSION.SDK_INT >= 33 && gpu != null && canvas.isHardwareAccelerated()) {
                if (contentDirty) {
                    gpu.record(this, w, h);
                    contentDirty = false;
                }
                gpu.drawLens(canvas, lensX, cy, halfW, halfH, pillR, glassness, density, pillRect);
            } else {
                fallbackGlassPaint.setAlpha(Math.round(glassness * 72f));
                canvas.drawRoundRect(pillRect, pillR, pillR, fallbackGlassPaint);
                shaderMatrix.setTranslate(lensX, cy);
                fallbackSweepGrad.setLocalMatrix(shaderMatrix);
                fallbackRimPaint.setAlpha(Math.round(glassness * 255f));
                canvas.drawRoundRect(pillRect, pillR, pillR, fallbackRimPaint);
            }
        }
    }
}
