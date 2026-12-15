package com.blockpanel.app.keepalive;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/**
 * Android 7.0 ~ 16 (API 24 ~ 36) 保活分支 —— KeepAlivePerfect 策略：
 * 集成五大机制：前台服务 + 无声音乐 + 一像素 Activity + 双进程守护 (:guard) + JobScheduler 定时检测。
 */
public final class KeepAlivePerfectStrategy implements KeepAliveStrategy {

    @Override
    public String id() {
        return "keep_alive_perfect";
    }

    @Override
    public String displayName() {
        return "KeepAlivePerfect 引擎";
    }

    @Override
    public String description() {
        return "适配 Android 7–16：前台服务 + 无声音乐 + 一像素 Activity + 双进程守护 + 定时检测";
    }

    @Override
    public List<String> activeModules(KeepAliveConfig cfg) {
        List<String> list = new ArrayList<>();
        list.add("前台服务");
        if (cfg.silentAudio) list.add("无声音乐");
        if (cfg.onePixel) list.add("一像素 Activity");
        list.add("双进程守护");
        list.add("JobScheduler 定时检测");
        return list;
    }

    @Override
    public void start(Context ctx) {
        Context app = ctx.getApplicationContext();
        Intent svc = new Intent(app, McKeepAliveService.class);
        svc.setAction(McKeepAliveService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(svc);
            } else {
                app.startService(svc);
            }
        } catch (Throwable ignored) {}
        KeepAliveJobService.schedule(app);
    }

    @Override
    public void stop(Context ctx) {
        Context app = ctx.getApplicationContext();
        KeepAliveJobService.cancel(app);
        OnePixelActivity.finishIfShowing(app);
        Intent svc = new Intent(app, McKeepAliveService.class);
        svc.setAction(McKeepAliveService.ACTION_STOP);
        try {
            app.startService(svc);
        } catch (Throwable ignored) {}
    }
}
