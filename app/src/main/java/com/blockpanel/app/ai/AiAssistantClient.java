package com.blockpanel.app.ai;

import com.mccontroller.mc.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 零依赖 OpenAI 兼容 Chat Completions 客户端（支持 DeepSeek / OpenAI / 硅基流动 / 阿里云百炼 / 智谱 / Ollama 等）。
 */
public final class AiAssistantClient {

    private AiAssistantClient() {}

    public static String normalizeEndpoint(String rawBaseUrl) {
        String s = rawBaseUrl == null ? "" : rawBaseUrl.trim();
        if (s.isEmpty()) s = "https://api.deepseek.com/v1";
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.endsWith("/chat/completions")) return s;
        return s + "/chat/completions";
    }

    @SuppressWarnings("unchecked")
    public static String chatCompletion(
            String baseUrl,
            String apiKey,
            String model,
            List<Object> messages,
            double temperature,
            int timeoutMs
    ) throws IOException {
        String endpoint = normalizeEndpoint(baseUrl);
        String mdl = (model == null || model.trim().isEmpty()) ? "deepseek-chat" : model.trim();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", mdl);
        body.put("messages", messages);
        body.put("temperature", temperature);
        body.put("stream", false);

        byte[] payload = Json.stringify(body).getBytes(StandardCharsets.UTF_8);

        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(Math.max(5000, timeoutMs));
        conn.setReadTimeout(Math.max(15000, timeoutMs));
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "BlockPanel/1.17.0");
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
        }

        try {
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String respText = readAllUtf8(is);

            if (code < 200 || code >= 300) {
                String errDetail = extractApiError(respText);
                throw new IOException("HTTP " + code + (errDetail.isEmpty() ? "" : ": " + errDetail));
            }

            Map<String, Object> root = Json.parseObject(respText);
            Object choicesObj = root.get("choices");
            if (choicesObj instanceof List) {
                List<Object> choices = (List<Object>) choicesObj;
                if (!choices.isEmpty() && choices.get(0) instanceof Map) {
                    Map<String, Object> first = (Map<String, Object>) choices.get(0);
                    Object msgObj = first.get("message");
                    if (msgObj instanceof Map) {
                        Object content = ((Map<String, Object>) msgObj).get("content");
                        if (content != null) return String.valueOf(content);
                    }
                }
            }
            throw new IOException("模型返回格式异常，未找到 choices[0].message.content");
        } finally {
            conn.disconnect();
        }
    }

    @SuppressWarnings("unchecked")
    private static String extractApiError(String body) {
        if (body == null || body.trim().isEmpty()) return "";
        try {
            Map<String, Object> obj = Json.parseObject(body);
            Object err = obj.get("error");
            if (err instanceof Map) {
                Object msg = ((Map<String, Object>) err).get("message");
                if (msg != null) return String.valueOf(msg);
            } else if (err != null) {
                return String.valueOf(err);
            }
            Object msg = obj.get("message");
            if (msg != null) return String.valueOf(msg);
        } catch (Exception ignored) {}
        String trimmed = body.trim();
        return trimmed.length() > 180 ? trimmed.substring(0, 180) + "..." : trimmed;
    }

    private static String readAllUtf8(InputStream is) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
