package com.blockpanel.app.keepalive;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import com.blockpanel.app.MainActivity;
import com.blockpanel.app.R;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 统一管理前台保活常驻通知与玩家加入游戏高优先级提醒通知（适配 Android 5 ~ 16）。
 */
public final class PlayerNotificationHelper {

    public static final String CHANNEL_KEEPALIVE = "blockpanel_keepalive";
    public static final String CHANNEL_PLAYER_JOIN = "blockpanel_player_join";
    public static final String CHANNEL_KEYWORD_ALERT = "blockpanel_keyword_alert";
    public static final String CHANNEL_CREATIVE_ALERT = "blockpanel_creative_alert";
    public static final String CHANNEL_AI_CONFIRM = "blockpanel_ai_confirm";
    public static final String CHANNEL_AI_ALERT = "blockpanel_ai_alert";
    public static final int FOREGROUND_NOTIF_ID = 1001;
    private static final String GROUP_PLAYER_JOIN = "com.blockpanel.app.PLAYER_JOIN";
    private static final String GROUP_KEYWORD_ALERT = "com.blockpanel.app.KEYWORD_ALERT";
    private static final String GROUP_CREATIVE_ALERT = "com.blockpanel.app.CREATIVE_ALERT";
    private static final String GROUP_AI_CONFIRM = "com.blockpanel.app.AI_CONFIRM";
    private static final String GROUP_AI_ALERT = "com.blockpanel.app.AI_ALERT";
    private static final long AI_ALERT_MIN_INTERVAL_MS = 30_000L;
    private static final ConcurrentHashMap<String, Long> AI_ALERT_LAST_MS = new ConcurrentHashMap<>();
    private static final AtomicInteger JOIN_SEQ = new AtomicInteger(0);
    private static final AtomicInteger KEYWORD_SEQ = new AtomicInteger(0);
    private static final AtomicInteger CREATIVE_SEQ = new AtomicInteger(0);
    private static final AtomicInteger AI_CONFIRM_SEQ = new AtomicInteger(0);
    private static final AtomicInteger AI_ALERT_SEQ = new AtomicInteger(0);

    private PlayerNotificationHelper() {}

    public static void ensureChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        NotificationChannel ka = new NotificationChannel(
                CHANNEL_KEEPALIVE,
                "后台保活服务",
                NotificationManager.IMPORTANCE_LOW
        );
        ka.setDescription("保持与 Minecraft 服务器的后台长连接，接收玩家上线通知");
        ka.setShowBadge(false);
        ka.setSound(null, null);
        ka.enableVibration(false);
        nm.createNotificationChannel(ka);

        NotificationChannel join = new NotificationChannel(
                CHANNEL_PLAYER_JOIN,
                "玩家加入游戏通知",
                NotificationManager.IMPORTANCE_HIGH
        );
        join.setDescription("当有新玩家进入服务器时发送实时提醒");
        join.setShowBadge(true);
        join.enableVibration(true);
        nm.createNotificationChannel(join);

        NotificationChannel kw = new NotificationChannel(
                CHANNEL_KEYWORD_ALERT,
                "特定词消息提醒",
                NotificationManager.IMPORTANCE_HIGH
        );
        kw.setDescription("当服务器聊天或系统消息包含设定的特定词时立即提醒");
        kw.setShowBadge(true);
        kw.enableVibration(true);
        nm.createNotificationChannel(kw);

        NotificationChannel cr = new NotificationChannel(
                CHANNEL_CREATIVE_ALERT,
                "玩家开创提醒",
                NotificationManager.IMPORTANCE_HIGH
        );
        cr.setDescription("当有玩家切入创造模式时立即提醒");
        cr.setShowBadge(true);
        cr.enableVibration(true);
        nm.createNotificationChannel(cr);

        NotificationChannel ai = new NotificationChannel(
                CHANNEL_AI_CONFIRM,
                "AI 高危指令确认",
                NotificationManager.IMPORTANCE_HIGH
        );
        ai.setDescription("后台 AI 触发器拟执行高危指令时发送高优先级确认通知");
        ai.setShowBadge(true);
        ai.enableVibration(true);
        nm.createNotificationChannel(ai);

        NotificationChannel aiAlert = new NotificationChannel(
                CHANNEL_AI_ALERT,
                "AI 主动提醒",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        aiAlert.setDescription("后台 AI 触发器在需要时主动推送的常规状态或异常提醒");
        aiAlert.setShowBadge(true);
        nm.createNotificationChannel(aiAlert);
    }

    public static boolean isNotificationPermissionGranted(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        if (Build.VERSION.SDK_INT >= 24) {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && !nm.areNotificationsEnabled()) return false;
        }
        return true;
    }

    private static PendingIntent openAppPendingIntent(Context ctx, String targetTab, int reqCode) {
        Intent intent = new Intent(ctx, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (targetTab != null) intent.putExtra("open_tab", targetTab);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(ctx, reqCode, intent, flags);
    }

    @SuppressWarnings("deprecation")
    public static Notification buildForegroundNotification(
            Context ctx,
            String serverName,
            String connState,
            int onlineCount,
            int maxPlayers,
            String engineName
    ) {
        ensureChannels(ctx);
        String name = (serverName == null || serverName.trim().isEmpty()) ? "BlockPanel" : serverName.trim();
        String title;
        String text;
        if ("online".equals(connState)) {
            title = name + " · 已连接";
            text = "当前在线 " + onlineCount + (maxPlayers > 0 ? "/" + maxPlayers : "") + " 人 · " + engineName + " 运行中";
        } else if ("connecting".equals(connState) || "reconnecting".equals(connState)) {
            title = name + " · 正在连接";
            text = "后台保持连接中 · " + engineName;
        } else {
            title = "BlockPanel 后台守护中";
            text = engineName + " 已就绪，等待服务器连接";
        }

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(ctx, CHANNEL_KEEPALIVE)
                : new Notification.Builder(ctx);

        b.setSmallIcon(R.drawable.ic_stat_blockpanel)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openAppPendingIntent(ctx, "home", 101));

        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(Notification.PRIORITY_LOW);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    @SuppressWarnings("deprecation")
    public static boolean notifyPlayerJoined(Context ctx, String serverName, String playerName, int onlineCount) {
        if (!isNotificationPermissionGranted(ctx)) return false;
        ensureChannels(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;

        String srv = (serverName == null || serverName.trim().isEmpty()) ? "Minecraft 服务器" : serverName.trim();
        String title = "玩家加入 · " + srv;
        String body = playerName + " 加入了游戏（当前在线 " + Math.max(1, onlineCount) + " 人）";

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(ctx, CHANNEL_PLAYER_JOIN)
                : new Notification.Builder(ctx);

        int nid = 2000 + (JOIN_SEQ.incrementAndGet() % 30);
        b.setSmallIcon(R.drawable.ic_stat_blockpanel)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setGroup(GROUP_PLAYER_JOIN)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .setContentIntent(openAppPendingIntent(ctx, "players", nid));

        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(Notification.PRIORITY_HIGH);
            b.setDefaults(Notification.DEFAULT_ALL);
        }
        nm.notify(nid, b.build());
        return true;
    }

    @SuppressWarnings("deprecation")
    public static boolean notifyKeywordMatched(Context ctx, String serverName, String keyword, String messageText) {
        if (!isNotificationPermissionGranted(ctx)) return false;
        ensureChannels(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;

        String srv = (serverName == null || serverName.trim().isEmpty()) ? "Minecraft 服务器" : serverName.trim();
        String title = "特定词「" + keyword + "」· " + srv;
        String body = messageText != null ? messageText : "";

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(ctx, CHANNEL_KEYWORD_ALERT)
                : new Notification.Builder(ctx);

        int nid = 3000 + (KEYWORD_SEQ.incrementAndGet() % 30);
        b.setSmallIcon(R.drawable.ic_stat_blockpanel)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setGroup(GROUP_KEYWORD_ALERT)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .setContentIntent(openAppPendingIntent(ctx, "terminal", nid));

        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(Notification.PRIORITY_HIGH);
            b.setDefaults(Notification.DEFAULT_ALL);
        }
        nm.notify(nid, b.build());
        return true;
    }

    @SuppressWarnings("deprecation")
    public static boolean notifyCreativeMode(Context ctx, String serverName, String username, boolean autoReverted) {
        if (!isNotificationPermissionGranted(ctx)) return false;
        ensureChannels(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;

        String srv = (serverName == null || serverName.trim().isEmpty()) ? "Minecraft 服务器" : serverName.trim();
        String title = "开创提醒 · " + srv;
        String body = autoReverted
                ? (username + " 开启了创造模式（已自动切换回生存）")
                : (username + " 开启了创造模式");

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(ctx, CHANNEL_CREATIVE_ALERT)
                : new Notification.Builder(ctx);

        int nid = 4000 + (CREATIVE_SEQ.incrementAndGet() % 30);
        b.setSmallIcon(R.drawable.ic_stat_blockpanel)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setGroup(GROUP_CREATIVE_ALERT)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .setContentIntent(openAppPendingIntent(ctx, "players", nid));

        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(Notification.PRIORITY_HIGH);
            b.setDefaults(Notification.DEFAULT_ALL);
        }
        nm.notify(nid, b.build());
        return true;
    }

    @SuppressWarnings("deprecation")
    public static boolean notifyAiPendingConfirm(
            Context ctx,
            String serverName,
            String triggerName,
            String command,
            String reason
    ) {
        if (!isNotificationPermissionGranted(ctx)) return false;
        ensureChannels(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;

        String srv = (serverName == null || serverName.trim().isEmpty()) ? "Minecraft 服务器" : serverName.trim();
        String trg = (triggerName == null || triggerName.trim().isEmpty()) ? "后台触发器" : triggerName.trim();
        String title = "AI 高危指令待确认 · " + srv;
        String body = "[" + trg + "] 拟执行：" + command + (reason != null && !reason.isEmpty() ? "\n原因：" + reason : "");

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(ctx, CHANNEL_AI_CONFIRM)
                : new Notification.Builder(ctx);

        int nid = 5000 + (AI_CONFIRM_SEQ.incrementAndGet() % 30);
        b.setSmallIcon(R.drawable.ic_stat_blockpanel)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setGroup(GROUP_AI_CONFIRM)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .setContentIntent(openAppPendingIntent(ctx, "terminal", nid));

        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(Notification.PRIORITY_HIGH);
            b.setDefaults(Notification.DEFAULT_ALL);
        }
        nm.notify(nid, b.build());
        return true;
    }

    public static boolean notifyAiAlert(Context ctx, String title, String body, boolean urgent) {
        return notifyAiAlert(ctx, "", title, body, urgent);
    }

    @SuppressWarnings("deprecation")
    public static boolean notifyAiAlert(
            Context ctx,
            String serverName,
            String title,
            String body,
            boolean urgent
    ) {
        if (!isNotificationPermissionGranted(ctx)) return false;
        ensureChannels(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;

        String srvKey = (serverName == null || serverName.trim().isEmpty()) ? "_default" : serverName.trim();
        long now = System.currentTimeMillis();
        if (!urgent) {
            Long prev = AI_ALERT_LAST_MS.get(srvKey);
            if (prev != null && (now - prev) < AI_ALERT_MIN_INTERVAL_MS) {
                return false;
            }
            AI_ALERT_LAST_MS.put(srvKey, now);
        }

        String safeTitle = (title == null || title.trim().isEmpty())
                ? ("AI 主动提醒" + ("_default".equals(srvKey) ? "" : " · " + srvKey))
                : title.trim();
        String safeBody = body != null ? body.trim() : "";

        String channel = urgent ? CHANNEL_AI_CONFIRM : CHANNEL_AI_ALERT;
        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(ctx, channel)
                : new Notification.Builder(ctx);

        int nid = 6000 + (AI_ALERT_SEQ.incrementAndGet() % 30);
        b.setSmallIcon(R.drawable.ic_stat_blockpanel)
                .setContentTitle(safeTitle)
                .setContentText(safeBody)
                .setStyle(new Notification.BigTextStyle().bigText(safeBody))
                .setAutoCancel(true)
                .setGroup(urgent ? GROUP_AI_CONFIRM : GROUP_AI_ALERT)
                .setWhen(now)
                .setShowWhen(true)
                .setContentIntent(openAppPendingIntent(ctx, "terminal", nid));

        if (Build.VERSION.SDK_INT < 26) {
            if (urgent) {
                b.setPriority(Notification.PRIORITY_HIGH);
                b.setDefaults(Notification.DEFAULT_ALL);
            } else {
                b.setPriority(Notification.PRIORITY_DEFAULT);
            }
        }
        nm.notify(nid, b.build());
        return true;
    }
}
