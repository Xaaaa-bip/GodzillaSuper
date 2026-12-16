package core.web;

import core.Db;
import core.OperationAuditLog;
import core.web.api.AuditSettingsApi;
import core.web.api.AuthApi;
import core.web.api.CmdApi;
import core.web.api.DbApi;
import core.web.api.FileApi;
import core.web.api.McpApi;
import core.web.api.PageThemeApi;
import core.web.api.PluginApi;
import core.web.api.ShellApi;
import core.web.api.TerminalWsHandler;
import core.web.api.TunnelApi;
import core.web.auth.AuthMiddleware;
import core.web.auth.AuthService;
import core.web.harness.HarnessApi;
import core.web.harness.HarnessEngine;
import core.web.plugin.WebPluginRegistry;
import core.web.session.AsyncTaskManager;
import core.web.session.ShellSessionManager;
import core.web.tunnel.TunnelManager;
import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.RoutingHandler;
import io.undertow.server.handlers.BlockingHandler;
import io.undertow.server.handlers.resource.ClassPathResourceManager;
import io.undertow.server.handlers.resource.PathResourceManager;
import io.undertow.server.handlers.resource.Resource;
import io.undertow.server.handlers.resource.ResourceHandler;
import io.undertow.server.handlers.resource.ResourceManager;
import io.undertow.util.Headers;
import java.io.File;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import util.Log;

/**
 * Embedded Undertow HTTP + WebSocket server bootstrap for GSL5 headless Web mode.
 */
public final class WebServerBootstrap {

    private static volatile Undertow server;

    private WebServerBootstrap() {
    }

    public static void startHeadless(Integer cliPort, String cliHost) {
        String bindLabel = "<uninitialized>";
        try {
            WebConfig config = WebConfig.load(cliPort, cliHost);
            bindLabel = config.host + ":" + config.port;
            config.applyDatabaseSelection();
            OperationAuditLog.bindSessionForPersistence("web-session");

            AuthService authService = new AuthService(config);
            ShellSessionManager sessionManager = new ShellSessionManager(config.shellIdleTtlMinutes);
            AsyncTaskManager taskManager = new AsyncTaskManager();
            EventsWsHandler eventsWs = new EventsWsHandler(authService);
            taskManager.setEventSink(eventsWs::broadcast);

            TunnelManager tunnelManager = new TunnelManager(sessionManager, taskManager);
            WebPluginRegistry pluginRegistry = new WebPluginRegistry();

            AuthApi authApi = new AuthApi(config, authService);
            ShellApi shellApi = new ShellApi(sessionManager, taskManager);
            CmdApi cmdApi = new CmdApi(sessionManager, taskManager);
            FileApi fileApi = new FileApi(sessionManager, taskManager, config);
            DbApi dbApi = new DbApi(sessionManager);
            TunnelApi tunnelApi = new TunnelApi(tunnelManager);
            PluginApi pluginApi = new PluginApi(sessionManager, taskManager, pluginRegistry);
            PageThemeApi pageThemeApi = new PageThemeApi(config);
            McpApi mcpApi = new McpApi();
            AuditSettingsApi auditSettingsApi = new AuditSettingsApi(authService, taskManager, sessionManager);
            TerminalWsHandler terminalWs = new TerminalWsHandler(sessionManager);
            HarnessEngine harnessEngine = new HarnessEngine(sessionManager, pluginRegistry, tunnelManager);
            HarnessApi harnessApi = new HarnessApi(harnessEngine);

            RoutingHandler router = Handlers.routing();
            router.get("/api/health", ex -> {
                Map<String, Object> h = new LinkedHashMap<String, Object>();
                h.put("status", "ok");
                WebJson.sendOk(ex, h);
            });

            // Auth
            router.get("/api/auth/policy", wrap(authApi::policy));
            router.post("/api/auth/login", wrap(authApi::login));
            router.post("/api/auth/logout", wrap(authApi::logout));
            router.post("/api/auth/unlock", wrap(authApi::unlock));
            router.get("/api/auth/me", wrap(authApi::me));
            router.put("/api/auth/password", wrap(authApi::changePassword));

            // Capabilities & WebShell Generator
            router.get("/api/meta/capabilities", wrap(shellApi::capabilities));
            router.post("/api/webshell/generate", wrap(shellApi::generateWebshell));

            // Shells & Groups
            router.get("/api/shells", wrap(shellApi::list));
            router.post("/api/shells", wrap(shellApi::create));
            router.get("/api/shells/export", wrap(shellApi::exportShells));
            router.post("/api/shells/import", wrap(shellApi::importShells));
            router.post("/api/shells/share-links", wrap(shellApi::shareLinks));
            router.post("/api/shells/import-links", wrap(shellApi::importLinks));
            router.post("/api/shells/test-raw", wrap(shellApi::testRaw));
            router.post("/api/shells/batch-test", wrap(shellApi::batchTest));
            router.get("/api/shells/{id}", wrap(shellApi::getOne));
            router.put("/api/shells/{id}", wrap(shellApi::update));
            router.delete("/api/shells/{id}", wrap(shellApi::delete));
            router.post("/api/shells/{id}/test", wrap(shellApi::testOne));
            router.post("/api/shells/{id}/close", wrap(shellApi::closeSession));
            router.get("/api/shells/{id}/note", wrap(shellApi::getNote));
            router.put("/api/shells/{id}/note", wrap(shellApi::updateNote));

            router.get("/api/groups", wrap(shellApi::listGroups));
            router.post("/api/groups", wrap(shellApi::addGroup));
            router.put("/api/groups/rename", wrap(shellApi::renameGroup));
            router.delete("/api/groups", wrap(shellApi::deleteGroup));

            // Command, Info & Netstat
            router.post("/api/shells/{id}/cmd", wrap(cmdApi::exec));
            router.get("/api/shells/{id}/info", wrap(cmdApi::info));
            router.get("/api/shells/{id}/netstat", wrap(cmdApi::netstat));

            // File Manager
            router.get("/api/shells/{id}/files/roots", wrap(fileApi::roots));
            router.get("/api/shells/{id}/files", wrap(fileApi::list));
            router.get("/api/shells/{id}/files/read", wrap(fileApi::readText));
            router.post("/api/shells/{id}/files/write", wrap(fileApi::writeText));
            router.get("/api/shells/{id}/files/download", wrap(fileApi::downloadStream));
            router.post("/api/shells/{id}/files/upload", wrap(fileApi::uploadMultipart));
            router.post("/api/shells/{id}/files/mkdir", wrap(fileApi::mkdir));
            router.post("/api/shells/{id}/files/new-file", wrap(fileApi::newFile));
            router.post("/api/shells/{id}/files/copy", wrap(fileApi::copy));
            router.post("/api/shells/{id}/files/move", wrap(fileApi::move));
            router.post("/api/shells/{id}/files/delete", wrap(fileApi::delete));
            router.post("/api/shells/{id}/files/chmod", wrap(fileApi::setAttr));
            router.post("/api/shells/{id}/files/remote-down", wrap(fileApi::remoteDown));
            router.post("/api/shells/{id}/files/execute", wrap(fileApi::execute));

            // Remote Database Client
            router.get("/api/shells/{id}/db/types", wrap(dbApi::types));
            router.get("/api/shells/{id}/db/sql-templates", wrap(dbApi::sqlTemplates));
            router.get("/api/shells/{id}/db/configs", wrap(dbApi::listConfigs));
            router.post("/api/shells/{id}/db/configs", wrap(dbApi::saveConfig));
            router.post("/api/shells/{id}/db/test", wrap(dbApi::testConnection));
            router.post("/api/shells/{id}/db/connect-string", wrap(dbApi::connectString));
            router.delete("/api/shells/{id}/db/configs/{name}", wrap(dbApi::deleteConfig));
            router.post("/api/shells/{id}/db/exec", wrap(dbApi::execSql));

            // Tunnels & Proxies
            router.get("/api/tunnels", wrap(tunnelApi::list));
            router.post("/api/tunnels/socks/start", wrap(tunnelApi::startSocks));
            router.post("/api/tunnels/forward/start", wrap(tunnelApi::startForward));
            router.post("/api/tunnels/reverse/start", wrap(tunnelApi::startReverse));
            router.post("/api/tunnels/http/start", wrap(tunnelApi::startHttp));
            router.post("/api/tunnels/{id}/stop", wrap(tunnelApi::stop));
            router.get("/api/tunnels/{id}/logs", wrap(tunnelApi::logs));

            // Plugins
            router.get("/api/plugins/catalog", wrap(pluginApi::catalog));
            router.get("/api/plugins/jars", wrap(pluginApi::listJars));
            router.post("/api/plugins/jars", wrap(pluginApi::addJar));
            router.post("/api/plugins/jars/upload", wrap(pluginApi::uploadJar));
            router.delete("/api/plugins/jars", wrap(pluginApi::removeJar));
            router.post("/api/shells/{id}/plugins/{pluginId}/exec", wrap(pluginApi::execute));

            // MCP Service & Tool Management
            router.get("/api/mcp/status", wrap(mcpApi::getStatus));
            router.post("/api/mcp/start", wrap(mcpApi::start));
            router.post("/api/mcp/stop", wrap(mcpApi::stop));
            router.put("/api/mcp/config", wrap(mcpApi::updateConfig));
            router.post("/api/mcp/token", wrap(mcpApi::regenerateToken));
            router.post("/api/mcp/write-client", wrap(mcpApi::writeClientConfig));
            router.get("/api/mcp/tools", wrap(mcpApi::listTools));
            router.put("/api/mcp/tools/state", wrap(mcpApi::updateToolStates));
            router.post("/api/mcp/tools/{name}/call", wrap(mcpApi::callTool));

            // Audit, Settings, DataSource, Profiles, Users, Tasks
            router.get("/api/datasource", wrap(auditSettingsApi::getDataSource));
            router.post("/api/datasource/test", wrap(auditSettingsApi::testDataSource));
            router.post("/api/datasource/switch", wrap(auditSettingsApi::switchDataSource));
            router.get("/api/audit/logs", wrap(auditSettingsApi::getAuditLogs));
            router.delete("/api/audit/logs", wrap(auditSettingsApi::clearAuditLogs));
            router.get("/api/settings", wrap(auditSettingsApi::getSettings));
            router.put("/api/settings", wrap(auditSettingsApi::updateSettings));
            router.get("/api/profiles", wrap(auditSettingsApi::listProfiles));
            router.get("/api/profiles/{name}", wrap(auditSettingsApi::getProfile));
            router.post("/api/profiles", wrap(auditSettingsApi::saveProfile));
            router.post("/api/profiles/test", wrap(auditSettingsApi::testProfile));
            router.put("/api/profiles/{name}", wrap(auditSettingsApi::saveProfile));
            router.delete("/api/profiles/{name}", wrap(auditSettingsApi::deleteProfile));
            router.get("/api/users", wrap(auditSettingsApi::listUsers));
            router.post("/api/users", wrap(auditSettingsApi::upsertUser));
            router.delete("/api/users/{username}", wrap(auditSettingsApi::deleteUser));
            router.get("/api/tasks", wrap(auditSettingsApi::listTasks));
            router.get("/api/tasks/{id}", wrap(auditSettingsApi::getTask));
            router.post("/api/tasks/{id}/cancel", wrap(auditSettingsApi::cancelTask));

            // Mini AI Agent Harness & External MCP Clients
            router.get("/api/harness/meta", wrap(harnessApi::getMeta));
            router.put("/api/harness/llm-config", wrap(harnessApi::updateLlmConfig));
            router.post("/api/harness/llm-config/test", wrap(harnessApi::testLlmConfig));
            router.post("/api/harness/llm-config/models", wrap(harnessApi::fetchRemoteModels));
            router.post("/api/harness/runs", wrap(harnessApi::startRun));
            router.post("/api/harness/runs/{runId}/confirm", wrap(harnessApi::confirmTool));
            router.post("/api/harness/runs/{runId}/abort", wrap(harnessApi::abortRun));
            router.get("/api/harness/mcp-clients", wrap(harnessApi::listMcpClients));
            router.post("/api/harness/mcp-clients", wrap(harnessApi::createMcpClient));
            router.post("/api/harness/mcp-clients/import", wrap(harnessApi::importMcpClients));
            router.post("/api/harness/mcp-clients/batch-toggle", wrap(harnessApi::batchToggleMcpClients));
            router.get("/api/harness/mcp-lists", wrap(harnessApi::listMcpLists));
            router.post("/api/harness/mcp-lists", wrap(harnessApi::createMcpList));
            router.delete("/api/harness/mcp-lists", wrap(harnessApi::deleteMcpList));
            router.put("/api/harness/mcp-clients", wrap(harnessApi::updateMcpClient));
            router.put("/api/harness/mcp-clients/{id}", wrap(harnessApi::updateMcpClient));
            router.delete("/api/harness/mcp-clients/{id}", wrap(harnessApi::deleteMcpClient));
            router.post("/api/harness/mcp-clients/{id}/test", wrap(harnessApi::testMcpClient));
            router.post("/api/harness/mcp-clients/{id}/refresh", wrap(harnessApi::refreshMcpClient));
            router.get("/api/harness/tools", wrap(harnessApi::listUnifiedTools));
            router.put("/api/harness/tools/native", wrap(harnessApi::updateNativeTools));
            router.get("/api/harness/skills", wrap(harnessApi::listSkills));
            router.post("/api/harness/skills", wrap(harnessApi::createSkill));
            router.put("/api/harness/skills/{id}", wrap(harnessApi::updateSkill));
            router.delete("/api/harness/skills/{id}", wrap(harnessApi::deleteSkill));
            router.get("/api/harness/sessions", wrap(harnessApi::listSessions));
            router.get("/api/harness/sessions/{id}", wrap(harnessApi::getSession));
            router.put("/api/harness/sessions/{id}", wrap(harnessApi::saveSession));
            router.delete("/api/harness/sessions/{id}", wrap(harnessApi::deleteSession));

            // Login page styles & custom page packages
            router.get("/api/pages", wrap(pageThemeApi::list));
            router.post("/api/pages/login-style", wrap(pageThemeApi::setLoginStyle));
            router.post("/api/pages/custom/upload", wrap(pageThemeApi::uploadCustom));
            router.post("/api/pages/custom/switch", wrap(pageThemeApi::switchCustom));
            router.post("/api/pages/custom/delete", wrap(pageThemeApi::deleteCustom));

            // WebSockets
            router.get("/ws/events", Handlers.websocket(eventsWs));
            router.get("/ws/terminal/{id}", Handlers.websocket(terminalWs));

            // Static SPA + history fallback
            router.setFallbackHandler(buildStaticSpaHandler(config));

            long maxEntityBytes = Math.max(128L, (long) config.maxUploadMb + 8L) * 1024L * 1024L;
            HttpHandler rootHandler = new AuthMiddleware(config, authService, router);
            server = Undertow.builder()
                    .addHttpListener(config.port, config.host)
                    .setServerOption(UndertowOptions.MAX_ENTITY_SIZE, maxEntityBytes)
                    .setIoThreads(Math.max(2, Runtime.getRuntime().availableProcessors()))
                    .setWorkerThreads(Math.max(16, Runtime.getRuntime().availableProcessors() * 4))
                    .setHandler(rootHandler)
                    .build();
            server.start();

            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { harnessApi.shutdown(); } catch (Throwable ignored) {}
                try { harnessEngine.shutdown(); } catch (Throwable ignored) {}
                try { shells.plugins.generic.McpService.stopServer(false); } catch (Throwable ignored) {}
                try { tunnelManager.shutdown(); } catch (Throwable ignored) {}
                try { sessionManager.shutdown(); } catch (Throwable ignored) {}
                try { taskManager.shutdown(); } catch (Throwable ignored) {}
                try { if (server != null) server.stop(); } catch (Throwable ignored) {}
                try { Db.Tclose(); } catch (Throwable ignored) {}
            }, "gsl5-web-shutdown"));

            System.out.println("[GSL5-WEB] Server listening on http://" + config.host + ":" + config.port);
            Log.log("[GSL5-WEB] Started Undertow server on " + config.host + ":" + config.port);
            shells.plugins.generic.McpService.autoStartIfEnabled();

            // Keep main thread alive
            Thread.currentThread().join();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            Throwable bindErr = findCause(t, java.net.BindException.class);
            if (bindErr != null) {
                System.err.println("[GSL5-WEB] ERROR: 无法绑定监听地址 " + bindLabel + " (" + bindErr.getMessage() + ")");
                System.err.println("[GSL5-WEB] 提示: 云服务器(ECS/VPS)公网 IP 通常是 NAT 映射，不能直接绑定公网 IP，请绑定 0.0.0.0（例: java -jar gsl5.jar web 8088 0.0.0.0）");
            }
            Log.error(t);
            t.printStackTrace();
            System.exit(1);
        }
    }

    private static Throwable findCause(Throwable t, Class<? extends Throwable> target) {
        while (t != null) {
            if (target.isInstance(t)) return t;
            t = t.getCause();
        }
        return null;
    }

    @FunctionalInterface
    private interface ThrowingHandler {
        void handle(HttpServerExchange exchange) throws Exception;
    }

    private static HttpHandler wrap(ThrowingHandler handler) {
        return new BlockingHandler(exchange -> {
            try {
                handler.handle(exchange);
            } catch (IllegalArgumentException e) {
                WebJson.sendError(exchange, 400, "BAD_REQUEST", e.getMessage());
            } catch (IllegalStateException e) {
                WebJson.sendError(exchange, 409, "INVALID_STATE", e.getMessage());
            } catch (UnsupportedOperationException e) {
                WebJson.sendError(exchange, 400, "UNSUPPORTED", e.getMessage());
            } catch (Throwable t) {
                Log.error(t);
                String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                WebJson.sendError(exchange, 500, "INTERNAL_ERROR", msg);
            }
        });
    }

    private static HttpHandler buildStaticSpaHandler(WebConfig config) {
        final ResourceManager rm;
        if (config.devDistDir != null && !config.devDistDir.isEmpty()
                && new File(config.devDistDir, "index.html").isFile()) {
            rm = new PathResourceManager(Paths.get(config.devDistDir), 100);
        } else {
            rm = new ClassPathResourceManager(WebServerBootstrap.class.getClassLoader(), "data/web");
        }
        final ResourceHandler staticHandler = new ResourceHandler(rm)
                .setDirectoryListingEnabled(false)
                .addWelcomeFiles("index.html");

        return exchange -> {
            String path = exchange.getRequestPath();
            if (path != null && (path.startsWith("/api/") || path.startsWith("/ws/"))) {
                WebJson.sendError(exchange, 404, "NOT_FOUND", "Endpoint not found: " + path);
                return;
            }
            if (PageThemeService.isCustomPagePath(path)) {
                PageThemeService.serveCustomFile(exchange, path);
                return;
            }
            String rel = (path == null || "/".equals(path)) ? "index.html" : path.replaceFirst("^/+", "");
            if (rel.contains("..") || rel.contains("\\")) {
                WebJson.sendError(exchange, 400, "INVALID_PATH", "Invalid path");
                return;
            }
            Resource res = rm.getResource(rel);
            if (res != null && !res.isDirectory()) {
                exchange.setRelativePath("/" + rel);
                staticHandler.handleRequest(exchange);
                return;
            }
            Resource idx = rm.getResource("index.html");
            if (idx != null && !idx.isDirectory()) {
                exchange.setRelativePath("/index.html");
                staticHandler.handleRequest(exchange);
                return;
            }
            exchange.setStatusCode(200);
            exchange.getResponseHeaders().put(Headers.CONTENT_TYPE, "text/plain; charset=UTF-8");
            exchange.getResponseSender().send("GSL5 Web Backend running. Build web-ui into src/data/web to enable SPA UI.");
        };
    }
}
