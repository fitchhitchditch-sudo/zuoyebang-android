package com.lzu.cxhw;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Outline;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class SettingsActivity extends Activity {

    private EditText etDays;
    private TextView tvCal;
    private CheckBox cbWriteCal, cbDetail, cbLlm, cbGentle;
    private Button btnPickCal, btnSave, btnWipe, btnOpenCal, btnLogout;
    private TextView tvUserName, tvUserSub;
    private android.widget.ImageView ivAvatar;
    private Button btnManualEntry;
    private TextView tvSettingsTitle;
    private int titleTaps = 0;
    private long titleTapAt = 0L;
    private TextView btnRelogin;
    private TextView tvYktName, tvYktSub, btnYktLogin, btnYktLogout;
    private TextView tvMoocName, tvMoocSub, btnMoocLogin, btnMoocLogout;
    private TextView tvUnipusName, tvUnipusSub, btnUnipusLogin, btnUnipusLogout;
    private TextView tvKt51Name, tvKt51Sub, btnKt51Login, btnKt51Logout;
    private TextView tvWatchSub, btnWatchPush;
    private CheckBox cbWatchKeepAlive;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        EdgeToEdge.apply(this, null, null);

        etDays = (EditText) findViewById(R.id.etDays);
        tvCal = (TextView) findViewById(R.id.tvCal);
        cbWriteCal = (CheckBox) findViewById(R.id.cbWriteCal);
        cbDetail = (CheckBox) findViewById(R.id.cbDetail);
        cbLlm = (CheckBox) findViewById(R.id.cbLlm);
        cbGentle = (CheckBox) findViewById(R.id.cbGentle);
        btnPickCal = (Button) findViewById(R.id.btnPickCal);
        btnSave = (Button) findViewById(R.id.btnSave);
        btnWipe = (Button) findViewById(R.id.btnWipe);
        btnOpenCal = (Button) findViewById(R.id.btnOpenCal);
        btnLogout = (Button) findViewById(R.id.btnLogout);
        btnRelogin = (TextView) findViewById(R.id.btnRelogin);
        tvYktName = (TextView) findViewById(R.id.tvYktName);
        tvYktSub = (TextView) findViewById(R.id.tvYktSub);
        btnYktLogin = (TextView) findViewById(R.id.btnYktLogin);
        btnYktLogout = (TextView) findViewById(R.id.btnYktLogout);
        tvMoocName = (TextView) findViewById(R.id.tvMoocName);
        tvMoocSub = (TextView) findViewById(R.id.tvMoocSub);
        btnMoocLogin = (TextView) findViewById(R.id.btnMoocLogin);
        btnMoocLogout = (TextView) findViewById(R.id.btnMoocLogout);
        tvUnipusName = (TextView) findViewById(R.id.tvUnipusName);
        tvUnipusSub = (TextView) findViewById(R.id.tvUnipusSub);
        btnUnipusLogin = (TextView) findViewById(R.id.btnUnipusLogin);
        btnUnipusLogout = (TextView) findViewById(R.id.btnUnipusLogout);
        tvKt51Name = (TextView) findViewById(R.id.tvKt51Name);
        tvKt51Sub = (TextView) findViewById(R.id.tvKt51Sub);
        btnKt51Login = (TextView) findViewById(R.id.btnKt51Login);
        btnKt51Logout = (TextView) findViewById(R.id.btnKt51Logout);
        tvWatchSub = (TextView) findViewById(R.id.tvWatchSub);
        btnWatchPush = (TextView) findViewById(R.id.btnWatchPush);
        cbWatchKeepAlive = (CheckBox) findViewById(R.id.cbWatchKeepAlive);
        btnManualEntry = (Button) findViewById(R.id.btnManualEntry);
        tvSettingsTitle = (TextView) findViewById(R.id.tvSettingsTitle);
        tvUserName = (TextView) findViewById(R.id.tvUserName);
        tvUserSub = (TextView) findViewById(R.id.tvUserSub);
        ivAvatar = (android.widget.ImageView) findViewById(R.id.ivAvatar);
        cropCircle(ivAvatar);

        load();

        btnPickCal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickCalendar();
            }
        });
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs p = Prefs.get(SettingsActivity.this);
                String days = etDays.getText().toString().trim();
                if (days.length() == 0) {
                    days = "1,2,3,5";
                }
                p.remindDays = days;
                p.writeCalendar = cbWriteCal.isChecked();
                p.detailFetch = cbDetail.isChecked();
                p.gentle = cbGentle.isChecked();
                p.llmEnabled = cbLlm.isChecked();
                p.save();
                if (p.autoSync) {
                    SyncJobService.schedule(SettingsActivity.this);
                } else {
                    SyncJobService.cancel(SettingsActivity.this);
                }
                Toast.makeText(SettingsActivity.this, "已保存（提醒天数的改动要重新同步才生效）", Toast.LENGTH_LONG).show();
                finish();
            }
        });
        btnWipe.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AlertDialog dlg = new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("删除本 App 建的日程")
                        .setMessage("会把本 App 以前写进日历的作业日程全部删掉（只删本 App 建的，不动你自己建的）。确定吗？")
                        .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                int n = CalendarSyncer.wipe(SettingsActivity.this);
                                Toast.makeText(SettingsActivity.this, "已删除 " + n + " 条日程", Toast.LENGTH_LONG).show();
                            }
                        })
                        .setNegativeButton("取消", null)
                        .create();
                Glass.show(dlg);
            }
        });
        btnLogout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AlertDialog dlg = new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("退出登录")
                        .setMessage("只清除登录信息，日历里已经建好的日程不会删。确定吗？")
                        .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                Prefs p = Prefs.get(SettingsActivity.this);
                                p.logout();
                                SyncJobService.cancel(SettingsActivity.this);
                                Toast.makeText(SettingsActivity.this, "已退出登录", Toast.LENGTH_SHORT).show();
                                load();
                            }
                        })
                        .setNegativeButton("取消", null)
                        .create();
                Glass.show(dlg);
            }
        });
        btnRelogin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, LoginActivity.class));
            }
        });
        btnYktLogin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent it = new Intent(SettingsActivity.this, LoginActivity.class);
                it.putExtra(LoginActivity.EXTRA_PLATFORM, LoginActivity.PLATFORM_YKT);
                startActivity(it);
            }
        });
        btnYktLogout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AlertDialog dlg = new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("退出雨课堂")
                        .setMessage("只清除雨课堂登录信息，已写入的日历日程不受影响。确定吗？")
                        .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                Prefs p = Prefs.get(SettingsActivity.this);
                                p.logoutYkt();
                                if (!p.anyLoggedIn()) {
                                    SyncJobService.cancel(SettingsActivity.this);
                                }
                                Toast.makeText(SettingsActivity.this, "已退出雨课堂", Toast.LENGTH_SHORT).show();
                                load();
                            }
                        })
                        .setNegativeButton("取消", null)
                        .create();
                Glass.show(dlg);
            }
        });
        bindExtCard(btnMoocLogin, btnMoocLogout, LoginActivity.PLATFORM_MOOC, "中国大学MOOC", new Runnable() {
            @Override
            public void run() {
                Prefs.get(SettingsActivity.this).logoutMooc();
            }
        });
        bindExtCard(btnUnipusLogin, btnUnipusLogout, LoginActivity.PLATFORM_UNIPUS, "U校园", new Runnable() {
            @Override
            public void run() {
                Prefs.get(SettingsActivity.this).logoutUnipus();
            }
        });
        bindExtCard(btnKt51Login, btnKt51Logout, LoginActivity.PLATFORM_51, "51外语课堂", new Runnable() {
            @Override
            public void run() {
                Prefs.get(SettingsActivity.this).logoutKt51();
            }
        });
        cbWatchKeepAlive.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs p = Prefs.get(SettingsActivity.this);
                p.watchKeepAlive = cbWatchKeepAlive.isChecked();
                p.save();
                WatchSyncService.stop(SettingsActivity.this);
                if (p.watchSyncEnabled) {
                    WatchSyncService.ensureRunning(SettingsActivity.this);
                }
            }
        });
        btnWatchPush.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (android.os.Build.VERSION.SDK_INT >= 31
                        && checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, 201);
                    Toast.makeText(SettingsActivity.this, "请先允许「附近设备 / 蓝牙」权限", Toast.LENGTH_SHORT).show();
                    return;
                }
                WatchSyncService.ensureRunning(SettingsActivity.this);
                btnWatchPush.setText("推送中…");
                btnWatchPush.setEnabled(false);
                WatchBridge.pushToWatchAsync(SettingsActivity.this, new WatchBridge.PushCallback() {
                    @Override
                    public void onDone(final boolean ok, final String message) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                btnWatchPush.setText("立即推送");
                                btnWatchPush.setEnabled(true);
                                Toast.makeText(SettingsActivity.this, message, Toast.LENGTH_LONG).show();
                                load();
                            }
                        });
                    }
                });
            }
        });
        btnManualEntry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, ManualActivity.class));
            }
        });
        // 彩蛋：连着点标题「设置」5 次，进诊断页（界面上不再放诊断按钮）。
        tvSettingsTitle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now - titleTapAt > 1600L) {
                    titleTaps = 0;
                }
                titleTapAt = now;
                titleTaps++;
                if (titleTaps >= 5) {
                    titleTaps = 0;
                    Toast.makeText(SettingsActivity.this, "已打开诊断", Toast.LENGTH_SHORT).show();
                    startActivity(new Intent(SettingsActivity.this, DebugActivity.class));
                }
            }
        });
        btnOpenCal.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Jump.openCalendar(SettingsActivity.this);
            }
        });

        playIntro();
    }

    /** 设置页进场：安全定位 ScrollView 内部容器，避免误把背景 View 强转成 ViewGroup 闪退。 */
    private void playIntro() {
        if (Glass.motionOff(this)) {
            return;
        }
        View content = findViewById(android.R.id.content);
        if (!(content instanceof ViewGroup)) {
            return;
        }
        ViewGroup inner = findScrollInner((ViewGroup) content);
        if (inner == null) {
            return;
        }
        float dy = getResources().getDisplayMetrics().density * 14f;
        int n = 0;
        for (int i = 0; i < inner.getChildCount(); i++) {
            View v = inner.getChildAt(i);
            v.setAlpha(0f);
            v.setTranslationY(dy);
            v.setScaleX(0.97f);
            v.setScaleY(0.97f);
            v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(420L)
                    .setStartDelay(Math.min(n, 8) * 36L)
                    .setInterpolator(LiquidGlass.FLUID_SPRING)
                    .start();
            n++;
        }
    }

    private ViewGroup findScrollInner(ViewGroup parent) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child instanceof android.widget.ScrollView) {
                android.widget.ScrollView sv = (android.widget.ScrollView) child;
                if (sv.getChildCount() > 0 && sv.getChildAt(0) instanceof ViewGroup) {
                    return (ViewGroup) sv.getChildAt(0);
                }
            } else if (child instanceof ViewGroup) {
                ViewGroup found = findScrollInner((ViewGroup) child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }


    /** 头像裁成圆形（外圈另有 bg_avatar_ring 的白色细环）。 */
    private void cropCircle(final android.widget.ImageView iv) {
        if (iv == null) {
            return;
        }
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
    }
    private void bindExtCard(TextView btnLogin, TextView btnLogout, final String platform, final String label, final Runnable doLogout) {
        btnLogin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent it = new Intent(SettingsActivity.this, LoginActivity.class);
                it.putExtra(LoginActivity.EXTRA_PLATFORM, platform);
                startActivity(it);
            }
        });
        btnLogout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AlertDialog dlg = new AlertDialog.Builder(SettingsActivity.this)
                        .setTitle("退出" + label)
                        .setMessage("只清除" + label + "登录信息，已写入的日历日程不受影响。确定吗？")
                        .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                doLogout.run();
                                Prefs p = Prefs.get(SettingsActivity.this);
                                if (!p.anyLoggedIn()) {
                                    SyncJobService.cancel(SettingsActivity.this);
                                }
                                Toast.makeText(SettingsActivity.this, "已退出" + label, Toast.LENGTH_SHORT).show();
                                load();
                            }
                        })
                        .setNegativeButton("取消", null)
                        .create();
                Glass.show(dlg);
            }
        });
    }
    private void load() {
        Prefs p = Prefs.get(this);
        etDays.setText(p.remindDays);
        cbWriteCal.setChecked(p.writeCalendar);
        cbDetail.setChecked(p.detailFetch);
        cbGentle.setChecked(p.gentle);
        cbLlm.setChecked(p.llmEnabled);
        tvCal.setText(p.calendarName == null || p.calendarName.length() == 0
                ? "自动选择（优先可写的日历）" : p.calendarName);
        String who = p.userName == null ? "" : p.userName.trim();
        tvUserName.setText(who.length() > 0 ? who : (p.loggedIn() ? "学习通用户" : "还没登录"));
        tvUserSub.setText(!p.loggedIn() ? "点右边「重新登录」登录学习通"
                : (who.length() > 0 ? "学习通账号" : "同步一次后这里会显示学习通昵称"));
        if (p.loggedIn() && p.userAvatar != null && p.userAvatar.length() > 0) {
            CoverLoader.into(ivAvatar, p.userAvatar, p.cookie);
        }
        String yktWho = p.yktUserName == null ? "" : p.yktUserName.trim();
        String yktHost = p.yktHost == null || p.yktHost.trim().length() == 0 ? YuketangClient.HOST_STANDARD : p.yktHost.trim();
        if (p.yktLoggedIn()) {
            tvYktName.setText(yktWho.length() > 0 ? ("雨课堂 · " + yktWho) : "雨课堂已登录");
            tvYktSub.setText("已连接 " + yktHost + " · 同步时自动拉取");
            btnYktLogin.setText("重新登录");
            btnYktLogout.setVisibility(View.VISIBLE);
        } else {
            tvYktName.setText("雨课堂");
            tvYktSub.setText("未登录 · 支持雨课堂 / 长江 / 荷塘 / 黄河");
            btnYktLogin.setText("登录");
            btnYktLogout.setVisibility(View.GONE);
        }
        if (p.moocLoggedIn()) {
            tvMoocName.setText("中国大学MOOC · 已登录");
            tvMoocSub.setText("同步时自动拉取课程与作业");
            btnMoocLogin.setText("重新登录");
            btnMoocLogout.setVisibility(View.VISIBLE);
        } else {
            tvMoocName.setText("中国大学MOOC");
            tvMoocSub.setText("未登录 · 点右侧登录");
            btnMoocLogin.setText("登录");
            btnMoocLogout.setVisibility(View.GONE);
        }
        if (p.unipusLoggedIn()) {
            String uw = p.unipusUserName == null ? "" : p.unipusUserName.trim();
            tvUnipusName.setText(uw.length() > 0 ? ("U校园 · " + uw) : "U校园 · 已登录");
            tvUnipusSub.setText("同步时自动拉取任务与截止时间");
            btnUnipusLogin.setText("重新登录");
            btnUnipusLogout.setVisibility(View.VISIBLE);
        } else {
            tvUnipusName.setText("U校园");
            tvUnipusSub.setText("未登录 · 点右侧登录");
            btnUnipusLogin.setText("登录");
            btnUnipusLogout.setVisibility(View.GONE);
        }
        if (p.kt51LoggedIn()) {
            tvKt51Name.setText("51外语课堂（试水版）· 已保存");
            tvKt51Sub.setText("同步时解析已嗅探数据并刷新接口");
            btnKt51Login.setText("重新嗅探");
            btnKt51Logout.setVisibility(View.VISIBLE);
        } else {
            tvKt51Name.setText("51外语课堂（试水版）");
            tvKt51Sub.setText("未登录 · 网页嗅探同步");
            btnKt51Login.setText("登录");
            btnKt51Logout.setVisibility(View.GONE);
        }
        cbWatchKeepAlive.setChecked(p.watchKeepAlive);
        String ip = WatchBridge.getLocalIpAddress();
        String wt;
        if (!WatchBridge.hasBtPermission(this)) {
            wt = "未授蓝牙权限（点「立即推送」授权）";
        } else if (p.lastWatchSyncAt > 0L) {
            wt = "上次同步 " + Parse.fmtDateTime(p.lastWatchSyncAt);
        } else {
            wt = "蓝牙监听就绪";
        }
        tvWatchSub.setText(wt + (ip.length() > 0 ? " · IP " + ip : ""));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Prefs.get(this).watchSyncEnabled) {
            WatchSyncService.ensureRunning(this);
        }
        load();
    }

    private void pickCalendar() {
        final List<CalendarSyncer.Cal> list = CalendarSyncer.calendars(this);
        if (list.isEmpty()) {
            Toast.makeText(this, "没读到日历，先确认给了日历权限", Toast.LENGTH_LONG).show();
            return;
        }
        String[] names = new String[list.size() + 1];
        names[0] = "自动选择";
        for (int i = 0; i < list.size(); i++) {
            names[i + 1] = list.get(i).toString();
        }
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("选择写入哪个日历")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        Prefs p = Prefs.get(SettingsActivity.this);
                        if (which == 0) {
                            p.calendarId = -1L;
                            p.calendarName = "";
                        } else {
                            CalendarSyncer.Cal cal = list.get(which - 1);
                            p.calendarId = cal.id;
                            p.calendarName = cal.name;
                        }
                        p.save();
                        load();
                    }
                })
                .create();
        Glass.show(dlg);
    }
}
