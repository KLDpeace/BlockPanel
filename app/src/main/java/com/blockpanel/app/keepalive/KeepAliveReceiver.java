package com.blockpanel.app.keepalive;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机自启、应用更新及低版本 MarsDaemon 定时唤醒广播接收器。
 */
public final class KeepAliveReceiver extends BroadcastReceiver {

    public static final String ACTION_ALARM_WAKEUP = "com.blockpanel.app.ACTION_ALARM_WAKEUP";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        if (KeepAliveConfig.shouldRun(context)) {
            KeepAliveManager.ensureServiceAlive(context);
        }
    }
}
