package com.lzu.cxhw;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class Prefs {
    private static final String FILE = "cxhw";

    public String cookie = "";
    public String yktCookie = "";
    public String yktHost = "www.yuketang.cn";
    public String yktUserName = "";
    public String yktUserAvatar = "";
    public String moocCookie = "";
    public String moocUserName = "";
    public String unipusJwt = "";
    public String unipusCookie = "";
    public String unipusOpenId = "";
    public String unipusSchoolId = "";
    public String unipusUserName = "";
    public String kt51Cookie = "";
    public String kt51SniffJson = "[]";
    public String kt51UserName = "";
    public long lastSyncAt = 0L;
    public String lastSyncResult = "";
    public String remindDays = "1,2,3,5";
    public long calendarId = -1L;
    public String calendarName = "";
    public boolean autoSync = true;
    public boolean writeCalendar = true;
    public boolean detailFetch = true;
    /** 温和模式：放慢请求节奏，少触发学习通风控 */
    public boolean gentle = true;
    /** 大模型：默认开（密钥以混淆形式随包内置，界面上不再要求填写） */
    public boolean llmEnabled = true;
    /** 上一次撞上的风控提示（空 = 没撞上）；主页据此显示「去验证」 */
    public String lastRisk = "";
    public String llmBase = "https://api.deepseek.com";
    public String llmModel = "deepseek-chat";
    public String llmKey = "";
    /** JSON: key -> {"eid":eventId,"dl":deadlineMs,"t":title,"course":..,"status":..} */
    public String syncMap = "{}";
    /** JSON: key -> {"s":startMs,"d":deadlineMs,"det":正文,"sum":摘要,"t":抓取时间} */
    public String itemCache = "{}";
    /** 列表视图：date=按日期排序 / course=按课程分组 / cal=日历模式 */
    public String viewMode = "date";
    /** 日历模式当前显示的月份，格式 yyyy-MM */
    public String calMonth = "";
    /** 从学习通同步过来的昵称 / 头像（设置页账号卡） */
    public String userName = "";
    public String userAvatar = "";
    /** 手动添加过一次作业后，主页底部的格式说明就不再显示 */
    public boolean manualUsed = false;
    /** JSON: 学习通页面上的原始名字 -> 大模型判断出的课程名（空串=不是课程名） */
    public String courseMap = "{}";
    /** JSON: 作业key -> 狂催配置（名字/课程/截止/文案数组/已发序号） */
    public String nagMap = "{}";
    /** JSON 数组：完成记录 [{k,n,c,dl,doneAt,early,indep,rel}]，用于连续天数/鼓励文案 */
    public String doneLog = "[]";
    /** 第一次用「拍照证明」时是否已经提示过「照片会上传到免费 OCR 服务」 */
    public boolean proofConsent = false;
    /** 小组件右半边那句话（由这里缓存，组件更新时直接读） */
    public String cheerLine = "";
    /** 手表同步（Zero-GMS 蓝牙 SPP + 局域网兜底） */
    public boolean watchSyncEnabled = true;
    public boolean watchKeepAlive = false;
    public String watchMac = "";
    public long lastWatchSyncAt = 0L;

    private final SharedPreferences sp;
    private Map<String, Object> saved;

    private Prefs(SharedPreferences sp) {
        this.sp = sp;
        cookie = sp.getString("cookie", "");
        yktCookie = sp.getString("ykt_cookie", "");
        yktHost = sp.getString("ykt_host", "www.yuketang.cn");
        if (yktHost == null || yktHost.trim().length() == 0) {
            yktHost = "www.yuketang.cn";
        }
        yktUserName = sp.getString("ykt_user_name", "");
        yktUserAvatar = sp.getString("ykt_user_avatar", "");
        moocCookie = sp.getString("mooc_cookie", "");
        moocUserName = sp.getString("mooc_user_name", "");
        unipusJwt = sp.getString("unipus_jwt", "");
        unipusCookie = sp.getString("unipus_cookie", "");
        unipusOpenId = sp.getString("unipus_openid", "");
        unipusSchoolId = sp.getString("unipus_school", "");
        unipusUserName = sp.getString("unipus_user_name", "");
        kt51Cookie = sp.getString("kt51_cookie", "");
        kt51SniffJson = sp.getString("kt51_sniff_json", "[]");
        if (kt51SniffJson == null || kt51SniffJson.trim().length() == 0) {
            kt51SniffJson = "[]";
        }
        kt51UserName = sp.getString("kt51_user_name", "");
        lastSyncAt = sp.getLong("last_sync_at", 0L);
        lastSyncResult = sp.getString("last_sync_result", "");
        remindDays = sp.getString("remind_days", "1,2,3,5");
        calendarId = sp.getLong("calendar_id", -1L);
        calendarName = sp.getString("calendar_name", "");
        autoSync = sp.getBoolean("auto_sync", true);
        writeCalendar = sp.getBoolean("write_calendar", true);
        detailFetch = sp.getBoolean("detail_fetch", true);
        gentle = sp.getBoolean("gentle", true);
        lastRisk = sp.getString("last_risk", "");
        llmEnabled = sp.getBoolean("llm_enabled", true);
        llmBase = sp.getString("llm_base", "https://api.deepseek.com");
        llmModel = sp.getString("llm_model", "deepseek-chat");
        llmKey = sp.getString("llm_key", "");
        if (llmKey == null || llmKey.trim().length() < 8) {
            llmKey = Summarizer.builtinKey();
        }
        syncMap = sp.getString("sync_map", "{}");
        itemCache = sp.getString("item_cache", "{}");
        viewMode = sp.getString("view_mode", "date");
        calMonth = sp.getString("cal_month", "");
        userName = sp.getString("user_name", "");
        userAvatar = sp.getString("user_avatar", "");
        manualUsed = sp.getBoolean("manual_used", false);
        courseMap = sp.getString("course_map", "{}");
        nagMap = sp.getString("nag_map", "{}");
        doneLog = sp.getString("done_log", "[]");
        proofConsent = sp.getBoolean("proof_consent", false);
        cheerLine = sp.getString("cheer_line", "");
        watchSyncEnabled = sp.getBoolean("watch_sync_enabled", true);
        watchKeepAlive = sp.getBoolean("watch_keep_alive", false);
        watchMac = sp.getString("watch_mac", "");
        lastWatchSyncAt = sp.getLong("last_watch_sync_at", 0L);
        saved = values();
    }

    public static Prefs get(Context c) {
        return new Prefs(c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE));
    }

    private Map<String, Object> values() {
        Map<String, Object> values = new HashMap<String, Object>();
        values.put("cookie", cookie);
        values.put("ykt_cookie", yktCookie == null ? "" : yktCookie);
        values.put("ykt_host", yktHost == null || yktHost.trim().length() == 0 ? "www.yuketang.cn" : yktHost.trim());
        values.put("ykt_user_name", yktUserName == null ? "" : yktUserName);
        values.put("ykt_user_avatar", yktUserAvatar == null ? "" : yktUserAvatar);
        values.put("mooc_cookie", moocCookie == null ? "" : moocCookie);
        values.put("mooc_user_name", moocUserName == null ? "" : moocUserName);
        values.put("unipus_jwt", unipusJwt == null ? "" : unipusJwt);
        values.put("unipus_cookie", unipusCookie == null ? "" : unipusCookie);
        values.put("unipus_openid", unipusOpenId == null ? "" : unipusOpenId);
        values.put("unipus_school", unipusSchoolId == null ? "" : unipusSchoolId);
        values.put("unipus_user_name", unipusUserName == null ? "" : unipusUserName);
        values.put("kt51_cookie", kt51Cookie == null ? "" : kt51Cookie);
        values.put("kt51_sniff_json", kt51SniffJson == null || kt51SniffJson.length() == 0 ? "[]" : kt51SniffJson);
        values.put("kt51_user_name", kt51UserName == null ? "" : kt51UserName);
        values.put("last_sync_at", lastSyncAt);
        values.put("last_sync_result", lastSyncResult);
        values.put("remind_days", remindDays);
        values.put("calendar_id", calendarId);
        values.put("calendar_name", calendarName);
        values.put("auto_sync", autoSync);
        values.put("write_calendar", writeCalendar);
        values.put("detail_fetch", detailFetch);
        values.put("gentle", gentle);
        values.put("last_risk", lastRisk == null ? "" : lastRisk);
        values.put("llm_enabled", llmEnabled);
        values.put("llm_base", llmBase);
        values.put("llm_model", llmModel);
        values.put("llm_key", llmKey);
        values.put("sync_map", syncMap);
        values.put("item_cache", itemCache);
        values.put("view_mode", viewMode == null || viewMode.length() == 0 ? "date" : viewMode);
        values.put("cal_month", calMonth == null ? "" : calMonth);
        values.put("user_name", userName == null ? "" : userName);
        values.put("user_avatar", userAvatar == null ? "" : userAvatar);
        values.put("manual_used", manualUsed);
        values.put("course_map", courseMap == null || courseMap.length() == 0 ? "{}" : courseMap);
        values.put("nag_map", nagMap == null || nagMap.length() == 0 ? "{}" : nagMap);
        values.put("done_log", doneLog == null || doneLog.length() == 0 ? "[]" : doneLog);
        values.put("proof_consent", proofConsent);
        values.put("cheer_line", cheerLine == null ? "" : cheerLine);
        values.put("watch_sync_enabled", watchSyncEnabled);
        values.put("watch_keep_alive", watchKeepAlive);
        values.put("watch_mac", watchMac == null ? "" : watchMac);
        values.put("last_watch_sync_at", lastWatchSyncAt);
        return values;
    }

    // 每个页面和后台任务都有自己的 Prefs，不能把读取时的旧快照整份写回。
    public void save() {
        Map<String, Object> current = values();
        SharedPreferences.Editor editor = sp.edit();
        for (Map.Entry<String, Object> entry : current.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (Objects.equals(saved.get(key), value)) {
                continue;
            }
            if (value instanceof Boolean) {
                editor.putBoolean(key, (Boolean) value);
            } else if (value instanceof Long) {
                editor.putLong(key, (Long) value);
            } else {
                editor.putString(key, (String) value);
            }
        }
        editor.apply();
        saved = current;
    }

    public boolean loggedIn() {
        return cookie != null && cookie.contains("_uid=");
    }

    public boolean yktLoggedIn() {
        return yktCookie != null && yktCookie.contains("sessionid=");
    }

    public boolean moocLoggedIn() {
        return moocCookie != null && moocCookie.contains("NTESSTUDYSI=");
    }

    public boolean unipusLoggedIn() {
        return (unipusJwt != null && unipusJwt.trim().length() > 12)
                || (unipusCookie != null && unipusCookie.contains("JWT"));
    }

    public boolean kt51LoggedIn() {
        return (kt51Cookie != null && kt51Cookie.trim().length() > 8)
                || (kt51SniffJson != null && kt51SniffJson.length() > 10);
    }

    public boolean anyLoggedIn() {
        return loggedIn() || yktLoggedIn() || moocLoggedIn() || unipusLoggedIn() || kt51LoggedIn();
    }

    public void logout() {
        cookie = "";
        save();
    }

    public void logoutYkt() {
        yktCookie = "";
        yktUserName = "";
        yktUserAvatar = "";
        save();
    }

    public void logoutMooc() {
        moocCookie = "";
        moocUserName = "";
        save();
    }

    public void logoutUnipus() {
        unipusJwt = "";
        unipusCookie = "";
        unipusOpenId = "";
        unipusSchoolId = "";
        unipusUserName = "";
        save();
    }

    public void logoutKt51() {
        kt51Cookie = "";
        kt51SniffJson = "[]";
        kt51UserName = "";
        save();
    }

    public int[] remindDaysArray() {
        String s = remindDays == null ? "" : remindDays.trim();
        java.util.ArrayList<Integer> out = new java.util.ArrayList<Integer>();
        for (String part : s.split("[,，;；\\s]+")) {
            if (part.length() == 0) {
                continue;
            }
            try {
                int d = Integer.parseInt(part.trim());
                if (d > 0 && d <= 30 && !out.contains(d)) {
                    out.add(d);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (out.isEmpty()) {
            out.add(1);
        }
        int[] arr = new int[Math.min(out.size(), 8)];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = out.get(i);
        }
        return arr;
    }
}
