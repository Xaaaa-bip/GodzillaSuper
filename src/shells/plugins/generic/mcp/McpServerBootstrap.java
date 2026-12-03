package shells.plugins.generic.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Single unified HTTP server bootstrap shared by BOTH GUI mode and Headless mode.
 * Owns:
 *  - HttpServer lifecycle & bounded HTTP ThreadPoolExecutor
 *  - Single global ScheduledExecutorService (SSE heartbeats, session/task/cache/pager TTL reapers)
 *  - Unified route & security/observability filter registration (/mcp, /sse, /message, /health, /config)
 * Eliminates code drift between GUI and Headless startup paths.
 */
public final class McpServerBootstrap {

    /**
     * Route delegate implemented by McpService for protocol & endpoint execution.
     */
    public interface RouteDelegate {
        String getAuthToken();
        void handleStreamable(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException;
        void handleLegacySse(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException;
        void handleLegacyMessage(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException;
        void handleHealth(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException;
        void handleConfig(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException;
    }

    private final McpConfig config;
    private final McpSecurityFilter securityFilter;
    private final McpObservability observability;
    private final McpSessionManager sessionManager;
    private final McpTaskManager taskManager;
    private final McpShellCache shellCache;
    private final McpOutputPager outputPager;

    private volatile HttpServer server;
    private volatile ThreadPoolExecutor httpExecutor;
    private volatile ScheduledExecutorService scheduler;
    private volatile boolean running = false;
    private volatile int boundPort = -1;

    public McpServerBootstrap(McpConfig config,
                              McpSecurityFilter securityFilter,
                              McpObservability observability,
                              McpSessionManager sessionManager,
                              McpTaskManager taskManager,
                              McpShellCache shellCache,
                              McpOutputPager outputPager) {
        this.config = config;
        this.securityFilter = securityFilter;
        this.observability = observability;
        this.sessionManager = sessionManager;
        this.taskManager = taskManager;
        this.shellCache = shellCache;
        this.outputPager = outputPager;
    }

    public synchronized void start(final RouteDelegate delegate) throws IOException {
        if (running) return;
        String token = delegate.getAuthToken();
        if (token == null || token.trim().isEmpty()) {
            throw new IllegalStateException("Cannot start MCP server without a non-empty Bearer token");
        }

        InetSocketAddress addr = new InetSocketAddress(InetAddress.getByName(config.getBindHost()), config.getPort());
        HttpServer srv = HttpServer.create(addr, 0);
        this.boundPort = srv.getAddress().getPort();
        if (config.getPort() == 0) {
            config.setPort(this.boundPort);
        }

        final AtomicInteger httpSeq = new AtomicInteger(1);
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                Math.max(2, config.getHttpCoreThreads()),
                Math.max(4, config.getHttpMaxThreads()),
                60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(Math.max(16, config.getHttpQueueCapacity())),
                new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "gsl5-mcp-http-" + httpSeq.getAndIncrement());
                        t.setDaemon(true);
                        return t;
                    }
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
        exec.allowCoreThreadTimeOut(true);
        srv.setExecutor(exec);

        // Unified route + filter registration for BOTH GUI and Headless modes
        srv.createContext("/mcp", wrap("/mcp", "POST, GET, DELETE, OPTIONS", delegate, new CheckedHandler() {
            @Override
            public void handle(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
                delegate.handleStreamable(ex, audit);
            }
        }));
        srv.createContext("/sse", wrap("/sse", "GET, OPTIONS", delegate, new CheckedHandler() {
            @Override
            public void handle(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
                delegate.handleLegacySse(ex, audit);
            }
        }));
        srv.createContext("/message", wrap("/message", "POST, OPTIONS", delegate, new CheckedHandler() {
            @Override
            public void handle(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
                delegate.handleLegacyMessage(ex, audit);
            }
        }));
        srv.createContext("/health", wrap("/health", "GET, OPTIONS", delegate, new CheckedHandler() {
            @Override
            public void handle(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
                delegate.handleHealth(ex, audit);
            }
        }));
        srv.createContext("/config", wrap("/config", "GET, POST, OPTIONS", delegate, new CheckedHandler() {
            @Override
            public void handle(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
                delegate.handleConfig(ex, audit);
            }
        }));

        // Single global ScheduledExecutorService replacing all per-connection blocking sleep threads
        ScheduledExecutorService sched = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "gsl5-mcp-scheduler");
                t.setDaemon(true);
                return t;
            }
        });
        long hbMs = Math.max(1000L, config.getSseHeartbeatIntervalMs());
        sched.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                try {
                    sessionManager.heartbeatAndCleanup();
                } catch (Throwable ignored) {}
            }
        }, hbMs, hbMs, TimeUnit.MILLISECONDS);

        long progMs = Math.max(1000L, config.getProgressIntervalMs());
        sched.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                try {
                    taskManager.tickProgressAndCleanup();
                } catch (Throwable ignored) {}
            }
        }, progMs, progMs, TimeUnit.MILLISECONDS);

        sched.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                try {
                    shellCache.cleanupExpired();
                    outputPager.cleanupExpired();
                } catch (Throwable ignored) {}
            }
        }, 30_000L, 30_000L, TimeUnit.MILLISECONDS);

        this.server = srv;
        this.httpExecutor = exec;
        this.scheduler = sched;
        srv.start();
        this.running = true;
    }

    public synchronized void stop() {
        if (!running && server == null) return;
        running = false;
        try {
            sessionManager.closeAll();
        } catch (Throwable ignored) {}
        if (scheduler != null) {
            try { scheduler.shutdownNow(); } catch (Throwable ignored) {}
            scheduler = null;
        }
        if (server != null) {
            try { server.stop(0); } catch (Throwable ignored) {}
            server = null;
        }
        if (httpExecutor != null) {
            try { httpExecutor.shutdownNow(); } catch (Throwable ignored) {}
            httpExecutor = null;
        }
        try { taskManager.shutdown(); } catch (Throwable ignored) {}
        try { shellCache.clearAll(); } catch (Throwable ignored) {}
        try { outputPager.clear(); } catch (Throwable ignored) {}
    }

    public boolean isRunning() { return running; }
    public int getBoundPort() { return boundPort > 0 ? boundPort : config.getPort(); }
    public McpConfig getConfig() { return config; }

    public Map<String, Object> collectMetrics() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("uptimeMs", observability.getUptimeMs());
        m.put("activeSessions", sessionManager.getActiveSessionCount());
        m.put("activeSseStreams", sessionManager.getActiveSseStreamCount());
        m.put("maxSseStreams", sessionManager.getMaxSseSessions());

        ThreadPoolExecutor he = this.httpExecutor;
        m.put("httpPoolActive", he != null ? he.getActiveCount() : 0);
        m.put("httpPoolSize", he != null ? he.getPoolSize() : 0);
        m.put("httpQueueDepth", he != null ? he.getQueue().size() : 0);

        m.put("toolPoolActive", taskManager.getToolPoolActiveCount());
        m.put("toolPoolSize", taskManager.getToolPoolSize());
        m.put("toolQueueDepth", taskManager.getToolQueueDepth());
        m.put("taskPoolActive", taskManager.getTaskPoolActiveCount());
        m.put("taskQueueDepth", taskManager.getTaskQueueDepth());

        m.put("inFlightRequests", taskManager.getInFlightCount());
        m.put("activeTasks", taskManager.getActiveTaskCount());
        m.put("totalCachedTasks", taskManager.getTotalCachedTasks());
        m.put("cachedShells", shellCache.size());
        m.put("cachedPages", outputPager.size());

        m.put("totalRequests", observability.getTotalRequests());
        m.put("totalErrors", observability.getTotalErrors());
        m.put("totalTimeouts", observability.getTotalTimeouts());
        m.put("totalCancelled", observability.getTotalCancelled());
        return m;
    }

    private interface CheckedHandler {
        void handle(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException;
    }

    private HttpHandler wrap(final String routePath, final String allowedMethods,
                             final RouteDelegate delegate, final CheckedHandler target) {
        return new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                String remote = ex.getRemoteAddress() != null ? ex.getRemoteAddress().toString() : "";
                McpObservability.RequestAudit audit = observability.beginRequest(
                        ex.getRequestMethod(), routePath, remote);
                ex.getResponseHeaders().set("X-Request-Id", audit.requestId);
                try {
                    // 1. Host & Origin validation (always runs, including OPTIONS)
                    McpSecurityFilter.CheckResult hostOrigin = securityFilter.validateHostAndOrigin(ex);
                    if (!hostOrigin.allowed) {
                        audit.httpStatus = hostOrigin.status;
                        audit.ok = false;
                        audit.errorCode = hostOrigin.errorCode;
                        sendErrorJson(ex, audit, hostOrigin.status, hostOrigin.errorCode, hostOrigin.message);
                        return;
                    }
                    McpSecurityFilter.applySafeCorsHeaders(ex, hostOrigin.validatedOrigin, allowedMethods);

                    if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
                        audit.httpStatus = 204;
                        ex.sendResponseHeaders(204, -1);
                        ex.close();
                        return;
                    }

                    // 2. Strict Authorization: Bearer <token> check (NO ?token=, NO empty-token bypass)
                    McpSecurityFilter.CheckResult auth = securityFilter.validateAuth(ex, delegate.getAuthToken());
                    if (!auth.allowed) {
                        audit.httpStatus = auth.status;
                        audit.ok = false;
                        audit.errorCode = auth.errorCode;
                        ex.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"gsl5-mcp\"");
                        sendErrorJson(ex, audit, auth.status, auth.errorCode, auth.message);
                        return;
                    }

                    // 3. Execute route
                    target.handle(ex, audit);
                } catch (McpSecurityFilter.PayloadTooLargeException ptle) {
                    audit.httpStatus = 413;
                    audit.ok = false;
                    audit.errorCode = "PAYLOAD_TOO_LARGE";
                    sendErrorJson(ex, audit, 413, "PAYLOAD_TOO_LARGE", ptle.getMessage());
                } catch (Throwable t) {
                    audit.httpStatus = 500;
                    audit.ok = false;
                    audit.errorCode = "INTERNAL_ERROR";
                    try {
                        sendErrorJson(ex, audit, 500, "INTERNAL_ERROR",
                                t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                    } catch (Throwable ignored) {}
                } finally {
                    observability.finishRequest(audit);
                }
            }
        };
    }

    public static void sendJson(HttpExchange ex, McpObservability.RequestAudit audit, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (audit != null) {
            audit.httpStatus = status;
            audit.responseBytes = bytes.length;
        }
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    public static void sendEmpty(HttpExchange ex, McpObservability.RequestAudit audit, int status) throws IOException {
        if (audit != null) {
            audit.httpStatus = status;
            audit.responseBytes = 0;
        }
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    public static void sendErrorJson(HttpExchange ex, McpObservability.RequestAudit audit,
                                     int status, String errorCode, String message) throws IOException {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("error", errorCode);
        body.put("message", message);
        if (audit != null) body.put("requestId", audit.requestId);
        sendJson(ex, audit, status, McpJsonUtil.toJson(body));
    }
}
