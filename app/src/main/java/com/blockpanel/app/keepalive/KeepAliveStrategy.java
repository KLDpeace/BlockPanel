package com.blockpanel.app.keepalive;

import android.content.Context;

import java.util.List;

/**
 * 按 Android 系统版本分流的后台保活策略抽象：
 * - Android 2.3 ~ 6.0 (API < 24): MarsDaemon 兼容策略
 * - Android 7.0 ~ 16  (API >= 24): KeepAlivePerfect 策略
 */
public interface KeepAliveStrategy {
    String id();
    String displayName();
    String description();
    List<String> activeModules(KeepAliveConfig cfg);
    void start(Context ctx);
    void stop(Context ctx);
}
