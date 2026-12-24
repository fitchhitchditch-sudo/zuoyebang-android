package com.lzu.cxhw;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 真正的 iOS 26 悬浮液态玻璃菜单（对照参考视频重构长按菜单）：
 * - 彻底告别生硬丑陋的系统 AlertDialog；
 * - 精致 248dp 宽圆角液态玻璃胶囊面板 + 极细 0.6dp 分割线 + 双角度玻璃高光描边；
 * - 进场：从指尖位置以舒缓 Q 弹的 iOS 26 弹簧（520ms, ~7.5% 果冻过冲）灵动弹出；
 * - 退场：点击选项或外部空白时，平滑缩放回弹消散（210ms），不再一帧生硬消失。
 */
public final class LiquidMenu {

    public interface OnPick {
        void onPick(int index);
    }

    private LiquidMenu() {
    }

    public static void show(Context ctx, String title, String[] labels, boolean[] dangerFlags,
                            final int rawX, final int rawY, final OnPick cb) {
        final float d = ctx.getResources().getDisplayMetrics().density;
        final int[] dismissed = new int[]{0};

        final Dialog dlg = new Dialog(ctx);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCanceledOnTouchOutside(true);

        // 外层全屏透明容器，用来优雅接管外部点击收起动画
        final FrameLayout root = new FrameLayout(ctx);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_dialog_glass);
        card.setElevation(18f * d);
        LiquidGlass.attach(card, 26f, false, null);

        final Runnable animateOut = new Runnable() {
            @Override
            public void run() {
                if (dismissed[0] != 0) {
                    return;
                }
                dismissed[0] = 1;
                if (Glass.motionOff(ctx)) {
                    try {
                        dlg.dismiss();
                    } catch (Throwable ignored) {
                    }
                    return;
                }
                card.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                card.animate().cancel();
                card.animate()
                        .scaleX(0.56f).scaleY(0.48f).alpha(0f)
                        .setDuration(200L)
                        .setInterpolator(new AccelerateInterpolator(1.5f))
                        .setListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                card.setLayerType(View.LAYER_TYPE_NONE, null);
                                try {
                                    dlg.dismiss();
                                } catch (Throwable ignored) {
                                }
                            }
                        })
                        .start();
            }
        };

        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                animateOut.run();
            }
        });

        // 标题行
        if (title != null && title.trim().length() > 0) {
            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(title.trim());
            tvTitle.setTextSize(12.5f);
            tvTitle.setTextColor(0xFF7C7397);
            tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tvTitle.setMaxLines(1);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            tvTitle.setPadding(Math.round(18 * d), Math.round(14 * d), Math.round(18 * d), Math.round(10 * d));
            card.addView(tvTitle);

            View div = new View(ctx);
            div.setBackgroundColor(0x162A2342);
            card.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(0.6f * d))));
        }

        // 菜单项
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            final boolean isDanger = dangerFlags != null && i < dangerFlags.length && dangerFlags[i];
            if (i > 0) {
                View div = new View(ctx);
                div.setBackgroundColor(0x142A2342);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(0.6f * d)));
                dlp.leftMargin = Math.round(16 * d);
                dlp.rightMargin = Math.round(16 * d);
                card.addView(div, dlp);
            }
            final TextView row = new TextView(ctx);
            row.setText(labels[i]);
            row.setTextSize(15.5f);
            row.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            row.setTextColor(isDanger ? 0xFFFF5263 : 0xFF2A2342);
            row.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            row.setPadding(Math.round(18 * d), Math.round(14 * d), Math.round(18 * d), Math.round(14 * d));
            row.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent ev) {
                    int a = ev.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN) {
                        v.setBackgroundColor(isDanger ? 0x18FF5263 : 0x147C6CF8);
                    } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                        v.setBackgroundColor(Color.TRANSPARENT);
                    }
                    return false;
                }
            });
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                    } catch (Throwable ignored) {
                    }
                    animateOut.run();
                    if (cb != null) {
                        v.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                cb.onPick(idx);
                            }
                        }, 150L);
                    }
                }
            });
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        int cardW = Math.round(252 * d);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(card, clp);

        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.20f);
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            w.setWindowAnimations(0);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            }
            EdgeToEdge.enableHighRefreshRate(w);
        }
        card.setAlpha(0f);
        dlg.show();

        card.post(new Runnable() {
            @Override
            public void run() {
                int sw = root.getWidth();
                int sh = root.getHeight();
                int cw = card.getWidth();
                int ch = card.getHeight();
                int margin = Math.round(16 * d);

                int left = rawX - cw / 2;
                left = Math.max(margin, Math.min(sw - cw - margin, left));
                int top = rawY - ch - Math.round(14 * d);
                boolean openUp = true;
                if (top < Math.round(72 * d)) {
                    top = rawY + Math.round(14 * d);
                    openUp = false;
                }
                top = Math.max(Math.round(56 * d), Math.min(sh - ch - Math.round(40 * d), top));

                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
                lp.leftMargin = left;
                lp.topMargin = top;
                card.setLayoutParams(lp);

                // 支点精准对齐手指落点，实现真正从指尖 Q 弹涌出的 iOS 26 菜单感
                float px = Math.max(0f, Math.min(cw, rawX - left));
                float py = openUp ? ch : 0f;
                card.setPivotX(px);
                card.setPivotY(py);

                if (Glass.motionOff(ctx)) {
                    card.setAlpha(1f);
                    return;
                }
                card.setLayerType(View.LAYER_TYPE_HARDWARE, null);
                card.setScaleX(0.26f);
                card.setScaleY(0.18f);
                card.setAlpha(0f);

                ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
                va.setDuration(520L);
                va.setInterpolator(LiquidOptics.IOS_BOUNCY_SPRING);
                va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator a) {
                        float v = (Float) a.getAnimatedValue();
                        float sx = 0.26f + 0.74f * v;
                        float sy = 0.18f + 0.82f * v;
                        card.setScaleX(sx);
                        card.setScaleY(sy);
                        float alpha = a.getAnimatedFraction() * 3.8f;
                        card.setAlpha(alpha > 1f ? 1f : alpha);
                    }
                });
                va.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        card.setScaleX(1f);
                        card.setScaleY(1f);
                        card.setAlpha(1f);
                        card.setLayerType(View.LAYER_TYPE_NONE, null);
                    }
                });
                va.start();
            }
        });
    }
}
