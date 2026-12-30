package com.lzu.cxhw;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** 手表版主界面（Iter 3：真实 AGSL 折射液态玻璃 + 弧形 HUD + 高对比度紧迫度胶囊 + 矢量图标 + 46dp 触控区）。 */
public class WatchMainActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<ValueAnimator> activeIntroAnims = new ArrayList<ValueAnimator>();
    private WatchAuroraView aurora;
    private WatchRotaryScrollView scrollView;
    private WatchBezelHudView hud;
    private LinearLayout content;
    private TextView tvSub;
    private WatchLiquidButton btnSync;
    private boolean syncing = false;
    private boolean firstResume = true;
    private boolean resumed = false;
    private int renderedVersion = -1;
    private final List<CardCountdownRef> countdownRefs = new ArrayList<CardCountdownRef>();

    private static final class CardCountdownRef {
        final TextView badge;
        final long deadlineMs;
        CardCountdownRef(TextView badge, long deadlineMs) { this.badge = badge; this.deadlineMs = deadlineMs; }
    }

    private final WatchStore.OnDataChangedListener dataListener = new WatchStore.OnDataChangedListener() {
        @Override
        public void onDataChanged(int version) {
            if (!isFinishing() && !isDestroyed() && version != renderedVersion) {
                render(false);
            }
        }
    };
    private float density;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        density = dm.density;
        int sw = dm.widthPixels;
        int sh = dm.heightPixels;

        FrameLayout root = new FrameLayout(this);
        aurora = new WatchAuroraView(this);
        root.addView(aurora, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        scrollView = new WatchRotaryScrollView(this);
        scrollView.bindAurora(aurora);

        boolean isRound = getResources().getConfiguration().isScreenRound();
        int padH = isRound ? Math.max(dp(22), Math.round(sw * 0.105f)) : dp(10);
        int padTop = isRound ? Math.max(dp(40), Math.round(sh * 0.19f)) : dp(28);
        int padBottom = isRound ? Math.max(dp(50), Math.round(sh * 0.23f)) : dp(16);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(padH, padTop, padH, padBottom);
        scrollView.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        hud = new WatchBezelHudView(this);
        scrollView.bindHud(hud);
        root.addView(hud, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        WatchNotifier.ensureChannels(this);
        WatchRemindScheduler.rescheduleAll(this);
        WatchSyncJobService.schedule(this);
        if (Build.VERSION.SDK_INT >= 33 && !WatchNotifier.hasPermission(this) && PhoneSyncClient.hasBtPermission(this)) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 303);
        }
        // push service managed in onStart()/onStop()
        render(true);
        handleDeepLink(getIntent());

        long stale = System.currentTimeMillis() - WatchStore.lastSyncAt(this);
        if (WatchStore.loadItems(this).isEmpty() || stale > 5L * 60L * 1000L) {
            if (PhoneSyncClient.hasBtPermission(this) || WatchStore.phoneIp(this).length() > 0) {
                doSync(false);
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDeepLink(intent);
    }

    private void handleDeepLink(Intent intent) {
        if (intent == null) { return; }
        String openKey = intent.getStringExtra("open_key");
        if (openKey != null && openKey.length() > 0) {
            intent.removeExtra("open_key");
            Intent di = new Intent(this, WatchDetailActivity.class);
            di.putExtra("key", openKey);
            startActivity(di);
        }
    }

    private void startPushService() {
        if (!PhoneSyncClient.hasBtPermission(this)) { return; }
        try { startService(new Intent(this, WatchPushService.class)); } catch (Throwable ignored) {}
    }

    private void stopPushService() {
        try { stopService(new Intent(this, WatchPushService.class)); } catch (Throwable ignored) {}
    }

    @Override
    protected void onStart() {
        super.onStart();
        WatchStore.addListener(dataListener);
        startPushService();
    }

    @Override
    protected void onStop() {
        WatchStore.removeListener(dataListener);
        stopPushService();
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (aurora != null) { aurora.setPaused(false); }
        if (hud != null) { hud.refreshTime(); }
        if (scrollView != null) { scrollView.requestFocus(); }
        boolean wasFirst = firstResume;
        firstResume = false;
        if (WatchStore.dataVersion() != renderedVersion) {
            render(false);
        } else if (!wasFirst) {
            refreshInPlace();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (aurora != null) { aurora.setPaused(true); }
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && scrollView != null) {
            scrollView.requestFocus();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 301) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startPushService();
                doSync(true);
            } else if (Build.VERSION.SDK_INT >= 31
                    && !shouldShowRequestPermissionRationale("android.permission.BLUETOOTH_CONNECT")) {
                Toast.makeText(this, "请在手表设置开启蓝牙权限，或到连接设置填写局域网IP", Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == 303 && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            WatchRemindScheduler.rescheduleAll(this);
        }
    }

    private String buildHeroSubtitle() {
        long last = WatchStore.lastSyncAt(this);
        String grade = WatchStore.grade(this);
        int streak = WatchStore.streak(this);
        int pend = WatchStore.pendingDoneCount(this);
        String err = WatchStore.lastSyncError(this);
        if (pend > 0) {
            return pend + "条完成待回传" + (last > 0L ? " · " + WatchStore.fmtShortTime(last) : "");
        }
        if (err.length() > 0 && last == 0L) {
            return err.length() > 14 ? err.substring(0, 14) + "…" : err;
        }
        if (last > 0L) {
            return "同步 " + WatchStore.fmtShortTime(last)
                    + (streak > 0 ? " · 连续" + streak + "天" : " · 评级" + grade);
        }
        return "轻点下方按钮同步手机";
    }

    private void refreshInPlace() {
        long now = System.currentTimeMillis();
        for (int i = 0; i < countdownRefs.size(); i++) {
            CardCountdownRef ref = countdownRefs.get(i);
            if (ref.deadlineMs > 0L && (now - ref.deadlineMs) >= 24L * 3600L * 1000L) {
                render(false);
                return;
            }
        }
        if (tvSub != null) { tvSub.setText(buildHeroSubtitle()); }
        for (int i = 0; i < countdownRefs.size(); i++) {
            CardCountdownRef ref = countdownRefs.get(i);
            ref.badge.setText(WatchStore.fmtCountdown(ref.deadlineMs));
            ref.badge.setTextColor(WatchStore.urgencyTextColor(ref.deadlineMs, false));
            ref.badge.setBackground(makePillBg(WatchStore.urgencyPillBg(ref.deadlineMs), 99f));
        }
    }

    @Override
    protected void onDestroy() {
        cancelIntroAnims();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        if (scrollView != null && scrollView.handleRotaryEvent(ev)) {
            if (!scrollView.isFocused()) { scrollView.requestFocus(); }
            return true;
        }
        return super.onGenericMotionEvent(ev);
    }

    private void cancelIntroAnims() {
        for (int i = 0; i < activeIntroAnims.size(); i++) {
            activeIntroAnims.get(i).cancel();
        }
        activeIntroAnims.clear();
    }

    private GradientDrawable makePillBg(int color, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radiusDp * density);
        return gd;
    }

    private void render(boolean animateIntro) {
        cancelIntroAnims();
        renderedVersion = WatchStore.dataVersion();
        countdownRefs.clear();
        final int savedScroll = scrollView.getScrollY();
        content.removeAllViews();
        List<WatchStore.Item> items = WatchStore.loadItems(this);

        // 顶部鲜艳液态水晶主卡（只读，interactive=false）
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setBackgroundResource(R.drawable.bg_watch_hero);
        hero.setPadding(dp(12), dp(10), dp(12), dp(10));
        LiquidGlass.attach(hero, 22f, false, aurora, LiquidGlass.MODE_HERO);

        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        if (items.isEmpty()) {
            TextView tvTitle = new TextView(this);
            tvTitle.setText("全部清空");
            tvTitle.setTextColor(0xFFFFFFFF);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
            tvTitle.setTypeface(WatchMotion.FONT_BOLD);
            heroTop.addView(tvTitle);
        } else {
            TextView tvCount = new TextView(this);
            tvCount.setText(String.valueOf(items.size()));
            tvCount.setTextColor(0xFFFFFFFF);
            tvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 25f);
            tvCount.setTypeface(WatchMotion.FONT_BOLD);
            tvCount.setFontFeatureSettings("tnum");
            tvCount.setPadding(0, 0, dp(5), 0);
            heroTop.addView(tvCount);

            TextView tvLabel = new TextView(this);
            tvLabel.setText("待交作业");
            tvLabel.setTextColor(0xF5FFFFFF);
            tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvLabel.setTypeface(WatchMotion.FONT_MEDIUM);
            heroTop.addView(tvLabel);
        }
        hero.addView(heroTop);

        tvSub = new TextView(this);
        long last = WatchStore.lastSyncAt(this);
        tvSub.setText(buildHeroSubtitle());
        tvSub.setTextColor(0xF2FFFFFF);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tvSub.setTypeface(WatchMotion.FONT_MEDIUM);
        tvSub.setBackground(makePillBg(0x2EFFFFFF, 99f));
        tvSub.setPadding(dp(8), dp(2.5f), dp(8), dp(2.5f));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        hero.addView(tvSub, subLp);

        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(8);
        content.addView(hero, hlp);

        // 作业卡片列表
        if (items.isEmpty()) {
            LinearLayout emptyBox = new LinearLayout(this);
            emptyBox.setOrientation(LinearLayout.VERTICAL);
            emptyBox.setGravity(Gravity.CENTER_HORIZONTAL);
            emptyBox.setBackgroundResource(R.drawable.bg_watch_card);
            emptyBox.setPadding(dp(12), dp(14), dp(12), dp(14));
            LiquidGlass.attach(emptyBox, 22f, false, aurora, LiquidGlass.MODE_CARD);

            ImageView ivOrb = new ImageView(this);
            ivOrb.setImageResource(R.drawable.ic_celebrate_orb);
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(34), dp(34));
            ivLp.bottomMargin = dp(6);
            emptyBox.addView(ivOrb, ivLp);

            TextView eTitle = new TextView(this);
            eTitle.setText(last > 0L ? "近期没有待交作业" : "尚未同步到作业");
            eTitle.setGravity(Gravity.CENTER);
            eTitle.setTextColor(0xFF261F3E);
            eTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            eTitle.setTypeface(WatchMotion.FONT_BOLD);
            emptyBox.addView(eTitle);

            TextView eSub = new TextView(this);
            eSub.setText(last > 0L ? "保持好节奏，继续加油" : "确认手机已打开作业帮");
            eSub.setGravity(Gravity.CENTER);
            eSub.setTextColor(0xFF5D537D);
            eSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            eSub.setTypeface(WatchMotion.FONT_REGULAR);
            eSub.setPadding(0, dp(3), 0, 0);
            emptyBox.addView(eSub);

            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.bottomMargin = dp(8);
            content.addView(emptyBox, elp);
        } else {
            for (final WatchStore.Item it : items) {
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setMinimumHeight(dp(56));
                card.setBackgroundResource(R.drawable.bg_watch_card);
                card.setPadding(dp(10), dp(9), dp(11), dp(9));
                LiquidGlass.attach(card, 22f, true, aurora, LiquidGlass.MODE_CARD);

                View bar = new View(this);
                bar.setBackgroundResource(WatchStore.urgencyBarRes(it.deadlineMs));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(4f), dp(32));
                blp.rightMargin = dp(9);
                card.addView(bar, blp);

                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);

                String displayTitle = (it.name != null && it.name.length() > 0)
                        ? it.name : (it.course.length() > 0 ? it.course : "作业");
                TextView tName = new TextView(this);
                tName.setText(displayTitle);
                tName.setTextColor(0xFF221B3A);
                tName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                tName.setTypeface(WatchMotion.FONT_BOLD);
                tName.setSingleLine(true);
                tName.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(tName);

                LinearLayout metaRow = new LinearLayout(this);
                metaRow.setOrientation(LinearLayout.HORIZONTAL);
                metaRow.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mrLp.topMargin = dp(3.5f);

                TextView tBadge = new TextView(this);
                tBadge.setText(WatchStore.fmtCountdown(it.deadlineMs));
                tBadge.setTextColor(WatchStore.urgencyTextColor(it.deadlineMs, false));
                tBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                tBadge.setTypeface(WatchMotion.FONT_BOLD);
                tBadge.setBackground(makePillBg(WatchStore.urgencyPillBg(it.deadlineMs), 99f));
                tBadge.setPadding(dp(6.5f), dp(1.5f), dp(6.5f), dp(1.5f));
                tBadge.setSingleLine(true);
                countdownRefs.add(new CardCountdownRef(tBadge, it.deadlineMs));
                metaRow.addView(tBadge);

                if (it.course.length() > 0 && !displayTitle.equals(it.course)) {
                    TextView tCourse = new TextView(this);
                    tCourse.setText(it.course);
                    tCourse.setTextColor(0xFF5D537D);
                    tCourse.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                    tCourse.setTypeface(WatchMotion.FONT_REGULAR);
                    tCourse.setSingleLine(true);
                    tCourse.setEllipsize(TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    cLp.leftMargin = dp(5);
                    metaRow.addView(tCourse, cLp);
                }

                info.addView(metaRow, mrLp);
                card.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                card.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Intent i = new Intent(WatchMainActivity.this, WatchDetailActivity.class);
                        i.putExtra("key", it.key);
                        startActivity(i);
                    }
                });

                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.bottomMargin = dp(7);
                content.addView(card, clp);
            }
        }

        // 液态玻璃 6 波段色散主按钮（46dp 达标触控区）
        btnSync = new WatchLiquidButton(this);
        btnSync.setText(syncing ? "同步中…" : "同步手机");
        btnSync.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_sync_bolt, 0, 0, 0);
        btnSync.setCompoundDrawablePadding(dp(5));
        btnSync.setEnabled(!syncing);
        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 31
                        && !PhoneSyncClient.hasBtPermission(WatchMainActivity.this)
                        && WatchStore.phoneIp(WatchMainActivity.this).length() == 0) {
                    requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, 301);
                    return;
                }
                doSync(true);
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        slp.topMargin = dp(4);
        slp.bottomMargin = dp(7);
        content.addView(btnSync, slp);

        // 连接设置次按钮（44dp 达标触控区）
        TextView btnCfg = new TextView(this);
        btnCfg.setText("连接设置");
        btnCfg.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_settings, 0, 0, 0);
        btnCfg.setCompoundDrawablePadding(dp(5));
        btnCfg.setGravity(Gravity.CENTER);
        btnCfg.setMinimumHeight(dp(44));
        btnCfg.setTextColor(0xFF3E3466);
        btnCfg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnCfg.setTypeface(WatchMotion.FONT_MEDIUM);
        btnCfg.setBackgroundResource(R.drawable.bg_watch_ghost);
        btnCfg.setPadding(dp(12), dp(10), dp(12), dp(10));
        LiquidGlass.attach(btnCfg, 99f, true, aurora, LiquidGlass.MODE_GHOST);
        btnCfg.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(WatchMainActivity.this, WatchSyncSettingsActivity.class));
            }
        });
        content.addView(btnCfg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (animateIntro) {
            playIntro();
        } else {
            scrollView.post(new Runnable() {
                @Override
                public void run() {
                    scrollView.restoreScrollY(savedScroll);
                }
            });
        }
    }

    private void playIntro() {
        final int offset = dp(18);
        for (int i = 0; i < content.getChildCount(); i++) {
            final View v = content.getChildAt(i);
            final WatchMotion.State st = WatchMotion.of(v);
            st.introProgress = 0f;
            st.introOffsetPx = offset;
            st.apply(v);
        }
        scrollView.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) { return; }
                scrollView.applyCircularTransforms();
                scrollView.notifyHud(false);
                for (int i = 0; i < content.getChildCount(); i++) {
                    final View v = content.getChildAt(i);
                    final WatchMotion.State st = WatchMotion.of(v);
                    ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
                    a.setDuration(460L);
                    a.setStartDelay(Math.min(i, 6) * 38L);
                    a.setInterpolator(LiquidOptics.IOS_BOUNCY_SPRING);
                    a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                        @Override
                        public void onAnimationUpdate(ValueAnimator va) {
                            st.introProgress = (Float) va.getAnimatedValue();
                            st.apply(v);
                        }
                    });
                    activeIntroAnims.add(a);
                    a.start();
                }
            }
        });
    }

    private void doSync(final boolean showToast) {
        if (syncing) { return; }
        syncing = true;
        if (btnSync != null) { btnSync.setText("同步中…"); btnSync.setEnabled(false); }
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final PhoneSyncClient.SyncResult r = PhoneSyncClient.syncNow(app);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) { return; }
                        syncing = false;
                        if (btnSync != null) {
                            btnSync.setText("同步手机");
                            btnSync.setEnabled(true);
                        }
                        if (resumed && (showToast || r.ok)) {
                            Toast.makeText(WatchMainActivity.this, r.message, Toast.LENGTH_SHORT).show();
                        }
                        if (resumed) {
                            if (WatchStore.dataVersion() != renderedVersion) {
                                render(false);
                            } else {
                                refreshInPlace();
                            }
                        }
                    }
                });
            }
        }, "watch-ui-sync").start();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}