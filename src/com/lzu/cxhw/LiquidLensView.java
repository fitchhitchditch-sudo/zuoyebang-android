package com.lzu.cxhw;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.util.AttributeSet;
import android.view.View;

/**
 * iOS 26 交互式液态玻璃滑钮（对照用户参考视频）：
 * - 静止态（glassness = 0）：鲜艳紫粉渐变胶囊，文字为白色；
 * - 拖动/滑动态（glassness = 1）：瞬间化为高通透「透明凸面液态玻璃透镜」——中心晶莹透明、边缘折射出亮白高光与蓝紫粉色散光环；
 * - 松手停下后：以 iOS 26 流体弹簧落位，并柔和还原为鲜艳紫粉原色。
 */
public class LiquidLensView extends View {

    private final Paint solidPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint solidTopPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glassBodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glassInnerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glassRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glassSpecPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float glassness = 0f; // 0 = 原色紫粉胶囊，1 = 透明液态玻璃透镜
    private ValueAnimator glassAnim;
    private int lastW;
    private int lastH;
    private final float density;

    public LiquidLensView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    public LiquidLensView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    public LiquidLensView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    private void init() {
        glassRimPaint.setStyle(Paint.Style.STROKE);
        glassRimPaint.setStrokeWidth(1.8f * density);
        glassSpecPaint.setStyle(Paint.Style.STROKE);
        glassSpecPaint.setStrokeWidth(1.1f * density);
        glassInnerPaint.setStyle(Paint.Style.STROKE);
        glassInnerPaint.setStrokeWidth(3.2f * density);
    }

    public float getGlassness() {
        return glassness;
    }

    public void setGlassnessImmediate(float g) {
        if (glassAnim != null) {
            glassAnim.cancel();
        }
        glassness = Math.max(0f, Math.min(1f, g));
        invalidate();
    }

    public void animateGlassness(float target, long durationMs) {
        if (glassAnim != null) {
            glassAnim.cancel();
        }
        final float start = glassness;
        if (Math.abs(target - start) < 0.01f) {
            glassness = target;
            invalidate();
            return;
        }
        glassAnim = ValueAnimator.ofFloat(start, target);
        glassAnim.setDuration(durationMs);
        glassAnim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f));
        glassAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                glassness = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        glassAnim.start();
    }

    private void rebuildShaders(int w, int h) {
        lastW = w;
        lastH = h;
        // 原色紫粉渐变
        solidPaint.setShader(new LinearGradient(
                0f, 0f, w, h,
                new int[]{0xFFFF88B8, 0xFFB584FF, 0xFF7563F8},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP));
        solidTopPaint.setShader(new LinearGradient(
                0f, 0f, 0f, h * 0.65f,
                new int[]{0x59FFFFFF, 0x00FFFFFF},
                null,
                Shader.TileMode.CLAMP));

        // 透明玻璃透镜本体（中心通透、边缘微雾折射）
        glassBodyPaint.setShader(new RadialGradient(
                w * 0.5f, h * 0.5f, Math.max(w, h) * 0.62f,
                new int[]{0x18FFFFFF, 0x30FFFFFF, 0x6EFFFFFF},
                new float[]{0f, 0.62f, 1f},
                Shader.TileMode.CLAMP));

        // 内部柔和折射厚边（立体玻璃厚度感）
        glassInnerPaint.setShader(new LinearGradient(
                0f, 0f, 0f, h,
                new int[]{0x88FFFFFF, 0x18B8D8FF, 0x66FFFFFF},
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP));

        // 玻璃透镜外圈色散边缘：亮白高光 -> 冰川蓝 -> 幻彩紫 -> 樱花粉 -> 亮白
        glassRimPaint.setShader(new SweepGradient(
                w * 0.5f, h * 0.5f,
                new int[]{
                        0xF2FFFFFF,
                        0xCC5CE2FF,
                        0xCC9D7AFF,
                        0xCCFF78C2,
                        0xD9FFFFFF,
                        0xBB74B8FF,
                        0xF2FFFFFF
                },
                new float[]{0f, 0.16f, 0.34f, 0.50f, 0.68f, 0.84f, 1f}));

        // 顶部镜面锐利高光边
        glassSpecPaint.setShader(new LinearGradient(
                0f, 0f, 0f, h,
                new int[]{0xFAFFFFFF, 0x22FFFFFF, 0xB8FFFFFF},
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w != lastW || h != lastH) {
            rebuildShaders(w, h);
        }
        float r = h * 0.5f;
        float solidA = 1f - glassness;

        // 1. 静止态：鲜艳紫粉胶囊
        if (solidA > 0.01f) {
            rect.set(0f, 0f, w, h);
            solidPaint.setAlpha(Math.round(solidA * 245f));
            canvas.drawRoundRect(rect, r, r, solidPaint);
            solidTopPaint.setAlpha(Math.round(solidA * 255f));
            canvas.drawRoundRect(rect, r, r, solidTopPaint);
        }

        // 2. 移动态：高通透液态玻璃透镜 + 立体厚边 + 边缘色散
        if (glassness > 0.01f) {
            rect.set(0f, 0f, w, h);
            glassBodyPaint.setAlpha(Math.round(glassness * 255f));
            canvas.drawRoundRect(rect, r, r, glassBodyPaint);

            float in = 2.0f * density;
            rect.set(in, in, w - in, h - in);
            glassInnerPaint.setAlpha(Math.round(glassness * 235f));
            canvas.drawRoundRect(rect, Math.max(0f, r - in), Math.max(0f, r - in), glassInnerPaint);

            float half = 0.9f * density;
            rect.set(half, half, w - half, h - half);
            glassRimPaint.setAlpha(Math.round(glassness * 255f));
            canvas.drawRoundRect(rect, r, r, glassRimPaint);

            glassSpecPaint.setAlpha(Math.round(glassness * 255f));
            canvas.drawRoundRect(rect, r, r, glassSpecPaint);
        }
    }
}
