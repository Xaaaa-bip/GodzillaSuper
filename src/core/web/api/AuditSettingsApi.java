package core.web.api;

import com.google.gson.JsonObject;
import core.ApplicationContext;
import core.Db;
import core.OperationAuditLog;
import core.c2profile.C2ProfileLoader;
import core.service.DbManagementService;
import core.ui.StartupModeDialog;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import core.web.auth.AuthService;
import core.web.session.AsyncTaskManager;
import core.web.session.ShellSessionManager;
import io.undertow.server.HttpServerExchange;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Vector;
import java.util.regex.Pattern;
import shells.plugins.generic.McpService;

/**
 * Audit logs, system settings, C2 profiles, Web users, and async tasks REST endpoints.
 */
public final class AuditSettingsApi {

    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9.\\-:\\[\\]]+$");
    private static final Pattern SAFE_DB_NAME = Pattern.compile("^[A-Za-z0-9_.\\-]+$");
    private static volatile String activeOperatorName = "";

    private final AuthService authService;
    private final AsyncTaskManager taskManager;
    private final ShellSessionManager sessionManager;

    public AuditSettingsApi(AuthService authService, AsyncTaskManager taskManager) {
        this(authService, taskManager, null);
    }

    public AuditSettingsApi(AuthService authService, AsyncTaskManager taskManager, ShellSessionManager sessionManager) {
        this.authService = authService;
        this.taskManager = taskManager;
        this.sessionManager = sessionManager;
    }

    public void getAuditLogs(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        DbManagementService.OperationLogSnapshot snap = DbManagementService.queryOperationLogs();
        List<Map<String, Object>> records = new ArrayList<Map<String, Object>>();
        if (snap != null && snap.rows != null) {
            for (Vector<String> row : snap.rows) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("time", row.size() > 0 ? row.get(0) : "");
                m.put("username", row.size() > 1 ? row.get(1) : "");
                m.put("action", row.size() > 2 ? row.get(2) : "");
                m.put("shellId", row.size() > 3 ? row.get(3) : "");
                m.put("detail", row.size() > 4 ? row.get(4) : "");
                records.add(m);
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("records", records);
        out.put("liveText", OperationAuditLog.getFullText());
        if (snap != null) {
            Map<String, Object> summary = new LinkedHashMap<String, Object>();
            summary.put("addCount", snap.addCount);
            summary.put("delCount", snap.delCount);
            summary.put("execCount", snap.execCount);
            summary.put("otherCount", snap.otherCount);
            summary.put("total", snap.total());
            out.put("summary", summary);
        }
        WebJson.sendOk(exchange, out);
    }

    public void clearAuditLogs(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        OperationAuditLog.clear();
        AuditHelper.log(exchange, null, "清空审计日志", "");
        WebJson.sendOk(exchange, Collections.singletonMap("cleared", true));
    }

    public void getSettings(HttpServerExchange exchange) {
        Map<String, String> all = Db.getAllSettings();
        // Do not expose internal secrets / private keys over settings API
        all.remove("web_jwt_secret");
        all.remove("HttpsPrivateKey");
        all.remove("HttpsCert");
        String currentHeader = all.get("globallHttpHeader");
        if (currentHeader == null || currentHeader.trim().isEmpty()) {
            all.put("globallHttpHeader", ApplicationContext.getGloballHttpHeader());
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("settings", all);
        out.put("defaultGloballHttpHeader", ApplicationContext.DEFAULT_GLOBAL_HTTP_HEADER);
        out.put("database", Db.getPoolStats());
        WebJson.sendOk(exchange, out);
    }

    public void updateSettings(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        int updated = 0;
        for (String key : body.keySet()) {
            if ("web_jwt_secret".equals(key) || "HttpsPrivateKey".equals(key) || "HttpsCert".equals(key)) continue;
            if (!body.get(key).isJsonNull()) {
                String val = body.get(key).getAsString();
                if ("globallHttpHeader".equals(key)) {
                    if (ApplicationContext.updateGloballHttpHeader(val)) {
                        updated++;
                    }
                } else if (Db.updateSetingKV(key, val)) {
                    updated++;
                }
            }
        }
        AuditHelper.log(exchange, null, "更新系统设置", "keys=" + updated);
        WebJson.sendOk(exchange, Collections.singletonMap("updated", updated));
    }

    public void listProfiles(HttpServerExchange exchange) {
        String payloadFilter = WebJson.queryParam(exchange, "payload");
        String[] names = (payloadFilter == null || payloadFilter.trim().isEmpty())
                ? ApplicationContext.listC2Profile()
                : ApplicationContext.listC2Profile(payloadFilter.trim());
        List<String> list = new ArrayList<String>();
        if (names != null) {
            for (String n : names) {
                if (n != null && !n.trim().isEmpty()) list.add(n);
            }
        }
        if (list.isEmpty()) {
            Collections.addAll(list, "gifC2", "newC2Profile", "pdfC2", "pngC2");
        }
        WebJson.sendOk(exchange, list);
    }

    public void getProfile(HttpServerExchange exchange) {
        String name = WebJson.pathParam(exchange, "name");
        if (!isValidProfileName(name)) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "Invalid profile name");
            return;
        }
        String content = ApplicationContext.getC2Profile(name);
        if (content == null) {
            content = readBundledProfile(name);
        }
        if (content == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Profile not found: " + name);
            return;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("name", name);
        out.put("content", content);
        WebJson.sendOk(exchange, out);
    }

    public void testProfile(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String content = WebJson.str(body, "content", "");
        if (content.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "content is required");
            return;
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        try {
            C2ProfileLoader.testLoadC2Profile(content);
            out.put("valid", true);
            out.put("message", "C2Profile 语法与负载校验通过");
        } catch (Throwable t) {
            out.put("valid", false);
            out.put("message", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
        WebJson.sendOk(exchange, out);
    }

    private static String readBundledProfile(String name) {
        if (name == null || name.trim().isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            return null;
        }
        String[] paths = {
            "/core/c2profile/profileTemplate/" + name + ".profile",
            "/data/profile/" + name + ".profile"
        };
        for (String p : paths) {
            try (java.io.InputStream in = AuditSettingsApi.class.getResourceAsStream(p)) {
                if (in != null) {
                    byte[] data = util.functions.readInputStreamAutoClose(in);
                    return new String(data, java.nio.charset.StandardCharsets.UTF_8);
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public void saveProfile(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String name = WebJson.str(body, "name", "").trim();
        String content = WebJson.str(body, "content", "");
        if (!isValidProfileName(name) || content.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "valid profile name and content are required");
            return;
        }
        boolean exists = ApplicationContext.getC2Profile(name) != null;
        boolean ok = exists
                ? ApplicationContext.updateC2Profile(name, content)
                : ApplicationContext.addC2Profile(name, content);
        if (!ok) {
            WebJson.sendError(exchange, 400, "PROFILE_ERROR", "Failed to save C2Profile");
            return;
        }
        AuditHelper.log(exchange, null, "保存C2Profile", name);
        WebJson.sendOk(exchange, Collections.singletonMap("saved", true));
    }

    public void deleteProfile(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String name = WebJson.pathParam(exchange, "name");
        if (!isValidProfileName(name)) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "Invalid profile name");
            return;
        }
        boolean ok = ApplicationContext.removeC2Profile(name);
        AuditHelper.log(exchange, null, "删除C2Profile", name);
        WebJson.sendOk(exchange, Collections.singletonMap("deleted", ok));
    }

    private static boolean isValidProfileName(String name) {
        if (name == null) return false;
        String t = name.trim();
        return !t.isEmpty() && !t.contains("/") && !t.contains("\\") && !t.contains("..");
    }

    public void listUsers(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        WebJson.sendOk(exchange, authService.listUsers());
    }

    public void upsertUser(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String username = WebJson.str(body, "username", "").trim();
        String password = WebJson.str(body, "password", "");
        String role = WebJson.str(body, "role", "operator");
        boolean enabled = WebJson.boolVal(body, "enabled", true);
        if (username.isEmpty() || password.length() < 8) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "username required and password >= 8 chars");
            return;
        }
        boolean ok = authService.upsertUser(username, password, role, enabled);
        AuditHelper.log(exchange, null, "创建/更新用户", username + " (" + role + ")");
        WebJson.sendOk(exchange, Collections.singletonMap("saved", ok));
    }

    public void deleteUser(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String username = WebJson.pathParam(exchange, "username");
        AuthContext ctx = AuthContext.get(exchange);
        if (ctx != null && ctx.username.equals(username)) {
            WebJson.sendError(exchange, 400, "SELF_DELETE", "Cannot delete current active user");
            return;
        }
        boolean ok = authService.deleteUser(username);
        AuditHelper.log(exchange, null, "删除用户", username);
        WebJson.sendOk(exchange, Collections.singletonMap("deleted", ok));
    }

    private static boolean canAccessTask(HttpServerExchange exchange, AsyncTaskManager.AsyncTask t) {
        AuthContext ctx = AuthContext.get(exchange);
        if (ctx == null || t == null) return false;
        if (ctx.isAdmin()) return true;
        return t.owner != null && t.owner.equals(ctx.username);
    }

    public void listTasks(HttpServerExchange exchange) {
        AuthContext ctx = AuthContext.get(exchange);
        boolean admin = ctx != null && ctx.isAdmin();
        List<Map<String, Object>> all = taskManager.listRecent(50);
        if (admin) {
            WebJson.sendOk(exchange, all);
            return;
        }
        String me = ctx == null ? null : ctx.username;
        List<Map<String, Object>> filtered = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> m : all) {
            Object owner = m.get("owner");
            if (me != null && me.equals(owner)) filtered.add(m);
        }
        WebJson.sendOk(exchange, filtered);
    }

    public void getTask(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        AsyncTaskManager.AsyncTask t = taskManager.get(id);
        if (t == null || !canAccessTask(exchange, t)) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Task not found: " + id);
            return;
        }
        WebJson.sendOk(exchange, t.toMap(true));
    }

    public void cancelTask(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        AsyncTaskManager.AsyncTask t = taskManager.get(id);
        if (t == null || !canAccessTask(exchange, t)) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Task not found: " + id);
            return;
        }
        boolean ok = taskManager.cancel(id);
        WebJson.sendOk(exchange, Collections.singletonMap("cancelled", ok));
    }

    public void getDataSource(HttpServerExchange exchange) {
        WebJson.sendOk(exchange, buildDataSourcePayload());
    }

    public void testDataSource(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        StartupModeDialog.DbConfig cfg = parseDataSourceTarget(body);
        long t0 = System.currentTimeMillis();
        probeDataSource(cfg);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("connected", true);
        out.put("type", cfg.isPg ? "postgresql" : "sqlite");
        out.put("url", cfg.isPg ? cfg.dbPath : ("jdbc:sqlite:" + cfg.dbPath));
        out.put("elapsedMs", System.currentTimeMillis() - t0);
        out.put("message", (cfg.isPg ? "PostgreSQL" : "SQLite") + " 连接成功 (SELECT 1 -> 1)");
        WebJson.sendOk(exchange, out);
    }

    public void switchDataSource(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        StartupModeDialog.DbConfig cfg = parseDataSourceTarget(body);
        probeDataSource(cfg);

        AuthContext ctx = AuthContext.get(exchange);
        String actor = ctx != null ? ctx.username : null;
        Map<String, Object> authSnap = authService.exportAuthSnapshotForSwitch(actor);
        synchronized (AuditSettingsApi.class) {
            if (!cfg.isPg && cfg.dbPath.equalsIgnoreCase(new File(Db.resolveDefaultDbPath()).getCanonicalPath())) {
                DbManagementService.switchToLocalDb();
            } else {
                DbManagementService.switchToConfig(cfg);
            }
            authService.syncAfterDatabaseSwitch(authSnap, cfg.isPg);
            ApplicationContext.reloadHttpHeader();
            activeOperatorName = cfg.operatorName == null ? "" : cfg.operatorName;
            if (sessionManager != null) {
                sessionManager.invalidateAll();
            }
            McpService.resetCachedStateForDbSwitch();
        }
        AuditHelper.log(exchange, null, "切换数据源",
                (cfg.isPg ? "postgresql: " + cfg.dbPath : "sqlite: " + cfg.dbPath));
        WebJson.sendOk(exchange, buildDataSourcePayload());
    }

    private static Map<String, Object> buildDataSourcePayload() {
        Map<String, Object> pool = Db.getPoolStats();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        boolean pg = Db.isPostgres();
        out.put("postgres", pg);
        out.put("type", pg ? "postgresql" : "sqlite");
        out.put("url", pool.get("url"));
        out.put("defaultSqlitePath", Db.resolveDefaultDbPath());
        out.put("operatorName", activeOperatorName);
        out.put("pool", pool);
        return out;
    }

    private static StartupModeDialog.DbConfig parseDataSourceTarget(JsonObject body) throws Exception {
        String mode = WebJson.str(body, "type", "sqlite").trim().toLowerCase(Locale.ROOT);
        String opName = WebJson.str(body, "operatorName", "").trim();
        if ("postgresql".equals(mode) || "postgres".equals(mode) || "pg".equals(mode)) {
            String host = WebJson.str(body, "host", "").trim();
            int port = WebJson.intVal(body, "port", 5432);
            String dbName = WebJson.str(body, "dbName", "gsl5").trim();
            String user = WebJson.str(body, "username", "postgres").trim();
            String pass = WebJson.str(body, "password", "");
            if (host.isEmpty() || !SAFE_HOST.matcher(host).matches()) {
                throw new IllegalArgumentException("Invalid PostgreSQL host");
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("Invalid PostgreSQL port (1-65535)");
            }
            if (dbName.isEmpty() || !SAFE_DB_NAME.matcher(dbName).matches()) {
                throw new IllegalArgumentException("Invalid PostgreSQL database name");
            }
            String jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + dbName;
            return new StartupModeDialog.DbConfig(jdbcUrl, user, pass, opName, true);
        }
        String rawPath = WebJson.str(body, "dbPath", "").trim();
        if (rawPath.isEmpty()) {
            rawPath = Db.resolveDefaultDbPath();
        }
        if (rawPath.indexOf('\0') >= 0 || rawPath.contains("..")) {
            throw new IllegalArgumentException("Invalid SQLite database path");
        }
        if (rawPath.toLowerCase(Locale.ROOT).startsWith("jdbc:sqlite:")) {
            rawPath = rawPath.substring("jdbc:sqlite:".length()).trim();
        }
        File target = new File(rawPath).getCanonicalFile();
        if (target.isDirectory()) {
            throw new IllegalArgumentException("SQLite path cannot be a directory: " + target);
        }
        String lowName = target.getName().toLowerCase(Locale.ROOT);
        if ("config.yaml".equals(lowName) || "config.yml".equals(lowName)
                || "mcp.token".equals(lowName) || lowName.endsWith(".jar")) {
            throw new IllegalArgumentException("SQLite path cannot target configuration or JAR binary files");
        }
        if (target.getParentFile() != null && !target.getParentFile().exists()) {
            if (!target.getParentFile().mkdirs()) {
                throw new IllegalArgumentException("Cannot create directory for SQLite path");
            }
        }
        return new StartupModeDialog.DbConfig(target.getAbsolutePath(), opName, false);
    }

    private static void probeDataSource(StartupModeDialog.DbConfig cfg) throws Exception {
        DriverManager.setLoginTimeout(8);
        if (cfg.isPg) {
            Class.forName("org.postgresql.Driver");
            try (Connection c = DriverManager.getConnection(cfg.dbPath, cfg.username, cfg.password);
                 Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT 1")) {
                if (!rs.next()) throw new IllegalStateException("PostgreSQL SELECT 1 returned empty");
            }
        } else {
            Class.forName("org.sqlite.JDBC");
            String url = "jdbc:sqlite:" + cfg.dbPath;
            try (Connection c = DriverManager.getConnection(url);
                 Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT 1")) {
                if (!rs.next()) throw new IllegalStateException("SQLite SELECT 1 returned empty");
            }
        }
    }
}
