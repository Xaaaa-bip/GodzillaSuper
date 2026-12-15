package core.web.api;

import com.google.gson.JsonObject;
import core.Db;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import core.web.tunnel.TunnelManager;
import io.undertow.server.HttpServerExchange;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Proxy tunnel & port forwarding REST endpoints.
 */
public final class TunnelApi {

    private final TunnelManager tunnelManager;

    public TunnelApi(TunnelManager tunnelManager) {
        this.tunnelManager = tunnelManager;
    }

    private static boolean isLoopbackHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        return "localhost".equals(h) || "::1".equals(h) || "[::1]".equals(h)
                || h.matches("^127(\\.\\d{1,3}){3}$");
    }

    private static boolean requireBindPermission(HttpServerExchange exchange, String listenHost) {
        if (isLoopbackHost(listenHost)) return true;
        return AuthMiddleware.requireAdmin(exchange);
    }

    private static boolean validPort(int port) {
        return port >= 1 && port <= 65535;
    }

    private static boolean canManageTunnel(HttpServerExchange exchange, TunnelManager.TunnelEntry entry) {
        if (entry == null) return false;
        AuthContext ctx = AuthContext.get(exchange);
        if (ctx == null) return false;
        if (ctx.isAdmin()) return true;
        return entry.owner != null && entry.owner.equals(ctx.username);
    }

    public void list(HttpServerExchange exchange) {
        String shellId = WebJson.queryParam(exchange, "shellId");
        List<Map<String, Object>> all = tunnelManager.listTunnels(shellId);
        AuthContext ctx = AuthContext.get(exchange);
        if (ctx != null && ctx.isAdmin()) {
            WebJson.sendOk(exchange, all);
            return;
        }
        String me = ctx == null ? null : ctx.username;
        List<Map<String, Object>> filtered = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> item : all) {
            Object owner = item.get("owner");
            if (me != null && me.equals(owner)) filtered.add(item);
        }
        WebJson.sendOk(exchange, filtered);
    }

    public void startSocks(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String shellId = WebJson.str(body, "shellId", "");
        String listenHost = WebJson.str(body, "listenHost", "127.0.0.1").trim();
        int listenPort = WebJson.intVal(body, "listenPort", 1080);
        if (listenHost.isEmpty() || listenPort <= 0) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "listenHost and listenPort are required");
            return;
        }
        if (!requireBindPermission(exchange, listenHost)) return;
        if (!validPort(listenPort)) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "Invalid listenPort (1-65535)");
            return;
        }
        TunnelManager.TunnelEntry entry = tunnelManager.startSocks(
                shellId, listenHost, listenPort, AuthContext.usernameOr(exchange, "system"));
        AuditHelper.log(exchange, Db.getOneShell(shellId), "启动SOCKS5代理", listenHost + ":" + listenPort);
        WebJson.sendOk(exchange, entry.toMap());
    }

    public void startForward(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String shellId = WebJson.str(body, "shellId", "");
        String listenHost = WebJson.str(body, "listenHost", "127.0.0.1").trim();
        int listenPort = WebJson.intVal(body, "listenPort", 0);
        String targetHost = WebJson.str(body, "targetHost", "127.0.0.1").trim();
        int targetPort = WebJson.intVal(body, "targetPort", 0);
        if (listenHost.isEmpty() || targetHost.isEmpty() || !validPort(listenPort) || !validPort(targetPort)) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "valid listen/target host and port are required");
            return;
        }
        if (!requireBindPermission(exchange, listenHost)) return;
        TunnelManager.TunnelEntry entry = tunnelManager.startPortForward(
                shellId, listenHost, listenPort, targetHost, targetPort, AuthContext.usernameOr(exchange, "system"));
        AuditHelper.log(exchange, Db.getOneShell(shellId), "启动端口转发",
                listenHost + ":" + listenPort + " -> " + targetHost + ":" + targetPort);
        WebJson.sendOk(exchange, entry.toMap());
    }

    public void startReverse(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String shellId = WebJson.str(body, "shellId", "");
        String remoteHost = WebJson.str(body, "remoteHost", "0.0.0.0").trim();
        int remotePort = WebJson.intVal(body, "remotePort", 0);
        String targetHost = WebJson.str(body, "targetHost", "127.0.0.1").trim();
        int targetPort = WebJson.intVal(body, "targetPort", 0);
        if (remoteHost.isEmpty() || targetHost.isEmpty() || !validPort(remotePort) || !validPort(targetPort)) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "valid remote/target host and port are required");
            return;
        }
        TunnelManager.TunnelEntry entry = tunnelManager.startPortReverse(
                shellId, remoteHost, remotePort, targetHost, targetPort, AuthContext.usernameOr(exchange, "system"));
        AuditHelper.log(exchange, Db.getOneShell(shellId), "启动反向映射",
                remoteHost + ":" + remotePort + " -> " + targetHost + ":" + targetPort);
        WebJson.sendOk(exchange, entry.toMap());
    }

    public void startHttp(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String shellId = WebJson.str(body, "shellId", "");
        String listenHost = WebJson.str(body, "listenHost", "127.0.0.1").trim();
        int listenPort = WebJson.intVal(body, "listenPort", 8089);
        if (listenHost.isEmpty() || !validPort(listenPort)) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "valid listenHost and listenPort are required");
            return;
        }
        if (!requireBindPermission(exchange, listenHost)) return;
        TunnelManager.TunnelEntry entry = tunnelManager.startHttpProxy(
                shellId, listenHost, listenPort, AuthContext.usernameOr(exchange, "system"));
        AuditHelper.log(exchange, Db.getOneShell(shellId), "启动HTTP代理", listenHost + ":" + listenPort);
        WebJson.sendOk(exchange, entry.toMap());
    }

    public void stop(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        TunnelManager.TunnelEntry existing = tunnelManager.getTunnel(id);
        if (existing == null || !canManageTunnel(exchange, existing)) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Tunnel not found: " + id);
            return;
        }
        boolean stopped = tunnelManager.stopTunnel(id);
        AuditHelper.log(exchange, null, "停止隧道", id);
        WebJson.sendOk(exchange, Collections.singletonMap("stopped", stopped));
    }

    public void logs(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        TunnelManager.TunnelEntry entry = tunnelManager.getTunnel(id);
        if (entry == null || !canManageTunnel(exchange, entry)) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Tunnel not found: " + id);
            return;
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", id);
        m.put("logs", entry.readLogs());
        WebJson.sendOk(exchange, m);
    }
}
