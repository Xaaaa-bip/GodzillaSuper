package core.web;

import core.Db;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import util.Log;

/**
 * Configuration loader for headless Web mode.
 * Precedence: CLI args > environment variables > config.yaml > built-in defaults.
 */
public final class WebConfig {

    public String host = "127.0.0.1";
    public int port = 8088;
    public String jwtSecret = "";
    public int sessionTtlMinutes = 720;
    public int shellIdleTtlMinutes = 30;
    public int maxUploadMb = 100;
    public int loginMaxFailures = 20;
    public int loginWindowSeconds = 300;
    public int loginLockSeconds = 60;
    public String corsOrigin = "";
    public boolean cookieSecure = false;
    public boolean trustProxy = false;
    public String devDistDir = "";

    public String dbType = "";
    public String dbUrl = "";
    public String dbUser = "";
    public String dbPassword = "";

    public final Map<String, String> configuredUsers = new LinkedHashMap<String, String>();

    private WebConfig() {
    }

    public static WebConfig load(Integer cliPort, String cliHost) {
        WebConfig cfg = new WebConfig();
        loadFromYaml(cfg);
        loadFromEnv(cfg);
        if (cliPort != null && cliPort > 0 && cliPort <= 65535) {
            cfg.port = cliPort;
        }
        if (cliHost != null && !cliHost.trim().isEmpty()) {
            cfg.host = cliHost.trim();
        }
        if (cfg.devDistDir.isEmpty()) {
            File localDist = new File("src/data/web");
            File webUiDist = new File("web-ui/dist");
            if (new File(localDist, "index.html").isFile()) {
                cfg.devDistDir = localDist.getAbsolutePath();
            } else if (new File(webUiDist, "index.html").isFile()) {
                cfg.devDistDir = webUiDist.getAbsolutePath();
            }
        }
        return cfg;
    }

    @SuppressWarnings("unchecked")
    private static void loadFromYaml(WebConfig cfg) {
        File file = new File("config.yaml");
        if (!file.isFile()) return;
        try (InputStream in = new FileInputStream(file)) {
            Object rootObj = new Yaml(new SafeConstructor()).load(in);
            if (!(rootObj instanceof Map)) return;
            Map<String, Object> root = (Map<String, Object>) rootObj;

            Object webObj = root.get("web");
            if (webObj instanceof Map) {
                Map<String, Object> web = (Map<String, Object>) webObj;
                cfg.host = str(web.get("bind"), str(web.get("host"), cfg.host));
                cfg.port = intVal(web.get("port"), cfg.port);
                cfg.jwtSecret = str(web.get("jwt_secret"), str(web.get("jwtSecret"), cfg.jwtSecret));
                cfg.sessionTtlMinutes = intVal(web.get("session_ttl_minutes"), cfg.sessionTtlMinutes);
                cfg.shellIdleTtlMinutes = intVal(web.get("shell_idle_ttl_minutes"), cfg.shellIdleTtlMinutes);
                cfg.maxUploadMb = intVal(web.get("max_upload_mb"), cfg.maxUploadMb);
                cfg.loginMaxFailures = intVal(web.get("login_max_failures"), cfg.loginMaxFailures);
                cfg.loginWindowSeconds = intVal(web.get("login_window_seconds"), cfg.loginWindowSeconds);
                cfg.loginLockSeconds = intVal(web.get("login_lock_seconds"), cfg.loginLockSeconds);
                cfg.corsOrigin = str(web.get("cors_origin"), cfg.corsOrigin);
                cfg.cookieSecure = boolVal(web.get("cookie_secure"), cfg.cookieSecure);
                cfg.trustProxy = boolVal(web.get("trust_proxy"), cfg.trustProxy);
                cfg.devDistDir = str(web.get("static_dir"), cfg.devDistDir);
                Object usersObj = web.get("users");
                if (usersObj instanceof Map) {
                    putUsers(cfg.configuredUsers, (Map<?, ?>) usersObj);
                }
            }

            if (cfg.configuredUsers.isEmpty() && root.get("auth") instanceof Map) {
                Map<?, ?> auth = (Map<?, ?>) root.get("auth");
                if (auth.get("users") instanceof Map) {
                    putUsers(cfg.configuredUsers, (Map<?, ?>) auth.get("users"));
                } else if (auth.get("password") != null) {
                    cfg.configuredUsers.put("admin", String.valueOf(auth.get("password")));
                }
            }

            Object dbObj = root.get("database");
            if (!(dbObj instanceof Map) && webObj instanceof Map) {
                dbObj = ((Map<String, Object>) webObj).get("database");
            }
            if (dbObj instanceof Map) {
                Map<String, Object> db = (Map<String, Object>) dbObj;
                cfg.dbType = str(db.get("type"), cfg.dbType);
                cfg.dbUrl = str(db.get("url"), cfg.dbUrl);
                cfg.dbUser = str(db.get("username"), str(db.get("user"), cfg.dbUser));
                cfg.dbPassword = str(db.get("password"), cfg.dbPassword);
            }
        } catch (Exception e) {
            Log.error("Failed to parse config.yaml for web mode: " + e.getMessage());
        }
    }

    private static void loadFromEnv(WebConfig cfg) {
        cfg.host = envStr("GSL5_WEB_HOST", cfg.host);
        cfg.port = envInt("GSL5_WEB_PORT", cfg.port);
        cfg.jwtSecret = envStr("GSL5_WEB_JWT_SECRET", cfg.jwtSecret);
        cfg.sessionTtlMinutes = envInt("GSL5_WEB_SESSION_TTL_MIN", cfg.sessionTtlMinutes);
        cfg.shellIdleTtlMinutes = envInt("GSL5_WEB_SHELL_TTL_MIN", cfg.shellIdleTtlMinutes);
        cfg.maxUploadMb = envInt("GSL5_WEB_MAX_UPLOAD_MB", cfg.maxUploadMb);
        cfg.loginMaxFailures = envInt("GSL5_LOGIN_MAX_FAILURES", cfg.loginMaxFailures);
        cfg.loginWindowSeconds = envInt("GSL5_LOGIN_WINDOW_SECONDS", cfg.loginWindowSeconds);
        cfg.loginLockSeconds = envInt("GSL5_LOGIN_LOCK_SECONDS", cfg.loginLockSeconds);
        cfg.corsOrigin = envStr("GSL5_WEB_CORS_ORIGIN", cfg.corsOrigin);
        cfg.cookieSecure = Boolean.parseBoolean(envStr("GSL5_WEB_COOKIE_SECURE", String.valueOf(cfg.cookieSecure)));
        cfg.trustProxy = Boolean.parseBoolean(envStr("GSL5_WEB_TRUST_PROXY", String.valueOf(cfg.trustProxy)));
        cfg.dbType = envStr("GSL5_DB_TYPE", cfg.dbType);
        cfg.dbUrl = envStr("GSL5_DB_URL", cfg.dbUrl);
        cfg.dbUser = envStr("GSL5_DB_USER", cfg.dbUser);
        cfg.dbPassword = envStr("GSL5_DB_PASS", cfg.dbPassword);

        String adminPass = System.getenv("GSL5_WEB_ADMIN_PASS");
        String adminUser = envStr("GSL5_WEB_ADMIN_USER", "admin");
        if (adminPass != null && !adminPass.isEmpty()) {
            cfg.configuredUsers.put(adminUser, adminPass);
        }
    }

    public void applyDatabaseSelection() throws Exception {
        if ("postgresql".equalsIgnoreCase(dbType) || "postgres".equalsIgnoreCase(dbType)
                || (dbUrl != null && dbUrl.toLowerCase().startsWith("jdbc:postgresql:"))) {
            Db.initPostgresPool(dbUrl, dbUser, dbPassword);
            core.service.DbManagementService.ensureAllTables(true);
        } else if (dbUrl != null && !dbUrl.trim().isEmpty()) {
            Db.initSqliteDb(dbUrl.trim());
            core.service.DbManagementService.ensureAllTables(false);
        } else {
            core.service.DbManagementService.ensureAllTables(Db.isPostgres());
        }
    }

    private static void putUsers(Map<String, String> target, Map<?, ?> src) {
        for (Map.Entry<?, ?> e : src.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) {
                String u = String.valueOf(e.getKey()).trim();
                String p = String.valueOf(e.getValue());
                if (!u.isEmpty() && !p.isEmpty()) {
                    target.put(u, p);
                }
            }
        }
    }

    private static String envStr(String name, String def) {
        String v = System.getenv(name);
        return (v != null && !v.trim().isEmpty()) ? v.trim() : def;
    }

    private static int envInt(String name, int def) {
        String v = System.getenv(name);
        if (v == null || v.trim().isEmpty()) return def;
        try {
            return Integer.parseInt(v.trim());
        } catch (Exception ignored) {
            return def;
        }
    }

    private static String str(Object o, String def) {
        return o == null ? def : String.valueOf(o).trim();
    }

    private static int intVal(Object o, int def) {
        if (o == null) return def;
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception ignored) {
            return def;
        }
    }

    private static boolean boolVal(Object o, boolean def) {
        if (o == null) return def;
        return Boolean.parseBoolean(String.valueOf(o).trim());
    }
}
