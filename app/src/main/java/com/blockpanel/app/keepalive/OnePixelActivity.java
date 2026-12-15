package com.blockpanel.app.keepalive;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;

import java.lang.ref.WeakReference;

/**
 * 一像素透明 Activity（KeepAlivePerfect 核心机制之一）：
 * 仅在锁屏后挂载 1x1 不可触摸/不可聚焦窗口提升进程可见度，亮屏/解锁后立即销毁。
 */
public final class OnePixelActivity extends Activity {

    public static final String ACTION_FINISH = "com.blockpanel.app.ACTION_FINISH_ONE_PIXEL";
    private static WeakReference<OnePixelActivity> currentRef;

    private final BroadcastReceiver finishReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            finishSafe();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentRef = new WeakReference<>(this);

        Window win = getWindow();
        if (win != null) {
            win.setGravity(Gravity.START | Gravity.TOP);
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.x = 0;
            lp.y = 0;
            lp.width = 1;
            lp.height = 1;
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            win.setAttributes(lp);
        }

        IntentFilter filter = new IntentFilter(ACTION_FINISH);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(finishReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(finishReceiver, filter);
        }
        checkScreenAndFinish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkScreenAndFinish();
    }

    private void checkScreenAndFinish() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isInteractive()) {
                finishSafe();
            }
        } catch (Throwable ignored) {}
    }

    public void finishSafe() {
        if (!isFinishing()) {
            finish();
            overridePendingTransition(0, 0);
        }
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(finishReceiver);
        } catch (Throwable ignored) {}
        if (currentRef != null && currentRef.get() == this) {
            currentRef = null;
        }
        super.onDestroy();
    }

    public static void start(Context ctx) {
        try {
            Intent intent = new Intent(ctx.getApplicationContext(), OnePixelActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            ctx.getApplicationContext().startActivity(intent);
        } catch (Throwable ignored) {
            // Android 10+ 后台弹出限制时静默跳过，避免影响主保活流程
        }
    }

    public static void finishIfShowing(Context ctx) {
        try {
            OnePixelActivity act = currentRef != null ? currentRef.get() : null;
            if (act != null) act.finishSafe();
            Intent intent = new Intent(ACTION_FINISH);
            intent.setPackage(ctx.getPackageName());
            ctx.sendBroadcast(intent);
        } catch (Throwable ignored) {}
    }
}
