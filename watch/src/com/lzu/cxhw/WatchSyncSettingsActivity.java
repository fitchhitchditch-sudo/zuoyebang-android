package com.lzu.cxhw;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 手表连接设置（Iter 3：只读玻璃状态卡、URI 键盘收起归还表圈焦点、46dp 触控区、矢量图标）。 */
public class WatchSyncSettingsActivity extends Activity {

    private WatchAuroraView aurora;
    private WatchRotaryScrollView scrollView;
    private WatchBezelHudView hud;
    private TextView tvInfo;
    private WatchLiquidButton btnPerm;
    private WatchLiquidButton btnNotifPerm;
    private TextView btnNotifToggle;
    private WatchLiquidButton btnTest;
    private EditText etIp;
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

        FrameLayout root = new FrameLayout(this);
        aurora = new WatchAuroraView(this);
        root.addView(aurora, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        scrollView = new WatchRotaryScrollView(this);
        scrollView.bindAurora(aurora);
        scrollView.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(padH, padTop, padH, padBottom);

        TextView title = new TextView(this);
        title.setText("连接设置");
        title.setTextColor(0xFF221B3A);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        title.setTypeface(WatchMotion.FONT_BOLD);
        title.setPadding(0, 0, 0, dp(8));
        box.addView(title);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_watch_card);
        card.setPadding(dp(12), dp(11), dp(12), dp(11));
        LiquidGlass.attach(card, 22f, false, aurora, LiquidGlass.MODE_CARD);

        tvInfo = new TextView(this);
        tvInfo.setTextColor(0xFF2D254A);
        tvInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvInfo.setTypeface(WatchMotion.FONT_REGULAR);
        tvInfo.setLineSpacing(0f, 1.3f);
        card.addView(tvInfo);

        etIp = new EditText(this) {
            @Override
            public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_BACK && event != null && event.getAction() == KeyEvent.ACTION_UP) {
                    hideImeAndRefocus();
                    return true;
                }
                return super.onKeyPreIme(keyCode, event);
            }
        };
        etIp.setHint("备选：手机局域网 IP");
        etIp.setText(WatchStore.phoneIp(this));
        etIp.setTextColor(0xFF221B3A);
        etIp.setHintTextColor(0xFF7D72A0);
        etIp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        etIp.setTypeface(WatchMotion.FONT_REGULAR);
        etIp.setGravity(Gravity.CENTER_VERTICAL);
        etIp.setMinimumHeight(dp(42));
        etIp.setSingleLine(true);
        etIp.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etIp.setImeOptions(EditorInfo.IME_ACTION_DONE);
        etIp.setBackgroundResource(R.drawable.bg_watch_input);
        etIp.setPadding(dp(10), dp(8), dp(10), dp(8));
        etIp.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE
                        || actionId == EditorInfo.IME_ACTION_GO
                        || actionId == EditorInfo.IME_ACTION_NEXT
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    hideImeAndRefocus();
                    return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(8);
        card.addView(etIp, ilp);

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(8);
        box.addView(card, clp);

        btnPerm = new WatchLiquidButton(this);
        btnPerm.setText("授权蓝牙");
        btnPerm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 31) {
                    requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, 302);
                }
            }
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.bottomMargin = dp(7);
        box.addView(btnPerm, plp);

        btnNotifPerm = new WatchLiquidButton(this);
        btnNotifPerm.setText("授权通知");
        btnNotifPerm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 303);
                }
            }
        });
        LinearLayout.LayoutParams nplp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nplp.bottomMargin = dp(7);
        box.addView(btnNotifPerm, nplp);

        btnNotifToggle = new TextView(this);
        btnNotifToggle.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_bell, 0, 0, 0);
        btnNotifToggle.setCompoundDrawablePadding(dp(5));
        btnNotifToggle.setGravity(Gravity.CENTER);
        btnNotifToggle.setMinimumHeight(dp(48));
        btnNotifToggle.setTextColor(0xFF3E3466);
        btnNotifToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnNotifToggle.setTypeface(WatchMotion.FONT_MEDIUM);
        btnNotifToggle.setBackgroundResource(R.drawable.bg_watch_ghost);
        btnNotifToggle.setPadding(dp(12), dp(10), dp(12), dp(10));
        LiquidGlass.attach(btnNotifToggle, 99f, true, aurora, LiquidGlass.MODE_GHOST);
        btnNotifToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean next = !WatchStore.notifyEnabled(WatchSyncSettingsActivity.this);
                WatchStore.setNotifyEnabled(WatchSyncSettingsActivity.this, next);
                refreshStatus();
                Toast.makeText(WatchSyncSettingsActivity.this,
                        next ? "已开启手表本地提醒" : "已关闭手表本地提醒", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams ntlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ntlp.bottomMargin = dp(7);
        box.addView(btnNotifToggle, ntlp);

        TextView btnNotifTest = new TextView(this);
        btnNotifTest.setText("测试手表通知");
        btnNotifTest.setGravity(Gravity.CENTER);
        btnNotifTest.setMinimumHeight(dp(48));
        btnNotifTest.setTextColor(0xFF3E3466);
        btnNotifTest.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnNotifTest.setTypeface(WatchMotion.FONT_MEDIUM);
        btnNotifTest.setBackgroundResource(R.drawable.bg_watch_ghost);
        btnNotifTest.setPadding(dp(12), dp(10), dp(12), dp(10));
        LiquidGlass.attach(btnNotifTest, 99f, true, aurora, LiquidGlass.MODE_GHOST);
        btnNotifTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 33 && !WatchNotifier.hasPermission(WatchSyncSettingsActivity.this)) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 303);
                    return;
                }
                WatchNotifier.showTestNotification(WatchSyncSettingsActivity.this);
                Toast.makeText(WatchSyncSettingsActivity.this, "已发送测试通知", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams ntestLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ntestLp.bottomMargin = dp(7);
        box.addView(btnNotifTest, ntestLp);

        btnTest = new WatchLiquidButton(this);
        btnTest.setText("保存并测试同步");
        btnTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideImeAndRefocus();
                String rawIp = etIp.getText().toString().trim();
                WatchStore.setPhoneIp(WatchSyncSettingsActivity.this, rawIp);
                String cleanIp = WatchStore.phoneIp(WatchSyncSettingsActivity.this);
                etIp.setText(cleanIp);
                if (rawIp.length() > 0 && cleanIp.length() == 0) {
                    Toast.makeText(WatchSyncSettingsActivity.this, "IP 格式无效，已忽略", Toast.LENGTH_SHORT).show();
                }
                btnTest.setEnabled(false);
                btnTest.setText("同步中…");
                final Context app = getApplicationContext();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final PhoneSyncClient.SyncResult r = PhoneSyncClient.syncNow(app);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (isFinishing() || isDestroyed()) { return; }
                                btnTest.setEnabled(true);
                                btnTest.setText("保存并测试同步");
                                Toast.makeText(WatchSyncSettingsActivity.this, r.message, Toast.LENGTH_LONG).show();
                                if (r.ok) { finish(); } else { refreshStatus(); }
                            }
                        });
                    }
                }, "watch-test-sync").start();
            }
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(7);
        box.addView(btnTest, tlp);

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
        etIp.clearFocus();
        refreshStatus();
    }

    private void hideImeAndRefocus() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && etIp != null) {
                imm.hideSoftInputFromWindow(etIp.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {}
        if (etIp != null) { etIp.clearFocus(); }
        if (scrollView != null) { scrollView.requestFocus(); }
    }

    private void refreshStatus() {
        boolean btOk = PhoneSyncClient.hasBtPermission(this);
        boolean nOk = WatchNotifier.hasPermission(this);
        boolean nOn = WatchStore.notifyEnabled(this);
        String mac = WatchStore.phoneMac(this);
        String btDiag = WatchStore.btDiag(this);
        tvInfo.setText("蓝牙权限：" + (btOk ? "已授权" : "未授权")
                + "\n通知权限：" + (nOk ? "已授权" : "未授权")
                + "\n手腕提醒：" + (nOn ? "已开启" : "已关闭")
                + "\n已记手机：" + (mac.length() > 0 ? mac : "自动匹配")
                + (btDiag.length() > 0 ? ("\n蓝牙诊断：" + btDiag) : "")
                + "\n上次同步：" + (WatchStore.lastSyncAt(this) > 0 ? WatchStore.fmtShortTime(WatchStore.lastSyncAt(this)) : "无"));
        btnPerm.setVisibility((!btOk && Build.VERSION.SDK_INT >= 31) ? View.VISIBLE : View.GONE);
        if (btnNotifPerm != null) {
            btnNotifPerm.setVisibility((!nOk && Build.VERSION.SDK_INT >= 33) ? View.VISIBLE : View.GONE);
        }
        if (btnNotifToggle != null) {
            btnNotifToggle.setText(nOn ? "手腕提醒：已开启" : "手腕提醒：已关闭");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (aurora != null) { aurora.setPaused(false); }
        if (hud != null) { hud.refreshTime(); }
        refreshStatus();
        if (scrollView != null && (etIp == null || !etIp.hasFocus())) {
            scrollView.requestFocus();
        }
    }

    @Override
    protected void onPause() {
        if (etIp != null && etIp.hasFocus()) { hideImeAndRefocus(); }
        if (aurora != null) { aurora.setPaused(true); }
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && scrollView != null && (etIp == null || !etIp.hasFocus())) {
            scrollView.requestFocus();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 302) {
            refreshStatus();
            if ((grantResults.length == 0 || grantResults[0] != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    && Build.VERSION.SDK_INT >= 31
                    && !shouldShowRequestPermissionRationale("android.permission.BLUETOOTH_CONNECT")) {
                Toast.makeText(this, "请在手表应用设置中开启蓝牙权限", Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == 303) {
            refreshStatus();
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                WatchRemindScheduler.rescheduleAll(this);
                WatchNotifier.showTestNotification(this);
            }
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent ev) {
        if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_SCROLL
                && ev.isFromSource(android.view.InputDevice.SOURCE_ROTARY_ENCODER)) {
            if (etIp != null && etIp.hasFocus()) { hideImeAndRefocus(); }
            if (scrollView != null && scrollView.handleRotaryEvent(ev)) {
                if (!scrollView.isFocused()) { scrollView.requestFocus(); }
                return true;
            }
        }
        return super.onGenericMotionEvent(ev);
    }

    private int dp(float v) { return Math.round(v * density); }
}