package core.web.harness;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import core.web.harness.HarnessEngine.RunRequest;
import core.web.harness.HarnessEngine.SnippetInput;
import core.web.harness.HarnessModels.ExternalMcpServerConfig;
import core.web.harness.HarnessModels.HarnessProfile;
import core.web.harness.HarnessModels.HarnessSkill;
import core.web.harness.HarnessModels.LlmProviderConfig;
import core.web.harness.LlmStreamClient.ChatMessage;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * REST + SSE control-plane endpoints for GSL5 Mini AI Agent Harness:
 * - POST /api/harness/runs                   (SSE event stream)
 * - POST /api/harness/runs/{runId}/confirm   (Approve / editArgs / deny)
 * - POST /api/harness/runs/{runId}/abort     (Global AbortSignal kill-switch)
 * - GET/POST/PUT/DELETE /api/harness/mcp-clients
 * - GET /api/harness/meta & PUT/POST /api/harness/llm-config
 */
public final class HarnessApi {

    private static final HttpString X_ACCEL_BUFFERING = HttpString.tryFromString("X-Accel-Buffering");

    private final HarnessEngine engine;
    private final ScheduledExecutorService heartbeatExec;

    public HarnessApi(HarnessEngine engine) {
        this.engine = engine;
        this.heartbeatExec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "gsl5-harness-sse-ping");
            t.setDaemon(true);
            return t;
        });
    }

    public void getMeta(HttpServerExchange exchange) {
        AuthContext ctx = AuthContext.get(exchange);
        boolean isAdmin = ctx != null && ctx.isAdmin();
        List<Map<String, Object>> profiles = new ArrayList<Map<String, Object>>();
        for (HarnessProfile p : HarnessModels.builtinProfiles()) {
            profiles.add(p.toPublicMap());
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("profiles", profiles);
        out.put("defaultModelId", engine.getConfigStore().getDefaultModelId());
        out.put("models", engine.getConfigStore().getModelsSanitized());
        out.put("nativeTools", engine.getNativeTools().catalogSummary());
        out.put("disabledNativeTools", engine.getConfigStore().getDisabledNativeTools());
        out.put("mcpLists", engine.getConfigStore().listMcpListNames());
        out.put("mcpClients", engine.getMcpManager().listClientSnapshots());
        out.put("skills", engine.getSkillStore().listPublicMaps());
        out.put("toolCatalog", engine.getUnifiedToolCatalog());
        out.put("canManageConfig", isAdmin);
        WebJson.sendOk(exchange, out);
    }

    public void updateLlmConfig(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String defaultModelId = WebJson.str(body, "defaultModelId", "");
        List<LlmProviderConfig> models = new ArrayList<LlmProviderConfig>();
        if (body.has("models") && body.get("models").isJsonArray()) {
            for (JsonElement el : body.getAsJsonArray("models")) {
                if (el.isJsonObject()) {
                    LlmProviderConfig cfg = HarnessConfigStore.parseModel(el.getAsJsonObject());
                    if (cfg != null) models.add(cfg);
                }
            }
        }
        engine.getConfigStore().updateLlmConfig(defaultModelId, models);
        AuditHelper.log(exchange, null, "更新 AI Harness 模型配置", "models=" + models.size() + ", default=" + defaultModelId);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("defaultModelId", engine.getConfigStore().getDefaultModelId());
        res.put("models", engine.getConfigStore().getModelsSanitized());
        WebJson.sendOk(exchange, res);
    }

    public void testLlmConfig(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        LlmProviderConfig incoming = HarnessConfigStore.parseModel(body);
        if (incoming == null) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "model config is required");
            return;
        }
        // Fill masked apiKey from stored model if testing an existing saved config
        if (incoming.apiKey == null || incoming.apiKey.trim().isEmpty() || incoming.apiKey.contains("••••")) {
            LlmProviderConfig existing = engine.getConfigStore().resolveModel(incoming.id);
            if (existing != null && existing.id.equals(incoming.id)) {
                incoming.apiKey = existing.apiKey;
            }
        }
        Map<String, Object> result = engine.getLlmClient().testConnection(incoming);
        WebJson.sendOk(exchange, result);
    }

    public void fetchRemoteModels(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        LlmProviderConfig incoming = HarnessConfigStore.parseModel(body);
        if (incoming == null) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "provider config is required");
            return;
        }
        if (incoming.apiKey == null || incoming.apiKey.trim().isEmpty() || incoming.apiKey.contains("••••")) {
            LlmProviderConfig existing = engine.getConfigStore().resolveModel(incoming.id);
            if (existing != null && existing.id.equals(incoming.id)) {
                incoming.apiKey = existing.apiKey;
            }
        }
        List<Map<String, Object>> remoteModels = engine.getLlmClient().fetchRemoteModels(incoming);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("models", remoteModels);
        res.put("count", remoteModels.size());
        WebJson.sendOk(exchange, res);
    }

    // ---- Run Loop SSE Stream ----

    public void startRun(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String prompt = WebJson.str(body, "prompt", "").trim();
        if (prompt.isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "prompt is required");
            return;
        }

        RunRequest req = new RunRequest();
        req.prompt = prompt;
        req.shellId = WebJson.str(body, "shellId", "");
        req.profileId = WebJson.str(body, "profile", WebJson.str(body, "profileId", "default"));
        req.modelId = WebJson.str(body, "providerId", WebJson.str(body, "model", WebJson.str(body, "modelId", "")));
        req.modelName = WebJson.str(body, "modelName", "");
        req.maxSteps = WebJson.intVal(body, "maxSteps", 0);
        req.activeTab = WebJson.str(body, "activeTab", "");
        req.currentDir = WebJson.str(body, "currentDir", "");

        if (body.has("history") && body.get("history").isJsonArray()) {
            JsonArray arr = body.getAsJsonArray("history");
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject m = el.getAsJsonObject();
                String role = WebJson.str(m, "role", "");
                String content = WebJson.str(m, "content", "");
                if (("user".equals(role) || "assistant".equals(role)) && !content.trim().isEmpty()) {
                    req.history.add(new ChatMessage(role, content));
                }
            }
        }

        if (body.has("snippets") && body.get("snippets").isJsonArray()) {
            for (JsonElement el : body.getAsJsonArray("snippets")) {
                if (!el.isJsonObject()) continue;
                JsonObject s = el.getAsJsonObject();
                SnippetInput sn = new SnippetInput();
                sn.source = WebJson.str(s, "source", "workspace");
                sn.label = WebJson.str(s, "label", "snippet");
                sn.content = WebJson.str(s, "content", "");
                sn.path = WebJson.str(s, "path", "");
                if (!sn.content.trim().isEmpty()) req.snippets.add(sn);
            }
        }

        if (body.has("skillIds") && body.get("skillIds").isJsonArray()) {
            for (JsonElement el : body.getAsJsonArray("skillIds")) {
                if (el != null && !el.isJsonNull()) {
                    String sid = el.getAsString().trim();
                    if (!sid.isEmpty()) req.skillIds.add(sid);
                }
            }
        }

        AuthContext auth = AuthContext.get(exchange);
        String username = auth != null ? auth.username : "operator";
        boolean isAdmin = auth != null && auth.isAdmin();
        String runId = engine.allocateRunId();

        exchange.setStatusCode(200);
        exchange.getResponseHeaders().put(Headers.CONTENT_TYPE, "text/event-stream; charset=UTF-8");
        exchange.getResponseHeaders().put(Headers.CACHE_CONTROL, "no-cache, no-transform");
        exchange.getResponseHeaders().put(Headers.CONNECTION, "keep-alive");
        exchange.getResponseHeaders().put(X_ACCEL_BUFFERING, "no");

        if (!exchange.isBlocking()) {
            exchange.startBlocking();
        }
        final OutputStream out = exchange.getOutputStream();
        final Object writeLock = new Object();
        final AtomicBoolean streamClosed = new AtomicBoolean(false);

        ScheduledFuture<?> pingTask = heartbeatExec.scheduleAtFixedRate(() -> {
            if (streamClosed.get()) return;
            synchronized (writeLock) {
                if (streamClosed.get()) return;
                try {
                    out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (IOException e) {
                    streamClosed.set(true);
                    engine.abortRun(runId, username, true);
                }
            }
        }, 15L, 15L, TimeUnit.SECONDS);

        try {
            engine.executeRun(runId, req, username, isAdmin, (eventType, payload) -> {
                if (streamClosed.get()) return;
                String frame = "event: " + eventType + "\ndata: " + WebJson.GSON.toJson(payload) + "\n\n";
                synchronized (writeLock) {
                    if (streamClosed.get()) return;
                    try {
                        out.write(frame.getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    } catch (IOException e) {
                        streamClosed.set(true);
                        engine.abortRun(runId, username, true);
                    }
                }
            });
        } finally {
            streamClosed.set(true);
            pingTask.cancel(false);
            // Clear any thread interrupt flag so Undertow writes the final HTTP chunked terminator (0\r\n\r\n)
            Thread.interrupted();
            try { out.flush(); } catch (Throwable ignored) {}
            try { out.close(); } catch (Throwable ignored) {}
        }
    }

    public void confirmTool(HttpServerExchange exchange) throws Exception {
        String runId = WebJson.pathParam(exchange, "runId");
        JsonObject body = WebJson.readJsonBody(exchange);
        String callId = WebJson.str(body, "callId", "").trim();
        String decision = WebJson.str(body, "decision", "deny").trim();
        if (callId.isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "callId is required");
            return;
        }
        JsonObject editedArgs = (body.has("editedArgs") && body.get("editedArgs").isJsonObject())
                ? body.getAsJsonObject("editedArgs") : null;
        AuthContext auth = AuthContext.get(exchange);
        String user = auth != null ? auth.username : "operator";
        boolean isAdmin = auth != null && auth.isAdmin();

        boolean accepted = engine.submitConfirmation(runId, callId, decision, editedArgs, user, isAdmin);
        if (!accepted) {
            WebJson.sendError(exchange, 404, "CONFIRM_NOT_FOUND", "No pending confirmation for runId/callId");
            return;
        }
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("runId", runId);
        res.put("callId", callId);
        res.put("decision", decision);
        WebJson.sendOk(exchange, res);
    }

    public void abortRun(HttpServerExchange exchange) {
        String runId = WebJson.pathParam(exchange, "runId");
        AuthContext auth = AuthContext.get(exchange);
        String user = auth != null ? auth.username : "operator";
        boolean isAdmin = auth != null && auth.isAdmin();

        boolean aborted = engine.abortRun(runId, user, isAdmin);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("runId", runId);
        res.put("aborted", aborted);
        WebJson.sendOk(exchange, res);
    }

    // ---- External MCP Clients CRUD + Test + Refresh ----

    public void listMcpClients(HttpServerExchange exchange) {
        WebJson.sendOk(exchange, engine.getMcpManager().listClientSnapshots());
    }

    public void createMcpClient(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        ExternalMcpServerConfig cfg = HarnessConfigStore.parseMcpServer(body);
        ExternalMcpServerConfig saved = engine.getConfigStore().upsertMcpServer(cfg, true);
        engine.getMcpManager().syncFromStore();
        Map<String, Object> snap = saved.enabled
                ? engine.getMcpManager().refreshTools(saved.id)
                : findSnapshot(saved.id);
        AuditHelper.log(exchange, null, "新增外接 MCP Server", saved.id + " (" + saved.transport + ")");
        WebJson.sendOk(exchange, snap);
    }

    public void updateMcpClient(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String id = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        if (id != null && !id.trim().isEmpty()) {
            body.addProperty("id", id.trim());
        }
        ExternalMcpServerConfig cfg = HarnessConfigStore.parseMcpServer(body);
        ExternalMcpServerConfig saved = engine.getConfigStore().upsertMcpServer(cfg, false);
        engine.getMcpManager().syncFromStore();
        AuditHelper.log(exchange, null, "更新外接 MCP Server", saved.id + " (enabled=" + saved.enabled + ")");
        WebJson.sendOk(exchange, findSnapshot(saved.id));
    }

    public void deleteMcpClient(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String id = WebJson.pathParam(exchange, "id");
        boolean deleted = engine.getConfigStore().deleteMcpServer(id);
        engine.getMcpManager().removeServer(id);
        if (deleted) {
            AuditHelper.log(exchange, null, "删除外接 MCP Server", id);
        }
        WebJson.sendOk(exchange, Collections.singletonMap("deleted", deleted));
    }

    public void testMcpClient(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String id = WebJson.pathParam(exchange, "id");
        Map<String, Object> snap = engine.getMcpManager().testAndRefresh(id);
        AuditHelper.log(exchange, null, "测试外接 MCP Server", id + " status=" + snap.get("status"));
        WebJson.sendOk(exchange, snap);
    }

    public void refreshMcpClient(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        Map<String, Object> snap = engine.getMcpManager().refreshTools(id);
        WebJson.sendOk(exchange, snap);
    }

    public void listMcpLists(HttpServerExchange exchange) {
        WebJson.sendOk(exchange, engine.getConfigStore().listMcpListNames());
    }

    public void createMcpList(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String name = WebJson.str(body, "name", "").trim();
        List<String> lists = engine.getConfigStore().addMcpList(name);
        AuditHelper.log(exchange, null, "新增 MCP 列表分组", name);
        WebJson.sendOk(exchange, lists);
    }

    public void deleteMcpList(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String name = WebJson.queryParam(exchange, "name");
        List<String> lists = engine.getConfigStore().deleteMcpList(name);
        engine.getMcpManager().syncFromStore();
        AuditHelper.log(exchange, null, "删除 MCP 列表分组", name);
        WebJson.sendOk(exchange, lists);
    }

    public void batchToggleMcpClients(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String listName = WebJson.str(body, "listName", "");
        boolean enabled = WebJson.boolVal(body, "enabled", true);
        int changed = engine.getConfigStore().batchSetMcpEnabled(listName, enabled);
        engine.getMcpManager().syncFromStore();
        AuditHelper.log(exchange, null, "批量切换外接 MCP 状态",
                "list=" + (listName.isEmpty() ? "ALL" : listName) + ", enabled=" + enabled + ", changed=" + changed);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("changed", changed);
        res.put("mcpClients", engine.getMcpManager().listClientSnapshots());
        res.put("mcpLists", engine.getConfigStore().listMcpListNames());
        WebJson.sendOk(exchange, res);
    }

    public void importMcpClients(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String rawJson = WebJson.str(body, "json", "");
        String listName = WebJson.str(body, "listName", "默认列表");
        List<ExternalMcpServerConfig> imported = engine.getConfigStore().importMcpJson(rawJson, listName);
        engine.getMcpManager().syncFromStore();
        for (ExternalMcpServerConfig cfg : imported) {
            if (cfg.enabled) {
                try { engine.getMcpManager().refreshTools(cfg.id); } catch (Throwable ignored) {}
            }
        }
        AuditHelper.log(exchange, null, "批量导入外接 MCP", "count=" + imported.size() + ", list=" + listName);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("importedCount", imported.size());
        res.put("mcpClients", engine.getMcpManager().listClientSnapshots());
        res.put("mcpLists", engine.getConfigStore().listMcpListNames());
        WebJson.sendOk(exchange, res);
    }

    // ---- Unified Tool Catalog & Native Tool Toggles ----

    public void listUnifiedTools(HttpServerExchange exchange) {
        WebJson.sendOk(exchange, engine.getUnifiedToolCatalog());
    }

    public void updateNativeTools(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        List<String> disabled = new ArrayList<String>();
        if (body.has("disabledTools") && body.get("disabledTools").isJsonArray()) {
            for (JsonElement el : body.getAsJsonArray("disabledTools")) {
                if (el != null && !el.isJsonNull()) disabled.add(el.getAsString());
            }
        }
        engine.getConfigStore().setDisabledNativeTools(disabled);
        AuditHelper.log(exchange, null, "更新原生工具启停状态", "disabled=" + disabled.size());
        WebJson.sendOk(exchange, engine.getUnifiedToolCatalog());
    }

    // ---- Skills Management CRUD & SKILL.md Import ----

    public void listSkills(HttpServerExchange exchange) {
        WebJson.sendOk(exchange, engine.getSkillStore().listPublicMaps());
    }

    public void createSkill(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        HarnessSkill parsed = HarnessSkillStore.parseFromJson(body);
        boolean isImport = body.has("markdown") && !body.get("markdown").isJsonNull()
                && !body.get("markdown").getAsString().trim().isEmpty();
        HarnessSkill saved = engine.getSkillStore().upsert(parsed, !isImport);
        AuditHelper.log(exchange, null, isImport ? "导入 Skill 技能" : "新增 Skill 技能", saved.id + " (" + saved.name + ")");
        WebJson.sendOk(exchange, saved.toMap());
    }

    public void updateSkill(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String id = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String cleanId = id != null ? id.trim() : "";
        if (!cleanId.isEmpty()) {
            body.addProperty("id", cleanId);
        }
        HarnessSkill existing = cleanId.isEmpty() ? null : engine.getSkillStore().get(cleanId);
        HarnessSkill merged = HarnessSkillStore.mergeFromJson(existing, body);
        HarnessSkill saved = engine.getSkillStore().upsert(merged, false);
        AuditHelper.log(exchange, null, "更新 Skill 技能", saved.id + " (enabled=" + saved.enabled + ", mode=" + saved.mode + ")");
        WebJson.sendOk(exchange, saved.toMap());
    }

    public void deleteSkill(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String id = WebJson.pathParam(exchange, "id");
        boolean deleted = engine.getSkillStore().delete(id);
        if (deleted) {
            AuditHelper.log(exchange, null, "删除 Skill 技能", id);
        }
        WebJson.sendOk(exchange, Collections.singletonMap("deleted", deleted));
    }

    // ---- Per-Shell Conversation History CRUD ----

    public void listSessions(HttpServerExchange exchange) {
        AuthContext auth = AuthContext.get(exchange);
        String user = auth != null ? auth.username : "operator";
        String shellId = WebJson.queryParam(exchange, "shellId");
        boolean filterByShell = exchange.getQueryParameters().containsKey("shellId");
        WebJson.sendOk(exchange, engine.getSessionStore().listSessions(user, shellId, filterByShell));
    }

    public void getSession(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        AuthContext auth = AuthContext.get(exchange);
        String user = auth != null ? auth.username : "operator";
        boolean isAdmin = auth != null && auth.isAdmin();
        JsonObject doc = engine.getSessionStore().getSession(id, user, isAdmin);
        if (doc == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Session not found: " + id);
            return;
        }
        WebJson.sendOk(exchange, doc);
    }

    public void saveSession(HttpServerExchange exchange) throws Exception {
        String id = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        AuthContext auth = AuthContext.get(exchange);
        String user = auth != null ? auth.username : "operator";
        boolean isAdmin = auth != null && auth.isAdmin();
        Map<String, Object> saved = engine.getSessionStore().saveSession(id, user, isAdmin, body);
        WebJson.sendOk(exchange, saved);
    }

    public void deleteSession(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        AuthContext auth = AuthContext.get(exchange);
        String user = auth != null ? auth.username : "operator";
        boolean isAdmin = auth != null && auth.isAdmin();
        boolean deleted = engine.getSessionStore().deleteSession(id, user, isAdmin);
        WebJson.sendOk(exchange, Collections.singletonMap("deleted", deleted));
    }

    private Map<String, Object> findSnapshot(String id) {
        for (Map<String, Object> s : engine.getMcpManager().listClientSnapshots()) {
            if (id.equals(s.get("id"))) return s;
        }
        return Collections.singletonMap("id", id);
    }

    public void shutdown() {
        try { heartbeatExec.shutdownNow(); } catch (Throwable ignored) {}
    }
}
