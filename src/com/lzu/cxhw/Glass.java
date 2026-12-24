package com.lzu.cxhw;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.Interpolator;

/**
 * 优雅 Q 弹的 iOS 26 液态玻璃弹窗引擎（v2.10）：
 * - 使用 520ms IOS_BOUNCY_SPRING（约 7.5% 果冻过冲），从手指位置或中心灵动 Q 弹涌出；
 * - 动画期间启用 LAYER_TYPE_HARDWARE 硬件加速单层缩放，绝不卡顿；
 * - 挂载双角度镜面玻璃高光描边，视觉与 LiquidMenu 高度统一。
 */
public final class Glass {

    private static final float DIM = 0.22f;

    private Glass() {
    }

    public static void show(AlertDialog d) {
        pop(d, false, 0, 0, true);
    }

    public static void show(AlertDialog d, int rawX, int rawY) {
        pop(d, true, rawX, rawY, true);
    }

    public static void showPlain(AlertDialog d) {
        pop(d, false, 0, 0, false);
    }

    public static void showPlain(AlertDialog d, int rawX, int rawY) {
        pop(d, true, rawX, rawY, false);
    }

    public static void animateDialog(Dialog d) {
        try {
            Window w = d.getWindow();
            if (w != null) {
                w.setWindowAnimations(R.style.DlgAnim);
            }
        } catch (Throwable t) {
            Logx.w("animateDialog failed: " + t);
        }
    }

    private static void pop(final AlertDialog d, final boolean anchored,
                            final int rawX, final int rawY, final boolean applyGlassBg) {
        final Window w = d.getWindow();
        if (w == null) {
            d.show();
            return;
        }
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setDimAmount(DIM);
        w.setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT);
        w.setGravity(anchored ? (Gravity.TOP | Gravity.START) : Gravity.CENTER);
        w.setWindowAnimations(0);
        EdgeToEdge.enableHighRefreshRate(w);
        d.show();

        final View decor = w.getDecorView();
        View panel = decor;
        if (decor instanceof ViewGroup && ((ViewGroup) decor).getChildCount() > 0) {
            panel = ((ViewGroup) decor).getChildAt(0);
        }
        final View target = panel;
        if (applyGlassBg) {
            target.setBackgroundResource(R.drawable.bg_dialog_glass);
        }
        LiquidGlass.attach(target, 28f, false, null);
        target.setAlpha(0f);
        target.post(new Runnable() {
            @Override
            public void run() {
                if (anchored) {
                    placeNearFinger(w, target, rawX, rawY);
                }
                float pivotX = target.getWidth() / 2f;
                float pivotY = target.getHeight() / 2f;
                if (anchored) {
                    int[] loc = new int[2];
                    target.getLocationOnScreen(loc);
                    pivotX = clamp(rawX - loc[0], 0f, target.getWidth());
                    pivotY = clamp(rawY - loc[1], 0f, target.getHeight());
                }
                target.setPivotX(pivotX);
                target.setPivotY(pivotY);
                if (motionOff(d.getContext())) {
                    target.setAlpha(1f);
                    return;
                }
                target.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                target.setScaleX(0.36f);
                target.setScaleY(0.28f);
                target.setTranslationY(dp(d.getContext(), anchored ? 8f : 14f));
                target.setAlpha(0f);

                ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
                a.setDuration(520L);
                a.setInterpolator(LiquidOptics.IOS_BOUNCY_SPRING);
                final float startTy = target.getTranslationY();
                a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        float v = (Float) va.getAnimatedValue();
                        float sx = 0.36f + 0.64f * v;
                        float sy = 0.28f + 0.72f * v;
                        target.setScaleX(sx);
                        target.setScaleY(sy);
                        target.setTranslationY(startTy * (1f - v));
                        float alpha = va.getAnimatedFraction() * 3.6f;
                        target.setAlpha(alpha > 1f ? 1f : alpha);
                    }
                });
                a.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        target.setScaleX(1f);
                        target.setScaleY(1f);
                        target.setTranslationY(0f);
                        target.setAlpha(1f);
                        target.setLayerType(View.LAYER_TYPE_NONE, null);
                    }
                });
                a.start();
            }
        });
    }

    static boolean motionOff(android.content.Context c) {
        return !ValueAnimator.areAnimatorsEnabled();
    }

    private static void placeNearFinger(Window w, View target, int rawX, int rawY) {
        int pw = target.getWidth();
        int ph = target.getHeight();
        int sw = screenW(target.getContext());
        int sh = screenH(target.getContext());

        int x = rawX - pw / 2;
        int y = rawY - ph - dpi(target.getContext(), 10);
        if (y < dp(target.getContext(), 60)) {
            y = rawY + dpi(target.getContext(), 14);
        }
        x = (int) clamp(x, dp(target.getContext(), 12), sw - pw - dp(target.getContext(), 12));
        y = (int) clamp(y, dp(target.getContext(), 52), sh - ph - dp(target.getContext(), 36));

        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) w.getAttributes();
        lp.x = x;
        lp.y = y;
        w.setAttributes(lp);
    }

    private static int screenW(Context c) {
        return c.getResources().getDisplayMetrics().widthPixels;
    }

    private static int screenH(Context c) {
        return c.getResources().getDisplayMetrics().heightPixels;
    }

    private static float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    private static int dpi(Context c, float v) {
        return Math.round(dp(c, v));
    }

    private static float clamp(float v, float lo, float hi) {
        if (hi < lo) {
            return lo;
        }
        if (v < lo) {
            return lo;
        }
        if (v > hi) {
            return hi;
        }
        return v;
    }

    static final class SpringEase implements Interpolator {
        private static final double ALPHA = 12.01;
        private static final double WD = 7.13;
        private static final double RATIO = 1.69;

        @Override
        public float getInterpolation(float t) {
            if (t <= 0f) {
                return 0f;
            }
            if (t >= 1f) {
                return 1f;
            }
            return (float) (1.0 - Math.exp(-ALPHA * t)
                    * (Math.cos(WD * t) + RATIO * Math.sin(WD * t)));
        }
    }
}
