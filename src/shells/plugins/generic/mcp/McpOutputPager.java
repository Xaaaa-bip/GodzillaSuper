package shells.plugins.generic.mcp;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Short-TTL, size-bounded server-side output pagination cache.
 * Replaces destructive hard truncation: returns head chunk + tail summary + nextOffset + nextCursor
 * so critical trailing errors/stacktraces are never lost.
 */
public final class McpOutputPager {

    private static final class PageEntry {
        final String pageId;
        final String tool;
        final String fullText;
        final boolean untrusted;
        final long byteSize;
        final long createdAt;
        volatile long expiresAt;

        PageEntry(String pageId, String tool, String fullText, boolean untrusted, long ttlMs) {
            this.pageId = pageId;
            this.tool = tool;
            this.fullText = fullText;
            this.untrusted = untrusted;
            this.byteSize = (long) fullText.length() * 2L;
            this.createdAt = System.currentTimeMillis();
            this.expiresAt = this.createdAt + ttlMs;
        }
    }

    public static final class PageView {
        public final boolean truncated;
        public final String nextCursor;
        public final Integer nextOffset;
        public final Map<String, Object> data;
        public final int totalLength;

        PageView(boolean truncated, String nextCursor, Integer nextOffset, Map<String, Object> data, int totalLength) {
            this.truncated = truncated;
            this.nextCursor = nextCursor;
            this.nextOffset = nextOffset;
            this.data = data;
            this.totalLength = totalLength;
        }
    }

    private final McpConfig config;
    private final LinkedHashMap<String, PageEntry> cache = new LinkedHashMap<String, PageEntry>(32, 0.75f, true);
    private long totalBytes = 0L;

    public McpOutputPager(McpConfig config) {
        this.config = config;
    }

    /**
     * Paginate output if it exceeds pageSize. Always returns head + tailSummary + nextOffset when truncated.
     */
    public PageView paginate(String tool, String rawText, boolean untrusted, int requestedPageChars) {
        String text = rawText == null ? "" : (untrusted ? McpEnvelope.sanitizeUntrustedText(rawText) : rawText);
        int pageSize = clampPageSize(requestedPageChars);
        int totalLen = text.length();

        if (totalLen <= pageSize) {
            Map<String, Object> data;
            if (untrusted) {
                data = McpEnvelope.wrapUntrustedData(text, false, null);
            } else {
                data = new LinkedHashMap<String, Object>();
                data.put("output", text);
            }
            data.put("totalLength", totalLen);
            return new PageView(false, null, null, data, totalLen);
        }

        String pageId = "pg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        putEntry(new PageEntry(pageId, tool, text, untrusted, config.getOutputPageTtlMs()));

        String head = text.substring(0, pageSize);
        int tailLen = Math.min(config.getTailSummaryChars(), Math.max(0, totalLen - pageSize));
        String tailSummary = tailLen > 0 ? text.substring(totalLen - tailLen) : "";
        int nextOffset = pageSize;
        String nextCursor = pageId + ":" + nextOffset;

        Map<String, Object> pageMeta = new LinkedHashMap<String, Object>();
        pageMeta.put("output", head);
        pageMeta.put("tailSummary", tailSummary);
        pageMeta.put("offset", 0);
        pageMeta.put("chunkLength", head.length());
        pageMeta.put("nextOffset", nextOffset);
        pageMeta.put("totalLength", totalLen);
        pageMeta.put("remaining", totalLen - nextOffset);
        pageMeta.put("pageId", pageId);
        pageMeta.put("pageHint", "Output exceeded " + pageSize + " chars; call mcp_output_page with cursor='" + nextCursor + "' to read more.");

        Map<String, Object> data = untrusted
                ? McpEnvelope.wrapUntrustedData(head, true, pageMeta)
                : pageMeta;
        return new PageView(true, nextCursor, nextOffset, data, totalLen);
    }

    /**
     * Fetch a subsequent slice by cursor ("pg_xxx:offset" or "pg_xxx") with optional offset/limit override.
     */
    public PageView fetchPage(String cursor, Integer offsetOverride, Integer limitOverride) {
        if (cursor == null || cursor.trim().isEmpty()) {
            throw McpToolException.invalidParam("Missing required parameter: cursor");
        }
        String trimmed = cursor.trim();
        String pageId = trimmed;
        int offset = 0;
        int colon = trimmed.indexOf(':');
        if (colon > 0) {
            pageId = trimmed.substring(0, colon);
            try {
                offset = Integer.parseInt(trimmed.substring(colon + 1));
            } catch (Exception e) {
                throw McpToolException.invalidParam("Invalid cursor offset: " + cursor);
            }
        }
        if (offsetOverride != null) {
            offset = offsetOverride.intValue();
        }
        if (offset < 0) {
            throw McpToolException.invalidParam("offset must be >= 0");
        }

        PageEntry entry = getEntry(pageId);
        if (entry == null) {
            throw McpToolException.notFound("Output page expired or not found: " + pageId);
        }

        int pageSize = clampPageSize(limitOverride != null ? limitOverride.intValue() : config.getDefaultPageChars());
        String text = entry.fullText;
        int totalLen = text.length();
        if (offset > totalLen) offset = totalLen;
        int end = Math.min(totalLen, offset + pageSize);
        String chunk = text.substring(offset, end);
        boolean hasMore = end < totalLen;
        Integer nextOffset = hasMore ? Integer.valueOf(end) : null;
        String nextCursor = hasMore ? (pageId + ":" + end) : null;

        Map<String, Object> pageMeta = new LinkedHashMap<String, Object>();
        pageMeta.put("tool", entry.tool);
        pageMeta.put("output", chunk);
        pageMeta.put("offset", offset);
        pageMeta.put("chunkLength", chunk.length());
        pageMeta.put("nextOffset", nextOffset);
        pageMeta.put("totalLength", totalLen);
        pageMeta.put("remaining", Math.max(0, totalLen - end));
        pageMeta.put("pageId", pageId);
        if (hasMore) {
            int tailLen = Math.min(config.getTailSummaryChars(), totalLen - end);
            pageMeta.put("tailSummary", text.substring(totalLen - tailLen));
        }

        Map<String, Object> data = entry.untrusted
                ? McpEnvelope.wrapUntrustedData(chunk, true, pageMeta)
                : pageMeta;
        return new PageView(hasMore, nextCursor, nextOffset, data, totalLen);
    }

    private int clampPageSize(int requested) {
        if (requested <= 0) return config.getDefaultPageChars();
        return Math.max(512, Math.min(config.getMaxPageChars(), requested));
    }

    private synchronized void putEntry(PageEntry entry) {
        evictExpiredLocked(System.currentTimeMillis());
        // If single entry is larger than total cap, keep bounded by truncating storage cap only if huge (> maxCachedPageBytes)
        long cap = config.getMaxCachedPageBytes();
        while (!cache.isEmpty() && (cache.size() >= config.getMaxCachedPages() || totalBytes + entry.byteSize > cap)) {
            Iterator<Map.Entry<String, PageEntry>> it = cache.entrySet().iterator();
            if (!it.hasNext()) break;
            PageEntry eldest = it.next().getValue();
            it.remove();
            totalBytes = Math.max(0L, totalBytes - eldest.byteSize);
        }
        if (entry.byteSize <= cap) {
            cache.put(entry.pageId, entry);
            totalBytes += entry.byteSize;
        }
    }

    private synchronized PageEntry getEntry(String pageId) {
        long now = System.currentTimeMillis();
        PageEntry e = cache.get(pageId);
        if (e == null) return null;
        if (e.expiresAt <= now) {
            cache.remove(pageId);
            totalBytes = Math.max(0L, totalBytes - e.byteSize);
            return null;
        }
        e.expiresAt = now + config.getOutputPageTtlMs();
        return e;
    }

    public synchronized int cleanupExpired() {
        return evictExpiredLocked(System.currentTimeMillis());
    }

    private int evictExpiredLocked(long now) {
        int removed = 0;
        Iterator<Map.Entry<String, PageEntry>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            PageEntry e = it.next().getValue();
            if (e.expiresAt <= now) {
                it.remove();
                totalBytes = Math.max(0L, totalBytes - e.byteSize);
                removed++;
            }
        }
        return removed;
    }

    public synchronized int size() {
        return cache.size();
    }

    public synchronized void clear() {
        cache.clear();
        totalBytes = 0L;
    }
}
