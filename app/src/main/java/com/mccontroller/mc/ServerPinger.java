package com.mccontroller.mc;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MC Java 服务器 Status Ping 探测：解析版本、协议号、人数、采样玩家、MOTD 及 Forge/Fabric 模组列表。
 */
public final class ServerPinger {

    public static final class ModInfo {
        public final String modId;
        public final String version;
        public ModInfo(String modId, String version) {
            this.modId = modId;
            this.version = version == null ? "" : version;
        }
    }

    public static final class SamplePlayer {
        public final String name;
        public final String id;
        public SamplePlayer(String name, String id) {
            this.name = name;
            this.id = id == null ? "" : id;
        }
    }

    public static final class PingResult {
        public String host;
        public int port;
        public int protocol = -1;
        public String versionName = "";
        public String version = "";
        public String motd = "";
        public int onlinePlayers = 0;
        public int maxPlayers = 0;
        public int latencyMs = 0;
        public String loader = "vanilla"; // vanilla | forge-fml1 | forge-fml2 | forge-fml3 | forge-modern | neoforge | fabric
        public boolean truncatedMods = false;
        public final List<ModInfo> mods = new ArrayList<>();
        public final List<SamplePlayer> samplePlayers = new ArrayList<>();

        public String loaderDisplayName() {
            switch (loader) {
                case "forge-fml1": return "Forge FML1 (1.7-1.12.2)";
                case "forge-fml2": return "Forge FML2 (1.13-1.17.1)";
                case "forge-fml3": return "Forge FML3 (1.18-1.20.1)";
                case "forge-modern": return "Forge 1.20.2+";
                case "neoforge": return "NeoForge 1.20.2+";
                case "fabric": return "Fabric / Quilt";
                default: return "原版 / 插件 / Fabric";
            }
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("host", host);
            m.put("port", port);
            m.put("protocol", protocol);
            m.put("versionName", versionName);
            m.put("version", version);
            m.put("motd", motd);
            m.put("online", onlinePlayers);
            m.put("max", maxPlayers);
            m.put("latency", latencyMs);
            m.put("loader", loader);
            m.put("loaderName", loaderDisplayName());
            m.put("modCount", mods.size());
            m.put("truncatedMods", truncatedMods);
            List<Map<String, Object>> ml = new ArrayList<>();
            for (ModInfo mod : mods) {
                Map<String, Object> mm = new LinkedHashMap<>();
                mm.put("modid", mod.modId);
                mm.put("version", mod.version);
                ml.add(mm);
            }
            m.put("mods", ml);
            List<Map<String, Object>> sl = new ArrayList<>();
            for (SamplePlayer sp : samplePlayers) {
                Map<String, Object> sm = new LinkedHashMap<>();
                sm.put("name", sp.name);
                sm.put("id", sp.id);
                sl.add(sm);
            }
            m.put("samplePlayers", sl);
            return m;
        }
    }

    public static PingResult ping(String host, int port, int timeoutMs, ProtocolMap protocolMap) throws Exception {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();

            // 1) Handshake (nextState = 1: Status)
            byte[] hs = new Buf.Writer()
                    .varint(0x00)
                    .varint(763)
                    .string(host)
                    .ushort(port)
                    .varint(1)
                    .build();
            writePacket(out, hs);

            // 2) Status Request (0x00)
            writePacket(out, new byte[]{0x00});
            out.flush();

            // 3) Status Response
            byte[] resp = readPacket(in);
            Buf.Reader r = new Buf.Reader(resp);
            int pktId = r.varint();
            if (pktId != 0x00) throw new IllegalStateException("Unexpected status packet: " + pktId);
            String jsonStr = r.string();

            // 4) Ping / Pong 测延迟
            long t0 = System.currentTimeMillis();
            int latency = 0;
            try {
                byte[] pingPkt = new Buf.Writer().varint(0x01).writeLong(t0).build();
                writePacket(out, pingPkt);
                out.flush();
                readPacket(in);
                latency = (int) Math.max(0, System.currentTimeMillis() - t0);
            } catch (Exception ignored) {
                latency = (int) Math.max(0, System.currentTimeMillis() - t0);
            }

            PingResult res = analyze(jsonStr, protocolMap);
            res.host = host;
            res.port = port;
            res.latencyMs = latency;
            return res;
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private static void writePacket(OutputStream out, byte[] data) throws Exception {
        byte[] len = new Buf.Writer().varint(data.length).build();
        out.write(len);
        out.write(data);
    }

    private static byte[] readPacket(InputStream in) throws Exception {
        int len = Buf.readVarInt(in);
        if (len <= 0 || len > 4 * 1024 * 1024) throw new IllegalStateException("Invalid packet length: " + len);
        return Buf.readFully(in, len);
    }

    @SuppressWarnings("unchecked")
    public static PingResult analyze(String jsonStr, ProtocolMap protocolMap) {
        Map<String, Object> root = Json.parseObject(jsonStr);
        PingResult info = new PingResult();

        Map<String, Object> ver = Json.obj(root, "version");
        if (ver != null) {
            info.versionName = Json.str(ver, "name", "");
            info.protocol = Json.num(ver, "protocol", -1);
        }
        if (protocolMap != null && info.protocol > 0) {
            ProtocolMap.Spec spec = protocolMap.byProtocol(info.protocol);
            if (spec != null) info.version = spec.version;
        }

        info.motd = Buf.chatToText(root.get("description")).replaceAll("\\s+", " ").trim();

        Map<String, Object> players = Json.obj(root, "players");
        if (players != null) {
            info.onlinePlayers = Json.num(players, "online", 0);
            info.maxPlayers = Json.num(players, "max", 0);
            List<Object> sample = Json.arr(players, "sample");
            if (sample != null) {
                for (Object item : sample) {
                    if (item instanceof Map) {
                        Map<String, Object> pm = (Map<String, Object>) item;
                        String n = Buf.chatToText(pm.get("name"));
                        if (!n.isEmpty()) info.samplePlayers.add(new SamplePlayer(n, Json.str(pm, "id", "")));
                    }
                }
            }
        }

        // 识别模组加载器与 Mod 列表
        Map<String, Object> modinfo = Json.obj(root, "modinfo");
        Map<String, Object> forgeData = Json.obj(root, "forgeData");
        if (modinfo != null && ("FML".equals(Json.str(modinfo, "type", "")) || modinfo.containsKey("modList"))) {
            info.loader = "forge-fml1";
            List<Object> list = Json.arr(modinfo, "modList");
            if (list != null) {
                for (Object item : list) {
                    if (item instanceof Map) {
                        Map<String, Object> mm = (Map<String, Object>) item;
                        info.mods.add(new ModInfo(Json.str(mm, "modid", ""), Json.str(mm, "version", "")));
                    }
                }
            }
        } else if (forgeData != null) {
            int net = Json.num(forgeData, "fmlNetworkVersion", 2);
            info.loader = (net == 2) ? "forge-fml2" : (net == 3) ? "forge-fml3" : "forge-modern";
            info.truncatedMods = Json.bool(forgeData, "truncated", false);
            String dStr = Json.str(forgeData, "d", null);
            if (dStr != null && !dStr.isEmpty()) {
                try {
                    decodeForgeD(dStr, info);
                } catch (Exception ignored) {}
            } else {
                List<Object> mods = Json.arr(forgeData, "mods");
                if (mods != null) {
                    for (Object item : mods) {
                        if (item instanceof Map) {
                            Map<String, Object> mm = (Map<String, Object>) item;
                            String id = Json.str(mm, "modId", Json.str(mm, "modid", ""));
                            String mv = Json.str(mm, "modmarker", Json.str(mm, "version", ""));
                            if (!id.isEmpty()) info.mods.add(new ModInfo(id, mv));
                        }
                    }
                }
            }
        } else if (Json.bool(root, "isModded", false)) {
            info.loader = "neoforge";
        } else if (info.versionName.toLowerCase().contains("fabric") || info.versionName.toLowerCase().contains("quilt")) {
            info.loader = "fabric";
        }
        return info;
    }

    /** 解码 Forge 1.18+ 压缩后的 forgeData.d UTF-16 字符串 */
    private static void decodeForgeD(String s, PingResult info) {
        if (s.length() < 2) return;
        int size = s.charAt(0) | (s.charAt(1) << 15);
        byte[] bytes = new byte[size];
        int out = 0, idx = 2, buf = 0, bits = 0;
        while (out < size) {
            while (bits >= 8 && out < size) {
                bytes[out++] = (byte) (buf & 0xFF);
                buf >>>= 8;
                bits -= 8;
            }
            if (out >= size || idx >= s.length()) break;
            buf |= (s.charAt(idx++) & 0x7FFF) << bits;
            bits += 15;
        }
        Buf.Reader r = new Buf.Reader(bytes);
        info.truncatedMods = info.truncatedMods || r.bool();
        int modCount = r.ushort();
        for (int i = 0; i < modCount; i++) {
            int flag = r.varint();
            int channelCount = flag >>> 1;
            boolean ignoreServerOnly = (flag & 1) != 0;
            String modId = r.string();
            String modVer = ignoreServerOnly ? "IGNORESERVERONLY" : r.string();
            for (int j = 0; j < channelCount; j++) {
                r.string();
                r.string();
                r.bool();
            }
            info.mods.add(new ModInfo(modId, modVer));
        }
    }
}
