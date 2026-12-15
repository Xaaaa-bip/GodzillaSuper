package core.web.session;

import core.shell.ShellEntity;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import util.Log;

/**
 * Concurrent pool of active ShellSession instances with idle TTL eviction.
 */
public final class ShellSessionManager {

    private final ConcurrentHashMap<String, ShellSession> sessions = new ConcurrentHashMap<String, ShellSession>();
    private final long idleTtlMs;
    private final ScheduledExecutorService reaper;

    public ShellSessionManager(int idleTtlMinutes) {
        this.idleTtlMs = Math.max(5, idleTtlMinutes) * 60_000L;
        this.reaper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "gsl5-web-session-reaper");
            t.setDaemon(true);
            return t;
        });
        this.reaper.scheduleAtFixedRate(this::evictIdleSessions, 60L, 60L, TimeUnit.SECONDS);
    }

    private static String canonicalShellId(String shellId) {
        if (shellId == null || shellId.isEmpty()) {
            throw new IllegalArgumentException("shellId is required");
        }
        if (!shellId.equals(shellId.trim())) {
            throw new IllegalArgumentException("Invalid shellId");
        }
        return shellId;
    }

    public ShellSession getOrCreate(String shellId) {
        String id = canonicalShellId(shellId);
        return sessions.computeIfAbsent(id, ShellSession::new);
    }

    public ShellEntity requireInitialized(String shellId) {
        return getOrCreate(shellId).ensureInitialized();
    }

    public ShellEntity requirePayloadInitialized(String shellId) {
        ShellEntity sh = requireInitialized(shellId);
        if (DirectJdbcHelper.isDirectJdbc(sh) || sh.getPayloadModule() == null) {
            throw new UnsupportedOperationException(
                    "Direct JDBC Database Shell does not support remote OS/File/Payload operations");
        }
        return sh;
    }

    public ShellSession getIfPresent(String shellId) {
        return shellId == null ? null : sessions.get(shellId.trim());
    }

    public Map<String, Object> testAndInit(String shellId) {
        String id = canonicalShellId(shellId);
        invalidate(id);
        ShellSession session = getOrCreate(id);
        ShellEntity sh = session.ensureInitialized();
        Map<String, Object> info = session.refreshBasicsSnapshot(sh);
        Map<String, Object> out = new LinkedHashMap<String, Object>(info);
        out.put("shellId", id);
        out.put("connected", true);
        return out;
    }

    public void invalidate(String shellId) {
        if (shellId == null) return;
        String id = shellId.trim();
        if (id.isEmpty() || !id.equals(shellId)) return;
        ShellSession removed = sessions.remove(id);
        if (removed != null) {
            removed.closeQuietly();
        }
    }

    public boolean isOnline(String shellId) {
        ShellSession s = sessions.get(shellId);
        return s != null && s.isInitialized();
    }

    public Map<String, Map<String, Object>> snapshotAll() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<String, Map<String, Object>>();
        for (Map.Entry<String, ShellSession> e : sessions.entrySet()) {
            out.put(e.getKey(), e.getValue().statusSummary());
        }
        return out;
    }

    private void evictIdleSessions() {
        try {
            long cutoff = System.currentTimeMillis() - idleTtlMs;
            for (Map.Entry<String, ShellSession> e : sessions.entrySet()) {
                ShellSession s = e.getValue();
                if (s.getLastAccessAt() < cutoff) {
                    if (sessions.remove(e.getKey(), s)) {
                        s.closeQuietly();
                        Log.log("[GSL5-WEB] Evicted idle shell session: " + e.getKey());
                    }
                }
            }
        } catch (Throwable t) {
            Log.error(t);
        }
    }

    public void invalidateAll() {
        for (String id : sessions.keySet()) {
            invalidate(id);
        }
    }

    public void shutdown() {
        reaper.shutdownNow();
        invalidateAll();
    }
}
