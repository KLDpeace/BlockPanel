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
    private volatile int opLevel = 0;
    private volatile int entityId = -1;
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
    private final List<Map<String, Object>> terminalLog = Collections.synchronizedList(new ArrayList<>());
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
            this.players.clear();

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
            if (!spec.hasConfig) {
                int settingsId = spec.id(spec.playC, "settings");
                if (settingsId >= 0) sendSettings(settingsId);
            }
            onEnteredPlay();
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
        if (id == spec.id(spec.playS, "player_info")) {
            handlePlayerInfo(r);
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
                String joined = String.join("\0", chans);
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
            for (int i = 0; i < count; i++) {
                String uuid = r.uuid().toString();
                PlayerEntry p = players.get(uuid);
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
                if (p.username != null && !p.username.isEmpty()) players.put(uuid, p);
            }
            emitState();
            return;
        }

        // Legacy (< 1.19.3)
        int action = r.varint();
        int count = r.varint();
        for (int i = 0; i < count; i++) {
            String uuid = r.uuid().toString();
            if (action == 0) { // add_player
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
            } else if (action == 1) {
                int gm = r.varint();
                PlayerEntry p = players.get(uuid);
                if (p != null) p.gamemode = gm;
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

    private void pushTerminal(String kind, String text) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("ts", new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()));
        entry.put("kind", kind);
        entry.put("text", text);
        synchronized (terminalLog) {
            terminalLog.add(entry);
            if (terminalLog.size() > 250) terminalLog.remove(0);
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
        m.put("connectedAt", connectedAt);
        m.put("version", serverVersion);
        m.put("loader", serverLoader);
        m.put("loaderName", serverLoaderName);
        m.put("motd", serverMotd);
        m.put("modCount", serverModCount);
        m.put("latency", serverLatency);
        m.put("maxPlayers", serverMaxPlayers);

        List<PlayerEntry> plist = new ArrayList<>(players.values());
        plist.sort((a, b) -> a.username.compareToIgnoreCase(b.username));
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
