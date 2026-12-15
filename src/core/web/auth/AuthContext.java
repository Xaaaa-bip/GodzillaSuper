package core.web.auth;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;

/**
 * Authenticated principal attached to each Undertow exchange.
 */
public final class AuthContext {

    public static final AttachmentKey<AuthContext> ATTACHMENT_KEY = AttachmentKey.create(AuthContext.class);

    public final String username;
    public final String role;
    public final String clientIp;

    public AuthContext(String username, String role, String clientIp) {
        this.username = username;
        this.role = role;
        this.clientIp = clientIp;
    }

    public boolean isAdmin() {
        return "admin".equalsIgnoreCase(role);
    }

    public static AuthContext get(HttpServerExchange exchange) {
        return exchange == null ? null : exchange.getAttachment(ATTACHMENT_KEY);
    }

    public static String usernameOr(HttpServerExchange exchange, String fallback) {
        AuthContext ctx = get(exchange);
        return (ctx != null && ctx.username != null) ? ctx.username : fallback;
    }
}
