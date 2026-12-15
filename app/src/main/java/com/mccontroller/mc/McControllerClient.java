package com.mccontroller.mc;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * 独立轻量级 MC Java 服务端控制器客户端（无第三方依赖）：
 * 支持 1.8 ~ 1.21.11 离线登录、Forge FML1/2/3、Fabric 注册表同步、AuthMe 自动登录、
 * OP 权限检测、实时在线玩家列表及带服务端回执的命令终端。
 */
public final class McControllerClient {

    public interface Listener {
        void onStateChanged(Map<String, Object> snapshot);
        void onTerminalLine(Map<String, Object> entry);
        default void onPlayerJoined(String username, int onlineCount) {}
        default void onPlayerCreative(String username, boolean onJoin) {}
    }

    public static final class Config {
        public String host = "127.0.0.1";
        public int port = 25565;
        public String username = "AdminBot";
        public String authmePassword = "";
        public String version = "auto";
        public String loader = "auto"; // auto | vanilla | fml1 | fml2 | fml3
        public boolean autoReconnect = true;
        public int viewDistance = 2;
    }

    public static final class PlayerEntry {
        public final String uuid;
        public String username;
        public String displayName;
        public int gamemode = -1;
        public int ping = -1;
        public boolean listed = true;

        PlayerEntry(String uuid, String username) {
            this.uuid = uuid;
            this.username = username;
            this.displayName = username;
        }

        public String gamemodeName() {
            switch (gamemode) {
                case 0: return "生存";
                case 1: return "创造";
                case 2: return "冒险";
                case 3: return "旁观";
                default: return "-";
            }
        }

        public Map<String, Object> toMap(String selfName) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("uuid", uuid);
            m.put("username", username);
            m.put("displayName", displayName != null && !displayName.isEmpty() ? displayName : username);
            m.put("gamemode", gamemode);
            m.put("gamemodeName", gamemodeName());
            m.put("ping", ping);
            m.put("isSelf", selfName != null && selfName.equalsIgnoreCase(username));
            return m;
        }
    }

    private enum State { HANDSHAKE, LOGIN, CONFIGURATION, PLAY }

    private final ProtocolMap protocolMap;
    private final Listener listener;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mc-sched");
        t.setDaemon(true);
        return t;
    });

    private volatile Config config = new Config();
    private volatile String connState = "disconnected"; // disconnected | connecting | online | reconnecting
    private volatile String stage = "-";
    private volatile String lastError = "";
    private volatile boolean manualStop = true;
    private volatile long connectedAt = 0;
    private volatile long playEnteredAt = 0;
    private volatile long joinNotifyGraceMs = 2500L;
    private volatile int opLevel = 0;
    private volatile int entityId = -1;
    private volatile String worldTimeSlot = ""; // day | noon | sunset | midnight
    private volatile String worldWeather = "clear"; // clear | rain | thunder
    private volatile float rainLevel = 0f;
    private volatile float thunderLevel = 0f;
    private volatile int selfGamemode = -1; // 0..3
    private volatile int worldDifficulty = -1; // 0..3
    private volatile float selfHealth = 20f;
    private volatile int selfFood = 20;
    private volatile int selfExpLevel = 0;
    private volatile float selfExpProgress = 0f;
    private volatile int selfHeldSlot = 0; // 0..8
    private volatile int invStateId = 0;
    private volatile double selfVelY = 0.0;
    private volatile int actionSeq = 1;
    private volatile int[] activeDigBlock = null; // [bx, by, bz, face]
    private final InvSlot[] invSlots = new InvSlot[46]; // 0:合成出, 1..4:合成格, 5..8:护甲, 9..35:背包, 36..44:快捷栏, 45:副手

    public static final class InvSlot {
        public final int itemId;
        public final int count;
        public final int icon;
        public final String name;
        InvSlot(int itemId, int count, int icon, String name) {
            this.itemId = itemId;
            this.count = count;
            this.icon = icon;
            this.name = name;
        }
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", itemId);
            m.put("count", count);
            m.put("icon", icon);
            m.put("name", name);
            return m;
        }
    }
    private volatile int serverMaxPlayers = 0;
    private volatile int serverLatency = 0;
    private volatile String serverVersion = "";
    private volatile String serverLoader = "vanilla";
    private volatile String serverLoaderName = "";
    private volatile String serverMotd = "";
    private volatile int serverModCount = 0;

    private volatile Socket socket;
    private volatile OutputStream out;
    private final Object writeLock = new Object();
    private volatile State protoState = State.HANDSHAKE;
    private volatile int compressionThreshold = -1;
    private volatile ProtocolMap.Spec spec;
    private volatile ServerPinger.PingResult lastPing;
    private volatile boolean loadedSent = false;
    private volatile boolean authmeTriedRegister = false;
    private volatile boolean fabricSyncRegistered = false;
    private volatile ScheduledFuture<?> fabricCompleteTask;
    private volatile ScheduledFuture<?> reconnectTask;

    private final Set<String> fml1ServerChannels = Collections.synchronizedSet(new HashSet<>());
    private final ConcurrentHashMap<String, PlayerEntry> players = new ConcurrentHashMap<>();
    private final WorldViewStore worldView = new WorldViewStore();
    private volatile String spectateTarget = "";
    private volatile ScheduledFuture<?> spectateFollowTask;
    private volatile long lastFollowTpMs = 0;
    private final List<Map<String, Object>> terminalLog = Collections.synchronizedList(new ArrayList<>());
    private final java.util.concurrent.atomic.AtomicLong terminalSeq = new java.util.concurrent.atomic.AtomicLong(1);
    private final CopyOnWriteArrayList<ReceiptWaiter> receiptWaiters = new CopyOnWriteArrayList<>();

    private static final class ReceiptWaiter {
        final List<String> replies = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch latch = new CountDownLatch(1);
        final long startMs = System.currentTimeMillis();
        volatile long firstReplyMs = -1;
        volatile ScheduledFuture<?> settleFuture;
    }

    public McControllerClient(ProtocolMap protocolMap, Listener listener) {
        this.protocolMap = protocolMap;
        this.listener = listener;
    }

    public void setJoinNotifyGraceMs(long ms) {
        this.joinNotifyGraceMs = Math.max(0L, ms);
    }

    public ServerPinger.PingResult pingOnly(String host, int port) throws Exception {
        ServerPinger.PingResult res = ServerPinger.ping(host, port, 8000, protocolMap);
        this.lastPing = res;
        this.serverVersion = !res.version.isEmpty() ? res.version : res.versionName;
        this.serverLoader = res.loader;
        this.serverLoaderName = res.loaderDisplayName();
        this.serverMotd = res.motd;
        this.serverMaxPlayers = res.maxPlayers;
        this.serverLatency = res.latencyMs;
        this.serverModCount = res.mods.size();
        emitState();
        return res;
    }

    public synchronized void connect(Config cfg) {
        disconnectInternal(false);
        this.config = cfg;
        this.manualStop = false;
        this.lastError = "";
        this.opLevel = 0;
        this.entityId = -1;
        this.players.clear();
        startConnectionThread();
    }

    public synchronized void disconnect() {
        manualStop = true;
        cancelReconnect();
        disconnectInternal(true);
    }

    private void cancelReconnect() {
        ScheduledFuture<?> f = reconnectTask;
        if (f != null) { f.cancel(false); reconnectTask = null; }
    }

    private void disconnectInternal(boolean notify) {
        ScheduledFuture<?> fc = fabricCompleteTask;
        if (fc != null) { fc.cancel(false); fabricCompleteTask = null; }
        cancelSpectateFollow();
        Socket s = this.socket;
        this.socket = null;
        this.out = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
        if (notify) {
            boolean wasOnline = "online".equals(connState);
            connState = "disconnected";
            stage = "-";
            if (wasOnline) pushTerminal("sys", "已主动断开连接");
            emitState();
        }
    }

    private void startConnectionThread() {
        connState = "connecting";
        stage = "ping";
        emitState();
        Thread t = new Thread(this::runSession, "mc-conn-" + config.username);
        t.setDaemon(true);
        t.start();
    }

    private void runSession() {
        final Config cfg = this.config;
        String activeLoader = "vanilla";
        List<ServerPinger.ModInfo> modList = new ArrayList<>();
        try {
            // 1) Ping 识别版本与模组加载器
            ProtocolMap.Spec chosen = protocolMap.byVersion(cfg.version);
            ServerPinger.PingResult pingRes = null;
            try {
                pingRes = ServerPinger.ping(cfg.host, cfg.port, 8000, protocolMap);
                this.lastPing = pingRes;
                this.serverMaxPlayers = pingRes.maxPlayers;
                this.serverLatency = pingRes.latencyMs;
                this.serverMotd = pingRes.motd;
                this.serverModCount = pingRes.mods.size();
                if (chosen == null && pingRes.protocol > 0) {
                    chosen = protocolMap.byProtocol(pingRes.protocol);
                }
                activeLoader = pingRes.loader;
                modList = pingRes.mods;
            } catch (Exception pingErr) {
                if (chosen == null) {
                    throw new IOException("Ping 失败: " + pingErr.getMessage() + "（请确认地址端口或手动指定版本）");
                }
                pushTerminal("sys", "Ping 失败 (" + pingErr.getMessage() + ")，按指定版本 " + chosen.version + " 直连");
            }
            if (chosen == null) throw new IOException("无法识别服务器协议版本，请在配置中手动指定版本");

            if (cfg.loader != null && !"auto".equalsIgnoreCase(cfg.loader)) {
                String l = cfg.loader.toLowerCase(Locale.ROOT);
                activeLoader = "vanilla".equals(l) ? "vanilla" : ("forge-" + l);
            }
            if ("neoforge".equals(activeLoader) || "forge-modern".equals(activeLoader)) {
                pushTerminal("sys", "提示: NeoForge / Forge 1.20.2+ 将尝试以原版协议兼容进服");
                activeLoader = "vanilla";
            }
            if ("fabric".equals(activeLoader)) activeLoader = "vanilla";

            this.spec = chosen;
            this.serverVersion = chosen.version;
            this.serverLoader = activeLoader;
            this.serverLoaderName = pingRes != null ? pingRes.loaderDisplayName() : activeLoader;

            // 2) 建立 TCP 连接
            stage = "tcp";
            emitState();
            Socket s = new Socket();
            s.connect(new InetSocketAddress(cfg.host, cfg.port), 12000);
            s.setSoTimeout(45000);
            s.setTcpNoDelay(true);
            this.socket = s;
            this.out = s.getOutputStream();
            InputStream in = s.getInputStream();

            this.protoState = State.LOGIN;
            this.compressionThreshold = -1;
            this.loadedSent = false;
            this.authmeTriedRegister = false;
            this.fabricSyncRegistered = false;
            this.fml1ServerChannels.clear();
            this.opLevel = 0;
            this.entityId = -1;
            this.worldTimeSlot = "";
            this.worldWeather = "clear";
            this.rainLevel = 0f;
            this.thunderLevel = 0f;
            this.selfGamemode = -1;
            this.worldDifficulty = -1;
            this.selfHealth = 20f;
            this.selfFood = 20;
            this.selfExpLevel = 0;
            this.selfExpProgress = 0f;
            this.selfHeldSlot = 0;
            this.selfVelY = 0.0;
            this.activeDigBlock = null;
            Arrays.fill(this.invSlots, null);
            this.playEnteredAt = 0;
            this.players.clear();
            this.worldView.clearAll();

            // 3) Handshake (nextState = 2: Login)
            stage = "login";
            emitState();
            String taggedHost = cfg.host + hostTag(activeLoader);
            writePacket(new Buf.Writer()
                    .varint(0x00)
                    .varint(chosen.protocol)
                    .string(taggedHost)
                    .ushort(cfg.port)
                    .varint(2)
                    .build());

            // 4) Login Start
            Buf.Writer ls = new Buf.Writer().varint(0x00).string(cfg.username);
            UUID offUuid = Buf.offlineUuid(cfg.username);
            if (chosen.loginStartMode == 1) {
                ls.bool(false); // no sig
                ls.bool(true).uuid(offUuid);
            } else if (chosen.loginStartMode == 2) {
                ls.bool(true).uuid(offUuid);
            } else if (chosen.loginStartMode == 3) {
                ls.uuid(offUuid);
            }
            writePacket(ls.build());

            // 5) 主收包循环
            final String loaderFinal = activeLoader;
            final List<ServerPinger.ModInfo> modsFinal = modList;
            while (!manualStop && this.socket == s && !s.isClosed()) {
                byte[] pkt = readPacket(in);
                if (pkt == null || pkt.length == 0) continue;
                try {
                    handlePacket(pkt, loaderFinal, modsFinal);
                } catch (Exception parseErr) {
                    // 模组服中忽略非关键包解析错误，不影响主控制连接
                }
            }
        } catch (Exception e) {
            if (!manualStop) {
                String msg = e.getMessage();
                if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
                if (lastError.isEmpty()) lastError = msg;
                pushTerminal("sys", "连接中断 [" + stage + "]: " + lastError);
            }
        } finally {
            disconnectInternal(false);
            if (manualStop) {
                connState = "disconnected";
                stage = "-";
                emitState();
            } else if (cfg.autoReconnect) {
                connState = "reconnecting";
                stage = "wait";
                emitState();
                pushTerminal("sys", "5 秒后自动重连...");
                reconnectTask = scheduler.schedule(() -> {
                    if (!manualStop) startConnectionThread();
                }, 5, TimeUnit.SECONDS);
            } else {
                connState = "disconnected";
                stage = "-";
                emitState();
            }
        }
    }

    private static String hostTag(String loader) {
        if ("forge-fml1".equals(loader)) return "\0FML\0";
        if ("forge-fml2".equals(loader)) return "\0FML2\0";
        if ("forge-fml3".equals(loader)) return "\0FML3\0";
        return "";
    }

    // ---------- 数据包收发（含 Zlib 压缩） ----------
    private void writePacket(byte[] rawPayload) throws IOException {
        OutputStream os = this.out;
        if (os == null) throw new IOException("Not connected");
        byte[] frame;
        int thr = this.compressionThreshold;
        if (thr >= 0) {
            if (rawPayload.length >= thr) {
                byte[] compressed = deflate(rawPayload);
                frame = new Buf.Writer().varint(rawPayload.length).bytes(compressed).build();
            } else {
                frame = new Buf.Writer().varint(0).bytes(rawPayload).build();
            }
        } else {
            frame = rawPayload;
        }
        byte[] packet = new Buf.Writer().varint(frame.length).bytes(frame).build();
        synchronized (writeLock) {
            os.write(packet);
            os.flush();
        }
    }

    private byte[] readPacket(InputStream in) throws IOException {
        int packetLen = Buf.readVarInt(in);
        if (packetLen <= 0 || packetLen > 16 * 1024 * 1024) {
            throw new IOException("Invalid packet size: " + packetLen);
        }
        byte[] raw = Buf.readFully(in, packetLen);
        if (compressionThreshold < 0) return raw;

        Buf.Reader r = new Buf.Reader(raw);
        int dataLen = r.varint();
        byte[] rest = r.rest();
        if (dataLen == 0) return rest;
        return inflate(rest, dataLen);
    }

    private static byte[] deflate(byte[] data) {
        Deflater d = new Deflater();
        try {
            d.setInput(data);
            d.finish();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(data.length);
            byte[] buf = new byte[4096];
            while (!d.finished()) {
                int n = d.deflate(buf);
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } finally {
            d.end();
        }
    }

    private static byte[] inflate(byte[] data, int expectedLen) throws IOException {
        Inflater inf = new Inflater();
        try {
            inf.setInput(data);
            byte[] out = new byte[expectedLen];
            int off = 0;
            while (off < expectedLen && !inf.finished()) {
                int n = inf.inflate(out, off, expectedLen - off);
                if (n == 0) {
                    if (inf.needsInput()) break;
                    throw new IOException("Inflate stalled");
                }
                off += n;
            }
            return out;
        } catch (Exception e) {
            throw new IOException("Inflate failed: " + e.getMessage(), e);
        } finally {
            inf.end();
        }
    }

    // ---------- 状态机包分发 ----------
    private void handlePacket(byte[] pkt, String loader, List<ServerPinger.ModInfo> mods) throws IOException {
        Buf.Reader r = new Buf.Reader(pkt);
        int id = r.varint();

        if (protoState == State.LOGIN) {
            handleLogin(id, r, loader);
        } else if (protoState == State.CONFIGURATION) {
            handleConfiguration(id, r);
        } else if (protoState == State.PLAY) {
            handlePlay(id, r, loader, mods);
        }
    }

    private void handleLogin(int id, Buf.Reader r, String loader) throws IOException {
        if (id == 0x00) { // Disconnect (Login)
            String reason = Buf.chatToText(r.string());
            lastError = "被服务器拒绝: " + reason;
            throw new IOException(lastError);
        } else if (id == 0x01) { // Encryption Request -> 正版服
            lastError = "服务器开启了正版验证 (online-mode=true)，仅支持离线服务器";
            throw new IOException(lastError);
        } else if (id == 0x03) { // Set Compression
            compressionThreshold = r.varint();
        } else if (id == 0x04) { // Login Plugin Request (FML2 / FML3)
            int msgId = r.varint();
            String channel = r.string();
            byte[] data = r.rest();
            handleLoginPluginRequest(msgId, channel, data, loader);
        } else if (id == 0x02) { // Login Success
            if (spec.hasConfig) {
                // Login Acknowledged (0x03) -> 进入 Configuration 阶段
                writePacket(new Buf.Writer().varint(0x03).build());
                enterConfiguration();
            } else {
                protoState = State.PLAY;
                stage = "play";
                emitState();
            }
        }
    }

    private void handleLoginPluginRequest(int msgId, String channel, byte[] data, String loader) throws IOException {
        boolean isFml23 = "forge-fml2".equals(loader) || "forge-fml3".equals(loader);
        if (!isFml23 || !"fml:loginwrapper".equals(channel) || data.length == 0) {
            writePacket(new Buf.Writer().varint(0x02).varint(msgId).bool(false).build());
            return;
        }
        Buf.Reader r = new Buf.Reader(data);
        String inner = r.string();
        int len = r.varint();
        Buf.Reader payload = new Buf.Reader(r.bytes(len));
        byte[] replyInner;
        if (!"fml:handshake".equals(inner)) {
            replyInner = new byte[]{99};
        } else {
            int disc = payload.ubyte();
            if (disc == 1) { // S2CModList -> 镜像回复 C2SModListReply (2)
                stage = "fml:modlist";
                emitState();
                int modCnt = payload.varint();
                List<String> srvMods = new ArrayList<>(modCnt);
                for (int i = 0; i < modCnt; i++) srvMods.add(payload.string());
                int chCnt = payload.varint();
                List<String[]> srvChans = new ArrayList<>(chCnt);
                for (int i = 0; i < chCnt; i++) srvChans.add(new String[]{payload.string(), payload.string()});
                int regCnt = payload.varint();
                for (int i = 0; i < regCnt; i++) payload.string();
                List<String> dpRegs = null;
                if (payload.remaining() > 0) {
                    int dpCnt = payload.varint();
                    dpRegs = new ArrayList<>(dpCnt);
                    for (int i = 0; i < dpCnt; i++) dpRegs.add(payload.string());
                }
                Buf.Writer w = new Buf.Writer().ubyte(2);
                w.varint(srvMods.size());
                for (String m : srvMods) w.string(m);
                w.varint(srvChans.size());
                for (String[] pair : srvChans) w.string(pair[0]).string(pair[1]);
                w.varint(0); // registries marker empty -> server sends registries
                if (dpRegs != null) {
                    w.varint(dpRegs.size());
                    for (String x : dpRegs) w.string(x);
                }
                replyInner = w.build();
            } else {
                // S2CRegistry (3) / S2CConfigData (4) / others -> C2SAcknowledge (99)
                replyInner = new byte[]{99};
            }
        }
        byte[] wrapped = new Buf.Writer().string(inner).varint(replyInner.length).bytes(replyInner).build();
        writePacket(new Buf.Writer().varint(0x02).varint(msgId).bool(true).bytes(wrapped).build());
    }

    private void enterConfiguration() throws IOException {
        protoState = State.CONFIGURATION;
        stage = "configuration";
        emitState();
        // 发送 Client Information (settings)
        int settingsId = spec.id(spec.cfgC, "settings");
        if (settingsId >= 0) sendSettings(settingsId);
    }

    private void sendSettings(int packetId) throws IOException {
        Buf.Writer w = new Buf.Writer()
                .varint(packetId)
                .string("zh_cn")
                .ubyte(Math.max(2, Math.min(16, config.viewDistance)))
                .varint(0) // chatFlags = FULL
                .bool(true) // chatColors
                .ubyte(127) // skinParts
                .varint(1); // mainHand = RIGHT
        if (spec.settingsCount >= 7) w.bool(false); // enableTextFiltering
        if (spec.settingsCount >= 8) w.bool(true);  // enableServerListing
        if (spec.settingsCount >= 9) w.varint(0);   // particleStatus (1.21.2+)
        writePacket(w.build());
    }

    private void handleConfiguration(int id, Buf.Reader r) throws IOException {
        if (id == spec.id(spec.cfgS, "disconnect")) {
            String reason = readChatComponent(r);
            lastError = "配置阶段断开: " + reason;
            throw new IOException(lastError);
        } else if (id == spec.id(spec.cfgS, "keep_alive")) {
            long ka = r.readLong();
            int replyId = spec.id(spec.cfgC, "keep_alive");
            if (replyId >= 0) writePacket(new Buf.Writer().varint(replyId).writeLong(ka).build());
        } else if (id == spec.id(spec.cfgS, "ping")) {
            int pingId = r.readInt();
            int pongId = spec.id(spec.cfgC, "pong");
            if (pongId >= 0) writePacket(new Buf.Writer().varint(pongId).writeInt(pingId).build());
        } else if (id == spec.id(spec.cfgS, "select_known_packs")) {
            int replyId = spec.id(spec.cfgC, "select_known_packs");
            if (replyId >= 0) writePacket(new Buf.Writer().varint(replyId).varint(0).build());
        } else if (id == spec.id(spec.cfgS, "code_of_conduct")) {
            int replyId = spec.id(spec.cfgC, "accept_code_of_conduct");
            if (replyId >= 0) writePacket(new Buf.Writer().varint(replyId).build());
        } else if (id == spec.id(spec.cfgS, "custom_payload")) {
            String channel = r.string();
            byte[] data = r.rest();
            handleFabricConfigPayload(channel, data);
        } else if (id == spec.id(spec.cfgS, "finish_configuration")) {
            int ackId = spec.id(spec.cfgC, "finish_configuration");
            if (ackId >= 0) writePacket(new Buf.Writer().varint(ackId).build());
            protoState = State.PLAY;
            stage = "play";
            emitState();
        }
    }

    private void handleFabricConfigPayload(String channel, byte[] data) throws IOException {
        int cpId = spec.id(spec.cfgC, "custom_payload");
        if (cpId < 0) return;
        if ("minecraft:register".equals(channel) && !fabricSyncRegistered) {
            String text = new String(data, StandardCharsets.UTF_8);
            if (text.contains("fabric:registry/sync")) {
                fabricSyncRegistered = true;
                byte[] reg = "fabric:registry/sync/direct\0".getBytes(StandardCharsets.UTF_8);
                writePacket(new Buf.Writer().varint(cpId).string("minecraft:register").bytes(reg).build());
            }
        } else if ("fabric:registry/sync/direct".equals(channel)) {
            ScheduledFuture<?> prev = fabricCompleteTask;
            if (prev != null) prev.cancel(false);
            fabricCompleteTask = scheduler.schedule(() -> {
                if (protoState != State.CONFIGURATION) return;
                try {
                    writePacket(new Buf.Writer().varint(cpId).string("fabric:registry/sync/complete").build());
                } catch (Exception ignored) {}
            }, 100, TimeUnit.MILLISECONDS);
        }
    }

    // ---------- Play 阶段处理 ----------
    private void handlePlay(int id, Buf.Reader r, String loader, List<ServerPinger.ModInfo> mods) throws IOException {
        if (id == spec.id(spec.playS, "keep_alive")) {
            int replyId = spec.id(spec.playC, "keep_alive");
            if (replyId >= 0) {
                if (spec.keepAliveLong) {
                    long ka = r.readLong();
                    writePacket(new Buf.Writer().varint(replyId).writeLong(ka).build());
                } else {
                    int ka = r.varint();
                    writePacket(new Buf.Writer().varint(replyId).varint(ka).build());
                }
            }
            return;
        }
        if (id == spec.id(spec.playS, "ping")) {
            int pingId = r.readInt();
            int pongId = spec.id(spec.playC, "pong");
            if (pongId >= 0) writePacket(new Buf.Writer().varint(pongId).writeInt(pingId).build());
            return;
        }
        if (id == spec.id(spec.playS, "disconnect") || id == spec.id(spec.playS, "kick_disconnect")) {
            String reason = readChatComponent(r);
            lastError = "被踢出: " + reason;
            throw new IOException(lastError);
        }
        if (id == spec.id(spec.playS, "start_configuration")) {
            int ackId = spec.id(spec.playC, "configuration_acknowledged");
            if (ackId >= 0) writePacket(new Buf.Writer().varint(ackId).build());
            enterConfiguration();
            return;
        }
        if (id == spec.id(spec.playS, "custom_payload")) {
            String channel = r.string();
            byte[] data = r.rest();
            if ("forge-fml1".equals(loader)) handleFml1Payload(channel, data, mods);
            return;
        }
        if (id == spec.id(spec.playS, "login")) {
            this.entityId = r.readInt();
            this.worldView.setSelfEntityId(this.entityId);
            if (!spec.hasConfig) {
                int settingsId = spec.id(spec.playC, "settings");
                if (settingsId >= 0) sendSettings(settingsId);
            }
            onEnteredPlay();
            return;
        }
        if (id == spec.id(spec.playS, "respawn")) {
            this.worldView.clearChunks();
            return;
        }
        if (id == spec.id(spec.playS, "map_chunk")) {
            this.worldView.handleMapChunk(spec, r);
            return;
        }
        if (id == spec.id(spec.playS, "unload_chunk")) {
            if (spec.protocol >= 764 && r.remaining() >= 8) {
                long packed = r.readLong();
                this.worldView.unloadChunk((int) packed, (int) (packed >> 32));
            } else if (r.remaining() >= 8) {
                int cx = r.readInt();
                int cz = r.readInt();
                this.worldView.unloadChunk(cx, cz);
            }
            return;
        }
        if (id == spec.id(spec.playS, "block_change")) {
            long pos = r.readLong();
            int stateId = r.varint();
            int bx = (int) (pos >> 38);
            int by, bz;
            if (spec.protocol <= 404) {
                by = (int) ((pos >> 26) & 0xFFF);
                bz = (int) (pos << 38 >> 38);
            } else {
                bz = (int) (pos << 26 >> 38);
                by = (int) (pos << 52 >> 52);
            }
            this.worldView.updateSingleBlock(bx, by, bz, spec.classifyState(stateId));
            return;
        }
        if (id == spec.id(spec.playS, "named_entity_spawn")) {
            int eid = r.varint();
            UUID u = r.uuid();
            double x = r.readDouble(), y = r.readDouble(), z = r.readDouble();
            float yaw = r.sbyte() * (360f / 256f);
            float pitch = r.sbyte() * (360f / 256f);
            this.worldView.spawnPlayerEntity(eid, u.toString(), resolvePlayerName(u), x, y, z, yaw, pitch);
            return;
        }
        if (id == spec.id(spec.playS, "spawn_entity")) {
            int eid = r.varint();
            UUID u = r.uuid();
            int typeId = spec.protocol >= 477 ? r.varint() : r.sbyte();
            double x = r.readDouble(), y = r.readDouble(), z = r.readDouble();
            float pitch = r.sbyte() * (360f / 256f);
            float yaw = r.sbyte() * (360f / 256f);
            if (spec.protocol >= 759 && r.remaining() > 0) yaw = r.sbyte() * (360f / 256f); // headYaw
            if (players.containsKey(u.toString())) {
                this.worldView.spawnPlayerEntity(eid, u.toString(), resolvePlayerName(u), x, y, z, yaw, pitch);
            } else {
                int mobKind = spec.classifyMob(typeId);
                if (mobKind > 0) this.worldView.spawnMobEntity(eid, mobKind, x, y, z, yaw, pitch);
            }
            return;
        }
        if (id == spec.id(spec.playS, "spawn_entity_living")) {
            int eid = r.varint();
            r.uuid();
            int typeId = r.varint();
            double x = r.readDouble(), y = r.readDouble(), z = r.readDouble();
            float yaw = r.sbyte() * (360f / 256f);
            float pitch = r.sbyte() * (360f / 256f);
            if (r.remaining() > 0) yaw = r.sbyte() * (360f / 256f); // headPitch
            int mobKind = spec.classifyMob(typeId);
            if (mobKind > 0) this.worldView.spawnMobEntity(eid, mobKind, x, y, z, yaw, pitch);
            return;
        }
        if (id == spec.id(spec.playS, "rel_entity_move")) {
            int eid = r.varint();
            double scale = spec.protocol >= 107 ? 4096.0 : 32.0;
            double dx = (spec.protocol >= 107 ? r.sshort() : r.sbyte()) / scale;
            double dy = (spec.protocol >= 107 ? r.sshort() : r.sbyte()) / scale;
            double dz = (spec.protocol >= 107 ? r.sshort() : r.sbyte()) / scale;
            this.worldView.relMoveEntity(eid, dx, dy, dz, false, 0, 0);
            return;
        }
        if (id == spec.id(spec.playS, "entity_move_look")) {
            int eid = r.varint();
            double scale = spec.protocol >= 107 ? 4096.0 : 32.0;
            double dx = (spec.protocol >= 107 ? r.sshort() : r.sbyte()) / scale;
            double dy = (spec.protocol >= 107 ? r.sshort() : r.sbyte()) / scale;
            double dz = (spec.protocol >= 107 ? r.sshort() : r.sbyte()) / scale;
            float yaw = r.sbyte() * (360f / 256f);
            float pitch = r.sbyte() * (360f / 256f);
            this.worldView.relMoveEntity(eid, dx, dy, dz, true, yaw, pitch);
            return;
        }
        if (id == spec.id(spec.playS, "entity_look")) {
            int eid = r.varint();
            float yaw = r.sbyte() * (360f / 256f);
            float pitch = r.sbyte() * (360f / 256f);
            this.worldView.lookEntity(eid, yaw, pitch);
            return;
        }
        if (id == spec.id(spec.playS, "entity_head_rotation")) {
            int eid = r.varint();
            float headYaw = r.sbyte() * (360f / 256f);
            this.worldView.headYawEntity(eid, headYaw);
            return;
        }
        if (id == spec.id(spec.playS, "entity_teleport") || id == spec.id(spec.playS, "entity_position_sync")) {
            int eid = r.varint();
            double x = r.readDouble(), y = r.readDouble(), z = r.readDouble();
            float yaw, pitch;
            if (spec.entityTeleportV2) {
                r.readDouble(); r.readDouble(); r.readDouble(); // dx, dy, dz
                yaw = r.readFloat();
                pitch = r.readFloat();
            } else {
                yaw = r.sbyte() * (360f / 256f);
                pitch = r.sbyte() * (360f / 256f);
            }
            this.worldView.teleportEntity(eid, x, y, z, yaw, pitch);
            return;
        }
        if (id == spec.id(spec.playS, "entity_destroy")) {
            int cnt = r.varint();
            int[] ids = new int[Math.max(0, Math.min(cnt, 256))];
            for (int i = 0; i < ids.length; i++) ids[i] = r.varint();
            this.worldView.destroyEntities(ids);
            return;
        }
        if (id == spec.id(spec.playS, "camera")) {
            this.worldView.setCameraEntityId(r.varint());
            return;
        }
        if (id == spec.id(spec.playS, "entity_status")) {
            int eid = r.readInt();
            int status = r.ubyte();
            if (eid == this.entityId && status >= 24 && status <= 28) {
                int nextOp = status - 24;
                if (nextOp != this.opLevel) {
                    this.opLevel = nextOp;
                    pushTerminal("sys", nextOp > 0 ? ("已获得 OP 权限 (等级 " + nextOp + ")") : "OP 权限已撤销 (等级 0)");
                    emitState();
                }
            }
            return;
        }
        if (id == spec.id(spec.playS, "position")) {
            handlePosition(r);
            return;
        }
        if (id == spec.id(spec.playS, "chunk_batch_finished")) {
            int ackId = spec.id(spec.playC, "chunk_batch_received");
            if (ackId >= 0) writePacket(new Buf.Writer().varint(ackId).writeFloat(20.0f).build());
            return;
        }
        if (id == spec.id(spec.playS, "update_health")) {
            float hp = r.readFloat();
            this.selfHealth = hp;
            if (r.remaining() > 0) this.selfFood = r.varint();
            emitState();
            if (hp > 0) {
                if (!loadedSent && spec.playerLoaded) {
                    loadedSent = true;
                    int plId = spec.id(spec.playC, "player_loaded");
                    if (plId >= 0) writePacket(new Buf.Writer().varint(plId).build());
                }
            } else {
                // 死亡自动重生
                scheduler.schedule(() -> {
                    if ("online".equals(connState)) {
                        int ccId = spec.id(spec.playC, "client_command");
                        if (ccId >= 0) {
                            try { writePacket(new Buf.Writer().varint(ccId).varint(0).build()); } catch (Exception ignored) {}
                        }
                    }
                }, 1000, TimeUnit.MILLISECONDS);
            }
            return;
        }
        if (id == spec.id(spec.playS, "experience")) {
            this.selfExpProgress = r.readFloat();
            this.selfExpLevel = r.varint();
            emitState();
            return;
        }
        if (id == spec.id(spec.playS, "held_item_slot")) {
            int s = r.ubyte();
            if (s >= 0 && s <= 8) {
                this.selfHeldSlot = s;
                emitState();
            }
            return;
        }
        if (id == spec.id(spec.playS, "window_items")) {
            handleWindowItems(r);
            return;
        }
        if (id == spec.id(spec.playS, "set_slot")) {
            handleSetSlot(r);
            return;
        }
        if (id == spec.id(spec.playS, "player_info")) {
            handlePlayerInfo(r);
            return;
        }
        if (id == spec.id(spec.playS, "update_time")) {
            r.readLong(); // worldAge
            long tod = Math.abs(r.readLong()) % 24000L;
            String slot = tod < 5000L ? "day" : tod < 11000L ? "noon" : tod < 15000L ? "sunset" : "midnight";
            if (!slot.equals(this.worldTimeSlot)) {
                this.worldTimeSlot = slot;
                emitState();
            }
            return;
        }
        if (id == spec.id(spec.playS, "game_state_change")) {
            int reason = r.ubyte();
            float value = r.readFloat();
            boolean changed = false;
            if (reason == 1) { // start_raining
                if (rainLevel < 1f) rainLevel = 1f;
                String nw = thunderLevel > 0.2f ? "thunder" : "rain";
                if (!nw.equals(this.worldWeather)) { this.worldWeather = nw; changed = true; }
            } else if (reason == 2) { // stop_raining
                rainLevel = 0f; thunderLevel = 0f;
                if (!"clear".equals(this.worldWeather)) { this.worldWeather = "clear"; changed = true; }
            } else if (reason == 3) { // change_game_mode
                int gm = Math.round(value);
                if (gm >= 0 && gm <= 3 && gm != this.selfGamemode) { this.selfGamemode = gm; changed = true; }
            } else if (reason == 7) { // rain_level_change
                rainLevel = value;
                String nw = thunderLevel > 0.2f ? "thunder" : (rainLevel > 0.2f ? "rain" : "clear");
                if (!nw.equals(this.worldWeather)) { this.worldWeather = nw; changed = true; }
            } else if (reason == 8) { // thunder_level_change
                thunderLevel = value;
                String nw = thunderLevel > 0.2f ? "thunder" : (rainLevel > 0.2f ? "rain" : "clear");
                if (!nw.equals(this.worldWeather)) { this.worldWeather = nw; changed = true; }
            }
            if (changed) emitState();
            return;
        }
        if (id == spec.id(spec.playS, "difficulty")) {
            int diff = r.ubyte();
            if (diff >= 0 && diff <= 3 && diff != this.worldDifficulty) {
                this.worldDifficulty = diff;
                emitState();
            }
            return;
        }
        if (id == spec.id(spec.playS, "player_remove")) {
            int cnt = r.varint();
            boolean changed = false;
            for (int i = 0; i < cnt; i++) {
                if (players.remove(r.uuid().toString()) != null) changed = true;
            }
            if (changed) emitState();
            return;
        }
        if (id == spec.id(spec.playS, "chat")) { // <= 1.18.2
            String text = Buf.chatToText(r.string());
            int pos = r.remaining() > 0 ? r.ubyte() : 0;
            if (pos != 2) onServerMessage(text);
            return;
        }
        if (id == spec.id(spec.playS, "system_chat")) { // 1.19+
            String text = readChatComponent(r);
            boolean isActionBar = r.remaining() > 0 && r.bool();
            if (!isActionBar) onServerMessage(text);
            return;
        }
        if (id == spec.id(spec.playS, "profileless_chat")) { // 1.19.3+
            String content = readChatComponent(r);
            onServerMessage(content);
            return;
        }
        if (id == spec.id(spec.playS, "player_chat")) { // 1.19+
            handlePlayerChat(r);
        }
    }

    private void onEnteredPlay() {
        boolean firstJoin = !"online".equals(connState);
        connState = "online";
        stage = "online";
        connectedAt = System.currentTimeMillis();
        if (firstJoin) playEnteredAt = connectedAt;
        lastError = "";
        if (firstJoin) {
            pushTerminal("sys", "已连接服务器 " + config.host + ":" + config.port + " (" + serverVersion + ")");
            // AuthMe 自动登录
            String pwd = config.authmePassword == null ? "" : config.authmePassword.trim();
            if (!pwd.isEmpty()) {
                scheduler.schedule(() -> {
                    if ("online".equals(connState)) {
                        pushTerminal("sys", "AuthMe 自动发送 /login ...");
                        sendRawChat("/login " + pwd, true);
                    }
                }, 900, TimeUnit.MILLISECONDS);
            }
        }
        emitState();
    }

    private void handlePosition(Buf.Reader r) throws IOException {
        int teleportId = -1;
        double x, y, z;
        float yaw, pitch;
        if (spec.posTeleportFirst) { // 1.21.2+
            teleportId = r.varint();
            x = r.readDouble();
            y = r.readDouble();
            z = r.readDouble();
            r.readDouble(); r.readDouble(); r.readDouble(); // dx, dy, dz
            yaw = r.readFloat();
            pitch = r.readFloat();
        } else {
            x = r.readDouble();
            y = r.readDouble();
            z = r.readDouble();
            yaw = r.readFloat();
            pitch = r.readFloat();
            r.ubyte(); // flags
            if (spec.teleportConfirm && r.remaining() > 0) teleportId = r.varint();
        }
        if (teleportId >= 0) {
            int tcId = spec.id(spec.playC, "teleport_confirm");
            if (tcId >= 0) writePacket(new Buf.Writer().varint(tcId).varint(teleportId).build());
        }
        int plId = spec.id(spec.playC, "position_look");
        if (plId >= 0) {
            writePacket(new Buf.Writer()
                    .varint(plId)
                    .writeDouble(x).writeDouble(y).writeDouble(z)
                    .writeFloat(yaw).writeFloat(pitch)
                    .ubyte(0) // onGround=false / MovementFlags=0
                    .build());
        }
        this.worldView.updateSelfPos(x, y, z, yaw, pitch);
        this.selfVelY = 0.0;
    }

    private void handleFml1Payload(String channel, byte[] data, List<ServerPinger.ModInfo> mods) throws IOException {
        int cpId = spec.id(spec.playC, "custom_payload");
        if (cpId < 0) return;
        if ("REGISTER".equals(channel)) {
            for (String ch : new String(data, StandardCharsets.UTF_8).split("\0")) {
                if (!ch.isEmpty()) fml1ServerChannels.add(ch);
            }
            return;
        }
        if (!"FML|HS".equals(channel) || data.length == 0) return;
        Buf.Reader r = new Buf.Reader(data);
        int disc = r.sbyte();
        switch (disc) {
            case 0: { // ServerHello
                int proto = r.ubyte();
                stage = "fml1:hello";
                emitState();
                Set<String> chans = new HashSet<>(Arrays.asList("FML|HS", "FML", "FML|MP", "FORGE"));
                chans.addAll(fml1ServerChannels);
                String joined = joinStrings("\0", chans);
                writePacket(new Buf.Writer().varint(cpId).string("REGISTER").bytes(joined.getBytes(StandardCharsets.UTF_8)).build());
                // ClientHello (1)
                writePacket(new Buf.Writer().varint(cpId).string("FML|HS").ubyte(1).ubyte(proto).build());
                // ModList (2)
                List<ServerPinger.ModInfo> sendMods = (mods != null && !mods.isEmpty()) ? mods : Arrays.asList(
                        new ServerPinger.ModInfo("minecraft", ""),
                        new ServerPinger.ModInfo("mcp", ""),
                        new ServerPinger.ModInfo("FML", ""),
                        new ServerPinger.ModInfo("forge", "")
                );
                Buf.Writer mw = new Buf.Writer().varint(cpId).string("FML|HS").ubyte(2).varint(sendMods.size());
                for (ServerPinger.ModInfo m : sendMods) mw.string(m.modId).string(m.version);
                writePacket(mw.build());
                break;
            }
            case 2: // Server ModList -> Ack(2)
                writePacket(new Buf.Writer().varint(cpId).string("FML|HS").ubyte(0xFF).ubyte(2).build());
                break;
            case 3: { // RegistryData
                boolean is17 = spec.version.startsWith("1.7");
                if (is17 || !r.bool()) {
                    writePacket(new Buf.Writer().varint(cpId).string("FML|HS").ubyte(0xFF).ubyte(3).build());
                }
                break;
            }
            case -1: { // HandshakeAck
                int phase = r.ubyte();
                if (phase == 2) {
                    writePacket(new Buf.Writer().varint(cpId).string("FML|HS").ubyte(0xFF).ubyte(4).build());
                } else if (phase == 3) {
                    writePacket(new Buf.Writer().varint(cpId).string("FML|HS").ubyte(0xFF).ubyte(5).build());
                }
                break;
            }
            default:
                break;
        }
    }

    private void handlePlayerInfo(Buf.Reader r) {
        if (spec.bitfieldPlayerInfo) {
            int flags = r.ubyte();
            boolean addPlayer = (flags & 0x01) != 0;
            boolean initChat = (flags & 0x02) != 0;
            boolean updateGm = (flags & 0x04) != 0;
            boolean updateListed = (flags & 0x08) != 0;
            boolean updateLatency = (flags & 0x10) != 0;
            boolean updateDisplay = (flags & 0x20) != 0;
            boolean updateOrder = (flags & 0x40) != 0;
            boolean updateHat = (flags & 0x80) != 0;

            int count = r.varint();
            List<String> newlyJoined = null;
            List<String[]> creativeAlerts = null;
            for (int i = 0; i < count; i++) {
                String uuid = r.uuid().toString();
                PlayerEntry p = players.get(uuid);
                boolean existed = (p != null && p.username != null && !p.username.isEmpty());
                int prevGm = existed ? p.gamemode : -1;
                if (p == null) p = new PlayerEntry(uuid, "");
                if (addPlayer) {
                    p.username = r.string();
                    if (p.displayName == null || p.displayName.isEmpty()) p.displayName = p.username;
                    int propCnt = r.varint();
                    for (int j = 0; j < propCnt; j++) {
                        r.string(); r.string();
                        if (r.bool()) r.string();
                    }
                }
                if (initChat) {
                    if (r.bool()) {
                        r.uuid();
                        r.readLong();
                        int pkLen = r.varint(); r.skip(pkLen);
                        int sigLen = r.varint(); r.skip(sigLen);
                    }
                }
                if (updateGm) p.gamemode = r.varint();
                if (updateListed) p.listed = r.bool();
                if (updateLatency) p.ping = r.varint();
                if (updateDisplay) {
                    p.displayName = r.bool() ? readChatComponent(r) : p.username;
                }
                if (updateOrder) r.varint();
                if (updateHat) r.bool();
                if (p.username != null && !p.username.isEmpty()) {
                    players.put(uuid, p);
                    if (addPlayer && !existed) {
                        if (newlyJoined == null) newlyJoined = new ArrayList<>();
                        newlyJoined.add(p.username);
                    }
                    if (updateGm && p.gamemode == 1 && prevGm != 1) {
                        if (creativeAlerts == null) creativeAlerts = new ArrayList<>();
                        creativeAlerts.add(new String[]{p.username, existed ? "0" : "1"});
                    }
                    if (config.username != null && config.username.equalsIgnoreCase(p.username) && p.gamemode >= 0 && p.gamemode <= 3) {
                        this.selfGamemode = p.gamemode;
                    }
                }
            }
            emitState();
            if (newlyJoined != null) {
                for (String joinedName : newlyJoined) maybeNotifyPlayerJoined(joinedName);
            }
            if (creativeAlerts != null) {
                for (String[] item : creativeAlerts) maybeNotifyCreative(item[0], "1".equals(item[1]));
            }
            return;
        }

        // Legacy (< 1.19.3)
        int action = r.varint();
        int count = r.varint();
        List<String> newlyJoined = null;
        List<String[]> creativeAlerts = null;
        for (int i = 0; i < count; i++) {
            String uuid = r.uuid().toString();
            if (action == 0) { // add_player
                PlayerEntry prev = players.get(uuid);
                boolean existed = prev != null;
                int prevGm = existed ? prev.gamemode : -1;
                String name = r.string();
                int propCnt = r.varint();
                for (int j = 0; j < propCnt; j++) {
                    r.string(); r.string();
                    if (r.bool()) r.string();
                }
                int gm = r.varint();
                int ping = r.varint();
                String disp = r.bool() ? Buf.chatToText(r.string()) : name;
                // 1.19~1.19.2 尾部可能带 optional sigData，跳过剩余或读取
                if (spec.loginStartMode == 1 && r.remaining() > 0) {
                    if (r.bool()) {
                        r.readLong();
                        int pk = r.varint(); r.skip(pk);
                        int sg = r.varint(); r.skip(sg);
                    }
                }
                PlayerEntry p = new PlayerEntry(uuid, name);
                p.gamemode = gm;
                p.ping = ping;
                p.displayName = disp;
                players.put(uuid, p);
                if (!existed && name != null && !name.isEmpty()) {
                    if (newlyJoined == null) newlyJoined = new ArrayList<>();
                    newlyJoined.add(name);
                }
                if (gm == 1 && prevGm != 1 && name != null && !name.isEmpty()) {
                    if (creativeAlerts == null) creativeAlerts = new ArrayList<>();
                    creativeAlerts.add(new String[]{name, "1"});
                }
                if (config.username != null && config.username.equalsIgnoreCase(name) && gm >= 0 && gm <= 3) {
                    this.selfGamemode = gm;
                }
            } else if (action == 1) {
                int gm = r.varint();
                PlayerEntry p = players.get(uuid);
                if (p != null) {
                    int prevGm = p.gamemode;
                    p.gamemode = gm;
                    if (gm == 1 && prevGm != 1 && p.username != null && !p.username.isEmpty()) {
                        if (creativeAlerts == null) creativeAlerts = new ArrayList<>();
                        creativeAlerts.add(new String[]{p.username, "0"});
                    }
                    if (config.username != null && config.username.equalsIgnoreCase(p.username) && gm >= 0 && gm <= 3) {
                        this.selfGamemode = gm;
                    }
                }
            } else if (action == 2) {
                int ping = r.varint();
                PlayerEntry p = players.get(uuid);
                if (p != null) p.ping = ping;
            } else if (action == 3) {
                String disp = r.bool() ? Buf.chatToText(r.string()) : null;
                PlayerEntry p = players.get(uuid);
                if (p != null) p.displayName = disp != null ? disp : p.username;
            } else if (action == 4) {
                players.remove(uuid);
            }
        }
        emitState();
        if (newlyJoined != null) {
            for (String joinedName : newlyJoined) maybeNotifyPlayerJoined(joinedName);
        }
        if (creativeAlerts != null) {
            for (String[] item : creativeAlerts) maybeNotifyCreative(item[0], "1".equals(item[1]));
        }
    }

    private void maybeNotifyCreative(String rawName, boolean onJoin) {
        if (!"online".equals(connState)) return;
        String clean = Buf.stripColor(rawName).trim();
        if (clean.isEmpty() || clean.length() > 24 || clean.indexOf(' ') >= 0) return;
        if (config.username != null && config.username.equalsIgnoreCase(clean)) return;
        if (listener != null) listener.onPlayerCreative(clean, onJoin);
    }

    private void maybeNotifyPlayerJoined(String rawName) {
        if (!"online".equals(connState)) return;
        if (playEnteredAt <= 0 || (System.currentTimeMillis() - playEnteredAt) < joinNotifyGraceMs) return;
        String clean = Buf.stripColor(rawName).trim();
        if (clean.isEmpty() || clean.length() > 24 || clean.indexOf(' ') >= 0) return;
        if (config.username != null && config.username.equalsIgnoreCase(clean)) return;
        int onlineCount = players.size();
        pushTerminal("sys", "玩家 " + clean + " 加入了游戏（当前在线 " + onlineCount + " 人）");
        if (listener != null) listener.onPlayerJoined(clean, onlineCount);
    }

    private static String joinStrings(String delim, Iterable<String> items) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String item : items) {
            if (!first) sb.append(delim);
            sb.append(item);
            first = false;
        }
        return sb.toString();
    }

    private void handlePlayerChat(Buf.Reader r) {
        try {
            if (spec.plrChatGlobalIndex) r.varint();
            if (spec.loginStartMode == 1) { // 1.19.1/1.19.2
                if (r.bool()) { int l = r.varint(); r.skip(l); }
                UUID sender = r.uuid();
                int sigLen = r.varint(); r.skip(sigLen);
                String plain = r.string();
                String formatted = r.bool() ? Buf.chatToText(r.string()) : null;
                String name = resolvePlayerName(sender);
                onServerMessage(formatted != null && !formatted.isEmpty() ? formatted : ("<" + name + "> " + plain));
                return;
            }
            // 1.19.3+
            UUID sender = r.uuid();
            r.varint(); // index
            if (r.bool()) r.skip(256); // 256-byte signature
            String plain = r.string();
            String name = resolvePlayerName(sender);
            onServerMessage("<" + name + "> " + plain);
        } catch (Exception ignored) {}
    }

    private String resolvePlayerName(UUID uuid) {
        PlayerEntry p = players.get(uuid.toString());
        return p != null && p.username != null && !p.username.isEmpty() ? p.username : uuid.toString().substring(0, 8);
    }

    private String readChatComponent(Buf.Reader r) {
        if (spec.chatNbt) {
            return Buf.chatToText(r.readAnonymousNbt());
        }
        return Buf.chatToText(r.string());
    }

    private void onServerMessage(String raw) {
        String clean = Buf.stripColor(raw).trim();
        if (clean.isEmpty()) return;
        pushTerminal("in", clean);

        // 通知等待中的命令回执
        for (ReceiptWaiter w : receiptWaiters) {
            if (w.firstReplyMs < 0) w.firstReplyMs = System.currentTimeMillis() - w.startMs;
            w.replies.add(clean);
            ScheduledFuture<?> prev = w.settleFuture;
            if (prev != null) prev.cancel(false);
            w.settleFuture = scheduler.schedule(w.latch::countDown, 350, TimeUnit.MILLISECONDS);
        }

        // 若配置了 AuthMe 密码且服务端提示未注册，自动补发一次 /register
        String pwd = config.authmePassword == null ? "" : config.authmePassword.trim();
        if (!pwd.isEmpty() && !authmeTriedRegister && clean.toLowerCase(Locale.ROOT).contains("/register")) {
            authmeTriedRegister = true;
            scheduler.schedule(() -> {
                if ("online".equals(connState)) {
                    pushTerminal("sys", "检测到未注册提示，自动发送 /register ...");
                    sendRawChat("/register " + pwd + " " + pwd, true);
                }
            }, 500, TimeUnit.MILLISECONDS);
        }
    }

    // ---------- 发送命令 / 聊天 + 带回执执行 ----------
    public boolean sendRawChat(String message, boolean maskPassword) {
        if (!"online".equals(connState) || message == null || message.trim().isEmpty()) return false;
        String msg = message.trim();
        try {
            ProtocolMap.Spec sp = this.spec;
            if (msg.startsWith("/") && sp.chatCmdMode > 0) {
                String cmd = msg.substring(1);
                int pktId = sp.id(sp.playC, "chat_command");
                Buf.Writer w = new Buf.Writer().varint(pktId).string(cmd);
                if (sp.chatCmdMode == 1) { // 1.19~1.19.2
                    w.writeLong(System.currentTimeMillis()).writeLong(0L).varint(0).bool(false).varint(0).bool(false);
                } else if (sp.chatCmdMode == 2) { // 1.19.3~1.20.4
                    w.writeLong(System.currentTimeMillis()).writeLong(0L).varint(0).varint(0).bytes(new byte[3]);
                }
                // chatCmdMode == 3 (1.20.5+): 仅 command 字符串
                writePacket(w.build());
            } else if (!msg.startsWith("/") && sp.chatMsgMode > 0) {
                int pktId = sp.id(sp.playC, "chat_message");
                Buf.Writer w = new Buf.Writer().varint(pktId).string(msg)
                        .writeLong(System.currentTimeMillis()).writeLong(0L);
                if (sp.chatMsgMode == 1) {
                    w.varint(0).bool(false).varint(0).bool(false);
                } else if (sp.chatMsgMode == 2) {
                    w.bool(false).varint(0).bytes(new byte[3]);
                } else { // 1.21.5+
                    w.bool(false).varint(0).bytes(new byte[3]).ubyte(0);
                }
                writePacket(w.build());
            } else {
                int pktId = sp.id(sp.playC, "chat");
                writePacket(new Buf.Writer().varint(pktId).string(msg).build());
            }
            String shown = maskPassword ? maskAuth(msg) : msg;
            pushTerminal("out", shown);
            return true;
        } catch (Exception e) {
            pushTerminal("warn", "发送失败: " + e.getMessage());
            return false;
        }
    }

    private static String maskAuth(String msg) {
        if (msg.startsWith("/login ")) return "/login ******";
        if (msg.startsWith("/register ")) return "/register ****** ******";
        return msg;
    }

    /** 执行命令并等待服务端回执 */
    public Map<String, Object> execCommand(String command, int timeoutMs) {
        Map<String, Object> res = new LinkedHashMap<>();
        if (!"online".equals(connState)) {
            res.put("ok", false);
            res.put("error", "尚未连接到服务器");
            return res;
        }
        String cmd = command == null ? "" : command.trim();
        if (cmd.isEmpty()) {
            res.put("ok", false);
            res.put("error", "命令不能为空");
            return res;
        }
        ReceiptWaiter waiter = new ReceiptWaiter();
        receiptWaiters.add(waiter);
        try {
            boolean sent = sendRawChat(cmd, false);
            if (!sent) {
                res.put("ok", false);
                res.put("error", "命令发送失败");
                return res;
            }
            waiter.latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            long latency = waiter.firstReplyMs >= 0 ? waiter.firstReplyMs : (System.currentTimeMillis() - waiter.startMs);
            List<String> replies = new ArrayList<>(waiter.replies);
            boolean timedOut = replies.isEmpty();
            if (timedOut) {
                pushTerminal("warn", "指令 \"" + cmd + "\" 已发送，但 " + String.format(Locale.US, "%.1f", timeoutMs / 1000.0) + "s 内未收到回执（可能无输出、被插件拦截或需先登录）");
            }
            res.put("ok", true);
            res.put("sent", true);
            res.put("replies", replies);
            res.put("latencyMs", latency);
            res.put("timedOut", timedOut);
            return res;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            res.put("ok", false);
            res.put("error", "等待被中断");
            return res;
        } finally {
            receiptWaiters.remove(waiter);
            ScheduledFuture<?> sf = waiter.settleFuture;
            if (sf != null) sf.cancel(false);
        }
    }

    public void clearTerminal() {
        terminalLog.clear();
    }

    private void cancelSpectateFollow() {
        ScheduledFuture<?> f = spectateFollowTask;
        if (f != null) { f.cancel(false); spectateFollowTask = null; }
    }

    public void startSpectate(final String username) {
        cancelSpectateFollow();
        this.spectateTarget = username == null ? "" : username.trim();
        this.worldView.resetTargetCache();
        if (!"online".equals(connState) || this.spectateTarget.isEmpty()) return;
        final boolean isSelf = config.username != null && config.username.equalsIgnoreCase(this.spectateTarget);
        if (!isSelf) {
            lastFollowTpMs = System.currentTimeMillis();
            sendRawChat("/gamemode spectator", false);
            scheduler.schedule(() -> {
                if ("online".equals(connState) && username.equalsIgnoreCase(this.spectateTarget)) {
                    sendRawChat("/tp @s " + this.spectateTarget, false);
                }
            }, 180, TimeUnit.MILLISECONDS);
            scheduler.schedule(() -> {
                if ("online".equals(connState) && username.equalsIgnoreCase(this.spectateTarget)) {
                    sendSpectatePacketFor(this.spectateTarget);
                }
            }, 520, TimeUnit.MILLISECONDS);

            // 持续巡检：目标玩家移动超过 14 格或超出视距时自动跟进传送，防止超过 32 格触发实体卸载导致画面回跳
            spectateFollowTask = scheduler.scheduleWithFixedDelay(() -> {
                String tgt = this.spectateTarget;
                if (!"online".equals(connState) || tgt == null || tgt.isEmpty()) {
                    cancelSpectateFollow();
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastFollowTpMs < 1800L) return;
                if (worldView.needsFollowTeleport(tgt, 14.0)) {
                    lastFollowTpMs = now;
                    sendRawChat("/tp @s " + tgt, false);
                    scheduler.schedule(() -> {
                        if ("online".equals(connState) && tgt.equalsIgnoreCase(this.spectateTarget)) {
                            sendSpectatePacketFor(tgt);
                        }
                    }, 300, TimeUnit.MILLISECONDS);
                }
            }, 1200, 1000, TimeUnit.MILLISECONDS);
        }
    }

    public void stopSpectate() {
        cancelSpectateFollow();
        this.spectateTarget = "";
        this.worldView.resetTargetCache();
        if ("online".equals(connState) && spec != null) {
            int spId = spec.id(spec.playC, "spectate");
            if (spId >= 0) {
                try {
                    writePacket(new Buf.Writer().varint(spId).uuid(Buf.offlineUuid(config.username)).build());
                } catch (Exception ignored) {}
            }
        }
    }

    private void sendSpectatePacketFor(String targetName) {
        if (spec == null) return;
        int spId = spec.id(spec.playC, "spectate");
        if (spId < 0) return;
        for (PlayerEntry pe : players.values()) {
            if (targetName.equalsIgnoreCase(pe.username)) {
                try {
                    writePacket(new Buf.Writer().varint(spId).uuid(UUID.fromString(pe.uuid)).build());
                } catch (Exception ignored) {}
                return;
            }
        }
    }

    public WorldViewStore getWorldViewStore() {
        return worldView;
    }

    public String getWorldTimeSlot() {
        return worldTimeSlot;
    }

    /** 轻量级纯 HUD 状态快照（原生 OpenGL 渲染模式专用，零网格/零 Base64 传输） */
    public Map<String, Object> getPovHudSnapshot(int maxRenderChunks) {
        double[] cam = new double[5];
        boolean locked = worldView.getLiveCamera(spectateTarget, cam);
        int[] cc = new int[1];
        worldView.computeMeshVersion(spectateTarget, maxRenderChunks, cc);
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("lockedEntity", locked);
        snap.put("x", Math.round(cam[0] * 100.0) / 100.0);
        snap.put("y", Math.round(cam[1] * 100.0) / 100.0);
        snap.put("z", Math.round(cam[2] * 100.0) / 100.0);
        snap.put("yaw", Math.round(cam[3] * 10.0) / 10.0);
        snap.put("pitch", Math.round(cam[4] * 10.0) / 10.0);
        snap.put("chunkCount", cc[0]);
        snap.put("maxChunks", Math.max(1, Math.min(32, maxRenderChunks > 0 ? maxRenderChunks : WorldViewStore.DEFAULT_RENDER_CHUNKS)));
        snap.put("health", selfHealth);
        snap.put("food", selfFood);
        snap.put("expLevel", selfExpLevel);
        snap.put("expProgress", selfExpProgress);
        snap.put("heldSlot", selfHeldSlot);
        snap.put("gamemode", selfGamemode);
        return snap;
    }

    public Map<String, Object> getPovSnapshot(long clientMeshVer, boolean forceMesh, int maxRenderChunks) {
        Map<String, Object> snap = worldView.buildPovSnapshot(spectateTarget, clientMeshVer, forceMesh, maxRenderChunks);
        snap.put("timeSlot", worldTimeSlot);
        snap.put("controllingSelf", spectateTarget == null || spectateTarget.isEmpty() || (config.username != null && config.username.equalsIgnoreCase(spectateTarget)));
        snap.put("health", selfHealth);
        snap.put("food", selfFood);
        snap.put("expLevel", selfExpLevel);
        snap.put("expProgress", selfExpProgress);
        snap.put("heldSlot", selfHeldSlot);
        snap.put("gamemode", selfGamemode);
        return snap;
    }

    public Map<String, Object> getPovSnapshot(long clientMeshVer, boolean forceMesh) {
        return getPovSnapshot(clientMeshVer, forceMesh, WorldViewStore.DEFAULT_RENDER_CHUNKS);
    }

    /**
     * 控制控制器角色在服务端世界移动与转头（20Hz 真实 MC 物理抛物线跳跃、自动跳跃、重力、碰撞与飞行）。
     */
    public void moveSelf(double forward, double strafe, boolean jump, boolean sneak, boolean sprint, boolean flying, boolean autoJump, float yawDelta, float pitchDelta) {
        if (!"online".equals(connState) || spec == null) return;
        double x = worldView.getSelfX();
        double y = worldView.getSelfY();
        double z = worldView.getSelfZ();
        float yaw = worldView.getSelfYaw() + yawDelta;
        float pitch = Math.max(-89f, Math.min(89f, worldView.getSelfPitch() + pitchDelta));

        double speedScale = sprint ? 1.35 : (sneak && !flying ? 0.42 : 1.0);
        double rad = yaw * Math.PI / 180.0;
        double fwdX = -Math.sin(rad), fwdZ = Math.cos(rad);
        double rightX = -Math.cos(rad), rightZ = -Math.sin(rad);
        double dx = (fwdX * forward + rightX * strafe) * speedScale;
        double dz = (fwdZ * forward + rightZ * strafe) * speedScale;

        boolean canFly = (selfGamemode == 3) || (selfGamemode == 1 && flying);
        double tryX = x + dx;
        double tryZ = z + dz;
        boolean hitHorizontal = false;
        double nx = tryX;
        double nz = tryZ;
        if (selfGamemode != 3) {
            if (worldView.isBodyBlocked(nx, y, z)) { nx = x; hitHorizontal = true; }
            if (worldView.isBodyBlocked(nx, y, nz)) { nz = z; hitHorizontal = true; }
        }
        // 自动跳跃：任意角度/斜角/斜向移动撞到 1 格台阶，且目标位置抬高 1 格后完整碰撞箱无遮挡且头顶不顶头时自动起跳
        boolean triggerAutoJump = false;
        double moveDistSq = dx * dx + dz * dz;
        if (autoJump && !canFly && !sneak && hitHorizontal && moveDistSq > 1e-4) {
            double moveLen = Math.sqrt(moveDistSq);
            double stepX = x + (dx / moveLen) * Math.max(moveLen, 0.35);
            double stepZ = z + (dz / moveLen) * Math.max(moveLen, 0.35);
            boolean clearAboveSelf = !worldView.isSolidAt(x, y + 2.1, z);
            boolean clearStepBoth = !worldView.isBodyBlocked(stepX, y + 1.05, stepZ);
            boolean clearStepX = (nx == x && Math.abs(dx) > 1e-4) && !worldView.isBodyBlocked(stepX, y + 1.05, z);
            boolean clearStepZ = (nz == z && Math.abs(dz) > 1e-4) && !worldView.isBodyBlocked(x, y + 1.05, stepZ);
            if (clearAboveSelf && (clearStepBoth || clearStepX || clearStepZ)) {
                triggerAutoJump = true;
            }
        }
        double ny = y;
        boolean onGround = false;
        if (canFly) {
            selfVelY = 0.0;
            if (jump) ny += 0.28;
            if (sneak) ny -= 0.28;
            if (selfGamemode != 3 && worldView.isBodyBlocked(nx, ny, nz)) ny = y;
        } else {
            boolean grounded = worldView.isGroundBelow(nx, y, nz);
            if (grounded && selfVelY <= 0.0) {
                selfVelY = 0.0;
                onGround = true;
                if (jump || triggerAutoJump) {
                    selfVelY = 0.42;
                    onGround = false;
                }
            }
            if (!onGround) {
                double nextY = y + selfVelY;
                if (selfVelY > 0.0 && worldView.isSolidAt(nx, nextY + 1.8, nz)) {
                    selfVelY = 0.0;
                } else if (selfVelY <= 0.0 && worldView.isGroundBelow(nx, nextY, nz)) {
                    ny = Math.floor(nextY - 0.06) + 1.0;
                    selfVelY = 0.0;
                    onGround = true;
                } else {
                    ny = nextY;
                    selfVelY = Math.max(-1.2, (selfVelY - 0.08) * 0.98);
                }
            }
        }
        boolean changed = (Math.abs(nx - x) > 1e-4 || Math.abs(ny - y) > 1e-4 || Math.abs(nz - z) > 1e-4
                || Math.abs(yawDelta) > 1e-3 || Math.abs(pitchDelta) > 1e-3 || !onGround);
        worldView.updateSelfPos(nx, ny, nz, yaw, pitch);
        if (!changed) return;
        int plId = spec.id(spec.playC, "position_look");
        if (plId >= 0) {
            try {
                writePacket(new Buf.Writer()
                        .varint(plId)
                        .writeDouble(nx).writeDouble(ny).writeDouble(nz)
                        .writeFloat(yaw).writeFloat(pitch)
                        .ubyte(onGround ? 1 : 0)
                        .build());
            } catch (Exception ignored) {}
        }
    }

    public void selectHotbarSlot(int slot) {
        if (slot < 0 || slot > 8) return;
        this.selfHeldSlot = slot;
        if ("online".equals(connState) && spec != null) {
            int id = spec.id(spec.playC, "held_item_slot");
            if (id >= 0) {
                try { writePacket(new Buf.Writer().varint(id).ushort(slot).build()); } catch (Exception ignored) {}
            }
        }
        emitState();
    }

    private long encodeBlockPos(int x, int y, int z) {
        if (spec != null && spec.protocol <= 404) {
            return (((long) x & 0x3FFFFFFL) << 38) | (((long) y & 0xFFFL) << 26) | ((long) z & 0x3FFFFFFL);
        }
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    private void sendArmSwing() throws IOException {
        int swingId = spec.id(spec.playC, "arm_animation");
        if (swingId >= 0) writePacket(new Buf.Writer().varint(swingId).varint(0).build());
    }

    private void sendBlockDig(int status, int bx, int by, int bz, int face) throws IOException {
        int digId = spec.id(spec.playC, "block_dig");
        if (digId < 0) return;
        Buf.Writer w = new Buf.Writer()
                .varint(digId)
                .varint(status)
                .writeLong(encodeBlockPos(bx, by, bz))
                .ubyte(face);
        if (spec.protocol >= 759) w.varint(actionSeq++);
        writePacket(w.build());
    }

    /**
     * 基岩版点哪放哪/长按哪挖哪统一入口（按触控点反投影 3D 射线 (rx, ry, rz) 检测）：
     * mode=0: 短按屏幕（射线命中实体 -> 攻击；命中方块 -> block_place 放置方块/交互；命中空气 -> use_item）
     * mode=1: 长按开始（命中生物/玩家 -> use_entity 攻击；命中方块 -> block_dig 开始挖掘）
     * mode=2: 长按持续（持续挥手并提交 block_dig 完成挖掘）
     * mode=3: 松手结束挖掘
     */
    public void performBedrockRayAction(int mode, double rx, double ry, double rz) {
        if (!"online".equals(connState) || spec == null) return;
        boolean hasRay = (rx * rx + ry * ry + rz * rz) > 1e-6;
        try {
            if (mode == 0) {
                sendArmSwing();
                int entId = hasRay ? worldView.raycastEntityRay(rx, ry, rz, 3.8) : worldView.raycastEntity(3.8);
                int ueId = spec.id(spec.playC, "use_entity");
                if (entId >= 0 && ueId >= 0) {
                    // 基岩版短按点击生物/玩家直接攻击
                    Buf.Writer w = new Buf.Writer().varint(ueId).varint(entId).varint(1);
                    if (spec.protocol >= 735) w.bool(false);
                    writePacket(w.build());
                    return;
                }
                int[] hit = hasRay ? worldView.raycastBlockRay(rx, ry, rz, 5.2) : worldView.raycastBlock(5.2);
                int bpId = spec.id(spec.playC, "block_place");
                if (hit != null && bpId >= 0) {
                    Buf.Writer w = new Buf.Writer().varint(bpId);
                    if (spec.protocol <= 404) {
                        w.writeLong(encodeBlockPos(hit[0], hit[1], hit[2]))
                                .varint(hit[3]).varint(0)
                                .writeFloat(0.5f).writeFloat(0.5f).writeFloat(0.5f);
                    } else {
                        w.varint(0)
                                .writeLong(encodeBlockPos(hit[0], hit[1], hit[2]))
                                .varint(hit[3])
                                .writeFloat(0.5f).writeFloat(0.5f).writeFloat(0.5f)
                                .bool(false);
                        if (spec.protocol >= 768) w.bool(false);
                        if (spec.protocol >= 759) w.varint(actionSeq++);
                    }
                    writePacket(w.build());
                } else {
                    int useId = spec.id(spec.playC, "use_item");
                    if (useId >= 0) {
                        Buf.Writer w = new Buf.Writer().varint(useId).varint(0);
                        if (spec.protocol >= 759) w.varint(actionSeq++);
                        if (spec.protocol >= 767) w.writeFloat(worldView.getSelfYaw()).writeFloat(worldView.getSelfPitch());
                        writePacket(w.build());
                    }
                }
            } else if (mode == 1) {
                sendArmSwing();
                int entId = hasRay ? worldView.raycastEntityRay(rx, ry, rz, 3.8) : worldView.raycastEntity(3.8);
                int ueId = spec.id(spec.playC, "use_entity");
                if (entId >= 0 && ueId >= 0) {
                    Buf.Writer w = new Buf.Writer().varint(ueId).varint(entId).varint(1);
                    if (spec.protocol >= 735) w.bool(false);
                    writePacket(w.build());
                    activeDigBlock = null;
                    return;
                }
                int[] hit = hasRay ? worldView.raycastBlockRay(rx, ry, rz, 5.2) : worldView.raycastBlock(5.2);
                if (hit != null) {
                    activeDigBlock = hit;
                    sendBlockDig(0, hit[0], hit[1], hit[2], hit[3]);
                }
            } else if (mode == 2) {
                sendArmSwing();
                int entId = hasRay ? worldView.raycastEntityRay(rx, ry, rz, 3.8) : worldView.raycastEntity(3.8);
                int ueId = spec.id(spec.playC, "use_entity");
                if (entId >= 0 && ueId >= 0) {
                    Buf.Writer w = new Buf.Writer().varint(ueId).varint(entId).varint(1);
                    if (spec.protocol >= 735) w.bool(false);
                    writePacket(w.build());
                    return;
                }
                int[] hit = hasRay ? worldView.raycastBlockRay(rx, ry, rz, 5.2) : worldView.raycastBlock(5.2);
                if (hit != null) {
                    if (activeDigBlock == null || activeDigBlock[0] != hit[0] || activeDigBlock[1] != hit[1] || activeDigBlock[2] != hit[2]) {
                        activeDigBlock = hit;
                        sendBlockDig(0, hit[0], hit[1], hit[2], hit[3]);
                    } else {
                        sendBlockDig(2, hit[0], hit[1], hit[2], hit[3]);
                    }
                }
            } else if (mode == 3) {
                int[] cur = activeDigBlock;
                activeDigBlock = null;
                if (cur != null) {
                    sendBlockDig(2, cur[0], cur[1], cur[2], cur[3]);
                }
            }
        } catch (Exception ignored) {}
    }

    public void performBedrockAction(int mode) {
        performBedrockRayAction(mode, 0, 0, 0);
    }

    public void performAction(boolean useItem) {
        performBedrockAction(useItem ? 0 : 1);
    }

    public void quickMoveInventorySlot(int slotIdx) {
        if (!"online".equals(connState) || spec == null || slotIdx < 0 || slotIdx >= invSlots.length) return;
        int wcId = spec.id(spec.playC, "window_click");
        if (wcId < 0) return;
        try {
            Buf.Writer w = new Buf.Writer().varint(wcId).ubyte(0);
            if (spec.protocol >= 755) w.varint(invStateId);
            w.ushort(slotIdx).ubyte(0).ubyte(1); // Shift-Click (quick move)
            if (spec.protocol < 755) w.ushort(1); // actionNumber
            if (spec.protocol >= 755) w.varint(0); // changedSlots = 0
            if (spec.protocol <= 340) w.ushort(0xFFFF);
            else if (spec.protocol < 766) w.bool(false);
            else w.varint(0);
            writePacket(w.build());
        } catch (Exception ignored) {}
    }

    /** 创造模式发物品或清空槽位（set_creative_slot，支持 1.8 ~ 1.21.11） */
    public boolean setCreativeSlot(int slotIdx, int itemId, int count) {
        if (!"online".equals(connState) || spec == null || slotIdx < 0 || slotIdx >= invSlots.length) return false;
        int id = spec.id(spec.playC, "set_creative_slot");
        if (id < 0) return false;
        try {
            Buf.Writer w = new Buf.Writer().varint(id).ushort(slotIdx);
            boolean empty = (itemId < 0 || count <= 0);
            int clampedCount = Math.max(1, Math.min(64, count));
            if (spec.protocol <= 340) {
                if (empty) {
                    w.ushort(0xFFFF);
                } else {
                    w.ushort(itemId).ubyte(clampedCount).ushort(0).ubyte(0);
                }
            } else if (spec.protocol < 766) {
                if (empty) {
                    w.bool(false);
                } else {
                    w.bool(true).varint(itemId).ubyte(clampedCount).ubyte(0);
                }
            } else {
                if (empty) {
                    w.varint(0);
                } else {
                    w.varint(clampedCount).varint(itemId).varint(0).varint(0);
                }
            }
            writePacket(w.build());
            if (empty) {
                invSlots[slotIdx] = null;
            } else {
                ProtocolMap.Spec.ItemMeta meta = spec.resolveItem(itemId);
                invSlots[slotIdx] = new InvSlot(itemId, clampedCount, meta != null ? meta.icon : 22, meta != null ? meta.name : ("#" + itemId));
            }
            emitState();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public List<Map<String, Object>> getCreativeCatalog() {
        List<Map<String, Object>> list = new ArrayList<>();
        ProtocolMap.Spec sp = this.spec;
        if (sp == null) return list;
        List<ProtocolMap.Spec.ItemMeta> items = new ArrayList<>(sp.items.values());
        Collections.sort(items, (a, b) -> Integer.compare(a.id, b.id));
        for (ProtocolMap.Spec.ItemMeta im : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", im.id);
            m.put("icon", im.icon);
            m.put("name", im.name);
            m.put("cat", im.cat);
            list.add(m);
        }
        return list;
    }

    private void handleWindowItems(Buf.Reader r) {
        try {
            int wid = r.ubyte();
            if (wid != 0) return;
            if (spec.protocol >= 755) invStateId = r.varint();
            int count = spec.protocol >= 755 ? r.varint() : r.sshort();
            for (int i = 0; i < count; i++) {
                InvSlot sl = readSlotSafe(r);
                if (i < invSlots.length) invSlots[i] = sl;
            }
            emitState();
        } catch (Throwable ignored) {}
    }

    private void handleSetSlot(Buf.Reader r) {
        try {
            int wid = r.sbyte();
            if (wid != 0) return;
            if (spec.protocol >= 755) invStateId = r.varint();
            int slot = r.sshort();
            InvSlot sl = readSlotSafe(r);
            if (slot >= 0 && slot < invSlots.length) {
                invSlots[slot] = sl;
                emitState();
            }
        } catch (Throwable ignored) {}
    }

    private InvSlot readSlotSafe(Buf.Reader r) {
        if (spec.protocol <= 340) {
            int id = r.sshort();
            if (id < 0) return null;
            int cnt = r.ubyte();
            r.sshort(); // damage
            if (r.remaining() > 0 && r.ubyte() != 0) {
                throw new IllegalStateException("skip slot nbt");
            }
            ProtocolMap.Spec.ItemMeta meta = spec.resolveItem(id);
            return new InvSlot(id, cnt, meta != null ? meta.icon : 22, meta != null ? meta.name : ("#" + id));
        }
        if (spec.protocol < 766) {
            if (!r.bool()) return null;
            int id = r.varint();
            int cnt = r.ubyte();
            if (spec.protocol >= 764) r.readAnonymousNbt();
            else r.skipNamedNbt();
            ProtocolMap.Spec.ItemMeta meta = spec.resolveItem(id);
            return new InvSlot(id, cnt, meta != null ? meta.icon : 22, meta != null ? meta.name : ("#" + id));
        }
        // 1.20.5+
        int cnt = r.varint();
        if (cnt <= 0) return null;
        int id = r.varint();
        int addCnt = r.varint();
        int remCnt = r.varint();
        if (addCnt > 0 || remCnt > 0) throw new IllegalStateException("skip 1.20.5+ components");
        ProtocolMap.Spec.ItemMeta meta = spec.resolveItem(id);
        return new InvSlot(id, cnt, meta != null ? meta.icon : 22, meta != null ? meta.name : ("#" + id));
    }

    public boolean deleteTerminalEntry(String id) {
        if (id == null || id.isEmpty()) return false;
        synchronized (terminalLog) {
            for (int i = 0; i < terminalLog.size(); i++) {
                if (id.equals(terminalLog.get(i).get("id"))) {
                    terminalLog.remove(i);
                    return true;
                }
            }
        }
        return false;
    }

    public void loadTerminalHistory(List<Map<String, Object>> history) {
        if (history == null || history.isEmpty()) return;
        synchronized (terminalLog) {
            terminalLog.clear();
            int start = Math.max(0, history.size() - 400);
            for (int i = start; i < history.size(); i++) {
                terminalLog.add(history.get(i));
            }
        }
    }

    public List<Map<String, Object>> getTerminalLogCopy() {
        synchronized (terminalLog) {
            return new ArrayList<>(terminalLog);
        }
    }

    public void pushSystemNote(String text) {
        pushTerminal("sys", text);
    }

    private void pushTerminal(String kind, String text) {
        Map<String, Object> entry = new LinkedHashMap<>();
        Date now = new Date();
        entry.put("id", now.getTime() + "_" + terminalSeq.getAndIncrement());
        entry.put("date", new SimpleDateFormat("MM-dd", Locale.US).format(now));
        entry.put("ts", new SimpleDateFormat("HH:mm:ss", Locale.US).format(now));
        entry.put("kind", kind);
        entry.put("text", text);
        synchronized (terminalLog) {
            terminalLog.add(entry);
            if (terminalLog.size() > 400) terminalLog.remove(0);
        }
        if (listener != null) listener.onTerminalLine(entry);
    }

    private void emitState() {
        if (listener != null) listener.onStateChanged(getSnapshot());
    }

    public Map<String, Object> getSnapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", connState);
        m.put("stage", stage);
        m.put("error", lastError);
        m.put("host", config.host);
        m.put("port", config.port);
        m.put("username", config.username);
        m.put("hasAuthme", config.authmePassword != null && !config.authmePassword.trim().isEmpty());
        m.put("opLevel", opLevel);
        m.put("worldTimeSlot", worldTimeSlot);
        m.put("worldWeather", worldWeather);
        m.put("selfGamemode", selfGamemode);
        m.put("worldDifficulty", worldDifficulty);
        m.put("connectedAt", connectedAt);
        m.put("version", serverVersion);
        m.put("loader", serverLoader);
        m.put("loaderName", serverLoaderName);
        m.put("motd", serverMotd);
        m.put("modCount", serverModCount);
        m.put("latency", serverLatency);
        m.put("maxPlayers", serverMaxPlayers);

        List<PlayerEntry> plist = new ArrayList<>(players.values());
        Collections.sort(plist, (a, b) -> a.username.compareToIgnoreCase(b.username));
        List<Map<String, Object>> pMaps = new ArrayList<>();
        for (PlayerEntry pe : plist) pMaps.add(pe.toMap(config.username));
        // 若未连接且有 Ping 采样，则展示采样玩家
        if (!"online".equals(connState) && pMaps.isEmpty() && lastPing != null && !lastPing.samplePlayers.isEmpty()) {
            for (ServerPinger.SamplePlayer sp : lastPing.samplePlayers) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("uuid", sp.id);
                pm.put("username", sp.name);
                pm.put("displayName", sp.name);
                pm.put("gamemode", -1);
                pm.put("gamemodeName", "Ping采样");
                pm.put("ping", -1);
                pm.put("isSelf", false);
                pMaps.add(pm);
            }
        }
        m.put("onlinePlayers", "online".equals(connState) ? players.size() : (lastPing != null ? lastPing.onlinePlayers : 0));
        m.put("health", selfHealth);
        m.put("food", selfFood);
        m.put("expLevel", selfExpLevel);
        m.put("expProgress", selfExpProgress);
        m.put("heldSlot", selfHeldSlot);
        List<Map<String, Object>> invList = new ArrayList<>(invSlots.length);
        for (InvSlot sl : invSlots) invList.add(sl != null ? sl.toMap() : null);
        m.put("inventory", invList);
        m.put("players", pMaps);
        synchronized (terminalLog) {
            m.put("terminal", new ArrayList<>(terminalLog));
        }
        return m;
    }

    public void shutdown() {
        disconnect();
        scheduler.shutdownNow();
    }
}
