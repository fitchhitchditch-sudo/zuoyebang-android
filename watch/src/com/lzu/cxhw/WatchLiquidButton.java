package com.lzu.cxhw;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;

import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;

/** 手表液态玻璃胶囊按钮（Iter 3 / Check #1 精修：平滑确定性相位、禁用态回弹、越界取消、分离全复位）。 */
public class WatchLiquidButton extends TextView {

    private final float density;
    private final float touchSlop;
    private RuntimeShader shader;
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float press = 0f;
    private float touchX = 0f;
    private float touchY = 0f;
    private ValueAnimator pressAnim;
    private ValueAnimator scaleAnim;
    private boolean pressedDown = false;
    private boolean pointerLeft = false;

    private final Runnable delayedPress = new Runnable() {
        @Override
        public void run() {
            if (pointerLeft || !isAttachedToWindow() || !isEnabled()) { return; }
            pressedDown = true;
            
            animPress(1f, 120L);
            animScale(0.93f, 120L, false);
        }
    };

    public WatchLiquidButton(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        setGravity(Gravity.CENTER);
        setTextColor(0xFFFFFFFF);
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        setTypeface(WatchMotion.FONT_BOLD);
        setClickable(true);
        setMinimumHeight(Math.round(48f * density));
        forceHasOverlappingRendering(false);
        int ph = (int) (14f * density);
        int pv = (int) (10f * density);
        setPadding(ph, pv, ph, pv);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(1.1f * density);
        rimPaint.setColor(0xC8FFFFFF);
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                shader = new RuntimeShader(LiquidOptics.SHADER_WATCH_BUTTON);
                bgPaint.setShader(shader);
            } catch (Throwable ignored) {
                shader = null;
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (touchX <= 0f) { touchX = w * 0.5f; }
        if (touchY <= 0f) { touchY = h * 0.5f; }
        if (shader == null && w > 0 && h > 0) {
            bgPaint.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{0xFF4453E8, 0xFF744BE3, 0xFFC24085}, null, Shader.TileMode.CLAMP));
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        boolean wasEnabled = isEnabled();
        super.setEnabled(enabled);
        if (wasEnabled && !enabled) {
            removeCallbacks(delayedPress);
            pressedDown = false;
            pointerLeft = true;
            animPress(0f, 180L);
            animScale(1f, 200L, false);
        }
        setTextColor(isEnabled() ? 0xFFFFFFFF : 0xD8FFFFFF);
        invalidate();
    }

    private void animPress(float to, long dur) {
        if (pressAnim != null) { pressAnim.cancel(); pressAnim = null; } if (!isAttachedToWindow()) { press = to; return; }
        if (Math.abs(press - to) < 0.002f) {
            press = to;
            return;
        }
        pressAnim = ValueAnimator.ofFloat(press, to);
        pressAnim.setDuration(dur);
        pressAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                press = (Float) a.getAnimatedValue();
                setTextColor(isEnabled() ? 0xFFFFFFFF : 0xD8FFFFFF);
        invalidate();
            }
        });
        pressAnim.start();
    }

    private void animScale(float to, long dur, boolean bouncy) {
        if (scaleAnim != null) { scaleAnim.cancel(); scaleAnim = null; }
        final WatchMotion.State st = WatchMotion.of(this);
        if (!bouncy && Math.abs(st.pressScale - to) < 0.002f) {
            st.pressScale = to;
            st.apply(this);
            return;
        }
        scaleAnim = ValueAnimator.ofFloat(st.pressScale, to);
        scaleAnim.setDuration(dur);
        scaleAnim.setInterpolator(bouncy
                ? LiquidOptics.IOS_BOUNCY_SPRING
                : new DecelerateInterpolator(1.8f));
        scaleAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                st.pressScale = (Float) a.getAnimatedValue();
                st.apply(WatchLiquidButton.this);
            }
        });
        scaleAnim.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            if (!isEnabled()) { return super.onTouchEvent(ev); }
            pressedDown = false;
            pointerLeft = false;
            touchX = ev.getX();
            touchY = ev.getY();
            removeCallbacks(delayedPress);
            postDelayed(delayedPress, Math.max(85L, ViewConfiguration.getTapTimeout()));
        } else if (act == MotionEvent.ACTION_MOVE) {
            if (!isEnabled()) {
                removeCallbacks(delayedPress);
                pressedDown = false;
                pointerLeft = true;
                animPress(0f, 180L);
                animScale(1f, 200L, false);
                return super.onTouchEvent(ev);
            }
            touchX = ev.getX();
            touchY = ev.getY();
            boolean inside = touchX >= -touchSlop && touchY >= -touchSlop
                    && touchX < getWidth() + touchSlop && touchY < getHeight() + touchSlop;
            if (!inside && !pointerLeft) {
                pointerLeft = true;
                removeCallbacks(delayedPress);
                pressedDown = false;
                animPress(0f, 190L);
                animScale(1f, 200L, false);
            }
        } else if (act == MotionEvent.ACTION_UP) {
            removeCallbacks(delayedPress);
            if (!isEnabled()) {
                pressedDown = false;
                animPress(0f, 180L);
                animScale(1f, 200L, false);
                return super.onTouchEvent(ev);
            }
            if (!pointerLeft) {
                if (!pressedDown) {
                    press = 1f;
                    WatchMotion.State st = WatchMotion.of(this);
                    st.pressScale = 0.93f;
                    st.apply(this);
                    
                }
                pressedDown = false;
                animPress(0f, 440L);
                animScale(1f, 520L, true);
            }
        } else if (act == MotionEvent.ACTION_CANCEL || act == MotionEvent.ACTION_OUTSIDE) {
            removeCallbacks(delayedPress);
            pressedDown = false;
            pointerLeft = true;
            animPress(0f, 200L);
            animScale(1f, 200L, false);
        }
        return super.onTouchEvent(ev);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(delayedPress);
        if (pressAnim != null) { pressAnim.cancel(); pressAnim = null; }
        if (scaleAnim != null) { scaleAnim.cancel(); scaleAnim = null; }
        pressedDown = false;
        pointerLeft = false;
        press = 0f;
        WatchMotion.State st = WatchMotion.of(this);
        st.pressScale = 1f;
        st.apply(this);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w > 0 && h > 0) {
            if (shader != null && Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated()) {
                shader.setFloatUniform("size", (float) w, (float) h);
                shader.setFloatUniform("press", press);
                shader.setFloatUniform("touchPos", touchX, touchY);
                shader.setFloatUniform("phase", press * 2.4f);
                shader.setFloatUniform("density", density);
                shader.setFloatUniform("enabled", isEnabled() ? 1f : 0f);
                canvas.drawRect(0f, 0f, w, h, bgPaint);
            } else {
                bgPaint.setAlpha(isEnabled() ? 245 : 175);
                rect.set(0f, 0f, w, h);
                float r = h * 0.5f;
                canvas.drawRoundRect(rect, r, r, bgPaint);
                rect.inset(0.6f * density, 0.6f * density);
                canvas.drawRoundRect(rect, r, r, rimPaint);
            }
        }
        super.onDraw(canvas);
    }
}