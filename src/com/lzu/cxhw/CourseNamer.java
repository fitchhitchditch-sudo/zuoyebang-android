package com.lzu.cxhw;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 课程名识别：把页面上的候选文字（可能是课程名、老师名、通知横幅）交给大模型判断，
 * 结果缓存在 Prefs.courseMap 里（原始文字 -> 真课程名；空串表示"不是课程名"），
 * 这样同一次文字只问一次模型，之后同步直接走缓存。
 */
public final class CourseNamer {

    private CourseNamer() {
    }

    public static Map<String, String> cache(Prefs p) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        try {
            JSONObject o = new JSONObject(p.courseMap == null || p.courseMap.length() == 0 ? "{}" : p.courseMap);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                m.put(k, o.optString(k, ""));
            }
        } catch (Exception e) {
            Logx.w("course map parse: " + e);
        }
        return m;
    }

    private static void store(Prefs p, Map<String, String> m) {
        try {
            JSONObject o = new JSONObject();
            for (Map.Entry<String, String> e : m.entrySet()) {
                o.put(e.getKey(), e.getValue() == null ? "" : e.getValue());
            }
            p.courseMap = o.toString();
        } catch (Exception e) {
            Logx.w("course map store: " + e);
        }
    }

    /**
     * 把课程名和作业的科目名都过一遍「大模型识别 + 本地缓存」。
     * 失败（没网/没 key/模型乱答）就保持原样，不影响同步。
     */
    public static void refine(Prefs p, List<Course> courses, List<Assignment> as) {
        if (!p.llmEnabled) {
            return;
        }
        Map<String, String> cache = cache(p);

        // 1) 收集候选：课程列表里的名字 + 作业里的科目名（去重，保持顺序）
        List<String> cands = new ArrayList<String>();
        List<String> seen = new ArrayList<String>();
        List<Course> cs = courses == null ? new ArrayList<Course>() : courses;
        for (Course c : cs) {
            String n = c == null || c.name == null ? "" : c.name.trim();
            if (n.length() > 0 && !seen.contains(n)) {
                seen.add(n);
                cands.add(n);
            }
        }
        List<Assignment> list = as == null ? new ArrayList<Assignment>() : as;
        for (Assignment a : list) {
            String n = a == null || a.courseName == null ? "" : a.courseName.trim();
            if (n.length() > 0 && !seen.contains(n)) {
                seen.add(n);
                cands.add(n);
            }
        }
        if (cands.isEmpty()) {
            return;
        }

        // 2) 每组给几条作业名当线索（老师名 -> 真课名要靠它推）
        List<String> hints = new ArrayList<String>();
        for (String n : cands) {
            StringBuilder sb = new StringBuilder();
            int got = 0;
            for (Assignment a : list) {
                if (a == null || a.courseName == null || !n.equals(a.courseName.trim())) {
                    continue;
                }
                if (a.name != null && a.name.trim().length() > 0) {
                    if (sb.length() > 0) {
                        sb.append("、");
                    }
                    sb.append(a.name.trim());
                    got++;
                    if (got >= 6) {
                        break;
                    }
                }
            }
            hints.add(sb.toString());
        }

        // 3) 只问「缓存里没有 + 有作业线索」的：没有作业名就没法推断，问了也是白问；
        //    页面已经给出像课程名的文字（带括号/学科词）也不用再问。
        List<String> ask = new ArrayList<String>();
        List<String> askHints = new ArrayList<String>();
        for (int i = 0; i < cands.size(); i++) {
            String c = cands.get(i);
            if (cache.containsKey(c)) {
                continue;
            }
            String h = hints.get(i);
            if (h == null || h.trim().length() == 0) {
                continue;
            }
            if (ChaoxingClient.looksLikeCourse(c)) {
                continue;
            }
            ask.add(c);
            askHints.add(h);
        }
        if (!ask.isEmpty()) {
            Map<String, String> got = Summarizer.identifyCourses(p, ask, askHints);
            if (got != null && !got.isEmpty()) {
                cache.putAll(got);
                store(p, cache);
                Logx.i("course llm: asked " + ask.size() + " got " + got.size());
            } else {
                Logx.w("course llm: no answer, keep page names");
            }
        }

        // 4) 应用：非空映射才覆盖（映射为空 = 模型判定这不是课程名，保留原文字免得丢信息）
        for (Course c : cs) {
            if (c == null || c.name == null) {
                continue;
            }
            String hit = cache.get(c.name.trim());
            if (hit != null && hit.length() > 0) {
                c.name = hit;
            }
        }
        for (Assignment a : list) {
            if (a == null || a.courseName == null) {
                continue;
            }
            String hit = cache.get(a.courseName.trim());
            if (hit != null && hit.length() > 0) {
                a.courseName = hit;
            }
        }
    }
}
