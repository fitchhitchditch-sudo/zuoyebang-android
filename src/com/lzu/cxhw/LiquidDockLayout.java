package com.lzu.cxhw;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

/**
 * 零卡顿底部悬浮真实液态玻璃操作坞（v2.13 GPU RenderNode + RenderEffect 1:1 链式毛玻璃）：
 * - 彻底移除 CPU 降采样 Bitmap、getPixels/setPixels 软模糊与纹理上传；
 * - 底层极光与 1~3 张可见相交卡片直接录制进 GPU RenderNode 展示列表；
 * - 经系统级 RenderEffect.createBlurEffect 真实高斯模糊后链入 AGSL 曲边折射 + RGB 色散着色器，全程纯 GPU 合成；
 * - 向子按钮（LiquidButton「⚡ 立即同步」）直接共享 rawNode，实现零 CPU 开销的一体化真毛玻璃。
 */
public class LiquidDockLayout extends LinearLayout {

    private static final class GpuDock {
        final RenderNode rawNode = new RenderNode("dockRaw");
        final RenderNode blurredNode = new RenderNode("dockBlurred");
        final RenderNode glassNode = new RenderNode("dockGlass");
        final RuntimeShader shader = new RuntimeShader(LiquidOptics.SHADER_DOCK_FROSTED);
        final RenderEffect blurEffect;
        int version = 0;

        GpuDock(float density) {
            float blurR = 19f * density;
            blurEffect = RenderEffect.createBlurEffect(blurR, blurR, Shader.TileMode.MIRROR);
            blurredNode.setRenderEffect(blurEffect);
        }

        void configure(int w, int h, float density) {
            rawNode.setPosition(0, 0, w, h);
            blurredNode.setPosition(0, 0, w, h);
            glassNode.setPosition(0, 0, w, h);
            shader.setFloatUniform("size", (float) w, (float) h);
            shader.setFloatUniform("density", density);
            glassNode.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "backdrop"));
        }

        void record(LiquidDockLayout owner, int w, int h) {
            RecordingCanvas rc = rawNode.beginRecording(w, h);
            rc.drawColor(0xFFF6F2FF);

            owner.getLocationInWindow(owner.myLoc);
            int dockLeft = owner.myLoc[0];
            int dockTop = owner.myLoc[1];
            int dockBottom = dockTop + h;

            if (owner.auroraSource != null
                    && owner.auroraSource.getWidth() > 0
                    && owner.auroraSource.getHeight() > 0) {
                owner.auroraSource.getLocationInWindow(owner.srcLoc);
                rc.save();
                rc.translate(owner.srcLoc[0] - dockLeft, owner.srcLoc[1] - dockTop);
                owner.auroraSource.draw(rc);
                rc.restore();
            }

            ViewGroup list = owner.listContainer;
            if (list != null && list.getVisibility() == VISIBLE && list.getAlpha() >= 0.05f) {
                int count = list.getChildCount();
                int drawn = 0;
                for (int i = 0; i < count; i++) {
                    View child = list.getChildAt(i);
                    if (child.getVisibility() != VISIBLE || child.getHeight() <= 0 || child.getAlpha() < 0.05f) {
                        continue;
                    }
                    child.getLocationInWindow(owner.srcLoc);
                    int ct = owner.srcLoc[1];
                    int cb = ct + child.getHeight();
                    if (cb < dockTop - 24 || ct > dockBottom + 24) {
                        continue;
                    }
                    rc.save();
                    rc.translate(owner.srcLoc[0] - dockLeft, ct - dockTop);
                    child.draw(rc);
                    rc.restore();
                    drawn++;
                    if (drawn >= 3) {
                        break;
                    }
                }
            }
            rawNode.endRecording();

            RecordingCanvas brc = blurredNode.beginRecording(w, h);
            brc.drawRenderNode(rawNode);
            blurredNode.endRecording();

            RecordingCanvas grc = glassNode.beginRecording(w, h);
            grc.drawRenderNode(blurredNode);
            glassNode.endRecording();
            version++;
        }

        void drawGlass(Canvas canvas) {
            canvas.drawRenderNode(glassNode);
        }
    }

    private final float density;
    private final Paint fallbackBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final int[] myLoc = new int[2];
    private final int[] srcLoc = new int[2];

    private GpuDock gpu;
    private View auroraSource;
    private ViewGroup listContainer;
    private boolean capturing = false;
    private boolean backdropDirty = true;
    private long lastCaptureMs = 0L;

    public LiquidDockLayout(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    public LiquidDockLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    public LiquidDockLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        init();
    }

    private void init() {
        setWillNotDraw(false);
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
        fallbackBg.setColor(0xE0FAF8FF);
        fallbackRim.setStyle(Paint.Style.STROKE);
        fallbackRim.setStrokeWidth(1.2f * density);
        fallbackRim.setColor(0xF5FFFFFF);
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                gpu = new GpuDock(density);
            } catch (Throwable t) {
                Logx.w("dock AGSL init failed: " + t);
                gpu = null;
            }
        }
    }

    /** 绑定底层流动极光与当前可见列表页容器（仅录制与底栏垂直相交的 1~3 张卡片）。 */
    public void setBackdropTargets(View aurora, ViewGroup list) {
        this.auroraSource = aurora;
        this.listContainer = list;
        refreshBackdrop();
    }

    public void refreshBackdrop() {
        backdropDirty = true;
        lastCaptureMs = 0L;
        invalidate();
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            if (c instanceof LiquidButton) {
                c.invalidate();
            }
        }
    }

    Object getBlurredRenderNode() {
        return gpu != null ? gpu.blurredNode : null;
    }

    int getBackdropVersion() {
        return gpu != null ? gpu.version : 0;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && gpu != null) {
            gpu.configure(w, h, density);
            backdropDirty = true;
            lastCaptureMs = 0L;
        }
    }

    private void captureBackdropGpu(int w, int h) {
        if (capturing || gpu == null) {
            return;
        }
        capturing = true;
        try {
            gpu.record(this, w, h);
            backdropDirty = false;
            lastCaptureMs = SystemClock.uptimeMillis();
        } catch (Throwable ignored) {
        } finally {
            capturing = false;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && gpu != null && canvas.isHardwareAccelerated()) {
            long now = SystemClock.uptimeMillis();
            if (backdropDirty || now - lastCaptureMs >= 180L) {
                captureBackdropGpu(w, h);
            }
            gpu.drawGlass(canvas);
        } else {
            float r = h * 0.5f;
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, r, r, fallbackBg);
            float half = 0.6f * density;
            rect.inset(half, half);
            canvas.drawRoundRect(rect, r, r, fallbackRim);
        }
    }
}
