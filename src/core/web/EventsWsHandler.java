package core.web;

import io.undertow.websockets.WebSocketConnectionCallback;
import io.undertow.websockets.core.AbstractReceiveListener;
import io.undertow.websockets.core.BufferedTextMessage;
import io.undertow.websockets.core.WebSocketChannel;
import io.undertow.websockets.core.WebSockets;
import io.undertow.websockets.spi.WebSocketHttpExchange;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Global WebSocket event hub (/ws/events) broadcasting real-time task progress and tunnel status.
 */
public final class EventsWsHandler implements WebSocketConnectionCallback {

    private final Set<WebSocketChannel> channels = Collections.newSetFromMap(new ConcurrentHashMap<WebSocketChannel, Boolean>());

    @Override
    public void onConnect(WebSocketHttpExchange exchange, WebSocketChannel channel) {
        channels.add(channel);
        channel.addCloseTask(ch -> channels.remove(ch));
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

    public void broadcast(String eventType, Object payload) {
        if (channels.isEmpty()) return;
        Map<String, Object> msg = new LinkedHashMap<String, Object>();
        msg.put("type", eventType);
        msg.put("ts", System.currentTimeMillis());
        msg.put("data", payload);
        String json = WebJson.GSON.toJson(msg);
        for (WebSocketChannel ch : channels) {
            if (ch.isOpen()) {
                WebSockets.sendText(json, ch, null);
            } else {
                channels.remove(ch);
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
