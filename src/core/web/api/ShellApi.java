package core.web.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import core.ApplicationContext;
import core.Db;
import core.imp.Payload;
import core.service.WebShellGeneratorService;
import core.shell.ShellEntity;
import core.shellprocessor.StartProcessor;
import core.shellprocessor.jspescapes.JspEscapesProcessor;
import core.web.AuditHelper;
import core.web.WebJson;
import core.web.auth.AuthContext;
import core.web.auth.AuthMiddleware;
import core.web.session.AsyncTaskManager;
import core.web.session.DirectJdbcHelper;
import core.web.session.ShellSession;
import core.web.session.ShellSessionManager;
import io.undertow.server.HttpServerExchange;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Vector;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import util.ipdb.IpLocationService;

/**
 * Shell CRUD, group CRUD, connection testing, batch-test, export/import, and WebShell generator APIs.
 */
public final class ShellApi {

    private final ShellSessionManager sessionManager;
    private final AsyncTaskManager taskManager;

    public ShellApi(ShellSessionManager sessionManager, AsyncTaskManager taskManager) {
        this.sessionManager = sessionManager;
        this.taskManager = taskManager;
    }

    public void list(HttpServerExchange exchange) {
        String groupId = WebJson.queryParam(exchange, "groupId");
        Vector<Vector<String>> rows = (groupId == null || groupId.trim().isEmpty() || "/".equals(groupId.trim()))
                ? Db.getAllShell()
                : Db.getAllShell(groupId.trim());
        Map<String, String> groupMap = Db.getAllShellGroups();
        Map<String, Map<String, Object>> sessionMap = sessionManager.snapshotAll();

        try {
            IpLocationService.init();
        } catch (Throwable ignored) {
        }

        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        if (rows != null && rows.size() > 1) {
            Vector<String> cols = rows.get(0);
            for (int i = 1; i < rows.size(); i++) {
                Vector<String> r = rows.get(i);
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                for (int c = 0; c < cols.size() && c < r.size(); c++) {
                    item.put(cols.get(c), r.get(c));
                }
                String sid = String.valueOf(item.get("id"));
                String url = item.get("url") == null ? "" : String.valueOf(item.get("url"));
                item.put("groupId", groupMap.getOrDefault(sid, "/"));
                item.put("kind", url.trim().toLowerCase().startsWith("jdbc:") ? "db" : "http");
                try {
                    item.put("location", IpLocationService.lookupUrl(url));
                } catch (Throwable ignored) {
                    item.put("location", "");
                }
                Map<String, Object> sess = sessionMap.get(sid);
                item.put("online", sess != null && Boolean.TRUE.equals(sess.get("initialized")));
                if (sess != null) {
                    item.put("session", sess);
                }
                items.add(item);
            }
        }
        WebJson.sendOk(exchange, items);
    }

    public void getOne(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        ShellEntity sh = Db.getOneShell(id);
        if (sh == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Shell not found: " + id);
            return;
        }
        if ((DirectJdbcHelper.isDirectJdbc(sh) || DirectJdbcHelper.looksLikeJdbcUrl(sh.getUrl()))
                && !AuthMiddleware.requireAdmin(exchange)) {
            return;
        }
        Map<String, Object> out = shellEntityToMap(sh);
        out.put("note", Db.getShellNote(id));
        ShellSession sess = sessionManager.getIfPresent(id);
        out.put("online", sess != null && sess.isInitialized());
        if (sess != null) {
            out.put("session", sess.statusSummary());
        }
        WebJson.sendOk(exchange, out);
    }

    private static boolean enforceDirectJdbcPolicy(HttpServerExchange exchange, ShellEntity sh) {
        if (sh == null) return true;
        if (DirectJdbcHelper.isDirectJdbc(sh) || DirectJdbcHelper.looksLikeJdbcUrl(sh.getUrl())) {
            if (!AuthMiddleware.requireAdmin(exchange)) return false;
            DirectJdbcHelper.validateJdbcUrl(sh.getUrl());
        }
        return true;
    }

    public void create(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        ShellEntity sh = mapToShellEntity(body, new ShellEntity());
        if (sh.getUrl() == null || sh.getUrl().trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "url is required");
            return;
        }
        if (!enforceDirectJdbcPolicy(exchange, sh)) return;
        int affected = Db.addShell(sh);
        if (affected <= 0) {
            WebJson.sendError(exchange, 500, "DB_ERROR", "Failed to add shell");
            return;
        }
        applyShellExtras(sh, body);
        AuditHelper.log(exchange, sh, "新增Shell", sh.getUrl());
        WebJson.sendOk(exchange, shellEntityToMap(Db.getOneShell(sh.getId())));
    }

    public void update(HttpServerExchange exchange) throws Exception {
        String id = WebJson.pathParam(exchange, "id");
        ShellEntity existing = Db.getOneShell(id);
        if (existing == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Shell not found: " + id);
            return;
        }
        if ((DirectJdbcHelper.isDirectJdbc(existing) || DirectJdbcHelper.looksLikeJdbcUrl(existing.getUrl()))
                && !AuthMiddleware.requireAdmin(exchange)) {
            return;
        }
        JsonObject body = WebJson.readJsonBody(exchange);
        ShellEntity updated = mapToShellEntity(body, existing);
        updated.setId(id);
        if (!enforceDirectJdbcPolicy(exchange, updated)) return;
        int affected = Db.updateShell(updated);
        if (affected <= 0) {
            WebJson.sendError(exchange, 500, "DB_ERROR", "Failed to update shell");
            return;
        }
        applyShellExtras(updated, body);
        sessionManager.invalidate(id);
        shells.plugins.generic.McpService.invalidateShellCache(id);
        AuditHelper.log(exchange, updated, "编辑Shell", updated.getUrl());
        WebJson.sendOk(exchange, shellEntityToMap(Db.getOneShell(id)));
    }

    public void delete(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        ShellEntity sh = Db.getOneShell(id);
        if (sh == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Shell not found: " + id);
            return;
        }
        if ((DirectJdbcHelper.isDirectJdbc(sh) || DirectJdbcHelper.looksLikeJdbcUrl(sh.getUrl()))
                && !AuthMiddleware.requireAdmin(exchange)) {
            return;
        }
        sessionManager.invalidate(id);
        shells.plugins.generic.McpService.invalidateShellCache(id);
        int affected = Db.removeShell(id);
        AuditHelper.log(exchange, sh, "删除Shell", sh.getUrl());
        WebJson.sendOk(exchange, Collections.singletonMap("deleted", affected > 0));
    }

    private static final String[] JDBC_ENV_KEYS = new String[]{
            "DATABASE_DATABASE_TYPE",
            "DATABASE_JDBC_HOST",
            "DATABASE_JDBC_PORT",
            "DATABASE_JDBC_ORACLE_SERVICE_TYPE",
            "DATABASE_JDBC_ORACLE_SERVICE_SERVICE_NAME"
    };

    public void testOne(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        ShellEntity raw = Db.getOneShell(id);
        if ((DirectJdbcHelper.isDirectJdbc(raw) || DirectJdbcHelper.looksLikeJdbcUrl(raw != null ? raw.getUrl() : null))) {
            if (!AuthMiddleware.requireAdmin(exchange)) return;
            DirectJdbcHelper.validateJdbcUrl(raw.getUrl());
        }
        Map<String, Object> result = sessionManager.testAndInit(id);
        ShellEntity sh = sessionManager.getOrCreate(id).getEntity();
        AuditHelper.log(exchange, sh, "测试连接", "connected=true");
        WebJson.sendOk(exchange, result);
    }

    public void testRaw(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        ShellEntity sh = mapToShellEntity(body, new ShellEntity());
        if (sh.getUrl() == null || sh.getUrl().trim().isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "url is required");
            return;
        }
        if (DirectJdbcHelper.isDirectJdbc(sh)) {
            if (!AuthMiddleware.requireAdmin(exchange)) return;
            Map<String, Object> out = new LinkedHashMap<String, Object>(DirectJdbcHelper.probeBasics(sh));
            out.put("connected", true);
            WebJson.sendOk(exchange, out);
            return;
        }
        if (DirectJdbcHelper.looksLikeJdbcUrl(sh.getUrl())) {
            if (!AuthMiddleware.requireAdmin(exchange)) return;
            DirectJdbcHelper.validateJdbcUrl(sh.getUrl());
        }
        String probeId = "__probe_" + UUID.randomUUID().toString().replace("-", "");
        sh.setId(probeId);
        applyShellExtras(sh, body);
        if (body.has("c2Profile")) {
            sh.setC2ProfileName(WebJson.str(body, "c2Profile", ""));
        }
        try {
            boolean ok = sh.initShellOpertion();
            if (!ok || sh.getPayloadModule() == null) {
                String err = (sh.lastInitError != null && !sh.lastInitError.trim().isEmpty())
                        ? sh.lastInitError : "Handshake failed";
                WebJson.sendError(exchange, 409, "HANDSHAKE_FAILED", err);
                return;
            }
            Payload pl = sh.getPayloadModule();
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("connected", true);
            try { out.put("osInfo", pl.getOsInfo()); } catch (Throwable ignored) {}
            try { out.put("currentUser", pl.currentUserName()); } catch (Throwable ignored) {}
            try { out.put("currentDir", pl.currentDir()); } catch (Throwable ignored) {}
            try { out.put("isWindows", pl.isWindows()); } catch (Throwable ignored) {}
            WebJson.sendOk(exchange, out);
        } finally {
            try {
                Db.withWriteConnection(conn -> {
                    try (java.sql.PreparedStatement ps = conn.prepareStatement("DELETE FROM shellEnv WHERE shellId=?")) {
                        ps.setString(1, probeId);
                        ps.executeUpdate();
                    }
                    return null;
                });
            } catch (Throwable ignored) {}
        }
    }

    public void closeSession(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        sessionManager.invalidate(id);
        shells.plugins.generic.McpService.invalidateShellCache(id);
        WebJson.sendOk(exchange, Collections.singletonMap("closed", true));
    }

    public void batchTest(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        final List<String> targetIds = new ArrayList<String>();
        if (body.has("shellIds") && body.get("shellIds").isJsonArray()) {
            for (JsonElement el : body.getAsJsonArray("shellIds")) {
                if (el != null && !el.isJsonNull()) {
                    targetIds.add(el.getAsString());
                }
            }
        }
        if (targetIds.isEmpty()) {
            Vector<Vector<String>> rows = Db.getAllShell();
            if (rows != null) {
                for (int i = 1; i < rows.size(); i++) {
                    targetIds.add(rows.get(i).get(0));
                }
            }
        }
        String owner = AuthContext.usernameOr(exchange, "system");
        AsyncTaskManager.AsyncTask task = taskManager.submit("batch_test", owner, "", "Batch Test (" + targetIds.size() + " shells)", handle -> {
            List<Map<String, Object>> results = new ArrayList<Map<String, Object>>();
            int total = targetIds.size();
            int onlineCount = 0;
            for (int i = 0; i < total; i++) {
                if (handle.isCancelled()) break;
                String sid = targetIds.get(i);
                Map<String, Object> entry = new LinkedHashMap<String, Object>();
                entry.put("shellId", sid);
                ShellEntity meta = Db.getOneShell(sid);
                entry.put("url", meta != null ? meta.getUrl() : "");
                try {
                    sessionManager.testAndInit(sid);
                    entry.put("online", true);
                    onlineCount++;
                } catch (Throwable t) {
                    entry.put("online", false);
                    entry.put("error", t.getMessage());
                }
                results.add(entry);
                int pct = total == 0 ? 100 : (int) (((i + 1) * 100L) / total);
                handle.updateProgress(pct, "Tested " + (i + 1) + "/" + total + " (online=" + onlineCount + ")");
            }
            Map<String, Object> summary = new LinkedHashMap<String, Object>();
            summary.put("total", total);
            summary.put("online", onlineCount);
            summary.put("results", results);
            return summary;
        });
        AuditHelper.log(exchange, null, "批量测活", "count=" + targetIds.size());
        WebJson.sendOk(exchange, task.toMap(false));
    }

    public void getNote(HttpServerExchange exchange) {
        String id = WebJson.pathParam(exchange, "id");
        String note = Db.getShellNote(id);
        if (note == null) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "Shell not found: " + id);
            return;
        }
        WebJson.sendOk(exchange, Collections.singletonMap("note", note));
    }

    public void updateNote(HttpServerExchange exchange) throws Exception {
        String id = WebJson.pathParam(exchange, "id");
        JsonObject body = WebJson.readJsonBody(exchange);
        String note = WebJson.str(body, "note", "");
        int affected = Db.updateShellNote(id, note);
        AuditHelper.log(exchange, Db.getOneShell(id), "更新备注", "len=" + note.length());
        WebJson.sendOk(exchange, Collections.singletonMap("updated", affected > 0));
    }

    public void exportShells(HttpServerExchange exchange) {
        Vector<Vector<String>> rows = Db.getAllShell();
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        if (rows != null) {
            for (int i = 1; i < rows.size(); i++) {
                String id = rows.get(i).get(0);
                ShellEntity sh = Db.getOneShell(id);
                if (sh != null) {
                    Map<String, Object> m = shellEntityToMap(sh);
                    m.put("note", Db.getShellNote(id));
                    list.add(m);
                }
            }
        }
        AuditHelper.log(exchange, null, "导出Shell", "count=" + list.size());
        WebJson.sendOk(exchange, list);
    }

    public void importShells(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        JsonArray arr = body.has("shells") && body.get("shells").isJsonArray()
                ? body.getAsJsonArray("shells")
                : new JsonArray();
        int imported = 0;
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            ShellEntity probe = mapToShellEntity(obj, new ShellEntity());
            if ((DirectJdbcHelper.isDirectJdbc(probe) || DirectJdbcHelper.looksLikeJdbcUrl(probe.getUrl()))
                    && !AuthMiddleware.requireAdmin(exchange)) {
                return;
            }
        }
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            ShellEntity sh = mapToShellEntity(obj, new ShellEntity());
            sh.setId(null); // allocate new UUID on import
            if (sh.getUrl() != null && !sh.getUrl().trim().isEmpty()) {
                if (DirectJdbcHelper.isDirectJdbc(sh) || DirectJdbcHelper.looksLikeJdbcUrl(sh.getUrl())) {
                    DirectJdbcHelper.validateJdbcUrl(sh.getUrl());
                }
                if (Db.addShell(sh) > 0) {
                    applyShellExtras(sh, obj);
                    if (obj.has("note")) {
                        Db.updateShellNote(sh.getId(), WebJson.str(obj, "note", ""));
                    }
                    imported++;
                }
            }
        }
        AuditHelper.log(exchange, null, "导入Shell", "imported=" + imported);
        WebJson.sendOk(exchange, Collections.singletonMap("imported", imported));
    }

    private static final String GSL_EXPORT_PROTO = "gsl5://import?data=";
    private static final String SHARE_FIELD_SEP = "\u0001";
    private static final String SHARE_RECORD_SEP = "\u0002";

    public void shareLinks(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        List<String> ids = new ArrayList<String>();
        if (body.has("shellIds") && body.get("shellIds").isJsonArray()) {
            for (JsonElement el : body.getAsJsonArray("shellIds")) {
                if (el != null && !el.isJsonNull()) {
                    ids.add(el.getAsString());
                }
            }
        }
        if (ids.isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "shellIds is required");
            return;
        }
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String id : ids) {
            ShellEntity sh = Db.getOneShell(id);
            if (sh != null) {
                if (sb.length() > 0) sb.append(SHARE_RECORD_SEP);
                sb.append(serializeDesktopShareShell(sh));
                count++;
            }
        }
        if (count == 0) {
            WebJson.sendError(exchange, 404, "NOT_FOUND", "No valid shells found");
            return;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gzos = new GZIPOutputStream(bos)) {
            gzos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        String link = GSL_EXPORT_PROTO + Base64.getUrlEncoder().withoutPadding().encodeToString(bos.toByteArray());
        AuditHelper.log(exchange, null, "导出分享链接", "count=" + count);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("link", link);
        res.put("count", count);
        WebJson.sendOk(exchange, res);
    }

    public void importLinks(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String raw = WebJson.str(body, "link", "").trim();
        if (!raw.startsWith(GSL_EXPORT_PROTO)) {
            WebJson.sendError(exchange, 400, "INVALID_LINK", "Not a valid gsl5://import?data= link");
            return;
        }
        String encoded = raw.substring(GSL_EXPORT_PROTO.length()).trim();
        if (encoded.isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_LINK", "Empty share link payload");
            return;
        }
        byte[] compressed = Base64.getUrlDecoder().decode(encoded);
        String payloadStr;
        try (GZIPInputStream gzis = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = gzis.read(buf)) >= 0) {
                total += n;
                if (total > 2 * 1024 * 1024) {
                    WebJson.sendError(exchange, 413, "LINK_TOO_LARGE", "Decoded share link exceeds 2MB");
                    return;
                }
                out.write(buf, 0, n);
            }
            payloadStr = new String(out.toByteArray(), StandardCharsets.UTF_8);
        }

        String[] records = payloadStr.split(SHARE_RECORD_SEP, -1);
        int imported = 0;
        int skipped = 0;
        List<String> urls = new ArrayList<String>();
        for (String rec : records) {
            if (rec == null || rec.trim().isEmpty()) continue;
            String[] fields = rec.split(SHARE_FIELD_SEP, -1);
            if (fields.length < 24) continue;
            String u = decField(fields[0]);
            String pay = decField(fields[3]);
            String cry = decField(fields[4]);
            if ((DirectJdbcHelper.looksLikeJdbcUrl(u)
                    || DirectJdbcHelper.DIRECT_PAYLOAD.equalsIgnoreCase(pay.trim())
                    || DirectJdbcHelper.DIRECT_CRYPTION.equalsIgnoreCase(cry.trim()))
                    && !AuthMiddleware.requireAdmin(exchange)) {
                return;
            }
        }
        for (String rec : records) {
            if (rec == null || rec.trim().isEmpty()) continue;
            String[] fields = rec.split(SHARE_FIELD_SEP, -1);
            if (fields.length < 24) {
                skipped++;
                continue;
            }
            ShellEntity sh = new ShellEntity();
            sh.setId(UUID.randomUUID().toString());
            sh.setUrl(decField(fields[0]));
            sh.setPassword(decField(fields[1]));
            sh.setSecretKey(decField(fields[2]));
            sh.setPayload(decField(fields[3]));
            sh.setCryption(decField(fields[4]));
            if (DirectJdbcHelper.isDirectJdbc(sh) || DirectJdbcHelper.looksLikeJdbcUrl(sh.getUrl())) {
                DirectJdbcHelper.validateJdbcUrl(sh.getUrl());
            }
            String enc = decField(fields[5]);
            if (!enc.trim().isEmpty()) sh.setEncoding(enc);
            sh.setHeader(decField(fields[6]));
            sh.setReqLeft(decField(fields[7]));
            sh.setReqRight(decField(fields[8]));
            try { sh.setConnTimeout(Integer.parseInt(fields[9])); } catch (Exception ignored) {}
            try { sh.setReadTimeout(Integer.parseInt(fields[10])); } catch (Exception ignored) {}
            sh.setProxyType(decField(fields[11]));
            sh.setProxyHost(decField(fields[12]));
            try { sh.setProxyPort(Integer.parseInt(fields[13])); } catch (Exception ignored) {}
            sh.setRemark(decField(fields[14]));
            String c2 = decField(fields[15]);
            if (!c2.isEmpty()) sh.setC2ProfileName(c2);

            if (sh.getUrl() != null && !sh.getUrl().trim().isEmpty() && Db.addShell(sh) > 0) {
                try { sh.setMaxErrRetry(Integer.parseInt(fields[16])); } catch (Exception ignored) {}
                try { sh.setOnceBigFileDownloadByteNum(Integer.parseInt(fields[17])); } catch (Exception ignored) {}
                try { sh.setOnceBigFileUploadByteNum(Integer.parseInt(fields[18])); } catch (Exception ignored) {}
                try { sh.setBigFileDownloadThreadNum(Integer.parseInt(fields[19])); } catch (Exception ignored) {}
                try { sh.setMergeResponseCookie(Boolean.parseBoolean(fields[20])); } catch (Exception ignored) {}
                String certPath = decField(fields[21]);
                if (!certPath.isEmpty()) sh.setClientCertPath(certPath);
                String certPass = decField(fields[22]);
                if (!certPass.isEmpty()) sh.setClientCertPassword(certPass);
                String grp = decField(fields[23]);
                sh.setGroup(grp.isEmpty() ? "/" : grp);
                if (!c2.isEmpty()) sh.setC2ProfileName2(c2);
                urls.add(sh.getUrl());
                imported++;
            } else {
                skipped++;
            }
        }
        AuditHelper.log(exchange, null, "导入分享链接", "imported=" + imported + ", skipped=" + skipped);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("imported", imported);
        res.put("skipped", skipped);
        res.put("urls", urls);
        WebJson.sendOk(exchange, res);
    }

    private static String serializeDesktopShareShell(ShellEntity sh) {
        StringBuilder sb = new StringBuilder();
        sb.append(encField(sh.getUrl())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getPassword())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getSecretKey())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getPayload())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getCryption())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getEncoding())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getHeaderS())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getReqLeft())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getReqRight())).append(SHARE_FIELD_SEP);
        sb.append(sh.getConnTimeout()).append(SHARE_FIELD_SEP);
        sb.append(sh.getReadTimeout()).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getProxyType())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getProxyHost())).append(SHARE_FIELD_SEP);
        sb.append(sh.getProxyPort()).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getRemark())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getC2ProfileName() != null ? sh.getC2ProfileName() : "")).append(SHARE_FIELD_SEP);
        sb.append(sh.getMaxErrRetry()).append(SHARE_FIELD_SEP);
        sb.append(sh.getOnceBigFileDownloadByteNum()).append(SHARE_FIELD_SEP);
        sb.append(sh.getOnceBigFileUploadByteNum()).append(SHARE_FIELD_SEP);
        sb.append(sh.getBigFileDownloadThreadNum()).append(SHARE_FIELD_SEP);
        sb.append(sh.isMergeResponseCookie()).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getClientCertPath())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getClientCertPassword())).append(SHARE_FIELD_SEP);
        sb.append(encField(sh.getGroup()));
        return sb.toString();
    }

    private static String encField(String v) {
        if (v == null) return "";
        try { return URLEncoder.encode(v, "UTF-8"); } catch (Exception e) { return v; }
    }

    private static String decField(String v) {
        if (v == null || v.isEmpty()) return "";
        try { return URLDecoder.decode(v, "UTF-8"); } catch (Exception e) { return v; }
    }

    public void listGroups(HttpServerExchange exchange) {
        @SuppressWarnings("unchecked")
        List<String> groups = Db.getAllGroup();
        List<String> out = new ArrayList<String>();
        out.add("/");
        if (groups != null) {
            for (String g : groups) {
                if (g != null && !"/".equals(g)) out.add(g);
            }
        }
        WebJson.sendOk(exchange, out);
    }

    public void addGroup(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String groupId = WebJson.str(body, "groupId", "").trim();
        if (groupId.isEmpty()) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "groupId is required");
            return;
        }
        if (!groupId.startsWith("/")) groupId = "/" + groupId;
        int ok = Db.addGroup(groupId);
        AuditHelper.log(exchange, null, "新增分组", groupId);
        WebJson.sendOk(exchange, Collections.singletonMap("added", ok > 0));
    }

    public void renameGroup(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String groupId = WebJson.str(body, "groupId", "").trim();
        String newGroupId = WebJson.str(body, "newGroupId", "").trim();
        if (groupId.isEmpty() || newGroupId.isEmpty() || "/".equals(groupId)) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "Valid groupId and newGroupId are required");
            return;
        }
        if (!newGroupId.startsWith("/")) newGroupId = "/" + newGroupId;
        int affected = Db.renameGroup(groupId, newGroupId);
        AuditHelper.log(exchange, null, "重命名分组", groupId + " -> " + newGroupId);
        WebJson.sendOk(exchange, Collections.singletonMap("updated", affected > 0));
    }

    public void deleteGroup(HttpServerExchange exchange) {
        String groupId = WebJson.queryParam(exchange, "groupId");
        boolean deleteShells = Boolean.parseBoolean(String.valueOf(WebJson.queryParam(exchange, "deleteShells")));
        if (groupId == null || groupId.trim().isEmpty() || "/".equals(groupId.trim())) {
            WebJson.sendError(exchange, 400, "INVALID_PARAM", "Cannot delete root group");
            return;
        }
        String g = groupId.trim();
        if (deleteShells) {
            Db.removeShellByGroup(g);
        }
        int affected = Db.removeGroup(g, "/");
        AuditHelper.log(exchange, null, "删除分组", g + " (deleteShells=" + deleteShells + ")");
        WebJson.sendOk(exchange, Collections.singletonMap("deleted", affected >= 0));
    }

    public void capabilities(HttpServerExchange exchange) {
        String[] payloads = ApplicationContext.getAllPayload();
        Map<String, List<String>> cryptionsByPayload = new LinkedHashMap<String, List<String>>();
        Map<String, List<String>> profilesByPayload = new LinkedHashMap<String, List<String>>();
        if (payloads != null) {
            for (String p : payloads) {
                String[] cs = ApplicationContext.getAllCryption(p);
                cryptionsByPayload.put(p, cs == null ? Collections.<String>emptyList() : Arrays.asList(cs));
                String[] ps = ApplicationContext.listC2Profile(p);
                profilesByPayload.put(p, ps == null ? Collections.<String>emptyList() : Arrays.asList(ps));
            }
        }
        List<String> processors = new ArrayList<String>();
        processors.add("none");
        if (StartProcessor.processors != null) {
            for (java.util.LinkedHashSet<Class> set : StartProcessor.processors.values()) {
                if (set != null) {
                    for (Class c : set) {
                        processors.add(c.getSimpleName());
                    }
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("payloads", payloads == null ? Collections.emptyList() : Arrays.asList(payloads));
        out.put("cryptions", cryptionsByPayload);
        out.put("c2ProfilesByPayload", profilesByPayload);
        String[] allProfiles = ApplicationContext.listC2Profile();
        out.put("c2Profiles", allProfiles == null ? Collections.emptyList() : Arrays.asList(allProfiles));
        String[] proxies = ApplicationContext.getAllProxy();
        out.put("proxies", proxies == null ? Collections.emptyList() : Arrays.asList(proxies));
        String[] encodings = ApplicationContext.getAllEncodingTypes();
        out.put("encodings", encodings == null ? Collections.emptyList() : Arrays.asList(encodings));
        out.put("processors", processors);
        out.put("jspEscapeMethods", Arrays.asList(JspEscapesProcessor.listEscapeMethods()));
        out.put("generator", WebShellGeneratorService.describeCapabilities());
        try {
            out.put("defaultHeaders", ApplicationContext.getGloballHttpHeader());
        } catch (Throwable ignored) {
            out.put("defaultHeaders", "");
        }
        WebJson.sendOk(exchange, out);
    }

    public void generateWebshell(HttpServerExchange exchange) throws Exception {
        JsonObject body = WebJson.readJsonBody(exchange);
        String payloadName = WebJson.str(body, "payload", "JavaDynamicPayload");
        String cryptionName = WebJson.str(body, "cryption", "JAVA_AES_BASE64");
        String password = WebJson.str(body, "password", "pass");
        String secretKey = WebJson.str(body, "secretKey", "key");
        String suffix = WebJson.str(body, "suffix", "");
        String obfuscation = body.has("obfuscation")
                ? WebJson.str(body, "obfuscation", "none")
                : WebJson.str(body, "processor", "none");
        String escapeMethod = WebJson.str(body, "escapeMethod", "random");
        String encoding = WebJson.str(body, "encoding", "none");
        String c2Profile = WebJson.str(body, "c2Profile", "");
        String c2Template = WebJson.str(body, "c2Template", "");
        boolean doubleConfusion = WebJson.boolVal(body, "doubleConfusion", false);
        boolean randomConfusion = WebJson.boolVal(body, "randomConfusion", false);

        Map<String, Object> out = WebShellGeneratorService.generateHeadless(
                payloadName, cryptionName, password, secretKey, suffix,
                obfuscation, escapeMethod, encoding, c2Profile, c2Template,
                doubleConfusion, randomConfusion);

        AuditHelper.log(exchange, null, "生成WebShell", payloadName + "/" + cryptionName + " -> " + out.get("filename"));
        WebJson.sendOk(exchange, out);
    }

    private static ShellEntity mapToShellEntity(JsonObject body, ShellEntity target) {
        if (body.has("url")) target.setUrl(WebJson.str(body, "url", ""));
        if (body.has("password")) target.setPassword(WebJson.str(body, "password", ""));
        if (body.has("secretKey")) target.setSecretKey(WebJson.str(body, "secretKey", ""));
        if (body.has("payload")) target.setPayload(WebJson.str(body, "payload", "JavaDynamicPayload"));
        if (body.has("cryption")) target.setCryption(WebJson.str(body, "cryption", "JavaAesBase64"));
        if (body.has("encoding")) target.setEncoding(WebJson.str(body, "encoding", "Auto"));
        if (body.has("headers")) target.setHeader(WebJson.str(body, "headers", ""));
        if (body.has("reqLeft")) target.setReqLeft(WebJson.str(body, "reqLeft", ""));
        if (body.has("reqRight")) target.setReqRight(WebJson.str(body, "reqRight", ""));
        if (body.has("connTimeout")) target.setConnTimeout(WebJson.intVal(body, "connTimeout", 10000));
        if (body.has("readTimeout")) target.setReadTimeout(WebJson.intVal(body, "readTimeout", 60000));
        if (body.has("proxyType")) target.setProxyType(WebJson.str(body, "proxyType", "NO_PROXY"));
        if (body.has("proxyHost")) target.setProxyHost(WebJson.str(body, "proxyHost", ""));
        if (body.has("proxyPort")) target.setProxyPort(WebJson.intVal(body, "proxyPort", 0));
        if (body.has("remark")) target.setRemark(WebJson.str(body, "remark", ""));

        if (target.getPayload() == null || target.getPayload().isEmpty()) target.setPayload("JavaDynamicPayload");
        if (target.getCryption() == null || target.getCryption().isEmpty()) target.setCryption("JAVA_AES_BASE64");
        if (target.getEncoding() == null || target.getEncoding().isEmpty()) target.setEncoding("Auto");
        if (target.getProxyType() == null || target.getProxyType().isEmpty()) target.setProxyType("NO_PROXY");
        if (target.getConnTimeout() <= 0) target.setConnTimeout(10000);
        if (target.getReadTimeout() <= 0) target.setReadTimeout(60000);
        return target;
    }

    private static void applyShellExtras(ShellEntity sh, JsonObject body) {
        if (body.has("groupId")) {
            String g = WebJson.str(body, "groupId", "/").trim();
            sh.setGroup(g.isEmpty() ? "/" : g);
        }
        if (body.has("c2Profile")) {
            sh.setC2ProfileName2(WebJson.str(body, "c2Profile", ""));
        }
        if (body.has("maxErrRetry")) {
            sh.setMaxErrRetry(WebJson.intVal(body, "maxErrRetry", sh.getMaxErrRetry()));
        }
        if (body.has("onceBigFileDownloadByteNum")) {
            sh.setOnceBigFileDownloadByteNum(WebJson.intVal(body, "onceBigFileDownloadByteNum", sh.getOnceBigFileDownloadByteNum()));
        }
        if (body.has("onceBigFileUploadByteNum")) {
            sh.setOnceBigFileUploadByteNum(WebJson.intVal(body, "onceBigFileUploadByteNum", sh.getOnceBigFileUploadByteNum()));
        }
        if (body.has("bigFileDownloadThreadNum")) {
            sh.setBigFileDownloadThreadNum(WebJson.intVal(body, "bigFileDownloadThreadNum", sh.getBigFileDownloadThreadNum()));
        }
        if (body.has("mergeResponseCookie")) {
            sh.setMergeResponseCookie(WebJson.boolVal(body, "mergeResponseCookie", sh.isMergeResponseCookie()));
        }
        if (body.has("clientCertPath")) {
            sh.setClientCertPath(WebJson.str(body, "clientCertPath", ""));
        }
        if (body.has("clientCertPassword")) {
            sh.setClientCertPassword(WebJson.str(body, "clientCertPassword", ""));
        }
        if (body.has("jdbcEnv") && body.get("jdbcEnv").isJsonObject()) {
            JsonObject envObj = body.getAsJsonObject("jdbcEnv");
            for (String k : JDBC_ENV_KEYS) {
                if (envObj.has(k) && !envObj.get(k).isJsonNull()) {
                    sh.setEnv(k, envObj.get(k).getAsString());
                }
            }
        }
    }

    private static Map<String, Object> shellEntityToMap(ShellEntity sh) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        if (sh == null) return m;
        m.put("id", sh.getId());
        m.put("url", sh.getUrl());
        m.put("password", sh.getPassword());
        m.put("secretKey", sh.getSecretKey());
        m.put("payload", sh.getPayload());
        m.put("cryption", sh.getCryption());
        m.put("encoding", sh.getEncoding());
        m.put("headers", sh.getHeaderS());
        m.put("reqLeft", sh.getReqLeft());
        m.put("reqRight", sh.getReqRight());
        m.put("connTimeout", sh.getConnTimeout());
        m.put("readTimeout", sh.getReadTimeout());
        m.put("proxyType", sh.getProxyType());
        m.put("proxyHost", sh.getProxyHost());
        m.put("proxyPort", sh.getProxyPort());
        m.put("remark", sh.getRemark());
        m.put("groupId", sh.getGroup());
        m.put("c2Profile", sh.getC2ProfileName());
        m.put("maxErrRetry", sh.getMaxErrRetry());
        m.put("onceBigFileDownloadByteNum", sh.getOnceBigFileDownloadByteNum());
        m.put("onceBigFileUploadByteNum", sh.getOnceBigFileUploadByteNum());
        m.put("bigFileDownloadThreadNum", sh.getBigFileDownloadThreadNum());
        m.put("mergeResponseCookie", sh.isMergeResponseCookie());
        m.put("clientCertPath", sh.getClientCertPath());
        m.put("clientCertPassword", sh.getClientCertPassword());
        String u = sh.getUrl() == null ? "" : sh.getUrl().trim();
        m.put("kind", u.toLowerCase().startsWith("jdbc:") ? "db" : "http");
        m.put("directJdbc", DirectJdbcHelper.isDirectJdbc(sh));
        if (u.toLowerCase().startsWith("jdbc:")) {
            Map<String, String> jdbcEnv = new LinkedHashMap<String, String>();
            for (String k : JDBC_ENV_KEYS) {
                String v = sh.getEnv(k, "");
                if (v != null && !v.isEmpty()) jdbcEnv.put(k, v);
            }
            m.put("jdbcEnv", jdbcEnv);
        }
        return m;
    }
}
