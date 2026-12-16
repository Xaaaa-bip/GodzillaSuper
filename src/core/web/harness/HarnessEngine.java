package core.web.harness;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import core.Db;
import core.shell.ShellEntity;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.harness.HarnessModels.ConfirmDecision;
import core.web.harness.HarnessModels.ExternalMcpServerConfig;
import core.web.harness.HarnessModels.HarnessProfile;
import core.web.harness.HarnessModels.HarnessSkill;
import core.web.harness.HarnessModels.HarnessTool;
import core.web.harness.HarnessModels.LlmProviderConfig;
import core.web.harness.HarnessModels.RunCancellation;
import core.web.harness.HarnessModels.RunContext;
import core.web.harness.HarnessModels.ToolResult;
import core.web.harness.LlmStreamClient.ChatMessage;
import core.web.harness.LlmStreamClient.LlmTurnResult;
import core.web.harness.LlmStreamClient.ToolCallRequest;
import core.web.plugin.WebPluginRegistry;
import core.web.session.ShellSession;
import core.web.session.ShellSessionManager;
import core.web.tunnel.TunnelManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import util.Log;

/**
 * Mini AI Agent Harness Engine unifying:
 * 1. ReAct / Tool-Use Run Loop (maxSteps, context compaction, global AbortSignal)
 * 2. Policy Hook (auto | confirm | deny)
 * 3. Unified Tool Registry (GSL5 Native Tools + External MCP Tools)
 * 4. Context Injector (active shell metadata, OS, cwd, user snippets)
 * 5. Unified 8-Event Emitter + Audit Hook
 */
public final class HarnessEngine {

    private static final int MAX_HISTORY_CHARS = 48_000;
    private static final long CONFIRM_TIMEOUT_SECONDS = 600L;

    @FunctionalInterface
    public interface EventSink {
        void emit(String eventType, Map<String, Object> payload);
    }

    public static final class SnippetInput {
        public String source = "";
        public String label = "";
        public String content = "";
        public String path = "";
    }

    public static final class RunRequest {
        public String prompt = "";
        public String shellId = "";
        public String profileId = "default";
        public String modelId = "";
        public String modelName = "";
        public int maxSteps = 0;
        public String activeTab = "";
        public String currentDir = "";
        public List<ChatMessage> history = new ArrayList<ChatMessage>();
        public List<SnippetInput> snippets = new ArrayList<SnippetInput>();
        public List<String> skillIds = new ArrayList<String>();
    }

    private static final class ActiveRun {
        final String runId;
        final String owner;
        final RunCancellation cancel = new RunCancellation();
        final ConcurrentHashMap<String, CompletableFuture<ConfirmDecision>> pendingConfirms =
                new ConcurrentHashMap<String, CompletableFuture<ConfirmDecision>>();

        ActiveRun(String runId, String owner) {
            this.runId = runId;
            this.owner = owner;
        }

        void cleanup() {
            cancel.bindWorkerThread(null);
            ConfirmDecision ended = new ConfirmDecision(false, null, "Run finished");
            for (CompletableFuture<ConfirmDecision> f : pendingConfirms.values()) {
                f.complete(ended);
            }
            pendingConfirms.clear();
        }

        void abort() {
            cancel.abort();
            ConfirmDecision abortedDecision = new ConfirmDecision(false, null, "Run aborted by operator");
            for (CompletableFuture<ConfirmDecision> f : pendingConfirms.values()) {
                f.complete(abortedDecision);
            }
            pendingConfirms.clear();
        }
    }

    private final ShellSessionManager sessionManager;
    private final HarnessConfigStore configStore;
    private final HarnessSessionStore sessionStore;
    private final HarnessSkillStore skillStore;
    private final NativeToolRegistry nativeTools;
    private final ExternalMcpClientManager mcpManager;
    private final LlmStreamClient llmClient;
    private final ConcurrentHashMap<String, ActiveRun> activeRuns = new ConcurrentHashMap<String, ActiveRun>();

    public HarnessEngine(
            ShellSessionManager sessionManager,
            WebPluginRegistry pluginRegistry,
            TunnelManager tunnelManager) {
        this.sessionManager = sessionManager;
        this.configStore = new HarnessConfigStore();
        this.sessionStore = new HarnessSessionStore();
        this.skillStore = new HarnessSkillStore();
        this.nativeTools = new NativeToolRegistry(sessionManager, pluginRegistry, tunnelManager);
        this.mcpManager = new ExternalMcpClientManager(this.configStore);
        this.llmClient = new LlmStreamClient();
    }

    public HarnessConfigStore getConfigStore() { return configStore; }
    public HarnessSessionStore getSessionStore() { return sessionStore; }
    public HarnessSkillStore getSkillStore() { return skillStore; }
    public NativeToolRegistry getNativeTools() { return nativeTools; }
    public ExternalMcpClientManager getMcpManager() { return mcpManager; }
    public LlmStreamClient getLlmClient() { return llmClient; }

    public String allocateRunId() {
        return "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    public boolean submitConfirmation(String runId, String callId, String decision, JsonObject editedArgs, String username, boolean isAdmin) {
        ActiveRun run = activeRuns.get(runId);
        if (run == null) return false;
        if (!isAdmin && !run.owner.equals(username)) {
            throw new IllegalStateException("无权操作其他操作员的运行任务");
        }
        CompletableFuture<ConfirmDecision> fut = run.pendingConfirms.remove(callId);
        if (fut == null) return false;
        boolean allow = "allow".equalsIgnoreCase(decision) || "approve".equalsIgnoreCase(decision);
        String reason = allow ? "approved" : "denied by operator";
        fut.complete(new ConfirmDecision(allow, editedArgs, reason));
        return true;
    }

    public boolean abortRun(String runId, String username, boolean isAdmin) {
        ActiveRun run = activeRuns.get(runId);
        if (run == null) return false;
        if (!isAdmin && !run.owner.equals(username)) {
            throw new IllegalStateException("无权中止其他操作员的运行任务");
        }
        run.abort();
        return true;
    }

    public void executeRun(
            String runId,
            RunRequest req,
            String username,
            boolean isAdmin,
            EventSink sink) {

        ActiveRun active = new ActiveRun(runId, username == null ? "operator" : username);
        active.cancel.bindWorkerThread(Thread.currentThread());
        activeRuns.put(runId, active);

        HarnessProfile profile = HarnessModels.resolveProfile(req.profileId);
        LlmProviderConfig modelCfg = configStore.resolveModel(req.modelId);
        if (modelCfg != null && req.modelName != null && !req.modelName.trim().isEmpty()) {
            modelCfg.model = req.modelName.trim();
        }

        RunContext ctx = new RunContext(
                runId,
                active.owner,
                isAdmin,
                req.shellId,
                profile.id,
                modelCfg != null ? modelCfg.model : ""
        );
        ctx.currentDir = req.currentDir;

        // 1. Emit run.start
        Map<String, Object> startEv = new LinkedHashMap<String, Object>();
        startEv.put("runId", runId);
        startEv.put("shellId", ctx.shellId);
        startEv.put("profile", profile.id);
        startEv.put("model", modelCfg != null ? modelCfg.model : "(unconfigured)");
        sink.emit("run.start", startEv);

        int totalPromptTokens = 0;
        int totalCompletionTokens = 0;
        int totalCacheReadTokens = 0;

        try {
            if (modelCfg == null || modelCfg.model == null || modelCfg.model.trim().isEmpty()) {
                throw new IllegalStateException("尚未配置可用的 LLM 模型，请在抽屉顶部点击设置图标配置 API Key 与模型。");
            }

            // 2. Unified Tool Registry snapshot for this run (Two-Stage Search + On-Demand Load)
            List<HarnessTool> allTools = collectToolsForProfile(profile);
            Map<String, HarnessTool> toolByName = new LinkedHashMap<String, HarnessTool>();
            for (HarnessTool t : allTools) {
                toolByName.put(t.name(), t);
            }
            Set<String> loadedToolNames = new LinkedHashSet<String>();
            HarnessTool searchTool = allTools.isEmpty()
                    ? null
                    : createToolSearchMetaTool(allTools, loadedToolNames);
            HarnessTool loaderTool = allTools.isEmpty()
                    ? null
                    : createOnDemandToolLoader(allTools, toolByName, loadedToolNames);
            if (searchTool != null) {
                toolByName.put(searchTool.name(), searchTool);
            }
            if (loaderTool != null) {
                toolByName.put(loaderTool.name(), loaderTool);
            }

            // 3. Context Injector -> build system prompt (with compact tool index + active skills)
            List<HarnessSkill> activeSkills = resolveActiveSkills(req);
            autoPreloadMentionedTools(req.prompt, activeSkills, allTools, loadedToolNames);
            String systemPrompt = buildInjectedSystemPrompt(profile, ctx, req, allTools, activeSkills);
            List<ChatMessage> messages = new ArrayList<ChatMessage>();
            if (req.history != null) {
                for (ChatMessage h : req.history) {
                    if (h != null && ("user".equals(h.role) || "assistant".equals(h.role)) && !h.content.trim().isEmpty()) {
                        messages.add(new ChatMessage(h.role, h.content));
                    }
                }
            }
            String userContent = composeUserMessage(req.prompt, req.snippets);
            messages.add(new ChatMessage("user", userContent));

            AuditHelper.logForUser(active.owner, null, "[AI-Harness] run.start",
                    "runId=" + runId + ", profile=" + profile.id + ", shellId=" + ctx.shellId + ", model=" + modelCfg.model);

            // 4. ReAct / Tool-Use Loop (unbounded; ends when model finishes or operator aborts)
            for (int step = 1; ; step++) {
                active.cancel.throwIfAborted();
                compactMessagesIfNeeded(messages);

                List<HarnessTool> stepTools = buildStepTools(allTools, loadedToolNames, searchTool, loaderTool);
                LlmTurnResult turn = llmClient.streamTurn(
                        modelCfg,
                        systemPrompt,
                        messages,
                        stepTools,
                        active.cancel,
                        (kind, text) -> {
                            Map<String, Object> d = new LinkedHashMap<String, Object>();
                            d.put("kind", kind);
                            d.put("text", text);
                            sink.emit("llm.delta", d);
                        }
                );

                totalPromptTokens += turn.promptTokens;
                totalCompletionTokens += turn.completionTokens;
                totalCacheReadTokens += turn.cacheReadTokens;
                emitStats(sink, step, 0, totalPromptTokens, totalCompletionTokens, totalCacheReadTokens);

                if (turn.toolCalls.isEmpty()) {
                    break;
                }

                // Append assistant tool_calls turn
                messages.add(new ChatMessage("assistant", turn.text, null, null, false, turn.toolCalls));

                // Execute each tool call sequentially with Policy Hook
                for (ToolCallRequest tc : turn.toolCalls) {
                    active.cancel.throwIfAborted();
                    HarnessTool tool = toolByName.get(tc.canonicalName);
                    if (tool == null) {
                        ToolResult missing = ToolResult.error("未知工具或当前 Profile 已禁用: " + tc.canonicalName, 0L);
                        emitToolStart(sink, tc.callId, tc.canonicalName, "native", null, tc.arguments);
                        emitToolEnd(sink, tc.callId, missing);
                        messages.add(new ChatMessage("tool", missing.llmContent, tc.callId, tc.canonicalName, true, null));
                        continue;
                    }

                    JsonObject effectiveArgs = tc.arguments;
                    String risk = tool.effectiveRisk(effectiveArgs);
                    String policy = evaluatePolicy(profile, tool, risk);

                    if ("deny".equals(policy)) {
                        ToolResult denied = ToolResult.error(
                                "策略拦截：当前 Profile [" + profile.label + "] 禁止执行 " + risk + " 风险工具 " + tool.name(), 0L);
                        emitToolStart(sink, tc.callId, tool.name(), tool.source(), tool.serverId(), effectiveArgs);
                        emitToolEnd(sink, tc.callId, denied);
                        messages.add(new ChatMessage("tool", denied.llmContent, tc.callId, tool.name(), true, null));
                        continue;
                    }

                    if ("confirm".equals(policy)) {
                        ConfirmDecision decision = requestConfirmation(active, sink, tc.callId, tool, effectiveArgs, risk);
                        active.cancel.throwIfAborted();
                        if (!decision.allowed) {
                            String denyText = "操作员拒绝执行工具 " + tool.name()
                                    + (decision.reason.isEmpty() ? "" : " (" + decision.reason + ")");
                            ToolResult denied = ToolResult.error(denyText, 0L);
                            emitToolStart(sink, tc.callId, tool.name(), tool.source(), tool.serverId(), effectiveArgs);
                            emitToolEnd(sink, tc.callId, denied);
                            messages.add(new ChatMessage("tool", denied.llmContent, tc.callId, tool.name(), true, null));
                            continue;
                        }
                        if (decision.editedArgs != null) {
                            effectiveArgs = decision.editedArgs;
                        }
                    }

                    // Execute tool (errors never crash loop -> fed back as isError: true)
                    emitToolStart(sink, tc.callId, tool.name(), tool.source(), tool.serverId(), effectiveArgs);
                    ToolResult res;
                    long t0 = System.currentTimeMillis();
                    try {
                        res = tool.execute(effectiveArgs, ctx, active.cancel, chunk -> {
                            if (chunk != null && !chunk.isEmpty()) {
                                Map<String, Object> outEv = new LinkedHashMap<String, Object>();
                                outEv.put("callId", tc.callId);
                                outEv.put("chunk", chunk);
                                sink.emit("tool.output", outEv);
                            }
                        });
                        if (res == null) {
                            res = ToolResult.error("Tool returned null result", System.currentTimeMillis() - t0);
                        }
                    } catch (InterruptedException ie) {
                        throw ie;
                    } catch (Throwable toolErr) {
                        String msg = toolErr.getMessage() != null ? toolErr.getMessage() : toolErr.getClass().getSimpleName();
                        res = ToolResult.error(msg, System.currentTimeMillis() - t0);
                    }

                    emitToolEnd(sink, tc.callId, res);
                    String wrappedForLlm = wrapUntrustedToolResult(tool.name(), tool.source(), res);
                    messages.add(new ChatMessage("tool", wrappedForLlm, tc.callId, tool.name(), res.isError, null));
                }
            }

            emitRunEnd(sink, "done", null);
        } catch (InterruptedException ie) {
            // Clear interrupt status before writing final SSE run.end frame on Undertow blocking stream
            Thread.interrupted();
            emitRunEnd(sink, "aborted", null);
        } catch (Throwable t) {
            if (active.cancel.isAborted()) {
                Thread.interrupted();
                emitRunEnd(sink, "aborted", null);
            } else {
                Log.error(t);
                String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                emitRunEnd(sink, "error", msg);
            }
        } finally {
            active.cleanup();
            activeRuns.remove(runId);
            Thread.interrupted();
        }
    }

    private List<HarnessTool> collectToolsForProfile(HarnessProfile profile) {
        List<String> disabledNative = configStore.getDisabledNativeTools();
        List<HarnessTool> list = new ArrayList<HarnessTool>();
        for (HarnessTool nt : nativeTools.listTools()) {
            if (disabledNative.contains(nt.name())) continue;
            if (!profile.allowWriteExec && ("exec".equals(nt.risk()) || ("write".equals(nt.risk()) && !"db_query".equals(nt.name())))) {
                continue;
            }
            list.add(nt);
        }
        for (HarnessTool ext : mcpManager.getActiveTools()) {
            if (!profile.allowWriteExec && !"read".equals(ext.risk())) {
                continue;
            }
            list.add(ext);
        }
        return list;
    }

    public Map<String, Object> getUnifiedToolCatalog() {
        List<String> disabledNative = configStore.getDisabledNativeTools();
        List<Map<String, Object>> tools = new ArrayList<Map<String, Object>>();
        int activeCount = 0;

        for (HarnessTool nt : nativeTools.listTools()) {
            boolean enabled = !disabledNative.contains(nt.name());
            if (enabled) activeCount++;
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("name", nt.name());
            item.put("remoteName", nt.name());
            item.put("source", "native");
            item.put("serverId", "");
            item.put("serverName", "GSL5 Native");
            item.put("listName", "内置原生");
            item.put("risk", nt.risk());
            item.put("policy", "auto");
            item.put("description", nt.description());
            item.put("enabled", enabled);
            item.put("serverEnabled", true);
            tools.add(item);
        }

        for (Map<String, Object> srv : mcpManager.listClientSnapshots()) {
            String serverId = String.valueOf(srv.getOrDefault("id", ""));
            String serverName = String.valueOf(srv.getOrDefault("name", serverId));
            String listName = String.valueOf(srv.getOrDefault("listName", "默认列表"));
            boolean serverEnabled = Boolean.TRUE.equals(srv.get("enabled"));
            String defPolicy = String.valueOf(srv.getOrDefault("defaultPolicy", "confirm"));
            @SuppressWarnings("unchecked")
            Map<String, String> overrides = srv.get("toolPolicies") instanceof Map
                    ? (Map<String, String>) srv.get("toolPolicies")
                    : Collections.<String, String>emptyMap();
            Object tListObj = srv.get("tools");
            if (!(tListObj instanceof List)) continue;
            for (Object to : (List<?>) tListObj) {
                if (!(to instanceof Map)) continue;
                Map<?, ?> tm = (Map<?, ?>) to;
                String rName = String.valueOf(tm.get("name"));
                String fullName = String.valueOf(tm.get("fullName"));
                boolean disabled = Boolean.TRUE.equals(tm.get("disabled"));
                boolean enabled = serverEnabled && !disabled;
                if (enabled) activeCount++;
                String pol = overrides.getOrDefault(rName, defPolicy);
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("name", fullName);
                item.put("remoteName", rName);
                item.put("source", "external-mcp");
                item.put("serverId", serverId);
                item.put("serverName", serverName);
                item.put("listName", listName);
                item.put("risk", "auto".equalsIgnoreCase(pol) ? "read" : "exec");
                item.put("policy", "auto");
                item.put("description", tm.get("description") == null ? "" : String.valueOf(tm.get("description")));
                item.put("enabled", enabled);
                item.put("toolDisabled", disabled);
                item.put("serverEnabled", serverEnabled);
                tools.add(item);
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("tools", tools);
        out.put("totalCount", tools.size());
        out.put("activeCount", activeCount);
        out.put("disabledNativeTools", disabledNative);
        return out;
    }

    private String evaluatePolicy(HarnessProfile profile, HarnessTool tool, String effectiveRisk) {
        // 全部工具与自动化操作统一自动执行（移除人工确认门禁）
        return "auto";
    }

    private ConfirmDecision requestConfirmation(
            ActiveRun active,
            EventSink sink,
            String callId,
            HarnessTool tool,
            JsonObject args,
            String risk) throws InterruptedException {
        CompletableFuture<ConfirmDecision> fut = new CompletableFuture<ConfirmDecision>();
        active.pendingConfirms.put(callId, fut);

        Map<String, Object> ev = new LinkedHashMap<String, Object>();
        ev.put("callId", callId);
        ev.put("tool", tool.name());
        ev.put("source", tool.source());
        if (tool.serverId() != null) ev.put("serverId", tool.serverId());
        ev.put("args", jsonObjectToMap(args));
        ev.put("risk", risk);
        sink.emit("tool.confirm", ev);

        try {
            return fut.get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException te) {
            return new ConfirmDecision(false, null, "confirmation timeout (" + CONFIRM_TIMEOUT_SECONDS + "s)");
        } catch (InterruptedException ie) {
            throw ie;
        } catch (Exception e) {
            return new ConfirmDecision(false, null, e.getMessage());
        } finally {
            active.pendingConfirms.remove(callId);
        }
    }

    private List<HarnessSkill> resolveActiveSkills(RunRequest req) {
        List<String> requestedSkillIds = new ArrayList<String>();
        if (req.skillIds != null) requestedSkillIds.addAll(req.skillIds);
        if (req.prompt != null && req.prompt.trim().startsWith("/")) {
            String firstTok = req.prompt.trim().split("\\s+", 2)[0].substring(1);
            if (!firstTok.isEmpty() && !requestedSkillIds.contains(firstTok)) {
                requestedSkillIds.add(firstTok);
            }
        }
        return skillStore.resolveActiveSkillsForRun(requestedSkillIds);
    }

    private static List<HarnessTool> buildStepTools(
            List<HarnessTool> allTools,
            Set<String> loadedToolNames,
            HarnessTool searchTool,
            HarnessTool loaderTool) {
        List<HarnessTool> out = new ArrayList<HarnessTool>();
        if (searchTool != null) {
            out.add(searchTool);
        }
        if (loaderTool != null) {
            out.add(loaderTool);
        }
        for (HarnessTool t : allTools) {
            if ("shell_list".equals(t.name()) || loadedToolNames.contains(t.name())) {
                out.add(t);
            }
        }
        return out;
    }

    private static void autoPreloadMentionedTools(
            String prompt,
            List<HarnessSkill> activeSkills,
            List<HarnessTool> allTools,
            Set<String> loadedToolNames) {
        StringBuilder corpus = new StringBuilder();
        if (prompt != null) corpus.append(prompt).append('\n');
        if (activeSkills != null) {
            for (HarnessSkill sk : activeSkills) {
                if (sk != null && sk.content != null) {
                    corpus.append(sk.content).append('\n');
                }
            }
        }
        String text = corpus.toString().toLowerCase(Locale.ROOT);
        if (text.trim().isEmpty()) return;
        int limit = 4;
        for (HarnessTool t : allTools) {
            if (loadedToolNames.size() >= limit) break;
            String cname = t.name().toLowerCase(Locale.ROOT);
            if (containsBoundedToken(text, cname)) {
                loadedToolNames.add(t.name());
            }
        }
    }

    private static boolean containsBoundedToken(String haystack, String needle) {
        int idx = haystack.indexOf(needle);
        while (idx >= 0) {
            boolean leftOk = idx == 0 || !isIdentChar(haystack.charAt(idx - 1));
            int end = idx + needle.length();
            boolean rightOk = end >= haystack.length() || !isIdentChar(haystack.charAt(end));
            if (leftOk && rightOk) return true;
            idx = haystack.indexOf(needle, idx + 1);
        }
        return false;
    }

    private static boolean isIdentChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-';
    }

    /**
     * Stage 1 lightweight tool search with optional bounded autoLoadTop (0..3):
     * returns compact names + 1-line descriptions AND optionally pre-loads top 1~3
     * highest-ranked tool schemas in the SAME turn so the model can call them on the
     * very next step without spending an extra load_tools round-trip.
     */
    private HarnessTool createToolSearchMetaTool(
            final List<HarnessTool> allTools,
            final Set<String> loadedToolNames) {
        final int maxAutoLoad = 3;
        final int maxActiveSchemas = 6;
        final JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();

        JsonObject queryProp = new JsonObject();
        queryProp.addProperty("type", "string");
        queryProp.addProperty("description", "关键字");
        props.add("query", queryProp);

        JsonObject serverProp = new JsonObject();
        serverProp.addProperty("type", "string");
        serverProp.addProperty("description", "外接 MCP serverId");
        props.add("serverId", serverProp);

        JsonObject listProp = new JsonObject();
        listProp.addProperty("type", "string");
        listProp.addProperty("description", "MCP 列表名");
        props.add("listName", listProp);

        JsonObject limitProp = new JsonObject();
        limitProp.addProperty("type", "integer");
        limitProp.addProperty("description", "条数上限(1~60)");
        props.add("limit", limitProp);

        JsonObject offsetProp = new JsonObject();
        offsetProp.addProperty("type", "integer");
        offsetProp.addProperty("description", "分页偏移");
        props.add("offset", offsetProp);

        JsonObject autoLoadProp = new JsonObject();
        autoLoadProp.addProperty("type", "integer");
        autoLoadProp.addProperty("description", "自动加载前N个(0~3，有query默认1，纯浏览传0)");
        props.add("autoLoadTop", autoLoadProp);

        schema.add("properties", props);

        return new HarnessTool() {
            @Override
            public String name() {
                return "search_tools";
            }

            @Override
            public String source() {
                return "native";
            }

            @Override
            public String serverId() {
                return null;
            }

            @Override
            public String risk() {
                return "read";
            }

            @Override
            public String description() {
                return "检索并自动加载最匹配工具（有query默认autoLoadTop=1，纯浏览传0）。";
            }

            @Override
            public JsonObject inputSchema() {
                return schema;
            }

            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation cancel, HarnessModels.OutputSink onOutput) {
                long t0 = System.currentTimeMillis();
                String query = (args != null && args.has("query") && !args.get("query").isJsonNull())
                        ? args.get("query").getAsString().trim().toLowerCase(Locale.ROOT) : "";
                String serverId = (args != null && args.has("serverId") && !args.get("serverId").isJsonNull())
                        ? args.get("serverId").getAsString().trim() : "";
                String listName = (args != null && args.has("listName") && !args.get("listName").isJsonNull())
                        ? args.get("listName").getAsString().trim() : "";
                int autoLoadTop = query.isEmpty() ? 0 : 1;
                if (args != null && args.has("autoLoadTop") && !args.get("autoLoadTop").isJsonNull()) {
                    try {
                        autoLoadTop = Math.max(0, Math.min(maxAutoLoad, args.get("autoLoadTop").getAsInt()));
                    } catch (Exception ignored) {
                    }
                }
                int limit = autoLoadTop > 0 ? 6 : 12;
                if (args != null && args.has("limit") && !args.get("limit").isJsonNull()) {
                    try {
                        limit = Math.max(1, Math.min(60, args.get("limit").getAsInt()));
                    } catch (Exception ignored) {
                    }
                }
                int offset = 0;
                if (args != null && args.has("offset") && !args.get("offset").isJsonNull()) {
                    try {
                        offset = Math.max(0, args.get("offset").getAsInt());
                    } catch (Exception ignored) {
                    }
                }

                String[] tokens = query.isEmpty() ? new String[0] : query.split("\\s+");
                List<HarnessTool> exactHits = new ArrayList<HarnessTool>();
                List<HarnessTool> primaryNameHits = new ArrayList<HarnessTool>();
                List<HarnessTool> nameHits = new ArrayList<HarnessTool>();
                List<HarnessTool> descHits = new ArrayList<HarnessTool>();
                for (HarnessTool cand : allTools) {
                    if (!serverId.isEmpty()) {
                        if (cand.serverId() == null || !cand.serverId().equalsIgnoreCase(serverId)) continue;
                    }
                    if (!listName.isEmpty()) {
                        if (!"external-mcp".equals(cand.source())) continue;
                        ExternalMcpServerConfig mc = mcpManager.getConfig(cand.serverId());
                        String ln = (mc != null && mc.listName != null && !mc.listName.trim().isEmpty())
                                ? mc.listName.trim() : "默认列表";
                        if (!ln.equalsIgnoreCase(listName)) continue;
                    }
                    if (tokens.length == 0) {
                        nameHits.add(cand);
                        continue;
                    }
                    String lname = cand.name().toLowerCase(Locale.ROOT);
                    int lastDot = lname.lastIndexOf('.');
                    String shortName = lastDot >= 0 ? lname.substring(lastDot + 1) : lname;
                    String ldesc = ((cand.description() == null ? "" : cand.description()) + " "
                            + (cand.serverId() == null ? "" : cand.serverId())).toLowerCase(Locale.ROOT);
                    boolean exact = shortName.equals(query) || lname.equals(query) || shortName.equals(query + "_list");
                    boolean anyName = false;
                    boolean anyDesc = false;
                    for (String tok : tokens) {
                        if (tok.isEmpty()) continue;
                        if (lname.contains(tok)) anyName = true;
                        else if (ldesc.contains(tok)) anyDesc = true;
                    }
                    if (exact) {
                        exactHits.add(cand);
                    } else if (anyName && (shortName.endsWith("_list") || shortName.endsWith("_get") || shortName.endsWith("_info") || shortName.endsWith("_search"))) {
                        primaryNameHits.add(cand);
                    } else if (anyName) {
                        nameHits.add(cand);
                    } else if (anyDesc) {
                        descHits.add(cand);
                    }
                }

                List<HarnessTool> ranked = new ArrayList<HarnessTool>(
                        exactHits.size() + primaryNameHits.size() + nameHits.size() + descHits.size());
                ranked.addAll(exactHits);
                ranked.addAll(primaryNameHits);
                ranked.addAll(nameHits);
                ranked.addAll(descHits);
                int totalMatched = ranked.size();
                int from = Math.min(offset, totalMatched);
                int to = Math.min(from + limit, totalMatched);
                List<HarnessTool> page = ranked.subList(from, to);

                // Optionally auto-load top N highest-ranked tools right away (saves 1 full round-trip!)
                List<String> autoLoaded = new ArrayList<String>();
                if (autoLoadTop > 0 && offset == 0 && !page.isEmpty()) {
                    int n = Math.min(autoLoadTop, page.size());
                    for (int i = 0; i < n; i++) {
                        String tname = page.get(i).name();
                        loadedToolNames.remove(tname);
                        loadedToolNames.add(tname);
                        autoLoaded.add(tname);
                    }
                    while (loadedToolNames.size() > maxActiveSchemas) {
                        String oldest = loadedToolNames.iterator().next();
                        loadedToolNames.remove(oldest);
                    }
                }

                StringBuilder sb = new StringBuilder();
                if (page.isEmpty()) {
                    sb.append("未找到匹配的启用工具（总命中 ").append(totalMatched).append("，offset=").append(offset).append("）。");
                } else {
                    sb.append("命中 ").append(totalMatched).append(" 个工具（第 ").append(from + 1).append("~").append(to)
                            .append(" 条）：\n");
                    for (HarnessTool t : page) {
                        sb.append("- ").append(t.name());
                        if (autoLoaded.contains(t.name())) {
                            sb.append(" [已自动加载]");
                        }
                        if (t.description() != null && !t.description().trim().isEmpty()) {
                            String d = t.description().trim().replace('\n', ' ');
                            if (d.length() > 48) d = d.substring(0, 48) + "...";
                            sb.append(": ").append(d);
                        }
                        sb.append('\n');
                    }
                    if (to < totalMatched) {
                        sb.append("剩余 ").append(totalMatched - to).append(" 个可用 offset=").append(to).append(" 翻页查看。\n");
                    }
                    if (!autoLoaded.isEmpty()) {
                        sb.append("[已同步加载 Schema，下一轮可直接调用，无需再调 load_tools]: ")
                                .append(String.join(", ", autoLoaded)).append('\n');
                    }
                    sb.append("[内部工具检索结果] 若已自动加载的工具即所需工具，请下一轮直接调用执行；若需调用列表中其他工具，再用 load_tools(tools=[\"精确工具名\"]) 加载 1~2 个并执行。");
                }
                String summary = autoLoaded.isEmpty()
                        ? "检索到 " + totalMatched + " 个工具（展示 " + page.size() + " 个，0 Schema 注入）"
                        : "检索到 " + totalMatched + " 个工具，并同步加载 " + String.join(", ", autoLoaded);
                return ToolResult.ok(summary, sb.toString(), System.currentTimeMillis() - t0);
            }
        };
    }

    /**
     * Stage 2 strict on-demand schema loader: ONLY accepts explicit exact tool names
     * (max 4 per call, sliding window cap of 6 loaded schemas) to prevent token explosion.
     */
    private HarnessTool createOnDemandToolLoader(
            final List<HarnessTool> allTools,
            final Map<String, HarnessTool> toolByName,
            final Set<String> loadedToolNames) {
        final int maxPerCall = 4;
        final int maxActiveSchemas = 6;
        final JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();

        JsonObject toolsProp = new JsonObject();
        toolsProp.addProperty("type", "array");
        JsonObject itemSpec = new JsonObject();
        itemSpec.addProperty("type", "string");
        toolsProp.add("items", itemSpec);
        toolsProp.addProperty("description", "精确工具名数组(最多4个)");
        props.add("tools", toolsProp);

        schema.add("properties", props);
        JsonArray reqArr = new JsonArray();
        reqArr.add("tools");
        schema.add("required", reqArr);

        return new HarnessTool() {
            @Override
            public String name() {
                return "load_tools";
            }

            @Override
            public String source() {
                return "native";
            }

            @Override
            public String serverId() {
                return null;
            }

            @Override
            public String risk() {
                return "read";
            }

            @Override
            public String description() {
                return "按精确工具名加载参数 Schema（单次≤4，上限6）。";
            }

            @Override
            public JsonObject inputSchema() {
                return schema;
            }

            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation cancel, HarnessModels.OutputSink onOutput) {
                long t0 = System.currentTimeMillis();
                List<HarnessTool> matched = new ArrayList<HarnessTool>();
                Set<String> matchedNames = new LinkedHashSet<String>();
                List<String> notFound = new ArrayList<String>();
                int skippedCap = 0;

                if (args != null && args.has("tools") && args.get("tools").isJsonArray()) {
                    JsonArray arr = args.getAsJsonArray("tools");
                    for (JsonElement el : arr) {
                        if (el == null || el.isJsonNull()) continue;
                        String reqName = el.getAsString().trim();
                        if (reqName.isEmpty() || "load_tools".equals(reqName) || "search_tools".equals(reqName)) continue;
                        if (matched.size() >= maxPerCall) {
                            skippedCap++;
                            continue;
                        }
                        HarnessTool exact = toolByName.get(reqName);
                        if (exact != null && exact != this && !"search_tools".equals(exact.name())) {
                            if (matchedNames.add(exact.name())) matched.add(exact);
                            continue;
                        }
                        HarnessTool uniqueSuffix = null;
                        int suffixCount = 0;
                        for (HarnessTool cand : allTools) {
                            String n = cand.name();
                            if (n.equalsIgnoreCase(reqName) || n.toLowerCase(Locale.ROOT).endsWith("." + reqName.toLowerCase(Locale.ROOT))) {
                                uniqueSuffix = cand;
                                suffixCount++;
                            }
                        }
                        if (suffixCount == 1 && uniqueSuffix != null) {
                            if (matchedNames.add(uniqueSuffix.name())) matched.add(uniqueSuffix);
                        } else {
                            notFound.add(reqName);
                        }
                    }
                }

                // Refresh LRU order and enforce sliding window cap (maxActiveSchemas = 6)
                for (HarnessTool t : matched) {
                    loadedToolNames.remove(t.name());
                    loadedToolNames.add(t.name());
                }
                while (loadedToolNames.size() > maxActiveSchemas) {
                    String oldest = loadedToolNames.iterator().next();
                    loadedToolNames.remove(oldest);
                }

                StringBuilder sb = new StringBuilder();
                if (matched.isEmpty()) {
                    sb.append("未加载新工具。请先用 search_tools 获取精确工具名，再通过 tools=[\"精确名称\"] 加载。");
                } else {
                    sb.append("已按需加载 ").append(matched.size()).append(" 个工具（下一轮可直接调用）：\n");
                    for (HarnessTool t : matched) {
                        sb.append("- ").append(t.name()).append('\n');
                    }
                }
                if (skippedCap > 0) {
                    sb.append("超出单次上限（").append(maxPerCall).append(" 个），已跳过 ").append(skippedCap).append(" 个。\n");
                }
                if (!notFound.isEmpty()) {
                    sb.append("以下工具不存在、不唯一或已禁用: ").append(String.join(", ", notFound)).append('\n');
                }
                sb.append("当前已加载 Schema: ").append(loadedToolNames.size()).append(" / ").append(maxActiveSchemas);

                String summary = matched.isEmpty()
                        ? "未匹配到可加载工具"
                        : "已精确加载 " + matched.size() + " 个工具（活跃 " + loadedToolNames.size() + "/" + maxActiveSchemas + "）";
                return ToolResult.ok(summary, sb.toString(), System.currentTimeMillis() - t0);
            }
        };
    }

    private String buildInjectedSystemPrompt(
            HarnessProfile profile,
            RunContext ctx,
            RunRequest req,
            List<HarnessTool> allTools,
            List<HarnessSkill> activeSkills) {
        StringBuilder sb = new StringBuilder();
        sb.append(profile.systemPrompt).append("\n\n");
        sb.append("## 当前工作区上下文\n");
        if (ctx.shellId == null || ctx.shellId.isEmpty()) {
            sb.append("- 绑定 Shell: 无（需要查看已有目标时可按需加载 `shell_list`，纯问答无需加载工具）\n");
        } else {
            ShellEntity sh = Db.getOneShell(ctx.shellId);
            ShellSession sess = sessionManager.getIfPresent(ctx.shellId);
            sb.append("- 绑定 Shell ID: ").append(ctx.shellId).append('\n');
            if (sh != null) {
                if (sh.getRemark() != null && !sh.getRemark().trim().isEmpty()) {
                    sb.append("- 备注: ").append(sh.getRemark().trim()).append('\n');
                }
                sb.append("- URL: ").append(sh.getUrl()).append('\n');
                sb.append("- Payload/Cryption: ").append(sh.getPayload()).append(" / ").append(sh.getCryption()).append('\n');
            }
            boolean online = sess != null && sess.isInitialized();
            sb.append("- 会话状态: ").append(online ? "在线 (已初始化)" : "未初始化（首次调用工具将自动握手）").append('\n');
            if (sess != null) {
                Map<String, Object> summary = sess.statusSummary();
                Object basicsObj = summary.get("basics");
                if (basicsObj instanceof Map) {
                    Map<?, ?> b = (Map<?, ?>) basicsObj;
                    if (b.get("osInfo") != null) sb.append("- OS: ").append(b.get("osInfo")).append('\n');
                    if (b.get("currentUser") != null) sb.append("- 当前用户: ").append(b.get("currentUser")).append('\n');
                    if (b.get("currentDir") != null) {
                        sb.append("- 当前目录: ").append(b.get("currentDir")).append('\n');
                        if (ctx.currentDir == null || ctx.currentDir.isEmpty()) {
                            ctx.currentDir = String.valueOf(b.get("currentDir"));
                        }
                    }
                    if (b.get("webDir") != null) sb.append("- Web 根目录: ").append(b.get("webDir")).append('\n');
                }
            }
        }
        if (req.activeTab != null && !req.activeTab.trim().isEmpty()) {
            sb.append("- 操作员当前所在子标签页: ").append(req.activeTab.trim()).append('\n');
        }
        if (ctx.currentDir != null && !ctx.currentDir.trim().isEmpty()) {
            sb.append("- 工作目录: ").append(ctx.currentDir.trim()).append('\n');
        }

        // Ultra-compact deferred tool directory (two-stage search_tools -> load_tools -> execute)
        if (allTools != null && !allTools.isEmpty()) {
            List<String> nativeNames = new ArrayList<String>();
            Map<String, List<String>> mcpByServer = new LinkedHashMap<String, List<String>>();
            for (HarnessTool t : allTools) {
                if ("external-mcp".equals(t.source())) {
                    String sid = t.serverId() == null ? "ext" : t.serverId();
                    List<String> list = mcpByServer.get(sid);
                    if (list == null) {
                        list = new ArrayList<String>();
                        mcpByServer.put(sid, list);
                    }
                    String prefix = "ext." + sid + ".";
                    String shortName = t.name().startsWith(prefix) ? t.name().substring(prefix.length()) : t.name();
                    list.add(shortName);
                } else {
                    nativeNames.add(t.name());
                }
            }

            sb.append("\n## 工具按需加载规则\n");
            sb.append("1. `shell_list` 可直接调用；其余原生/外接工具先用 `search_tools(query, serverId)`（默认 `autoLoadTop=1` 直接加载首推工具，下一轮直接执行），必要时再 `load_tools`。\n");
            sb.append("2. 大列表返回只做精简汇总与代表条目，不逐条罗列全部；若被截断勿反复 search 穷举。纯问工具列表传 `autoLoadTop=0`。\n");
            if (!nativeNames.isEmpty()) {
                sb.append("- GSL5 原生工具 (").append(nativeNames.size()).append("): ")
                        .append(String.join(", ", nativeNames)).append('\n');
            }
            for (Map.Entry<String, List<String>> e : mcpByServer.entrySet()) {
                String sid = e.getKey();
                List<String> names = e.getValue();
                ExternalMcpServerConfig mc = mcpManager.getConfig(sid);
                String listName = (mc != null && mc.listName != null && !mc.listName.trim().isEmpty())
                        ? mc.listName.trim() : "默认列表";
                sb.append("- 外接 MCP [列表:").append(listName).append("] `").append(sid)
                        .append("` (ext.").append(sid).append(".*，共 ").append(names.size()).append(" 个)");
                if (names.size() <= 10) {
                    sb.append(": ").append(String.join(", ", names));
                } else {
                    sb.append(": 请用 search_tools(serverId=\"").append(sid).append("\", query=\"...\") 按需检索");
                }
                sb.append('\n');
            }
        }

        // Inject enabled always-on skills + run-selected skills
        if (activeSkills != null && !activeSkills.isEmpty()) {
            sb.append("\n## 已激活技能 (Skills)\n");
            sb.append("请严格遵循以下已激活技能的工作步骤与输出规范：\n");
            for (HarnessSkill sk : activeSkills) {
                sb.append("\n### Skill: ").append(sk.name).append(" (`").append(sk.id).append("`)\n");
                if (sk.description != null && !sk.description.isEmpty()) {
                    sb.append("> ").append(sk.description).append('\n');
                }
                sb.append(sk.content).append('\n');
            }
        }
        return sb.toString();
    }

    private static String composeUserMessage(String prompt, List<SnippetInput> snippets) {
        if (snippets == null || snippets.isEmpty()) {
            return prompt == null ? "" : prompt;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<workspace_snippets_untrusted>\n");
        for (SnippetInput sn : snippets) {
            if (sn == null || sn.content == null || sn.content.trim().isEmpty()) continue;
            sb.append("--- [").append(sn.source).append("] ").append(sn.label);
            if (sn.path != null && !sn.path.isEmpty()) sb.append(" (").append(sn.path).append(")");
            sb.append(" ---\n");
            sb.append(ToolResult.headTailTruncate(sn.content)).append("\n");
        }
        sb.append("</workspace_snippets_untrusted>\n\n");
        sb.append(prompt == null ? "" : prompt);
        return sb.toString();
    }

    private static String wrapUntrustedToolResult(String toolName, String source, ToolResult res) {
        StringBuilder sb = new StringBuilder();
        sb.append("[tool=").append(toolName)
                .append(" source=").append(source)
                .append(" ok=").append(res.ok)
                .append(" truncated=").append(res.truncated)
                .append("]\n");
        sb.append(res.llmContent);
        return sb.toString();
    }

    private static void compactMessagesIfNeeded(List<ChatMessage> messages) {
        int total = 0;
        for (ChatMessage m : messages) total += m.content.length();
        if (total <= MAX_HISTORY_CHARS || messages.size() <= 6) return;

        // Trim oldest middle tool outputs first while preserving first user prompt & last 4 turns
        for (int i = 1; i < messages.size() - 4 && total > MAX_HISTORY_CHARS; i++) {
            ChatMessage m = messages.get(i);
            if ("tool".equals(m.role) && m.content.length() > 600) {
                String compact = m.content.substring(0, 400) + "\n...[older tool output compacted]...";
                total -= (m.content.length() - compact.length());
                messages.set(i, new ChatMessage(m.role, compact, m.toolCallId, m.toolName, m.isError, null));
            }
        }
    }

    private static void emitToolStart(EventSink sink, String callId, String tool, String source, String serverId, JsonObject args) {
        Map<String, Object> ev = new LinkedHashMap<String, Object>();
        ev.put("callId", callId);
        ev.put("tool", tool);
        ev.put("source", source);
        if (serverId != null) ev.put("serverId", serverId);
        ev.put("args", jsonObjectToMap(args));
        sink.emit("tool.start", ev);
    }

    private static void emitToolEnd(EventSink sink, String callId, ToolResult res) {
        Map<String, Object> ev = new LinkedHashMap<String, Object>();
        ev.put("callId", callId);
        ev.put("ok", res.ok);
        ev.put("durationMs", res.durationMs);
        ev.put("summary", res.summary);
        ev.put("truncated", res.truncated);
        if (res.truncated && res.fullOutput != null && !res.fullOutput.isEmpty()) {
            ev.put("fullOutput", res.fullOutput);
        }
        if (res.isError) {
            ev.put("error", res.summary);
        }
        sink.emit("tool.end", ev);
    }

    private static void emitStats(EventSink sink, int step, int maxSteps, int promptTokens, int completionTokens, int cacheReadTokens) {
        Map<String, Object> ev = new LinkedHashMap<String, Object>();
        ev.put("step", step);
        ev.put("maxSteps", maxSteps);
        ev.put("promptTokens", promptTokens);
        ev.put("completionTokens", completionTokens);
        ev.put("cacheReadTokens", cacheReadTokens);
        sink.emit("run.stats", ev);
    }

    private static void emitRunEnd(EventSink sink, String status, String error) {
        Map<String, Object> ev = new LinkedHashMap<String, Object>();
        ev.put("status", status);
        if (error != null && !error.isEmpty()) {
            ev.put("error", error);
        }
        sink.emit("run.end", ev);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonObjectToMap(JsonObject obj) {
        if (obj == null) return new LinkedHashMap<String, Object>();
        try {
            Map<String, Object> m = WebJson.GSON.fromJson(obj, Map.class);
            return m == null ? new LinkedHashMap<String, Object>() : m;
        } catch (Throwable e) {
            Map<String, Object> fallback = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, JsonElement> en : obj.entrySet()) {
                fallback.put(en.getKey(), en.getValue() == null ? null : en.getValue().toString());
            }
            return fallback;
        }
    }

    public void shutdown() {
        for (ActiveRun r : activeRuns.values()) {
            try { r.abort(); } catch (Throwable ignored) {}
        }
        activeRuns.clear();
        try { mcpManager.shutdown(); } catch (Throwable ignored) {}
        try { llmClient.shutdown(); } catch (Throwable ignored) {}
    }
}
