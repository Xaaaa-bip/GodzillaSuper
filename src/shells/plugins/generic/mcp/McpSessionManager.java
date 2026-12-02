package shells.plugins.generic.mcp;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified MCP session & non-blocking SSE stream manager.
 * Supports:
 *  - Modern Streamable HTTP sessions (/mcp + Mcp-Session-Id)
 *  - Backward-compatible legacy SSE sessions (/sse + /message?sessionId=...)
 *  - Eliminates thread-per-connection blocking sleep: a single global ScheduledExecutorService
 *    invokes heartbeatAndCleanup() to send SSE pings, prune dead streams, and expire idle sessions.
 *  - Strict sessionId validation (NO single-session fallback!).
 *  - Enforces maxSseSessions concurrency cap.
 */
public final class McpSessionManager {

    public static final class McpSession {
        public final String sessionId;
        public final boolean legacySse;
        public final long createdAt;
        public volatile long lastActivityAt;
        public volatile boolean initialized;
        public volatile String protocolVersion;
        public volatile boolean closed;
        final Object writeLock = new Object();
        volatile HttpExchange sseExchange;

        McpSession(String sessionId, boolean legacySse, String protocolVersion) {
            this.sessionId = sessionId;
            this.legacySse = legacySse;
            this.protocolVersion = protocolVersion;
            this.createdAt = System.currentTimeMillis();
            this.lastActivityAt = this.createdAt;
        }

        public void touch() {
            this.lastActivityAt = System.currentTimeMillis();
        }

        public boolean hasSseStream() {
            return !closed && sseExchange != null;
        }
    }

    private final McpConfig config;
    private final ConcurrentHashMap<String, McpSession> sessions = new ConcurrentHashMap<String, McpSession>();
    private final AtomicInteger activeSseStreams = new AtomicInteger(0);

    public McpSessionManager(McpConfig config) {
        this.config = config;
    }

    /**
     * Create a new Streamable HTTP session (POST /mcp initialize).
     */
    public McpSession createStreamableSession(String protocolVersion) {
        String id = UUID.randomUUID().toString();
        McpSession session = new McpSession(id, false, protocolVersion);
        sessions.put(id, session);
        return session;
    }

    /**
     * Open a legacy /sse session with relative endpoint path (/message?sessionId=...).
     * Returns null if maxSseSessions capacity is reached (caller should send 503).
     * Does NOT block the calling thread!
     */
    public McpSession openLegacySseSession(HttpExchange ex) throws IOException {
        if (!tryReserveSseSlot()) {
            return null;
        }
        String sessionId = UUID.randomUUID().toString();
        McpSession session = new McpSession(sessionId, true, "2024-11-05");
        session.sseExchange = ex;
        sessions.put(sessionId, session);
        try {
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-cache, no-transform");
            ex.getResponseHeaders().set("Connection", "keep-alive");
            ex.getResponseHeaders().set("X-Accel-Buffering", "no");
            ex.sendResponseHeaders(200, 0);
            // Relative endpoint path: proxy-safe, no hardcoded http://host:port
            String endpoint = "/message?sessionId=" + sessionId;
            writeRawSse(session, "event: endpoint\ndata: " + endpoint + "\n\n");
            return session;
        } catch (IOException e) {
            removeAndCloseSession(session);
            throw e;
        }
    }

    /**
     * Attach a server-to-client SSE stream to an existing Streamable HTTP session (GET /mcp).
     * Returns:
     *  - 200 on success (stream left open without blocking handler thread)
     *  - 404 if sessionId unknown/closed
     *  - 503 if maxSseSessions capacity reached
     */
    public int attachStreamableSse(String sessionId, HttpExchange ex) throws IOException {
        McpSession session = getSession(sessionId);
        if (session == null) return 404;

        synchronized (session.writeLock) {
            if (session.closed) return 404;
            HttpExchange old = session.sseExchange;
            if (old == null) {
                if (!tryReserveSseSlot()) {
                    return 503;
                }
            } else {
                closeExchangeQuietly(old);
                session.sseExchange = null;
            }
            session.sseExchange = ex;
            session.touch();
            try {
                ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
                ex.getResponseHeaders().set("Cache-Control", "no-cache, no-transform");
                ex.getResponseHeaders().set("Connection", "keep-alive");
                ex.getResponseHeaders().set("X-Accel-Buffering", "no");
                ex.getResponseHeaders().set("Mcp-Session-Id", session.sessionId);
                ex.sendResponseHeaders(200, 0);
                writeRawSseLocked(ex, ": connected\n\n");
                return 200;
            } catch (IOException e) {
                detachSseLocked(session);
                throw e;
            }
        }
    }

    public McpSession getSession(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return null;
        McpSession s = sessions.get(sessionId.trim());
        if (s == null || s.closed) return null;
        return s;
    }

    public McpSession getLegacySseSession(String sessionId) {
        McpSession s = getSession(sessionId);
        if (s == null || !s.legacySse || !s.hasSseStream()) return null;
        return s;
    }

    public boolean markInitialized(String sessionId) {
        McpSession s = getSession(sessionId);
        if (s == null) return false;
        s.initialized = true;
        s.touch();
        return true;
    }

    /**
     * Push a JSON-RPC message over the exact session's SSE stream.
     * Strict: NO fallback to another session when sessionId is missing or unknown!
     */
    public boolean pushMessage(String sessionId, String jsonPayload) {
        if (sessionId == null || sessionId.trim().isEmpty() || jsonPayload == null) {
            return false;
        }
        McpSession session = getSession(sessionId);
        if (session == null) return false;
        return writeEvent(session, "message", jsonPayload);
    }

    /**
     * Send an MCP notifications/progress event to a session if it has an active SSE stream.
     */
    public boolean pushProgressNotification(String sessionId, Object progressToken, double progress,
                                            Double total, String message) {
        if (sessionId == null || progressToken == null) return false;
        McpSession session = getSession(sessionId);
        if (session == null || !session.hasSseStream()) return false;

        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("progressToken", progressToken);
        params.put("progress", progress);
        if (total != null) params.put("total", total);
        if (message != null && !message.isEmpty()) params.put("message", message);

        Map<String, Object> notif = new LinkedHashMap<String, Object>();
        notif.put("jsonrpc", "2.0");
        notif.put("method", "notifications/progress");
        notif.put("params", params);
        return writeEvent(session, "message", McpJsonUtil.toJson(notif));
    }

    private boolean writeEvent(McpSession session, String eventName, String data) {
        String frame = "event: " + eventName + "\ndata: " + data + "\n\n";
        try {
            writeRawSse(session, frame);
            session.touch();
            return true;
        } catch (IOException e) {
            handleBrokenStream(session);
            return false;
        }
    }

    private void writeRawSse(McpSession session, String frame) throws IOException {
        synchronized (session.writeLock) {
            if (session.closed || session.sseExchange == null) {
                throw new IOException("SSE stream closed");
            }
            writeRawSseLocked(session.sseExchange, frame);
        }
    }

    private static void writeRawSseLocked(HttpExchange ex, String frame) throws IOException {
        OutputStream os = ex.getResponseBody();
        os.write(frame.getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    private void handleBrokenStream(McpSession session) {
        if (session.legacySse) {
            removeAndCloseSession(session);
        } else {
            synchronized (session.writeLock) {
                detachSseLocked(session);
            }
        }
    }

    /**
     * Called periodically by the single shared ScheduledExecutorService.
     * Sends `: ping\n\n` heartbeats to all live SSE streams, drops dead connections,
     * and expires idle Streamable HTTP sessions.
     */
    public void heartbeatAndCleanup() {
        long now = System.currentTimeMillis();
        long idleTtl = config.getSessionIdleTtlMs();
        List<McpSession> snapshot = new ArrayList<McpSession>(sessions.values());
        for (McpSession session : snapshot) {
            if (session.closed) {
                sessions.remove(session.sessionId, session);
                continue;
            }
            if (session.sseExchange != null) {
                try {
                    writeRawSse(session, ": ping\n\n");
                } catch (Throwable t) {
                    handleBrokenStream(session);
                }
            } else if (!session.legacySse && (now - session.lastActivityAt > idleTtl)) {
                removeAndCloseSession(session);
            }
        }
    }

    public boolean closeSession(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return false;
        McpSession session = sessions.get(sessionId.trim());
        if (session == null) return false;
        removeAndCloseSession(session);
        return true;
    }

    private void removeAndCloseSession(McpSession session) {
        if (session == null) return;
        sessions.remove(session.sessionId, session);
        synchronized (session.writeLock) {
            session.closed = true;
            detachSseLocked(session);
        }
    }

    private void detachSseLocked(McpSession session) {
        HttpExchange ex = session.sseExchange;
        if (ex != null) {
            session.sseExchange = null;
            activeSseStreams.updateAndGet(v -> v > 0 ? v - 1 : 0);
            closeExchangeQuietly(ex);
        }
    }

    private boolean tryReserveSseSlot() {
        int max = Math.max(1, config.getMaxSseSessions());
        while (true) {
            int cur = activeSseStreams.get();
            if (cur >= max) return false;
            if (activeSseStreams.compareAndSet(cur, cur + 1)) return true;
        }
    }

    public void closeAll() {
        List<McpSession> snapshot = new ArrayList<McpSession>(sessions.values());
        for (McpSession session : snapshot) {
            removeAndCloseSession(session);
        }
        sessions.clear();
        activeSseStreams.set(0);
    }

    public int getActiveSessionCount() { return sessions.size(); }
    public int getActiveSseStreamCount() { return activeSseStreams.get(); }
    public int getMaxSseSessions() { return config.getMaxSseSessions(); }

    private static void closeExchangeQuietly(HttpExchange ex) {
        if (ex == null) return;
        try { ex.getResponseBody().close(); } catch (Throwable ignored) {}
        try { ex.close(); } catch (Throwable ignored) {}
    }
}
