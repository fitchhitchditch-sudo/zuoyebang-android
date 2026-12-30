package com.lzu.cxhw;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.os.Build;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Gemini 风格单 Pass AGSL 无感流动极光背景（Iter 3 / Check #1 精修）：
 * - 完整生命周期门控（不含 windowFocused，避免系统通知横幅/浮层冻结滚动折射）
 * - 自适应 60/30fps + notifyInteraction() 保障 overscroll 期间保持 60fps
 * - getGlobalVisibleRect 剔除屏外玻璃卡片 + orbsDirty 去重计算
 */
public class WatchAuroraView extends View {

    private static final String SHADER_AURORA =
            "uniform float2 size;\n" +
            "uniform float4 orb0;\n" +
            "uniform float4 orb1;\n" +
            "uniform float4 orb2;\n" +
            "uniform float4 orb3;\n" +
            "uniform float4 orb4;\n" +
            "half3 blendOrb(half3 base, float2 coord, float4 orb, half3 col) {\n" +
            "    float2 d = (coord - orb.xy) * orb.z;\n" +
            "    float u = max(0.0, 1.0 - dot(d, d));\n" +
            "    float f = u * u * u;\n" +
            "    return mix(base, col, half(f * orb.w));\n" +
            "}\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 dir = float2(size.x * 0.5, size.y);\n" +
            "    float g = clamp(dot(coord, dir) / max(dot(dir, dir), 1.0), 0.0, 1.0);\n" +
            "    half3 c0 = half3(0.945, 0.925, 1.000);\n" +
            "    half3 c1 = half3(0.996, 0.940, 0.980);\n" +
            "    half3 c2 = half3(0.910, 0.955, 1.000);\n" +
            "    half3 rgb = g < 0.5 ? mix(c0, c1, half(g * 2.0)) : mix(c1, c2, half((g - 0.5) * 2.0));\n" +
            "    rgb = blendOrb(rgb, coord, orb0, half3(0.4157, 0.6510, 1.0000));\n" +
            "    rgb = blendOrb(rgb, coord, orb1, half3(0.6627, 0.4706, 1.0000));\n" +
            "    rgb = blendOrb(rgb, coord, orb2, half3(1.0000, 0.4784, 0.7216));\n" +
            "    rgb = blendOrb(rgb, coord, orb3, half3(0.3608, 0.9020, 0.9608));\n" +
            "    rgb = blendOrb(rgb, coord, orb4, half3(1.0000, 0.7137, 0.5216));\n" +
            "    return half4(rgb, half(1.0));\n" +
            "}\n";

    private static final long T0 = System.nanoTime();
    private RuntimeShader shader;
    private final Paint paint = new Paint();

    private double timeSec = 0.0;
    private float targetParallax = 0f;
    private float scrollParallax = 0f;
    private long lastScrollAtMs = 0L;
    private long lastFrameNanos = 0L;
    private long lastDrawNanos = 0L;

    private boolean windowVisible = false;
    private boolean viewVisible = true;
    private boolean externallyPaused = false;
    private boolean ambientMode = false;
    private boolean running = false;
    private boolean orbsDirty = true;

    private final float[] orbState = new float[20];
    private int lastW = 0;
    private int lastH = 0;
    private final Rect visRect = new Rect();
    private final List<WeakReference<View>> glassViews = new ArrayList<WeakReference<View>>();

    private final Choreographer.FrameCallback cb = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) { return; }
            float dt;
            if (lastFrameNanos == 0L) {
                dt = 0.016f;
            } else {
                dt = (frameTimeNanos - lastFrameNanos) * 1e-9f;
                if (dt < 0.004f) { dt = 0.004f; }
                if (dt > 0.050f) { dt = 0.050f; }
            }
            lastFrameNanos = frameTimeNanos;

            long nowMs = SystemClock.uptimeMillis();
            boolean scrollingActive = (nowMs - lastScrollAtMs < 500L)
                    || (Math.abs(targetParallax - scrollParallax) > 0.25f);

            float drawDt = lastDrawNanos == 0L ? dt : Math.min(0.08f, Math.max(0.004f, (frameTimeNanos - lastDrawNanos) * 1e-9f));
            lastDrawNanos = frameTimeNanos;
            timeSec = (frameTimeNanos - T0) * 1e-9;
            float alpha = 1f - (float) Math.exp(-12f * drawDt);
            scrollParallax += (targetParallax - scrollParallax) * alpha;
            orbsDirty = true;
            if (lastW > 0 && lastH > 0) {
                computeOrbs(lastW, lastH, timeSec, scrollParallax);
            }
            invalidate();
            notifyGlassViews();

            if (scrollingActive) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                Choreographer.getInstance().postFrameCallbackDelayed(this, 50L);
            }
        }
    };

    public WatchAuroraView(Context ctx) { super(ctx); init(); }
    public WatchAuroraView(Context ctx, AttributeSet attrs) { super(ctx, attrs); init(); }

    private void init() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                shader = new RuntimeShader(SHADER_AURORA);
                paint.setShader(shader);
            } catch (Throwable ignored) {
                shader = null;
            }
        }
        timeSec = (System.nanoTime() - T0) * 1e-9;
    }

    public void notifyInteraction() {
        long now = SystemClock.uptimeMillis();
        boolean wasIdle = (now - lastScrollAtMs >= 500L);
        lastScrollAtMs = now;
        if (wasIdle && running) {
            Choreographer.getInstance().removeFrameCallback(cb);
            Choreographer.getInstance().postFrameCallback(cb);
        }
    }

    public void setScrollOffset(int scrollY) {
        targetParallax = Math.max(-90f, Math.min(90f, scrollY * 0.14f));
        lastScrollAtMs = SystemClock.uptimeMillis();
        if (!running) {
            scrollParallax = targetParallax;
            orbsDirty = true;
            if (lastW > 0 && lastH > 0) {
                computeOrbs(lastW, lastH, timeSec, scrollParallax);
            }
            invalidate();
            notifyGlassViews();
        }
    }

    public void setPaused(boolean paused) {
        this.externallyPaused = paused;
        updateLoopState();
    }

    public void setAmbientMode(boolean ambient) {
        this.ambientMode = ambient;
        updateLoopState();
        invalidate();
    }

    public void registerGlassView(View v) {
        if (v == null) { return; }
        for (int i = glassViews.size() - 1; i >= 0; i--) {
            View existing = glassViews.get(i).get();
            if (existing == null) {
                glassViews.remove(i);
            } else if (existing == v) {
                return;
            }
        }
        glassViews.add(new WeakReference<View>(v));
    }

    public void unregisterGlassView(View v) {
        for (int i = glassViews.size() - 1; i >= 0; i--) {
            View existing = glassViews.get(i).get();
            if (existing == null || existing == v) {
                glassViews.remove(i);
            }
        }
    }

    private void notifyGlassViews() {
        for (int i = glassViews.size() - 1; i >= 0; i--) {
            View v = glassViews.get(i).get();
            if (v == null) {
                glassViews.remove(i);
            } else if (v.isAttachedToWindow() && v.getVisibility() == VISIBLE
                    && v.getAlpha() > 0.01f && v.getGlobalVisibleRect(visRect)) {
                v.invalidate();
            }
        }
    }

    public boolean fillOrbs(float[] out20, int[] outSize2) {
        if ((lastW <= 0 || lastH <= 0) && getWidth() > 0 && getHeight() > 0) {
            lastW = getWidth();
            lastH = getHeight();
            orbsDirty = true;
        }
        if (lastW <= 0 || lastH <= 0 || out20 == null || out20.length < 20 || outSize2 == null || outSize2.length < 2) {
            return false;
        }
        if (orbsDirty) {
            computeOrbs(lastW, lastH, timeSec, scrollParallax);
        }
        System.arraycopy(orbState, 0, out20, 0, 20);
        outSize2[0] = lastW;
        outSize2[1] = lastH;
        return true;
    }

    private void computeOrbs(int w, int h, double t, float parallax) {
        float minDim = Math.min(w, h);
        orbState[0]  = w * (0.20f + 0.25f * (float) Math.sin(t * 0.42));
        orbState[1]  = h * (0.18f + 0.16f * (float) Math.cos(t * 0.31)) - parallax;
        orbState[2]  = 1.0f / (minDim * 0.78f);
        orbState[3]  = 0.80f;

        orbState[4]  = w * (0.80f + 0.20f * (float) Math.cos(t * 0.36 + 1.2));
        orbState[5]  = h * (0.30f + 0.20f * (float) Math.sin(t * 0.29 + 0.6)) - parallax * 0.7f;
        orbState[6]  = 1.0f / (minDim * 0.76f);
        orbState[7]  = 0.78f;

        orbState[8]  = w * (0.50f + 0.32f * (float) Math.sin(t * 0.33 + 2.4));
        orbState[9]  = h * (0.72f + 0.18f * (float) Math.cos(t * 0.27 + 1.8)) - parallax * 0.5f;
        orbState[10] = 1.0f / (minDim * 0.82f);
        orbState[11] = 0.74f;

        orbState[12] = w * (0.18f + 0.22f * (float) Math.cos(t * 0.40 + 3.1));
        orbState[13] = h * (0.80f + 0.14f * (float) Math.sin(t * 0.35 + 2.0));
        orbState[14] = 1.0f / (minDim * 0.72f);
        orbState[15] = 0.68f;

        orbState[16] = w * (0.84f + 0.14f * (float) Math.sin(t * 0.28 + 4.3));
        orbState[17] = h * (0.64f + 0.20f * (float) Math.cos(t * 0.33 + 3.5));
        orbState[18] = 1.0f / (minDim * 0.70f);
        orbState[19] = 0.65f;
        orbsDirty = false;
    }

    private void updateLoopState() {
        boolean shouldRun = isAttachedToWindow()
                && windowVisible
                && viewVisible
                && !externallyPaused
                && !ambientMode
                && shader != null;
        if (shouldRun && !running) {
            running = true;
            lastFrameNanos = 0L;
            lastDrawNanos = 0L;
            Choreographer.getInstance().postFrameCallback(cb);
        } else if (!shouldRun && running) {
            running = false;
            Choreographer.getInstance().removeFrameCallback(cb);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        lastW = w;
        lastH = h;
        orbsDirty = true;
        if (w > 0 && h > 0) {
            computeOrbs(w, h, timeSec, scrollParallax);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        windowVisible = (getWindowVisibility() == VISIBLE);
        viewVisible = (getVisibility() == VISIBLE);
        updateLoopState();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        windowVisible = (visibility == VISIBLE);
        updateLoopState();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        viewVisible = isVisible;
        updateLoopState();
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        Choreographer.getInstance().removeFrameCallback(cb);
        glassViews.clear();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) { return; }
        if (ambientMode) {
            canvas.drawColor(0xFF000000);
            return;
        }
        if (shader == null || Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated()) {
            canvas.drawColor(0xFFF3EEFF);
            return;
        }
        if (lastW != w || lastH != h || orbsDirty) {
            lastW = w;
            lastH = h;
            computeOrbs(w, h, timeSec, scrollParallax);
        }
        shader.setFloatUniform("size", (float) w, (float) h);
        shader.setFloatUniform("orb0", orbState[0],  orbState[1],  orbState[2],  orbState[3]);
        shader.setFloatUniform("orb1", orbState[4],  orbState[5],  orbState[6],  orbState[7]);
        shader.setFloatUniform("orb2", orbState[8],  orbState[9],  orbState[10], orbState[11]);
        shader.setFloatUniform("orb3", orbState[12], orbState[13], orbState[14], orbState[15]);
        shader.setFloatUniform("orb4", orbState[16], orbState[17], orbState[18], orbState[19]);
        canvas.drawRect(0f, 0f, w, h, paint);
    }
}