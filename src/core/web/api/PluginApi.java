package core.web.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import core.ApplicationContext;
import core.Db;
import core.shell.ShellEntity;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import core.web.plugin.WebPlugin;
import core.web.plugin.WebPluginRegistry;
import core.web.session.AsyncTaskManager;
import core.web.session.ShellSession;
import core.web.session.ShellSessionManager;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.form.FormData;
import io.undertow.server.handlers.form.FormDataParser;
import io.undertow.server.handlers.form.FormParserFactory;
import io.undertow.util.Headers;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import shells.plugins.generic.McpService;

/**
 * Plugin catalog & declarative/direct plugin execution REST APIs.
 */
public final class PluginApi {

    private final ShellSessionManager sessionManager;
    private final AsyncTaskManager taskManager;
    private final WebPluginRegistry registry;

    public PluginApi(ShellSessionManager sessionManager, AsyncTaskManager taskManager, WebPluginRegistry registry) {
        this.sessionManager = sessionManager;
        this.taskManager = taskManager;
        this.registry = registry;
    }

    public void catalog(HttpServerExchange exchange) {
        String shellId = WebJson.queryParam(exchange, "shellId");
        String payload = WebJson.queryParam(exchange, "payload");
        if ((payload == null || payload.isEmpty()) && shellId != null && !shellId.isEmpty()) {
            ShellEntity sh = Db.getOneShell(shellId);
            if (sh != null) payload = sh.getPayload();
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("payload", payload == null ? "" : payload);
        out.put("webPlugins", registry.listWebPlugins(payload));
        out.put("desktopPlugins", registry.listDesktopPlugins(payload));
        WebJson.sendOk(exchange, out);
    }

    public void execute(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        String pluginId = WebJson.pathParam(exchange, "pluginId");
        if (shellId == null || shellId.isEmpty() || !shellId.equals(shellId.trim())) {
            throw new IllegalArgumentException("Invalid shellId");
        }
        core.shell.ShellEntity meta = core.Db.getOneShell(shellId);
        if (meta != null && (core.web.session.DirectJdbcHelper.isDirectJdbc(meta)
                || core.web.session.DirectJdbcHelper.looksLikeJdbcUrl(meta.getUrl()))) {
            throw new UnsupportedOperationException(
                    "Direct JDBC Database Shell does not support remote Payload plugins");
        }
        WebPlugin plugin = registry.get(pluginId);
        if (plugin == null) {
            WebJson.sendError(exchange, 404, "PLUGIN_NOT_FOUND", "Unknown web plugin: " + pluginId);
            return;
        }

        Map<String, Object> params = extractParams(exchange);
        boolean async = Boolean.parseBoolean(String.valueOf(params.getOrDefault("async", "false")));
        if (async) {
            String owner = AuthContext.usernameOr(exchange, "system");
            AsyncTaskManager.AsyncTask task = taskManager.submit("plugin:" + pluginId, owner, shellId,
                    "Plugin: " + plugin.getName(), handle -> {
                        handle.updateProgress(10, "正在初始化 Shell 会话与插件...");
                        ShellSession session = sessionManager.getOrCreate(shellId);
                        long t0 = System.currentTimeMillis();
                        handle.updateProgress(25, "正在执行 " + pluginId + "...");
                        Map<String, Object> res = plugin.execute(session, params, handle);
                        long elapsed = System.currentTimeMillis() - t0;
                        AuditHelper.logForUser(owner, session.getEntity(), "执行插件:" + pluginId,
                                summarizeParams(params));
                        Map<String, Object> envelope = new LinkedHashMap<String, Object>(res);
                        envelope.put("pluginId", pluginId);
                        envelope.put("elapsedMs", elapsed);
                        return envelope;
                    });
            WebJson.sendOk(exchange, task.toMap(false));
            return;
        }

        ShellSession session = sessionManager.getOrCreate(shellId);
        long t0 = System.currentTimeMillis();
        Map<String, Object> res = plugin.execute(session, params);
        long elapsed = System.currentTimeMillis() - t0;
        AuditHelper.log(exchange, session.getEntity(), "执行插件:" + pluginId, summarizeParams(params));

        Map<String, Object> envelope = new LinkedHashMap<String, Object>(res);
        envelope.put("pluginId", pluginId);
        envelope.put("elapsedMs", elapsed);
        WebJson.sendOk(exchange, envelope);
    }

    private static final long MAX_PLUGIN_JAR_BYTES = 64L * 1024L * 1024L;

    public void listJars(HttpServerExchange exchange) {
        String[] jars = Db.getAllPlugin();
        List<String> list = jars == null
                ? java.util.Collections.<String>emptyList()
                : java.util.Arrays.asList(jars);
        String detailParam = WebJson.queryParam(exchange, "detail");
        boolean detail = "1".equals(detailParam) || "true".equalsIgnoreCase(detailParam);
        if (!detail) {
            WebJson.sendOk(exchange, list);
            return;
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (String p : list) {
            File f = new File(p);
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("path", p);
            item.putAll(McpService.inspectPluginJar(f));
            out.add(item);
        }
        WebJson.sendOk(exchange, out);
    }

    public void addJar(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String jarPath = WebJson.str(body, "path", "").trim();
        if (jarPath.isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "path is required");
            return;
        }
        File f = new File(jarPath).getCanonicalFile();
        if (!f.isFile() || !f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
            WebJson.sendError(exchange, 400, "INVALID_JAR", "Server file not found or not a .jar: " + jarPath);
            return;
        }
        String canonical = f.getAbsolutePath();
        int res = Db.addPlugin(canonical);
        ApplicationContext.loadExternalPluginJar(f);
        Map<String, Object> scanInfo = McpService.scanExternalPluginJar(f);
        AuditHelper.log(exchange, null, "添加插件JAR", canonical);
        Map<String, Object> out = new LinkedHashMap<String, Object>(scanInfo);
        out.put("added", res > 0);
        out.put("path", canonical);
        WebJson.sendOk(exchange, out);
    }

    public void uploadJar(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String ct = exchange.getRequestHeaders().getFirst(Headers.CONTENT_TYPE);
        if (ct == null || !ct.toLowerCase(java.util.Locale.ROOT).contains("multipart/form-data")) {
            WebJson.sendError(exchange, 400, "INVALID_CONTENT_TYPE", "Expected multipart/form-data");
            return;
        }
        long reqLen = exchange.getRequestContentLength();
        if (reqLen > MAX_PLUGIN_JAR_BYTES + 1048576L) {
            WebJson.sendError(exchange, 413, "UPLOAD_TOO_LARGE", "JAR upload request exceeds 64MB limit");
            return;
        }
        exchange.startBlocking();
        FormParserFactory factory = FormParserFactory.builder().build();
        String originalName = null;
        Path tmp = Files.createTempFile("gsl5_jar_up_", ".jar");
        try {
            try (FormDataParser parser = factory.createParser(exchange)) {
                FormData data = parser.parseBlocking();
                for (String key : data) {
                    FormData.FormValue fv = data.getFirst(key);
                    if (fv != null && fv.isFileItem()) {
                        originalName = fv.getFileName();
                        fv.getFileItem().write(tmp);
                        break;
                    }
                }
            }
            if (originalName == null || originalName.trim().isEmpty()) {
                WebJson.sendError(exchange, 400, "INVALID_PARAM", "Missing plugin JAR file");
                return;
            }
            String baseName = Paths.get(originalName.replace('\\', '/')).getFileName().toString().trim();
            if (!baseName.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                WebJson.sendError(exchange, 400, "INVALID_JAR", "Only .jar files are allowed");
                return;
            }
            long size = Files.size(tmp);
            if (size <= 4 || size > MAX_PLUGIN_JAR_BYTES) {
                WebJson.sendError(exchange, 413, "UPLOAD_TOO_LARGE", "JAR size invalid or exceeds 64MB limit");
                return;
            }
            byte[] header = new byte[2];
            try (java.io.InputStream in = Files.newInputStream(tmp)) {
                if (in.read(header) < 2 || header[0] != 0x50 || header[1] != 0x4B) {
                    WebJson.sendError(exchange, 400, "INVALID_JAR", "Uploaded file is not a valid ZIP/JAR archive");
                    return;
                }
            }
            String safeName = baseName.replaceAll("[^A-Za-z0-9._-]", "_");
            Path pluginDir = Paths.get("plugin").toAbsolutePath().normalize();
            Files.createDirectories(pluginDir);
            Path realPluginDir = pluginDir.toRealPath();
            Path target = realPluginDir.resolve(safeName).normalize();
            if (!target.startsWith(realPluginDir)) {
                WebJson.sendError(exchange, 400, "INVALID_PATH", "Invalid target filename");
                return;
            }
            Files.copy(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            File jarFile = target.toFile().getCanonicalFile();
            String canonical = jarFile.getAbsolutePath();
            Db.addPlugin(canonical);
            ApplicationContext.loadExternalPluginJar(jarFile);
            Map<String, Object> scanInfo = McpService.scanExternalPluginJar(jarFile);
            AuditHelper.log(exchange, null, "上传插件JAR", canonical + " (" + size + " bytes)");
            Map<String, Object> out = new LinkedHashMap<String, Object>(scanInfo);
            out.put("uploaded", true);
            out.put("path", canonical);
            out.put("name", safeName);
            WebJson.sendOk(exchange, out);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public void removeJar(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String jarPath = WebJson.queryParam(exchange, "path");
        if (jarPath == null || jarPath.trim().isEmpty()) {
            JsonObject body = WebJson.readJsonBody(exchange);
            jarPath = WebJson.str(body, "path", "");
        }
        if (jarPath == null || jarPath.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "path is required");
            return;
        }
        String trimmedPath = jarPath.trim();
        int res = Db.removePlugin(trimmedPath);
        ApplicationContext.unloadExternalPluginJar(trimmedPath);
        McpService.unregisterExternalPluginJar(trimmedPath);
        AuditHelper.log(exchange, null, "移除插件JAR", trimmedPath);
        WebJson.sendOk(exchange, java.util.Collections.singletonMap("removed", res > 0));
    }

    private Map<String, Object> extractParams(HttpServerExchange exchange) throws Exception {
        String ct = exchange.getRequestHeaders().getFirst(Headers.CONTENT_TYPE);
        if (ct != null && ct.toLowerCase().contains("multipart/form-data")) {
            exchange.startBlocking();
            Map<String, Object> params = new LinkedHashMap<String, Object>();
            FormParserFactory factory = FormParserFactory.builder().build();
            try (FormDataParser parser = factory.createParser(exchange)) {
                FormData data = parser.parseBlocking();
                for (String key : data) {
                    FormData.FormValue fv = data.getFirst(key);
                    if (fv == null) continue;
                    if (fv.isFileItem()) {
                        long fsize = fv.getFileItem().getFileSize();
                        if (fsize > 32L * 1024L * 1024L) {
                            throw new IllegalArgumentException("Plugin upload parameter exceeds 32MB limit");
                        }
                        Path tmp = Files.createTempFile("gsl5_plg_", ".bin");
                        try {
                            fv.getFileItem().write(tmp);
                            byte[] bytes = Files.readAllBytes(tmp);
                            params.put(key, Base64.getEncoder().encodeToString(bytes));
                        } finally {
                            Files.deleteIfExists(tmp);
                        }
                    } else {
                        params.put(key, fv.getValue());
                    }
                }
            }
            return params;
        }
        JsonObject body = WebJson.readJsonBody(exchange);
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (String k : body.keySet()) {
            JsonElement el = body.get(k);
            if (el == null || el.isJsonNull()) continue;
            if (el.isJsonPrimitive()) {
                if (el.getAsJsonPrimitive().isBoolean()) map.put(k, el.getAsBoolean());
                else if (el.getAsJsonPrimitive().isNumber()) map.put(k, el.getAsNumber());
                else map.put(k, el.getAsString());
            } else {
                map.put(k, el.toString());
            }
        }
        return map;
    }

    private static String summarizeParams(Map<String, Object> params) {
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> e : params.entrySet()) {
            String k = e.getKey();
            String v = e.getValue() == null ? "" : String.valueOf(e.getValue());
            String kl = k == null ? "" : k.toLowerCase(java.util.Locale.ROOT);
            boolean sensitive = kl.contains("pass") || kl.contains("secret") || kl.contains("token")
                    || kl.contains("apikey") || kl.contains("api_key") || kl.contains("privatekey")
                    || kl.equals("key") || kl.equals("user") || kl.equals("username")
                    || kl.equals("command") || kl.equals("cmd") || kl.equals("mzkcommand")
                    || kl.equals("code") || kl.equals("args") || kl.equals("dllarg") || kl.equals("bofargs");
            if (kl.contains("base64") && v.length() > 64) {
                copy.put(k, "<" + v.length() + " chars>");
            } else if (sensitive) {
                copy.put(k, "***");
            } else {
                copy.put(k, v.length() > 160 ? v.substring(0, 160) + "..." : v);
            }
        }
        return WebJson.GSON.toJson(copy);
    }
}
