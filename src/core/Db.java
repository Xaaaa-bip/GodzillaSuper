package core;

import core.shell.ShellEntity;
import core.ui.MainActivity;
import core.ui.component.dialog.GOptionPane;
import java.awt.Component;
import java.io.File;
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
import java.util.List;
import java.util.UUID;
import java.util.Vector;
import util.Log;
import util.functions;

/**
 * Thread-safe database access layer.
 * - All public operations are synchronized on Db.class to prevent SQLITE_BUSY / statement collisions.
 * - All JDBC resources use try-with-resources to guarantee leak-free cleanup on every path.
 * - Default SQLite connection resolves an absolute path anchored to the application directory
 *   (or -Dgsl5.db.path / GSL5_DB_PATH) and enables WAL mode + busy_timeout.
 */
public class Db {
    private static volatile Connection dbConn;
    private static final String Drivde = "org.sqlite.JDBC";
    private static String DB_URL = resolveDefaultDbUrl();
    private static final int DEFAULT_SQLITE_BUSY_TIMEOUT_MS = 10000;
    private static final String CREATE_SHELL_TABLE = "CREATE TABLE \"shell\" ( \"id\" text NOT NULL,  \"url\" TEXT NOT NULL,  \"password\" TEXT NOT NULL,  \"secretKey\" TEXT NOT NULL,  \"payload\" TEXT NOT NULL,  \"cryption\" TEXT NOT NULL,  \"encoding\" TEXT NOT NULL,  \"headers\" TEXT NOT NULL,  \"reqLeft\" TEXT NOT NULL,  \"reqRight\" TEXT NOT NULL,  \"connTimeout\" integer NOT NULL,  \"readTimeout\" integer NOT NULL,  \"proxyType\" TEXT NOT NULL,  \"proxyHost\" TEXT NOT NULL,  \"proxyPort\" TEXT NOT NULL,  \"remark\" TEXT NOT NULL,  \"note\" TEXT NOT NULL,  \"createTime\" TEXT NOT NULL,  \"updateTime\" text NOT NULL,  PRIMARY KEY (\"id\"))";
    private static final String CREATE_SHELLENV_TABLE = "CREATE TABLE shellEnv (\"shellId\" text NOT NULL,\"key\" TEXT NOT NULL,\"value\" TEXT);";
    private static final String CREATE_PLUGIN_TABLE = "CREATE TABLE plugin (pluginJarFile TEXT NOT NULL,PRIMARY KEY (\"pluginJarFile\"))";
    private static final String CREATE_SETING_TABLE = "CREATE TABLE seting (\"key\" TEXT NOT NULL,\"value\" TEXT NOT NULL,PRIMARY KEY (\"key\"))";
    private static final String CREATE_SHELLGROUP_TABLE = "CREATE TABLE shellGroup (\"groupId\" text NOT NULL,  PRIMARY KEY (\"groupId\"));";

    public Db() {
    }

    /**
     * Resolve absolute SQLite path so launching from different working directories does not
     * silently create empty databases.
     * Priority: -Dgsl5.db.path > env GSL5_DB_PATH > existing cwd data.db > app/JAR directory data.db.
     */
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
                        // When running from compiled classes dir (e.g. out/repro_build/classes), walk up to project root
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

    /**
     * Apply SQLite concurrency & durability pragmas (WAL + busy_timeout + synchronous=NORMAL).
     */
    public static synchronized void configureSqliteConnection(Connection conn) {
        if (conn == null) return;
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
            stmt.execute("PRAGMA busy_timeout=" + DEFAULT_SQLITE_BUSY_TIMEOUT_MS);
            stmt.execute("PRAGMA synchronous=NORMAL");
        } catch (Exception e) {
            Log.error(e);
        }
    }

    /**
     * Atomically replace the active database connection and close the previous one safely.
     */
    public static synchronized void switchConnection(Connection newConn, String newUrl) {
        Connection old = dbConn;
        dbConn = newConn;
        if (newUrl != null && !newUrl.trim().isEmpty()) {
            DB_URL = newUrl.trim();
        }
        if (old != null && old != newConn) {
            try {
                if (!old.isClosed()) {
                    old.close();
                }
            } catch (Exception e) {
                Log.error(e);
            }
        }
    }

    public static synchronized String getDbUrl() {
        return DB_URL;
    }

    public static synchronized boolean tableExists(String tableName) {
        String selectTable = "SELECT COUNT(1) as result FROM sqlite_master WHERE name=?";
        try (PreparedStatement preparedStatement = getPreparedStatement(selectTable)) {
            if (preparedStatement == null) return false;
            preparedStatement.setString(1, tableName);
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                return resultSet.next() && resultSet.getInt("result") == 1;
            }
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public static synchronized Vector<Vector<String>> getAllShell() {
        String selectShell = "SELECT id,url,payload,cryption,proxyType,remark,createTime FROM shell";
        Vector<Vector<String>> rows = new Vector<Vector<String>>();

        try (Statement statement = getStatement()) {
            if (statement == null) return null;
            try (ResultSet resultSet = statement.executeQuery(selectShell)) {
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
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static synchronized Vector<Vector<String>> getAllShell(String groupId) {
        if ("/".equals(groupId)) {
            return getAllShell();
        }
        String selectShell = "SELECT shell.id,shell.url,shell.payload,shell.cryption,shell.proxyType,shell.remark,shell.createTime FROM shellEnv  LEFT JOIN shell ON shell.id = shellId  WHERE key='ENV_GROUP_ID' and value LIKE ?";
        Vector<Vector<String>> rows = new Vector<Vector<String>>();

        try (PreparedStatement preparedStatement = getPreparedStatement(selectShell)) {
            if (preparedStatement == null) return null;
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
            return rows;
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static synchronized ShellEntity getOneShell(String id) {
        String selectShell = "SELECT id,url,password,secretKey,payload,cryption,encoding,headers,reqLeft,reqRight,connTimeout,readTimeout,proxyType,proxyHost,proxyPort,remark FROM SHELL WHERE id = ?";

        try (PreparedStatement preparedStatement = getPreparedStatement(selectShell)) {
            if (preparedStatement == null) return null;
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
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static synchronized int addShell(ShellEntity shellContext) {
        String uuid = UUID.randomUUID().toString();
        String addShellSql = "INSERT INTO shell(id, url, password, secretKey, payload, cryption, encoding, headers, reqLeft, reqRight, connTimeout, readTimeout, proxyType, proxyHost, proxyPort, remark, note, createTime, updateTime) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        String createTime = functions.getCurrentTime();
        shellContext.setId(uuid);

        try (PreparedStatement preparedStatement = getPreparedStatement(addShellSql)) {
            if (preparedStatement == null) return 0;
            preparedStatement.setString(1, uuid);
            preparedStatement.setString(2, shellContext.getUrl());
            preparedStatement.setString(3, shellContext.getPassword());
            preparedStatement.setString(4, shellContext.getSecretKey());
            preparedStatement.setString(5, shellContext.getPayload());
            preparedStatement.setString(6, shellContext.getCryption());
            preparedStatement.setString(7, shellContext.getEncoding());
            preparedStatement.setString(8, shellContext.getHeaderS());
            preparedStatement.setString(9, shellContext.getReqLeft());
            preparedStatement.setString(10, shellContext.getReqRight());
            preparedStatement.setInt(11, shellContext.getConnTimeout());
            preparedStatement.setInt(12, shellContext.getReadTimeout());
            preparedStatement.setString(13, shellContext.getProxyType());
            preparedStatement.setString(14, shellContext.getProxyHost());
            preparedStatement.setInt(15, shellContext.getProxyPort());
            preparedStatement.setString(16, shellContext.getRemark());
            preparedStatement.setString(17, "");
            preparedStatement.setString(18, createTime);
            preparedStatement.setString(19, createTime);
            return preparedStatement.executeUpdate();
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized int updateShell(ShellEntity shellContext) {
        String updateShell = "UPDATE shell SET url = ?, password = ?, secretKey = ?, payload = ?, cryption = ?, encoding = ?, headers = ?, reqLeft = ?, reqRight = ?, connTimeout = ?, readTimeout = ?, proxyType = ?, proxyHost = ?, proxyPort = ?, remark = ?, updateTime = ? WHERE id = ?";
        String updateTime = functions.getCurrentTime();

        try (PreparedStatement preparedStatement = getPreparedStatement(updateShell)) {
            if (preparedStatement == null) return 0;
            preparedStatement.setString(1, shellContext.getUrl());
            preparedStatement.setString(2, shellContext.getPassword());
            preparedStatement.setString(3, shellContext.getSecretKey());
            preparedStatement.setString(4, shellContext.getPayload());
            preparedStatement.setString(5, shellContext.getCryption());
            preparedStatement.setString(6, shellContext.getEncoding());
            preparedStatement.setString(7, shellContext.getHeaderS());
            preparedStatement.setString(8, shellContext.getReqLeft());
            preparedStatement.setString(9, shellContext.getReqRight());
            preparedStatement.setInt(10, shellContext.getConnTimeout());
            preparedStatement.setInt(11, shellContext.getReadTimeout());
            preparedStatement.setString(12, shellContext.getProxyType());
            preparedStatement.setString(13, shellContext.getProxyHost());
            preparedStatement.setInt(14, shellContext.getProxyPort());
            preparedStatement.setString(15, shellContext.getRemark());
            preparedStatement.setString(16, updateTime);
            preparedStatement.setString(17, shellContext.getId());
            return preparedStatement.executeUpdate();
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized int removeShell(String id) {
        String deleteShellSql = "DELETE FROM shell WHERE id= ?";
        try {
            File cacheFile = new File(String.format("%s/%s", "GodzillaCache", id));
            if (!functions.delFiles(new File(String.format("%s/%s", "GodzillaCache", id))) && cacheFile.exists()) {
                GOptionPane.showMessageDialog(MainActivity.getFrame(), "?????????Shell ?????????????????????");
                return 0;
            }
            int affectNum;
            try (PreparedStatement preparedStatement = getPreparedStatement(deleteShellSql)) {
                if (preparedStatement == null) return 0;
                preparedStatement.setString(1, id);
                affectNum = preparedStatement.executeUpdate();
            }
            clearShellEnv(id);
            return affectNum;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized List getAllGroup() {
        String selectGroupSql = "SELECT groupId FROM shellGroup";
        ArrayList<String> ids = new ArrayList<String>();

        try (PreparedStatement preparedStatement = getPreparedStatement(selectGroupSql)) {
            if (preparedStatement == null) return ids;
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                while (resultSet.next()) {
                    ids.add(resultSet.getString(1));
                }
            }
        } catch (Exception e) {
            Log.error(e);
        }

        return ids;
    }

    public static synchronized int removeShellByGroup(String groupId) {
        String selectSql = "SELECT id FROM shellEnv  LEFT JOIN shell ON shell.id = shellId  WHERE key='ENV_GROUP_ID' and value LIKE ?";
        ArrayList<String> ids = new ArrayList<String>();

        try (PreparedStatement preparedStatement = getPreparedStatement(selectSql)) {
            if (preparedStatement == null) return 0;
            preparedStatement.setString(1, groupId + "%");
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                while (resultSet.next()) {
                    ids.add(resultSet.getString(1));
                }
            }
            int affectNum = 0;
            for (String id : ids) {
                if (id != null) {
                    affectNum += removeShell(id);
                }
            }
            return affectNum;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized int removeGroup(String groupId, String defaultGroupId) {
        String deleteGroupSql = "DELETE FROM shellGroup WHERE groupId LIKE ?";
        String resetEnvSql = "UPDATE shellEnv SET value=?  WHERE key='ENV_GROUP_ID' AND value LIKE ?";
        int affectNum = 0;
        try {
            try (PreparedStatement ps1 = getPreparedStatement(deleteGroupSql)) {
                if (ps1 == null) return 0;
                ps1.setString(1, groupId + "%");
                affectNum += ps1.executeUpdate();
            }
            try (PreparedStatement ps2 = getPreparedStatement(resetEnvSql)) {
                if (ps2 == null) return affectNum;
                ps2.setString(1, defaultGroupId);
                ps2.setString(2, groupId + "%");
                affectNum += ps2.executeUpdate();
            }
            return affectNum;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized int addGroup(String groupId) {
        String insertGroupSql = "INSERT INTO shellGroup (groupId) VALUES(?)";
        try (PreparedStatement preparedStatement = getPreparedStatement(insertGroupSql)) {
            if (preparedStatement == null) return 0;
            preparedStatement.setString(1, groupId);
            return preparedStatement.executeUpdate();
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized int renameGroup(String groupId, String newGroupId) {
        String updateEnvSql = "UPDATE shellEnv SET  value = ? || SUBSTR(value,LENGTH(?)+1) WHERE key = 'ENV_GROUP_ID' AND value LIKE ?";
        String updateGroupSql = "UPDATE shellGroup SET  groupId = ? || SUBSTR(groupId,LENGTH(?)+1) WHERE groupId LIKE ?";
        int affectNum = 0;
        try {
            try (PreparedStatement ps1 = getPreparedStatement(updateEnvSql)) {
                if (ps1 == null) return 0;
                ps1.setString(1, newGroupId);
                ps1.setString(2, groupId);
                ps1.setString(3, groupId + "%");
                affectNum += ps1.executeUpdate();
            }
            try (PreparedStatement ps2 = getPreparedStatement(updateGroupSql)) {
                if (ps2 == null) return affectNum;
                ps2.setString(1, newGroupId);
                ps2.setString(2, groupId);
                ps2.setString(3, groupId + "%");
                affectNum += ps2.executeUpdate();
            }
            return affectNum;
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized int updateShellNote(String id, String note) {
        String updateNote = "UPDATE shell SET note = ?, updateTime = ? WHERE id = ?";
        String updateTime = functions.getCurrentTime();

        try (PreparedStatement preparedStatement = getPreparedStatement(updateNote)) {
            if (preparedStatement == null) return 0;
            preparedStatement.setString(1, note);
            preparedStatement.setString(2, updateTime);
            preparedStatement.setString(3, id);
            return preparedStatement.executeUpdate();
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized String getShellNote(String id) {
        String selectShell = "SELECT note FROM shell WHERE id = ?";

        try (PreparedStatement preparedStatement = getPreparedStatement(selectShell)) {
            if (preparedStatement == null) return null;
            preparedStatement.setString(1, id);
            try (ResultSet rs = preparedStatement.executeQuery()) {
                return rs.next() ? rs.getString("note") : null;
            }
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static synchronized String[] getAllPlugin() {
        String selectPlugin = "SELECT pluginJarFile FROM plugin";
        ArrayList<String> pluginArrayList = new ArrayList<String>();

        try (Statement statement = getStatement()) {
            if (statement != null) {
                try (ResultSet resultSet = statement.executeQuery(selectPlugin)) {
                    while (resultSet.next()) {
                        pluginArrayList.add(resultSet.getString("pluginJarFile"));
                    }
                }
            }
        } catch (Exception e) {
            Log.error(e);
        }

        return pluginArrayList.toArray(new String[0]);
    }

    public static synchronized int removePlugin(String jarFile) {
        String deletePluginSql = "DELETE FROM plugin WHERE pluginJarFile=?";
        try (PreparedStatement preparedStatement = getPreparedStatement(deletePluginSql)) {
            if (preparedStatement == null) return 0;
            preparedStatement.setString(1, jarFile);
            return preparedStatement.executeUpdate();
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized int addPlugin(String jarFile) {
        String addPluginSql = "INSERT INTO plugin (pluginJarFile) VALUES (?)";
        try (PreparedStatement preparedStatement = getPreparedStatement(addPluginSql)) {
            if (preparedStatement == null) return 0;
            preparedStatement.setString(1, jarFile);
            return preparedStatement.executeUpdate();
        } catch (Exception e) {
            Log.error(e);
            return 0;
        }
    }

    public static synchronized boolean addSetingKV(String key, String value) {
        if (existsSetingKey(key)) {
            return updateSetingKV(key, value);
        }
        String insertSetingSql = "INSERT INTO seting (key, value) VALUES (?, ?)";
        try (PreparedStatement preparedStatement = getPreparedStatement(insertSetingSql)) {
            if (preparedStatement == null) return false;
            preparedStatement.setString(1, key);
            preparedStatement.setString(2, value);
            return preparedStatement.executeUpdate() > 0;
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public static synchronized boolean updateSetingKV(String key, String value) {
        if (ApplicationContext.isOpenC("isSuperLog") && value != null && value.length() < 150) {
            Log.log("updateSetingKV key:%s value:%s", new Object[]{key, value});
        }

        if (existsSetingKey(key)) {
            String updateSetingSql = "UPDATE seting set value=? WHERE key=?";
            try (PreparedStatement preparedStatement = getPreparedStatement(updateSetingSql)) {
                if (preparedStatement == null) return false;
                preparedStatement.setString(1, value);
                preparedStatement.setString(2, key);
                return preparedStatement.executeUpdate() > 0;
            } catch (Exception e) {
                Log.error(e);
                return false;
            }
        }
        return addSetingKV(key, value);
    }

    public static synchronized boolean removeSetingK(String key) {
        String deleteSetingSql = "DELETE FROM seting WHERE key=?";
        try (PreparedStatement preparedStatement = getPreparedStatement(deleteSetingSql)) {
            if (preparedStatement == null) return false;
            preparedStatement.setString(1, key);
            return preparedStatement.executeUpdate() > 0;
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    public static synchronized void clearShellEnv(String shellId) {
        String deleteEnvSql = "DELETE FROM shellEnv WHERE shellId=?";
        try (PreparedStatement preparedStatement = getPreparedStatement(deleteEnvSql)) {
            if (preparedStatement == null) return;
            preparedStatement.setString(1, shellId);
            preparedStatement.executeUpdate();
        } catch (Exception e) {
            Log.error(e);
        }
    }

    public static synchronized String getSetingValue(String key, String defaultVal) {
        String ret = getSetingValue(key);
        if (ret == null) {
            updateSetingKV(key, defaultVal);
            ret = defaultVal;
        }
        return ret;
    }

    public static synchronized String getSetingValue(String key) {
        String getSetingValueSql = "SELECT value FROM seting WHERE key=?";
        try (PreparedStatement preparedStatement = getPreparedStatement(getSetingValueSql)) {
            if (preparedStatement == null) return null;
            preparedStatement.setString(1, key);
            try (ResultSet resultSet = preparedStatement.executeQuery()) {
                return resultSet.next() ? resultSet.getString("value") : null;
            }
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    public static synchronized boolean getSetingBooleanValue(String key) {
        return getSetingBooleanValue(key, false);
    }

    public static synchronized boolean getSetingBooleanValue(String key, boolean defaultValue) {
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

    public static synchronized int getSetingIntValue(String key) {
        return getSetingIntValue(key, -1);
    }

    public static synchronized int getSetingIntValue(String key, int defaultValue) {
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

    public static synchronized String tryGetSetingValue(String key, String ret) {
        String tRet = getSetingValue(key);
        return tRet == null ? ret : tRet;
    }

    public static synchronized boolean existsSetingKey(String key) {
        String selectKeyNumSql = "SELECT COUNT(1) as c FROM seting WHERE key=?";
        try (PreparedStatement preparedStatement = getPreparedStatement(selectKeyNumSql)) {
            if (preparedStatement == null) return false;
            preparedStatement.setString(1, key);
            try (ResultSet rs = preparedStatement.executeQuery()) {
                return rs.next() && rs.getInt("c") > 0;
            }
        } catch (Exception e) {
            Log.error(e);
            return false;
        }
    }

    /**
     * Kept for binary compatibility with compiled classes in gsl5.jar.
     * Prefer high-level synchronized Db methods or hold synchronized (Db.class) when using directly.
     */
    public static synchronized PreparedStatement getPreparedStatement(String sql) {
        Connection conn = dbConn;
        if (conn != null) {
            try {
                return conn.prepareStatement(sql);
            } catch (SQLException e) {
                Log.error(e);
                return null;
            }
        }
        return null;
    }

    /**
     * Kept for binary compatibility with compiled classes in gsl5.jar.
     * Prefer high-level synchronized Db methods or hold synchronized (Db.class) when using directly.
     */
    public static synchronized Statement getStatement() {
        Connection conn = dbConn;
        if (conn != null) {
            try {
                return conn.createStatement();
            } catch (SQLException e) {
                Log.error(e);
                return null;
            }
        }
        return null;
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

    public static synchronized void Tclose() {
        try {
            if (dbConn != null && !dbConn.isClosed()) {
                dbConn.close();
            }
        } catch (SQLException e) {
            Log.error(e);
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

            if (!tableExists("shell")) {
                executeInitSql("CREATE TABLE shell ( id text NOT NULL,  url TEXT NOT NULL,  password TEXT NOT NULL,  secretKey TEXT NOT NULL,  payload TEXT NOT NULL,  cryption TEXT NOT NULL,  encoding TEXT NOT NULL,  headers TEXT NOT NULL,  reqLeft TEXT NOT NULL,  reqRight TEXT NOT NULL,  connTimeout integer NOT NULL,  readTimeout integer NOT NULL,  proxyType TEXT NOT NULL,  proxyHost TEXT NOT NULL,  proxyPort TEXT NOT NULL,  remark TEXT NOT NULL,  note TEXT NOT NULL,  createTime TEXT NOT NULL,  updateTime text NOT NULL,  PRIMARY KEY (id))");
            }
            if (!tableExists("plugin")) {
                executeInitSql("CREATE TABLE plugin (pluginJarFile TEXT NOT NULL,PRIMARY KEY (pluginJarFile))");
            }
            if (!tableExists("seting")) {
                executeInitSql("CREATE TABLE seting (key TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY (key))");
            }
            if (!tableExists("shellEnv")) {
                executeInitSql("CREATE TABLE shellEnv (shellId text NOT NULL,key TEXT NOT NULL,value TEXT);");
            }
            if (!tableExists("shellGroup")) {
                executeInitSql("CREATE TABLE shellGroup (groupId text NOT NULL,  PRIMARY KEY (groupId));");
            }

            dbConn.setAutoCommit(true);

            try {
                try (PreparedStatement pt = getPreparedStatement("UPDATE shell SET payload='CSharpDynamicPayload' WHERE payload='CShapDynamicPayload'")) {
                    if (pt != null) pt.executeUpdate();
                }
                try (PreparedStatement pt = getPreparedStatement("UPDATE shell SET cryption = REPLACE(cryption,'CSHAP','CSHARP')")) {
                    if (pt != null) pt.executeUpdate();
                }
            } catch (Exception e) {
                Log.error(e);
            }

            functions.addShutdownHook(Db.class, (Object) null);
        } catch (Throwable t) {
            Log.error(t);
            GOptionPane.showMessageDialog((Component) null, "\u6570\u636e\u5e93\u521d\u59cb\u5316\u5931\u8d25: " + t.getMessage());
            System.exit(0);
        }
    }
}
