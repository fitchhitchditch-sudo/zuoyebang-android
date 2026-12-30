package com.lzu.cxhw;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ScrollView;

/**
 * 全面屏沉浸式适配：
 * 让流动极光背景完整铺满状态栏与底部手势条区域（彻底消除上下留白），
 * 同时自动给 ScrollView 内容与底部悬浮坞补齐安全区 Insets，避免内容被状态栏或小白条遮挡。
 */
public final class EdgeToEdge {

    private EdgeToEdge() {
    }

    public static void apply(Activity act, final View scrollView, final View floatBar) {
        if (act == null) {
            return;
        }
        Window w = act.getWindow();
        if (w == null) {
            return;
        }
        if (Build.VERSION.SDK_INT < 35) {
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            w.setNavigationBarContrastEnforced(false);
            if (Build.VERSION.SDK_INT < 35) {
                w.setStatusBarContrastEnforced(false);
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            w.setAttributes(lp);
            w.setDecorFitsSystemWindows(false);
            android.view.WindowInsetsController ic = w.getInsetsController();
            if (ic != null) {
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ic.setSystemBarsAppearance(mask, mask);
            }
        } else {
            if (Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            w.getDecorView().setSystemUiVisibility(flags);
        }
        enableHighRefreshRate(w);

        final View content = act.findViewById(android.R.id.content);
        if (content == null) {
            return;
        }
        final View targetScroll = scrollView != null ? scrollView : findFirstScroll(content);
        final int origPadL = targetScroll != null ? targetScroll.getPaddingLeft() : 0;
        final int origPadT = targetScroll != null ? targetScroll.getPaddingTop() : 0;
        final int origPadR = targetScroll != null ? targetScroll.getPaddingRight() : 0;
        final int origPadB = targetScroll != null ? targetScroll.getPaddingBottom() : 0;
        final int origFloatBottom = (floatBar != null && floatBar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)
                ? ((ViewGroup.MarginLayoutParams) floatBar.getLayoutParams()).bottomMargin : 0;

        content.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int left = 0, top, right = 0, bottom, imeBottom = 0;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sys = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                    left = sys.left; top = sys.top; right = sys.right; bottom = sys.bottom;
                    imeBottom = ime.bottom;
                } else {
                    left = insets.getSystemWindowInsetLeft();
                    top = insets.getSystemWindowInsetTop();
                    right = insets.getSystemWindowInsetRight();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                if (targetScroll != null) {
                    if (targetScroll instanceof ScrollView) {
                        ((ScrollView) targetScroll).setClipToPadding(false);
                    }
                    int newL = origPadL + left;
                    int newT = origPadT + top;
                    int newR = origPadR + right;
                    int newB = origPadB + Math.max(bottom, imeBottom);
                    if (targetScroll.getPaddingLeft() != newL
                            || targetScroll.getPaddingTop() != newT
                            || targetScroll.getPaddingRight() != newR
                            || targetScroll.getPaddingBottom() != newB) {
                        targetScroll.setPadding(newL, newT, newR, newB);
                    }
                }
                if (floatBar != null && floatBar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) floatBar.getLayoutParams();
                    int newBottom = origFloatBottom + bottom;
                    if (mlp.bottomMargin != newBottom) {
                        mlp.bottomMargin = newBottom;
                        floatBar.setLayoutParams(mlp);
                    }
                }
                return insets;
            }
        });
        content.requestApplyInsets();
    }

    /** 主动向国产 ROM / SurfaceFlinger 申请当前分辨率下的最高刷新率（120Hz / 144Hz），解除非白名单包默认 60Hz 锁帧。 */
    public static void enableHighRefreshRate(Window w) {
        if (w == null) {
            return;
        }
        try {
            WindowManager wm = w.getWindowManager();
            if (wm == null) {
                return;
            }
            Display display = Build.VERSION.SDK_INT >= 30 ? w.getContext().getDisplay() : wm.getDefaultDisplay();
            if (display == null) {
                return;
            }
            Display.Mode cur = display.getMode();
            Display.Mode[] modes = display.getSupportedModes();
            if (cur == null || modes == null || modes.length == 0) {
                return;
            }
            Display.Mode best = cur;
            for (int i = 0; i < modes.length; i++) {
                Display.Mode m = modes[i];
                if (m.getPhysicalWidth() == cur.getPhysicalWidth()
                        && m.getPhysicalHeight() == cur.getPhysicalHeight()
                        && m.getRefreshRate() > best.getRefreshRate() + 0.5f) {
                    best = m;
                }
            }
            WindowManager.LayoutParams lp = w.getAttributes();
            if (lp.preferredDisplayModeId != best.getModeId()
                    || Math.abs(lp.preferredRefreshRate - best.getRefreshRate()) > 0.5f) {
                lp.preferredDisplayModeId = best.getModeId();
                lp.preferredRefreshRate = best.getRefreshRate();
                w.setAttributes(lp);
            }
        } catch (Throwable ignored) {
        }
    }

    private static View findFirstScroll(View v) {
        if (v instanceof ScrollView) {
            return v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findFirstScroll(vg.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
