package core.web.auth;

import core.web.WebConfig;
import core.web.WebJson;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.Cookie;
import io.undertow.server.handlers.CookieImpl;
import io.undertow.util.HeaderMap;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import io.undertow.util.Methods;

/**
 * Global security headers, CORS, HttpOnly cookie/Bearer JWT validation, and dispatcher.
 */
public final class AuthMiddleware implements HttpHandler {

    public static final String COOKIE_NAME = "gsl5_token";

    private static final HttpString X_CONTENT_TYPE_OPTIONS = HttpString.tryFromString("X-Content-Type-Options");
    private static final HttpString X_FRAME_OPTIONS = HttpString.tryFromString("X-Frame-Options");
    private static final HttpString REFERRER_POLICY = HttpString.tryFromString("Referrer-Policy");
    private static final HttpString ACCESS_CONTROL_ALLOW_ORIGIN = HttpString.tryFromString("Access-Control-Allow-Origin");
    private static final HttpString ACCESS_CONTROL_ALLOW_CREDENTIALS = HttpString.tryFromString("Access-Control-Allow-Credentials");
    private static final HttpString ACCESS_CONTROL_ALLOW_METHODS = HttpString.tryFromString("Access-Control-Allow-Methods");
    private static final HttpString ACCESS_CONTROL_ALLOW_HEADERS = HttpString.tryFromString("Access-Control-Allow-Headers");

    private final WebConfig config;
    private final AuthService authService;
    private final HttpHandler next;

    public AuthMiddleware(WebConfig config, AuthService authService, HttpHandler next) {
        this.config = config;
        this.authService = authService;
        this.next = next;
    }

    @Override
    public void handleRequest(HttpServerExchange exchange) throws Exception {
        applySecurityHeaders(exchange);

        if (Methods.OPTIONS.equals(exchange.getRequestMethod())) {
            exchange.setStatusCode(204);
            exchange.endExchange();
            return;
        }

        String path = exchange.getRequestPath();
        if (isPublicPath(path)) {
            next.handleRequest(exchange);
            return;
        }

        String token = extractToken(exchange);
        AuthContext ctx = authService.verifyToken(token, WebJson.getClientIp(exchange, config.trustProxy));
        if (ctx == null) {
            if (path.startsWith("/api/") || path.startsWith("/ws/")) {
                WebJson.sendError(exchange, 401, "UNAUTHORIZED", "Authentication required");
                return;
            }
            // Static SPA shell handles client-side login view
            next.handleRequest(exchange);
            return;
        }

        exchange.putAttachment(AuthContext.ATTACHMENT_KEY, ctx);
        next.handleRequest(exchange);
    }

    private void applySecurityHeaders(HttpServerExchange exchange) {
        HeaderMap headers = exchange.getResponseHeaders();
        headers.put(X_CONTENT_TYPE_OPTIONS, "nosniff");
        String reqPath = exchange.getRequestPath();
        boolean frameable = reqPath != null
                && (reqPath.startsWith("/custom-page/") || reqPath.startsWith("/builtin-login/"));
        headers.put(X_FRAME_OPTIONS, frameable ? "SAMEORIGIN" : "DENY");
        headers.put(REFERRER_POLICY, "no-referrer");

        String path = exchange.getRequestPath();
        if (path != null && path.startsWith("/api/")) {
            headers.put(Headers.CACHE_CONTROL, "no-store");
        }
        if (config.corsOrigin != null && !config.corsOrigin.isEmpty()) {
            headers.put(ACCESS_CONTROL_ALLOW_ORIGIN, config.corsOrigin);
            headers.put(ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
            headers.put(ACCESS_CONTROL_ALLOW_METHODS, "GET,POST,PUT,DELETE,OPTIONS");
            headers.put(ACCESS_CONTROL_ALLOW_HEADERS, "Content-Type,Authorization");
        }
    }

    private boolean isPublicPath(String path) {
        if (path == null) return true;
        if ("/api/auth/login".equals(path) || "/api/auth/logout".equals(path)
                || "/api/auth/policy".equals(path) || "/api/health".equals(path)) {
            return true;
        }
        return !path.startsWith("/api/") && !path.startsWith("/ws/");
    }

    public String extractToken(HttpServerExchange exchange) {
        Cookie cookie = exchange.getRequestCookie(COOKIE_NAME);
        if (cookie != null && cookie.getValue() != null && !cookie.getValue().isEmpty()) {
            return cookie.getValue();
        }
        String auth = exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION);
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        return null;
    }

    public static void setAuthCookie(HttpServerExchange exchange, WebConfig config, String token) {
        CookieImpl cookie = new CookieImpl(COOKIE_NAME, token);
        cookie.setPath("/");
        cookie.setHttpOnly(true);
        cookie.setSameSiteMode("Lax");
        cookie.setMaxAge(Math.max(300, config.sessionTtlMinutes * 60));
        if (config.cookieSecure) {
            cookie.setSecure(true);
        }
        exchange.setResponseCookie(cookie);
    }

    public static void clearAuthCookie(HttpServerExchange exchange) {
        CookieImpl cookie = new CookieImpl(COOKIE_NAME, "");
        cookie.setPath("/");
        cookie.setHttpOnly(true);
        cookie.setSameSiteMode("Lax");
        cookie.setMaxAge(0);
        exchange.setResponseCookie(cookie);
    }

    public static boolean requireAdmin(HttpServerExchange exchange) {
        AuthContext ctx = AuthContext.get(exchange);
        if (ctx == null || !ctx.isAdmin()) {
            WebJson.sendError(exchange, 403, "FORBIDDEN", "Administrator role required");
            return false;
        }
        return true;
    }
}
