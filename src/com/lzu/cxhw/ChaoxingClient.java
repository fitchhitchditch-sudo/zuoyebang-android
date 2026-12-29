package com.lzu.cxhw;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 学习通接口客户端（只读、低频）。
 * 依据 research/chaoxing-api.md：
 *  - 快路径：GET mooc1-api.chaoxing.com/gas/taskmsg（一次拿全部课程作业，含起止时间，但可能被 WAF 拦）
 *  - 稳路径：courselistdata → stucoursemiddle(取 workEnc) → mooc2/work/list → 详情页取截止时间
 */
public final class ChaoxingClient {

    private static final String REF_INTERACTION =
            "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/interaction?moocDomain=https://mooc1-1.chaoxing.com/mooc-ans";
    private static final String COURSE_LIST = "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata";
    private static final String COURSE_MIDDLE = "https://mooc1.chaoxing.com/visit/stucoursemiddle";
    private static final String WORK_LIST = "https://mooc1.chaoxing.com/mooc2/work/list";
    private static final String GAS_TASKS = "https://mooc1-api.chaoxing.com/gas/taskmsg";
    private static final String NOTICE_LIST = "https://notice.chaoxing.com/pc/notice/getNoticeList";

    private final String cookie;
    public boolean gentle = true;       // 温和模式：放慢节奏、少碰风控
    private int budget = 0;             // 本轮已发请求数（用于节制）
    public String source = "";          // "app" 或 "web"
    public boolean riskBlocked = false; // 触发风控就停手
    public String riskNote = "";
    public boolean appListComplete;
    public boolean partial;
    public final java.util.Set<String> fetchedCourseIds = new java.util.HashSet<String>();

    public ChaoxingClient(String cookie) {
        // 关键：丢掉 route/k8s/k8sexam/jrose 这类易失票据，回放旧值会被判异常（9010 的主因）
        this.cookie = Http.cleanCookie(cookie == null ? "" : cookie);
    }

    public static String cookieValue(String jar, String name) {
        if (jar == null || name == null) {
            return null;
        }
        for (String part : jar.split(";")) {
            String kv = part.trim();
            int eq = kv.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            if (kv.substring(0, eq).trim().equals(name)) {
                return kv.substring(eq + 1).trim();
            }
        }
        return null;
    }

    /** 用户 id：优先 sso_puid，其次 _tid、_uid。 */
    public String puid() {
        String v = cookieValue(cookie, "sso_puid");
        if (v == null || v.length() == 0) {
            v = cookieValue(cookie, "_tid");
        }
        if (v == null || v.length() == 0) {
            v = cookieValue(cookie, "_uid");
        }
        return v == null ? "" : v;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /** 请求之间歇一下：温和模式更慢；带抖动，别像机器在刷。 */
    private void pace() {
        budget++;
        long base = gentle ? 1100 : 450;
        long jitter = (long) (Math.random() * (gentle ? 500 : 200));
        sleep(base + jitter);
    }

    private void checkRisk(String body) {
        if (riskBlocked) {
            return;
        }
        // 只扫正文前 500 字：作业题干里也可能出现「验证码」，全页匹配会误判
        String head = body == null ? "" : (body.length() > 500 ? body.substring(0, 500) : body);
        if (head.toLowerCase(java.util.Locale.US).contains("antispider")
                || head.contains("操作异常") || head.contains("【9010】")
                || head.contains("请输入图片中的验证码")
                || head.contains("9010") && head.contains("验证码")) {
            riskBlocked = true;
            riskNote = "学习通要求图片验证码（风控 9010），先停手";
            Logx.w("risk blocked: " + riskNote);
        }
    }

    /** 带响应头的判据：202 / 被跳到 antispider 验证页。 */
    void checkRisk(Http.Resp r) {
        if (r == null || riskBlocked) {
            return;
        }
        String u = r.url == null ? "" : r.url.toLowerCase(java.util.Locale.US);
        if (u.contains("antispider")) {
            riskBlocked = true;
            riskNote = "学习通把请求转到风控验证页（HTTP " + r.code + "），先停手";
            Logx.w("risk blocked: " + riskNote);
            return;
        }
        if (r.code == 202) {
            riskBlocked = true;
            riskNote = "学习通返回 202（风控挑战），先停手";
            Logx.w("risk blocked: " + riskNote);
            return;
        }
        checkRisk(r.body);
    }

    // ---------------------------------------------------------------- 快路径

    /** App 接口：一次拿全部课程作业/考试（分页最多 4 页 = 200 条）。可能 403，失败返回空表。 */
    public List<Assignment> gasTasks() {
        List<Assignment> out = new ArrayList<Assignment>();
        String uid = puid();
        if (uid.length() == 0) {
            Logx.w("gas: no puid in cookie");
            return out;
        }
        boolean anyOk = false;
        boolean validRows = true;
        appListComplete = false;
        for (int page = 0; page < 4; page++) {
            int offset = page * 50;
            String url = GAS_TASKS + "?view=json&userid=" + uid + "&type=&limit=50&offset=" + offset
                    + "&order=time&orderway=desc"
                    + "&fields=id,userid,taskrefid,classid,courseid,taskcreatetime,taskopentime,taskendtime,status,type,"
                    + "coursename,coursecover,title,dotaskurl,clientexam,finishstandard";
            Http.Resp r = Http.get(url, cookie, "https://mooc1-api.chaoxing.com/");
            Logx.i("gas[" + offset + "]: " + r.brief());
            Logx.raw("gas_taskmsg_" + offset, r.body);
            if (!r.ok()) {
                Logx.w("gas: http failed at offset " + offset + " - 可能被 WAF 挡");
                break;
            }
            try {
                JSONObject o = new JSONObject(r.body);
                int result = o.optInt("result", 0);
                if (result != 1) {
                    Logx.w("gas: result=" + result);
                    break;
                }
                JSONArray data = o.optJSONArray("data");
                if (data == null) {
                    break;
                }
                for (int i = 0; i < data.length(); i++) {
                    JSONObject it = data.optJSONObject(i);
                    if (it == null) {
                        validRows = false;
                        continue;
                    }
                    Assignment a = new Assignment();
                    a.name = it.optString("title", "").trim();
                    a.courseName = it.optString("coursename", "").trim();
                    a.courseId = it.optString("courseid", "");
                    a.classId = it.optString("classid", "");
                    a.workId = it.optString("taskrefid", "");
                    if (a.workId.length() == 0) {
                        a.workId = it.optString("id", "");
                    }
                    if (a.workId.isEmpty() || a.courseId.isEmpty()) {
                        validRows = false;
                    }
                    a.startMs = num(it.opt("taskopentime"));
                    a.deadlineMs = num(it.opt("taskendtime"));
                    a.status = gasStatus(it.optInt("status", 0), it.optString("type", "work"));
                    a.url = it.optString("dotaskurl", "");
                    if (a.url.length() > 0 && !a.url.startsWith("http")) {
                        a.url = "https://mooc1.chaoxing.com" + (a.url.startsWith("/") ? "" : "/") + a.url;
                    }
                    if (a.name.length() > 0) {
                        out.add(a);
                    } else {
                        validRows = false;
                    }
                }
                anyOk = true;
                if (data.length() < 50) {
                    appListComplete = validRows && o.optInt("total", out.size()) <= out.size();
                    break;
                }
                sleep(400);
            } catch (Exception e) {
                Logx.w("gas parse: " + e);
                break;
            }
        }
        if (anyOk) {
            source = "app";
            Logx.i("gas ok: " + out.size() + " tasks");
        }
        return out;
    }

    private static long num(Object o) {
        if (o == null) {
            return 0L;
        }
        if (o instanceof Number) {
            long v = ((Number) o).longValue();
            return normalizeEpoch(v);
        }
        String s = String.valueOf(o).trim();
        if (s.length() == 0) {
            return 0L;
        }
        try {
            return normalizeEpoch(Long.parseLong(s));
        } catch (Exception e) {
            Long t = Parse.timeMillis(s);
            return t == null ? 0L : t;
        }
    }

    private static long normalizeEpoch(long v) {
        if (v > 100000000000L) {
            return v;               // 毫秒
        }
        if (v > 1000000000L) {
            return v * 1000L;       // 秒
        }
        return 0L;
    }

    private static String gasStatus(int st, String type) {
        String s;
        switch (st) {
            case 0:
                s = "未交";
                break;
            case 1:
                s = "已交";
                break;
            case 2:
                s = "已批阅";
                break;
            case 3:
                s = "待批阅";
                break;
            case 4:
                s = "已过期";
                break;
            case 5:
                s = "已完成";
                break;
            case 6:
                s = "已批阅";
                break;
            default:
                s = "状态" + st;
        }
        if (type != null && type.length() > 0 && !"work".equals(type)) {
            s = ("exam".equals(type) ? "考试·" : type + "·") + s;
        }
        return s;
    }

    // ---------------------------------------------------------------- 稳路径

    /** 课程列表。 */
    public List<Course> courses() {
        List<Course> out = new ArrayList<Course>();
        String form = "courseType=1&courseFolderId=0&query=&superstarClass=0";
        Http.Resp r = Http.postFormPc(COURSE_LIST + "?courseType=1&courseFolderId=0&superstarClass=0", cookie, REF_INTERACTION, form);
        Logx.i("courselist: " + r.brief());
        Logx.raw("courselist", r.body);
        if (!r.ok()) {
            return out;
        }
        checkRisk(r);
        out.addAll(parseCourses(r.body));
        out = Course.dedupe(out);
        Logx.i("courses: " + out.size() + " " + out);
        return out;
    }

    /**
     * 从课程列表 HTML 里抠课程（纯函数，便于离线测试）。
     * 真机页面的属性可能是单引号、title 也可能写在 class 前面，所以按"每个课程卡片片段"去找名字，
     * 而不是硬套一种属性顺序；找不到名字时留空，绝不拿 "课程+id" 这种数字糊弄。
     */
    static List<Course> parseCourses(String html) {
        List<Course> out = new ArrayList<Course>();
        if (html == null || html.length() == 0) {
            return out;
        }
        Pattern link = Pattern.compile("(?is)<a\\b[^>]*?href\\s*=\\s*[\"']([^\"']*stucoursemiddle[^\"']*)[\"'][^>]*>");
        Matcher m = link.matcher(html);
        List<int[]> hits = new ArrayList<int[]>();
        List<String> hrefs = new ArrayList<String>();
        while (m.find()) {
            hits.add(new int[]{m.start(), m.end()});
            hrefs.add(Parse.decodeEntities(m.group(1)));
        }
        for (int i = 0; i < hrefs.size(); i++) {
            String href = hrefs.get(i);
            int from = hits.get(i)[1];
            int to = i + 1 < hits.size() ? hits.get(i + 1)[0] : Math.min(html.length(), from + 4000);
            String seg = html.substring(from, Math.max(from, to));
            Course c = new Course();
            c.courseId = queryOf(href, "courseid");
            c.classId = queryOf(href, "clazzid");
            c.cpi = queryOf(href, "cpi");
            c.name = nameFromSegment(seg);
            if (c.name.length() == 0) {
                int back = Math.max(0, hits.get(i)[0] - 800);
                c.name = nameFromSegment(html.substring(back, hits.get(i)[0]));
            }
            c.cover = coverFromSegment(seg);
            if (c.cover.length() == 0) {
                int back2 = Math.max(0, hits.get(i)[0] - 1200);
                int end2 = Math.min(html.length(), hits.get(i)[1] + 800);
                c.cover = coverFromSegment(html.substring(back2, end2));
            }
            c.url = href.startsWith("http") ? href : "https://mooc2-ans.chaoxing.com" + (href.startsWith("/") ? "" : "/") + href;
            if (c.courseId.length() > 0) {
                out.add(c);
            }
        }
        if (out.isEmpty()) {
            Matcher m2 = Pattern.compile("(?i)stucoursemiddle\\?([^\"'<>\\s]+)").matcher(html);
            while (m2.find()) {
                Course c = new Course();
                String q = "?" + m2.group(1);
                c.courseId = queryOf(q, "courseid");
                c.classId = queryOf(q, "clazzid");
                c.cpi = queryOf(q, "cpi");
                c.url = "https://mooc2-ans.chaoxing.com/visit/stucoursemiddle" + q;
                if (c.courseId.length() > 0) {
                    out.add(c);
                }
            }
        }
        return out;
    }

    /** 在一段课程卡片 HTML 里找封面图 URL（取不到就返回空串，UI 用首字兜底）。 */
    static String coverFromSegment(String seg) {
        if (seg == null || seg.length() == 0) {
            return "";
        }
        String[] pats = {
                "(?is)<img[^>]*?class\\s*=\\s*[\"'][^\"']*(course-cover|cover|portrait)[^\"']*[\"'][^>]*?src\\s*=\\s*[\"']([^\"']+)[\"']",
                "(?is)<img[^>]*?data-original\\s*=\\s*[\"']([^\"']+)[\"']",
                "(?is)<img[^>]*?src\\s*=\\s*[\"']([^\"']+)[\"']",
                "(?is)background-image\\s*:\\s*url\\(\\s*[\"']?([^\"')]+)[\"']?\\s*\\)"
        };
        for (int i = 0; i < pats.length; i++) {
            Matcher m = Pattern.compile(pats[i]).matcher(seg);
            if (m.find()) {
                String u = Parse.decodeEntities(i == 0 ? m.group(2) : m.group(1)).trim();
                if (u.length() < 8) {
                    continue;
                }
                if (u.startsWith("//")) {
                    u = "https:" + u;
                } else if (u.startsWith("/")) {
                    u = "https://mooc2-ans.chaoxing.com" + u;
                }
                if (!u.startsWith("http")) {
                    continue;
                }
                // 学习通很多封面是 http://p.ananas.chaoxing.com/...，App 默认禁明文（usesCleartextTraffic=false），
                // 这里统一升成 https，别再被 "Cleartext HTTP traffic not permitted" 打回。
                if (u.startsWith("http://")) {
                    u = "https://" + u.substring(7);
                }
                String low = u.toLowerCase();
                if (low.contains("logo") || low.contains("default") || low.contains("icon")) {
                    continue;
                }
                return u;
            }
        }
        return "";
    }

    /** 在一段课程卡片 HTML 里找课程名：把所有候选打分，选最像课程名的那个（防止把老师名当课程）。 */
    static String nameFromSegment(String seg) {
        if (seg == null || seg.length() == 0) {
            return "";
        }
        java.util.List<String[]> cands = new java.util.ArrayList<String[]>();
        String[] named = {
                "(?is)class\\s*=\\s*[\"'][^\"']*course-name[^\"']*[\"'][^>]*?title\\s*=\\s*[\"']([^\"']{1,60})[\"']",
                "(?is)title\\s*=\\s*[\"']([^\"']{1,60})[\"'][^>]*?class\\s*=\\s*[\"'][^\"']*course-name[^\"']*[\"']"
        };
        for (String p : named) {
            Matcher m = Pattern.compile(p).matcher(seg);
            while (m.find()) {
                cands.add(new String[]{m.group(1), "4"});
            }
        }
        Matcher m2 = Pattern.compile("(?is)class\\s*=\\s*[\"'][^\"']*course-name[^\"']*[\"'][^>]*>(.*?)</").matcher(seg);
        while (m2.find()) {
            cands.add(new String[]{Parse.stripHtml(m2.group(1)), "4"});
        }
        Matcher m3 = Pattern.compile("(?is)<h[34][^>]*>(.*?)</h[34]>").matcher(seg);
        while (m3.find()) {
            cands.add(new String[]{Parse.stripHtml(m3.group(1)), "1"});
        }
        Matcher m4 = Pattern.compile("(?is)title\\s*=\\s*[\"']([^\"']{2,60})[\"']").matcher(seg);
        while (m4.find()) {
            cands.add(new String[]{m4.group(1), "0"});
        }
        String best = "";
        int bestScore = Integer.MIN_VALUE;
        for (String[] c : cands) {
            String v = cleanCourseName(c[0]);
            if (v.length() == 0) {
                continue;
            }
            int s = courseNameScore(v, seg) + Integer.parseInt(c[1]);
            if (s > bestScore) {
                bestScore = s;
                best = v;
            }
        }
        return best;
    }

    /** 这个名字有多像课程名：长名/带括号/有学科词加分；2~4 个纯汉字（多半是老师名）减分。 */
    static int courseNameScore(String name, String seg) {
        if (name == null) {
            return -100;
        }
        String v = name.trim();
        if (v.length() == 0) {
            return -100;
        }
        int s = 4;
        if (v.matches(".*[（(][^)）]{1,12}[)）].*")) {
            s += 6;
        }
        if (v.length() >= 5) {
            s += 5;
        }
        if (v.length() >= 8) {
            s += 2;
        }
        // 学科词表要够宽：短的中文课名（线性代数/概率论/复变函数/量子力学/数理统计）不能因为短就被当成老师名
        boolean subject = v.matches(SUBJECT_RE);
        if (subject) {
            s += 5;
        } else if (v.matches("^[\\u4e00-\\u9fa5]{5,}$")) {
            s += 2;
        }
        // 老师名判定要收紧：只有 2~4 个纯汉字、附近出现「教师/老师/讲师」才重罚；
        // 没有旁证时只轻微扣分，避免把「线性代数」这类真课名误杀。
        if (v.matches("^[\\u4e00-\\u9fa5]{2,4}$") && !subject) {
            boolean marked = seg != null
                    && (seg.contains("教师") || seg.contains("老师") || seg.contains("讲师"));
            s += marked ? -8 : -1;
        }
        if (seg != null) {
            int at = seg.indexOf(v);
            if (at > 0) {
                String prefix = seg.substring(Math.max(0, at - 12), at);
                if (prefix.contains("教师") || prefix.contains("老师") || prefix.contains("讲师")) {
                    s -= 5;
                }
            }
        }
        return s;
    }
    /** 课程名清洗：去引号/空白；丢掉 "课程123456"、纯数字、"进入课程" 这种不是名字的东西。 */
    static String cleanCourseName(String raw) {
        String v = Parse.oneLine(raw == null ? "" : raw);
        v = v.replaceAll("^[\"'“”‘’\\s]+|[\"'“”‘’\\s]+$", "");
        if (v.length() == 0) {
            return "";
        }
        if (v.matches("^(课程|章节|班级)?\\s*\\d{3,}$")) {
            return "";
        }
        if (v.matches("^\\d{3,}$")) {
            return "";
        }
        if (v.length() <= 1 && !v.matches("[\\u4e00-\\u9fa5]")) {
            return "";
        }
        if (v.equals("进入课程") || v.equals("课程详情") || v.equals("查看更多") || v.equals("学习通")) {
            return "";
        }
        if (isJunkName(v)) {
            return "";
        }
        return v;
    }

    /** 页面横幅/公告类文字不是课程名（例：中间页顶部的「功能升级通知」「在线学习诚信承诺书」）。 */
    private static final String[] JUNK_NAME_WORDS = {
            "通知", "公告", "提示", "升级", "欢迎", "登录", "注册", "消息", "客服", "帮助",
            "承诺书", "诚信", "在线学习", "须知", "指南", "手册", "说明", "介绍", "问卷", "调查",
            "海报", "横幅", "活动", "比赛", "报名", "下载", "更新", "版本", "隐私", "协议",
            "迎新", "开学", "导学", "操作", "常见问题", "反馈", "评价", "评分", "学习通", "超星"
    };

    static boolean isJunkName(String s) {
        String v = Parse.oneLine(s == null ? "" : s).trim();
        if (v.length() == 0) {
            return true;
        }
        for (String w : JUNK_NAME_WORDS) {
            if (v.contains(w)) {
                return true;
            }
        }
        return false;
    }

    /** 学科词：真课程名基本都带一个（数学/物理/化学/程序设计…）。 */
    private static final String SUBJECT_RE = ".*(数学|物理|化学|英语|工程|实验|历史|思政|体育|计算|导论|概论|原理|分析|技术|基础|写作|听说|语文|政治|经济|管理|设计|美术|音乐|代数|概率|统计|函数|力学|方程|几何|光学|热学|电磁|电路|程序|算法|数据|网络|编译|汇编|微积分|线性|信号|通信|材料|生物|天文|测绘|制图|药学|医学|法学|哲学|文学|新闻|教育|心理|社会|金融|会计|营销|物流|环境|能源|结构|水利|机械|自动化|控制|电子|电气|信息|软件|系统|安全|离散|数值|运筹|拓扑|微分|积分|向量|矩阵|行列式|复数|极限|级数|建模|Python|C语言|Java|数据库|英语听说|读写|体育|军训|形势与政策).*";

    /**
     * 这个候选看起来像不像「课程名」：非横幅类，并且带学科词或版本括号。
     * 老师名（2~4 个纯汉字、无学科词）和横幅文字都不算，避免用它们覆盖真课名。
     */
    static boolean looksLikeCourse(String s) {
        String v = Parse.oneLine(s == null ? "" : s).trim();
        if (v.length() == 0 || isJunkName(v)) {
            return false;
        }
        if (v.matches(".*[（(][^)）]{1,14}[)）].*")) {
            return true;
        }
        return v.matches(SUBJECT_RE);
    }

    private static String queryOf(String url, String key) {
        Matcher m = Pattern.compile("[?&]" + Pattern.quote(key) + "=([^&#]*)").matcher(url);
        return m.find() ? m.group(1) : "";
    }

    /** 课程中间页取 enc 三件套。 */
    public boolean middle(Course c) {
        String url = COURSE_MIDDLE + "?courseid=" + c.courseId + "&clazzid=" + c.classId + "&cpi=" + c.cpi + "&ismooc2=1&v=2";
        Http.Resp r = Http.getPc(url, cookie, REF_INTERACTION);
        Logx.i("middle[" + c.name + "]: " + r.brief());
        Logx.raw("middle_" + c.courseId, r.body);
        if (!r.ok()) {
            return false;
        }
        checkRisk(r);
        c.enc = inputValue(r.body, "enc");
        c.workEnc = inputValue(r.body, "workEnc");
        c.openc = inputValue(r.body, "openc");
        // 有的页面把签名放在 JS 变量里
        if (c.workEnc.length() == 0) {
            c.workEnc = jsVar(r.body, "workEnc");
        }
        if (c.enc.length() == 0) {
            c.enc = jsVar(r.body, "enc");
        }
        if (c.openc.length() == 0) {
            c.openc = jsVar(r.body, "openc");
        }
        String nm = nameFromHtml(r.body);
        String better = betterCourse(c.name, nm);
        if (!better.equals(c.name)) {
            Logx.i("course name from middle page: " + c.name + " -> " + better);
            c.name = better;
        }
        Logx.i("tokens[" + c.name + "]: workEnc=" + c.workEnc.length() + " enc=" + c.enc.length() + " openc=" + c.openc.length());
        return c.workEnc.length() > 0;
    }

    /** 两个课程名候选里挑更像课程名的那个（打分见 courseNameScore）。 */
    static String betterCourse(String a, String b) {
        String x = Parse.oneLine(a).trim();
        String y = Parse.oneLine(b).trim();
        boolean xj = isJunkName(x);
        boolean yj = isJunkName(y);
        if (y.length() == 0 || yj) {
            return xj ? "" : x;
        }
        if (x.length() == 0 || xj) {
            return y;
        }
        // 关键规则：只有当新候选「看起来真像课程名」（带学科词或版本括号）时才允许替换原名，
        // 横幅/公告文字（如「在线学习诚信承诺书」）无论多长都不能盖掉老师名或真课名。
        boolean yc = looksLikeCourse(y);
        boolean xc = looksLikeCourse(x);
        if (yc != xc) {
            return yc ? y : x;
        }
        return courseNameScore(y, null) > courseNameScore(x, null) ? y : x;
    }

    /** 汇总当前各条作业的课程名（给诊断日志用，方便下一次核对）。 */
    static String courseSummary(List<Assignment> list) {
        java.util.LinkedHashMap<String, Integer> m = new java.util.LinkedHashMap<String, Integer>();
        for (Assignment a : list) {
            String k = a.courseName == null || a.courseName.trim().length() == 0 ? "(空)" : a.courseName.trim();
            Integer c = m.get(k);
            m.put(k, c == null ? 1 : c + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, Integer> e : m.entrySet()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append("×").append(e.getValue());
        }
        return sb.toString();
    }

    /**
     * 从课程页/作业详情页 HTML 里找工作名。
     *
     * <p>之前是「面包屑第一段第一个非空就用」，结果被页面顶部的「在线学习诚信承诺书」
     * 这类横幅占位；现在把面包屑各段、h1~h3、&lt;title&gt; 拆出的候选全部收集起来，
     * 优先选「像课程名」的（带括号/学科词），只有都不像时才退回第一个非空候选。</p>
     */
    static String nameFromHtml(String html) {
        if (html == null || html.length() == 0) {
            return "";
        }
        List<String> cands = new ArrayList<String>();
        Matcher m = Pattern.compile("(?is)class\\s*=\\s*[\"'][^\"']*(?:crumb|breadcrumb|position|path)[^\"']*[\"'][^>]*>(.*?)</(?:div|ul|p|section|nav)>").matcher(html);
        while (m.find()) {
            String t = Parse.oneLine(Parse.stripHtml(m.group(1)));
            if (t.length() == 0) {
                continue;
            }
            // 分隔符别带 '/'：像「有机化学（1/2）」这种名字会被切成半截。
            String[] segs = t.split("[>》＜＞｜|›»→]");
            for (String seg : segs) {
                String v = cleanCourseName(seg);
                if (v.length() > 0) {
                    cands.add(v);
                }
            }
        }
        Matcher h = Pattern.compile("(?is)<h[123][^>]*>(.*?)</h[123]>").matcher(html);
        while (h.find()) {
            String v = cleanCourseName(Parse.stripHtml(h.group(1)));
            if (v.length() > 0 && v.length() <= 40) {
                cands.add(v);
            }
        }
        Matcher t = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(html);
        while (t.find()) {
            String[] segs = Parse.stripHtml(t.group(1)).split("[>》＜＞｜|›»→\\-—–]");
            for (String seg : segs) {
                String v = cleanCourseName(seg);
                if (v.length() > 0 && v.length() <= 40) {
                    cands.add(v);
                }
            }
        }
        if (cands.isEmpty()) {
            return "";
        }
        String best = "";
        int bestScore = Integer.MIN_VALUE;
        for (String v : cands) {
            int s = courseNameScore(v, null);
            if (looksLikeCourse(v)) {
                s += 40;
            }
            if (s > bestScore) {
                bestScore = s;
                best = v;
            }
        }
        return best;
    }

    private static String jsVar(String body, String name) {
        Matcher m = Pattern.compile("(?i)(?:var|let|const)\\s+" + Pattern.quote(name) + "\\s*=\\s*['\"]([^'\"]+)['\"]").matcher(body);
        return m.find() ? m.group(1) : "";
    }

    /** 取 <input id="X" value="..."> 的 value（id 必须精确匹配，别被 workEnc/enc 互相误认）。 */
    static String inputValue(String html, String id) {
        Pattern wantPat = Pattern.compile("(?is)\\bid\\s*=\\s*[\"']" + Pattern.quote(id) + "[\"']");
        Matcher m = Pattern.compile("(?is)<input[^>]*>").matcher(html);
        while (m.find()) {
            String tag = m.group();
            if (!wantPat.matcher(tag).find()) {
                continue;
            }
            Matcher v = Pattern.compile("(?i)value\\s*=\\s*\"([^\"]*)\"").matcher(tag);
            if (v.find()) {
                return Parse.decodeEntities(v.group(1));
            }
            Matcher v2 = Pattern.compile("(?i)value\\s*=\\s*'([^']*)'").matcher(tag);
            if (v2.find()) {
                return Parse.decodeEntities(v2.group(1));
            }
        }
        return "";
    }

    /** 作业列表（无截止时间，只有名字/状态/详情链接）。 */
    public List<Assignment> works(Course c) {
        List<Assignment> out = new ArrayList<Assignment>();
        java.util.Set<String> seenIds = new java.util.HashSet<String>();
        String referer = COURSE_MIDDLE + "?courseid=" + c.courseId + "&clazzid=" + c.classId + "&cpi=" + c.cpi + "&ismooc2=1&v=2";
        boolean validRows = true;
        Pattern liPat = Pattern.compile("(?is)<li[^>]*\\bdata\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</li>");

        for (int page = 1; page <= 3; page++) {
            if (riskBlocked) { break; }
            String url = WORK_LIST + "?courseId=" + c.courseId + "&classId=" + c.classId + "&cpi=" + c.cpi
                    + "&ut=s&openc=" + enc(c.openc) + "&enc=" + enc(c.workEnc) + "&t=" + System.currentTimeMillis()
                    + "&stuenc=" + enc(c.enc) + "&isdisplaytable=2&pageNum=" + page;
            Http.Resp r = Http.getPc(url, cookie, referer);
            Logx.i("worklist[" + c.name + " p" + page + "]: " + r.brief());
            if (page == 1) {
                Logx.raw("worklist_" + c.courseId, r.body);
            }
            checkRisk(r);
            if (!r.ok() || riskBlocked || Parse.containsAny(r.body, "没有此页面访问权限", "请先登录")) {
                partial = true;
                break;
            }
            int pageCount = 0;
            int addedNew = 0;
            Matcher m = liPat.matcher(r.body);
            while (m.find()) {
                pageCount++;
                String dataRaw = Parse.decodeEntities(m.group(1));
                String dataUrl;
                try {
                    dataUrl = URLDecoder.decode(dataRaw, "UTF-8");
                } catch (Exception e) {
                    dataUrl = dataRaw;
                }
                String inner = m.group(2);
                Assignment a = new Assignment();
                a.courseId = c.courseId;
                a.classId = c.classId;
                a.personId = c.personId;
                a.courseName = c.name;
                a.cover = c.cover;
                String name = firstP(inner, "overHidden2");
                if (name.length() == 0) {
                    name = firstP(inner, "overHidden");
                }
                if (name.length() == 0) {
                    name = Parse.stripHtml(inner);
                }
                a.name = Parse.oneLine(name);
                a.status = Parse.oneLine(firstP(inner, "status"));
                a.url = dataUrl.startsWith("http") ? dataUrl
                        : "https://mooc1.chaoxing.com" + (dataUrl.startsWith("/") ? "" : "/") + dataUrl;
                a.workId = queryOf(a.url, "workId");
                if (a.workId.length() == 0) {
                    a.workId = queryOf(dataUrl, "workId");
                }
                if (a.name.length() == 0) {
                    validRows = false;
                    continue;
                }
                if (a.workId.isEmpty()) {
                    validRows = false;
                } else if (!seenIds.add(a.workId)) {
                    continue;
                }
                // 直接从列表卡片文本解析截止时间/倒计时（数学作业常自带剩余时间或截止日期）
                parseTimes(Parse.stripHtml(inner), a);
                if (a.deadlineMs <= 0L) {
                    parseTimesFromRawHtml(inner, a);
                }
                out.add(a);
                addedNew++;
            }
            if (pageCount < 10 || addedNew == 0) {
                break;
            }
            pace();
        }
        // 无法识别的页面（含登录跳转）不能作为课程已清空的依据。
        if (validRows && !out.isEmpty() && c.courseId != null && !c.courseId.isEmpty()) {
            fetchedCourseIds.add(c.courseId);
        }
        Logx.i("works[" + c.name + "]: " + out.size());
        return out;
    }

    private static String enc(String s) {
        return s == null ? "" : s;
    }

    private static String firstP(String html, String cls) {
        Matcher m = Pattern.compile("(?is)<p[^>]*class=\"[^\"]*" + Pattern.quote(cls) + "[^\"]*\"[^>]*>(.*?)</p>").matcher(html);
        if (m.find()) {
            return Parse.stripHtml(m.group(1));
        }
        Matcher m2 = Pattern.compile("(?is)<[^>]*class=\"[^\"]*" + Pattern.quote(cls) + "[^\"]*\"[^>]*>(.*?)</[^>]+>").matcher(html);
        if (m2.find()) {
            return Parse.stripHtml(m2.group(1));
        }
        return "";
    }

    /** 打开作业详情：拿正文 + 截止时间（"作答时间: MM-DD HH:MM 至 MM-DD HH:MM"）。 */
    public boolean detail(Assignment a) {
        if (a.url == null || a.url.length() == 0) {
            return false;
        }
        String url = a.url.startsWith("http") ? a.url : "https://mooc1.chaoxing.com" + (a.url.startsWith("/") ? "" : "/") + a.url;
        Http.Resp r = Http.getPc(url, cookie, "https://mooc1.chaoxing.com/");
        Logx.i("detail[" + a.titlePart() + "]: " + r.brief() + " " + url);
        Logx.raw("detail_" + (a.workId.length() > 0 ? a.workId : String.valueOf(a.name.hashCode())), r.body);
        if (!r.ok()) {
            return false;
        }
        checkRisk(r);
        String text = Parse.stripHtml(r.body);
        if (riskBlocked || text.contains("没有此页面访问权限") || text.contains("请先登录")) {
            return false;
        }
        parseTimes(text, a);
        if (a.deadlineMs <= 0L) { parseTimesFromRawHtml(r.body, a); }
        {
            a.courseName = betterCourse(a.courseName, nameFromHtml(r.body));
        }
        Matcher q = Pattern.compile("题量[:：]\\s*(\\d+)").matcher(text);
        Matcher f = Pattern.compile("满分[:：]\\s*(\\d+(?:\\.\\d+)?)").matcher(text);
        String meta = "";
        if (q.find()) {
            meta += "题量 " + q.group(1) + " ";
        }
        if (f.find()) {
            meta += "满分 " + f.group(1);
        }
        String body = Parse.extractMainContent(r.body);
        if (body.length() < 80) {
            body = text;
        }
        body = Parse.cleanDetailText(body);
        if (body.length() > 3000) {
            body = body.substring(0, 3000);
        }
        boolean thin = body.trim().length() < 12;
        if (thin) {
            body = "";
            Logx.i("detail[" + a.titlePart() + "] 正文太少（可能内容在图片/附件里）");
        }
        a.detail = (meta.trim().length() > 0 ? meta.trim() + "\n" : "") + body;
        Logx.i("detail[" + a.titlePart() + "] ok: dl=" + (a.deadlineMs > 0 ? Parse.fmtDateTime(a.deadlineMs) : "?")
                + " text=" + body.length() + (thin ? " (thin)" : ""));
        return true;
    }

    /** 从详情页/列表卡片原始 HTML（含隐藏 input / script JSON）兜底抠截止时间。 */
    static boolean parseTimesFromRawHtml(String html, Assignment a) {
        if (html == null || html.length() == 0) {
            return false;
        }
        Matcher m = Pattern.compile(
                "(?i)(?:endTime|workEndTime|taskendtime|finishTime|limitTime|deadline)[\"']?\\s*[:=]\\s*[\"']?(\\d{10,13}|20\\d{2}\\s*[-/.年]\\s*\\d{1,2}\\s*[-/.月]\\s*\\d{1,2}\\s*日?[\\sT]+\\d{1,2}[:：]\\d{1,2})").matcher(html);
        while (m.find()) {
            String raw = m.group(1).trim().replace('T', ' ');
            Long v = raw.matches("\\d{10,13}") ? normalizeEpoch(Long.parseLong(raw)) : Parse.timeMillis(raw);
            if (v != null && v > 1577836800000L && v < 4102444800000L) {
                a.deadlineMs = v;
                return true;
            }
        }
        return false;
    }

    /** 从详情页/通知正文/列表卡片文本里抠起止时间（支持多种标签、分隔符与相对剩余时间兜底）。 */
    static boolean parseTimes(String text, Assignment a) {
        if (text == null || text.length() == 0) {
            return false;
        }
        // 1) 带年份范围：作答时间/提交时间/开放时间/有效时间：2026-11-27 10:10 至/到/~/— 2026-12-14 10:10
        Matcher y = Pattern.compile(
                "(?:作答时间|提交时间|开放时间|有效时间)[:：]?\\s*(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s+(\\d{1,2})[:：](\\d{1,2})\\s*(?:至|到|~|—|–|-)\\s*(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s+(\\d{1,2})[:：](\\d{1,2})").matcher(text);
        if (y.find()) {
            a.startMs = ymd(Integer.parseInt(y.group(1)), Integer.parseInt(y.group(2)),
                    Integer.parseInt(y.group(3)), Integer.parseInt(y.group(4)), Integer.parseInt(y.group(5)));
            a.deadlineMs = ymd(Integer.parseInt(y.group(6)), Integer.parseInt(y.group(7)),
                    Integer.parseInt(y.group(8)), Integer.parseInt(y.group(9)), Integer.parseInt(y.group(10)));
            return true;
        }
        // 2) 不带年份范围：11-27 10:10 至/到/~ 12-14 10:10
        Matcher m = Pattern.compile(
                "(?:作答时间|提交时间|开放时间|有效时间)[:：]?\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s+(\\d{1,2})[:：](\\d{1,2})\\s*(?:至|到|~|—|–|-)\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s+(\\d{1,2})[:：](\\d{1,2})").matcher(text);
        if (m.find()) {
            a.startMs = guessYear(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)));
            a.deadlineMs = guessYear(Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6)),
                    Integer.parseInt(m.group(7)), Integer.parseInt(m.group(8)));
            return true;
        }
        // 3) 独立开始/截止标签
        Long st = findStart(text);
        Long dl = findDeadline(text);
        boolean got = false;
        if (st != null && st > 0) {
            a.startMs = st;
            got = true;
        }
        if (dl != null && dl > 0) {
            a.deadlineMs = dl;
            got = true;
        }
        // 4) 相对倒计时兜底（如「剩余 2 天 5 小时」「还剩 38 分钟」）
        if (a.deadlineMs <= 0L) {
            Matcher rel = Pattern.compile(
                    "(?:剩余时间|剩余|还剩|距离截止)[^\\d\\n]{0,6}(?:(\\d{1,3})\\s*天)?\\s*(?:(\\d{1,2})\\s*(?:小时|时))?\\s*(?:(\\d{1,2})\\s*(?:分钟|分))?").matcher(text);
            if (rel.find()) {
                String ds = rel.group(1), hs = rel.group(2), ms = rel.group(3);
                if (ds != null || hs != null || ms != null) {
                    long delta = (ds == null ? 0L : Long.parseLong(ds) * 86400000L)
                            + (hs == null ? 0L : Long.parseLong(hs) * 3600000L)
                            + (ms == null ? 0L : Long.parseLong(ms) * 60000L);
                    if (delta > 0L && delta < 365L * 86400000L) {
                        a.deadlineMs = System.currentTimeMillis() + delta;
                        got = true;
                    }
                }
            }
        }
        return got;
    }

    private static Long findStart(String text) {
        Matcher y = Pattern.compile("(?:开始时间|起始时间|发布时间|开始)[:：]?\\s*(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s+(\\d{1,2})[:：](\\d{1,2})").matcher(text);
        if (y.find()) {
            return ymd(Integer.parseInt(y.group(1)), Integer.parseInt(y.group(2)),
                    Integer.parseInt(y.group(3)), Integer.parseInt(y.group(4)), Integer.parseInt(y.group(5)));
        }
        Matcher m = Pattern.compile("(?:开始时间|起始时间|发布时间|开始)[:：]?\\s*([0-9]{1,2}[-/.月][0-9]{1,2}[日]?\\s*[0-9]{1,2}[:：][0-9]{1,2})").matcher(text);
        if (m.find()) {
            return Parse.timeMillis(m.group(1));
        }
        return null;
    }

    private static Long findDeadline(String text) {
        Matcher y = Pattern.compile("(?i)(?:截止时间|结束时间|截止日期|提交截止|作答截止|到期时间|关闭时间|最晚提交|deadline)[:：]?\\s*(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s+(\\d{1,2})[:：](\\d{1,2})").matcher(text);
        if (y.find()) {
            return ymd(Integer.parseInt(y.group(1)), Integer.parseInt(y.group(2)),
                    Integer.parseInt(y.group(3)), Integer.parseInt(y.group(4)), Integer.parseInt(y.group(5)));
        }
        Matcher m = Pattern.compile("(?i)(?:截止时间|结束时间|截止日期|提交截止|作答截止|到期时间|关闭时间|最晚提交|截止|deadline)[:：]?\\s*([0-9]{1,2}[-/.月][0-9]{1,2}[日]?\\s*[0-9]{1,2}[:：][0-9]{1,2})").matcher(text);
        if (m.find()) {
            return Parse.timeMillis(m.group(1));
        }
        return null;
    }

    /** 完整年月日 时分 → 毫秒。 */
    private static long ymd(int year, int mo, int day, int h, int mi) {
        Calendar c = Calendar.getInstance();
        c.setLenient(true);
        c.set(year, mo - 1, day, h, mi, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** "11-27 10:10" 补年份：比“现在-180 天”还早的，算下一年（跨年的 1 月截止）。 */
    private static long guessYear(int mo, int day, int h, int mi) {
        Calendar now = Calendar.getInstance();
        int year = now.get(Calendar.YEAR);
        Calendar c = Calendar.getInstance();
        c.setLenient(true);
        c.set(year, mo - 1, day, h, mi, 0);
        c.set(Calendar.MILLISECOND, 0);
        long t = c.getTimeInMillis();
        if (t < System.currentTimeMillis() - 180L * 86400000L) {
            c.set(year + 1, mo - 1, day, h, mi, 0);
            t = c.getTimeInMillis();
        }
        return t;
    }

    // ---------------------------------------------------------------- 通知兜底

    /**
     * 课程通知兜底：老师发的"作业通知"里通常直接带 课程名称/作业名称/开始时间/结束时间，
     * 这条路径和作业列表互相独立，列表接口失灵时仍能拿到一部分作业。
     */
    public List<Assignment> noticeWorks() {
        List<Assignment> out = new ArrayList<Assignment>();
        String form = "type=0&notice_type=0&lastValue=&sort=0&folderUUID=&kw=&pageSize=40";
        Http.Resp r = Http.postFormPc(NOTICE_LIST, cookie, "https://notice.chaoxing.com/pc/notice/myNotice", form);
        Logx.i("notice: " + r.brief());
        Logx.raw("notice_list", r.body);
        if (!r.ok()) {
            return out;
        }
        checkRisk(r);
        try {
            JSONObject o = new JSONObject(r.body);
            JSONObject n = o.optJSONObject("notices");
            JSONArray list = n == null ? null : n.optJSONArray("list");
            if (list == null) {
                Logx.w("notice: no list field");
                return out;
            }
            for (int i = 0; i < list.length(); i++) {
                JSONObject it = list.optJSONObject(i);
                if (it == null) {
                    continue;
                }
                Assignment a = parseNotice(it.optString("title", ""), it.optString("content", ""));
                if (a == null) {
                    continue;
                }
                a.workId = it.optString("uuid", "");
                out.add(a);
            }
        } catch (Exception e) {
            Logx.w("notice parse: " + e);
        }
        Logx.i("notice works: " + out.size());
        return out;
    }

    /** 纯函数：一条课程通知 → 一个作业（不是作业通知就返回 null），便于离线测试。 */
    static Assignment parseNotice(String title, String contentHtml) {
        String t = title == null ? "" : title.trim();
        String text = t + "\n" + Parse.stripHtml(contentHtml);
        if (!Parse.containsAny(text, "作业", "截止", "结束时间")) {
            return null;
        }
        Assignment a = new Assignment();
        // 字段可能全挤在一行（真机日志里见过），先按字段名切成多行再取值，并二次截断防贪婪
        String labeled = Parse.splitLabels(text);
        a.courseName = cutAtLabel(orEmpty(Parse.first(labeled, "(?m)^[ \\t]*课程名称[:：][ \\t]*([^\\n]{1,40})")));
        a.name = cutAtLabel(orEmpty(Parse.first(labeled, "(?m)^[ \\t]*作业名称[:：][ \\t]*([^\\n]{1,60})")));
        if (a.name.length() == 0) {
            a.name = titleFromNotice(t);
        }
        if (a.courseName.length() == 0) {
            a.courseName = orEmpty(Parse.first(t, "《([^》]{1,40})》"));
        }
        if (courseNameScore(a.courseName, text) < 0) {
            String fromTitle = orEmpty(Parse.first(t, "《([^》]{1,40})》"));
            if (fromTitle.length() > 0 && courseNameScore(fromTitle, text) > courseNameScore(a.courseName, text)) {
                a.courseName = fromTitle;
            }
        }
        if (courseNameScore(a.courseName, text) < 0) {
            Logx.i("notice: drop teacher-like course name [" + a.courseName + "]");
            a.courseName = "";
        }
        parseTimes(labeled, a);
        if (a.deadlineMs <= 0 || a.name.length() == 0) {
            return null;
        }
        a.status = "通知";
        a.detail = text.length() > 3000 ? text.substring(0, 3000) : text;
        return a;
    }

    /** 标题形如「作业：《高等数学（同济版）B（1）》新建作业20261126115704」，取书名号后面的部分。 */
    private static String titleFromNotice(String title) {
        String s = title == null ? "" : title.trim();
        String after = Parse.first(s, "》\\s*([^》\\n]{1,60})$");
        if (after != null && after.trim().length() > 0) {
            return after.trim();
        }
        return s;
    }

    /** 兜底：字段值里如果又粘上了别的字段名，从那个字段名处截断。 */
    private static String cutAtLabel(String s) {
        if (s == null) {
            return "";
        }
        String v = s.trim();
        String[] labels = {"课程名称", "作业名称", "开始时间", "结束时间", "截止时间", "发布时间"};
        for (String k : labels) {
            int i = v.indexOf(k);
            if (i > 0) {
                v = v.substring(0, i).trim();
            }
        }
        return v;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    /** 把通知里抠出来的作业合并进列表，按「截止时间+作业名」去重。 */
    private void mergeNotices(List<Assignment> out) {
        if (riskBlocked) {
            return;
        }
        List<Assignment> ns = noticeWorks();
        int added = 0;
        for (Assignment a : ns) {
            boolean dup = false;
            for (Assignment b : out) {
                if (sameAssignment(a, b)) {
                    dup = true;
                    // 通知里带的课程名通常更准，顺手补到列表那条上
                    if (courseNameScore(a.courseName, null) > courseNameScore(b.courseName, null)) {
                        b.courseName = a.courseName;
                    }
                    break;
                }
            }
            if (!dup) {
                out.add(a);
                added++;
            }
        }
        Logx.i("notice merge: +" + added + " / " + ns.size());
    }

    /** 两个条目是不是同一份作业（App 接口 / 网页 / 通知三条路会重复）。 */
    static boolean sameAssignment(Assignment a, Assignment b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.key.startsWith("manual:") || b.key.startsWith("manual:")) {
            return a.key.equals(b.key);
        }
        String cidA = a.courseId == null ? "" : a.courseId.trim();
        String cidB = b.courseId == null ? "" : b.courseId.trim();
        if (!cidA.isEmpty() && !cidB.isEmpty() && !cidA.equals(cidB)) {
            return false;
        }
        boolean na = isNotice(a);
        boolean nb = isNotice(b);
        String wa = a.workId == null ? "" : a.workId.trim();
        String wb = b.workId == null ? "" : b.workId.trim();
        // 通知条目的 workId 是 notice uuid，绝不能拿它和作业 workId 直接比对否决配对！
        if (na == nb && wa.length() > 0 && wb.length() > 0) {
            return wa.equals(wb);
        }
        // 同一门课常常有多项作业在同一分钟截止，时间或部分标题均不足以判重。
        String name = bare(a.name);
        if (name.isEmpty() || !name.equals(bare(b.name))) {
            return false;
        }
        String ca = bare(a.courseName);
        String cb = bare(b.courseName);
        boolean sameCourse = (!cidA.isEmpty() && cidA.equals(cidB)) || (!ca.isEmpty() && ca.equals(cb));
        if (na == nb) {
            return sameCourse && a.deadlineMs == b.deadlineMs;
        }
        if (a.deadlineMs <= 0 || b.deadlineMs <= 0) {
            return false;
        }
        if (Math.abs(a.deadlineMs - b.deadlineMs) > 120000L) {
            return false;
        }
        // 部分通知把教师姓名写进课程字段，此时仍要求标题和截止时间都吻合。
        return sameCourse || ca.isEmpty() || cb.isEmpty()
                || (courseNameScore(ca, null) < 4) != (courseNameScore(cb, null) < 4);
    }

    /** 比较名字时把所有空白都去掉（真机数据里同一个名字常有空格差异）。 */
    static String bare(String s) {
        return Parse.oneLine(s).replaceAll("\\s+", "");
    }

    /** 通知那条（状态＝通知）只是补漏用的，信息通常比作业列表少。 */
    static boolean isNotice(Assignment a) {
        return a != null && "通知".equals(a.status);
    }

    /** 去重：同一份作业只留一条；通知那条输给作业列表那条。 */
    static void dedupeAssignments(List<Assignment> list) {
        if (list == null || list.size() < 2) {
            return;
        }
        List<Assignment> keep = new ArrayList<Assignment>();
        for (Assignment a : list) {
            int at = -1;
            for (int i = 0; i < keep.size(); i++) {
                if (sameAssignment(a, keep.get(i))) {
                    at = i;
                    break;
                }
            }
            if (at < 0) {
                keep.add(a);
            } else {
                Assignment cur = keep.get(at);
                boolean better;
                if (isNotice(cur) && !isNotice(a)) {
                    better = true;
                } else if (!isNotice(cur) && isNotice(a)) {
                    better = false;
                } else {
                    better = infoScore(a) > infoScore(cur);
                }
                Assignment win = better ? a : cur;
                Assignment lose = better ? cur : a;
                // 课程名哪边更像课程名就用哪边（通知那条常常才是真课程名，作业列表那条可能是老师名）
                if (courseNameScore(lose.courseName, null) > courseNameScore(win.courseName, null)) {
                    win.courseName = lose.courseName;
                }
                if ((win.name == null || win.name.trim().length() == 0) && lose.name != null) {
                    win.name = lose.name;
                }
                if ((win.cover == null || win.cover.length() == 0) && lose.cover != null) {
                    win.cover = lose.cover;
                }
                if (better) {
                    keep.set(at, a);
                }
            }
        }
        list.clear();
        list.addAll(keep);
    }

    private static int infoScore(Assignment a) {
        int s = 0;
        if (a.detail != null && a.detail.trim().length() > 0) {
            s += 2;
        }
        if (a.summary != null && a.summary.trim().length() > 0) {
            s += 2;
        }
        if (a.courseName != null && a.courseName.trim().length() > 0) {
            s += 1;
        }
        if (a.startMs > 0) {
            s += 1;
        }
        if (a.deadlineMs > 0) {
            s += 2;
        }
        return s;
    }

    // ---------------------------------------------------------------- 汇总

    /** 热身：先用同一 Cookie 打开一次 mooc1 页面，让服务端重新签发票据（route/k8s 等）。 */
    private void warmup() {
        if (cookie.length() == 0) {
            return;
        }
        try {
            Http.Resp r = Http.getPc("https://mooc1.chaoxing.com/mooc-ans/", cookie, "https://i.chaoxing.com/");
            Logx.i("warmup: " + r.brief());
        } catch (Exception e) {
            Logx.w("warmup: " + e);
        }
        pace();
    }

    /** 从学习通个人页抓昵称（以及能找到的头像），存进 Prefs；失败不影响同步。 */
    public void whoAmI(Prefs p, Flow.Progress cb) {
        try {
            pace();
            Http.Resp r = Http.getPc("https://i.chaoxing.com/base", cookie, "https://i.chaoxing.com/");
            if (!r.ok() || r.body == null || r.body.length() == 0) {
                Logx.w("whoAmI: http " + r.code + " len=" + (r.body == null ? 0 : r.body.length()));
                return;
            }
            String name = "";
            String[] pats = new String[]{
                    "(?is)<span[^>]*class\\s*=\\s*[\"'][^\"']*(?:user-?name|userName|nick-?name|nickname)[^\"']*[\"'][^>]*>([^<]{1,30})<",
                    "(?is)<p[^>]*class\\s*=\\s*[\"'][^\"']*(?:user-?name|nickname)[^\"']*[\"'][^>]*>([^<]{1,30})<",
                    "(?is)<(?:h3|h4)[^>]*class\\s*=\\s*[\"'][^\"']*name[^\"']*[\"'][^>]*>([^<]{1,30})<"
            };
            for (String ptn : pats) {
                String v = Parse.first(r.body, ptn);
                if (v != null && v.trim().length() > 0) {
                    name = Parse.stripHtml(v).trim();
                    break;
                }
            }
            if (name.length() >= 1 && name.length() <= 30) {
                p.userName = name;
                Logx.i("whoAmI name=" + name);
            }
            String avatar = Parse.first(r.body, "(?i)(?:src|data-src)\\s*=\\s*[\"'](https?://photo\\.chaoxing\\.com[^\"']*)[\"']");
            if (avatar == null || avatar.trim().length() == 0) {
                avatar = Parse.first(r.body, "(?i)(?:src|data-src)\\s*=\\s*[\"'](https?://[^\"']*chaoxing[^\"']*(?:avatar|portrait|photo)[^\"']*)[\"']");
            }
            if (avatar != null && avatar.trim().length() > 0) {
                String au = avatar.trim();
                if (au.startsWith("http://")) {
                    au = "https://" + au.substring(7);
                }
                p.userAvatar = au;
                Logx.i("whoAmI avatar found");
            }
            p.save();
        } catch (Exception e) {
            Logx.w("whoAmI failed: " + e);
        }
    }
    public List<Assignment> fetchAll(Prefs p, Context ctx, Flow.Progress cb) {
        List<Assignment> out = new ArrayList<Assignment>();
        List<Course> courses = new ArrayList<Course>();
        whoAmI(p, cb);
        if (cb != null) {
            cb.step("尝试 App 接口（一次拿全部作业）…", 8);
        }
        List<Assignment> gas = gasTasks();
        if (!gas.isEmpty()) {
            source = "app";
            partial = !appListComplete;
            out.addAll(gas);
            Logx.i("fetchAll via app api: " + out.size());
        } else {
            source = "web";
            if (cb != null) {
                cb.step("App 接口不通，改走网页接口…", 8);
            }
            warmup();
            courses = courses();
            if (courses.isEmpty()) {
                partial = true;
                Logx.w("no courses; risk=" + riskBlocked);
            } else {
                int idx = 0;
                for (Course c : courses) {
                    idx++;
                    if (riskBlocked) {
                        Logx.w("stop: risk blocked");
                        break;
                    }
                    if (cb != null) {
                        cb.step("课程 " + idx + "/" + courses.size() + "：" + c.name, 10 + idx * 50 / Math.max(1, courses.size()));
                    }
                    boolean ok = middle(c);
                    if (!ok) {
                        Logx.w("middle failed for " + c.name + "，尝试用页面 enc 兜底");
                    }
                    List<Assignment> ws = works(c);
                    out.addAll(ws);
                    pace(); // 课间歇一下（温和模式 1.1–1.6s），避免风控
                }
                Logx.i("fetchAll via web: " + out.size() + " courses=" + courses.size());
            }
        }
        if (riskBlocked) {
            Logx.w("skip notices: risk blocked");
        } else {
            if (cb != null) {
                cb.step("再翻一下课程通知，补漏…", 62);
            }
            mergeNotices(out);
        }
        dedupeAssignments(out);
        // 课程名交给大模型判定（结果带缓存，同一批文字只问一次）
        CourseNamer.refine(p, courses, out);
        Logx.i("fetchAll total: " + out.size() + " source=" + source);
        Logx.i("course summary: " + courseSummary(out));
        return out;
    }
}
