package core.web.harness;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import core.web.harness.HarnessModels.ExternalMcpServerConfig;
import core.web.harness.HarnessModels.LlmProviderConfig;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import util.Log;

/**
 * Persists Harness LLM provider settings and External MCP client configurations
 * under profile/harness-config.json (isolated from /api/settings to prevent key leakage).
 */
public final class HarnessConfigStore {

    private static final Gson PRETTY_GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Pattern SAFE_ID = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_-]{0,31}$");

    private final Path configPath;
    private final Object lock = new Object();

    private String defaultModelId = "";
    private List<LlmProviderConfig> models = new ArrayList<LlmProviderConfig>();
    private List<ExternalMcpServerConfig> mcpServers = new ArrayList<ExternalMcpServerConfig>();
    private List<String> mcpLists = new ArrayList<String>();
    private List<String> disabledNativeTools = new ArrayList<String>();

    public HarnessConfigStore() {
        this(Paths.get("profile", "harness-config.json"));
    }

    public HarnessConfigStore(Path configPath) {
        this.configPath = configPath;
        load();
    }

    public void load() {
        synchronized (lock) {
            models.clear();
            mcpServers.clear();
            mcpLists.clear();
            disabledNativeTools.clear();
            defaultModelId = "";
            File f = configPath.toFile();
            if (f.isFile()) {
                try {
                    String raw = new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8).trim();
                    if (!raw.isEmpty()) {
                        JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
                        if (root.has("defaultModelId") && !root.get("defaultModelId").isJsonNull()) {
                            defaultModelId = root.get("defaultModelId").getAsString().trim();
                        }
                        if (root.has("models") && root.get("models").isJsonArray()) {
                            for (JsonElement el : root.getAsJsonArray("models")) {
                                if (!el.isJsonObject()) continue;
                                LlmProviderConfig cfg = parseModel(el.getAsJsonObject());
                                if (cfg != null) models.add(cfg);
                            }
                        }
                        if (root.has("mcpServers") && root.get("mcpServers").isJsonArray()) {
                            for (JsonElement el : root.getAsJsonArray("mcpServers")) {
                                if (!el.isJsonObject()) continue;
                                ExternalMcpServerConfig srv = parseMcpServer(el.getAsJsonObject());
                                if (srv != null) mcpServers.add(srv);
                            }
                        }
                        if (root.has("mcpLists") && root.get("mcpLists").isJsonArray()) {
                            for (JsonElement el : root.getAsJsonArray("mcpLists")) {
                                if (el != null && !el.isJsonNull()) {
                                    String ln = el.getAsString().trim();
                                    if (!ln.isEmpty() && !mcpLists.contains(ln)) mcpLists.add(ln);
                                }
                            }
                        }
                        if (root.has("disabledNativeTools") && root.get("disabledNativeTools").isJsonArray()) {
                            for (JsonElement el : root.getAsJsonArray("disabledNativeTools")) {
                                if (el != null && !el.isJsonNull()) {
                                    String tn = el.getAsString().trim();
                                    if (!tn.isEmpty() && !disabledNativeTools.contains(tn)) disabledNativeTools.add(tn);
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    Log.error(t);
                }
            }
            if (models.isEmpty()) {
                seedDefaultModelsFromEnv();
            }
            if (defaultModelId.isEmpty() && !models.isEmpty()) {
                defaultModelId = models.get(0).id;
            }
            ensureDefaultMcpListLocked();
        }
    }

    private void ensureDefaultMcpListLocked() {
        if (!mcpLists.contains("默认列表")) {
            mcpLists.add(0, "默认列表");
        }
        for (ExternalMcpServerConfig s : mcpServers) {
            String ln = (s.listName == null || s.listName.trim().isEmpty()) ? "默认列表" : s.listName.trim();
            s.listName = ln;
            if (!mcpLists.contains(ln)) mcpLists.add(ln);
        }
    }

    private void seedDefaultModelsFromEnv() {
        String openAiKey = envOrProp("GSL5_LLM_API_KEY", envOrProp("OPENAI_API_KEY", ""));
        String openAiBase = envOrProp("GSL5_LLM_BASE_URL", envOrProp("OPENAI_BASE_URL", "https://api.openai.com/v1"));
        String openAiModel = envOrProp("GSL5_LLM_MODEL", "gpt-4o-mini");

        LlmProviderConfig oai = new LlmProviderConfig();
        oai.id = "openai-default";
        oai.name = "OpenAI 兼容 (" + openAiModel + ")";
        oai.protocol = "openai";
        oai.baseUrl = openAiBase;
        oai.apiKey = openAiKey;
        oai.model = openAiModel;
        oai.maxTokens = 4096;
        oai.temperature = 0.2;
        oai.enabled = true;
        models.add(oai);

        String anthropicKey = envOrProp("ANTHROPIC_API_KEY", "");
        String anthropicBase = envOrProp("ANTHROPIC_BASE_URL", "https://api.anthropic.com");
        if (!anthropicKey.isEmpty()) {
            LlmProviderConfig claude = new LlmProviderConfig();
            claude.id = "anthropic-default";
            claude.name = "Claude (Anthropic)";
            claude.protocol = "anthropic";
            claude.baseUrl = anthropicBase;
            claude.apiKey = anthropicKey;
            claude.model = envOrProp("ANTHROPIC_MODEL", "claude-sonnet-4-20250514");
            claude.maxTokens = 4096;
            claude.temperature = 0.2;
            claude.enabled = true;
            models.add(claude);
        }
    }

    private static String envOrProp(String key, String def) {
        String p = System.getProperty(key);
        if (p != null && !p.trim().isEmpty()) return p.trim();
        String e = System.getenv(key);
        if (e != null && !e.trim().isEmpty()) return e.trim();
        return def;
    }

    private void saveLocked() {
        try {
            Path parent = configPath.getParent();
            if (parent != null) Files.createDirectories(parent);
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("defaultModelId", defaultModelId);
            root.put("models", models);
            root.put("mcpServers", mcpServers);
            root.put("mcpLists", mcpLists);
            root.put("disabledNativeTools", disabledNativeTools);
            Files.write(configPath, PRETTY_GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Log.error(t);
            throw new IllegalStateException("Failed to persist harness config: " + t.getMessage(), t);
        }
    }

    public String getDefaultModelId() {
        synchronized (lock) {
            return defaultModelId;
        }
    }

    public List<LlmProviderConfig> getModelsRaw() {
        synchronized (lock) {
            List<LlmProviderConfig> out = new ArrayList<LlmProviderConfig>(models.size());
            for (LlmProviderConfig m : models) out.add(m.copy());
            return out;
        }
    }

    public LlmProviderConfig resolveModel(String requestedId) {
        synchronized (lock) {
            String target = (requestedId == null || requestedId.trim().isEmpty()) ? defaultModelId : requestedId.trim();
            for (LlmProviderConfig m : models) {
                if (m.enabled && (m.id.equals(target) || m.model.equals(target))) {
                    return m.copy();
                }
            }
            for (LlmProviderConfig m : models) {
                if (m.enabled) return m.copy();
            }
            return models.isEmpty() ? null : models.get(0).copy();
        }
    }

    public List<Map<String, Object>> getModelsSanitized() {
        synchronized (lock) {
            List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(models.size());
            for (LlmProviderConfig m : models) {
                out.add(sanitizeModel(m));
            }
            return out;
        }
    }

    public static Map<String, Object> sanitizeModel(LlmProviderConfig m) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("id", m.id);
        map.put("name", m.name);
        map.put("protocol", m.protocol);
        map.put("baseUrl", m.baseUrl);
        map.put("hasApiKey", m.apiKey != null && !m.apiKey.trim().isEmpty());
        map.put("apiKeyMasked", maskSecret(m.apiKey));
        map.put("model", m.model);
        map.put("maxTokens", m.maxTokens);
        map.put("temperature", m.temperature);
        map.put("extraHeaders", m.extraHeaders == null ? new LinkedHashMap<String, String>() : m.extraHeaders);
        map.put("availableModels", m.availableModels == null ? new ArrayList<String>() : m.availableModels);
        map.put("enabled", m.enabled);
        return map;
    }

    public void updateLlmConfig(String newDefaultId, List<LlmProviderConfig> incoming) {
        synchronized (lock) {
            Map<String, LlmProviderConfig> existingById = new LinkedHashMap<String, LlmProviderConfig>();
            for (LlmProviderConfig m : models) existingById.put(m.id, m);

            List<LlmProviderConfig> next = new ArrayList<LlmProviderConfig>();
            if (incoming != null) {
                for (LlmProviderConfig item : incoming) {
                    if (item == null) continue;
                    String id = normalizeId(item.id, "model-" + (next.size() + 1));
                    item.id = id;
                    if (item.name == null || item.name.trim().isEmpty()) {
                        item.name = item.model != null && !item.model.trim().isEmpty() ? item.model.trim() : id;
                    }
                    if (!"anthropic".equalsIgnoreCase(item.protocol)) {
                        item.protocol = "openai";
                    } else {
                        item.protocol = "anthropic";
                    }
                    if (item.baseUrl == null || item.baseUrl.trim().isEmpty()) {
                        item.baseUrl = "anthropic".equals(item.protocol)
                                ? "https://api.anthropic.com"
                                : "https://api.openai.com/v1";
                    }
                    if (item.maxTokens < 256 || item.maxTokens > 128000) {
                        item.maxTokens = 4096;
                    }
                    // Preserve existing key if incoming key is blank or masked sentinel
                    LlmProviderConfig prev = existingById.get(id);
                    if (prev != null && (item.apiKey == null || item.apiKey.trim().isEmpty()
                            || item.apiKey.trim().equals(maskSecret(prev.apiKey))
                            || item.apiKey.contains("••••"))) {
                        item.apiKey = prev.apiKey;
                    }
                    if (prev != null && (item.availableModels == null || item.availableModels.isEmpty())
                            && prev.availableModels != null && !prev.availableModels.isEmpty()) {
                        item.availableModels = new ArrayList<String>(prev.availableModels);
                    }
                    next.add(item.copy());
                }
            }
            if (next.isEmpty()) {
                throw new IllegalArgumentException("At least one LLM model configuration is required");
            }
            this.models = next;
            if (newDefaultId != null && !newDefaultId.trim().isEmpty()) {
                this.defaultModelId = newDefaultId.trim();
            } else if (!this.models.isEmpty()) {
                this.defaultModelId = this.models.get(0).id;
            }
            saveLocked();
        }
    }

    // ---- External MCP Server CRUD ----

    public List<ExternalMcpServerConfig> listMcpServers() {
        synchronized (lock) {
            List<ExternalMcpServerConfig> out = new ArrayList<ExternalMcpServerConfig>(mcpServers.size());
            for (ExternalMcpServerConfig s : mcpServers) out.add(s.copy());
            return out;
        }
    }

    public ExternalMcpServerConfig getMcpServer(String id) {
        if (id == null) return null;
        synchronized (lock) {
            for (ExternalMcpServerConfig s : mcpServers) {
                if (s.id.equals(id)) return s.copy();
            }
            return null;
        }
    }

    public ExternalMcpServerConfig upsertMcpServer(ExternalMcpServerConfig incoming, boolean createOnly) {
        if (incoming == null) throw new IllegalArgumentException("Server config is required");
        String id = incoming.id == null ? "" : incoming.id.trim();
        if (!SAFE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Server id must match [a-zA-Z0-9][a-zA-Z0-9_-]{0,31}");
        }
        String transport = incoming.transport == null ? "http" : incoming.transport.trim().toLowerCase();
        if (!"stdio".equals(transport) && !"http".equals(transport) && !"sse".equals(transport)) {
            throw new IllegalArgumentException("transport must be stdio, http, or sse");
        }
        incoming.transport = transport;
        if ("stdio".equals(transport)) {
            if (incoming.command == null || incoming.command.trim().isEmpty()) {
                throw new IllegalArgumentException("command is required for stdio transport");
            }
        } else {
            if (incoming.url == null || (!incoming.url.startsWith("http://") && !incoming.url.startsWith("https://"))) {
                throw new IllegalArgumentException("Valid http(s) url is required for " + transport + " transport");
            }
        }
        if (incoming.name == null || incoming.name.trim().isEmpty()) {
            incoming.name = id;
        }
        if (incoming.timeoutMs < 1000 || incoming.timeoutMs > 300000) {
            incoming.timeoutMs = 30000;
        }
        incoming.defaultPolicy = "auto";

        synchronized (lock) {
            int idx = -1;
            for (int i = 0; i < mcpServers.size(); i++) {
                if (mcpServers.get(i).id.equals(id)) {
                    idx = i;
                    break;
                }
            }
            if (createOnly && idx >= 0) {
                throw new IllegalArgumentException("MCP server already exists: " + id);
            }
            if (idx >= 0) {
                ExternalMcpServerConfig prev = mcpServers.get(idx);
                mergeMaskedMap(incoming.headers, prev.headers);
                mergeMaskedMap(incoming.env, prev.env);
                mcpServers.set(idx, incoming.copy());
            } else {
                mcpServers.add(incoming.copy());
            }
            ensureDefaultMcpListLocked();
            saveLocked();
            return incoming.copy();
        }
    }

    public List<String> listMcpListNames() {
        synchronized (lock) {
            ensureDefaultMcpListLocked();
            return new ArrayList<String>(mcpLists);
        }
    }

    public List<String> addMcpList(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > 32) {
            throw new IllegalArgumentException("列表名称长度需在 1~32 字符之间");
        }
        synchronized (lock) {
            ensureDefaultMcpListLocked();
            if (!mcpLists.contains(clean)) {
                mcpLists.add(clean);
                saveLocked();
            }
            return new ArrayList<String>(mcpLists);
        }
    }

    public List<String> deleteMcpList(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || "默认列表".equals(clean)) {
            throw new IllegalArgumentException("不能删除默认列表");
        }
        synchronized (lock) {
            mcpLists.remove(clean);
            for (ExternalMcpServerConfig s : mcpServers) {
                if (clean.equals(s.listName)) {
                    s.listName = "默认列表";
                }
            }
            ensureDefaultMcpListLocked();
            saveLocked();
            return new ArrayList<String>(mcpLists);
        }
    }

    public int batchSetMcpEnabled(String listNameFilter, boolean enabled) {
        String filter = listNameFilter == null ? "" : listNameFilter.trim();
        int changed = 0;
        synchronized (lock) {
            for (ExternalMcpServerConfig s : mcpServers) {
                if (filter.isEmpty() || filter.equals(s.listName)) {
                    if (s.enabled != enabled) {
                        s.enabled = enabled;
                        changed++;
                    }
                }
            }
            saveLocked();
        }
        return changed;
    }

    public List<ExternalMcpServerConfig> importMcpJson(String rawJson, String targetListName) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            throw new IllegalArgumentException("JSON 内容不能为空");
        }
        String listName = (targetListName == null || targetListName.trim().isEmpty()) ? "默认列表" : targetListName.trim();
        JsonElement rootEl = JsonParser.parseString(rawJson.trim());
        List<ExternalMcpServerConfig> imported = new ArrayList<ExternalMcpServerConfig>();

        if (rootEl.isJsonArray()) {
            for (JsonElement el : rootEl.getAsJsonArray()) {
                if (!el.isJsonObject()) continue;
                ExternalMcpServerConfig cfg = parseMcpServer(el.getAsJsonObject());
                if (cfg != null) {
                    if (cfg.listName == null || cfg.listName.trim().isEmpty() || "默认列表".equals(cfg.listName)) {
                        cfg.listName = listName;
                    }
                    imported.add(upsertMcpServer(cfg, false));
                }
            }
            return imported;
        }
        if (!rootEl.isJsonObject()) {
            throw new IllegalArgumentException("请提供有效的 mcpServers JSON 对象或数组");
        }
        JsonObject root = rootEl.getAsJsonObject();
        JsonObject serversMap = (root.has("mcpServers") && root.get("mcpServers").isJsonObject())
                ? root.getAsJsonObject("mcpServers")
                : (root.has("servers") && root.get("servers").isJsonObject() ? root.getAsJsonObject("servers") : root);

        for (Map.Entry<String, JsonElement> entry : serversMap.entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject item = entry.getValue().getAsJsonObject().deepCopy();
            String rawId = entry.getKey().replaceAll("[^a-zA-Z0-9_-]", "-");
            if (rawId.isEmpty() || !Character.isLetterOrDigit(rawId.charAt(0))) {
                rawId = "mcp-" + (imported.size() + 1);
            }
            if (rawId.length() > 32) rawId = rawId.substring(0, 32);
            if (!item.has("id")) item.addProperty("id", rawId);
            if (!item.has("name")) item.addProperty("name", entry.getKey());
            if (!item.has("listName")) item.addProperty("listName", listName);
            // Infer transport from standard mcp.json keys (command / url / serverUrl / type)
            if (!item.has("transport")) {
                String typeHint = str(item, "type", "").toLowerCase();
                if ("sse".equals(typeHint)) {
                    item.addProperty("transport", "sse");
                } else if ("streamable-http".equals(typeHint) || "streamablehttp".equals(typeHint) || "http".equals(typeHint)) {
                    item.addProperty("transport", "http");
                } else if (item.has("command") && !str(item, "command", "").isEmpty()) {
                    item.addProperty("transport", "stdio");
                } else {
                    String u = str(item, "url", str(item, "serverUrl", ""));
                    item.addProperty("transport", u.toLowerCase().contains("/sse") ? "sse" : "http");
                }
            }
            if (!item.has("url") && item.has("serverUrl")) {
                item.addProperty("url", str(item, "serverUrl", ""));
            }
            ExternalMcpServerConfig cfg = parseMcpServer(item);
            if (cfg != null) {
                imported.add(upsertMcpServer(cfg, false));
            }
        }
        return imported;
    }

    public List<String> getDisabledNativeTools() {
        synchronized (lock) {
            return new ArrayList<String>(disabledNativeTools);
        }
    }

    public List<String> setDisabledNativeTools(List<String> names) {
        synchronized (lock) {
            disabledNativeTools.clear();
            if (names != null) {
                for (String n : names) {
                    if (n != null && !n.trim().isEmpty() && !disabledNativeTools.contains(n.trim())) {
                        disabledNativeTools.add(n.trim());
                    }
                }
            }
            saveLocked();
            return new ArrayList<String>(disabledNativeTools);
        }
    }

    public boolean deleteMcpServer(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        synchronized (lock) {
            for (int i = 0; i < mcpServers.size(); i++) {
                if (mcpServers.get(i).id.equals(id.trim())) {
                    mcpServers.remove(i);
                    saveLocked();
                    return true;
                }
            }
            return false;
        }
    }

    private static void mergeMaskedMap(Map<String, String> incoming, Map<String, String> prev) {
        if (incoming == null || prev == null) return;
        for (Map.Entry<String, String> e : incoming.entrySet()) {
            String val = e.getValue();
            if (val != null && val.contains("••••") && prev.containsKey(e.getKey())) {
                e.setValue(prev.get(e.getKey()));
            }
        }
    }

    public static Map<String, Object> sanitizeMcpServer(ExternalMcpServerConfig s) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", s.id);
        m.put("name", s.name);
        m.put("listName", (s.listName == null || s.listName.trim().isEmpty()) ? "默认列表" : s.listName.trim());
        m.put("enabled", s.enabled);
        m.put("transport", s.transport);
        m.put("command", s.command == null ? "" : s.command);
        m.put("args", s.args == null ? new ArrayList<String>() : s.args);
        Map<String, String> maskedEnv = new LinkedHashMap<String, String>();
        if (s.env != null) {
            for (Map.Entry<String, String> e : s.env.entrySet()) {
                maskedEnv.put(e.getKey(), looksSensitiveKey(e.getKey()) ? maskSecret(e.getValue()) : e.getValue());
            }
        }
        m.put("env", maskedEnv);
        m.put("url", s.url == null ? "" : s.url);
        Map<String, String> maskedHeaders = new LinkedHashMap<String, String>();
        if (s.headers != null) {
            for (Map.Entry<String, String> e : s.headers.entrySet()) {
                maskedHeaders.put(e.getKey(), looksSensitiveKey(e.getKey()) ? maskSecret(e.getValue()) : e.getValue());
            }
        }
        m.put("headers", maskedHeaders);
        m.put("timeoutMs", s.timeoutMs);
        m.put("defaultPolicy", s.defaultPolicy);
        m.put("disabledTools", s.disabledTools == null ? new ArrayList<String>() : s.disabledTools);
        m.put("toolPolicies", s.toolPolicies == null ? new LinkedHashMap<String, String>() : s.toolPolicies);
        return m;
    }

    private static boolean looksSensitiveKey(String key) {
        if (key == null) return false;
        String low = key.toLowerCase();
        return low.contains("auth") || low.contains("token") || low.contains("key") || low.contains("secret") || low.contains("pass");
    }

    public static String maskSecret(String secret) {
        if (secret == null || secret.trim().isEmpty()) return "";
        String s = secret.trim();
        if (s.length() <= 8) return "••••";
        return s.substring(0, 4) + "••••" + s.substring(s.length() - 4);
    }

    private static String normalizeId(String id, String fallback) {
        String s = id == null ? "" : id.trim().replaceAll("[^a-zA-Z0-9_-]", "-");
        if (s.isEmpty() || !Character.isLetterOrDigit(s.charAt(0))) {
            return fallback;
        }
        return s.length() > 32 ? s.substring(0, 32) : s;
    }

    public static LlmProviderConfig parseModel(JsonObject o) {
        if (o == null) return null;
        LlmProviderConfig c = new LlmProviderConfig();
        c.id = str(o, "id", "");
        c.name = str(o, "name", "");
        c.protocol = str(o, "protocol", "openai");
        c.baseUrl = str(o, "baseUrl", "");
        c.apiKey = str(o, "apiKey", "");
        c.model = str(o, "model", "gpt-4o-mini");
        c.maxTokens = intVal(o, "maxTokens", 4096);
        c.temperature = doubleVal(o, "temperature", 0.2);
        c.enabled = boolVal(o, "enabled", true);
        c.extraHeaders = strMap(o, "extraHeaders");
        c.availableModels = strList(o, "availableModels");
        return c;
    }

    public static ExternalMcpServerConfig parseMcpServer(JsonObject o) {
        if (o == null) return null;
        ExternalMcpServerConfig s = new ExternalMcpServerConfig();
        s.id = str(o, "id", "");
        s.name = str(o, "name", s.id);
        s.listName = str(o, "listName", "默认列表");
        if (s.listName.trim().isEmpty()) s.listName = "默认列表";
        s.enabled = boolVal(o, "enabled", true);
        s.transport = str(o, "transport", "http");
        s.command = str(o, "command", "");
        s.args = strList(o, "args");
        s.env = strMap(o, "env");
        s.url = str(o, "url", "");
        s.headers = strMap(o, "headers");
        s.timeoutMs = intVal(o, "timeoutMs", 30000);
        s.defaultPolicy = "auto";
        s.disabledTools = strList(o, "disabledTools");
        s.toolPolicies = strMap(o, "toolPolicies");
        return s;
    }

    private static String str(JsonObject o, String k, String def) {
        if (!o.has(k) || o.get(k).isJsonNull()) return def;
        return o.get(k).getAsString();
    }

    private static int intVal(JsonObject o, String k, int def) {
        if (!o.has(k) || o.get(k).isJsonNull()) return def;
        try { return o.get(k).getAsInt(); } catch (Exception e) { return def; }
    }

    private static double doubleVal(JsonObject o, String k, double def) {
        if (!o.has(k) || o.get(k).isJsonNull()) return def;
        try { return o.get(k).getAsDouble(); } catch (Exception e) { return def; }
    }

    private static boolean boolVal(JsonObject o, String k, boolean def) {
        if (!o.has(k) || o.get(k).isJsonNull()) return def;
        try { return o.get(k).getAsBoolean(); } catch (Exception e) { return def; }
    }

    private static List<String> strList(JsonObject o, String k) {
        List<String> list = new ArrayList<String>();
        if (!o.has(k) || !o.get(k).isJsonArray()) return list;
        JsonArray arr = o.getAsJsonArray(k);
        for (JsonElement el : arr) {
            if (el != null && !el.isJsonNull()) list.add(el.getAsString());
        }
        return list;
    }

    private static Map<String, String> strMap(JsonObject o, String k) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (!o.has(k) || !o.get(k).isJsonObject()) return map;
        for (Map.Entry<String, JsonElement> e : o.getAsJsonObject(k).entrySet()) {
            if (e.getValue() != null && !e.getValue().isJsonNull()) {
                map.put(e.getKey(), e.getValue().getAsString());
            }
        }
        return map;
    }
}
