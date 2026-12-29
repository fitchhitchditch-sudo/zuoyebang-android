package com.lzu.cxhw;

import android.Manifest;
import android.content.pm.PackageManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.TimeZone;

/**
 * 把作业写进系统日历：标题「科目-截止日期-截止时间-作业内容」，
 * 正文放发布时间/状态/原文/摘要，提醒按设置的天数换算成分钟。
 */
public final class CalendarSyncer {

    public static final String ACCOUNT_NAME = "作业帮";
    public static final String ACCOUNT_TYPE = "com.lzu.cxhw.local";
    public static final String FOOTER = "——作业帮";   // 备注页脚，也是「一键清空」的识别标记
    private static final String LEGACY_FOOTER = "——学习通作业助手";
    public static final long EVENT_SECONDS = 30 * 60; // 事件持续 30 分钟

    public static final class Result {
        public int created = 0;
        public int updated = 0;
        public int unchanged = 0;
        public int failed = 0;
        public String error = null;
        public long calendarId = -1L;
    }

    public static final class Cal {
        public long id;
        public String name;
        public int access;
        public int color;
        public String account;

        @Override
        public String toString() {
            return name + (access >= 600 ? "" : "（只读）");
        }
    }

    private CalendarSyncer() {
    }

    static boolean hasPermission(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
                && ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }

    /** 首页和桌面小组件共用同一份去重、排序后的列表。 */
    static List<Assignment> pending(Prefs p) {
        List<Assignment> items = new ArrayList<Assignment>();
        try {
            JSONObject map = new JSONObject(p.syncMap);
            Iterator<String> keys = map.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject record = map.optJSONObject(key);
                if (record != null) {
                    Assignment a = Assignment.fromRecord(key, record);
                    if (!a.displayName().isEmpty() && !a.done()) {
                        items.add(a);
                    }
                }
            }
        } catch (Exception e) {
            Logx.w("load entries: " + e);
        }
        ChaoxingClient.dedupeAssignments(items);
        Collections.sort(items, new Comparator<Assignment>() {
            @Override
            public int compare(Assignment a, Assignment b) {
                return Long.compare(a.deadlineMs > 0 ? a.deadlineMs : Long.MAX_VALUE,
                        b.deadlineMs > 0 ? b.deadlineMs : Long.MAX_VALUE);
            }
        });
        return items;
    }

    public static List<Cal> calendars(Context ctx) {
        List<Cal> out = new ArrayList<Cal>();
        ContentResolver cr = ctx.getContentResolver();
        Cursor c = null;
        try {
            String[] proj = {
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                    CalendarContract.Calendars.CALENDAR_COLOR,
                    CalendarContract.Calendars.ACCOUNT_NAME
            };
            c = cr.query(CalendarContract.Calendars.CONTENT_URI, proj, null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    Cal k = new Cal();
                    k.id = c.getLong(0);
                    k.name = c.getString(1) == null ? "日历" : c.getString(1);
                    k.access = c.getInt(2);
                    k.color = c.getInt(3);
                    k.account = c.getString(4);
                    out.add(k);
                }
            }
        } catch (SecurityException e) {
            Logx.e("calendar query denied");
        } catch (Exception e) {
            Logx.w("calendar query: " + e);
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return out;
    }

    public static Cal pickWritable(Context ctx, long preferId) {
        List<Cal> all = calendars(ctx);
        if (preferId > 0) {
            for (Cal k : all) {
                if (k.id == preferId && k.access >= 500) {
                    return k;
                }
            }
        }
        for (Cal k : all) {
            if (k.access >= 500) {
                return k;
            }
        }
        // 退而求其次：找 ACCOUNT_TYPE 是本地的
        for (Cal k : all) {
            if ("LOCAL".equalsIgnoreCase(k.account) || (k.account != null && k.account.contains("本地"))) {
                return k;
            }
        }
        return null;
    }

    public static long createLocalCalendar(Context ctx) {
        ContentResolver cr = ctx.getContentResolver();
        Uri.Builder b = CalendarContract.Calendars.CONTENT_URI.buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, ACCOUNT_NAME)
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, ACCOUNT_TYPE);
        ContentValues cv = new ContentValues();
        cv.put(CalendarContract.Calendars.ACCOUNT_NAME, ACCOUNT_NAME);
        cv.put(CalendarContract.Calendars.ACCOUNT_TYPE, ACCOUNT_TYPE);
        cv.put(CalendarContract.Calendars.OWNER_ACCOUNT, ACCOUNT_NAME);
        cv.put(CalendarContract.Calendars.NAME, "作业帮");
        cv.put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, "作业帮");
        cv.put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF3F51B5);
        cv.put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER);
        cv.put(CalendarContract.Calendars.VISIBLE, 1);
        cv.put(CalendarContract.Calendars.SYNC_EVENTS, 1);
        cv.put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().getID());
        try {
            Uri u = cr.insert(b.build(), cv);
            if (u != null) {
                return Long.parseLong(u.getLastPathSegment());
            }
        } catch (Exception e) {
            Logx.e("create local calendar failed: " + e);
        }
        return -1L;
    }

    /** 计算标题：短格式「科目-MM/dd-HH:mm」（作业内容放备注，标题不再塞长名字）。 */
    public static String buildTitle(Assignment a) {
        String course = courseName(a);
        if (course.length() > 24) {
            course = course.substring(0, 24);
        }
        return course + "-" + Parse.fmtMonthDay(a.deadlineMs) + "-" + Parse.fmtTime(a.deadlineMs);
    }

    /** 科目名：没有就写「学习通」，绝不放一串 id 数字。 */
    static String courseName(Assignment a) {
        String c = Parse.oneLine(a.courseName);
        if (c.length() == 0 || c.matches("^(课程|章节)?\\s*\\d{3,}$")) {
            return "学习通";
        }
        return c;
    }

    /** 备注只留「要做什么」：科目/作业/截止/状态 + 要点（可用时）+ 作业内容，不再放链接和一串元信息。 */
    public static String buildDescription(Assignment a, Prefs p) {
        StringBuilder sb = new StringBuilder();
        sb.append("科目：").append(courseName(a)).append('\n');
        sb.append("作业：").append(Parse.oneLine(a.name)).append('\n');
        sb.append("截止：").append(Parse.fmtDateTime(a.deadlineMs)).append('\n');
        String status = a.status == null ? "" : Parse.oneLine(a.status);
        if (status.length() > 0 && !"未交".equals(status)) {
            sb.append("状态：").append(status).append('\n');
        }
        String sum = a.summary == null ? "" : a.summary.trim();
        if (sum.length() > 200) {
            sum = sum.substring(0, 200) + "…";
        }
        if (!Parse.looksLikeNoise(sum)) {
            sb.append("\n【要点】\n").append(sum).append('\n');
        }
        String clean = Parse.cleanDetailText(a.detail);
        if (clean.length() > 0) {
            if (clean.length() > 600) {
                clean = clean.substring(0, 600) + "…";
            }
            sb.append("\n【作业内容】\n").append(clean).append('\n');
        } else {
            sb.append("\n【作业内容】\n（网页里没写具体要求；点开学习通这条作业看附件或老师发的图片）\n");
        }
        sb.append("\n").append(FOOTER);
        return sb.toString();
    }

    /** 读取旧版本只保存在日历中的备注和截图路径。 */
    static String eventDescription(Context ctx, long id) {
        if (id <= 0 || !hasPermission(ctx)) {
            return "";
        }
        Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id);
        try (Cursor cursor = ctx.getContentResolver().query(uri,
                new String[]{CalendarContract.Events.DESCRIPTION}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getString(0);
            }
        } catch (Exception e) {
            Logx.w("read description failed: " + e);
        }
        return "";
    }

    static String legacyNote(String description) {
        String marker = description.contains("\n【备注】\n") ? "\n【备注】\n" : "\n备注：\n";
        int start = description.indexOf(marker);
        if (start < 0) {
            return "";
        }
        String note = description.substring(start + marker.length());
        return note.split("\\n(?:截图：|【截图】|【作业内容】|【要点】|" + FOOTER + "|" + LEGACY_FOOTER + ")", 2)[0].trim();
    }

    static String legacyImage(String description) {
        int start = description.indexOf("\n截图：");
        return start < 0 ? "" : description.substring(start + 4).split("\n", 2)[0].trim();
    }

    private static String editedDescription(Assignment a, JSONObject record, String old) {
        StringBuilder sb = new StringBuilder();
        sb.append("科目：").append(courseName(a)).append('\n');
        sb.append("作业：").append(Parse.oneLine(a.name)).append('\n');
        sb.append("截止：").append(Parse.fmtDateTime(a.deadlineMs)).append('\n');
        String note = record.optString("note", "");
        if (!note.isEmpty()) {
            sb.append("\n【备注】\n").append(note).append('\n');
        }
        String image = record.optString("image", "");
        if (!image.isEmpty()) {
            sb.append("\n截图：").append(image).append('\n');
        }
        sb.append(keepBody(old));
        sb.append("\n").append(FOOTER);
        if (a.key.startsWith("manual:")) {
            sb.append("（手动添加）");
        }
        return sb.toString();
    }

    /** 新增或修改先保存在本地。未能写入的日程在下次有权限同步时补写。 */
    static boolean saveEntry(Context ctx, Prefs p, Assignment a, String note, String image) {
        try {
            JSONObject map = new JSONObject(p.syncMap);
            if (a.key.isEmpty()) {
                a.key = "manual:" + java.util.UUID.randomUUID();
                a.status = "手动添加";
                put(map, a.key, 0L, a);
                p.manualUsed = true;
            }
            JSONObject record = map.optJSONObject(a.key);
            if (record == null) {
                return false;
            }
            record.put("course", a.courseName);
            record.put("name", a.name);
            record.put("dl", a.deadlineMs);
            record.put("t", buildTitle(a));
            // 老版本的备注和截图路径只在日历里。没有读取权限时等补写前再恢复。
            if (record.has("note") || !note.isEmpty() || record.optLong("eid") <= 0 || hasPermission(ctx)) {
                record.put("note", note);
            }
            if (record.has("image") || !image.isEmpty() || record.optLong("eid") <= 0 || hasPermission(ctx)) {
                record.put("image", image);
            }
            record.put("u", 1);
            record.put("pendingWrite", true);
            p.syncMap = map.toString();
            p.save();
            if (p.writeCalendar && hasPermission(ctx)) {
                Cal cal = pickWritable(ctx, p.calendarId);
                long calendarId = cal == null ? createLocalCalendar(ctx) : cal.id;
                if (calendarId > 0) {
                    writeEdited(ctx, p, calendarId, a.key, record, new Result());
                    p.syncMap = map.toString();
                    p.save();
                }
            }
            a.eventId = record.optBoolean("pendingWrite") ? 0L : record.optLong("eid");
            if (p.watchSyncEnabled) { WatchBridge.pushToWatchAsync(ctx); }
            return true;
        } catch (Exception e) {
            Logx.w("save entry failed: " + e);
            return false;
        }
    }

    private static void writeEdited(Context ctx, Prefs p, long calendarId, String key,
                                    JSONObject record, Result result) {
        ContentResolver cr = ctx.getContentResolver();
        try {
            Assignment a = Assignment.fromRecord(key, record);
            String old = eventDescription(ctx, a.eventId);
            if (!record.has("note")) {
                record.put("note", legacyNote(old));
            }
            if (!record.has("image")) {
                record.put("image", legacyImage(old));
            }
            ContentValues cv = new ContentValues();
            cv.put(CalendarContract.Events.TITLE, buildTitle(a));
            cv.put(CalendarContract.Events.DESCRIPTION, editedDescription(a, record, old));
            cv.put(CalendarContract.Events.DTSTART, a.deadlineMs);
            cv.put(CalendarContract.Events.DTEND, a.deadlineMs + EVENT_SECONDS * 1000);
            cv.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
            cv.put(CalendarContract.Events.HAS_ALARM, 1);
            if (a.eventId > 0 && eventExists(cr, a.eventId)) {
                Uri uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, a.eventId);
                if (cr.update(uri, cv, null, null) <= 0) {
                    result.failed++;
                    return;
                }
                result.updated++;
            } else {
                cv.put(CalendarContract.Events.CALENDAR_ID, calendarId);
                cv.put(CalendarContract.Events.ALL_DAY, 0);
                Uri uri = cr.insert(CalendarContract.Events.CONTENT_URI, cv);
                if (uri == null) {
                    result.failed++;
                    return;
                }
                a.eventId = ContentUris.parseId(uri);
                record.put("eid", a.eventId);
                result.created++;
            }
            writeReminders(cr, a.eventId, p.remindDaysArray());
            record.remove("pendingWrite");
        } catch (Exception e) {
            result.failed++;
            Logx.w("write edited event failed: " + e);
        }
    }

    /** 从旧备注里只保留【要点】/【作业内容】这些正文段，页脚和头部字段扔掉。 */
    /** 供离线自测用：编辑时保留的正文段。 */
    static String keepBodyForTest(String desc) {
        return keepBody(desc);
    }

    private static String keepBody(String desc) {
        if (desc == null) {
            return "";
        }
        int at = desc.indexOf("【要点】");
        if (at < 0) {
            at = desc.indexOf("【作业内容】");
        }
        if (at < 0) {
            return "";
        }
        String body = desc.substring(at);
        int foot = body.lastIndexOf(FOOTER);
        if (foot < 0) {
            foot = body.lastIndexOf(LEGACY_FOOTER);
        }
        if (foot >= 0) {
            body = body.substring(0, foot);
        }
        body = body.trim();
        if (body.length() == 0) {
            return "";
        }
        return body + "\n";
    }
    public static Result sync(Context ctx, Prefs p, List<Assignment> list, Flow.Progress cb) {
        return sync(ctx, p, list, cb, p != null && p.writeCalendar, false, "", null, false, null);
    }

    public static Result sync(
            Context ctx, Prefs p, List<Assignment> list, Flow.Progress cb,
            boolean writeCalendar, boolean cleanFullSync, String source, java.util.Set<String> fetchedCourseIds) {
        return sync(ctx, p, list, cb, writeCalendar, cleanFullSync, source, fetchedCourseIds, false, null);
    }

    public static Result sync(
            Context ctx, Prefs p, List<Assignment> list, Flow.Progress cb,
            boolean writeCalendar, boolean cleanFullSync, String source, java.util.Set<String> fetchedCourseIds,
            boolean yktCleanFullSync, java.util.Set<String> yktFetchedCourseIds) {
        java.util.Set<String> cleanExt = new java.util.HashSet<String>();
        if (yktCleanFullSync) {
            cleanExt.add("ykt_");
        }
        return sync(ctx, p, list, cb, writeCalendar, cleanFullSync, source, fetchedCourseIds, cleanExt, yktFetchedCourseIds);
    }
    public static Result sync(
            Context ctx, Prefs p, List<Assignment> list, Flow.Progress cb,
            boolean writeCalendar, boolean cleanFullSync, String source, java.util.Set<String> fetchedCourseIds,
            java.util.Set<String> cleanExtPrefixes, java.util.Set<String> extFetchedCourseIds) {
        Result r = new Result();
        ContentResolver cr = ctx.getContentResolver();
        Cal cal = null;
        if (writeCalendar) {
            cal = pickWritable(ctx, p.calendarId);
            if (cal == null) {
                if (cb != null) {
                    cb.step("没有可写日历，正在创建…", 0);
                }
                long id = createLocalCalendar(ctx);
                if (id > 0) {
                    cal = new Cal();
                    cal.id = id;
                    cal.name = "作业帮";
                    cal.access = 700;
                    cal.color = 0xFF3F51B5;
                    cal.account = ACCOUNT_NAME;
                }
            }
            if (cal == null) {
                r.error = "没有可写日历（请在手机日历里登录一个账号，或给本应用日历权限）";
                Logx.w("sync: no writable calendar, will still reconcile syncMap");
            } else {
                r.calendarId = cal.id;
                Logx.i("sync calendar: " + cal.name + " id=" + cal.id);
            }
        }

        JSONObject map;
        try {
            map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
        } catch (Exception e) {
            r.error = "读取本地待办失败，已停止写入";
            Logx.w("sync map unreadable: " + e);
            return r;
        }
        JSONObject newMap = new JSONObject();
        int[] days = p.remindDaysArray();
        int i = 0;
        for (Assignment a : list) {
            i++;
            if (cb != null) {
                cb.step((cal != null ? "写入日历 " : "更新列表 ") + i + "/" + list.size() + "：" + a.titlePart(), 0);
            }
            String title = buildTitle(a);
            String desc = buildDescription(a, p);
            String key = keyOf(a);
            JSONObject old = map.optJSONObject(key);
            long eid = old == null ? -1L : old.optLong("eid", -1L);
            long oldPw = old == null ? 0L : old.optLong("pw", 0L);
            // 用户手动改过的条目（u=1）不再被同步覆盖，原样保留
            if (old != null && old.optInt("u", 0) == 1) {
                try {
                    newMap.put(key, old);
                } catch (Exception ignored) {
                }
                Logx.i("keep user edit: " + key);
                continue;
            }
            if (oldPw > 0L && oldPw >= a.deadlineMs) {
                oldPw = 0L;
                Nag.clearPlan(ctx, p, key);
            }
            if (cal == null) {
                put(newMap, key, eid, a, oldPw);
                continue;
            }
            try {
                if (eid > 0 && eventExists(cr, eid)) {
                    ContentValues cv = new ContentValues();
                    cv.put(CalendarContract.Events.TITLE, title);
                    cv.put(CalendarContract.Events.DESCRIPTION, desc);
                    cv.put(CalendarContract.Events.DTSTART, a.deadlineMs);
                    cv.put(CalendarContract.Events.DTEND, a.deadlineMs + EVENT_SECONDS * 1000);
                    cv.put(CalendarContract.Events.CALENDAR_ID, cal.id);
                    cv.putNull(CalendarContract.Events.EVENT_LOCATION); // 旧版本把链接塞进了地点，顺手清掉
                    int n = cr.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid), cv, null, null);
                    if (n > 0) {
                        r.updated++;
                        put(newMap, key, eid, a, oldPw);
                        writeReminders(cr, eid, days);
                        continue;
                    }
                }
                ContentValues cv = new ContentValues();
                cv.put(CalendarContract.Events.CALENDAR_ID, cal.id);
                cv.put(CalendarContract.Events.TITLE, title);
                cv.put(CalendarContract.Events.DESCRIPTION, desc);
                cv.put(CalendarContract.Events.DTSTART, a.deadlineMs);
                cv.put(CalendarContract.Events.DTEND, a.deadlineMs + EVENT_SECONDS * 1000);
                cv.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
                cv.put(CalendarContract.Events.HAS_ALARM, 1);
                cv.put(CalendarContract.Events.ALL_DAY, 0);
                Uri u = cr.insert(CalendarContract.Events.CONTENT_URI, cv);
                if (u != null) {
                    long id = Long.parseLong(u.getLastPathSegment());
                    r.created++;
                    eid = id;
                    put(newMap, key, eid, a, oldPw);
                    writeReminders(cr, id, days);
                } else {
                    r.failed++;
                    put(newMap, key, eid, a, oldPw);
                }
            } catch (SecurityException e) {
                r.error = "日历权限被拒";
                r.failed++;
                put(newMap, key, eid, a, oldPw);
                Logx.e("calendar denied: " + e);
                cal = null;
            } catch (Exception e) {
                r.failed++;
                put(newMap, key, eid, a, oldPw);
                Logx.w("calendar item failed: " + e);
            }
        }
        // 对未在本轮 keep 中出现的旧条目做精准清理（已提交/已完成/已过期/确认已下架的不再死灰复燃）
        long now = System.currentTimeMillis();
        Iterator<String> it = map.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (newMap.has(k)) {
                continue;
            }
            JSONObject v = map.optJSONObject(k);
            if (v == null) {
                continue;
            }
            if (Stats.hasKey(p, k)) {
                deleteEventAndNag(ctx, cr, p, k, v.optLong("eid", -1L));
                Logx.i("prune stats-done entry: " + k);
                continue;
            }
            if (k.startsWith("manual:")) {
                try {
                    newMap.put(k, v);
                } catch (Exception ignored) {
                }
                continue;
            }
            long vdl = v.optLong("dl", 0L);
            if (vdl > 0L && vdl < now - 24L * 3600 * 1000) {
                deleteEventAndNag(ctx, cr, p, k, v.optLong("eid", -1L));
                Logx.i("prune expired entry: " + k);
                continue;
            }
            Assignment prior = Assignment.fromRecord(k, v);
            String extPrefix = extPlatformPrefix(k, prior);
            boolean shouldPrune = extPrefix.length() > 0
                    ? (cleanExtPrefixes != null && cleanExtPrefixes.contains(extPrefix)
                    && v.optInt("u", 0) != 1 && !prior.courseId.isEmpty()
                    && extFetchedCourseIds != null && extFetchedCourseIds.contains(prior.courseId))
                    : canPruneMissing(prior, v.optInt("u", 0) == 1, cleanFullSync, source, fetchedCourseIds);
            if (shouldPrune) {
                deleteEventAndNag(ctx, cr, p, k, v.optLong("eid", -1L));
                Logx.i("prune vanished entry on clean full sync: " + k);
                continue;
            }
            try {
                newMap.put(k, v);
            } catch (Exception ignored) {
            }
        }
        if (cal != null) {
            Iterator<String> pending = newMap.keys();
            while (pending.hasNext()) {
                String key = pending.next();
                JSONObject record = newMap.optJSONObject(key);
                if (record != null && record.optBoolean("pendingWrite")) {
                    writeEdited(ctx, p, cal.id, key, record, r);
                }
            }
        }
        p.syncMap = newMap.toString();
        if (cal != null && cal.id != p.calendarId) {
            p.calendarId = cal.id;
            p.calendarName = cal.name;
        }
        return r;
    }

    private static String extPlatformPrefix(String k, Assignment prior) {
        String[] prefixes = {"ykt_", "mooc_", "unipus_", "51_"};
        for (String px : prefixes) {
            if (k.startsWith(px) || prior.courseId.startsWith(px) || prior.workId.startsWith(px)) {
                return px;
            }
        }
        return "";
    }
    // 通知仅取最近一页，不能从作业列表缺失推断通知已撤回。
    static boolean canPruneMissing(Assignment prior, boolean edited, boolean complete,
                                   String source, java.util.Set<String> fetchedCourseIds) {
        if (!complete || edited || prior.key.startsWith("manual:") || ChaoxingClient.isNotice(prior)
                || prior.courseId.isEmpty() || prior.workId.isEmpty()) {
            return false;
        }
        return "app".equals(source) || ("web".equals(source) && fetchedCourseIds != null
                && fetchedCourseIds.contains(prior.courseId));
    }

    private static void deleteEventAndNag(Context ctx, ContentResolver cr, Prefs p, String key, long eid) {
        if (eid > 0 && cr != null) {
            try {
                cr.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid), null, null);
            } catch (Exception ignored) {
            }
        }
        Nag.forget(ctx, p, key);
    }

    private static void put(JSONObject o, String key, long eid, Assignment a, long pwMs) {
        try {
            JSONObject v = new JSONObject();
            v.put("eid", eid);
            v.put("dl", a.deadlineMs);
            v.put("t", buildTitle(a));
            v.put("name", Parse.oneLine(a.name));
            v.put("wid", a.workId == null ? "" : a.workId.trim());
            v.put("cid", a.courseId == null ? "" : a.courseId.trim());
            v.put("course", Parse.oneLine(a.courseName));
            v.put("status", a.status == null ? "" : Parse.oneLine(a.status));
            v.put("cover", a.cover == null ? "" : a.cover);
            if (pwMs > 0L) {
                v.put("pw", pwMs);
            }
            o.put(key, v);
        } catch (Exception ignored) {
        }
    }

    private static void put(JSONObject o, String key, long eid, Assignment a) {
        put(o, key, eid, a, 0L);
    }

    /** 读取某条作业当前设置的预计写完时间（没有返回 0）。 */
    public static long getPlanned(Prefs p, String key) {
        if (p == null || key == null || key.length() == 0) {
            return 0L;
        }
        try {
            JSONObject map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
            JSONObject v = map.optJSONObject(key);
            return v == null ? 0L : v.optLong("pw", 0L);
        } catch (Exception e) {
            return 0L;
        }
    }

    /** 写完时间（计划）：写进 syncMap 的 `pw` 字段，首页会显示「计划 … 写完」，并排一个一次性提醒。绝不允许晚于截止时间。 */
    public static boolean setPlanned(Context ctx, Prefs p, String key, long planMs) {
        try {
            JSONObject map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
            JSONObject v = map.optJSONObject(key);
            if (v == null) {
                return false;
            }
            if (planMs <= 0L) {
                v.remove("pw");
                Nag.clearPlan(ctx, p, key);
                map.put(key, v);
                p.syncMap = map.toString();
                p.save();
                return true;
            }
            long dl = v.optLong("dl", 0L);
            if (dl > 0L && planMs >= dl) {
                Logx.w("setPlanned rejected: plan " + Parse.fmtDateTime(planMs) + " >= dl " + Parse.fmtDateTime(dl));
                return false;
            }
            v.put("pw", planMs);
            map.put(key, v);
            p.syncMap = map.toString();
            p.save();
            Assignment entry = Assignment.fromRecord(key, v);
            Nag.plan(ctx, p, key, entry.courseName, entry.displayName(), planMs);
            Logx.i("planned " + key + " at " + Parse.fmtDateTime(planMs));
            if (p.watchSyncEnabled) { WatchBridge.pushToWatchAsync(ctx); }
            return true;
        } catch (Exception e) {
            Logx.w("setPlanned failed: " + e);
            return false;
        }
    }

    /**
     * 同步时识别到学习通上已提交/已完成的作业：
     * 全量扫描 syncMap（含「通知」双胞胎与 workId/课程+名/截止匹配），全部划掉并记入 Stats 提升评分。
     */
    public static boolean completeSynced(Context ctx, Prefs p, Assignment a) {
        return removeAllMatching(ctx, p, a, true);
    }

    /** 同步时识别到学习通上已过期/已结束的作业：删掉待办与日历，但不额外加 Stats 分。 */
    public static boolean removeExpiredOrStale(Context ctx, Prefs p, Assignment a) {
        return removeAllMatching(ctx, p, a, false);
    }

    private static boolean removeAllMatching(Context ctx, Prefs p, Assignment a, boolean recordStats) {
        if (p == null || a == null) {
            return false;
        }
        try {
            JSONObject map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
            String exactKey = keyOf(a);
            String aCourse = Parse.oneLine(a.courseName);
            String aName = Parse.oneLine(a.name);
            List<String> matchedKeys = new ArrayList<String>();
            JSONObject primaryObj = null;
            Iterator<String> it = map.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (k.startsWith("manual:")) {
                    continue;
                }
                JSONObject v = map.optJSONObject(k);
                if (v == null) {
                    continue;
                }
                if (k.equals(exactKey) || ChaoxingClient.sameAssignment(a, Assignment.fromRecord(k, v))) {
                    matchedKeys.add(k);
                    if (primaryObj == null || k.equals(exactKey)) {
                        primaryObj = v;
                    }
                }
            }
            if (matchedKeys.isEmpty() || primaryObj == null) {
                return false;
            }
            String primaryKey = matchedKeys.contains(exactKey) ? exactKey : matchedKeys.get(0);
            long dl = a.deadlineMs > 0 ? a.deadlineMs : primaryObj.optLong("dl", 0L);
            String title = aName.length() > 0 ? aName : primaryObj.optString("name", primaryObj.optString("t", ""));
            String course = aCourse.length() > 0 ? aCourse : primaryObj.optString("course", "");
            for (String mk : matchedKeys) {
                markDone(ctx, p, mk);
            }
            if (recordStats && !Stats.hasKey(p, primaryKey)) {
                Stats.record(p, primaryKey, title, course, dl, true, true, "",
                        "同步识别到已在学习通提交，自动划掉并计入评分");
            }
            Logx.i((recordStats ? "auto completed" : "auto expired") + " from sync: " + matchedKeys + " (" + title + ")");
            return true;
        } catch (Exception e) {
            Logx.w("removeAllMatching failed: " + e);
            return false;
        }
    }

    /** 证明通过/记录了「不是自己写的」之后：删掉这条日程与记录（仅清理匹配的通知副本）。 */
    public static int markDone(Context ctx, Prefs p, String key) {
        int n = 0;
        List<Long> eids = new ArrayList<Long>();
        List<String> keysToRemove = new ArrayList<String>();
        keysToRemove.add(key);
        try {
            JSONObject map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
            JSONObject target = map.optJSONObject(key);
            if (target != null && !key.startsWith("manual:")) {
                Assignment original = Assignment.fromRecord(key, target);
                Iterator<String> it = map.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (k.equals(key) || k.startsWith("manual:")) {
                        continue;
                    }
                    JSONObject v = map.optJSONObject(k);
                    if (v == null || !"通知".equals(Parse.oneLine(v.optString("status", "")))) {
                        continue;
                    }
                    if (ChaoxingClient.sameAssignment(original, Assignment.fromRecord(k, v))) {
                        keysToRemove.add(k);
                    }
                }
            }
            for (String rk : keysToRemove) {
                JSONObject v = map.optJSONObject(rk);
                if (v != null) {
                    long eid = v.optLong("eid", -1L);
                    if (eid > 0) {
                        eids.add(eid);
                    }
                }
                map.remove(rk);
            }
            p.syncMap = map.toString();
            p.save();
        } catch (Exception e) {
            Logx.w("markDone map failed: " + e);
        }
        for (Long eid : eids) {
            try {
                n += ctx.getContentResolver().delete(
                        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid), null, null);
            } catch (Exception e) {
                Logx.w("markDone event failed: " + e);
            }
        }
        for (String rk : keysToRemove) {
            Nag.forget(ctx, p, rk);
        }
        Logx.i("markDone keys=" + keysToRemove + " event=" + n);
        return n;
    }

    /** 长按删除单条：删掉这条日程并把它从同步记录里去掉。返回删掉的事件数（0 表示日历里没找到）。 */
    public static int deleteOne(Context ctx, Prefs p, String key, long eid) {
        int n = 0;
        ContentResolver cr = ctx.getContentResolver();
        if (eid > 0) {
            try {
                n += cr.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid), null, null);
            } catch (Exception e) {
                Logx.w("deleteOne event failed: " + e);
            }
        }
        try {
            JSONObject map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
            if (map.has(key)) {
                map.remove(key);
                p.syncMap = map.toString();
                p.save();
            }
        } catch (Exception e) {
            Logx.w("deleteOne map failed: " + e);
        }
        if (n == 0 && eid > 0) {
            n = 1; // 日历里已经没了，但记录删掉了，也算删成功
        }
        Nag.forget(ctx, p, key);
        Logx.i("deleteOne key=" + key + " removed=" + n);
        if (p.watchSyncEnabled) { WatchBridge.pushToWatchAsync(ctx); }
        return n;
    }

    /** 删掉本 App 建过的全部日程，返回删除条数。三重保险：syncMap 记的 id、备注里的固定页脚、本 App 自建的日历。 */
    public static int wipe(Context ctx) {
        Prefs p = Prefs.get(ctx);
        int n = 0;
        ContentResolver cr = ctx.getContentResolver();
        try {
            // ① syncMap 里记过的（含手动添加的）
            JSONObject map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
            Iterator<String> it = map.keys();
            while (it.hasNext()) {
                JSONObject v = map.optJSONObject(it.next());
                if (v == null) {
                    continue;
                }
                long eid = v.optLong("eid", -1L);
                if (eid > 0) {
                    try {
                        n += cr.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid), null, null);
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception e) {
            Logx.e("wipe map failed: " + e);
        }
        try {
            // ② 备注带固定页脚的（syncMap 丢过也能清干净）
            n += cr.delete(CalendarContract.Events.CONTENT_URI,
                    CalendarContract.Events.DESCRIPTION + " LIKE ? OR " + CalendarContract.Events.DESCRIPTION + " LIKE ?",
                    new String[]{"%" + FOOTER + "%", "%" + LEGACY_FOOTER + "%"});
        } catch (Exception e) {
            Logx.w("wipe by footer failed: " + e);
        }
        try {
            // ③ 本 App 自建日历里的事件（比如注脚被别的 App 改写过的）
            Cursor c = cr.query(CalendarContract.Calendars.CONTENT_URI,
                    new String[]{CalendarContract.Calendars._ID},
                    CalendarContract.Calendars.ACCOUNT_TYPE + "=?", new String[]{ACCOUNT_TYPE}, null);
            if (c != null) {
                while (c.moveToNext()) {
                    long calId = c.getLong(0);
                    n += cr.delete(CalendarContract.Events.CONTENT_URI,
                            CalendarContract.Events.CALENDAR_ID + "=?", new String[]{String.valueOf(calId)});
                }
                c.close();
            }
        } catch (Exception e) {
            Logx.w("wipe local calendar failed: " + e);
        }
        p.syncMap = "{}";
        p.save();
        Nag.forgetAll(ctx, p);
        Logx.i("wipe removed " + n + " events");
        return n;
    }

    /**
     * 长按课程分组改名：把这个课程下所有条目的科目名一起改掉，
     * 顺手把每条标记成「用户改过」（u=1），以后的同步不会再改回去。
     */
    public static int renameCourse(Context ctx, Prefs p, String oldCourse, String newCourse) {
        String oc = Parse.oneLine(oldCourse).trim();
        String nc = Parse.oneLine(newCourse).trim();
        if (oc.length() == 0 || nc.length() == 0 || oc.equals(nc)) {
            return 0;
        }
        ContentResolver cr = ctx.getContentResolver();
        JSONObject map;
        try {
            map = new JSONObject(p.syncMap == null || p.syncMap.trim().length() == 0 ? "{}" : p.syncMap);
        } catch (Exception e) {
            return 0;
        }
        int n = 0;
        Iterator<String> it = map.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.startsWith("manual:")) {
                continue;
            }
            JSONObject o = map.optJSONObject(k);
            if (o == null) {
                continue;
            }
            String course = o.optString("course", "");
            if (!oc.equals(Parse.oneLine(course).trim())) {
                continue;
            }
            long eid = o.optLong("eid", -1L);
            long dl = o.optLong("dl", 0L);
            String tail = "-" + Parse.fmtMonthDay(dl).replace('/', '/') + "-" + Parse.fmtTime(dl);
            String newTitle = nc + tail;
            try {
                if (eid > 0) {
                    ContentValues cv = new ContentValues();
                    cv.put(CalendarContract.Events.TITLE, newTitle);
                    // 描述里「科目：xxx」同步换掉
                    String oldDesc = "";
                    Cursor c = cr.query(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid),
                            new String[]{CalendarContract.Events.DESCRIPTION}, null, null, null);
                    if (c != null) {
                        if (c.moveToFirst()) {
                            oldDesc = c.getString(0) == null ? "" : c.getString(0);
                        }
                        c.close();
                    }
                    if (oldDesc.length() > 0) {
                        String newDesc = oldDesc.replace("科目：" + oc, "科目：" + nc);
                        if (newDesc.equals(oldDesc)) {
                            newDesc = oldDesc.replaceFirst("科目：[^\n]*", "科目：" + nc);
                        }
                        cv.put(CalendarContract.Events.DESCRIPTION, newDesc);
                    }
                    int changed = cr.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid), cv, null, null);
                    if (changed <= 0) {
                        continue;
                    }
                }
                o.put("t", newTitle);
                o.put("course", nc);
                o.put("u", 1);
                map.put(k, o);
                n++;
            } catch (Exception e) {
                Logx.w("renameCourse item failed: " + e);
            }
        }
        p.syncMap = map.toString();
        p.save();
        Logx.i("renameCourse " + oc + " -> " + nc + " count=" + n);
        return n;
    }

    public static String keyOf(Assignment a) {
        if (a.workId != null && a.workId.length() > 0) {
            return a.courseId + "|" + a.workId;
        }
        return "K" + Integer.toHexString((a.courseName + "|" + a.name + "|" + a.deadlineMs).hashCode());
    }

    private static boolean eventExists(ContentResolver cr, long eid) {
        Cursor c = null;
        try {
            c = cr.query(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eid),
                    new String[]{CalendarContract.Events._ID}, null, null, null);
            if (c == null) {
                throw new IllegalStateException("日历暂时不可读");
            }
            return c.moveToFirst();
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    private static void writeReminders(ContentResolver cr, long eid, int[] days) throws Exception {
        cr.delete(CalendarContract.Reminders.CONTENT_URI,
                CalendarContract.Reminders.EVENT_ID + "=?", new String[]{String.valueOf(eid)});
        for (int d : days) {
            ContentValues rv = new ContentValues();
            rv.put(CalendarContract.Reminders.EVENT_ID, eid);
            rv.put(CalendarContract.Reminders.MINUTES, d * 24 * 60);
            rv.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
            cr.insert(CalendarContract.Reminders.CONTENT_URI, rv);
        }
    }
}
