package core.web.api;

import com.google.gson.JsonObject;
import core.Db;
import core.imp.Payload;
import core.shell.ShellEntity;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import core.web.session.AsyncTaskManager;
import core.web.session.DirectJdbcHelper;
import core.web.session.ShellSession;
import core.web.session.ShellSessionManager;
import io.undertow.server.HttpServerExchange;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Command execution & target environment info REST endpoints.
 */
public final class CmdApi {

    private final ShellSessionManager sessionManager;
    private final AsyncTaskManager taskManager;

    public CmdApi(ShellSessionManager sessionManager, AsyncTaskManager taskManager) {
        this.sessionManager = sessionManager;
        this.taskManager = taskManager;
    }

    public void exec(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String command = WebJson.str(body, "command", "");
        String execMode = WebJson.str(body, "execMode", "EASY");
        String commandFormat = WebJson.str(body, "commandFormat", "");
        String clientDir = WebJson.str(body, "currentDir", "");
        boolean async = WebJson.boolVal(body, "async", false);
        if (command.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "command is required");
            return;
        }

        if (async) {
            String owner = AuthContext.usernameOr(exchange, "system");
            AsyncTaskManager.AsyncTask task = taskManager.submit("cmd", owner, shellId, "CMD: " + command, handle -> {
                handle.updateProgress(10, "Initializing shell session...");
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                handle.updateProgress(40, "Executing command...");
                Map<String, Object> r = runShellCommand(sh, pl, command, execMode, commandFormat, clientDir);
                AuditHelper.logCmdForUser(owner, sh, command, String.valueOf(r.get("output")));
                return r;
            });
            WebJson.sendOk(exchange, task.toMap(false));
            return;
        }

        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        Map<String, Object> res = runShellCommand(sh, pl, command, execMode, commandFormat, clientDir);
        AuditHelper.logCmd(exchange, sh, command, String.valueOf(res.get("output")));
        WebJson.sendOk(exchange, res);
    }

    private static Map<String, Object> runShellCommand(
            ShellEntity sh,
            Payload pl,
            String rawCmd,
            String execMode,
            String commandFormat,
            String clientDir) {
        String trimmed = rawCmd.trim();
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
        String curDir = (clientDir != null && !clientDir.trim().isEmpty()) ? clientDir.trim() : "";
        if (curDir.isEmpty()) {
            try { curDir = pl.currentDir(); } catch (Throwable ignored) {}
        }
        String nextDir = curDir;
        long t0 = System.currentTimeMillis();
        String output;

        boolean easy = !"NO_MODE".equalsIgnoreCase(execMode);
        String low = trimmed.toLowerCase();
        boolean isCd = "cd".equals(low) || low.startsWith("cd ") || low.startsWith("cd\t")
                || (isWin && trimmed.matches("^[A-Za-z]:$"));
        boolean alreadyWrapped = low.startsWith("cmd ") || low.startsWith("cmd.exe ") || low.startsWith("sh ") || low.startsWith("/bin/");

        if (easy && isCd) {
            String m1 = "__GSL5D1__";
            String m2 = "__GSL5D2__";
            String probeCmd = isWin
                    ? (curDir.isEmpty() ? trimmed + "&&echo " + m1 + "&&cd&&echo " + m2 : "cd /d \"" + curDir + "\" & " + trimmed + "&&echo " + m1 + "&&cd&&echo " + m2)
                    : (curDir.isEmpty() ? trimmed + " && echo " + m1 + " && pwd && echo " + m2 : "cd \"" + curDir + "\" && " + trimmed + " && echo " + m1 + " && pwd && echo " + m2);
            String finalCmd = applyCmdFormat(probeCmd, commandFormat, isWin, false);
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
        } else if (easy && !alreadyWrapped && (commandFormat == null || commandFormat.trim().isEmpty())) {
            String inner = curDir.isEmpty()
                    ? trimmed
                    : (isWin ? "cd /d \"" + curDir + "\" & " + trimmed : "cd \"" + curDir + "\" && " + trimmed);
            String finalCmd = isWin ? ("cmd /c " + inner) : ("sh -c " + shellSingleQuote(inner));
            output = pl.execCommand(finalCmd);
        } else {
            String fmt = (commandFormat != null && !commandFormat.trim().isEmpty()) ? commandFormat : "";
            String finalCmd = fmt.isEmpty()
                    ? trimmed
                    : applyCmdFormat(trimmed, fmt, isWin, alreadyWrapped);
            output = pl.execCommand(finalCmd);
        }

        long elapsed = System.currentTimeMillis() - t0;
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("command", rawCmd);
        res.put("output", output == null ? "" : output);
        res.put("elapsedMs", elapsed);
        if (nextDir != null && !nextDir.isEmpty()) {
            res.put("currentDir", nextDir);
        }
        return res;
    }

    private static String applyCmdFormat(String cmd, String format, boolean isWin, boolean alreadyWrapped) {
        if (format != null && !format.trim().isEmpty()) {
            return format.replace("{command}", cmd).replace("{cmd}", cmd);
        }
        if (alreadyWrapped) return cmd;
        return isWin ? ("cmd /c " + cmd) : ("sh -c " + shellSingleQuote(cmd));
    }

    private static String shellSingleQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    public void info(HttpServerExchange exchange) {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity raw = Db.getOneShell(shellId);
        if (DirectJdbcHelper.isDirectJdbc(raw) && !AuthMiddleware.requireAdmin(exchange)) {
            return;
        }
        ShellSession session = sessionManager.getOrCreate(shellId);
        ShellEntity sh = session.ensureInitialized();
        Map<String, Object> info = session.refreshBasicsSnapshot(sh);
        WebJson.sendOk(exchange, info);
    }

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

    public void netstat(HttpServerExchange exchange) {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        boolean isWin = pl.isWindows();
        List<List<String>> rows = new ArrayList<List<String>>();

        if (!isWin) {
            rows.addAll(parseProcNet(pl, "tcp4", "/proc/net/tcp", false));
            rows.addAll(parseProcNet(pl, "udp4", "/proc/net/udp", true));
        }
        if (isWin || rows.isEmpty()) {
            rows.addAll(parseNetstatCmd(pl));
        }

        AuditHelper.log(exchange, sh, "网络连接扫描", "rows=" + rows.size());
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("columns", Arrays.asList("Proto", "Local Address", "Remote Address", "Status"));
        res.put("rows", rows);
        res.put("os", isWin ? "windows" : "linux");
        WebJson.sendOk(exchange, res);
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
                String stCode = cols[3].toUpperCase();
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

    private static List<List<String>> parseNetstatCmd(Payload pl) {
        List<List<String>> out = new ArrayList<List<String>>();
        try {
            String raw = pl.execCommand("netstat -an");
            parseNetstatOutput(raw, out);
            if (out.isEmpty() && pl.isWindows()) {
                parseNetstatOutput(pl.execCommand("cmd /c netstat -an"), out);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void parseNetstatOutput(String raw, List<List<String>> out) {
        if (raw == null) return;
        String[] lines = raw.replace("\r", "").split("\n");
        for (String line : lines) {
            String t = line.trim();
            String upper = t.toUpperCase();
            if (!upper.startsWith("TCP") && !upper.startsWith("UDP")) continue;
            String[] parts = t.split("\\s+");
            if (parts.length >= 3) {
                String proto = parts[0];
                String local = parts[1];
                String remote = parts.length >= 4 ? parts[2] : "*:*";
                String status = parts.length >= 4 ? parts[3] : (upper.startsWith("UDP") ? "NONE" : parts[parts.length - 1]);
                if (upper.startsWith("UDP") && parts.length == 3) {
                    remote = parts[2];
                    status = "NONE";
                }
                out.add(Arrays.asList(proto, local, remote, status));
            }
        }
    }
}
