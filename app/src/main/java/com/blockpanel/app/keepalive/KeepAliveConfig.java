package com.blockpanel.app.keepalive;

import android.content.Context;
import android.content.SharedPreferences;

import com.mccontroller.mc.Json;

import java.util.Map;

/**
 * 保活与通知偏好读取工具（统一从 blockpanel_prefs 同步）。
 */
public final class KeepAliveConfig {

    private static final String PREF_NAME = "blockpanel_prefs";
    private static final String KEY_APP_PREFS = "appPrefs";
    private static final String KEY_SHOULD_RUN = "ka_should_run";
    private static final String KEY_SERVER_NAME = "ka_server_name";

    private static volatile Boolean shouldRunCache = null;

    public boolean keepAliveEnabled = true;
    public boolean silentAudio = true;
    public boolean onePixel = true;
    public boolean notifyPlayerJoin = true;
    public boolean notifyKeywordsEnabled = true;
    public boolean notifyCreativeMode = true;
    public boolean autoRevertCreative = false;
    public java.util.List<String> alertKeywords = new java.util.ArrayList<>();

    private KeepAliveConfig() {}

    public static KeepAliveConfig load(Context ctx) {
        KeepAliveConfig cfg = new KeepAliveConfig();
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_APP_PREFS, "");
            if (raw != null && !raw.isEmpty()) {
                Map<String, Object> m = Json.parseObject(raw);
                cfg.keepAliveEnabled = Json.bool(m, "keepAliveEnabled", true);
                cfg.silentAudio = Json.bool(m, "keepAliveSilentAudio", true);
                cfg.onePixel = Json.bool(m, "keepAliveOnePixel", true);
                cfg.notifyPlayerJoin = Json.bool(m, "notifyPlayerJoin", true);
                cfg.notifyKeywordsEnabled = Json.bool(m, "notifyKeywordsEnabled", true);
                cfg.notifyCreativeMode = Json.bool(m, "notifyCreativeMode", true);
                cfg.autoRevertCreative = Json.bool(m, "autoRevertCreative", false);
                Object kwObj = m.get("alertKeywords");
                if (kwObj instanceof java.util.List) {
                    for (Object item : (java.util.List<?>) kwObj) {
                        if (item != null) {
                            String w = String.valueOf(item).trim();
                            if (!w.isEmpty()) cfg.alertKeywords.add(w);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return cfg;
    }

    public static boolean shouldRun(Context ctx) {
        try {
            Boolean cached = shouldRunCache;
            if (cached != null && !cached) return false;
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            boolean val = sp.getBoolean(KEY_SHOULD_RUN, false);
            shouldRunCache = val;
            return val && load(ctx).keepAliveEnabled;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static void setShouldRun(Context ctx, boolean active) {
        shouldRunCache = active;
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            sp.edit().putBoolean(KEY_SHOULD_RUN, active).commit();
        } catch (Exception ignored) {}
    }

    public static void setServerName(Context ctx, String name) {
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_SERVER_NAME, name == null ? "BlockPanel" : name).apply();
        } catch (Exception ignored) {}
    }

    public static String getServerName(Context ctx) {
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String s = sp.getString(KEY_SERVER_NAME, "BlockPanel");
            return (s == null || s.trim().isEmpty()) ? "BlockPanel" : s;
        } catch (Exception ignored) {
            return "BlockPanel";
        }
    }
}
