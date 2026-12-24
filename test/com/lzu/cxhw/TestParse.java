package com.lzu.cxhw;

import java.util.ArrayList;
import java.util.List;

/**
 * 离线解析自测：不依赖手机，直接在桌面 JVM 上跑（android.jar 只用来编译/加载）。
 * 用真实截图里的通知格式 + 学习通详情页的两种时间格式做断言。
 */
public class TestParse {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] args) {
        t1_timeMillis();
        t2_firstTime();
        t3_notice_from_screenshot();
        t4_detail_without_year();
        t5_detail_with_year();
        t6_deadline_keyword();
        t7_build_title();
        t8_title_truncate();
        t9_extract_content();
        t10_strip_html();
        t11_notice_object();
        t12_notice_oneline();
        t13_checkrisk_no_recursion();
        t14_input_value();
        t15_course_names();
        t16_clean_detail();
        t17_dedupe();
        t18_description_clean();
        t19_cover_and_countdown();
        t20_merge_notice_dup();
        t21_course_and_profile();
        t22_junk_course_name();
        t23_banner_variant_and_env_noise();
        t24_course_map();
        t25_name_from_html();
        t26_key_obfuscated();
        t27_nag_schedule();
        t28_sync_identity();
        t29_partial_results();
        t30_reminders_and_edits();

        System.out.println();
        System.out.println("RESULT: pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static Assignment task(String course, String work, String name, String status) {
        Assignment a = new Assignment();
        a.courseName = course;
        a.workId = work;
        a.name = name;
        a.status = status;
        a.deadlineMs = 1800000000000L;
        return a;
    }

    private static void t28_sync_identity() {
        Assignment one = task("高等数学", "100", "练习 1", "已交");
        Assignment two = task("高等数学", "200", "练习 1", "未交");
        Assignment notice = task("高等数学", "uuid", "练习 10", "通知");
        check("same time different task ids", !ChaoxingClient.sameAssignment(one, two));
        check("notice title prefix collision", !ChaoxingClient.sameAssignment(one, notice));
        notice.name = "练习1";
        check("notice uuid and whitespace", ChaoxingClient.sameAssignment(one, notice));
        notice.courseName = "大学物理";
        check("different courses same time and name", !ChaoxingClient.sameAssignment(one, notice));
        notice.courseName = one.courseName;
        notice.deadlineMs += 86400000L;
        check("repeated title next week", !ChaoxingClient.sameAssignment(one, notice));
        one.courseId = "51";
        two.courseId = "52";
        two.workId = one.workId;
        check("work id reused across courses", !ChaoxingClient.sameAssignment(one, two));
        two.key = "manual:abc";
        two.courseId = one.courseId;
        check("manual is separate", !ChaoxingClient.sameAssignment(one, two));
        List<Assignment> all = new ArrayList<Assignment>();
        all.add(one);
        all.add(two);
        all.add(notice);
        ChaoxingClient.dedupeAssignments(all);
        check("three different assignments preserved", all.size() == 3);
    }

    private static void t29_partial_results() {
        Assignment a = task("物理", "9", "小测", "未交");
        a.courseId = "11";
        java.util.Set<String> covered = java.util.Collections.singleton("11");
        check("partial app response retains tasks", !CalendarSyncer.canPruneMissing(a, false, false, "app", covered));
        check("edited task retained", !CalendarSyncer.canPruneMissing(a, true, true, "app", covered));
        check("confirmed app removal", CalendarSyncer.canPruneMissing(a, false, true, "app", covered));
        check("web course covered", CalendarSyncer.canPruneMissing(a, false, true, "web", covered));
        a.courseId = "12";
        check("web other course retained", !CalendarSyncer.canPruneMissing(a, false, true, "web", covered));
        a.status = "通知";
        check("notice only retained", !CalendarSyncer.canPruneMissing(a, false, true, "app", covered));
        for (String s : new String[]{"未通过", "不合格", "已批阅，打回重做", "已交，需重新提交", "分数未公布"}) {
            a.status = s;
            check("still pending " + s, !a.isSubmitted());
        }
        for (String s : new String[]{"待批改", "已评", "分数：95.5", "100分"}) {
            a.status = s;
            check("submitted " + s, a.isSubmitted());
        }
    }

    private static void t30_reminders_and_edits() {
        String old = "作业：第一题\n截止：12月21日\n\n备注：\n抄题\n写步骤\n\n截图：demo.jpg\n\n" + CalendarSyncer.FOOTER;
        eq("legacy multiline notes", "抄题\n写步骤", CalendarSyncer.legacyNote(old));
        String edited = "科目：物理\n\n【备注】\n带尺子\n【要点】\n尺规作图\n\n" + CalendarSyncer.FOOTER;
        eq("note excludes content", "带尺子", CalendarSyncer.legacyNote(edited));
        eq("preserve summary once", "【要点】\n尺规作图\n", CalendarSyncer.keepBodyForTest(edited));
        check("plan and deadline use independent keys", !Nag.planKey("11|3").equals("11|3"));
        check("alarm never after deadline", Nag.nextAt(1000L, 12000L) == 12000L);
    }

    // ---- 1. Parse.timeMillis 各种格式 ----
    private static void t1_timeMillis() {
        eq("epoch 2026-12-14 10:10", "2026-12-14 10:10", fmt(Parse.timeMillis("2026-12-14 10:10")));
        eq("slash form", "2026-12-14 10:10", fmt(Parse.timeMillis("2026/12/14 10:10")));
        eq("cn form", "2026-12-14 10:10", fmt(Parse.timeMillis("2026年12月14日 10:10")));
        eq("with seconds", "2026-12-14 10:10", fmt(Parse.timeMillis("2026-12-14 10:10:59")));
        eq("13-digit epoch", "2026-12-14 10:10", fmt(Parse.timeMillis("1797214200000")));
        eq("10-digit epoch", "2026-12-14 10:10", fmt(Parse.timeMillis("1797214200")));
        eq("garbage -> null", "null", String.valueOf(Parse.timeMillis("没有时间")));
    }

    // ---- 2. 从长文本里找第一个时间 ----
    private static void t2_firstTime() {
        String s = "请于 12月14日 10:10 前提交，逾期不候";
        eq("firstTime in sentence", "2026-12-14 10:10", fmt(Parse.firstTime(s)));
        List<Long> all = Parse.allTimes("11月27日 10:10 开始，12月14日 10:10 结束", 5);
        eq("allTimes size", "2", String.valueOf(all.size()));
        if (all.size() >= 2) {
            eq("allTimes[1]", "2026-12-14 10:10", fmt(all.get(1)));
        }
        List<Long> mixed = Parse.allTimes("先 2026-11-27 10:10 再 12月14日 10:10", 5);
        eq("allTimes mixed size", "2", String.valueOf(mixed.size()));
    }

    // ---- 3. 用户截图的真实通知格式（课程通知里的作业） ----
    private static void t3_notice_from_screenshot() {
        String notice =
                "作业：《高等数学（同济版）B（1）》新建作业20261126115704\n" +
                "学习通知 11-27 10:10\n" +
                "课程名称：高等数学（同济版）B（1）\n" +
                "作业名称：新建作业20261126115704\n" +
                "开始时间：2026-11-27 10:10\n" +
                "结束时间：2026-12-14 10:10";
        Assignment a = new Assignment();
        a.name = "新建作业20261126115704";
        a.courseName = "高等数学（同济版）B（1）";
        boolean ok = ChaoxingClient.parseTimes(notice, a);
        eq("notice parsed", "true", String.valueOf(ok));
        eq("notice start", "2026-11-27 10:10", fmt(a.startMs));
        eq("notice deadline", "2026-12-14 10:10", fmt(a.deadlineMs));
    }

    // ---- 4. 详情页不带年份 ----
    private static void t4_detail_without_year() {
        String page = "作业详情\n作答时间: 11-27 10:10 至 12-14 10:10\n题量：5\n满分：100\n提交后可查看答案";
        Assignment a = new Assignment();
        boolean ok = ChaoxingClient.parseTimes(page, a);
        eq("detail(no year) parsed", "true", String.valueOf(ok));
        eq("detail(no year) start", "2026-11-27 10:10", fmt(a.startMs));
        eq("detail(no year) deadline", "2026-12-14 10:10", fmt(a.deadlineMs));
    }

    // ---- 5. 详情页带年份 ----
    private static void t5_detail_with_year() {
        String page = "作答时间：2026-11-27 10:10 至 2026-12-14 10:10";
        Assignment a = new Assignment();
        boolean ok = ChaoxingClient.parseTimes(page, a);
        eq("detail(year) parsed", "true", String.valueOf(ok));
        eq("detail(year) start", "2026-11-27 10:10", fmt(a.startMs));
        eq("detail(year) deadline", "2026-12-14 10:10", fmt(a.deadlineMs));
    }

    // ---- 6. 只有"截止时间/结束时间"关键词 ----
    private static void t6_deadline_keyword() {
        Assignment a = new Assignment();
        boolean ok = ChaoxingClient.parseTimes("本作业截止时间：2026-12-14 10:10", a);
        eq("keyword parsed", "true", String.valueOf(ok));
        eq("keyword deadline", "2026-12-14 10:10", fmt(a.deadlineMs));
        eq("keyword start stays 0", "0", String.valueOf(a.startMs));
    }

    // ---- 7. 日历标题短格式：科目-MM/dd-HH:mm（作业内容进备注） ----
    private static void t7_build_title() {
        Assignment a = new Assignment();
        a.courseName = "高等数学（同济版）B（1）";
        a.name = "新建作业20261126115704";
        a.deadlineMs = Parse.timeMillis("2026-12-14 10:10");
        String title = CalendarSyncer.buildTitle(a);
        eq("calendar title", "高等数学（同济版）B（1）-12/14-10:10", title);
        check("title has no homework name", !title.contains("新建作业"));
    }

    // ---- 8. 长作业名截断 ----
    private static void t8_title_truncate() {
        Assignment a = new Assignment();
        a.name = "第一章课后习题第一题到第十题请写在作业本上并拍照上传到学习通作业区里";
        check("titlePart needs truncation", a.name.length() > 30);
        String p = a.titlePart();
        eq("titlePart length", "31", String.valueOf(p.length()));
        eq("titlePart tail", "true", String.valueOf(p.endsWith("…")));
        // done() 判定
        Assignment b = new Assignment();
        b.status = "已提交";
        eq("done(已提交)", "true", String.valueOf(b.done()));
        b.status = "待批阅";
        eq("done(待批阅)", "true", String.valueOf(b.done()));
        b.status = "未交";
        eq("done(未交)", "false", String.valueOf(b.done()));
    }

    // ---- 9. 正文抽取 ----
    private static void t9_extract_content() {
        String html = "<html><body><div class='nav'>导航</div>"
                + "<div class=\"workContent\"><p>第一次作业：</p><p>1. 求极限 lim(x→0) sinx/x</p>"
                + "<p>2. 证明可导必连续</p></div><div>页脚</div></body></html>";
        String body = Parse.extractMainContent(html);
        check("extract content has 求极限", body.contains("求极限"));
        check("extract content drops nav", !body.contains("导航"));
    }

    // ---- 10. stripHtml / 实体 ----
    private static void t10_strip_html() {
        eq("strip tags", "A & B", Parse.stripHtml("<b>A</b> &amp; <i>B</i>").trim());
        check("nbsp decoded", Parse.stripHtml("x&nbsp;y").contains("x y"));
    }

    // ---- 11. 课程通知 → 作业对象（用户截图那条通知） ----
    private static void t11_notice_object() {
        String title = "作业：《高等数学（同济版）B（1）》新建作业20261126115704";
        String content = "<p>课程名称：高等数学（同济版）B（1）</p>"
                + "<p>作业名称：新建作业20261126115704</p>"
                + "<p>开始时间：2026-11-27 10:10</p>"
                + "<p>结束时间：2026-12-14 10:10</p>";
        Assignment a = ChaoxingClient.parseNotice(title, content);
        check("notice obj not null", a != null);
        if (a != null) {
            eq("notice obj course", "高等数学（同济版）B（1）", a.courseName);
            eq("notice obj name", "新建作业20261126115704", a.name);
            eq("notice obj start", "2026-11-27 10:10", fmt(a.startMs));
            eq("notice obj deadline", "2026-12-14 10:10", fmt(a.deadlineMs));
            eq("notice obj status", "通知", a.status);
            check("notice obj detail kept", a.detail.contains("结束时间"));
        }
        // 不是作业通知 → 丢弃
        Assignment b = ChaoxingClient.parseNotice("关于选修课调整的通知", "<p>本周四下午停课一次</p>");
        check("non-homework notice dropped", b == null);
        // 标题里没作业名时，从书名号后取
        Assignment c = ChaoxingClient.parseNotice("作业：《线性代数》第三章习题", "<p>截止时间：2026-12-01 22:00</p>");
        check("notice name from title", c != null && c.name.contains("第三章习题"));
    }

    // ---- 12. 真机回归：字段全挤在一行的通知，不能让一个字段把后面全吞掉 ----
    private static void t12_notice_oneline() {
        String title = "作业：《学》作业20261127";
        String content = "<p>课程名称：学 作业名称：作业20261127 开始时间：2026-11-27 20:05 结束时间：2026-11-27 20:10</p>";
        Assignment a = ChaoxingClient.parseNotice(title, content);
        check("oneline notice not null", a != null);
        if (a != null) {
            eq("oneline course", "学", a.courseName);
            eq("oneline name", "作业20261127", a.name);
            eq("oneline start", "2026-11-27 20:05", fmt(a.startMs));
            eq("oneline deadline", "2026-11-27 20:10", fmt(a.deadlineMs));
            String t = CalendarSyncer.buildTitle(a);
            eq("oneline title", "学-11/27-20:10", t);
        }
    }

    // ---- 13. 回归：checkRisk(Resp) 不能自己调自己（真机 StackOverflowError 的根因） ----
    private static void t13_checkrisk_no_recursion() {
        ChaoxingClient c = new ChaoxingClient("_uid=1; _tid=2");
        Http.Resp r = new Http.Resp();
        r.code = 200;
        r.url = "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata";
        r.body = "<html><body>正常页面，没有验证码</body></html>";
        c.checkRisk(r);
        check("checkRisk(Resp) does not self-recurse", !c.riskBlocked);
    }

    // ---- 14. inputValue 精确匹配 id（避免 workEnc / enc 互相误认） ----
    private static void t14_input_value() {
        String html = "<input id=\"workEnc\" value=\"W1\"><input id=\"enc\" value=\"E1\">"
                + "<input name=\"openc\" id=\"openc\" value='O1'>";
        eq("inputValue workEnc", "W1", ChaoxingClient.inputValue(html, "workEnc"));
        eq("inputValue enc", "E1", ChaoxingClient.inputValue(html, "enc"));
        eq("inputValue openc single quote", "O1", ChaoxingClient.inputValue(html, "openc"));
        eq("inputValue missing id", "", ChaoxingClient.inputValue(html, "nope"));
    }


    // ---- 15. 课程名解析：不允许出现「课程267396293」这种 id 名字 ----
    private static void t15_course_names() {
        String html = "<div class=\"course\"><a href=\"/visit/stucoursemiddle?courseid=1&clazzid=2&cpi=3\">"
                + "<span class=\"course-name\" title=\"高等数学（同济版）B（1）\">高等数学</span></a></div>"
                + "<div class=\"course\"><a href=\"/visit/stucoursemiddle?courseid=9&clazzid=8&cpi=7\">"
                + "<span title='有机化学' class=\"course-name\"></span></a></div>";
        List<Course> cs = ChaoxingClient.parseCourses(html);
        eq("parseCourses size", "2", String.valueOf(cs.size()));
        if (cs.size() == 2) {
            eq("course name title-after", "高等数学（同济版）B（1）", cs.get(0).name);
            eq("course name title-before/single-quote", "有机化学", cs.get(1).name);
        }
        eq("cleanCourseName id-like", "", ChaoxingClient.cleanCourseName("课程267396293"));
        eq("cleanCourseName digits", "", ChaoxingClient.cleanCourseName("266210913"));
        eq("cleanCourseName keeps chinese", "有机化学", ChaoxingClient.cleanCourseName("有机化学"));

        Assignment a = new Assignment();
        a.deadlineMs = Parse.timeMillis("2026-11-30 18:10");
        a.courseName = "课程267396293";
        eq("courseName fallback no digits", "学习通", CalendarSyncer.courseName(a));
        check("title not id-like", !CalendarSyncer.buildTitle(a).contains("267396293"));
        eq("title fallback", "学习通-11/30-18:10", CalendarSyncer.buildTitle(a));
    }

    // ---- 16. 作业原文去噪 ----
    private static void t16_clean_detail() {
        String raw = "第九章二烯烃+周环反应作业\n提示\n知道了\n完成第 1 题（简答题）\n暂时保存\n提交\n"
                + "预览网页\n举报\n此附件仅支持打开 0 次，不能再次打开\n完成第 1 题（简答题）";
        String clean = Parse.cleanDetailText(raw);
        check("clean keeps body", clean.contains("第九章二烯烃"));
        check("clean keeps question", clean.contains("完成第 1 题"));
        check("clean drops 知道了", !clean.contains("知道了"));
        check("clean drops 提交", !clean.contains("提交"));
        check("clean drops 举报", !clean.contains("举报"));
        check("clean drops attachment noise", !clean.contains("此附件仅支持打开"));
        check("clean dedupes lines", clean.indexOf("完成第 1 题") == clean.lastIndexOf("完成第 1 题"));
    }

    // ---- 17. 同名/同 workId 去重，留信息更全的那条 ----
    private static void t17_dedupe() {
        Assignment a1 = new Assignment();
        a1.workId = "58746774";
        a1.name = "第九章二烯烃+周环反应作业";
        a1.deadlineMs = Parse.timeMillis("2026-11-30 11:16");
        Assignment a2 = new Assignment();
        a2.workId = "58746774";
        a2.name = "第九章二烯烃+周环反应作业";
        a2.deadlineMs = Parse.timeMillis("2026-11-30 11:16");
        a2.detail = "题量 1 满分 100";
        a2.summary = "完成第 1 题";
        List<Assignment> list = new ArrayList<Assignment>();
        list.add(a1);
        list.add(a2);
        ChaoxingClient.dedupeAssignments(list);
        eq("dedupe size", "1", String.valueOf(list.size()));
        if (list.size() == 1) {
            check("dedupe keeps richer", list.get(0).summary != null && list.get(0).summary.length() > 0);
        }
    }

    // ---- 18. 备注不再带链接/元信息，摘要里的噪音被过滤 ----
    private static void t18_description_clean() {
        Assignment a = new Assignment();
        a.courseName = "有机化学";
        a.name = "第九章二烯烃+周环反应作业";
        a.deadlineMs = Parse.timeMillis("2026-11-30 11:16");
        a.detail = "第九章二烯烃+周环反应作业\n完成第 1 题（简答题）";
        a.summary = "隐藏要求：附件仅支持打开有限次数，环境提供 Python 3.6.9 和 3.12.12";
        a.url = "https://mooc1.chaoxing.com/mooc-ans/mooc2/work/task?courseId=1&workId=2";
        String d = CalendarSyncer.buildDescription(a, null);
        check("desc has course", d.contains("科目：有机化学"));
        check("desc has content", d.contains("完成第 1 题"));
        check("desc drops url", !d.contains("mooc1.chaoxing.com"));
        check("desc drops 打开 label", !d.contains("打开："));
        check("desc drops noise summary", !d.contains("隐藏要求") && !d.contains("环境提供"));

        a.summary = "完成第 1 题（简答题），拍照上传";
        String d2 = CalendarSyncer.buildDescription(a, null);
        check("desc keeps useful summary", d2.contains("【要点】") && d2.contains("拍照上传"));
        check("desc has footer", d2.contains(CalendarSyncer.FOOTER));

        check("noise: attachment", Parse.looksLikeNoise("此附件仅支持打开 0 次"));
        check("noise: too short", Parse.looksLikeNoise("好"));
        check("noise: real task", !Parse.looksLikeNoise("完成第 1 题，拍照上传到学习通"));
    }


    private static void t19_cover_and_countdown() {
        String seg1 = "<li class=\"course\"><a href=\"/visit/stucoursemiddle?courseid=1\"><img class=\"course-cover\" src=\"//p.ananas.chaoxing.com/star3/origin/abc.jpg\" /><span class=\"course-name\" title=\"高等数学\">高等数学</span></a></li>";
        check("cover from class", ChaoxingClient.coverFromSegment(seg1).equals("https://p.ananas.chaoxing.com/star3/origin/abc.jpg"));
        String seg2 = "<div><img data-original=\"/cover/x.png\" /></div>";
        check("cover from data-original", ChaoxingClient.coverFromSegment(seg2).startsWith("https://mooc2-ans.chaoxing.com"));
        String seg3 = "<div style=\"background-image:url('https://img.example.com/c.png')\"></div>";
        check("cover from bg", ChaoxingClient.coverFromSegment(seg3).equals("https://img.example.com/c.png"));
        String seg4 = "<img src=\"https://x.com/logo.png\" />";
        check("cover skips logo", ChaoxingClient.coverFromSegment(seg4).length() == 0);
        check("cover empty", ChaoxingClient.coverFromSegment("").length() == 0);

        long now = System.currentTimeMillis();
        check("countdown expired", Parse.countdown(now - 1000).equals("已过期"));
        check("countdown days", Parse.countdown(now + (2L * 24 + 5) * 3600 * 1000).startsWith("还剩 2 天"));
        check("countdown hours", Parse.countdown(now + 3L * 3600 * 1000 + 20L * 60 * 1000).startsWith("还剩 3 小时"));
        check("countdown minutes", Parse.countdown(now + 25L * 60 * 1000).startsWith("还剩 2"));
        check("countdown zero", Parse.countdown(0).length() == 0);
    }

    /** 通知那条和作业列表那条（截止时间相同、科目一边是老师名）必须合并成一条。 */
    private static void t20_merge_notice_dup() {
        long dl = 1796100600000L;
        Assignment list = new Assignment();
        list.courseName = "高等数学（同济版）B（1）";
        list.name = "新建作业20261126115704";
        list.deadlineMs = dl;
        list.status = "未交";
        list.workId = "k1";

        Assignment notice = new Assignment();
        notice.courseName = "李维德";
        notice.name = "新建作业 20261126115704";
        notice.deadlineMs = dl + 30000L;
        notice.status = "通知";

        check("notice dup merged", ChaoxingClient.sameAssignment(list, notice));
        List<Assignment> both = new ArrayList<Assignment>();
        both.add(notice);
        both.add(list);
        ChaoxingClient.dedupeAssignments(both);
        check("dedupe keeps one", both.size() == 1);
        check("dedupe prefers list", both.get(0).status.equals("未交"));

        Assignment other = new Assignment();
        other.courseName = "有机化学（1/2）";
        other.name = "第九章作业";
        other.deadlineMs = dl;
        other.status = "未交";
        check("two courses same dl not merged", !ChaoxingClient.sameAssignment(list, other));

        // 课程名打分：老师名（2~4 个纯汉字）必须输给真正的课程名
        String seg = "<a href=\"/visit/stucoursemiddle?courseid=1\"><span title=\"李维德\">李维德</span>"
                + "<span class=\"course-name\" title=\"高等数学（同济版）B（1）\">高等数学（同济版）B（1）</span></a>";
        check("teacher name scores low", ChaoxingClient.courseNameScore("李维德", seg)
                < ChaoxingClient.courseNameScore("高等数学（同济版）B（1）", seg));
        check("segment picks course", ChaoxingClient.nameFromSegment(seg).equals("高等数学（同济版）B（1）"));

        String seg2 = "<div><span title=\"罗小峰\">罗小峰</span><span class=\"course-name\" title=\"普通物理（理工版）\">普通物理（理工版）</span></div>";
        check("segment picks physics", ChaoxingClient.nameFromSegment(seg2).equals("普通物理（理工版）"));
    }
    /** v1.4.0：课程名择优（老师名输给真课程名）、通知里丢掉老师名、编辑时正文保留。 */
    private static void t21_course_and_profile() {
        String seg = "<a href=\"/visit/stucoursemiddle?courseid=9\"><span title=\"罗小峰\">罗小峰</span>"
                + "<span class=\"course-name\" title=\"普通物理（理工版）\">普通物理（理工版）</span></a>";
        eq("betterCourse prefers real name", "普通物理（理工版）",
                ChaoxingClient.betterCourse("罗小峰", "普通物理（理工版）"));
        eq("betterCourse keeps real name", "高等数学（同济版）B（1）",
                ChaoxingClient.betterCourse("高等数学（同济版）B（1）", ""));
        eq("betterCourse upgrades from empty", "普通物理（理工版）",
                ChaoxingClient.betterCourse("", ChaoxingClient.nameFromSegment(seg)));

        String oneLine = "《普通物理（理工版）》老师布置了作业 课程名称：罗小峰 作业名称：新建作业20261121101005 "
                + "开始时间：2026-11-21 10:10 结束时间：2026-11-28 10:10";
        Assignment n = ChaoxingClient.parseNotice("作业：新建作业20261121101005", oneLine);
        check("notice parsed", n != null);
        if (n != null) {
            check("notice drops teacher course", n.courseName.length() == 0 || !n.courseName.equals("罗小峰"));
            eq("notice keeps deadline", "2026-11-28 10:10", fmt(n.deadlineMs));
        }

        // 通知里带真课程名时必须留下
        String withCourse = "课程名称：普通物理（理工版） 作业名称：新建作业A 开始时间：2026-11-21 10:10 结束时间：2026-11-28 10:10";
        Assignment c = ChaoxingClient.parseNotice("作业：新建作业A", withCourse);
        check("notice keeps real course", c != null && c.courseName.contains("普通物理"));

        // 短的中文课程名不能被当成老师名（v1.4.0 修：学科词表加宽、扣分收紧）
        check("线性代数 not teacher", ChaoxingClient.courseNameScore("线性代数", null) >= 0);
        check("概率论 not teacher", ChaoxingClient.courseNameScore("概率论", null) >= 0);
        check("复变函数 not teacher", ChaoxingClient.courseNameScore("复变函数", null) >= 0);
        check("数理统计 not teacher", ChaoxingClient.courseNameScore("数理统计", null) >= 0);
        check("teacher with marker scores low", ChaoxingClient.courseNameScore("李维德", "任课老师 李维德")
                < ChaoxingClient.courseNameScore("线性代数", "课程 线性代数"));

        check("keepBody drops old meta", CalendarSyncer.keepBodyForTest(
                "科目：数学\n作业：A\n截止：2026-12-01 10:10\n\n【作业内容】\n求极限\n\n——学习通作业助手").contains("求极限"));
        check("keepBody keeps empty safe", CalendarSyncer.keepBodyForTest("科目：数学").length() == 0);
    }

    /** v1.4.4：中间页顶部横幅「功能升级通知」被当成课程名。 */
    private static void t22_junk_course_name() {
        eq("junk cleaned", "", ChaoxingClient.cleanCourseName("功能升级通知"));
        check("junk detected", ChaoxingClient.isJunkName("功能升级通知"));
        eq("betterCourse rejects junk", "李维德", ChaoxingClient.betterCourse("李维德", "功能升级通知"));
        eq("betterCourse uses notice name", "有机化学（1/2）",
                ChaoxingClient.betterCourse("李维德", "有机化学（1/2）"));
        eq("betterCourse physics", "普通物理（理工版）",
                ChaoxingClient.betterCourse("罗小峰", "普通物理（理工版）"));
        eq("betterCourse both junk", "", ChaoxingClient.betterCourse("功能升级通知", "系统公告"));
        // 课程卡片里同时有老师名和横幅文字时，应选真课程名
        String seg = "<span class=\"course-name\" title=\"罗小峰\">罗小峰</span>"
                + "<h3>功能升级通知</h3>"
                + "<span class=\"course-name\" title=\"有机化学（1/2）\">有机化学（1/2）</span>";
        eq("segment skips banner", "有机化学（1/2）", ChaoxingClient.nameFromSegment(seg));
        // 中间页面包屑只有横幅时不要覆盖原课程名
        String page = "<div class=\"crumb\"><a>功能升级通知</a></div><h1>功能升级通知</h1>";
        eq("html banner ignored", "", ChaoxingClient.nameFromHtml(page));
    }

    /** v1.4.6：换了一条横幅「在线学习诚信承诺书」也要挡住；详情页环境噪音要过滤掉。 */
    private static void t23_banner_variant_and_env_noise() {
        check("looksLikeCourse rejects promise-banner",
                !ChaoxingClient.looksLikeCourse("在线学习诚信承诺书"));
        check("looksLikeCourse rejects teacher", !ChaoxingClient.looksLikeCourse("李维德"));
        check("looksLikeCourse accepts real", ChaoxingClient.looksLikeCourse("有机化学（1/2）"));
        check("looksLikeCourse accepts physics", ChaoxingClient.looksLikeCourse("普通物理（理工版）"));
        check("looksLikeCourse accepts python", ChaoxingClient.looksLikeCourse("Python与数据科学实践"));
        eq("betterCourse keeps teacher vs new banner", "李维德",
                ChaoxingClient.betterCourse("李维德", "在线学习诚信承诺书"));
        eq("betterCourse keeps math vs banner", "高等数学（同济版）B（1）",
                ChaoxingClient.betterCourse("高等数学（同济版）B（1）", "在线学习诚信承诺书"));
        String detail = "题量 1 满分 100\n"
                + "Python 3.6.9 (已安装的第三方库如下)\n"
                + "Pandas\n1.15\n数据分析库，提供 DataFrame 等数据结构\n"
                + "NumPy\n1.95\n数值计算库，提供高性能的多维数组和数学函数\n"
                + "C 语言编译配置\nC 语言标准\nC11\n编译器版本\nGCC 11\n"
                + "第九章二烯烃+周环反应作业\n"
                + "一. 简答题（100分）\n"
                + "写出二烯烃的加成产物并说明反应条件。";
        String clean = Parse.cleanDetailText(detail);
        check("noise: no pandas", !clean.contains("Pandas"));
        check("noise: no gcc", !clean.contains("GCC"));
        check("noise: no 第三方库", !clean.contains("第三方库"));
        check("noise: no 题量", !clean.contains("题量"));
        check("noise: no 满分", !clean.contains("满分"));
        check("noise: keeps task", clean.contains("写出二烯烃的加成产物"));
    }

    private static void t24_course_map() {
        List<String> cands = new ArrayList<String>();
        cands.add("李维德");
        cands.add("高等数学（同济版）B（1）");
        cands.add("任超");
        String reply = "1. 高等数学（同济版）B（1）\n2、高等数学（同济版）B（1）\n3. 「有机化学（1/2）」\n";
        java.util.Map<String, String> m = Summarizer.parseCourseMap(reply, cands);
        eq("map: 李维德", "高等数学（同济版）B（1）", m.get("李维德"));
        eq("map: 任超", "有机化学（1/2）", m.get("任超"));
        eq("map: 已有课程名", "高等数学（同济版）B（1）", m.get("高等数学（同济版）B（1）"));

        List<String> c2 = new ArrayList<String>();
        c2.add("罗小峰");
        java.util.Map<String, String> m2 = Summarizer.parseCourseMap("1. -", c2);
        check("map: dash means not a course", m2.containsKey("罗小峰") && m2.get("罗小峰").length() == 0);

        java.util.Map<String, String> m3 = Summarizer.parseCourseMap("1. 这是一个非常非常长的课程名字用来测试截断逻辑是否正确工作", c2);
        String longName = m3.get("罗小峰");
        check("map: long name truncated", longName != null && longName.length() <= 20);

        java.util.Map<String, String> m4 = Summarizer.parseCourseMap("完全不是格式的回复", c2);
        check("map: junk reply ignored", m4.isEmpty());

        // 全角括号在名字里是内容，不能被当包装削掉
        java.util.Map<String, String> m5 = Summarizer.parseCourseMap("1. 有机化学（1/2）", c2);
        eq("map: full-width paren kept", "有机化学（1/2）", m5.get("罗小峰"));
    }

    private static void t25_name_from_html() {
        // 中间页顶部是横幅、真课程名在后面：不能把横幅当课程名（v1.5.0 的 bug）。
        String banner = "<div class=\"crumb\"><span>在线学习诚信承诺书</span><span>›</span><span>普通物理（理工版）</span></div>"
                + "<h2>在线学习诚信承诺书</h2>";
        eq("html: banner skipped, real name picked", "普通物理（理工版）", ChaoxingClient.nameFromHtml(banner));

        // 只有横幅时不能返回横幅（cleanCourseName 会把它清空）。
        String onlyBanner = "<div class=\"breadcrumb\">在线学习诚信承诺书</div><h3>功能升级通知</h3>";
        eq("html: banner only -> empty", "", ChaoxingClient.nameFromHtml(onlyBanner));

        // <title> 里带站点后缀，要能切出来。
        String titleOnly = "<title>高等数学（同济版）B（1） - 学习通</title>";
        eq("html: title fallback", "高等数学（同济版）B（1）", ChaoxingClient.nameFromHtml(titleOnly));

        // 老师名候选不能让页面返回老师名，如果页面上有真课程名的话。
        String mixed = "<div class=\"position\">李维德 › 有机化学（1/2）</div>";
        eq("html: prefers subject name over teacher", "有机化学（1/2）", ChaoxingClient.nameFromHtml(mixed));
    }

    private static void t26_key_obfuscated() {
        // 内置密钥以混淆字节存放（Secrets），运行时还原；这里验证还原逻辑本身对不对。
        String k = Secrets.llmKey();
        check("key: non-empty", k != null && k.length() > 0);
        check("key: has sk- prefix", k != null && k.startsWith("sk-"));
        check("key: length 35", k != null && k.length() == 35);
        // 长度不够就等于没还原出来；顺便确认缓存在第二次调用时返回同一份。
        // 注意：不要把还原结果原样打进日志（日志可能被贴出去），只看前缀和长度。
        check("key: cached same instance", k != null && k.equals(Secrets.llmKey()));
        check("key: prefix ok", k != null && k.startsWith("sk-") && k.length() == 35);
    }

    private static void t27_nag_schedule() {
        // 狂催节奏：8h 内每 15 分钟、30 分钟内每分钟、15 分钟内每 30 秒。
        long now = 1000000000000L;
        long min = 60000L;
        long hour = 3600000L;
        eq("nag: 10h -> start at dl-8h", String.valueOf(now + 2 * hour), String.valueOf(Nag.nextAt(now, now + 10 * hour)));
        eq("nag: 2h -> +15min", String.valueOf(now + 15 * min), String.valueOf(Nag.nextAt(now, now + 2 * hour)));
        eq("nag: 20min -> +1min", String.valueOf(now + min), String.valueOf(Nag.nextAt(now, now + 20 * min)));
        eq("nag: 10min -> +30s", String.valueOf(now + 30000L), String.valueOf(Nag.nextAt(now, now + 10 * min)));
        eq("nag: past -> 0", String.valueOf(0L), String.valueOf(Nag.nextAt(now, now - min)));
        eq("nag: stage 8h", String.valueOf(0), String.valueOf(Nag.stage(8 * hour)));
        eq("nag: stage 2h", String.valueOf(1), String.valueOf(Nag.stage(2 * hour)));
        eq("nag: stage 45m", String.valueOf(2), String.valueOf(Nag.stage(45 * min)));
        eq("nag: stage 20m", String.valueOf(3), String.valueOf(Nag.stage(20 * min)));
        eq("nag: stage 10m", String.valueOf(4), String.valueOf(Nag.stage(10 * min)));
        eq("nag: stage 4m", String.valueOf(5), String.valueOf(Nag.stage(4 * min)));
        eq("nag: fallback 12 lines", String.valueOf(12), String.valueOf(Summarizer.NAG_FALLBACK.length));
        int withLeft = 0;
        for (String s : Summarizer.NAG_FALLBACK) {
            if (s.contains("{left}")) {
                withLeft++;
            }
        }
        eq("nag: fallback uses {left}", String.valueOf(12), String.valueOf(withLeft));
    }

    private static String fmt(Long ms) {
        return ms == null || ms <= 0 ? "null" : Parse.fmtDateTime(ms);
    }

    private static void eq(String name, String want, String got) {
        if (want.equals(got)) {
            pass++;
            System.out.println("[PASS] " + name + " = " + got);
        } else {
            fail++;
            System.out.println("[FAIL] " + name + " want=" + want + " got=" + got);
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("[PASS] " + name);
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }
}
