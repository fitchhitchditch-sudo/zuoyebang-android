package com.lzu.cxhw;

import java.util.ArrayList;
import java.util.List;

public class Course {
    public String name = "";
    public String courseId = "";
    public String classId = "";
    public String personId = "";
    public String cpi = "";
    /** 课程主页 URL（抓到就填，后续抓作业用） */
    public String url = "";
    /** 课程中间页里的签名三件套 */
    public String enc = "";
    public String workEnc = "";
    public String openc = "";
    /** 课程封面图 URL（课程列表卡片里的 img，可能为空） */
    public String cover = "";

    @Override
    public String toString() {
        return name + " (c=" + courseId + ", cl=" + classId + ")";
    }

    public boolean usable() {
        return courseId.length() > 0 && (classId.length() > 0 || url.length() > 0);
    }

    public static List<Course> dedupe(List<Course> in) {
        List<Course> out = new ArrayList<Course>();
        for (Course c : in) {
            int at = -1;
            for (int i = 0; i < out.size(); i++) {
                Course o = out.get(i);
                if (c.courseId.length() > 0 && c.courseId.equals(o.courseId)) {
                    at = i;
                    break;
                }
            }
            if (at < 0) {
                out.add(c);
            } else {
                Course o = out.get(at);
                if (o.name.length() == 0 && c.name.length() > 0) {
                    out.set(at, c);
                }
            }
        }
        return out;
    }
}
