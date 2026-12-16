package core.web.harness;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import util.Log;

/**
 * File-backed per-user, per-shell conversation history store under profile/harness-sessions/.
 */
public final class HarnessSessionStore {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern SAFE_SESSION_ID = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$");
    private static final int MAX_SESSIONS_PER_USER = 200;
    private static final int MAX_SESSION_BYTES = 2 * 1024 * 1024;

    private final Path baseDir;
    private final ConcurrentHashMap<String, SessionMeta> index = new ConcurrentHashMap<String, SessionMeta>();

    private static final class SessionMeta {
        String id;
        String owner;
        String shellId;
        String shellLabel;
        String title;
        String modelName;
        int messageCount;
        long createdAt;
        long updatedAt;

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", id);
            m.put("shellId", shellId == null ? "" : shellId);
            m.put("shellLabel", shellLabel == null ? "" : shellLabel);
            m.put("title", title == null || title.isEmpty() ? "未命名对话" : title);
            m.put("modelName", modelName == null ? "" : modelName);
            m.put("messageCount", messageCount);
            m.put("createdAt", createdAt);
            m.put("updatedAt", updatedAt);
            return m;
        }
    }

    public HarnessSessionStore() {
        this(Paths.get("profile", "harness-sessions"));
    }

    public HarnessSessionStore(Path baseDir) {
        this.baseDir = baseDir;
        loadIndex();
    }

    private void loadIndex() {
        index.clear();
        File dir = baseDir.toFile();
        if (!dir.isDirectory()) return;
        File[] files = dir.listFiles((d, name) -> name != null && name.endsWith(".json"));
        if (files == null) return;
        for (File f : files) {
            try {
                String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
                if (raw.isEmpty()) continue;
                JsonObject o = JsonParser.parseString(raw).getAsJsonObject();
                SessionMeta meta = extractMeta(o);
                if (meta != null && SAFE_SESSION_ID.matcher(meta.id).matches()) {
                    index.put(meta.id, meta);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    public List<Map<String, Object>> listSessions(String owner, String shellIdFilter, boolean filterByShell) {
        String user = normalizeOwner(owner);
        String targetShell = shellIdFilter == null ? "" : shellIdFilter.trim();
        List<SessionMeta> matched = new ArrayList<SessionMeta>();
        for (SessionMeta m : index.values()) {
            if (!user.equals(m.owner)) continue;
            if (filterByShell && !targetShell.equals(m.shellId == null ? "" : m.shellId)) continue;
            matched.add(m);
        }
        Collections.sort(matched, Comparator.comparingLong((SessionMeta m) -> m.updatedAt).reversed());
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(matched.size());
        for (SessionMeta m : matched) {
            out.add(m.toMap());
        }
        return out;
    }

    public JsonObject getSession(String sessionId, String owner, boolean isAdmin) {
        String id = requireSafeId(sessionId);
        SessionMeta meta = index.get(id);
        if (meta == null) return null;
        if (!isAdmin && !normalizeOwner(owner).equals(meta.owner)) {
            throw new IllegalStateException("无权读取其他用户的对话历史");
        }
        Path file = baseDir.resolve(id + ".json");
        if (!Files.isRegularFile(file)) {
            index.remove(id);
            return null;
        }
        try {
            String raw = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            obj.remove("owner");
            return obj;
        } catch (Throwable t) {
            Log.error(t);
            return null;
        }
    }

    public Map<String, Object> saveSession(String sessionId, String owner, boolean isAdmin, JsonObject payload) {
        String id = requireSafeId(sessionId);
        String user = normalizeOwner(owner);
        SessionMeta existing = index.get(id);
        if (existing != null && !isAdmin && !user.equals(existing.owner)) {
            throw new IllegalStateException("无权覆盖其他用户的对话历史");
        }
        long now = System.currentTimeMillis();
        JsonObject doc = payload == null ? new JsonObject() : payload.deepCopy();
        doc.addProperty("id", id);
        doc.addProperty("owner", existing != null ? existing.owner : user);
        long createdAt = existing != null && existing.createdAt > 0 ? existing.createdAt : now;
        doc.addProperty("createdAt", createdAt);
        doc.addProperty("updatedAt", now);

        String shellId = str(doc, "shellId", "").trim();
        doc.addProperty("shellId", shellId);
        String shellLabel = str(doc, "shellLabel", "").trim();
        doc.addProperty("shellLabel", shellLabel);
        String title = str(doc, "title", "").trim();
        if (title.isEmpty()) title = deriveTitle(doc);
        if (title.length() > 80) title = title.substring(0, 80) + "…";
        doc.addProperty("title", title);
        int msgCount = countMessages(doc);
        doc.addProperty("messageCount", msgCount);

        byte[] bytes = GSON.toJson(doc).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_SESSION_BYTES) {
            throw new IllegalArgumentException("单条会话历史体积超过 2MB 上限");
        }
        try {
            Files.createDirectories(baseDir);
            Path tmp = baseDir.resolve(id + ".json.tmp");
            Path dst = baseDir.resolve(id + ".json");
            Files.write(tmp, bytes);
            Files.move(tmp, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable t) {
            Log.error(t);
            throw new IllegalStateException("保存对话历史失败: " + t.getMessage(), t);
        }

        SessionMeta meta = extractMeta(doc);
        index.put(id, meta);
        evictOldestIfExceeded(meta.owner);
        return meta.toMap();
    }

    public boolean deleteSession(String sessionId, String owner, boolean isAdmin) {
        String id = requireSafeId(sessionId);
        SessionMeta meta = index.get(id);
        if (meta == null) return false;
        if (!isAdmin && !normalizeOwner(owner).equals(meta.owner)) {
            throw new IllegalStateException("无权删除其他用户的对话历史");
        }
        index.remove(id);
        try {
            Files.deleteIfExists(baseDir.resolve(id + ".json"));
        } catch (Throwable ignored) {
        }
        return true;
    }

    private void evictOldestIfExceeded(String owner) {
        List<SessionMeta> mine = new ArrayList<SessionMeta>();
        for (SessionMeta m : index.values()) {
            if (owner.equals(m.owner)) mine.add(m);
        }
        if (mine.size() <= MAX_SESSIONS_PER_USER) return;
        Collections.sort(mine, Comparator.comparingLong(m -> m.updatedAt));
        int toRemove = mine.size() - MAX_SESSIONS_PER_USER;
        for (int i = 0; i < toRemove; i++) {
            SessionMeta old = mine.get(i);
            index.remove(old.id);
            try { Files.deleteIfExists(baseDir.resolve(old.id + ".json")); } catch (Throwable ignored) {}
        }
    }

    private static SessionMeta extractMeta(JsonObject o) {
        if (o == null) return null;
        String id = str(o, "id", "").trim();
        if (id.isEmpty()) return null;
        SessionMeta m = new SessionMeta();
        m.id = id;
        m.owner = normalizeOwner(str(o, "owner", "operator"));
        m.shellId = str(o, "shellId", "");
        m.shellLabel = str(o, "shellLabel", "");
        m.title = str(o, "title", "未命名对话");
        m.modelName = str(o, "modelName", "");
        m.messageCount = intVal(o, "messageCount", countMessages(o));
        m.createdAt = longVal(o, "createdAt", System.currentTimeMillis());
        m.updatedAt = longVal(o, "updatedAt", m.createdAt);
        return m;
    }

    private static String deriveTitle(JsonObject o) {
        if (o.has("timeline") && o.get("timeline").isJsonArray()) {
            JsonArray arr = o.getAsJsonArray("timeline");
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                if ("user".equals(str(item, "kind", ""))) {
                    String txt = str(item, "text", "").replaceAll("\\s+", " ").trim();
                    if (!txt.isEmpty()) return txt;
                }
            }
        }
        return "新对话";
    }

    private static int countMessages(JsonObject o) {
        int c = 0;
        if (o.has("timeline") && o.get("timeline").isJsonArray()) {
            for (JsonElement el : o.getAsJsonArray("timeline")) {
                if (!el.isJsonObject()) continue;
                String kind = str(el.getAsJsonObject(), "kind", "");
                if ("user".equals(kind) || "assistant".equals(kind)) c++;
            }
        }
        return c;
    }

    private static String requireSafeId(String id) {
        String s = id == null ? "" : id.trim();
        if (!SAFE_SESSION_ID.matcher(s).matches()) {
            throw new IllegalArgumentException("Invalid sessionId");
        }
        return s;
    }

    private static String normalizeOwner(String owner) {
        return (owner == null || owner.trim().isEmpty()) ? "operator" : owner.trim();
    }

    private static String str(JsonObject o, String k, String def) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return def;
        return o.get(k).getAsString();
    }

    private static int intVal(JsonObject o, String k, int def) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return def;
        try { return o.get(k).getAsInt(); } catch (Exception e) { return def; }
    }

    private static long longVal(JsonObject o, String k, long def) {
        if (o == null || !o.has(k) || o.get(k).isJsonNull()) return def;
        try { return o.get(k).getAsLong(); } catch (Exception e) { return def; }
    }
}
