package com.mccontroller.mc;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MC 协议二进制读写、1.20.3+ 匿名 NBT 聊天组件解析与文本格式化工具。
 */
public final class Buf {

    // ---------- VarInt 流读取 ----------
    public static int readVarInt(InputStream in) throws IOException {
        int num = 0, shift = 0;
        while (true) {
            int b = in.read();
            if (b == -1) throw new EOFException("Stream closed while reading VarInt");
            num |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return num;
            shift += 7;
            if (shift > 35) throw new IOException("VarInt too big");
        }
    }

    public static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException("Unexpected EOF (" + off + "/" + len + ")");
            off += n;
        }
        return buf;
    }

    // ---------- 字节数组读取器 ----------
    public static final class Reader {
        private final byte[] buf;
        private int off;

        public Reader(byte[] buf) { this(buf, 0); }
        public Reader(byte[] buf, int off) { this.buf = buf; this.off = off; }

        public int remaining() { return buf.length - off; }
        public int offset() { return off; }

        public int ubyte() {
            if (off >= buf.length) throw new IndexOutOfBoundsException("EOF");
            return buf[off++] & 0xFF;
        }
        public byte sbyte() { return (byte) ubyte(); }
        public boolean bool() { return ubyte() != 0; }

        public int ushort() {
            return (ubyte() << 8) | ubyte();
        }
        public short sshort() {
            return (short) ushort();
        }
        public int readInt() {
            return (ubyte() << 24) | (ubyte() << 16) | (ubyte() << 8) | ubyte();
        }
        public long readLong() {
            long hi = readInt() & 0xFFFFFFFFL;
            long lo = readInt() & 0xFFFFFFFFL;
            return (hi << 32) | lo;
        }
        public float readFloat() { return Float.intBitsToFloat(readInt()); }
        public double readDouble() { return Double.longBitsToDouble(readLong()); }

        public int varint() {
            int num = 0, shift = 0;
            while (true) {
                int b = ubyte();
                num |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return num;
                shift += 7;
                if (shift > 35) throw new IllegalStateException("VarInt too long");
            }
        }

        public String string() {
            int len = varint();
            if (len < 0 || len > remaining()) throw new IllegalStateException("Invalid string length: " + len);
            String s = new String(buf, off, len, StandardCharsets.UTF_8);
            off += len;
            return s;
        }

        public UUID uuid() {
            return new UUID(readLong(), readLong());
        }

        public byte[] bytes(int n) {
            if (n < 0 || n > remaining()) throw new IllegalStateException("Invalid bytes length: " + n);
            byte[] out = new byte[n];
            System.arraycopy(buf, off, out, 0, n);
            off += n;
            return out;
        }

        public byte[] rest() { return bytes(remaining()); }

        public void skip(int n) {
            if (n < 0 || n > remaining()) throw new IllegalStateException("Skip out of bounds: " + n);
            off += n;
        }

        /** 读取 MC 1.20.3+ 匿名 NBT 聊天组件（支持 Tag_String 或 Tag_Compound） */
        public Object readAnonymousNbt() {
            int type = ubyte();
            if (type == 0) return null;
            return readNbtPayload(type);
        }

        /** 跳过标准命名 NBT（1.14 ~ 1.20.1 区块 heightmaps） */
        public void skipNamedNbt() {
            int type = ubyte();
            if (type == 0) return;
            int nameLen = ushort();
            skip(nameLen);
            readNbtPayload(type);
        }

        private Object readNbtPayload(int type) {
            switch (type) {
                case 1: return sbyte();
                case 2: return sshort();
                case 3: return readInt();
                case 4: return readLong();
                case 5: return readFloat();
                case 6: return readDouble();
                case 7: { int n = readInt(); skip(n); return null; }
                case 8: { int n = ushort(); byte[] b = bytes(n); return new String(b, StandardCharsets.UTF_8); }
                case 9: {
                    int elemType = ubyte();
                    int n = readInt();
                    List<Object> list = new ArrayList<>(Math.max(0, Math.min(n, 64)));
                    for (int i = 0; i < n; i++) list.add(readNbtPayload(elemType));
                    return list;
                }
                case 10: {
                    Map<String, Object> map = new LinkedHashMap<>();
                    while (true) {
                        int tag = ubyte();
                        if (tag == 0) break;
                        int nameLen = ushort();
                        String name = new String(bytes(nameLen), StandardCharsets.UTF_8);
                        map.put(name, readNbtPayload(tag));
                    }
                    return map;
                }
                case 11: { int n = readInt(); skip(n * 4); return null; }
                case 12: { int n = readInt(); skip(n * 8); return null; }
                default: throw new IllegalStateException("Unknown NBT tag: " + type);
            }
        }
    }

    // ---------- 字节数组写入器 ----------
    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        public Writer ubyte(int v) { out.write(v & 0xFF); return this; }
        public Writer bool(boolean v) { out.write(v ? 1 : 0); return this; }
        public Writer ushort(int v) { out.write((v >>> 8) & 0xFF); out.write(v & 0xFF); return this; }
        public Writer writeInt(int v) {
            out.write((v >>> 24) & 0xFF);
            out.write((v >>> 16) & 0xFF);
            out.write((v >>> 8) & 0xFF);
            out.write(v & 0xFF);
            return this;
        }
        public Writer writeLong(long v) {
            writeInt((int) (v >>> 32));
            writeInt((int) v);
            return this;
        }
        public Writer writeFloat(float v) { return writeInt(Float.floatToIntBits(v)); }
        public Writer writeDouble(double v) { return writeLong(Double.doubleToLongBits(v)); }

        public Writer varint(int v) {
            int val = v;
            while (true) {
                if ((val & ~0x7F) == 0) { out.write(val); return this; }
                out.write((val & 0x7F) | 0x80);
                val >>>= 7;
            }
        }

        public Writer string(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            varint(b.length);
            out.write(b, 0, b.length);
            return this;
        }

        public Writer uuid(UUID u) {
            writeLong(u.getMostSignificantBits());
            writeLong(u.getLeastSignificantBits());
            return this;
        }

        public Writer bytes(byte[] b) {
            if (b != null && b.length > 0) out.write(b, 0, b.length);
            return this;
        }

        public byte[] build() { return out.toByteArray(); }
    }

    // ---------- 常用 MC 翻译键（让终端回执清晰可读） ----------
    private static final Map<String, String> TRANSLATIONS = new HashMap<>();
    static {
        TRANSLATIONS.put("chat.type.text", "<%s> %s");
        TRANSLATIONS.put("chat.type.announcement", "[%s] %s");
        TRANSLATIONS.put("chat.type.emote", "* %s %s");
        TRANSLATIONS.put("chat.type.admin", "[%s: %s]");
        TRANSLATIONS.put("commands.message.display.incoming", "%s 悄悄对你说: %s");
        TRANSLATIONS.put("commands.message.display.outgoing", "你悄悄对 %s 说: %s");
        TRANSLATIONS.put("multiplayer.player.joined", "%s 加入了游戏");
        TRANSLATIONS.put("multiplayer.player.left", "%s 退出了游戏");
        TRANSLATIONS.put("commands.op.success", "已将 %s 设为服务器管理员 (OP)");
        TRANSLATIONS.put("commands.op.failed", "无法将 %s 设为管理员 (可能已是 OP 或未找到玩家)");
        TRANSLATIONS.put("commands.deop.success", "已取消 %s 的管理员权限");
        TRANSLATIONS.put("commands.deop.failed", "无法取消 %s 的管理员权限");
        TRANSLATIONS.put("commands.gamemode.success.self", "已将自身游戏模式设为 %s");
        TRANSLATIONS.put("commands.gamemode.success.other", "已将 %s 的游戏模式设为 %s");
        TRANSLATIONS.put("gameMode.survival", "生存模式");
        TRANSLATIONS.put("gameMode.creative", "创造模式");
        TRANSLATIONS.put("gameMode.adventure", "冒险模式");
        TRANSLATIONS.put("gameMode.spectator", "旁观模式");
        TRANSLATIONS.put("commands.time.set", "已将时间设为 %s");
        TRANSLATIONS.put("commands.weather.set.clear", "天气已设为晴朗");
        TRANSLATIONS.put("commands.weather.set.rain", "天气已设为下雨");
        TRANSLATIONS.put("commands.weather.set.thunder", "天气已设为雷暴");
        TRANSLATIONS.put("commands.weather.clear", "天气已设为晴朗");
        TRANSLATIONS.put("commands.weather.rain", "天气已设为下雨");
        TRANSLATIONS.put("commands.weather.thunder", "天气已设为雷暴");
        TRANSLATIONS.put("commands.save.saving", "正在保存世界...");
        TRANSLATIONS.put("commands.save.success", "世界已保存");
        TRANSLATIONS.put("commands.save.failed", "保存失败: %s");
        TRANSLATIONS.put("commands.list.players", "当前在线 %s/%s 名玩家: %s");
        TRANSLATIONS.put("commands.kick.success", "已踢出 %s: %s");
        TRANSLATIONS.put("commands.ban.success", "已封禁 %s: %s");
        TRANSLATIONS.put("commands.difficulty.success", "难度已设为 %s");
        TRANSLATIONS.put("commands.whitelist.enabled", "白名单已开启");
        TRANSLATIONS.put("commands.whitelist.disabled", "白名单已关闭");
        TRANSLATIONS.put("commands.whitelist.reloaded", "白名单已重载");
        TRANSLATIONS.put("commands.teleport.success.entity.single", "已将 %s 传送至 %s");
        TRANSLATIONS.put("commands.tp.success", "已将 %s 传送至 %s");
        TRANSLATIONS.put("commands.give.success.single", "已给予 %s 个 %s 给 %s");
        TRANSLATIONS.put("commands.generic.permission", "你没有权限执行该命令");
        TRANSLATIONS.put("commands.generic.notFound", "未知命令");
        TRANSLATIONS.put("command.unknown.command", "未知或不完整的命令");
    }

    private static final Pattern FMT_PAT = Pattern.compile("%(?:(\\d+)\\$)?([s%])");

    /** 将 MC 聊天 JSON 字符串 / Map / NBT 对象转为纯文本 */
    public static String chatToText(Object msg) {
        if (msg == null) return "";
        if (msg instanceof String) {
            String s = ((String) msg).trim();
            if ((s.startsWith("{") && s.endsWith("}")) || (s.startsWith("[") && s.endsWith("]")) || (s.startsWith("\"") && s.endsWith("\""))) {
                try {
                    return chatToText(Json.parse(s));
                } catch (Exception ignored) {}
            }
            return stripColor((String) msg);
        }
        if (msg instanceof List) {
            StringBuilder sb = new StringBuilder();
            for (Object o : (List<?>) msg) sb.append(chatToText(o));
            return sb.toString();
        }
        if (msg instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) msg;
            StringBuilder sb = new StringBuilder();
            if (m.containsKey("text")) sb.append(chatToText(m.get("text")));
            else if (m.containsKey("")) sb.append(chatToText(m.get("")));

            Object trObj = m.get("translate");
            if (trObj != null) {
                String key = String.valueOf(trObj);
                List<String> args = new ArrayList<>();
                Object with = m.get("with");
                if (with instanceof List) {
                    for (Object a : (List<?>) with) args.add(chatToText(a));
                }
                String tpl = TRANSLATIONS.get(key);
                if (tpl == null && m.get("fallback") != null) tpl = String.valueOf(m.get("fallback"));
                if (tpl != null) {
                    sb.append(formatTranslation(tpl, args));
                } else if (!args.isEmpty()) {
                    sb.append(key).append(" (").append(joinStrings(", ", args)).append(")");
                } else {
                    sb.append(key);
                }
            }
            Object extra = m.get("extra");
            if (extra instanceof List) {
                for (Object e : (List<?>) extra) sb.append(chatToText(e));
            }
            return stripColor(sb.toString());
        }
        return stripColor(String.valueOf(msg));
    }

    private static String formatTranslation(String tpl, List<String> args) {
        Matcher m = FMT_PAT.matcher(tpl);
        StringBuffer sb = new StringBuffer();
        int autoIdx = 0;
        while (m.find()) {
            String type = m.group(2);
            if ("%".equals(type)) {
                m.appendReplacement(sb, "%");
            } else {
                int idx = m.group(1) != null ? Integer.parseInt(m.group(1)) - 1 : autoIdx++;
                String rep = (idx >= 0 && idx < args.size()) ? args.get(idx) : "";
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static String stripColor(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' && i + 1 < s.length()) { i++; continue; }
            sb.append(c);
        }
        return sb.toString();
    }

    public static UUID offlineUuid(String username) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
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
}
