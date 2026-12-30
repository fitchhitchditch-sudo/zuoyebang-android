package com.lzu.cxhw;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

/**
 * 真实单 Pass 解析折射液态玻璃材质 + iOS 26 Q 弹按压回弹（Iter 3 / Check #1 精修）：
 * - 使用 transformMatrixToGlobal 获取浮点级屏幕偏移与 viewScale，彻底消除圆表缩放折射错位与 1px 抖动
 * - 完整处理 mid-press setEnabled(false)、detach 状态复位、hasTouch 标志与 API<33 优雅降级
 */
public final class LiquidGlass {

    public static final int MODE_CARD = 0;
    public static final int MODE_HERO = 1;
    public static final int MODE_GHOST = 2;

    private LiquidGlass() {
    }

    public static void attach(final View target, final float cornerDp) {
        attach(target, cornerDp, true, null, MODE_CARD);
    }

    public static void attach(final View target, final float cornerDp, final boolean interactive,
                              final WatchAuroraView aurora, final int mode) {
        if (target == null) { return; }
        Object attached = target.getTag(R.id.tag_watch_glass);
        if (Boolean.TRUE.equals(attached)) { return; }
        target.setTag(R.id.tag_watch_glass, Boolean.TRUE);
        target.forceHasOverlappingRendering(false);

        final float d = target.getResources().getDisplayMetrics().density;
        final float touchSlop = ViewConfiguration.get(target.getContext()).getScaledTouchSlop();

        final LiquidGlassDrawable glassBg;
        if (Build.VERSION.SDK_INT >= 33 && aurora != null) {
            LiquidGlassDrawable gd = null;
            try {
                gd = new LiquidGlassDrawable(target, aurora, cornerDp * d, d, mode);
            } catch (Throwable ignored) {
                gd = null;
            }
            glassBg = gd;
        } else {
            glassBg = null;
        }

        if (glassBg != null) {
            target.setBackground(glassBg);
            aurora.registerGlassView(target);
        } else {
            final Rim rim = new Rim(cornerDp * d, d);
            target.getOverlay().add(rim);
            target.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    rim.setBounds(0, 0, r - l, b - t);
                }
            });
            if (target.getWidth() > 0 && target.getHeight() > 0) {
                rim.setBounds(0, 0, target.getWidth(), target.getHeight());
            }
        }

        if (!interactive) {
            if (aurora != null && glassBg != null) {
                target.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override public void onViewAttachedToWindow(View v) { aurora.registerGlassView(v); }
                    @Override public void onViewDetachedFromWindow(View v) { aurora.unregisterGlassView(v); }
                });
            }
            return;
        }

        final ValueAnimator[] animRef = new ValueAnimator[1];
        final ValueAnimator[] pressShaderAnim = new ValueAnimator[1];
        final boolean[] pressedDown = new boolean[1];
        final boolean[] pointerLeft = new boolean[1];
        final DecelerateInterpolator downInterp = new DecelerateInterpolator(1.8f);

        final Runnable cancelAnims = new Runnable() {
            @Override
            public void run() {
                if (animRef[0] != null) {
                    animRef[0].cancel();
                    animRef[0] = null;
                }
                if (pressShaderAnim[0] != null) {
                    pressShaderAnim[0].cancel();
                    pressShaderAnim[0] = null;
                }
            }
        };

        final class ShaderAnim {
            void to(float dest, long dur) {
                if (glassBg == null || !target.isAttachedToWindow()) { return; }
                if (pressShaderAnim[0] != null) { pressShaderAnim[0].cancel(); pressShaderAnim[0] = null; }
                if (Math.abs(glassBg.getPress() - dest) < 0.002f) {
                    glassBg.setPress(dest);
                    return;
                }
                ValueAnimator pa = ValueAnimator.ofFloat(glassBg.getPress(), dest);
                pa.setDuration(dur);
                pa.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        glassBg.setPress((Float) va.getAnimatedValue());
                        target.invalidate();
                    }
                });
                pressShaderAnim[0] = pa;
                pa.start();
            }
        }
        final ShaderAnim sa = new ShaderAnim();

        final Runnable startReboundSilent = new Runnable() {
            @Override
            public void run() {
                if (animRef[0] != null) { animRef[0].cancel(); animRef[0] = null; } if (!target.isAttachedToWindow()) { return; }
                sa.to(0f, 190L);
                final WatchMotion.State st = WatchMotion.of(target);
                if (Math.abs(st.pressScale - 1f) < 0.002f) {
                    st.pressScale = 1f;
                    st.apply(target);
                    return;
                }
                ValueAnimator a = ValueAnimator.ofFloat(st.pressScale, 1f);
                a.setDuration(200L);
                a.setInterpolator(downInterp);
                a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        st.pressScale = (Float) va.getAnimatedValue();
                        st.apply(target);
                    }
                });
                animRef[0] = a;
                a.start();
            }
        };

        final Runnable startReboundBouncy = new Runnable() {
            @Override
            public void run() {
                if (animRef[0] != null) { animRef[0].cancel(); animRef[0] = null; } if (!target.isAttachedToWindow()) { return; }
                sa.to(0f, 420L);
                final WatchMotion.State st = WatchMotion.of(target);
                ValueAnimator a = ValueAnimator.ofFloat(st.pressScale, 1f);
                a.setDuration(520L);
                a.setInterpolator(LiquidOptics.IOS_BOUNCY_SPRING);
                a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        st.pressScale = (Float) va.getAnimatedValue();
                        st.apply(target);
                    }
                });
                animRef[0] = a;
                a.start();
            }
        };

        final Runnable performPress = new Runnable() {
            @Override
            public void run() {
                if (pointerLeft[0] || !target.isAttachedToWindow() || !target.isEnabled()) { return; }
                pressedDown[0] = true;
                if (animRef[0] != null) { animRef[0].cancel(); animRef[0] = null; } if (!target.isAttachedToWindow()) { return; }
                sa.to(1f, 120L);
                final WatchMotion.State st = WatchMotion.of(target);
                ValueAnimator a = ValueAnimator.ofFloat(st.pressScale, 0.94f);
                a.setDuration(120L);
                a.setInterpolator(downInterp);
                a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator va) {
                        st.pressScale = (Float) va.getAnimatedValue();
                        st.apply(target);
                    }
                });
                animRef[0] = a;
                a.start();
            }
        };

        target.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (aurora != null && glassBg != null) { aurora.registerGlassView(v); }
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                v.removeCallbacks(performPress);
                cancelAnims.run();
                pressedDown[0] = false;
                pointerLeft[0] = false;
                if (glassBg != null) { glassBg.setPress(0f); }
                WatchMotion.State st = WatchMotion.of(v);
                st.pressScale = 1f;
                st.apply(v);
                if (aurora != null && glassBg != null) { aurora.unregisterGlassView(v); }
            }
        });

        target.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    if (!v.isEnabled()) { return false; }
                    pressedDown[0] = false;
                    pointerLeft[0] = false;
                    if (glassBg != null) { glassBg.setTouchPos(ev.getX(), ev.getY()); }
                    v.removeCallbacks(performPress);
                    v.postDelayed(performPress, Math.max(85L, ViewConfiguration.getTapTimeout()));
                } else if (act == MotionEvent.ACTION_MOVE) {
                    if (!v.isEnabled()) {
                        v.removeCallbacks(performPress);
                        pressedDown[0] = false;
                        pointerLeft[0] = true;
                        startReboundSilent.run();
                        return false;
                    }
                    if (glassBg != null) { glassBg.setTouchPos(ev.getX(), ev.getY()); }
                    float x = ev.getX();
                    float y = ev.getY();
                    boolean inside = x >= -touchSlop && y >= -touchSlop
                            && x < v.getWidth() + touchSlop && y < v.getHeight() + touchSlop;
                    if (!inside && !pointerLeft[0]) {
                        pointerLeft[0] = true;
                        v.removeCallbacks(performPress);
                        pressedDown[0] = false;
                        startReboundSilent.run();
                    }
                } else if (act == MotionEvent.ACTION_UP) {
                    v.removeCallbacks(performPress);
                    if (!v.isEnabled()) {
                        pressedDown[0] = false;
                        startReboundSilent.run();
                        return false;
                    }
                    if (!pointerLeft[0]) {
                        if (!pressedDown[0]) {
                            WatchMotion.State st = WatchMotion.of(v);
                            st.pressScale = 0.94f;
                            st.apply(v);
                            if (glassBg != null) { glassBg.setPress(1f); }
                        }
                        pressedDown[0] = false;
                        startReboundBouncy.run();
                    }
                } else if (act == MotionEvent.ACTION_CANCEL || act == MotionEvent.ACTION_OUTSIDE) {
                    v.removeCallbacks(performPress);
                    pressedDown[0] = false;
                    pointerLeft[0] = true;
                    startReboundSilent.run();
                }
                return false;
            }
        });
    }

    /** API 33+ 单 Pass 解析折射液态玻璃背景（实时对齐 WatchAuroraView 浮点全局矩阵）。 */
    private static final class LiquidGlassDrawable extends Drawable {
        private final View owner;
        private final WatchAuroraView aurora;
        private final RuntimeShader shader;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF fbRect = new RectF();
        private final float cornerR;
        private final float density;
        private final float mode;

        private final float[] orbs = new float[20];
        private final int[] screenSize = new int[2];
        private final Matrix ownerMatrix = new Matrix();
        private final Matrix auroraMatrix = new Matrix();
        private final float[] mVals = new float[9];
        private final float[] aVals = new float[9];

        private float press = 0f;
        private float touchX = 0f;
        private float touchY = 0f;
        private boolean hasTouch = false;

        LiquidGlassDrawable(View owner, WatchAuroraView aurora, float cornerR, float density, int mode) {
            this.owner = owner;
            this.aurora = aurora;
            this.cornerR = cornerR;
            this.density = density;
            this.mode = (float) mode;
            this.shader = new RuntimeShader(LiquidOptics.SHADER_LIQUID_CARD);
            this.paint.setShader(shader);
            this.fallbackPaint.setColor(mode == MODE_HERO ? 0xDD6A4FE8 : 0xD8FFFFFF);
        }

        float getPress() { return press; }
        void setPress(float p) { this.press = p; }
        void setTouchPos(float x, float y) { this.touchX = x; this.touchY = y; this.hasTouch = true; }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            if (w <= 0 || h <= 0) { return; }
            if (!canvas.isHardwareAccelerated() || !aurora.fillOrbs(orbs, screenSize)) {
                fbRect.set(0f, 0f, w, h);
                float r = Math.min(cornerR, Math.min(w, h) * 0.5f);
                canvas.drawRoundRect(fbRect, r, r, fallbackPaint);
                return;
            }
            ownerMatrix.reset();
            owner.transformMatrixToGlobal(ownerMatrix);
            auroraMatrix.reset();
            aurora.transformMatrixToGlobal(auroraMatrix);
            ownerMatrix.getValues(mVals);
            auroraMatrix.getValues(aVals);

            float ax = aVals[Matrix.MSCALE_X];
            float ay = aVals[Matrix.MSCALE_Y];
            if (ax <= 0.01f) { ax = 1f; }
            if (ay <= 0.01f) { ay = 1f; }
            float ox = (mVals[Matrix.MTRANS_X] - aVals[Matrix.MTRANS_X]) / ax;
            float oy = (mVals[Matrix.MTRANS_Y] - aVals[Matrix.MTRANS_Y]) / ay;
            float sx = mVals[Matrix.MSCALE_X] / ax;
            float sy = mVals[Matrix.MSCALE_Y] / ay;
            if (sx <= 0.01f) { sx = 1f; }
            if (sy <= 0.01f) { sy = 1f; }

            float tx = hasTouch ? touchX : w * 0.5f;
            float ty = hasTouch ? touchY : h * 0.5f;

            shader.setFloatUniform("size", (float) w, (float) h);
            shader.setFloatUniform("origin", ox, oy);
            shader.setFloatUniform("viewScale", sx, sy);
            shader.setFloatUniform("screenSize", (float) screenSize[0], (float) screenSize[1]);
            shader.setFloatUniform("orb0", orbs[0],  orbs[1],  orbs[2],  orbs[3]);
            shader.setFloatUniform("orb1", orbs[4],  orbs[5],  orbs[6],  orbs[7]);
            shader.setFloatUniform("orb2", orbs[8],  orbs[9],  orbs[10], orbs[11]);
            shader.setFloatUniform("orb3", orbs[12], orbs[13], orbs[14], orbs[15]);
            shader.setFloatUniform("orb4", orbs[16], orbs[17], orbs[18], orbs[19]);
            shader.setFloatUniform("cornerR", cornerR);
            shader.setFloatUniform("press", press);
            shader.setFloatUniform("touchPos", tx, ty);
            shader.setFloatUniform("density", density);
            shader.setFloatUniform("mode", mode);
            canvas.drawRect(0f, 0f, w, h, paint);
        }

        @Override public void setAlpha(int a) { paint.setAlpha(a); fallbackPaint.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); fallbackPaint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** API < 33 回退方案：双角度镜面切边高光描边。 */
    private static final class Rim extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Matrix m = new Matrix();
        private final float r;
        private final float sw;
        private SweepGradient grad;
        private int lw, lh;

        private static final int[] COLORS = {
                0xF2FFFFFF, 0x52D8F2FF, 0x16FFFFFF, 0xB8FFFFFF, 0x48FFD8EE, 0x16FFFFFF, 0xF2FFFFFF
        };
        private static final float[] STOPS = {0f, 0.14f, 0.28f, 0.50f, 0.64f, 0.78f, 1f};

        Rim(float rPx, float density) {
            this.r = rPx;
            this.sw = 1.1f * density;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(sw);
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            if (w <= 0 || h <= 0) { return; }
            if (grad == null || w != lw || h != lh) {
                lw = w; lh = h;
                grad = new SweepGradient(w * 0.5f, h * 0.5f, COLORS, STOPS);
                m.setRotate(-45f, w * 0.5f, h * 0.5f);
                grad.setLocalMatrix(m);
                paint.setShader(grad);
            }
            float half = sw * 0.5f;
            rect.set(half, half, w - half, h - half);
            canvas.drawRoundRect(rect, r, r, paint);
        }

        @Override public void setAlpha(int a) { paint.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}