package com.blockpanel.app.keepalive;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import com.blockpanel.app.McSessionHolder;
import com.mccontroller.mc.Json;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 主进程常驻前台保活服务：
 * - 承载前台常驻通知（实时刷新连接状态与在线人数）
 * - Android 7-16 (KeepAlivePerfect): 协调无声音乐、一像素 Activity 锁屏监听、:guard 双进程绑定与定时巡检
 * - Android 5-6 (MarsDaemon 兼容): 协调 :guard 双进程互拉与 START_STICKY 保活
 */
public final class McKeepAliveService extends Service {

    public static final String ACTION_START = "com.blockpanel.app.KA_START";
    public static final String ACTION_STOP = "com.blockpanel.app.KA_STOP";
    public static final String ACTION_REVIVE = "com.blockpanel.app.KA_REVIVE";

    private static volatile boolean running = false;

    private final IBinder localBinder = new LocalBinder();
    private final SilentAudioPlayer silentAudio = new SilentAudioPlayer();
    private final ScreenStateReceiver screenReceiver = new ScreenStateReceiver();
    private PowerManager.WakeLock wakeLock;
    private ScheduledExecutorService watchdog;
    private boolean screenReceiverRegistered = false;
    private volatile boolean guardBound = false;
    private volatile boolean stopping = false;

    public static final class LocalBinder extends Binder {}

    private final ServiceConnection guardConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            guardBound = true;
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            guardBound = false;
            if (!stopping && KeepAliveConfig.shouldRun(McKeepAliveService.this)) {
                bindGuardService();
            }
        }
    };

    public static boolean isRunning() {
        return running;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        stopping = false;
        promoteForeground();
        registerScreenReceiver();
        startWatchdog();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_REVIVE;
        if (ACTION_STOP.equals(action)) {
            stopping = true;
            teardownAll();
            stopSelf();
            return START_NOT_STICKY;
        }

        stopping = false;
        KeepAliveConfig cfg = KeepAliveConfig.load(this);
        if (!cfg.keepAliveEnabled || !KeepAliveConfig.shouldRun(this)) {
            stopping = true;
            teardownAll();
            stopSelf();
            return START_NOT_STICKY;
        }

        promoteForeground();
        acquireWakeLock();
        applyModules(cfg);
        bindGuardService();

        // 若因进程被杀后由守护进程/JobScheduler 拉起，自动恢复连接以继续监听玩家加入
        if (ACTION_REVIVE.equals(action) || intent == null) {
            try {
                McSessionHolder.get(this).autoConnectIfDisconnected();
            } catch (Throwable ignored) {}
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return localBinder;
    }

    @Override
    public void onDestroy() {
        running = false;
        teardownAll();
        if (!stopping && KeepAliveConfig.shouldRun(this)) {
            // 非主动停止时尝试通知守护进程拉起
            try {
                Intent i = new Intent(this, GuardRemoteService.class);
                i.putExtra(GuardRemoteService.EXTRA_SHOULD_GUARD, true);
                startService(i);
            } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }

    private void applyModules(KeepAliveConfig cfg) {
        // Android 7.0+ (KeepAlivePerfect) 按开关启用无声音乐
        if (Build.VERSION.SDK_INT >= 24 && cfg.silentAudio) {
            silentAudio.start();
        } else {
            silentAudio.stop();
        }
        if (!cfg.onePixel) {
            OnePixelActivity.finishIfShowing(this);
        }
    }

    private void promoteForeground() {
        try {
            KeepAliveConfig cfg = KeepAliveConfig.load(this);
            McSessionHolder holder = McSessionHolder.peek();
            String srvName = KeepAliveConfig.getServerName(this);
            String st = "disconnected";
            int online = 0;
            int max = 0;
            if (holder != null) {
                Map<String, Object> snap = holder.getSnapshot();
                st = Json.str(snap, "state", "disconnected");
                online = Json.num(snap, "onlinePlayers", 0);
                max = Json.num(snap, "maxPlayers", 0);
                srvName = holder.getActiveServerName();
            }
            Notification n = PlayerNotificationHelper.buildForegroundNotification(
                    this, srvName, st, online, max, KeepAliveManager.strategy().displayName()
            );
            if (Build.VERSION.SDK_INT >= 29) {
                int fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
                if (Build.VERSION.SDK_INT >= 24 && cfg.silentAudio) {
                    fgsType |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
                }
                startForeground(PlayerNotificationHelper.FOREGROUND_NOTIF_ID, n, fgsType);
            } else {
                startForeground(PlayerNotificationHelper.FOREGROUND_NOTIF_ID, n);
            }
        } catch (Throwable ignored) {}
    }

    public static void updateNotification(Context ctx, String serverName, String connState, int online, int max) {
        if (!running) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification n = PlayerNotificationHelper.buildForegroundNotification(
                    ctx, serverName, connState, online, max, KeepAliveManager.strategy().displayName()
            );
            nm.notify(PlayerNotificationHelper.FOREGROUND_NOTIF_ID, n);
        } catch (Throwable ignored) {}
    }

    private void registerScreenReceiver() {
        if (screenReceiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, f);
            }
            screenReceiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    private void bindGuardService() {
        if (guardBound) return;
        try {
            Intent i = new Intent(this, GuardRemoteService.class);
            i.putExtra(GuardRemoteService.EXTRA_SHOULD_GUARD, true);
            bindService(i, guardConn, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
        } catch (Throwable ignored) {}
    }

    private void unbindGuardSafe() {
        // 必须先通知 :guard 停止守护，再解绑；否则解绑触发 GuardRemoteService.onDestroy 会误判主进程被杀并立即拉起重连
        if (stopping) {
            try {
                Intent i = new Intent(this, GuardRemoteService.class);
                i.setAction("STOP_GUARD");
                startService(i);
            } catch (Throwable ignored) {}
        }
        if (guardBound) {
            guardBound = false;
            try { unbindService(guardConn); } catch (Throwable ignored) {}
        }
    }

    private void startWatchdog() {
        if (watchdog != null) return;
        watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "bp-ka-watchdog");
            t.setDaemon(true);
            return t;
        });
        watchdog.scheduleWithFixedDelay(() -> {
            if (stopping || !KeepAliveConfig.shouldRun(this)) return;
            if (!guardBound) bindGuardService();
            KeepAliveConfig cfg = KeepAliveConfig.load(this);
            if (Build.VERSION.SDK_INT >= 24 && cfg.silentAudio && !silentAudio.isRunning()) {
                silentAudio.start();
            }
        }, 45, 60, TimeUnit.SECONDS);
    }

    private synchronized void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BlockPanel:KeepAlive");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire(12 * 60 * 60 * 1000L);
            }
        } catch (Throwable ignored) {}
    }

    private synchronized void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void teardownAll() {
        silentAudio.stop();
        OnePixelActivity.finishIfShowing(this);
        unbindGuardSafe();
        releaseWakeLock();
        if (screenReceiverRegistered) {
            screenReceiverRegistered = false;
            try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) {}
        }
        if (watchdog != null) {
            watchdog.shutdownNow();
            watchdog = null;
        }
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Throwable ignored) {}
    }
}
