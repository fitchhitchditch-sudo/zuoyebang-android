package com.lzu.cxhw;

import android.content.Context;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** 一次完整同步：拉学习通 + 雨课堂作业 → 过滤 → 补详情/摘要 → 写日历 → 存缓存 → 通知。 */
public final class SyncEngine {

    private static final long FRESH_MS = 7L * 24 * 3600 * 1000;   // 详情缓存 7 天
    private static final int LLM_MAX_PER_SYNC = 15;                // 单次最多总结条数（控成本）

    public static final class Result {
        public boolean ok;
        public String message = "";
        public List<Assignment> items = new ArrayList<Assignment>();
    }

    private SyncEngine() {
    }

    public static Result run(Context ctx, Flow.Progress cb) {
        Prefs p = Prefs.get(ctx);
        Result r = new Result();
        long t0 = System.currentTimeMillis();
        try {
            if (!p.anyLoggedIn()) {
                r.message = "未登录学习通或雨课堂";
                return r;
            }


            List<Assignment> raw = new ArrayList<Assignment>();
            ChaoxingClient cxClient = null;
            boolean cxClean = false;
            String cxSource = "";
            int cxCount = 0;

            if (p.loggedIn()) {
                cxClient = new ChaoxingClient(p.cookie);
                cxClient.gentle = p.gentle;
                List<Assignment> cxRaw = cxClient.fetchAll(p, ctx, cb);
                if (cxRaw.isEmpty() && cxClient.riskBlocked) {
                    Logx.w("risk on first pass, retry once with clean cookie");
                    pause(1500);
                    cxClient = new ChaoxingClient(p.cookie);
                    cxClient.gentle = p.gentle;
                    cxRaw = cxClient.fetchAll(p, ctx, cb);
                }
                cxCount = cxRaw.size();
                cxSource = cxClient.source;
                cxClean = !cxClient.riskBlocked && !cxRaw.isEmpty();
                raw.addAll(cxRaw);
            }

            java.util.Set<String> cleanExtPrefixes = new java.util.HashSet<String>();
            java.util.Set<String> extFetchedCourseIds = new java.util.HashSet<String>();

            YuketangClient yktClient = null;
            int yktCount = 0;
            if (p.yktLoggedIn()) {
                yktClient = new YuketangClient(p.yktHost, p.yktCookie);
                yktClient.gentle = p.gentle;
                List<Assignment> yktRaw = yktClient.fetchAll(p, cb);
                yktCount = yktRaw.size();
                if (!yktClient.authExpired && (!yktClient.fetchedCourseIds.isEmpty() || yktClient.courseCount == 0)) {
                    cleanExtPrefixes.add("ykt_");
                    extFetchedCourseIds.addAll(yktClient.fetchedCourseIds);
                }
                raw.addAll(yktRaw);
            }

            MoocClient moocClient = null;
            int moocCount = 0;
            if (p.moocLoggedIn()) {
                moocClient = new MoocClient(p.moocCookie);
                moocClient.gentle = p.gentle;
                List<Assignment> moocRaw = moocClient.fetchAll(p, cb);
                moocCount = moocRaw.size();
                if (!moocClient.authExpired && (!moocClient.fetchedCourseIds.isEmpty() || moocClient.courseCount == 0)) {
                    cleanExtPrefixes.add("mooc_");
                    extFetchedCourseIds.addAll(moocClient.fetchedCourseIds);
                }
                raw.addAll(moocRaw);
            }

            UnipusClient unipusClient = null;
            int unipusCount = 0;
            if (p.unipusLoggedIn()) {
                unipusClient = new UnipusClient(p.unipusJwt, p.unipusCookie, p.unipusOpenId, p.unipusSchoolId);
                unipusClient.gentle = p.gentle;
                List<Assignment> unipusRaw = unipusClient.fetchAll(p, cb);
                unipusCount = unipusRaw.size();
                if (!unipusClient.authExpired && (!unipusClient.fetchedCourseIds.isEmpty() || unipusClient.courseCount == 0)) {
                    cleanExtPrefixes.add("unipus_");
                    extFetchedCourseIds.addAll(unipusClient.fetchedCourseIds);
                }
                raw.addAll(unipusRaw);
            }

            Ketang51Client kt51Client = null;
            int kt51Count = 0;
            if (p.kt51LoggedIn()) {
                kt51Client = new Ketang51Client(p.kt51Cookie, p.kt51SniffJson);
                List<Assignment> kt51Raw = kt51Client.fetchAll(p, cb);
                kt51Count = kt51Raw.size();
                if (!kt51Client.authExpired && !kt51Client.fetchedCourseIds.isEmpty()) {
                    cleanExtPrefixes.add("51_");
                    extFetchedCourseIds.addAll(kt51Client.fetchedCourseIds);
                }
                raw.addAll(kt51Raw);
            }

            Logx.i("raw assignments: total=" + raw.size() + " cx=" + cxCount + " ykt=" + yktCount
                    + " mooc=" + moocCount + " unipus=" + unipusCount + " 51=" + kt51Count);
            if (raw.isEmpty()) {
                if (cxClient != null && cxClient.riskBlocked) {
                    r.message = "学习通拦了请求（风控验证码），已停手。\n请前往「设置 → 重新登录」过一次验证。";
                } else if (yktClient != null && yktClient.authExpired) {
                    r.message = "雨课堂登录已过期，请前往「设置 → 雨课堂」重新扫码登录。";
                } else if (moocClient != null && moocClient.authExpired) {
                    r.message = "中国大学MOOC登录已过期，请前往「设置」重新登录。";
                } else if (unipusClient != null && unipusClient.authExpired) {
                    r.message = "U校园登录已过期，请前往「设置」重新登录。";
                } else {
                    r.message = "没抓到作业（可能登录已过期，或当前无作业）";
                }
                r.ok = false;
                p.lastRisk = (cxClient != null && cxClient.riskBlocked) ? cxClient.riskNote : "";
                finish(ctx, p, r, t0);
                return r;
            }

            ChaoxingClient.dedupeAssignments(raw);
            long now = System.currentTimeMillis();
            JSONObject cache = loadCache(p);

            // Pass 1：先把已提交/已过期的分离出来并立即清理 syncMap 与日历
            List<Assignment> submitted = new ArrayList<Assignment>();
            List<Assignment> expired = new ArrayList<Assignment>();
            List<Assignment> candidates = new ArrayList<Assignment>();
            int done = 0, autoCleared = 0, old = 0, nodl = 0, det = 0, sum = 0;

            for (Assignment a : raw) {
                fillFromCache(a, cache);
                if (a.isSubmitted()) {
                    submitted.add(a);
                    done++;
                    if (CalendarSyncer.completeSynced(ctx, p, a)) {
                        autoCleared++;
                    }
                } else if (a.isExpired()) {
                    expired.add(a);
                    old++;
                    CalendarSyncer.removeExpiredOrStale(ctx, p, a);
                } else {
                    candidates.add(a);
                }
            }

            // Pass 2：压制「通知」双胞胎死灰复燃，并清理已打卡或过期条目
            List<Assignment> keep = new ArrayList<Assignment>();
            int idx = 0;
            for (Assignment a : candidates) {
                idx++;
                boolean isExtItem = a.courseId != null && (a.courseId.startsWith("ykt_") || a.courseId.startsWith("mooc_") || a.courseId.startsWith("unipus_") || a.courseId.startsWith("51_"));
                if (ChaoxingClient.isNotice(a)) {
                    boolean matchedSub = matchesAny(a, submitted);
                    boolean matchedExp = !matchedSub && matchesAny(a, expired);
                    if (matchedSub) {
                        done++;
                        if (CalendarSyncer.completeSynced(ctx, p, a)) {
                            autoCleared++;
                        }
                        continue;
                    }
                    if (matchedExp) {
                        old++;
                        CalendarSyncer.removeExpiredOrStale(ctx, p, a);
                        continue;
                    }
                }
                String key = CalendarSyncer.keyOf(a);
                if (Stats.hasKey(p, key)) {
                    done++;
                    CalendarSyncer.markDone(ctx, p, key);
                    continue;
                }
                if (!isExtItem && cxClient != null && !cxClient.riskBlocked
                        && (a.deadlineMs <= 0 || a.detail == null || a.detail.length() == 0)) {
                    boolean fresh = isFresh(cache, key, now);
                    if (p.detailFetch && !fresh && a.url != null && a.url.length() > 0) {
                        if (cb != null) {
                            cb.step("打开作业详情 " + idx + "/" + candidates.size() + "：" + a.titlePart(),
                                    30 + idx * 30 / Math.max(1, candidates.size()));
                        }
                        cxClient.detail(a);
                        det++;
                        cachePut(cache, a, now);
                        pause(300);
                    }
                }
                if (a.deadlineMs <= 0) {
                    nodl++;
                    Logx.w("no deadline: " + a.courseName + " / " + a.name);
                    continue;
                }
                if (a.deadlineMs < now - 24L * 3600 * 1000) {
                    old++;
                    CalendarSyncer.removeExpiredOrStale(ctx, p, a);
                    continue;
                }
                fillFromCache(a, cache);
                if (p.llmEnabled && sum < LLM_MAX_PER_SYNC
                        && (a.summary == null || a.summary.length() == 0)
                        && a.detail != null && a.detail.length() > 60) {
                    if (cb != null) {
                        cb.step("总结作业 " + (sum + 1) + "：" + a.titlePart(), 62);
                    }
                    a.summary = Summarizer.summarize(p, a);
                    if (a.summary != null && a.summary.length() > 0) {
                        sum++;
                        cachePut(cache, a, now);
                    }
                }
                keep.add(a);
            }

            ChaoxingClient.dedupeAssignments(keep);
            if (cb != null) {
                cb.step((p.writeCalendar ? "写入日历 " : "刷新列表 ") + keep.size() + " 条…", 88);
            }
            CalendarSyncer.Result cr = CalendarSyncer.sync(
                    ctx, p, keep, cb, p.writeCalendar,
                    cxClean, cxSource, cxClient == null ? null : cxClient.fetchedCourseIds,
                    cleanExtPrefixes, extFetchedCourseIds);

            r.items = keep;
            StringBuilder sb = new StringBuilder();
            sb.append("作业 ").append(keep.size()).append(" 条");
            if (p.writeCalendar && cr != null) {
                sb.append("，日历新建 ").append(cr.created).append(" / 更新 ").append(cr.updated);
                if (cr.failed > 0) {
                    sb.append(" / 失败 ").append(cr.failed);
                }
                if (cr.error != null) {
                    sb.append("（").append(cr.error).append("）");
                }
            }
            if (autoCleared > 0) {
                sb.append("；自动划掉已完成 ").append(autoCleared).append(" 条（已计入评分）");
            }
            if (done > 0 || old > 0) {
                sb.append("；跳过 已交").append(done).append("/过期").append(old);
            }
            if (nodl > 0) {
                sb.append("；").append(nodl).append(" 条没查到截止时间");
            }
            if (det > 0) {
                sb.append("；打开详情 ").append(det).append(" 次");
            }
            if (sum > 0) {
                sb.append("；摘要 ").append(sum).append(" 条");
            }
            StringBuilder src = new StringBuilder();
            if (p.loggedIn()) {
                src.append("app".equals(cxSource) ? "学习通App" : "学习通网页");
            }
            if (p.yktLoggedIn()) {
                if (src.length() > 0) { src.append("+"); }
                src.append("雨课堂(").append(yktCount).append(")");
            }
            if (p.moocLoggedIn()) {
                if (src.length() > 0) { src.append("+"); }
                src.append("慕课(").append(moocCount).append(")");
            }
            if (p.unipusLoggedIn()) {
                if (src.length() > 0) { src.append("+"); }
                src.append("U校园(").append(unipusCount).append(")");
            }
            if (p.kt51LoggedIn()) {
                if (src.length() > 0) { src.append("+"); }
                src.append("51课堂(").append(kt51Count).append(")");
            }
            if (src.length() > 0) {
                sb.append("；来源 ").append(src);
            }
            sb.append("；").append((System.currentTimeMillis() - t0) / 1000).append("s");
            if (cxClient != null && cxClient.riskBlocked) {
                sb.append("\n⚠ ").append(cxClient.riskNote);
            }
            if (yktClient != null && yktClient.authExpired) {
                sb.append("\n⚠ 雨课堂登录已过期，请去设置重新扫码");
            }
            if (moocClient != null && moocClient.authExpired) {
                sb.append("\n⚠ 中国大学MOOC登录已过期，请去设置重新登录");
            }
            if (unipusClient != null && unipusClient.authExpired) {
                sb.append("\n⚠ U校园登录已过期，请去设置重新登录");
            }
            r.message = sb.toString();
            r.ok = !p.writeCalendar || cr == null || cr.failed == 0;
            p.lastRisk = (cxClient != null && cxClient.riskBlocked) ? cxClient.riskNote : "";
            p.itemCache = cache.toString();
            trimCache(p);
            finish(ctx, p, r, t0);
            Notifier.showResult(ctx, "作业同步完成", r.message);
            return r;
        } catch (Throwable e) {
            Logx.e("sync crash: " + e);
            Logx.e("sync crash stack: " + stackBrief(e));
            r.ok = false;
            r.message = "同步出错：" + e.getClass().getSimpleName() + " " + e.getMessage();
            try {
                finish(ctx, p, r, t0);
            } catch (Throwable ignored) {
            }
            return r;
        }
    }

    private static boolean matchesAny(Assignment target, List<Assignment> list) {
        for (Assignment other : list) {
            if (ChaoxingClient.sameAssignment(target, other)) {
                return true;
            }
            if (target.deadlineMs > 0 && other.deadlineMs > 0
                    && Math.abs(target.deadlineMs - other.deadlineMs) <= 120000L) {
                String ca = Parse.oneLine(target.courseName);
                String cb = Parse.oneLine(other.courseName);
                if (ca.length() == 0 || cb.length() == 0 || ca.equals(cb)
                        || ChaoxingClient.courseNameScore(ca, null) < 0
                        || ChaoxingClient.courseNameScore(cb, null) < 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String stackBrief(Throwable e) {
        StackTraceElement[] st = e.getStackTrace();
        if (st == null || st.length == 0) {
            return "no stack";
        }
        StringBuilder sb = new StringBuilder();
        int n = Math.min(12, st.length);
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(" <- ");
            }
            sb.append(st[i].getClassName()).append('.').append(st[i].getMethodName())
                    .append(':').append(st[i].getLineNumber());
        }
        return sb.toString();
    }

    private static void finish(Context ctx, Prefs p, Result r, long t0) {
        p.lastSyncAt = System.currentTimeMillis();
        p.lastSyncResult = r.message;
        p.save();
        CxhwWidget.updateAll(ctx);
        Logx.i("sync done in " + (System.currentTimeMillis() - t0) + "ms: " + r.message);
    }

    private static JSONObject loadCache(Prefs p) {
        try {
            return new JSONObject(p.itemCache == null || p.itemCache.trim().length() == 0 ? "{}" : p.itemCache);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static boolean isFresh(JSONObject cache, String key, long now) {
        JSONObject c = cache.optJSONObject(key);
        if (c == null) {
            return false;
        }
        long t = c.optLong("t", 0L);
        return t > 0 && now - t < FRESH_MS && c.has("det");
    }

    private static void fillFromCache(Assignment a, JSONObject cache) {
        JSONObject c = cache.optJSONObject(CalendarSyncer.keyOf(a));
        if (c == null) {
            return;
        }
        if (a.deadlineMs <= 0) {
            a.deadlineMs = c.optLong("d", 0L);
        }
        if (a.startMs <= 0) {
            a.startMs = c.optLong("s", 0L);
        }
        if ((a.detail == null || a.detail.length() == 0) && c.has("det")) {
            a.detail = c.optString("det", "");
        }
        if ((a.summary == null || a.summary.length() == 0) && c.has("sum")) {
            String old = c.optString("sum", "");
            if (!Parse.looksLikeNoise(old)) {
                a.summary = old;
            }
        }
    }

    private static void cachePut(JSONObject cache, Assignment a, long now) {
        try {
            JSONObject c = new JSONObject();
            c.put("s", a.startMs);
            c.put("d", a.deadlineMs);
            c.put("t", now);
            String det = a.detail == null ? "" : a.detail;
            if (det.length() > 4000) {
                det = det.substring(0, 4000);
            }
            c.put("det", det);
            String sum = a.summary == null ? "" : a.summary;
            if (sum.length() > 1500) {
                sum = sum.substring(0, 1500);
            }
            c.put("sum", sum);
            cache.put(CalendarSyncer.keyOf(a), c);
        } catch (Exception ignored) {
        }
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    public static void ensureBackground(Context ctx) {
        Prefs p = Prefs.get(ctx);
        Notifier.ensureChannel(ctx);
        if (p.autoSync && p.anyLoggedIn()) {
            SyncJobService.schedule(ctx);
        }
    }

    public static void trimCache(Prefs p) {
        try {
            JSONObject cache = new JSONObject(p.itemCache == null || p.itemCache.trim().length() == 0 ? "{}" : p.itemCache);
            JSONObject out = new JSONObject();
            long now = System.currentTimeMillis();
            Iterator<String> it = cache.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject c = cache.optJSONObject(k);
                if (c != null && now - c.optLong("t", 0L) < 90L * 24 * 3600 * 1000) {
                    out.put(k, c);
                }
            }
            p.itemCache = out.toString();
        } catch (Exception ignored) {
        }
    }
}