package core.web.api;

import com.google.gson.JsonObject;
import core.web.AuditHelper;
import core.web.PageThemeService;
import core.web.WebConfig;
import core.web.WebJson;
import core.web.auth.AuthMiddleware;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.form.FormData;
import io.undertow.server.handlers.form.FormDataParser;
import io.undertow.server.handlers.form.FormParserFactory;
import io.undertow.util.Headers;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;

/**
 * Login page / custom page management endpoints:
 *  GET  /api/pages                    - current + available login styles & custom pages
 *  POST /api/pages/login-style        - switch built-in login style (ruoyi/jeecg/topsec)
 *  POST /api/pages/custom/upload      - upload a ZIP static login page and switch to it
 *  POST /api/pages/custom/switch      - switch to an uploaded custom page (or empty = built-in)
 *  POST /api/pages/custom/delete      - delete an uploaded custom page (admin)
 */
public final class PageThemeApi {

    private final WebConfig config;

    public PageThemeApi(WebConfig config) {
        this.config = config;
    }

    public void list(HttpServerExchange exchange) {
        WebJson.sendOk(exchange, PageThemeService.snapshot());
    }

    public void setLoginStyle(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String style = WebJson.str(body, "style", "");
        String normalized = PageThemeService.normalizeStyle(style);
        Map<String, Object> snap = PageThemeService.setLoginStyle(normalized);
        AuditHelper.log(exchange, null, "切换登录页风格", normalized);
        WebJson.sendOk(exchange, snap);
    }

    public void switchCustom(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String name = WebJson.str(body, "name", "");
        try {
            Map<String, Object> snap = PageThemeService.setCustomPage(name);
            AuditHelper.log(exchange, null, "切换自定义登录页", name == null || name.trim().isEmpty() ? "(内置)" : name.trim());
            WebJson.sendOk(exchange, snap);
        } catch (IllegalArgumentException e) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", e.getMessage());
        }
    }

    public void deleteCustom(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        JsonObject body = WebJson.readJsonBody(exchange);
        String name = WebJson.str(body, "name", "");
        try {
            Map<String, Object> snap = PageThemeService.deleteCustomPage(name);
            AuditHelper.log(exchange, null, "删除自定义登录页", name);
            WebJson.sendOk(exchange, snap);
        } catch (IllegalArgumentException e) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", e.getMessage());
        }
    }

    public void uploadCustom(HttpServerExchange exchange) throws Exception {
        if (!AuthMiddleware.requireAdmin(exchange)) return;
        String ct = exchange.getRequestHeaders().getFirst(Headers.CONTENT_TYPE);
        if (ct == null || !ct.toLowerCase(Locale.ROOT).contains("multipart/form-data")) {
            WebJson.sendError(exchange, 400, "INVALID_CONTENT_TYPE", "Expected multipart/form-data");
            return;
        }
        long maxBytes = PageThemeService.maxZipBytes();
        long reqLen = exchange.getRequestContentLength();
        if (reqLen > maxBytes + 1048576L) {
            WebJson.sendError(exchange, 413, "UPLOAD_TOO_LARGE", "登录页 ZIP 上传超过 64MB 限制");
            return;
        }
        exchange.startBlocking();
        FormParserFactory factory = FormParserFactory.builder().build();
        String originalName = null;
        String providedName = null;
        Path tmp = Files.createTempFile("gsl5_page_up_", ".zip");
        try {
            try (FormDataParser parser = factory.createParser(exchange)) {
                if (parser == null) {
                    WebJson.sendError(exchange, 400, "INVALID_MULTIPART", "Expected multipart/form-data request");
                    return;
                }
                FormData data = parser.parseBlocking();
                for (String key : data) {
                    FormData.FormValue fv = data.getFirst(key);
                    if (fv == null) continue;
                    if (fv.isFileItem()) {
                        if (originalName == null) {
                            originalName = fv.getFileName();
                            fv.getFileItem().write(tmp);
                        }
                    } else if ("name".equals(key) && fv.getValue() != null) {
                        providedName = fv.getValue();
                    }
                }
            }
            if (originalName == null || originalName.trim().isEmpty()) {
                WebJson.sendError(exchange, 400, "INVALID_PARAM", "缺少上传文件（字段名 file）");
                return;
            }
            String baseName = Paths.get(originalName.replace('\\', '/')).getFileName().toString().trim();
            if (!baseName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                WebJson.sendError(exchange, 400, "INVALID_FILE", "仅支持 .zip 压缩包");
                return;
            }
            long size = Files.size(tmp);
            if (size <= 4) {
                WebJson.sendError(exchange, 400, "INVALID_FILE", "上传文件为空");
                return;
            }
            if (size > maxBytes) {
                WebJson.sendError(exchange, 413, "UPLOAD_TOO_LARGE", "ZIP 大小超过 64MB 限制");
                return;
            }
            byte[] header = new byte[4];
            try (InputStream in = Files.newInputStream(tmp)) {
                int n = in.read(header);
                if (n < 4 || header[0] != 0x50 || header[1] != 0x4B) {
                    WebJson.sendError(exchange, 400, "INVALID_FILE", "上传文件不是有效的 ZIP 压缩包");
                    return;
                }
            }
            Map<String, Object> snap = PageThemeService.uploadZip(tmp, baseName, providedName);
            Object uploaded = snap.get("uploaded");
            AuditHelper.log(exchange, null, "上传自定义登录页", String.valueOf(uploaded) + " (" + size + " bytes)");
            WebJson.sendOk(exchange, snap);
        } catch (IllegalArgumentException e) {
            WebJson.sendError(exchange, 400, "INVALID_ZIP", e.getMessage());
        } finally {
            try { Files.deleteIfExists(tmp); } catch (Exception ignored) { }
        }
    }
}
