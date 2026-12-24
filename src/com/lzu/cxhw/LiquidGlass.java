package com.lzu.cxhw;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.Interpolator;

/**
 * 精致 iOS 26 液态玻璃卡片交互引擎（v2.10）：
 * 1. 借鉴 Kyant0 Highlight.kt：去掉廉价的彩虹霓虹边框，改用真实玻璃的双角度镜面切边高光
 *    （左上 -45° 锐利亮白高光 + 右下 +135° 柔和次反光 + 极微弱冰青/粉紫光学折射），精致克制；
 * 2. 舒缓 Q 弹的 iOS 26 回弹弹簧（520ms IOS_BOUNCY_SPRING），按压紧实、松手果冻般优雅回弹；
 * 3. 自动为装饰性大卡开启 setClickable(true)，彻底杜绝按下后弹不回来。
 */
public final class LiquidGlass {

    private LiquidGlass() {
    }

    public static final Interpolator FLUID_SPRING = LiquidOptics.IOS_BOUNCY_SPRING;

    public static void attach(final View target, final float cornerDp, final TouchCallback cb) {
        attach(target, cornerDp, true, cb);
    }

    public static void attach(final View target, final float cornerDp, final boolean pressScale, final TouchCallback cb) {
        if (target == null) {
            return;
        }
        final float density = target.getResources().getDisplayMetrics().density;
        final SpecularRimOverlay overlay = new SpecularRimOverlay(cornerDp * density, density);
        target.getOverlay().add(overlay);
        target.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                                       int ol, int ot, int or, int ob) {
                overlay.setBounds(0, 0, r - l, b - t);
            }
        });
        if (!pressScale && cb == null) {
            return;
        }
        if (pressScale && !target.isClickable() && !target.isLongClickable()) {
            target.setClickable(true);
        }
        final Runnable rebound = new Runnable() {
            @Override
            public void run() {
                overlay.fadeOut();
                if (!pressScale) {
                    return;
                }
                if (Glass.motionOff(target.getContext())) {
                    target.setScaleX(1f);
                    target.setScaleY(1f);
                    target.setLayerType(View.LAYER_TYPE_NONE, null);
                    return;
                }
                target.animate().cancel();
                target.animate().scaleX(1f).scaleY(1f)
                        .setDuration(520L)
                        .setInterpolator(LiquidOptics.IOS_BOUNCY_SPRING)
                        .setListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                target.setScaleX(1f);
                                target.setScaleY(1f);
                                target.setLayerType(View.LAYER_TYPE_NONE, null);
                            }

                            @Override
                            public void onAnimationCancel(Animator animation) {
                                target.setLayerType(View.LAYER_TYPE_NONE, null);
                            }
                        })
                        .start();
            }
        };
        target.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                int act = ev.getActionMasked();
                if (cb != null && act == MotionEvent.ACTION_DOWN) {
                    cb.onDown((int) ev.getRawX(), (int) ev.getRawY());
                }
                if (act == MotionEvent.ACTION_DOWN) {
                    v.removeCallbacks(rebound);
                    LiquidBackdropView.notifyInteraction(120L);
                    overlay.setSpot(ev.getX(), ev.getY(), true);
                    if (pressScale && !Glass.motionOff(v.getContext())) {
                        v.animate().cancel();
                        v.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                        v.animate().scaleX(0.956f).scaleY(0.956f)
                                .setDuration(140L)
                                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f))
                                .setListener(null)
                                .start();
                    }
                    v.postDelayed(rebound, 800L);
                } else if (act == MotionEvent.ACTION_MOVE) {
                    LiquidBackdropView.notifyInteraction(120L);
                    overlay.setSpot(ev.getX(), ev.getY(), true);
                } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL
                        || act == MotionEvent.ACTION_OUTSIDE) {
                    v.removeCallbacks(rebound);
                    rebound.run();
                }
                return false;
            }
        });
    }

    public interface TouchCallback {
        void onDown(int rawX, int rawY);
    }

    /** Kyant0 风格双角度镜面玻璃高光（左上锐利亮白 + 右下次级反光 + 极微弱光学折射，按压时柔光跟随指尖）。 */
    private static final class SpecularRimOverlay extends Drawable {
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint spotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Matrix rimMatrix = new Matrix();

        private final float cornerRadius;
        private final float strokeW;

        private SweepGradient rimGrad;
        private int lastW;
        private int lastH;

        private float rimAngle = -45f;
        private float appliedAngle = Float.NaN;
        private float spotX;
        private float spotY;
        private float appliedSpotX = Float.NaN;
        private float appliedSpotY = Float.NaN;
        private float appliedSpotR = Float.NaN;
        private float strength = 0f;
        private ValueAnimator fadeAnim;
        private final Matrix spotMatrix = new Matrix();
        private final RadialGradient spotGrad = new RadialGradient(
                0f, 0f, 1f,
                new int[]{0x5CFFFFFF, 0x1EEDF6FF, 0x00FFFFFF},
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP);

        // 精致克制的双角度真实玻璃反光（主高光亮白 -> 透明暗部 -> 次反光柔白 + 极淡光学青/粉）
        private static final int[] DUAL_SPEC_COLORS = {
                0xF2FFFFFF, // -45° 主高光
                0x52D8F2FF, // 极淡冰青光学折射
                0x14FFFFFF, // 侧面透光暗部
                0xA6FFFFFF, // +135° 次反光
                0x48FFD8EE, // 极淡粉紫光学折射
                0x14FFFFFF, // 侧面透光暗部
                0xF2FFFFFF
        };
        private static final float[] DUAL_SPEC_STOPS = {
                0.00f, 0.14f, 0.28f, 0.50f, 0.64f, 0.78f, 1.00f
        };

        SpecularRimOverlay(float cornerRadiusPx, float density) {
            this.cornerRadius = cornerRadiusPx;
            this.strokeW = 1.25f * density;
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(strokeW);
            spotPaint.setShader(spotGrad);
        }

        void setSpot(float x, float y, boolean active) {
            spotX = x;
            spotY = y;
            int w = getBounds().width();
            int h = getBounds().height();
            if (w > 0 && h > 0) {
                rimAngle = (float) Math.toDegrees(Math.atan2(y - h * 0.5f, x - w * 0.5f));
            }
            if (active) {
                if (fadeAnim != null) {
                    fadeAnim.cancel();
                }
                strength = 1f;
                invalidateSelf();
            }
        }

        void fadeOut() {
            if (fadeAnim != null) {
                fadeAnim.cancel();
            }
            final float start = strength;
            if (start <= 0.01f) {
                strength = 0f;
                invalidateSelf();
                return;
            }
            fadeAnim = ValueAnimator.ofFloat(start, 0f);
            fadeAnim.setDuration(360L);
            fadeAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    strength = (Float) a.getAnimatedValue();
                    invalidateSelf();
                }
            });
            fadeAnim.start();
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            if (w <= 0 || h <= 0) {
                return;
            }
            float half = strokeW * 0.5f;
            float r = Math.min(cornerRadius, Math.min(w, h) * 0.5f);
            rect.set(half, half, w - half, h - half);

            if (rimGrad == null || w != lastW || h != lastH) {
                lastW = w;
                lastH = h;
                rimGrad = new SweepGradient(w * 0.5f, h * 0.5f, DUAL_SPEC_COLORS, DUAL_SPEC_STOPS);
                rimPaint.setShader(rimGrad);
                appliedAngle = Float.NaN;
            }

            if (Float.isNaN(appliedAngle) || Math.abs(rimAngle - appliedAngle) > 0.1f) {
                rimMatrix.setRotate(rimAngle, w * 0.5f, h * 0.5f);
                rimGrad.setLocalMatrix(rimMatrix);
                appliedAngle = rimAngle;
            }
            rimPaint.setAlpha(Math.round(185 + 70 * strength));
            canvas.drawRoundRect(rect, r, r, rimPaint);

            if (strength > 0.01f) {
                rect.set(0, 0, w, h);
                float sr = Math.max(1f, Math.max(w, h) * 0.56f);
                if (Float.isNaN(appliedSpotX)
                        || Math.abs(spotX - appliedSpotX) > 0.5f
                        || Math.abs(spotY - appliedSpotY) > 0.5f
                        || Math.abs(sr - appliedSpotR) > 0.5f) {
                    spotMatrix.setScale(sr, sr);
                    spotMatrix.postTranslate(spotX, spotY);
                    spotGrad.setLocalMatrix(spotMatrix);
                    appliedSpotX = spotX;
                    appliedSpotY = spotY;
                    appliedSpotR = sr;
                }
                spotPaint.setAlpha(Math.round(255f * strength));
                canvas.drawRoundRect(rect, r, r, spotPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
