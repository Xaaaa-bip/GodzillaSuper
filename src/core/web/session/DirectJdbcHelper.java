package core.web.session;

import core.ApplicationContext;
import core.Db;
import core.shell.ShellEntity;
import core.ui.component.model.DbInfo;
import java.io.File;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Helper for direct JDBC Database Shell sessions (postgresql / mysql / sqlite / oracle / sqlserver)
 * when a Shell target uses a {@code jdbc:...} URL without an HTTP WebShell transport.
 */
public final class DirectJdbcHelper {

    public static final String DIRECT_PAYLOAD = "DirectJdbcPayload";
    public static final String DIRECT_CRYPTION = "DIRECT_JDBC";
    public static final String DEFAULT_CONFIG_NAME = "DIRECT_JDBC_TARGET";

    private static final List<String> SUPPORTED_TYPES = Arrays.asList(
            "postgresql", "mysql", "sqlite", "oracle", "sqlserver");

    private static final List<String> BLOCKED_JDBC_PROPERTIES = Arrays.asList(
            "allowloadlocalinfile", "allowurlinlocalinfile", "allowpublickeyretrieval",
            "autodeserialize", "queryinterceptors", "statementinterceptors",
            "exceptioninterceptors", "connectionlifecycleinterceptors",
            "authenticationplugins", "defaultauthenticationplugin",
            "customsocketfactory", "socketfactory", "sslfactory",
            "sslpasswordcallback", "sslhostnameverifier", "authenticationpluginclassname",
            "trustcertificatekeystoreurl", "clientcertificatekeystoreurl",
            "init=", "script=", "loggerfile", "javaobject", "detectcustomcollations");

    private static final Pattern SAFE_DB_NAME = Pattern.compile("^[A-Za-z0-9_.\\-]+$");

    private DirectJdbcHelper() {
    }

    public static boolean looksLikeJdbcUrl(String url) {
        return url != null && url.trim().toLowerCase(Locale.ROOT).startsWith("jdbc:");
    }

    public static boolean isDirectJdbc(ShellEntity sh) {
        if (sh == null) return false;
        String url = sh.getUrl();
        if (!looksLikeJdbcUrl(url)) {
            return false;
        }
        String cry = sh.getCryption() == null ? "" : sh.getCryption().trim();
        String pay = sh.getPayload() == null ? "" : sh.getPayload().trim();
        return DIRECT_CRYPTION.equalsIgnoreCase(cry) || DIRECT_PAYLOAD.equalsIgnoreCase(pay);
    }

    private static String decodePercentIteratively(String input) {
        String cur = input;
        for (int pass = 0; pass < 4; pass++) {
            StringBuilder sb = new StringBuilder(cur.length());
            boolean changed = false;
            for (int i = 0; i < cur.length(); i++) {
                char c = cur.charAt(i);
                if (c == '%') {
                    if (i + 2 >= cur.length()) {
                        throw new IllegalArgumentException("Malformed percent escape in JDBC URL");
                    }
                    int hi = Character.digit(cur.charAt(i + 1), 16);
                    int lo = Character.digit(cur.charAt(i + 2), 16);
                    if (hi < 0 || lo < 0) {
                        throw new IllegalArgumentException("Invalid percent escape in JDBC URL");
                    }
                    sb.append((char) ((hi << 4) | lo));
                    i += 2;
                    changed = true;
                } else {
                    sb.append(c);
                }
            }
            cur = sb.toString();
            if (!changed) {
                return cur;
            }
        }
        // Reject deeply nested percent-encoding after 4 passes (e.g. %252561...)
        if (cur.indexOf('%') >= 0) {
            throw new IllegalArgumentException("Excessive percent encoding in JDBC URL");
        }
        return cur;
    }

    /** Rejects unsupported schemes, RCE/file-exfil JDBC properties, and the local GSL5 app database itself. */
    public static String validateJdbcUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("JDBC URL is required");
        }
        String u = rawUrl.trim();
        if (u.indexOf('\0') >= 0 || u.indexOf('\r') >= 0 || u.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Invalid control character in JDBC URL");
        }
        String low = u.toLowerCase(Locale.ROOT);
        if (!(low.startsWith("jdbc:mysql://")
                || low.startsWith("jdbc:postgresql://")
                || low.startsWith("jdbc:sqlserver://")
                || low.startsWith("jdbc:oracle:thin:@")
                || low.startsWith("jdbc:sqlite:"))) {
            throw new IllegalArgumentException("Unsupported JDBC scheme (allowed: mysql, postgresql, sqlserver, oracle, sqlite)");
        }
        String decoded = decodePercentIteratively(u);
        if (decoded.indexOf('\0') >= 0 || decoded.indexOf('\r') >= 0 || decoded.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Invalid encoded control character in JDBC URL");
        }
        String decodedLow = decoded.toLowerCase(Locale.ROOT);
        String collapsed = decodedLow.replace("\\", "").replaceAll("\\s+", "");
        for (String blocked : BLOCKED_JDBC_PROPERTIES) {
            if (low.contains(blocked) || decodedLow.contains(blocked) || collapsed.contains(blocked)) {
                throw new IllegalArgumentException("Forbidden JDBC property in URL: " + blocked);
            }
        }
        if (low.startsWith("jdbc:sqlite:")) {
            if (low.startsWith("jdbc:sqlite:file:") || decodedLow.startsWith("jdbc:sqlite:file:")) {
                throw new IllegalArgumentException("SQLite file: URI mode is forbidden (provide a plain filesystem path)");
            }
            if (u.indexOf('?') >= 0 || decoded.indexOf('?') >= 0) {
                throw new IllegalArgumentException("Query parameters are not allowed in SQLite JDBC URL");
            }
            String pathPart = u.substring("jdbc:sqlite:".length()).trim();
            if (pathPart.isEmpty() || ":memory:".equalsIgnoreCase(pathPart) || pathPart.contains("..")) {
                throw new IllegalArgumentException("SQLite path must point to a concrete non-traversal database file");
            }
            try {
                File targetFile = new File(pathPart).getCanonicalFile();
                if (targetFile.isDirectory()) {
                    throw new IllegalArgumentException("SQLite path cannot be a directory");
                }
                String requestedPath = targetFile.getAbsolutePath();
                String requestedNameLow = targetFile.getName().toLowerCase(Locale.ROOT);
                if ("config.yaml".equals(requestedNameLow) || "config.yml".equals(requestedNameLow)
                        || "mcp.token".equals(requestedNameLow) || requestedNameLow.endsWith(".jar")) {
                    throw new IllegalArgumentException("Connecting directly to GSL5 configuration/binary file is forbidden");
                }
                String defaultPath = new File(Db.resolveDefaultDbPath()).getCanonicalPath();
                if (defaultPath.equalsIgnoreCase(requestedPath)) {
                    throw new IllegalArgumentException("Connecting directly to GSL5 internal data.db as a target is forbidden");
                }
                String activeUrl = Db.getDbUrl();
                if (activeUrl != null && activeUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:sqlite:")) {
                    String activePath = new File(activeUrl.substring("jdbc:sqlite:".length()).trim()).getCanonicalPath();
                    if (activePath.equalsIgnoreCase(requestedPath)) {
                        throw new IllegalArgumentException("Connecting directly to active GSL5 SQLite DB as a target is forbidden");
                    }
                }
            } catch (IllegalArgumentException rethrow) {
                throw rethrow;
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid SQLite database path: " + e.getMessage(), e);
            }
        }
        return u;
    }

    public static void validateSqliteStatement(String sql) {
        if (sql == null) throw new IllegalArgumentException("SQL is required");
        String s = sql.replaceAll("(?s)/\\*.*?\\*/", " ");
        s = s.replaceAll("--[^\\r\\n]*", " ");
        s = s.trim();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        if (s.indexOf(';') >= 0) {
            throw new IllegalArgumentException("SQLite direct mode allows a single statement only");
        }
        String upper = s.toUpperCase(Locale.ROOT);
        String[] patterns = new String[]{
                "\\bATTACH\\b", "\\bDETACH\\b", "\\bPRAGMA\\b", "\\bVACUUM\\b",
                "\\bLOAD_EXTENSION\\b", "\\bREADFILE\\b", "\\bWRITEFILE\\b",
                "\\bFTS3_TOKENIZER\\b", "\\bZIPFILE\\b", "\\bSQLITE_DBPAGE\\b",
                "\\bSQLITE_DBSTATUS\\b", "\\bEDIT\\s*\\(", "CREATE\\s+VIRTUAL\\s+TABLE"
        };
        for (String pat : patterns) {
            if (java.util.regex.Pattern.compile(pat).matcher(upper).find()) {
                throw new IllegalArgumentException("Forbidden SQLite statement/keyword in direct mode: " + pat);
            }
        }
    }

    public static String inferDbType(String url) {
        if (url == null) return "mysql";
        String low = url.trim().toLowerCase(Locale.ROOT);
        if (low.startsWith("jdbc:postgresql:")) return "postgresql";
        if (low.startsWith("jdbc:sqlite:")) return "sqlite";
        if (low.startsWith("jdbc:oracle:")) return "oracle";
        if (low.startsWith("jdbc:sqlserver:")) return "sqlserver";
        return "mysql";
    }

    public static List<String> getSupportedTypes() {
        return SUPPORTED_TYPES;
    }

    public static Connection openConnection(ShellEntity sh) throws SQLException {
        return openConnection(sh.getUrl(), sh.getPassword(), sh.getSecretKey());
    }

    public static Connection openConnection(String rawUrl, String username, String password) throws SQLException {
        String url = validateJdbcUrl(rawUrl);
        ensureDriversLoaded();
        DriverManager.setLoginTimeout(8);
        String user = username == null ? "" : username;
        String pass = password == null ? "" : password;
        if (url.toLowerCase(Locale.ROOT).startsWith("jdbc:sqlite:")) {
            return DriverManager.getConnection(url);
        }
        return DriverManager.getConnection(url, user, pass);
    }

    public static Map<String, Object> probeBasics(ShellEntity sh) throws SQLException {
        long t0 = System.currentTimeMillis();
        try (Connection conn = openConnection(sh)) {
            DatabaseMetaData meta = conn.getMetaData();
            String prod = safe(meta.getDatabaseProductName());
            String ver = safe(meta.getDatabaseProductVersion());
            String user = safe(meta.getUserName());
            String drv = safe(meta.getDriverName());
            String drvVer = safe(meta.getDriverVersion());
            long elapsed = System.currentTimeMillis() - t0;

            StringBuilder summary = new StringBuilder();
            summary.append("[Direct JDBC Session]\n");
            summary.append("DB Type      : ").append(inferDbType(sh.getUrl())).append("\n");
            summary.append("Product      : ").append(prod).append(" ").append(ver).append("\n");
            summary.append("Driver       : ").append(drv).append(" (").append(drvVer).append(")\n");
            summary.append("Current User : ").append(user).append("\n");
            summary.append("Connect Time : ").append(elapsed).append(" ms\n");

            Map<String, Object> info = new LinkedHashMap<String, Object>();
            info.put("basicsInfo", summary.toString());
            info.put("osInfo", "JDBC: " + prod + " " + ver);
            info.put("currentUser", user.isEmpty() ? safe(sh.getPassword()) : user);
            info.put("currentDir", inferDbType(sh.getUrl()));
            info.put("webDir", "");
            info.put("tempDir", "");
            info.put("isWindows", false);
            info.put("isX64", true);
            info.put("isAlive", true);
            info.put("mode", "direct-jdbc");
            return info;
        }
    }

    public static DbInfo syntheticDefaultDbInfo(ShellEntity sh) {
        DbInfo info = new DbInfo();
        String url = sh.getUrl() == null ? "" : sh.getUrl().trim();
        info.setConfigName(DEFAULT_CONFIG_NAME);
        info.setDatabaseType(inferDbType(url));
        info.setConnectionString(url);
        info.setUsername(sh.getPassword() == null ? "" : sh.getPassword());
        info.setPassword(sh.getSecretKey() == null ? "" : sh.getSecretKey());
        info.setDatabaseCharset(sh.getEncoding() == null || "Auto".equalsIgnoreCase(sh.getEncoding())
                ? "UTF-8" : sh.getEncoding());
        info.setHost(extractHostFromUrl(url));
        info.setPort(extractPortFromUrl(url, inferDbType(url)));
        return info;
    }

    public static String resolveExecutionUrl(ShellEntity sh, DbInfo info) {
        String customCs = info != null && info.getConnectionString() != null
                ? info.getConnectionString().trim() : "";
        String url = (!customCs.isEmpty() && customCs.toLowerCase(Locale.ROOT).startsWith("jdbc:"))
                ? customCs : sh.getUrl();
        String currentDb = info != null && info.getCurrentDatabase() != null
                ? info.getCurrentDatabase().trim() : "";
        if (!currentDb.isEmpty() && SAFE_DB_NAME.matcher(currentDb).matches()
                && url != null && url.toLowerCase(Locale.ROOT).startsWith("jdbc:postgresql://")) {
            int q = url.indexOf('?');
            String base = q >= 0 ? url.substring(0, q) : url;
            String qs = q >= 0 ? url.substring(q) : "";
            int schemeIdx = base.indexOf("://");
            int slash = base.indexOf('/', schemeIdx + 3);
            url = (slash >= 0 ? base.substring(0, slash + 1) : (base + "/")) + currentDb + qs;
        }
        return validateJdbcUrl(url);
    }

    public static Map<String, Object> execSql(ShellEntity sh, DbInfo info, String execType, String sql) throws SQLException {
        String url = resolveExecutionUrl(sh, info);
        if ("sqlite".equalsIgnoreCase(inferDbType(url))) {
            validateSqliteStatement(sql);
        }
        String user = (info != null && info.getUsername() != null && !info.getUsername().isEmpty())
                ? info.getUsername() : sh.getPassword();
        String pass = (info != null && info.getPassword() != null && !info.getPassword().isEmpty())
                ? info.getPassword() : sh.getSecretKey();
        String currentDb = info != null && info.getCurrentDatabase() != null
                ? info.getCurrentDatabase().trim() : "";

        long t0 = System.currentTimeMillis();
        try (Connection conn = openConnection(url, user, pass)) {
            if (!currentDb.isEmpty() && SAFE_DB_NAME.matcher(currentDb).matches()
                    && "mysql".equalsIgnoreCase(inferDbType(url))) {
                try {
                    conn.setCatalog(currentDb);
                } catch (Throwable ignored) {
                }
            }
            try (Statement stmt = conn.createStatement()) {
                stmt.setQueryTimeout(15);
                stmt.setMaxRows(2000);
                boolean isUpdate = "update".equalsIgnoreCase(execType);
                List<String> columns = new ArrayList<String>();
                List<List<String>> rows = new ArrayList<List<String>>();
                if (isUpdate) {
                    int affected = stmt.executeUpdate(sql);
                    columns.add("affected");
                    rows.add(Collections.singletonList(String.valueOf(affected)));
                } else {
                    boolean hasRs = stmt.execute(sql);
                    if (hasRs) {
                        try (ResultSet rs = stmt.getResultSet()) {
                            ResultSetMetaData rmd = rs.getMetaData();
                            int colCount = rmd.getColumnCount();
                            for (int i = 1; i <= colCount; i++) {
                                columns.add(safe(rmd.getColumnLabel(i)));
                            }
                            while (rs.next()) {
                                List<String> row = new ArrayList<String>(colCount);
                                for (int i = 1; i <= colCount; i++) {
                                    Object val = rs.getObject(i);
                                    row.add(val == null ? "NULL" : String.valueOf(val));
                                }
                                rows.add(row);
                            }
                        }
                    } else {
                        columns.add("affected");
                        rows.add(Collections.singletonList(String.valueOf(stmt.getUpdateCount())));
                    }
                }
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("elapsedMs", System.currentTimeMillis() - t0);
                out.put("columns", columns);
                out.put("rows", rows);
                return out;
            }
        }
    }

    private static volatile boolean driversLoaded = false;

    private static synchronized void ensureDriversLoaded() {
        if (driversLoaded) return;
        ClassLoader pluginCl = ApplicationContext.getPluginClassLoader();
        if (pluginCl == null) return;
        try {
            ServiceLoader<Driver> sl = ServiceLoader.load(Driver.class, pluginCl);
            for (Driver d : sl) {
                try {
                    DriverManager.registerDriver(new DriverShim(d));
                } catch (Throwable ignored) {
                }
            }
            driversLoaded = true;
        } catch (Throwable ignored) {
        }
    }

    private static String extractHostFromUrl(String url) {
        int idx = url.indexOf("://");
        if (idx < 0) return "127.0.0.1";
        String rest = url.substring(idx + 3);
        int end = rest.length();
        for (char c : new char[]{'/', ':', ';', '?'}) {
            int p = rest.indexOf(c);
            if (p >= 0 && p < end) end = p;
        }
        String h = rest.substring(0, end).trim();
        return h.isEmpty() ? "127.0.0.1" : h;
    }

    private static int extractPortFromUrl(String url, String dbType) {
        int idx = url.indexOf("://");
        if (idx >= 0) {
            String rest = url.substring(idx + 3);
            int colon = rest.indexOf(':');
            if (colon >= 0) {
                String after = rest.substring(colon + 1);
                StringBuilder digits = new StringBuilder();
                for (int i = 0; i < after.length(); i++) {
                    char ch = after.charAt(i);
                    if (ch >= '0' && ch <= '9') digits.append(ch);
                    else break;
                }
                if (digits.length() > 0) {
                    try {
                        return Integer.parseInt(digits.toString());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if ("postgresql".equals(dbType)) return 5432;
        if ("oracle".equals(dbType)) return 1521;
        if ("sqlserver".equals(dbType)) return 1433;
        if ("sqlite".equals(dbType)) return 0;
        return 3306;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    /** Bridges JDBC drivers loaded inside CoreClassLoader into DriverManager (system classloader visibility). */
    private static final class DriverShim implements Driver {
        private final Driver delegate;

        DriverShim(Driver delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean acceptsURL(String u) throws SQLException {
            return delegate.acceptsURL(u);
        }

        @Override
        public Connection connect(String u, Properties p) throws SQLException {
            return delegate.connect(u, p);
        }

        @Override
        public int getMajorVersion() {
            return delegate.getMajorVersion();
        }

        @Override
        public int getMinorVersion() {
            return delegate.getMinorVersion();
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String u, Properties p) throws SQLException {
            return delegate.getPropertyInfo(u, p);
        }

        @Override
        public boolean jdbcCompliant() {
            return delegate.jdbcCompliant();
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }
    }
}
