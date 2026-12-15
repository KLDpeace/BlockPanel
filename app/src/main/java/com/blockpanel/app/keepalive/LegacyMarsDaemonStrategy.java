package com.blockpanel.app.keepalive;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

import java.util.Arrays;
import java.util.List;

/**
 * Android 2.3 ~ 6.0 (API < 24) 保活分支 —— MarsDaemon 兼容策略：
 * 采用双进程互拉守护 (:guard) + START_STICKY 常驻服务 + AlarmManager 周期唤醒。
 * （纯 Java/DEX 实现，不捆绑仅 32 位的老旧 .so，避免导致现代 64 位 Android 14-16 手机无法安装 APK）
 */
public final class LegacyMarsDaemonStrategy implements KeepAliveStrategy {

    private static final int ALARM_REQ_CODE = 6601;

    @Override
    public String id() {
        return "mars_daemon";
    }

    @Override
    public String displayName() {
        return "MarsDaemon 兼容引擎";
    }

    @Override
    public String description() {
        return "适配 Android 2.3–6.0：双进程互拉守护 + Sticky 常驻 + Alarm 定时拉起";
    }

    @Override
    public List<String> activeModules(KeepAliveConfig cfg) {
        return Arrays.asList("双进程守护", "Sticky 服务", "Alarm 定时拉起", "常驻通知");
    }

    @Override
    public void start(Context ctx) {
        Context app = ctx.getApplicationContext();
        Intent svc = new Intent(app, McKeepAliveService.class);
        svc.setAction(McKeepAliveService.ACTION_START);
        try {
            app.startService(svc);
        } catch (Throwable ignored) {}
        scheduleAlarm(app);
    }

    @Override
    public void stop(Context ctx) {
        Context app = ctx.getApplicationContext();
        cancelAlarm(app);
        Intent svc = new Intent(app, McKeepAliveService.class);
        svc.setAction(McKeepAliveService.ACTION_STOP);
        try {
            app.startService(svc);
        } catch (Throwable ignored) {}
    }

    private void scheduleAlarm(Context app) {
        try {
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = alarmIntent(app);
            long interval = 60 * 1000L;
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + interval, interval, pi);
        } catch (Throwable ignored) {}
    }

    private void cancelAlarm(Context app) {
        try {
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(alarmIntent(app));
        } catch (Throwable ignored) {}
    }

    private PendingIntent alarmIntent(Context app) {
        Intent i = new Intent(app, KeepAliveReceiver.class);
        i.setAction(KeepAliveReceiver.ACTION_ALARM_WAKEUP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(app, ALARM_REQ_CODE, i, flags);
    }
}
