package com.blockpanel.app.gl;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.opengl.Matrix;

import com.blockpanel.app.McSessionHolder;
import com.mccontroller.mc.WorldViewStore;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * 原生 Android OpenGL ES 2.0 硬件加速 3D 渲染视图：
 * - 直接读取 WorldViewStore 内存区块与实体坐标，零 WebView WebGL、零 JNI JSON/Base64 开销；
 * - 后台独立线程异步构网并生成 Direct FloatBuffer，GL 线程 60FPS 零掉帧硬件渲染；
 * - 支持全部 60 类 32x32 方块贴图（含活塞/粘性活塞/TNT/12色羊毛/矿石）、双 Pass 半透明水域与 13 类立体生物模型。
 */
public final class NativePovView extends GLSurfaceView {

    private static final int ATLAS_COLS = 8;
    private static final int ATLAS_ROWS = 8;
    private static final int WHITE_TILE = 23;
    private static final int FACE_STEVE = 44;
    private static final int FACE_ZOMBIE = 46;
    private static final int FACE_CREEPER = 47;

    private static final float[][][] FACE_VERTS = {
            {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}}, // 0: +Y
            {{0, 0, 1}, {0, 0, 0}, {1, 0, 0}, {1, 0, 1}}, // 1: -Y
            {{1, 0, 1}, {1, 0, 0}, {1, 1, 0}, {1, 1, 1}}, // 2: +X
            {{0, 0, 0}, {0, 0, 1}, {0, 1, 1}, {0, 1, 0}}, // 3: -X
            {{0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}}, // 4: +Z
            {{1, 0, 0}, {0, 0, 0}, {0, 1, 0}, {1, 1, 0}}  // 5: -Z
    };
    private static final float[] FACE_SHADE = {1.0f, 0.56f, 0.78f, 0.74f, 0.88f, 0.85f};
    private static final int[] QUAD_IDX = {0, 1, 2, 0, 2, 3};
    private static final int[][] QUAD_UV = {{0, 1}, {1, 1}, {1, 0}, {0, 0}};

    private static final String VS_SRC =
            "attribute vec3 aPos;\n" +
            "attribute vec4 aCol;\n" +
            "attribute vec2 aUv;\n" +
            "uniform mat4 uMvp;\n" +
            "varying vec4 vCol;\n" +
            "varying vec2 vUv;\n" +
            "varying float vDist;\n" +
            "void main() {\n" +
            "  vec4 p = uMvp * vec4(aPos, 1.0);\n" +
            "  gl_Position = p;\n" +
            "  vCol = aCol;\n" +
            "  vUv = aUv;\n" +
            "  vDist = length(p.xyz);\n" +
            "}\n";

    private static final String FS_SRC =
            "precision mediump float;\n" +
            "uniform sampler2D uTex;\n" +
            "uniform vec3 uSky;\n" +
            "uniform vec2 uFog;\n" +
            "uniform vec3 uTint;\n" +
            "varying vec4 vCol;\n" +
            "varying vec2 vUv;\n" +
            "varying float vDist;\n" +
            "void main() {\n" +
            "  vec4 tex = texture2D(uTex, vUv);\n" +
            "  float a = tex.a * vCol.a;\n" +
            "  if (a < 0.08) discard;\n" +
            "  vec3 base = tex.rgb * vCol.rgb * uTint;\n" +
            "  float fog = clamp((vDist - uFog.x) / uFog.y, 0.0, 0.90);\n" +
            "  gl_FragColor = vec4(mix(base, uSky, fog), a);\n" +
            "}\n";

    private final PovRenderer renderer;
    private boolean glPaused = false;

    public NativePovView(Context context, McSessionHolder session) {
        super(context);
        setEGLContextClientVersion(2);
        setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        setPreserveEGLContextOnPause(true);
        renderer = new PovRenderer(context.getApplicationContext(), session);
        setRenderer(renderer);
        setRenderMode(RENDERMODE_CONTINUOUSLY);
    }

    public void configure(String target, boolean controlSelf, int maxChunks, boolean freeLook) {
        renderer.configure(target, controlSelf, maxChunks, freeLook);
    }

    public void nudgeFreeLook(float dYaw, float dPitch) {
        renderer.nudgeFreeLook(dYaw, dPitch);
    }

    public void setActive(boolean active) {
        renderer.setActive(active);
        if (active) {
            if (glPaused) {
                glPaused = false;
                onResume();
            }
            requestRender();
        } else {
            if (!glPaused) {
                glPaused = true;
                onPause();
            }
        }
    }

    public void release() {
        renderer.release();
    }

    private static final class PendingMesh {
        final long version;
        final int originX, originY, originZ;
        final FloatBuffer opqBuf;
        final int opqVerts;
        final FloatBuffer trnBuf;
        final int trnVerts;

        PendingMesh(long version, int ox, int oy, int oz, FloatBuffer opqBuf, int opqVerts, FloatBuffer trnBuf, int trnVerts) {
            this.version = version;
            this.originX = ox;
            this.originY = oy;
            this.originZ = oz;
            this.opqBuf = opqBuf;
            this.opqVerts = opqVerts;
            this.trnBuf = trnBuf;
            this.trnVerts = trnVerts;
        }
    }

    private static final class PovRenderer implements Renderer {
        private final Context appCtx;
        private final McSessionHolder session;
        private final ExecutorService meshPool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "bp-gl-mesh");
            t.setDaemon(true);
            return t;
        });
        private final AtomicBoolean meshBusy = new AtomicBoolean(false);

        private volatile boolean active = false;
        private volatile String targetName = "";
        private volatile boolean controlSelf = false;
        private volatile int maxChunks = 4;
        private volatile boolean freeLook = false;
        private volatile float freeYaw = 0f;
        private volatile float freePitch = 15f;

        private volatile long builtVersion = Long.MIN_VALUE;
        private volatile PendingMesh pendingMesh = null;

        private int prog = 0;
        private int locPos, locCol, locUv, locMvp, locSky, locFog, locTint, locTex;
        private int atlasTex = 0;
        private int opqVbo = 0, trnVbo = 0, entVbo = 0;
        private int opqVertCount = 0, trnVertCount = 0, entVertCount = 0;
        private int originX = 0, originY = 64, originZ = 0;
        private int viewW = 1, viewH = 1;
        private int frameCounter = 0;

        private final double[] cam5 = new double[5];
        private final float[] projMat = new float[16];
        private final float[] viewMat = new float[16];
        private final float[] mvpMat = new float[16];
        private final float[] entScratch = new float[64 * 12 * 36 * 9];
        private FloatBuffer entDirectBuf = ByteBuffer.allocateDirect(64 * 12 * 36 * 9 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();

        PovRenderer(Context ctx, McSessionHolder session) {
            this.appCtx = ctx;
            this.session = session;
        }

        void configure(String target, boolean controlSelf, int maxChunks, boolean freeLook) {
            this.targetName = target != null ? target : "";
            this.controlSelf = controlSelf;
            this.maxChunks = Math.max(1, Math.min(32, maxChunks));
            boolean wasFree = this.freeLook;
            this.freeLook = freeLook;
            if (freeLook && !wasFree) {
                WorldViewStore w = session.getWorldViewStore();
                double[] c = new double[5];
                w.getLiveCamera(controlSelf ? "" : this.targetName, c);
                this.freeYaw = (float) c[3];
                this.freePitch = Math.max(-60f, Math.min(60f, (float) c[4] + 12f));
            }
            this.builtVersion = Long.MIN_VALUE;
        }

        void nudgeFreeLook(float dYaw, float dPitch) {
            this.freeYaw += dYaw;
            this.freePitch = Math.max(-85f, Math.min(85f, this.freePitch + dPitch));
        }

        void setActive(boolean active) {
            this.active = active;
            if (active) this.builtVersion = Long.MIN_VALUE;
        }

        void release() {
            this.active = false;
            meshPool.shutdownNow();
        }

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            int vs = compileShader(GLES20.GL_VERTEX_SHADER, VS_SRC);
            int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FS_SRC);
            prog = GLES20.glCreateProgram();
            GLES20.glAttachShader(prog, vs);
            GLES20.glAttachShader(prog, fs);
            GLES20.glLinkProgram(prog);
            GLES20.glDeleteShader(vs);
            GLES20.glDeleteShader(fs);

            locPos = GLES20.glGetAttribLocation(prog, "aPos");
            locCol = GLES20.glGetAttribLocation(prog, "aCol");
            locUv = GLES20.glGetAttribLocation(prog, "aUv");
            locMvp = GLES20.glGetUniformLocation(prog, "uMvp");
            locSky = GLES20.glGetUniformLocation(prog, "uSky");
            locFog = GLES20.glGetUniformLocation(prog, "uFog");
            locTint = GLES20.glGetUniformLocation(prog, "uTint");
            locTex = GLES20.glGetUniformLocation(prog, "uTex");

            int[] bufs = new int[3];
            GLES20.glGenBuffers(3, bufs, 0);
            opqVbo = bufs[0];
            trnVbo = bufs[1];
            entVbo = bufs[2];

            atlasTex = loadAtlasTexture();
            builtVersion = Long.MIN_VALUE;
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height) {
            viewW = Math.max(1, width);
            viewH = Math.max(1, height);
            GLES20.glViewport(0, 0, viewW, viewH);
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            if (!active) return;

            // 1) 若后台线程已有新网格就绪，立即上传至 GPU VBO
            PendingMesh pm = pendingMesh;
            if (pm != null) {
                pendingMesh = null;
                originX = pm.originX;
                originY = pm.originY;
                originZ = pm.originZ;
                opqVertCount = pm.opqVerts;
                trnVertCount = pm.trnVerts;
                if (pm.opqVerts > 0) {
                    GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, opqVbo);
                    GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, pm.opqVerts * 9 * 4, pm.opqBuf, GLES20.GL_STATIC_DRAW);
                }
                if (pm.trnVerts > 0) {
                    GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, trnVbo);
                    GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, pm.trnVerts * 9 * 4, pm.trnBuf, GLES20.GL_STATIC_DRAW);
                }
            }

            // 2) 每 6 帧检查一次区块版本，有变化则投递后台线程构网（绝不阻塞 60FPS 渲染）
            frameCounter++;
            if ((frameCounter % 6) == 1 && meshBusy.compareAndSet(false, true)) {
                final String tgt = controlSelf ? "" : targetName;
                final int mc = maxChunks;
                final long lastV = builtVersion;
                meshPool.execute(() -> {
                    try {
                        WorldViewStore world = session.getWorldViewStore();
                        WorldViewStore.NativeMeshData data = world.buildNativeMesh(tgt, lastV, mc);
                        if (data != null) {
                            builtVersion = data.version;
                            pendingMesh = buildBuffers(data);
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        meshBusy.set(false);
                    }
                });
            }

            // 3) 直接从内存读取 60FPS 实时摄像机位姿
            WorldViewStore world = session.getWorldViewStore();
            String tgt = controlSelf ? "" : targetName;
            world.getLiveCamera(tgt, cam5);
            double cx = cam5[0], cy = cam5[1], cz = cam5[2];
            float yawDeg = freeLook ? freeYaw : (float) cam5[3];
            float pitchDeg = freeLook ? freePitch : (float) cam5[4];

            // 4) 每 2 帧刷新一次附近 3D 实体/生物模型 VBO (~30Hz)
            if ((frameCounter & 1) == 0) {
                updateEntitiesVbo(world, tgt, cx, cy, cz);
            }

            // 5) 检测眼睛是否浸入水中/岩浆，并构建水下蓝雾/染色与 MVP 矩阵
            byte eyeBlk = world.getBlockWorld((int) Math.floor(cx), (int) Math.floor(cy + 1.55), (int) Math.floor(cz));
            boolean inWater = (eyeBlk == 5 || eyeBlk == 60);
            boolean inLava = (eyeBlk == 6);
            float[] sky = inWater ? new float[]{0.07f, 0.25f, 0.56f}
                    : (inLava ? new float[]{0.64f, 0.16f, 0.04f} : skyForTime(session.getWorldTimeSlot()));

            GLES20.glViewport(0, 0, viewW, viewH);
            GLES20.glDepthMask(true);
            GLES20.glClearColor(sky[0], sky[1], sky[2], 1.0f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            GLES20.glEnable(GLES20.GL_CULL_FACE);
            GLES20.glCullFace(GLES20.GL_BACK);

            double yawRad = Math.toRadians(yawDeg);
            double pitchRad = Math.toRadians(pitchDeg);
            float fx = (float) (-Math.sin(yawRad) * Math.cos(pitchRad));
            float fy = (float) (-Math.sin(pitchRad));
            float fz = (float) (Math.cos(yawRad) * Math.cos(pitchRad));

            float ex = (float) (cx - originX) + (freeLook ? -fx * 5.0f : 0f);
            float ey = (float) (cy - originY) + 1.62f + (freeLook ? -fy * 5.0f + 1.0f : 0f);
            float ez = (float) (cz - originZ) + (freeLook ? -fz * 5.0f : 0f);
            float tx = freeLook ? (float) (cx - originX) : (ex + fx);
            float ty = freeLook ? (float) (cy - originY + 1.2) : (ey + fy);
            float tz = freeLook ? (float) (cz - originZ) : (ez + fz);

            Matrix.perspectiveM(projMat, 0, 70f, (float) viewW / (float) viewH, 0.04f, 180f);
            Matrix.setLookAtM(viewMat, 0, ex, ey, ez, tx, ty, tz, 0f, 1f, 0f);
            Matrix.multiplyMM(mvpMat, 0, projMat, 0, viewMat, 0);

            float radius = (float) Math.sqrt(Math.max(1, maxChunks));
            GLES20.glUseProgram(prog);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, atlasTex);
            GLES20.glUniform1i(locTex, 0);
            GLES20.glUniformMatrix4fv(locMvp, 1, false, mvpMat, 0);
            GLES20.glUniform3f(locSky, sky[0], sky[1], sky[2]);
            if (inWater) {
                GLES20.glUniform2f(locFog, 1.5f, 16.0f);
                GLES20.glUniform3f(locTint, 0.56f, 0.78f, 1.0f);
            } else if (inLava) {
                GLES20.glUniform2f(locFog, 0.4f, 3.5f);
                GLES20.glUniform3f(locTint, 1.0f, 0.52f, 0.30f);
            } else {
                GLES20.glUniform2f(locFog, 10.0f + radius * 6.5f, 18.0f + radius * 8.0f);
                GLES20.glUniform3f(locTint, 1.0f, 1.0f, 1.0f);
            }

            // Pass 1: 不透明地形 + 水草 + 3D 实体/生物
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glDepthMask(true);
            drawVbo(opqVbo, opqVertCount);
            drawVbo(entVbo, entVertCount);

            // Pass 2: 半透明水/玻璃/冰（水下抬头时关闭背面剔除，可清晰看到头顶水面内侧）
            if (trnVertCount > 0) {
                if (inWater) GLES20.glDisable(GLES20.GL_CULL_FACE);
                GLES20.glEnable(GLES20.GL_BLEND);
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
                GLES20.glDepthMask(false);
                drawVbo(trnVbo, trnVertCount);
                GLES20.glDepthMask(true);
                if (inWater) GLES20.glEnable(GLES20.GL_CULL_FACE);
            }
        }

        private void drawVbo(int vboId, int vertCount) {
            if (vertCount <= 0 || vboId == 0) return;
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vboId);
            int stride = 9 * 4;
            GLES20.glEnableVertexAttribArray(locPos);
            GLES20.glVertexAttribPointer(locPos, 3, GLES20.GL_FLOAT, false, stride, 0);
            GLES20.glEnableVertexAttribArray(locCol);
            GLES20.glVertexAttribPointer(locCol, 4, GLES20.GL_FLOAT, false, stride, 3 * 4);
            GLES20.glEnableVertexAttribArray(locUv);
            GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, stride, 7 * 4);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertCount);
        }

        private PendingMesh buildBuffers(WorldViewStore.NativeMeshData data) {
            byte[] bytes = data.faces;
            int n = data.faceCount;
            int opqVerts = 0, trnVerts = 0;
            for (int i = 0; i < n; i++) {
                int dir = bytes[i * 5 + 3] & 0xFF;
                int cat = bytes[i * 5 + 4] & 0xFF;
                if (dir == 6) {
                    // 水草/海带：4 个双面叶片（共 8 个单面四边形 = 48 顶点），放入不透明 Pass 避免被水面深度遮挡
                    opqVerts += 48;
                } else if (alphaFor(cat) < 0.99f) {
                    trnVerts += 6;
                } else {
                    opqVerts += 6;
                }
            }
            FloatBuffer opqBuf = ByteBuffer.allocateDirect(Math.max(1, opqVerts) * 9 * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            FloatBuffer trnBuf = ByteBuffer.allocateDirect(Math.max(1, trnVerts) * 9 * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();

            float[] uv = new float[4];
            float[] whiteUv = new float[4];
            tileUv(WHITE_TILE, whiteUv);
            for (int i = 0; i < n; i++) {
                int b = i * 5;
                float dx = bytes[b];
                float dy = bytes[b + 1];
                float dz = bytes[b + 2];
                int dir = bytes[b + 3] & 0xFF;
                int cat = bytes[b + 4] & 0xFF;
                if (dir == 6) {
                    // 绘制 4 束交叉双面水草叶片（翠绿渐变，含水渲染无空气墙）
                    putBladeDoubleSided(opqBuf, dx + 0.24f, dy, dz + 0.24f, dx + 0.44f, dy + 0.88f, dz + 0.44f, 0.16f, 0.56f, 0.26f, 0.28f, 0.78f, 0.38f, whiteUv);
                    putBladeDoubleSided(opqBuf, dx + 0.76f, dy, dz + 0.24f, dx + 0.56f, dy + 0.78f, dz + 0.44f, 0.14f, 0.50f, 0.24f, 0.24f, 0.72f, 0.34f, whiteUv);
                    putBladeDoubleSided(opqBuf, dx + 0.30f, dy, dz + 0.74f, dx + 0.50f, dy + 0.94f, dz + 0.54f, 0.18f, 0.60f, 0.28f, 0.30f, 0.82f, 0.40f, whiteUv);
                    putBladeDoubleSided(opqBuf, dx + 0.72f, dy, dz + 0.76f, dx + 0.52f, dy + 0.72f, dz + 0.56f, 0.15f, 0.52f, 0.25f, 0.26f, 0.74f, 0.36f, whiteUv);
                    continue;
                }
                if (dir >= 6) continue;
                float[][] verts = FACE_VERTS[dir];
                float shade = FACE_SHADE[dir];
                float alpha = alphaFor(cat);
                tileUv(tileFor(cat, dir), uv);
                FloatBuffer dst = (alpha < 0.99f) ? trnBuf : opqBuf;
                for (int k = 0; k < 6; k++) {
                    int vi = QUAD_IDX[k];
                    float[] v = verts[vi];
                    int[] q = QUAD_UV[vi];
                    dst.put(dx + v[0]);
                    dst.put(dy + v[1]);
                    dst.put(dz + v[2]);
                    dst.put(shade);
                    dst.put(shade);
                    dst.put(shade);
                    dst.put(alpha);
                    dst.put(q[0] != 0 ? uv[2] : uv[0]);
                    dst.put(q[1] != 0 ? uv[3] : uv[1]);
                }
            }
            opqBuf.position(0);
            trnBuf.position(0);
            return new PendingMesh(data.version, data.originX, data.originY, data.originZ,
                    opqBuf, opqVerts, trnBuf, trnVerts);
        }

        private static void putBladeDoubleSided(FloatBuffer dst,
                                                float x0, float y0, float z0,
                                                float x1, float y1, float z1,
                                                float r0, float g0, float b0,
                                                float r1, float g1, float b1,
                                                float[] uv) {
            float u = (uv[0] + uv[2]) * 0.5f;
            float v = (uv[1] + uv[3]) * 0.5f;
            float[][] p = {
                    {x0, y0, z0, r0, g0, b0},
                    {x1, y0, z1, r0, g0, b0},
                    {x1, y1, z1, r1, g1, b1},
                    {x0, y1, z0, r1, g1, b1}
            };
            int[] front = {0, 1, 2, 0, 2, 3};
            int[] back = {0, 2, 1, 0, 3, 2};
            for (int vi : front) {
                float[] q = p[vi];
                dst.put(q[0]).put(q[1]).put(q[2]).put(q[3]).put(q[4]).put(q[5]).put(1f).put(u).put(v);
            }
            for (int vi : back) {
                float[] q = p[vi];
                dst.put(q[0]).put(q[1]).put(q[2]).put(q[3] * 0.9f).put(q[4] * 0.9f).put(q[5] * 0.9f).put(1f).put(u).put(v);
            }
        }

        private void updateEntitiesVbo(WorldViewStore world, String tgt, double cx, double cy, double cz) {
            List<WorldViewStore.TrackedEntity> ents = world.getNearEntities(tgt, cx, cy, cz);
            if (ents.isEmpty()) {
                entVertCount = 0;
                return;
            }
            int ptr = 0;
            int maxEnt = Math.min(ents.size(), 48);
            for (int i = 0; i < maxEnt; i++) {
                WorldViewStore.TrackedEntity e = ents.get(i);
                float rx = (float) (e.x - originX);
                float ry = (float) (e.y - originY);
                float rz = (float) (e.z - originZ);
                float yawRad = (float) Math.toRadians(e.yaw);
                ptr = pushMobModel(ptr, rx, ry, rz, yawRad, e.mobKind);
            }
            entVertCount = ptr / 9;
            entDirectBuf.clear();
            entDirectBuf.put(entScratch, 0, ptr);
            entDirectBuf.position(0);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, entVbo);
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, ptr * 4, entDirectBuf, GLES20.GL_DYNAMIC_DRAW);
        }

        private int pushMobModel(int ptr, float x, float y, float z, float yaw, int k) {
            if (k == 1) { // 猪
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.35f, 0, 0.56f, 0.45f, 0.88f, 0.95f, 0.64f, 0.68f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.50f, 0.52f, 0.44f, 0.42f, 0.42f, 0.97f, 0.70f, 0.73f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, -0.18f, 0, 0.28f, 0.16f, 0.36f, 0.16f, 0.90f, 0.58f, 0.62f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0.18f, 0, 0.28f, 0.16f, 0.36f, 0.16f, 0.90f, 0.58f, 0.62f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, -0.18f, 0, -0.28f, 0.16f, 0.36f, 0.16f, 0.90f, 0.58f, 0.62f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0.18f, 0, -0.28f, 0.16f, 0.36f, 0.16f, 0.90f, 0.58f, 0.62f, WHITE_TILE);
            }
            if (k == 2) { // 牛
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.55f, 0, 0.65f, 0.62f, 1.05f, 0.40f, 0.28f, 0.20f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.85f, 0.62f, 0.46f, 0.44f, 0.42f, 0.35f, 0.24f, 0.17f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, -0.22f, 0, 0.36f, 0.18f, 0.56f, 0.18f, 0.32f, 0.22f, 0.16f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0.22f, 0, 0.36f, 0.18f, 0.56f, 0.18f, 0.32f, 0.22f, 0.16f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, -0.22f, 0, -0.36f, 0.18f, 0.56f, 0.18f, 0.32f, 0.22f, 0.16f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0.22f, 0, -0.36f, 0.18f, 0.56f, 0.18f, 0.32f, 0.22f, 0.16f, WHITE_TILE);
            }
            if (k == 3) { // 羊
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.45f, 0, 0.68f, 0.56f, 0.92f, 0.93f, 0.93f, 0.91f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.72f, 0.54f, 0.40f, 0.38f, 0.40f, 0.86f, 0.74f, 0.66f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, -0.20f, 0, 0.30f, 0.16f, 0.46f, 0.16f, 0.80f, 0.70f, 0.62f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0.20f, 0, 0.30f, 0.16f, 0.46f, 0.16f, 0.80f, 0.70f, 0.62f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, -0.20f, 0, -0.30f, 0.16f, 0.46f, 0.16f, 0.80f, 0.70f, 0.62f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0.20f, 0, -0.30f, 0.16f, 0.46f, 0.16f, 0.80f, 0.70f, 0.62f, WHITE_TILE);
            }
            if (k == 4) { // 鸡
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.24f, 0, 0.36f, 0.32f, 0.46f, 0.96f, 0.96f, 0.96f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.46f, 0.24f, 0.22f, 0.26f, 0.22f, 0.96f, 0.96f, 0.96f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0.50f, 0.38f, 0.12f, 0.08f, 0.12f, 0.92f, 0.68f, 0.18f, WHITE_TILE);
            }
            if (k == 5) { // 僵尸
                ptr = pushBox(ptr, x, y, z, yaw, 0, 1.38f, 0, 0.48f, 0.48f, 0.48f, 0.38f, 0.62f, 0.34f, FACE_ZOMBIE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.70f, 0, 0.48f, 0.68f, 0.26f, 0.18f, 0.55f, 0.66f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, -0.34f, 1.12f, 0.28f, 0.20f, 0.20f, 0.62f, 0.38f, 0.62f, 0.34f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0.34f, 1.12f, 0.28f, 0.20f, 0.20f, 0.62f, 0.38f, 0.62f, 0.34f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0, 0, 0.44f, 0.70f, 0.24f, 0.26f, 0.24f, 0.56f, WHITE_TILE);
            }
            if (k == 6) { // 骷髅
                ptr = pushBox(ptr, x, y, z, yaw, 0, 1.38f, 0, 0.46f, 0.46f, 0.46f, 0.86f, 0.86f, 0.84f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.70f, 0, 0.40f, 0.68f, 0.20f, 0.82f, 0.82f, 0.80f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0, 0, 0.36f, 0.70f, 0.16f, 0.80f, 0.80f, 0.78f, WHITE_TILE);
            }
            if (k == 7) { // 苦力怕
                ptr = pushBox(ptr, x, y, z, yaw, 0, 1.22f, 0, 0.46f, 0.46f, 0.46f, 0.28f, 0.72f, 0.28f, FACE_CREEPER);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.42f, 0, 0.42f, 0.80f, 0.28f, 0.26f, 0.68f, 0.26f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0, 0.20f, 0.44f, 0.42f, 0.18f, 0.22f, 0.60f, 0.22f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0, -0.20f, 0.44f, 0.42f, 0.18f, 0.22f, 0.60f, 0.22f, WHITE_TILE);
            }
            if (k == 8) { // 蜘蛛
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.25f, -0.22f, 0.74f, 0.48f, 0.74f, 0.18f, 0.16f, 0.18f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0.24f, 0.42f, 0.48f, 0.40f, 0.44f, 0.24f, 0.16f, 0.18f, WHITE_TILE);
            }
            if (k == 9) { // 末影人
                ptr = pushBox(ptr, x, y, z, yaw, 0, 2.30f, 0, 0.46f, 0.46f, 0.46f, 0.10f, 0.10f, 0.12f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 1.45f, 0, 0.44f, 0.85f, 0.24f, 0.08f, 0.08f, 0.10f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0, 0, 0.34f, 1.45f, 0.16f, 0.08f, 0.08f, 0.10f, WHITE_TILE);
            }
            if (k == 10) { // 村民
                ptr = pushBox(ptr, x, y, z, yaw, 0, 1.38f, 0, 0.46f, 0.56f, 0.46f, 0.84f, 0.64f, 0.50f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0, 0, 0.52f, 1.38f, 0.34f, 0.52f, 0.36f, 0.22f, WHITE_TILE);
            }
            if (k == 11) { // 狼
                ptr = pushBox(ptr, x, y, z, yaw, 0, 0.28f, 0, 0.40f, 0.36f, 0.78f, 0.80f, 0.78f, 0.75f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0.40f, 0.48f, 0.34f, 0.34f, 0.34f, 0.84f, 0.82f, 0.79f, WHITE_TILE);
            }
            if (k == 12) { // 铁傀儡
                ptr = pushBox(ptr, x, y, z, yaw, 0, 2.15f, 0, 0.50f, 0.54f, 0.50f, 0.85f, 0.82f, 0.76f, WHITE_TILE);
                ptr = pushBox(ptr, x, y, z, yaw, 0, 1.10f, 0, 1.05f, 1.05f, 0.60f, 0.82f, 0.80f, 0.75f, WHITE_TILE);
                return pushBox(ptr, x, y, z, yaw, 0, 0, 0, 0.76f, 1.10f, 0.36f, 0.78f, 0.76f, 0.72f, WHITE_TILE);
            }
            if (k == 13) { // 掉落物
                return pushBox(ptr, x, y, z, yaw, 0, 0.16f, 0, 0.26f, 0.26f, 0.26f, 0.96f, 0.84f, 0.32f, WHITE_TILE);
            }
            // 默认：玩家立体模型（带 Steve 像素人脸）
            ptr = pushBox(ptr, x, y, z, yaw, 0, 1.38f, 0, 0.48f, 0.48f, 0.48f, 0.94f, 0.78f, 0.64f, FACE_STEVE);
            ptr = pushBox(ptr, x, y, z, yaw, 0, 0.70f, 0, 0.50f, 0.68f, 0.26f, 0.22f, 0.56f, 0.82f, WHITE_TILE);
            ptr = pushBox(ptr, x, y, z, yaw, -0.35f, 0.70f, 0, 0.20f, 0.66f, 0.22f, 0.22f, 0.56f, 0.82f, WHITE_TILE);
            ptr = pushBox(ptr, x, y, z, yaw, 0.35f, 0.70f, 0, 0.20f, 0.66f, 0.22f, 0.22f, 0.56f, 0.82f, WHITE_TILE);
            return pushBox(ptr, x, y, z, yaw, 0, 0, 0, 0.44f, 0.70f, 0.24f, 0.24f, 0.28f, 0.58f, WHITE_TILE);
        }

        private int pushBox(int ptr, float ox, float oy, float oz, float yaw,
                            float lx, float by, float lz, float w, float h, float d,
                            float r, float g, float b, int frontTile) {
            if (ptr + 36 * 9 > entScratch.length) return ptr;
            float cos = (float) Math.cos(yaw), sin = (float) Math.sin(yaw);
            float x0 = lx - w * 0.5f, x1 = lx + w * 0.5f;
            float z0 = lz - d * 0.5f, z1 = lz + d * 0.5f;
            float[][] c = {
                    {ox + x0 * cos - z0 * sin, oy + by, oz + x0 * sin + z0 * cos}, // 0: x0,0,z0
                    {ox + x1 * cos - z0 * sin, oy + by, oz + x1 * sin + z0 * cos}, // 1: x1,0,z0
                    {ox + x1 * cos - z1 * sin, oy + by, oz + x1 * sin + z1 * cos}, // 2: x1,0,z1
                    {ox + x0 * cos - z1 * sin, oy + by, oz + x0 * sin + z1 * cos}, // 3: x0,0,z1
                    {ox + x0 * cos - z0 * sin, oy + by + h, oz + x0 * sin + z0 * cos}, // 4: x0,h,z0
                    {ox + x1 * cos - z0 * sin, oy + by + h, oz + x1 * sin + z0 * cos}, // 5: x1,h,z0
                    {ox + x1 * cos - z1 * sin, oy + by + h, oz + x1 * sin + z1 * cos}, // 6: x1,h,z1
                    {ox + x0 * cos - z1 * sin, oy + by + h, oz + x0 * sin + z1 * cos}  // 7: x0,h,z1
            };
            int[][] fIdx = {
                    {4, 7, 6, 5}, // top
                    {3, 0, 1, 2}, // bottom
                    {2, 1, 5, 6}, // +x
                    {0, 3, 7, 4}, // -x
                    {3, 2, 6, 7}, // +z (front)
                    {1, 0, 4, 5}  // -z
            };
            float[] fShade = {1.0f, 0.6f, 0.8f, 0.75f, 0.92f, 0.85f};
            float[] uv = new float[4];
            for (int f = 0; f < 6; f++) {
                int tile = (f == 4) ? frontTile : WHITE_TILE;
                tileUv(tile, uv);
                float s = fShade[f];
                float cr = (tile == WHITE_TILE ? r : 1f) * s;
                float cg = (tile == WHITE_TILE ? g : 1f) * s;
                float cb = (tile == WHITE_TILE ? b : 1f) * s;
                for (int k = 0; k < 6; k++) {
                    int vi = QUAD_IDX[k];
                    float[] p = c[fIdx[f][vi]];
                    int[] q = QUAD_UV[vi];
                    entScratch[ptr++] = p[0];
                    entScratch[ptr++] = p[1];
                    entScratch[ptr++] = p[2];
                    entScratch[ptr++] = cr;
                    entScratch[ptr++] = cg;
                    entScratch[ptr++] = cb;
                    entScratch[ptr++] = 1f;
                    entScratch[ptr++] = q[0] != 0 ? uv[2] : uv[0];
                    entScratch[ptr++] = q[1] != 0 ? uv[3] : uv[1];
                }
            }
            return ptr;
        }

        private int loadAtlasTexture() {
            int[] tex = new int[1];
            GLES20.glGenTextures(1, tex, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            try (InputStream is = appCtx.getAssets().open("ui/blocks_atlas.png")) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inScaled = false;
                Bitmap bmp = BitmapFactory.decodeStream(is, null, opts);
                if (bmp != null) {
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
                    bmp.recycle();
                }
            } catch (Exception ignored) {}
            return tex[0];
        }

        private static int compileShader(int type, String src) {
            int sh = GLES20.glCreateShader(type);
            GLES20.glShaderSource(sh, src);
            GLES20.glCompileShader(sh);
            return sh;
        }

        private static void tileUv(int idx, float[] out) {
            int col = idx % ATLAS_COLS;
            int row = idx / ATLAS_COLS;
            float pad = 0.0015f;
            out[0] = (float) col / ATLAS_COLS + pad;
            out[1] = (float) row / ATLAS_ROWS + pad;
            out[2] = (float) (col + 1) / ATLAS_COLS - pad;
            out[3] = (float) (row + 1) / ATLAS_ROWS - pad;
        }

        private static float alphaFor(int cat) {
            if (cat == 5) return 0.76f;
            if (cat == 13) return 0.65f;
            if (cat == 38) return 0.78f;
            return 1.0f;
        }

        private static int tileFor(int cat, int dir) {
            switch (cat) {
                case 1: return dir == 0 ? 0 : (dir == 1 ? 2 : 1);
                case 2: return 2;
                case 3: return 3;
                case 4: return 4;
                case 5: return 5;
                case 6: return 6;
                case 7: return 7;
                case 8: return 8;
                case 9: return (dir == 0 || dir == 1) ? 10 : 9;
                case 10: return 11;
                case 11: return 12;
                case 12: return 13;
                case 13: return 14;
                case 14: return 15;
                case 15: return 16;
                case 16: return 17;
                case 17: return 18;
                case 18: return 19;
                case 19: return 20;
                case 20: return 21;
                case 21: return 24;
                case 23: return 25;
                case 24: return 26;
                case 25: return 27;
                case 26: return 28;
                case 27: return 29;
                case 28: return 22;
                case 29: return dir == 0 ? 61 : (dir == 1 ? 30 : 63); // 活塞
                case 30: return dir == 0 ? 62 : (dir == 1 ? 30 : 63); // 粘性活塞
                case 31: return 60; // TNT
                case 32: return 30;
                case 33: return 31;
                case 34: return (dir == 0 || dir == 1) ? 10 : 32;
                case 35: return 33;
                case 36: return (dir == 0 || dir == 1) ? 10 : 34;
                case 37: return 35;
                case 38: return 36;
                case 39: return 37;
                case 40: return 38;
                case 41: return 39;
                case 42: return 40;
                case 43: return 41;
                case 44: return 42;
                case 45: return 43;
                case 48: case 49: case 50: case 51: case 52: case 53:
                case 54: case 55: case 56: case 57: case 58: case 59:
                    return cat;
                default: return 22;
            }
        }

        private static float[] skyForTime(String slot) {
            if ("night".equals(slot)) return new float[]{0.07f, 0.10f, 0.18f};
            if ("midnight".equals(slot)) return new float[]{0.04f, 0.06f, 0.12f};
            if ("noon".equals(slot)) return new float[]{0.53f, 0.74f, 0.96f};
            return new float[]{0.60f, 0.78f, 0.94f};
        }
    }
}
