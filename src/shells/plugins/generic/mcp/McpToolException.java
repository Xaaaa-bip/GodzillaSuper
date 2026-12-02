package shells.plugins.generic.mcp;

/**
 * Typed tool execution error carrying standardized errorCode and retryability
 * for the structured LLM response envelope.
 */
public class McpToolException extends RuntimeException {

    public static final String INVALID_PARAM = "INVALID_PARAM";
    public static final String TIMEOUT = "TIMEOUT";
    public static final String CANCELLED = "CANCELLED";
    public static final String UNSUPPORTED_CONTEXT = "UNSUPPORTED_CONTEXT";
    public static final String IO_ERROR = "IO_ERROR";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String PERMISSION_DENIED = "PERMISSION_DENIED";
    public static final String BUSY = "BUSY";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    private final String errorCode;
    private final boolean retryable;
    private final Object details;
    private final boolean protocolInvalidParams;

    public McpToolException(String errorCode, boolean retryable, String message) {
        this(errorCode, retryable, message, null, false, null);
    }

    public McpToolException(String errorCode, boolean retryable, String message, Throwable cause) {
        this(errorCode, retryable, message, null, false, cause);
    }

    public McpToolException(String errorCode, boolean retryable, String message, Object details, boolean protocolInvalidParams, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode != null ? errorCode : INTERNAL_ERROR;
        this.retryable = retryable;
        this.details = details;
        this.protocolInvalidParams = protocolInvalidParams;
    }

    public String getErrorCode() { return errorCode; }
    public boolean isRetryable() { return retryable; }
    public Object getDetails() { return details; }
    public boolean isProtocolInvalidParams() { return protocolInvalidParams; }

    public static McpToolException invalidParam(String message) {
        return new McpToolException(INVALID_PARAM, false, message, null, true, null);
    }

    public static McpToolException timeout(String message) {
        return new McpToolException(TIMEOUT, true, message);
    }

    public static McpToolException cancelled(String message) {
        return new McpToolException(CANCELLED, false, message);
    }

    public static McpToolException unsupported(String message) {
        return new McpToolException(UNSUPPORTED_CONTEXT, false, message);
    }

    public static McpToolException ioError(String message, Throwable cause) {
        return new McpToolException(IO_ERROR, true, message, cause);
    }

    public static McpToolException notFound(String message) {
        return new McpToolException(NOT_FOUND, false, message);
    }

    public static McpToolException permissionDenied(String message) {
        return new McpToolException(PERMISSION_DENIED, false, message);
    }

    public static McpToolException busy(String message) {
        return new McpToolException(BUSY, true, message);
    }

    /**
     * Classify arbitrary throwables into a structured McpToolException.
     */
    public static McpToolException classify(Throwable t) {
        if (t == null) {
            return new McpToolException(INTERNAL_ERROR, false, "Unknown error");
        }
        if (t instanceof McpToolException) {
            return (McpToolException) t;
        }
        Throwable cause = t;
        while (cause instanceof java.util.concurrent.ExecutionException
                || cause instanceof java.lang.reflect.InvocationTargetException) {
            if (cause.getCause() == null) break;
            cause = cause.getCause();
        }
        if (cause instanceof McpToolException) {
            return (McpToolException) cause;
        }
        if (cause instanceof java.util.concurrent.TimeoutException
                || cause instanceof java.net.SocketTimeoutException) {
            return timeout("Operation timed out: " + safeMsg(cause));
        }
        if (cause instanceof InterruptedException
                || cause instanceof java.util.concurrent.CancellationException) {
            return cancelled("Operation cancelled: " + safeMsg(cause));
        }
        if (cause instanceof java.io.IOException
                || cause instanceof java.net.ConnectException) {
            return ioError("I/O error: " + safeMsg(cause), cause);
        }
        if (cause instanceof SecurityException) {
            return permissionDenied(safeMsg(cause));
        }
        if (cause instanceof IllegalArgumentException) {
            return new McpToolException(INVALID_PARAM, false, safeMsg(cause), null, false, cause);
        }
        String msg = safeMsg(cause);
        if (msg.contains("缺少参数") || msg.contains("缺少必填参数") || msg.contains("缺少 ")) {
            return new McpToolException(INVALID_PARAM, false, msg, null, false, cause);
        }
        if (msg.contains("不支持") || msg.contains("暂不支持")) {
            return unsupported(msg);
        }
        if (msg.contains("未找到")) {
            return notFound(msg);
        }
        if (msg.contains("超时") || msg.toLowerCase().contains("timed out") || msg.toLowerCase().contains("timeout")) {
            return timeout(msg);
        }
        if (msg.contains("初始化失败") || msg.contains("连接失败") || msg.contains("上传失败") || msg.contains("下载失败")) {
            return ioError(msg, cause);
        }
        return new McpToolException(INTERNAL_ERROR, false, cause.getClass().getSimpleName() + ": " + msg, cause);
    }

    private static String safeMsg(Throwable t) {
        String m = t.getMessage();
        return (m == null || m.trim().isEmpty()) ? t.getClass().getSimpleName() : m;
    }
}
