package com.lzu.cxhw;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.View;

/**
 * Gemini 风格无感流动极光背景（v2.13 1-Pass AGSL 零过绘）：
 * - Android 13+：单 Pass AGSL 片元着色器直接计算底色渐变 + 5 团柔光极光混合（1x 像素写入，零纹理读取，零过绘）；
 * - Android 8~12 兜底：预烘焙 5 张 128x128 柔光离屏纹理，onDraw 全程零堆分配；
 * - Choreographer + 单调递增物理时间 t（永不归零、永不循环跳变），彻底无感流转。
 */
public class LiquidBackdropView extends View {

    private static final int ORB_TEX = 128;

    private static final String SHADER_AURORA =
            "uniform float2 size;\n" +
            "uniform float4 orb0;\n" +
            "uniform float4 orb1;\n" +
            "uniform float4 orb2;\n" +
            "uniform float4 orb3;\n" +
            "uniform float4 orb4;\n" +
            "\n" +
            "half3 blendOrb(half3 base, float2 coord, float4 orb, half3 col) {\n" +
            "    float2 d = (coord - orb.xy) * orb.z;\n" +
            "    float u = max(0.0, 1.0 - dot(d, d));\n" +
            "    float f = u * u * u;\n" +
            "    return mix(base, col, half(f * orb.w));\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 dir = float2(size.x * 0.55, size.y);\n" +
            "    float lenSq = max(dot(dir, dir), 1.0);\n" +
            "    float g = clamp(dot(coord, dir) / lenSq, 0.0, 1.0);\n" +
            "    half3 c0 = half3(0.9529, 0.9412, 1.0000);\n" + // #F3F0FF
            "    half3 c1 = half3(1.0000, 0.9490, 0.9804);\n" + // #FFF2FA
            "    half3 c2 = half3(0.9255, 0.9608, 1.0000);\n" + // #ECF5FF
            "    half3 rgb = g < 0.5\n" +
            "        ? mix(c0, c1, half(g * 2.0))\n" +
            "        : mix(c1, c2, half((g - 0.5) * 2.0));\n" +
            "    rgb = blendOrb(rgb, coord, orb0, half3(0.4157, 0.6510, 1.0000));\n" + // #6AA6FF
            "    rgb = blendOrb(rgb, coord, orb1, half3(0.6627, 0.4706, 1.0000));\n" + // #A978FF
            "    rgb = blendOrb(rgb, coord, orb2, half3(1.0000, 0.4784, 0.7216));\n" + // #FF7AB8
            "    rgb = blendOrb(rgb, coord, orb3, half3(0.3608, 0.9020, 0.9608));\n" + // #5CE6F5
            "    rgb = blendOrb(rgb, coord, orb4, half3(1.0000, 0.7137, 0.5216));\n" + // #FFB685
            "    return half4(rgb, half(1.0));\n" +
            "}\n";

    private static final class GpuAurora {
        final RuntimeShader shader = new RuntimeShader(SHADER_AURORA);
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shaderPaint = new Paint();
    private final RectF dst = new RectF();

    private GpuAurora gpu;
    private static Bitmap[] orbBitmaps;
    private LinearGradient baseGrad;
    private int lastW;
    private int lastH;

    private static final long GLOBAL_T0_NANOS = System.nanoTime();
    private static volatile long busyUntilNanos = 0L;
    private double timeSec = 0.0;
    private long lastDrawNanos = 0L;
    private float scrollParallax = 0f;
    private boolean running = false;

    /** 滑动、拖滑钮或按压交互期间适当降频极光全屏重绘，释放全部 120fps 合成带宽给前景动效。 */
    public static void notifyInteraction(long durationMs) {
        long until = System.nanoTime() + durationMs * 1_000_000L;
        if (until > busyUntilNanos) {
            busyUntilNanos = until;
        }
    }

    private static final float[] ORB_BASE_ALPHA = {0.80f, 0.80f, 0.77f, 0.73f, 0.70f};
    private static final int[][] PALETTE = {
            {0xCC6AA6FF, 0x626AA6FF, 0x006AA6FF}, // Gemini 宝石蓝
            {0xCCA978FF, 0x62A978FF, 0x00A978FF}, // Gemini 幻彩紫
            {0xC4FF7AB8, 0x5AFF7AB8, 0x00FF7AB8}, // 樱花洋粉
            {0xBA5CE6F5, 0x525CE6F5, 0x005CE6F5}, // 冰川青光
            {0xB2FFB685, 0x4CFFB685, 0x00FFB685}  // 晨曦暖桃
    };

    private final Choreographer.FrameCallback frameCb = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) {
                return;
            }
            long minStep = (frameTimeNanos < busyUntilNanos) ? 66_000_000L : 38_000_000L;
            if (lastDrawNanos == 0L || frameTimeNanos - lastDrawNanos >= minStep) {
                lastDrawNanos = frameTimeNanos;
                timeSec = (frameTimeNanos - GLOBAL_T0_NANOS) * 1e-9;
                invalidate();
            }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    public LiquidBackdropView(Context context) {
        super(context);
        initRenderer();
    }

    public LiquidBackdropView(Context context, AttributeSet attrs) {
        super(context, attrs);
        initRenderer();
    }

    public LiquidBackdropView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        initRenderer();
    }

    private void initRenderer() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                gpu = new GpuAurora();
                shaderPaint.setShader(gpu.shader);
            } catch (Throwable t) {
                Logx.w("aurora AGSL init failed: " + t);
                gpu = null;
            }
        }
        if (gpu == null) {
            ensureBitmaps();
        }
    }

    private static void ensureBitmaps() {
        if (orbBitmaps != null) {
            return;
        }
        orbBitmaps = new Bitmap[PALETTE.length];
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float c = ORB_TEX * 0.5f;
        for (int i = 0; i < PALETTE.length; i++) {
            Bitmap bm = Bitmap.createBitmap(ORB_TEX, ORB_TEX, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(bm);
            p.setShader(new RadialGradient(
                    c, c, c,
                    PALETTE[i],
                    new float[]{0f, 0.45f, 1f},
                    Shader.TileMode.CLAMP));
            cv.drawCircle(c, c, c, p);
            orbBitmaps[i] = bm;
        }
    }

    public void setScrollOffset(int scrollY) {
        float target = Math.max(-220f, Math.min(220f, scrollY * 0.12f));
        if (Math.abs(target - scrollParallax) > 0.5f) {
            scrollParallax = target;
            if (!running) {
                invalidate();
            }
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        timeSec = (System.nanoTime() - GLOBAL_T0_NANOS) * 1e-9;
        lastDrawNanos = 0L;
        if (Glass.motionOff(getContext())) {
            return;
        }
        if (!running) {
            running = true;
            Choreographer.getInstance().postFrameCallback(frameCb);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        running = false;
        Choreographer.getInstance().removeFrameCallback(frameCb);
    }

    private static float clampAlpha(float alpha) {
        return Math.max(40f / 255f, Math.min(1f, alpha));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        double t = timeSec;
        float m = Math.min(w, h);

        float x0 = w * (0.24f + 0.24f * (float) Math.sin(t * 0.31));
        float y0 = h * (0.14f + 0.10f * (float) Math.cos(t * 0.23)) - scrollParallax * 0.55f;
        float r0 = m * (0.86f + 0.12f * (float) Math.sin(t * 0.37));
        float a0 = clampAlpha(0.76f + 0.18f * (float) Math.sin(t * 0.29 + 0.4));

        float x1 = w * (0.78f + 0.22f * (float) Math.cos(t * 0.27 + 0.9));
        float y1 = h * (0.24f + 0.12f * (float) Math.sin(t * 0.33 + 0.5)) - scrollParallax * 0.80f;
        float r1 = m * (0.88f + 0.12f * (float) Math.cos(t * 0.35));
        float a1 = clampAlpha(0.78f + 0.18f * (float) Math.cos(t * 0.26 + 1.2));

        float x2 = w * (0.24f + 0.25f * (float) Math.cos(t * 0.25 + 2.1));
        float y2 = h * (0.56f + 0.14f * (float) Math.sin(t * 0.29 + 1.7)) - scrollParallax * 0.45f;
        float r2 = m * (0.84f + 0.14f * (float) Math.sin(t * 0.31 + 2.0));
        float a2 = clampAlpha(0.72f + 0.20f * (float) Math.sin(t * 0.34 + 2.6));

        float x3 = w * (0.76f + 0.22f * (float) Math.sin(t * 0.34 + 3.2));
        float y3 = h * (0.74f + 0.12f * (float) Math.cos(t * 0.28 + 2.5)) - scrollParallax * 0.65f;
        float r3 = m * (0.82f + 0.12f * (float) Math.cos(t * 0.39 + 1.1));
        float a3 = clampAlpha(0.68f + 0.22f * (float) Math.cos(t * 0.30 + 3.1));

        float x4 = w * (0.50f + 0.26f * (float) Math.sin(t * 0.22 + 4.4));
        float y4 = h * (0.90f + 0.08f * (float) Math.cos(t * 0.36 + 0.8)) - scrollParallax * 0.35f;
        float r4 = m * (0.78f + 0.12f * (float) Math.sin(t * 0.41 + 3.8));
        float a4 = clampAlpha(0.64f + 0.22f * (float) Math.sin(t * 0.28 + 4.2));

        if (Build.VERSION.SDK_INT >= 33 && gpu != null && canvas.isHardwareAccelerated()) {
            gpu.shader.setFloatUniform("size", (float) w, (float) h);
            gpu.shader.setFloatUniform("orb0", x0, y0, 1f / Math.max(1f, r0), ORB_BASE_ALPHA[0] * a0);
            gpu.shader.setFloatUniform("orb1", x1, y1, 1f / Math.max(1f, r1), ORB_BASE_ALPHA[1] * a1);
            gpu.shader.setFloatUniform("orb2", x2, y2, 1f / Math.max(1f, r2), ORB_BASE_ALPHA[2] * a2);
            gpu.shader.setFloatUniform("orb3", x3, y3, 1f / Math.max(1f, r3), ORB_BASE_ALPHA[3] * a3);
            gpu.shader.setFloatUniform("orb4", x4, y4, 1f / Math.max(1f, r4), ORB_BASE_ALPHA[4] * a4);
            canvas.drawRect(0f, 0f, w, h, shaderPaint);
            return;
        }

        if (baseGrad == null || w != lastW || h != lastH) {
            lastW = w;
            lastH = h;
            baseGrad = new LinearGradient(
                    0f, 0f, w * 0.55f, h,
                    new int[]{0xFFF3F0FF, 0xFFFFF2FA, 0xFFECF5FF},
                    new float[]{0f, 0.50f, 1f},
                    Shader.TileMode.CLAMP);
            bgPaint.setShader(baseGrad);
        }
        canvas.drawRect(0f, 0f, w, h, bgPaint);

        if (orbBitmaps == null) {
            ensureBitmaps();
        }
        drawOrb(canvas, 0, x0, y0, r0, a0);
        drawOrb(canvas, 1, x1, y1, r1, a1);
        drawOrb(canvas, 2, x2, y2, r2, a2);
        drawOrb(canvas, 3, x3, y3, r3, a3);
        drawOrb(canvas, 4, x4, y4, r4, a4);
    }

    private void drawOrb(Canvas canvas, int idx, float cx, float cy, float radius, float alpha) {
        int a = Math.max(40, Math.min(255, Math.round(alpha * 255f)));
        bmpPaint.setAlpha(a);
        dst.set(cx - radius, cy - radius, cx + radius, cy + radius);
        canvas.drawBitmap(orbBitmaps[idx], null, dst, bmpPaint);
    }
}
