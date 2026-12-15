package core.web.api;

import com.google.gson.JsonObject;
import core.Db;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.tunnel.TunnelManager;
import io.undertow.server.HttpServerExchange;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Proxy tunnel & port forwarding REST endpoints.
 */
public final class TunnelApi {

    private final TunnelManager tunnelManager;

    public TunnelApi(TunnelManager tunnelManager) {
        this.tunnelManager = tunnelManager;
    }

    public void list(HttpServerExchange exchange) {
        String shellId = WebJson.queryParam(exchange, "shellId");
        WebJson.sendOk(exchange, tunnelManager.listTunnels(shellId));
    }

    public void startSocks(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String shellId = WebJson.str(body, "shellId", "");
        String listenHost = WebJson.str(body, "listenHost", "127.0.0.1");
        int listenPort = WebJson.intVal(body, "listenPort", 1080);
        TunnelManager.TunnelEntry entry = tunnelManager.startSocks(
                shellId, listenHost, listenPort, AuthContext.usernameOr(exchange, "system"));
        AuditHelper.log(exchange, Db.getOneShell(shellId), "启动SOCKS5代理", listenHost + ":" + listenPort);
        WebJson.sendOk(exchange, entry.toMap());
    }

    public void startForward(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String shellId = WebJson.str(body, "shellId", "");
        String listenHost = WebJson.str(body, "listenHost", "127.0.0.1");
        int listenPort = WebJson.intVal(body, "listenPort", 0);
        String targetHost = WebJson.str(body, "targetHost", "127.0.0.1");
        int targetPort = WebJson.intVal(body, "targetPort", 0);
        if (listenPort <= 0 || targetPort <= 0) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "listenPort and targetPort are required");
            return;
        }
        TunnelManager.TunnelEntry entry = tunnelManager.startPortForward(
                shellId, listenHost, listenPort, targetHost, targetPort, AuthContext.usernameOr(exchange, "system"));
        AuditHelper.log(exchange, Db.getOneShell(shellId), "启动端口转发",
                listenHost + ":" + listenPort + " -> " + targetHost + ":" + targetPort);
        WebJson.sendOk(exchange, entry.toMap());
    }

    public void startReverse(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String shellId = WebJson.str(body, "shellId", "");
        String remoteHost = WebJson.str(body, "remoteHost", "0.0.0.0");
        int remotePort = WebJson.intVal(body, "remotePort", 0);
        String targetHost = WebJson.str(body, "targetHost", "127.0.0.1");
        int targetPort = WebJson.intVal(body, "targetPort", 0);
        if (remotePort <= 0 || targetPort <= 0) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "remotePort and targetPort are required");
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
        String listenHost = WebJson.str(body, "listenHost", "127.0.0.1");
        int listenPort = WebJson.intVal(body, "listenPort", 8089);
        TunnelManager.TunnelEntry entry = tunnelManager.startHttpProxy(
                shellId, listenHost, listenPort, AuthContext.usernameOr(exchange, "system"));
        AuditHelper.log(exchange, Db.getOneShell(shellId), "启动HTTP代理", listenHost + ":" + listenPort);
        WebJson.sendOk(exchange, entry.toMap());
    }

    public void stop(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        boolean stopped = tunnelManager.stopTunnel(id);
        AuditHelper.log(exchange, null, "停止隧道", id);
        WebJson.sendOk(exchange, Collections.singletonMap("stopped", stopped));
    }

    public void logs(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        TunnelManager.TunnelEntry entry = tunnelManager.getTunnel(id);
        if (entry == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Tunnel not found: " + id);
            return;
        }
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", id);
        m.put("logs", entry.readLogs());
        WebJson.sendOk(exchange, m);
    }
}
