package com.lzu.cxhw;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.TextView;

/**
 * 彩色液态玻璃主按钮（用于底部「⚡ 立即同步」，v2.13 GPU RenderNode + RenderEffect 1:1 链式毛玻璃）：
 * - 直接复用父级 LiquidDockLayout 的 rawNode 展示列表，经 20dp 高斯模糊后送入 SHADER_TINTED_BUTTON；
 * - 零 CPU 纹理拷贝与像素循环，仅在背景版本变化时重录展示列表、仅在 pressFactor 变化时更新着色素；
 * - 按下时通透度与边缘折射增强并优雅微缩，松手以 520ms iOS 26 Q 弹弹簧果冻回弹 + 单次清脆震动。
 */
public class LiquidButton extends TextView {

    private static final class GpuBtn {
        final RenderNode glassNode = new RenderNode("btnGlass");
        final RuntimeShader shader = new RuntimeShader(LiquidOptics.SHADER_TINTED_BUTTON);
        int seenVersion = -1;
        int lastLeft = Integer.MIN_VALUE;
        int lastTop = Integer.MIN_VALUE;
        float appliedPress = -1f;

        void resetSize(int w, int h) {
            glassNode.setPosition(0, 0, w, h);
            seenVersion = -1;
            appliedPress = -1f;
        }

        void draw(Canvas canvas, Object blurredObj, int version, int left, int top,
                  int w, int h, float press, float density) {
            RenderNode blurredNode = (RenderNode) blurredObj;
            if (version != seenVersion || left != lastLeft || top != lastTop) {
                RecordingCanvas brc = glassNode.beginRecording(w, h);
                brc.translate(-left, -top);
                brc.drawRenderNode(blurredNode);
                glassNode.endRecording();
                seenVersion = version;
                lastLeft = left;
                lastTop = top;
            }
            if (Math.abs(press - appliedPress) > 0.001f) {
                shader.setFloatUniform("size", (float) w, (float) h);
                shader.setFloatUniform("press", press);
                shader.setFloatUniform("density", density);
                glassNode.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "backdrop"));
                appliedPress = press;
            }
            canvas.drawRenderNode(glassNode);
        }
    }

    private final float density;
    private final Paint fallbackBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private GpuBtn gpu;
    private float pressFactor = 0f;
    private ValueAnimator pressAnim;

    public LiquidButton(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    public LiquidButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    public LiquidButton(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    private void init() {
        setBackground(null);
        setStateListAnimator(null);
        setClickable(true);
        setHapticFeedbackEnabled(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                int w = v.getWidth();
                int h = v.getHeight();
                if (w > 0 && h > 0) {
                    outline.setRoundRect(0, 0, w, h, h * 0.5f);
                }
            }
        });
        setClipToOutline(true);

        fallbackRim.setStyle(Paint.Style.STROKE);
        fallbackRim.setStrokeWidth(1.3f * density);
        fallbackRim.setColor(0x99FFFFFF);

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                gpu = new GpuBtn();
            } catch (Throwable t) {
                Logx.w("LiquidButton AGSL failed: " + t);
                gpu = null;
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && gpu != null) {
            gpu.resetSize(w, h);
        }
    }

    private void animPress(float target, long dur) {
        if (pressAnim != null) {
            pressAnim.cancel();
        }
        pressAnim = ValueAnimator.ofFloat(pressFactor, target);
        pressAnim.setDuration(dur);
        pressAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                pressFactor = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        pressAnim.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            LiquidBackdropView.notifyInteraction(200L);
            animPress(1f, 120L);
            if (!Glass.motionOff(getContext())) {
                animate().cancel();
                setLayerType(LAYER_TYPE_HARDWARE, null);
                animate().scaleX(0.94f).scaleY(0.94f)
                        .setDuration(120L)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator(1.7f))
                        .setListener(null)
                        .start();
            }
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            if (act == MotionEvent.ACTION_UP) {
                try {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                            HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                } catch (Throwable ignored) {
                }
            }
            animPress(0f, 320L);
            if (!Glass.motionOff(getContext())) {
                animate().cancel();
                animate().scaleX(1f).scaleY(1f)
                        .setDuration(520L)
                        .setInterpolator(LiquidOptics.IOS_BOUNCY_SPRING)
                        .setListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                setScaleX(1f);
                                setScaleY(1f);
                                setLayerType(LAYER_TYPE_NONE, null);
                            }

                            @Override
                            public void onAnimationCancel(Animator animation) {
                                setLayerType(LAYER_TYPE_NONE, null);
                            }
                        })
                        .start();
            }
        }
        return super.onTouchEvent(ev);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            super.onDraw(canvas);
            return;
        }
        LiquidDockLayout dock = (getParent() instanceof LiquidDockLayout) ? (LiquidDockLayout) getParent() : null;
        Object blurredNode = dock != null ? dock.getBlurredRenderNode() : null;
        if (Build.VERSION.SDK_INT >= 33 && gpu != null && dock != null && blurredNode != null && canvas.isHardwareAccelerated()) {
            gpu.draw(canvas, blurredNode, dock.getBackdropVersion(), getLeft(), getTop(), w, h, pressFactor, density);
        } else {
            float r = h * 0.5f;
            rect.set(0f, 0f, w, h);
            fallbackBg.setShader(new LinearGradient(0f, 0f, w, h,
                    0xE6FF84B8, 0xE67462FA, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, r, r, fallbackBg);
            float half = 0.65f * density;
            rect.inset(half, half);
            canvas.drawRoundRect(rect, r, r, fallbackRim);
        }
        super.onDraw(canvas);
    }
}
