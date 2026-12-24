package com.lzu.cxhw;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 雨课堂（www.yuketang.cn / changjiang.yuketang.cn / pro.yuketang.cn）只读客户端。
 * 走网页版官方接口：
 *  1) GET /v2/api/web/userinfo
 *  2) GET /v2/api/web/courses/list?identity=2
 *  3) GET /v2/api/web/logs/learn/{classroom_id}?actype=-1&page=0&offset=20&sort=-1
 *  4) 若有 course_sign，再扫 /mooc-api/v1/lms/learn/course/chapter 与 leaf_info 补漏作业与截止时间。
 */
public final class YuketangClient {

    public static final String HOST_STANDARD = "www.yuketang.cn";
    public static final String HOST_CHANGJIANG = "changjiang.yuketang.cn";
    public static final String HOST_HETANG = "pro.yuketang.cn";
    public static final String HOST_HUANGHE = "huanghe.yuketang.cn";

    private final String host;
    private final String baseUrl;
    private final String cookie;
    private final String sessionId;
    private final String csrfToken;
    private final String xtbz;
    private String universityId;

    public boolean gentle = true;
    public boolean authExpired = false;
    public int courseCount = 0;
    public final Set<String> fetchedCourseIds = new HashSet<String>();

    public YuketangClient(String host, String cookie) {
        String h = host == null ? "" : host.trim().toLowerCase();
        if (h.startsWith("https://")) {
            h = h.substring(8);
        } else if (h.startsWith("http://")) {
            h = h.substring(7);
        }
        int slash = h.indexOf('/');
        if (slash > 0) {
            h = h.substring(0, slash);
        }
        if (h.length() == 0) {
            h = HOST_STANDARD;
        }
        this.host = h;
        this.baseUrl = "https://" + h;
        this.cookie = cookie == null ? "" : cookie.trim();
        String sid = cookieValue(this.cookie, "sessionid");
        this.sessionId = sid == null ? "" : sid;
        String csrf = cookieValue(this.cookie, "csrftoken");
        this.csrfToken = csrf == null ? "" : csrf;
        String uv = cookieValue(this.cookie, "university_id");
        this.universityId = uv == null ? "" : uv;
        this.xtbz = (h.contains("changjiang") || h.contains("pro.") || h.contains("huanghe")) ? "cloud" : "ykt";
    }

    private static String cookieValue(String jar, String name) {
        if (jar == null || name == null) {
            return null;
        }
        for (String part : jar.split(";")) {
            String kv = part.trim();
            int eq = kv.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            if (kv.substring(0, eq).trim().equalsIgnoreCase(name)) {
                return kv.substring(eq + 1).trim();
            }
        }
        return null;
    }

    private Map<String, String> headers(String classroomId) {
        Map<String, String> h = new HashMap<String, String>();
        if (csrfToken.length() > 0) {
            h.put("X-CSRFToken", csrfToken);
            h.put("x-csrftoken", csrfToken);
        }
        h.put("xtbz", xtbz);
        h.put("x-client", "web");
        if (sessionId.length() > 0) {
            h.put("sessionid", sessionId);
        }
        h.put("Origin", baseUrl);
        if (universityId != null && universityId.length() > 0 && !"0".equals(universityId)) {
            h.put("university-id", universityId);
            h.put("uv-id", universityId);
        }
        if (classroomId != null && classroomId.length() > 0) {
            h.put("classroom-id", classroomId);
        }
        return h;
    }

    private Http.Resp getJson(String path, String classroomId) {
        String url = path.startsWith("http") ? path : baseUrl + path;
        String ref = (classroomId != null && classroomId.length() > 0)
                ? baseUrl + "/v2/web/studentLog/" + classroomId
                : baseUrl + "/v2/web/index";
        return Http.getWithHeaders(url, cookie, ref, headers(classroomId));
    }

    private void pace() {
        long base = gentle ? 550L : 250L;
        long jitter = (long) (Math.random() * (gentle ? 300 : 120));
        try {
            Thread.sleep(base + jitter);
        } catch (InterruptedException ignored) {
        }
    }

    public void fetchUserInfo(Prefs p) {
        try {
            Http.Resp r = getJson("/v2/api/web/userinfo", "");
            Logx.i("ykt userinfo[" + host + "]: " + r.brief());
            if (r.code == 401 || r.code == 403) {
                authExpired = true;
                return;
            }
            if (!r.ok()) {
                return;
            }
            JSONObject o = new JSONObject(r.body);
            int errcode = o.optInt("errcode", 0);
            if (errcode != 0) {
                if (errcode == 401 || errcode == 403 || errcode == 50004 || errcode == 50003) {
                    authExpired = true;
                }
                return;
            }
            JSONObject data = o.optJSONObject("data");
            if (data == null) {
                return;
            }
            String name = firstNonEmpty(data.optString("name", ""), data.optString("nickname", ""), data.optString("school_number", ""));
            if (name.length() > 0) {
                p.yktUserName = name;
            }
            String avatar = firstNonEmpty(data.optString("avatar", ""), data.optString("avatar_96", ""));
            if (avatar.length() > 0) {
                if (avatar.startsWith("//")) {
                    avatar = "https:" + avatar;
                } else if (avatar.startsWith("http://")) {
                    avatar = "https://" + avatar.substring(7);
                }
                p.yktUserAvatar = avatar;
            }
            String uv = optId(data, "university_id");
            if (uv.length() > 0 && !"0".equals(uv) && (universityId == null || universityId.length() == 0)) {
                universityId = uv;
            }
            p.save();
        } catch (Exception e) {
            Logx.w("ykt userinfo failed: " + e);
        }
    }

    public List<Assignment> fetchAll(Prefs p, Flow.Progress cb) {
        List<Assignment> out = new ArrayList<Assignment>();
        if (cookie.length() == 0 || !cookie.contains("sessionid=")) {
            return out;
        }
        fetchUserInfo(p);
        if (authExpired) {
            return out;
        }
        if (cb != null) {
            cb.step("雨课堂：拉取课程列表…", 72);
        }
        Http.Resp r = getJson("/v2/api/web/courses/list?identity=2", "");
        Logx.i("ykt courses[" + host + "]: " + r.brief());
        Logx.raw("ykt_courses", r.body);
        if (r.code == 401 || r.code == 403) {
            authExpired = true;
            return out;
        }
        if (!r.ok()) {
            return out;
        }
        List<Classroom> rooms = parseClassrooms(r.body);
        courseCount = rooms.size();
        Logx.i("ykt classroom count: " + rooms.size());
        if (rooms.isEmpty()) {
            return out;
        }

        Set<String> seenIds = new HashSet<String>();
        int idx = 0;
        for (Classroom room : rooms) {
            idx++;
            if (cb != null) {
                cb.step("雨课堂 " + idx + "/" + rooms.size() + "：" + room.name, 72 + idx * 14 / Math.max(1, rooms.size()));
            }
            boolean roomOk = fetchLogsForRoom(room, out, seenIds);
            if (room.courseSign.length() > 0) {
                boolean moocOk = fetchChaptersForRoom(room, out, seenIds);
                roomOk = roomOk || moocOk;
            }
            if (roomOk) {
                fetchedCourseIds.add("ykt_" + room.classroomId);
            }
            pace();
        }
        Logx.i("ykt fetchAll total: " + out.size() + " rooms=" + fetchedCourseIds.size() + "/" + rooms.size());
        return out;
    }

    private static final class Classroom {
        String classroomId = "";
        String name = "";
        String cover = "";
        String courseSign = "";
        String universityId = "";
    }

    private List<Classroom> parseClassrooms(String body) {
        List<Classroom> out = new ArrayList<Classroom>();
        try {
            JSONObject o = new JSONObject(body);
            int err = o.optInt("errcode", 0);
            if (err != 0) {
                Logx.w("ykt courses errcode=" + err + " msg=" + o.optString("errmsg", ""));
                if (err == 401 || err == 403 || err == 50004 || err == 50003) {
                    authExpired = true;
                }
                return out;
            }
            JSONObject data = o.optJSONObject("data");
            JSONArray list = data == null ? null : data.optJSONArray("list");
            if (list == null) {
                list = o.optJSONArray("data");
            }
            if (list == null) {
                return out;
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject it = list.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                Classroom c = new Classroom();
                c.classroomId = firstNonEmpty(optId(it, "classroom_id"), optId(it, "id"));
                JSONObject courseObj = it.optJSONObject("course");
                c.name = firstNonEmpty(
                        courseObj == null ? "" : courseObj.optString("name", ""),
                        it.optString("course_name", ""),
                        it.optString("name", "")
                );
                c.cover = firstNonEmpty(
                        courseObj == null ? "" : courseObj.optString("cover", ""),
                        it.optString("cover", "")
                );
                if (c.cover.startsWith("//")) {
                    c.cover = "https:" + c.cover;
                } else if (c.cover.startsWith("http://")) {
                    c.cover = "https://" + c.cover.substring(7);
                }
                c.courseSign = firstNonEmpty(
                        it.optString("course_sign", ""),
                        it.optString("sign", ""),
                        courseObj == null ? "" : courseObj.optString("course_sign", "")
                );
                c.universityId = firstNonEmpty(
                        optId(it, "university_id"),
                        courseObj == null ? "" : optId(courseObj, "university_id"),
                        universityId
                );
                if (c.classroomId.length() > 0) {
                    if (c.name.length() == 0) {
                        c.name = "雨课堂";
                    }
                    out.add(c);
                }
            }
        } catch (Exception e) {
            Logx.w("ykt parseClassrooms failed: " + e);
        }
        return out;
    }

    private boolean fetchLogsForRoom(Classroom room, List<Assignment> out, Set<String> seenIds) {
        boolean anyOk = false;
        for (int page = 0; page < 2; page++) {
            String path = "/v2/api/web/logs/learn/" + room.classroomId + "?actype=-1&page=" + page + "&offset=20&sort=-1";
            Http.Resp r = getJson(path, room.classroomId);
            Logx.i("ykt logs[" + room.name + " p" + page + "]: " + r.brief());
            if (page == 0) {
                Logx.raw("ykt_logs_" + room.classroomId, r.body);
            }
            if (r.code == 401 || r.code == 403) {
                authExpired = true;
                return false;
            }
            if (!r.ok()) {
                break;
            }
            try {
                JSONObject o = new JSONObject(r.body);
                if (o.optInt("errcode", 0) != 0) {
                    break;
                }
                anyOk = true;
                JSONObject data = o.optJSONObject("data");
                if (data == null) {
                    break;
                }
                JSONArray acts = data.optJSONArray("activities");
                if (acts == null || acts.length() == 0) {
                    break;
                }
                for (int i = 0; i < acts.length(); i++) {
                    JSONObject act = acts.optJSONObject(i);
                    if (act == null) {
                        continue;
                    }
                    Assignment a = parseActivity(room, act);
                    if (a == null) {
                        continue;
                    }
                    if (seenIds.contains(a.workId)) {
                        continue;
                    }
                    seenIds.add(a.workId);
                    out.add(a);
                }
                boolean hasMore = data.optBoolean("has_more", false);
                if (!hasMore && acts.length() < 20) {
                    break;
                }
            } catch (Exception e) {
                Logx.w("ykt parseLogs[" + room.name + "]: " + e);
                break;
            }
        }
        return anyOk;
    }

    private Assignment parseActivity(Classroom room, JSONObject act) {
        int type = act.optInt("type", -1);
        JSONObject content = act.optJSONObject("content");
        int leafType = act.optInt("leaf_type", content == null ? -1 : content.optInt("leaf_type", -1));
        String title = firstNonEmpty(
                act.optString("title", ""),
                content == null ? "" : content.optString("name", ""),
                content == null ? "" : content.optString("title", "")
        );
        String trimmedTitle = Parse.oneLine(title);
        if (trimmedTitle.length() == 0) {
            return null;
        }
        long dl = extractDeadline(act, content);
        boolean typeIsTask = (type == 4 || type == 5 || type == 6 || type == 15 || type == 17 || type == 19 || type == 20)
                || (leafType == 5 || leafType == 6);
        boolean titleLooksTask = Parse.containsAny(trimmedTitle, "作业", "测验", "测试", "考试", "习题", "练习", "实验", "报告", "答题");
        // 过滤纯直播 PPT / 签到 / 视频（除非明确带有作业/测验标题且有截止时间）
        if (!typeIsTask && !(titleLooksTask && dl > 0)) {
            return null;
        }
        if ((type == 14 || leafType == 0) && !titleLooksTask) {
            return null;
        }
        // 纯视频类型 17 仅在标题像作业/测验或带截止时间时保留
        if (type == 17 && !titleLooksTask && dl <= 0) {
            return null;
        }

        String leafId = firstNonEmpty(
                optId(act, "leaf_id"),
                content == null ? "" : optId(content, "leaf_id")
        );
        String cwId = firstNonEmpty(
                optId(act, "courseware_id"),
                content == null ? "" : optId(content, "courseware_id")
        );
        boolean completed = detectCompleted(act, content);

        if (dl <= 0 && leafId.length() > 0) {
            LeafInfo info = fetchLeafInfo(room, leafId);
            if (info != null) {
                if (info.deadlineMs > 0) {
                    dl = info.deadlineMs;
                }
                if (info.completed) {
                    completed = true;
                }
            }
        } else if (dl <= 0 && cwId.length() > 0 && type == 15) {
            LeafInfo info = fetchCoursewareInfo(room, cwId);
            if (info != null) {
                if (info.deadlineMs > 0) {
                    dl = info.deadlineMs;
                }
                if (info.completed) {
                    completed = true;
                }
            }
        }

        String actId = firstNonEmpty(optId(act, "id"), leafId, cwId);
        if (actId.length() == 0) {
            actId = Integer.toHexString((room.classroomId + "|" + trimmedTitle + "|" + dl).hashCode());
        }

        Assignment a = new Assignment();
        a.courseId = "ykt_" + room.classroomId;
        a.classId = room.classroomId;
        a.courseName = room.name;
        a.cover = room.cover;
        a.name = trimmedTitle;
        a.workId = "ykt_" + actId;
        a.deadlineMs = dl;
        a.startMs = extractStart(act, content);
        a.url = baseUrl + "/v2/web/studentLog/" + room.classroomId;
        a.detail = buildActivityDetail(room, type, leafType, content);

        boolean expired = dl > 0 && dl < System.currentTimeMillis();
        a.status = completed ? "雨课堂·已交" : (expired ? "雨课堂·已过期" : "雨课堂·未交");
        return a;
    }

    private boolean fetchChaptersForRoom(Classroom room, List<Assignment> out, Set<String> seenIds) {
        String uv = (room.universityId != null && room.universityId.length() > 0) ? room.universityId : "0";
        String path = "/mooc-api/v1/lms/learn/course/chapter?cid=" + room.classroomId
                + "&sign=" + room.courseSign + "&uv_id=" + uv;
        Http.Resp r = getJson(path, room.classroomId);
        Logx.i("ykt chapter[" + room.name + "]: " + r.brief());
        if (!r.ok()) {
            return false;
        }
        try {
            JSONObject o = new JSONObject(r.body);
            JSONObject data = o.optJSONObject("data");
            JSONArray chapters = data == null ? null : data.optJSONArray("course_chapter");
            if (chapters == null) {
                return false;
            }
            for (int i = 0; i < chapters.length(); i++) {
                JSONObject ch = chapters.optJSONObject(i);
                if (ch == null) {
                    continue;
                }
                JSONArray leaves = ch.optJSONArray("section_leaf_list");
                if (leaves == null) {
                    continue;
                }
                for (int j = 0; j < leaves.length(); j++) {
                    JSONObject leaf = leaves.optJSONObject(j);
                    if (leaf == null) {
                        continue;
                    }
                    int lt = leaf.optInt("leaf_type", -1);
                    if (lt != 5 && lt != 6) {
                        continue;
                    }
                    String leafId = optId(leaf, "id");
                    if (leafId.length() == 0) {
                        continue;
                    }
                    String wid = "ykt_leaf_" + leafId;
                    if (seenIds.contains(wid) || seenIds.contains("ykt_" + leafId)) {
                        continue;
                    }
                    String title = Parse.oneLine(leaf.optString("name", "作业"));
                    LeafInfo info = fetchLeafInfo(room, leafId);
                    long dl = info == null ? extractDeadline(leaf, null) : info.deadlineMs;
                    boolean completed = (info != null && info.completed) || detectCompleted(leaf, null);
                    if (dl <= 0) {
                        continue;
                    }
                    seenIds.add(wid);
                    Assignment a = new Assignment();
                    a.courseId = "ykt_" + room.classroomId;
                    a.classId = room.classroomId;
                    a.courseName = room.name;
                    a.cover = room.cover;
                    a.name = title;
                    a.workId = wid;
                    a.deadlineMs = dl;
                    a.url = baseUrl + "/v2/web/studentLog/" + room.classroomId;
                    a.detail = (lt == 5 ? "雨课堂考试/测验" : "雨课堂章节作业") + "\n请在雨课堂 App 或网页版完成提交。";
                    boolean expired = dl < System.currentTimeMillis();
                    a.status = completed ? "雨课堂·已交" : (expired ? "雨课堂·已过期" : "雨课堂·未交");
                    out.add(a);
                }
            }
            return true;
        } catch (Exception e) {
            Logx.w("ykt parseChapters[" + room.name + "]: " + e);
            return false;
        }
    }

    private static final class LeafInfo {
        long deadlineMs = 0L;
        boolean completed = false;
    }

    private LeafInfo fetchLeafInfo(Classroom room, String leafId) {
        String path = "/mooc-api/v1/lms/learn/leaf_info/" + room.classroomId + "/" + leafId + "/";
        Http.Resp r = getJson(path, room.classroomId);
        if (!r.ok()) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(r.body);
            JSONObject data = o.optJSONObject("data");
            if (data == null) {
                return null;
            }
            JSONObject ci = data.optJSONObject("content_info");
            LeafInfo li = new LeafInfo();
            li.deadlineMs = extractDeadline(data, ci);
            li.completed = detectCompleted(data, ci);
            return li;
        } catch (Exception e) {
            return null;
        }
    }

    private LeafInfo fetchCoursewareInfo(Classroom room, String cwId) {
        String path = "/c27/online_courseware/xty/kls/pub_news/" + cwId + "/";
        Http.Resp r = getJson(path, room.classroomId);
        if (!r.ok()) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(r.body);
            JSONObject data = o.optJSONObject("data");
            if (data == null) {
                return null;
            }
            LeafInfo li = new LeafInfo();
            li.deadlineMs = extractDeadline(data, data.optJSONObject("content_info"));
            li.completed = detectCompleted(data, data.optJSONObject("content_info"));
            return li;
        } catch (Exception e) {
            return null;
        }
    }

    private static String buildActivityDetail(Classroom room, int type, int leafType, JSONObject content) {
        String kind = (type == 20 || leafType == 5) ? "雨课堂考试/测验" : "雨课堂作业";
        String extra = "";
        if (content != null) {
            extra = firstNonEmpty(content.optString("description", ""), content.optString("desc", ""), content.optString("intro", ""));
        }
        extra = Parse.stripHtml(extra);
        String out = kind + "（课程：" + room.name + "）";
        if (extra.length() > 0) {
            out += "\n" + extra;
        } else {
            out += "\n请在雨课堂小程序、App 或网页版查看具体题目并提交。";
        }
        return out;
    }

    private static long extractDeadline(JSONObject a, JSONObject b) {
        String[] keys = {"deadline", "end_time", "endTime", "limit_time", "end", "due_time"};
        long v = firstEpoch(a, keys);
        if (v > 0) {
            return v;
        }
        if (b != null) {
            v = firstEpoch(b, keys);
            if (v > 0) {
                return v;
            }
            JSONObject lf = b.optJSONObject("leaf_type_info");
            if (lf != null) {
                v = firstEpoch(lf, keys);
                if (v > 0) {
                    return v;
                }
            }
        }
        return 0L;
    }

    private static long extractStart(JSONObject a, JSONObject b) {
        String[] keys = {"start_time", "create_time", "publish_time", "start"};
        long v = firstEpoch(a, keys);
        if (v > 0) {
            return v;
        }
        return b == null ? 0L : firstEpoch(b, keys);
    }

    private static long firstEpoch(JSONObject obj, String[] keys) {
        if (obj == null) {
            return 0L;
        }
        for (String k : keys) {
            if (!obj.has(k) || obj.isNull(k)) {
                continue;
            }
            Object val = obj.opt(k);
            long ms = toEpochMs(val);
            if (ms > 0) {
                return ms;
            }
        }
        return 0L;
    }

    private static long toEpochMs(Object val) {
        if (val == null) {
            return 0L;
        }
        if (val instanceof Number) {
            long n = ((Number) val).longValue();
            if (n > 100_000_000_000L) {
                return n;
            }
            if (n > 1_000_000_000L) {
                return n * 1000L;
            }
            return 0L;
        }
        String s = String.valueOf(val).trim();
        if (s.length() == 0) {
            return 0L;
        }
        try {
            long n = Long.parseLong(s);
            if (n > 100_000_000_000L) {
                return n;
            }
            if (n > 1_000_000_000L) {
                return n * 1000L;
            }
            return 0L;
        } catch (Exception ignored) {
            Long parsed = Parse.timeMillis(s);
            return parsed == null ? 0L : parsed;
        }
    }

    private static boolean detectCompleted(JSONObject a, JSONObject b) {
        if (isDoneObj(a)) {
            return true;
        }
        if (a != null) {
            JSONObject us = a.optJSONObject("user_status");
            if (isDoneObj(us)) {
                return true;
            }
        }
        if (b != null) {
            if (isDoneObj(b)) {
                return true;
            }
            if (isDoneObj(b.optJSONObject("user_status"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDoneObj(JSONObject o) {
        if (o == null) {
            return false;
        }
        if (o.optBoolean("completed", false) || o.optBoolean("is_finished", false)
                || o.optBoolean("is_finish", false) || o.optBoolean("finished", false)
                || o.optBoolean("is_submitted", false)) {
            return true;
        }
        int st = o.optInt("status", -1);
        if (st == 1 || st == 2) {
            // 部分活动 status=1 代表已提交/已完成；同时看 submit_status 避免误判
            if (!o.has("submit_status") || o.optInt("submit_status", 1) > 0) {
                return true;
            }
        }
        if (o.has("submit_status") && o.optInt("submit_status", 0) > 0) {
            return true;
        }
        return false;
    }

    private static String optId(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) {
            return "";
        }
        Object v = o.opt(key);
        if (v == null) {
            return "";
        }
        String s = String.valueOf(v).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) {
            return "";
        }
        for (String v : vals) {
            if (v != null && v.trim().length() > 0) {
                return v.trim();
            }
        }
        return "";
    }
}