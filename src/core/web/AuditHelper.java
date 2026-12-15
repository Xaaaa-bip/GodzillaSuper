package core.web;

import core.OperationAuditLog;
import core.service.DbManagementService;
import core.shell.ShellEntity;
import core.web.auth.AuthContext;
import io.undertow.server.HttpServerExchange;

/**
 * Unified Web operator audit logging helper.
 */
public final class AuditHelper {

    private AuditHelper() {
    }

    public static void log(HttpServerExchange exchange, ShellEntity shell, String action, String detail) {
        logForUser(AuthContext.usernameOr(exchange, "system"), shell, action, detail);
    }

    public static void logForUser(String user, ShellEntity shell, String action, String detail) {
        String u = (user == null || user.isEmpty()) ? "system" : user;
        String sid = shell != null ? shell.getId() : "";
        String fullAction = "[WEB:" + u + "] " + action;
        if (shell != null) {
            OperationAuditLog.fileOp(shell, fullAction, detail == null ? "" : detail, "");
        } else {
            OperationAuditLog.ui(fullAction, detail == null ? "" : detail, "");
        }
        DbManagementService.logWebOperation(u, sid, action, detail);
    }

    public static void logCmd(HttpServerExchange exchange, ShellEntity shell, String cmd, String output) {
        logCmdForUser(AuthContext.usernameOr(exchange, "system"), shell, cmd, output);
    }

    public static void logCmdForUser(String user, ShellEntity shell, String cmd, String output) {
        String u = (user == null || user.isEmpty()) ? "system" : user;
        OperationAuditLog.exec(shell, "[" + u + "] " + (cmd == null ? "" : cmd), output == null ? "" : output);
        DbManagementService.logWebOperation(u, shell != null ? shell.getId() : "", "执行命令", cmd);
    }
}
