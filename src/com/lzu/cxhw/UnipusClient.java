package com.lzu.cxhw;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * U校园（ucloud.unipus.cn / uai.unipus.cn / ucontent.unipus.cn）只读客户端：
 *  1) GET https://uai.unipus.cn/api/account/user/info
 *  2) GET https://uai.unipus.cn/api/cmgt/course/getCourseListByStudent
 *  3) GET https://ucontent.unipus.cn/course/api/course/{instanceId}/default
 */
public final class UnipusClient {

    private final String jwt;
    private final String cookie;
    private String openId;
    private String schoolId;

    public boolean gentle = true;
    public boolean authExpired = false;
    public int courseCount = 0;
    public final Set<String> fetchedCourseIds = new HashSet<String>();

    public UnipusClient(String jwt, String cookie, String openId, String schoolId) {
        this.jwt = jwt == null ? "" : jwt.trim();
        this.cookie = cookie == null ? "" : cookie.trim();
        String oid = openId == null ? "" : openId.trim();
        if (oid.length() == 0 && this.jwt.length() > 12) {
            oid = openIdFromJwt(this.jwt);
        }
        this.openId = oid;
        this.schoolId = schoolId == null ? "" : schoolId.trim();
    }

    /** 从 JWT Payload 自动提取 openId。 */
    private static String openIdFromJwt(String jwt) {
        try {
            String[] parts = jwt.trim().split("\\.");
            if (parts.length < 2) {
                return "";
            }
            byte[] decoded = android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
            JSONObject payload = new JSONObject(new String(decoded, "UTF-8"));
            return firstNonEmpty(optStr(payload, "openId"), optStr(payload, "openid"), optStr(payload, "sub"));
        } catch (Exception ignored) {
            return "";
        }
    }

    /** 校验 JWT 是否有效：兼容裸 JWT 与 Bearer JWT，兼容 code=0/200 或 data 非空。 */
    public static boolean checkAlive(String jwt, String cookie) {
        if (jwt == null || jwt.trim().length() < 12) {
            return false;
        }
        String j = jwt.trim();
        String ck = cookie == null ? "" : cookie.trim();
        String oid = openIdFromJwt(j);
        String[] authCandidates = j.toLowerCase(java.util.Locale.US).startsWith("bearer ")
                ? new String[]{j, j.substring(7).trim()}
                : new String[]{j, "Bearer " + j};
        for (String auth : authCandidates) {
            try {
                Map<String, String> h = new HashMap<String, String>();
                h.put("u-platform", "2");
                h.put("u-app-id", "39");
                h.put("Authorization", auth);
                if (oid.length() > 0) {
                    h.put("u-openid", oid);
                    h.put("x-csrftoken", oid);
                }
                h.put("Origin", "https://ucloud.unipus.cn");
                Http.Resp r = Http.getWithHeaders("https://uai.unipus.cn/api/account/user/info",
                        ck, "https://ucloud.unipus.cn/", h);
                Logx.i("unipus check: " + r.brief());
                Logx.raw("unipus_check", r.body);
                if (r.code == 200 && r.body != null && r.body.trim().startsWith("{")) {
                    JSONObject o = new JSONObject(r.body);
                    int code = o.optInt("code", 0);
                    boolean codeOk = !o.has("code") || code == 0 || code == 200;
                    boolean succOk = !o.has("success") || o.optBoolean("success", true);
                    if (codeOk && succOk) {
                        return true;
                    }
                    if (o.has("data") && !o.isNull("data") && o.optJSONObject("data") != null) {
                        return true;
                    }
                }
            } catch (Exception e) {
                Logx.w("unipus check err: " + e);
            }
        }
        return false;
    }

    private Map<String, String> headers(String origin) {
        Map<String, String> h = new HashMap<String, String>();
        h.put("u-platform", "2");
        h.put("u-app-id", "39");
        if (jwt.length() > 0) {
            h.put("Authorization", jwt);
        }
        if (openId.length() > 0) {
            h.put("u-openid", openId);
            h.put("x-csrftoken", openId);
        }
        if (schoolId.length() > 0) {
            h.put("u-school", schoolId);
        }
        h.put("Origin", origin);
        return h;
    }

    private void pace() {
        long base = gentle ? 600L : 250L;
        long jitter = (long) (Math.random() * (gentle ? 300 : 120));
        try {
            Thread.sleep(base + jitter);
        } catch (InterruptedException ignored) {
        }
    }

    private static final class Course {
        String instanceId = "";
        String courseName = "";
        String cover = "";
    }

    public List<Assignment> fetchAll(Prefs p, Flow.Progress cb) {
        List<Assignment> out = new ArrayList<Assignment>();
        if (jwt.length() == 0 && cookie.length() == 0) {
            return out;
        }
        fetchUserInfo(p);
        if (authExpired) {
            return out;
        }
        if (cb != null) {
            cb.step("U校园：拉取课程列表…", 84);
        }
        Http.Resp r = Http.getWithHeaders(
                "https://uai.unipus.cn/api/cmgt/course/getCourseListByStudent",
                cookie, "https://ucloud.unipus.cn/", headers("https://ucloud.unipus.cn"));
        Logx.i("unipus courses: " + r.brief());
        Logx.raw("unipus_courses", r.body);
        if (r.code == 401 || r.code == 403) {
            authExpired = true;
            return out;
        }
        if (!r.ok()) {
            return out;
        }

        List<Course> courses = parseCourses(r.body);
        courseCount = courses.size();
        Logx.i("unipus course count: " + courses.size());
        if (courses.isEmpty()) {
            return out;
        }

        Set<String> seenIds = new HashSet<String>();
        int idx = 0;
        for (Course c : courses) {
            idx++;
            if (cb != null) {
                cb.step("U校园 " + idx + "/" + courses.size() + "：" + c.courseName,
                        84 + idx * 6 / Math.max(1, courses.size()));
            }
            if (fetchCourseTree(c, out, seenIds)) {
                fetchedCourseIds.add("unipus_" + c.instanceId);
            }
            pace();
        }
        Logx.i("unipus fetchAll total: " + out.size() + " courses=" + fetchedCourseIds.size() + "/" + courses.size());
        return out;
    }

    private void fetchUserInfo(Prefs p) {
        try {
            Http.Resp r = Http.getWithHeaders(
                    "https://uai.unipus.cn/api/account/user/info",
                    cookie, "https://ucloud.unipus.cn/", headers("https://ucloud.unipus.cn"));
            Logx.i("unipus userinfo: " + r.brief());
            Logx.raw("unipus_userinfo", r.body);
            if (r.code == 401 || r.code == 403) {
                authExpired = true;
                return;
            }
            if (!r.ok()) {
                return;
            }
            JSONObject root = new JSONObject(r.body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) {
                data = root;
            }
            String oid = firstNonEmpty(optStr(data, "openId"), optStr(data, "openid"), optStr(data, "userId"));
            String sid = firstNonEmpty(optStr(data, "schoolId"), optStr(data, "school_id"), optStr(data, "schoolCode"));
            String uname = firstNonEmpty(data.optString("realName", ""), data.optString("name", ""), data.optString("nickname", ""));
            if (oid.length() > 0) {
                openId = oid;
                p.unipusOpenId = oid;
            }
            if (sid.length() > 0) {
                schoolId = sid;
                p.unipusSchoolId = sid;
            }
            if (uname.length() > 0) {
                p.unipusUserName = uname;
            }
            p.save();
        } catch (Exception e) {
            Logx.w("unipus userinfo err: " + e);
        }
    }

    private List<Course> parseCourses(String body) {
        List<Course> out = new ArrayList<Course>();
        try {
            JSONObject root = new JSONObject(body);
            int code = root.optInt("code", 0);
            if (code == 401 || code == 403) {
                authExpired = true;
                return out;
            }
            JSONArray arr = null;
            Object dataObj = root.opt("data");
            if (dataObj instanceof JSONArray) {
                arr = (JSONArray) dataObj;
            } else if (dataObj instanceof JSONObject) {
                JSONObject d = (JSONObject) dataObj;
                arr = d.optJSONArray("courseResourceList");
                if (arr == null) {
                    arr = d.optJSONArray("list");
                }
                if (arr == null) {
                    arr = d.optJSONArray("courses");
                }
            }
            if (arr == null) {
                return out;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                Course c = new Course();
                c.instanceId = firstNonEmpty(optStr(it, "instanceId"), optStr(it, "courseInstanceId"), optStr(it, "id"));
                c.courseName = firstNonEmpty(it.optString("courseName", ""), it.optString("name", ""), it.optString("title", ""));
                c.cover = firstNonEmpty(it.optString("cover", ""), it.optString("imgUrl", ""), it.optString("courseCover", ""));
                if (c.cover.startsWith("//")) {
                    c.cover = "https:" + c.cover;
                } else if (c.cover.startsWith("http://")) {
                    c.cover = "https://" + c.cover.substring(7);
                }
                if (c.instanceId.length() > 0) {
                    if (c.courseName.length() == 0) {
                        c.courseName = "U校园";
                    }
                    out.add(c);
                }
            }
        } catch (Exception e) {
            Logx.w("unipus parseCourses err: " + e);
        }
        return out;
    }

    private boolean fetchCourseTree(Course c, List<Assignment> out, Set<String> seenIds) {
        String url = "https://ucontent.unipus.cn/course/api/course/" + c.instanceId + "/default";
        Http.Resp r = Http.getWithHeaders(url, cookie, "https://ucloud.unipus.cn/", headers("https://ucloud.unipus.cn"));
        Logx.i("unipus tree[" + c.courseName + "]: " + r.brief());
        Logx.raw("unipus_course_" + c.instanceId, r.body);
        if (r.code == 401 || r.code == 403) {
            authExpired = true;
            return false;
        }
        if (!r.ok()) {
            return false;
        }
        try {
            JSONObject root = new JSONObject(r.body);
            scanNode(c, root, out, seenIds, 0);
            return true;
        } catch (Exception e) {
            Logx.w("unipus parseTree[" + c.courseName + "]: " + e);
            return false;
        }
    }

    private void scanNode(Course c, Object node, List<Assignment> out, Set<String> seenIds, int depth) {
        if (node == null || depth > 10) {
            return;
        }
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                scanNode(c, arr.opt(i), out, seenIds, depth + 1);
            }
            return;
        }
        if (!(node instanceof JSONObject)) {
            return;
        }
        JSONObject o = (JSONObject) node;
        long dl = firstEpoch(o, new String[]{"deadline", "endTime", "end_time", "dueTime", "endDate", "closeTime"});
        String name = firstNonEmpty(o.optString("name", ""), o.optString("title", ""), o.optString("taskName", ""));
        if (dl > 0 && name.length() > 0) {
            String nid = firstNonEmpty(optStr(o, "id"), optStr(o, "taskId"), optStr(o, "unitId"), optStr(o, "leafId"));
            if (nid.length() == 0) {
                nid = Integer.toHexString((c.instanceId + "|" + name + "|" + dl).hashCode());
            }
            String wid = "unipus_" + nid;
            if (!seenIds.contains(wid)) {
                seenIds.add(wid);
                boolean done = o.optBoolean("finished", false)
                        || o.optBoolean("isFinish", false)
                        || o.optBoolean("completed", false)
                        || o.optInt("progress", 0) >= 100
                        || o.optInt("submitStatus", 0) > 0;
                Assignment a = new Assignment();
                a.courseId = "unipus_" + c.instanceId;
                a.classId = c.instanceId;
                a.courseName = c.courseName;
                a.cover = c.cover;
                a.name = Parse.oneLine(name);
                a.workId = wid;
                a.deadlineMs = dl;
                a.startMs = firstEpoch(o, new String[]{"startTime", "start_time", "startDate"});
                a.url = "https://ucloud.unipus.cn/";
                a.detail = "U校园任务（课程：" + c.courseName + "）\n请前往 U校园 App 或网页版完成。";
                boolean expired = dl < System.currentTimeMillis();
                a.status = done ? "U校园·已交" : (expired ? "U校园·已过期" : "U校园·未交");
                out.add(a);
            }
        }
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object child = o.opt(k);
            if (child instanceof JSONObject || child instanceof JSONArray) {
                scanNode(c, child, out, seenIds, depth + 1);
            }
        }
    }

    private static long firstEpoch(JSONObject o, String[] keys) {
        for (String k : keys) {
            if (!o.has(k) || o.isNull(k)) {
                continue;
            }
            long ms = toEpochMs(o.opt(k));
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

    private static String optStr(JSONObject o, String k) {
        if (o == null || !o.has(k) || o.isNull(k)) {
            return "";
        }
        Object v = o.opt(k);
        if (v == null) {
            return "";
        }
        String s = String.valueOf(v).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && v.trim().length() > 0) {
                return v.trim();
            }
        }
        return "";
    }
}