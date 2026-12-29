package com.lzu.cxhw;

import org.json.JSONObject;

public class Assignment {
    public String key = "";
    public String courseName = "";
    public String courseId = "";
    public String classId = "";
    public String personId = "";
    public String workId = "";
    public String name = "";
    public long startMs = 0L;
    public long deadlineMs = 0L;
    public String status = "";
    /** 作业正文（详情页抽出来的文本），可能为空 */
    public String detail = "";
    /** 大模型摘要（若有） */
    public String summary = "";
    public String url = "";
    /** 课程封面图 URL（从课程列表带过来的，可能为空） */
    public String cover = "";
    public long eventId;
    public long plannedMs;
    private String calendarTitle = "";

    /** 旧版只存了日历短标题，部分记录的课程和作业编号只在 key 中。 */
    static Assignment fromRecord(String key, JSONObject record) {
        Assignment a = new Assignment();
        a.key = key;
        a.calendarTitle = record.optString("t", "");
        a.name = record.optString("name", "").trim();
        a.courseName = record.optString("course", "");
        a.status = record.optString("status", "");
        a.cover = record.optString("cover", "");
        a.deadlineMs = record.optLong("dl", 0L);
        a.eventId = record.optLong("eid", 0L);
        a.plannedMs = record.optLong("pw", 0L);
        int split = key.indexOf('|');
        a.courseId = record.optString("cid", split < 0 ? "" : key.substring(0, split));
        a.workId = record.optString("wid", split < 0 ? "" : key.substring(split + 1));
        return a;
    }

    String displayName() {
        return name == null || name.trim().isEmpty() ? calendarTitle : name;
    }

    public boolean isSubmitted() {
        String s = Parse.oneLine(status);
        if (s.length() == 0) {
            return false;
        }
        if (Parse.containsAny(s, "未交", "未提交", "未完成", "重做", "打回", "退回", "驳回",
                "未通过", "不通过", "未合格", "不合格", "重新提交", "补交中", "待提交")) {
            return false;
        }
        if (Parse.containsAny(s, "已交", "已提交", "已完成", "已作答", "已交卷", "待批阅", "已批阅",
                "待老师批阅", "待批改", "已批改", "已批", "已阅", "已评分", "待互评", "互评中", "已评", "合格", "通过", "已得分")) {
            return true;
        }
        return s.matches("^(?:分数\\s*[:：]?\\s*)?\\d+(?:\\.\\d+)?\\s*分?$");
    }

    public boolean isExpired() {
        return Parse.containsAny(Parse.oneLine(status), "已过期", "已截止", "已结束");
    }

    public boolean done() {
        return isSubmitted() || isExpired();
    }

    public String titlePart() {
        String n = Parse.oneLine(name);
        if (n.length() == 0) {
            n = "作业";
        }
        if (n.length() > 30) {
            n = n.substring(0, 30) + "…";
        }
        return n;
    }
}
