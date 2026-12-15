package com.blockpanel.app;

import android.content.Context;
import android.content.SharedPreferences;

import com.blockpanel.app.ai.AiMemoryStore;
import com.blockpanel.app.ai.BackgroundAiWakeEngine;
import com.blockpanel.app.keepalive.KeepAliveConfig;
import com.blockpanel.app.keepalive.KeepAliveManager;
import com.blockpanel.app.keepalive.McKeepAliveService;
import com.blockpanel.app.keepalive.PlayerNotificationHelper;
import com.mccontroller.mc.Json;
import com.mccontroller.mc.McControllerClient;
import com.mccontroller.mc.ProtocolMap;
import com.mccontroller.mc.ServerPinger;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 应用级会话单例：持有 McControllerClient 与后台保活/通知联动、持久化对话记录、特定词提醒及开创监控记录，
 * 确保 MainActivity 退至后台或被系统回收时，MC 服务器长连接与各项提醒不中断。
 */
public final class McSessionHolder implements McControllerClient.Listener {

    public interface UiCallback extends McControllerClient.Listener {
        void onKeywordMatched(String keyword, String text);
        void onCreativeRecorded(Map<String, Object> record);
        void onAiWakeLog(Map<String, Object> log);
        void onAiPendingConfirm(Map<String, Object> pending);
    }

    private static volatile McSessionHolder INSTANCE;

    private final Context appContext;
    private final McControllerClient mcClient;
    private final AiMemoryStore memoryStore;
    private final BackgroundAiWakeEngine aiWakeEngine;
    private final ExecutorService persistPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "bp-persist");
        t.setDaemon(true);
        return t;
    });
    private final List<Map<String, Object>> creativeLog = Collections.synchronizedList(new ArrayList<>());
    private final AtomicLong creativeSeq = new AtomicLong(1);
    private final File chatHistoryFile;
    private final File creativeLogFile;

    private volatile UiCallback uiListener;
    private volatile String activeServerName = "BlockPanel";
    private volatile boolean userDisconnected = false;

    private McSessionHolder(Context ctx) {
        this.appContext = ctx.getApplicationContext();
        this.activeServerName = KeepAliveConfig.getServerName(appContext);
        this.chatHistoryFile = new File(appContext.getFilesDir(), "chat_history.json");
        this.creativeLogFile = new File(appContext.getFilesDir(), "creative_log.json");
        this.memoryStore = new AiMemoryStore(appContext);
        try {
            String protoJson = readAssetText(appContext, "protocol_map.json");
            ProtocolMap protocolMap = new ProtocolMap(protoJson);
            this.mcClient = new McControllerClient(protocolMap, this);
        } catch (Exception e) {
            throw new RuntimeException("Failed to load protocol_map.json", e);
        }
        this.aiWakeEngine = new BackgroundAiWakeEngine(appContext, memoryStore, new BackgroundAiWakeEngine.Host() {
            @Override
            public Map<String, Object> getMcSnapshot() {
                return mcClient.getSnapshot();
            }

            @Override
            public Map<String, Object> execCommand(String command, int timeoutMs) {
                return mcClient.execCommand(command, timeoutMs);
            }

            @Override
            public String getActiveServerName() {
                return activeServerName;
            }

            @Override
            public void onAiWakeLog(Map<String, Object> log) {
                UiCallback ui = uiListener;
                if (ui != null) ui.onAiWakeLog(log);
            }

            @Override
            public void onAiPendingConfirm(Map<String, Object> pending) {
                UiCallback ui = uiListener;
                if (ui != null) ui.onAiPendingConfirm(pending);
            }
        });
        loadPersistedChatHistory();
        loadPersistedCreativeLog();
    }

    public static McSessionHolder get(Context ctx) {
        if (INSTANCE == null) {
            synchronized (McSessionHolder.class) {
                if (INSTANCE == null) {
                    INSTANCE = new McSessionHolder(ctx);
                }
            }
        }
        return INSTANCE;
    }

    public static McSessionHolder peek() {
        return INSTANCE;
    }

    public void setUiListener(UiCallback listener) {
        this.uiListener = listener;
    }

    public String getActiveServerName() {
        return activeServerName;
    }

    public AiMemoryStore getMemoryStore() {
        return memoryStore;
    }

    public BackgroundAiWakeEngine getAiWakeEngine() {
        return aiWakeEngine;
    }

    public Map<String, Object> getSnapshot() {
        return mcClient.getSnapshot();
    }

    public ServerPinger.PingResult pingOnly(String host, int port) throws Exception {
        return mcClient.pingOnly(host, port);
    }

    public void connect(McControllerClient.Config cfg, String serverName) {
        userDisconnected = false;
        if (serverName != null && !serverName.trim().isEmpty()) {
            this.activeServerName = serverName.trim();
            KeepAliveConfig.setServerName(appContext, this.activeServerName);
        }
        mcClient.connect(cfg);
        KeepAliveConfig kaCfg = KeepAliveConfig.load(appContext);
        if (kaCfg.keepAliveEnabled) {
            KeepAliveManager.start(appContext);
        }
    }

    public void disconnect() {
        userDisconnected = true;
        KeepAliveManager.stop(appContext);
        mcClient.disconnect();
    }

    public Map<String, Object> execCommand(String command, int timeoutMs) {
        return mcClient.execCommand(command, timeoutMs);
    }

    public void clearTerminal() {
        mcClient.clearTerminal();
        saveChatHistoryAsync();
    }

    public boolean deleteTerminalEntry(String id) {
        boolean ok = mcClient.deleteTerminalEntry(id);
        if (ok) saveChatHistoryAsync();
        return ok;
    }

    public void startSpectate(String username) {
        mcClient.startSpectate(username);
    }

    public void stopSpectate() {
        mcClient.stopSpectate();
    }

    public Map<String, Object> getPovSnapshot(long clientMeshVer, boolean forceMesh, int maxRenderChunks) {
        return mcClient.getPovSnapshot(clientMeshVer, forceMesh, maxRenderChunks);
    }

    public void moveSelf(double forward, double strafe, boolean jump, boolean sneak, boolean sprint, boolean flying, boolean autoJump, float yawDelta, float pitchDelta) {
        mcClient.moveSelf(forward, strafe, jump, sneak, sprint, flying, autoJump, yawDelta, pitchDelta);
    }

    public boolean setCreativeSlot(int slotIdx, int itemId, int count) {
        return mcClient.setCreativeSlot(slotIdx, itemId, count);
    }

    public com.mccontroller.mc.WorldViewStore getWorldViewStore() {
        return mcClient.getWorldViewStore();
    }

    public String getWorldTimeSlot() {
        return mcClient.getWorldTimeSlot();
    }

    public Map<String, Object> getPovHudSnapshot(int maxRenderChunks) {
        return mcClient.getPovHudSnapshot(maxRenderChunks);
    }

    public List<Map<String, Object>> getCreativeCatalog() {
        return mcClient.getCreativeCatalog();
    }

    public void selectHotbarSlot(int slot) {
        mcClient.selectHotbarSlot(slot);
    }

    public void performAction(boolean useItem) {
        mcClient.performAction(useItem);
    }

    public void performBedrockAction(int mode) {
        mcClient.performBedrockAction(mode);
    }

    public void performBedrockRayAction(int mode, double rx, double ry, double rz) {
        mcClient.performBedrockRayAction(mode, rx, ry, rz);
    }

    public void quickMoveInventorySlot(int slotIdx) {
        mcClient.quickMoveInventorySlot(slotIdx);
    }

    public List<Map<String, Object>> getCreativeLog() {
        synchronized (creativeLog) {
            return new ArrayList<>(creativeLog);
        }
    }

    public boolean deleteCreativeLogEntry(String id) {
        if (id == null || id.isEmpty()) return false;
        boolean removed = false;
        synchronized (creativeLog) {
            for (int i = 0; i < creativeLog.size(); i++) {
                if (id.equals(creativeLog.get(i).get("id"))) {
                    creativeLog.remove(i);
                    removed = true;
                    break;
                }
            }
        }
        if (removed) saveCreativeLogAsync();
        return removed;
    }

    public void clearCreativeLog() {
        creativeLog.clear();
        saveCreativeLogAsync();
    }

    /**
     * 当保活进程被系统查杀并由守护进程/定时任务重新拉起时，自动读取上次保存的活跃配置恢复连接。
     */
    @SuppressWarnings("unchecked")
    public void autoConnectIfDisconnected() {
        if (userDisconnected || !KeepAliveConfig.shouldRun(appContext)) return;
        Map<String, Object> snap = mcClient.getSnapshot();
        String st = Json.str(snap, "state", "disconnected");
        if (!"disconnected".equals(st)) return;
        try {
            SharedPreferences sp = appContext.getSharedPreferences("blockpanel_prefs", Context.MODE_PRIVATE);
            String profRaw = sp.getString("profiles", "");
            String activeIdRaw = sp.getString("activeProfileId", "");
            if (profRaw == null || profRaw.isEmpty()) return;
            Object parsed = Json.parse(profRaw);
            if (!(parsed instanceof List)) return;
            List<?> list = (List<?>) parsed;
            if (list.isEmpty()) return;
            String activeId = activeIdRaw != null ? activeIdRaw.replace("\"", "").trim() : "";
            Map<String, Object> chosen = null;
            for (Object item : list) {
                if (item instanceof Map) {
                    Map<String, Object> m = (Map<String, Object>) item;
                    if (chosen == null) chosen = m;
                    if (!activeId.isEmpty() && activeId.equals(Json.str(m, "id", ""))) {
                        chosen = m;
                        break;
                    }
                }
            }
            if (chosen == null) return;
            String host = Json.str(chosen, "host", "").trim();
            String user = Json.str(chosen, "username", "").trim();
            if (host.isEmpty() || user.isEmpty()) return;

            McControllerClient.Config cfg = new McControllerClient.Config();
            cfg.host = host;
            cfg.port = Json.num(chosen, "port", 25565);
            cfg.username = user;
            cfg.authmePassword = Json.str(chosen, "authmePassword", "");
            cfg.version = Json.str(chosen, "version", "auto");
            cfg.loader = Json.str(chosen, "loader", "auto");
            cfg.autoReconnect = true;
            connect(cfg, Json.str(chosen, "name", host));
        } catch (Throwable ignored) {}
    }

    @Override
    public void onStateChanged(Map<String, Object> snapshot) {
        String st = Json.str(snapshot, "state", "disconnected");
        int online = Json.num(snapshot, "onlinePlayers", 0);
        int max = Json.num(snapshot, "maxPlayers", 0);
        McKeepAliveService.updateNotification(appContext, activeServerName, st, online, max);

        UiCallback ui = this.uiListener;
        if (ui != null) ui.onStateChanged(snapshot);
    }

    @Override
    public void onTerminalLine(Map<String, Object> entry) {
        entry.put("server", activeServerName);
        String kind = Json.str(entry, "kind", "");
        String text = Json.str(entry, "text", "");

        // 特定词匹配（仅针对服务端消息/玩家聊天）
        String matchedKw = null;
        if ("in".equals(kind) && !text.isEmpty()) {
            KeepAliveConfig cfg = KeepAliveConfig.load(appContext);
            if (cfg.notifyKeywordsEnabled && !cfg.alertKeywords.isEmpty()) {
                String lowerText = text.toLowerCase(Locale.ROOT);
                for (String kw : cfg.alertKeywords) {
                    if (kw != null && !kw.isEmpty() && lowerText.contains(kw.toLowerCase(Locale.ROOT))) {
                        matchedKw = kw;
                        break;
                    }
                }
            }
        }
        if (matchedKw != null) {
            entry.put("matchedKeyword", matchedKw);
            PlayerNotificationHelper.notifyKeywordMatched(appContext, activeServerName, matchedKw, text);
        }

        saveChatHistoryAsync();

        // 接入后台三级 AI 日志唤醒引擎（息屏/退后台时由保活 Service 维持运行）
        if (aiWakeEngine != null) {
            aiWakeEngine.onTerminalLine(entry);
        }

        UiCallback ui = this.uiListener;
        if (ui != null) {
            ui.onTerminalLine(entry);
            if (matchedKw != null) ui.onKeywordMatched(matchedKw, text);
        }
    }

    @Override
    public void onPlayerJoined(String username, int onlineCount) {
        KeepAliveConfig cfg = KeepAliveConfig.load(appContext);
        if (cfg.notifyPlayerJoin) {
            PlayerNotificationHelper.notifyPlayerJoined(appContext, activeServerName, username, onlineCount);
        }
        UiCallback ui = this.uiListener;
        if (ui != null) ui.onPlayerJoined(username, onlineCount);
    }

    @Override
    public void onPlayerCreative(String username, boolean onJoin) {
        KeepAliveConfig cfg = KeepAliveConfig.load(appContext);
        boolean autoReverted = false;
        if (cfg.autoRevertCreative) {
            autoReverted = mcClient.sendRawChat("/gamemode survival " + username, false);
        }

        Date now = new Date();
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("id", now.getTime() + "_cr_" + creativeSeq.getAndIncrement());
        rec.put("date", new SimpleDateFormat("MM-dd", Locale.US).format(now));
        rec.put("ts", new SimpleDateFormat("HH:mm:ss", Locale.US).format(now));
        rec.put("server", activeServerName);
        rec.put("username", username);
        rec.put("event", onJoin ? "以创造模式进服" : "切入创造模式");
        rec.put("reverted", autoReverted);

        synchronized (creativeLog) {
            creativeLog.add(0, rec);
            if (creativeLog.size() > 300) creativeLog.remove(creativeLog.size() - 1);
        }
        saveCreativeLogAsync();

        mcClient.pushSystemNote(autoReverted
                ? ("开创提醒：" + username + " 开启了创造模式，已自动切回生存")
                : ("开创提醒：" + username + (onJoin ? " 以创造模式进服" : " 开启了创造模式")));

        if (cfg.notifyCreativeMode) {
            PlayerNotificationHelper.notifyCreativeMode(appContext, activeServerName, username, autoReverted);
        }

        UiCallback ui = this.uiListener;
        if (ui != null) ui.onCreativeRecorded(rec);
    }

    // ---------- 本地持久化（对话记录 & 开创记录） ----------
    @SuppressWarnings("unchecked")
    private void loadPersistedChatHistory() {
        List<Map<String, Object>> loaded = readJsonListFile(chatHistoryFile);
        if (!loaded.isEmpty()) {
            mcClient.loadTerminalHistory(loaded);
        }
    }

    private void loadPersistedCreativeLog() {
        List<Map<String, Object>> loaded = readJsonListFile(creativeLogFile);
        if (!loaded.isEmpty()) {
            synchronized (creativeLog) {
                creativeLog.clear();
                creativeLog.addAll(loaded);
            }
        }
    }

    private void saveChatHistoryAsync() {
        final List<Map<String, Object>> copy = mcClient.getTerminalLogCopy();
        persistPool.execute(() -> writeJsonFile(chatHistoryFile, copy));
    }

    private void saveCreativeLogAsync() {
        final List<Map<String, Object>> copy = getCreativeLog();
        persistPool.execute(() -> writeJsonFile(creativeLogFile, copy));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> readJsonListFile(File file) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (file == null || !file.exists()) return out;
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            Object parsed = Json.parse(new String(baos.toByteArray(), StandardCharsets.UTF_8));
            if (parsed instanceof List) {
                for (Object item : (List<?>) parsed) {
                    if (item instanceof Map) {
                        out.add(new LinkedHashMap<>((Map<String, Object>) item));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void writeJsonFile(File file, Object data) {
        try {
            byte[] bytes = Json.stringify(data).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(bytes);
                fos.flush();
            }
        } catch (Throwable ignored) {}
    }

    private static String readAssetText(Context ctx, String path) throws Exception {
        try (InputStream in = ctx.getAssets().open(path)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
