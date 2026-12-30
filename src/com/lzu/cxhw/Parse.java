package com.lzu.cxhw;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 文本/时间解析小工具。 */
public final class Parse {
    private static final Pattern DATE_TIME = Pattern.compile(
            "(20\\d{2})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s*(?:(\\d{1,2})\\s*[:：]\\s*(\\d{1,2})(?:\\s*[:：]\\s*(\\d{1,2}))?)?");
    private static final Pattern MD_TIME = Pattern.compile(
            "(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?\\s*(\\d{1,2})\\s*[:：]\\s*(\\d{1,2})(?:\\s*[:：]\\s*(\\d{1,2}))?");
    private static final Pattern EPOCH13 = Pattern.compile("\\b(1\\d{12})\\b");
    private static final Pattern EPOCH10 = Pattern.compile("\\b(1\\d{9})\\b");

    private static final ThreadLocal<SimpleDateFormat> F_DATE = new ThreadLocal<SimpleDateFormat>() {
        @Override protected SimpleDateFormat initialValue() { return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA); }
    };
    private static final ThreadLocal<SimpleDateFormat> F_TIME = new ThreadLocal<SimpleDateFormat>() {
        @Override protected SimpleDateFormat initialValue() { return new SimpleDateFormat("HH:mm", Locale.CHINA); }
    };
    private static final ThreadLocal<SimpleDateFormat> F_DATETIME = new ThreadLocal<SimpleDateFormat>() {
        @Override protected SimpleDateFormat initialValue() { return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA); }
    };

    private Parse() {
    }

    public static String oneLine(String s) {
        if (s == null) {
            return "";
        }
        return s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').replaceAll(" {2,}", " ").trim();
    }

    /** 去掉 HTML 标签，保留段落换行。 */
    public static String stripHtml(String html) {
        if (html == null) {
            return "";
        }
        String s = html;
        s = s.replaceAll("(?is)<script[^>]*>.*?</script>", " ");
        s = s.replaceAll("(?is)<style[^>]*>.*?</style>", " ");
        s = s.replaceAll("(?is)<!--.*?-->", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|li|tr|h[1-6]|section|article|blockquote)>", "\n");
        s = s.replaceAll("(?i)</(td|th)>", "  ");
        s = s.replaceAll("(?s)<[^>]+>", " ");
        s = decodeEntities(s);
        s = s.replace('\u00a0', ' ').replace('\u3000', ' ');
        s = s.replaceAll("[\\t\\u000B\\f\\r]+", " ");
        s = s.replaceAll(" *\\n *", "\n");
        s = s.replaceAll("\\n{3,}", "\n\n");
        s = s.replaceAll(" {2,}", " ");
        return s.trim();
    }

    public static String decodeEntities(String s) {
        if (s == null) {
            return "";
        }
        String t = s;
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
                .replace("&hellip;", "…").replace("&mdash;", "—").replace("&ldquo;", "“").replace("&rdquo;", "”");
        Matcher m = Pattern.compile("&#(x?[0-9a-fA-F]+);").matcher(t);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String num = m.group(1);
            int code;
            try {
                code = num.startsWith("x") || num.startsWith("X") ? Integer.parseInt(num.substring(1), 16) : Integer.parseInt(num);
            } catch (Exception e) {
                code = -1;
            }
            if (code > 0 && code < 0x110000) {
                m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(code))));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static String fmtDate(long ms) {
        return F_DATE.get().format(new Date(ms));
    }

    public static String fmtTime(long ms) {
        return F_TIME.get().format(new Date(ms));
    }

    public static String fmtDateTime(long ms) {
        return F_DATETIME.get().format(new Date(ms));
    }

    /** 日历标题里用的短日期：MM/dd。 */
    public static String fmtMonthDay(long ms) {
        return new SimpleDateFormat("MM/dd", Locale.CHINA).format(new Date(ms));
    }

    /** 倒计时文案：还剩 3 天 4 小时 / 还剩 25 分钟 / 已过期。 */
    public static String countdown(long deadlineMs) {
        if (deadlineMs <= 0) {
            return "";
        }
        long left = deadlineMs - System.currentTimeMillis();
        if (left <= 0) {
            return "已过期";
        }
        long days = left / (24L * 3600L * 1000L);
        long hours = (left / (3600L * 1000L)) % 24L;
        long mins = (left / (60L * 1000L)) % 60L;
        if (days > 0) {
            return hours > 0 ? "还剩 " + days + " 天 " + hours + " 小时" : "还剩 " + days + " 天";
        }
        if (hours > 0) {
            return "还剩 " + hours + " 小时 " + mins + " 分";
        }
        if (mins > 0) {
            return "还剩 " + mins + " 分钟";
        }
        return "不到 1 分钟";
    }

    /**
     * 有些通知正文把字段挤在一行里（"课程名称：学 作业名称：xxx 开始时间：…"），
     * 在字段名前面插入换行，方便按行取值，避免一个字段把后面的内容全吞掉。
     */
    public static String splitLabels(String text) {
        if (text == null) {
            return "";
        }
        String s = text.replace('\r', '\n');
        s = s.replaceAll("(?=(?:课程名称|作业名称|开始时间|结束时间|截止时间|发布时间|作业内容)[:：])", "\n");
        s = s.replaceAll("\\n{3,}", "\n\n");
        return s;
    }

    private static Long build(int y, int mo, int d, int h, int mi, int sec) {
        Calendar c = Calendar.getInstance();
        c.setLenient(false);
        try {
            c.set(y, mo - 1, d, h, mi, sec);
            c.set(Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        } catch (Exception e) {
            return null;
        }
    }

    /** 从任意文本里抠出一个时间：支持 2026-12-14 10:10、2026/12/14 10:10、12月14日 10:10、毫秒/秒时间戳。 */
    public static Long timeMillis(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.length() == 0) {
            return null;
        }
        if (s.matches("\\d{13}")) {
            try {
                long v = Long.parseLong(s);
                if (v > 1000000000000L && v < 4000000000000L) {
                    return v;
                }
            } catch (Exception ignored) {
            }
        }
        if (s.matches("\\d{10}")) {
            try {
                long v = Long.parseLong(s) * 1000L;
                if (v > 1000000000000L && v < 4000000000000L) {
                    return v;
                }
            } catch (Exception ignored) {
            }
        }
        Matcher m = DATE_TIME.matcher(s);
        if (m.find()) {
            int y = Integer.parseInt(m.group(1));
            int mo = Integer.parseInt(m.group(2));
            int d = Integer.parseInt(m.group(3));
            int h = m.group(4) == null ? 0 : Integer.parseInt(m.group(4));
            int mi = m.group(5) == null ? 0 : Integer.parseInt(m.group(5));
            int sec = m.group(6) == null ? 0 : Integer.parseInt(m.group(6));
            return build(y, mo, d, h, mi, sec);
        }
        m = MD_TIME.matcher(s);
        if (m.find()) {
            int mo = Integer.parseInt(m.group(1));
            int d = Integer.parseInt(m.group(2));
            int h = Integer.parseInt(m.group(3));
            int mi = Integer.parseInt(m.group(4));
            int sec = m.group(5) == null ? 0 : Integer.parseInt(m.group(5));
            int year = Calendar.getInstance().get(Calendar.YEAR);
            Long v = build(year, mo, d, h, mi, sec);
            if (v != null && v < System.currentTimeMillis() - 60L * 86400000L) {
                Long v2 = build(year + 1, mo, d, h, mi, sec);
                if (v2 != null) {
                    return v2;
                }
            }
            return v;
        }
        m = EPOCH13.matcher(s);
        if (m.find()) {
            try {
                long v = Long.parseLong(m.group(1));
                if (v > 1000000000000L && v < 4000000000000L) {
                    return v;
                }
            } catch (Exception ignored) {
            }
        }
        m = EPOCH10.matcher(s);
        if (m.find()) {
            try {
                long v = Long.parseLong(m.group(1)) * 1000L;
                if (v > 1000000000000L && v < 4000000000000L) {
                    return v;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** 在一段文本里找第一个时间。 */
    public static Long firstTime(String text) {
        return timeMillis(text);
    }

    /** 找出所有时间（毫秒），用于 HTML 兜底。带年份和无年份两种写法都扫，按出现位置排序、去重叠。 */
    public static List<Long> allTimes(String text, int max) {
        List<Long> out = new ArrayList<Long>();
        if (text == null || max <= 0) {
            return out;
        }
        List<int[]> spans = new ArrayList<int[]>();
        Matcher d = DATE_TIME.matcher(text);
        while (d.find()) {
            spans.add(new int[]{d.start(), d.end()});
        }
        Matcher md = MD_TIME.matcher(text);
        while (md.find()) {
            spans.add(new int[]{md.start(), md.end()});
        }
        java.util.Collections.sort(spans, new java.util.Comparator<int[]>() {
            public int compare(int[] a, int[] b) {
                return a[0] - b[0];
            }
        });
        int lastEnd = -1;
        for (int[] sp : spans) {
            if (sp[0] < lastEnd) {
                continue; // 被更长的匹配（带年份）盖住，跳过
            }
            lastEnd = sp[1];
            Long v = timeMillis(text.substring(sp[0], sp[1]));
            if (v != null) {
                out.add(v);
                if (out.size() >= max) {
                    break;
                }
            }
        }
        return out;
    }

    public static String first(String src, String regex) {
        if (src == null) {
            return null;
        }
        Matcher m = Pattern.compile(regex).matcher(src);
        if (m.find()) {
            return m.groupCount() >= 1 ? m.group(1) : m.group();
        }
        return null;
    }

    public static boolean containsAny(String s, String... keys) {
        if (s == null) {
            return false;
        }
        for (String k : keys) {
            if (s.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** 去掉导航/页眉/页脚/脚本等噪音块，避免正文里混进"首页/导航/版权"这类字。 */
    private static String dropChrome(String html) {
        String s = html;
        s = s.replaceAll("(?is)<(nav|header|footer|aside|script|style|noscript|iframe|form)[^>]*>.*?</\\1\\s*>", " ");
        s = s.replaceAll("(?is)<!--.*?-->", " ");
        return s;
    }

    /** 从 HTML 片段里取"看起来像正文"的文本：优先 id/class 里带 content/work 的容器。 */
    public static String extractMainContent(String html) {
        if (html == null) {
            return "";
        }
        String clean = dropChrome(html);
        String[] anchors = {
                "(?is)<div[^>]*(?:id|class)\\s*=\\s*[\"'][^\"']*(?:workContent|work-content|contentBox|content-box|markdown|article|richText|rich-text|questionContent|question-content)[^\"']*[\"'][^>]*>(.*?)</div>\\s*(?:</div>\\s*)*",
                "(?is)<(?:div|section|article)[^>]*(?:id|class)\\s*=\\s*[\"'][^\"']*content[^\"']*[\"'][^>]*>(.*?)</(?:div|section|article)>"
        };
        for (String re : anchors) {
            Matcher m = Pattern.compile(re).matcher(clean);
            if (m.find()) {
                String body = stripHtml(m.group(1));
                if (body.length() >= 20) {
                    return body;
                }
            }
        }
        return stripHtml(clean);
    }

    private static final String[] JUNK_LINES = {
            "提示", "知道了", "确定", "取消", "换一张", "暂时保存", "提交", "预览网页", "举报",
            "编辑", "删除", "作业", "作业作答", "名称", "版本", "描述", "简答题", "一.简答题",
            "保存", "关闭", "返回", "更多", "暂无", "暂无内容", "去完成", "查看详情"
    };

    /**
     * 详情页里跟作业内容无关的行（运行环境/第三方库表格/编译器配置/题量分数），
     * 命中就整行丢掉，别写进日历备注。
     */
    private static final String[] JUNK_CONTAINS = {
            "第三方库", "已安装", "Pandas", "pandas", "NumPy", "numpy", "SciPy", "scipy",
            "编译器版本", "编译配置", "C 语言编译", "C语言编译", "C 语言标准", "C语言标准",
            "GCC", "Clang", "DataFrame", "多维数组", "数值计算", "科学计算", "数据分析",
            "信号处理", "库，提供", "库,提供", "等数据结构", "数学函数", "统计、优化",
            "附件仅支持打开", "预览网页", "作答时间", "题量", "满分", "系统环境", "运行环境"
    };

    /**
     * 判断一段「摘要」是不是没用的元信息（附件次数、运行环境版本、页面介绍之类）。
     * 这类东西写进日历备注只会碍眼，直接不要。
     */
    public static boolean looksLikeNoise(String s) {
        if (s == null) {
            return true;
        }
        String t = s.trim();
        if (t.length() < 8) {
            return true;
        }
        String[] markers = {
                "附件仅支持打开", "此附件", "环境提供", "原文未说明", "隐藏要求",
                "第三方库", "编译配置", "下载附件", "点击下载", "打开次数"
        };
        for (String m : markers) {
            if (t.contains(m)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 作业详情正文清洗：真机详情页里混着按钮文案、附件弹窗、库里表格头，
     * 这里按行过滤掉这些噪音，并压掉重复行，避免备注被垃圾话占满。
     */
    public static String cleanDetailText(String detail) {
        if (detail == null || detail.length() == 0) {
            return "";
        }
        String[] raw = detail.split("[\\r\\n]+");
        List<String> kept = new ArrayList<String>();
        List<String> seen = new ArrayList<String>();
        for (String line : raw) {
            String v = oneLine(line);
            if (v.length() == 0 || isJunkLine(v)) {
                continue;
            }
            if (v.startsWith("此附件仅支持打开")) {
                continue;
            }
            if (seen.contains(v)) {
                continue;
            }
            seen.add(v);
            kept.add(v);
            if (kept.size() >= 40) {
                break;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String v : kept) {
            if (sb.length() > 0 && sb.length() + v.length() + 1 > 1500) {
                break;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(v);
        }
        return sb.toString();
    }

    private static boolean isJunkLine(String v) {
        for (String j : JUNK_LINES) {
            if (v.equals(j)) {
                return true;
            }
        }
        for (String j : JUNK_CONTAINS) {
            if (v.contains(j)) {
                return true;
            }
        }
        // 纯版本号（1.15 / 2.3.3 / 1.16.3）和 C11 这类编译配置值
        if (v.matches("^\\d+(\\.\\d+)+$") || v.matches("^[A-Z]{1,4}\\d{1,3}$")) {
            return true;
        }
        // 题型小标题（一. 简答题（100分）、二．填空题…）
        if (v.matches("^[一二三四五六七八九十]+\\s*[.．、].{0,20}$")
                && (v.contains("简答") || v.contains("填空") || v.contains("选择")
                || v.contains("判断") || v.contains("计算") || v.contains("论述"))) {
            return true;
        }
        if (v.matches("^\\d{1,3}$")) {
            return true;
        }
        // 只丢「既没字母（含中文）也没数字」的纯符号行；注意不能用 \W —— Java 默认 \W 会把中文当非单词字符，整句中文会被误删
        return !v.matches(".*[\\p{L}\\p{N}].*");
    }
}
