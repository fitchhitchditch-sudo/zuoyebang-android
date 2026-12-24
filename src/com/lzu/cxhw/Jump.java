package com.lzu.cxhw;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.provider.CalendarContract;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 打开系统日历。
 *
 * <p>之前用隐式 Intent（CATEGORY_APP_CALENDAR / content://com.android.calendar/time）会被
 * 别的 App 抢注，弹「打开方式」选择框（小米上出现过安全守护/笔记/Google）。这里改成
 * <b>先按包名显式启动</b>常见日历（小米、AOSP、Google、华为、三星、vivo、OPPO），
 * 都不行才退回隐式入口。显式包名不会被选择框截走。</p>
 */
public final class Jump {

    /** 常见日历 App 包名，按国内机型命中率排序。 */
    private static final String[] CAL_PACKAGES = new String[]{
            "com.miui.calendar",            // 小米 / 红米
            "com.android.calendar",         // AOSP / 类原生
            "com.google.android.calendar",
            "com.huawei.calendar",          // 华为
            "com.hihonor.calendar",         // 荣耀
            "com.sec.android.app.calendar", // 三星
            "com.vivo.calendar",
            "com.oppo.calendar",
            "com.coloros.calendar",
            "com.bbk.calendar",
            "com.mediatek.calendar",
    };

    private Jump() {
    }

    public static void openCalendar(Context c) {
        // 1) 按包名显式启动：各家日历基本都响应 ACTION_MAIN + CATEGORY_APP_CALENDAR。
        for (String pkg : CAL_PACKAGES) {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_APP_CALENDAR);
            i.setPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (resolves(c, i) && start(c, i)) {
                Logx.i("openCalendar by package: " + pkg);
                return;
            }
        }
        // 2) 有些机型日历没声明 CATEGORY_APP_CALENDAR，但有启动入口（Launcher activity）。
        for (String pkg : CAL_PACKAGES) {
            try {
                Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
                if (i == null) {
                    continue;
                }
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (start(c, i)) {
                    Logx.i("openCalendar by launch intent: " + pkg);
                    return;
                }
            } catch (Exception e) {
                Logx.w("openCalendar launch intent " + pkg + ": " + e);
            }
        }
        // 3) 按包名打开「今天」视图（AOSP 时间 URI，setPackage 后不会弹选择框）。
        for (String pkg : CAL_PACKAGES) {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setData(Uri.parse("content://com.android.calendar/time/" + System.currentTimeMillis()));
            i.setPackage(pkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (resolves(c, i) && start(c, i)) {
                Logx.i("openCalendar by time uri: " + pkg);
                return;
            }
        }
        // 4) 兜底：隐式入口（可能会弹选择框，总比什么都不发生强）。
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_APP_CALENDAR);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (resolves(c, i) && start(c, i)) {
                Logx.i("openCalendar by implicit category");
                return;
            }
        } catch (Exception e) {
            Logx.w("openCalendar implicit: " + e);
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setData(CalendarContract.CONTENT_URI);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (start(c, i)) {
                Logx.i("openCalendar by content uri");
                return;
            }
        } catch (Exception e) {
            Logx.w("openCalendar content: " + e);
        }
        Toast.makeText(c, "没找到日历 App：可能系统日历被禁用了，去「设置 → 应用管理」里找找，或在应用商店装一个。", Toast.LENGTH_LONG).show();
    }

    private static boolean resolves(Context c, Intent i) {
        try {
            ResolveInfo ri = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null;
        } catch (Exception e) {
            Logx.w("openCalendar resolve: " + e);
            return false;
        }
    }

    private static boolean start(Context c, Intent i) {
        try {
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            Logx.w("openCalendar start: " + e);
            return false;
        }
    }

    /** 诊断页用：本机能响应日历入口的包名列表。 */
    public static List<String> candidates(Context c) {
        List<String> out = new ArrayList<String>();
        for (String pkg : CAL_PACKAGES) {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_APP_CALENDAR);
            i.setPackage(pkg);
            if (resolves(c, i)) {
                out.add(pkg);
            }
        }
        return out;
    }
}
