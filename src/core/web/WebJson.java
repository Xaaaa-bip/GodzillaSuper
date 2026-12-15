package core.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import io.undertow.util.PathTemplateMatch;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared JSON serialization, HTTP body parsing, and Undertow response helpers.
 */
public final class WebJson {

    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_JSON_BYTES = 16 * 1024 * 1024;

    private WebJson() {
    }

    public static void sendOk(HttpServerExchange exchange, Object data) {
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("ok", true);
        env.put("data", data);
        sendRawJson(exchange, 200, GSON.toJson(env));
    }

    public static void sendError(HttpServerExchange exchange, int status, String code, String message) {
        sendError(exchange, status, code, message, null);
    }

    public static void sendError(HttpServerExchange exchange, int status, String code, String message, Map<String, Object> extra) {
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("ok", false);
        env.put("code", code == null ? "ERROR" : code);
        env.put("error", message == null ? "Unknown error" : message);
        if (extra != null && !extra.isEmpty()) {
            env.putAll(extra);
        }
        sendRawJson(exchange, status, GSON.toJson(env));
    }

    public static void sendRawJson(HttpServerExchange exchange, int status, String json) {
        exchange.setStatusCode(status);
        exchange.getResponseHeaders().put(Headers.CONTENT_TYPE, "application/json; charset=UTF-8");
        exchange.getResponseSender().send(json, StandardCharsets.UTF_8);
    }

    public static JsonObject readJsonBody(HttpServerExchange exchange) throws IOException {
        return readJsonBody(exchange, MAX_JSON_BYTES);
    }

    public static JsonObject readJsonBody(HttpServerExchange exchange, int maxBytes) throws IOException {
        if (exchange.isInIoThread()) {
            throw new IllegalStateException("Must dispatch to worker thread before reading body");
        }
        int limit = Math.max(256, Math.min(maxBytes, MAX_JSON_BYTES));
        long declared = exchange.getRequestContentLength();
        if (declared > limit) {
            throw new IllegalArgumentException("JSON payload exceeds " + limit + " byte limit");
        }
        exchange.startBlocking();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[Math.min(8192, limit)];
        int total = 0;
        try (InputStream in = exchange.getInputStream()) {
            int r;
            while ((r = in.read(buf)) != -1) {
                total += r;
                if (total > limit) {
                    throw new IllegalArgumentException("JSON payload exceeds " + limit + " byte limit");
                }
                out.write(buf, 0, r);
            }
        }
        String raw = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) {
            return new JsonObject();
        }
        JsonElement el = JsonParser.parseString(raw);
        if (!el.isJsonObject()) {
            throw new IllegalArgumentException("Expected JSON object body");
        }
        return el.getAsJsonObject();
    }

    public static String str(JsonObject obj, String key, String def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        return obj.get(key).getAsString();
    }

    public static int intVal(JsonObject obj, String key, int def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            try {
                return Integer.parseInt(obj.get(key).getAsString().trim());
            } catch (Exception ignored) {
                return def;
            }
        }
    }

    public static boolean boolVal(JsonObject obj, String key, boolean def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return Boolean.parseBoolean(obj.get(key).getAsString().trim());
        }
    }

    public static String queryParam(HttpServerExchange exchange, String name) {
        Deque<String> dq = exchange.getQueryParameters().get(name);
        return (dq == null || dq.isEmpty()) ? null : dq.peekFirst();
    }

    public static String pathParam(HttpServerExchange exchange, String name) {
        PathTemplateMatch match = exchange.getAttachment(PathTemplateMatch.ATTACHMENT_KEY);
        if (match == null) return null;
        return match.getParameters().get(name);
    }

    public static String getClientIp(HttpServerExchange exchange) {
        return getClientIp(exchange, false);
    }

    public static String getClientIp(HttpServerExchange exchange, boolean trustLoopbackProxy) {
        InetSocketAddress addr = exchange.getSourceAddress();
        if (addr == null || addr.getAddress() == null) {
            return "unknown";
        }
        if (trustLoopbackProxy && addr.getAddress().isLoopbackAddress()) {
            String realIp = exchange.getRequestHeaders().getFirst("X-Real-IP");
            if (isSafeIpToken(realIp)) {
                return realIp.trim();
            }
            String xff = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
            if (xff != null && !xff.trim().isEmpty()) {
                String[] parts = xff.split(",");
                for (int i = parts.length - 1; i >= 0; i--) {
                    String candidate = parts[i].trim();
                    if (isSafeIpToken(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return addr.getAddress().getHostAddress();
    }

    private static boolean isSafeIpToken(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.length() < 2 || t.length() > 64) return false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F') || c == '.' || c == ':';
            if (!ok) return false;
        }
        return true;
    }
}
