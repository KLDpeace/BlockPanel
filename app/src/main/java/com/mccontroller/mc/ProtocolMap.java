package com.mccontroller.mc;

import java.util.HashMap;
import java.util.Map;

/**
 * 加载 assets/protocol_map.json，提供 1.7.10 ~ 1.21.11 全版本精确数据包 ID 与特性查询。
 */
public final class ProtocolMap {

    public static final class Spec {
        public final String version;
        public final int protocol;
        public final boolean hasConfig;
        public final boolean chatNbt;
        public final boolean bitfieldPlayerInfo;
        public final boolean teleportConfirm;
        public final boolean playerLoaded;
        public final boolean keepAliveLong;
        public final boolean posTeleportFirst;
        public final int loginStartMode;
        public final int chatCmdMode;
        public final int chatMsgMode;
        public final boolean plrChatGlobalIndex;
        public final int settingsCount;

        public final Map<String, Integer> cfgS;
        public final Map<String, Integer> cfgC;
        public final Map<String, Integer> playS;
        public final Map<String, Integer> playC;

        Spec(Map<String, Object> m) {
            this.version = Json.str(m, "version", "1.20.1");
            this.protocol = Json.num(m, "protocol", 763);
            Map<String, Object> f = Json.obj(m, "features");
            this.hasConfig = Json.bool(f, "hasConfig", false);
            this.chatNbt = Json.bool(f, "chatNbt", false);
            this.bitfieldPlayerInfo = Json.bool(f, "bitfieldPlayerInfo", false);
            this.teleportConfirm = Json.bool(f, "teleportConfirm", true);
            this.playerLoaded = Json.bool(f, "playerLoaded", false);
            this.keepAliveLong = Json.bool(f, "keepAliveLong", true);
            this.posTeleportFirst = Json.bool(f, "posTeleportFirst", false);
            this.loginStartMode = Json.num(f, "loginStartMode", 0);
            this.chatCmdMode = Json.num(f, "chatCmdMode", 0);
            this.chatMsgMode = Json.num(f, "chatMsgMode", 0);
            this.plrChatGlobalIndex = Json.bool(f, "plrChatGlobalIndex", false);
            this.settingsCount = Json.num(f, "settingsCount", 6);
            this.cfgS = toIntMap(Json.obj(m, "cfgS"));
            this.cfgC = toIntMap(Json.obj(m, "cfgC"));
            this.playS = toIntMap(Json.obj(m, "playS"));
            this.playC = toIntMap(Json.obj(m, "playC"));
        }

        private static Map<String, Integer> toIntMap(Map<String, Object> src) {
            Map<String, Integer> out = new HashMap<>();
            if (src != null) {
                for (Map.Entry<String, Object> e : src.entrySet()) {
                    if (e.getValue() instanceof Number) out.put(e.getKey(), ((Number) e.getValue()).intValue());
                }
            }
            return out;
        }

        public int id(Map<String, Integer> map, String name) {
            Integer v = map.get(name);
            return v == null ? -1 : v;
        }
    }

    private final Map<Integer, Spec> byProto = new HashMap<>();
    private final Map<String, Spec> byVersion = new HashMap<>();

    public ProtocolMap(String jsonText) {
        Map<String, Object> root = Json.parseObject(jsonText);
        Map<String, Object> protocols = Json.obj(root, "protocols");
        if (protocols != null) {
            for (Object val : protocols.values()) {
                if (val instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Spec spec = new Spec((Map<String, Object>) val);
                    byProto.put(spec.protocol, spec);
                    byVersion.put(spec.version, spec);
                }
            }
        }
    }

    public Spec byProtocol(int proto) {
        Spec exact = byProto.get(proto);
        if (exact != null) return exact;
        // 找不到精确协议号时，回退到最接近且不高于它的协议
        Spec best = null;
        int bestDiff = Integer.MAX_VALUE;
        for (Spec s : byProto.values()) {
            int diff = Math.abs(s.protocol - proto);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = s;
            }
        }
        return best;
    }

    public Spec byVersion(String version) {
        if (version == null || version.trim().isEmpty() || "auto".equalsIgnoreCase(version.trim())) return null;
        String v = version.trim();
        Spec s = byVersion.get(v);
        if (s != null) return s;
        // 尝试按前缀匹配（如 "1.20" -> "1.20.1"）
        for (Spec cand : byVersion.values()) {
            if (cand.version.startsWith(v)) return cand;
        }
        return null;
    }
}
