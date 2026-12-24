package com.lzu.cxhw;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 51外语课堂（ketang.51learning.com.cn）试水客户端：
 *  结合 WebView 登录时嗅探到的接口 URL 与 JSON 响应，重放 GET 请求并递归提取带截止时间的作业条目。
 */
public final class Ketang51Client {

    public static final String BASE = "https://ketang.51learning.com.cn";

    private final String cookie;
    private final String sniffJson;

    public boolean authExpired = false;
    public int courseCount = 0;
    public final Set<String> fetchedCourseIds = new HashSet<String>();

    public Ketang51Client(String cookie, String sniffJson) {
        this.cookie = cookie == null ? "" : cookie.trim();
        this.sniffJson = sniffJson == null || sniffJson.trim().length() == 0 ? "[]" : sniffJson.trim();
    }

    public List<Assignment> fetchAll(Prefs p, Flow.Progress cb) {
        List<Assignment> out = new ArrayList<Assignment>();
        if (cb != null) {
            cb.step("51外语课堂：解析嗅探作业数据…", 92);
        }
        JSONArray arr;
        try {
            arr = new JSONArray(sniffJson);
        } catch (Exception e) {
            return out;
        }
        if (arr.length() == 0) {
            return out;
        }

        Set<String> seenIds = new HashSet<String>();
        Set<String> retriedUrls = new HashSet<String>();
        StringBuilder rawSummary = new StringBuilder();
        Map<String, String> hdrs = new HashMap<String, String>();
        hdrs.put("Origin", BASE);

        for (int i = 0; i < arr.length(); i++) {
            JSONObject cap = arr.optJSONObject(i);
            if (cap == null) {
                continue;
            }
            String u = cap.optString("url", "");
            if (u.startsWith("/")) {
                u = BASE + u;
            }
            String method = cap.optString("method", "GET").toUpperCase(Locale.US);
            String reqBody = cap.optString("reqBody", "");
            String body = cap.optString("body", "");

            if ("GET".equals(method) && u.startsWith("http") && !retriedUrls.contains(u) && looksInterestingUrl(u)) {
                retriedUrls.add(u);
                Http.Resp live = Http.getWithHeaders(u, cookie, BASE + "/", hdrs);
                Logx.i("51 live[" + u + "]: " + live.brief());
                if (live.code == 401 || live.code == 403) {
                    authExpired = true;
                } else if (live.ok() && (live.body.trim().startsWith("{") || live.body.trim().startsWith("["))) {
                    body = live.body;
                }
            } else if ("POST".equals(method) && u.startsWith("http") && !retriedUrls.contains("POST|" + u) && looksInterestingUrl(u)) {
                retriedUrls.add("POST|" + u);
                Http.Resp live = Http.postFormWithHeaders(u, cookie, BASE + "/", reqBody, hdrs);
                Logx.i("51 live POST[" + u + "]: " + live.brief());
                if (live.code == 401 || live.code == 403) {
                    authExpired = true;
                } else if (live.ok() && (live.body.trim().startsWith("{") || live.body.trim().startsWith("["))) {
                    body = live.body;
                }
            }
            if (rawSummary.length() < 12000) {
                rawSummary.append("[").append(method).append("] ").append(u).append("\n")
                        .append(body.length() > 1500 ? body.substring(0, 1500) : body).append("\n---\n");
            }
            if (body.length() == 0) {
                continue;
            }
            try {
                String trimmed = body.trim();
                Object parsed = trimmed.startsWith("[") ? new JSONArray(trimmed) : new JSONObject(trimmed);
                scanJson(parsed, out, seenIds, 0);
            } catch (Exception ignored) {
            }
        }

        if (rawSummary.length() > 0) {
            Logx.raw("51_sniff", rawSummary.toString());
        }
        for (Assignment a : out) {
            fetchedCourseIds.add(a.courseId);
        }
        courseCount = fetchedCourseIds.size();
        Logx.i("51 fetchAll total: " + out.size());
        return out;
    }

    private static boolean looksInterestingUrl(String u) {
        String l = u.toLowerCase(Locale.US);
        return l.contains("homework") || l.contains("task") || l.contains("work")
                || l.contains("assign") || l.contains("exam") || l.contains("quiz")
                || l.contains("course") || l.contains("student");
    }

    private void scanJson(Object node, List<Assignment> out, Set<String> seenIds, int depth) {
        if (node == null || depth > 9) {
            return;
        }
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                scanJson(a.opt(i), out, seenIds, depth + 1);
            }
            return;
        }
        if (!(node instanceof JSONObject)) {
            return;
        }
        JSONObject o = (JSONObject) node;
        long dl = firstEpoch(o, new String[]{
                "deadline", "endTime", "end_time", "dueTime", "dueDate",
                "cutoffTime", "submitEndTime", "expireTime", "finishTime", "end"
        });
        String title = firstNonEmpty(
                o.optString("homeworkName", ""),
                o.optString("taskName", ""),
                o.optString("workName", ""),
                o.optString("title", ""),
                o.optString("name", "")
        );
        if (dl > 1_500_000_000_000L && title.length() > 0) {
            String course = firstNonEmpty(
                    o.optString("courseName", ""),
                    o.optString("className", ""),
                    o.optString("subject", ""),
                    "51外语课堂"
            );
            String cid = firstNonEmpty(optStr(o, "courseId"), optStr(o, "classId"), Integer.toHexString(course.hashCode()));
            String tid = firstNonEmpty(optStr(o, "homeworkId"), optStr(o, "taskId"), optStr(o, "workId"), optStr(o, "id"));
            if (tid.length() == 0) {
                tid = Integer.toHexString((cid + "|" + title + "|" + dl).hashCode());
            }
            String wid = "51_" + tid;
            if (!seenIds.contains(wid)) {
                seenIds.add(wid);
                boolean done = o.optBoolean("finished", false)
                        || o.optBoolean("isFinish", false)
                        || o.optBoolean("completed", false)
                        || o.optBoolean("submitted", false)
                        || o.optInt("submitStatus", 0) > 0;
                Assignment a = new Assignment();
                a.courseId = "51_" + cid;
                a.classId = cid;
                a.courseName = Parse.oneLine(course);
                a.name = Parse.oneLine(title);
                a.workId = wid;
                a.deadlineMs = dl;
                a.url = BASE + "/index-kt.html";
                a.detail = "51外语课堂作业（课程：" + a.courseName + "）\n请前往 51外语课堂完成提交。";
                boolean expired = dl < System.currentTimeMillis();
                a.status = done ? "51课堂·已交" : (expired ? "51课堂·已过期" : "51课堂·未交");
                out.add(a);
            }
        }
        Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object child = o.opt(k);
            if (child instanceof JSONObject || child instanceof JSONArray) {
                scanJson(child, out, seenIds, depth + 1);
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