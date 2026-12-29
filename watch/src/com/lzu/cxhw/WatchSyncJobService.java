package com.lzu.cxhw;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/** 每 30 分钟后台静默从手机拉取最新作业并冲刷离线完成队列（Iter 5）。 */
public class WatchSyncJobService extends JobService {

    private static final int JOB_ID = 701;
    private volatile Thread jobThread;
    private volatile boolean stopped = false;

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

    @Override
    public boolean onStartJob(final JobParameters params) {
        stopped = false;
        final Context app = getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    PhoneSyncClient.syncNow(app, true);
                } finally {
                    boolean needsRetry = WatchStore.hasPendingDone(app);
                    if (!stopped) {
                        jobFinished(params, needsRetry);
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
        stopped = true;
        Thread t = jobThread;
        jobThread = null;
        if (t != null) {
            PhoneSyncClient.abortActiveBtSocket(t);
            t.interrupt();
        }
        return true;
    }
}