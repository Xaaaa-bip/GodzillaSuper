package shells.plugins.generic.mcp;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Structured request observability:
 *  - Unique per-request requestId generation
 *  - Thread-safe JSONL access logging (timestamp, requestId, session, tool, duration, bytes, errorCode, cancelled/timedOut)
 *  - Lightweight runtime counters for /health
 * Never logs Bearer tokens or secret headers.
 */
public final class McpObservability {

    public static final class RequestAudit {
        public final String requestId;
        public final long startedAtMs;
        public final String httpMethod;
        public final String path;
        public final String remoteAddr;
        public volatile int httpStatus = 200;
        public volatile String sessionId;
        public volatile String rpcMethod;
        public volatile String rpcId;
        public volatile String tool;
        public volatile int requestBytes;
        public volatile int responseBytes;
        public volatile boolean ok = true;
        public volatile String errorCode;
        public volatile Boolean retryable;
        public volatile boolean cancelled;
        public volatile boolean timedOut;

        RequestAudit(String requestId, String httpMethod, String path, String remoteAddr) {
            this.requestId = requestId;
            this.startedAtMs = System.currentTimeMillis();
            this.httpMethod = httpMethod;
            this.path = path;
            this.remoteAddr = remoteAddr;
        }
    }

    private final McpConfig config;
    private final long startedAtMs = System.currentTimeMillis();
    private final AtomicLong reqSeq = new AtomicLong(1);
    private final AtomicLong totalRequests = new AtomicLong(0);
    private final AtomicLong totalErrors = new AtomicLong(0);
    private final AtomicLong totalTimeouts = new AtomicLong(0);
    private final AtomicLong totalCancelled = new AtomicLong(0);
    private final Object logLock = new Object();

    public McpObservability(McpConfig config) {
        this.config = config;
    }

    public String nextRequestId() {
        long seq = reqSeq.getAndIncrement();
        long ts = System.currentTimeMillis() & 0xFFFFFFL;
        return String.format("req-%06x-%04d", ts, seq);
    }

    public RequestAudit beginRequest(String httpMethod, String path, String remoteAddr) {
        totalRequests.incrementAndGet();
        return new RequestAudit(nextRequestId(), httpMethod, path, remoteAddr);
    }

    public void finishRequest(RequestAudit audit) {
        if (audit == null) return;
        if (!audit.ok || audit.httpStatus >= 400) totalErrors.incrementAndGet();
        if (audit.timedOut) totalTimeouts.incrementAndGet();
        if (audit.cancelled) totalCancelled.incrementAndGet();

        long durationMs = Math.max(0L, System.currentTimeMillis() - audit.startedAtMs);
        Map<String, Object> record = new LinkedHashMap<String, Object>();
        record.put("ts", formatUtcIso(audit.startedAtMs));
        record.put("requestId", audit.requestId);
        record.put("httpMethod", audit.httpMethod);
        record.put("path", audit.path);
        record.put("status", audit.httpStatus);
        record.put("sessionId", audit.sessionId);
        record.put("rpcMethod", audit.rpcMethod);
        record.put("rpcId", audit.rpcId);
        record.put("tool", audit.tool);
        record.put("durationMs", durationMs);
        record.put("requestBytes", audit.requestBytes);
        record.put("responseBytes", audit.responseBytes);
        record.put("ok", audit.ok);
        record.put("errorCode", audit.errorCode);
        record.put("retryable", audit.retryable);
        record.put("cancelled", audit.cancelled);
        record.put("timedOut", audit.timedOut);
        record.put("remoteAddr", audit.remoteAddr);

        writeJsonlLine(McpJsonUtil.toJson(record));
    }

    private void writeJsonlLine(String line) {
        String logPath = config.getAccessLogPath();
        if (logPath == null || logPath.trim().isEmpty()) return;
        synchronized (logLock) {
            try {
                File f = new File(logPath);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                if (f.exists() && f.length() > config.getAccessLogMaxBytes()) {
                    File rotated = new File(logPath + ".1");
                    if (rotated.exists()) rotated.delete();
                    f.renameTo(rotated);
                }
                OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8);
                try {
                    w.write(line);
                    w.write('\n');
                    w.flush();
                } finally {
                    w.close();
                }
            } catch (Exception ignored) {
                // Access logging must never break MCP request serving
            }
        }
    }

    private static String formatUtcIso(long millis) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'");
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return fmt.format(new Date(millis));
    }

    public long getUptimeMs() { return Math.max(0L, System.currentTimeMillis() - startedAtMs); }
    public long getTotalRequests() { return totalRequests.get(); }
    public long getTotalErrors() { return totalErrors.get(); }
    public long getTotalTimeouts() { return totalTimeouts.get(); }
    public long getTotalCancelled() { return totalCancelled.get(); }
}
