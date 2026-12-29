package com.lzu.cxhw;

import android.content.Context;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.OverScroller;
import android.widget.ScrollView;

/**
 * Wear OS 触控表圈 / 滚轮 + 手指触摸统一物理滚动容器（Iter 1）：
 * - 自管 touch drag / VelocityTracker / OverScroller fling，彻底告别与 ScrollView 私有 mScroller/mLastMotionY 打架
 * - 支持多指切换（activePointerId）与左缘右滑返回手势避让（windowSwipeToDismiss）
 * - 手指甩动撞边时平滑过渡为临界阻尼橡皮筋回弹并触发边界震动
 * - 表圈/滚轮使用纯临界阻尼二阶弹簧（k=240, c=31.0, zeta=1.0），无速度过冲倒滚
 * - 圆形表盘边缘使用 C1 平滑内核心距离 + 连续 pivotY，长详情卡居中阅读时保持 1.0x / 1.0 alpha
 */
public class WatchRotaryScrollView extends ScrollView {

    // AOSP HapticFeedbackConstants: 18 = ROTARY_SCROLL_TICK, 20 = ROTARY_SCROLL_LIMIT (19 是 ITEM_FOCUS)
    private static final int HAPTIC_ROTARY_TICK = 18;
    private static final int HAPTIC_ROTARY_LIMIT = 20;

    private static final float ROTARY_K = 240f;
    private static final float ROTARY_C = 31.0f; // 2 * sqrt(240) ≈ 30.98
    private static final float OVERSCROLL_K = 320f;
    private static final float OVERSCROLL_C = 35.8f; // 2 * sqrt(320) ≈ 35.78

    private final float scrollFactor;
    private final float density;
    private final int touchSlop;
    private final int minFlingVel;
    private final int maxFlingVel;
    private final float maxOverscrollPx;
    private final float tickStepPx;

    private final OverScroller flingScroller;
    private VelocityTracker velocityTracker;

    private WatchAuroraView aurora;
    private WatchBezelHudView hud;

    // Rotary 临界阻尼二阶弹簧状态
    private boolean rotaryActive = false;
    private float rotaryPos = 0f;
    private float rotaryTarget = 0f;
    private float rotaryVel = 0f;
    private float rotaryInputVel = 0f;
    private long lastRotaryAt = 0L;
    private long lastTickAt = 0L;
    private float detentAcc = 0f;
    private boolean hitLimitRecently = false;
    private boolean flingBoundaryHapticDone = false;
    private int flingDir = 0;

    // 自管手指触摸与越界橡皮筋状态
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private boolean fingerDown = false;
    private boolean isDragging = false;
    private boolean horizontalYield = false;
    private float downTouchX = 0f;
    private float downTouchY = 0f;
    private float lastTouchY = 0f;
    private float scrollRemainderY = 0f;
    private float overscroll = 0f;
    private float overscrollVel = 0f;

    // 物理帧循环状态
    private boolean physicsRunning = false;
    private long lastFrameNanos = 0L;

    private final Choreographer.FrameCallback physicsTicker = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!isAttachedToWindow() || getWindowVisibility() != VISIBLE) {
                physicsRunning = false;
                lastFrameNanos = 0L;
                return;
            }
            float dt;
            if (lastFrameNanos == 0L) {
                dt = 0.016f;
            } else {
                dt = (frameTimeNanos - lastFrameNanos) * 1e-9f;
                if (dt < 0.004f) { dt = 0.004f; }
                if (dt > 0.033f) { dt = 0.033f; }
            }
            lastFrameNanos = frameTimeNanos;

            boolean needMore = false;
            float maxY = getMaxScroll();

            // 1. 自管 Touch Fling（撞边无缝衔接橡皮筋速度）
            if (!flingScroller.isFinished()) {
                if (flingScroller.computeScrollOffset()) {
                    float currY = flingScroller.getCurrY();
                    float currV = flingScroller.getCurrVelocity();
                    if (currY < 0f && flingDir < 0) {
                        flingScroller.abortAnimation();
                        if (getScrollY() != 0) { scrollTo(0, 0); }
                        overscrollVel = clamp(currV * 0.28f, 0f, 420f * density);
                        if (!flingBoundaryHapticDone && currV > 220f * density) {
                            flingBoundaryHapticDone = true;
                            fireLimitHaptic();
                        }
                    } else if (currY > maxY && flingDir > 0) {
                        flingScroller.abortAnimation();
                        int my = Math.round(maxY);
                        if (getScrollY() != my) { scrollTo(0, my); }
                        overscrollVel = clamp(-currV * 0.28f, -420f * density, 0f);
                        if (!flingBoundaryHapticDone && currV > 220f * density) {
                            flingBoundaryHapticDone = true;
                            fireLimitHaptic();
                        }
                    } else {
                        int sy = Math.round(clamp(currY, 0f, maxY));
                        if (sy != getScrollY()) {
                            scrollTo(0, sy);
                        }
                        needMore = true;
                    }
                }
            }

            // 2. 表圈/滚轮临界阻尼弹簧（允许虚拟过冲目标使边界撞击真实可达）
            if (rotaryActive) {
                float acc = ROTARY_K * (rotaryTarget - rotaryPos) - ROTARY_C * rotaryVel;
                rotaryVel += acc * dt;
                rotaryPos += rotaryVel * dt;

                if (rotaryPos < 0f) {
                    float impact = Math.abs(rotaryVel);
                    rotaryPos = 0f;
                    rotaryTarget = 0f;
                    rotaryVel = 0f;
                    rotaryActive = false;
                    if (getScrollY() != 0) { scrollTo(0, 0); }
                    if (impact > 40f * density) {
                        overscrollVel = clamp(impact * 0.30f, 0f, 320f * density);
                    }
                    if (!hitLimitRecently) {
                        hitLimitRecently = true;
                        fireLimitHaptic();
                    }
                } else if (rotaryPos > maxY) {
                    float impact = Math.abs(rotaryVel);
                    int my = Math.round(maxY);
                    rotaryPos = my;
                    rotaryTarget = my;
                    rotaryVel = 0f;
                    rotaryActive = false;
                    if (getScrollY() != my) { scrollTo(0, my); }
                    if (impact > 40f * density) {
                        overscrollVel = clamp(-impact * 0.30f, -320f * density, 0f);
                    }
                    if (!hitLimitRecently) {
                        hitLimitRecently = true;
                        fireLimitHaptic();
                    }
                } else {
                    int sy = Math.round(rotaryPos);
                    if (sy != getScrollY()) {
                        scrollTo(0, sy);
                    }
                    if (Math.abs(rotaryTarget - rotaryPos) < 0.6f && Math.abs(rotaryVel) < 8f) {
                        scrollTo(0, Math.round(rotaryTarget));
                        rotaryPos = rotaryTarget;
                        rotaryVel = 0f;
                        rotaryActive = false;
                    } else {
                        needMore = true;
                    }
                }
            }

            // 3. 临界阻尼橡皮筋回弹（手指按住期间绝对暂停，防止抢走视图）
            if (!fingerDown && (Math.abs(overscroll) > 0.3f || Math.abs(overscrollVel) > 6f)) {
                float accO = -OVERSCROLL_K * overscroll - OVERSCROLL_C * overscrollVel;
                overscrollVel += accO * dt;
                overscroll += overscrollVel * dt;
                if (Math.abs(overscroll) > maxOverscrollPx) {
                    overscroll = clamp(overscroll, -maxOverscrollPx, maxOverscrollPx);
                    overscrollVel = 0f;
                }
                setChildTranslationY(overscroll);
                needMore = true;
            } else if (!fingerDown && overscroll != 0f) {
                overscroll = 0f;
                overscrollVel = 0f;
                setChildTranslationY(0f);
            }

            if (needMore) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                physicsRunning = false;
                lastFrameNanos = 0L;
            }
        }
    };

    public WatchRotaryScrollView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        ViewConfiguration vc = ViewConfiguration.get(ctx);
        scrollFactor = vc.getScaledVerticalScrollFactor();
        touchSlop = vc.getScaledTouchSlop();
        minFlingVel = vc.getScaledMinimumFlingVelocity();
        maxFlingVel = vc.getScaledMaximumFlingVelocity();
        maxOverscrollPx = 36f * density;
        tickStepPx = 26f * density;
        flingScroller = new OverScroller(ctx);

        setFocusable(true);
        setFocusableInTouchMode(true);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setClipToPadding(false);
        setClipChildren(false);
    }

    public void bindAurora(WatchAuroraView auroraView) {
        this.aurora = auroraView;
    }

    public void bindHud(WatchBezelHudView hudView) {
        this.hud = hudView;
        notifyHud(false);
    }

    public float getMaxScroll() {
        if (getChildCount() == 0) { return 0f; }
        View child = getChildAt(0);
        return Math.max(0f, child.getHeight() - getHeight() + getPaddingTop() + getPaddingBottom());
    }

    public void notifyHud(boolean active) {
        if (hud != null) {
            hud.updateScroll(getScrollY(), getMaxScroll(), getHeight(), active, overscroll);
        }
    }

    public void restoreScrollY(int targetY) {
        stopRotary();
        flingScroller.abortAnimation();
        int clamped = Math.round(clamp(targetY, 0f, getMaxScroll()));
        rotaryPos = clamped;
        rotaryTarget = clamped;
        scrollTo(0, clamped);
        applyCircularTransforms();
        notifyHud(false);
    }

    private void setChildTranslationY(float ty) {
        if (getChildCount() > 0) {
            getChildAt(0).setTranslationY(ty);
        }
        applyCircularTransforms();
        if (Math.abs(ty) > 0.5f) {
            if (aurora != null) { aurora.notifyInteraction(); }
            notifyHud(true);
        }
    }

    private void stopRotary() {
        rotaryActive = false;
        rotaryVel = 0f;
        rotaryInputVel = 0f;
    }

    private void ensurePhysicsLoop() {
        if (!physicsRunning && isAttachedToWindow() && getWindowVisibility() == VISIBLE) {
            physicsRunning = true;
            lastFrameNanos = 0L;
            Choreographer.getInstance().postFrameCallback(physicsTicker);
        }
    }

    private void ensureVelocityTracker() {
        if (velocityTracker == null) {
            velocityTracker = VelocityTracker.obtain();
        }
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    private void fireTickHaptic() {
        if (!performHapticFeedback(HAPTIC_ROTARY_TICK)) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    private void fireLimitHaptic() {
        if (!performHapticFeedback(HAPTIC_ROTARY_LIMIT)) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    @Override
    public void fling(int velocityY) {
        float maxY = getMaxScroll();
        if (maxY <= 0f) { return; }
        stopRotary();
        flingDir = velocityY > 0 ? 1 : -1;
        flingBoundaryHapticDone = false;
        int overPx = Math.round(48f * density);
        flingScroller.fling(0, getScrollY(), 0, velocityY,
                0, 0, -overPx, Math.round(maxY) + overPx);
        notifyHud(true);
        ensurePhysicsLoop();
    }

    private void onSecondaryPointerUp(MotionEvent ev) {
        int pointerIndex = ev.getActionIndex();
        int pointerId = ev.getPointerId(pointerIndex);
        if (pointerId == activePointerId) {
            int newIndex = pointerIndex == 0 ? 1 : 0;
            activePointerId = ev.getPointerId(newIndex);
            lastTouchY = ev.getY(newIndex);
            if (velocityTracker != null) {
                velocityTracker.clear();
            }
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_CANCEL || act == MotionEvent.ACTION_UP) {
            fingerDown = false;
            isDragging = false;
            horizontalYield = false;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            recycleVelocityTracker();
            if (Math.abs(overscroll) > 0.4f) { ensurePhysicsLoop(); }
            return false;
        }

        if (act != MotionEvent.ACTION_DOWN && isDragging) {
            return true;
        }

        switch (act) {
            case MotionEvent.ACTION_DOWN: {
                boolean wasFlinging = !flingScroller.isFinished();
                flingScroller.abortAnimation();
                stopRotary();
                overscrollVel = 0f;
                fingerDown = true;
                horizontalYield = false;
                activePointerId = ev.getPointerId(0);
                downTouchX = ev.getX(0);
                downTouchY = ev.getY(0);
                lastTouchY = downTouchY;
                scrollRemainderY = 0f;

                ensureVelocityTracker();
                velocityTracker.clear();
                velocityTracker.addMovement(ev);

                // 若正在惯性甩动或橡皮筋回弹，立即接管并不误触卡片点击
                if ((wasFlinging || Math.abs(overscroll) > 2f) && downTouchX >= getWidth() * 0.14f) {
                    isDragging = true;
                    ViewParent parent = getParent();
                    if (parent != null) { parent.requestDisallowInterceptTouchEvent(true); }
                    return true;
                }
                isDragging = false;
                break;
            }

            case MotionEvent.ACTION_MOVE: {
                if (horizontalYield) { return false; }
                int idx = ev.findPointerIndex(activePointerId);
                if (idx < 0) { break; }
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                float dx = x - downTouchX;
                float dy = y - downTouchY;

                // 避让 Wear OS 左缘右滑返回手势（windowSwipeToDismiss）
                if ((downTouchX < getWidth() * 0.14f && dx > touchSlop * 0.6f)
                        || (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.15f)) {
                    horizontalYield = true;
                    return false;
                }

                if (Math.abs(dy) > touchSlop) {
                    isDragging = true;
                    lastTouchY = y; // 重新锚定，彻底消除首帧 35px 跳变
                    ensureVelocityTracker();
                    velocityTracker.addMovement(ev);
                    ViewParent parent = getParent();
                    if (parent != null) { parent.requestDisallowInterceptTouchEvent(true); }
                    return true;
                }
                break;
            }

            case MotionEvent.ACTION_POINTER_UP:
                onSecondaryPointerUp(ev);
                break;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        ensureVelocityTracker();
        MotionEvent vtev = MotionEvent.obtain(ev);
        velocityTracker.addMovement(vtev);
        vtev.recycle();

        float maxY = getMaxScroll();

        switch (act) {
            case MotionEvent.ACTION_DOWN: {
                flingScroller.abortAnimation();
                stopRotary();
                overscrollVel = 0f;
                fingerDown = true;
                horizontalYield = false;
                activePointerId = ev.getPointerId(0);
                downTouchX = ev.getX(0);
                downTouchY = ev.getY(0);
                lastTouchY = downTouchY;
                return true;
            }

            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = ev.getActionIndex();
                activePointerId = ev.getPointerId(idx);
                lastTouchY = ev.getY(idx);
                break;
            }

            case MotionEvent.ACTION_POINTER_UP:
                onSecondaryPointerUp(ev);
                break;

            case MotionEvent.ACTION_MOVE: {
                int idx = ev.findPointerIndex(activePointerId);
                if (idx < 0) { break; }
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                if (!isDragging) {
                    float dx = x - downTouchX;
                    float dy0 = y - downTouchY;
                    if (horizontalYield
                            || (downTouchX < getWidth() * 0.14f && dx > touchSlop * 0.6f)
                            || (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy0) * 1.15f)) {
                        horizontalYield = true;
                        return false;
                    }
                    if (Math.abs(dy0) > touchSlop) {
                        isDragging = true;
                        lastTouchY = y;
                        ViewParent parent = getParent();
                        if (parent != null) { parent.requestDisallowInterceptTouchEvent(true); }
                    }
                    break;
                }

                float dy = y - lastTouchY;
                lastTouchY = y;

                // 优先平滑释放已拉出的橡皮筋偏移（过零点无跳变）
                if (Math.abs(overscroll) > 0.01f) {
                    boolean pullingMore = (overscroll > 0f && dy > 0f) || (overscroll < 0f && dy < 0f);
                    if (pullingMore) {
                        float resist = 0.48f * Math.max(0.05f, 1f - Math.abs(overscroll) / maxOverscrollPx);
                        overscroll = clamp(overscroll + dy * resist, -maxOverscrollPx, maxOverscrollPx);
                        overscrollVel = 0f;
                        setChildTranslationY(overscroll);
                        notifyHud(true);
                        return true;
                    } else {
                        float nextO = overscroll + dy;
                        if ((overscroll > 0f && nextO <= 0f) || (overscroll < 0f && nextO >= 0f)) {
                            float remainder = nextO; // 剩余可滚动像素
                            overscroll = 0f;
                            overscrollVel = 0f;
                            setChildTranslationY(0f);
                            dy = remainder;
                        } else {
                            overscroll = nextO;
                            overscrollVel = 0f;
                            setChildTranslationY(overscroll);
                            notifyHud(true);
                            return true;
                        }
                    }
                }

                int sy = getScrollY();
                float rawDelta = -dy + scrollRemainderY;
                int scrollDelta = Math.round(rawDelta);
                scrollRemainderY = rawDelta - scrollDelta;
                int targetSy = sy + scrollDelta;
                if (targetSy < 0) {
                    int consume = -sy;
                    if (consume != 0) { scrollTo(0, 0); }
                    scrollRemainderY = 0f;
                    float extraDown = -(targetSy);
                    float resist = 0.48f * Math.max(0.05f, 1f - Math.abs(overscroll) / maxOverscrollPx);
                    overscroll = clamp(overscroll + extraDown * resist, -maxOverscrollPx, maxOverscrollPx);
                    overscrollVel = 0f;
                    setChildTranslationY(overscroll);
                } else if (targetSy > maxY) {
                    int my = Math.round(maxY);
                    if (sy != my) { scrollTo(0, my); }
                    scrollRemainderY = 0f;
                    float extraUp = targetSy - maxY;
                    float resist = 0.48f * Math.max(0.05f, 1f - Math.abs(overscroll) / maxOverscrollPx);
                    overscroll = clamp(overscroll - extraUp * resist, -maxOverscrollPx, maxOverscrollPx);
                    overscrollVel = 0f;
                    setChildTranslationY(overscroll);
                } else if (scrollDelta != 0) {
                    scrollBy(0, scrollDelta);
                }
                notifyHud(true);
                return true;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean wasDragging = isDragging;
                int flingPointerId = activePointerId;
                fingerDown = false;
                isDragging = false;
                horizontalYield = false;
                scrollRemainderY = 0f;
                activePointerId = MotionEvent.INVALID_POINTER_ID;

                if (Math.abs(overscroll) > 0.4f) {
                    ensurePhysicsLoop();
                } else if (wasDragging && act == MotionEvent.ACTION_UP && velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000, maxFlingVel);
                    float yVel = flingPointerId != MotionEvent.INVALID_POINTER_ID
                            ? velocityTracker.getYVelocity(flingPointerId)
                            : velocityTracker.getYVelocity();
                    if (Math.abs(yVel) >= minFlingVel) {
                        fling(Math.round(-yVel));
                    }
                }
                recycleVelocityTracker();
                return true;
            }
        }
        return true;
    }

    public boolean handleRotaryEvent(MotionEvent ev) {
        if (ev == null || ev.getAction() != MotionEvent.ACTION_SCROLL
                || !ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            return false;
        }
        float raw = -ev.getAxisValue(MotionEvent.AXIS_SCROLL);
        if (Math.abs(raw) < 0.0001f) {
            return false;
        }
        flingScroller.abortAnimation();

        float maxY = getMaxScroll();
        long now = SystemClock.uptimeMillis();
        long dtMs = lastRotaryAt == 0L ? 32L : Math.max(16L, Math.min(200L, now - lastRotaryAt));
        lastRotaryAt = now;

        boolean wasRotaryActive = rotaryActive;
        if (!rotaryActive) {
            rotaryPos = getScrollY();
            rotaryTarget = rotaryPos;
            rotaryVel = 0f;
            rotaryInputVel = 0f;
            hitLimitRecently = false;
        }

        float baseStep = raw * Math.max(scrollFactor, 52f * density);
        float speedGain = 1f;
        if (wasRotaryActive) {
            float instVel = baseStep * (1000f / dtMs);
            rotaryInputVel = rotaryInputVel * 0.55f + instVel * 0.45f;
            speedGain = 1f + clamp(Math.abs(rotaryInputVel) / (1400f * density), 0f, 1.35f);
        }
        float stepPx = baseStep * speedGain;

        // 若当前存在越界橡皮筋且反向旋转回列表内，先平滑收回越界偏移
        if (Math.abs(overscroll) > 0.5f && overscroll * stepPx > 0f) {
            float nextO = overscroll - stepPx;
            if ((overscroll > 0f && nextO <= 0f) || (overscroll < 0f && nextO >= 0f)) {
                stepPx = -nextO;
                overscroll = 0f;
                overscrollVel = 0f;
                setChildTranslationY(0f);
            } else {
                overscroll = nextO;
                overscrollVel = 0f;
                setChildTranslationY(overscroll);
                notifyHud(true);
                ensurePhysicsLoop();
                return true;
            }
        }

        int sy = getScrollY();
        boolean atTopWall = (sy <= 0 && stepPx < 0f && (!rotaryActive || rotaryPos <= 1f));
        boolean atBottomWall = (sy >= maxY - 1f && stepPx > 0f && (!rotaryActive || rotaryPos >= maxY - 1f));

        if (atTopWall || atBottomWall) {
            rotaryActive = false;
            rotaryVel = 0f;
            float resist = 0.42f * Math.max(0.08f, 1f - Math.abs(overscroll) / maxOverscrollPx);
            overscroll = clamp(overscroll - stepPx * resist, -26f * density, 26f * density);
            overscrollVel = 0f;
            setChildTranslationY(overscroll);
            if (!hitLimitRecently) {
                hitLimitRecently = true;
                fireLimitHaptic();
            }
            notifyHud(true);
            ensurePhysicsLoop();
            return true;
        }

        // 反向旋转瞬间切换目标，杜绝惯性拖泥带水；边界允许虚拟过冲使撞击物理真实触发
        float virtualOver = 140f * density;
        float remaining = rotaryTarget - rotaryPos;
        if (rotaryActive && stepPx * remaining < 0f) {
            rotaryTarget = clamp(rotaryPos + stepPx, -virtualOver, maxY + virtualOver);
            rotaryVel *= 0.2f;
            hitLimitRecently = false;
        } else {
            rotaryTarget = clamp(rotaryTarget + stepPx, -virtualOver, maxY + virtualOver);
            if (rotaryTarget > 0f && rotaryTarget < maxY) {
                hitLimitRecently = false;
            }
        }

        rotaryActive = true;
        notifyHud(true);
        ensurePhysicsLoop();
        return true;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        if (handleRotaryEvent(ev)) {
            return true;
        }
        return super.onGenericMotionEvent(ev);
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        if (aurora != null) {
            aurora.setScrollOffset(t);
        }
        int dy = Math.abs(t - oldt);
        if (rotaryActive && dy > 0) {
            detentAcc += dy;
            long now = SystemClock.uptimeMillis();
            if (detentAcc >= tickStepPx && (now - lastTickAt) >= 28L) {
                detentAcc = detentAcc % tickStepPx;
                lastTickAt = now;
                fireTickHaptic();
            }
        }
        boolean userActive = isDragging || rotaryActive || !flingScroller.isFinished();
        notifyHud(userActive);
        applyCircularTransforms();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        applyCircularTransforms();
        notifyHud(false);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) {
            flingScroller.abortAnimation();
            stopRotary();
            fingerDown = false;
            isDragging = false;
            physicsRunning = false;
            lastFrameNanos = 0L;
            Choreographer.getInstance().removeFrameCallback(physicsTicker);
            if (overscroll != 0f || overscrollVel != 0f) {
                overscroll = 0f;
                overscrollVel = 0f;
                setChildTranslationY(0f);
            }
        }
    }

    /**
     * 对标 Wear OS TransformingLazyColumn（Iter 1 升级版）：
     * - 采用 C1 平滑内核心距离：普通短卡保持原中心缩放，超长详情卡居中阅读时保持 1.0x / 1.0 alpha
     * - 计入 overscroll 偏移，橡皮筋拉拽时边缘卡片也同步缩放柔化
     * - 连续平滑 pivotY，消除跨越中心线时的 7~12px 跳变
     */
    public void applyCircularTransforms() {
        int vh = getHeight();
        if (vh <= 0 || getChildCount() == 0) { return; }
        View container = getChildAt(0);
        if (!(container instanceof ViewGroup)) { return; }
        ViewGroup vg = (ViewGroup) container;
        float centerY = vh * 0.5f;
        int scrollY = getScrollY();
        int containerTop = container.getTop();
        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child.getVisibility() != VISIBLE || child.getHeight() <= 0) { continue; }
            float childTop = containerTop + child.getTop() - scrollY + overscroll;
            float childH = child.getHeight();
            float coreHalf = Math.min(childH * 0.5f, vh * 0.24f);
            float nearestCy = clamp(centerY, childTop + coreHalf, childTop + childH - coreHalf);
            float signed = clamp((nearestCy - centerY) / (centerY * 1.02f), -1f, 1f);
            float absN = Math.abs(signed);
            float t = clamp((absN - 0.28f) / 0.72f, 0f, 1f);
            float curve = t * t * (3f - 2f * t);

            child.setPivotX(child.getWidth() * 0.5f);
            float pT = clamp(signed / 0.28f, -1f, 1f);
            child.setPivotY(childH * (0.5f - 0.5f * pT));

            WatchMotion.State st = WatchMotion.of(child);
            st.circScale = 1f - 0.20f * curve;
            st.circAlpha = 1f - 0.52f * curve;
            st.circTransY = -signed * curve * 4f * density;
            st.apply(child);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        rotaryActive = false;
        physicsRunning = false;
        lastFrameNanos = 0L;
        flingScroller.abortAnimation();
        recycleVelocityTracker();
        Choreographer.getInstance().removeFrameCallback(physicsTicker);
        super.onDetachedFromWindow();
    }
}