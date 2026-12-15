package com.blockpanel.app.keepalive;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;

/**
 * 独立子进程守护服务（android:process=":guard"）：
 * 与主进程 McKeepAliveService 双向绑定互拉，同时服务于 Android 5-6 (MarsDaemon 策略)
 * 与 Android 7-16 (KeepAlivePerfect 策略) 的双进程守护环节。
 */
public final class GuardRemoteService extends Service {

    public static final String EXTRA_SHOULD_GUARD = "should_guard";

    private final IBinder binder = new LocalGuardBinder();
    private volatile boolean shouldGuard = true;
    private volatile boolean boundToMain = false;

    public static final class LocalGuardBinder extends Binder {}

    private final ServiceConnection mainConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            boundToMain = true;
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            boundToMain = false;
            if (shouldGuard) {
                reviveMainService();
            }
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        if (intent != null) {
            shouldGuard = intent.getBooleanExtra(EXTRA_SHOULD_GUARD, true);
        }
        if (shouldGuard) {
            bindMainService();
        }
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "STOP_GUARD".equals(intent.getAction())) {
            shouldGuard = false;
            unbindMainSafe();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null) {
            shouldGuard = intent.getBooleanExtra(EXTRA_SHOULD_GUARD, true);
        }
        if (shouldGuard) {
            bindMainService();
            return START_STICKY;
        }
        return START_NOT_STICKY;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // 正常解绑（主进程主动断开）时直接关闭守护，避免 onDestroy 误判主进程被杀而拉起重连
        shouldGuard = false;
        unbindMainSafe();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        unbindMainSafe();
        if (shouldGuard) {
            reviveMainService();
        }
        super.onDestroy();
    }

    private void bindMainService() {
        if (boundToMain) return;
        try {
            Intent i = new Intent(this, McKeepAliveService.class);
            bindService(i, mainConn, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
        } catch (Throwable ignored) {}
    }

    private void unbindMainSafe() {
        if (boundToMain) {
            boundToMain = false;
            try { unbindService(mainConn); } catch (Throwable ignored) {}
        }
    }

    private void reviveMainService() {
        try {
            Intent i = new Intent(this, McKeepAliveService.class);
            i.setAction(McKeepAliveService.ACTION_REVIVE);
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
            bindMainService();
        } catch (Throwable ignored) {}
    }
}
