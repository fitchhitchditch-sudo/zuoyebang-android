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
 * 中国大学 MOOC（www.icourse163.org）只读客户端：
 *  1) POST /web/j/learnerCourseRpcBean.getMyLearnedCoursePanelList.rpc?csrfKey=NTESSTUDYSI
 *  2) POST /web/j/courseBean.getLastLearnedMocTermDto.rpc?csrfKey=NTESSTUDYSI
 */
public final class MoocClient {

    private static final String BASE = "https://www.icourse163.org";

    private final String cookie;
    private final String csrfKey;

    public boolean gentle = true;
    public boolean authExpired = false;
    public int courseCount = 0;
    public final Set<String> fetchedCourseIds = new HashSet<String>();

    public MoocClient(String cookie) {
        this.cookie = cookie == null ? "" : cookie.trim();
        String k = cookieValue(this.cookie, "NTESSTUDYSI");
        this.csrfKey = k == null ? "" : k;
    }

    /** 真校验登录态：匿名访客只有 NTESSTUDYSI；已登录会有 STUDY_SESS / STUDY_INFO 或 memberBean 返回非空。 */
    public static boolean checkLoggedIn(String cookie) {
        try {
            if (cookie == null || cookie.length() == 0) {
                return false;
            }
            if (cookie.contains("STUDY_SESS=") || cookie.contains("STUDY_INFO=") || cookie.contains("EDU_SESS=")) {
                return true;
            }
            String k = cookieValue(cookie, "NTESSTUDYSI");
            if (k == null || k.length() == 0) {
                return false;
            }
            Map<String, String> h = new HashMap<String, String>();
            h.put("Origin", BASE);
            h.put("edu-script-token", k);
            String url = BASE + "/web/j/memberBean.getMocMember.rpc?csrfKey=" + k;
            Http.Resp r = Http.postFormWithHeaders(url, cookie, BASE + "/", "csrfKey=" + k, h);
            Logx.i("mooc member check: " + r.brief());
            Logx.raw("mooc_member_check", r.body);
            if (r.code == 200 && r.body != null && r.body.trim().startsWith("{")) {
                JSONObject o = new JSONObject(r.body);
                if (o.optInt("code", -1) == 0) {
                    Object res = o.opt("result");
                    if (res != null && res != JSONObject.NULL && String.valueOf(res).length() > 2) {
                        return true;
                    }
                }
            }
            // 备选校验：课程列表接口只有 result.result 非空才算真登录（未登录时 result.result 为 null）
            String url2 = BASE + "/web/j/learnerCourseRpcBean.getMyLearnedCoursePanelList.rpc?csrfKey=" + k;
            Http.Resp r2 = Http.postFormWithHeaders(url2, cookie, BASE + "/", "type=30&p=1&psize=5&courseType=1", h);
            Logx.i("mooc courses check: " + r2.brief());
            if (r2.code == 200 && r2.body != null && r2.body.trim().startsWith("{")) {
                JSONObject o2 = new JSONObject(r2.body);
                JSONObject resObj = o2.optJSONObject("result");
                if (o2.optInt("code", -1) == 0 && resObj != null && !resObj.isNull("result")) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            Logx.w("mooc member check err: " + e);
            return false;
        }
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

    private Map<String, String> rpcHeaders() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("Origin", BASE);
        h.put("edu-script-token", csrfKey);
        return h;
    }

    private void pace() {
        long base = gentle ? 650L : 280L;
        long jitter = (long) (Math.random() * (gentle ? 350 : 120));
        try {
            Thread.sleep(base + jitter);
        } catch (InterruptedException ignored) {
        }
    }

    private static final class Course {
        String termId = "";
        String courseId = "";
        String name = "";
        String cover = "";
    }

    public List<Assignment> fetchAll(Prefs p, Flow.Progress cb) {
        List<Assignment> out = new ArrayList<Assignment>();
        if (cookie.length() == 0 || csrfKey.length() == 0) {
            return out;
        }
        if (cb != null) {
            cb.step("中国大学MOOC：拉取课程列表…", 78);
        }
        String url = BASE + "/web/j/learnerCourseRpcBean.getMyLearnedCoursePanelList.rpc?csrfKey=" + csrfKey;
        Http.Resp r = Http.postFormWithHeaders(url, cookie, BASE + "/",
                "type=30&p=1&psize=20&courseType=1", rpcHeaders());
        Logx.i("mooc courses: " + r.brief());
        Logx.raw("mooc_courses", r.body);
        if (r.code == 401 || r.code == 403) {
            authExpired = true;
            return out;
        }
        if (!r.ok()) {
            return out;
        }
        List<Course> courses = parseCourses(r.body);
        courseCount = courses.size();
        Logx.i("mooc course count: " + courses.size());
        if (courses.isEmpty()) {
            return out;
        }

        Set<String> seenIds = new HashSet<String>();
        int idx = 0;
        for (Course c : courses) {
            idx++;
            if (cb != null) {
                cb.step("慕课 " + idx + "/" + courses.size() + "：" + c.name,
                        78 + idx * 8 / Math.max(1, courses.size()));
            }
            if (fetchTerm(c, out, seenIds)) {
                fetchedCourseIds.add("mooc_" + c.termId);
            }
            pace();
        }
        Logx.i("mooc fetchAll total: " + out.size() + " courses=" + fetchedCourseIds.size() + "/" + courses.size());
        return out;
    }

    private List<Course> parseCourses(String body) {
        List<Course> out = new ArrayList<Course>();
        try {
            JSONObject root = new JSONObject(body);
            int code = root.optInt("code", 0);
            if (code == -1001 || code == -1003 || code == 401 || code == 403) {
                authExpired = true;
                return out;
            }
            Object resObj = root.opt("result");
            if (resObj == null || !(resObj instanceof JSONObject)) {
                return out;
            }
            JSONObject res = (JSONObject) resObj;
            JSONArray arr = res.optJSONArray("result");
            if (arr == null) {
                arr = res.optJSONArray("list");
            }
            if (arr == null) {
                arr = res.optJSONArray("termPanelDtos");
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
                c.termId = firstNonEmpty(optId(it, "termId"), optId(it, "id"));
                c.courseId = optId(it, "courseId");
                c.name = firstNonEmpty(it.optString("name", ""), it.optString("courseName", ""));
                c.cover = firstNonEmpty(it.optString("photoUrl", ""), it.optString("bigPhotoUrl", ""), it.optString("imgUrl", ""));
                if (c.cover.startsWith("//")) {
                    c.cover = "https:" + c.cover;
                } else if (c.cover.startsWith("http://")) {
                    c.cover = "https://" + c.cover.substring(7);
                }
                if (c.termId.length() > 0) {
                    if (c.name.length() == 0) {
                        c.name = "中国大学MOOC";
                    }
                    out.add(c);
                }
            }
        } catch (Exception e) {
            Logx.w("mooc parseCourses failed: " + e);
        }
        return out;
    }

    private boolean fetchTerm(Course c, List<Assignment> out, Set<String> seenIds) {
        String url = BASE + "/web/j/courseBean.getLastLearnedMocTermDto.rpc?csrfKey=" + csrfKey;
        Http.Resp r = Http.postFormWithHeaders(url, cookie, BASE + "/learn/tid-" + c.termId,
                "termId=" + c.termId, rpcHeaders());
        Logx.i("mooc term[" + c.name + "]: " + r.brief());
        Logx.raw("mooc_term_" + c.termId, r.body);
        if (r.code == 401 || r.code == 403) {
            authExpired = true;
            return false;
        }
        if (!r.ok()) {
            return false;
        }
        try {
            JSONObject root = new JSONObject(r.body);
            int code = root.optInt("code", 0);
            if (code == -1001 || code == -1003 || code == 401 || code == 403) {
                authExpired = true;
                return false;
            }
            JSONObject res = root.optJSONObject("result");
            if (res == null) {
                return false;
            }
            JSONObject termDto = res.optJSONObject("mocTermDto");
            if (termDto == null) {
                termDto = res;
            }
            scanTermObject(c, termDto, out, seenIds, 0);
            return true;
        } catch (Exception e) {
            Logx.w("mooc parseTerm[" + c.name + "]: " + e);
            return false;
        }
    }

    private void scanTermObject(Course c, Object node, List<Assignment> out, Set<String> seenIds, int depth) {
        if (node == null || depth > 8) {
            return;
        }
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                scanTermObject(c, arr.opt(i), out, seenIds, depth + 1);
            }
            return;
        }
        if (!(node instanceof JSONObject)) {
            return;
        }
        JSONObject o = (JSONObject) node;
        // 提取带截止时间的测验 / 作业 / 考试节点
        long dl = extractDeadline(o);
        String name = firstNonEmpty(o.optString("name", ""), o.optString("title", ""));
        int contentType = o.optInt("contentType", -1);
        boolean looksTask = (contentType == 2 || contentType == 3 || contentType == 4 || contentType == 5)
                || o.has("testDeadline") || o.has("submitEndTime") || o.has("evaluateEnd")
                || o.has("homeworkId") || o.has("quizId");
        if (dl > 0 && name.length() > 0 && looksTask) {
            String rawId = firstNonEmpty(optId(o, "id"), optId(o, "contentId"), optId(o, "homeworkId"), optId(o, "quizId"));
            if (rawId.length() == 0) {
                rawId = Integer.toHexString((c.termId + "|" + name + "|" + dl).hashCode());
            }
            String wid = "mooc_" + rawId;
            if (!seenIds.contains(wid)) {
                seenIds.add(wid);
                boolean done = o.optBoolean("finished", false)
                        || o.optBoolean("submitted", false)
                        || o.optInt("submitStatus", 0) > 0
                        || o.optInt("userStatus", 0) >= 2
                        || o.optLong("submitTime", 0L) > 0L;
                Assignment a = new Assignment();
                a.courseId = "mooc_" + c.termId;
                a.classId = c.termId;
                a.courseName = c.name;
                a.cover = c.cover;
                a.name = Parse.oneLine(name);
                a.workId = wid;
                a.deadlineMs = dl;
                a.startMs = firstEpoch(o, new String[]{"releaseTime", "startTime", "testStartTime"});
                a.url = BASE + "/learn/tid-" + c.termId;
                a.detail = "中国大学MOOC 任务（课程：" + c.name + "）\n请前往中国大学MOOC App 或网页版完成作答。";
                boolean expired = dl < System.currentTimeMillis();
                a.status = done ? "慕课·已交" : (expired ? "慕课·已过期" : "慕课·未交");
                out.add(a);
            }
        }
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object child = o.opt(k);
            if (child instanceof JSONObject || child instanceof JSONArray) {
                scanTermObject(c, child, out, seenIds, depth + 1);
            }
        }
    }

    private static long extractDeadline(JSONObject o) {
        return firstEpoch(o, new String[]{"deadline", "testDeadline", "submitEndTime", "endTime", "evaluateEnd", "closeTime"});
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

    private static String optId(JSONObject o, String k) {
        if (o == null || !o.has(k) || o.isNull(k)) {
            return "";
        }
        Object v = o.opt(k);
        if (v == null) {
            return "";
        }
        String s = String.valueOf(v).trim();
        return ("null".equalsIgnoreCase(s) || "0".equals(s)) ? "" : s;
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