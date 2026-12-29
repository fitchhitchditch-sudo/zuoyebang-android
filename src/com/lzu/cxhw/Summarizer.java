package com.lzu.cxhw;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 大模型：作业要点总结 + 课程名识别。OpenAI 兼容 /chat/completions，失败一律返回空、不影响主流程。 */
public final class Summarizer {

    /** 内置 Key：包里只放混淆后的字节（见 {@link Secrets}），dex 里搜不到明文。 */
    public static String builtinKey() {
        return Secrets.llmKey();
    }

    private Summarizer() {
    }

    public static String summarize(Prefs p, Assignment a) {
        if (!p.llmEnabled) {
            return "";
        }
        String src = a.detail;
        if (src == null || src.trim().length() < 30) {
            src = a.name;
        }
        if (src == null || src.trim().length() < 5) {
            return "";
        }
        if (src.length() > 6000) {
            src = src.substring(0, 6000);
        }
        String user = "下面是老师布置的作业（学习通网页正文，可能混着按钮文字）。"
                + "只输出「要做什么 + 交什么/格式要求」，最多 4 行、不超过 120 字：\n"
                + "- 不要写：附件能打开几次、运行环境或软件版本、平台介绍、「原文有没有写明」这类判断；\n"
                + "- 若原文没有可执行的要求，就输出空字符串，不要自己解释。\n\n【课程】" + a.courseName
                + "\n【作业名】" + a.name
                + "\n【截止】" + (a.deadlineMs > 0 ? Parse.fmtDateTime(a.deadlineMs) : "未写明")
                + "\n【原文】\n" + src;
        String text = chat(p, "你是中国大学生的作业整理助手。输出简体中文，只写能直接照着做的事，不要客套话，不要编造原文没有的信息。", user, 700);
        text = text == null ? "" : text.trim();
        if (text.length() == 0 || Parse.looksLikeNoise(text)) {
            Logx.i("llm: summary filtered as noise/empty");
            return "";
        }
        if (text.length() > 200) {
            text = text.substring(0, 200) + "…";
        }
        return text;
    }

    /**
     * 课程名识别：把「候选文字 + 该候选下面的作业名」交给模型，让它判断哪些是真正的课程名。
     * 返回原始文字 -> 课程名（"-" 表示不是课程名，解析成空串）；失败返回空 map。
     */
    public static Map<String, String> identifyCourses(Prefs p, List<String> candidates, List<String> hints) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (!p.llmEnabled || candidates == null || candidates.isEmpty()) {
            return out;
        }
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (int i = 0; i < candidates.size(); i++) {
            String c = candidates.get(i);
            if (c == null || c.trim().length() == 0) {
                continue;
            }
            n++;
            String h = hints != null && i < hints.size() ? hints.get(i) : "";
            sb.append(n).append(". ").append(c.trim());
            if (h != null && h.trim().length() > 0) {
                sb.append("　（该组作业：").append(h.trim()).append("）");
            }
            sb.append('\n');
        }
        if (n == 0) {
            return out;
        }
        String user = "下面是学习通页面里抓到的「课程相关文字」，每行格式为：序号. 文字（可能带该组作业名）。\n"
                + "文字可能是：课程名、任课老师姓名、通知横幅（如「功能升级通知」「在线学习诚信承诺书」）、按钮文字。\n"
                + "请为每一行判断真正的课程名并输出，规则：\n"
                + "1) 每行输出「序号. 结果」，不要输出别的解释；\n"
                + "2) 如果该文字本来就是课程名，原样输出；\n"
                + "3) 如果文字只有 2~4 个汉字、像老师名，**不要原样输出老师名**："
                + "请根据括号里的作业名推断科目，输出教材式的课程名，例如作业有「二烯烃+周环反应」→「有机化学」、"
                + "「普通物理」「力学」「电磁学」→「普通物理（理工版）」、「Python」「数据科学」→「Python与数据科学实践」；"
                + "推断不出就输出 -；\n"
                + "4) 如果是通知/横幅/按钮文字，同样按括号里的作业名推断，推断不出输出 -；\n"
                + "5) 课程名保持简短（最多 20 字），不要加书名号，不要带「老师」「任课」等字样。\n\n" + sb;
        String reply = chat(p,
                "你是学习通（超星）课程名识别助手，熟悉中国大学课程命名（如「高等数学（同济版）B（1）」「有机化学（1/2）」「普通物理（理工版）」）。只输出编号和结果。",
                user, 800);
        return parseCourseMap(reply, candidates);
    }

    /** 解析模型回复：每行「序号. 名字」或「序号|名字」；"-" 解析成空串。 */
    public static Map<String, String> parseCourseMap(String reply, List<String> candidates) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (reply == null || candidates == null) {
            return out;
        }
        String[] lines = reply.split("[\\r\\n]+");
        for (String line : lines) {
            String t = line.trim();
            if (t.length() == 0) {
                continue;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("^\\s*(\\d{1,3})\\s*[.、|:：)]\\s*(.{0,40})$").matcher(t);
            if (!m.find()) {
                continue;
            }
            int idx;
            try {
                idx = Integer.parseInt(m.group(1)) - 1;
            } catch (NumberFormatException e) {
                continue;
            }
            if (idx < 0 || idx >= candidates.size()) {
                continue;
            }
            String raw = candidates.get(idx);
            if (raw == null) {
                continue;
            }
            String v = m.group(2).trim();
            // 模型爱用「」『』《》【】〔〕（）这类括号把名字整个包起来：只剥「整名被一对括号包住」的情况，
            // 绝不单边削尾部 —— 否则「有机化学（1/2）」的右括号会被当垃圾吃掉。
            String[][] pairs = {{"\"", "\""}, {"'", "'"}, {"“", "”"}, {"‘", "’"},
                    {"《", "》"}, {"「", "」"}, {"『", "』"}, {"【", "】"}, {"〔", "〕"}, {"（", "）"}};
            boolean again = true;
            while (again && v.length() >= 2) {
                again = false;
                for (String[] pr : pairs) {
                    if (v.length() >= pr[0].length() + pr[1].length()
                            && v.startsWith(pr[0]) && v.endsWith(pr[1])) {
                        v = v.substring(pr[0].length(), v.length() - pr[1].length()).trim();
                        again = true;
                    }
                }
            }
            v = v.trim();
            if (v.equals("-") || v.equals("—") || v.equals("－") || v.length() == 0) {
                v = "";
            }
            if (v.length() > 20) {
                v = v.substring(0, 20);
            }
            out.put(raw.trim(), v);
        }
        return out;
    }

    /** 底层：一次 chat/completions，失败返回空串。 */
    /** 离线兜底文案：6 档 × 2 条，越往后越凶；{left} 会被替换成「还剩 X」。 */
    public static final String[] NAG_FALLBACK = {
            "还剩 {left}，现在打开文档还来得及。",
            "还剩 {left}，别人已经动笔了，你还在等什么？",
            "还剩 {left}，再拖下去就真写不完了。",
            "还剩 {left}，别人这门课都预习完了，就你还没开始。",
            "只剩 {left}，你确定要拖到最后一分钟？",
            "只剩 {left}，现在关掉短视频，还来得及。",
            "只剩 {left}，群里在问答案的人不是别人，就是你。",
            "只剩 {left}，你想交还是想挂？自己选。",
            "最后 {left}，别人都交了，你还在看这条通知。",
            "最后 {left}，现在不写，今晚就别睡了。",
            "最后 {left}，立刻打开文档，别再看手机了。",
            "最后 {left}，现在、马上、开始写。"
    };

    /**
     * 生成 12 条「越来越凶」的催命通知文案（6 档 × 2 条）。
     * 失败/没开大模型时用内置兜底，保证功能可用。
     */
    public static String[] nagLines(Prefs p, String course, String name, long deadlineMs) {
        String[] fallback = NAG_FALLBACK.clone();
        if (p == null || !p.llmEnabled) {
            return fallback;
        }
        try {
            String user = "作业：《" + safe(name) + "》\n课程：" + safe(course)
                    + "\n截止：" + (deadlineMs > 0 ? Parse.fmtDateTime(deadlineMs) : "未写明")
                    + "\n" + Stats.context(p)
                    + "\n请写 12 条手机通知文案，按离截止还剩的时间分 6 档，每档 2 条：\n"
                    + "第 1 档（还剩 3~8 小时）不耐烦；第 2 档（1~3 小时）开始催；第 3 档（30~60 分钟）施压；"
                    + "第 4 档（15~30 分钟）用同伴对比和最后通牒；第 5 档（5~15 分钟）近乎吼；第 6 档（5 分钟内）最后通牒。"
                    + "\n要求：每条 ≤30 个字；可用 {left} 占位剩余时间；学多邻国那种阴阳怪气 + 同龄人对比"
                    + "（「别人已经…」「就你还没…」「这门课就你没动」）；不骂脏话、不人身攻击、最多一个 emoji；"
                    + "\n只输出 12 行，每行以「1. 」这样的序号开头，不要解释。";
            String text = chat(p, "你是学生手机里的作业催命通知写手，风格短、狠、具体，像多邻国猫头鹰：阴阳怪气、拿同伴对比，但不脏、不侮辱人格。只输出清单，不要客套。", user, 700, 0.9);
            if (text == null) {
                return fallback;
            }
            java.util.ArrayList<String> out = new java.util.ArrayList<String>();
            for (String raw : text.split("\n")) {
                String s = raw.trim();
                if (s.length() == 0) {
                    continue;
                }
                s = s.replaceFirst("^\\d{1,2}\\s*[\\.、,，:：\\)]\\s*", "");
                s = s.replaceFirst("^[-*·]\\s*", "");
                if (s.length() < 4) {
                    continue;
                }
                if (s.length() > 40) {
                    s = s.substring(0, 40);
                }
                out.add(s);
                if (out.size() >= 12) {
                    break;
                }
            }
            if (out.size() < 8) {
                Logx.i("nag lines: too few (" + out.size() + "), use fallback");
                return fallback;
            }
            String[] arr = new String[out.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = out.get(i);
            }
            return arr;
        } catch (Throwable t) {
            Logx.w("nag lines failed: " + t);
            return fallback;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    // ===== 已写完证明：判相关性 + 表扬 / 斥责 =====

    /** 判断 OCR 出来的内容是否在写这门作业（true=相关；无法判断时按相关处理，别冤枉人）。 */
    public static boolean proofRelated(Prefs p, String course, String name, String detail, String ocr) {
        String text = ocr == null ? "" : ocr.trim();
        if (text.length() < 6) {
            return false;
        }
        if (p == null || !p.llmEnabled) {
            return keywordRelated(course, name, detail, text);
        }
        try {
            String user = "作业：《" + safe(name) + "》\n课程：" + safe(course)
                    + "\n作业要求片段：" + safe(detail).substring(0, Math.min(600, safe(detail).length()))
                    + "\n学生拍照识别出的文字：\n" + text.substring(0, Math.min(1500, text.length()))
                    + "\n只回答一个词：相关 或 无关。判断标准：这段文字是不是在解答/完成这门课的这份作业"
                    + "（有题目、步骤、答案、公式、笔记都算相关；对于数学/高数/线代/概率/物理/化学等理工科作业，手写公式或推导经免费 OCR 识别常出现符号残缺、乱码数字或只认出「解/证/答/= /sin/cos/lim/dx」等片段，只要看出是在做题演算就判相关；只有明显拍到桌面、聊天记录、风景、空白或其他无关科目才判无关）。";
            String r = chat(p, "你是严格但公正的作业审核员，只输出「相关」或「无关」两个词之一。", user, 16);
            if (r != null) {
                String t = r.trim();
                if (t.contains("无关")) {
                    return false;
                }
                if (t.contains("相关")) {
                    return true;
                }
            }
            Logx.i("proof judge: unexpected reply, fallback keyword");
            return keywordRelated(course, name, detail, text);
        } catch (Throwable t) {
            Logx.w("proof judge failed: " + t);
            return keywordRelated(course, name, detail, text);
        }
    }

    private static boolean keywordRelated(String course, String name, String detail, String ocr) {
        String hay = ocr == null ? "" : ocr;
        String src = (safe(course) + " " + safe(name) + " " + safe(detail)).replaceAll("\\s+", "");
        int hit = 0;
        for (int i = 0; i + 1 < src.length() && i < 120; i++) {
            String t = src.substring(i, i + 2);
            if (t.trim().length() < 2) {
                continue;
            }
            if (hay.contains(t)) {
                hit++;
                if (hit >= 2) {
                    return true;
                }
            }
        }
        String cn = safe(course) + " " + safe(name);
        if (cn.matches(".*(数学|高数|线代|代数|概率|微积分|复变|物理|化学|方程|力学|几何|统计|分析).*")
                && hay.matches("(?is).*(?:[=＋+×÷∫∑lim]|\\b(?:sin|cos|tan|ln|log|exp|dx|dy)\\b|解[:：]?|证明|答[:：]?).*")) {
            return true;
        }
        return false;
    }

    private static final String[] PRAISE_STYLES = new String[]{
            "傲娇但真心佩服的直系学长：嘴上淡淡的，细节里藏着认可",
            "深夜并肩肝作业的搭子：有画面感、接地气、像刚合上笔盖的击掌",
            "幽默脱口秀点评员：用一句轻巧有趣的比喻夸他这次的执行力",
            "冷静的数据复盘派：结合提前时长和连续记录，客观点出他正在建立的复利",
            "温柔细腻的书桌旁白：带一点文学感，肯定这份不被催促的自律",
            "热血电竞解说腔：把按时交作业解说成一次漂亮的提前拆塔/精准运营",
            "惜字如金的学术大佬：短促、克制、有分量，让人看完心里暗爽"
    };

    private static final String[] CHEAT_STYLES = new String[]{
            "黑色幽默反讽：笑里藏刀，点破「骗过了进度条，骗不过期末卷」",
            "恨铁不成钢的室友摊牌：直白、戳心，像同寝室的人实在看不下去了",
            "冷静现实派解剖：不吼不叫，只把考场翻车和习惯性逃避的账算清楚",
            "未来自己的穿越忠告：站在毕业前夜回头看此刻敷衍的一页作业",
            "犀利反问直击逃避：用一连串精准问题让他自己答不上来",
            "毒舌但靠谱的学霸：嫌弃他抄，同时甩出一个立刻能动手的补救步骤"
    };

    private static final String[] FAKE_STYLES = new String[]{
            "一眼识破的毒舌侦探：像拆穿拙劣魔术一样点出这张图不对题",
            "哭笑不得的吐槽搭档：调侃他连糊弄都懒得找张像样的图",
            "冷面无情的考官：简短有力，直接打回重拍",
            "戏剧感拉满的抓包现场：调侃他试图对 AI 施展障眼法失败",
            "恨铁不成钢的直球提醒：戳破自欺欺人，催他去拍真正写完的那页"
    };

    private static String timePeriod() {
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (h < 5) {
            return "凌晨";
        }
        if (h < 8) {
            return "清晨";
        }
        if (h < 12) {
            return "上午";
        }
        if (h < 14) {
            return "中午";
        }
        if (h < 18) {
            return "下午";
        }
        if (h < 22) {
            return "晚上";
        }
        return "深夜";
    }

    /** 独立完成：多视角、高多样性的个性评价（越早完成越有层次感）。 */
    public static String proofPraise(Prefs p, String name, long earlyMs) {
        String fallback = pick(PRAISE_POOL);
        if (p == null || !p.llmEnabled) {
            return fallback;
        }
        try {
            String style = pick(PRAISE_STYLES);
            String timing;
            long h = earlyMs / 3600000L;
            if (earlyMs <= 0) {
                timing = "压哨刚到截止完成";
            } else if (h >= 48) {
                timing = "足足提前 " + (h / 24) + " 天 " + (h % 24) + " 小时完成";
            } else if (h >= 1) {
                timing = "提前 " + h + " 小时完成";
            } else {
                timing = "提前 " + Math.max(1L, earlyMs / 60000L) + " 分钟卡点完成";
            }
            String user = "作业：《" + safe(name) + "》\n当前时段：" + timePeriod()
                    + "\n完成节奏：" + timing + "\n" + Stats.context(p)
                    + "\n本次指定人设与风格：" + style
                    + "\n要求：\n"
                    + "1) 写 45~85 字的第二人称评价，务必结合这份作业名、当前时段、提前幅度或连续记录里的具体细节；\n"
                    + "2) 禁用套话开头（禁止出现「你真棒」「做得不错」「继续加油」「这条真写完了」）；\n"
                    + "3) 如果压哨完成，调侃一句「极限操作」并顺带提醒下次留点余量；提前很多就给出有新意的赞叹；\n"
                    + "4) 直接输出正文，不要加引号、不要写人设名。";
            String r = chat(p, "你是一位文风鲜活、绝不重复自己的大学学习搭档，擅长根据不同人设写出有画面感和记忆点的短评。", user, 260, 0.95);
            if (r != null && r.trim().length() >= 8) {
                return trim(r, 150);
            }
            return fallback;
        } catch (Throwable t) {
            Logx.w("proof praise failed: " + t);
            return fallback;
        }
    }

    /** 不是自己写的：多角度扎心反问 + 具体补救动作，不重复模板。 */
    public static String proofScoldCheat(Prefs p, String name) {
        String fallback = pick(CHEAT_POOL);
        if (p == null || !p.llmEnabled) {
            return fallback;
        }
        try {
            String style = pick(CHEAT_STYLES);
            String user = "作业：《" + safe(name) + "》（当前时段：" + timePeriod() + "）。\n"
                    + "学生上传了作业照片，但承认不是自己独立完成的。\n"
                    + "本次指定角度：" + style + "\n"
                    + "要求：\n"
                    + "1) 写 50~90 字，语气锋利、有真实痛感，切忌说教套话（禁止用「你骗的不是这个App」这种老梗）；\n"
                    + "2) 结尾必须给一个极具体的立刻行动（例如「合上答案，挑最难那道自己推一遍」）；\n"
                    + "3) 不骂脏话、不侮辱人格，直接输出正文，不加引号。";
            String r = chat(p, "你是擅长一针见血点醒拖延/抄作业大学生的毒舌导师，每次切入角度都全新，锋利但有分寸。", user, 280, 0.95);
            if (r != null && r.trim().length() >= 8) {
                return trim(r, 160);
            }
            return fallback;
        } catch (Throwable t) {
            Logx.w("proof scold cheat failed: " + t);
            return fallback;
        }
    }

    /** 照片跟作业无关：花式抓包拆穿，要求重拍。 */
    public static String proofScoldFake(Prefs p, String name) {
        String fallback = pick(FAKE_POOL);
        if (p == null || !p.llmEnabled) {
            return fallback;
        }
        try {
            String style = pick(FAKE_STYLES);
            String user = "作业：《" + safe(name) + "》（当前时段：" + timePeriod() + "）。\n"
                    + "学生上传的照片经 OCR 识别与这份作业完全无关。\n"
                    + "本次指定风格：" + style + "\n"
                    + "要求：写 35~70 字，鲜活拆穿他在拿无关图片糊弄，催他去拍真正写完的那页；不骂脏话、不侮辱人格，别套模板，直接输出正文。";
            String r = chat(p, "你是眼光毒辣又有点幽默感的作业审核员，专治拿无关图片糊弄过关。", user, 220, 0.95);
            if (r != null && r.trim().length() >= 8) {
                return trim(r, 130);
            }
            return fallback;
        } catch (Throwable t) {
            Logx.w("proof scold fake failed: " + t);
            return fallback;
        }
    }

    /** 给小组件右半边的一句话（结合连续天数/最近截止），失败返回空串。 */
    public static String cheerForWidget(Prefs p, String course, String name, long deadlineMs) {
        String local = Stats.localCheer(p, deadlineMs);
        if (p == null || !p.llmEnabled) {
            return local;
        }
        try {
            String user = "作业：《" + safe(name) + "》" + (course.length() > 0 ? "（" + safe(course) + "）" : "")
                    + "\n当前时段：" + timePeriod()
                    + "\n" + Stats.context(p)
                    + "\n最近一条截止：" + (deadlineMs > 0 ? Parse.fmtDateTime(deadlineMs) : "未知")
                    + "\n写一句话放在桌面小组件右半边催他去写作业：≤28 字，结合时段、连续天数和还剩多久，"
                    + "有趣、鲜活、不老套，越接近截止越急、提前越多越俏皮；最多一个 emoji。只输出这句话。";
            String r = chat(p, "你是他手机桌面上那个有梗、嘴替感拉满的催作业搭子，话短、准、不重复。", user, 90, 0.9);
            if (r != null && r.trim().length() >= 6) {
                return trim(r, 40);
            }
            return local;
        } catch (Throwable t) {
            Logx.w("cheer widget failed: " + t);
            return local;
        }
    }

    private static String trim(String s, int max) {
        String t = s == null ? "" : s.trim().replace("\r", "");
        if (t.length() > max) {
            t = t.substring(0, max);
        }
        return t;
    }

    private static String chat(Prefs p, String system, String user, int maxTokens) {
        return chat(p, system, user, maxTokens, 0.2);
    }

    private static String chat(Prefs p, String system, String user, int maxTokens, double temperature) {
        if (p.llmKey == null || p.llmKey.trim().length() < 8) {
            return "";
        }
        try {
            JSONArray msgs = new JSONArray();
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", system);
            msgs.put(sys);
            JSONObject usr = new JSONObject();
            usr.put("role", "user");
            usr.put("content", user);
            msgs.put(usr);

            JSONObject body = new JSONObject();
            body.put("model", p.llmModel);
            body.put("messages", msgs);
            body.put("temperature", temperature);
            body.put("max_tokens", maxTokens);
            body.put("stream", false);

            String base = p.llmBase == null ? "" : p.llmBase.trim();
            if (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            if (!base.endsWith("/chat/completions")) {
                base = base + "/chat/completions";
            }
            Http.Resp r = Http.postJson(base, p.llmKey.trim(), body.toString());
            if (r.body == null || r.body.length() == 0) {
                Logx.w("llm: empty resp " + r.brief());
                return "";
            }
            if (!r.ok()) {
                Logx.w("llm: " + r.brief());
                return "";
            }
            JSONObject o = new JSONObject(r.body);
            JSONArray choices = o.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                Logx.w("llm: no choices");
                return "";
            }
            JSONObject m = choices.getJSONObject(0).optJSONObject("message");
            String text = m == null ? "" : m.optString("content", "");
            return text == null ? "" : text.trim();
        } catch (Exception e) {
            Logx.w("llm error: " + e);
            return "";
        }
    }
    private static final String[] PRAISE_POOL = new String[]{
            "这条真写完了。你已经连续交上来了，别让这条断了，接着来。",
            "写完了就是写完了，谁也拿不走。你手上正在攒一种别人没有的东西：能坐得住。",
            "这次比截止早不少。你不是运气好，是你提前动手了，下次照这么干。",
            "又清掉一条。你现在做的事很朴素——交作业，但能一直交的人没几个。",
            "这条完成得漂亮。别急着庆祝，打开下一条，趁这股劲还在。",
            "你正在把「写作业」从一件难事变成一件顺手的事，这比单次分数值钱。"
    };

    private static final String[] CHEAT_POOL = new String[]{
            "不是自己写的也敢点完成？这点作业都要靠别人，以后那么多难关你拿什么过？",
            "抄来的答案交上去又怎样，考场上你写得出来吗？你就想这么浑浑噩噩把大学混完？",
            "别人在往前走，你在拿别人的答案凑数。这么点东西都完不成，以后更难的怎么办？",
            "你骗的不是这个 App，是你自己。现在合上书，从头独立做一遍，做完再来说完成。",
            "这点作业都不想自己写，还谈什么出息？把照片删了，重新写。",
            "你可以糊弄过去这一条，但糊弄不过下一次考试。现在就自己重做。",
            "逃避一次很舒服，逃避成习惯就废了。你想颓废地过完这几年？现在开始写。",
            "别人都在往前跑，你还在找捷径。这道题自己啃下来，比抄十遍有用。"
    };

    private static final String[] FAKE_POOL = new String[]{
            "这张照片跟这份作业没关系。拿它来点完成，骗得了谁？自欺欺人，回去重拍。",
            "拍张桌子、拍张别的科就想蒙过去？你自己心里清楚。回去把这张作业写完再拍。",
            "你连照片都懒得拍对，还谈什么完成。别糊弄自己了，重新来。",
            "这不是你这份作业。糊弄一次就有第二次，现在停下，去把题做了。",
            "拿不相干的照片交差，是在骗你自己。合上书，重做，再拍。",
            "这张不算。你可以再糊弄，但成绩不会陪你演。回去写。"
    };

    private static String pick(String[] pool) {
        if (pool == null || pool.length == 0) {
            return "";
        }
        int i = (int) (Math.random() * pool.length);
        return pool[Math.max(0, Math.min(pool.length - 1, i))];
    }

}
