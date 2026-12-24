package com.lzu.cxhw;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/** 每天自动同步一次。 */
public class SyncJobService extends JobService {

    private static final int JOB_ID = 20261127;
    private volatile boolean running = false;

    public static void schedule(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) {
                return;
            }
            // 注意：setPeriodic 不能和 setOverrideDeadline 混用（会抛 IllegalArgumentException），
            // 所以这里只用周期任务 + 指数退避；App 打开时另有 onResume 兜底同步。
            JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(c, SyncJobService.class))
                    .setPersisted(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setBackoffCriteria(30L * 60 * 1000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .setPeriodic(12L * 60 * 60 * 1000)
                    .build();
            js.schedule(job);
            Logx.i("job scheduled: every 12h, persisted");
        } catch (Throwable e) {
            Logx.w("job schedule failed: " + e);
        }
    }

    public static void cancel(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) {
                js.cancel(JOB_ID);
            }
        } catch (Exception e) {
            Logx.w("job cancel failed: " + e);
        }
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        Prefs p = Prefs.get(this);
        if (!p.autoSync || !p.anyLoggedIn()) {
            return false;
        }
        running = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                SyncEngine.Result r = SyncEngine.run(SyncJobService.this, null);
                Logx.i("background sync: " + r.message);
                running = false;
                jobFinished(params, false);
            }
        }, "cxhw-job").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return !running;
    }
}
