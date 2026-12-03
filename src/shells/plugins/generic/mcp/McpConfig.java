package shells.plugins.generic.mcp;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Centralized runtime configuration for the GSL5 MCP server.
 * Security-first defaults:
 *  - Bind 127.0.0.1 only
 *  - Strict Bearer auth (no empty-token bypass)
 *  - Host & Origin allowlists
 *  - Bounded pools, request body cap, cache limits, and TTLs
 *  - Mode switch (read-write / read-only) & local file allowlist/toggle
 */
public final class McpConfig {

    public static final String DEFAULT_BIND = "127.0.0.1";
    public static final int DEFAULT_PORT = 9123;

    public static final String MODE_READ_WRITE = "read-write";
    public static final String MODE_READ_ONLY = "read-only";

    private volatile String bindHost = DEFAULT_BIND;
    private volatile int port = DEFAULT_PORT;
    private volatile String mode = MODE_READ_WRITE;
    private volatile boolean localFileAccessEnabled = true;
    private volatile List<Path> localFileAllowedDirs = defaultAllowedDirs();
    private volatile Set<String> allowedHosts = new LinkedHashSet<String>();
    private volatile Set<String> allowedOrigins = new LinkedHashSet<String>();
    private volatile boolean requireTlsProxyOnExternalBind = false;

    // Transport & HTTP bounds
    private volatile int maxBodyBytes = 1024 * 1024; // 1 MiB
    private volatile int maxSseSessions = 32;
    private volatile long sseHeartbeatIntervalMs = 15_000L;
    private volatile long sessionIdleTtlMs = 30 * 60_000L; // 30 min

    // Bounded HTTP server executor
    private volatile int httpCoreThreads = 8;
    private volatile int httpMaxThreads = 32;
    private volatile int httpQueueCapacity = 128;

    // Bounded tool execution executor + timeouts
    private volatile int toolCoreThreads = 8;
    private volatile int toolMaxThreads = 16;
    private volatile int toolQueueCapacity = 64;
    private volatile long defaultToolTimeoutMs = 60_000L;
    private volatile long maxToolTimeoutMs = 300_000L;

    // Async task pool + TTL
    private volatile int taskCoreThreads = 4;
    private volatile int taskMaxThreads = 8;
    private volatile int taskQueueCapacity = 32;
    private volatile int maxRetainedTasks = 128;
    private volatile long taskResultTtlMs = 10 * 60_000L; // 10 min
    private volatile long taskMaxRunMs = 15 * 60_000L;   // 15 min
    private volatile long progressIntervalMs = 3_000L;

    // Shell cache bounds + TTL
    private volatile int shellCacheMaxEntries = 64;
    private volatile long shellCacheIdleTtlMs = 15 * 60_000L; // 15 min

    // Output pagination bounds + TTL
    private volatile int defaultPageChars = 12_000;
    private volatile int maxPageChars = 65_536;
    private volatile int tailSummaryChars = 1_500;
    private volatile int maxCachedPages = 64;
    private volatile long maxCachedPageBytes = 16L * 1024L * 1024L;
    private volatile long outputPageTtlMs = 5 * 60_000L; // 5 min

    // Observability
    private volatile String accessLogPath = new File("profile", "mcp-access.jsonl").getPath();
    private volatile long accessLogMaxBytes = 20L * 1024L * 1024L;

    public static McpConfig loadDefaults(int portOverride, String bindOverride) {
        McpConfig cfg = new McpConfig();
        cfg.loadFromConfigYaml();
        cfg.loadFromEnv();
        if (portOverride > 0) cfg.port = portOverride;
        if (bindOverride != null && !bindOverride.trim().isEmpty()) {
            cfg.bindHost = normalizeBindHost(bindOverride);
        }
        return cfg;
    }

    @SuppressWarnings("unchecked")
    private void loadFromConfigYaml() {
        try {
            File f = new File("config.yaml");
            if (!f.isFile()) return;
            String content = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            Map<String, Object> root = McpJsonUtil.loadSafeYamlMap(content);
            Object mcpObj = root.get("mcp");
            if (!(mcpObj instanceof Map)) return;
            Map<String, Object> mcp = (Map<String, Object>) mcpObj;

            if (mcp.get("bind") != null) {
                this.bindHost = normalizeBindHost(String.valueOf(mcp.get("bind")));
            }
            if (mcp.get("port") != null) {
                this.port = parseInt(String.valueOf(mcp.get("port")), this.port, 1, 65535);
            }
            if (mcp.get("mode") != null) {
                this.mode = normalizeMode(String.valueOf(mcp.get("mode")));
            }
            if (mcp.get("local_file_enabled") != null) {
                this.localFileAccessEnabled = parseBool(String.valueOf(mcp.get("local_file_enabled")), this.localFileAccessEnabled);
            }
            if (mcp.get("local_file_allowlist") != null) {
                List<Path> dirs = parsePathList(mcp.get("local_file_allowlist"));
                if (!dirs.isEmpty()) this.localFileAllowedDirs = dirs;
            }
            if (mcp.get("allowed_hosts") != null) {
                this.allowedHosts.addAll(parseStringSet(mcp.get("allowed_hosts")));
            }
            if (mcp.get("allowed_origins") != null) {
                this.allowedOrigins.addAll(parseStringSet(mcp.get("allowed_origins")));
            }
            if (mcp.get("require_tls_proxy") != null) {
                this.requireTlsProxyOnExternalBind = parseBool(String.valueOf(mcp.get("require_tls_proxy")), false);
            }
            if (mcp.get("max_body_bytes") != null) {
                this.maxBodyBytes = parseInt(String.valueOf(mcp.get("max_body_bytes")), this.maxBodyBytes, 1024, 32 * 1024 * 1024);
            }
            if (mcp.get("max_sse_sessions") != null) {
                this.maxSseSessions = parseInt(String.valueOf(mcp.get("max_sse_sessions")), this.maxSseSessions, 1, 512);
            }
            if (mcp.get("tool_timeout_ms") != null) {
                this.defaultToolTimeoutMs = parseLong(String.valueOf(mcp.get("tool_timeout_ms")), this.defaultToolTimeoutMs, 1000L, 600_000L);
            }
            if (mcp.get("max_tool_timeout_ms") != null) {
                this.maxToolTimeoutMs = parseLong(String.valueOf(mcp.get("max_tool_timeout_ms")), this.maxToolTimeoutMs, 1000L, 1_800_000L);
            }
            if (mcp.get("task_ttl_ms") != null) {
                this.taskResultTtlMs = parseLong(String.valueOf(mcp.get("task_ttl_ms")), this.taskResultTtlMs, 5_000L, 3_600_000L);
            }
            if (mcp.get("shell_cache_max") != null) {
                this.shellCacheMaxEntries = parseInt(String.valueOf(mcp.get("shell_cache_max")), this.shellCacheMaxEntries, 1, 1024);
            }
            if (mcp.get("shell_cache_ttl_ms") != null) {
                this.shellCacheIdleTtlMs = parseLong(String.valueOf(mcp.get("shell_cache_ttl_ms")), this.shellCacheIdleTtlMs, 5_000L, 86_400_000L);
            }
            if (mcp.get("page_chars") != null) {
                this.defaultPageChars = parseInt(String.valueOf(mcp.get("page_chars")), this.defaultPageChars, 512, this.maxPageChars);
            }
            if (mcp.get("access_log") != null) {
                String p = String.valueOf(mcp.get("access_log")).trim();
                if (!p.isEmpty()) this.accessLogPath = p;
            }
        } catch (Exception ignored) {
            // Keep safe defaults if config.yaml is missing or malformed
        }
    }

    private void loadFromEnv() {
        String v;
        if ((v = env("GSL5_MCP_BIND")) != null) this.bindHost = normalizeBindHost(v);
        if ((v = env("GSL5_MCP_PORT")) != null) this.port = parseInt(v, this.port, 1, 65535);
        if ((v = env("GSL5_MCP_MODE")) != null) this.mode = normalizeMode(v);
        if ((v = env("GSL5_MCP_LOCAL_FILE_ENABLED")) != null) this.localFileAccessEnabled = parseBool(v, this.localFileAccessEnabled);
        if ((v = env("GSL5_MCP_LOCAL_FILE_ALLOWLIST")) != null) {
            List<Path> dirs = parsePathList(v);
            if (!dirs.isEmpty()) this.localFileAllowedDirs = dirs;
        }
        if ((v = env("GSL5_MCP_ALLOWED_HOSTS")) != null) this.allowedHosts.addAll(parseStringSet(v));
        if ((v = env("GSL5_MCP_ALLOWED_ORIGINS")) != null) this.allowedOrigins.addAll(parseStringSet(v));
        if ((v = env("GSL5_MCP_REQUIRE_TLS_PROXY")) != null) this.requireTlsProxyOnExternalBind = parseBool(v, this.requireTlsProxyOnExternalBind);
        if ((v = env("GSL5_MCP_MAX_BODY_BYTES")) != null) this.maxBodyBytes = parseInt(v, this.maxBodyBytes, 1024, 32 * 1024 * 1024);
        if ((v = env("GSL5_MCP_MAX_SSE_SESSIONS")) != null) this.maxSseSessions = parseInt(v, this.maxSseSessions, 1, 512);
        if ((v = env("GSL5_MCP_SSE_HEARTBEAT_MS")) != null) this.sseHeartbeatIntervalMs = parseLong(v, this.sseHeartbeatIntervalMs, 1_000L, 120_000L);
        if ((v = env("GSL5_MCP_TOOL_TIMEOUT_MS")) != null) this.defaultToolTimeoutMs = parseLong(v, this.defaultToolTimeoutMs, 1_000L, 600_000L);
        if ((v = env("GSL5_MCP_MAX_TOOL_TIMEOUT_MS")) != null) this.maxToolTimeoutMs = parseLong(v, this.maxToolTimeoutMs, 1_000L, 1_800_000L);
        if ((v = env("GSL5_MCP_TOOL_THREADS")) != null) {
            int n = parseInt(v, this.toolMaxThreads, 1, 64);
            this.toolMaxThreads = n;
            this.toolCoreThreads = Math.min(this.toolCoreThreads, n);
        }
        if ((v = env("GSL5_MCP_TASK_TTL_MS")) != null) this.taskResultTtlMs = parseLong(v, this.taskResultTtlMs, 5_000L, 3_600_000L);
        if ((v = env("GSL5_MCP_SHELL_CACHE_MAX")) != null) this.shellCacheMaxEntries = parseInt(v, this.shellCacheMaxEntries, 1, 1024);
        if ((v = env("GSL5_MCP_SHELL_CACHE_TTL_MS")) != null) this.shellCacheIdleTtlMs = parseLong(v, this.shellCacheIdleTtlMs, 5_000L, 86_400_000L);
        if ((v = env("GSL5_MCP_PAGE_CHARS")) != null) this.defaultPageChars = parseInt(v, this.defaultPageChars, 512, this.maxPageChars);
        if ((v = env("GSL5_MCP_ACCESS_LOG")) != null) this.accessLogPath = v;
    }

    private static String env(String key) {
        String v = System.getProperty(key);
        if (v == null || v.trim().isEmpty()) v = System.getenv(key);
        return (v == null || v.trim().isEmpty()) ? null : v.trim();
    }

    public static String normalizeBindHost(String host) {
        if (host == null) return DEFAULT_BIND;
        String h = host.trim();
        if (h.isEmpty()) return DEFAULT_BIND;
        if ("localhost".equalsIgnoreCase(h)) return "127.0.0.1";
        if ("*".equals(h) || "any".equalsIgnoreCase(h) || "all".equalsIgnoreCase(h)) return "0.0.0.0";
        return h;
    }

    public static String normalizeMode(String m) {
        if (m == null) return MODE_READ_WRITE;
        String s = m.trim().toLowerCase();
        if ("read-only".equals(s) || "readonly".equals(s) || "ro".equals(s)) {
            return MODE_READ_ONLY;
        }
        return MODE_READ_WRITE;
    }

    public static boolean isLoopbackBind(String host) {
        if (host == null) return false;
        String h = host.trim();
        return "127.0.0.1".equals(h) || "localhost".equalsIgnoreCase(h) || "::1".equals(h) || "[::1]".equals(h);
    }

    private static List<Path> defaultAllowedDirs() {
        List<Path> list = new ArrayList<Path>();
        Path base = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        list.add(base.resolve("tmp").normalize());
        list.add(base.resolve("output").normalize());
        list.add(base.resolve("GodzillaCache").normalize());
        return list;
    }

    private static List<Path> parsePathList(Object raw) {
        List<Path> out = new ArrayList<Path>();
        if (raw instanceof Iterable) {
            for (Object item : (Iterable<?>) raw) {
                if (item != null && !String.valueOf(item).trim().isEmpty()) {
                    out.add(Paths.get(String.valueOf(item).trim()).toAbsolutePath().normalize());
                }
            }
        } else if (raw != null) {
            String s = String.valueOf(raw);
            String sep = s.contains(";") ? ";" : ",";
            for (String part : s.split(sep)) {
                String t = part.trim();
                if (!t.isEmpty()) out.add(Paths.get(t).toAbsolutePath().normalize());
            }
        }
        return out;
    }

    private static Set<String> parseStringSet(Object raw) {
        Set<String> out = new LinkedHashSet<String>();
        if (raw instanceof Iterable) {
            for (Object item : (Iterable<?>) raw) {
                if (item != null && !String.valueOf(item).trim().isEmpty()) {
                    out.add(String.valueOf(item).trim().toLowerCase());
                }
            }
        } else if (raw != null) {
            for (String part : String.valueOf(raw).split(",")) {
                String t = part.trim().toLowerCase();
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    private static int parseInt(String s, int def, int min, int max) {
        try {
            int v = Integer.parseInt(s.trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return def;
        }
    }

    private static long parseLong(String s, long def, long min, long max) {
        try {
            long v = Long.parseLong(s.trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean parseBool(String s, boolean def) {
        if (s == null) return def;
        String t = s.trim().toLowerCase();
        if ("true".equals(t) || "1".equals(t) || "yes".equals(t) || "on".equals(t)) return true;
        if ("false".equals(t) || "0".equals(t) || "no".equals(t) || "off".equals(t)) return false;
        return def;
    }

    // ---- Getters & setters ----
    public String getBindHost() { return bindHost; }
    public void setBindHost(String bindHost) { this.bindHost = normalizeBindHost(bindHost); }
    public int getPort() { return port; }
    public void setPort(int port) { if (port >= 0 && port <= 65535) this.port = port; }
    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = normalizeMode(mode); }
    public boolean isReadOnly() { return MODE_READ_ONLY.equals(this.mode); }
    public boolean isLocalFileAccessEnabled() { return localFileAccessEnabled; }
    public void setLocalFileAccessEnabled(boolean enabled) { this.localFileAccessEnabled = enabled; }
    public List<Path> getLocalFileAllowedDirs() { return Collections.unmodifiableList(localFileAllowedDirs); }
    public void setLocalFileAllowedDirs(List<Path> dirs) {
        this.localFileAllowedDirs = dirs == null ? new ArrayList<Path>() : new ArrayList<Path>(dirs);
    }
    public Set<String> getAllowedHosts() { return Collections.unmodifiableSet(allowedHosts); }
    public void addAllowedHost(String host) { if (host != null && !host.trim().isEmpty()) allowedHosts.add(host.trim().toLowerCase()); }
    public Set<String> getAllowedOrigins() { return Collections.unmodifiableSet(allowedOrigins); }
    public void addAllowedOrigin(String origin) { if (origin != null && !origin.trim().isEmpty()) allowedOrigins.add(origin.trim().toLowerCase()); }
    public boolean isRequireTlsProxyOnExternalBind() { return requireTlsProxyOnExternalBind; }
    public void setRequireTlsProxyOnExternalBind(boolean v) { this.requireTlsProxyOnExternalBind = v; }

    public int getMaxBodyBytes() { return maxBodyBytes; }
    public void setMaxBodyBytes(int maxBodyBytes) { this.maxBodyBytes = maxBodyBytes; }
    public int getMaxSseSessions() { return maxSseSessions; }
    public void setMaxSseSessions(int maxSseSessions) { this.maxSseSessions = maxSseSessions; }
    public long getSseHeartbeatIntervalMs() { return sseHeartbeatIntervalMs; }
    public void setSseHeartbeatIntervalMs(long ms) { this.sseHeartbeatIntervalMs = ms; }
    public long getSessionIdleTtlMs() { return sessionIdleTtlMs; }
    public void setSessionIdleTtlMs(long ms) { this.sessionIdleTtlMs = ms; }

    public int getHttpCoreThreads() { return httpCoreThreads; }
    public void setHttpCoreThreads(int n) { this.httpCoreThreads = n; }
    public int getHttpMaxThreads() { return httpMaxThreads; }
    public void setHttpMaxThreads(int n) { this.httpMaxThreads = n; }
    public int getHttpQueueCapacity() { return httpQueueCapacity; }
    public void setHttpQueueCapacity(int n) { this.httpQueueCapacity = n; }

    public int getToolCoreThreads() { return toolCoreThreads; }
    public void setToolCoreThreads(int n) { this.toolCoreThreads = n; }
    public int getToolMaxThreads() { return toolMaxThreads; }
    public void setToolMaxThreads(int n) { this.toolMaxThreads = n; }
    public int getToolQueueCapacity() { return toolQueueCapacity; }
    public void setToolQueueCapacity(int n) { this.toolQueueCapacity = n; }
    public long getDefaultToolTimeoutMs() { return defaultToolTimeoutMs; }
    public void setDefaultToolTimeoutMs(long ms) { this.defaultToolTimeoutMs = ms; }
    public long getMaxToolTimeoutMs() { return maxToolTimeoutMs; }
    public void setMaxToolTimeoutMs(long ms) { this.maxToolTimeoutMs = ms; }

    public int getTaskCoreThreads() { return taskCoreThreads; }
    public int getTaskMaxThreads() { return taskMaxThreads; }
    public int getTaskQueueCapacity() { return taskQueueCapacity; }
    public int getMaxRetainedTasks() { return maxRetainedTasks; }
    public long getTaskResultTtlMs() { return taskResultTtlMs; }
    public void setTaskResultTtlMs(long ms) { this.taskResultTtlMs = ms; }
    public long getTaskMaxRunMs() { return taskMaxRunMs; }
    public long getProgressIntervalMs() { return progressIntervalMs; }
    public void setProgressIntervalMs(long ms) { this.progressIntervalMs = ms; }

    public int getShellCacheMaxEntries() { return shellCacheMaxEntries; }
    public void setShellCacheMaxEntries(int n) { this.shellCacheMaxEntries = n; }
    public long getShellCacheIdleTtlMs() { return shellCacheIdleTtlMs; }
    public void setShellCacheIdleTtlMs(long ms) { this.shellCacheIdleTtlMs = ms; }

    public int getDefaultPageChars() { return defaultPageChars; }
    public void setDefaultPageChars(int n) { this.defaultPageChars = n; }
    public int getMaxPageChars() { return maxPageChars; }
    public int getTailSummaryChars() { return tailSummaryChars; }
    public int getMaxCachedPages() { return maxCachedPages; }
    public long getMaxCachedPageBytes() { return maxCachedPageBytes; }
    public long getOutputPageTtlMs() { return outputPageTtlMs; }
    public void setOutputPageTtlMs(long ms) { this.outputPageTtlMs = ms; }

    public String getAccessLogPath() { return accessLogPath; }
    public void setAccessLogPath(String p) { this.accessLogPath = p; }
    public long getAccessLogMaxBytes() { return accessLogMaxBytes; }
}
