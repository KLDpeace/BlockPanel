package com.blockpanel.app.keepalive;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 监听锁屏/亮屏/解锁事件，驱动一像素透明 Activity 与保活状态检查。
 */
public final class ScreenStateReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        KeepAliveConfig cfg = KeepAliveConfig.load(context);
        if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            if (cfg.keepAliveEnabled && cfg.onePixel && KeepAliveConfig.shouldRun(context)) {
                OnePixelActivity.start(context);
            }
        } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
            OnePixelActivity.finishIfShowing(context);
            if (KeepAliveConfig.shouldRun(context)) {
                KeepAliveManager.ensureServiceAlive(context);
            }
        }
    }
}
