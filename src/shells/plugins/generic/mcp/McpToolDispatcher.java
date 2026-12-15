package shells.plugins.generic.mcp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Coordinates MCP tools/call execution:
 *  - Protocol-level validation (-32602 for malformed params, unknown tools, or missing required params)
 *  - Read-only mode enforcement
 *  - Bounded ThreadPoolExecutor execution with configurable timeouts & notifications/cancelled
 *  - Per-target-id mutual exclusion & error-driven cache invalidation
 *  - Async task lifecycle (mcp_task_start / poll / list / cancel + optional async=true flag)
 *  - Server-side paginated output views (mcp_output_page) replacing hard truncation
 *  - Uniform structured JSON response envelope + MCP isError bit + prompt-injection data isolation
 */
public final class McpToolDispatcher {

    public interface ToolInvoker {
        String getToolsListJson();
        String invokeBuiltinOrPlugin(String name, Map<String, Object> args) throws Exception;
    }

    private final McpConfig config;
    private final McpSecurityFilter securityFilter;
    private final McpTaskManager taskManager;
    private final McpShellCache shellCache;
    private final McpOutputPager outputPager;

    private volatile Map<String, List<String>> cachedSchemaRequired;

    public McpToolDispatcher(McpConfig config,
                             McpSecurityFilter securityFilter,
                             McpTaskManager taskManager,
                             McpShellCache shellCache,
                             McpOutputPager outputPager) {
        this.config = config;
        this.securityFilter = securityFilter;
        this.taskManager = taskManager;
        this.shellCache = shellCache;
        this.outputPager = outputPager;
    }

    public synchronized void invalidateSchemaCache() {
        this.cachedSchemaRequired = null;
    }

    /** Direct in-JVM invocation used by Web MCP Manager, sharing identical validation, security & async/paging logic. */
    public Map<String, Object> invokeDirect(final String name, final Map<String, Object> rawArgs,
                                            final ToolInvoker invoker) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing tool name");
        }
        final String trimmed = name.trim();
        final Map<String, Object> args = rawArgs == null
                ? new LinkedHashMap<String, Object>()
                : new LinkedHashMap<String, Object>(rawArgs);
        Map<String, List<String>> schemaMap = getToolSchemaMap(invoker);
        if (!schemaMap.containsKey(trimmed)) {
            throw new IllegalStateException("MCP 工具未启用或不存在: " + trimmed);
        }
        String missingParam = findMissingRequired(schemaMap.get(trimmed), args);
        if (missingParam != null) {
            throw new IllegalArgumentException("缺少必填参数: " + missingParam);
        }
        McpEnvelope env = dispatchValidatedEnvelope(
                "web-direct", trimmed, args, null, null,
                "web-" + Long.toHexString(System.currentTimeMillis()), null, invoker, schemaMap);
        return env.toMap();
    }

    @SuppressWarnings("unchecked")
    public String handleToolsCall(final String sessionId, final Object params, final Object rpcId,
                                  final McpObservability.RequestAudit audit, final ToolInvoker invoker) {
        String requestId = audit != null ? audit.requestId : null;

        // 1. Protocol-level parameter validation -> JSON-RPC -32602
        if (!(params instanceof Map)) {
            markProtocolError(audit, "INVALID_PARAMS");
            return McpEnvelope.jsonRpcError(rpcId, -32602, "Invalid params: expected object", null);
        }
        Map<String, Object> p = (Map<String, Object>) params;
        Object rawName = p.get("name");
        if (!(rawName instanceof String) || ((String) rawName).trim().isEmpty()) {
            markProtocolError(audit, "INVALID_PARAMS");
            return McpEnvelope.jsonRpcError(rpcId, -32602, "Invalid params: missing tool name", null);
        }
        final String name = ((String) rawName).trim();
        if (audit != null) audit.tool = name;

        Object rawArgs = p.get("arguments");
        final Map<String, Object> args;
        if (rawArgs == null) {
            args = new LinkedHashMap<String, Object>();
        } else if (rawArgs instanceof Map) {
            args = new LinkedHashMap<String, Object>((Map<String, Object>) rawArgs);
        } else {
            markProtocolError(audit, "INVALID_PARAMS");
            return McpEnvelope.jsonRpcError(rpcId, -32602, "Invalid params: arguments must be an object", null);
        }

        // Validate tool existence & required parameters directly against tools/list schema
        Map<String, List<String>> schemaMap = getToolSchemaMap(invoker);
        if (!schemaMap.containsKey(name)) {
            markProtocolError(audit, "UNKNOWN_TOOL");
            return McpEnvelope.jsonRpcError(rpcId, -32602, "Unknown tool: " + name, null);
        }
        String missingParam = findMissingRequired(schemaMap.get(name), args);
        if (missingParam != null) {
            markProtocolError(audit, "INVALID_PARAMS");
            return McpEnvelope.jsonRpcError(rpcId, -32602,
                    "Missing required parameter '" + missingParam + "' for tool '" + name + "'", null);
        }

        // Extract optional _meta.progressToken
        Object progressToken = null;
        Object metaObj = p.get("_meta");
        if (metaObj instanceof Map) {
            progressToken = ((Map<String, Object>) metaObj).get("progressToken");
        }

        McpEnvelope env = dispatchValidatedEnvelope(
                sessionId, name, args, rpcId, progressToken, requestId, audit, invoker, schemaMap);
        return McpEnvelope.jsonRpcResult(rpcId, env.toMcpToolResult());
    }

    private McpEnvelope dispatchValidatedEnvelope(final String sessionId, final String name,
                                                  final Map<String, Object> args, final Object rpcId,
                                                  final Object progressToken, final String requestId,
                                                  final McpObservability.RequestAudit audit,
                                                  final ToolInvoker invoker,
                                                  final Map<String, List<String>> schemaMap) {
        // 2. Security policy check (read-only mode) -> structured isError: true
        try {
            securityFilter.enforceToolPermission(name, args);
        } catch (McpToolException permEx) {
            return recordToolError(permEx, requestId, audit);
        }

        // 3. Built-in control tools (pagination & async task state machine)
        try {
            if ("mcp_output_page".equals(name)) {
                return handleOutputPage(args, requestId);
            }
            if ("mcp_task_start".equals(name)) {
                return handleTaskStart(sessionId, rpcId, progressToken, args, requestId, invoker, schemaMap);
            }
            if ("mcp_task_poll".equals(name)) {
                return handleTaskPoll(args, requestId);
            }
            if ("mcp_task_list".equals(name)) {
                return handleTaskList(requestId);
            }
            if ("mcp_task_cancel".equals(name)) {
                return handleTaskCancel(args, requestId);
            }

            // Optional async=true flag on any regular tool
            if (isTruthy(args.get("async"))) {
                Map<String, Object> submitArgs = new LinkedHashMap<String, Object>();
                submitArgs.put("tool", name);
                submitArgs.put("args", args);
                if (args.get("timeoutMs") != null) submitArgs.put("timeoutMs", args.get("timeoutMs"));
                return handleTaskStart(sessionId, rpcId, progressToken, submitArgs, requestId, invoker, schemaMap);
            }

            // 4. Synchronous tool execution inside bounded pool with timeout & cancellation
            final long requestedTimeoutMs = extractLong(args.get("timeoutMs"), 0L);
            final int requestedPageChars = (int) extractLong(args.get("pageSize"), 0L);
            final boolean untrusted = McpSecurityFilter.isUntrustedOutputTool(name);

            String rawText = taskManager.executeSync(
                    sessionId, rpcId, progressToken, name, requestedTimeoutMs,
                    new Callable<String>() {
                        @Override
                        public String call() throws Exception {
                            return runWithPerTargetLock(name, args, invoker);
                        }
                    });

            // Classify legacy failure strings into structured errors with isError: true
            McpToolException legacyErr = detectLegacyFailure(name, rawText);
            if (legacyErr != null) {
                return recordToolError(legacyErr, requestId, audit);
            }

            McpOutputPager.PageView pv = outputPager.paginate(name, rawText, untrusted, requestedPageChars);
            String summary = buildSuccessSummary(name, pv, untrusted);
            return McpEnvelope.success(summary, pv.data, pv.truncated, pv.nextCursor, pv.nextOffset, requestId);

        } catch (McpToolException mte) {
            return recordToolError(mte, requestId, audit);
        } catch (Throwable t) {
            return recordToolError(McpToolException.classify(t), requestId, audit);
        }
    }

    private String runWithPerTargetLock(final String name, final Map<String, Object> args,
                                        final ToolInvoker invoker) throws Exception {
        String targetId = extractTargetId(args);
        if (targetId != null && !targetId.isEmpty()) {
            return shellCache.withShellLock(targetId, new Callable<String>() {
                @Override
                public String call() throws Exception {
                    return invoker.invokeBuiltinOrPlugin(name, args);
                }
            });
        }
        return invoker.invokeBuiltinOrPlugin(name, args);
    }

    private McpEnvelope handleOutputPage(Map<String, Object> args, String requestId) {
        String cursor = strVal(args.get("cursor"));
        Integer offsetOverride = args.containsKey("offset") && args.get("offset") != null
                ? Integer.valueOf((int) extractLong(args.get("offset"), 0L)) : null;
        Integer limitOverride = args.containsKey("limit") && args.get("limit") != null
                ? Integer.valueOf((int) extractLong(args.get("limit"), 0L)) : null;
        McpOutputPager.PageView pv = outputPager.fetchPage(cursor, offsetOverride, limitOverride);
        String summary = "Fetched output page (" + pv.totalLength + " total chars"
                + (pv.truncated ? ", nextOffset=" + pv.nextOffset : ", end of output") + ")";
        return McpEnvelope.success(summary, pv.data, pv.truncated, pv.nextCursor, pv.nextOffset, requestId);
    }

    @SuppressWarnings("unchecked")
    private McpEnvelope handleTaskStart(final String sessionId, final Object rpcId, final Object progressToken,
                                        Map<String, Object> args, String requestId,
                                        final ToolInvoker invoker, Map<String, List<String>> schemaMap) {
        final String targetTool = strVal(args.get("tool"));
        if (targetTool == null || targetTool.isEmpty()) {
            throw McpToolException.invalidParam("Missing required parameter: tool");
        }
        if (targetTool.startsWith("mcp_task_") || "mcp_output_page".equals(targetTool)) {
            throw McpToolException.unsupported("Control tool cannot be nested inside mcp_task_start: " + targetTool);
        }
        if (!schemaMap.containsKey(targetTool)) {
            throw McpToolException.invalidParam("Unknown or disabled target tool: " + targetTool);
        }
        final Map<String, Object> innerArgs = args.get("args") instanceof Map
                ? new LinkedHashMap<String, Object>((Map<String, Object>) args.get("args"))
                : new LinkedHashMap<String, Object>();
        String missing = findMissingRequired(schemaMap.get(targetTool), innerArgs);
        if (missing != null) {
            throw McpToolException.invalidParam("Missing required parameter '" + missing + "' for async tool '" + targetTool + "'");
        }

        securityFilter.enforceToolPermission(targetTool, innerArgs);
        long maxRunMs = extractLong(args.get("timeoutMs"), 0L);
        boolean untrusted = McpSecurityFilter.isUntrustedOutputTool(targetTool);

        McpTaskManager.AsyncTask task = taskManager.submitTask(
                sessionId, rpcId, progressToken, targetTool, untrusted, maxRunMs,
                new Callable<String>() {
                    @Override
                    public String call() throws Exception {
                        String raw = runWithPerTargetLock(targetTool, innerArgs, invoker);
                        McpToolException legacyErr = detectLegacyFailure(targetTool, raw);
                        if (legacyErr != null) throw legacyErr;
                        return raw;
                    }
                });

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("taskId", task.id);
        data.put("tool", task.tool);
        data.put("status", task.state.name());
        data.put("progressToken", task.progressToken);
        data.put("resultTtlMs", config.getTaskResultTtlMs());
        data.put("pollHint", "Call mcp_task_poll(taskId='" + task.id + "', offset=0) to track progress/output or mcp_task_cancel to stop.");
        return McpEnvelope.success(
                "Submitted async task " + task.id + " for tool '" + targetTool + "'",
                data, false, null, null, requestId);
    }

    private McpEnvelope handleTaskPoll(Map<String, Object> args, String requestId) {
        String taskId = strVal(args.get("taskId"));
        long offset = extractLong(args.get("offset"), 0L);
        int limit = (int) extractLong(args.get("limit"), 0L);
        Map<String, Object> data = taskManager.pollTask(taskId, offset, limit, outputPager);
        String status = String.valueOf(data.get("status"));
        boolean hasMore = Boolean.TRUE.equals(data.get("hasMoreOutput"));
        Integer nextOff = data.get("nextOffset") instanceof Number
                ? Integer.valueOf(((Number) data.get("nextOffset")).intValue()) : null;
        String nextCursor = data.get("resultNextCursor") instanceof String
                ? (String) data.get("resultNextCursor") : null;
        boolean truncated = hasMore || Boolean.TRUE.equals(data.get("resultTruncated"));
        String summary = "Task " + taskId + " status=" + status + " elapsedMs=" + data.get("elapsedMs");
        return McpEnvelope.success(summary, data, truncated, nextCursor, nextOff, requestId);
    }

    private McpEnvelope handleTaskList(String requestId) {
        List<Map<String, Object>> list = taskManager.listTasks();
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("count", list.size());
        data.put("tasks", list);
        return McpEnvelope.success("Listed " + list.size() + " async task(s)",
                data, false, null, null, requestId);
    }

    private McpEnvelope handleTaskCancel(Map<String, Object> args, String requestId) {
        String taskId = strVal(args.get("taskId"));
        String reason = strVal(args.get("reason"));
        Map<String, Object> data = taskManager.cancelTask(taskId, reason);
        String summary = "Cancel requested for task " + taskId + " (status=" + data.get("status") + ")";
        return McpEnvelope.success(summary, data, false, null, null, requestId);
    }

    private McpEnvelope recordToolError(McpToolException ex, String requestId,
                                        McpObservability.RequestAudit audit) {
        if (audit != null) {
            audit.ok = false;
            audit.errorCode = ex.getErrorCode();
            audit.retryable = ex.isRetryable();
            if (McpToolException.TIMEOUT.equals(ex.getErrorCode())) audit.timedOut = true;
            if (McpToolException.CANCELLED.equals(ex.getErrorCode())) audit.cancelled = true;
        }
        return McpEnvelope.fromException(ex, requestId);
    }

    private static void markProtocolError(McpObservability.RequestAudit audit, String code) {
        if (audit != null) {
            audit.ok = false;
            audit.errorCode = code;
            audit.retryable = Boolean.FALSE;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, List<String>> getToolSchemaMap(ToolInvoker invoker) {
        Map<String, List<String>> cached = this.cachedSchemaRequired;
        if (cached != null) return cached;
        synchronized (this) {
            if (this.cachedSchemaRequired != null) return this.cachedSchemaRequired;
            Map<String, List<String>> map = new LinkedHashMap<String, List<String>>();
            try {
                Map<String, Object> doc = McpJsonUtil.parseJsonObject(invoker.getToolsListJson());
                Object resultObj = doc.get("result");
                if (resultObj instanceof Map) {
                    Object toolsObj = ((Map<String, Object>) resultObj).get("tools");
                    if (toolsObj instanceof List) {
                        for (Object item : (List<Object>) toolsObj) {
                            if (!(item instanceof Map)) continue;
                            Map<String, Object> toolMap = (Map<String, Object>) item;
                            String tName = strVal(toolMap.get("name"));
                            if (tName == null || tName.isEmpty()) continue;
                            List<String> reqList = new ArrayList<String>();
                            Object schemaObj = toolMap.get("inputSchema");
                            if (schemaObj instanceof Map) {
                                Object reqObj = ((Map<String, Object>) schemaObj).get("required");
                                if (reqObj instanceof List) {
                                    for (Object r : (List<Object>) reqObj) {
                                        if (r != null && !String.valueOf(r).trim().isEmpty()) {
                                            reqList.add(String.valueOf(r).trim());
                                        }
                                    }
                                }
                            }
                            map.put(tName, Collections.unmodifiableList(reqList));
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            this.cachedSchemaRequired = Collections.unmodifiableMap(map);
            return this.cachedSchemaRequired;
        }
    }

    private static String findMissingRequired(List<String> required, Map<String, Object> args) {
        if (required == null || required.isEmpty()) return null;
        for (String req : required) {
            if (!args.containsKey(req) || args.get(req) == null) {
                return req;
            }
            if (args.get(req) instanceof String && ((String) args.get(req)).trim().isEmpty()) {
                return req;
            }
        }
        return null;
    }

    /**
     * Detect legacy tool return strings that represent business errors so they still
     * populate isError: true, errorCode, and retryable cleanly.
     */
    private static McpToolException detectLegacyFailure(String toolName, String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.startsWith("\u7f3a\u5c11")) {
            return new McpToolException(McpToolException.INVALID_PARAM, false, trimmed);
        }
        if (trimmed.startsWith("\u672a\u627e\u5230")) {
            return McpToolException.notFound(trimmed);
        }
        if (trimmed.startsWith("\u672a\u77e5\u64cd\u4f5c") || trimmed.startsWith("\u672a\u77e5\u5de5\u5177")) {
            return new McpToolException(McpToolException.INVALID_PARAM, false, trimmed);
        }
        if (trimmed.startsWith("\u672c\u5730\u6587\u4ef6\u4e0d\u5b58\u5728")
                || trimmed.startsWith("\u6587\u4ef6\u4e3a\u7a7a\u6216\u4e0d\u5b58\u5728")) {
            return McpToolException.notFound(trimmed);
        }
        if (trimmed.startsWith("\u8fde\u63a5\u5931\u8d25")
                || trimmed.startsWith("\u4e0a\u4f20\u5931\u8d25")
                || trimmed.startsWith("\u4e0b\u8f7d\u5931\u8d25")
                || trimmed.startsWith("\u8bfb\u53d6\u5931\u8d25")
                || trimmed.startsWith("\u5199\u5165\u5931\u8d25")
                || trimmed.startsWith("\u5217\u76ee\u5f55\u5931\u8d25")
                || trimmed.startsWith("SQL \u5931\u8d25")
                || trimmed.startsWith("\u67e5\u8be2\u5931\u8d25")) {
            return McpToolException.ioError(trimmed, null);
        }
        if (trimmed.startsWith("\u6267\u884c\u5931\u8d25")
                || trimmed.startsWith("\u5907\u4efd\u5931\u8d25")
                || trimmed.startsWith("\u751f\u6210\u5931\u8d25")
                || trimmed.startsWith("\u5bfc\u5165\u5931\u8d25")
                || trimmed.startsWith("\u5220\u9664\u5931\u8d25")
                || trimmed.startsWith("\u7f16\u8f91\u5931\u8d25")
                || trimmed.startsWith("\u8bbe\u7f6e\u5931\u8d25")
                || trimmed.startsWith("\u514b\u9686\u5931\u8d25")) {
            return new McpToolException(McpToolException.INTERNAL_ERROR, false, trimmed);
        }
        if (trimmed.startsWith("\u6587\u4ef6\u8fc7\u5927")) {
            return McpToolException.unsupported(trimmed);
        }
        return null;
    }

    private static String buildSuccessSummary(String tool, McpOutputPager.PageView pv, boolean untrusted) {
        StringBuilder sb = new StringBuilder();
        sb.append(tool).append(" succeeded (").append(pv.totalLength).append(" chars");
        if (pv.truncated) {
            sb.append(", paginated nextOffset=").append(pv.nextOffset);
        }
        if (untrusted) {
            sb.append(", untrusted remote output");
        }
        sb.append(")");
        return sb.toString();
    }

    private static String extractTargetId(Map<String, Object> args) {
        Object sid = args.get("shellId");
        if (sid == null) return null;
        String s = String.valueOf(sid).trim();
        return s.isEmpty() ? null : s;
    }

    private static String strVal(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    private static long extractLong(Object o, long def) {
        if (o == null) return def;
        if (o instanceof Number) return ((Number) o).longValue();
        try { return Long.parseLong(String.valueOf(o).trim()); } catch (Exception e) { return def; }
    }

    private static boolean isTruthy(Object o) {
        if (o == null) return false;
        String s = String.valueOf(o).trim().toLowerCase(Locale.ROOT);
        return "true".equals(s) || "1".equals(s) || "yes".equals(s) || "on".equals(s);
    }
}
