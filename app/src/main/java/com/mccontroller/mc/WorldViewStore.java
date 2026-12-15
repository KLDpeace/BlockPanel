package com.mccontroller.mc;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 轻量级 4 区块 3D 玩家视角世界缓存与网格裁剪器（纯 Java 零依赖）：
 * - 仅缓存最近 16 个区块的 1 字节常见方块类别（0..22），渲染时严格只取目标玩家周围最近的 4 个区块；
 * - 追踪目标玩家与周围实体的精确坐标 (x, y, z) 及视角朝向 (yaw, pitch)；
 * - 在 Java 端完成相邻面剔除，输出紧凑 Base64 面数据给移动端 WebGL 渲染。
 */
public final class WorldViewStore {

    public static final int DEFAULT_RENDER_CHUNKS = 4;
    private static final int MAX_CACHED_CHUNKS = 169;
    private static final int MAX_FACES_CAP = 120000;

    public static final class ChunkCol {
        public final int cx;
        public final int cz;
        public final int minSectionY; // 1.18+ 主世界为 -4 (Y=-64)，其余为 0 (Y=0)
        public final int sectionCount;
        public final byte[][] sections; // [secIdx][4096], y*256 + z*16 + x

        ChunkCol(int cx, int cz, int minSectionY, int sectionCount) {
            this.cx = cx;
            this.cz = cz;
            this.minSectionY = minSectionY;
            this.sectionCount = sectionCount;
            this.sections = new byte[sectionCount][];
        }

        byte getBlock(int lx, int worldY, int lz) {
            int sy = (worldY >> 4) - minSectionY;
            if (sy < 0 || sy >= sectionCount) return 0;
            byte[] sec = sections[sy];
            if (sec == null) return 0;
            return sec[((worldY & 15) << 8) | ((lz & 15) << 4) | (lx & 15)];
        }

        void setBlock(int lx, int worldY, int lz, byte cat) {
            int sy = (worldY >> 4) - minSectionY;
            if (sy < 0 || sy >= sectionCount) return;
            byte[] sec = sections[sy];
            if (sec == null) {
                if (cat == 0) return;
                sec = new byte[4096];
                sections[sy] = sec;
            }
            sec[((worldY & 15) << 8) | ((lz & 15) << 4) | (lx & 15)] = cat;
        }
    }

    public static final class TrackedEntity {
        public final int entityId;
        public final String uuid;
        public final int mobKind; // 0=玩家, 1..12=常见生物, 13=掉落物
        public volatile String username;
        public volatile double x, y, z;
        public volatile float yaw, pitch;

        TrackedEntity(int entityId, String uuid, int mobKind, String username, double x, double y, double z, float yaw, float pitch) {
            this.entityId = entityId;
            this.uuid = uuid;
            this.mobKind = mobKind;
            this.username = username;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    private final Object chunkLock = new Object();
    private final LinkedHashMap<Long, ChunkCol> chunks = new LinkedHashMap<>(32, 0.75f, true);
    private final ConcurrentHashMap<Integer, TrackedEntity> entities = new ConcurrentHashMap<>();

    private volatile double selfX = 0, selfY = 64, selfZ = 0;
    private volatile float selfYaw = 0, selfPitch = 0;
    private volatile int cameraEntityId = -1;
    private volatile int selfEntityId = -1;
    private volatile long meshVersion = 1;
    private volatile String lastTargetName = "";
    private volatile double lastTargetX = 0, lastTargetY = 64, lastTargetZ = 0;
    private volatile float lastTargetYaw = 0, lastTargetPitch = 0;
    private volatile boolean hasLastTarget = false;

    private static long chunkKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    public void clearAll() {
        synchronized (chunkLock) {
            chunks.clear();
            meshVersion++;
        }
        entities.clear();
        cameraEntityId = -1;
        hasLastTarget = false;
        lastTargetName = "";
    }

    public void resetTargetCache() {
        hasLastTarget = false;
        lastTargetName = "";
    }

    /**
     * 检查控制器自身与目标玩家的距离：
     * 若目标实体已超出视距被卸载，或水平距离超过 thresholdBlocks，返回 true 触发自动跟进传送。
     */
    public boolean needsFollowTeleport(String targetUsername, double thresholdBlocks) {
        if (targetUsername == null || targetUsername.isEmpty()) return false;
        TrackedEntity target = null;
        for (TrackedEntity e : entities.values()) {
            if (targetUsername.equalsIgnoreCase(e.username)) {
                target = e;
                break;
            }
        }
        if (target == null) return true;
        double dx = target.x - selfX;
        double dz = target.z - selfZ;
        return (dx * dx + dz * dz) > (thresholdBlocks * thresholdBlocks);
    }

    public void clearChunks() {
        synchronized (chunkLock) {
            chunks.clear();
            meshVersion++;
        }
    }

    public void setSelfEntityId(int eid) {
        this.selfEntityId = eid;
    }

    public void setCameraEntityId(int eid) {
        this.cameraEntityId = eid;
    }

    public void updateSelfPos(double x, double y, double z, float yaw, float pitch) {
        this.selfX = x;
        this.selfY = y;
        this.selfZ = z;
        this.selfYaw = yaw;
        this.selfPitch = pitch;
    }

    public double getSelfX() { return selfX; }
    public double getSelfY() { return selfY; }
    public double getSelfZ() { return selfZ; }
    public float getSelfYaw() { return selfYaw; }
    public float getSelfPitch() { return selfPitch; }

    public byte getBlockWorld(int wx, int wy, int wz) {
        synchronized (chunkLock) {
            ChunkCol col = chunks.get(chunkKey(wx >> 4, wz >> 4));
            return col != null ? col.getBlock(wx & 15, wy, wz & 15) : 0;
        }
    }

    public boolean isSolidAt(double x, double y, double z) {
        byte b = getBlockWorld((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        return b != 0 && b != 5 && b != 60; // 空气、水、水草/海带不阻挡
    }

    /** 检查玩家 0.6x0.6 脚底碰撞箱四个角是否有实心支撑方块 */
    public boolean isGroundBelow(double x, double y, double z) {
        double py = y - 0.06;
        return isSolidAt(x - 0.29, py, z - 0.29)
                || isSolidAt(x + 0.29, py, z - 0.29)
                || isSolidAt(x - 0.29, py, z + 0.29)
                || isSolidAt(x + 0.29, py, z + 0.29);
    }

    /** 检查玩家身体碰撞箱在 (x, y, z) 是否会撞墙（严格匹配服务端 0.30 半宽 + 0.01 安全余量，防止贴墙回弹闪动） */
    public boolean isBodyBlocked(double x, double y, double z) {
        for (double hy : new double[]{0.2, 1.0, 1.65}) {
            if (isSolidAt(x - 0.31, y + hy, z - 0.31)
                    || isSolidAt(x + 0.31, y + hy, z - 0.31)
                    || isSolidAt(x - 0.31, y + hy, z + 0.31)
                    || isSolidAt(x + 0.31, y + hy, z + 0.31)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 3D 任意方向射线实体检测（基岩版点哪打哪，最大 maxDist 格）：返回命中实体 ID（无则返回 -1）。
     */
    public int raycastEntityRay(double dx, double dy, double dz, double maxDist) {
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return -1;
        dx /= len; dy /= len; dz /= len;
        double ex = selfX, ey = selfY + 1.62, ez = selfZ;

        int bestId = -1;
        double bestT = maxDist;
        for (TrackedEntity e : entities.values()) {
            if (e.entityId == selfEntityId) continue;
            double cx = e.x, cy = e.y + 0.9, cz = e.z;
            double vx = cx - ex, vy = cy - ey, vz = cz - ez;
            double t = vx * dx + vy * dy + vz * dz;
            if (t < 0.2 || t > bestT) continue;
            double px = ex + dx * t - cx;
            double py = ey + dy * t - cy;
            double pz = ez + dz * t - cz;
            if (px * px + pz * pz <= 0.6 * 0.6 && Math.abs(py) <= 1.1) {
                bestT = t;
                bestId = e.entityId;
            }
        }
        return bestId;
    }

    /**
     * 3D 任意方向射线方块检测（基岩版点哪放哪/长按哪挖哪，最大 maxDist 格）：
     * 返回 int[]{bx, by, bz, face}，face 遵循 MC 协议枚举：0=-Y, 1=+Y, 2=-Z, 3=+Z, 4=-X, 5=+X。
     */
    public int[] raycastBlockRay(double dx, double dy, double dz, double maxDist) {
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return null;
        dx /= len; dy /= len; dz /= len;
        double ex = selfX, ey = selfY + 1.62, ez = selfZ;

        int prevX = (int) Math.floor(ex);
        int prevY = (int) Math.floor(ey);
        int prevZ = (int) Math.floor(ez);

        for (double t = 0.1; t <= maxDist; t += 0.06) {
            int bx = (int) Math.floor(ex + dx * t);
            int by = (int) Math.floor(ey + dy * t);
            int bz = (int) Math.floor(ez + dz * t);
            if (bx == prevX && by == prevY && bz == prevZ) continue;
            if (isSolidAt(bx + 0.5, by + 0.5, bz + 0.5)) {
                int face = 1;
                if (prevY > by) face = 1;
                else if (prevY < by) face = 0;
                else if (prevZ < bz) face = 2;
                else if (prevZ > bz) face = 3;
                else if (prevX < bx) face = 4;
                else if (prevX > bx) face = 5;
                return new int[]{bx, by, bz, face};
            }
            prevX = bx;
            prevY = by;
            prevZ = bz;
        }
        return null;
    }

    public int raycastEntity(double maxDist) {
        double yawRad = selfYaw * Math.PI / 180.0;
        double pitchRad = selfPitch * Math.PI / 180.0;
        return raycastEntityRay(-Math.sin(yawRad) * Math.cos(pitchRad), -Math.sin(pitchRad), Math.cos(yawRad) * Math.cos(pitchRad), maxDist);
    }

    public int[] raycastBlock(double maxDist) {
        double yawRad = selfYaw * Math.PI / 180.0;
        double pitchRad = selfPitch * Math.PI / 180.0;
        return raycastBlockRay(-Math.sin(yawRad) * Math.cos(pitchRad), -Math.sin(pitchRad), Math.cos(yawRad) * Math.cos(pitchRad), maxDist);
    }

    public void spawnPlayerEntity(int entityId, String uuid, String username, double x, double y, double z, float yaw, float pitch) {
        entities.put(entityId, new TrackedEntity(entityId, uuid, 0, username, x, y, z, yaw, pitch));
    }

    public void spawnMobEntity(int entityId, int mobKind, double x, double y, double z, float yaw, float pitch) {
        if (mobKind <= 0) return;
        entities.put(entityId, new TrackedEntity(entityId, "", mobKind, "", x, y, z, yaw, pitch));
    }

    public void relMoveEntity(int entityId, double dx, double dy, double dz, boolean hasLook, float yaw, float pitch) {
        TrackedEntity e = entities.get(entityId);
        if (e == null) return;
        e.x += dx;
        e.y += dy;
        e.z += dz;
        if (hasLook) {
            e.yaw = yaw;
            e.pitch = pitch;
        }
    }

    public void lookEntity(int entityId, float yaw, float pitch) {
        TrackedEntity e = entities.get(entityId);
        if (e == null) return;
        e.yaw = yaw;
        e.pitch = pitch;
    }

    public void headYawEntity(int entityId, float headYaw) {
        TrackedEntity e = entities.get(entityId);
        if (e == null) return;
        e.yaw = headYaw;
    }

    public void teleportEntity(int entityId, double x, double y, double z, float yaw, float pitch) {
        TrackedEntity e = entities.get(entityId);
        if (e == null) return;
        e.x = x;
        e.y = y;
        e.z = z;
        e.yaw = yaw;
        e.pitch = pitch;
    }

    public void destroyEntities(int[] ids) {
        if (ids == null) return;
        for (int id : ids) entities.remove(id);
    }

    public void unloadChunk(int cx, int cz) {
        synchronized (chunkLock) {
            if (chunks.remove(chunkKey(cx, cz)) != null) meshVersion++;
        }
    }

    public void updateSingleBlock(int wx, int wy, int wz, byte cat) {
        int cx = wx >> 4;
        int cz = wz >> 4;
        synchronized (chunkLock) {
            ChunkCol col = chunks.get(chunkKey(cx, cz));
            if (col != null) {
                col.setBlock(wx & 15, wy, wz & 15, cat);
                meshVersion++;
            }
        }
    }

    public long getMeshVersion() {
        return meshVersion;
    }

    /**
     * 解码 map_chunk 数据包（支持 1.9~1.12.2 / 1.13~1.17.1 / 1.18~1.21.11）。
     */
    public void handleMapChunk(ProtocolMap.Spec spec, Buf.Reader r) {
        try {
            int cx = r.readInt();
            int cz = r.readInt();
            int fmt = spec.chunkFmt;

            if (fmt == 1) { // 1.9 ~ 1.12.2
                boolean groundUp = r.bool();
                int bitMask = r.varint();
                int dataLen = r.varint();
                if (dataLen <= 0 || dataLen > r.remaining()) return;
                byte[] data = r.bytes(dataLen);
                ChunkCol col = decodeChunk112(spec, cx, cz, groundUp, bitMask, data);
                if (col != null) putChunk(col);
            } else if (fmt == 2) { // 1.13 ~ 1.17.1
                boolean groundUp = spec.protocol < 755 && r.bool();
                int bitMask;
                if (spec.protocol >= 755) { // 1.17 BitSet
                    int len = r.varint();
                    long mask0 = len > 0 ? r.readLong() : 0L;
                    for (int i = 1; i < len; i++) r.readLong();
                    bitMask = (int) mask0;
                } else {
                    bitMask = r.varint();
                }
                if (spec.protocol >= 477) r.skipNamedNbt(); // heightmaps
                if (spec.protocol >= 755) {
                    int bioLen = r.varint();
                    for (int i = 0; i < bioLen; i++) r.varint();
                } else if (spec.protocol >= 573 && groundUp) {
                    if (spec.protocol >= 735) {
                        int bioLen = r.varint();
                        for (int i = 0; i < bioLen; i++) r.varint();
                    } else {
                        r.skip(1024 * 4);
                    }
                }
                int dataLen = r.varint();
                if (dataLen <= 0 || dataLen > r.remaining()) return;
                byte[] data = r.bytes(dataLen);
                ChunkCol col = decodeChunk113To117(spec, cx, cz, bitMask, data);
                if (col != null) putChunk(col);
            } else if (fmt == 3 || fmt == 4 || fmt == 5) { // 1.18 ~ 1.21.11
                if (fmt == 3) {
                    r.skipNamedNbt();
                } else if (fmt == 4) {
                    r.readAnonymousNbt();
                } else {
                    // 1.21.5+ prefixed array of (varint type, long[] values)
                    int hmCnt = r.varint();
                    for (int i = 0; i < hmCnt; i++) {
                        r.varint();
                        int lcnt = r.varint();
                        r.skip(lcnt * 8);
                    }
                }
                int dataLen = r.varint();
                if (dataLen <= 0 || dataLen > r.remaining()) return;
                byte[] data = r.bytes(dataLen);
                ChunkCol col = decodeChunk118Plus(spec, cx, cz, data);
                if (col != null) putChunk(col);
            }
        } catch (Throwable ignored) {
            // 区块格式异常时静默忽略，不影响主控制连接
        }
    }

    private void putChunk(ChunkCol col) {
        synchronized (chunkLock) {
            chunks.put(chunkKey(col.cx, col.cz), col);
            if (chunks.size() > MAX_CACHED_CHUNKS) {
                // 优先淘汰距离当前视角最远的区块，绝不误删玩家脚下与正前方的近处区块
                double refCx = selfX / 16.0;
                double refCz = selfZ / 16.0;
                Long farthestKey = null;
                double maxDist = -1;
                for (Map.Entry<Long, ChunkCol> e : chunks.entrySet()) {
                    ChunkCol c = e.getValue();
                    double d = (c.cx + 0.5 - refCx) * (c.cx + 0.5 - refCx) + (c.cz + 0.5 - refCz) * (c.cz + 0.5 - refCz);
                    if (d > maxDist) {
                        maxDist = d;
                        farthestKey = e.getKey();
                    }
                }
                if (farthestKey != null) chunks.remove(farthestKey);
            }
            meshVersion++;
        }
    }

    private ChunkCol decodeChunk112(ProtocolMap.Spec spec, int cx, int cz, boolean groundUp, int bitMask, byte[] data) {
        ChunkCol col;
        synchronized (chunkLock) {
            ChunkCol existing = !groundUp ? chunks.get(chunkKey(cx, cz)) : null;
            col = existing != null ? existing : new ChunkCol(cx, cz, 0, 16);
        }
        int presentCount = Integer.bitCount(bitMask & 0xFFFF);
        if (presentCount == 0) return col;
        // 估算是否有 skyLight (2048 bytes/section): 正常主世界每个 section 有 blockLight(2048)+skyLight(2048)
        int minBytesWithSky = presentCount * 4096 + (groundUp ? 256 : 0);
        boolean hasSkyLight = data.length >= minBytesWithSky;

        Buf.Reader sr = new Buf.Reader(data);
        for (int sy = 0; sy < 16; sy++) {
            if ((bitMask & (1 << sy)) == 0) continue;
            if (sr.remaining() < 4) break;
            int rawBpb = sr.ubyte();
            int bpb = rawBpb;
            int[] palette = null;
            if (bpb <= 8) {
                if (bpb < 4) bpb = 4;
                int pLen = sr.varint();
                palette = new int[pLen];
                for (int i = 0; i < pLen; i++) palette[i] = sr.varint();
            } else {
                bpb = 13;
            }
            int arrLen = sr.varint();
            long[] longs = new long[arrLen];
            for (int i = 0; i < arrLen; i++) longs[i] = sr.readLong();

            byte[] sec = unpackSpanning(spec, longs, bpb, palette);
            col.sections[sy] = sec;

            int lightSkip = hasSkyLight ? 4096 : 2048;
            if (sr.remaining() >= lightSkip) sr.skip(lightSkip);
            else break;
        }
        return col;
    }

    private ChunkCol decodeChunk113To117(ProtocolMap.Spec spec, int cx, int cz, int bitMask, byte[] data) {
        ChunkCol col = new ChunkCol(cx, cz, 0, 16);
        Buf.Reader sr = new Buf.Reader(data);
        boolean padded = spec.protocol >= 735; // 1.16+ 不跨 long
        for (int sy = 0; sy < 16; sy++) {
            if ((bitMask & (1 << sy)) == 0) continue;
            if (sr.remaining() < 3) break;
            sr.sshort(); // blockCount
            int bpb = sr.ubyte();
            int[] palette = null;
            if (bpb <= 8) {
                if (bpb < 4) bpb = 4;
                int pLen = sr.varint();
                palette = new int[pLen];
                for (int i = 0; i < pLen; i++) palette[i] = sr.varint();
            } else {
                bpb = 14;
            }
            int arrLen = sr.varint();
            long[] longs = new long[arrLen];
            for (int i = 0; i < arrLen; i++) longs[i] = sr.readLong();

            col.sections[sy] = padded ? unpackPadded(spec, longs, bpb, palette) : unpackSpanning(spec, longs, bpb, palette);
        }
        return col;
    }

    private ChunkCol decodeChunk118Plus(ProtocolMap.Spec spec, int cx, int cz, byte[] data) {
        Buf.Reader sr = new Buf.Reader(data);
        List<byte[]> parsedSecs = new ArrayList<>(24);
        boolean omitZeroDataLen = spec.protocol >= 770; // 1.21.5+ single-valued 省略 dataArrayLen

        while (sr.remaining() >= 4 && parsedSecs.size() < 24) {
            sr.sshort(); // blockCount
            // BlockStates PalettedContainer
            int bpb = sr.ubyte();
            byte[] sec;
            if (bpb == 0) {
                int singleState = sr.varint();
                if (!omitZeroDataLen && sr.remaining() > 0) {
                    int arrLen = sr.varint();
                    if (arrLen > 0) sr.skip(arrLen * 8);
                }
                byte cat = spec.classifyState(singleState);
                if (cat == 0) {
                    sec = null;
                } else {
                    sec = new byte[4096];
                    java.util.Arrays.fill(sec, cat);
                }
            } else if (bpb <= 8) {
                int pLen = sr.varint();
                int[] palette = new int[pLen];
                for (int i = 0; i < pLen; i++) palette[i] = sr.varint();
                int arrLen = sr.varint();
                long[] longs = new long[arrLen];
                for (int i = 0; i < arrLen; i++) longs[i] = sr.readLong();
                sec = unpackPadded(spec, longs, bpb, palette);
            } else {
                int arrLen = sr.varint();
                long[] longs = new long[arrLen];
                for (int i = 0; i < arrLen; i++) longs[i] = sr.readLong();
                sec = unpackPadded(spec, longs, bpb, null);
            }
            parsedSecs.add(sec);

            // Biomes PalettedContainer (跳过)
            if (sr.remaining() < 1) break;
            int bioBpb = sr.ubyte();
            if (bioBpb == 0) {
                sr.varint();
                if (!omitZeroDataLen && sr.remaining() > 0) {
                    int arrLen = sr.varint();
                    if (arrLen > 0) sr.skip(arrLen * 8);
                }
            } else if (bioBpb <= 3) {
                int pLen = sr.varint();
                for (int i = 0; i < pLen; i++) sr.varint();
                int arrLen = sr.varint();
                if (arrLen > 0) sr.skip(arrLen * 8);
            } else {
                int arrLen = sr.varint();
                if (arrLen > 0) sr.skip(arrLen * 8);
            }
        }

        int minSecY = parsedSecs.size() >= 20 ? -4 : 0;
        ChunkCol col = new ChunkCol(cx, cz, minSecY, parsedSecs.size());
        for (int i = 0; i < parsedSecs.size(); i++) col.sections[i] = parsedSecs.get(i);
        return col;
    }

    private static byte[] unpackSpanning(ProtocolMap.Spec spec, long[] longs, int bpb, int[] palette) {
        if (longs.length == 0) return null;
        byte[] out = new byte[4096];
        long mask = (1L << bpb) - 1L;
        boolean anySolid = false;
        for (int i = 0; i < 4096; i++) {
            int bitIdx = i * bpb;
            int startLong = bitIdx >>> 6;
            int endLong = ((i + 1) * bpb - 1) >>> 6;
            int startOff = bitIdx & 63;
            if (startLong >= longs.length) break;
            long val;
            if (startLong == endLong || endLong >= longs.length) {
                val = (longs[startLong] >>> startOff) & mask;
            } else {
                val = ((longs[startLong] >>> startOff) | (longs[endLong] << (64 - startOff))) & mask;
            }
            int stateId = (palette != null) ? ((val >= 0 && val < palette.length) ? palette[(int) val] : 0) : (int) val;
            byte cat = spec.classifyState(stateId);
            if (cat != 0) {
                out[i] = cat;
                anySolid = true;
            }
        }
        return anySolid ? out : null;
    }

    private static byte[] unpackPadded(ProtocolMap.Spec spec, long[] longs, int bpb, int[] palette) {
        if (longs.length == 0 || bpb <= 0) return null;
        byte[] out = new byte[4096];
        int perLong = 64 / bpb;
        if (perLong <= 0) return null;
        long mask = (1L << bpb) - 1L;
        boolean anySolid = false;
        for (int i = 0; i < 4096; i++) {
            int li = i / perLong;
            if (li >= longs.length) break;
            int off = (i % perLong) * bpb;
            long val = (longs[li] >>> off) & mask;
            int stateId = (palette != null) ? ((val >= 0 && val < palette.length) ? palette[(int) val] : 0) : (int) val;
            byte cat = spec.classifyState(stateId);
            if (cat != 0) {
                out[i] = cat;
                anySolid = true;
            }
        }
        return anySolid ? out : null;
    }

    private static boolean isTranslucent(byte cat) {
        return cat == 0 || cat == 5 || cat == 13 || cat == 38 || cat == 60; // 空气、水、玻璃、冰、水草
    }

    /** 查询邻居方块：优先查已缓存的全部区块，未加载区块返回 -1（避免在水域区块边界生成巨型蓝墙） */
    private byte getNeighborBlock(Map<Long, ChunkCol> cacheSnap, int wx, int wy, int wz) {
        ChunkCol c = cacheSnap.get(chunkKey(wx >> 4, wz >> 4));
        if (c == null) return -1;
        return c.getBlock(wx & 15, wy, wz & 15);
    }

    /**
     * 构建实时 3D 视角快照：
     * - 按配置的 maxRenderChunks（默认 4，范围 1~16）选取玩家脚下与视线前方的区块；
     * - 当 forceMesh=true 或选区/区块变化时执行相邻面剔除并输出紧凑 Base64 面数据。
     */
    public Map<String, Object> buildPovSnapshot(String targetUsername, long clientMeshVer, boolean forceMesh, int maxRenderChunks) {
        final int targetChunks = Math.max(1, Math.min(32, maxRenderChunks > 0 ? maxRenderChunks : DEFAULT_RENDER_CHUNKS));
        final int dynamicMaxFaces = Math.min(MAX_FACES_CAP, Math.max(18000, targetChunks * 6000));
        // 1) 确定当前摄像机坐标与朝向
        double camX = selfX, camY = selfY, camZ = selfZ;
        float camYaw = selfYaw, camPitch = selfPitch;
        String resolvedName = targetUsername != null ? targetUsername : "";
        TrackedEntity targetEnt = null;

        if (targetUsername != null && !targetUsername.isEmpty()) {
            for (TrackedEntity e : entities.values()) {
                if (targetUsername.equalsIgnoreCase(e.username)) {
                    targetEnt = e;
                    break;
                }
            }
        }
        if (targetEnt == null && cameraEntityId >= 0 && cameraEntityId != selfEntityId) {
            targetEnt = entities.get(cameraEntityId);
        }
        if (targetEnt != null) {
            camX = targetEnt.x;
            camY = targetEnt.y;
            camZ = targetEnt.z;
            camYaw = targetEnt.yaw;
            camPitch = targetEnt.pitch;
            if (targetEnt.username != null && !targetEnt.username.isEmpty()) {
                resolvedName = targetEnt.username;
            }
            lastTargetName = resolvedName;
            lastTargetX = camX;
            lastTargetY = camY;
            lastTargetZ = camZ;
            lastTargetYaw = camYaw;
            lastTargetPitch = camPitch;
            hasLastTarget = true;
        } else if (hasLastTarget && targetUsername != null && targetUsername.equalsIgnoreCase(lastTargetName)) {
            // 目标短暂超出视距正在自动跟进传送期间，保持停留在目标最后位置，避免画面瞬移回旧坐标
            camX = lastTargetX;
            camY = lastTargetY;
            camZ = lastTargetZ;
            camYaw = lastTargetYaw;
            camPitch = lastTargetPitch;
        }

        // 2) 以玩家当前区块 (playerCx, playerCz) 为中心按距离选取区块（转视角不再反复重建网格，消除转头卡顿）
        final int playerCx = ((int) Math.floor(camX)) >> 4;
        final int playerCz = ((int) Math.floor(camZ)) >> 4;

        List<ChunkCol> selected = new ArrayList<>(targetChunks);
        Map<Long, ChunkCol> cacheSnap = new LinkedHashMap<>();
        long curVer;
        synchronized (chunkLock) {
            curVer = this.meshVersion;
            cacheSnap.putAll(chunks);
            if (!chunks.isEmpty()) {
                ChunkCol underPlayer = chunks.get(chunkKey(playerCx, playerCz));
                if (underPlayer != null) selected.add(underPlayer);
                List<ChunkCol> all = new ArrayList<>(chunks.values());
                Collections.sort(all, new Comparator<ChunkCol>() {
                    @Override
                    public int compare(ChunkCol a, ChunkCol b) {
                        int da = (a.cx - playerCx) * (a.cx - playerCx) + (a.cz - playerCz) * (a.cz - playerCz);
                        int db = (b.cx - playerCx) * (b.cx - playerCx) + (b.cz - playerCz) * (b.cz - playerCz);
                        if (da != db) return Integer.compare(da, db);
                        if (a.cx != b.cx) return Integer.compare(a.cx, b.cx);
                        return Integer.compare(a.cz, b.cz);
                    }
                });
                for (int i = 0; i < all.size() && selected.size() < targetChunks; i++) {
                    ChunkCol c = all.get(i);
                    if (c != underPlayer) selected.add(c);
                }
            }
        }

        // 将选中的区块坐标与上限编入版本号，玩家转身/换区块/改配置时自动触发网格刷新
        long selHash = 17L * 31L + targetChunks;
        for (int i = 0; i < selected.size(); i++) {
            ChunkCol c = selected.get(i);
            selHash = selHash * 31L + chunkKey(c.cx, c.cz);
        }
        long combinedVer = (curVer * 1315423911L) ^ selHash;

        int originX = (int) Math.floor(camX);
        int originY = (int) Math.floor(camY);
        int originZ = (int) Math.floor(camZ);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("target", resolvedName);
        out.put("lockedEntity", targetEnt != null);
        out.put("x", Math.round(camX * 100.0) / 100.0);
        out.put("y", Math.round(camY * 100.0) / 100.0);
        out.put("z", Math.round(camZ * 100.0) / 100.0);
        out.put("yaw", Math.round(camYaw * 10.0) / 10.0);
        out.put("pitch", Math.round(camPitch * 10.0) / 10.0);
        out.put("chunkCount", selected.size());
        out.put("maxChunks", targetChunks);
        out.put("meshVersion", combinedVer);

        // 附近玩家与生物/掉落物列表（用于 3D 场景中绘制立体模型）
        List<Map<String, Object>> nearEntities = new ArrayList<>();
        for (TrackedEntity e : entities.values()) {
            if (targetEnt != null && e.entityId == targetEnt.entityId) continue;
            if (e.entityId == selfEntityId) continue;
            double dx = e.x - camX, dy = e.y - camY, dz = e.z - camZ;
            if (dx * dx + dy * dy + dz * dz > 52 * 52) continue;
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("mobKind", e.mobKind);
            pm.put("name", e.username != null ? e.username : "");
            pm.put("x", Math.round(e.x * 100.0) / 100.0);
            pm.put("y", Math.round(e.y * 100.0) / 100.0);
            pm.put("z", Math.round(e.z * 100.0) / 100.0);
            pm.put("yaw", Math.round(e.yaw * 10.0) / 10.0);
            nearEntities.add(pm);
        }
        out.put("entities", nearEntities);

        if (forceMesh || combinedVer != clientMeshVer) {
            ByteArrayOutputStream faces = new ByteArrayOutputStream(32768);
            int faceCount = 0;
            int perChunkLimit = selected.isEmpty() ? dynamicMaxFaces : Math.max(3500, dynamicMaxFaces / selected.size());
            // 按距离玩家眼高 Y 从近到远扫描（0, +1, -1, +2, -2...），确保地表和眼前方块优先完整渲染
            final int maxDyRange = 28;

            // 面方向: 0=+Y(顶), 1=-Y(底), 2=+X(东), 3=-X(西), 4=+Z(南), 5=-Z(北)
            final int[][] DIRS = {{0, 1, 0}, {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};

            for (int ci = 0; ci < selected.size(); ci++) {
                ChunkCol col = selected.get(ci);
                int chunkFaces = 0;
                int baseX = col.cx << 4;
                int baseZ = col.cz << 4;
                int colMinY = col.minSectionY << 4;
                int colMaxY = ((col.minSectionY + col.sectionCount) << 4) - 1;
                // 每区块仅查一次 4 个相邻区块引用，循环内零 HashMap 查找、零 Long 装箱分配
                ChunkCol nbXp = cacheSnap.get(chunkKey(col.cx + 1, col.cz));
                ChunkCol nbXm = cacheSnap.get(chunkKey(col.cx - 1, col.cz));
                ChunkCol nbZp = cacheSnap.get(chunkKey(col.cx, col.cz + 1));
                ChunkCol nbZm = cacheSnap.get(chunkKey(col.cx, col.cz - 1));

                chunkLoop:
                for (int step = 0; step <= maxDyRange * 2; step++) {
                    int dy = (step == 0) ? 0 : ((step & 1) == 1 ? ((step + 1) >>> 1) : -(step >>> 1));
                    int wy = originY + dy;
                    if (wy < colMinY || wy > colMaxY || dy < -120 || dy > 120) continue;
                    int sy = (wy >> 4) - col.minSectionY;
                    byte[] sec = col.sections[sy];
                    if (sec == null) continue;
                    int ly = wy & 15;
                    int yOff = ly << 8;
                    byte[] secUp = (ly == 15) ? (sy + 1 < col.sectionCount ? col.sections[sy + 1] : null) : sec;
                    byte[] secDn = (ly == 0) ? (sy - 1 >= 0 ? col.sections[sy - 1] : null) : sec;
                    int upYOff = (ly == 15) ? 0 : ((ly + 1) << 8);
                    int dnYOff = (ly == 0) ? (15 << 8) : ((ly - 1) << 8);

                    for (int lz = 0; lz < 16; lz++) {
                        int wz = baseZ + lz;
                        int dz = wz - originZ;
                        if (dz < -120 || dz > 120) continue;
                        int yzOff = yOff | (lz << 4);

                        for (int lx = 0; lx < 16; lx++) {
                            byte cat = sec[yzOff | lx];
                            if (cat == 0) continue;
                            int wx = baseX + lx;
                            int dx = wx - originX;
                            if (dx < -120 || dx > 120) continue;

                            if (cat == 60) {
                                // 水草/海带：仅输出单条交叉叶片标记 (dir=6)，水体视为含水不生成水墙
                                faces.write((byte) dx);
                                faces.write((byte) dy);
                                faces.write((byte) dz);
                                faces.write((byte) 6);
                                faces.write(cat);
                                faceCount++;
                                chunkFaces++;
                                if (chunkFaces >= perChunkLimit || faceCount >= dynamicMaxFaces) break chunkLoop;
                                continue;
                            }

                            boolean selfTrans = isTranslucent(cat);
                            for (int d = 0; d < 6; d++) {
                                byte nb;
                                if (d == 0) nb = (secUp != null) ? secUp[upYOff | (lz << 4) | lx] : 0;
                                else if (d == 1) nb = (secDn != null) ? secDn[dnYOff | (lz << 4) | lx] : 0;
                                else if (d == 2) nb = (lx < 15) ? sec[yzOff | (lx + 1)] : (nbXp != null ? nbXp.getBlock(0, wy, lz) : -1);
                                else if (d == 3) nb = (lx > 0) ? sec[yzOff | (lx - 1)] : (nbXm != null ? nbXm.getBlock(15, wy, lz) : -1);
                                else if (d == 4) nb = (lz < 15) ? sec[yOff | ((lz + 1) << 4) | lx] : (nbZp != null ? nbZp.getBlock(lx, wy, 0) : -1);
                                else nb = (lz > 0) ? sec[yOff | ((lz - 1) << 4) | lx] : (nbZm != null ? nbZm.getBlock(lx, wy, 15) : -1);

                                boolean emit;
                                if (cat == 5) {
                                    emit = (nb == 0 || nb == 13 || nb == 38);
                                } else if (selfTrans) {
                                    emit = (nb != cat && (nb == 0 || nb == 5));
                                } else {
                                    emit = (nb == -1 || isTranslucent(nb));
                                }
                                if (emit) {
                                    faces.write((byte) dx);
                                    faces.write((byte) dy);
                                    faces.write((byte) dz);
                                    faces.write((byte) d);
                                    faces.write(cat);
                                    faceCount++;
                                    chunkFaces++;
                                    if (chunkFaces >= perChunkLimit || faceCount >= dynamicMaxFaces) break chunkLoop;
                                }
                            }
                        }
                    }
                }
            }

            out.put("originX", originX);
            out.put("originY", originY);
            out.put("originZ", originZ);
            out.put("faceCount", faceCount);
            out.put("facesB64", encodeBase64(faces.toByteArray()));
        }
        return out;
    }

    private static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    /** 原生 OpenGL ES 2.0 直通二进制网格数据（零 Base64 / 零 JSON / 零 WebView 拷贝） */
    public static final class NativeMeshData {
        public final long version;
        public final int originX, originY, originZ;
        public final int chunkCount;
        public final byte[] faces; // 每面 5 字节: dx, dy, dz, dir, cat
        public final int faceCount;

        NativeMeshData(long version, int originX, int originY, int originZ, int chunkCount, byte[] faces, int faceCount) {
            this.version = version;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.chunkCount = chunkCount;
            this.faces = faces;
            this.faceCount = faceCount;
        }
    }

    /** 60fps 零分配读取当前实时摄像机位姿 out[0..4] = {x, y, z, yaw, pitch}，返回是否锁定实体 */
    public boolean getLiveCamera(String targetUsername, double[] out5) {
        double camX = selfX, camY = selfY, camZ = selfZ;
        float camYaw = selfYaw, camPitch = selfPitch;
        TrackedEntity targetEnt = null;
        if (targetUsername != null && !targetUsername.isEmpty()) {
            for (TrackedEntity e : entities.values()) {
                if (targetUsername.equalsIgnoreCase(e.username)) {
                    targetEnt = e;
                    break;
                }
            }
        }
        if (targetEnt == null && cameraEntityId >= 0 && cameraEntityId != selfEntityId) {
            targetEnt = entities.get(cameraEntityId);
        }
        if (targetEnt != null) {
            camX = targetEnt.x;
            camY = targetEnt.y;
            camZ = targetEnt.z;
            camYaw = targetEnt.yaw;
            camPitch = targetEnt.pitch;
            lastTargetName = (targetEnt.username != null && !targetEnt.username.isEmpty()) ? targetEnt.username : targetUsername;
            lastTargetX = camX;
            lastTargetY = camY;
            lastTargetZ = camZ;
            lastTargetYaw = camYaw;
            lastTargetPitch = camPitch;
            hasLastTarget = true;
        } else if (hasLastTarget && targetUsername != null && targetUsername.equalsIgnoreCase(lastTargetName)) {
            camX = lastTargetX;
            camY = lastTargetY;
            camZ = lastTargetZ;
            camYaw = lastTargetYaw;
            camPitch = lastTargetPitch;
        }
        out5[0] = camX;
        out5[1] = camY;
        out5[2] = camZ;
        out5[3] = camYaw;
        out5[4] = camPitch;
        return targetEnt != null;
    }

    /** 读取附近实体列表供原生 GL 线程绘制 */
    public List<TrackedEntity> getNearEntities(String targetUsername, double camX, double camY, double camZ) {
        List<TrackedEntity> out = new ArrayList<>();
        TrackedEntity targetEnt = null;
        if (targetUsername != null && !targetUsername.isEmpty()) {
            for (TrackedEntity e : entities.values()) {
                if (targetUsername.equalsIgnoreCase(e.username)) { targetEnt = e; break; }
            }
        }
        for (TrackedEntity e : entities.values()) {
            if (targetEnt != null && e.entityId == targetEnt.entityId) continue;
            if (e.entityId == selfEntityId) continue;
            double dx = e.x - camX, dy = e.y - camY, dz = e.z - camZ;
            if (dx * dx + dy * dy + dz * dz <= 52 * 52) out.add(e);
        }
        return out;
    }

    /** 仅计算当前区块版本与可见区块数（极轻，用于判断是否需要后台重建原生网格） */
    public long computeMeshVersion(String targetUsername, int maxRenderChunks, int[] outChunkCount) {
        double[] cam = new double[5];
        getLiveCamera(targetUsername, cam);
        final int targetChunks = Math.max(1, Math.min(32, maxRenderChunks > 0 ? maxRenderChunks : DEFAULT_RENDER_CHUNKS));
        final int playerCx = ((int) Math.floor(cam[0])) >> 4;
        final int playerCz = ((int) Math.floor(cam[2])) >> 4;
        List<ChunkCol> selected = new ArrayList<>(targetChunks);
        long curVer;
        synchronized (chunkLock) {
            curVer = this.meshVersion;
            if (!chunks.isEmpty()) {
                ChunkCol under = chunks.get(chunkKey(playerCx, playerCz));
                if (under != null) selected.add(under);
                List<ChunkCol> all = new ArrayList<>(chunks.values());
                Collections.sort(all, new Comparator<ChunkCol>() {
                    @Override
                    public int compare(ChunkCol a, ChunkCol b) {
                        int da = (a.cx - playerCx) * (a.cx - playerCx) + (a.cz - playerCz) * (a.cz - playerCz);
                        int db = (b.cx - playerCx) * (b.cx - playerCx) + (b.cz - playerCz) * (b.cz - playerCz);
                        if (da != db) return Integer.compare(da, db);
                        if (a.cx != b.cx) return Integer.compare(a.cx, b.cx);
                        return Integer.compare(a.cz, b.cz);
                    }
                });
                for (int i = 0; i < all.size() && selected.size() < targetChunks; i++) {
                    ChunkCol c = all.get(i);
                    if (c != under) selected.add(c);
                }
            }
        }
        if (outChunkCount != null && outChunkCount.length > 0) outChunkCount[0] = selected.size();
        long selHash = 17L * 31L + targetChunks;
        for (int i = 0; i < selected.size(); i++) {
            ChunkCol c = selected.get(i);
            selHash = selHash * 31L + chunkKey(c.cx, c.cz);
        }
        return (curVer * 1315423911L) ^ selHash;
    }

    /** 后台线程调用：直接生成原生 OpenGL 二进制面数组（无 Base64、无 JSON） */
    public NativeMeshData buildNativeMesh(String targetUsername, long lastVer, int maxRenderChunks) {
        double[] cam = new double[5];
        getLiveCamera(targetUsername, cam);
        final int targetChunks = Math.max(1, Math.min(32, maxRenderChunks > 0 ? maxRenderChunks : DEFAULT_RENDER_CHUNKS));
        final int dynamicMaxFaces = Math.min(MAX_FACES_CAP, Math.max(18000, targetChunks * 6000));
        final int playerCx = ((int) Math.floor(cam[0])) >> 4;
        final int playerCz = ((int) Math.floor(cam[2])) >> 4;

        List<ChunkCol> selected = new ArrayList<>(targetChunks);
        Map<Long, ChunkCol> cacheSnap = new LinkedHashMap<>();
        long curVer;
        synchronized (chunkLock) {
            curVer = this.meshVersion;
            cacheSnap.putAll(chunks);
            if (!chunks.isEmpty()) {
                ChunkCol under = chunks.get(chunkKey(playerCx, playerCz));
                if (under != null) selected.add(under);
                List<ChunkCol> all = new ArrayList<>(chunks.values());
                Collections.sort(all, new Comparator<ChunkCol>() {
                    @Override
                    public int compare(ChunkCol a, ChunkCol b) {
                        int da = (a.cx - playerCx) * (a.cx - playerCx) + (a.cz - playerCz) * (a.cz - playerCz);
                        int db = (b.cx - playerCx) * (b.cx - playerCx) + (b.cz - playerCz) * (b.cz - playerCz);
                        if (da != db) return Integer.compare(da, db);
                        if (a.cx != b.cx) return Integer.compare(a.cx, b.cx);
                        return Integer.compare(a.cz, b.cz);
                    }
                });
                for (int i = 0; i < all.size() && selected.size() < targetChunks; i++) {
                    ChunkCol c = all.get(i);
                    if (c != under) selected.add(c);
                }
            }
        }
        long selHash = 17L * 31L + targetChunks;
        for (int i = 0; i < selected.size(); i++) {
            ChunkCol c = selected.get(i);
            selHash = selHash * 31L + chunkKey(c.cx, c.cz);
        }
        long combinedVer = (curVer * 1315423911L) ^ selHash;
        if (combinedVer == lastVer) return null;

        int originX = (int) Math.floor(cam[0]);
        int originY = (int) Math.floor(cam[1]);
        int originZ = (int) Math.floor(cam[2]);
        ByteArrayOutputStream faces = new ByteArrayOutputStream(32768);
        int faceCount = 0;
        int perChunkLimit = selected.isEmpty() ? dynamicMaxFaces : Math.max(3500, dynamicMaxFaces / selected.size());
        final int maxDyRange = 28;

        for (int ci = 0; ci < selected.size(); ci++) {
            ChunkCol col = selected.get(ci);
            int chunkFaces = 0;
            int baseX = col.cx << 4;
            int baseZ = col.cz << 4;
            int colMinY = col.minSectionY << 4;
            int colMaxY = ((col.minSectionY + col.sectionCount) << 4) - 1;
            ChunkCol nbXp = cacheSnap.get(chunkKey(col.cx + 1, col.cz));
            ChunkCol nbXm = cacheSnap.get(chunkKey(col.cx - 1, col.cz));
            ChunkCol nbZp = cacheSnap.get(chunkKey(col.cx, col.cz + 1));
            ChunkCol nbZm = cacheSnap.get(chunkKey(col.cx, col.cz - 1));

            chunkLoop:
            for (int step = 0; step <= maxDyRange * 2; step++) {
                int dy = (step == 0) ? 0 : ((step & 1) == 1 ? ((step + 1) >>> 1) : -(step >>> 1));
                int wy = originY + dy;
                if (wy < colMinY || wy > colMaxY || dy < -120 || dy > 120) continue;
                int sy = (wy >> 4) - col.minSectionY;
                byte[] sec = col.sections[sy];
                if (sec == null) continue;
                int ly = wy & 15;
                int yOff = ly << 8;
                byte[] secUp = (ly == 15) ? (sy + 1 < col.sectionCount ? col.sections[sy + 1] : null) : sec;
                byte[] secDn = (ly == 0) ? (sy - 1 >= 0 ? col.sections[sy - 1] : null) : sec;
                int upYOff = (ly == 15) ? 0 : ((ly + 1) << 8);
                int dnYOff = (ly == 0) ? (15 << 8) : ((ly - 1) << 8);

                for (int lz = 0; lz < 16; lz++) {
                    int wz = baseZ + lz;
                    int dz = wz - originZ;
                    if (dz < -120 || dz > 120) continue;
                    int yzOff = yOff | (lz << 4);
                    for (int lx = 0; lx < 16; lx++) {
                        byte cat = sec[yzOff | lx];
                        if (cat == 0) continue;
                        int wx = baseX + lx;
                        int dx = wx - originX;
                        if (dx < -120 || dx > 120) continue;

                        if (cat == 60) {
                            faces.write((byte) dx);
                            faces.write((byte) dy);
                            faces.write((byte) dz);
                            faces.write((byte) 6);
                            faces.write(cat);
                            faceCount++;
                            chunkFaces++;
                            if (chunkFaces >= perChunkLimit || faceCount >= dynamicMaxFaces) break chunkLoop;
                            continue;
                        }

                        boolean selfTrans = isTranslucent(cat);
                        for (int d = 0; d < 6; d++) {
                            byte nb;
                            if (d == 0) nb = (secUp != null) ? secUp[upYOff | (lz << 4) | lx] : 0;
                            else if (d == 1) nb = (secDn != null) ? secDn[dnYOff | (lz << 4) | lx] : 0;
                            else if (d == 2) nb = (lx < 15) ? sec[yzOff | (lx + 1)] : (nbXp != null ? nbXp.getBlock(0, wy, lz) : -1);
                            else if (d == 3) nb = (lx > 0) ? sec[yzOff | (lx - 1)] : (nbXm != null ? nbXm.getBlock(15, wy, lz) : -1);
                            else if (d == 4) nb = (lz < 15) ? sec[yOff | ((lz + 1) << 4) | lx] : (nbZp != null ? nbZp.getBlock(lx, wy, 0) : -1);
                            else nb = (lz > 0) ? sec[yOff | ((lz - 1) << 4) | lx] : (nbZm != null ? nbZm.getBlock(lx, wy, 15) : -1);

                            boolean emit;
                            if (cat == 5) emit = (nb == 0 || nb == 13 || nb == 38);
                            else if (selfTrans) emit = (nb != cat && (nb == 0 || nb == 5));
                            else emit = (nb == -1 || isTranslucent(nb));

                            if (emit) {
                                faces.write((byte) dx);
                                faces.write((byte) dy);
                                faces.write((byte) dz);
                                faces.write((byte) d);
                                faces.write(cat);
                                faceCount++;
                                chunkFaces++;
                                if (chunkFaces >= perChunkLimit || faceCount >= dynamicMaxFaces) break chunkLoop;
                            }
                        }
                    }
                }
            }
        }
        return new NativeMeshData(combinedVer, originX, originY, originZ, selected.size(), faces.toByteArray(), faceCount);
    }

    private static String encodeBase64(byte[] data) {
        if (data == null || data.length == 0) return "";
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xFF;
            int b1 = i < data.length ? (data[i++] & 0xFF) : -1;
            int b2 = i < data.length ? (data[i++] & 0xFF) : -1;
            sb.append(B64[b0 >>> 2]);
            sb.append(B64[((b0 & 0x03) << 4) | (b1 >= 0 ? (b1 >>> 4) : 0)]);
            sb.append(b1 >= 0 ? B64[((b1 & 0x0F) << 2) | (b2 >= 0 ? (b2 >>> 6) : 0)] : '=');
            sb.append(b2 >= 0 ? B64[b2 & 0x3F] : '=');
        }
        return sb.toString();
    }
}
