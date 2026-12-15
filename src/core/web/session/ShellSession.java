package core.web.session;

import core.Db;
import core.imp.Payload;
import core.shell.ShellEntity;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import util.Log;

/**
 * Runtime session wrapper around a single ShellEntity.
 * Serializes initialization per shellId and caches included remote bytecode modules.
 */
public final class ShellSession {

    public final String shellId;
    private final ReentrantLock initLock = new ReentrantLock();
    private final ConcurrentHashMap<String, String> includedModuleHashes = new ConcurrentHashMap<String, String>();
    private final ConcurrentHashMap<String, Object> pluginCache = new ConcurrentHashMap<String, Object>();

    private volatile ShellEntity entity;
    private volatile boolean initialized;
    private volatile String lastError;
    private volatile long lastAccessAt = System.currentTimeMillis();
    private volatile Map<String, Object> basicsSnapshot;

    public ShellSession(String shellId) {
        this.shellId = shellId;
    }

    public void touch() {
        this.lastAccessAt = System.currentTimeMillis();
    }

    public long getLastAccessAt() {
        return lastAccessAt;
    }

    public boolean isInitialized() {
        return initialized && entity != null
                && (entity.getPayloadModule() != null || DirectJdbcHelper.isDirectJdbc(entity));
    }

    public String getLastError() {
        return lastError;
    }

    public ShellEntity getEntity() {
        return entity;
    }

    public ShellEntity ensureInitialized() {
        touch();
        if (isInitialized()) {
            return entity;
        }
        initLock.lock();
        try {
            if (isInitialized()) {
                return entity;
            }
            ShellEntity fresh = Db.getOneShell(shellId);
            if (fresh == null) {
                this.lastError = "Shell not found: " + shellId;
                throw new IllegalArgumentException(this.lastError);
            }
            boolean directJdbc = DirectJdbcHelper.isDirectJdbc(fresh);
            if (directJdbc) {
                try {
                    Map<String, Object> info = DirectJdbcHelper.probeBasics(fresh);
                    this.entity = fresh;
                    this.initialized = true;
                    this.lastError = null;
                    this.includedModuleHashes.clear();
                    this.pluginCache.clear();
                    this.basicsSnapshot = info;
                    touch();
                    return fresh;
                } catch (Exception jdbcEx) {
                    String err = jdbcEx.getMessage() != null && !jdbcEx.getMessage().trim().isEmpty()
                            ? jdbcEx.getMessage() : "Direct JDBC connection failed";
                    this.lastError = err;
                    this.initialized = false;
                    throw new IllegalStateException(err, jdbcEx);
                }
            }
            boolean ok = fresh.initShellOpertion();
            if (!ok || fresh.getPayloadModule() == null) {
                String err = fresh.lastInitError != null && !fresh.lastInitError.trim().isEmpty()
                        ? fresh.lastInitError
                        : "Shell initialization failed";
                this.lastError = err;
                this.initialized = false;
                throw new IllegalStateException(err);
            }
            this.entity = fresh;
            this.initialized = true;
            this.lastError = null;
            this.includedModuleHashes.clear();
            this.pluginCache.clear();
            refreshBasicsSnapshot(fresh);
            touch();
            return fresh;
        } finally {
            initLock.unlock();
        }
    }

    public synchronized boolean ensureIncluded(String clsName, byte[] bytes) {
        ShellEntity sh = ensureInitialized();
        if (clsName == null || bytes == null) return false;
        String hash = sha256Hex(bytes);
        String existing = includedModuleHashes.get(clsName);
        if (hash.equals(existing)) {
            return true;
        }
        Payload p = sh.getPayloadModule();
        if (p == null) return false;
        boolean ok = p.include(clsName, bytes);
        if (ok) {
            includedModuleHashes.put(clsName, hash);
        }
        return ok;
    }

    private static String sha256Hex(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 failure", e);
        }
    }

    public void markIncluded(String clsName) {
        if (clsName != null) includedModuleHashes.put(clsName, "marked");
    }

    public void clearIncluded() {
        includedModuleHashes.clear();
    }

    @SuppressWarnings("unchecked")
    public <T> T getOrCreatePlugin(String key, java.util.function.Supplier<T> factory) {
        return (T) pluginCache.computeIfAbsent(key, k -> factory.get());
    }

    public Map<String, Object> refreshBasicsSnapshot(ShellEntity sh) {
        if (DirectJdbcHelper.isDirectJdbc(sh)) {
            try {
                Map<String, Object> info = DirectJdbcHelper.probeBasics(sh);
                this.basicsSnapshot = info;
                return info;
            } catch (Throwable e) {
                Map<String, Object> fallback = new LinkedHashMap<String, Object>();
                fallback.put("osInfo", "JDBC (" + DirectJdbcHelper.inferDbType(sh.getUrl()) + ")");
                fallback.put("basicsInfo", "Direct JDBC probe failed: " + e.getMessage());
                fallback.put("mode", "direct-jdbc");
                this.basicsSnapshot = fallback;
                return fallback;
            }
        }
        Payload p = sh.getPayloadModule();
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        if (p != null) {
            try { info.put("basicsInfo", safeStr(p.getBasicsInfo())); } catch (Throwable ignored) {}
            try { info.put("osInfo", safeStr(p.getOsInfo())); } catch (Throwable ignored) {}
            try { info.put("currentDir", safeStr(p.currentDir())); } catch (Throwable ignored) {}
            try { info.put("currentUser", safeStr(p.currentUserName())); } catch (Throwable ignored) {}
            try { info.put("tempDir", safeStr(p.getTempDirectory())); } catch (Throwable ignored) {}
            try { info.put("webDir", safeStr(p.getWebDir())); } catch (Throwable ignored) {}
            try { info.put("isWindows", p.isWindows()); } catch (Throwable ignored) {}
            try { info.put("isX64", p.isX64()); } catch (Throwable ignored) {}
            try { info.put("isAlive", p.isAlive()); } catch (Throwable ignored) {}
        }
        this.basicsSnapshot = info;
        return info;
    }

    public Map<String, Object> getBasicsSnapshot() {
        return basicsSnapshot;
    }

    public Map<String, Object> statusSummary() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("shellId", shellId);
        m.put("initialized", isInitialized());
        m.put("lastAccessAt", lastAccessAt);
        m.put("lastError", lastError);
        m.put("includedCount", includedModuleHashes.size());
        if (basicsSnapshot != null) {
            m.put("basics", basicsSnapshot);
        }
        return m;
    }

    public void closeQuietly() {
        initLock.lock();
        try {
            ShellEntity sh = this.entity;
            this.initialized = false;
            this.includedModuleHashes.clear();
            this.pluginCache.clear();
            this.basicsSnapshot = null;
            if (sh != null && sh.getPayloadModule() != null) {
                try {
                    sh.getPayloadModule().close();
                } catch (Throwable e) {
                    Log.error(e);
                }
            }
            this.entity = null;
        } finally {
            initLock.unlock();
        }
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }
}
