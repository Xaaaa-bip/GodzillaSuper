package shells.plugins.generic.mcp;

import core.shell.ShellEntity;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bounded LRU + idle-TTL cache for initialized ShellEntity instances,
 * with automatic error invalidation and per-shellId interruptible mutual exclusion
 * to prevent concurrent state/encoding corruption on the same shell session.
 */
public final class McpShellCache {

    private static final class CacheEntry {
        final String shellId;
        final ShellEntity shell;
        final long createdAt;
        volatile long lastUsedAt;

        CacheEntry(String shellId, ShellEntity shell, long now) {
            this.shellId = shellId;
            this.shell = shell;
            this.createdAt = now;
            this.lastUsedAt = now;
        }
    }

    private static final class RefLock {
        final ReentrantLock lock = new ReentrantLock(true);
        final AtomicInteger refs = new AtomicInteger(0);
    }

    private final McpConfig config;
    private final LinkedHashMap<String, CacheEntry> cache = new LinkedHashMap<String, CacheEntry>(32, 0.75f, true);
    private final ConcurrentHashMap<String, RefLock> shellLocks = new ConcurrentHashMap<String, RefLock>();

    public McpShellCache(McpConfig config) {
        this.config = config;
    }

    /**
     * Acquire the per-shellId lock interruptibly so timeouts and notifications/cancelled
     * wake waiters immediately instead of blocking forever.
     */
    public void lockShellInterruptibly(String shellId) throws InterruptedException {
        if (shellId == null || shellId.isEmpty()) return;
        RefLock entry = acquireLockRef(shellId);
        try {
            entry.lock.lockInterruptibly();
        } catch (InterruptedException ie) {
            releaseLockRef(shellId, entry);
            throw ie;
        }
    }

    public void unlockShell(String shellId) {
        if (shellId == null || shellId.isEmpty()) return;
        RefLock entry = shellLocks.get(shellId);
        if (entry != null) {
            try {
                if (entry.lock.isHeldByCurrentThread()) {
                    entry.lock.unlock();
                }
            } finally {
                releaseLockRef(shellId, entry);
            }
        }
    }

    private RefLock acquireLockRef(String shellId) {
        while (true) {
            RefLock existing = shellLocks.get(shellId);
            if (existing == null) {
                RefLock created = new RefLock();
                created.refs.set(1);
                RefLock prev = shellLocks.putIfAbsent(shellId, created);
                if (prev == null) return created;
                existing = prev;
            }
            int cur = existing.refs.get();
            if (cur > 0 && existing.refs.compareAndSet(cur, cur + 1)) {
                return existing;
            }
        }
    }

    private void releaseLockRef(String shellId, RefLock entry) {
        if (entry.refs.decrementAndGet() == 0) {
            shellLocks.remove(shellId, entry);
        }
    }

    /**
     * Run an operation serialized per shellId; automatically invalidates cached shell on I/O failure.
     */
    public <T> T withShellLock(String shellId, Callable<T> action) throws Exception {
        if (shellId == null || shellId.isEmpty()) {
            return action.call();
        }
        lockShellInterruptibly(shellId);
        try {
            return action.call();
        } catch (Throwable t) {
            if (shouldInvalidateOnError(t)) {
                invalidate(shellId);
            }
            if (t instanceof Exception) throw (Exception) t;
            if (t instanceof Error) throw (Error) t;
            throw new RuntimeException(t);
        } finally {
            unlockShell(shellId);
        }
    }

    public ShellEntity get(String shellId) {
        if (shellId == null) return null;
        ShellEntity expiredToClose = null;
        ShellEntity result = null;
        synchronized (cache) {
            CacheEntry entry = cache.get(shellId);
            if (entry != null) {
                long now = System.currentTimeMillis();
                if (now - entry.lastUsedAt > config.getShellCacheIdleTtlMs()
                        || entry.shell == null
                        || entry.shell.getPayloadModule() == null) {
                    cache.remove(shellId);
                    expiredToClose = entry.shell;
                } else {
                    entry.lastUsedAt = now;
                    result = entry.shell;
                }
            }
        }
        closeQuietly(expiredToClose);
        return result;
    }

    public void put(String shellId, ShellEntity shell) {
        if (shellId == null || shell == null) return;
        List<ShellEntity> toClose = new ArrayList<ShellEntity>();
        long now = System.currentTimeMillis();
        synchronized (cache) {
            CacheEntry prev = cache.put(shellId, new CacheEntry(shellId, shell, now));
            if (prev != null && prev.shell != shell) {
                toClose.add(prev.shell);
            }
            evictExpiredLocked(now, toClose);
            int max = Math.max(1, config.getShellCacheMaxEntries());
            while (cache.size() > max) {
                Iterator<Map.Entry<String, CacheEntry>> it = cache.entrySet().iterator();
                if (!it.hasNext()) break;
                Map.Entry<String, CacheEntry> eldest = it.next();
                if (shellId.equals(eldest.getKey())) {
                    if (!it.hasNext()) break;
                    eldest = it.next();
                }
                it.remove();
                toClose.add(eldest.getValue().shell);
            }
        }
        for (ShellEntity sh : toClose) {
            closeQuietly(sh);
        }
    }

    public void invalidate(String shellId) {
        if (shellId == null) return;
        ShellEntity removed = null;
        synchronized (cache) {
            CacheEntry entry = cache.remove(shellId);
            if (entry != null) removed = entry.shell;
        }
        closeQuietly(removed);
    }

    public void invalidateOnError(String shellId, Throwable error) {
        if (shellId == null) return;
        if (error == null || shouldInvalidateOnError(error)) {
            invalidate(shellId);
        }
    }

    public int cleanupExpired() {
        List<ShellEntity> toClose = new ArrayList<ShellEntity>();
        long now = System.currentTimeMillis();
        synchronized (cache) {
            evictExpiredLocked(now, toClose);
        }
        for (ShellEntity sh : toClose) {
            closeQuietly(sh);
        }
        return toClose.size();
    }

    public void clearAll() {
        List<ShellEntity> toClose = new ArrayList<ShellEntity>();
        synchronized (cache) {
            for (CacheEntry e : cache.values()) {
                toClose.add(e.shell);
            }
            cache.clear();
        }
        for (ShellEntity sh : toClose) {
            closeQuietly(sh);
        }
    }

    public int size() {
        synchronized (cache) {
            return cache.size();
        }
    }

    private void evictExpiredLocked(long now, List<ShellEntity> toClose) {
        long ttl = config.getShellCacheIdleTtlMs();
        Iterator<Map.Entry<String, CacheEntry>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            CacheEntry e = it.next().getValue();
            if (now - e.lastUsedAt > ttl || e.shell == null || e.shell.getPayloadModule() == null) {
                it.remove();
                toClose.add(e.shell);
            }
        }
    }

    private static boolean shouldInvalidateOnError(Throwable t) {
        if (t == null) return false;
        if (t instanceof McpToolException) {
            String code = ((McpToolException) t).getErrorCode();
            return McpToolException.IO_ERROR.equals(code)
                    || McpToolException.TIMEOUT.equals(code)
                    || McpToolException.INTERNAL_ERROR.equals(code);
        }
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth++ < 6) {
            if (cur instanceof IOException || cur instanceof NullPointerException) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null) {
                String low = msg.toLowerCase();
                if (low.contains("timeout") || low.contains("timed out") || low.contains("connection")
                        || low.contains("socket") || low.contains("reset") || low.contains("eof")
                        || msg.contains("初始化失败") || msg.contains("连接失败")) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static void closeQuietly(ShellEntity sh) {
        if (sh == null) return;
        try {
            if (sh.getPayloadModule() != null) {
                sh.getPayloadModule().close();
            }
        } catch (Throwable ignored) {
        }
    }
}
