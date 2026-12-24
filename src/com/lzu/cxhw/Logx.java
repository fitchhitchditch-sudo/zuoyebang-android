package com.lzu.cxhw;

import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.Locale;

/**
 * 极简日志：环形内存日志 + 可选的原始响应快照，用于"诊断"页面把内容发给开发者。
 */
public final class Logx {
    private static final int MAX_LINES = 500;
    private static final int MAX_RAW = 6;
    private static final int RAW_CAP = 250000;

    private static final LinkedList<String> LINES = new LinkedList<String>();
    private static final LinkedHashMap<String, String> RAW = new LinkedHashMap<String, String>();
    private static final SimpleDateFormat TS = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
    private static File logFile;

    private Logx() {
    }

    public static synchronized void init(File dir) {
        try {
            logFile = new File(dir, "sync.log");
            if (logFile.length() > 512 * 1024) {
                File old = new File(dir, "sync.old.log");
                if (old.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                }
                //noinspection ResultOfMethodCallIgnored
                logFile.renameTo(old);
            }
        } catch (Exception e) {
            logFile = null;
        }
    }

    public static void i(String msg) {
        add("I", msg);
    }

    public static void w(String msg) {
        add("W", msg);
    }

    public static void e(String msg) {
        add("E", msg);
    }

    public static synchronized void raw(String name, String body) {
        if (body == null) {
            return;
        }
        String cut = body.length() > RAW_CAP ? body.substring(0, RAW_CAP) + "\n...[truncated]" : body;
        RAW.put(name, cut);
        while (RAW.size() > MAX_RAW) {
            Iterator<String> it = RAW.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    private static synchronized void add(String level, String msg) {
        String line = TS.format(new Date()) + " " + level + " " + msg;
        // 离线单测跑在 android.jar 的 stub 上，任何 Log 调用都会抛 "Stub!"；这里静默兜住，
        // 真机上 Log 正常不会抛，行为不变。
        try {
            Log.println(level.equals("E") ? Log.ERROR : (level.equals("W") ? Log.WARN : Log.INFO), "cxhw", msg);
        } catch (RuntimeException ignored) {
        }
        LINES.addLast(line);
        while (LINES.size() > MAX_LINES) {
            LINES.removeFirst();
        }
        if (logFile != null) {
            FileWriter w = null;
            try {
                w = new FileWriter(logFile, true);
                w.write(line);
                w.write("\n");
            } catch (IOException ignored) {
            } finally {
                if (w != null) {
                    try {
                        w.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        for (String l : LINES) {
            sb.append(l).append('\n');
        }
        return sb.toString();
    }

    public static synchronized String rawNames() {
        StringBuilder sb = new StringBuilder();
        for (String k : RAW.keySet()) {
            sb.append(k).append("  (").append(RAW.get(k).length()).append(" chars)\n");
        }
        return sb.toString();
    }

    public static synchronized String rawDump(int perSampleCap) {
        StringBuilder sb = new StringBuilder();
        for (String k : RAW.keySet()) {
            String v = RAW.get(k);
            if (v.length() > perSampleCap) {
                v = v.substring(0, perSampleCap) + "\n...[cut " + (v.length() - perSampleCap) + " chars]";
            }
            sb.append("\n===== RAW ").append(k).append(" =====\n").append(v).append('\n');
        }
        return sb.toString();
    }

    public static synchronized void clear() {
        LINES.clear();
        RAW.clear();
        if (logFile != null && logFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            logFile.delete();
        }
    }
}
