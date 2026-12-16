package core.web.harness;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import core.web.WebJson;
import core.web.harness.HarnessModels.HarnessTool;
import core.web.harness.HarnessModels.LlmProviderConfig;
import core.web.harness.HarnessModels.RunCancellation;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Lightweight streaming HTTP client supporting both OpenAI-compatible Chat Completions
 * and Anthropic Messages APIs with tool calling, reasoning/thinking deltas, and AbortSignal.
 */
public final class LlmStreamClient {

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    private final OkHttpClient httpClient;

    public LlmStreamClient() {
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(180, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build();
    }

    @FunctionalInterface
    public interface DeltaConsumer {
        void onDelta(String kind, String text); // kind: "text" | "thinking"
    }

    public static final class ToolCallRequest {
        public final String callId;
        public final String wireName;
        public final String canonicalName;
        public final JsonObject arguments;
        public final String rawArguments;

        public ToolCallRequest(String callId, String wireName, String canonicalName, JsonObject arguments, String rawArguments) {
            this.callId = callId;
            this.wireName = wireName;
            this.canonicalName = canonicalName;
            this.arguments = arguments;
            this.rawArguments = rawArguments;
        }
    }

    public static final class ChatMessage {
        public final String role; // "system" | "user" | "assistant" | "tool"
        public final String content;
        public final String toolCallId;
        public final String toolName;
        public final boolean isError;
        public final List<ToolCallRequest> toolCalls;

        public ChatMessage(String role, String content) {
            this(role, content, null, null, false, null);
        }

        public ChatMessage(String role, String content, String toolCallId, String toolName, boolean isError, List<ToolCallRequest> toolCalls) {
            this.role = role;
            this.content = content == null ? "" : content;
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.isError = isError;
            this.toolCalls = toolCalls;
        }
    }

    public static final class LlmTurnResult {
        public final String text;
        public final String thinking;
        public final List<ToolCallRequest> toolCalls;
        public final int promptTokens;
        public final int completionTokens;
        public final int cacheReadTokens;

        public LlmTurnResult(String text, String thinking, List<ToolCallRequest> toolCalls, int promptTokens, int completionTokens) {
            this(text, thinking, toolCalls, promptTokens, completionTokens, 0);
        }

        public LlmTurnResult(String text, String thinking, List<ToolCallRequest> toolCalls, int promptTokens, int completionTokens, int cacheReadTokens) {
            this.text = text == null ? "" : text;
            this.thinking = thinking == null ? "" : thinking;
            this.toolCalls = toolCalls == null ? new ArrayList<ToolCallRequest>() : toolCalls;
            this.promptTokens = Math.max(0, promptTokens);
            this.completionTokens = Math.max(0, completionTokens);
            this.cacheReadTokens = Math.max(0, cacheReadTokens);
        }
    }

    public LlmTurnResult streamTurn(
            LlmProviderConfig cfg,
            String systemPrompt,
            List<ChatMessage> messages,
            List<HarnessTool> tools,
            RunCancellation signal,
            DeltaConsumer onDelta) throws Exception {
        if (cfg == null) {
            throw new IllegalStateException("未配置 LLM 模型，请在抽屉内配置模型与 API Key");
        }
        if (cfg.baseUrl == null || cfg.baseUrl.trim().isEmpty()) {
            throw new IllegalStateException("LLM Base URL 不能为空");
        }
        if (cfg.model == null || cfg.model.trim().isEmpty()) {
            throw new IllegalStateException("LLM 模型名称不能为空");
        }

        Map<String, String> canonicalToWire = new LinkedHashMap<String, String>();
        Map<String, String> wireToCanonical = new LinkedHashMap<String, String>();
        for (HarnessTool t : tools) {
            String wire = toSafeWireName(t.name(), wireToCanonical);
            canonicalToWire.put(t.name(), wire);
            wireToCanonical.put(wire, t.name());
        }

        if ("anthropic".equalsIgnoreCase(cfg.protocol)) {
            return streamAnthropic(cfg, systemPrompt, messages, tools, canonicalToWire, wireToCanonical, signal, onDelta);
        }
        return streamOpenAi(cfg, systemPrompt, messages, tools, canonicalToWire, wireToCanonical, signal, onDelta);
    }

    public Map<String, Object> testConnection(LlmProviderConfig cfg) throws Exception {
        long t0 = System.currentTimeMillis();
        List<ChatMessage> ping = new ArrayList<ChatMessage>();
        ping.add(new ChatMessage("user", "Reply with OK only."));
        LlmProviderConfig clone = cfg.copy();
        clone.maxTokens = 32;
        LlmTurnResult res = streamTurn(clone, "You are a connectivity test responder.", ping, new ArrayList<HarnessTool>(), new RunCancellation(), (k, t) -> {});
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ok", true);
        out.put("latencyMs", System.currentTimeMillis() - t0);
        out.put("reply", res.text.trim());
        out.put("model", clone.model);
        out.put("protocol", clone.protocol);
        return out;
    }

    /**
     * Queries the configured provider's live model-listing endpoint with smart multi-path fallback:
     * - Direct endpoint for the configured baseUrl (OpenAI / Anthropic / Gemini)
     * - Parent/origin `/v1/models` and `/models` with Bearer auth fallback (handles providers like
     *   DeepSeek `https://api.deepseek.com/anthropic` whose chat endpoint is under `/anthropic`
     *   while `/v1/models` is served at `https://api.deepseek.com/v1/models`)
     * - Ollama native `/api/tags` fallback
     */
    public List<Map<String, Object>> fetchRemoteModels(LlmProviderConfig cfg) throws Exception {
        if (cfg == null || cfg.baseUrl == null || cfg.baseUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("Base URL 不能为空");
        }
        String base = cfg.baseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);

        boolean isAnthropic = "anthropic".equalsIgnoreCase(cfg.protocol);
        boolean isGeminiNative = base.toLowerCase().contains("generativelanguage.googleapis.com")
                && !base.toLowerCase().contains("/openai");

        List<ModelProbe> probes = buildModelProbes(base, isAnthropic, isGeminiNative);
        IOException bestErr = null;
        for (ModelProbe probe : probes) {
            try {
                List<Map<String, Object>> parsed = queryModelsEndpoint(probe.url, cfg, probe.authMode);
                if (!parsed.isEmpty()) {
                    return parsed;
                }
            } catch (IOException e) {
                if (bestErr == null || isMoreInformativeError(e, bestErr)) {
                    bestErr = e;
                }
            }
        }

        if (bestErr != null) {
            throw bestErr;
        }
        return Collections.emptyList();
    }

    private static final class ModelProbe {
        final String url;
        final String authMode; // "anthropic" | "gemini" | "bearer"

        ModelProbe(String url, String authMode) {
            this.url = url;
            this.authMode = authMode;
        }
    }

    private static void addProbeUnique(List<ModelProbe> out, Set<String> seen, String url, String authMode) {
        if (url == null || url.trim().isEmpty()) return;
        String key = authMode + "|" + url;
        if (seen.add(key)) {
            out.add(new ModelProbe(url, authMode));
        }
    }

    private static List<ModelProbe> buildModelProbes(String base, boolean isAnthropic, boolean isGeminiNative) {
        List<ModelProbe> probes = new ArrayList<ModelProbe>();
        Set<String> seen = new LinkedHashSet<String>();

        if (isGeminiNative) {
            String primary = base.endsWith("/models") ? base : base + "/models";
            addProbeUnique(probes, seen, primary, "gemini");
            return probes;
        }

        if (isAnthropic) {
            String primary = base.endsWith("/v1/models") ? base : (base.endsWith("/v1") ? base + "/models" : base + "/v1/models");
            addProbeUnique(probes, seen, primary, "anthropic");
            if (!base.endsWith("/models")) {
                addProbeUnique(probes, seen, base + "/models", "anthropic");
            }
            // Some Anthropic-compatible gateways accept Bearer on the same subpath
            addProbeUnique(probes, seen, primary, "bearer");
        } else {
            String primary = base.endsWith("/models") ? base : base + "/models";
            addProbeUnique(probes, seen, primary, "bearer");
            if (!base.endsWith("/v1") && !base.endsWith("/models")) {
                addProbeUnique(probes, seen, base + "/v1/models", "bearer");
            }
        }

        // Walk parent path prefixes up to origin (e.g. https://api.deepseek.com/anthropic -> https://api.deepseek.com)
        try {
            URI uri = URI.create(base);
            if (uri.getScheme() != null && uri.getAuthority() != null) {
                String origin = uri.getScheme() + "://" + uri.getAuthority();
                String path = uri.getPath() == null ? "" : uri.getPath();
                while (path.endsWith("/")) path = path.substring(0, path.length() - 1);

                String cur = path;
                while (!cur.isEmpty()) {
                    int slash = cur.lastIndexOf('/');
                    cur = slash > 0 ? cur.substring(0, slash) : "";
                    String prefix = origin + cur;
                    addProbeUnique(probes, seen, prefix + "/v1/models", "bearer");
                    addProbeUnique(probes, seen, prefix + "/models", "bearer");
                    if (isAnthropic) {
                        addProbeUnique(probes, seen, prefix + "/v1/models", "anthropic");
                    }
                }
                if (!isAnthropic) {
                    addProbeUnique(probes, seen, origin + "/api/tags", "bearer");
                }
            }
        } catch (Throwable ignored) {
        }
        return probes;
    }

    private static boolean isMoreInformativeError(IOException candidate, IOException current) {
        // Prefer auth errors (401/403) over 404 Not Found so users see real key issues
        int curCode = (current instanceof HttpStatusException) ? ((HttpStatusException) current).status : 0;
        int candCode = (candidate instanceof HttpStatusException) ? ((HttpStatusException) candidate).status : 0;
        return curCode == 404 && (candCode == 401 || candCode == 403);
    }

    private List<Map<String, Object>> queryModelsEndpoint(
            String url,
            LlmProviderConfig cfg,
            String authMode) throws IOException {
        Request.Builder rb = new Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json");
        if ("anthropic".equals(authMode)) {
            rb.header("anthropic-version", "2023-06-01");
            if (cfg.apiKey != null && !cfg.apiKey.trim().isEmpty()) {
                rb.header("x-api-key", cfg.apiKey.trim());
            }
        } else if ("gemini".equals(authMode)) {
            if (cfg.apiKey != null && !cfg.apiKey.trim().isEmpty()) {
                rb.header("x-goog-api-key", cfg.apiKey.trim());
            }
        } else {
            if (cfg.apiKey != null && !cfg.apiKey.trim().isEmpty()) {
                rb.header("Authorization", "Bearer " + cfg.apiKey.trim());
            }
        }
        applyExtraHeaders(rb, cfg.extraHeaders);

        try (Response resp = httpClient.newCall(rb.build()).execute()) {
            String body = resp.body() != null ? resp.body().string() : "";
            if (!resp.isSuccessful()) {
                throw new HttpStatusException(resp.code(), body);
            }
            if (body.trim().isEmpty()) return Collections.emptyList();
            JsonElement rootEl = JsonParser.parseString(body.trim());
            JsonArray arr = null;
            if (rootEl.isJsonArray()) {
                arr = rootEl.getAsJsonArray();
            } else if (rootEl.isJsonObject()) {
                JsonObject root = rootEl.getAsJsonObject();
                if (root.has("data") && root.get("data").isJsonArray()) {
                    arr = root.getAsJsonArray("data");
                } else if (root.has("models") && root.get("models").isJsonArray()) {
                    arr = root.getAsJsonArray("models");
                }
            }
            if (arr == null) return Collections.emptyList();

            Set<String> seen = new LinkedHashSet<String>();
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                String id = strField(item, "id");
                if (id.isEmpty()) id = strField(item, "name");
                if (id.isEmpty()) id = strField(item, "model");
                if (id.startsWith("models/")) id = id.substring("models/".length());
                if (id.trim().isEmpty() || !seen.add(id.trim())) continue;

                String display = strField(item, "display_name");
                if (display.isEmpty()) display = strField(item, "displayName");
                String ownedBy = strField(item, "owned_by");

                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("id", id.trim());
                m.put("displayName", display.isEmpty() ? id.trim() : display.trim());
                if (!ownedBy.isEmpty()) m.put("ownedBy", ownedBy);
                out.add(m);
            }
            Collections.sort(out, Comparator.comparing(m -> String.valueOf(m.get("id")).toLowerCase()));
            return out;
        }
    }

    // ---- OpenAI Chat Completions Streaming ----

    private LlmTurnResult streamOpenAi(
            LlmProviderConfig cfg,
            String systemPrompt,
            List<ChatMessage> messages,
            List<HarnessTool> tools,
            Map<String, String> canonicalToWire,
            Map<String, String> wireToCanonical,
            RunCancellation signal,
            DeltaConsumer onDelta) throws Exception {

        String url = resolveOpenAiUrl(cfg.baseUrl);
        JsonObject body = buildOpenAiPayload(cfg, systemPrompt, messages, tools, canonicalToWire, true);
        try {
            return executeOpenAiStream(url, cfg, body, wireToCanonical, signal, onDelta);
        } catch (HttpStatusException hse) {
            // Some legacy OpenAI-compatible relays reject stream_options; retry once without it on HTTP 400/422
            if ((hse.status == 400 || hse.status == 422) && hse.body.toLowerCase().contains("stream_options")) {
                JsonObject retryBody = buildOpenAiPayload(cfg, systemPrompt, messages, tools, canonicalToWire, false);
                return executeOpenAiStream(url, cfg, retryBody, wireToCanonical, signal, onDelta);
            }
            throw hse;
        }
    }

    private JsonObject buildOpenAiPayload(
            LlmProviderConfig cfg,
            String systemPrompt,
            List<ChatMessage> messages,
            List<HarnessTool> tools,
            Map<String, String> canonicalToWire,
            boolean includeStreamOptions) {
        JsonObject root = new JsonObject();
        root.addProperty("model", cfg.model);
        root.addProperty("stream", true);
        root.addProperty("max_tokens", cfg.maxTokens > 0 ? cfg.maxTokens : 4096);
        root.addProperty("temperature", cfg.temperature);
        if (includeStreamOptions) {
            JsonObject so = new JsonObject();
            so.addProperty("include_usage", true);
            root.add("stream_options", so);
        }

        JsonArray msgArr = new JsonArray();
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            JsonObject sys = new JsonObject();
            sys.addProperty("role", "system");
            sys.addProperty("content", systemPrompt);
            msgArr.add(sys);
        }
        for (ChatMessage m : messages) {
            JsonObject obj = new JsonObject();
            obj.addProperty("role", m.role);
            if ("assistant".equals(m.role) && m.toolCalls != null && !m.toolCalls.isEmpty()) {
                if (m.content != null && !m.content.isEmpty()) {
                    obj.addProperty("content", m.content);
                } else {
                    obj.addProperty("content", "");
                }
                JsonArray tcArr = new JsonArray();
                for (ToolCallRequest tc : m.toolCalls) {
                    JsonObject tcObj = new JsonObject();
                    tcObj.addProperty("id", tc.callId);
                    tcObj.addProperty("type", "function");
                    JsonObject fn = new JsonObject();
                    fn.addProperty("name", tc.wireName);
                    fn.addProperty("arguments", tc.rawArguments != null ? tc.rawArguments : WebJson.GSON.toJson(tc.arguments));
                    tcObj.add("function", fn);
                    tcArr.add(tcObj);
                }
                obj.add("tool_calls", tcArr);
            } else if ("tool".equals(m.role)) {
                obj.addProperty("tool_call_id", m.toolCallId == null ? "" : m.toolCallId);
                obj.addProperty("content", m.content);
            } else {
                obj.addProperty("content", m.content);
            }
            msgArr.add(obj);
        }
        root.add("messages", msgArr);

        if (tools != null && !tools.isEmpty()) {
            JsonArray toolArr = new JsonArray();
            for (HarnessTool t : tools) {
                JsonObject wrapper = new JsonObject();
                wrapper.addProperty("type", "function");
                JsonObject fn = new JsonObject();
                fn.addProperty("name", canonicalToWire.get(t.name()));
                fn.addProperty("description", t.description());
                fn.add("parameters", t.inputSchema());
                wrapper.add("function", fn);
                toolArr.add(wrapper);
            }
            root.add("tools", toolArr);
            root.addProperty("tool_choice", "auto");
        }
        return root;
    }

    private LlmTurnResult executeOpenAiStream(
            String url,
            LlmProviderConfig cfg,
            JsonObject payload,
            Map<String, String> wireToCanonical,
            RunCancellation signal,
            DeltaConsumer onDelta) throws Exception {

        Request.Builder rb = new Request.Builder()
                .url(url)
                .post(RequestBody.create(WebJson.GSON.toJson(payload), JSON_MEDIA))
                .header("Accept", "text/event-stream")
                .header("Content-Type", "application/json");
        if (cfg.apiKey != null && !cfg.apiKey.trim().isEmpty()) {
            rb.header("Authorization", "Bearer " + cfg.apiKey.trim());
        }
        applyExtraHeaders(rb, cfg.extraHeaders);

        Call call = httpClient.newCall(rb.build());
        Runnable cancelCb = call::cancel;
        signal.addCancelCallback(cancelCb);

        StringBuilder textBuf = new StringBuilder();
        StringBuilder thinkBuf = new StringBuilder();
        TreeMap<Integer, PartialToolCall> tcMap = new TreeMap<Integer, PartialToolCall>();
        int promptTokens = 0;
        int completionTokens = 0;
        int cacheReadTokens = 0;

        try (Response resp = call.execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                String errBody = resp.body() != null ? resp.body().string() : "";
                throw new HttpStatusException(resp.code(), errBody);
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(resp.body().byteStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                signal.throwIfAborted();
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) continue;
                JsonObject chunk;
                try {
                    chunk = JsonParser.parseString(data).getAsJsonObject();
                } catch (Throwable ignored) {
                    continue;
                }
                if (chunk.has("usage") && chunk.get("usage").isJsonObject()) {
                    JsonObject u = chunk.getAsJsonObject("usage");
                    int cached = intField(u, "prompt_cache_hit_tokens");
                    if (cached == 0 && u.has("prompt_tokens_details") && u.get("prompt_tokens_details").isJsonObject()) {
                        cached = intField(u.getAsJsonObject("prompt_tokens_details"), "cached_tokens");
                    }
                    if (cached > cacheReadTokens) cacheReadTokens = cached;
                    int rawIn = intField(u, "prompt_tokens");
                    if (rawIn > 0) {
                        promptTokens = Math.max(0, rawIn - cacheReadTokens);
                    }
                    int outTok = intField(u, "completion_tokens");
                    if (outTok > 0) {
                        completionTokens = outTok;
                    }
                }
                if (!chunk.has("choices") || !chunk.get("choices").isJsonArray()) continue;
                JsonArray choices = chunk.getAsJsonArray("choices");
                if (choices.size() == 0 || !choices.get(0).isJsonObject()) continue;
                JsonObject c0 = choices.get(0).getAsJsonObject();
                JsonObject delta = c0.has("delta") && c0.get("delta").isJsonObject()
                        ? c0.getAsJsonObject("delta")
                        : (c0.has("message") && c0.get("message").isJsonObject() ? c0.getAsJsonObject("message") : null);
                if (delta == null) continue;

                String reasoning = strField(delta, "reasoning_content");
                if (reasoning.isEmpty()) reasoning = strField(delta, "reasoning");
                if (!reasoning.isEmpty()) {
                    thinkBuf.append(reasoning);
                    onDelta.onDelta("thinking", reasoning);
                }

                String content = strField(delta, "content");
                if (!content.isEmpty()) {
                    textBuf.append(content);
                    onDelta.onDelta("text", content);
                }

                if (delta.has("tool_calls") && delta.get("tool_calls").isJsonArray()) {
                    for (JsonElement el : delta.getAsJsonArray("tool_calls")) {
                        if (!el.isJsonObject()) continue;
                        JsonObject tc = el.getAsJsonObject();
                        int idx = tc.has("index") && !tc.get("index").isJsonNull() ? tc.get("index").getAsInt() : tcMap.size();
                        PartialToolCall ptc = tcMap.computeIfAbsent(idx, k -> new PartialToolCall());
                        if (tc.has("id") && !tc.get("id").isJsonNull()) {
                            String id = tc.get("id").getAsString();
                            if (!id.isEmpty()) ptc.id = id;
                        }
                        if (tc.has("function") && tc.get("function").isJsonObject()) {
                            JsonObject fn = tc.getAsJsonObject("function");
                            if (fn.has("name") && !fn.get("name").isJsonNull()) {
                                ptc.name.append(fn.get("name").getAsString());
                            }
                            if (fn.has("arguments") && !fn.get("arguments").isJsonNull()) {
                                ptc.args.append(fn.get("arguments").getAsString());
                            }
                        }
                    }
                }
            }
        } catch (IOException ioe) {
            if (signal.isAborted()) throw new InterruptedException("Aborted during LLM stream");
            throw ioe;
        } finally {
            signal.removeCancelCallback(cancelCb);
        }

        List<ToolCallRequest> calls = new ArrayList<ToolCallRequest>();
        int seq = 1;
        for (PartialToolCall ptc : tcMap.values()) {
            String wire = ptc.name.toString().trim();
            if (wire.isEmpty()) continue;
            String callId = (ptc.id == null || ptc.id.isEmpty()) ? ("call_" + seq) : ptc.id;
            String canonical = wireToCanonical.getOrDefault(wire, wire);
            String rawArgs = ptc.args.toString().trim();
            JsonObject parsedArgs = parseToolArgsJson(rawArgs);
            calls.add(new ToolCallRequest(callId, wire, canonical, parsedArgs, rawArgs.isEmpty() ? "{}" : rawArgs));
            seq++;
        }
        if (promptTokens == 0 && cacheReadTokens == 0) promptTokens = estimateTokens(payload.toString());
        if (completionTokens == 0) completionTokens = estimateTokens(textBuf.toString() + thinkBuf.toString());
        return new LlmTurnResult(textBuf.toString(), thinkBuf.toString(), calls, promptTokens, completionTokens, cacheReadTokens);
    }

    // ---- Anthropic Messages Streaming ----

    private LlmTurnResult streamAnthropic(
            LlmProviderConfig cfg,
            String systemPrompt,
            List<ChatMessage> messages,
            List<HarnessTool> tools,
            Map<String, String> canonicalToWire,
            Map<String, String> wireToCanonical,
            RunCancellation signal,
            DeltaConsumer onDelta) throws Exception {

        String url = resolveAnthropicUrl(cfg.baseUrl);
        JsonObject root = new JsonObject();
        root.addProperty("model", cfg.model);
        root.addProperty("max_tokens", cfg.maxTokens > 0 ? cfg.maxTokens : 4096);
        root.addProperty("stream", true);
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            root.addProperty("system", systemPrompt);
        }

        JsonArray msgArr = new JsonArray();
        for (ChatMessage m : messages) {
            if ("assistant".equals(m.role) && m.toolCalls != null && !m.toolCalls.isEmpty()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("role", "assistant");
                JsonArray contentArr = new JsonArray();
                if (m.content != null && !m.content.isEmpty()) {
                    JsonObject tb = new JsonObject();
                    tb.addProperty("type", "text");
                    tb.addProperty("text", m.content);
                    contentArr.add(tb);
                }
                for (ToolCallRequest tc : m.toolCalls) {
                    JsonObject tu = new JsonObject();
                    tu.addProperty("type", "tool_use");
                    tu.addProperty("id", tc.callId);
                    tu.addProperty("name", tc.wireName);
                    tu.add("input", tc.arguments);
                    contentArr.add(tu);
                }
                obj.add("content", contentArr);
                msgArr.add(obj);
            } else if ("tool".equals(m.role)) {
                JsonObject tr = new JsonObject();
                tr.addProperty("type", "tool_result");
                tr.addProperty("tool_use_id", m.toolCallId == null ? "" : m.toolCallId);
                tr.addProperty("content", m.content);
                if (m.isError) tr.addProperty("is_error", true);

                // Merge consecutive tool_result blocks into one user message per Anthropic API rules
                if (msgArr.size() > 0) {
                    JsonObject prev = msgArr.get(msgArr.size() - 1).getAsJsonObject();
                    if ("user".equals(prev.get("role").getAsString()) && prev.get("content").isJsonArray()) {
                        prev.getAsJsonArray("content").add(tr);
                        continue;
                    }
                }
                JsonObject obj = new JsonObject();
                obj.addProperty("role", "user");
                JsonArray arr = new JsonArray();
                arr.add(tr);
                obj.add("content", arr);
                msgArr.add(obj);
            } else if ("user".equals(m.role) || "assistant".equals(m.role)) {
                JsonObject obj = new JsonObject();
                obj.addProperty("role", m.role);
                obj.addProperty("content", m.content);
                msgArr.add(obj);
            }
        }
        root.add("messages", msgArr);

        if (tools != null && !tools.isEmpty()) {
            JsonArray toolArr = new JsonArray();
            for (HarnessTool t : tools) {
                JsonObject to = new JsonObject();
                to.addProperty("name", canonicalToWire.get(t.name()));
                to.addProperty("description", t.description());
                to.add("input_schema", t.inputSchema());
                toolArr.add(to);
            }
            root.add("tools", toolArr);
        }

        Request.Builder rb = new Request.Builder()
                .url(url)
                .post(RequestBody.create(WebJson.GSON.toJson(root), JSON_MEDIA))
                .header("Accept", "text/event-stream")
                .header("Content-Type", "application/json")
                .header("anthropic-version", "2023-06-01");
        if (cfg.apiKey != null && !cfg.apiKey.trim().isEmpty()) {
            rb.header("x-api-key", cfg.apiKey.trim());
        }
        applyExtraHeaders(rb, cfg.extraHeaders);

        Call call = httpClient.newCall(rb.build());
        Runnable cancelCb = call::cancel;
        signal.addCancelCallback(cancelCb);

        StringBuilder textBuf = new StringBuilder();
        StringBuilder thinkBuf = new StringBuilder();
        TreeMap<Integer, PartialToolCall> tcMap = new TreeMap<Integer, PartialToolCall>();
        int promptTokens = 0;
        int completionTokens = 0;
        int cacheReadTokens = 0;

        try (Response resp = call.execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                String errBody = resp.body() != null ? resp.body().string() : "";
                throw new HttpStatusException(resp.code(), errBody);
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(resp.body().byteStream(), StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                signal.throwIfAborted();
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty()) continue;
                JsonObject ev;
                try {
                    ev = JsonParser.parseString(data).getAsJsonObject();
                } catch (Throwable ignored) {
                    continue;
                }
                String type = strField(ev, "type");
                if ("message_start".equals(type) && ev.has("message") && ev.get("message").isJsonObject()) {
                    JsonObject msg = ev.getAsJsonObject("message");
                    if (msg.has("usage") && msg.get("usage").isJsonObject()) {
                        JsonObject u = msg.getAsJsonObject("usage");
                        int newIn = intField(u, "input_tokens") + intField(u, "cache_creation_input_tokens");
                        if (newIn > promptTokens) promptTokens = newIn;
                        int cRead = intField(u, "cache_read_input_tokens");
                        if (cRead > cacheReadTokens) cacheReadTokens = cRead;
                        int initOut = intField(u, "output_tokens");
                        if (initOut > completionTokens) completionTokens = initOut;
                    }
                } else if ("message_delta".equals(type) && ev.has("usage") && ev.get("usage").isJsonObject()) {
                    JsonObject u = ev.getAsJsonObject("usage");
                    int outTok = intField(u, "output_tokens");
                    if (outTok > completionTokens) completionTokens = outTok;
                    int deltaNewIn = intField(u, "input_tokens") + intField(u, "cache_creation_input_tokens");
                    if (deltaNewIn > promptTokens) promptTokens = deltaNewIn;
                    int deltaCache = intField(u, "cache_read_input_tokens");
                    if (deltaCache > cacheReadTokens) cacheReadTokens = deltaCache;
                } else if ("content_block_start".equals(type) && ev.has("content_block") && ev.get("content_block").isJsonObject()) {
                    int idx = ev.has("index") ? ev.get("index").getAsInt() : tcMap.size();
                    JsonObject cb = ev.getAsJsonObject("content_block");
                    if ("tool_use".equals(strField(cb, "type"))) {
                        PartialToolCall ptc = tcMap.computeIfAbsent(idx, k -> new PartialToolCall());
                        ptc.id = strField(cb, "id");
                        ptc.name.append(strField(cb, "name"));
                    }
                } else if ("content_block_delta".equals(type) && ev.has("delta") && ev.get("delta").isJsonObject()) {
                    int idx = ev.has("index") ? ev.get("index").getAsInt() : 0;
                    JsonObject delta = ev.getAsJsonObject("delta");
                    String dType = strField(delta, "type");
                    if ("text_delta".equals(dType)) {
                        String t = strField(delta, "text");
                        if (!t.isEmpty()) {
                            textBuf.append(t);
                            onDelta.onDelta("text", t);
                        }
                    } else if ("thinking_delta".equals(dType)) {
                        String t = strField(delta, "thinking");
                        if (!t.isEmpty()) {
                            thinkBuf.append(t);
                            onDelta.onDelta("thinking", t);
                        }
                    } else if ("input_json_delta".equals(dType)) {
                        PartialToolCall ptc = tcMap.get(idx);
                        if (ptc != null) {
                            ptc.args.append(strField(delta, "partial_json"));
                        }
                    }
                } else if ("error".equals(type) && ev.has("error")) {
                    throw new IOException("Anthropic stream error: " + WebJson.GSON.toJson(ev.get("error")));
                }
            }
        } catch (IOException ioe) {
            if (signal.isAborted()) throw new InterruptedException("Aborted during Anthropic stream");
            throw ioe;
        } finally {
            signal.removeCancelCallback(cancelCb);
        }

        List<ToolCallRequest> calls = new ArrayList<ToolCallRequest>();
        int seq = 1;
        for (PartialToolCall ptc : tcMap.values()) {
            String wire = ptc.name.toString().trim();
            if (wire.isEmpty()) continue;
            String callId = (ptc.id == null || ptc.id.isEmpty()) ? ("toolu_" + seq) : ptc.id;
            String canonical = wireToCanonical.getOrDefault(wire, wire);
            String rawArgs = ptc.args.toString().trim();
            JsonObject parsedArgs = parseToolArgsJson(rawArgs);
            calls.add(new ToolCallRequest(callId, wire, canonical, parsedArgs, rawArgs.isEmpty() ? "{}" : rawArgs));
            seq++;
        }
        return new LlmTurnResult(textBuf.toString(), thinkBuf.toString(), calls, promptTokens, completionTokens, cacheReadTokens);
    }

    public void shutdown() {
        try { httpClient.dispatcher().executorService().shutdown(); } catch (Throwable ignored) {}
        try { httpClient.connectionPool().evictAll(); } catch (Throwable ignored) {}
    }

    // ---- Utilities ----

    private static final class PartialToolCall {
        String id = "";
        final StringBuilder name = new StringBuilder();
        final StringBuilder args = new StringBuilder();
    }

    private static final class HttpStatusException extends IOException {
        final int status;
        final String body;

        HttpStatusException(int status, String body) {
            super("LLM HTTP " + status + ": " + (body != null && body.length() > 400 ? body.substring(0, 400) : body));
            this.status = status;
            this.body = body == null ? "" : body;
        }
    }

    private static String resolveOpenAiUrl(String baseUrl) {
        String b = baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (b.endsWith("/chat/completions")) return b;
        return b + "/chat/completions";
    }

    private static String resolveAnthropicUrl(String baseUrl) {
        String b = baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (b.endsWith("/v1/messages") || b.endsWith("/messages")) return b;
        if (b.endsWith("/v1")) return b + "/messages";
        return b + "/v1/messages";
    }

    private static void applyExtraHeaders(Request.Builder rb, Map<String, String> headers) {
        if (headers == null) return;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && !e.getKey().trim().isEmpty() && e.getValue() != null) {
                rb.header(e.getKey().trim(), e.getValue());
            }
        }
    }

    private static String toSafeWireName(String canonical, Map<String, String> used) {
        String safe = canonical.replace('.', '_').replaceAll("[^a-zA-Z0-9_-]", "_");
        if (safe.length() > 60) safe = safe.substring(0, 60);
        String cand = safe;
        int n = 2;
        while (used.containsKey(cand)) {
            cand = safe.substring(0, Math.min(safe.length(), 56)) + "_" + n++;
        }
        return cand;
    }

    private static JsonObject parseToolArgsJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new JsonObject();
        try {
            JsonElement el = JsonParser.parseString(raw.trim());
            if (el.isJsonObject()) return el.getAsJsonObject();
        } catch (Throwable ignored) {
        }
        JsonObject fallback = new JsonObject();
        fallback.addProperty("_raw", raw);
        return fallback;
    }

    private static String strField(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return "";
        return o.get(key).getAsString();
    }

    private static int intField(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) return 0;
        try {
            return Math.max(0, o.get(key).getAsInt());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int estimateTokens(String s) {
        if (s == null || s.isEmpty()) return 0;
        return Math.max(1, s.length() / 4);
    }
}
