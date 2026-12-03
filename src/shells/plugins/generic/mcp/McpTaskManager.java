package shells.plugins.generic.mcp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded tool execution pool with request-level timeouts + MCP notifications/cancelled,
 * plus an async task state machine (QUEUED -> RUNNING -> SUCCEEDED | FAILED | CANCELLED | TIMED_OUT)
 * with incremental output streaming, MCP notifications/progress reporting, and TTL cleanup.
 */
public final class McpTaskManager {

    public enum TaskState {
        QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED, TIMED_OUT;

        public boolean isTerminal() {
            return this == SUCCEEDED || this == FAILED || this == CANCELLED || this == TIMED_OUT;
        }
    }

    /**
     * Thread-local handle available to running tools for cooperative cancellation,
     * progress notifications, and incremental output streaming.
     */
    public interface ExecutionContext {
        void reportProgress(double progress, Double total, String message);
        void appendOutput(String chunk);
        boolean isCancelled();
        void checkCancelled() throws InterruptedException;
    }

    private static final ThreadLocal<ExecutionContext> CURRENT_CONTEXT = new ThreadLocal<ExecutionContext>();

    public static ExecutionContext currentContext() {
        return CURRENT_CONTEXT.get();
    }

    public static void emitProgress(double progress, Double total, String message) {
        ExecutionContext ctx = CURRENT_CONTEXT.get();
        if (ctx != null) ctx.reportProgress(progress, total, message);
    }

    public static void emitOutput(String chunk) {
        ExecutionContext ctx = CURRENT_CONTEXT.get();
        if (ctx != null && chunk != null && !chunk.isEmpty()) ctx.appendOutput(chunk);
    }

    public static void checkCancelledNow() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Interrupted");
        }
        ExecutionContext ctx = CURRENT_CONTEXT.get();
        if (ctx != null) ctx.checkCancelled();
    }

    private static final class InFlightCall {
        final String key;
        final String rpcIdKey;
        final String sessionId;
        final String toolName;
        final Object progressToken;
        final long startedAt = System.currentTimeMillis();
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile Future<?> future;
        volatile double progress = 0.0;
        volatile Double progressTotal = null;
        volatile String progressMessage = "running";
        volatile long lastProgressSentAt = 0L;

        InFlightCall(String key, String rpcIdKey, String sessionId, String toolName, Object progressToken) {
            this.key = key;
            this.rpcIdKey = rpcIdKey;
            this.sessionId = sessionId;
            this.toolName = toolName;
            this.progressToken = progressToken;
        }
    }

    public static final class AsyncTask {
        public final String id;
        public final String tool;
        public final String sessionId;
        public final String originRpcIdKey;
        public final Object progressToken;
        public final boolean untrusted;
        public final long createdAt = System.currentTimeMillis();
        public final long maxRunMs;
        public volatile long startedAt = 0L;
        public volatile long finishedAt = 0L;
        public volatile long expiresAt = 0L;
        public volatile TaskState state = TaskState.QUEUED;
        public volatile double progress = 0.0;
        public volatile Double progressTotal = null;
        public volatile String progressMessage = "queued";
        public volatile long lastProgressSentAt = 0L;
        public volatile String resultText;
        public volatile String errorCode;
        public volatile Boolean retryable;
        public volatile String errorMessage;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile Future<?> future;

        private final Object outputLock = new Object();
        private final StringBuilder outputBuf = new StringBuilder();
        private long droppedChars = 0L;
        private static final int MAX_BUFFER_CHARS = 2 * 1024 * 1024;

        AsyncTask(String id, String tool, String sessionId, String originRpcIdKey,
                  Object progressToken, boolean untrusted, long maxRunMs) {
            this.id = id;
            this.tool = tool;
            this.sessionId = sessionId;
            this.originRpcIdKey = originRpcIdKey;
            this.progressToken = progressToken;
            this.untrusted = untrusted;
            this.maxRunMs = maxRunMs;
        }

        void appendOutput(String chunk) {
            if (chunk == null || chunk.isEmpty()) return;
            String clean = untrusted ? McpEnvelope.sanitizeUntrustedText(chunk) : chunk;
            synchronized (outputLock) {
                outputBuf.append(clean);
                if (outputBuf.length() > MAX_BUFFER_CHARS) {
                    int drop = outputBuf.length() - MAX_BUFFER_CHARS;
                    outputBuf.delete(0, drop);
                    droppedChars += drop;
                }
            }
        }

        Map<String, Object> readOutputDelta(long requestedOffset, int limit) {
            synchronized (outputLock) {
                long totalProduced = droppedChars + outputBuf.length();
                long effectiveOffset = Math.max(requestedOffset, droppedChars);
                if (effectiveOffset > totalProduced) effectiveOffset = totalProduced;
                int startIdx = (int) (effectiveOffset - droppedChars);
                int endIdx = Math.min(outputBuf.length(), startIdx + Math.max(256, limit));
                String delta = outputBuf.substring(startIdx, endIdx);
                long nextOff = droppedChars + endIdx;

                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("outputDelta", delta);
                out.put("offset", effectiveOffset);
                out.put("nextOffset", nextOff);
                out.put("totalOutputChars", totalProduced);
                out.put("hasMoreOutput", nextOff < totalProduced);
                if (requestedOffset < droppedChars) {
                    out.put("droppedBeforeOffset", droppedChars);
                }
                return out;
            }
        }

        long totalOutputLength() {
            synchronized (outputLock) {
                return droppedChars + outputBuf.length();
            }
        }
    }

    private final McpConfig config;
    private final McpSessionManager sessionManager;
    private final ThreadPoolExecutor toolExecutor;
    private final ThreadPoolExecutor taskExecutor;
    private final ConcurrentHashMap<String, InFlightCall> inFlight = new ConcurrentHashMap<String, InFlightCall>();
    private final ConcurrentHashMap<String, AsyncTask> tasks = new ConcurrentHashMap<String, AsyncTask>();

    public McpTaskManager(McpConfig config, McpSessionManager sessionManager) {
        this.config = config;
        this.sessionManager = sessionManager;
        this.toolExecutor = new ThreadPoolExecutor(
                Math.max(1, config.getToolCoreThreads()),
                Math.max(1, config.getToolMaxThreads()),
                60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(Math.max(1, config.getToolQueueCapacity())),
                namedDaemonFactory("gsl5-mcp-tool-")
        );
        this.toolExecutor.allowCoreThreadTimeOut(true);

        this.taskExecutor = new ThreadPoolExecutor(
                Math.max(1, config.getTaskCoreThreads()),
                Math.max(1, config.getTaskMaxThreads()),
                60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(Math.max(1, config.getTaskQueueCapacity())),
                namedDaemonFactory("gsl5-mcp-task-")
        );
        this.taskExecutor.allowCoreThreadTimeOut(true);
    }

    private static ThreadFactory namedDaemonFactory(final String prefix) {
        final AtomicInteger seq = new AtomicInteger(1);
        return new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, prefix + seq.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        };
    }

    /**
     * Execute a synchronous tool call on the bounded tool pool with timeout & cancellation support.
     */
    public <T> T executeSync(final String sessionId, final Object rpcId, final Object progressToken,
                             final String toolName, long requestedTimeoutMs, final Callable<T> work) {
        long timeoutMs = resolveTimeoutMs(requestedTimeoutMs);
        String rpcKey = rpcId != null ? String.valueOf(rpcId) : UUID.randomUUID().toString();
        String callKey = makeCallKey(sessionId, rpcKey);
        final InFlightCall call = new InFlightCall(callKey, rpcKey, sessionId, toolName, progressToken);
        inFlight.put(callKey, call);

        Future<T> future;
        try {
            future = toolExecutor.submit(new Callable<T>() {
                @Override
                public T call() throws Exception {
                    ExecutionContext ctx = new ExecutionContext() {
                        @Override
                        public void reportProgress(double progress, Double total, String message) {
                            call.progress = progress;
                            call.progressTotal = total;
                            call.progressMessage = message != null ? message : "";
                            if (call.progressToken != null && call.sessionId != null) {
                                call.lastProgressSentAt = System.currentTimeMillis();
                                sessionManager.pushProgressNotification(
                                        call.sessionId, call.progressToken, progress, total, call.progressMessage);
                            }
                        }

                        @Override
                        public void appendOutput(String chunk) {
                            // No-op for sync calls
                        }

                        @Override
                        public boolean isCancelled() {
                            return call.cancelled.get() || Thread.currentThread().isInterrupted();
                        }

                        @Override
                        public void checkCancelled() throws InterruptedException {
                            if (isCancelled()) throw new InterruptedException("Request cancelled");
                        }
                    };
                    CURRENT_CONTEXT.set(ctx);
                    try {
                        ctx.checkCancelled();
                        return work.call();
                    } finally {
                        CURRENT_CONTEXT.remove();
                    }
                }
            });
        } catch (RejectedExecutionException ree) {
            inFlight.remove(callKey, call);
            throw McpToolException.busy("Tool execution pool is full (max concurrency/queue reached); retry later.");
        }

        call.future = future;
        if (call.cancelled.get()) {
            future.cancel(true);
        }

        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            future.cancel(true);
            throw McpToolException.timeout("Tool '" + toolName + "' timed out after " + timeoutMs
                    + "ms (consider mcp_task_start or async=true for slow operations)");
        } catch (CancellationException ce) {
            throw McpToolException.cancelled("Tool '" + toolName + "' was cancelled by client");
        } catch (InterruptedException ie) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw McpToolException.cancelled("Tool '" + toolName + "' was interrupted");
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (call.cancelled.get()) {
                throw McpToolException.cancelled("Tool '" + toolName + "' was cancelled by client");
            }
            throw McpToolException.classify(cause != null ? cause : ee);
        } finally {
            inFlight.remove(callKey, call);
        }
    }

    /**
     * Handle MCP notifications/cancelled: interrupt matching in-flight Future(s).
     */
    public boolean cancelInFlight(String sessionId, Object rpcId, String reason) {
        if (rpcId == null) return false;
        String rpcKey = String.valueOf(rpcId);
        boolean cancelledAny = false;

        if (sessionId != null && !sessionId.isEmpty()) {
            InFlightCall exact = inFlight.get(makeCallKey(sessionId, rpcKey));
            if (exact != null) {
                exact.cancelled.set(true);
                Future<?> f = exact.future;
                if (f != null) f.cancel(true);
                cancelledAny = true;
            }
        }
        if (!cancelledAny) {
            for (InFlightCall call : inFlight.values()) {
                if (rpcKey.equals(call.rpcIdKey)
                        && (sessionId == null || sessionId.isEmpty() || sessionId.equals(call.sessionId))) {
                    call.cancelled.set(true);
                    Future<?> f = call.future;
                    if (f != null) f.cancel(true);
                    cancelledAny = true;
                }
            }
        }
        // Also cancel any async task originated by this requestId if still active
        for (AsyncTask t : tasks.values()) {
            if (!t.state.isTerminal() && rpcKey.equals(t.originRpcIdKey)
                    && (sessionId == null || sessionId.isEmpty() || sessionId.equals(t.sessionId))) {
                if (cancelTaskInternal(t, reason)) {
                    cancelledAny = true;
                }
            }
        }
        return cancelledAny;
    }

    /**
     * Cancel all in-flight calls belonging to a terminated session (e.g. DELETE /mcp).
     */
    public int cancelSessionCalls(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return 0;
        int count = 0;
        for (InFlightCall call : inFlight.values()) {
            if (sessionId.equals(call.sessionId)) {
                call.cancelled.set(true);
                Future<?> f = call.future;
                if (f != null) f.cancel(true);
                count++;
            }
        }
        return count;
    }

    /**
     * Submit an async task onto the bounded async task pool.
     */
    public AsyncTask submitTask(final String sessionId, final Object originRpcId, final Object progressToken,
                                final String tool, final boolean untrusted, long requestedMaxRunMs,
                                final Callable<String> work) {
        cleanupExpiredTasks();
        enforceTaskCapacity();

        final String taskId = "tsk_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        long maxRun = requestedMaxRunMs > 0
                ? Math.min(requestedMaxRunMs, config.getTaskMaxRunMs())
                : config.getTaskMaxRunMs();
        Object effectiveToken = progressToken != null ? progressToken : taskId;
        final AsyncTask task = new AsyncTask(
                taskId, tool, sessionId,
                originRpcId != null ? String.valueOf(originRpcId) : null,
                effectiveToken, untrusted, maxRun);
        tasks.put(taskId, task);

        try {
            Future<?> f = taskExecutor.submit(new Runnable() {
                @Override
                public void run() {
                    if (task.cancelled.get() || task.state == TaskState.CANCELLED) {
                        finalizeTask(task, TaskState.CANCELLED, null, McpToolException.CANCELLED, false, "Cancelled before start");
                        return;
                    }
                    task.startedAt = System.currentTimeMillis();
                    task.state = TaskState.RUNNING;
                    task.progress = 1.0;
                    task.progressMessage = "running " + tool;

                    ExecutionContext ctx = new ExecutionContext() {
                        @Override
                        public void reportProgress(double progress, Double total, String message) {
                            task.progress = progress;
                            task.progressTotal = total;
                            task.progressMessage = message != null ? message : "";
                            if (task.sessionId != null && task.progressToken != null) {
                                task.lastProgressSentAt = System.currentTimeMillis();
                                sessionManager.pushProgressNotification(
                                        task.sessionId, task.progressToken, progress, total, task.progressMessage);
                            }
                        }

                        @Override
                        public void appendOutput(String chunk) {
                            task.appendOutput(chunk);
                        }

                        @Override
                        public boolean isCancelled() {
                            return task.cancelled.get() || Thread.currentThread().isInterrupted();
                        }

                        @Override
                        public void checkCancelled() throws InterruptedException {
                            if (isCancelled()) throw new InterruptedException("Task cancelled");
                        }
                    };
                    CURRENT_CONTEXT.set(ctx);
                    try {
                        ctx.checkCancelled();
                        String result = work.call();
                        if (task.cancelled.get()) {
                            finalizeTask(task, TaskState.CANCELLED, null, McpToolException.CANCELLED, false, "Task cancelled");
                        } else {
                            task.progress = 100.0;
                            task.progressTotal = 100.0;
                            task.progressMessage = "completed";
                            if (result != null && task.totalOutputLength() == 0) {
                                task.appendOutput(result);
                            }
                            finalizeTask(task, TaskState.SUCCEEDED, result != null ? result : "", null, null, null);
                        }
                    } catch (InterruptedException ie) {
                        TaskState target = task.state == TaskState.TIMED_OUT ? TaskState.TIMED_OUT : TaskState.CANCELLED;
                        String code = target == TaskState.TIMED_OUT ? McpToolException.TIMEOUT : McpToolException.CANCELLED;
                        finalizeTask(task, target, null, code, target == TaskState.TIMED_OUT,
                                target == TaskState.TIMED_OUT ? "Task timed out" : "Task cancelled");
                    } catch (Throwable t) {
                        if (task.cancelled.get() || task.state == TaskState.CANCELLED) {
                            finalizeTask(task, TaskState.CANCELLED, null, McpToolException.CANCELLED, false, "Task cancelled");
                        } else if (task.state == TaskState.TIMED_OUT) {
                            finalizeTask(task, TaskState.TIMED_OUT, null, McpToolException.TIMEOUT, true, "Task timed out");
                        } else {
                            McpToolException classified = McpToolException.classify(t);
                            finalizeTask(task, TaskState.FAILED, null, classified.getErrorCode(),
                                    classified.isRetryable(), classified.getMessage());
                        }
                    } finally {
                        CURRENT_CONTEXT.remove();
                        if (task.sessionId != null && task.progressToken != null) {
                            sessionManager.pushProgressNotification(
                                    task.sessionId, task.progressToken, task.progress, task.progressTotal,
                                    "task " + task.id + " " + task.state.name().toLowerCase());
                        }
                    }
                }
            });
            task.future = f;
            if (task.cancelled.get()) {
                f.cancel(true);
            }
            return task;
        } catch (RejectedExecutionException ree) {
            tasks.remove(taskId, task);
            throw McpToolException.busy("Async task queue is full; poll or cancel existing tasks first.");
        }
    }

    private void finalizeTask(AsyncTask task, TaskState finalState, String resultText,
                              String errorCode, Boolean retryable, String errorMessage) {
        long now = System.currentTimeMillis();
        if (task.startedAt == 0L) task.startedAt = now;
        task.finishedAt = now;
        task.expiresAt = now + config.getTaskResultTtlMs();
        task.resultText = resultText;
        task.errorCode = errorCode;
        task.retryable = retryable;
        task.errorMessage = errorMessage;
        task.state = finalState;
    }

    public AsyncTask getTask(String taskId) {
        if (taskId == null || taskId.trim().isEmpty()) return null;
        AsyncTask t = tasks.get(taskId.trim());
        if (t == null) return null;
        if (t.state.isTerminal() && t.expiresAt > 0 && System.currentTimeMillis() > t.expiresAt) {
            tasks.remove(t.id, t);
            return null;
        }
        return t;
    }

    public Map<String, Object> pollTask(String taskId, long offset, int limit, McpOutputPager pager) {
        AsyncTask t = getTask(taskId);
        if (t == null) {
            throw McpToolException.notFound("Async task not found or expired: " + taskId);
        }
        long now = System.currentTimeMillis();
        long elapsed = t.state.isTerminal() && t.finishedAt > 0
                ? (t.finishedAt - t.createdAt)
                : (now - t.createdAt);

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("taskId", t.id);
        data.put("tool", t.tool);
        data.put("status", t.state.name());
        data.put("progress", t.progress);
        if (t.progressTotal != null) data.put("progressTotal", t.progressTotal);
        data.put("progressMessage", t.progressMessage);
        data.put("elapsedMs", elapsed);
        data.put("createdAt", t.createdAt);
        if (t.startedAt > 0) data.put("startedAt", t.startedAt);
        if (t.finishedAt > 0) data.put("finishedAt", t.finishedAt);
        if (t.expiresAt > 0) data.put("expiresAt", t.expiresAt);

        int effectiveLimit = limit > 0 ? Math.min(limit, config.getMaxPageChars()) : config.getDefaultPageChars();
        Map<String, Object> delta = t.readOutputDelta(Math.max(0L, offset), effectiveLimit);
        data.putAll(delta);

        if (t.state == TaskState.SUCCEEDED) {
            if (t.resultText != null && t.resultText.length() > effectiveLimit && offset == 0 && pager != null) {
                McpOutputPager.PageView pv = pager.paginate(t.tool, t.resultText, t.untrusted, effectiveLimit);
                data.put("result", pv.data);
                data.put("resultTruncated", pv.truncated);
                data.put("resultNextCursor", pv.nextCursor);
            } else {
                String clean = t.untrusted ? McpEnvelope.sanitizeUntrustedText(t.resultText) : t.resultText;
                data.put("result", t.untrusted ? McpEnvelope.wrapUntrustedData(clean, false, null) : clean);
            }
        } else if (t.state == TaskState.FAILED || t.state == TaskState.CANCELLED || t.state == TaskState.TIMED_OUT) {
            data.put("errorCode", t.errorCode);
            data.put("retryable", Boolean.TRUE.equals(t.retryable));
            data.put("errorMessage", t.errorMessage);
        }
        return data;
    }

    public List<Map<String, Object>> listTasks() {
        cleanupExpiredTasks();
        List<AsyncTask> list = new ArrayList<AsyncTask>(tasks.values());
        list.sort(new Comparator<AsyncTask>() {
            @Override
            public int compare(AsyncTask a, AsyncTask b) {
                return Long.compare(b.createdAt, a.createdAt);
            }
        });
        long now = System.currentTimeMillis();
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(list.size());
        for (AsyncTask t : list) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("taskId", t.id);
            row.put("tool", t.tool);
            row.put("status", t.state.name());
            row.put("progress", t.progress);
            row.put("elapsedMs", (t.state.isTerminal() && t.finishedAt > 0 ? t.finishedAt : now) - t.createdAt);
            row.put("outputChars", t.totalOutputLength());
            if (t.expiresAt > 0) row.put("expiresAt", t.expiresAt);
            out.add(row);
        }
        return out;
    }

    public Map<String, Object> cancelTask(String taskId, String reason) {
        AsyncTask t = getTask(taskId);
        if (t == null) {
            throw McpToolException.notFound("Async task not found or expired: " + taskId);
        }
        boolean cancelledNow = cancelTaskInternal(t, reason);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("taskId", t.id);
        res.put("tool", t.tool);
        res.put("status", t.state.name());
        res.put("cancelled", cancelledNow);
        return res;
    }

    private boolean cancelTaskInternal(AsyncTask t, String reason) {
        if (t.state.isTerminal()) return false;
        t.cancelled.set(true);
        t.progressMessage = reason != null ? ("cancelled: " + reason) : "cancelled";
        Future<?> f = t.future;
        boolean interrupted = false;
        if (f != null) {
            interrupted = f.cancel(true);
        }
        if (t.state == TaskState.QUEUED || interrupted) {
            finalizeTask(t, TaskState.CANCELLED, null, McpToolException.CANCELLED, false,
                    reason != null ? reason : "Cancelled by client");
        }
        return true;
    }

    /**
     * Periodic maintenance called by shared ScheduledExecutorService:
     *  1. Emits notifications/progress for running calls/tasks with progressToken
     *  2. Enforces maxRunMs on runaway async tasks
     *  3. Evicts expired terminal tasks (TTL memory leak prevention)
     */
    public void tickProgressAndCleanup() {
        long now = System.currentTimeMillis();
        long progressEvery = config.getProgressIntervalMs();

        // Sync in-flight progress heartbeats
        for (InFlightCall call : inFlight.values()) {
            if (call.progressToken != null && call.sessionId != null
                    && (now - call.lastProgressSentAt >= progressEvery)) {
                call.lastProgressSentAt = now;
                long elapsed = now - call.startedAt;
                sessionManager.pushProgressNotification(
                        call.sessionId, call.progressToken, call.progress, call.progressTotal,
                        call.toolName + " " + call.progressMessage + " (" + elapsed + "ms)");
            }
        }

        // Async task progress heartbeats + runaway timeouts + TTL expiry
        for (AsyncTask t : new ArrayList<AsyncTask>(tasks.values())) {
            if (t.state == TaskState.RUNNING) {
                if (t.startedAt > 0 && now - t.startedAt > t.maxRunMs) {
                    t.state = TaskState.TIMED_OUT;
                    Future<?> f = t.future;
                    if (f != null) f.cancel(true);
                    finalizeTask(t, TaskState.TIMED_OUT, null, McpToolException.TIMEOUT, true,
                            "Async task timed out after " + t.maxRunMs + "ms");
                    continue;
                }
                if (t.sessionId != null && t.progressToken != null
                        && (now - t.lastProgressSentAt >= progressEvery)) {
                    t.lastProgressSentAt = now;
                    long elapsed = now - t.startedAt;
                    sessionManager.pushProgressNotification(
                            t.sessionId, t.progressToken, t.progress, t.progressTotal,
                            "task " + t.id + " (" + t.tool + ") " + t.progressMessage + " [" + elapsed + "ms]");
                }
            } else if (t.state.isTerminal() && t.expiresAt > 0 && now > t.expiresAt) {
                tasks.remove(t.id, t);
            }
        }
    }

    public int cleanupExpiredTasks() {
        long now = System.currentTimeMillis();
        int removed = 0;
        for (AsyncTask t : new ArrayList<AsyncTask>(tasks.values())) {
            if (t.state.isTerminal() && t.expiresAt > 0 && now > t.expiresAt) {
                if (tasks.remove(t.id, t)) removed++;
            }
        }
        return removed;
    }

    private void enforceTaskCapacity() {
        int cap = Math.max(1, config.getMaxRetainedTasks());
        if (tasks.size() < cap) return;
        // Evict oldest finished tasks first
        List<AsyncTask> finished = new ArrayList<AsyncTask>();
        for (AsyncTask t : tasks.values()) {
            if (t.state.isTerminal()) finished.add(t);
        }
        finished.sort(new Comparator<AsyncTask>() {
            @Override
            public int compare(AsyncTask a, AsyncTask b) {
                return Long.compare(a.finishedAt, b.finishedAt);
            }
        });
        for (AsyncTask f : finished) {
            if (tasks.size() < cap) break;
            tasks.remove(f.id, f);
        }
        if (tasks.size() >= cap) {
            throw McpToolException.busy("Active async task limit reached (" + cap + "); wait for or cancel running tasks.");
        }
    }

    private long resolveTimeoutMs(long requested) {
        long def = config.getDefaultToolTimeoutMs();
        long max = config.getMaxToolTimeoutMs();
        if (requested <= 0) return def;
        return Math.max(500L, Math.min(max, requested));
    }

    private static String makeCallKey(String sessionId, String rpcKey) {
        return (sessionId != null ? sessionId : "_") + ":" + rpcKey;
    }

    public void shutdown() {
        for (InFlightCall call : inFlight.values()) {
            call.cancelled.set(true);
            Future<?> f = call.future;
            if (f != null) f.cancel(true);
        }
        inFlight.clear();
        for (AsyncTask t : tasks.values()) {
            if (!t.state.isTerminal()) {
                cancelTaskInternal(t, "Server shutting down");
            }
        }
        toolExecutor.shutdownNow();
        taskExecutor.shutdownNow();
    }

    // ---- Metrics ----
    public int getInFlightCount() { return inFlight.size(); }
    public int getToolPoolActiveCount() { return toolExecutor.getActiveCount(); }
    public int getToolPoolSize() { return toolExecutor.getPoolSize(); }
    public int getToolQueueDepth() { return toolExecutor.getQueue().size(); }
    public int getTaskPoolActiveCount() { return taskExecutor.getActiveCount(); }
    public int getTaskQueueDepth() { return taskExecutor.getQueue().size(); }
    public int getTotalCachedTasks() { return tasks.size(); }
    public int getActiveTaskCount() {
        int active = 0;
        for (AsyncTask t : tasks.values()) {
            if (!t.state.isTerminal()) active++;
        }
        return active;
    }
}
