package com.blockpanel.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.blockpanel.app.ai.AiAssistantClient;
import com.blockpanel.app.gl.NativePovView;
import com.blockpanel.app.keepalive.KeepAliveConfig;
import com.blockpanel.app.keepalive.KeepAliveManager;
import com.blockpanel.app.keepalive.PlayerNotificationHelper;
import com.mccontroller.mc.Json;
import com.mccontroller.mc.McControllerClient;
import com.mccontroller.mc.ServerPinger;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements McSessionHolder.UiCallback {

    private static final int REQ_POST_NOTIFICATIONS = 3301;

    private FrameLayout rootLayout;
    private WebView webView;
    private NativePovView nativePovView;
    private volatile boolean nativePovActive = false;
    private volatile int lastThemeBgColor = Color.parseColor("#F7F3E8");
    private McSessionHolder session;
    private SharedPreferences prefs;
    private final ExecutorService ioPool = Executors.newCachedThreadPool();
    private volatile boolean pageReady = false;
    private volatile String pendingTab = null;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("blockpanel_prefs", Context.MODE_PRIVATE);
        PlayerNotificationHelper.ensureChannels(this);

        session = McSessionHolder.get(this);
        session.setUiListener(this);

        if (getIntent() != null) {
            pendingTab = getIntent().getStringExtra("open_tab");
        }

        webView = new WebView(this);
        // 关键：WebView 从创建起即保持透明底色，由外层 rootLayout 承担主题底色，
        // 确保 Android 10/华为 WebView 开启 3D 透传时不会残留不透明白底遮挡 NativePovView
        webView.setBackgroundColor(Color.TRANSPARENT);
        applySystemBars("#F7F3E8", "#FFFFFF");
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);

        webView.addJavascriptInterface(new Bridge(), "BlockPanel");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new PanelWebViewClient());

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(lastThemeBgColor);
        nativePovView = new NativePovView(this, session);
        nativePovView.setVisibility(View.GONE);
        rootLayout.addView(nativePovView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);
        webView.loadUrl("https://appassets.blockpanel.local/ui/index.html");

        // Android 13+ 首次启动且开启通知时主动请求通知权限
        maybePromptNotificationPerm();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            String tab = intent.getStringExtra("open_tab");
            if (tab != null && !tab.isEmpty()) {
                if (pageReady) pushJsEvent("openTab", tab);
                else pendingTab = tab;
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (session != null) session.setUiListener(this);
        if (nativePovView != null && nativePovActive) nativePovView.onResume();
        if (pageReady) {
            pushJsEvent("state", session.getSnapshot());
            pushJsEvent("keepAliveInfo", KeepAliveManager.getDiagnostics(this));
        }
    }

    @Override
    protected void onPause() {
        if (nativePovView != null && nativePovActive) nativePovView.onPause();
        super.onPause();
    }

    private void maybePromptNotificationPerm() {
        if (Build.VERSION.SDK_INT < 33) return;
        KeepAliveConfig cfg = KeepAliveConfig.load(this);
        if (!cfg.notifyPlayerJoin && !cfg.keepAliveEnabled) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            if (!prefs.getBoolean("asked_notif_perm", false)) {
                prefs.edit().putBoolean("asked_notif_perm", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            pushJsEvent("keepAliveInfo", KeepAliveManager.getDiagnostics(this));
        }
    }

    private final class PanelWebViewClient extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            android.net.Uri uri = request.getUrl();
            if (uri != null && "appassets.blockpanel.local".equals(uri.getHost())) {
                String path = uri.getPath();
                if (path != null) {
                    if (path.startsWith("/")) path = path.substring(1);
                    if (path.isEmpty()) path = "ui/index.html";
                    try {
                        InputStream is = getAssets().open(path);
                        String mime = "application/octet-stream";
                        if (path.endsWith(".html")) mime = "text/html";
                        else if (path.endsWith(".css")) mime = "text/css";
                        else if (path.endsWith(".js")) mime = "application/javascript";
                        else if (path.endsWith(".json")) mime = "application/json";
                        else if (path.endsWith(".png")) mime = "image/png";
                        return new WebResourceResponse(mime, "UTF-8", is);
                    } catch (Exception ignored) {}
                }
            }
            return super.shouldInterceptRequest(view, request);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            pageReady = true;
            pushJsEvent("state", session.getSnapshot());
            pushJsEvent("keepAliveInfo", KeepAliveManager.getDiagnostics(MainActivity.this));
            pushJsEvent("creativeLog", session.getCreativeLog());
            if (pendingTab != null) {
                String t = pendingTab;
                pendingTab = null;
                pushJsEvent("openTab", t);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void applyFullscreen(final boolean enable, final boolean landscape) {
        runOnUiThread(() -> {
            try {
                Window win = getWindow();
                if (win == null) return;
                if (enable) {
                    setRequestedOrientation(landscape
                            ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.view.WindowInsetsController ic = win.getInsetsController();
                        if (ic != null) {
                            ic.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                            ic.hide(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
                        }
                    } else {
                        View decor = win.getDecorView();
                        decor.setSystemUiVisibility(
                                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        );
                    }
                } else {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.view.WindowInsetsController ic = win.getInsetsController();
                        if (ic != null) {
                            ic.show(android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars());
                            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                            ic.setSystemBarsAppearance(light, light);
                        }
                    } else if (Build.VERSION.SDK_INT >= 23) {
                        View decor = win.getDecorView();
                        int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        decor.setSystemUiVisibility(flags);
                    } else {
                        win.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
                    }
                }
            } catch (Exception ignored) {}
        });
    }

    @SuppressWarnings("deprecation")
    private void applySystemBars(final String statusHex, final String navHex) {
        runOnUiThread(() -> {
            try {
                Window win = getWindow();
                if (win == null) return;
                int sColor = Color.parseColor(statusHex);
                int nColor = Color.parseColor(navHex);
                lastThemeBgColor = sColor;
                win.setStatusBarColor(sColor);
                win.setNavigationBarColor(nColor);
                if (rootLayout != null) rootLayout.setBackgroundColor(sColor);
                if (Build.VERSION.SDK_INT >= 30) {
                    android.view.WindowInsetsController ic = win.getInsetsController();
                    if (ic != null) {
                        int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        ic.setSystemBarsAppearance(light, light);
                    }
                } else if (Build.VERSION.SDK_INT >= 23) {
                    View decor = win.getDecorView();
                    int flags = decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    decor.setSystemUiVisibility(flags);
                }
            } catch (Exception ignored) {}
        });
    }

    @Override
    public void onStateChanged(Map<String, Object> snapshot) {
        pushJsEvent("state", snapshot);
    }

    @Override
    public void onTerminalLine(Map<String, Object> entry) {
        pushJsEvent("terminal", entry);
    }

    @Override
    public void onPlayerJoined(String username, int onlineCount) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("username", username);
        ev.put("onlineCount", onlineCount);
        pushJsEvent("playerJoined", ev);
    }

    @Override
    public void onKeywordMatched(String keyword, String text) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("keyword", keyword);
        ev.put("text", text);
        pushJsEvent("keywordMatched", ev);
    }

    @Override
    public void onCreativeRecorded(Map<String, Object> record) {
        pushJsEvent("creativeRecorded", record);
        pushJsEvent("creativeLog", session.getCreativeLog());
    }

    @Override
    public void onAiWakeLog(Map<String, Object> log) {
        pushJsEvent("aiWakeLog", log);
    }

    @Override
    public void onAiPendingConfirm(Map<String, Object> pending) {
        pushJsEvent("aiPendingConfirm", pending);
    }

    private void pushJsEvent(String type, Object payload) {
        if (!pageReady || webView == null) return;
        final String js = "window.__bpEvent && window.__bpEvent("
                + Json.stringify(type) + ","
                + Json.stringify(payload) + ");";
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
        });
    }

    @Override
    public void onBackPressed() {
        if (webView != null && pageReady) {
            webView.evaluateJavascript("window.__bpBack && window.__bpBack()", val -> {
                if (!"true".equals(val)) {
                    // 连接中按返回键退到后台继续保活，不强杀连接
                    Map<String, Object> snap = session.getSnapshot();
                    String st = Json.str(snap, "state", "disconnected");
                    if ("online".equals(st) || "connecting".equals(st) || "reconnecting".equals(st)) {
                        moveTaskToBack(true);
                    } else {
                        super.onBackPressed();
                    }
                }
            });
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        // 仅解绑 UI 回调，保持 McSessionHolder 与后台保活服务继续运行
        if (session != null) session.setUiListener(null);
        if (nativePovView != null) {
            nativePovView.release();
            nativePovView = null;
        }
        ioPool.shutdownNow();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    public final class Bridge {
        @JavascriptInterface
        public String loadData(String key) {
            return prefs.getString(key, "");
        }

        @JavascriptInterface
        public void saveData(String key, String value) {
            prefs.edit().putString(key, value == null ? "" : value).apply();
            if ("appPrefs".equals(key)) {
                KeepAliveManager.refreshConfig(MainActivity.this);
                pushJsEvent("keepAliveInfo", KeepAliveManager.getDiagnostics(MainActivity.this));
            }
        }

        @JavascriptInterface
        public String getState() {
            return Json.stringify(session.getSnapshot());
        }

        @JavascriptInterface
        public String getKeepAliveInfo() {
            return Json.stringify(KeepAliveManager.getDiagnostics(MainActivity.this));
        }

        @JavascriptInterface
        public void requestNotificationPerm() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
                } else {
                    KeepAliveManager.openNotificationSettings(MainActivity.this);
                }
            });
        }

        @JavascriptInterface
        public void requestIgnoreBatteryOpt() {
            runOnUiThread(() -> KeepAliveManager.requestIgnoreBatteryOptimizations(MainActivity.this));
        }

        @JavascriptInterface
        public void openOemAutoStart() {
            runOnUiThread(() -> KeepAliveManager.openOemAutoStartSettings(MainActivity.this));
        }

        @JavascriptInterface
        public boolean sendTestNotification() {
            return PlayerNotificationHelper.notifyPlayerJoined(
                    MainActivity.this,
                    session.getActiveServerName(),
                    "Steve",
                    Math.max(1, Json.num(session.getSnapshot(), "onlinePlayers", 1))
            );
        }

        @JavascriptInterface
        public void pingServer(final String reqId, final String rawHost, final int rawPort) {
            ioPool.execute(() -> {
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("reqId", reqId);
                try {
                    HostPort hp = parseHostPort(rawHost, rawPort);
                    ServerPinger.PingResult pr = session.pingOnly(hp.host, hp.port);
                    res.put("ok", true);
                    res.put("server", pr.toMap());
                } catch (Exception e) {
                    res.put("ok", false);
                    res.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                }
                pushJsEvent("pingResult", res);
            });
        }

        @JavascriptInterface
        public void connect(final String configJson) {
            ioPool.execute(() -> {
                try {
                    Map<String, Object> m = Json.parseObject(configJson);
                    HostPort hp = parseHostPort(Json.str(m, "host", "127.0.0.1"), Json.num(m, "port", 25565));
                    McControllerClient.Config cfg = new McControllerClient.Config();
                    cfg.host = hp.host;
                    cfg.port = hp.port;
                    cfg.username = Json.str(m, "username", "AdminBot").trim();
                    if (cfg.username.isEmpty()) cfg.username = "AdminBot";
                    cfg.authmePassword = Json.str(m, "authmePassword", "");
                    cfg.version = Json.str(m, "version", "auto");
                    cfg.loader = Json.str(m, "loader", "auto");
                    cfg.autoReconnect = Json.bool(m, "autoReconnect", true);
                    cfg.viewDistance = Math.max(2, Math.min(12, Json.num(m, "viewDistance", 2)));
                    String srvName = Json.str(m, "name", hp.host);
                    session.connect(cfg, srvName);
                    pushJsEvent("keepAliveInfo", KeepAliveManager.getDiagnostics(MainActivity.this));
                } catch (Exception e) {
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("ts", "--:--:--");
                    err.put("kind", "warn");
                    err.put("text", "配置解析失败: " + e.getMessage());
                    pushJsEvent("terminal", err);
                }
            });
        }

        @JavascriptInterface
        public void disconnect() {
            ioPool.execute(() -> {
                session.disconnect();
                pushJsEvent("keepAliveInfo", KeepAliveManager.getDiagnostics(MainActivity.this));
            });
        }

        @JavascriptInterface
        public void execCommand(final String reqId, final String command) {
            ioPool.execute(() -> {
                Map<String, Object> res = session.execCommand(command, 2500);
                res.put("reqId", reqId);
                res.put("command", command);
                pushJsEvent("execResult", res);
            });
        }

        @JavascriptInterface
        public void clearTerminal() {
            session.clearTerminal();
        }

        @JavascriptInterface
        public boolean deleteTerminalEntry(String id) {
            return session.deleteTerminalEntry(id);
        }

        @JavascriptInterface
        public String getCreativeLog() {
            return Json.stringify(session.getCreativeLog());
        }

        @JavascriptInterface
        public boolean deleteCreativeLogEntry(String id) {
            boolean ok = session.deleteCreativeLogEntry(id);
            if (ok) pushJsEvent("creativeLog", session.getCreativeLog());
            return ok;
        }

        @JavascriptInterface
        public void clearCreativeLog() {
            session.clearCreativeLog();
            pushJsEvent("creativeLog", session.getCreativeLog());
        }

        @JavascriptInterface
        public void startSpectate(final String username) {
            ioPool.execute(() -> session.startSpectate(username));
        }

        @JavascriptInterface
        public void stopSpectate() {
            ioPool.execute(() -> session.stopSpectate());
        }

        @JavascriptInterface
        public String getPovSnapshot(long clientMeshVer, boolean forceMesh, int maxRenderChunks) {
            return Json.stringify(session.getPovSnapshot(clientMeshVer, forceMesh, maxRenderChunks));
        }

        @JavascriptInterface
        public String getPovHudSnapshot(int maxRenderChunks) {
            return Json.stringify(session.getPovHudSnapshot(maxRenderChunks));
        }

        @JavascriptInterface
        public void configureNativePov(final String target, final boolean controlSelf, final int maxChunks, final boolean freeLook) {
            runOnUiThread(() -> {
                if (nativePovView == null) return;
                nativePovActive = true;
                if (webView != null) {
                    webView.setBackgroundColor(Color.TRANSPARENT);
                    webView.invalidate();
                }
                nativePovView.configure(target, controlSelf, maxChunks, freeLook);
                if (nativePovView.getVisibility() != View.VISIBLE) {
                    nativePovView.setVisibility(View.VISIBLE);
                    nativePovView.setActive(true);
                }
            });
        }

        @JavascriptInterface
        public void setNativePovBounds(final float leftCss, final float topCss, final float widthCss, final float heightCss, final boolean fullscreen) {
            runOnUiThread(() -> {
                if (nativePovView == null) return;
                FrameLayout.LayoutParams lp;
                if (fullscreen) {
                    lp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                } else {
                    float d = getResources().getDisplayMetrics().density;
                    int w = Math.max(1, Math.round(widthCss * d));
                    int h = Math.max(1, Math.round(heightCss * d));
                    lp = new FrameLayout.LayoutParams(w, h);
                    lp.leftMargin = Math.max(0, Math.round(leftCss * d));
                    lp.topMargin = Math.max(0, Math.round(topCss * d));
                }
                nativePovView.setLayoutParams(lp);
            });
        }

        @JavascriptInterface
        public void nudgeNativeFreeLook(float dYaw, float dPitch) {
            if (nativePovView != null) nativePovView.nudgeFreeLook(dYaw, dPitch);
        }

        @JavascriptInterface
        public void stopNativePov() {
            runOnUiThread(() -> {
                nativePovActive = false;
                if (nativePovView != null) {
                    nativePovView.setActive(false);
                    nativePovView.setVisibility(View.GONE);
                }
                if (webView != null) webView.invalidate();
            });
        }

        @JavascriptInterface
        public void moveSelf(double forward, double strafe, boolean jump, boolean sneak, boolean sprint, boolean flying, boolean autoJump, float yawDelta, float pitchDelta) {
            ioPool.execute(() -> session.moveSelf(forward, strafe, jump, sneak, sprint, flying, autoJump, yawDelta, pitchDelta));
        }

        @JavascriptInterface
        public boolean setCreativeSlot(int slotIdx, int itemId, int count) {
            return session.setCreativeSlot(slotIdx, itemId, count);
        }

        @JavascriptInterface
        public String getCreativeCatalog() {
            return Json.stringify(session.getCreativeCatalog());
        }

        @JavascriptInterface
        public void selectHotbarSlot(int slot) {
            ioPool.execute(() -> session.selectHotbarSlot(slot));
        }

        @JavascriptInterface
        public void performAction(boolean useItem) {
            ioPool.execute(() -> session.performAction(useItem));
        }

        @JavascriptInterface
        public void performBedrockAction(int mode) {
            ioPool.execute(() -> session.performBedrockAction(mode));
        }

        @JavascriptInterface
        public void performBedrockRayAction(int mode, double rx, double ry, double rz) {
            ioPool.execute(() -> session.performBedrockRayAction(mode, rx, ry, rz));
        }

        @JavascriptInterface
        public void quickMoveInventorySlot(int slotIdx) {
            ioPool.execute(() -> session.quickMoveInventorySlot(slotIdx));
        }

        @JavascriptInterface
        public void setSystemBars(String statusHex, String navHex) {
            applySystemBars(statusHex, navHex);
        }

        @JavascriptInterface
        public void setFullscreen(boolean enable, boolean landscape) {
            applyFullscreen(enable, landscape);
        }

        @SuppressWarnings("unchecked")
        @JavascriptInterface
        public void aiRequest(final String reqId, final String payloadJson) {
            ioPool.execute(() -> {
                long t0 = System.currentTimeMillis();
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("reqId", reqId);
                try {
                    Map<String, Object> req = Json.parseObject(payloadJson);
                    String baseUrl = Json.str(req, "baseUrl", "");
                    String apiKey = Json.str(req, "apiKey", "");
                    String model = Json.str(req, "model", "");
                    Object msgObj = req.get("messages");
                    if (!(msgObj instanceof List)) {
                        throw new IllegalArgumentException("缺少 messages 参数");
                    }
                    double temp = 0.25;
                    Object tObj = req.get("temperature");
                    if (tObj instanceof Number) temp = ((Number) tObj).doubleValue();
                    int timeoutMs = Json.num(req, "timeoutMs", 45000);
                    String content = AiAssistantClient.chatCompletion(
                            baseUrl, apiKey, model, (List<Object>) msgObj, temp, timeoutMs);
                    res.put("ok", true);
                    res.put("content", content);
                    res.put("latencyMs", System.currentTimeMillis() - t0);
                } catch (Exception e) {
                    res.put("ok", false);
                    res.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                    res.put("latencyMs", System.currentTimeMillis() - t0);
                }
                pushJsEvent("aiResult", res);
            });
        }

        // ---------- 本地 SQLite + FTS5 长期记忆库桥接 ----------
        @JavascriptInterface
        public String listMemories(String profileId, String category) {
            try {
                return Json.stringify(session.getMemoryStore().listMemories(profileId, category));
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public String searchMemories(String profileId, String query, int limit) {
            try {
                return Json.stringify(session.getMemoryStore().searchMemories(profileId, query, limit));
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public String upsertMemory(String itemJson) {
            try {
                Map<String, Object> item = Json.parseObject(itemJson);
                Map<String, Object> saved = session.getMemoryStore().upsertMemory(item);
                return Json.stringify(saved);
            } catch (Exception e) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("ok", false);
                err.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                return Json.stringify(err);
            }
        }

        @JavascriptInterface
        public boolean deleteMemory(String id) {
            try {
                return session.getMemoryStore().deleteMemory(id);
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public boolean clearMemories(String profileId) {
            try {
                return session.getMemoryStore().clearMemories(profileId);
            } catch (Exception e) {
                return false;
            }
        }

        // ---------- 后台三级唤醒引擎：待确认高危指令与正则干测 ----------
        @JavascriptInterface
        public String getPendingAiActions() {
            try {
                return Json.stringify(session.getAiWakeEngine().getPendingAiActions());
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public String resolvePendingAiAction(String actionId, boolean approve) {
            try {
                return Json.stringify(session.getAiWakeEngine().resolvePendingAiAction(actionId, approve));
            } catch (Exception e) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("ok", false);
                err.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                return Json.stringify(err);
            }
        }

        @JavascriptInterface
        public String dryRunTriggerRegex(String regexOrKeywordsJson, int limit) {
            try {
                return Json.stringify(session.getAiWakeEngine().dryRunTriggerRegex(regexOrKeywordsJson, limit));
            } catch (Exception e) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("ok", false);
                err.put("valid", false);
                err.put("matchCount", 0);
                err.put("sampleMatches", java.util.Collections.emptyList());
                err.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                return Json.stringify(err);
            }
        }

        @JavascriptInterface
        public boolean sendAiNotification(String title, String body, boolean urgent) {
            return PlayerNotificationHelper.notifyAiAlert(
                    MainActivity.this,
                    session.getActiveServerName(),
                    title,
                    body,
                    urgent
            );
        }
    }

    private static final class HostPort {
        final String host;
        final int port;
        HostPort(String h, int p) { this.host = h; this.port = p; }
    }

    private static HostPort parseHostPort(String rawHost, int rawPort) {
        String h = rawHost == null ? "127.0.0.1" : rawHost.trim();
        int p = (rawPort > 0 && rawPort <= 65535) ? rawPort : 25565;
        int colon = h.lastIndexOf(':');
        if (colon > 0 && !h.contains("]")) {
            try {
                p = Integer.parseInt(h.substring(colon + 1).trim());
                h = h.substring(0, colon).trim();
            } catch (NumberFormatException ignored) {}
        }
        return new HostPort(h, p);
    }
}
