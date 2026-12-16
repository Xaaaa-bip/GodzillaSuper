package core.web.harness;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.harness.HarnessModels.ExternalMcpServerConfig;
import core.web.harness.HarnessModels.HarnessTool;
import core.web.harness.HarnessModels.OutputSink;
import core.web.harness.HarnessModels.RunCancellation;
import core.web.harness.HarnessModels.RunContext;
import core.web.harness.HarnessModels.ToolResult;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import util.Log;

/**
 * Lightweight External MCP Client (Host) Manager.
 * Supports stdio, Streamable HTTP, and legacy HTTP+SSE transports,
 * dynamic tools/list discovery, namespace isolation (ext.<serverId>.<toolName>),
 * per-server timeout, reconnect, and per-tool disable toggles.
 */
public final class ExternalMcpClientManager {

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");
    private static final String MCP_PROTOCOL_VERSION = "2024-11-05";

    private final HarnessConfigStore store;
    private final OkHttpClient baseHttp;
    private final ConcurrentHashMap<String, ManagedServer> pool = new ConcurrentHashMap<String, ManagedServer>();

    public ExternalMcpClientManager(HarnessConfigStore store) {
        this.store = store;
        this.baseHttp = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build();
        syncFromStore();
    }

    public void syncFromStore() {
        List<ExternalMcpServerConfig> configured = store.listMcpServers();
        Set<String> keepIds = new HashSet<String>();
        for (ExternalMcpServerConfig cfg : configured) {
            keepIds.add(cfg.id);
            ManagedServer existing = pool.get(cfg.id);
            if (existing == null) {
                pool.put(cfg.id, new ManagedServer(cfg));
            } else {
                existing.updateConfig(cfg);
            }
        }
        for (String id : new ArrayList<String>(pool.keySet())) {
            if (!keepIds.contains(id)) {
                ManagedServer removed = pool.remove(id);
                if (removed != null) removed.disconnect();
            }
        }
    }

    public List<Map<String, Object>> listClientSnapshots() {
        syncFromStore();
        List<ExternalMcpServerConfig> configured = store.listMcpServers();
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(configured.size());
        for (ExternalMcpServerConfig cfg : configured) {
            ManagedServer ms = pool.get(cfg.id);
            out.add(ms != null ? ms.toSnapshot() : buildStaticSnapshot(cfg));
        }
        return out;
    }

    public Map<String, Object> testAndRefresh(String serverId) {
        syncFromStore();
        ManagedServer ms = pool.get(serverId);
        if (ms == null) {
            throw new IllegalArgumentException("Unknown external MCP server: " + serverId);
        }
        ms.disconnect();
        ms.refreshTools(true);
        return ms.toSnapshot();
    }

    public Map<String, Object> refreshTools(String serverId) {
        syncFromStore();
        ManagedServer ms = pool.get(serverId);
        if (ms == null) {
            throw new IllegalArgumentException("Unknown external MCP server: " + serverId);
        }
        ms.refreshTools(false);
        return ms.toSnapshot();
    }

    public void disconnectServer(String serverId) {
        ManagedServer ms = pool.get(serverId);
        if (ms != null) ms.disconnect();
    }

    public void removeServer(String serverId) {
        ManagedServer ms = pool.remove(serverId);
        if (ms != null) ms.disconnect();
    }

    public ExternalMcpServerConfig getConfig(String serverId) {
        return store.getMcpServer(serverId);
    }

    /**
     * Collects all currently active, non-disabled External MCP tools as unified HarnessTool instances.
     */
    public List<HarnessTool> getActiveTools() {
        syncFromStore();
        List<HarnessTool> result = new ArrayList<HarnessTool>();
        for (ExternalMcpServerConfig cfg : store.listMcpServers()) {
            if (!cfg.enabled) continue;
            ManagedServer ms = pool.get(cfg.id);
            if (ms == null) continue;
            if (!ms.hasDiscoveredOnce) {
                try {
                    ms.refreshTools(false);
                } catch (Throwable ignored) {
                }
            }
            Set<String> disabled = new HashSet<String>(cfg.disabledTools == null ? Collections.<String>emptyList() : cfg.disabledTools);
            for (DiscoveredTool dt : ms.discoveredTools) {
                if (disabled.contains(dt.remoteName)) continue;
                result.add(new ExternalMcpHarnessTool(ms, cfg, dt));
            }
        }
        return result;
    }

    public void shutdown() {
        for (ManagedServer ms : pool.values()) {
            try { ms.disconnect(); } catch (Throwable ignored) {}
        }
        pool.clear();
        try { baseHttp.dispatcher().executorService().shutdown(); } catch (Throwable ignored) {}
        try { baseHttp.connectionPool().evictAll(); } catch (Throwable ignored) {}
    }

    private static Map<String, Object> buildStaticSnapshot(ExternalMcpServerConfig cfg) {
        Map<String, Object> m = HarnessConfigStore.sanitizeMcpServer(cfg);
        m.put("status", cfg.enabled ? "disconnected" : "disabled");
        m.put("lastError", "");
        m.put("latencyMs", 0L);
        m.put("toolCount", 0);
        m.put("tools", Collections.emptyList());
        return m;
    }

    // ---- Discovered Tool Descriptor & HarnessTool Adapter ----

    private static final class DiscoveredTool {
        final String remoteName;
        final String fullName;
        final String description;
        final JsonObject inputSchema;

        DiscoveredTool(String serverId, String remoteName, String description, JsonObject inputSchema) {
            this.remoteName = remoteName;
            this.fullName = "ext." + serverId + "." + remoteName;
            this.description = description == null ? "" : description;
            this.inputSchema = inputSchema != null ? inputSchema : defaultObjectSchema();
        }

        private static JsonObject defaultObjectSchema() {
            JsonObject o = new JsonObject();
            o.addProperty("type", "object");
            o.add("properties", new JsonObject());
            return o;
        }
    }

    private final class ExternalMcpHarnessTool implements HarnessTool {
        private final ManagedServer server;
        private final ExternalMcpServerConfig cfg;
        private final DiscoveredTool desc;

        ExternalMcpHarnessTool(ManagedServer server, ExternalMcpServerConfig cfg, DiscoveredTool desc) {
            this.server = server;
            this.cfg = cfg;
            this.desc = desc;
        }

        @Override public String name() { return desc.fullName; }
        @Override public String source() { return "external-mcp"; }
        @Override public String serverId() { return cfg.id; }
        @Override public String description() {
            return "[MCP:" + cfg.id + "] " + desc.description;
        }
        @Override public JsonObject inputSchema() { return desc.inputSchema; }
        @Override public String risk() {
            return "auto".equalsIgnoreCase(cfg.defaultPolicy) ? "read" : "exec";
        }

        @Override
        public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) {
            long t0 = System.currentTimeMillis();
            try {
                signal.throwIfAborted();
                JsonObject params = new JsonObject();
                params.addProperty("name", desc.remoteName);
                params.add("arguments", args == null ? new JsonObject() : args);

                JsonObject resp = server.callRpc("tools/call", params, signal);
                long elapsed = System.currentTimeMillis() - t0;

                if (resp.has("error") && resp.get("error").isJsonObject()) {
                    JsonObject errObj = resp.getAsJsonObject("error");
                    String msg = errObj.has("message") ? errObj.get("message").getAsString() : WebJson.GSON.toJson(errObj);
                    AuditHelper.logForUser(ctx.username, null, "[AI-Harness] MCP:" + cfg.id + "/" + desc.remoteName, "ERROR: " + msg);
                    return ToolResult.error("MCP(" + cfg.id + ") error: " + msg, elapsed);
                }

                JsonObject result = resp.has("result") && resp.get("result").isJsonObject()
                        ? resp.getAsJsonObject("result")
                        : resp;
                boolean isErr = result.has("isError") && !result.get("isError").isJsonNull() && result.get("isError").getAsBoolean();
                String extracted = extractMcpContent(result);
                if (!extracted.isEmpty()) {
                    outputSink.emit(extracted);
                }
                AuditHelper.logForUser(ctx.username, null, "[AI-Harness] MCP:" + cfg.id + "/" + desc.remoteName,
                        "ok=" + (!isErr) + ", len=" + extracted.length());
                if (isErr) {
                    return ToolResult.error(extracted.isEmpty() ? "External MCP tool returned isError=true" : extracted, elapsed);
                }
                return ToolResult.ok("MCP:" + cfg.id + " · " + desc.remoteName, extracted, elapsed);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return ToolResult.error("External MCP call aborted", System.currentTimeMillis() - t0);
            } catch (Throwable t) {
                long elapsed = System.currentTimeMillis() - t0;
                String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                AuditHelper.logForUser(ctx.username, null, "[AI-Harness] MCP:" + cfg.id + "/" + desc.remoteName, "FAIL: " + msg);
                return ToolResult.error("MCP(" + cfg.id + ") invocation failed: " + msg, elapsed);
            }
        }
    }

    private static String extractMcpContent(JsonObject result) {
        if (result == null) return "";
        if (result.has("content") && result.get("content").isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            JsonArray arr = result.getAsJsonArray("content");
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                String type = item.has("type") ? item.get("type").getAsString() : "text";
                if ("text".equals(type) && item.has("text") && !item.get("text").isJsonNull()) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(item.get("text").getAsString());
                } else if ("resource".equals(type) && item.has("resource") && item.get("resource").isJsonObject()) {
                    JsonObject r = item.getAsJsonObject("resource");
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(r.has("text") ? r.get("text").getAsString() : WebJson.GSON.toJson(r));
                } else {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(WebJson.GSON.toJson(item));
                }
            }
            return sb.toString();
        }
        return WebJson.GSON.toJson(result);
    }

    // ---- Managed Server Connection Wrapper ----

    private final class ManagedServer {
        private volatile ExternalMcpServerConfig config;
        private volatile String status = "disconnected";
        private volatile String lastError = "";
        private volatile long lastLatencyMs = 0L;
        private volatile boolean hasDiscoveredOnce = false;
        private volatile List<DiscoveredTool> discoveredTools = Collections.emptyList();

        private final Object connLock = new Object();
        private final AtomicLong rpcId = new AtomicLong(1);
        private McpTransportClient client;

        ManagedServer(ExternalMcpServerConfig cfg) {
            this.config = cfg.copy();
            this.status = cfg.enabled ? "disconnected" : "disabled";
        }

        void updateConfig(ExternalMcpServerConfig next) {
            ExternalMcpServerConfig prev = this.config;
            boolean connectionChanged = !eq(prev.transport, next.transport)
                    || !eq(prev.command, next.command)
                    || !eq(prev.url, next.url)
                    || !eq(prev.args, next.args)
                    || !eq(prev.env, next.env)
                    || !eq(prev.headers, next.headers)
                    || prev.timeoutMs != next.timeoutMs;
            this.config = next.copy();
            if (!next.enabled) {
                disconnect();
                this.status = "disabled";
            } else if (connectionChanged) {
                disconnect();
                this.hasDiscoveredOnce = false;
                this.status = "disconnected";
            }
        }

        void disconnect() {
            synchronized (connLock) {
                if (client != null) {
                    try { client.close(); } catch (Throwable ignored) {}
                    client = null;
                }
                if (config.enabled) {
                    status = "disconnected";
                } else {
                    status = "disabled";
                }
            }
        }

        private McpTransportClient ensureConnected() throws Exception {
            synchronized (connLock) {
                ExternalMcpServerConfig cfg = this.config;
                if (!cfg.enabled) {
                    throw new IllegalStateException("External MCP server is disabled: " + cfg.id);
                }
                if (client != null && client.isAlive()) {
                    return client;
                }
                if (client != null) {
                    try { client.close(); } catch (Throwable ignored) {}
                    client = null;
                }
                status = "connecting";
                McpTransportClient nextClient;
                if ("stdio".equalsIgnoreCase(cfg.transport)) {
                    nextClient = new StdioMcpClient(cfg, rpcId);
                } else if ("sse".equalsIgnoreCase(cfg.transport)) {
                    nextClient = new LegacySseMcpClient(baseHttp, cfg, rpcId);
                } else {
                    nextClient = new StreamableHttpMcpClient(baseHttp, cfg, rpcId);
                }
                nextClient.connectAndInitialize();
                this.client = nextClient;
                this.status = "connected";
                this.lastError = "";
                return nextClient;
            }
        }

        void refreshTools(boolean forceReconnect) {
            long t0 = System.currentTimeMillis();
            if (!config.enabled) {
                disconnect();
                this.discoveredTools = Collections.emptyList();
                this.status = "disabled";
                this.lastError = "";
                return;
            }
            try {
                if (forceReconnect) disconnect();
                JsonObject resp = callRpc("tools/list", new JsonObject(), null);
                this.lastLatencyMs = System.currentTimeMillis() - t0;
                if (resp.has("error") && resp.get("error").isJsonObject()) {
                    String err = resp.getAsJsonObject("error").has("message")
                            ? resp.getAsJsonObject("error").get("message").getAsString()
                            : WebJson.GSON.toJson(resp.get("error"));
                    throw new IllegalStateException(err);
                }
                JsonObject result = resp.has("result") && resp.get("result").isJsonObject()
                        ? resp.getAsJsonObject("result")
                        : resp;
                List<DiscoveredTool> found = new ArrayList<DiscoveredTool>();
                if (result.has("tools") && result.get("tools").isJsonArray()) {
                    for (JsonElement el : result.getAsJsonArray("tools")) {
                        if (!el.isJsonObject()) continue;
                        JsonObject t = el.getAsJsonObject();
                        String rName = t.has("name") ? t.get("name").getAsString() : "";
                        if (rName.trim().isEmpty()) continue;
                        String desc = t.has("description") && !t.get("description").isJsonNull()
                                ? t.get("description").getAsString() : "";
                        JsonObject schema = t.has("inputSchema") && t.get("inputSchema").isJsonObject()
                                ? t.getAsJsonObject("inputSchema") : null;
                        found.add(new DiscoveredTool(config.id, rName, desc, schema));
                    }
                }
                this.discoveredTools = Collections.unmodifiableList(found);
                this.hasDiscoveredOnce = true;
                this.status = "connected";
                this.lastError = "";
            } catch (Throwable t) {
                this.lastLatencyMs = System.currentTimeMillis() - t0;
                this.hasDiscoveredOnce = true;
                this.status = "error";
                this.lastError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                Log.log("[Harness-MCP] Failed to connect/refresh " + config.id + ": " + this.lastError);
            }
        }

        JsonObject callRpc(String method, JsonObject params, RunCancellation signal) throws Exception {
            Exception firstErr = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    McpTransportClient c = ensureConnected();
                    return c.request(method, params, signal);
                } catch (InterruptedException ie) {
                    throw ie;
                } catch (Exception e) {
                    firstErr = e;
                    disconnect();
                    if (attempt == 1) {
                        this.status = "error";
                        this.lastError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    }
                }
            }
            throw firstErr != null ? firstErr : new IOException("MCP RPC failed");
        }

        Map<String, Object> toSnapshot() {
            ExternalMcpServerConfig cfg = this.config;
            Map<String, Object> m = HarnessConfigStore.sanitizeMcpServer(cfg);
            m.put("status", cfg.enabled ? status : "disabled");
            m.put("lastError", lastError);
            m.put("latencyMs", lastLatencyMs);
            Set<String> disabled = new HashSet<String>(cfg.disabledTools == null ? Collections.<String>emptyList() : cfg.disabledTools);
            List<Map<String, Object>> toolList = new ArrayList<Map<String, Object>>();
            for (DiscoveredTool dt : discoveredTools) {
                Map<String, Object> tm = new LinkedHashMap<String, Object>();
                tm.put("name", dt.remoteName);
                tm.put("fullName", dt.fullName);
                tm.put("description", dt.description);
                tm.put("disabled", disabled.contains(dt.remoteName));
                toolList.add(tm);
            }
            m.put("toolCount", toolList.size());
            m.put("tools", toolList);
            return m;
        }

        private boolean eq(Object a, Object b) {
            return a == b || (a != null && a.equals(b));
        }
    }

    // ---- Transport Interfaces & Implementations ----

    private interface McpTransportClient {
        void connectAndInitialize() throws Exception;
        JsonObject request(String method, JsonObject params, RunCancellation signal) throws Exception;
        boolean isAlive();
        void close();
    }

    private static JsonObject buildJsonRpc(long id, String method, JsonObject params) {
        JsonObject req = new JsonObject();
        req.addProperty("jsonrpc", "2.0");
        req.addProperty("id", id);
        req.addProperty("method", method);
        req.add("params", params == null ? new JsonObject() : params);
        return req;
    }

    private static JsonObject buildInitializeParams() {
        JsonObject params = new JsonObject();
        params.addProperty("protocolVersion", MCP_PROTOCOL_VERSION);
        params.add("capabilities", new JsonObject());
        JsonObject clientInfo = new JsonObject();
        clientInfo.addProperty("name", "gsl5-harness");
        clientInfo.addProperty("version", "1.0.0");
        params.add("clientInfo", clientInfo);
        return params;
    }

    // ---- 1. STDIO Transport ----

    private static final class StdioMcpClient implements McpTransportClient {
        private final ExternalMcpServerConfig cfg;
        private final AtomicLong rpcId;
        private Process proc;
        private BufferedWriter writer;
        private Thread stdoutThread;
        private Thread stderrThread;
        private final ConcurrentHashMap<Long, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<Long, CompletableFuture<JsonObject>>();
        private final StringBuilder stderrBuf = new StringBuilder();
        private volatile boolean closed = false;

        StdioMcpClient(ExternalMcpServerConfig cfg, AtomicLong rpcId) {
            this.cfg = cfg;
            this.rpcId = rpcId;
        }

        @Override
        public void connectAndInitialize() throws Exception {
            List<String> cmd = new ArrayList<String>();
            cmd.add(cfg.command);
            if (cfg.args != null) cmd.addAll(cfg.args);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            if (cfg.env != null && !cfg.env.isEmpty()) {
                pb.environment().putAll(cfg.env);
            }
            this.proc = pb.start();
            this.writer = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));

            stdoutThread = new Thread(this::readStdoutLoop, "mcp-stdio-out-" + cfg.id);
            stdoutThread.setDaemon(true);
            stdoutThread.start();

            stderrThread = new Thread(this::readStderrLoop, "mcp-stdio-err-" + cfg.id);
            stderrThread.setDaemon(true);
            stderrThread.start();

            JsonObject initResp = request("initialize", buildInitializeParams(), null);
            if (initResp.has("error")) {
                throw new IOException("MCP stdio initialize failed: " + WebJson.GSON.toJson(initResp.get("error")));
            }
            JsonObject notif = new JsonObject();
            notif.addProperty("jsonrpc", "2.0");
            notif.addProperty("method", "notifications/initialized");
            sendLine(WebJson.GSON.toJson(notif));
        }

        private synchronized void sendLine(String json) throws IOException {
            if (closed || writer == null) throw new IOException("stdio transport closed");
            writer.write(json);
            writer.newLine();
            writer.flush();
        }

        private void readStdoutLoop() {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue;
                    try {
                        JsonObject msg = JsonParser.parseString(trimmed).getAsJsonObject();
                        if (msg.has("id") && !msg.get("id").isJsonNull()) {
                            long id = msg.get("id").getAsLong();
                            CompletableFuture<JsonObject> fut = pending.remove(id);
                            if (fut != null) fut.complete(msg);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                failAllPending("MCP stdio process terminated" + (stderrBuf.length() > 0 ? (": " + stderrBuf.toString().trim()) : ""));
            }
        }

        private void readStderrLoop() {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    synchronized (stderrBuf) {
                        if (stderrBuf.length() > 2048) stderrBuf.delete(0, 1024);
                        stderrBuf.append(line).append('\n');
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        private void failAllPending(String msg) {
            IOException ex = new IOException(msg);
            for (CompletableFuture<JsonObject> f : pending.values()) {
                f.completeExceptionally(ex);
            }
            pending.clear();
        }

        @Override
        public JsonObject request(String method, JsonObject params, RunCancellation signal) throws Exception {
            long id = rpcId.getAndIncrement();
            CompletableFuture<JsonObject> fut = new CompletableFuture<JsonObject>();
            pending.put(id, fut);
            Runnable cancelCb = () -> fut.cancel(true);
            if (signal != null) signal.addCancelCallback(cancelCb);
            try {
                sendLine(WebJson.GSON.toJson(buildJsonRpc(id, method, params)));
                return fut.get(cfg.timeoutMs, TimeUnit.MILLISECONDS);
            } finally {
                pending.remove(id);
                if (signal != null) signal.removeCancelCallback(cancelCb);
            }
        }

        @Override
        public boolean isAlive() {
            return !closed && proc != null && proc.isAlive();
        }

        @Override
        public void close() {
            closed = true;
            failAllPending("MCP stdio client closed");
            try { if (writer != null) writer.close(); } catch (Throwable ignored) {}
            try { if (proc != null) proc.destroyForcibly(); } catch (Throwable ignored) {}
        }
    }

    // ---- 2. Streamable HTTP Transport ----

    private static final class StreamableHttpMcpClient implements McpTransportClient {
        private final OkHttpClient client;
        private final ExternalMcpServerConfig cfg;
        private final AtomicLong rpcId;
        private volatile String sessionId = "";
        private volatile boolean initialized = false;

        StreamableHttpMcpClient(OkHttpClient baseHttp, ExternalMcpServerConfig cfg, AtomicLong rpcId) {
            this.cfg = cfg;
            this.rpcId = rpcId;
            this.client = baseHttp.newBuilder()
                    .readTimeout(cfg.timeoutMs, TimeUnit.MILLISECONDS)
                    .callTimeout(cfg.timeoutMs + 5000L, TimeUnit.MILLISECONDS)
                    .build();
        }

        @Override
        public void connectAndInitialize() throws Exception {
            JsonObject initResp = request("initialize", buildInitializeParams(), null);
            if (initResp.has("error")) {
                throw new IOException("MCP HTTP initialize failed: " + WebJson.GSON.toJson(initResp.get("error")));
            }
            this.initialized = true;
            // Send notifications/initialized (best-effort)
            try {
                JsonObject notif = new JsonObject();
                notif.addProperty("jsonrpc", "2.0");
                notif.addProperty("method", "notifications/initialized");
                postRaw(WebJson.GSON.toJson(notif), null);
            } catch (Throwable ignored) {
            }
        }

        @Override
        public JsonObject request(String method, JsonObject params, RunCancellation signal) throws Exception {
            long id = rpcId.getAndIncrement();
            String bodyJson = WebJson.GSON.toJson(buildJsonRpc(id, method, params));
            return postRaw(bodyJson, signal);
        }

        private JsonObject postRaw(String jsonBody, RunCancellation signal) throws Exception {
            Request.Builder rb = new Request.Builder()
                    .url(cfg.url)
                    .post(RequestBody.create(jsonBody, JSON_MEDIA))
                    .header("Accept", "application/json, text/event-stream")
                    .header("Content-Type", "application/json");
            if (sessionId != null && !sessionId.isEmpty()) {
                rb.header("Mcp-Session-Id", sessionId);
            }
            if (cfg.headers != null) {
                for (Map.Entry<String, String> e : cfg.headers.entrySet()) {
                    if (e.getKey() != null && !e.getKey().trim().isEmpty() && e.getValue() != null) {
                        rb.header(e.getKey().trim(), e.getValue());
                    }
                }
            }
            Call call = client.newCall(rb.build());
            Runnable cancelCb = call::cancel;
            if (signal != null) signal.addCancelCallback(cancelCb);
            try (Response resp = call.execute()) {
                String sid = resp.header("Mcp-Session-Id");
                if (sid != null && !sid.trim().isEmpty()) {
                    this.sessionId = sid.trim();
                }
                String ct = resp.header("Content-Type", "");
                ResponseBody body = resp.body();
                String text = body == null ? "" : body.string();
                if (!resp.isSuccessful()) {
                    throw new IOException("HTTP " + resp.code() + ": " + (text.length() > 300 ? text.substring(0, 300) : text));
                }
                if (text.trim().isEmpty()) {
                    return new JsonObject();
                }
                if (ct != null && ct.toLowerCase().contains("text/event-stream")) {
                    return parseLastJsonFromSse(text);
                }
                return JsonParser.parseString(text.trim()).getAsJsonObject();
            } finally {
                if (signal != null) signal.removeCancelCallback(cancelCb);
            }
        }

        private static JsonObject parseLastJsonFromSse(String sseText) throws IOException {
            JsonObject last = null;
            StringBuilder dataBuf = new StringBuilder();
            String[] lines = sseText.replace("\r\n", "\n").split("\n");
            for (String line : lines) {
                if (line.startsWith("data:")) {
                    if (dataBuf.length() > 0) dataBuf.append('\n');
                    dataBuf.append(line.substring(5).trim());
                } else if (line.trim().isEmpty() && dataBuf.length() > 0) {
                    String payload = dataBuf.toString().trim();
                    dataBuf.setLength(0);
                    if (payload.startsWith("{")) {
                        try { last = JsonParser.parseString(payload).getAsJsonObject(); } catch (Throwable ignored) {}
                    }
                }
            }
            if (dataBuf.length() > 0) {
                String payload = dataBuf.toString().trim();
                if (payload.startsWith("{")) {
                    try { last = JsonParser.parseString(payload).getAsJsonObject(); } catch (Throwable ignored) {}
                }
            }
            if (last == null) throw new IOException("No JSON-RPC message found in SSE response");
            return last;
        }

        @Override
        public boolean isAlive() {
            return initialized;
        }

        @Override
        public void close() {
            initialized = false;
            sessionId = "";
        }
    }

    // ---- 3. Legacy HTTP+SSE Transport ----

    private static final class LegacySseMcpClient implements McpTransportClient {
        private final OkHttpClient sseClient;
        private final OkHttpClient postClient;
        private final ExternalMcpServerConfig cfg;
        private final AtomicLong rpcId;
        private volatile Call sseCall;
        private volatile String postEndpointUrl = "";
        private volatile boolean alive = false;
        private final CompletableFuture<String> endpointReady = new CompletableFuture<String>();
        private final ConcurrentHashMap<Long, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<Long, CompletableFuture<JsonObject>>();

        LegacySseMcpClient(OkHttpClient baseHttp, ExternalMcpServerConfig cfg, AtomicLong rpcId) {
            this.cfg = cfg;
            this.rpcId = rpcId;
            this.sseClient = baseHttp.newBuilder()
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .build();
            this.postClient = baseHttp.newBuilder()
                    .readTimeout(cfg.timeoutMs, TimeUnit.MILLISECONDS)
                    .build();
        }

        @Override
        public void connectAndInitialize() throws Exception {
            Request.Builder rb = new Request.Builder()
                    .url(cfg.url)
                    .get()
                    .header("Accept", "text/event-stream");
            if (cfg.headers != null) {
                for (Map.Entry<String, String> e : cfg.headers.entrySet()) {
                    if (e.getKey() != null && !e.getKey().trim().isEmpty() && e.getValue() != null) {
                        rb.header(e.getKey().trim(), e.getValue());
                    }
                }
            }
            this.sseCall = sseClient.newCall(rb.build());
            Thread t = new Thread(this::sseReadLoop, "mcp-sse-" + cfg.id);
            t.setDaemon(true);
            t.start();

            this.postEndpointUrl = endpointReady.get(Math.min(15000, cfg.timeoutMs), TimeUnit.MILLISECONDS);
            this.alive = true;

            JsonObject initResp = request("initialize", buildInitializeParams(), null);
            if (initResp.has("error")) {
                throw new IOException("MCP SSE initialize failed: " + WebJson.GSON.toJson(initResp.get("error")));
            }
            JsonObject notif = new JsonObject();
            notif.addProperty("jsonrpc", "2.0");
            notif.addProperty("method", "notifications/initialized");
            postOnly(WebJson.GSON.toJson(notif), null);
        }

        private void sseReadLoop() {
            try (Response resp = sseCall.execute()) {
                if (!resp.isSuccessful() || resp.body() == null) {
                    endpointReady.completeExceptionally(new IOException("SSE HTTP " + resp.code()));
                    return;
                }
                BufferedReader br = new BufferedReader(new InputStreamReader(resp.body().byteStream(), StandardCharsets.UTF_8));
                String eventType = "message";
                StringBuilder dataBuf = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.startsWith("event:")) {
                        eventType = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        if (dataBuf.length() > 0) dataBuf.append('\n');
                        dataBuf.append(line.substring(5).trim());
                    } else if (line.trim().isEmpty()) {
                        if (dataBuf.length() > 0) {
                            handleSseEvent(eventType, dataBuf.toString().trim());
                            dataBuf.setLength(0);
                        }
                        eventType = "message";
                    }
                }
            } catch (Throwable t) {
                if (!endpointReady.isDone()) {
                    endpointReady.completeExceptionally(t);
                }
            } finally {
                alive = false;
                IOException ex = new IOException("MCP SSE stream closed");
                for (CompletableFuture<JsonObject> f : pending.values()) f.completeExceptionally(ex);
                pending.clear();
            }
        }

        private void handleSseEvent(String eventType, String data) {
            if ("endpoint".equalsIgnoreCase(eventType)) {
                try {
                    String resolved = URI.create(cfg.url).resolve(data).toString();
                    endpointReady.complete(resolved);
                } catch (Throwable e) {
                    endpointReady.complete(data);
                }
                return;
            }
            if (data.startsWith("{")) {
                try {
                    JsonObject msg = JsonParser.parseString(data).getAsJsonObject();
                    if (msg.has("id") && !msg.get("id").isJsonNull()) {
                        long id = msg.get("id").getAsLong();
                        CompletableFuture<JsonObject> fut = pending.remove(id);
                        if (fut != null) fut.complete(msg);
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        private void postOnly(String jsonBody, RunCancellation signal) throws Exception {
            Request.Builder rb = new Request.Builder()
                    .url(postEndpointUrl)
                    .post(RequestBody.create(jsonBody, JSON_MEDIA))
                    .header("Content-Type", "application/json");
            if (cfg.headers != null) {
                for (Map.Entry<String, String> e : cfg.headers.entrySet()) {
                    if (e.getKey() != null && !e.getKey().trim().isEmpty() && e.getValue() != null) {
                        rb.header(e.getKey().trim(), e.getValue());
                    }
                }
            }
            Call call = postClient.newCall(rb.build());
            Runnable cancelCb = call::cancel;
            if (signal != null) signal.addCancelCallback(cancelCb);
            try (Response resp = call.execute()) {
                if (!resp.isSuccessful()) {
                    String err = resp.body() != null ? resp.body().string() : "";
                    throw new IOException("MCP SSE POST HTTP " + resp.code() + ": " + err);
                }
            } finally {
                if (signal != null) signal.removeCancelCallback(cancelCb);
            }
        }

        @Override
        public JsonObject request(String method, JsonObject params, RunCancellation signal) throws Exception {
            long id = rpcId.getAndIncrement();
            CompletableFuture<JsonObject> fut = new CompletableFuture<JsonObject>();
            pending.put(id, fut);
            Runnable cancelCb = () -> fut.cancel(true);
            if (signal != null) signal.addCancelCallback(cancelCb);
            try {
                postOnly(WebJson.GSON.toJson(buildJsonRpc(id, method, params)), signal);
                return fut.get(cfg.timeoutMs, TimeUnit.MILLISECONDS);
            } finally {
                pending.remove(id);
                if (signal != null) signal.removeCancelCallback(cancelCb);
            }
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public void close() {
            alive = false;
            try { if (sseCall != null) sseCall.cancel(); } catch (Throwable ignored) {}
            IOException ex = new IOException("MCP SSE client closed");
            for (CompletableFuture<JsonObject> f : pending.values()) f.completeExceptionally(ex);
            pending.clear();
        }
    }
}
