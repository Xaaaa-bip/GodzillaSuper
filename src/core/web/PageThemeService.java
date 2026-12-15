package core.web;

import core.Db;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.Headers;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Login page style + custom login page package management for the Web mode.
 *
 * Built-in login styles: ruoyi (default), jeecg, topsec (original TopSec VPN look).
 * Custom pages: static HTML/CSS/JS bundles uploaded as a ZIP, extracted under
 * {@code web-pages/<name>/} (cwd-relative) and served at
 * {@code /custom-page/<name>/...} for use inside the login iframe.
 */
public final class PageThemeService {

    public static final String SETTING_LOGIN_STYLE = "web.login.style";
    public static final String SETTING_CUSTOM_PAGE = "web.login.custom";
    public static final String DEFAULT_STYLE = "ruoyi";

    private static final String CUSTOM_PREFIX = "/custom-page/";
    private static final String BRIDGE_SCRIPT_TAG = "<script src=\"/custom-login-bridge.js\"></script>";

    private static final long MAX_ZIP_BYTES = 64L * 1024L * 1024L;
    private static final long MAX_UNCOMPRESSED_BYTES = 96L * 1024L * 1024L;
    private static final int MAX_ZIP_ENTRIES = 4000;

    private PageThemeService() {
    }

    public static long maxZipBytes() {
        return MAX_ZIP_BYTES;
    }

    // ------------------------------------------------------------------ settings

    private static String setting(String key, String def) {
        try {
            String v = Db.getSetingValue(key);
            if (v == null || v.trim().isEmpty()) return def;
            return v.trim();
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static void saveSetting(String key, String value) {
        try {
            Db.updateSetingKV(key, value == null ? "" : value);
        } catch (Throwable t) {
            // ignore persistence errors (read-only DB etc.)
        }
    }

    public static String normalizeStyle(String style) {
        if (style == null) return DEFAULT_STYLE;
        String s = style.trim().toLowerCase(Locale.ROOT);
        if ("ruoyi".equals(s) || "jeecg".equals(s) || "topsec".equals(s)
                || "qax".equals(s) || "dbapp".equals(s) || "nsfocus".equals(s)
                || "finereport".equals(s) || "hoyoverse".equals(s)) {
            return s;
        }
        return DEFAULT_STYLE;
    }

    public static String getActiveLoginStyle() {
        return normalizeStyle(setting(SETTING_LOGIN_STYLE, DEFAULT_STYLE));
    }

    public static String getActiveCustomPage() {
        String name = setting(SETTING_CUSTOM_PAGE, "");
        if (name.isEmpty()) return "";
        if (packageDir(name) == null) return "";
        return name;
    }

    public static List<Map<String, Object>> listLoginStyles() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        list.add(styleItem("ruoyi", "RuoYi 风格", "若依后台管理系统风格登录页（默认）"));
        list.add(styleItem("jeecg", "JeecgBoot 风格", "JeecgBoot 企业级低代码平台风格登录页"));
        list.add(styleItem("topsec", "天融信 VPN 风格", "原版天融信下一代 VPN 登录页"));
        list.add(styleItem("qax", "奇安信 网神运维安全管理系统", "奇安信网神运维安全管理系统风格登录页"));
        list.add(styleItem("dbapp", "明御 APT 攻击预警平台", "安恒 明御APT攻击预警平台风格登录页"));
        list.add(styleItem("nsfocus", "绿盟 NF 防火墙", "绿盟 NSFOCUS Firewall 风格登录页"));
        list.add(styleItem("finereport", "帆软 数据决策系统", "帆软 FineReport 数据决策系统风格登录页"));
        list.add(styleItem("hoyoverse", "HoYoverse 账号登录", "HoYoverse 账号登录风格登录页"));
        return list;
    }

    private static Map<String, Object> styleItem(String id, String name, String desc) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", id);
        m.put("name", name);
        m.put("desc", desc);
        return m;
    }

    public static Map<String, Object> snapshot() {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("activeLoginStyle", getActiveLoginStyle());
        out.put("activeCustomPage", getActiveCustomPage());
        out.put("loginStyles", listLoginStyles());
        out.put("customPages", listCustomPages());
        return out;
    }

    public static Map<String, Object> setLoginStyle(String style) {
        String s = normalizeStyle(style);
        saveSetting(SETTING_LOGIN_STYLE, s);
        saveSetting(SETTING_CUSTOM_PAGE, "");
        return snapshot();
    }

    public static Map<String, Object> setCustomPage(String name) {
        if (name == null || name.trim().isEmpty() || "default".equalsIgnoreCase(name.trim())) {
            saveSetting(SETTING_CUSTOM_PAGE, "");
            return snapshot();
        }
        String n = name.trim();
        if (packageDir(n) == null) {
            throw new IllegalArgumentException("自定义登录页不存在: " + n);
        }
        saveSetting(SETTING_CUSTOM_PAGE, n);
        return snapshot();
    }

    public static Map<String, Object> deleteCustomPage(String name) {
        String n = name == null ? "" : name.trim();
        Path pkg = packageDir(n);
        if (pkg == null) {
            throw new IllegalArgumentException("自定义登录页不存在: " + n);
        }
        if (n.equals(getActiveCustomPage())) {
            saveSetting(SETTING_CUSTOM_PAGE, "");
        }
        deleteRecursively(pkg);
        return snapshot();
    }

    // ------------------------------------------------------------------ package fs

    private static Path webPagesRoot() {
        Path root = Paths.get(System.getProperty("user.dir", "."), "web-pages").toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException ignored) {
        }
        return root;
    }

    private static boolean isValidName(String name) {
        if (name == null) return false;
        if (name.length() == 0 || name.length() > 64) return false;
        if (".".equals(name) || "..".equals(name)) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    private static Path packageDir(String name) {
        if (!isValidName(name)) return null;
        Path root = webPagesRoot();
        Path dir = root.resolve(name).normalize();
        if (!dir.startsWith(root) || !Files.isDirectory(dir)) return null;
        return dir;
    }

    private static String sanitizeName(String raw) {
        String s = raw == null ? "" : raw.replace('\\', '/');
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        if (s.toLowerCase(Locale.ROOT).endsWith(".zip")) s = s.substring(0, s.length() - 4);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-';
            sb.append(ok ? c : '_');
        }
        String out = sb.toString().replaceAll("_+", "_").replaceAll("^_+|_+$", "");
        if (out.isEmpty()) out = "page";
        if (out.length() > 40) out = out.substring(0, 40);
        return out;
    }

    /** Locate the directory containing index.html (root itself or deepest single nested folder). */
    private static Path findIndexRoot(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return null;
        if (Files.isRegularFile(dir.resolve("index.html"))) return dir;
        Path best = null;
        int bestDepth = Integer.MAX_VALUE;
        try (Stream<Path> stream = Files.walk(dir, 4)) {
            List<Path> hits = new ArrayList<Path>();
            stream.forEach(p -> {
                if (Files.isRegularFile(p) && "index.html".equalsIgnoreCase(p.getFileName().toString())) {
                    hits.add(p);
                }
            });
            for (Path hit : hits) {
                int depth = dir.relativize(hit).getNameCount();
                if (depth < bestDepth) {
                    bestDepth = depth;
                    best = hit.getParent();
                }
            }
        } catch (Exception ignored) {
        }
        return best;
    }

    private static String rootRel(Path pkgDir, Path root) {
        if (pkgDir == null || root == null) return "";
        String rel = pkgDir.relativize(root).toString().replace('\\', '/');
        return ".".equals(rel) ? "" : rel;
    }

    public static List<Map<String, Object>> listCustomPages() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        Path root = webPagesRoot();
        File[] children = root.toFile().listFiles();
        if (children == null) return list;
        String active = getActiveCustomPage();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        for (File f : children) {
            if (!f.isDirectory()) continue;
            String name = f.getName();
            if (name.startsWith(".") || !isValidName(name)) continue;
            Path pkg = f.toPath();
            Path idxRoot = findIndexRoot(pkg);
            if (idxRoot == null) continue;
            long size = 0;
            int files = 0;
            try (Stream<Path> st = Files.walk(pkg)) {
                for (java.util.Iterator<Path> it = st.iterator(); it.hasNext(); ) {
                    Path p = it.next();
                    if (Files.isRegularFile(p)) {
                        files++;
                        size += Files.size(p);
                    }
                }
            } catch (Exception ignored) {
            }
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("name", name);
            m.put("title", name);
            m.put("root", rootRel(pkg, idxRoot));
            m.put("fileCount", files);
            m.put("sizeBytes", size);
            m.put("uploadedAt", fmt.format(new Date(f.lastModified())));
            m.put("active", name.equals(active));
            list.add(m);
        }
        Collections.sort(list, new Comparator<Map<String, Object>>() {
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                return String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name")));
            }
        });
        return list;
    }

    // ------------------------------------------------------------------ zip upload

    /**
     * Extract a ZIP containing a static login page (index.html + assets) under web-pages/<name>/
     * and switch the active login page to it immediately.
     */
    public static Map<String, Object> uploadZip(Path zipFile, String originalFileName, String providedName) {
        String base = (providedName != null && !providedName.trim().isEmpty())
                ? providedName.trim() : (originalFileName == null ? "page" : originalFileName);
        String name = sanitizeName(base);
        Path root = webPagesRoot();
        Path tmpDir = null;
        try {
            tmpDir = Files.createTempDirectory(root, ".upload_");
            extractZipSafely(zipFile, tmpDir);
            if (findIndexRoot(tmpDir) == null) {
                throw new IllegalArgumentException("ZIP 中未找到 index.html（可将 index.html 放在压缩包根目录或子目录中）");
            }
            Path target = root.resolve(name).normalize();
            if (!target.startsWith(root) || !isValidName(name)) {
                throw new IllegalArgumentException("非法的页面名称");
            }
            if (Files.exists(target)) {
                deleteRecursively(target);
            }
            Files.move(tmpDir, target);
            tmpDir = null;
            saveSetting(SETTING_CUSTOM_PAGE, name);
            Map<String, Object> out = snapshot();
            out.put("uploaded", name);
            return out;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("处理 ZIP 失败: " + e.getMessage());
        } finally {
            if (tmpDir != null) {
                deleteRecursively(tmpDir);
            }
        }
    }

    private static void extractZipSafely(Path zipFile, Path destDir) throws IOException {
        Path dest = destDir.toAbsolutePath().normalize();
        long total = 0;
        int count = 0;
        ZipFile zf = null;
        try {
            zf = new ZipFile(zipFile.toFile());
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String rawName = entry.getName();
                if (rawName == null) continue;
                String entryName = rawName.replace('\\', '/');
                if (entryName.startsWith("__MACOSX/") || entryName.contains("/__MACOSX/")) continue;
                if (entryName.startsWith("/") || entryName.contains("../") || "..".equals(entryName)) {
                    throw new IllegalArgumentException("ZIP 内包含非法路径: " + rawName);
                }
                if (++count > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException("ZIP 文件数量过多");
                }
                Path out = dest.resolve(entryName).normalize();
                if (!out.startsWith(dest)) {
                    throw new IllegalArgumentException("ZIP 内包含非法路径: " + rawName);
                }
                if (entry.isDirectory() || entryName.endsWith("/")) {
                    Files.createDirectories(out);
                    continue;
                }
                Path parent = out.getParent();
                if (parent != null) Files.createDirectories(parent);
                InputStream in = zf.getInputStream(entry);
                try {
                    OutputStream os = Files.newOutputStream(out);
                    try {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            total += n;
                            if (total > MAX_UNCOMPRESSED_BYTES) {
                                throw new IllegalArgumentException("ZIP 解压后体积过大");
                            }
                            os.write(buf, 0, n);
                        }
                    } finally {
                        os.close();
                    }
                } finally {
                    in.close();
                }
            }
        } finally {
            if (zf != null) {
                try { zf.close(); } catch (Exception ignored) { }
            }
        }
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> st = Files.walk(dir)) {
            List<Path> all = new ArrayList<Path>();
            st.forEach(all::add);
            Collections.sort(all, new Comparator<Path>() {
                public int compare(Path a, Path b) {
                    return b.getNameCount() - a.getNameCount();
                }
            });
            for (Path p : all) {
                try { Files.deleteIfExists(p); } catch (Exception ignored) { }
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ serving

    private static String contentTypeOf(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html; charset=UTF-8";
        if (lower.endsWith(".css")) return "text/css; charset=UTF-8";
        if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript; charset=UTF-8";
        if (lower.endsWith(".json") || lower.endsWith(".map")) return "application/json; charset=UTF-8";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".ico")) return "image/x-icon";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".woff")) return "font/woff";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".ttf")) return "font/ttf";
        if (lower.endsWith(".eot")) return "application/vnd.ms-fontobject";
        if (lower.endsWith(".wasm")) return "application/wasm";
        if (lower.endsWith(".txt")) return "text/plain; charset=UTF-8";
        if (lower.endsWith(".xml")) return "application/xml; charset=UTF-8";
        return "application/octet-stream";
    }

    private static byte[] readResourceBytes(String resource) {
        InputStream in = PageThemeService.class.getClassLoader().getResourceAsStream(resource);
        if (in == null) return null;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Exception ignored) {
            return null;
        } finally {
            try { in.close(); } catch (Exception ignored) { }
        }
    }

    public static boolean isCustomPagePath(String path) {
        return path != null && path.startsWith(CUSTOM_PREFIX);
    }

    /**
     * Serve a static file from an uploaded custom login page package under /custom-page/<name>/...
     * HTML responses get the login bridge script injected before &lt;/body&gt;.
     */
    public static void serveCustomFile(HttpServerExchange exchange, String path) {
        String rest = path.substring(CUSTOM_PREFIX.length());
        int slash = rest.indexOf('/');
        if (slash <= 0) {
            sendPlain(exchange, 404, "Not Found");
            return;
        }
        String name = rest.substring(0, slash);
        String rel = rest.substring(slash + 1);
        if (rel.isEmpty()) rel = "index.html";
        Path pkg = packageDir(name);
        if (pkg == null) {
            sendPlain(exchange, 404, "Custom login page not found");
            return;
        }
        Path root = findIndexRoot(pkg);
        if (root == null) {
            sendPlain(exchange, 404, "Custom login page has no index.html");
            return;
        }
        Path candidate = root.resolve(rel).normalize();
        if (!candidate.startsWith(root)) {
            sendPlain(exchange, 400, "Invalid path");
            return;
        }
        if (Files.isDirectory(candidate)) candidate = candidate.resolve("index.html");
        if (!Files.isRegularFile(candidate)) {
            if (rel.indexOf('.') < 0) {
                candidate = root.resolve("index.html");
            }
            if (!Files.isRegularFile(candidate)) {
                sendPlain(exchange, 404, "File not found");
                return;
            }
        }
        try {
            byte[] data = Files.readAllBytes(candidate);
            String ct = contentTypeOf(candidate.getFileName().toString());
            if (ct.startsWith("text/html")) {
                String html = new String(data, StandardCharsets.UTF_8);
                if (!html.contains("/custom-login-bridge.js")) {
                    int idx = html.toLowerCase(Locale.ROOT).lastIndexOf("</body>");
                    if (idx >= 0) {
                        html = html.substring(0, idx) + BRIDGE_SCRIPT_TAG + "\n" + html.substring(idx);
                    } else {
                        html = html + "\n" + BRIDGE_SCRIPT_TAG + "\n";
                    }
                }
                data = html.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().put(Headers.CACHE_CONTROL, "no-cache");
                exchange.getResponseHeaders().put(
                        io.undertow.util.HttpString.tryFromString("Content-Security-Policy"),
                        "sandbox allow-scripts allow-forms");
            } else {
                exchange.getResponseHeaders().put(Headers.CACHE_CONTROL, "public, max-age=3600");
            }
            exchange.getResponseHeaders().put(Headers.CONTENT_TYPE, ct);
            exchange.getResponseSender().send(ByteBuffer.wrap(data));
        } catch (Exception e) {
            sendPlain(exchange, 500, "Failed to read file");
        }
    }

    private static void sendPlain(HttpServerExchange exchange, int status, String text) {
        exchange.setStatusCode(status);
        exchange.getResponseHeaders().put(Headers.CONTENT_TYPE, "text/plain; charset=UTF-8");
        exchange.getResponseSender().send(text);
    }

    // keep a reference to resource reader for tests / future use
    static byte[] bridgeScriptBytes() {
        return readResourceBytes("data/web/custom-login-bridge.js");
    }
}
