package com.lzu.cxhw;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Build;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.InputMethodManager;
import android.widget.EdgeEffect;
import android.widget.OverScroller;
import android.widget.ScrollView;

import java.lang.reflect.Method;

/**
 * 原生 Android 12–17 / Wear OS 5–7 物理滚动容器：
 * - 触控拖动、甩动、越界 100% 静音（零廉价触屏震动！）
 * - 越界采用系统原生 GPU EdgeEffect TYPE_STRETCH 拉伸动画（API 31+），彻底消除锯齿抖动与大黑空隙
 * - 滚轮/触控表圈采用 AOSP 1:1 跟手直移 + historical samples + DifferentialMotionFling 惯性交接
 * - 滚轮震动：API 35+ 调用原生 ScrollFeedbackProvider（反射）；API 30–34 严禁回退 LONG_PRESS / CLOCK_TICK，三星触控表圈禁用多余软件 tick
 * - 圆形表圈外缘防反向误触 + 中心 pivotY 消除点按竖向跳动 + FOCUS_BEFORE_DESCENDANTS 原生焦点路由
 */
public class WatchRotaryScrollView extends ScrollView {

    // AOSP HapticFeedbackConstants (API 33/34): 18 = ROTARY_SCROLL_TICK, 20 = ROTARY_SCROLL_LIMIT
    private static final int HAPTIC_ROTARY_TICK = 18;
    private static final int HAPTIC_ROTARY_LIMIT = 20;
    private static final float MAX_ROTARY_STRETCH = 0.24f;
    private static final float STRETCH_NORM_DIV = 0.28f;
    private static final long ROTARY_RELEASE_DELAY_MS = 120L;
    private static final long ROTARY_FLING_IDLE_MS = 95L;

    private final float density;
    private final float defaultScrollFactor;
    private final int touchSlop;
    private final int minFlingVel;
    private final int maxFlingVel;
    private final boolean useNativeStretch;
    private final boolean isSamsung;
    private final boolean isRound;

    private final EdgeEffect topEdge;
    private final EdgeEffect bottomEdge;
    private final OverScroller flingScroller;
    private VelocityTracker touchTracker;
    private VelocityTracker rotaryTracker;

    // API 35+ ScrollFeedbackProvider (invoked via cached reflection on compileSdk 34)
    private Object scrollFeedbackProvider;
    private Method sfpProgress;
    private Method sfpLimit;

    private WatchAuroraView aurora;
    private WatchBezelHudView hud;

    // Touch state
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private boolean fingerDown = false;
    private boolean isDragging = false;
    private boolean horizontalYield = false;
    private boolean touchStartedInBezel = false;
    private float downTouchX = 0f;
    private float downTouchY = 0f;
    private float lastTouchY = 0f;
    private float scrollRemainderY = 0f;
    private int flingDir = 0;

    // Rotary direct-track & fling handoff state
    private float rotaryRemainderY = 0f;
    private float lastRotaryDelta = 0f;
    private long lastRotaryEventTimeMs = 0L;
    private long lastRotaryUptimeMs = 0L;
    private int lastRotaryDevId = -1;
    private int lastRotarySource = -1;
    private int lastRotaryAxis = -1;
    private boolean rotaryInputThisFrame = false;
    private boolean rotaryHoldingEdge = false;
    private int rotaryEdgeDir = 0; // +1 top, -1 bottom
    private float rotaryEdgeTarget = 0f;
    private float rotaryDetentAcc = 0f;
    private long lastTickAtMs = 0L;
    private long lastLimitAtMs = 0L;
    private boolean topLimitFired = false;
    private boolean bottomLimitFired = false;

    // API 30 soft fallback (only when !useNativeStretch)
    private float fbOverscroll = 0f;
    private float fbOverscrollVel = 0f;

    // HUD sync & animation loop
    private float lastReportedStretch = 0f;
    private boolean hudSyncPending = false;
    private boolean physicsRunning = false;
    private long lastFrameNanos = 0L;

    private final Runnable rotaryReleaseRunnable = new Runnable() {
        @Override
        public void run() {
            rotaryHoldingEdge = false;
            rotaryEdgeDir = 0;
            rotaryEdgeTarget = 0f;
            releaseEdges();
            if (!useNativeStretch) {
                ensurePhysicsLoop();
            }
        }
    };

    private final Runnable hudStretchSyncRunnable = new Runnable() {
        @Override
        public void run() {
            hudSyncPending = false;
            float norm = currentStretchNorm();
            if (Math.abs(norm - lastReportedStretch) > 0.002f || (norm == 0f && lastReportedStretch != 0f)) {
                lastReportedStretch = norm;
                if (hud != null) {
                    hud.updateScroll(getScrollY(), getMaxScroll(), getHeight(), false, norm);
                }
            }
        }
    };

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
                float rr = 60f;
                try {
                    if (getDisplay() != null && getDisplay().getRefreshRate() >= 20f) {
                        rr = getDisplay().getRefreshRate();
                    }
                } catch (Throwable ignored) {}
                dt = 1f / rr;
            } else {
                dt = (frameTimeNanos - lastFrameNanos) * 1e-9f;
                if (dt < 0.004f) { dt = 0.004f; }
                if (dt > 0.033f) { dt = 0.033f; }
            }
            lastFrameNanos = frameTimeNanos;

            boolean needMore = false;
            float maxY = getMaxScroll();

            // 1. Touch & Rotary fling (skipped on the exact frame direct rotary input ran)
            if (rotaryInputThisFrame) {
                rotaryInputThisFrame = false;
                needMore = true;
            } else if (!flingScroller.isFinished()) {
                if (flingScroller.computeScrollOffset()) {
                    float currY = flingScroller.getCurrY();
                    float currV = Math.abs(flingScroller.getCurrVelocity());
                    if (currY < 0f && flingDir < 0) {
                        flingScroller.abortAnimation();
                        if (getScrollY() != 0) { scrollTo(0, 0); }
                        absorbEdge(true, currV);
                    } else if (currY > maxY && flingDir > 0) {
                        flingScroller.abortAnimation();
                        int my = Math.round(maxY);
                        if (getScrollY() != my) { scrollTo(0, my); }
                        absorbEdge(false, currV);
                    } else {
                        int ty = Math.round(clamp(currY, 0f, maxY));
                        if (ty != getScrollY()) {
                            scrollTo(0, ty);
                        }
                        if (!flingScroller.isFinished()) {
                            needMore = true;
                        }
                    }
                    if (aurora != null) { aurora.notifyInteraction(); }
                }
            }

            // 2. Smooth rotary wall hold easing (zero sawtooth jitter!)
            if (rotaryHoldingEdge && rotaryEdgeDir != 0) {
                if (useNativeStretch) {
                    boolean isTop = rotaryEdgeDir > 0;
                    float cur = getEdgeDist(isTop);
                    float diff = rotaryEdgeTarget - cur;
                    if (Math.abs(diff) > 0.0012f) {
                        float delta = diff * (1f - (float) Math.exp(-18f * dt));
                        pullEdgeByDistance(isTop, delta, 0.5f);
                        needMore = true;
                    }
                    if (aurora != null) { aurora.notifyInteraction(); }
                } else {
                    float targetPx = rotaryEdgeDir * rotaryEdgeTarget * (18f * density);
                    float diff = targetPx - fbOverscroll;
                    if (Math.abs(diff) > 0.2f) {
                        fbOverscroll += diff * (1f - (float) Math.exp(-18f * dt));
                        applyFbOverscroll();
                        needMore = true;
                    }
                }
            } else if (!useNativeStretch && !fingerDown && (Math.abs(fbOverscroll) > 0.25f || Math.abs(fbOverscrollVel) > 1.5f)) {
                // API 30 soft critically-damped fallback spring (k=160, c=25.3)
                float acc = -160f * fbOverscroll - 25.3f * fbOverscrollVel;
                fbOverscrollVel += acc * dt;
                fbOverscroll += fbOverscrollVel * dt;
                if (Math.abs(fbOverscroll) <= 0.25f && Math.abs(fbOverscrollVel) <= 2f) {
                    fbOverscroll = 0f;
                    fbOverscrollVel = 0f;
                } else {
                    needMore = true;
                }
                applyFbOverscroll();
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
        float sf = vc.getScaledVerticalScrollFactor();
        defaultScrollFactor = sf > 0f ? sf : (64f * density);
        touchSlop = vc.getScaledTouchSlop();
        minFlingVel = vc.getScaledMinimumFlingVelocity();
        maxFlingVel = vc.getScaledMaximumFlingVelocity();
        useNativeStretch = Build.VERSION.SDK_INT >= 31;
        isSamsung = "samsung".equalsIgnoreCase(Build.MANUFACTURER);
        isRound = ctx.getResources().getConfiguration().isScreenRound();

        flingScroller = new OverScroller(ctx);
        if (useNativeStretch) {
            topEdge = new EdgeEffect(ctx);
            bottomEdge = new EdgeEffect(ctx);
        } else {
            topEdge = null;
            bottomEdge = null;
        }

        // Own EdgeEffect exclusively so ScrollView's internal edge glow never double-renders
        setOverScrollMode(OVER_SCROLL_NEVER);
        setWillNotDraw(false);
        setVerticalScrollBarEnabled(false);
        setClipToPadding(false);
        setFillViewport(false);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        setDefaultFocusHighlightEnabled(false);

        initScrollFeedbackProvider();
    }

    private void initScrollFeedbackProvider() {
        if (Build.VERSION.SDK_INT < 35) { return; }
        try {
            Class<?> cls = Class.forName("android.view.ScrollFeedbackProvider");
            Method create = cls.getMethod("createProvider", View.class);
            Object prov = create.invoke(null, this);
            if (prov != null) {
                sfpProgress = cls.getMethod("onScrollProgress", int.class, int.class, int.class, int.class);
                sfpLimit = cls.getMethod("onScrollLimit", int.class, int.class, int.class, boolean.class);
                scrollFeedbackProvider = prov;
            }
        } catch (Throwable ignored) {
            scrollFeedbackProvider = null;
        }
    }

    public void bindAurora(WatchAuroraView a) { this.aurora = a; }
    public void bindHud(WatchBezelHudView h) { this.hud = h; notifyHud(false); }

    public void peekHud() {
        if (hud != null && getMaxScroll() > 12f * density) {
            hud.updateScroll(getScrollY(), getMaxScroll(), getHeight(), true, currentStretchNorm());
        }
    }

    public float getMaxScroll() {
        if (getChildCount() == 0) { return 0f; }
        View c = getChildAt(0);
        return Math.max(0f, c.getHeight() - getHeight());
    }

    public void restoreScrollY(int targetY) {
        stopAllScroll();
        int clamped = Math.round(clamp(targetY, 0f, getMaxScroll()));
        scrollTo(0, clamped);
        applyCircularTransforms();
        notifyHud(false);
    }

    private void stopAllScroll() {
        flingScroller.abortAnimation();
        removeCallbacks(rotaryReleaseRunnable);
        rotaryHoldingEdge = false;
        rotaryEdgeDir = 0;
        rotaryEdgeTarget = 0f;
        rotaryInputThisFrame = false;
        rotaryRemainderY = 0f;
        rotaryDetentAcc = 0f;
        if (useNativeStretch) {
            topEdge.finish();
            bottomEdge.finish();
        } else {
            fbOverscroll = 0f;
            fbOverscrollVel = 0f;
            if (getChildCount() > 0) { getChildAt(0).setTranslationY(0f); }
        }
        scheduleHudStretchSync();
    }

    private void ensurePhysicsLoop() {
        if (!physicsRunning && isAttachedToWindow() && getWindowVisibility() == VISIBLE) {
            physicsRunning = true;
            lastFrameNanos = 0L;
            Choreographer.getInstance().postFrameCallback(physicsTicker);
        }
    }

    private float getEdgeDist(boolean isTop) {
        if (!useNativeStretch) { return Math.min(1f, Math.abs(fbOverscroll) / (18f * density)); }
        EdgeEffect e = isTop ? topEdge : bottomEdge;
        return e != null ? e.getDistance() : 0f;
    }

    private float pullEdgeByDistance(boolean isTop, float deltaDist, float xFrac) {
        if (!useNativeStretch) { return deltaDist; }
        EdgeEffect e = isTop ? topEdge : bottomEdge;
        if (e == null) { return 0f; }
        float consumed = e.onPullDistance(deltaDist, xFrac);
        if (e.getDistance() == 0f && deltaDist < 0f) {
            e.onRelease();
        }
        postInvalidateOnAnimation();
        scheduleHudStretchSync();
        return consumed;
    }

    private void absorbEdge(boolean isTop, float velocityPx) {
        float v = clamp(velocityPx, 280f * density, 2800f * density);
        if (useNativeStretch) {
            EdgeEffect e = isTop ? topEdge : bottomEdge;
            if (e != null && e.getDistance() == 0f) {
                e.onAbsorb(Math.round(v));
                postInvalidateOnAnimation();
                scheduleHudStretchSync();
            }
        } else {
            float sign = isTop ? 1f : -1f;
            fbOverscrollVel = sign * Math.min(v * 0.25f, 240f * density);
            ensurePhysicsLoop();
        }
    }

    private void releaseEdges() {
        if (useNativeStretch) {
            if (topEdge != null && !topEdge.isFinished()) { topEdge.onRelease(); }
            if (bottomEdge != null && !bottomEdge.isFinished()) { bottomEdge.onRelease(); }
            postInvalidateOnAnimation();
            scheduleHudStretchSync();
        }
    }

    private void applyFbOverscroll() {
        if (getChildCount() > 0) {
            getChildAt(0).setTranslationY(fbOverscroll);
        }
        notifyHud(false);
    }

    private float currentStretchNorm() {
        if (useNativeStretch) {
            float td = topEdge != null ? topEdge.getDistance() : 0f;
            float bd = bottomEdge != null ? bottomEdge.getDistance() : 0f;
            return clamp((td - bd) / STRETCH_NORM_DIV, -1f, 1f);
        }
        return clamp(fbOverscroll / (18f * density), -1f, 1f);
    }

    private void scheduleHudStretchSync() {
        if (!hudSyncPending && hud != null && isAttachedToWindow()) {
            hudSyncPending = true;
            postOnAnimation(hudStretchSyncRunnable);
        }
    }

    @Override
    public void draw(Canvas canvas) {
        super.draw(canvas);
        if (!useNativeStretch) { return; }
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) { return; }
        int sy = getScrollY();
        boolean needsMore = false;
        if (topEdge != null && !topEdge.isFinished()) {
            int save = canvas.save();
            canvas.translate(0f, Math.min(0, sy));
            topEdge.setSize(w, h);
            if (topEdge.draw(canvas)) { needsMore = true; }
            canvas.restoreToCount(save);
        }
        if (bottomEdge != null && !bottomEdge.isFinished()) {
            int save = canvas.save();
            int range = Math.round(getMaxScroll());
            canvas.translate(-w, Math.max(range, sy) + h);
            canvas.rotate(180f, w, 0f);
            bottomEdge.setSize(w, h);
            if (bottomEdge.draw(canvas)) { needsMore = true; }
            canvas.restoreToCount(save);
        }
        if (needsMore) {
            if (aurora != null) { aurora.notifyInteraction(); }
            postInvalidateOnAnimation();
        }
        scheduleHudStretchSync();
    }

    private void fireRotaryProgress(int devId, int source, int axis, int consumedPx) {
        if (consumedPx == 0) { return; }
        if (scrollFeedbackProvider != null && sfpProgress != null) {
            try {
                sfpProgress.invoke(scrollFeedbackProvider, devId, source, axis, consumedPx);
            } catch (Throwable ignored) {}
            return;
        }
        // On Samsung Galaxy Watch capacitive touch bezel (API 30-34), OS firmware already ticks per bezel detent
        if (isSamsung) { return; }
        rotaryDetentAcc += Math.abs(consumedPx);
        long now = SystemClock.uptimeMillis();
        if (rotaryDetentAcc >= defaultScrollFactor * 0.9f && (now - lastTickAtMs) >= 50L) {
            rotaryDetentAcc = 0f;
            lastTickAtMs = now;
            performHapticFeedback(HAPTIC_ROTARY_TICK);
        }
    }

    private void fireRotaryLimitOnce(int devId, int source, int axis, boolean isTop) {
        if (isTop ? topLimitFired : bottomLimitFired) { return; }
        long now = SystemClock.uptimeMillis();
        if (now - lastLimitAtMs < 300L) { return; }
        if (isTop) { topLimitFired = true; } else { bottomLimitFired = true; }
        lastLimitAtMs = now;
        if (scrollFeedbackProvider != null && sfpLimit != null) {
            try {
                sfpLimit.invoke(scrollFeedbackProvider, devId, source, axis, isTop);
            } catch (Throwable ignored) {}
            return;
        }
        // Never fall back to LONG_PRESS or CLOCK_TICK!
        performHapticFeedback(HAPTIC_ROTARY_LIMIT);
    }

    private void resetLimitGuardsIfAway(int sy, float maxY) {
        float threshold = 12f * density;
        if (sy > threshold) { topLimitFired = false; }
        if (sy < maxY - threshold) { bottomLimitFired = false; }
    }

    public void notifyHud(boolean active) {
        if (hud != null) {
            hud.updateScroll(getScrollY(), getMaxScroll(), getHeight(), active, currentStretchNorm());
        }
    }

    private void reclaimFocusFromDescendant() {
        View focused = findFocus();
        if (focused != null && focused != this) {
            try {
                InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null && getWindowToken() != null) {
                    imm.hideSoftInputFromWindow(getWindowToken(), 0);
                }
            } catch (Throwable ignored) {}
            requestFocus();
        } else if (!isFocused() && isFocusableInTouchMode()) {
            requestFocus();
        }
    }

    private boolean isInBezelEdgeZone(float x, float y) {
        if (!isRound) { return false; }
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) { return false; }
        float dx = x - w * 0.5f;
        float dy = y - h * 0.5f;
        float minR = Math.min(w, h) * 0.5f;
        float guard = Math.max(14f * density, Math.min(w, h) * 0.11f);
        float thresh = minR - guard;
        return (dx * dx + dy * dy) >= (thresh * thresh);
    }

    private void ensureTouchTracker() {
        if (touchTracker == null) { touchTracker = VelocityTracker.obtain(); }
    }

    private void recycleTouchTracker() {
        if (touchTracker != null) {
            touchTracker.recycle();
            touchTracker = null;
        }
    }

    private void ensureRotaryTracker() {
        if (rotaryTracker == null) { rotaryTracker = VelocityTracker.obtain(); }
    }

    private void recycleRotaryTracker() {
        if (rotaryTracker != null) {
            rotaryTracker.recycle();
            rotaryTracker = null;
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            fingerDown = true;
            removeCallbacks(rotaryReleaseRunnable);
            rotaryHoldingEdge = false;
            rotaryEdgeDir = 0;
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            fingerDown = false;
            if (act == MotionEvent.ACTION_CANCEL) {
                releaseEdges();
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        if (disallowIntercept) {
            isDragging = false;
            recycleTouchTracker();
        }
        super.requestDisallowInterceptTouchEvent(disallowIntercept);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_CANCEL || act == MotionEvent.ACTION_UP) {
            isDragging = false;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            horizontalYield = false;
            recycleTouchTracker();
            return false;
        }
        if (act != MotionEvent.ACTION_DOWN && horizontalYield) {
            return false;
        }
        if (act != MotionEvent.ACTION_DOWN && isDragging) {
            return true;
        }

        switch (act) {
            case MotionEvent.ACTION_DOWN: {
                activePointerId = ev.getPointerId(0);
                downTouchX = ev.getX(0);
                downTouchY = ev.getY(0);
                lastTouchY = downTouchY;
                scrollRemainderY = 0f;
                horizontalYield = false;
                touchStartedInBezel = isInBezelEdgeZone(downTouchX, downTouchY);

                // Do NOT kill rotary coasting or intercept immediately when finger touches the capacitive bezel rim
                if (!touchStartedInBezel) {
                    boolean wasFlinging = !flingScroller.isFinished();
                    if (wasFlinging) {
                        flingScroller.abortAnimation();
                    }
                    float xFrac = getWidth() > 0 ? clamp(downTouchX / getWidth(), 0f, 1f) : 0.5f;
                    boolean caughtStretch = false;
                    if (useNativeStretch) {
                        if (topEdge.getDistance() > 0f) {
                            topEdge.onPullDistance(0f, xFrac);
                            caughtStretch = true;
                        }
                        if (bottomEdge.getDistance() > 0f) {
                            bottomEdge.onPullDistance(0f, 1f - xFrac);
                            caughtStretch = true;
                        }
                    }
                    ensureTouchTracker();
                    touchTracker.clear();
                    touchTracker.addMovement(ev);
                    isDragging = wasFlinging || caughtStretch;
                } else {
                    ensureTouchTracker();
                    touchTracker.clear();
                    touchTracker.addMovement(ev);
                    isDragging = false;
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = ev.getActionIndex();
                activePointerId = ev.getPointerId(idx);
                downTouchX = ev.getX(idx);
                downTouchY = ev.getY(idx);
                lastTouchY = downTouchY;
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int idx = ev.findPointerIndex(activePointerId);
                if (idx < 0) { break; }
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                float dx = x - downTouchX;
                float dy = y - downTouchY;
                float absDx = Math.abs(dx);
                float absDy = Math.abs(dy);

                // Yield strictly rightward drags for Wear OS windowSwipeToDismiss
                if (dx > 0f && absDx > touchSlop && absDx > absDy * 1.15f) {
                    horizontalYield = true;
                    isDragging = false;
                    return false;
                }
                float reqSlop = touchStartedInBezel ? touchSlop * 1.6f : touchSlop;
                if (absDy > reqSlop && getMaxScroll() > 0f) {
                    isDragging = true;
                    flingScroller.abortAnimation();
                    // Subtract slop for zero-stutter first drag frame
                    lastTouchY = y - Math.signum(dy) * Math.min(absDy, reqSlop * 0.5f);
                    scrollRemainderY = 0f;
                    reclaimFocusFromDescendant();
                    ensureTouchTracker();
                    touchTracker.addMovement(ev);
                    ViewParent parent = getParent();
                    if (parent != null) { parent.requestDisallowInterceptTouchEvent(true); }
                }
                break;
            }
        }
        return isDragging;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (getMaxScroll() <= 0f && !isDragging) {
            return false;
        }
        ensureTouchTracker();
        int act = ev.getActionMasked();
        switch (act) {
            case MotionEvent.ACTION_DOWN: {
                activePointerId = ev.getPointerId(0);
                downTouchX = ev.getX(0);
                downTouchY = ev.getY(0);
                lastTouchY = downTouchY;
                scrollRemainderY = 0f;
                horizontalYield = false;
                touchTracker.clear();
                touchTracker.addMovement(ev);
                if (!isInBezelEdgeZone(downTouchX, downTouchY)) {
                    flingScroller.abortAnimation();
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = ev.getActionIndex();
                activePointerId = ev.getPointerId(idx);
                downTouchX = ev.getX(idx);
                downTouchY = ev.getY(idx);
                lastTouchY = downTouchY;
                scrollRemainderY = 0f;
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = ev.getActionIndex();
                int pid = ev.getPointerId(idx);
                if (pid == activePointerId) {
                    int newIdx = idx == 0 ? 1 : 0;
                    if (newIdx < ev.getPointerCount()) {
                        activePointerId = ev.getPointerId(newIdx);
                        lastTouchY = ev.getY(newIdx);
                        scrollRemainderY = 0f;
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                touchTracker.addMovement(ev);
                int idx = ev.findPointerIndex(activePointerId);
                if (idx < 0) { break; }
                float x = ev.getX(idx);
                float y = ev.getY(idx);
                float xFrac = getWidth() > 0 ? clamp(x / getWidth(), 0f, 1f) : 0.5f;
                if (!isDragging) {
                    float dy0 = y - downTouchY;
                    if (Math.abs(dy0) > touchSlop) {
                        isDragging = true;
                        flingScroller.abortAnimation();
                        lastTouchY = y - Math.signum(dy0) * touchSlop * 0.5f;
                        scrollRemainderY = 0f;
                        reclaimFocusFromDescendant();
                        ViewParent p = getParent();
                        if (p != null) { p.requestDisallowInterceptTouchEvent(true); }
                    } else {
                        break;
                    }
                }

                float dy = y - lastTouchY; // finger down => positive => scroll up / pull top
                lastTouchY = y;
                int vh = Math.max(1, getHeight());
                float maxY = getMaxScroll();

                // 1. Let active native EdgeEffect consume reverse peel-back before scrolling
                if (useNativeStretch) {
                    if (topEdge.getDistance() > 0f && dy != 0f) {
                        float consumed = pullEdgeByDistance(true, dy / vh, xFrac);
                        dy -= consumed * vh;
                    } else if (bottomEdge.getDistance() > 0f && dy != 0f) {
                        float consumed = pullEdgeByDistance(false, -dy / vh, 1f - xFrac);
                        dy += consumed * vh;
                    }
                }

                // 2. Scroll within [0, maxY]
                float scrollDelta = -dy + scrollRemainderY;
                int intDelta = Math.round(scrollDelta);
                scrollRemainderY = scrollDelta - intDelta;
                int curY = getScrollY();
                int targetY = Math.round(clamp(curY + intDelta, 0f, maxY));
                int applied = targetY - curY;
                if (applied != 0) {
                    scrollTo(0, targetY);
                    resetLimitGuardsIfAway(targetY, maxY);
                }

                // 3. Feed leftover boundary pull into native EdgeEffect stretch (zero touch haptics!)
                float leftover = intDelta - applied; // negative => past top, positive => past bottom
                if (Math.abs(leftover) > 0.5f) {
                    if (useNativeStretch) {
                        if (leftover < 0f && curY <= 0) {
                            pullEdgeByDistance(true, -leftover / vh, xFrac);
                        } else if (leftover > 0f && curY >= Math.round(maxY)) {
                            pullEdgeByDistance(false, leftover / vh, 1f - xFrac);
                        }
                    } else {
                        float pull = fbOverscroll - leftover * 0.42f;
                        fbOverscroll = clamp(pull, -18f * density, 18f * density);
                        applyFbOverscroll();
                    }
                }
                if (aurora != null) { aurora.notifyInteraction(); }
                notifyHud(true);
                break;
            }
            case MotionEvent.ACTION_UP: {
                touchTracker.addMovement(ev);
                touchTracker.computeCurrentVelocity(1000, maxFlingVel);
                float yVel = touchTracker.getYVelocity(activePointerId); // finger down => positive
                boolean wasDrag = isDragging;
                isDragging = false;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                recycleTouchTracker();

                if (useNativeStretch) {
                    boolean handledEdge = false;
                    if (topEdge.getDistance() > 0f) {
                        if (yVel > minFlingVel) {
                            topEdge.onAbsorb(Math.round(clamp(yVel, 280f * density, 2800f * density)));
                        } else {
                            topEdge.onRelease();
                        }
                        handledEdge = true;
                    }
                    if (bottomEdge.getDistance() > 0f) {
                        if (-yVel > minFlingVel) {
                            bottomEdge.onAbsorb(Math.round(clamp(-yVel, 280f * density, 2800f * density)));
                        } else {
                            bottomEdge.onRelease();
                        }
                        handledEdge = true;
                    }
                    if (!handledEdge && wasDrag && Math.abs(yVel) >= minFlingVel) {
                        startFling(Math.round(-yVel));
                    }
                    postInvalidateOnAnimation();
                    scheduleHudStretchSync();
                } else {
                    if (Math.abs(fbOverscroll) > 0.5f) {
                        ensurePhysicsLoop();
                    } else if (wasDrag && Math.abs(yVel) >= minFlingVel) {
                        startFling(Math.round(-yVel));
                    }
                }
                if (!wasDrag) {
                    reclaimFocusFromDescendant();
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                isDragging = false;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                recycleTouchTracker();
                releaseEdges();
                if (!useNativeStretch) { ensurePhysicsLoop(); }
                break;
            }
        }
        return true;
    }

    private void startFling(int velocityY) {
        if (velocityY == 0) { return; }
        flingDir = velocityY > 0 ? 1 : -1;
        flingScroller.abortAnimation();
        // Unbounded virtual range lets OverScroller preserve real velocity into wall for EdgeEffect.onAbsorb()
        flingScroller.fling(0, getScrollY(), 0, velocityY,
                0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
        ensurePhysicsLoop();
    }

    /** 原生 AOSP 1:1 跟手直移 + historical samples + DifferentialMotionFling 滚轮入口 */
    public boolean handleRotaryEvent(MotionEvent ev) {
        if (ev == null || ev.getActionMasked() != MotionEvent.ACTION_SCROLL
                || !isAttachedToWindow() || !isShown() || getWindowVisibility() != VISIBLE) {
            return false;
        }
        boolean isRotary = ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER);
        boolean isPointerScroll = !isRotary && ev.isFromSource(InputDevice.SOURCE_CLASS_POINTER);
        if (!isRotary && !isPointerScroll) { return false; }

        int axis = isRotary ? MotionEvent.AXIS_SCROLL : MotionEvent.AXIS_VSCROLL;
        float axisSum = 0f;
        int hist = ev.getHistorySize();
        for (int i = 0; i < hist; i++) {
            axisSum += ev.getHistoricalAxisValue(axis, i);
        }
        axisSum += ev.getAxisValue(axis);
        float raw = -axisSum; // clockwise => positive scroll down
        if (Math.abs(raw) < 0.00001f) {
            return isRotary; // swallow zero-delta rotary events so ScrollView doesn't steal them
        }

        reclaimFocusFromDescendant();

        int devId = ev.getDeviceId();
        int source = ev.getSource();
        long eventTime = ev.getEventTime();
        long uptime = SystemClock.uptimeMillis();
        float scrollFactor = defaultScrollFactor;
        float deltaPx = raw * scrollFactor;

        boolean streamBroken = (devId != lastRotaryDevId || source != lastRotarySource || axis != lastRotaryAxis)
                || (eventTime - lastRotaryEventTimeMs > 120L)
                || (lastRotaryDelta * deltaPx < 0f);
        if (streamBroken) {
            ensureRotaryTracker();
            rotaryTracker.clear();
            flingScroller.abortAnimation();
            rotaryRemainderY = 0f;
            rotaryDetentAcc = 0f;
            if (lastRotaryDelta * deltaPx < 0f) {
                removeCallbacks(rotaryReleaseRunnable);
                rotaryHoldingEdge = false;
                rotaryEdgeDir = 0;
            }
        }
        lastRotaryDevId = devId;
        lastRotarySource = source;
        lastRotaryAxis = axis;
        lastRotaryEventTimeMs = eventTime;
        lastRotaryUptimeMs = uptime;
        lastRotaryDelta = deltaPx;

        float maxY = getMaxScroll();
        int vh = Math.max(1, getHeight());
        int curY = getScrollY();

        // 1. Reverse unwind active edge stretch first
        if (useNativeStretch) {
            if (topEdge.getDistance() > 0f && deltaPx > 0f) {
                float consumed = pullEdgeByDistance(true, -deltaPx / (vh * 1.4f), 0.5f);
                deltaPx -= Math.abs(consumed) * vh * 1.4f;
                if (deltaPx < 0f) { deltaPx = 0f; }
            } else if (bottomEdge.getDistance() > 0f && deltaPx < 0f) {
                float consumed = pullEdgeByDistance(false, deltaPx / (vh * 1.4f), 0.5f);
                deltaPx += Math.abs(consumed) * vh * 1.4f;
                if (deltaPx > 0f) { deltaPx = 0f; }
            }
        } else if (Math.abs(fbOverscroll) > 0.4f && fbOverscroll * deltaPx > 0f) {
            fbOverscroll *= 0.4f;
            applyFbOverscroll();
        }

        // 2. Immediate 0ms sub-pixel 1:1 scroll
        if (rotaryRemainderY * deltaPx < 0f) { rotaryRemainderY = 0f; }
        float totalPx = deltaPx + rotaryRemainderY;
        int wantDelta = Math.round(totalPx);
        rotaryRemainderY = totalPx - wantDelta;

        int targetY = Math.round(clamp(curY + wantDelta, 0f, maxY));
        int applied = targetY - curY;
        if (applied != 0) {
            removeCallbacks(rotaryReleaseRunnable);
            rotaryHoldingEdge = false;
            rotaryEdgeDir = 0;
            scrollTo(0, targetY);
            resetLimitGuardsIfAway(targetY, maxY);
            fireRotaryProgress(devId, source, axis, applied);
        }

        // 3. Smooth damped rotary boundary hold (zero sawtooth jitter, once-per-wall haptic!)
        boolean atTopWall = (targetY <= 0 && deltaPx < 0f);
        boolean atBottomWall = (targetY >= Math.round(maxY) && deltaPx > 0f);
        if (atTopWall || atBottomWall) {
            flingScroller.abortAnimation();
            rotaryInputThisFrame = false;
            boolean isTop = atTopWall;
            removeCallbacks(rotaryReleaseRunnable);
            postDelayed(rotaryReleaseRunnable, ROTARY_RELEASE_DELAY_MS);
            if (!rotaryHoldingEdge) {
                rotaryEdgeTarget = getEdgeDist(isTop);
                if (useNativeStretch) {
                    (isTop ? topEdge : bottomEdge).onPullDistance(0f, 0.5f);
                }
            }
            rotaryHoldingEdge = true;
            rotaryEdgeDir = isTop ? 1 : -1;
            float rawPull = Math.abs(deltaPx) / (vh * 1.9f);
            float headroom = Math.max(0.10f, 1f - rotaryEdgeTarget / MAX_ROTARY_STRETCH);
            rotaryEdgeTarget = clamp(rotaryEdgeTarget + rawPull * headroom, 0f, MAX_ROTARY_STRETCH);
            fireRotaryLimitOnce(devId, source, axis, isTop);
            ensurePhysicsLoop();
        } else {
            // 4. Prime native DifferentialMotionFling handoff (API 34+ getAxisVelocity)
            ensureRotaryTracker();
            rotaryTracker.addMovement(ev);
            if (Build.VERSION.SDK_INT >= 34 && rotaryTracker.isAxisSupported(axis)) {
                ViewConfiguration vc = ViewConfiguration.get(getContext());
                int rMin = vc.getScaledMinimumFlingVelocity(devId, axis, source);
                int rMax = vc.getScaledMaximumFlingVelocity(devId, axis, source);
                if (rMin != Integer.MAX_VALUE && rMax != Integer.MIN_VALUE) {
                    rotaryTracker.computeCurrentVelocity(1000, Float.MAX_VALUE);
                    float velPx = -rotaryTracker.getAxisVelocity(axis) * scrollFactor;
                    if (Math.abs(velPx) >= rMin) {
                        float clampedV = clamp(velPx, -rMax, rMax);
                        rotaryInputThisFrame = true;
                        flingDir = clampedV > 0f ? 1 : -1;
                        flingScroller.abortAnimation();
                        flingScroller.fling(0, getScrollY(), 0, Math.round(clampedV),
                                0, 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
                        ensurePhysicsLoop();
                    } else {
                        flingScroller.abortAnimation();
                    }
                }
            }
        }

        if (aurora != null) { aurora.notifyInteraction(); }
        notifyHud(true);
        return true;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_SCROLL
                && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            return handleRotaryEvent(ev);
        }
        return super.onGenericMotionEvent(ev);
    }

    @Override
    public void requestChildFocus(View child, View focused) {
        flingScroller.abortAnimation();
        super.requestChildFocus(child, focused);
    }

    @Override
    public void computeScroll() {
        // Prevent superclass ScrollView's private mScroller from fighting our physicsTicker
        if (isDragging || rotaryHoldingEdge || !flingScroller.isFinished()) {
            return;
        }
        super.computeScroll();
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        if (aurora != null) { aurora.setScrollOffset(t); }
        applyCircularTransforms();
        boolean active = isDragging || rotaryHoldingEdge || !flingScroller.isFinished()
                || (SystemClock.uptimeMillis() - lastRotaryUptimeMs < ROTARY_FLING_IDLE_MS);
        notifyHud(active);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        float maxY = getMaxScroll();
        if (getScrollY() > Math.round(maxY)) {
            scrollTo(0, Math.round(maxY));
        }
        applyCircularTransforms();
        notifyHud(false);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) {
            physicsRunning = false;
            lastFrameNanos = 0L;
            Choreographer.getInstance().removeFrameCallback(physicsTicker);
            removeCallbacks(rotaryReleaseRunnable);
            removeCallbacks(hudStretchSyncRunnable);
            hudSyncPending = false;
            flingScroller.abortAnimation();
            rotaryHoldingEdge = false;
            rotaryEdgeDir = 0;
            fingerDown = false;
            isDragging = false;
            horizontalYield = false;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            recycleTouchTracker();
            recycleRotaryTracker();
            if (useNativeStretch) {
                topEdge.finish();
                bottomEdge.finish();
            } else {
                fbOverscroll = 0f;
                fbOverscrollVel = 0f;
                if (getChildCount() > 0) { getChildAt(0).setTranslationY(0f); }
            }
            lastReportedStretch = 0f;
            notifyHud(false);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        physicsRunning = false;
        Choreographer.getInstance().removeFrameCallback(physicsTicker);
        removeCallbacks(rotaryReleaseRunnable);
        removeCallbacks(hudStretchSyncRunnable);
        hudSyncPending = false;
        recycleTouchTracker();
        recycleRotaryTracker();
        if (useNativeStretch) {
            topEdge.finish();
            bottomEdge.finish();
        }
        super.onDetachedFromWindow();
    }

    /** 圆形表盘边缘弧形缩放（固定中心 pivotY，消除点按竖向跳动；跳过屏外子 View 提升 60/120fps） */
    public void applyCircularTransforms() {
        if (getChildCount() == 0) { return; }
        View inner = getChildAt(0);
        if (!(inner instanceof ViewGroup)) { return; }
        ViewGroup vg = (ViewGroup) inner;
        int vh = getHeight();
        if (vh <= 0) { return; }
        int sy = getScrollY();
        float centerY = vh * 0.5f;
        float halfH = vh * 0.5f;
        boolean shortUnscrollable = getMaxScroll() <= 4f;

        for (int i = 0; i < vg.getChildCount(); i++) {
            View child = vg.getChildAt(i);
            if (child.getVisibility() != VISIBLE) { continue; }
            int childH = child.getHeight();
            if (childH <= 0) { continue; }
            WatchMotion.State st = WatchMotion.of(child);

            if (!isRound || shortUnscrollable) {
                if (Math.abs(st.circScale - 1f) > 0.001f || Math.abs(st.circAlpha - 1f) > 0.001f || Math.abs(st.circTransY) > 0.1f) {
                    st.circScale = 1f;
                    st.circAlpha = 1f;
                    st.circTransY = 0f;
                    child.setPivotX(child.getWidth() * 0.5f);
                    child.setPivotY(childH * 0.5f);
                    st.apply(child);
                }
                continue;
            }

            float childTop = inner.getTop() + child.getTop() - sy;
            if (childTop + childH < -vh * 0.25f || childTop > vh * 1.25f) {
                continue;
            }

            float coreHalf = Math.min(childH * 0.5f, vh * 0.24f);
            float nearestCy = clamp(centerY, childTop + coreHalf, childTop + childH - coreHalf);
            float signed = clamp((nearestCy - centerY) / halfH, -1f, 1f);
            float absN = Math.abs(signed);

            float t = clamp((absN - 0.26f) / 0.72f, 0f, 1f);
            float curve = t * t * (3f - 2f * t);
            float alphaT = clamp((absN - 0.42f) / 0.56f, 0f, 1f);
            float alphaCurve = alphaT * alphaT * (3f - 2f * alphaT);

            float scale = 1f - 0.28f * curve;
            float alpha = 1f - 0.65f * alphaCurve;
            float pT = clamp(signed / 0.28f, -1f, 1f);
            float tuckY = -pT * (Math.min(childH, vh * 0.45f) * 0.5f) * (1f - scale);

            child.setPivotX(child.getWidth() * 0.5f);
            child.setPivotY(childH * 0.5f); // Always center pivot so tap pressScale never jumps!
            if (Math.abs(st.circScale - scale) > 0.001f
                    || Math.abs(st.circAlpha - alpha) > 0.002f
                    || Math.abs(st.circTransY - tuckY) > 0.1f) {
                st.circScale = scale;
                st.circAlpha = alpha;
                st.circTransY = tuckY;
                st.apply(child);
            }
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}