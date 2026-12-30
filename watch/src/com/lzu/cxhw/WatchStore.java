package com.lzu.cxhw;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * 手表本地缓存与数据可靠性引擎（Iter 5 / Check #2 精修）：
 * - 完整合并并持久化 aliasKeys ("_ak")：标记一条完成时同步拉黑全部合并副本键，杜绝复活
 * - DONE_STATUS 先排除否定词（未完成/不合格/未通过/not submitted 等），英文加词边界
 * - clearPendingDone 触发 bumpAndDispatch，角标立即消除
 * - 缓存同时校验 monotonic elapsedRealtime 防止校时回跳卡住旧缓存
 * - sanitizeIp 支持 IPv4 / 括号 IPv6 / 合法主机名，大写 scheme 剥离
 */
public final class WatchStore {

    private static final String PREFS = "zyb_watch";
    private static final String KEY_PENDING_DONE = "pending_done_keys";
    private static final String KEY_FIRED_MS = "fired_milestones";
    private static final String KEY_SCHED_ALARMS = "scheduled_alarm_keys";
    private static final String KEY_NAG_ON = "watch_nag_on_keys";
    private static final String KEY_NAG_OFF = "watch_nag_off_keys";
    private static final Object LOCK = new Object();
    private static final AtomicInteger DATA_VERSION = new AtomicInteger(0);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.ScheduledExecutorService WIDGET_EXEC =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "zyb-widget-dispatch");
                    t.setDaemon(true);
                    return t;
                }
            });
    private static final java.util.concurrent.atomic.AtomicBoolean WIDGET_PENDING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final CopyOnWriteArrayList<OnDataChangedListener> LISTENERS =
            new CopyOnWriteArrayList<OnDataChangedListener>();

    private static List<Item> cachedItems = null;
    private static int cachedVersion = -1;
    private static long cachedAtMs = 0L;
    private static long cachedElapsedMs = 0L;

    private static final Pattern NOT_DONE_GUARD = Pattern.compile(
            "(未完成|未通过|不合格|待提交|待完成|未交|未提交|重做|打回|not\\s+done|not\\s+submitted|unsubmitted)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DONE_STATUS = Pattern.compile(
            "(已完成|已提交|已交|已过期|待批改|已批改|待互评|已评|合格|通过|\\b(done|submitted|expired)\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NORM_PUNCT = Pattern.compile("[\\s\\p{Punct}\\u3000-\\u303F\\uFF00-\\uFFEF]+");
    private static final Pattern IPV4 = Pattern.compile("^((25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\.){3}(25[0-5]|2[0-4]\\d|[01]?\\d\\d?)$");
    private static final Pattern HOSTNAME = Pattern.compile("^[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)*$");
    private static final Pattern IPV6_CHARS = Pattern.compile("^[0-9a-fA-F:]+$");

    public interface OnDataChangedListener {
        void onDataChanged(int version);
    }

    public static final class Item {
        public String key = "";
        public String course = "";
        public String name = "";
        public long deadlineMs = 0L;
        public long plannedMs = 0L;
        public String status = "";
        public String src = "";
        public String summary = "";
        public String detail = "";
        public boolean nagEnabled = false;
        public String[] nagLines = null;
        public final Set<String> aliasKeys = new HashSet<String>();
    }

    private WatchStore() {
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static int dataVersion() {
        return DATA_VERSION.get();
    }

    public static void addListener(OnDataChangedListener l) {
        if (l != null) { LISTENERS.addIfAbsent(l); }
    }

    public static void removeListener(OnDataChangedListener l) {
        if (l != null) { LISTENERS.remove(l); }
    }

    private static void bumpAndDispatch(final Context ctx) {
        final int v = DATA_VERSION.incrementAndGet();
        synchronized (LOCK) {
            cachedItems = null;
            cachedVersion = -1;
        }
        notifyWidgets(ctx);
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                for (OnDataChangedListener l : LISTENERS) {
                    try { l.onDataChanged(v); } catch (Throwable ignored) {}
                }
            }
        });
    }

    private static String norm(String s) {
        if (s == null) { return ""; }
        return NORM_PUNCT.matcher(s.trim().toLowerCase(Locale.ROOT)).replaceAll("");
    }

    private static boolean isDoneStatus(String st) {
        if (st == null || st.length() == 0) { return false; }
        if (NOT_DONE_GUARD.matcher(st).find()) { return false; }
        return DONE_STATUS.matcher(st).find();
    }

    private static Set<String> extractAllKeys(JSONObject o) {
        Set<String> keys = new HashSet<String>();
        String k = o.optString("k", "").trim();
        if (k.length() > 0) { keys.add(k); }
        JSONArray ak = o.optJSONArray("_ak");
        if (ak != null) {
            for (int i = 0; i < ak.length(); i++) {
                String a = ak.optString(i, "").trim();
                if (a.length() > 0) { keys.add(a); }
            }
        }
        return keys;
    }

    private static void writeAliasKeys(JSONObject o, Set<String> keys) {
        try {
            JSONArray ak = new JSONArray();
            for (String k : keys) {
                if (k != null && k.length() > 0) { ak.put(k); }
            }
            if (ak.length() > 0) {
                o.put("_ak", ak);
            }
        } catch (Exception ignored) {}
    }

    private static boolean matchesPending(JSONObject o, Set<String> pending) {
        if (pending == null || pending.isEmpty()) { return false; }
        for (String k : extractAllKeys(o)) {
            if (pending.contains(k)) { return true; }
        }
        return false;
    }

    private static int richness(JSONObject o) {
        return o.optString("sum", "").length() * 2
                + o.optString("det", "").length()
                + (o.optString("k", "").length() > 0 ? 10 : 0)
                + (o.optString("n", "").length() > 0 ? 5 : 0);
    }

    private static String semanticKey(JSONObject o) {
        long dl = o.optLong("dl", 0L);
        long bucket = dl > 0L ? (dl / 60000L) : 0L;
        String c = norm(o.optString("c", ""));
        String n = norm(o.optString("n", ""));
        if (n.length() > 0) {
            return "cn|" + c + "|" + n + "|" + bucket;
        }
        return "c|" + c + "|" + bucket;
    }

    private static String titleKey(JSONObject o) {
        long dl = o.optLong("dl", 0L);
        if (dl <= 0L) { return ""; }
        long bucket = dl / 60000L;
        String n = norm(o.optString("n", ""));
        String c = norm(o.optString("c", ""));
        String best = n.length() > 0 ? n : c;
        if (best.length() == 0) { return ""; }
        return "t|" + best + "|" + bucket;
    }

    /** 两条均为非「通知」且拥有不同完整 courseId|workId 键时，属于同一时刻截止的两份独立作业（如数学多份作业），绝不能合并吞掉。 */
    private static boolean isDistinctWorkKey(JSONObject a, JSONObject b) {
        String sta = a.optString("st", "");
        String stb = b.optString("st", "");
        if ("通知".equals(sta) || "通知".equals(stb)) { return false; }
        String ka = a.optString("k", "").trim();
        String kb = b.optString("k", "").trim();
        int sa = ka.indexOf('|');
        int sb = kb.indexOf('|');
        if (sa > 0 && sa < ka.length() - 1 && sb > 0 && sb < kb.length() - 1) {
            return !ka.equals(kb);
        }
        return false;
    }

    private static JSONArray sanitizeAndDedupe(JSONArray arr, Set<String> pending) {
        long now = System.currentTimeMillis();
        Map<String, JSONObject> bySlot = new LinkedHashMap<String, JSONObject>();
        Map<String, String> keyToSlot = new LinkedHashMap<String, String>();
        Map<String, String> semToSlot = new LinkedHashMap<String, String>();
        Map<String, String> titleToSlot = new LinkedHashMap<String, String>();

        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) { continue; }
            if (matchesPending(o, pending)) { continue; }
            long dl = o.optLong("dl", 0L);
            if (dl > 0L && dl < now - 24L * 3600L * 1000L) { continue; }
            if (isDoneStatus(o.optString("st", ""))) { continue; }

            Set<String> oKeys = extractAllKeys(o);
            String sk = semanticKey(o);
            String tk = titleKey(o);

            String slot = null;
            for (String ok : oKeys) {
                if (keyToSlot.containsKey(ok)) { slot = keyToSlot.get(ok); break; }
            }
            if (slot == null && semToSlot.containsKey(sk)) {
                String candSlot = semToSlot.get(sk);
                JSONObject cand = bySlot.get(candSlot);
                if (cand != null && !isDistinctWorkKey(cand, o)) { slot = candSlot; }
            }
            if (slot == null && tk.length() > 0 && titleToSlot.containsKey(tk)) {
                String candSlot = titleToSlot.get(tk);
                JSONObject cand = bySlot.get(candSlot);
                if (cand != null && !isDistinctWorkKey(cand, o)) { slot = candSlot; }
            }

            if (slot != null && bySlot.containsKey(slot)) {
                JSONObject prev = bySlot.get(slot);
                Set<String> merged = extractAllKeys(prev);
                merged.addAll(oKeys);
                JSONObject winner = richness(o) > richness(prev) ? o : prev;
                writeAliasKeys(winner, merged);
                bySlot.put(slot, winner);
                for (String mk : merged) { keyToSlot.put(mk, slot); }
                semToSlot.put(sk, slot);
                semToSlot.put(semanticKey(winner), slot);
                if (tk.length() > 0) { titleToSlot.put(tk, slot); }
                String wtk = titleKey(winner);
                if (wtk.length() > 0) { titleToSlot.put(wtk, slot); }
            } else {
                String k = o.optString("k", "").trim();
                String newSlot = k.length() > 0 ? k : ("_anon_" + i + "_" + sk);
                writeAliasKeys(o, oKeys);
                bySlot.put(newSlot, o);
                for (String ok : oKeys) { keyToSlot.put(ok, newSlot); }
                semToSlot.put(sk, newSlot);
                if (tk.length() > 0) { titleToSlot.put(tk, newSlot); }
            }
        }

        JSONArray out = new JSONArray();
        for (JSONObject o : bySlot.values()) {
            out.put(o);
        }
        return out;
    }

    public static boolean applySnapshot(Context ctx, String jsonStr) {
        return applySnapshot(ctx, jsonStr, false);
    }

    public static boolean applySnapshot(Context ctx, String jsonStr, boolean syncCommit) {
        if (jsonStr == null || jsonStr.length() == 0) { return false; }
        synchronized (LOCK) {
            try {
                JSONObject o = new JSONObject(jsonStr);
                if (o.has("data") && o.optJSONObject("data") != null && o.optJSONObject("data").has("items")) {
                    o = o.getJSONObject("data");
                }
                JSONArray arr = o.optJSONArray("items");
                if (arr == null) {
                    return false;
                }
                Set<String> pending = getPendingDoneKeysLocked(ctx);
                JSONArray clean = sanitizeAndDedupe(arr, pending);
                o.put("items", clean);

                SharedPreferences.Editor ed = sp(ctx).edit()
                        .putString("snapshot", o.toString())
                        .putLong("last_sync_at", System.currentTimeMillis())
                        .putLong("phone_sync_at", o.optLong("lastSyncAt", 0L))
                        .putInt("streak", o.optInt("streak", 0))
                        .putString("grade", o.optString("grade", "D"))
                        .putString("cheer", o.optString("cheer", ""))
                        .putString("platforms", o.optString("platforms", ""))
                        .putString("last_sync_error", "");
                JSONArray rDays = o.optJSONArray("remindDays");
                if (rDays != null && rDays.length() > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < rDays.length(); i++) {
                        int d = rDays.optInt(i, 0);
                        if (d > 0 && d <= 30) {
                            if (sb.length() > 0) { sb.append(','); }
                            sb.append(d);
                        }
                    }
                    if (sb.length() > 0) { ed.putString("remind_days", sb.toString()); }
                }
                ed.apply();
                DATA_VERSION.incrementAndGet();
                cachedItems = null;
                cachedVersion = -1;
            } catch (Exception e) {
                return false;
            }
        }
        bumpAndDispatch(ctx);
        WatchRemindScheduler.rescheduleAll(ctx);
        return true;
    }

    public static List<Item> loadItems(Context ctx) {
        synchronized (LOCK) {
            long now = System.currentTimeMillis();
            long elapsed = SystemClock.elapsedRealtime();
            int curV = DATA_VERSION.get();
            if (cachedItems != null && cachedVersion == curV
                    && (elapsed - cachedElapsedMs) < 30000L
                    && Math.abs(now - cachedAtMs) < 30000L) {
                return cachedItems;
            }
            List<Item> out = new ArrayList<Item>();
            try {
                String raw = sp(ctx).getString("snapshot", "");
                if (raw == null || raw.length() == 0) {
                    cachedItems = Collections.unmodifiableList(out);
                    cachedVersion = curV;
                    cachedAtMs = now;
                    cachedElapsedMs = elapsed;
                    return cachedItems;
                }
                JSONObject root = new JSONObject(raw);
                JSONArray arr = root.optJSONArray("items");
                if (arr == null) {
                    cachedItems = Collections.unmodifiableList(out);
                    cachedVersion = curV;
                    cachedAtMs = now;
                    cachedElapsedMs = elapsed;
                    return cachedItems;
                }
                Set<String> pending = getPendingDoneKeysLocked(ctx);
                JSONArray clean = sanitizeAndDedupe(arr, pending);
                for (int i = 0; i < clean.length(); i++) {
                    JSONObject o = clean.optJSONObject(i);
                    if (o == null) { continue; }
                    Item it = new Item();
                    it.key = o.optString("k", "");
                    it.course = o.optString("c", "");
                    it.name = o.optString("n", "");
                    it.deadlineMs = o.optLong("dl", 0L);
                    it.plannedMs = o.optLong("pw", 0L);
                    it.status = o.optString("st", "");
                    it.src = o.optString("src", "学习通");
                    it.summary = o.optString("sum", "");
                    it.detail = o.optString("det", "");
                    it.nagEnabled = o.optBoolean("nag", false);
                    JSONArray nls = o.optJSONArray("nagLines");
                    if (nls != null && nls.length() > 0) {
                        String[] arrLines = new String[nls.length()];
                        for (int j = 0; j < nls.length(); j++) { arrLines[j] = nls.optString(j, ""); }
                        it.nagLines = arrLines;
                    }
                    it.aliasKeys.addAll(extractAllKeys(o));
                    out.add(it);
                }
            } catch (Exception ignored) {
            }
            Collections.sort(out, new Comparator<Item>() {
                @Override
                public int compare(Item a, Item b) {
                    int c = Long.compare(a.deadlineMs > 0 ? a.deadlineMs : Long.MAX_VALUE,
                            b.deadlineMs > 0 ? b.deadlineMs : Long.MAX_VALUE);
                    if (c != 0) { return c; }
                    c = a.course.compareTo(b.course);
                    if (c != 0) { return c; }
                    c = a.name.compareTo(b.name);
                    if (c != 0) { return c; }
                    return a.key.compareTo(b.key);
                }
            });
            cachedItems = Collections.unmodifiableList(out);
            cachedVersion = curV;
            cachedAtMs = now;
            cachedElapsedMs = elapsed;
            return cachedItems;
        }
    }

    /** 将指定条目及其全部合并别名键加入离线待完成队列，返回需向手机回传的完整键集合。 */
    public static List<String> markPendingDone(Context ctx, String key) {
        Set<String> allKeys = new HashSet<String>();
        if (key == null || key.length() == 0) { return new ArrayList<String>(); }
        allKeys.add(key);
        synchronized (LOCK) {
            Set<String> pending = new HashSet<String>(getPendingDoneKeysLocked(ctx));
            collectAndRemoveAliasesLocked(ctx, key, allKeys);
            pending.addAll(allKeys);
            SharedPreferences.Editor ed = sp(ctx).edit().putStringSet(KEY_PENDING_DONE, pending);
            removeKeysFromSnapshotLocked(ctx, allKeys, ed);
            ed.apply();
        }
        for (String k : allKeys) {
            WatchRemindScheduler.cancelForKey(ctx, k);
            WatchNotifier.cancelForKey(ctx, k);
        }
        bumpAndDispatch(ctx);
        return new ArrayList<String>(allKeys);
    }

    public static void clearPendingDone(Context ctx, String key) {
        if (key == null || key.length() == 0) { return; }
        boolean removed;
        synchronized (LOCK) {
            Set<String> pending = new HashSet<String>(getPendingDoneKeysLocked(ctx));
            removed = pending.remove(key);
            if (removed) {
                sp(ctx).edit().putStringSet(KEY_PENDING_DONE, pending).apply();
                DATA_VERSION.incrementAndGet();
                cachedItems = null;
                cachedVersion = -1;
            }
        }
        if (removed) {
            bumpAndDispatch(ctx);
        }
    }

    private static Set<String> getPendingDoneKeysLocked(Context ctx) {
        Set<String> raw = sp(ctx).getStringSet(KEY_PENDING_DONE, null);
        return raw == null ? new HashSet<String>() : new HashSet<String>(raw);
    }

    public static List<String> getPendingDoneKeys(Context ctx) {
        synchronized (LOCK) {
            return new ArrayList<String>(getPendingDoneKeysLocked(ctx));
        }
    }

    public static int pendingDoneCount(Context ctx) {
        synchronized (LOCK) {
            return getPendingDoneKeysLocked(ctx).size();
        }
    }

    public static boolean hasPendingDone(Context ctx) {
        return pendingDoneCount(ctx) > 0;
    }

    private static void collectAndRemoveAliasesLocked(Context ctx, String key, Set<String> outKeys) {
        try {
            String raw = sp(ctx).getString("snapshot", "");
            if (raw == null || raw.length() == 0) { return; }
            JSONObject root = new JSONObject(raw);
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) { return; }
            String targetSem = null;
            String targetTitle = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) { continue; }
                Set<String> aks = extractAllKeys(o);
                if (aks.contains(key)) {
                    outKeys.addAll(aks);
                    targetSem = semanticKey(o);
                    targetTitle = titleKey(o);
                    break;
                }
            }
            if (targetSem != null || (targetTitle != null && targetTitle.length() > 0)) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) { continue; }
                    boolean match = (targetSem != null && targetSem.equals(semanticKey(o)))
                            || (targetTitle != null && targetTitle.length() > 0 && targetTitle.equals(titleKey(o)));
                    if (match) {
                        outKeys.addAll(extractAllKeys(o));
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void removeKeysFromSnapshotLocked(Context ctx, Set<String> keys, SharedPreferences.Editor ed) {
        try {
            String raw = sp(ctx).getString("snapshot", "");
            if (raw == null || raw.length() == 0) { return; }
            JSONObject root = new JSONObject(raw);
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) { return; }
            Set<String> badSems = new HashSet<String>();
            Set<String> badTitles = new HashSet<String>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) { continue; }
                if (matchesPending(o, keys)) {
                    badSems.add(semanticKey(o));
                    String tk = titleKey(o);
                    if (tk.length() > 0) { badTitles.add(tk); }
                }
            }
            JSONArray next = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) { continue; }
                if (matchesPending(o, keys)) { continue; }
                if (badSems.contains(semanticKey(o))) { continue; }
                String tk = titleKey(o);
                if (tk.length() > 0 && badTitles.contains(tk)) { continue; }
                next.put(o);
            }
            root.put("items", next);
            ed.putString("snapshot", root.toString());
        } catch (Exception ignored) {
        }
    }

    public static void removeLocal(Context ctx, String key) {
        if (key == null || key.length() == 0) { return; }
        synchronized (LOCK) {
            Set<String> all = new HashSet<String>();
            all.add(key);
            collectAndRemoveAliasesLocked(ctx, key, all);
            SharedPreferences.Editor ed = sp(ctx).edit();
            removeKeysFromSnapshotLocked(ctx, all, ed);
            ed.apply();
        }
        WatchRemindScheduler.cancelForKey(ctx, key);
        WatchNotifier.cancelForKey(ctx, key);
        bumpAndDispatch(ctx);
    }

    public static boolean notifyEnabled(Context ctx) {
        return sp(ctx).getBoolean("notify_enabled", true);
    }

    public static void setNotifyEnabled(Context ctx, boolean enabled) {
        sp(ctx).edit().putBoolean("notify_enabled", enabled).apply();
        WatchRemindScheduler.rescheduleAll(ctx);
    }

    public static int[] remindDays(Context ctx) {
        String s = sp(ctx).getString("remind_days", "1,2,3,5");
        List<Integer> list = new ArrayList<Integer>();
        if (s != null) {
            for (String p : s.split("[,\\s]+")) {
                try {
                    int d = Integer.parseInt(p.trim());
                    if (d > 0 && d <= 30 && !list.contains(d)) { list.add(d); }
                } catch (Exception ignored) {}
            }
        }
        if (list.isEmpty()) { list.add(1); list.add(2); list.add(3); list.add(5); }
        int[] out = new int[list.size()];
        for (int i = 0; i < list.size(); i++) { out[i] = list.get(i); }
        return out;
    }

    public static boolean isItemNagOn(Context ctx, Item it) {
        if (it == null || it.key == null || it.key.length() == 0) { return false; }
        synchronized (LOCK) {
            Set<String> off = sp(ctx).getStringSet(KEY_NAG_OFF, null);
            if (off != null && off.contains(it.key)) { return false; }
            Set<String> on = sp(ctx).getStringSet(KEY_NAG_ON, null);
            if (on != null && on.contains(it.key)) { return true; }
        }
        return it.nagEnabled;
    }

    public static void toggleItemNag(Context ctx, String key, boolean on) {
        if (key == null || key.length() == 0) { return; }
        synchronized (LOCK) {
            Set<String> rawOn = sp(ctx).getStringSet(KEY_NAG_ON, null);
            Set<String> rawOff = sp(ctx).getStringSet(KEY_NAG_OFF, null);
            Set<String> sOn = rawOn == null ? new HashSet<String>() : new HashSet<String>(rawOn);
            Set<String> sOff = rawOff == null ? new HashSet<String>() : new HashSet<String>(rawOff);
            if (on) { sOn.add(key); sOff.remove(key); }
            else { sOff.add(key); sOn.remove(key); }
            sp(ctx).edit().putStringSet(KEY_NAG_ON, sOn).putStringSet(KEY_NAG_OFF, sOff).apply();
        }
        WatchRemindScheduler.rescheduleAll(ctx);
    }

    public static boolean isMilestoneFired(Context ctx, String token) {
        synchronized (LOCK) {
            Set<String> fired = sp(ctx).getStringSet(KEY_FIRED_MS, null);
            return fired != null && fired.contains(token);
        }
    }

    public static void markMilestoneFired(Context ctx, String token) {
        synchronized (LOCK) {
            Set<String> raw = sp(ctx).getStringSet(KEY_FIRED_MS, null);
            Set<String> next = raw == null ? new HashSet<String>() : new HashSet<String>(raw);
            if (next.size() > 200) {
                next.clear();
            }
            next.add(token);
            sp(ctx).edit().putStringSet(KEY_FIRED_MS, next).apply();
        }
    }

    public static Set<String> getScheduledAlarmKeys(Context ctx) {
        synchronized (LOCK) {
            Set<String> raw = sp(ctx).getStringSet(KEY_SCHED_ALARMS, null);
            return raw == null ? new HashSet<String>() : new HashSet<String>(raw);
        }
    }

    public static void setScheduledAlarmKeys(Context ctx, Set<String> keys) {
        synchronized (LOCK) {
            sp(ctx).edit().putStringSet(KEY_SCHED_ALARMS, keys == null ? new HashSet<String>() : new HashSet<String>(keys)).apply();
        }
    }

    public static int bumpNagStageIndex(Context ctx, String key) {
        String pk = "nag_idx_" + key;
        synchronized (LOCK) {
            int cur = sp(ctx).getInt(pk, 0);
            sp(ctx).edit().putInt(pk, cur + 1).apply();
            return cur;
        }
    }

    public static void clearItemReminderState(Context ctx, String key) {
        synchronized (LOCK) {
            sp(ctx).edit().remove("nag_idx_" + key).apply();
        }
    }

    public static String btDiag(Context ctx) {
        String s = sp(ctx).getString("last_bt_diag", "");
        return s == null ? "" : s;
    }

    public static void setBtDiag(Context ctx, String diag) {
        sp(ctx).edit().putString("last_bt_diag", diag == null ? "" : diag).apply();
    }

    public static long lastSyncAt(Context ctx) { return sp(ctx).getLong("last_sync_at", 0L); }
    public static int streak(Context ctx) { return sp(ctx).getInt("streak", 0); }
    public static String grade(Context ctx) { return sp(ctx).getString("grade", "D"); }
    public static String cheer(Context ctx) { return sp(ctx).getString("cheer", ""); }
    public static String platforms(Context ctx) { return sp(ctx).getString("platforms", ""); }
    public static String lastSyncError(Context ctx) { return sp(ctx).getString("last_sync_error", ""); }
    public static void setLastSyncError(Context ctx, String err) {
        sp(ctx).edit().putString("last_sync_error", err == null ? "" : err).apply();
    }
    public static String phoneMac(Context ctx) { return sp(ctx).getString("phone_mac", ""); }
    public static void setPhoneMac(Context ctx, String mac) { sp(ctx).edit().putString("phone_mac", mac == null ? "" : mac).apply(); }
    public static String phoneIp(Context ctx) { return sp(ctx).getString("phone_ip", ""); }

    public static void setPhoneIp(Context ctx, String ip) {
        sp(ctx).edit().putString("phone_ip", sanitizeIp(ip)).apply();
    }

    public static String sanitizeIp(String raw) {
        if (raw == null) { return ""; }
        String s = raw.trim().replaceFirst("(?i)^https?://", "");
        int slash = s.indexOf('/');
        if (slash >= 0) { s = s.substring(0, slash); }
        int q = s.indexOf('?');
        if (q >= 0) { s = s.substring(0, q); }
        int hash = s.indexOf('#');
        if (hash >= 0) { s = s.substring(0, hash); }
        s = s.trim();
        if (s.length() == 0 || s.length() > 64) { return ""; }

        // 括号 IPv6: [fd00::1]:23579
        if (s.startsWith("[")) {
            int close = s.indexOf(']');
            if (close <= 1) { return ""; }
            String inner = s.substring(1, close);
            int pct = inner.indexOf('%');
            if (pct >= 0) { inner = inner.substring(0, pct); }
            if (IPV6_CHARS.matcher(inner).matches() && inner.contains(":")) {
                return "[" + inner + "]";
            }
            return "";
        }
        // 裸 IPv6 (含多个冒号)
        int firstColon = s.indexOf(':');
        if (firstColon >= 0 && s.indexOf(':', firstColon + 1) >= 0) {
            int pct = s.indexOf('%');
            if (pct >= 0) { s = s.substring(0, pct); }
            if (IPV6_CHARS.matcher(s).matches()) {
                return "[" + s + "]";
            }
            return "";
        }
        // IPv4 或 hostname[:port]
        if (firstColon >= 0) {
            s = s.substring(0, firstColon).trim();
        }
        if (IPV4.matcher(s).matches()) {
            return s;
        }
        if (s.matches("^[0-9.]+$")) {
            return "";
        }
        if (HOSTNAME.matcher(s).matches()) {
            return s;
        }
        return "";
    }

    public static void notifyWidgets(Context ctx) {
        if (ctx == null) { return; }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (WIDGET_PENDING.compareAndSet(false, true)) {
            WIDGET_EXEC.schedule(new Runnable() {
                @Override
                public void run() {
                    WIDGET_PENDING.set(false);
                    ZuoYeBangTileService.requestUpdate(app);
                    ZuoYeBangComplicationService.requestUpdate(app);
                }
            }, 250L, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    public static String fmtCountdown(long dl) {
        if (dl <= 0L) { return "未设截止"; }
        long diff = dl - System.currentTimeMillis();
        if (diff <= 0L) { return "已截止"; }
        long min = diff / 60000L;
        if (min < 60L) { return "剩" + Math.max(1L, min) + "分钟"; }
        long hr = min / 60L;
        if (hr < 24L) { return "剩" + hr + "小时"; }
        long d = hr / 24L;
        long rh = hr % 24L;
        return rh > 0 ? ("剩" + d + "天" + rh + "时") : ("剩" + d + "天");
    }

    public static String fmtShortTime(long ms) {
        if (ms <= 0L) { return "--"; }
        return new SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(new Date(ms));
    }

    public static int urgencyColor(long dl) {
        return urgencyTextColor(dl, false);
    }

    public static int urgencyTextColor(long dl, boolean darkSurface) {
        if (dl <= 0L) { return darkSurface ? 0xFFBEB4FF : 0xFF4838B8; }
        long diff = dl - System.currentTimeMillis();
        if (diff <= 24L * 3600 * 1000) { return darkSurface ? 0xFFFF8593 : 0xFFC81E3A; }
        if (diff <= 72L * 3600 * 1000) { return darkSurface ? 0xFFFFC966 : 0xFF9E5300; }
        return darkSurface ? 0xFFBEB4FF : 0xFF4838B8;
    }

    public static int urgencyPillBg(long dl) {
        if (dl <= 0L) { return 0x1F6A5BFF; }
        long diff = dl - System.currentTimeMillis();
        if (diff <= 24L * 3600 * 1000) { return 0x24FF3B5C; }
        if (diff <= 72L * 3600 * 1000) { return 0x26FF9500; }
        return 0x1F6A5BFF;
    }

    public static int urgencyBarRes(long dl) {
        if (dl <= 0L) { return R.drawable.bg_bar_normal; }
        long diff = dl - System.currentTimeMillis();
        if (diff <= 24L * 3600 * 1000) { return R.drawable.bg_bar_urgent; }
        if (diff <= 72L * 3600 * 1000) { return R.drawable.bg_bar_soon; }
        return R.drawable.bg_bar_normal;
    }

    public static String shortTitle(Item it, int max) {
        String s = (it.name != null && it.name.length() > 0) ? it.name : it.course;
        if (s == null || s.length() == 0) { return "作业"; }
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }
}