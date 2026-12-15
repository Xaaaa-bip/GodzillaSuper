package core.web.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import core.Db;
import core.web.WebConfig;
import core.web.WebJson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import util.Log;
import util.functions;

/**
 * Authentication, PBKDF2 password hashing, stateless HS256 JWT tokens, and login rate-limiting.
 */
public final class AuthService {

    public static final class AuthResult {
        public final boolean success;
        public final boolean rateLimited;
        public final int retryAfterSeconds;
        public final int remainingAttempts;
        public final int maxAttempts;
        public final String token;
        public final String username;
        public final String role;
        public final String error;

        private AuthResult(boolean success, boolean rateLimited, int retryAfterSeconds,
                           int remainingAttempts, int maxAttempts,
                           String token, String username, String role, String error) {
            this.success = success;
            this.rateLimited = rateLimited;
            this.retryAfterSeconds = retryAfterSeconds;
            this.remainingAttempts = remainingAttempts;
            this.maxAttempts = maxAttempts;
            this.token = token;
            this.username = username;
            this.role = role;
            this.error = error;
        }
    }

    private static final class AttemptWindow {
        int failures;
        long windowStartMs;
        long lockedUntilMs;
    }

    private static final SecureRandom RNG = new SecureRandom();
    private static final int PBKDF2_ITERS = 600000;
    private static final String JWT_SECRET_SETTING_KEY = "web_jwt_secret";

    private static final String DUMMY_HASH = hashPassword("gsl5-dummy-" + System.nanoTime());

    private final WebConfig config;
    private final byte[] jwtSecretBytes;
    private final ConcurrentHashMap<String, AttemptWindow> loginAttempts = new ConcurrentHashMap<String, AttemptWindow>();

    public AuthService(WebConfig config) {
        this.config = config;
        this.jwtSecretBytes = resolveJwtSecret(config);
        bootstrapUsers();
    }

    private byte[] resolveJwtSecret(WebConfig cfg) {
        String secret = cfg.jwtSecret;
        if (secret == null || secret.trim().isEmpty()) {
            secret = Db.getSetingValue(JWT_SECRET_SETTING_KEY);
        }
        if (secret == null || secret.trim().isEmpty()) {
            byte[] rand = new byte[32];
            RNG.nextBytes(rand);
            secret = Base64.getUrlEncoder().withoutPadding().encodeToString(rand);
            Db.updateSetingKV(JWT_SECRET_SETTING_KEY, secret);
        }
        return secret.getBytes(StandardCharsets.UTF_8);
    }

    private void bootstrapUsers() {
        Db.ensureBaseTables();
        if (!config.configuredUsers.isEmpty()) {
            for (Map.Entry<String, String> e : config.configuredUsers.entrySet()) {
                upsertUser(e.getKey(), e.getValue(), "admin".equalsIgnoreCase(e.getKey()) ? "admin" : "operator", true);
            }
            return;
        }
        if (countUsers() == 0) {
            String genPass = randomPassword(16);
            upsertUser("admin", genPass, "admin", true);
            System.out.println("============================================================");
            System.out.println("[GSL5-WEB] Initial admin user created (change after login!):");
            System.out.println("[GSL5-WEB]   username: admin");
            System.out.println("[GSL5-WEB]   password: " + genPass);
            System.out.println("============================================================");
            Log.log("[GSL5-WEB] Initialized default admin account in web_users table.");
        }
    }

    /** Captures active JWT secret + operator row before hot-switching DB pools so current admin session persists seamlessly. */
    public synchronized Map<String, Object> exportAuthSnapshotForSwitch(String activeUsername) {
        Map<String, Object> snap = new LinkedHashMap<String, Object>();
        snap.put("jwtSecret", new String(jwtSecretBytes, StandardCharsets.UTF_8));
        if (activeUsername != null && !activeUsername.trim().isEmpty()) {
            try {
                Db.withReadConnection(conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT username, password_hash, role, enabled, create_time, update_time FROM web_users WHERE username=?")) {
                        ps.setString(1, activeUsername.trim());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                snap.put("username", rs.getString("username"));
                                snap.put("passwordHash", rs.getString("password_hash"));
                                snap.put("role", rs.getString("role"));
                                snap.put("enabled", rs.getInt("enabled"));
                                snap.put("createTime", rs.getString("create_time"));
                                snap.put("updateTime", rs.getString("update_time"));
                            }
                        }
                    }
                    return null;
                });
            } catch (Exception e) {
                Log.error(e);
            }
        }
        return snap;
    }

    /** Restores tables, JWT secret, and active admin account on the newly switched database. */
    public synchronized void syncAfterDatabaseSwitch(Map<String, Object> snapshot, boolean isRemotePg) {
        core.service.DbManagementService.ensureAllTables(isRemotePg);
        if (snapshot != null && snapshot.get("jwtSecret") instanceof String) {
            Db.updateSetingKV(JWT_SECRET_SETTING_KEY, (String) snapshot.get("jwtSecret"));
        }
        if (snapshot != null && snapshot.get("username") instanceof String && snapshot.get("passwordHash") instanceof String) {
            final String u = String.valueOf(snapshot.get("username"));
            if (loadUserRow(u) == null) {
                try {
                    Db.withWriteConnection(conn -> {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT INTO web_users(username, password_hash, role, enabled, create_time, update_time) VALUES(?,?,?,?,?,?)")) {
                            ps.setString(1, u);
                            ps.setString(2, String.valueOf(snapshot.get("passwordHash")));
                            ps.setString(3, String.valueOf(snapshot.get("role")));
                            ps.setInt(4, snapshot.get("enabled") instanceof Number ? ((Number) snapshot.get("enabled")).intValue() : 1);
                            ps.setString(5, String.valueOf(snapshot.get("createTime")));
                            ps.setString(6, String.valueOf(snapshot.get("updateTime")));
                            ps.executeUpdate();
                        }
                        return null;
                    });
                } catch (Exception e) {
                    Log.error(e);
                }
            }
        }
        bootstrapUsers();
    }

    private int countUsers() {
        try {
            Integer c = Db.withReadConnection(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(1) FROM web_users");
                     ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            });
            return c == null ? 0 : c;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public int getEffectiveMaxFailures() {
        int val = Db.getSetingIntValue("web_login_max_failures", config.loginMaxFailures);
        return Math.max(3, Math.min(100, val));
    }

    public int getEffectiveWindowSeconds() {
        int val = Db.getSetingIntValue("web_login_window_seconds", config.loginWindowSeconds);
        return Math.max(10, Math.min(3600, val));
    }

    public int getEffectiveLockSeconds() {
        int val = Db.getSetingIntValue("web_login_lock_seconds", config.loginLockSeconds);
        return Math.max(2, Math.min(3600, val));
    }

    public void clearLoginAttempts() {
        loginAttempts.clear();
    }

    private AttemptWindow windowFor(String key) {
        return loginAttempts.computeIfAbsent(key, k -> new AttemptWindow());
    }

    private static void clearWindow(AttemptWindow w) {
        if (w == null) return;
        synchronized (w) {
            w.failures = 0;
            w.lockedUntilMs = 0L;
            w.windowStartMs = 0L;
        }
    }

    private static long lockedRetrySeconds(AttemptWindow w, long now) {
        if (w == null) return 0L;
        synchronized (w) {
            if (w.lockedUntilMs > now) {
                return Math.max(1L, (w.lockedUntilMs - now + 999L) / 1000L);
            }
        }
        return 0L;
    }

    public AuthResult login(String username, String password, String clientIp) {
        String ip = clientIp == null ? "unknown" : clientIp;
        String uname = username == null ? "" : username.trim();
        long now = System.currentTimeMillis();
        int maxFailures = getEffectiveMaxFailures();
        int lockSeconds = getEffectiveLockSeconds();
        int acctMaxFailures = Math.max(maxFailures, Math.min(100, maxFailures * 3));
        if (loginAttempts.size() > 4096) {
            long winMs = Math.max(10, getEffectiveWindowSeconds()) * 1000L;
            loginAttempts.entrySet().removeIf(e -> {
                AttemptWindow aw = e.getValue();
                return aw != null && aw.lockedUntilMs <= now && (now - aw.windowStartMs) > winMs;
            });
            if (loginAttempts.size() > 8192) {
                loginAttempts.clear();
            }
        }
        String ipKey = "ip:" + ip;
        String acctKey = uname.isEmpty() ? null : ("acct:" + uname.toLowerCase(java.util.Locale.ROOT));
        AttemptWindow ipWin = windowFor(ipKey);
        AttemptWindow acctWin = acctKey == null ? null : windowFor(acctKey);

        long retry = Math.max(lockedRetrySeconds(ipWin, now), lockedRetrySeconds(acctWin, now));
        if (retry > 0) {
            return new AuthResult(false, true, (int) retry, 0, maxFailures, null, null, null,
                    "失败重试次数已达上限，请 " + retry + " 秒后重试");
        }

        if (uname.isEmpty() || password == null || password.isEmpty()) {
            return failLogin(ipWin, acctWin, now, maxFailures, acctMaxFailures, lockSeconds, "请输入用户名和密码");
        }
        Map<String, Object> row = loadUserRow(uname);
        if (row == null || !Boolean.TRUE.equals(row.get("enabled"))) {
            verifyPassword(password, DUMMY_HASH);
            return failLogin(ipWin, acctWin, now, maxFailures, acctMaxFailures, lockSeconds, "账号或密码错误");
        }
        String storedHash = String.valueOf(row.get("passwordHash"));
        if (!verifyPassword(password, storedHash)) {
            return failLogin(ipWin, acctWin, now, maxFailures, acctMaxFailures, lockSeconds, "账号或密码错误");
        }

        clearWindow(ipWin);
        clearWindow(acctWin);
        if (needsRehash(storedHash)) {
            String newHash = hashPassword(password);
            if (updatePasswordHash(uname, newHash)) {
                storedHash = newHash;
            }
        }
        String role = String.valueOf(row.get("role"));
        String token = issueToken(uname, role, storedHash);
        return new AuthResult(true, false, 0, maxFailures, maxFailures, token, uname, role, null);
    }

    private AuthResult failLogin(AttemptWindow ipWin, AttemptWindow acctWin, long now,
                                 int maxFailures, int acctMaxFailures, int lockSeconds, String prefix) {
        int remIp = recordFailure(ipWin, now, maxFailures, lockSeconds);
        int remAcct = acctWin == null ? Integer.MAX_VALUE : recordFailure(acctWin, now, acctMaxFailures, lockSeconds);
        int rem = Math.min(remIp, remAcct);
        String msg;
        if (rem == 0) {
            msg = prefix + "（重试次数已耗尽，请 " + lockSeconds + " 秒后重试）";
        } else {
            int shownMax = remIp <= remAcct ? maxFailures : acctMaxFailures;
            msg = prefix + "（剩余重试次数: " + rem + "/" + shownMax + "）";
        }
        return new AuthResult(false, false, rem == 0 ? lockSeconds : 0, rem == 0 ? 0 : rem,
                maxFailures, null, null, null, msg);
    }

    private int recordFailure(AttemptWindow win, long now, int maxFailures, int lockSeconds) {
        if (win == null) return Integer.MAX_VALUE;
        synchronized (win) {
            long windowMs = Math.max(10, getEffectiveWindowSeconds()) * 1000L;
            if (now - win.windowStartMs > windowMs) {
                win.windowStartMs = now;
                win.failures = 0;
            }
            win.failures++;
            int remaining = Math.max(0, maxFailures - win.failures);
            if (win.failures >= Math.max(1, maxFailures)) {
                win.lockedUntilMs = now + Math.max(2, lockSeconds) * 1000L;
                win.failures = 0;
                return 0;
            }
            return remaining;
        }
    }

    private static boolean needsRehash(String stored) {
        if (stored == null) return false;
        String[] parts = stored.split("\\$");
        if (parts.length != 4 || !"pbkdf2".equals(parts[0])) return false;
        try {
            return Integer.parseInt(parts[1]) < PBKDF2_ITERS;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean updatePasswordHash(String username, String newHash) {
        String now = functions.getCurrentTime();
        try {
            Boolean ok = Db.withWriteConnection(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("UPDATE web_users SET password_hash=?, update_time=? WHERE username=?")) {
                    ps.setString(1, newHash);
                    ps.setString(2, now);
                    ps.setString(3, username);
                    return ps.executeUpdate() > 0;
                }
            });
            return Boolean.TRUE.equals(ok);
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    private static String tokenVersionFor(String username, String passwordHash) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((username + ":" + (passwordHash == null ? "" : passwordHash)).getBytes(StandardCharsets.UTF_8));
            return base64Url(java.util.Arrays.copyOf(d, 12));
        } catch (Exception e) {
            throw new IllegalStateException("token version error", e);
        }
    }

    public AuthContext verifyToken(String token, String clientIp) {
        if (token == null || token.trim().isEmpty()) return null;
        String[] parts = token.trim().split("\\.");
        if (parts.length != 3) return null;
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput.getBytes(StandardCharsets.UTF_8));
            byte[] actualSig = Base64.getUrlDecoder().decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) return null;

            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            JsonObject claims = JsonParser.parseString(payloadJson).getAsJsonObject();
            long exp = claims.get("exp").getAsLong();
            if (System.currentTimeMillis() / 1000L >= exp) return null;

            String username = claims.get("sub").getAsString();
            Map<String, Object> user = loadUserRow(username);
            if (user == null || !Boolean.TRUE.equals(user.get("enabled"))) return null;
            if (!claims.has("pv") || claims.get("pv").isJsonNull()) return null;
            String expectedPv = tokenVersionFor(username, String.valueOf(user.get("passwordHash")));
            if (!MessageDigest.isEqual(expectedPv.getBytes(StandardCharsets.UTF_8),
                    claims.get("pv").getAsString().getBytes(StandardCharsets.UTF_8))) return null;
            return new AuthContext(username, String.valueOf(user.get("role")), clientIp);
        } catch (Exception ignored) {
            return null;
        }
    }

    public String issueToken(String username, String role) {
        Map<String, Object> row = loadUserRow(username);
        String hash = row != null ? String.valueOf(row.get("passwordHash")) : "";
        return issueToken(username, role, hash);
    }

    public String issueToken(String username, String role, String passwordHash) {
        long nowSec = System.currentTimeMillis() / 1000L;
        long expSec = nowSec + Math.max(5, config.sessionTtlMinutes) * 60L;

        Map<String, Object> header = new LinkedHashMap<String, Object>();
        header.put("alg", "HS256");
        header.put("typ", "JWT");

        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("sub", username);
        payload.put("role", role);
        payload.put("pv", tokenVersionFor(username, passwordHash));
        payload.put("iat", nowSec);
        payload.put("exp", expSec);

        String h = base64Url(WebJson.GSON.toJson(header).getBytes(StandardCharsets.UTF_8));
        String p = base64Url(WebJson.GSON.toJson(payload).getBytes(StandardCharsets.UTF_8));
        String sig = base64Url(hmacSha256((h + "." + p).getBytes(StandardCharsets.UTF_8)));
        return h + "." + p + "." + sig;
    }

    public boolean upsertUser(String username, String rawPassword, String role, boolean enabled) {
        if (username == null || username.trim().isEmpty() || rawPassword == null || rawPassword.isEmpty()) {
            return false;
        }
        String u = username.trim();
        String r = (role == null || role.trim().isEmpty()) ? "operator" : role.trim();
        String hash = hashPassword(rawPassword);
        String now = functions.getCurrentTime();
        try {
            Boolean ok = Db.withWriteConnection(conn -> {
                boolean exists;
                try (PreparedStatement ck = conn.prepareStatement("SELECT COUNT(1) FROM web_users WHERE username=?")) {
                    ck.setString(1, u);
                    try (ResultSet rs = ck.executeQuery()) {
                        exists = rs.next() && rs.getInt(1) > 0;
                    }
                }
                if (exists) {
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE web_users SET password_hash=?, role=?, enabled=?, update_time=? WHERE username=?")) {
                        ps.setString(1, hash);
                        ps.setString(2, r);
                        ps.setInt(3, enabled ? 1 : 0);
                        ps.setString(4, now);
                        ps.setString(5, u);
                        return ps.executeUpdate() > 0;
                    }
                } else {
                    try (PreparedStatement ps = conn.prepareStatement("INSERT INTO web_users(username, password_hash, role, enabled, create_time, update_time) VALUES(?,?,?,?,?,?)")) {
                        ps.setString(1, u);
                        ps.setString(2, hash);
                        ps.setString(3, r);
                        ps.setInt(4, enabled ? 1 : 0);
                        ps.setString(5, now);
                        ps.setString(6, now);
                        return ps.executeUpdate() > 0;
                    }
                }
            });
            return Boolean.TRUE.equals(ok);
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public boolean changePassword(String username, String newPassword) {
        if (username == null || newPassword == null || newPassword.isEmpty()) return false;
        String hash = hashPassword(newPassword);
        String now = functions.getCurrentTime();
        try {
            Boolean ok = Db.withWriteConnection(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("UPDATE web_users SET password_hash=?, update_time=? WHERE username=?")) {
                    ps.setString(1, hash);
                    ps.setString(2, now);
                    ps.setString(3, username);
                    return ps.executeUpdate() > 0;
                }
            });
            return Boolean.TRUE.equals(ok);
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public boolean verifyUserPassword(String username, String rawPassword) {
        Map<String, Object> row = loadUserRow(username);
        if (row == null) return false;
        return verifyPassword(rawPassword, String.valueOf(row.get("passwordHash")));
    }

    public boolean deleteUser(String username) {
        try {
            Boolean ok = Db.withWriteConnection(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM web_users WHERE username=?")) {
                    ps.setString(1, username);
                    return ps.executeUpdate() > 0;
                }
            });
            return Boolean.TRUE.equals(ok);
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public List<Map<String, Object>> listUsers() {
        try {
            List<Map<String, Object>> list = Db.withReadConnection(conn -> {
                List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
                try (PreparedStatement ps = conn.prepareStatement("SELECT username, role, enabled, create_time, update_time FROM web_users ORDER BY username");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> item = new LinkedHashMap<String, Object>();
                        item.put("username", rs.getString(1));
                        item.put("role", rs.getString(2));
                        item.put("enabled", rs.getInt(3) == 1);
                        item.put("createTime", rs.getString(4));
                        item.put("updateTime", rs.getString(5));
                        rows.add(item);
                    }
                }
                return rows;
            });
            return list == null ? new ArrayList<Map<String, Object>>() : list;
        } catch (Exception e) {
            Log.error(e);
            return new ArrayList<Map<String, Object>>();
        }
    }

    private Map<String, Object> loadUserRow(String username) {
        try {
            return Db.withReadConnection(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("SELECT username, password_hash, role, enabled FROM web_users WHERE username=?")) {
                    ps.setString(1, username);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            Map<String, Object> m = new LinkedHashMap<String, Object>();
                            m.put("username", rs.getString(1));
                            m.put("passwordHash", rs.getString(2));
                            m.put("role", rs.getString(3));
                            m.put("enabled", rs.getInt(4) == 1);
                            return m;
                        }
                        return null;
                    }
                }
            });
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    private byte[] hmacSha256(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(jwtSecretBytes, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 failure", e);
        }
    }

    public static String hashPassword(String rawPassword) {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        byte[] derived = pbkdf2(rawPassword.toCharArray(), salt, PBKDF2_ITERS, 256);
        return "pbkdf2$" + PBKDF2_ITERS + "$"
                + Base64.getEncoder().encodeToString(salt) + "$"
                + Base64.getEncoder().encodeToString(derived);
    }

    public static boolean verifyPassword(String rawPassword, String stored) {
        if (rawPassword == null || stored == null) return false;
        String[] parts = stored.split("\\$");
        if (parts.length != 4 || !"pbkdf2".equals(parts[0])) return false;
        try {
            int iters = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = pbkdf2(rawPassword.toCharArray(), salt, iters, expected.length * 8);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations, int keyBits) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyBits);
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return skf.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 error", e);
        }
    }

    private static String base64Url(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String randomPassword(int len) {
        final String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%";
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(alphabet.charAt(RNG.nextInt(alphabet.length())));
        }
        return sb.toString();
    }
}
