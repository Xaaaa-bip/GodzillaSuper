package core.web.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import core.Db;
import core.imp.Payload;
import core.shell.GDatabaseResult;
import core.shell.ShellEntity;
import core.ui.component.model.DbInfo;
import core.ui.config.DatabaseSql;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthMiddleware;
import core.web.session.DirectJdbcHelper;
import core.web.session.ShellSessionManager;
import io.undertow.server.HttpServerExchange;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Remote target database management REST endpoints.
 */
public final class DbApi {

    private final ShellSessionManager sessionManager;

    public DbApi(ShellSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    private ShellEntity requireShellForDb(HttpServerExchange exchange, String shellId) {
        if (shellId == null || shellId.isEmpty() || !shellId.equals(shellId.trim())) {
            throw new IllegalArgumentException("Invalid shellId");
        }
        ShellEntity raw = Db.getOneShell(shellId);
        if (DirectJdbcHelper.isDirectJdbc(raw) && !AuthMiddleware.requireAdmin(exchange)) {
            return null;
        }
        return sessionManager.requireInitialized(shellId);
    }

    public void types(HttpServerExchange exchange) {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = requireShellForDb(exchange, shellId);
        if (sh == null) return;
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        Map<String, List<String>> drivers = new LinkedHashMap<String, List<String>>();
        if (DirectJdbcHelper.isDirectJdbc(sh)) {
            res.put("types", DirectJdbcHelper.getSupportedTypes());
            res.put("drivers", drivers);
            res.put("directJdbc", true);
            WebJson.sendOk(exchange, res);
            return;
        }
        Payload pl = sh.getPayloadModule();
        String[] types = pl.getSupportDatabaseTypes();
        List<String> typeList = types == null ? Collections.<String>emptyList() : Arrays.asList(types);
        for (String t : typeList) {
            try {
                String[] drvs = pl.getDatabaseDrives(t);
                drivers.put(t, drvs == null ? Collections.<String>emptyList() : Arrays.asList(drvs));
            } catch (Throwable ignored) {
                drivers.put(t, Collections.<String>emptyList());
            }
        }
        res.put("types", typeList);
        res.put("drivers", drivers);
        WebJson.sendOk(exchange, res);
    }

    public void listConfigs(HttpServerExchange exchange) {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = requireShellForDb(exchange, shellId);
        if (sh == null) return;
        String[] names = sh.listDatabaseConfigs();
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        boolean hasDefaultDirect = false;
        if (names != null) {
            for (String n : names) {
                DbInfo info = sh.getDbInfo(n);
                if (info != null) {
                    if (DirectJdbcHelper.DEFAULT_CONFIG_NAME.equals(info.getConfigName())) {
                        hasDefaultDirect = true;
                    }
                    items.add(dbInfoToMap(info));
                }
            }
        }
        if (DirectJdbcHelper.isDirectJdbc(sh) && !hasDefaultDirect) {
            items.add(0, dbInfoToMap(DirectJdbcHelper.syntheticDefaultDbInfo(sh)));
        }
        WebJson.sendOk(exchange, items);
    }

    public void sqlTemplates(HttpServerExchange exchange) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (DatabaseSql.sqlMap != null) {
            out.putAll(DatabaseSql.sqlMap);
        }
        out.put("sqlite-getAllDatabase", "SELECT 'main' AS Database");
        out.put("sqlite-getTableByDatabase",
                "SELECT name FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name");
        out.put("sqlite-getTableDataByDT", "SELECT * FROM \"{databaseName}\".\"{tableName}\" LIMIT 0,10");
        out.put("sqlite-getCountByDT", "SELECT COUNT(1) FROM \"{databaseName}\".\"{tableName}\"");
        WebJson.sendOk(exchange, out);
    }

    public void connectString(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = requireShellForDb(exchange, shellId);
        if (sh == null) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        DbInfo info = parseDbInfo(body);
        if (DirectJdbcHelper.isDirectJdbc(sh)) {
            WebJson.sendOk(exchange, Collections.singletonMap("connectionString",
                    DirectJdbcHelper.resolveExecutionUrl(sh, info)));
            return;
        }
        Payload pl = sh.getPayloadModule();
        String cs = "";
        try {
            String generated = pl.getDatabaseConnectString(info);
            if (generated != null) cs = generated;
        } catch (Throwable ignored) {}
        WebJson.sendOk(exchange, Collections.singletonMap("connectionString", cs));
    }

    public void testConnection(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = requireShellForDb(exchange, shellId);
        if (sh == null) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        DbInfo info = resolveDbInfo(sh, body);
        if (info == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "DbConfig not found");
            return;
        }
        String dbType = info.getDatabaseType() == null ? "" : info.getDatabaseType().trim().toLowerCase();
        String probeSql = "oracle".equals(dbType) ? "SELECT 1 FROM dual" : "SELECT 1";
        long t0 = System.currentTimeMillis();
        List<?> rows;
        if (DirectJdbcHelper.isDirectJdbc(sh)) {
            Map<String, Object> direct = DirectJdbcHelper.execSql(sh, info, "select", probeSql);
            rows = (List<?>) direct.get("rows");
        } else {
            Payload pl = sh.getPayloadModule();
            GDatabaseResult result = pl.execSql(info, "select", probeSql);
            rows = result != null ? result.getRowsVector() : null;
        }
        long elapsed = System.currentTimeMillis() - t0;

        boolean ok = false;
        String detail = "连接测试未返回预期结果";
        if (rows != null && !rows.isEmpty()) {
            Object firstRow = rows.get(0);
            if (firstRow instanceof List && !((List<?>) firstRow).isEmpty()) {
                String cell = String.valueOf(((List<?>) firstRow).get(0)).trim();
                if ("1".equals(cell)) {
                    ok = true;
                    detail = "数据库连接成功 (SELECT 1 -> 1)";
                } else {
                    detail = "服务端返回: " + cell;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("connected", ok);
        out.put("elapsedMs", elapsed);
        out.put("message", detail);
        WebJson.sendOk(exchange, out);
    }

    public void saveConfig(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = requireShellForDb(exchange, shellId);
        if (sh == null) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        DbInfo info = parseDbInfo(body);
        if (info.getConfigName() == null || info.getConfigName().trim().isEmpty()) {
            info.setConfigName(info.getDatabaseType() + "_" + info.getHost() + "_" + info.getPort());
        }
        String oldName = WebJson.str(body, "oldConfigName", "").trim();
        if (!oldName.isEmpty() && !oldName.equals(info.getConfigName())) {
            sh.renameDbInfo(oldName, info.getConfigName());
        }
        boolean exists = sh.getDbInfo(info.getConfigName()) != null;
        boolean ok = exists ? sh.updateDbIfo(info) : sh.addDbIfo(info);
        AuditHelper.log(exchange, sh, "保存数据库配置", info.getConfigName());
        WebJson.sendOk(exchange, Collections.singletonMap("saved", ok));
    }

    public void deleteConfig(HttpServerExchange exchange) {
        String shellId = WebJson.pathParam(exchange, "id");
        String name = WebJson.pathParam(exchange, "name");
        ShellEntity sh = requireShellForDb(exchange, shellId);
        if (sh == null) return;
        boolean ok = sh.deleteDbInfo(name);
        AuditHelper.log(exchange, sh, "删除数据库配置", name);
        WebJson.sendOk(exchange, Collections.singletonMap("deleted", ok));
    }

    public void execSql(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = requireShellForDb(exchange, shellId);
        if (sh == null) return;
        JsonObject body = WebJson.readJsonBody(exchange);

        DbInfo info = resolveDbInfo(sh, body);
        if (info == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "DbConfig not found");
            return;
        }

        String execType = WebJson.str(body, "execType", "select");
        String sql = WebJson.str(body, "sql", "");
        if (sql.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "sql is required");
            return;
        }

        if (DirectJdbcHelper.isDirectJdbc(sh)) {
            Map<String, Object> direct = DirectJdbcHelper.execSql(sh, info, execType, sql);
            AuditHelper.log(exchange, sh, "执行直连SQL(" + execType + ")", sql);
            WebJson.sendOk(exchange, direct);
            return;
        }

        Payload pl = sh.getPayloadModule();
        long t0 = System.currentTimeMillis();
        GDatabaseResult result = pl.execSql(info, execType, sql);
        long elapsed = System.currentTimeMillis() - t0;
        AuditHelper.log(exchange, sh, "执行SQL(" + execType + ")", sql);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("elapsedMs", elapsed);
        if (result == null) {
            out.put("columns", Collections.emptyList());
            out.put("rows", Collections.emptyList());
        } else {
            out.put("columns", result.getColumnVector() != null ? result.getColumnVector() : Collections.emptyList());
            out.put("rows", result.getRowsVector() != null ? result.getRowsVector() : Collections.emptyList());
        }
        WebJson.sendOk(exchange, out);
    }

    private static DbInfo resolveDbInfo(ShellEntity sh, JsonObject body) {
        String configName = WebJson.str(body, "configName", "");
        if (!configName.isEmpty() && !body.has("host") && !body.has("connectionString")) {
            DbInfo info = sh.getDbInfo(configName);
            if (info == null && DirectJdbcHelper.DEFAULT_CONFIG_NAME.equals(configName) && DirectJdbcHelper.isDirectJdbc(sh)) {
                info = DirectJdbcHelper.syntheticDefaultDbInfo(sh);
            }
            if (info != null && body.has("currentDatabase")) {
                info.setCurrentDatabase(WebJson.str(body, "currentDatabase", info.getCurrentDatabase()));
            }
            return info;
        }
        return parseDbInfo(body);
    }

    private static DbInfo parseDbInfo(JsonObject body) {
        DbInfo info = new DbInfo();
        info.setConfigName(WebJson.str(body, "configName", ""));
        info.setDatabaseType(WebJson.str(body, "databaseType", "mysql"));
        info.setDatabaseDrive(WebJson.str(body, "databaseDrive", ""));
        info.setHost(WebJson.str(body, "host", "127.0.0.1"));
        info.setPort(WebJson.intVal(body, "port", 3306));
        info.setUsername(WebJson.str(body, "username", "root"));
        info.setPassword(WebJson.str(body, "password", ""));
        info.setDatabaseCharset(WebJson.str(body, "databaseCharset", "UTF-8"));
        info.setCurrentDatabase(WebJson.str(body, "currentDatabase", ""));
        info.setConnectionString(WebJson.str(body, "connectionString", ""));
        info.setOracleIsSid(WebJson.boolVal(body, "oracleIsSid", true));
        info.setOracleServiceName(WebJson.str(body, "oracleServiceName", ""));
        if (body.has("customDatabaseList") && body.get("customDatabaseList").isJsonArray()) {
            JsonArray arr = body.getAsJsonArray("customDatabaseList");
            List<String> list = new ArrayList<String>();
            for (JsonElement el : arr) {
                if (el != null && !el.isJsonNull()) {
                    String s = el.getAsString().trim();
                    if (!s.isEmpty()) list.add(s);
                }
            }
            info.setCustomDatabaseList(list.toArray(new String[0]));
        }
        return info;
    }

    private static Map<String, Object> dbInfoToMap(DbInfo info) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("configName", info.getConfigName());
        m.put("databaseType", info.getDatabaseType());
        m.put("databaseDrive", info.getDatabaseDrive());
        m.put("host", info.getHost());
        m.put("port", info.getPort());
        m.put("username", info.getUsername());
        m.put("password", info.getPassword());
        m.put("databaseCharset", info.getDatabaseCharset());
        m.put("currentDatabase", info.getCurrentDatabase());
        m.put("connectionString", info.getConnectionString());
        m.put("oracleIsSid", info.isOracleIsSid());
        m.put("oracleServiceName", info.getOracleServiceName());
        String[] custom = info.getCustomDatabaseList();
        m.put("customDatabaseList", custom == null ? Collections.emptyList() : Arrays.asList(custom));
        return m;
    }
}
