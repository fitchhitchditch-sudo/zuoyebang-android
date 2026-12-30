package com.lzu.cxhw;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

import java.util.concurrent.atomic.AtomicBoolean;

/** 每 30 分钟后台静默拉取作业 + 独立指数退避一次性离线完成回传任务（JOB_ID_FLUSH=702）。 */
public class WatchSyncJobService extends JobService {

    private static final int JOB_ID = 701;
    private static final int JOB_ID_FLUSH = 702;
    private volatile Thread jobThread;
    private volatile AtomicBoolean activeCancel;

    public static void schedule(Context ctx) {
        schedule(ctx, false);
    }

    public static void schedule(Context ctx, boolean force) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) { return; }
            if (!force && js.getPendingJob(JOB_ID) != null) { return; }
            ComponentName cn = new ComponentName(ctx, WatchSyncJobService.class);
            JobInfo info = new JobInfo.Builder(JOB_ID, cn)
                    .setPeriodic(30L * 60L * 1000L)
                    .setRequiresBatteryNotLow(true)
                    .setPersisted(true)
                    .build();
            js.schedule(info);
        } catch (Throwable ignored) {
        }
    }

    public static void scheduleFlush(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) { return; }
            ComponentName cn = new ComponentName(ctx, WatchSyncJobService.class);
            JobInfo info = new JobInfo.Builder(JOB_ID_FLUSH, cn)
                    .setMinimumLatency(60L * 1000L)
                    .setBackoffCriteria(60L * 1000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .setPersisted(true)
                    .build();
            js.schedule(info);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        activeCancel = cancelled;
        final Context app = getApplicationContext();
        final boolean isFlushOnly = (params.getJobId() == JOB_ID_FLUSH);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                boolean needsRetry = false;
                try {
                    if (isFlushOnly) {
                        PhoneSyncClient.flushPendingDone(app);
                        needsRetry = WatchStore.hasPendingDone(app);
                    } else {
                        PhoneSyncClient.syncNow(app, true);
                        if (WatchStore.hasPendingDone(app)) {
                            scheduleFlush(app);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (!cancelled.get()) {
                        jobFinished(params, isFlushOnly && needsRetry);
                    }
                    if (jobThread == Thread.currentThread()) {
                        jobThread = null;
                    }
                }
            }
        }, "watch-job-sync");
        t.setDaemon(true);
        jobThread = t;
        t.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        AtomicBoolean c = activeCancel;
        if (c != null) { c.set(true); }
        Thread t = jobThread;
        jobThread = null;
        if (t != null) {
            PhoneSyncClient.abortActiveBtSocket(t);
            t.interrupt();
        }
        return params.getJobId() == JOB_ID_FLUSH;
    }
}