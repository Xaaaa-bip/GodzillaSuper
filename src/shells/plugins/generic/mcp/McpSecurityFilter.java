package shells.plugins.generic.mcp;

import com.sun.net.httpserver.HttpExchange;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Security boundary enforcement for the MCP HTTP server and tools:
 *  - Host header allowlist (anti-DNS Rebinding)
 *  - Origin header allowlist (anti-CSRF; NO Access-Control-Allow-Origin: *)
 *  - Strict Authorization: Bearer <token> only (NO ?token=, NO empty-token bypass)
 *  - Bounded HTTP body reader (413 Payload Too Large)
 *  - Mode switch (read-only allowlist)
 *  - Local file path allowlist & disable switch (canonical real-path checks)
 */
public final class McpSecurityFilter {

    public static final class PayloadTooLargeException extends IOException {
        public final int maxBytes;
        public PayloadTooLargeException(int maxBytes) {
            super("Request body exceeds maximum allowed size of " + maxBytes + " bytes");
            this.maxBytes = maxBytes;
        }
    }

    public static final class CheckResult {
        public final boolean allowed;
        public final int status;
        public final String errorCode;
        public final String message;
        public final String validatedOrigin;

        private CheckResult(boolean allowed, int status, String errorCode, String message, String validatedOrigin) {
            this.allowed = allowed;
            this.status = status;
            this.errorCode = errorCode;
            this.message = message;
            this.validatedOrigin = validatedOrigin;
        }

        public static CheckResult ok(String validatedOrigin) {
            return new CheckResult(true, 200, null, null, validatedOrigin);
        }

        public static CheckResult deny(int status, String errorCode, String message) {
            return new CheckResult(false, status, errorCode, message, null);
        }
    }

    /** Strict tool allowlist when server runs in read-only mode. */
    private static final Set<String> READ_ONLY_TOOLS = new HashSet<String>(Arrays.asList(
            "shell_list", "shell_get", "shell_count", "shell_search",
            "shell_info", "shell_test",
            "file_list", "file_read", "file_roots", "file_search",
            "process_list", "net_info",
            "db_databases", "db_tables", "db_preview", "db_count", "db_list_types",
            "payload_list", "c2profile_list", "c2profile_get",
            "settings_get", "config_read", "oplog_query",
            "mcp_status", "mcp_output_page",
            "mcp_task_poll", "mcp_task_list", "mcp_task_cancel"
    ));

    /** Tools whose output originates from untrusted remote targets (prompt-injection boundary). */
    private static final Set<String> UNTRUSTED_OUTPUT_TOOLS = new HashSet<String>(Arrays.asList(
            "shell_exec", "shell_info", "shell_test", "shell_detect_encoding", "shell_batch_test",
            "process_list", "net_info",
            "file_list", "file_read", "file_search", "file_roots",
            "db_connect", "db_exec", "db_databases", "db_tables", "db_preview", "db_count", "db_list_types",
            "plugin_invoke", "plugin_evalcode", "plugin_execassembly", "plugin_portscan",
            "plugin_enumdbconn", "plugin_memshell_inject", "plugin_bypass_df",
            "net_recon", "net_scan", "pivot_exec", "cred_spray", "pivot_tool"
    ));

    private static final Set<String> BUILTIN_TRUSTED_TOOLS = new HashSet<String>(Arrays.asList(
            "shell_list", "shell_get", "shell_count", "shell_search",
            "shell_add", "shell_edit", "shell_delete", "shell_clone",
            "shell_env", "shell_export", "shell_import", "shell_create", "shell_backup",
            "payload_list", "c2profile_list", "c2profile_get",
            "settings_get", "settings_set", "config_read", "config_write",
            "oplog_query", "mcp_status", "mcp_config", "mcp_output_page",
            "mcp_task_start", "mcp_task_poll", "mcp_task_list", "mcp_task_cancel",
            "db_configs", "file_upload_local", "file_download_local",
            "file_delete", "file_copy", "file_move", "file_mkdir", "file_attr", "file_remote_down"
    ));

    private static final Set<String> SENSITIVE_FILENAMES = new HashSet<String>(Arrays.asList(
            "mcp.token", "data.db", "config.yaml", "mcp-access.jsonl"
    ));

    private final McpConfig config;

    public McpSecurityFilter(McpConfig config) {
        this.config = config;
    }

    /**
     * Validate Host header (anti-DNS Rebinding) and Origin header (anti-CSRF).
     */
    public CheckResult validateHostAndOrigin(HttpExchange ex) {
        String hostHeader = ex.getRequestHeaders().getFirst("Host");
        if (hostHeader == null || hostHeader.trim().isEmpty()) {
            return CheckResult.deny(403, "HOST_REQUIRED", "Missing Host header");
        }
        String hostOnly = extractHostWithoutPort(hostHeader);
        if (hostOnly == null || !isHostAllowed(hostOnly, hostHeader.trim().toLowerCase(Locale.ROOT))) {
            return CheckResult.deny(403, "HOST_NOT_ALLOWED", "Host header not in allowlist: " + hostHeader);
        }

        String originHeader = ex.getRequestHeaders().getFirst("Origin");
        String validatedOrigin = null;
        if (originHeader != null && !originHeader.trim().isEmpty()) {
            String trimmedOrigin = originHeader.trim();
            if (!isOriginAllowed(trimmedOrigin)) {
                return CheckResult.deny(403, "ORIGIN_NOT_ALLOWED", "Origin not allowed: " + trimmedOrigin);
            }
            validatedOrigin = trimmedOrigin;
        }

        if (!McpConfig.isLoopbackBind(config.getBindHost()) && config.isRequireTlsProxyOnExternalBind()) {
            String proto = ex.getRequestHeaders().getFirst("X-Forwarded-Proto");
            if (proto == null || !"https".equalsIgnoreCase(proto.trim())) {
                return CheckResult.deny(403, "TLS_REQUIRED", "External access requires HTTPS via TLS reverse proxy");
            }
        }
        return CheckResult.ok(validatedOrigin);
    }

    /**
     * Strict Bearer token authentication.
     * Rejects ?token= query parameters and refuses empty-token bypasses (even on loopback).
     */
    public CheckResult validateAuth(HttpExchange ex, String expectedToken) {
        String rawQuery = ex.getRequestURI() != null ? ex.getRequestURI().getRawQuery() : null;
        if (rawQuery != null && containsQueryKey(rawQuery, "token")) {
            return CheckResult.deny(401, "QUERY_TOKEN_FORBIDDEN",
                    "Query parameter ?token= is forbidden; send Authorization: Bearer <token>");
        }
        if (expectedToken == null || expectedToken.trim().isEmpty()) {
            return CheckResult.deny(401, "TOKEN_NOT_CONFIGURED",
                    "Server Bearer token is not configured; unauthenticated access is disabled");
        }
        List<String> authHeaders = ex.getRequestHeaders().get("Authorization");
        String provided = null;
        if (authHeaders != null) {
            for (String h : authHeaders) {
                if (h == null) continue;
                String s = h.trim();
                if (s.regionMatches(true, 0, "Bearer ", 0, 7)) {
                    provided = s.substring(7).trim();
                    break;
                }
            }
        }
        if (provided == null || provided.isEmpty() || !constantTimeEquals(provided, expectedToken.trim())) {
            return CheckResult.deny(401, "UNAUTHORIZED", "Unauthorized: provide Authorization: Bearer <token>");
        }
        return CheckResult.ok(null);
    }

    /**
     * Read HTTP request body with a strict byte ceiling (throws PayloadTooLargeException -> HTTP 413).
     */
    public byte[] readBoundedBody(HttpExchange ex) throws IOException {
        int maxBytes = Math.max(1024, config.getMaxBodyBytes());
        String clHeader = ex.getRequestHeaders().getFirst("Content-Length");
        if (clHeader != null && !clHeader.trim().isEmpty()) {
            try {
                long declared = Long.parseLong(clHeader.trim());
                if (declared < 0 || declared > maxBytes) {
                    throw new PayloadTooLargeException(maxBytes);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        InputStream in = ex.getRequestBody();
        if (in == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new PayloadTooLargeException(maxBytes);
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /**
     * Enforce read-only mode for a tool invocation.
     */
    @SuppressWarnings("unchecked")
    public void enforceToolPermission(String toolName, Map<String, Object> args) {
        if (!config.isReadOnly()) return;
        if (toolName == null || toolName.trim().isEmpty()) return;

        if (READ_ONLY_TOOLS.contains(toolName)) return;

        if ("db_configs".equals(toolName)) {
            String action = args != null && args.get("action") != null
                    ? String.valueOf(args.get("action")).trim().toLowerCase(Locale.ROOT) : "list";
            if ("list".equals(action) || "get".equals(action)) return;
        }
        if ("shell_env".equals(toolName)) {
            String action = args != null && args.get("action") != null
                    ? String.valueOf(args.get("action")).trim().toLowerCase(Locale.ROOT) : "list";
            if ("list".equals(action) || "get".equals(action)) return;
        }
        if ("mcp_config".equals(toolName)) {
            boolean doWrite = args != null && isTruthy(args.get("write"));
            boolean hasOut = args != null && args.get("outputPath") != null && !String.valueOf(args.get("outputPath")).trim().isEmpty();
            if (!doWrite && !hasOut) return;
        }
        if ("mcp_task_start".equals(toolName)) {
            String innerTool = args != null && args.get("tool") != null ? String.valueOf(args.get("tool")).trim() : "";
            Map<String, Object> innerArgs = (args != null && args.get("args") instanceof Map)
                    ? (Map<String, Object>) args.get("args") : new LinkedHashMap<String, Object>();
            enforceToolPermission(innerTool, innerArgs);
            return;
        }

        throw McpToolException.permissionDenied(
                "Tool '" + toolName + "' is blocked in read-only mode (GSL5_MCP_MODE=read-only)");
    }

    /**
     * Validate a local host file path against the local-file enable switch, sensitive-file blocklist,
     * and canonical directory allowlist (with symlink escape protection).
     */
    public Path validateLocalFilePath(String rawPath, boolean forWrite) {
        if (!config.isLocalFileAccessEnabled()) {
            throw McpToolException.permissionDenied(
                    "Local file access is disabled by server configuration (GSL5_MCP_LOCAL_FILE_ENABLED=false)");
        }
        if (rawPath == null || rawPath.trim().isEmpty()) {
            throw McpToolException.invalidParam("Local file path must not be empty");
        }
        if (rawPath.indexOf('\u0000') >= 0) {
            throw McpToolException.permissionDenied("Invalid NUL character in local file path");
        }

        Path candidate = Paths.get(rawPath.trim()).toAbsolutePath().normalize();
        Path canonical;
        try {
            if (Files.exists(candidate)) {
                canonical = candidate.toRealPath();
            } else {
                Path parent = candidate.getParent();
                if (parent != null && Files.exists(parent)) {
                    canonical = parent.toRealPath().resolve(candidate.getFileName()).normalize();
                } else {
                    canonical = new File(candidate.toString()).getCanonicalFile().toPath().normalize();
                }
            }
        } catch (IOException e) {
            throw McpToolException.permissionDenied("Failed to resolve canonical path: " + e.getMessage());
        }

        Path fileName = canonical.getFileName();
        if (fileName != null && SENSITIVE_FILENAMES.contains(fileName.toString().toLowerCase(Locale.ROOT))) {
            throw McpToolException.permissionDenied(
                    "Access to protected server file '" + fileName + "' is forbidden via local file tools");
        }

        List<Path> allowedDirs = config.getLocalFileAllowedDirs();
        if (allowedDirs.isEmpty()) {
            throw McpToolException.permissionDenied("Local file allowlist is empty; no local paths are permitted");
        }

        boolean matched = false;
        for (Path dir : allowedDirs) {
            Path resolvedDir = resolveDirCanonical(dir);
            if (canonical.startsWith(resolvedDir)) {
                matched = true;
                break;
            }
        }
        if (!matched) {
            throw McpToolException.permissionDenied(
                    "Local path '" + canonical + "' is outside allowed directories: " + allowedDirs
                            + " (configure GSL5_MCP_LOCAL_FILE_ALLOWLIST to extend)");
        }
        if (forWrite && config.isReadOnly()) {
            throw McpToolException.permissionDenied("Local file write is forbidden in read-only mode");
        }
        return canonical;
    }

    public static boolean isUntrustedOutputTool(String toolName) {
        if (toolName == null) return true;
        if (UNTRUSTED_OUTPUT_TOOLS.contains(toolName)) return true;
        // Any dynamically scanned @McpTool plugin not in the explicit builtin trusted list returns untrusted remote output
        return !BUILTIN_TRUSTED_TOOLS.contains(toolName);
    }

    public static void applySafeCorsHeaders(HttpExchange ex, String validatedOrigin, String allowedMethods) {
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("Vary", "Origin");
        if (validatedOrigin != null && !validatedOrigin.isEmpty()) {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", validatedOrigin);
            if (allowedMethods != null) {
                ex.getResponseHeaders().set("Access-Control-Allow-Methods", allowedMethods);
            }
            ex.getResponseHeaders().set("Access-Control-Allow-Headers",
                    "Content-Type, Authorization, Mcp-Session-Id, MCP-Protocol-Version, Last-Event-ID");
            ex.getResponseHeaders().set("Access-Control-Expose-Headers",
                    "Mcp-Session-Id, MCP-Protocol-Version, X-Request-Id");
        }
    }

    private boolean isHostAllowed(String hostOnly, String fullHostLower) {
        String h = hostOnly.toLowerCase(Locale.ROOT);
        if ("localhost".equals(h) || "127.0.0.1".equals(h) || "::1".equals(h) || "[::1]".equals(h)) {
            return true;
        }
        String bind = config.getBindHost();
        if (bind != null && !bind.isEmpty() && !"0.0.0.0".equals(bind) && !"::".equals(bind)) {
            if (h.equals(bind.toLowerCase(Locale.ROOT))) return true;
        } else {
            // Wildcard bind: allow direct local NIC IPv4 literals only, never arbitrary DNS names
            if (isLocalNicIpv4(h)) return true;
        }
        for (String allowed : config.getAllowedHosts()) {
            if (allowed.equals(h) || allowed.equals(fullHostLower)) return true;
        }
        return false;
    }

    private boolean isOriginAllowed(String origin) {
        if ("null".equalsIgnoreCase(origin)) return false;
        String lower = origin.toLowerCase(Locale.ROOT);
        for (String allowed : config.getAllowedOrigins()) {
            if (allowed.equals(lower)) return true;
        }
        try {
            URI uri = URI.create(origin);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) return false;
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return false;
            String h = host.toLowerCase(Locale.ROOT);
            if ("localhost".equals(h) || "127.0.0.1".equals(h) || "::1".equals(h) || "[::1]".equals(h)) {
                return true;
            }
            for (String allowed : config.getAllowedHosts()) {
                if (allowed.equals(h)) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static String extractHostWithoutPort(String hostHeader) {
        String h = hostHeader.trim();
        if (h.isEmpty() || h.contains("/") || h.contains("@") || h.contains(" ")) return null;
        if (h.startsWith("[")) {
            int rb = h.indexOf(']');
            if (rb <= 1) return null;
            return h.substring(1, rb);
        }
        int firstColon = h.indexOf(':');
        int lastColon = h.lastIndexOf(':');
        if (firstColon > 0 && firstColon == lastColon) {
            return h.substring(0, firstColon);
        }
        return h;
    }

    private static boolean isLocalNicIpv4(String candidateIp) {
        if (candidateIp == null || !candidateIp.matches("^\\d{1,3}(\\.\\d{1,3}){3}$")) return false;
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            while (nics != null && nics.hasMoreElements()) {
                NetworkInterface ni = nics.nextElement();
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && candidateIp.equals(addr.getHostAddress())) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static Path resolveDirCanonical(Path dir) {
        try {
            Path abs = dir.toAbsolutePath().normalize();
            if (Files.exists(abs)) return abs.toRealPath();
            return new File(abs.toString()).getCanonicalFile().toPath().normalize();
        } catch (IOException e) {
            return dir.toAbsolutePath().normalize();
        }
    }

    private static boolean containsQueryKey(String rawQuery, String key) {
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            String k = eq >= 0 ? part.substring(0, eq) : part;
            if (key.equalsIgnoreCase(k.trim())) return true;
        }
        return false;
    }

    private static boolean isTruthy(Object o) {
        if (o == null) return false;
        String s = String.valueOf(o).trim().toLowerCase(Locale.ROOT);
        return "true".equals(s) || "1".equals(s) || "yes".equals(s) || "on".equals(s);
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        int diff = x.length ^ y.length;
        int len = Math.max(x.length, y.length);
        for (int i = 0; i < len; i++) {
            byte bx = i < x.length ? x[i] : 0;
            byte by = i < y.length ? y[i] : 0;
            diff |= (bx ^ by);
        }
        return diff == 0;
    }
}
