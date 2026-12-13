package com.blockpanel.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.PowerManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.mccontroller.mc.Json;
import com.mccontroller.mc.McControllerClient;
import com.mccontroller.mc.ProtocolMap;
import com.mccontroller.mc.ServerPinger;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements McControllerClient.Listener {

    private WebView webView;
    private McControllerClient mcClient;
    private SharedPreferences prefs;
    private PowerManager.WakeLock wakeLock;
    private final ExecutorService ioPool = Executors.newCachedThreadPool();
    private volatile boolean pageReady = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("blockpanel_prefs", Context.MODE_PRIVATE);

        try {
            String protoJson = readAssetText("protocol_map.json");
            ProtocolMap protocolMap = new ProtocolMap(protoJson);
            mcClient = new McControllerClient(protocolMap, this);
        } catch (Exception e) {
            throw new RuntimeException("Failed to load protocol_map.json", e);
        }

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#111418"));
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

        setContentView(webView);
        webView.loadUrl("https://appassets.blockpanel.local/ui/index.html");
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
            pushJsEvent("state", mcClient.getSnapshot());
        }
    }

    private String readAssetText(String path) throws Exception {
        try (InputStream in = getAssets().open(path)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private synchronized void updateWakeLock(boolean active) {
        try {
            if (active) {
                if (wakeLock == null) {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BlockPanel:McConnection");
                        wakeLock.setReferenceCounted(false);
                    }
                }
                if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(4 * 60 * 60 * 1000L);
            } else if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onStateChanged(Map<String, Object> snapshot) {
        String st = Json.str(snapshot, "state", "disconnected");
        updateWakeLock("online".equals(st) || "connecting".equals(st));
        pushJsEvent("state", snapshot);
    }

    @Override
    public void onTerminalLine(Map<String, Object> entry) {
        pushJsEvent("terminal", entry);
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
                    // 连接中按返回键退到后台而不是强杀连接
                    Map<String, Object> snap = mcClient.getSnapshot();
                    String st = Json.str(snap, "state", "disconnected");
                    if ("online".equals(st) || "connecting".equals(st)) {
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
        updateWakeLock(false);
        if (mcClient != null) mcClient.shutdown();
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
        }

        @JavascriptInterface
        public String getState() {
            return Json.stringify(mcClient.getSnapshot());
        }

        @JavascriptInterface
        public void pingServer(final String reqId, final String rawHost, final int rawPort) {
            ioPool.execute(() -> {
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("reqId", reqId);
                try {
                    HostPort hp = parseHostPort(rawHost, rawPort);
                    ServerPinger.PingResult pr = mcClient.pingOnly(hp.host, hp.port);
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
                    mcClient.connect(cfg);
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
            ioPool.execute(() -> mcClient.disconnect());
        }

        @JavascriptInterface
        public void execCommand(final String reqId, final String command) {
            ioPool.execute(() -> {
                Map<String, Object> res = mcClient.execCommand(command, 2500);
                res.put("reqId", reqId);
                res.put("command", command);
                pushJsEvent("execResult", res);
            });
        }

        @JavascriptInterface
        public void clearTerminal() {
            mcClient.clearTerminal();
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
