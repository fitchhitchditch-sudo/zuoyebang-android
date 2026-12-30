package com.lzu.cxhw;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Outline;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.MessageQueue;
import android.view.MotionEvent;
import android.provider.CalendarContract;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {

    private static final class TabPageLayout extends LinearLayout {
        TabPageLayout(android.content.Context ctx) {
            super(ctx);
            setOrientation(VERTICAL);
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }
    }

    private TextView tvOverview, tvStatus, tvHint, tvProgress, tvListTitle, tvFooter, tvStreak, btnHistory;
    private View btnLogin, btnSync, btnSettings, btnDebug, btnVerify, btnManual, btnWipeAll;
    private LiquidSegmentedControl segControl;
    private ProgressBar progress;
    private LinearLayout llList;
    private TabPageLayout pageDate, pageCourse, pageCal;
    private boolean dateBuilt, courseBuilt, calBuilt;
    private String titleDate = "待办作业", titleCourse = "按课程", titleCal = "本月待办";
    private List<Assignment> cachedAll = new ArrayList<Assignment>();
    private TextView[] calDayNums;
    private View[] calDayDots;
    private int[] calDayCounts;
    private int calBuiltYear, calBuiltMonth;
    private LiquidDockLayout floatBar;
    private View heroCard;
    private LiquidBackdropView liquidBg;
    private boolean barHidden;
    private String lastRenderedSig = "";
    private int lastDockScrollY = Integer.MIN_VALUE;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean busy = false;

    // 只更新已创建的倒计时文字，不重新加载封面、列表和桌面小组件。
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            refreshOverview();
            for (int i = 0; i < llList.getChildCount(); i++) {
                LinearLayout page = (LinearLayout) llList.getChildAt(i);
                for (int j = 0; j < page.getChildCount(); j++) {
                    View row = page.getChildAt(j);
                    Object task = row.getTag(R.id.tvItemSub);
                    if (task instanceof Assignment) {
                        bindDeadline(row, (Assignment) task);
                    }
                    Object nearest = row.getTag(R.id.tvCourseMeta);
                    if (nearest instanceof Long) {
                        TextView meta = row.findViewById(R.id.tvCourseMeta);
                        bindCourseTime(meta, (Integer) meta.getTag(), (Long) nearest);
                    }
                }
            }
            ui.postDelayed(this, 60000L - System.currentTimeMillis() % 60000L);
        }
    };

    private void refreshOverview() {
        long now = System.currentTimeMillis();
        Calendar tomorrow = Calendar.getInstance();
        tomorrow.add(Calendar.DAY_OF_MONTH, 1);
        tomorrow.set(Calendar.HOUR_OF_DAY, 0);
        tomorrow.set(Calendar.MINUTE, 0);
        tomorrow.set(Calendar.SECOND, 0);
        tomorrow.set(Calendar.MILLISECOND, 0);
        int today = 0, soon = 0, overdue = 0;
        for (Assignment item : cachedAll) {
            if (item.deadlineMs <= 0) {
                continue;
            }
            if (item.deadlineMs <= now) {
                overdue++;
                continue;
            }
            if (item.deadlineMs < tomorrow.getTimeInMillis()) {
                today++;
            }
            if (item.deadlineMs <= now + 7L * 86400000L) {
                soon++;
            }
        }
        String summary = "今天截止 " + today + " 项 · 未来 7 天共 " + soon + " 项";
        if (overdue > 0) {
            summary += " · 已过期 " + overdue + " 项";
        }
        tvOverview.setText(summary);
    }

    private final Runnable prewarmTabs = new Runnable() {
        @Override
        public void run() {
            if (busy || isFinishing() || isDestroyed()) {
                return;
            }
            Looper.myQueue().addIdleHandler(new MessageQueue.IdleHandler() {
                @Override
                public boolean queueIdle() {
                    if (busy || isFinishing() || isDestroyed()) {
                        return false;
                    }
                    Prefs p = Prefs.get(MainActivity.this);
                    if (!dateBuilt) {
                        ensureTabBuilt(p, "date", false);
                    } else if (!courseBuilt) {
                        ensureTabBuilt(p, "course", false);
                    } else if (!calBuilt) {
                        ensureTabBuilt(p, "cal", false);
                    }
                    if (!dateBuilt || !courseBuilt || !calBuilt) {
                        ui.postDelayed(prewarmTabs, 32L);
                    }
                    return false;
                }
            });
        }
    };

    private final Runnable widgetRefreshTask = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            refreshCheer(Prefs.get(MainActivity.this), cachedAll);
        }
    };

    /** 「设置」连点 5 次的暗门：第 5 下直接进诊断页；只点一两次则照常进设置。 */
    private int settingsTaps = 0;
    private long settingsTapAt = 0L;
    private final Runnable openSettingsSoon = new Runnable() {
        @Override
        public void run() {
            int n = settingsTaps;
            settingsTaps = 0;
            if (n > 0 && n < 5) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        }
    };

    /** 日历视图里选中的那一天（0 = 没选） */
    private int selDay = 0;

    /** 最近一次手指按下的屏幕坐标：长按菜单要「从指尖弹出来」。 */
    private int touchX;
    private int touchY;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvOverview = (TextView) findViewById(R.id.tvOverview);
        tvHint = (TextView) findViewById(R.id.tvHint);
        tvProgress = (TextView) findViewById(R.id.tvProgress);
        tvListTitle = (TextView) findViewById(R.id.tvListTitle);
        tvFooter = (TextView) findViewById(R.id.tvFooter);
        tvStreak = (TextView) findViewById(R.id.tvStreak);
        btnHistory = (TextView) findViewById(R.id.btnHistory);
        btnLogin = (View) findViewById(R.id.btnLogin);
        btnSync = (View) findViewById(R.id.btnSync);
        btnSettings = (View) findViewById(R.id.btnSettings);
        btnDebug = (View) findViewById(R.id.btnDebug);
        btnVerify = (View) findViewById(R.id.btnVerify);
        btnManual = (View) findViewById(R.id.btnManual);
        btnWipeAll = (View) findViewById(R.id.btnWipeAll);
        segControl = (LiquidSegmentedControl) findViewById(R.id.segControl);
        progress = (ProgressBar) findViewById(R.id.progress);
        llList = (LinearLayout) findViewById(R.id.llList);
        pageDate = new TabPageLayout(this);
        pageCourse = new TabPageLayout(this);
        pageCal = new TabPageLayout(this);
        LinearLayout.LayoutParams pageLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llList.addView(pageDate, pageLp);
        llList.addView(pageCourse, pageLp);
        llList.addView(pageCal, pageLp);
        floatBar = (LiquidDockLayout) findViewById(R.id.floatBar);
        heroCard = (View) findViewById(R.id.heroCard);
        liquidBg = (LiquidBackdropView) findViewById(R.id.liquidBg);
        ScrollView mainScroll = (ScrollView) findViewById(R.id.scroll);
        EdgeToEdge.apply(this, mainScroll, floatBar);
        LiquidGlass.attach(heroCard, 28f, null);
        LiquidGlass.attach(btnHistory, 999f, null);
        LiquidGlass.attach(btnManual, 999f, null);
        LiquidGlass.attach(btnSettings, 999f, null);
        if (floatBar != null) {
            floatBar.setBackdropTargets(liquidBg, pageDate);
        }
        if (segControl != null) {
            segControl.setBackdropSource(liquidBg);
            segControl.setOnTabSelectedListener(new LiquidSegmentedControl.OnTabSelectedListener() {
                @Override
                public void onTabSelected(int index) {
                    String mode = index == 1 ? "course" : (index == 2 ? "cal" : "date");
                    Prefs p = Prefs.get(MainActivity.this);
                    p.viewMode = mode;
                    if (!"cal".equals(mode) && selDay != 0) {
                        selDay = 0;
                        if (calBuilt) {
                            updateCalDaySelection(p, false);
                        }
                    }
                    p.save();
                    // 预缓存分页瞬间显隐切换：< 0.15ms 零 XML 膨胀、零 IPC，绝不打断液态玻璃滑钮 120fps 优雅滑行！
                    switchTab(p, mode, true);
                }
            });
        }
        // 上下滑到底时来一点「液态阻尼」回弹
        if (Build.VERSION.SDK_INT < 31) { setupBounce((ScrollView) findViewById(R.id.scroll)); }
        // 底部悬浮条 + 顶卡视差 + 极光背景联动
        setupFloatBarHide();
        if (savedInstanceState == null) {
            playIntro();
        }

        btnHistory.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, HistoryActivity.class));
            }
        });
        btnLogin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, LoginActivity.class));
            }
        });
        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSync(true);
            }
        });
        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now - settingsTapAt > 1600L) {
                    settingsTaps = 0;
                }
                settingsTapAt = now;
                settingsTaps++;
                ui.removeCallbacks(openSettingsSoon);
                if (settingsTaps >= 5) {
                    settingsTaps = 0;
                    Toast.makeText(MainActivity.this, "已打开诊断", Toast.LENGTH_SHORT).show();
                    startActivity(new Intent(MainActivity.this, DebugActivity.class));
                } else {
                    if (settingsTaps >= 2) {
                        Toast.makeText(MainActivity.this, "再点 " + (5 - settingsTaps) + " 次进诊断", Toast.LENGTH_SHORT).show();
                    }
                    ui.postDelayed(openSettingsSoon, 400L);
                }
            }
        });
        btnDebug.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DebugActivity.class));
            }
        });
        btnVerify.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent it = new Intent(MainActivity.this, LoginActivity.class);
                it.putExtra(LoginActivity.EXTRA_URL, LoginActivity.VERIFY_URL);
                startActivity(it);
            }
        });
        btnManual.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, ManualActivity.class));
            }
        });
        btnWipeAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmWipe();
            }
        });

        requestPerms();
        Notifier.ensureChannel(this);
    }

    private View.OnClickListener modeClick(final String mode) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final Prefs p = Prefs.get(MainActivity.this);
                p.viewMode = mode;
                if (!"cal".equals(mode)) {
                    selDay = 0;
                }
                p.save();
                setTabs(mode);
                switchTab(p, mode, true);
            }
        };
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        minuteTick.run();
        if (Prefs.get(this).watchSyncEnabled) {
            WatchSyncService.ensureRunning(this);
        }
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(minuteTick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(prewarmTabs);
        ui.removeCallbacks(widgetRefreshTask);
        ui.removeCallbacks(openSettingsSoon);
    }

    // ---------------- 一键清空 ----------------

    private void confirmWipe() {
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("一键清空？")
                .setMessage("会把本 App 写进日历的全部日程删掉（包括手动添加的），你自己手写的日程不受影响。删完想再来一次：回主页点「⚡ 立即同步」。")
                .setNegativeButton("算了", null)
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        doWipe();
                    }
                })
                .create();
        Glass.show(dlg);
    }

    private void doWipe() {
        if (busy) {
            Toast.makeText(this, "正在同步，等它跑完再清", Toast.LENGTH_SHORT).show();
            return;
        }
        busy = true;
        Toast.makeText(this, "正在清空…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int n = CalendarSyncer.wipe(MainActivity.this);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        Toast.makeText(MainActivity.this, "已清空 " + n + " 条日程", Toast.LENGTH_LONG).show();
                        lastRenderedSig = "";
                        refreshStatus();
                    }
                });
            }
        }, "cxhw-wipe").start();
    }

    // ---------------- 权限 ----------------

    private void requestPerms() {
        ArrayList<String> need = new ArrayList<String>();
        boolean writeCalendar = Prefs.get(this).writeCalendar;
        if (writeCalendar && checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.READ_CALENDAR);
        }
        if (writeCalendar && checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.WRITE_CALENDAR);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            need.add("android.permission.POST_NOTIFICATIONS");
        }
        if (Build.VERSION.SDK_INT >= 31
                && Prefs.get(this).watchSyncEnabled
                && checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED) {
            need.add("android.permission.BLUETOOTH_CONNECT");
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), 100);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        refreshStatus();
        if (code == 100 && CalendarSyncer.hasPermission(this)) {
            Toast.makeText(this, "权限已给，可以点「立即同步」了", Toast.LENGTH_SHORT).show();
        }
        if (Prefs.get(this).watchSyncEnabled && WatchBridge.hasBtPermission(this)) {
            WatchSyncService.ensureRunning(this);
        }
    }

    // ---------------- 顶部状态 ----------------

    private void refreshStatus() {
        Prefs p = Prefs.get(this);
        StringBuilder sb = new StringBuilder();
        java.util.List<String> plats = new java.util.ArrayList<String>();
        if (p.loggedIn()) { plats.add("学习通"); }
        if (p.yktLoggedIn()) { plats.add("雨课堂"); }
        if (p.moocLoggedIn()) { plats.add("慕课"); }
        if (p.unipusLoggedIn()) { plats.add("U校园"); }
        if (p.kt51LoggedIn()) { plats.add("51课堂"); }
        if (plats.isEmpty()) {
            sb.append("未登录账号");
        } else {
            sb.append("已登录 ");
            for (int pi = 0; pi < plats.size(); pi++) {
                if (pi > 0) { sb.append("·"); }
                sb.append(plats.get(pi));
            }
        }
        if (p.lastSyncAt > 0) {
            sb.append(" · ").append(Parse.fmtDateTime(p.lastSyncAt));
            String brief = briefResult(p.lastSyncResult);
            if (brief.length() > 0) {
                sb.append(" · ").append(brief);
            }
        } else {
            sb.append(" · 尚未同步");
        }
        tvStatus.setText(sb.toString());
        int streak = Stats.earlyStreak(p);
        if (streak > 0) {
            tvStreak.setVisibility(View.VISIBLE);
            tvStreak.setText("已连续 " + streak + " 次提前完成");
        } else {
            tvStreak.setVisibility(View.GONE);
        }

        boolean risk = p.lastRisk != null && p.lastRisk.length() > 0;
        btnVerify.setVisibility(View.GONE);
        if (risk) {
            tvHint.setVisibility(View.VISIBLE);
            tvHint.setText("上次同步触发风控验证，已自动暂停。请前往「设置 → 重新登录」完成验证，回来后再点「立即同步」。");
        } else if (!p.anyLoggedIn()) {
            tvHint.setVisibility(View.VISIBLE);
            tvHint.setText("请前往「设置」登录学习通或雨课堂，也可以直接添加作业。");
        } else if (p.writeCalendar && !CalendarSyncer.hasPermission(this)) {
            tvHint.setVisibility(View.VISIBLE);
            tvHint.setText("目前只更新本地列表。要写入系统日历，请在手机设置中授予日历权限。");
        } else {
            tvHint.setVisibility(View.GONE);
            tvHint.setText("");
        }
        renderAll(p);
        tvFooter.setVisibility(p.manualUsed ? View.GONE : View.VISIBLE);
    }
    // ---------------- 列表渲染 ----------------

    private void renderAll(Prefs p) {
        ui.removeCallbacks(prewarmTabs);
        ui.removeCallbacks(widgetRefreshTask);
        String sig = p.viewMode + "|" + p.calMonth + "|" + p.lastSyncAt + "|"
                + (p.syncMap == null ? "0" : (p.syncMap.length() + ":" + p.syncMap.hashCode()));
        boolean activeBuilt = "course".equals(p.viewMode) ? courseBuilt : ("cal".equals(p.viewMode) ? calBuilt : dateBuilt);
        if (sig.equals(lastRenderedSig) && activeBuilt) {
            setTabs(p.viewMode);
            if (floatBar != null) {
                floatBar.refreshBackdrop();
            }
            ui.postDelayed(widgetRefreshTask, 600L);
            return;
        }
        lastRenderedSig = sig;
        cachedAll = CalendarSyncer.pending(p);
        refreshOverview();
        dateBuilt = false;
        courseBuilt = false;
        calBuilt = false;
        setTabs(p.viewMode);
        switchTab(p, p.viewMode, false);
        ui.postDelayed(prewarmTabs, 760L);
        ui.postDelayed(widgetRefreshTask, 600L);
    }

    private void ensureTabBuilt(Prefs p, String mode, boolean animateRows) {
        if ("course".equals(mode)) {
            if (!courseBuilt) {
                courseBuilt = true;
                renderCourse(p, cachedAll, animateRows);
            }
        } else if ("cal".equals(mode)) {
            if (!calBuilt) {
                calBuilt = true;
                renderCalendar(p, cachedAll, animateRows);
            }
        } else {
            if (!dateBuilt) {
                dateBuilt = true;
                renderDate(p, cachedAll, animateRows);
            }
        }
    }

    private void switchTab(Prefs p, String mode, boolean animateTransition) {
        if (floatBar != null) {
            barHidden = false;
            floatBar.animate().cancel();
            floatBar.setTranslationY(0f);
            floatBar.setScaleX(1f);
            floatBar.setScaleY(1f);
            floatBar.setAlpha(1f);
        }
        ensureTabBuilt(p, mode, !animateTransition);
        final TabPageLayout activePage = "course".equals(mode)
                ? pageCourse
                : ("cal".equals(mode) ? pageCal : pageDate);
        pageDate.setVisibility(activePage == pageDate ? View.VISIBLE : View.GONE);
        pageCourse.setVisibility(activePage == pageCourse ? View.VISIBLE : View.GONE);
        pageCal.setVisibility(activePage == pageCal ? View.VISIBLE : View.GONE);
        tvListTitle.setVisibility(View.VISIBLE);
        tvListTitle.setText("course".equals(mode) ? titleCourse : ("cal".equals(mode) ? titleCal : titleDate));
        if (floatBar != null) {
            floatBar.setBackdropTargets(liquidBg, activePage);
        }
        if (animateTransition && !Glass.motionOff(this)) {
            activePage.animate().cancel();
            activePage.setAlpha(0.55f);
            activePage.setTranslationY(dp(7));
            activePage.animate().alpha(1f).translationY(0f)
                    .setDuration(180L)
                    .setInterpolator(LiquidOptics.IOS_SMOOTH_SPRING)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (floatBar != null) {
                                floatBar.refreshBackdrop();
                            }
                        }
                    }).start();
        } else {
            activePage.animate().cancel();
            activePage.setAlpha(1f);
            activePage.setTranslationY(0f);
            if (floatBar != null) {
                floatBar.post(new Runnable() {
                    @Override
                    public void run() {
                        if (floatBar != null) {
                            floatBar.refreshBackdrop();
                        }
                    }
                });
            }
        }
    }

    /** 后台让 AI 给桌面小组件写一句话，并把繁重的 Widget IPC 全部移出主线程。 */
    private void refreshCheer(final Prefs p, final List<Assignment> all) {
        final android.content.Context appCtx = getApplicationContext();
        final List<Assignment> snapshot = new ArrayList<Assignment>(all);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CxhwWidget.updateAll(appCtx);
                    String course = "";
                    String name = "";
                    long nearest = 0L;
                    long now = System.currentTimeMillis();
                    for (Assignment e : snapshot) {
                        if (e.deadlineMs <= 0 || e.deadlineMs < now - 3600000L) {
                            continue;
                        }
                        course = e.courseName;
                        name = e.displayName();
                        nearest = e.deadlineMs;
                        break;
                    }
                    final String line = Summarizer.cheerForWidget(p, course, name, nearest);
                    if (!p.syncMap.equals(Prefs.get(appCtx).syncMap)) {
                        return;
                    }
                    p.cheerLine = line;
                    p.save();
                    CxhwWidget.updateAll(appCtx);
                } catch (Throwable ignored) {
                }
            }
        }, "cxhw-cheer").start();
    }

    private int tabIndexOf(String mode) {
        if ("course".equals(mode)) {
            return 1;
        }
        if ("cal".equals(mode)) {
            return 2;
        }
        return 0;
    }

    private void setTabs(String mode) {
        if (segControl != null) {
            segControl.setSelectedIndex(tabIndexOf(mode), false);
        }
    }

    private void renderDate(Prefs p, List<Assignment> all, boolean animateRows) {
        pageDate.removeAllViews();
        titleDate = all.isEmpty() ? "待办作业" : "按日期 · " + all.size() + " 条";
        if (all.isEmpty()) {
            addEmpty(pageDate, "暂无待办作业");
            return;
        }
        int n = 0;
        for (Assignment e : all) {
            addAssignmentRow(p, e, pageDate, n++, animateRows);
        }
    }

    private void renderCourse(Prefs p, List<Assignment> all, boolean animateRows) {
        pageCourse.removeAllViews();
        titleCourse = all.isEmpty() ? "按课程" : "按课程 · " + all.size() + " 条";
        if (all.isEmpty()) {
            addEmpty(pageCourse, "暂无待办作业");
            return;
        }
        Map<String, List<Assignment>> groups = new LinkedHashMap<String, List<Assignment>>();
        for (Assignment e : all) {
            String course = e.courseName == null || e.courseName.length() == 0 ? "未分课程" : e.courseName;
            List<Assignment> list = groups.get(course);
            if (list == null) {
                list = new ArrayList<Assignment>();
                groups.put(course, list);
            }
            list.add(e);
        }
        LayoutInflater inf = LayoutInflater.from(this);
        for (Map.Entry<String, List<Assignment>> g : groups.entrySet()) {
            List<Assignment> list = g.getValue();
            long nearest = 0L;
            StringBuilder cover = new StringBuilder();
            for (Assignment e : list) {
                if (e.deadlineMs > 0 && (nearest == 0 || e.deadlineMs < nearest)) {
                    nearest = e.deadlineMs;
                }
                if (cover.length() == 0 && e.cover.length() > 0) {
                    cover.append(e.cover);
                }
            }
            View head = inf.inflate(R.layout.item_course, pageCourse, false);
            ImageView iv = (ImageView) head.findViewById(R.id.ivCourseCover);
            TextView name = (TextView) head.findViewById(R.id.tvCourseName);
            TextView meta = (TextView) head.findViewById(R.id.tvCourseMeta);
            name.setText(g.getKey());
            applyCoverClip(iv);
            final String groupName = g.getKey();
            trackTouch(head);
            head.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    askRenameCourse(p, groupName);
                    return true;
                }
            });
            head.setTag(R.id.tvCourseMeta, nearest);
            meta.setTag(list.size());
            bindCourseTime(meta, list.size(), nearest);
            if (cover.length() > 0) {
                CoverLoader.into(iv, cover.toString(), p.cookie);
            }
            pageCourse.addView(head);
            for (Assignment e : list) {
                addAssignmentRow(p, e, pageCourse, 0, animateRows);
            }
        }
    }

    // ---------------- 日历视图 ----------------

    private void renderCalendar(Prefs p, List<Assignment> all, boolean animateRows) {
        pageCal.removeAllViews();
        Calendar cal = Calendar.getInstance();
        int year = cal.get(Calendar.YEAR);
        int month = cal.get(Calendar.MONTH);
        if (p.calMonth != null && p.calMonth.matches("\\d{4}-\\d{1,2}")) {
            try {
                String[] parts = p.calMonth.split("-");
                year = Integer.parseInt(parts[0]);
                month = Integer.parseInt(parts[1]) - 1;
            } catch (Exception ignored) {
            }
        }
        final int yy = year;
        final int mm = month;
        calBuiltYear = yy;
        calBuiltMonth = mm;
        int monthCount = 0;
        for (Assignment e : all) {
            if (e.deadlineMs > 0 && inMonth(e.deadlineMs, yy, mm)) {
                monthCount++;
            }
        }
        titleCal = "本月待办 · " + monthCount + " 条";

        LinearLayout calCard = new LinearLayout(this);
        calCard.setOrientation(LinearLayout.VERTICAL);
        calCard.setBackgroundResource(R.drawable.bg_glass_card);
        calCard.setElevation(dp(1));
        calCard.setPadding(dp(12), dp(12), dp(12), dp(10));
        LinearLayout.LayoutParams calLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        calLp.bottomMargin = dp(8);
        calCard.setLayoutParams(calLp);

        calCard.addView(monthHeader(p, yy, mm));

        LinearLayout weekRow = new LinearLayout(this);
        weekRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(8);
        wlp.bottomMargin = dp(4);
        weekRow.setLayoutParams(wlp);
        String[] names = {"一", "二", "三", "四", "五", "六", "日"};
        for (String s : names) {
            TextView tv = new TextView(this);
            tv.setText(s);
            tv.setTextSize(11f);
            tv.setTextColor(0xFF8C9099);
            tv.setGravity(android.view.Gravity.CENTER);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, dp(22), 1f));
            weekRow.addView(tv);
        }
        calCard.addView(weekRow);

        Calendar first = Calendar.getInstance();
        first.clear();
        first.set(yy, mm, 1);
        Calendar last = Calendar.getInstance();
        last.clear();
        last.set(yy, mm, first.getActualMaximum(Calendar.DAY_OF_MONTH));
        int startWeek = cal2Week(first); // 周一=0
        int days = last.get(Calendar.DAY_OF_MONTH);
        calDayNums = new TextView[days + 1];
        calDayDots = new View[days + 1];
        calDayCounts = new int[days + 1];
        int idx = startWeek;
        LinearLayout row = null;
        for (int i = 0; i < startWeek; i++) {
            if (row == null) {
                row = newRow();
            }
            row.addView(emptyCell());
        }
        for (int day = 1; day <= days; day++) {
            if (row == null) {
                row = newRow();
            }
            final int d = day;
            int count = 0;
            long dayStart = dayStart(yy, mm, day);
            for (Assignment e : all) {
                if (e.deadlineMs >= dayStart && e.deadlineMs < dayStart + 24L * 3600 * 1000) {
                    count++;
                }
            }
            FrameLayout cell = new FrameLayout(this);
            final boolean sel = selDay == day;
            final boolean today = isToday(yy, mm, day);
            TextView num = new TextView(this);
            num.setText(String.valueOf(day));
            num.setTextSize(12.5f);
            num.setGravity(android.view.Gravity.CENTER);
            num.setLayoutParams(new FrameLayout.LayoutParams(dp(30), dp(30), android.view.Gravity.CENTER));
            if (sel) {
                num.setBackgroundResource(R.drawable.bg_day_sel);
                num.setTextColor(0xFFFFFFFF);
            } else if (today) {
                num.setBackgroundResource(R.drawable.bg_day_today);
                num.setTextColor(0xFF7C6CF8);
            } else {
                num.setTextColor(count > 0 ? 0xFF2A2342 : 0xFF9A93B5);
            }
            cell.addView(num);
            calDayNums[day] = num;
            calDayCounts[day] = count;
            if (count > 0) {
                View dot = new View(this);
                FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(5), dp(5),
                        android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
                dlp.bottomMargin = dp(3);
                dot.setLayoutParams(dlp);
                dot.setBackgroundResource(sel ? R.drawable.bg_dot_white : R.drawable.bg_dot);
                cell.addView(dot);
                calDayDots[day] = dot;
            }
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selDay = (selDay == d) ? 0 : d;
                    v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(90L).withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            v.animate().scaleX(1f).scaleY(1f).setDuration(150L)
                                    .setInterpolator(android.view.animation.AnimationUtils.loadInterpolator(
                                            MainActivity.this, android.R.interpolator.decelerate_quint))
                                    .withEndAction(new Runnable() {
                                        @Override
                                        public void run() {
                                            updateCalDaySelection(Prefs.get(MainActivity.this), false);
                                        }
                                    }).start();
                        }
                    }).start();
                }
            });
            cell.setLayoutParams(new LinearLayout.LayoutParams(0, dp(44), 1f));
            row.addView(cell);

            idx++;
            if (idx % 7 == 0) {
                calCard.addView(row);
                row = null;
            }
        }
        if (row != null) {
            while (idx % 7 != 0) {
                row.addView(emptyCell());
                idx++;
            }
            calCard.addView(row);
        }
        pageCal.addView(calCard);
        updateCalDaySelection(p, animateRows);
    }

    private void updateCalDaySelection(Prefs p, boolean animateRows) {
        if (calDayNums != null) {
            for (int day = 1; day < calDayNums.length; day++) {
                TextView num = calDayNums[day];
                if (num == null) {
                    continue;
                }
                boolean sel = (selDay == day);
                boolean today = isToday(calBuiltYear, calBuiltMonth, day);
                int count = calDayCounts != null ? calDayCounts[day] : 0;
                if (sel) {
                    num.setBackgroundResource(R.drawable.bg_day_sel);
                    num.setTextColor(0xFFFFFFFF);
                } else if (today) {
                    num.setBackgroundResource(R.drawable.bg_day_today);
                    num.setTextColor(0xFF7C6CF8);
                } else {
                    num.setBackgroundResource(0);
                    num.setTextColor(count > 0 ? 0xFF2A2342 : 0xFF9A93B5);
                }
                if (calDayDots != null && calDayDots[day] != null) {
                    calDayDots[day].setBackgroundResource(sel ? R.drawable.bg_dot_white : R.drawable.bg_dot);
                }
            }
        }
        while (pageCal.getChildCount() > 1) {
            pageCal.removeViewAt(1);
        }
        if (selDay > 0) {
            long dayStart = dayStart(calBuiltYear, calBuiltMonth, selDay);
            List<Assignment> todays = new ArrayList<Assignment>();
            for (Assignment e : cachedAll) {
                if (e.deadlineMs >= dayStart && e.deadlineMs < dayStart + 24L * 3600 * 1000) {
                    todays.add(e);
                }
            }
            TextView sep = new TextView(this);
            sep.setText((calBuiltMonth + 1) + " 月 " + selDay + " 日 · " + todays.size() + " 条");
            sep.setTextSize(13f);
            sep.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            sep.setTextColor(0xFF181A1F);
            sep.setPadding(dp(2), dp(8), 0, dp(8));
            pageCal.addView(sep);
            if (todays.isEmpty()) {
                addEmpty(pageCal, "这一天没有截止的作业。");
            }
            for (Assignment e : todays) {
                addAssignmentRow(p, e, pageCal, 0, animateRows);
            }
        } else {
            addEmpty(pageCal, "点按带圆点的日期，查看当天截止作业。");
        }
        if (floatBar != null) {
            floatBar.refreshBackdrop();
        }
    }

    private LinearLayout monthHeader(final Prefs p, final int year, final int month) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bar.setLayoutParams(lp);

        TextView prev = new TextView(this);
        prev.setText("‹");
        prev.setTextSize(22f);
        prev.setTextColor(0xFF7C6CF8);
        prev.setPadding(dp(12), dp(2), dp(14), dp(2));
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shiftMonth(p, year, month, -1);
            }
        });

        TextView title = new TextView(this);
        title.setText(year + " 年 " + (month + 1) + " 月");
        title.setTextSize(15.5f);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD));
        title.setTextColor(0xFF2A2342);
        title.setGravity(android.view.Gravity.CENTER);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView next = new TextView(this);
        next.setText("›");
        next.setTextSize(22f);
        next.setTextColor(0xFF7C6CF8);
        next.setPadding(dp(14), dp(2), dp(12), dp(2));
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shiftMonth(p, year, month, 1);
            }
        });
        bar.addView(prev);
        bar.addView(title);
        bar.addView(next);
        return bar;
    }

    private void shiftMonth(Prefs p, int year, int month, int delta) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(year, month, 1);
        c.add(Calendar.MONTH, delta);
        p.calMonth = String.format(java.util.Locale.CHINA, "%04d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1);
        selDay = 0;
        p.save();
        final float slide = dp(delta * 14);
        calBuilt = false;
        ensureTabBuilt(p, "cal", false);
        tvListTitle.setText(titleCal);
        if (Glass.motionOff(this)) {
            if (floatBar != null) {
                floatBar.refreshBackdrop();
            }
            return;
        }
        pageCal.animate().cancel();
        pageCal.setTranslationX(slide);
        pageCal.animate().translationX(0f).setDuration(180L)
                .setInterpolator(LiquidOptics.IOS_SMOOTH_SPRING)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (floatBar != null) {
                            floatBar.refreshBackdrop();
                        }
                    }
                })
                .start();
    }

    private LinearLayout newRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private View emptyCell() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, dp(46), 1f));
        return v;
    }

    private int cal2Week(Calendar c) {
        int dow = c.get(Calendar.DAY_OF_WEEK); // 1=周日
        return (dow + 5) % 7; // 周一=0
    }

    private boolean inMonth(long ms, int year, int month) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(Calendar.YEAR) == year && c.get(Calendar.MONTH) == month;
    }

    private boolean isToday(int year, int month, int day) {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.YEAR) == year && c.get(Calendar.MONTH) == month
                && c.get(Calendar.DAY_OF_MONTH) == day;
    }

    private long dayStart(int year, int month, int day) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(year, month, day, 0, 0, 0);
        return c.getTimeInMillis();
    }

    // ---------------- 单行 + 长按删除 ----------------

    private void addEmpty(LinearLayout target, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setLineSpacing(dp(3), 1f);
        tv.setTextColor(0xFF6E737D);
        tv.setBackgroundResource(R.drawable.bg_soft);
        tv.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        tv.setLayoutParams(lp);
        target.addView(tv);
    }

    private static void bindCourseTime(TextView meta, int count, long nearest) {
        String suffix = nearest > 0 ? " · 最近一项" + Parse.countdown(nearest) : "";
        meta.setText(count + " 项作业" + suffix);
    }

    private static void bindDeadline(View row, Assignment item) {
        TextView deadline = row.findViewById(R.id.tvItemSub);
        View bar = row.findViewById(R.id.vUrgencyBar);
        String text = item.deadlineMs > 0 ? "截止 " + Parse.fmtDateTime(item.deadlineMs)
                + " · " + Parse.countdown(item.deadlineMs) : "";
        if (item.plannedMs > 0 && item.plannedMs < 4102444800000L) {
            text += (text.isEmpty() ? "" : "\n") + "计划 " + Parse.fmtDateTime(item.plannedMs) + " 完成";
        }
        if (!text.contentEquals(deadline.getText())) {
            deadline.setText(text);
        }
        long left = item.deadlineMs - System.currentTimeMillis();
        if (item.deadlineMs > 0 && left <= 86400000L) {
            bar.setBackgroundResource(R.drawable.bg_bar_urgent);
            deadline.setTextColor(0xFFC33250);
        } else if (item.deadlineMs > 0 && left <= 3L * 86400000L) {
            bar.setBackgroundResource(R.drawable.bg_bar_soon);
            deadline.setTextColor(0xFF94520D);
        } else {
            bar.setBackgroundResource(R.drawable.bg_bar);
            deadline.setTextColor(0xFF5946CF);
        }
    }

    private void addAssignmentRow(final Prefs p, final Assignment e, LinearLayout target, int animIndex, boolean animateRow) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_assignment, target, false);
        TextView t1 = (TextView) row.findViewById(R.id.tvItemTitle);
        TextView t3 = (TextView) row.findViewById(R.id.tvItemBody);
        t1.setText(e.displayName());
        row.setTag(R.id.tvItemSub, e);
        bindDeadline(row, e);
        String body = (e.courseName.length() > 0 ? e.courseName + " · " : "") + e.status;
        if (body.endsWith(" · ")) {
            body = body.substring(0, body.length() - 3);
        }
        t3.setText(body);
        t3.setVisibility(body.trim().length() > 0 ? View.VISIBLE : View.GONE);
        trackTouch(row);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openEdit(e);
            }
        });
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                rowMenu(e);
                return true;
            }
        });
        if (animateRow && !Glass.motionOff(this)) {
            try {
                android.view.animation.Animation an =
                        android.view.animation.AnimationUtils.loadAnimation(this, R.anim.list_in);
                an.setStartOffset(Math.min(animIndex, 8) * 32L);
                row.startAnimation(an);
            } catch (Exception ignored) {
            }
        }
        target.addView(row);
    }

    /** 状态卡上只放一句短结果，详细结果在诊断页。 */
    private String briefResult(String s) {
        if (s == null) {
            return "";
        }
        String v = s.replace('\n', ' ').trim();
        int cut = v.indexOf('；');
        if (cut > 0) {
            v = v.substring(0, cut);
        }
        return v.length() > 26 ? v.substring(0, 26) + "…" : v;
    }

    /** 长按弹出的 iOS 26 悬浮液态玻璃菜单：Q 弹涌出、丝滑收起。 */
    private void rowMenu(final Assignment e) {
        final String[] items = new String[]{"✅ 我已写完（提交证明）", "✏️ 修改名称与时间", "⏱ 设置预计完成时间", "🗑 删除这条日程"};
        final boolean[] dangers = new boolean[]{false, false, false, true};
        LiquidMenu.show(this, e.displayName(), items, dangers, touchX, touchY, new LiquidMenu.OnPick() {
            @Override
            public void onPick(int which) {
                if (which == 0) {
                    openProof(e);
                } else if (which == 1) {
                    openEdit(e);
                } else if (which == 2) {
                    pickPlanned(e);
                } else {
                    confirmDelete(e);
                }
            }
        });
    }

    private void openProof(Assignment e) {
        Intent it = new Intent(this, ProofActivity.class);
        it.putExtra(ProofActivity.EXTRA_KEY, e.key);
        it.putExtra(ProofActivity.EXTRA_COURSE, e.courseName);
        it.putExtra(ProofActivity.EXTRA_NAME, e.displayName());
        it.putExtra(ProofActivity.EXTRA_DEADLINE, e.deadlineMs);
        startActivity(it);
    }

    private void pickPlanned(final Assignment e) {
        long now = System.currentTimeMillis();
        if (e.deadlineMs <= now + 60000L) {
            Toast.makeText(this, "离截止不足一分钟，无法再设置计划提醒", Toast.LENGTH_SHORT).show();
            return;
        }
        long initial = e.plannedMs > now && e.plannedMs < e.deadlineMs ? e.plannedMs
                : Math.min(e.deadlineMs - 60000L, now + 2L * 3600000L);
        Picker.pick(this, "预计写完时间", initial, new Picker.Done() {
            @Override
            public void onPicked(long ms) {
                if (ms <= System.currentTimeMillis() || ms >= e.deadlineMs) {
                    AlertDialog dlg = new AlertDialog.Builder(MainActivity.this)
                            .setTitle("请调整计划时间")
                            .setMessage("请选择晚于现在、早于截止时间 " + Parse.fmtDateTime(e.deadlineMs) + " 的时间。")
                            .setPositiveButton("重新选", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int w) {
                                    pickPlanned(e);
                                }
                            })
                            .setNegativeButton("算了", null)
                            .create();
                    Glass.show(dlg, touchX, touchY);
                    return;
                }
                if (!CalendarSyncer.setPlanned(MainActivity.this, Prefs.get(MainActivity.this), e.key, ms)) {
                    Toast.makeText(MainActivity.this, "计划写完时间不能晚于截止时间", Toast.LENGTH_LONG).show();
                    return;
                }
                Toast.makeText(MainActivity.this, "计划 " + Parse.fmtDateTime(ms) + " 写完，到点我会来催你", Toast.LENGTH_LONG).show();
                lastRenderedSig = "";
                refreshStatus();
            }
        });
    }

    /** 用「手动添加」页的编辑模式改名字/时间。 */
    private void openEdit(Assignment e) {
        Intent it = new Intent(this, ManualActivity.class);
        it.putExtra(ManualActivity.EXTRA_KEY, e.key);
        it.putExtra(ManualActivity.EXTRA_EID, e.eventId);
        it.putExtra(ManualActivity.EXTRA_COURSE, e.courseName);
        it.putExtra(ManualActivity.EXTRA_NAME, e.displayName());
        it.putExtra(ManualActivity.EXTRA_DL, e.deadlineMs);
        startActivity(it);
    }

    private void confirmDelete(final Assignment e) {
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("删掉这条日程？")
                .setMessage(e.displayName() + "\n\n会同时删掉日历里的这条，并把它从同步记录里去掉；下次同步如果作业还没交，它会再回来。")
                .setNegativeButton("算了", null)
                .setPositiveButton("删掉", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        doDelete(e);
                    }
                })
                .create();
        Glass.show(dlg);
    }

    private void doDelete(final Assignment e) {
        Toast.makeText(this, "正在删除…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int n = CalendarSyncer.deleteOne(MainActivity.this, Prefs.get(MainActivity.this), e.key, e.eventId);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(MainActivity.this, n > 0 ? "已删掉这条日程" : "日历里没找到它，记录已清掉", Toast.LENGTH_SHORT).show();
                        lastRenderedSig = "";
                        refreshStatus();
                    }
                });
            }
        }, "cxhw-del").start();
    }

    // ---------------- 同步 ----------------

    private void startSync(final boolean manual) {
        if (busy) {
            Toast.makeText(this, "正在同步中…", Toast.LENGTH_SHORT).show();
            return;
        }
        Prefs p = Prefs.get(this);
        if (!p.anyLoggedIn()) {
            if (manual) {
                Toast.makeText(this, "先去设置登录学习通或雨课堂", Toast.LENGTH_SHORT).show();
                startActivity(new Intent(this, SettingsActivity.class));
            }
            return;
        }
        busy = true;
        progress.setVisibility(View.VISIBLE);
        tvProgress.setVisibility(View.VISIBLE);
        tvProgress.setText("准备同步…");
        btnSync.setEnabled(false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                final SyncEngine.Result r = SyncEngine.run(MainActivity.this, new Flow.Progress() {
                    @Override
                    public void step(final String message, final int percent) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                tvProgress.setText(message);
                            }
                        });
                    }
                });
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        progress.setVisibility(View.GONE);
                        btnSync.setEnabled(true);
                        tvProgress.setVisibility(r.items == null || r.items.isEmpty() ? View.GONE : View.VISIBLE);
                        if (r.items != null && !r.items.isEmpty()) {
                            tvProgress.setText(r.message);
                        }
                        if (r.ok) {
                            Toast.makeText(MainActivity.this, r.message, Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(MainActivity.this, "同步失败：" + r.message, Toast.LENGTH_LONG).show();
                        }
                        lastRenderedSig = "";
                        refreshStatus();
                    }
                });
            }
        }, "cxhw-sync").start();
    }

    public void openCalendar() {
        Jump.openCalendar(this);
    }

    /** 课程封面裁成圆角方块（配合 item_course 里的方框底）。 */
    private void applyCoverClip(ImageView iv) {
        if (iv == null) {
            return;
        }
        final float r = dp(10);
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
            }
        });
    }

    /** 长按课程分组头：独立液态玻璃弹窗改名（iOS 26 GPU 弹簧动效，丝滑不卡顿）。 */
    private void askRenameCourse(final Prefs p, final String oldName) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_rename_course, null);
        TextView desc = (TextView) view.findViewById(R.id.tvRenameDesc);
        final EditText et = (EditText) view.findViewById(R.id.etRenameCourse);
        View btnCancel = view.findViewById(R.id.btnRenameCancel);
        View btnSave = view.findViewById(R.id.btnRenameSave);
        desc.setText("该分组下共 " + countInCourse(p, oldName) + " 条作业会同步改名，并锁定不被后续同步覆盖。");
        et.setText(oldName);
        et.setSelection(et.getText().length());

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(view)
                .create();
        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String nn = et.getText().toString();
                dlg.dismiss();
                doRenameCourse(p, oldName, nn);
            }
        });
        Glass.showPlain(dlg, touchX, touchY);
    }

    private int countInCourse(Prefs p, String course) {
        int n = 0;
        try {
            JSONObject map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
            Iterator<String> it = map.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (k.startsWith("manual:")) {
                    continue;
                }
                JSONObject o = map.optJSONObject(k);
                if (o != null && course != null && course.equals(o.optString("course", ""))) {
                    n++;
                }
            }
        } catch (Exception ignored) {
        }
        return n;
    }

    private void doRenameCourse(final Prefs p, final String oldName, final String newName) {
        final String nn = newName == null ? "" : newName.trim();
        if (nn.length() == 0 || nn.equals(oldName)) {
            return;
        }
        Toast.makeText(this, "正在改…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int n = CalendarSyncer.renameCourse(MainActivity.this, p, oldName, nn);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (n > 0) {
                            Toast.makeText(MainActivity.this, "已把「" + oldName + "」改成「" + nn + "」，共 " + n + " 条", Toast.LENGTH_LONG).show();
                            lastRenderedSig = "";
                            refreshStatus();
                        } else {
                            Toast.makeText(MainActivity.this, "没有可改的条目（可能已经改过了）", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }, "cxhw-rename").start();
    }

    /** 挂载指尖跟随镜面高光 + 液态阻尼按压，同时记录坐标给长按弹层定位。 */
    private void trackTouch(View v) {
        LiquidGlass.attach(v, 22f, new LiquidGlass.TouchCallback() {
            @Override
            public void onDown(int rawX, int rawY) {
                touchX = rawX;
                touchY = rawY;
            }
        });
    }

    /**
     * 列表上下滑到尽头时的「Q 弹」：手指继续拖会轻微跟手，松手弹回去。
     * 幅度（46dp、0.32 比例）刻意比弹窗那种小，只是手感上的反馈。
     */
    private void setupBounce(final ScrollView sv) {
        if (sv == null) {
            return;
        }
        final View content = sv.getChildAt(0);
        if (content == null) {
            return;
        }
        sv.setOnTouchListener(new View.OnTouchListener() {
            private float downY;
            private boolean dragging;
            private float limit;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (limit <= 0) {
                    limit = dp(46);
                }
                int act = ev.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    downY = ev.getRawY();
                    dragging = false;
                    return false;
                }
                if (act == MotionEvent.ACTION_MOVE) {
                    float dy = ev.getRawY() - downY;
                    boolean atTop = !sv.canScrollVertically(-1);
                    boolean atBottom = !sv.canScrollVertically(1);
                    float over = 0f;
                    if (atTop && dy > 0) {
                        over = dy;
                    } else if (atBottom && dy < 0) {
                        over = dy;
                    }
                    if (over != 0f) {
                        float pull = over * 0.32f;
                        if (pull > limit) {
                            pull = limit;
                        } else if (pull < -limit) {
                            pull = -limit;
                        }
                        content.setTranslationY(pull);
                        dragging = true;
                    } else if (dragging) {
                        content.animate().translationY(0f).setDuration(380L)
                                .setInterpolator(LiquidGlass.FLUID_SPRING).start();
                        dragging = false;
                    }
                    return false;
                }
                if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    if (content.getTranslationY() != 0f) {
                        content.animate().translationY(0f).setDuration(420L)
                                .setInterpolator(LiquidGlass.FLUID_SPRING).start();
                    }
                    dragging = false;
                }
                return false;
            }
        });
    }

    // 首屏入场：iOS 26 流体弹簧错峰浮现（缩放 + 上浮 + 淡入）
    private void playIntro() {
        if (Glass.motionOff(this)) {
            return;
        }
        ScrollView sv = (ScrollView) findViewById(R.id.scroll);
        if (sv == null || sv.getChildCount() == 0) {
            return;
        }
        View content = sv.getChildAt(0);
        if (!(content instanceof ViewGroup)) {
            return;
        }
        ViewGroup group = (ViewGroup) content;
        int count = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            final View v = group.getChildAt(i);
            if (v.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (v == llList) {
                v.setTranslationY(dp(18));
                v.animate().translationY(0f)
                        .setDuration(460L)
                        .setStartDelay(count * 44L)
                        .setInterpolator(LiquidGlass.FLUID_SPRING)
                        .start();
                count++;
                continue;
            }
            v.setAlpha(0f);
            v.setTranslationY(dp(18));
            v.setScaleX(0.96f);
            v.setScaleY(0.96f);
            v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(460L)
                    .setStartDelay(count * 44L)
                    .setInterpolator(LiquidGlass.FLUID_SPRING)
                    .start();
            count++;
        }
    }
    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 滚动联动：极光背景视差 + 顶部液态主卡随滚动微缩景深 + 底部悬浮玻璃坞弹性收放。 */
    private void setupFloatBarHide() {
        final ScrollView sv = (ScrollView) findViewById(R.id.scroll);
        if (sv == null || floatBar == null) {
            return;
        }
        final int hideY = dp(104);
        final float heroRange = dp(180);
        sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int sx, int sy, int osx, int osy) {
                LiquidBackdropView.notifyInteraction(100L);
                if (liquidBg != null) {
                    liquidBg.setScrollOffset(sy);
                }
                if (floatBar != null && (!barHidden || floatBar.getTranslationY() < hideY - dp(8))
                        && Math.abs(sy - lastDockScrollY) >= 2) {
                    lastDockScrollY = sy;
                    floatBar.refreshBackdrop();
                }
                if (Glass.motionOff(MainActivity.this)) {
                    return;
                }
                if (heroCard != null) {
                    float t = Math.max(0f, Math.min(1f, sy / heroRange));
                    float sc = 1f - 0.045f * t;
                    heroCard.setScaleX(sc);
                    heroCard.setScaleY(sc);
                    heroCard.setAlpha(1f - 0.22f * t);
                    heroCard.setTranslationY(sy * 0.16f);
                }
                int dy = sy - osy;
                if (dy > dp(4) && sy > dp(40) && !barHidden) {
                    barHidden = true;
                    floatBar.animate().translationY(hideY).scaleX(0.92f).scaleY(0.92f).alpha(0.55f)
                            .setDuration(300L)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f))
                            .start();
                } else if ((dy < -dp(4) || sy <= dp(40)) && barHidden) {
                    barHidden = false;
                    floatBar.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(420L)
                            .setInterpolator(LiquidGlass.FLUID_SPRING)
                            .start();
                }
            }
        });
    }
}
