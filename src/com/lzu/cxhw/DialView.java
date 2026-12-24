package com.lzu.cxhw;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * 圆盘选择器（v3）：
 *  - 数字固定在圆环上，转的只有中间的滑杆；
 *  - 松手弹簧回弹到最近刻度，回弹结束后回调 onSettled（手松了就算选完，可以自动进下一步）；
 *  - 分钟：数字每 5 分钟一个，但滑杆可以停在刻度之间，精度到 1 分钟（60 格）；
 *  - 小时：学系统时钟那样两圈数字（外圈 1~12，内圈 13~23 和 00），点哪圈选哪圈；
 *  - 年份：滑杆转一整圈，年份整体 +12 / -12，圆盘数字渐变刷新。
 */
public class DialView extends View {

    public interface Listener {
        void onChanged(int value);

        /** 松手回弹结束、这一次选择定下来了。 */
        void onSettled(int value);
    }

    public static final int MODE_MONTH = 1;
    public static final int MODE_DAY = 2;
    public static final int MODE_YEAR = 3;
    public static final int MODE_HOUR = 4;
    public static final int MODE_MINUTE = 5;

    private int mode = MODE_MONTH;
    private int days = 31;
    private int yearBase = 2024;
    private Listener listener;

    private float handDeg = -90f;
    private float handRadiusRatio = 1f;
    private int hourRing = 0;
    private float accTurn = 0f;
    private float fade = 1f;
    private String[] prevLabels;

    private final Paint pNum = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pNumSel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pSel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pHand = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pKnob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pTick = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final float density;
    private float lastAngle;
    private float downX;
    private float downY;
    private boolean moved;
    private ValueAnimator anim;
    // 跟手速度（度/毫秒），松手时按它做一点惯性投影
    private float handVel;
    private long lastMoveAt;
    private int lastNotified = Integer.MIN_VALUE;

    public DialView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;

        pNum.setColor(0xFF2A2342);
        pNum.setTextAlign(Paint.Align.CENTER);
        pNum.setTextSize(15f * density);
        pNum.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        pNumSel.setColor(0xFFFFFFFF);
        pNumSel.setTextAlign(Paint.Align.CENTER);
        pNumSel.setTextSize(16f * density);
        pNumSel.setFakeBoldText(true);

        pSel.setColor(0xFF7C6CF8);
        pSel.setStyle(Paint.Style.FILL);

        pRing.setColor(0x18A28CFF);
        pRing.setStyle(Paint.Style.STROKE);
        pRing.setStrokeWidth(2f * density);

        pHand.setColor(0xFF7C6CF8);
        pHand.setStrokeWidth(3.8f * density);
        pHand.setStrokeCap(Paint.Cap.ROUND);

        pKnob.setColor(0xFF7C6CF8);
        pKnob.setStyle(Paint.Style.FILL);

        pTick.setColor(0x45A28CFF);
        pTick.setStyle(Paint.Style.FILL);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setMode(int m) {
        mode = m;
        hourRing = 0;
        handRadiusRatio = 1f;
        if (m == MODE_MINUTE) {
            pNum.setTextSize(11.5f * density);
        } else if (m == MODE_HOUR) {
            pNum.setTextSize(14f * density);
        } else if (m == MODE_DAY) {
            pNum.setTextSize(12f * density);
        } else {
            pNum.setTextSize(15f * density);
        }
        fade = 1f;
        prevLabels = null;
        invalidate();
    }

    public void setDays(int d) {
        days = Math.max(1, Math.min(31, d));
        invalidate();
    }

    public void setYearBase(int y) {
        yearBase = y;
        fade = 1f;
        prevLabels = null;
        invalidate();
    }

    public int getYearBase() {
        return yearBase;
    }

    public void setValue(int value) {
        int slot = slotForValue(value);
        handDeg = -90f + slot * stepDeg();
        if (mode == MODE_HOUR) {
            hourRing = value == 0 || value >= 13 ? 1 : 0;
        }
        accTurn = 0f;
        fade = 1f;
        prevLabels = null;
        lastNotified = value;
        invalidate();
    }

    public int getValue() {
        return valueForSlot(selectedSlot());
    }

    private int slotCount() {
        switch (mode) {
            case MODE_DAY:
                return days;
            case MODE_MINUTE:
                return 60;
            default:
                return 12;
        }
    }

    private float stepDeg() {
        return 360f / slotCount();
    }

    private int selectedSlot() {
        int n = slotCount();
        float rel = handDeg + 90f;
        long slot = Math.round(rel / stepDeg());
        return (int) (((slot % n) + n) % n);
    }

    private int slotForValue(int value) {
        switch (mode) {
            case MODE_MONTH:
                return (int) ((((value - 1) % 12) + 12) % 12);
            case MODE_DAY:
                return (int) ((((value - 1) % days) + days) % days);
            case MODE_YEAR:
                return (int) (((value - yearBase) % 12 + 12) % 12);
            case MODE_HOUR:
                if (value == 0) {
                    return 0;
                }
                if (value >= 13) {
                    return value - 12;
                }
                return value == 12 ? 0 : value;
            default:
                return (int) (((value % 60) + 60) % 60);
        }
    }

    private int valueForSlot(int slot) {
        switch (mode) {
            case MODE_MONTH:
                return slot + 1;
            case MODE_DAY:
                return slot + 1;
            case MODE_YEAR:
                return yearBase + slot;
            case MODE_HOUR:
                if (hourRing == 1) {
                    return slot == 0 ? 0 : 12 + slot;
                }
                return slot == 0 ? 12 : slot;
            default:
                return slot;
        }
    }

    private String label(int slot) {
        int v = valueForSlot(slot);
        if (mode == MODE_HOUR || mode == MODE_MINUTE) {
            return two(v);
        }
        return String.valueOf(v);
    }

    private String two(int v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int want = (int) (300 * density);
        int w = resolveSize(want, wSpec);
        int h = resolveSize(want, hSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        float cx = w / 2f;
        float cy = h / 2f;
        float rOuter = Math.min(w, h) / 2f - 34f * density;
        if (rOuter < 44f * density) {
            rOuter = Math.min(w, h) / 2f - 16f * density;
        }
        float rInner = rOuter * 0.62f;
        c.drawCircle(cx, cy, rOuter + 10f * density, pRing);

        int n = slotCount();
        float step = stepDeg();
        int sel = selectedSlot();

        if (mode == MODE_MINUTE) {
            // 每 1 分钟一个刻度点，每 5 分钟一个数字
            for (int i = 0; i < 60; i++) {
                double a = Math.toRadians(-90 + i * 6);
                float tickR = rOuter + 4f * density;
                float x = cx + (float) (Math.cos(a) * tickR);
                float y = cy + (float) (Math.sin(a) * tickR);
                float rr = (i % 5 == 0 ? 1.6f : 0.8f) * density;
                c.drawCircle(x, y, rr, pTick);
            }
        }

        if (mode == MODE_HOUR) {
            int selSlot = sel;
            for (int i = 0; i < 12; i++) {
                double a = Math.toRadians(-90 + i * step);
                float ox = cx + (float) (Math.cos(a) * rOuter);
                float oy = cy + (float) (Math.sin(a) * rOuter);
                float ix = cx + (float) (Math.cos(a) * rInner);
                float iy = cy + (float) (Math.sin(a) * rInner);
                int outerV = i == 0 ? 12 : i;
                int innerV = i == 0 ? 0 : 12 + i;
                if (hourRing == 0 && i == selSlot) {
                    c.drawCircle(ox, oy, 21f * density, pSel);
                    drawCentered(c, two(outerV), ox, oy, pNumSel);
                } else {
                    drawCentered(c, two(outerV), ox, oy, pNum);
                }
                if (hourRing == 1 && i == selSlot) {
                    c.drawCircle(ix, iy, 19f * density, pSel);
                    drawCentered(c, two(innerV), ix, iy, pNumSel);
                } else {
                    drawCentered(c, two(innerV), ix, iy, pNum);
                }
            }
        } else {
            for (int i = 0; i < n; i++) {
                if (mode == MODE_MINUTE && i % 5 != 0) {
                    continue;
                }
                double a = Math.toRadians(-90 + i * step);
                float x = cx + (float) (Math.cos(a) * rOuter);
                float y = cy + (float) (Math.sin(a) * rOuter);
                if (fade < 1f) {
                    String old = (prevLabels != null && i < prevLabels.length) ? prevLabels[i] : label(i);
                    pNum.setAlpha((int) (255 * (1f - fade)));
                    drawCentered(c, old, x, y, pNum);
                    pNum.setAlpha((int) (255 * fade));
                    if (i == sel) {
                        c.drawCircle(x, y, 21f * density, pSel);
                        drawCentered(c, label(i), x, y, pNumSel);
                    } else {
                        drawCentered(c, label(i), x, y, pNum);
                    }
                    pNum.setAlpha(255);
                } else if (i == sel) {
                    c.drawCircle(x, y, 21f * density, pSel);
                    drawCentered(c, label(i), x, y, pNumSel);
                } else {
                    drawCentered(c, label(i), x, y, pNum);
                }
            }
        }

        // 滑杆：只有它转
        float handR = rOuter;
        if (mode == MODE_HOUR && hourRing == 1) {
            handR = rInner;
        }
        double hand = Math.toRadians(handDeg);
        float hx = cx + (float) (Math.cos(hand) * (handR - 12f * density));
        float hy = cy + (float) (Math.sin(hand) * (handR - 12f * density));
        c.drawLine(cx, cy, hx, hy, pHand);
        c.drawCircle(hx, hy, 7f * density, pKnob);
        c.drawCircle(cx, cy, 8f * density, pKnob);
    }

    private void drawCentered(Canvas c, String s, float x, float y, Paint p) {
        float dy = -(p.ascent() + p.descent()) / 2f;
        c.drawText(s, x, y + dy, p);
    }

    private float angleOf(float x, float y) {
        double a = Math.atan2(y - getHeight() / 2f, x - getWidth() / 2f);
        return (float) Math.toDegrees(a);
    }

    private float radiusRatio(float x, float y) {
        float dx = x - getWidth() / 2f;
        float dy = y - getHeight() / 2f;
        float rOuter = Math.min(getWidth(), getHeight()) / 2f - 34f * density;
        if (rOuter < 44f * density) {
            rOuter = Math.min(getWidth(), getHeight()) / 2f - 16f * density;
        }
        if (rOuter <= 0f) {
            return 1f;
        }
        return (float) Math.sqrt(dx * dx + dy * dy) / rOuter;
    }

    private float norm(float deg) {
        while (deg > 180f) {
            deg -= 360f;
        }
        while (deg < -180f) {
            deg += 360f;
        }
        return deg;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                lastAngle = angleOf(downX, downY);
                handVel = 0f;
                lastMoveAt = android.os.SystemClock.uptimeMillis();
                moved = false;
                cancelAnim();
                return true;
            case MotionEvent.ACTION_MOVE: {
                float a = angleOf(e.getX(), e.getY());
                float d = norm(a - lastAngle);
                lastAngle = a;
                if (Math.abs(e.getX() - downX) + Math.abs(e.getY() - downY) > 7f * density) {
                    moved = true;
                }
                long now = android.os.SystemClock.uptimeMillis();
                long dt = now - lastMoveAt;
                if (dt > 0 && dt < 80) {
                    float inst = d / dt;
                    handVel = handVel * 0.7f + inst * 0.3f;
                }
                lastMoveAt = now;
                handDeg += d;
                accTurn += d;
                if (mode == MODE_HOUR) {
                    hourRing = radiusRatio(e.getX(), e.getY()) < 0.81f ? 1 : 0;
                }
                if (mode == MODE_YEAR && Math.abs(accTurn) >= 360f) {
                    int dir = accTurn > 0 ? 1 : -1;
                    accTurn -= dir * 360f;
                    shiftYear(dir);
                }
                notifyIfChanged();
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                float target;
                if (!moved) {
                    float a = angleOf(e.getX(), e.getY());
                    double rel = (a + 90f) / stepDeg();
                    long slot = Math.round(rel);
                    target = (float) (-90 + slot * stepDeg());
                    if (mode == MODE_HOUR) {
                        hourRing = radiusRatio(e.getX(), e.getY()) < 0.81f ? 1 : 0;
                    }
                } else {
                    float projected = handDeg + Math.max(-110f, Math.min(110f, handVel * 70f));
                    float rel = projected + 90f;
                    long slot = Math.round(rel / stepDeg());
                    target = (float) (-90 + slot * stepDeg());
                }
                handVel = 0f;
                snapTo(target);
                return true;
            }
            default:
                return super.onTouchEvent(e);
        }
    }

    private void shiftYear(int dir) {
        prevLabels = new String[slotCount()];
        for (int i = 0; i < prevLabels.length; i++) {
            prevLabels[i] = label(i);
        }
        yearBase += dir * 12;
        fade = 0f;
        invalidate();
        ValueAnimator fa = ValueAnimator.ofFloat(0f, 1f);
        fa.setDuration(240L);
        fa.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                fade = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        fa.start();
    }

    private void cancelAnim() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }

    private void snapTo(final float target) {
        cancelAnim();
        final float from = handDeg;
        float to = from + norm(target - from);
        anim = ValueAnimator.ofFloat(from, to);
        anim.setDuration(280L);
        anim.setInterpolator(new android.view.animation.PathInterpolator(0.22f, 1.12f, 0.36f, 1f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                handDeg = (Float) a.getAnimatedValue();
                notifyIfChanged();
                invalidate();
            }
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                handDeg = target;
                notifyIfChanged();
                invalidate();
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                if (listener != null) {
                    listener.onSettled(getValue());
                }
            }
        });
        anim.start();
    }

    private void notifyIfChanged() {
        int v = getValue();
        if (v != lastNotified) {
            lastNotified = v;
            if (listener != null) {
                listener.onChanged(v);
            }
        }
    }
}