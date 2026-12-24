package com.lzu.cxhw;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 完成记录与「记忆」：连续天数、提前多久、给大模型当上下文、给小组件写一句话。 */
public final class Stats {

    public static final int MAX_KEEP = 200;

    private Stats() {
    }

    public static class One {
        public String key = "";
        public String name = "";
        public String course = "";
        public long deadline = 0L;
        public long doneAt = 0L;
        public long earlyMs = 0L;
        public boolean independent = true;
        public boolean related = true;
        public String img = "";
        public String note = "";
    }

    public static List<One> all(Prefs p) {
        ArrayList<One> out = new ArrayList<One>();
        try {
            String s = p.doneLog == null || p.doneLog.trim().length() == 0 ? "[]" : p.doneLog;
            JSONArray arr = new JSONArray(s);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                One one = new One();
                one.key = o.optString("k", "");
                one.name = o.optString("n", "");
                one.course = o.optString("c", "");
                one.deadline = o.optLong("dl", 0L);
                one.doneAt = o.optLong("t", 0L);
                one.earlyMs = o.optLong("e", 0L);
                one.independent = o.optBoolean("i", true);
                one.related = o.optBoolean("r", true);
                one.img = o.optString("img", "");
                one.note = o.optString("note", "");
                out.add(one);
            }
        } catch (Exception e) {
            Logx.w("stats parse failed: " + e);
        }
        return out;
    }

    /** 判断某条作业是否已经记入完成历史（避免重复记分，也避免已证明作业下次同步又回来）。 */
    public static boolean hasKey(Prefs p, String key) {
        if (p == null || key == null || key.length() == 0) {
            return false;
        }
        for (One o : all(p)) {
            if (key.equals(o.key) && o.related) {
                return true;
            }
        }
        return false;
    }

    /** 记一条「已写完」。earlyMs = 截止 - 完成时间（正数=提前完成）。 */
    public static void record(Prefs p, String key, String name, String course, long deadlineMs, boolean independent, boolean related) {
        record(p, key, name, course, deadlineMs, independent, related, null, null);
    }

    /** 带照片与 AI 评价的版本（历史作业页要用）。 */
    public static void record(Prefs p, String key, String name, String course, long deadlineMs,
                              boolean independent, boolean related, String img, String note) {
        try {
            JSONArray arr = new JSONArray(p.doneLog == null || p.doneLog.trim().length() == 0 ? "[]" : p.doneLog);
            // 同一条作业只记一次（重新提交证明时覆盖旧记录）
            JSONArray next = new JSONArray();
            boolean replaced = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                if (key != null && key.length() > 0 && key.equals(o.optString("k", ""))) {
                    next.put(item(key, name, course, deadlineMs, independent, related, img, note));
                    replaced = true;
                } else {
                    next.put(o);
                }
            }
            if (!replaced) {
                next.put(item(key, name, course, deadlineMs, independent, related, img, note));
            }
            while (next.length() > MAX_KEEP) {
                JSONArray trimmed = new JSONArray();
                for (int i = 1; i < next.length(); i++) {
                    trimmed.put(next.opt(i));
                }
                next = trimmed;
            }
            p.doneLog = next.toString();
            p.cheerLine = localCheer(p, 0L);
            p.save();
            Logx.i("stats record: " + name + " indep=" + independent + " related=" + related + " streak=" + streakDays(p));
        } catch (Exception e) {
            Logx.w("stats record failed: " + e);
        }
    }

    private static JSONObject item(String key, String name, String course, long deadlineMs, boolean independent, boolean related, String img, String note) {
        JSONObject o = new JSONObject();
        try {
            long now = System.currentTimeMillis();
            o.put("k", key == null ? "" : key);
            o.put("n", name == null ? "" : name);
            o.put("c", course == null ? "" : course);
            o.put("dl", deadlineMs);
            o.put("t", now);
            o.put("e", deadlineMs > 0L ? Math.max(0L, deadlineMs - now) : 0L);
            o.put("i", independent);
            o.put("r", related);
            o.put("img", img == null ? "" : img);
            o.put("note", note == null ? "" : note);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** 连续完成自然日数：从今天往前数，今天没完成就从昨天开始数。 */
    public static int streakDays(Prefs p) {
        List<One> list = all(p);
        Set<String> days = new HashSet<String>();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        for (One o : list) {
            if (o.doneAt > 0L && o.related) {
                days.add(f.format(new Date(o.doneAt)));
            }
        }
        if (days.isEmpty()) {
            return 0;
        }
        long day = 24L * 3600 * 1000;
        long now = System.currentTimeMillis();
        String today = f.format(new Date(now));
        String start = days.contains(today) ? today : f.format(new Date(now - day));
        if (!days.contains(start)) {
            return 0;
        }
        int n = 0;
        long t = now;
        if (!days.contains(today)) {
            t = now - day;
        }
        while (true) {
            String d = f.format(new Date(t));
            if (!days.contains(d)) {
                break;
            }
            n++;
            t -= day;
            if (n > 400) {
                break;
            }
        }
        return n;
    }

    public static int totalDone(Prefs p) {
        int n = 0;
        for (One o : all(p)) {
            if (o.related) {
                n++;
            }
        }
        return n;
    }

    /** 平均提前多少小时完成（只算按时/提前的那些）。 */
    public static double avgEarlyHours(Prefs p) {
        double sum = 0;
        int n = 0;
        for (One o : all(p)) {
            if (o.related && o.earlyMs > 0) {
                sum += o.earlyMs / 3600000.0;
                n++;
            }
        }
        return n == 0 ? 0 : sum / n;
    }

    /** 给大模型的一句话上下文。 */
    public static String context(Prefs p) {
        int streak = streakDays(p);
        int total = totalDone(p);
        double early = avgEarlyHours(p);
        if (total == 0) {
            return "这个用户还没有完成记录。";
        }
        return "这个用户已经完成 " + total + " 条作业，连续完成 " + streak + " 天，平均提前 "
                + String.format(Locale.US, "%.1f", early) + " 小时交。";
    }

    /** 小组件右半边/首页用的鼓励或催促（本地规则，不耗 token）。 */
    public static String localCheer(Prefs p, long nearestDeadlineMs) {
        int streak = streakDays(p);
        int total = totalDone(p);
        long now = System.currentTimeMillis();
        String due = nearestDeadlineMs > 0L ? Parse.countdown(nearestDeadlineMs) : "";
        if (nearestDeadlineMs > 0L && nearestDeadlineMs - now <= 24L * 3600 * 1000) {
            return "最近一条" + due + "，先把它收掉再刷手机。";
        }
        if (streak >= 7) {
            return "连续 " + streak + " 天完成作业，别在今天就断。";
        }
        if (streak >= 2) {
            return "已经连续 " + streak + " 天完成，今天再写一条就接上了。";
        }
        if (total > 0) {
            return "已经写完 " + total + " 条，接着来，别让记录归零。";
        }
        if (nearestDeadlineMs > 0L) {
            return "今天先写一条，" + due + "的那条还等着你。";
        }
        return "今天写一条，连续记录就开始了。";
    }

    public static String cheerText(Prefs p, long nearestDeadlineMs) {
        String cached = p.cheerLine == null ? "" : p.cheerLine.trim();
        if (cached.length() > 0 && cached.length() <= 80) {
            return cached;
        }
        return localCheer(p, nearestDeadlineMs);
    }
    /** 连续「提前完成」的次数（从最近一条往前数）。 */
    public static int earlyStreak(Prefs p) {
        List<One> list = all(p);
        java.util.Collections.sort(list, new java.util.Comparator<One>() {
            @Override
            public int compare(One a, One b) {
                return Long.compare(b.doneAt, a.doneAt);
            }
        });
        int n = 0;
        for (One o : list) {
            if (o.related && o.earlyMs > 0L) {
                n++;
            } else {
                break;
            }
        }
        return n;
    }

    /** 总体评级：交得越多、提前越多、连续越久，评级越高。 */
    public static String grade(Prefs p) {
        int total = totalDone(p);
        if (total == 0) {
            return "D";
        }
        double early = avgEarlyHours(p);
        int streak = streakDays(p);
        double score = total * 8.0 + early * 3.0 + streak * 4.0;
        if (score >= 160) {
            return "A";
        }
        if (score >= 90) {
            return "B";
        }
        if (score >= 40) {
            return "C";
        }
        return "D";
    }

    /** 历史页顶部的一句话总结。 */
    public static String gradeLine(Prefs p) {
        int total = totalDone(p);
        if (total == 0) {
            return "还没有完成记录。写完第一条作业、拍照证明之后，这里会开始有账。";
        }
        int streak = streakDays(p);
        double early = avgEarlyHours(p);
        return "已完成 " + total + " 条 · 平均提前 " + String.format(Locale.US, "%.1f", early)
                + " 小时 · 连续完成 " + streak + " 天";
    }
}