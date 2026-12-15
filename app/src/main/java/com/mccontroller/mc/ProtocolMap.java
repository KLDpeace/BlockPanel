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
        public final int chunkFmt;
        public final boolean entityTeleportV2;
        public final int[] blockRanges; // 拍平的 [minState, maxState, cat, ...]（1.13+）
        public final Map<Integer, Integer> mobs;
        public final Map<Integer, ItemMeta> items;

        public static final class ItemMeta {
            public final int id;
            public final int icon;
            public final String name;
            public final int cat;
            ItemMeta(int id, int icon, String name, int cat) { this.id = id; this.icon = icon; this.name = name; this.cat = cat; }
        }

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
            this.chunkFmt = Json.num(f, "chunkFmt", 1);
            this.entityTeleportV2 = Json.bool(f, "entityTeleportV2", false);
            this.blockRanges = toIntArray(m.get("b"));
            this.mobs = toMobMap(Json.obj(m, "mobs"));
            this.items = toItemMap(Json.obj(m, "items"));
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

        private static Map<Integer, Integer> toMobMap(Map<String, Object> src) {
            Map<Integer, Integer> out = new HashMap<>();
            if (src != null) {
                for (Map.Entry<String, Object> e : src.entrySet()) {
                    try {
                        if (e.getValue() instanceof Number) out.put(Integer.parseInt(e.getKey()), ((Number) e.getValue()).intValue());
                    } catch (NumberFormatException ignored) {}
                }
            }
            return out;
        }

        private static Map<Integer, ItemMeta> toItemMap(Map<String, Object> src) {
            Map<Integer, ItemMeta> out = new HashMap<>();
            if (src != null) {
                for (Map.Entry<String, Object> e : src.entrySet()) {
                    try {
                        if (e.getValue() instanceof java.util.List) {
                            java.util.List<?> arr = (java.util.List<?>) e.getValue();
                            int id = Integer.parseInt(e.getKey());
                            int icon = arr.size() > 0 && arr.get(0) instanceof Number ? ((Number) arr.get(0)).intValue() : 22;
                            String name = arr.size() > 1 && arr.get(1) != null ? String.valueOf(arr.get(1)) : "";
                            int cat = arr.size() > 2 && arr.get(2) instanceof Number ? ((Number) arr.get(2)).intValue() : 4;
                            out.put(id, new ItemMeta(id, icon, name, cat));
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
            return out;
        }

        public int classifyMob(int typeId) {
            Integer k = mobs.get(typeId);
            return k != null ? k : 0;
        }

        public ItemMeta resolveItem(int itemId) {
            return items.get(itemId);
        }

        public int id(Map<String, Integer> map, String name) {
            Integer v = map.get(name);
            return v == null ? -1 : v;
        }

        private static int[] toIntArray(Object obj) {
            if (!(obj instanceof java.util.List)) return new int[0];
            java.util.List<?> list = (java.util.List<?>) obj;
            int[] out = new int[list.size()];
            for (int i = 0; i < list.size(); i++) {
                Object v = list.get(i);
                out[i] = (v instanceof Number) ? ((Number) v).intValue() : 0;
            }
            return out;
        }

        /**
         * 将方块 stateId 分类为 0..22 常见方块类别（0=空气/透明植物，22=其它实心/模组默认石灰色）。
         */
        public byte classifyState(int stateId) {
            if (stateId <= 0) return 0;
            if (protocol <= 340) {
                return classifyLegacyBlockId(stateId >>> 4);
            }
            // 1.13+ 二分查找 [min, max, cat] 区间表
            int n = blockRanges.length / 3;
            int lo = 0, hi = n - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int base = mid * 3;
                int min = blockRanges[base];
                int max = blockRanges[base + 1];
                if (stateId < min) hi = mid - 1;
                else if (stateId > max) lo = mid + 1;
                else return (byte) blockRanges[base + 2];
            }
            return 22;
        }

        private static byte classifyLegacyBlockId(int id) {
            switch (id) {
                case 0: case 6: case 27: case 28: case 31: case 32: case 37: case 38:
                case 39: case 40: case 50: case 51: case 55: case 59: case 63: case 65:
                case 66: case 68: case 69: case 70: case 72: case 75: case 76: case 77:
                case 78: case 83: case 93: case 94: case 104: case 105: case 106: case 111:
                case 115: case 131: case 132: case 141: case 142: case 143: case 147: case 148:
                case 149: case 150: case 157: case 166: case 171: case 175: case 176: case 177:
                case 207:
                    return 0; // 空气/花草/火把/铁轨等非遮挡物
                case 2: case 110: return 1; // 草方块 / 菌丝
                case 3: case 60: case 208: return 2; // 泥土 / 耕地 / 草径
                case 1: case 43: case 44: case 67: case 97: case 109: case 139: return 3; // 石头
                case 4: return 28; // 圆石
                case 48: return 33; // 苔石
                case 98: return 32; // 石砖
                case 33: case 34: case 36: return 29; // 活塞
                case 29: return 30; // 粘性活塞
                case 46: return 31; // TNT
                case 7: case 173: return 4; // 基岩/煤炭块
                case 8: case 9: return 5; // 水
                case 10: case 11: return 6; // 岩浆
                case 12: case 24: case 128: case 179: case 180: case 181: case 182: return 7; // 沙子/砂岩
                case 13: return 8; // 沙砾
                case 82: return 39; // 粘土
                case 81: return 41; // 仙人掌
                case 17: case 162: return 9; // 原木
                case 18: case 161: return 10; // 树叶
                case 5: case 53: case 85: case 107: case 125: case 126: case 134: case 135:
                case 136: case 163: case 164: case 183: case 184: case 185: case 186:
                case 187: case 188: case 189: case 190: case 191: case 192: case 64: case 96:
                    return 11; // 木板/楼梯/栅栏/门
                case 45: case 108: case 159: case 172: return 12; // 砖块/陶瓦
                case 20: case 95: case 102: case 160: return 13; // 玻璃
                case 16: return 21; // 煤矿
                case 15: return 14; // 铁矿
                case 14: return 23; // 金矿
                case 56: return 24; // 钻石矿
                case 21: case 73: case 74: case 129: case 153: return 25; // 其它矿石
                case 57: case 133: case 22: return 42; // 钻石/绿宝石/青金石块
                case 41: case 89: case 19: return 43; // 金块/荧石/海绵
                case 42: case 155: case 145: return 44; // 铁块/石英块/铁砧
                case 49: return 15; // 黑曜石
                case 112: case 113: case 114: case 215: return 45; // 下界砖
                case 79: case 174: return 38; // 冰/浮冰
                case 80: return 16; // 雪块
                case 35: case 251: case 252: return 17; // 羊毛/混凝土
                case 87: case 88: case 213: case 152: return 18; // 下界岩/灵魂沙/红石块
                case 121: case 206: return 19; // 末地石
                case 54: case 130: case 146: return 20; // 箱子
                case 61: case 62: case 23: case 158: return 26; // 熔炉/发射器/投掷器
                case 47: case 58: case 116: case 25: case 84: return 27; // 书架/工作台/附魔台
                default: return 22; // 其它常见/模组实心方块
            }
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
