package core.web;

import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import core.web.auth.AuthService;
import io.undertow.websockets.WebSocketConnectionCallback;
import io.undertow.websockets.core.AbstractReceiveListener;
import io.undertow.websockets.core.BufferedTextMessage;
import io.undertow.websockets.core.WebSocketChannel;
import io.undertow.websockets.core.WebSockets;
import io.undertow.websockets.spi.WebSocketHttpExchange;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Global WebSocket event hub (/ws/events) broadcasting real-time task progress and tunnel status.
 * Events carrying an "owner" are only delivered to that owner or admins.
 */
public final class EventsWsHandler implements WebSocketConnectionCallback {

    private static final class Client {
        final WebSocketChannel channel;
        final String username;
        final boolean admin;

        Client(WebSocketChannel channel, String username, boolean admin) {
            this.channel = channel;
            this.username = username;
            this.admin = admin;
        }
    }

    private final AuthService authService;
    private final Map<WebSocketChannel, Client> clients = new ConcurrentHashMap<WebSocketChannel, Client>();

    public EventsWsHandler(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public void onConnect(WebSocketHttpExchange exchange, WebSocketChannel channel) {
        String username = null;
        boolean admin = false;
        try {
            String token = extractToken(exchange);
            if (authService != null && token != null) {
                AuthContext ctx = authService.verifyToken(token, null);
                if (ctx != null) {
                    username = ctx.username;
                    admin = ctx.isAdmin();
                }
            }
        } catch (Throwable ignored) {
        }
        final Client client = new Client(channel, username, admin);
        clients.put(channel, client);
        channel.addCloseTask(ch -> clients.remove(ch));
        channel.getReceiveSetter().set(new AbstractReceiveListener() {
            @Override
            protected void onFullTextMessage(WebSocketChannel ch, BufferedTextMessage message) {
                String txt = message.getData();
                if ("ping".equalsIgnoreCase(txt)) {
                    WebSockets.sendText("{\"type\":\"pong\"}", ch, null);
                }
            }
        });
        channel.resumeReceives();
        sendTo(channel, "connected", Collections.singletonMap("ts", System.currentTimeMillis()));
    }

    private static String extractToken(WebSocketHttpExchange exchange) {
        try {
            String auth = exchange.getRequestHeader("Authorization");
            if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                String t = auth.substring(7).trim();
                if (!t.isEmpty()) return t;
            }
            String cookieHeader = exchange.getRequestHeader("Cookie");
            if (cookieHeader != null) {
                for (String part : cookieHeader.split(";")) {
                    int eq = part.indexOf('=');
                    if (eq > 0 && AuthMiddleware.COOKIE_NAME.equals(part.substring(0, eq).trim())) {
                        String v = part.substring(eq + 1).trim();
                        if (!v.isEmpty()) return v;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String ownerOf(Object payload) {
        if (payload instanceof Map) {
            Object o = ((Map<?, ?>) payload).get("owner");
            if (o != null) {
                String s = String.valueOf(o).trim();
                if (!s.isEmpty()) return s;
            }
        }
        return null;
    }

    public void broadcast(String eventType, Object payload) {
        if (clients.isEmpty()) return;
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("type", eventType);
        msg.put("ts", System.currentTimeMillis());
        msg.put("data", payload);
        String json = WebJson.GSON.toJson(msg);
        String owner = ownerOf(payload);
        for (Client c : clients.values()) {
            if (owner != null && !c.admin && (c.username == null || !owner.equals(c.username))) {
                continue;
            }
            if (c.channel.isOpen()) {
                WebSockets.sendText(json, c.channel, null);
            } else {
                clients.remove(c.channel);
            }
        }
    }

    private void sendTo(WebSocketChannel ch, String eventType, Object payload) {
        if (!ch.isOpen()) return;
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("type", eventType);
        msg.put("ts", System.currentTimeMillis());
        msg.put("data", payload);
        WebSockets.sendText(WebJson.GSON.toJson(msg), ch, null);
    }
}
