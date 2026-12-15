package com.blockpanel.app.keepalive;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 版本分流后台保活调度中心 + 国产手机权限/电池优化/自启动引导工具。
 */
public final class KeepAliveManager {

    private static final KeepAliveStrategy STRATEGY =
            (Build.VERSION.SDK_INT < 24)
                    ? new LegacyMarsDaemonStrategy()
                    : new KeepAlivePerfectStrategy();

    private KeepAliveManager() {}

    public static KeepAliveStrategy strategy() {
        return STRATEGY;
    }

    public static void start(Context ctx) {
        Context app = ctx.getApplicationContext();
        KeepAliveConfig cfg = KeepAliveConfig.load(app);
        if (!cfg.keepAliveEnabled) {
            stop(app);
            return;
        }
        KeepAliveConfig.setShouldRun(app, true);
        STRATEGY.start(app);
    }

    public static void stop(Context ctx) {
        Context app = ctx.getApplicationContext();
        KeepAliveConfig.setShouldRun(app, false);
        STRATEGY.stop(app);
    }

    public static void refreshConfig(Context ctx) {
        Context app = ctx.getApplicationContext();
        KeepAliveConfig cfg = KeepAliveConfig.load(app);
        if (cfg.keepAliveEnabled && KeepAliveConfig.shouldRun(app)) {
            STRATEGY.start(app);
        } else if (!cfg.keepAliveEnabled) {
            STRATEGY.stop(app);
        }
    }

    public static void ensureServiceAlive(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (KeepAliveConfig.shouldRun(app) && !McKeepAliveService.isRunning()) {
            STRATEGY.start(app);
        }
    }

    public static boolean isIgnoringBatteryOptimizations(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Map<String, Object> getDiagnostics(Context ctx) {
        KeepAliveConfig cfg = KeepAliveConfig.load(ctx);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("androidRelease", Build.VERSION.RELEASE);
        m.put("apiLevel", Build.VERSION.SDK_INT);
        m.put("manufacturer", Build.MANUFACTURER);
        m.put("engineId", STRATEGY.id());
        m.put("engineName", STRATEGY.displayName());
        m.put("engineDesc", STRATEGY.description());
        m.put("modules", STRATEGY.activeModules(cfg));
        m.put("serviceRunning", McKeepAliveService.isRunning());
        m.put("notifGranted", PlayerNotificationHelper.isNotificationPermissionGranted(ctx));
        m.put("batteryIgnored", isIgnoringBatteryOptimizations(ctx));
        return m;
    }

    public static void requestIgnoreBatteryOptimizations(Activity act) {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + act.getPackageName()));
            act.startActivity(i);
            return;
        } catch (Throwable ignored) {}
        try {
            act.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (Throwable ignored) {
            openAppDetails(act);
        }
    }

    public static void openNotificationSettings(Activity act) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, act.getPackageName());
                act.startActivity(i);
                return;
            }
        } catch (Throwable ignored) {}
        openAppDetails(act);
    }

    /**
     * 针对国产手机（小米/澎湃、华为/荣耀/鸿蒙、OPPO/一加/真我、vivo/iQOO、魅族、三星）跳转后台/自启动管理页，
     * 不匹配时自动降级到系统应用详情页。
     */
    public static void openOemAutoStartSettings(Activity act) {
        String brand = ((Build.MANUFACTURER != null ? Build.MANUFACTURER : "") + " "
                + (Build.BRAND != null ? Build.BRAND : "")).toLowerCase(Locale.ROOT);
        ComponentName[] targets;
        if (brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco")) {
            targets = new ComponentName[]{
                    new ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                    new ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
            };
        } else if (brand.contains("huawei") || brand.contains("honor")) {
            targets = new ComponentName[]{
                    new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                    new ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                    new ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
            };
        } else if (brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme")) {
            targets = new ComponentName[]{
                    new ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                    new ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
                    new ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
            };
        } else if (brand.contains("vivo") || brand.contains("iqoo")) {
            targets = new ComponentName[]{
                    new ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                    new ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
            };
        } else if (brand.contains("meizu")) {
            targets = new ComponentName[]{
                    new ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity")
            };
        } else if (brand.contains("samsung")) {
            targets = new ComponentName[]{
                    new ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")
            };
        } else {
            targets = new ComponentName[0];
        }

        for (ComponentName cn : targets) {
            try {
                Intent i = new Intent();
                i.setComponent(cn);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(i);
                return;
            } catch (Throwable ignored) {}
        }
        openAppDetails(act);
    }

    private static void openAppDetails(Activity act) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + act.getPackageName()));
            act.startActivity(i);
        } catch (Throwable ignored) {}
    }
}
