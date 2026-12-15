package core;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import core.shell.ShellEntity;
import core.ui.MainActivity;
import core.ui.component.dialog.GOptionPane;
import java.awt.Component;
import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.URL;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Vector;
import java.util.concurrent.locks.ReentrantLock;
import util.Log;
import util.functions;

/**
 * Thread-safe, pooled database access layer.
 * - PostgreSQL uses a multi-connection HikariCP pool for concurrent reads & writes.
 * - File-backed SQLite uses WAL mode + busy_timeout + concurrent read pool (query_only)
 *   paired with a serialized write lock to eliminate SQLITE_BUSY under web concurrency.
 * - Preserves all public static method signatures for desktop GUI & legacy JAR classes.
 */
public class Db {

    @FunctionalInterface
    public interface SqlWork<T> {
        T execute(Connection conn) throws Exception;
    }

    private static final Object POOL_LOCK = new Object();
    private static final ReentrantLock SQLITE_WRITE_LOCK = new ReentrantLock();

    private static volatile Connection dbConn;
    private static volatile HikariDataSource pgPool;
    private static volatile HikariDataSource sqliteReadPool;
    private static volatile String dbUser = "";
    private static volatile String dbPassword = "";
    private static volatile boolean postgresMode = false;

    private static final String Drivde = "org.sqlite.JDBC";
    private static volatile String DB_URL = resolveDefaultDbUrl();
    private static final int DEFAULT_SQLITE_BUSY_TIMEOUT_MS = 10000;

    private static final String CREATE_SHELL_TABLE = "CREATE TABLE IF NOT EXISTS shell ( id text NOT NULL, url TEXT NOT NULL, password TEXT NOT NULL, secretKey TEXT NOT NULL, payload TEXT NOT NULL, cryption TEXT NOT NULL, encoding TEXT NOT NULL, headers TEXT NOT NULL, reqLeft TEXT NOT NULL, reqRight TEXT NOT NULL, connTimeout integer NOT NULL, readTimeout integer NOT NULL, proxyType TEXT NOT NULL, proxyHost TEXT NOT NULL, proxyPort TEXT NOT NULL, remark TEXT NOT NULL, note TEXT NOT NULL, createTime TEXT NOT NULL, updateTime text NOT NULL, PRIMARY KEY (id))";
    private static final String CREATE_SHELLENV_TABLE = "CREATE TABLE IF NOT EXISTS shellEnv (shellId text NOT NULL, key TEXT NOT NULL, value TEXT)";
    private static final String CREATE_PLUGIN_TABLE = "CREATE TABLE IF NOT EXISTS plugin (pluginJarFile TEXT NOT NULL, PRIMARY KEY (pluginJarFile))";
    private static final String CREATE_SETING_TABLE = "CREATE TABLE IF NOT EXISTS seting (key TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY (key))";
    private static final String CREATE_SHELLGROUP_TABLE = "CREATE TABLE IF NOT EXISTS shellGroup (groupId text NOT NULL, PRIMARY KEY (groupId))";
    private static final String CREATE_WEB_USERS_TABLE = "CREATE TABLE IF NOT EXISTS web_users (username VARCHAR(128) PRIMARY KEY, password_hash TEXT NOT NULL, role VARCHAR(32) NOT NULL, enabled INTEGER NOT NULL DEFAULT 1, create_time TEXT NOT NULL, update_time TEXT NOT NULL)";

    public Db() {
    }

    public static String resolveDefaultDbPath() {
        String prop = System.getProperty("gsl5.db.path");
        if (prop != null && !prop.trim().isEmpty()) {
            return new File(prop.trim()).getAbsolutePath();
        }
        String env = System.getenv("GSL5_DB_PATH");
        if (env != null && !env.trim().isEmpty()) {
            return new File(env.trim()).getAbsolutePath();
        }
        File appDir = resolveAppDirectory();
        if (appDir != null) {
            File appDb = new File(appDir, "data.db");
            if (appDb.isFile()) {
                return appDb.getAbsolutePath();
            }
        }
        File cwdDb = new File(System.getProperty("user.dir", "."), "data.db");
        if (cwdDb.isFile()) {
            return cwdDb.getAbsolutePath();
        }
        if (appDir != null) {
            return new File(appDir, "data.db").getAbsolutePath();
        }
        return cwdDb.getAbsolutePath();
    }

    private static String resolveDefaultDbUrl() {
        return "jdbc:sqlite:" + resolveDefaultDbPath();
    }

    private static File resolveAppDirectory() {
        try {
            if (Db.class.getProtectionDomain() != null
                    && Db.class.getProtectionDomain().getCodeSource() != null) {
                URL loc = Db.class.getProtectionDomain().getCodeSource().getLocation();
                if (loc != null && "file".equalsIgnoreCase(loc.getProtocol())) {
                    File f = new File(URI.create(loc.toString()));
                    if (f.isFile()) {
                        return f.getParentFile();
                    }
                    if (f.isDirectory()) {
                        File cur = f;
                        for (int depth = 0; depth < 5 && cur != null; depth++) {
                            if (new File(cur, "data.db").isFile()) {
                                return cur;
                            }
                            cur = cur.getParentFile();
                        }
                        return f;
                    }
                }
            }
        } catch (Exception e) {
            Log.error(e);
        }
        return null;
    }

    public static void configureSqliteConnection(Connection conn) {
        if (conn == null) return;
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
            stmt.execute("PRAGMA busy_timeout=" + DEFAULT_SQLITE_BUSY_TIMEOUT_MS);
            stmt.execute("PRAGMA synchronous=NORMAL");
        } catch (Exception e) {
            Log.error(e);
        }
    }

    public static void initPostgresPool(String jdbcUrl, String username, String password) throws Exception {
        Class.forName("org.postgresql.Driver");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(username);
        config.setPassword(password);
        config.setDriverClassName("org.postgresql.Driver");
        config.setPoolName("gsl5-pg-pool");
        config.setMaximumPoolSize(16);
        config.setMinimumIdle(2);
        config.setConnectionTimeout(10000L);
        config.setIdleTimeout(300000L);
        config.setMaxLifetime(1800000L);
        config.setConnectionTestQuery("SELECT 1");
        HikariDataSource newPool = new HikariDataSource(config);
        try (Connection testConn = newPool.getConnection()) {
            if (testConn == null || testConn.isClosed()) {
                throw new SQLException("PostgreSQL pool returned closed connection");
            }
        }
        synchronized (POOL_LOCK) {
            closePoolsOnly();
            closeConnQuietly(dbConn);
            dbConn = null;
            pgPool = newPool;
            DB_URL = jdbcUrl;
            dbUser = username == null ? "" : username;
            dbPassword = password == null ? "" : password;
            postgresMode = true;
        }
        ensureBaseTables();
    }

    public static void initSqliteDb(String dbPath) throws Exception {
        Class.forName(Drivde);
        String url = dbPath.startsWith("jdbc:sqlite:") ? dbPath : ("jdbc:sqlite:" + dbPath);
        Connection writer = DriverManager.getConnection(url);
        configureSqliteConnection(writer);
        writer.setAutoCommit(true);
        HikariDataSource readPool = createSqliteReadPool(url);
        synchronized (POOL_LOCK) {
            SQLITE_WRITE_LOCK.lock();
            try {
                closePoolsOnly();
                closeConnQuietly(dbConn);
                dbConn = writer;
                sqliteReadPool = readPool;
                DB_URL = url;
                dbUser = "";
                dbPassword = "";
                postgresMode = false;
            } finally {
                SQLITE_WRITE_LOCK.unlock();
            }
        }
        ensureBaseTables();
    }

    private static HikariDataSource createSqliteReadPool(String url) {
        if (url == null || url.contains(":memory:") || url.contains("mode=memory")) {
            return null;
        }
        try {
            HikariConfig cfg = new HikariConfig();
            cfg.setJdbcUrl(url);
            cfg.setDriverClassName(Drivde);
            cfg.setPoolName("gsl5-sqlite-read");
            cfg.setMaximumPoolSize(4);
            cfg.setMinimumIdle(1);
            cfg.setConnectionTimeout(10000L);
            cfg.setConnectionInitSql("PRAGMA busy_timeout=" + DEFAULT_SQLITE_BUSY_TIMEOUT_MS + "; PRAGMA synchronous=NORMAL; PRAGMA query_only=ON");
            return new HikariDataSource(cfg);
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    /**
     * Atomically replace the active database connection (used by desktop StartupModeDialog & legacy callers).
     */
    public static void switchConnection(Connection newConn, String newUrl) {
        synchronized (POOL_LOCK) {
            SQLITE_WRITE_LOCK.lock();
            try {
                closePoolsOnly();
                Connection old = dbConn;
                dbConn = newConn;
                if (newUrl != null && !newUrl.trim().isEmpty()) {
                    DB_URL = newUrl.trim();
                }
                postgresMode = DB_URL != null && DB_URL.toLowerCase().startsWith("jdbc:postgresql:");
                if (!postgresMode && newConn != null) {
                    configureSqliteConnection(newConn);
                    sqliteReadPool = createSqliteReadPool(DB_URL);
                }
                if (old != null && old != newConn) {
                    closeConnQuietly(old);
                }
            } finally {
                SQLITE_WRITE_LOCK.unlock();
            }
        }
    }

    private static void closePoolsOnly() {
        if (pgPool != null) {
            try {
                pgPool.close();
            } catch (Exception ignored) {
            }
            pgPool = null;
        }
        if (sqliteReadPool != null) {
            try {
                sqliteReadPool.close();
            } catch (Exception ignored) {
            }
            sqliteReadPool = null;
        }
    }

    private static void closeConnQuietly(Connection conn) {
        if (conn != null) {
            try {
                if (!conn.isClosed()) {
                    conn.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean isPostgres() {
        return postgresMode || (DB_URL != null && DB_URL.toLowerCase().startsWith("jdbc:postgresql:"));
    }

    public static String getDbUrl() {
        return DB_URL;
    }

    public static Map<String, Object> getPoolStats() {
        Map<String, Object> stats = new LinkedHashMap<String, Object>();
        stats.put("type", isPostgres() ? "postgresql" : "sqlite");
        stats.put("url", sanitizeJdbcUrl(DB_URL));
        HikariDataSource pool = isPostgres() ? pgPool : sqliteReadPool;
        if (pool != null && pool.getHikariPoolMXBean() != null) {
            stats.put("poolName", pool.getPoolName());
            stats.put("activeConnections", pool.getHikariPoolMXBean().getActiveConnections());
            stats.put("idleConnections", pool.getHikariPoolMXBean().getIdleConnections());
            stats.put("totalConnections", pool.getHikariPoolMXBean().getTotalConnections());
            stats.put("threadsAwaitingConnection", pool.getHikariPoolMXBean().getThreadsAwaitingConnection());
        } else {
            stats.put("poolName", isPostgres() ? "single-connection" : "sqlite-serialized");
            stats.put("activeConnections", dbConn != null ? 1 : 0);
            stats.put("idleConnections", 0);
            stats.put("totalConnections", dbConn != null ? 1 : 0);
            stats.put("threadsAwaitingConnection", 0);
        }
        return stats;
    }

    private static String sanitizeJdbcUrl(String url) {
        if (url == null) return "";
        int q = url.indexOf('?');
        return q >= 0 ? url.substring(0, q) : url;
    }

    public static <T> T withReadConnection(SqlWork<T> work) throws Exception {
        HikariDataSource pg = pgPool;
        if (pg != null) {
            try (Connection c = pg.getConnection()) {
                return work.execute(c);
            }
        }
        HikariDataSource sqRead = sqliteReadPool;
        if (sqRead != null) {
            try (Connection c = sqRead.getConnection()) {
                return work.execute(c);
            }
        }
        SQLITE_WRITE_LOCK.lock();
        try {
            Connection c = ensureActiveFallbackConnection();
            if (c == null) return null;
            return work.execute(c);
        } finally {
            SQLITE_WRITE_LOCK.unlock();
        }
    }

    public static <T> T withWriteConnection(SqlWork<T> work) throws Exception {
        HikariDataSource pg = pgPool;
        if (pg != null) {
            try (Connection c = pg.getConnection()) {
                return work.execute(c);
            }
        }
        SQLITE_WRITE_LOCK.lock();
        try {
            Connection c = ensureActiveFallbackConnection();
            if (c == null) return null;
            return work.execute(c);
        } finally {
            SQLITE_WRITE_LOCK.unlock();
        }
    }

    private static Connection ensureActiveFallbackConnection() throws SQLException {
        Connection c = dbConn;
        if (c == null || c.isClosed()) {
            if (!isPostgres() && DB_URL != null) {
                c = DriverManager.getConnection(DB_URL);
                configureSqliteConnection(c);
                c.setAutoCommit(true);
                dbConn = c;
            }
        }
        return c;
    }

    public static void ensureBaseTables() {
        try {
            withWriteConnection(conn -> {
                try (Statement st = conn.createStatement()) {
                    st.execute(CREATE_SHELL_TABLE);
                    st.execute(CREATE_PLUGIN_TABLE);
                    st.execute(CREATE_SETING_TABLE);
                    st.execute(CREATE_SHELLENV_TABLE);
                    st.execute(CREATE_SHELLGROUP_TABLE);
                    st.execute(CREATE_WEB_USERS_TABLE);
                }
                return null;
            });
        } catch (Exception e) {
            Log.error(e);
        }
    }

    public static boolean tableExists(String tableName) {
        try {
            Boolean res = withReadConnection(conn -> {
                if (isPostgres()) {
                    String sql = "SELECT COUNT(1) AS result FROM information_schema.tables WHERE table_schema = current_schema() AND lower(table_name) = lower(?)";
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        ps.setString(1, tableName);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() && rs.getInt("result") >= 1;
                        }
                    }
                } else {
                    String sql = "SELECT COUNT(1) as result FROM sqlite_master WHERE name=?";
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        ps.setString(1, tableName);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() && rs.getInt("result") == 1;
                        }
                    }
                }
            });
            return Boolean.TRUE.equals(res);
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public static Vector<Vector<String>> getAllShell() {
        String selectShell = "SELECT id,url,payload,cryption,proxyType,remark,createTime FROM shell";
        try {
            return withReadConnection(conn -> {
                Vector<Vector<String>> rows = new Vector<Vector<String>>();
                try (Statement statement = conn.createStatement();
                     ResultSet resultSet = statement.executeQuery(selectShell)) {
                    Vector<String> columns = getAllcolumn(resultSet.getMetaData());
                    rows.add(columns);
                    while (resultSet.next()) {
                        Vector<String> rowVector = new Vector<String>();
                        for (int i = 0; i < columns.size(); ++i) {
                            rowVector.add(resultSet.getString(i + 1));
                        }
                        rows.add(rowVector);
                    }
                }
                return rows;
            });
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static Vector<Vector<String>> getAllShell(String groupId) {
        if ("/".equals(groupId)) {
            return getAllShell();
        }
        String selectShell = "SELECT shell.id,shell.url,shell.payload,shell.cryption,shell.proxyType,shell.remark,shell.createTime FROM shellEnv LEFT JOIN shell ON shell.id = shellId WHERE key='ENV_GROUP_ID' and value LIKE ?";
        try {
            return withReadConnection(conn -> {
                Vector<Vector<String>> rows = new Vector<Vector<String>>();
                try (PreparedStatement preparedStatement = conn.prepareStatement(selectShell)) {
                    preparedStatement.setString(1, groupId + "%");
                    try (ResultSet resultSet = preparedStatement.executeQuery()) {
                        Vector<String> columns = getAllcolumn(resultSet.getMetaData());
                        rows.add(columns);
                        while (resultSet.next()) {
                            Vector<String> rowVector = new Vector<String>();
                            for (int i = 0; i < columns.size(); ++i) {
                                rowVector.add(resultSet.getString(i + 1));
                            }
                            rows.add(rowVector);
                        }
                    }
                }
                return rows;
            });
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static ShellEntity getOneShell(String id) {
        String selectShell = "SELECT id,url,password,secretKey,payload,cryption,encoding,headers,reqLeft,reqRight,connTimeout,readTimeout,proxyType,proxyHost,proxyPort,remark FROM shell WHERE id = ?";
        try {
            return withReadConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(selectShell)) {
                    preparedStatement.setString(1, id);
                    try (ResultSet resultSet = preparedStatement.executeQuery()) {
                        if (resultSet.next()) {
                            ShellEntity context = new ShellEntity();
                            context.setId(resultSet.getString("id"));
                            context.setUrl(resultSet.getString("url"));
                            context.setPassword(resultSet.getString("password"));
                            context.setPayload(resultSet.getString("payload"));
                            context.setSecretKey(resultSet.getString("secretKey"));
                            context.setCryption(resultSet.getString("cryption"));
                            context.setEncoding(resultSet.getString("encoding"));
                            context.setRemark(resultSet.getString("remark"));
                            context.setHeader(resultSet.getString("headers"));
                            context.setReqLeft(resultSet.getString("reqLeft"));
                            context.setReqRight(resultSet.getString("reqRight"));
                            context.setConnTimeout(resultSet.getInt("connTimeout"));
                            context.setReadTimeout(resultSet.getInt("readTimeout"));
                            context.setProxyType(resultSet.getString("proxyType"));
                            context.setProxyHost(resultSet.getString("proxyHost"));
                            context.setProxyPort(resultSet.getInt("proxyPort"));
                            context.setC2ProfileName(context.getEnv("c2Profile", ""));
                            return context;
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

    private static String nv(String s) {
        return s == null ? "" : s;
    }

    public static int addShell(ShellEntity shellContext) {
        String uuid = (shellContext.getId() != null && !shellContext.getId().trim().isEmpty())
                ? shellContext.getId().trim()
                : UUID.randomUUID().toString();
        String addShellSql = "INSERT INTO shell(id, url, password, secretKey, payload, cryption, encoding, headers, reqLeft, reqRight, connTimeout, readTimeout, proxyType, proxyHost, proxyPort, remark, note, createTime, updateTime) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        String createTime = functions.getCurrentTime();
        shellContext.setId(uuid);

        try {
            Integer res = withWriteConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(addShellSql)) {
                    preparedStatement.setString(1, uuid);
                    preparedStatement.setString(2, nv(shellContext.getUrl()));
                    preparedStatement.setString(3, nv(shellContext.getPassword()));
                    preparedStatement.setString(4, nv(shellContext.getSecretKey()));
                    preparedStatement.setString(5, nv(shellContext.getPayload()));
                    preparedStatement.setString(6, nv(shellContext.getCryption()));
                    preparedStatement.setString(7, nv(shellContext.getEncoding()));
                    preparedStatement.setString(8, nv(shellContext.getHeaderS()));
                    preparedStatement.setString(9, nv(shellContext.getReqLeft()));
                    preparedStatement.setString(10, nv(shellContext.getReqRight()));
                    preparedStatement.setInt(11, shellContext.getConnTimeout());
                    preparedStatement.setInt(12, shellContext.getReadTimeout());
                    preparedStatement.setString(13, nv(shellContext.getProxyType()));
                    preparedStatement.setString(14, nv(shellContext.getProxyHost()));
                    preparedStatement.setInt(15, shellContext.getProxyPort());
                    preparedStatement.setString(16, nv(shellContext.getRemark()));
                    preparedStatement.setString(17, "");
                    preparedStatement.setString(18, createTime);
                    preparedStatement.setString(19, createTime);
                    return preparedStatement.executeUpdate();
                }
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static int updateShell(ShellEntity shellContext) {
        String updateShell = "UPDATE shell SET url = ?, password = ?, secretKey = ?, payload = ?, cryption = ?, encoding = ?, headers = ?, reqLeft = ?, reqRight = ?, connTimeout = ?, readTimeout = ?, proxyType = ?, proxyHost = ?, proxyPort = ?, remark = ?, updateTime = ? WHERE id = ?";
        String updateTime = functions.getCurrentTime();
        try {
            Integer res = withWriteConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(updateShell)) {
                    preparedStatement.setString(1, nv(shellContext.getUrl()));
                    preparedStatement.setString(2, nv(shellContext.getPassword()));
                    preparedStatement.setString(3, nv(shellContext.getSecretKey()));
                    preparedStatement.setString(4, nv(shellContext.getPayload()));
                    preparedStatement.setString(5, nv(shellContext.getCryption()));
                    preparedStatement.setString(6, nv(shellContext.getEncoding()));
                    preparedStatement.setString(7, nv(shellContext.getHeaderS()));
                    preparedStatement.setString(8, nv(shellContext.getReqLeft()));
                    preparedStatement.setString(9, nv(shellContext.getReqRight()));
                    preparedStatement.setInt(10, shellContext.getConnTimeout());
                    preparedStatement.setInt(11, shellContext.getReadTimeout());
                    preparedStatement.setString(12, nv(shellContext.getProxyType()));
                    preparedStatement.setString(13, nv(shellContext.getProxyHost()));
                    preparedStatement.setInt(14, shellContext.getProxyPort());
                    preparedStatement.setString(15, nv(shellContext.getRemark()));
                    preparedStatement.setString(16, updateTime);
                    preparedStatement.setString(17, nv(shellContext.getId()));
                    return preparedStatement.executeUpdate();
                }
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static int removeShell(String id) {
        String deleteShellSql = "DELETE FROM shell WHERE id= ?";
        try {
            File cacheFile = new File(String.format("%s/%s", "GodzillaCache", id));
            if (!functions.delFiles(new File(String.format("%s/%s", "GodzillaCache", id))) && cacheFile.exists()) {
                Component parent = ApplicationContext.isHeadlessMode() ? null : MainActivity.getFrame();
                GOptionPane.showMessageDialog(parent, "无法删除 Shell 缓存文件，请检查权限后重试");
                return 0;
            }
            Integer res = withWriteConnection(conn -> {
                int affectNum;
                try (PreparedStatement preparedStatement = conn.prepareStatement(deleteShellSql)) {
                    preparedStatement.setString(1, id);
                    affectNum = preparedStatement.executeUpdate();
                }
                try (PreparedStatement psEnv = conn.prepareStatement("DELETE FROM shellEnv WHERE shellId=?")) {
                    psEnv.setString(1, id);
                    psEnv.executeUpdate();
                }
                return affectNum;
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static List getAllGroup() {
        String selectGroupSql = "SELECT groupId FROM shellGroup";
        try {
            List<String> ids = withReadConnection(conn -> {
                ArrayList<String> list = new ArrayList<String>();
                try (PreparedStatement preparedStatement = conn.prepareStatement(selectGroupSql);
                     ResultSet resultSet = preparedStatement.executeQuery()) {
                    while (resultSet.next()) {
                        list.add(resultSet.getString(1));
                    }
                }
                return list;
            });
            return ids == null ? new ArrayList<String>() : ids;
        } catch (Exception e) {
            Log.error(e);
            return new ArrayList<String>();
        }
    }

    public static int removeShellByGroup(String groupId) {
        String selectSql = "SELECT id FROM shellEnv LEFT JOIN shell ON shell.id = shellId WHERE key='ENV_GROUP_ID' and value LIKE ?";
        try {
            List<String> ids = withReadConnection(conn -> {
                ArrayList<String> list = new ArrayList<String>();
                try (PreparedStatement preparedStatement = conn.prepareStatement(selectSql)) {
                    preparedStatement.setString(1, groupId + "%");
                    try (ResultSet resultSet = preparedStatement.executeQuery()) {
                        while (resultSet.next()) {
                            String sid = resultSet.getString(1);
                            if (sid != null) list.add(sid);
                        }
                    }
                }
                return list;
            });
            int affectNum = 0;
            if (ids != null) {
                for (String id : ids) {
                    affectNum += removeShell(id);
                }
            }
            return affectNum;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static int removeGroup(String groupId, String defaultGroupId) {
        String deleteGroupSql = "DELETE FROM shellGroup WHERE groupId LIKE ?";
        String resetEnvSql = "UPDATE shellEnv SET value=? WHERE key='ENV_GROUP_ID' AND value LIKE ?";
        try {
            Integer res = withWriteConnection(conn -> {
                int affectNum = 0;
                try (PreparedStatement ps1 = conn.prepareStatement(deleteGroupSql)) {
                    ps1.setString(1, groupId + "%");
                    affectNum += ps1.executeUpdate();
                }
                try (PreparedStatement ps2 = conn.prepareStatement(resetEnvSql)) {
                    ps2.setString(1, defaultGroupId);
                    ps2.setString(2, groupId + "%");
                    affectNum += ps2.executeUpdate();
                }
                return affectNum;
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static int addGroup(String groupId) {
        String insertGroupSql = "INSERT INTO shellGroup (groupId) VALUES(?)";
        try {
            Integer res = withWriteConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(insertGroupSql)) {
                    preparedStatement.setString(1, groupId);
                    return preparedStatement.executeUpdate();
                }
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static int renameGroup(String groupId, String newGroupId) {
        String updateEnvSql = "UPDATE shellEnv SET value = ? || SUBSTR(value,LENGTH(?)+1) WHERE key = 'ENV_GROUP_ID' AND value LIKE ?";
        String updateGroupSql = "UPDATE shellGroup SET groupId = ? || SUBSTR(groupId,LENGTH(?)+1) WHERE groupId LIKE ?";
        try {
            Integer res = withWriteConnection(conn -> {
                int affectNum = 0;
                try (PreparedStatement ps1 = conn.prepareStatement(updateEnvSql)) {
                    ps1.setString(1, newGroupId);
                    ps1.setString(2, groupId);
                    ps1.setString(3, groupId + "%");
                    affectNum += ps1.executeUpdate();
                }
                try (PreparedStatement ps2 = conn.prepareStatement(updateGroupSql)) {
                    ps2.setString(1, newGroupId);
                    ps2.setString(2, groupId);
                    ps2.setString(3, groupId + "%");
                    affectNum += ps2.executeUpdate();
                }
                return affectNum;
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static int updateShellNote(String id, String note) {
        String updateNote = "UPDATE shell SET note = ?, updateTime = ? WHERE id = ?";
        String updateTime = functions.getCurrentTime();
        try {
            Integer res = withWriteConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(updateNote)) {
                    preparedStatement.setString(1, note);
                    preparedStatement.setString(2, updateTime);
                    preparedStatement.setString(3, id);
                    return preparedStatement.executeUpdate();
                }
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static String getShellNote(String id) {
        String selectShell = "SELECT note FROM shell WHERE id = ?";
        try {
            return withReadConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(selectShell)) {
                    preparedStatement.setString(1, id);
                    try (ResultSet rs = preparedStatement.executeQuery()) {
                        return rs.next() ? rs.getString("note") : null;
                    }
                }
            });
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static String[] getAllPlugin() {
        String selectPlugin = "SELECT pluginJarFile FROM plugin";
        try {
            List<String> list = withReadConnection(conn -> {
                ArrayList<String> pluginArrayList = new ArrayList<String>();
                try (Statement statement = conn.createStatement();
                     ResultSet resultSet = statement.executeQuery(selectPlugin)) {
                    while (resultSet.next()) {
                        pluginArrayList.add(resultSet.getString("pluginJarFile"));
                    }
                }
                return pluginArrayList;
            });
            return list == null ? new String[0] : list.toArray(new String[0]);
        } catch (Exception e) {
            Log.error(e);
            return new String[0];
        }
    }

    public static int removePlugin(String jarFile) {
        String deletePluginSql = "DELETE FROM plugin WHERE pluginJarFile=?";
        try {
            Integer res = withWriteConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(deletePluginSql)) {
                    preparedStatement.setString(1, jarFile);
                    return preparedStatement.executeUpdate();
                }
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static int addPlugin(String jarFile) {
        String addPluginSql = "INSERT INTO plugin (pluginJarFile) VALUES (?)";
        try {
            Integer res = withWriteConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(addPluginSql)) {
                    preparedStatement.setString(1, jarFile);
                    return preparedStatement.executeUpdate();
                }
            });
            return res == null ? 0 : res;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static boolean addSetingKV(String key, String value) {
        return updateSetingKV(key, value);
    }

    public static boolean updateSetingKV(String key, String value) {
        if (ApplicationContext.isOpenC("isSuperLog") && value != null && value.length() < 150) {
            Log.log("updateSetingKV key:%s value:%s", new Object[]{key, value});
        }
        try {
            Boolean res = withWriteConnection(conn -> {
                boolean exists;
                try (PreparedStatement check = conn.prepareStatement("SELECT COUNT(1) as c FROM seting WHERE key=?")) {
                    check.setString(1, key);
                    try (ResultSet rs = check.executeQuery()) {
                        exists = rs.next() && rs.getInt("c") > 0;
                    }
                }
                if (exists) {
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE seting set value=? WHERE key=?")) {
                        ps.setString(1, value);
                        ps.setString(2, key);
                        return ps.executeUpdate() > 0;
                    }
                } else {
                    try (PreparedStatement ps = conn.prepareStatement("INSERT INTO seting (key, value) VALUES (?, ?)")) {
                        ps.setString(1, key);
                        ps.setString(2, value);
                        return ps.executeUpdate() > 0;
                    }
                }
            });
            return Boolean.TRUE.equals(res);
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public static boolean removeSetingK(String key) {
        String deleteSetingSql = "DELETE FROM seting WHERE key=?";
        try {
            Boolean res = withWriteConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(deleteSetingSql)) {
                    preparedStatement.setString(1, key);
                    return preparedStatement.executeUpdate() > 0;
                }
            });
            return Boolean.TRUE.equals(res);
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public static void clearShellEnv(String shellId) {
        String deleteEnvSql = "DELETE FROM shellEnv WHERE shellId=?";
        try {
            withWriteConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(deleteEnvSql)) {
                    preparedStatement.setString(1, shellId);
                    preparedStatement.executeUpdate();
                }
                return null;
            });
        } catch (Exception e) {
            Log.error(e);
        }
    }

    public static String getSetingValue(String key, String defaultVal) {
        String ret = getSetingValue(key);
        if (ret == null) {
            updateSetingKV(key, defaultVal);
            ret = defaultVal;
        }
        return ret;
    }

    public static String getSetingValue(String key) {
        String getSetingValueSql = "SELECT value FROM seting WHERE key=?";
        try {
            return withReadConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(getSetingValueSql)) {
                    preparedStatement.setString(1, key);
                    try (ResultSet resultSet = preparedStatement.executeQuery()) {
                        return resultSet.next() ? resultSet.getString("value") : null;
                    }
                }
            });
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static Map<String, String> getAllSettings() {
        try {
            return withReadConnection(conn -> {
                Map<String, String> map = new LinkedHashMap<String, String>();
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT key, value FROM seting ORDER BY key")) {
                    while (rs.next()) {
                        map.put(rs.getString(1), rs.getString(2));
                    }
                }
                return map;
            });
        } catch (Exception e) {
            Log.error(e);
            return new LinkedHashMap<String, String>();
        }
    }

    public static Map<String, String> getAllShellGroups() {
        try {
            return withReadConnection(conn -> {
                Map<String, String> map = new LinkedHashMap<String, String>();
                try (PreparedStatement ps = conn.prepareStatement("SELECT shellId, value FROM shellEnv WHERE key='ENV_GROUP_ID'");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        map.put(rs.getString(1), rs.getString(2));
                    }
                }
                return map;
            });
        } catch (Exception e) {
            Log.error(e);
            return new LinkedHashMap<String, String>();
        }
    }

    public static boolean getSetingBooleanValue(String key) {
        return getSetingBooleanValue(key, false);
    }

    public static boolean getSetingBooleanValue(String key, boolean defaultValue) {
        String valueString = getSetingValue(key);
        boolean ret = defaultValue;
        if (valueString != null) {
            try {
                ret = Boolean.valueOf(valueString);
            } catch (Exception e) {
                Log.error(e);
                updateSetingKV(key, String.valueOf(defaultValue));
            }
        } else {
            updateSetingKV(key, String.valueOf(defaultValue));
        }
        return ret;
    }

    public static int getSetingIntValue(String key) {
        return getSetingIntValue(key, -1);
    }

    public static int getSetingIntValue(String key, int defaultValue) {
        String valueString = getSetingValue(key);
        int ret = defaultValue;
        if (valueString != null) {
            try {
                ret = Integer.valueOf(valueString);
            } catch (Exception e) {
                Log.error(e);
                updateSetingKV(key, String.valueOf(defaultValue));
            }
        } else {
            updateSetingKV(key, String.valueOf(defaultValue));
        }
        return ret;
    }

    public static String tryGetSetingValue(String key, String ret) {
        String tRet = getSetingValue(key);
        return tRet == null ? ret : tRet;
    }

    public static boolean existsSetingKey(String key) {
        String selectKeyNumSql = "SELECT COUNT(1) as c FROM seting WHERE key=?";
        try {
            Boolean res = withReadConnection(conn -> {
                try (PreparedStatement preparedStatement = conn.prepareStatement(selectKeyNumSql)) {
                    preparedStatement.setString(1, key);
                    try (ResultSet rs = preparedStatement.executeQuery()) {
                        return rs.next() && rs.getInt("c") > 0;
                    }
                }
            });
            return Boolean.TRUE.equals(res);
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    /**
     * Kept for binary compatibility with compiled classes in gsl5.jar.
     * Under PostgreSQL pool mode, returns a proxy whose close() also releases the pooled connection.
     */
    public static PreparedStatement getPreparedStatement(String sql) {
        HikariDataSource pg = pgPool;
        if (pg != null) {
            try {
                Connection conn = pg.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql);
                return wrapClosingStatement(PreparedStatement.class, ps, conn);
            } catch (SQLException e) {
                Log.error(e);
                return null;
            }
        }
        synchronized (POOL_LOCK) {
            try {
                Connection conn = ensureActiveFallbackConnection();
                if (conn != null) {
                    return conn.prepareStatement(sql);
                }
            } catch (SQLException e) {
                Log.error(e);
            }
            return null;
        }
    }

    /**
     * Kept for binary compatibility with compiled classes in gsl5.jar.
     * Under PostgreSQL pool mode, returns a proxy whose close() also releases the pooled connection.
     */
    public static Statement getStatement() {
        HikariDataSource pg = pgPool;
        if (pg != null) {
            try {
                Connection conn = pg.getConnection();
                Statement st = conn.createStatement();
                return wrapClosingStatement(Statement.class, st, conn);
            } catch (SQLException e) {
                Log.error(e);
                return null;
            }
        }
        synchronized (POOL_LOCK) {
            try {
                Connection conn = ensureActiveFallbackConnection();
                if (conn != null) {
                    return conn.createStatement();
                }
            } catch (SQLException e) {
                Log.error(e);
            }
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Statement> T wrapClosingStatement(Class<T> iface, T target, Connection borrowedConn) {
        return (T) Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[]{iface},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if ("close".equals(method.getName()) && (args == null || args.length == 0)) {
                            try {
                                return method.invoke(target, args);
                            } finally {
                                closeConnQuietly(borrowedConn);
                            }
                        }
                        try {
                            return method.invoke(target, args);
                        } catch (InvocationTargetException ite) {
                            throw ite.getTargetException();
                        }
                    }
                }
        );
    }

    private static Vector<String> getAllcolumn(ResultSetMetaData metaData) {
        if (metaData == null) {
            return null;
        }
        Vector<String> columns = new Vector<String>();
        try {
            int columnNum = metaData.getColumnCount();
            for (int i = 0; i < columnNum; ++i) {
                columns.add(metaData.getColumnName(i + 1));
            }
        } catch (Exception e) {
            Log.error(e);
        }
        return columns;
    }

    public static void Tclose() {
        synchronized (POOL_LOCK) {
            closePoolsOnly();
            closeConnQuietly(dbConn);
            dbConn = null;
        }
    }

    private static void executeInitSql(String sql) throws SQLException {
        try (Statement stmt = dbConn.createStatement()) {
            stmt.execute(sql);
        }
    }

    static {
        try {
            Class.forName(Drivde);
            dbConn = DriverManager.getConnection(DB_URL);
            configureSqliteConnection(dbConn);
            dbConn.setAutoCommit(true);

            executeInitSql(CREATE_SHELL_TABLE);
            executeInitSql(CREATE_PLUGIN_TABLE);
            executeInitSql(CREATE_SETING_TABLE);
            executeInitSql(CREATE_SHELLENV_TABLE);
            executeInitSql(CREATE_SHELLGROUP_TABLE);
            executeInitSql(CREATE_WEB_USERS_TABLE);

            sqliteReadPool = createSqliteReadPool(DB_URL);

            try {
                try (PreparedStatement pt = dbConn.prepareStatement("UPDATE shell SET payload='CSharpDynamicPayload' WHERE payload='CShapDynamicPayload'")) {
                    pt.executeUpdate();
                }
                try (PreparedStatement pt = dbConn.prepareStatement("UPDATE shell SET cryption = REPLACE(cryption,'CSHAP','CSHARP')")) {
                    pt.executeUpdate();
                }
            } catch (Exception e) {
                Log.error(e);
            }
        } catch (Throwable t) {
            Log.error(t);
            if (!Boolean.parseBoolean(System.getProperty("java.awt.headless", "false"))) {
                GOptionPane.showMessageDialog((Component) null, "\u6570\u636e\u5e93\u521d\u59cb\u5316\u5931\u8d25: " + t.getMessage());
            }
        }
    }
}
