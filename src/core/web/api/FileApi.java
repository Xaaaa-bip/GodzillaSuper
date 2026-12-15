package core.web.api;

import com.google.gson.JsonObject;
import core.Encoding;
import core.imp.Payload;
import core.shell.GFile;
import core.shell.ShellEntity;
import core.web.AuditHelper;
import core.web.WebConfig;
import core.web.WebJson;
import core.web.session.AsyncTaskManager;
import core.web.session.ShellSessionManager;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.form.FormData;
import io.undertow.server.handlers.form.FormDataParser;
import io.undertow.server.handlers.form.FormParserFactory;
import io.undertow.util.Headers;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Remote file manager APIs with strict host-disk isolation:
 * - Browser multipart uploads stream through an ephemeral server temp file that is deleted immediately.
 * - Remote downloads stream straight out to the HTTP response without writing host disk files.
 */
public final class FileApi {

    private static final int MAX_TEXT_READ_BYTES = 2 * 1024 * 1024;
    private final ShellSessionManager sessionManager;
    private final AsyncTaskManager taskManager;
    private final WebConfig config;

    public FileApi(ShellSessionManager sessionManager, AsyncTaskManager taskManager, WebConfig config) {
        this.sessionManager = sessionManager;
        this.taskManager = taskManager;
        this.config = config;
    }

    public void roots(HttpServerExchange exchange) {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        String[] roots = pl.listFileRoot();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("roots", roots == null ? Collections.emptyList() : Arrays.asList(roots));
        try { out.put("currentDir", pl.currentDir()); } catch (Throwable ignored) {}
        try { out.put("isWindows", pl.isWindows()); } catch (Throwable ignored) {}
        WebJson.sendOk(exchange, out);
    }

    public void list(HttpServerExchange exchange) {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
        String path = normalizeRemotePath(WebJson.queryParam(exchange, "path"), isWin);
        if (path == null || path.trim().isEmpty()) {
            path = normalizeRemotePath(pl.currentDir(), isWin);
        }
        GFile[] files = pl.getFile(path);
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        if (files != null && files.length > 0) {
            String dirFromPayload = normalizeRemotePath(files[0] != null ? files[0].getPath() : null, isWin);
            if (dirFromPayload != null && !dirFromPayload.isEmpty()) {
                path = dirFromPayload;
            }
            for (int i = 0; i < files.length; i++) {
                GFile gf = files[i];
                if (gf == null) continue;
                String absNorm = normalizeRemotePath(gf.getAbsolutePath(), isWin);
                String relNorm = normalizeRemotePath(gf.getPath(), isWin);
                if (i == 0 && (gf.getName() == null || gf.getName().trim().isEmpty()
                        || ".".equals(gf.getName().trim())
                        || path.equalsIgnoreCase(absNorm)
                        || path.equalsIgnoreCase(relNorm))) {
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("name", gf.getName());
                m.put("path", absNorm);
                m.put("isDirectory", gf.isDirectory());
                m.put("isFile", gf.isFile());
                m.put("size", gf.length());
                m.put("lastModified", gf.lastModifiedStr());
                m.put("permission", gf.getPermission());
                m.put("canRead", gf.canRead());
                m.put("canWrite", gf.canWrite());
                m.put("canExecute", gf.canExecute());
                items.add(m);
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", path);
        out.put("items", items);
        WebJson.sendOk(exchange, out);
    }

    public void readText(HttpServerExchange exchange) {
        String shellId = WebJson.pathParam(exchange, "id");
        String path = WebJson.queryParam(exchange, "path");
        String encoding = WebJson.queryParam(exchange, "encoding");
        if (path == null || path.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "path is required");
            return;
        }
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
        path = normalizeRemotePath(path, isWin);
        long size = -1L;
        try { size = pl.getFileSize(path); } catch (Throwable ignored) {}
        if (size > MAX_TEXT_READ_BYTES) {
            WebJson.sendError(exchange, 413, "FILE_TOO_LARGE",
                    "File exceeds 2MB inline editor limit (" + size + " bytes); download instead");
            return;
        }
        byte[] data = pl.downloadFile(path);
        if (data == null) {
            WebJson.sendError(exchange, 404, "READ_FAILED", "Failed to read remote file: " + path);
            return;
        }
        if (data.length > MAX_TEXT_READ_BYTES) {
            WebJson.sendError(exchange, 413, "FILE_TOO_LARGE", "File exceeds 2MB inline editor limit");
            return;
        }
        String text;
        String usedEncoding;
        if (encoding == null || encoding.trim().isEmpty() || "Auto".equalsIgnoreCase(encoding.trim())) {
            text = Encoding.getEncoding(sh).Decoding(data);
            usedEncoding = Encoding.getEncoding(sh).ioCharsetName();
        } else {
            Charset cs = resolveCharset(encoding, sh);
            text = new String(data, cs);
            usedEncoding = cs.name();
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("path", path);
        out.put("size", data.length);
        out.put("encoding", usedEncoding);
        out.put("content", text);
        AuditHelper.log(exchange, sh, "读取文件", path);
        WebJson.sendOk(exchange, out);
    }

    public void writeText(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String path = WebJson.str(body, "path", "");
        String content = WebJson.str(body, "content", "");
        String encoding = WebJson.str(body, "encoding", "");
        if (path.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "path is required");
            return;
        }
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
        path = normalizeRemotePath(path, isWin);
        Charset cs = resolveCharset(encoding, sh);
        byte[] bytes = content.getBytes(cs);
        boolean ok = pl.uploadFile(path, bytes);
        if (!ok) {
            WebJson.sendError(exchange, 500, "WRITE_FAILED", "Failed to write remote file: " + path);
            return;
        }
        AuditHelper.log(exchange, sh, "保存文件", path + " (" + bytes.length + " bytes)");
        WebJson.sendOk(exchange, Collections.singletonMap("written", true));
    }

    public void downloadStream(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        String path = WebJson.queryParam(exchange, "path");
        if (path == null || path.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "path is required");
            return;
        }
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
        path = normalizeRemotePath(path, isWin);

        long size = -1L;
        try { size = pl.getFileSize(path); } catch (Throwable ignored) {}
        int chunkSize = sh.getOnceBigFileDownloadByteNum();
        if (chunkSize <= 0) chunkSize = 1048576;

        String filename = extractFilename(path);
        String encodedName = URLEncoder.encode(filename, "UTF-8").replace("+", "%20");
        exchange.startBlocking();
        exchange.getResponseHeaders().put(Headers.CONTENT_TYPE, "application/octet-stream");
        exchange.getResponseHeaders().put(Headers.CONTENT_DISPOSITION,
                "attachment; filename=\"" + filename.replace("\"", "_") + "\"; filename*=UTF-8''" + encodedName);

        if (size > chunkSize) {
            exchange.setResponseContentLength(size);
            try (OutputStream out = exchange.getOutputStream()) {
                long pos = 0;
                while (pos < size) {
                    int want = (int) Math.min((long) chunkSize, size - pos);
                    byte[] part = pl.bigFileDownload(path, pos, want);
                    if (part == null || part.length == 0) {
                        throw new IllegalStateException("Empty chunk returned at offset " + pos);
                    }
                    out.write(part);
                    out.flush();
                    pos += part.length;
                    int pct = size <= 0 ? 100 : (int) ((pos * 100L) / size);
                    taskManager.emitTaskEvent("download.progress", mapOf(
                            "shellId", shellId,
                            "remotePath", path,
                            "downloaded", pos,
                            "total", size,
                            "progress", pct
                    ));
                }
            }
        } else {
            byte[] data = pl.downloadFile(path);
            if (data == null) {
                WebJson.sendError(exchange, 404, "DOWNLOAD_FAILED", "Failed to download remote file: " + path);
                return;
            }
            exchange.setResponseContentLength(data.length);
            try (OutputStream out = exchange.getOutputStream()) {
                out.write(data);
                out.flush();
            }
        }
        AuditHelper.log(exchange, sh, "下载文件", path);
    }

    public void uploadMultipart(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}

        exchange.startBlocking();
        FormParserFactory factory = FormParserFactory.builder().build();
        Path tempFile = null;
        try (FormDataParser parser = factory.createParser(exchange)) {
            if (parser == null) {
                WebJson.sendError(exchange, 400, "INVALID_MULTIPART", "Expected multipart/form-data request");
                return;
            }
            FormData formData = parser.parseBlocking();
            String remoteDir = normalizeRemotePath(getFormString(formData, "dir"), isWin);
            String remotePath = normalizeRemotePath(getFormString(formData, "remotePath"), isWin);
            FormData.FormValue fileVal = formData.getFirst("file");
            if (fileVal == null || !fileVal.isFileItem()) {
                WebJson.sendError(exchange, 400, "MISSING_FILE", "Multipart field 'file' is required");
                return;
            }
            String filename = fileVal.getFileName() != null ? fileVal.getFileName() : "upload.bin";
            if (remotePath == null || remotePath.trim().isEmpty()) {
                if (remoteDir == null || remoteDir.trim().isEmpty()) {
                    remoteDir = normalizeRemotePath(pl.currentDir(), isWin);
                }
                String sep = (isWin || remoteDir.matches("^[A-Za-z]:[/\\\\].*")) ? "\\" : "/";
                remotePath = remoteDir.endsWith("/") || remoteDir.endsWith("\\")
                        ? (remoteDir + filename)
                        : (remoteDir + sep + filename);
            }

            long maxBytes = Math.max(1L, (long) config.maxUploadMb) * 1024L * 1024L;
            long fileSize = fileVal.getFileItem().getFileSize();
            if (fileSize > maxBytes) {
                WebJson.sendError(exchange, 413, "UPLOAD_TOO_LARGE",
                        "Upload exceeds limit of " + config.maxUploadMb + "MB");
                return;
            }

            tempFile = Files.createTempFile("gsl5_web_up_", ".tmp");
            fileVal.getFileItem().write(tempFile);
            long size = Files.size(tempFile);

            int chunkSize = sh.getOnceBigFileUploadByteNum();
            if (chunkSize <= 0) chunkSize = 512 * 1024;
            if (size <= chunkSize) {
                byte[] bytes = Files.readAllBytes(tempFile);
                boolean ok = pl.uploadFile(remotePath, bytes);
                if (!ok) {
                    WebJson.sendError(exchange, 500, "UPLOAD_FAILED", "Remote uploadFile returned false");
                    return;
                }
            } else {
                byte[] buf = new byte[chunkSize];
                long pos = 0;
                try (InputStream in = new FileInputStream(tempFile.toFile())) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        byte[] chunk = (n == buf.length) ? buf : Arrays.copyOf(buf, n);
                        pl.bigFileUpload(remotePath, pos, chunk);
                        pos += n;
                        int pct = size == 0 ? 100 : (int) ((pos * 100L) / size);
                        taskManager.emitTaskEvent("upload.progress", mapOf(
                                "shellId", shellId,
                                "remotePath", remotePath,
                                "uploaded", pos,
                                "total", size,
                                "progress", pct
                        ));
                    }
                }
            }
            AuditHelper.log(exchange, sh, "上传文件", remotePath + " (" + size + " bytes)");
            WebJson.sendOk(exchange, mapOf("remotePath", remotePath, "size", size, "uploaded", true));
        } finally {
            if (tempFile != null) {
                try { Files.deleteIfExists(tempFile); } catch (Exception ignored) {}
            }
        }
    }

    public void mkdir(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String path = WebJson.str(body, "path", "");
        if (path.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "path is required");
            return;
        }
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        boolean ok = sh.getPayloadModule().newDir(path);
        AuditHelper.log(exchange, sh, "新建目录", path);
        WebJson.sendOk(exchange, Collections.singletonMap("ok", ok));
    }

    public void newFile(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String path = WebJson.str(body, "path", "");
        if (path.trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "path is required");
            return;
        }
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        boolean ok = sh.getPayloadModule().newFile(path);
        AuditHelper.log(exchange, sh, "新建文件", path);
        WebJson.sendOk(exchange, Collections.singletonMap("ok", ok));
    }

    public void copy(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String src = WebJson.str(body, "src", "");
        String dest = WebJson.str(body, "dest", "");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        boolean ok = sh.getPayloadModule().copyFile(src, dest);
        AuditHelper.log(exchange, sh, "复制文件", src + " -> " + dest);
        WebJson.sendOk(exchange, Collections.singletonMap("ok", ok));
    }

    public void move(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String src = WebJson.str(body, "src", "");
        String dest = WebJson.str(body, "dest", "");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        boolean ok = sh.getPayloadModule().moveFile(src, dest);
        AuditHelper.log(exchange, sh, "移动/重命名", src + " -> " + dest);
        WebJson.sendOk(exchange, Collections.singletonMap("ok", ok));
    }

    public void delete(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String path = WebJson.str(body, "path", "");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        boolean ok = sh.getPayloadModule().deleteFile(path);
        AuditHelper.log(exchange, sh, "删除文件", path);
        WebJson.sendOk(exchange, Collections.singletonMap("ok", ok));
    }

    public void setAttr(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String path = WebJson.str(body, "path", "");
        String attrType = WebJson.str(body, "type", "fileBasicAttr");
        String attrVal = WebJson.str(body, "value", "");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        boolean ok = sh.getPayloadModule().setFileAttr(path, attrType, attrVal);
        AuditHelper.log(exchange, sh, "修改属性", path + " [" + attrType + "=" + attrVal + "]");
        WebJson.sendOk(exchange, Collections.singletonMap("ok", ok));
    }

    public void remoteDown(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String url = WebJson.str(body, "url", "");
        String savePath = WebJson.str(body, "savePath", "");
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        boolean ok = sh.getPayloadModule().fileRemoteDown(url, savePath);
        AuditHelper.log(exchange, sh, "远程下载", url + " -> " + savePath);
        WebJson.sendOk(exchange, Collections.singletonMap("ok", ok));
    }

    public void execute(HttpServerExchange exchange) throws Exception {
        String shellId = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String path = WebJson.str(body, "path", "").trim();
        if (path.isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "path is required");
            return;
        }
        ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
        Payload pl = sh.getPayloadModule();
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
        String normPath = normalizeRemotePath(path, isWin);
        String cmd;
        if (!isWin) {
            String q = "'" + normPath.replace("'", "'\"'\"'") + "'";
            cmd = "chmod +x " + q + " && nohup " + q + " >/dev/null 2>&1 &";
        } else {
            String lower = normPath.toLowerCase();
            if (lower.startsWith("cmd") || lower.startsWith("start ") || lower.startsWith("powershell")) {
                cmd = normPath;
            } else {
                cmd = "cmd.exe /c start \"\" \"" + normPath.replace("\"", "\\\"") + "\"";
            }
        }
        String output = pl.execCommand(cmd);
        AuditHelper.log(exchange, sh, "执行文件", cmd);
        WebJson.sendOk(exchange, mapOf("executed", true, "command", cmd, "output", output == null ? "" : output));
    }

    private static Charset resolveCharset(String encoding, ShellEntity sh) {
        String enc = (encoding != null && !encoding.trim().isEmpty()) ? encoding.trim() : sh.getEncoding();
        String resolved = Encoding.resolveIoCharset(enc, sh.getEncodingModule().ioCharsetName());
        try {
            return Charset.forName(resolved);
        } catch (Exception e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static String normalizeRemotePath(String path, boolean isWin) {
        if (path == null) return null;
        String trimmed = path.trim();
        if (trimmed.isEmpty()) return trimmed;
        boolean winStyle = isWin || trimmed.matches("^[A-Za-z]:[/\\\\].*") || trimmed.startsWith("\\\\");
        if (winStyle) {
            String fixed = trimmed.replace('/', '\\').replaceAll("\\\\{2,}", "\\\\");
            if (trimmed.startsWith("\\\\")) {
                fixed = "\\" + fixed;
            }
            return fixed;
        }
        return trimmed.replaceAll("/{2,}", "/");
    }

    private static String extractFilename(String path) {
        String normalized = path.replace('\\', '/');
        int idx = normalized.lastIndexOf('/');
        String name = idx >= 0 ? normalized.substring(idx + 1) : normalized;
        return name.isEmpty() ? "download.bin" : name;
    }

    private static String getFormString(FormData formData, String name) {
        FormData.FormValue val = formData.getFirst(name);
        return (val != null && !val.isFileItem()) ? val.getValue() : null;
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }
}
