package com.blockpanel.app.keepalive;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;

/**
 * 定时检测任务（KeepAlivePerfect 机制）：
 * 通过系统 JobScheduler 定期巡检主保活服务存活状态，发现被国产系统查杀时自动拉起。
 */
public final class KeepAliveJobService extends JobService {

    public static final int JOB_ID = 7701;

    @Override
    public boolean onStartJob(JobParameters params) {
        try {
            if (KeepAliveConfig.shouldRun(this)) {
                KeepAliveManager.ensureServiceAlive(this);
            } else {
                cancel(this);
            }
        } catch (Throwable ignored) {}
        jobFinished(params, false);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return KeepAliveConfig.shouldRun(this);
    }

    public static void schedule(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            ComponentName cn = new ComponentName(ctx.getApplicationContext(), KeepAliveJobService.class);
            JobInfo.Builder b = new JobInfo.Builder(JOB_ID, cn)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true);
            if (Build.VERSION.SDK_INT >= 24) {
                // Android 7.0+ 最小周期为 15 分钟
                b.setPeriodic(15 * 60 * 1000L, 5 * 60 * 1000L);
            } else {
                b.setPeriodic(60 * 1000L);
            }
            js.schedule(b.build());
        } catch (Throwable ignored) {}
    }

    public static void cancel(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) js.cancel(JOB_ID);
        } catch (Throwable ignored) {}
    }
}
