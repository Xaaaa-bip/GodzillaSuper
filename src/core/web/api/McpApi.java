package core.web.api;

import com.google.gson.JsonObject;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import io.undertow.server.HttpServerExchange;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import shells.plugins.generic.McpService;

/**
 * Web control-plane REST API for starting/stopping GSL5 MCP server,
 * toggling individual MCP tools, exporting client configs, and invoking MCP tools directly from Web.
 */
public final class McpApi {

    public void getStatus(HttpServerExchange exchange) {
        AuthContext ctx = AuthContext.get(exchange);
        boolean isAdmin = ctx != null && ctx.isAdmin();
        WebJson.sendOk(exchange, McpService.getStatusSnapshot(isAdmin));
    }

    public void start(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        Map<String, Object> opts = jsonToMap(WebJson.readJsonBody(exchange));
        Map<String, Object> status = McpService.startFromWeb(opts);
        AuditHelper.log(exchange, null, "启动MCP服务",
                status.get("bindHost") + ":" + status.get("port") + " (" + status.get("mode") + ")");
        WebJson.sendOk(exchange, status);
    }

    public void stop(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        Map<String, Object> status = McpService.stopFromWeb();
        AuditHelper.log(exchange, null, "停止MCP服务", "");
        WebJson.sendOk(exchange, status);
    }

    public void updateConfig(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        Map<String, Object> opts = jsonToMap(WebJson.readJsonBody(exchange));
        Map<String, Object> status = McpService.updateConfigFromWeb(opts);
        AuditHelper.log(exchange, null, "更新MCP配置",
                status.get("bindHost") + ":" + status.get("port") + " mode=" + status.get("mode"));
        WebJson.sendOk(exchange, status);
    }

    public void regenerateToken(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String customToken = WebJson.str(body, "token", "");
        Map<String, Object> status = McpService.regenerateTokenFromWeb(customToken);
        AuditHelper.log(exchange, null, "更新MCP Bearer Token",
                customToken.trim().isEmpty() ? "auto-generated" : "custom");
        WebJson.sendOk(exchange, status);
    }

    public void writeClientConfig(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String client = WebJson.str(body, "client", "all");
        String host = WebJson.str(body, "host", "");
        String transport = WebJson.str(body, "transport", "http");
        Map<String, Object> res = McpService.writeLocalClientConfigs(client, host, transport);
        AuditHelper.log(exchange, null, "写入本机MCP配置", "client=" + client);
        WebJson.sendOk(exchange, res);
    }

    public void listTools(HttpServerExchange exchange) {
        WebJson.sendOk(exchange, buildToolsPayload());
    }

    public void updateToolStates(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        Map<String, Boolean> updates = new LinkedHashMap<String, Boolean>();
        if (body.has("tools") && body.get("tools").isJsonObject()) {
            JsonObject toolsObj = body.getAsJsonObject("tools");
            for (String k : toolsObj.keySet()) {
                if (!toolsObj.get(k).isJsonNull()) {
                    updates.put(k, toolsObj.get(k).getAsBoolean());
                }
            }
        }
        if (body.has("tool") && !body.get("tool").isJsonNull() && body.has("enabled")) {
            updates.put(body.get("tool").getAsString(), body.get("enabled").getAsBoolean());
        }
        McpService.setToolsEnabled(updates);
        AuditHelper.log(exchange, null, "管理MCP工具开关", "updated=" + updates.size());
        WebJson.sendOk(exchange, buildToolsPayload());
    }

    public void callTool(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String toolName = WebJson.pathParam(exchange, "name");
        if (toolName == null || toolName.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "Tool name is required");
            return;
        }
        Map<String, Object> args = jsonToMap(WebJson.readJsonBody(exchange));
        long t0 = System.currentTimeMillis();
        Map<String, Object> res = McpService.invokeToolFromWeb(toolName.trim(), args);
        long elapsedMs = System.currentTimeMillis() - t0;
        Map<String, Object> out = new LinkedHashMap<String, Object>(res);
        out.put("tool", toolName.trim());
        out.put("elapsedMs", elapsedMs);
        Object sid = args.get("shellId");
        AuditHelper.log(exchange, null, "调试MCP工具:" + toolName.trim(),
                sid != null ? ("shellId=" + sid + " ok=" + res.get("ok")) : ("ok=" + res.get("ok")));
        WebJson.sendOk(exchange, out);
    }

    private static Map<String, Object> buildToolsPayload() {
        List<Map<String, Object>> tools = McpService.listAllToolsCatalog();
        int enabledCount = 0;
        for (Map<String, Object> t : tools) {
            if (Boolean.TRUE.equals(t.get("enabled"))) {
                enabledCount++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("tools", tools);
        out.put("total", tools.size());
        out.put("enabledCount", enabledCount);
        out.put("disabledCount", tools.size() - enabledCount);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonToMap(JsonObject obj) {
        if (obj == null) return new LinkedHashMap<String, Object>();
        Map<String, Object> m = WebJson.GSON.fromJson(obj, LinkedHashMap.class);
        return m == null ? new LinkedHashMap<String, Object>() : m;
    }
}
