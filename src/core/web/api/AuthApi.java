package core.web.api;

import com.google.gson.JsonObject;
import core.web.AuditHelper;
import core.web.WebConfig;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import core.web.auth.AuthService;
import io.undertow.server.HttpServerExchange;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Authentication REST endpoints: login, logout, current user, password change.
 */
public final class AuthApi {

    private final WebConfig config;
    private final AuthService authService;

    public AuthApi(WebConfig config, AuthService authService) {
        this.config = config;
        this.authService = authService;
    }

    private static final int MAX_LOGIN_BODY_BYTES = 4096;

    public void login(HttpServerExchange exchange) throws Exception {
        if (exchange.getRequestContentLength() > MAX_LOGIN_BODY_BYTES) {
            WebJson.sendError(exchange, 413, "PAYLOAD_TOO_LARGE", "Login request body exceeds 4KB limit");
            return;
        }
        JsonObject body = WebJson.readJsonBody(exchange, MAX_LOGIN_BODY_BYTES);
        String username = WebJson.str(body, "username", "");
        String password = WebJson.str(body, "password", "");
        String ip = WebJson.getClientIp(exchange, config.trustProxy);

        AuthService.AuthResult res = authService.login(username, password, ip);
        if (res.rateLimited) {
            exchange.getResponseHeaders().put(io.undertow.util.HttpString.tryFromString("Retry-After"),
                    String.valueOf(res.retryAfterSeconds));
            Map<String, Object> extra = new LinkedHashMap<String, Object>();
            extra.put("retryAfterSeconds", res.retryAfterSeconds);
            extra.put("remainingAttempts", 0);
            extra.put("maxAttempts", res.maxAttempts);
            WebJson.sendError(exchange, 429, "RATE_LIMITED", res.error, extra);
            return;
        }
        if (!res.success) {
            Map<String, Object> extra = new LinkedHashMap<String, Object>();
            extra.put("remainingAttempts", res.remainingAttempts);
            extra.put("maxAttempts", res.maxAttempts);
            WebJson.sendError(exchange, 401, "INVALID_CREDENTIALS", res.error, extra);
            return;
        }

        AuthMiddleware.setAuthCookie(exchange, config, res.token);
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("username", res.username);
        data.put("role", res.role);
        data.put("token", res.token);
        core.service.DbManagementService.logWebOperation(res.username, "", "登录", "ip=" + ip);
        WebJson.sendOk(exchange, data);
    }

    public void policy(HttpServerExchange exchange) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("maxFailures", authService.getEffectiveMaxFailures());
        out.put("windowSeconds", authService.getEffectiveWindowSeconds());
        out.put("lockSeconds", authService.getEffectiveLockSeconds());
        out.put("loginStyle", core.web.PageThemeService.getActiveLoginStyle());
        out.put("customPage", core.web.PageThemeService.getActiveCustomPage());
        WebJson.sendOk(exchange, out);
    }

    public void unlock(HttpServerExchange exchange) {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        authService.clearLoginAttempts();
        AuditHelper.log(exchange, null, "重置登录锁定", "清空失败重试计数与IP锁定");
        WebJson.sendOk(exchange, java.util.Collections.singletonMap("unlocked", true));
    }

    public void logout(HttpServerExchange exchange) {
        AuthMiddleware.clearAuthCookie(exchange);
        WebJson.sendOk(exchange, java.util.Collections.singletonMap("loggedOut", true));
    }

    public void me(HttpServerExchange exchange) {
        AuthContext ctx = AuthContext.get(exchange);
        if (ctx == null) {
            WebJson.sendError(exchange, 401, "UNAUTHORIZED", "Not authenticated");
            return;
        }
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("username", ctx.username);
        data.put("role", ctx.role);
        data.put("ip", ctx.clientIp);
        WebJson.sendOk(exchange, data);
    }

    public void changePassword(HttpServerExchange exchange) throws Exception {
        AuthContext ctx = AuthContext.get(exchange);
        if (ctx == null) {
            WebJson.sendError(exchange, 401, "UNAUTHORIZED", "Not authenticated");
            return;
        }
        JsonObject body = WebJson.readJsonBody(exchange);
        String oldPassword = WebJson.str(body, "oldPassword", "");
        String newPassword = WebJson.str(body, "newPassword", "");
        if (newPassword.length() < 6) {
            WebJson.sendError(exchange, 400, "WEAK_PASSWORD", "New password must be at least 6 characters");
            return;
        }
        if (!authService.verifyUserPassword(ctx.username, oldPassword)) {
            WebJson.sendError(exchange, 400, "INVALID_PASSWORD", "Current password is incorrect");
            return;
        }
        boolean ok = authService.changePassword(ctx.username, newPassword);
        if (!ok) {
            WebJson.sendError(exchange, 500, "DB_ERROR", "Failed to update password");
            return;
        }
        AuditHelper.log(exchange, null, "修改密码", ctx.username);
        WebJson.sendOk(exchange, java.util.Collections.singletonMap("updated", true));
    }
}
