package com.lzu.cxhw;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 手表作业详情页（Iter 3：模块化液态玻璃卡片，杜绝超长单卡缩暗；支持表圈/手指双模滚动）。 */
public class WatchDetailActivity extends Activity {

    private WatchAuroraView aurora;
    private WatchRotaryScrollView scrollView;
    private WatchBezelHudView hud;
    private float density;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        density = dm.density;
        int sw = dm.widthPixels;
        int sh = dm.heightPixels;
        int padH = Math.max(dp(20), Math.round(sw * 0.10f));
        int padTop = Math.max(dp(44), Math.round(sh * 0.21f));
        int padBottom = Math.max(dp(50), Math.round(sh * 0.24f));

        String key = getIntent() == null ? "" : getIntent().getStringExtra("key");
        WatchStore.Item target = null;
        for (WatchStore.Item it : WatchStore.loadItems(this)) {
            if (it.key.equals(key) || it.aliasKeys.contains(key)) { target = it; break; }
        }

        FrameLayout root = new FrameLayout(this);
        aurora = new WatchAuroraView(this);
        root.addView(aurora, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        scrollView = new WatchRotaryScrollView(this);
        scrollView.bindAurora(aurora);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(padH, padTop, padH, padBottom);

        if (target == null) {
            LinearLayout emptyCard = makeGlassCard();
            TextView tv = new TextView(this);
            tv.setText("条目已不在待办中");
            tv.setGravity(Gravity.CENTER);
            tv.setTextColor(0xFF261F3E);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setTypeface(WatchMotion.FONT_MEDIUM);
            emptyCard.addView(tv);
            addCard(box, emptyCard);
        } else {
            final WatchStore.Item it = target;

            // 1. 头部信息卡
            LinearLayout headerCard = makeGlassCard();
            TextView tSrc = new TextView(this);
            tSrc.setText(it.src + (it.course.length() > 0 ? " · " + it.course : ""));
            tSrc.setTextColor(0xFF4838B8);
            tSrc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            tSrc.setTypeface(WatchMotion.FONT_BOLD);
            headerCard.addView(tSrc);

            TextView tName = new TextView(this);
            tName.setText(it.name.length() > 0 ? it.name : it.course);
            tName.setTextColor(0xFF221B3A);
            tName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            tName.setTypeface(WatchMotion.FONT_BOLD);
            tName.setLineSpacing(0f, 1.18f);
            tName.setPadding(0, dp(4), 0, dp(7));
            headerCard.addView(tName);

            TextView tDl = new TextView(this);
            tDl.setText(it.deadlineMs > 0L
                    ? ("截止 " + WatchStore.fmtShortTime(it.deadlineMs) + " · " + WatchStore.fmtCountdown(it.deadlineMs))
                    : "未设截止时间");
            tDl.setTextColor(WatchStore.urgencyTextColor(it.deadlineMs, false));
            tDl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            tDl.setTypeface(WatchMotion.FONT_BOLD);
            tDl.setBackground(makePillBg(WatchStore.urgencyPillBg(it.deadlineMs), 99f));
            tDl.setPadding(dp(8), dp(3), dp(8), dp(3));
            headerCard.addView(tDl, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addCard(box, headerCard);

            // 2. AI 要点卡（独立分段）
            if (it.summary.length() > 0) {
                LinearLayout sumCard = makeGlassCard();
                sumCard.addView(makeSectionBadge("AI 要点", 0xFF4838B8, 0x1F6A5BFF),
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView tSum = new TextView(this);
                tSum.setText(it.summary);
                tSum.setTextColor(0xFF2D254A);
                tSum.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                tSum.setTypeface(WatchMotion.FONT_REGULAR);
                tSum.setLineSpacing(0f, 1.25f);
                tSum.setPadding(0, dp(6), 0, 0);
                sumCard.addView(tSum);
                addCard(box, sumCard);
            }

            // 3. 作业详情卡（独立分段）
            if (it.detail.length() > 0) {
                LinearLayout detCard = makeGlassCard();
                detCard.addView(makeSectionBadge("作业详情", 0xFF5D537D, 0x1A5D537D),
                        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView tDet = new TextView(this);
                tDet.setText(it.detail);
                tDet.setTextColor(0xFF433A63);
                tDet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                tDet.setTypeface(WatchMotion.FONT_REGULAR);
                tDet.setLineSpacing(0f, 1.25f);
                tDet.setPadding(0, dp(6), 0, 0);
                detCard.addView(tDet);
                addCard(box, detCard);
            }

            final TextView btnNag = new TextView(this);
            final boolean[] nagOn = new boolean[]{WatchStore.isItemNagOn(this, it)};
            btnNag.setText(nagOn[0] ? "到点狂催：已开启" : "开启到点狂催");
            btnNag.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_bell, 0, 0, 0);
            btnNag.setCompoundDrawablePadding(dp(5));
            btnNag.setGravity(Gravity.CENTER);
            btnNag.setMinimumHeight(dp(48));
            btnNag.setTextColor(0xFF3E3466);
            btnNag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            btnNag.setTypeface(WatchMotion.FONT_MEDIUM);
            btnNag.setBackgroundResource(R.drawable.bg_watch_ghost);
            btnNag.setPadding(dp(12), dp(10), dp(12), dp(10));
            LiquidGlass.attach(btnNag, 99f, true, aurora, LiquidGlass.MODE_GHOST);
            btnNag.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    nagOn[0] = !nagOn[0];
                    WatchStore.toggleItemNag(WatchDetailActivity.this, it.key, nagOn[0]);
                    btnNag.setText(nagOn[0] ? "到点狂催：已开启" : "开启到点狂催");
                    if (nagOn[0] && android.os.Build.VERSION.SDK_INT >= 33 && !WatchNotifier.hasPermission(WatchDetailActivity.this)) {
                        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 303);
                    }
                    Toast.makeText(WatchDetailActivity.this,
                            nagOn[0] ? "已开启：截止前 8 小时内逐步升级提醒" : "已关闭该作业的狂催",
                            Toast.LENGTH_SHORT).show();
                }
            });
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = dp(2);
            nlp.bottomMargin = dp(7);
            box.addView(btnNag, nlp);

            final WatchLiquidButton btnDone = new WatchLiquidButton(this);
            btnDone.setText("标为已完成");
            btnDone.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_check, 0, 0, 0);
            btnDone.setCompoundDrawablePadding(dp(5));
            btnDone.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    btnDone.setEnabled(false);
                    btnDone.setText("正在同步…");
                    PhoneSyncClient.markDoneOnPhone(WatchDetailActivity.this, it.key);
                    Toast.makeText(WatchDetailActivity.this, "已标为完成（同步手机中）", Toast.LENGTH_SHORT).show();
                    finish();
                }
            });
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(2);
            dlp.bottomMargin = dp(7);
            box.addView(btnDone, dlp);
        }

        TextView btnBack = new TextView(this);
        btnBack.setText("返回");
        btnBack.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_arrow_back, 0, 0, 0);
        btnBack.setCompoundDrawablePadding(dp(5));
        btnBack.setGravity(Gravity.CENTER);
        btnBack.setMinimumHeight(dp(48));
        btnBack.setTextColor(0xFF3E3466);
        btnBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnBack.setTypeface(WatchMotion.FONT_MEDIUM);
        btnBack.setBackgroundResource(R.drawable.bg_watch_ghost);
        btnBack.setPadding(dp(12), dp(10), dp(12), dp(10));
        LiquidGlass.attach(btnBack, 99f, true, aurora, LiquidGlass.MODE_GHOST);
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        box.addView(btnBack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scrollView.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        hud = new WatchBezelHudView(this);
        scrollView.bindHud(hud);
        root.addView(hud, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        scrollView.requestFocus();
    }

    private LinearLayout makeGlassCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_watch_card);
        card.setPadding(dp(12), dp(11), dp(12), dp(11));
        LiquidGlass.attach(card, 22f, false, aurora, LiquidGlass.MODE_CARD);
        return card;
    }

    private void addCard(LinearLayout parent, View card) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        parent.addView(card, lp);
    }

    private TextView makeSectionBadge(String label, int fg, int bg) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTypeface(WatchMotion.FONT_BOLD);
        tv.setBackground(makePillBg(bg, 99f));
        tv.setPadding(dp(7), dp(2), dp(7), dp(2));
        return tv;
    }

    private GradientDrawable makePillBg(int color, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radiusDp * density);
        return gd;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (aurora != null) { aurora.setPaused(false); }
        if (hud != null) { hud.refreshTime(); }
        if (scrollView != null) { scrollView.requestFocus(); }
    }

    @Override
    protected void onPause() {
        if (aurora != null) { aurora.setPaused(true); }
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && scrollView != null) { scrollView.requestFocus(); }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 303 && grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            WatchRemindScheduler.rescheduleAll(this);
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        if (scrollView != null && scrollView.handleRotaryEvent(ev)) {
            if (!scrollView.isFocused()) { scrollView.requestFocus(); }
            return true;
        }
        return super.onGenericMotionEvent(ev);
    }

    private int dp(float v) { return Math.round(v * density); }
}