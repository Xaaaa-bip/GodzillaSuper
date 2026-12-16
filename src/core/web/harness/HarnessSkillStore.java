package core.web.harness;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import core.web.harness.HarnessModels.HarnessSkill;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import util.Log;

/**
 * File-backed Skill store persisting reusable AI skills as Markdown files with YAML frontmatter
 * under profile/harness-skills/<id>.md (compatible with standard SKILL.md format).
 */
public final class HarnessSkillStore {

    private static final Pattern SAFE_SKILL_ID = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}$");

    private final Path baseDir;
    private final ConcurrentHashMap<String, HarnessSkill> skills = new ConcurrentHashMap<String, HarnessSkill>();

    public HarnessSkillStore() {
        this(Paths.get("profile", "harness-skills"));
    }

    public HarnessSkillStore(Path baseDir) {
        this.baseDir = baseDir;
        loadAll();
    }

    public void loadAll() {
        skills.clear();
        File dir = baseDir.toFile();
        if (!dir.isDirectory()) {
            seedBuiltinsIfEmpty();
            return;
        }
        File[] files = dir.listFiles((d, name) -> name != null && name.toLowerCase(Locale.ROOT).endsWith(".md"));
        if (files == null || files.length == 0) {
            seedBuiltinsIfEmpty();
            return;
        }
        for (File f : files) {
            try {
                String fname = f.getName();
                String fallbackId = fname.substring(0, fname.length() - 3);
                String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                HarnessSkill sk = parseMarkdownSkill(raw, fallbackId);
                sk.updatedAt = f.lastModified();
                if (SAFE_SKILL_ID.matcher(sk.id).matches()) {
                    skills.put(sk.id, sk);
                }
            } catch (Throwable t) {
                Log.error(t);
            }
        }
        if (skills.isEmpty()) {
            seedBuiltinsIfEmpty();
        }
    }

    private void seedBuiltinsIfEmpty() {
        List<HarnessSkill> defaults = new ArrayList<HarnessSkill>();

        HarnessSkill s1 = new HarnessSkill();
        s1.id = "env-audit";
        s1.name = "环境与配置巡检";
        s1.description = "采集目标 OS、运行用户、目录结构与环境变量，输出结构化基线报告";
        s1.enabled = true;
        s1.mode = "manual";
        s1.builtIn = true;
        s1.tags = Collections.singletonList("巡检");
        s1.content = "执行目标环境巡检时，请按以下顺序工作：\n"
                + "1. 先调用 `shell_basics` 获取操作系统、当前用户、当前目录、Web 根目录与临时目录。\n"
                + "2. 调用 `file_list` 查看当前目录与 Web 根目录关键配置文件。\n"
                + "3. 使用 Markdown 表格汇总：基础环境、关键路径、权限风险点与建议的下一步核查项。\n"
                + "4. 若需执行命令，先说明原因并提交最小化只读探测命令待确认。";
        defaults.add(s1);

        HarnessSkill s2 = new HarnessSkill();
        s2.id = "net-forensics";
        s2.name = "端口与连接排查";
        s2.description = "分析目标监听端口、外连会话与可疑连接，按服务与风险分级汇总";
        s2.enabled = true;
        s2.mode = "manual";
        s2.builtIn = true;
        s2.tags = Collections.singletonList("网络");
        s2.content = "执行网络与端口排查时：\n"
                + "1. 调用 `netstat_list` 采集 TCP/UDP 监听与活跃外连。\n"
                + "2. 按「对外监听服务 (0.0.0.0 / ::)」「仅本地监听 (127.0.0.1)」「活跃外连 (ESTABLISHED)」三类整理 Markdown 表格。\n"
                + "3. 标出非常规高危端口、数据库公网暴露及疑似异常外连，给出针对性核查建议。";
        defaults.add(s2);

        HarnessSkill s3 = new HarnessSkill();
        s3.id = "log-triage";
        s3.name = "Web 目录与日志排查";
        s3.description = "结合文件列表与文本读取，快速筛查 Web 目录近期变更与访问日志异常";
        s3.enabled = true;
        s3.mode = "manual";
        s3.builtIn = true;
        s3.tags = Collections.singletonList("排查");
        s3.content = "排查 Web 目录与日志时：\n"
                + "1. 通过 `shell_basics` 确认 Web 根目录，再用 `file_list` 检查目录文件修改时间与权限。\n"
                + "2. 针对可疑文件或配置文件使用 `file_read` 进行只读核验。\n"
                + "3. 输出发现摘要表（路径、修改时间、风险等级、结论），不主动修改或删除原始证据文件。";
        defaults.add(s3);

        HarnessSkill s4 = new HarnessSkill();
        s4.id = "db-health";
        s4.name = "数据库结构与只读核查";
        s4.description = "列出已保存数据库配置并通过只读 SQL 核查库表结构与基础状态";
        s4.enabled = true;
        s4.mode = "manual";
        s4.builtIn = true;
        s4.tags = Collections.singletonList("数据库");
        s4.content = "核查数据库时：\n"
                + "1. 先调用 `db_configs` 查看目标已保存的数据库连接配置。\n"
                + "2. 仅使用只读查询（`SHOW DATABASES`、`SHOW TABLES`、`SELECT VERSION()` 等）摸清结构。\n"
                + "3. 结果用简洁 Markdown 表格呈现，不执行变更型 SQL。";
        defaults.add(s4);

        for (HarnessSkill sk : defaults) {
            try {
                upsert(sk, false);
            } catch (Throwable ignored) {
                skills.put(sk.id, sk);
            }
        }
    }

    public List<HarnessSkill> listAll() {
        List<HarnessSkill> list = new ArrayList<HarnessSkill>(skills.size());
        for (HarnessSkill s : skills.values()) {
            list.add(s.copy());
        }
        Collections.sort(list, Comparator
                .comparing((HarnessSkill s) -> !s.enabled)
                .thenComparing(s -> !"always".equals(s.mode))
                .thenComparing(s -> s.name == null ? "" : s.name.toLowerCase(Locale.ROOT)));
        return list;
    }

    public List<Map<String, Object>> listPublicMaps() {
        List<HarnessSkill> list = listAll();
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>(list.size());
        for (HarnessSkill s : list) out.add(s.toMap());
        return out;
    }

    public HarnessSkill get(String id) {
        if (id == null) return null;
        HarnessSkill s = skills.get(id.trim());
        return s == null ? null : s.copy();
    }

    public List<HarnessSkill> resolveActiveSkillsForRun(List<String> requestedIds) {
        Map<String, HarnessSkill> selected = new LinkedHashMap<String, HarnessSkill>();
        for (HarnessSkill s : listAll()) {
            if (s.enabled && "always".equalsIgnoreCase(s.mode)) {
                selected.put(s.id, s);
            }
        }
        if (requestedIds != null) {
            for (String rid : requestedIds) {
                if (rid == null || rid.trim().isEmpty()) continue;
                HarnessSkill sk = skills.get(rid.trim());
                if (sk != null && sk.enabled) {
                    selected.put(sk.id, sk.copy());
                }
            }
        }
        return new ArrayList<HarnessSkill>(selected.values());
    }

    public HarnessSkill upsert(HarnessSkill incoming, boolean createOnly) {
        if (incoming == null) throw new IllegalArgumentException("Skill payload is required");
        String id = normalizeId(incoming.id, incoming.name);
        if (!SAFE_SKILL_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Skill id must match [a-zA-Z0-9][a-zA-Z0-9_-]{0,47}");
        }
        if (createOnly && skills.containsKey(id)) {
            throw new IllegalArgumentException("Skill already exists: " + id);
        }
        HarnessSkill clean = incoming.copy();
        clean.id = id;
        if (clean.name == null || clean.name.trim().isEmpty()) {
            clean.name = id;
        } else {
            clean.name = clean.name.trim();
        }
        clean.description = clean.description == null ? "" : clean.description.trim();
        clean.mode = "always".equalsIgnoreCase(clean.mode) ? "always" : "manual";
        clean.content = clean.content == null ? "" : clean.content.trim();
        clean.updatedAt = System.currentTimeMillis();
        if (clean.content.isEmpty()) {
            throw new IllegalArgumentException("Skill 指令内容不能为空");
        }

        writeMarkdownFile(clean);
        skills.put(clean.id, clean.copy());
        return clean;
    }

    public HarnessSkill importMarkdown(String rawMarkdown, String fallbackId) {
        if (rawMarkdown == null || rawMarkdown.trim().isEmpty()) {
            throw new IllegalArgumentException("SKILL.md 内容不能为空");
        }
        HarnessSkill parsed = parseMarkdownSkill(rawMarkdown, fallbackId);
        return upsert(parsed, false);
    }

    public boolean delete(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        String cleanId = id.trim();
        if (!SAFE_SKILL_ID.matcher(cleanId).matches()) return false;
        HarnessSkill removed = skills.remove(cleanId);
        try {
            Files.deleteIfExists(baseDir.resolve(cleanId + ".md"));
        } catch (Throwable ignored) {
        }
        return removed != null;
    }

    private void writeMarkdownFile(HarnessSkill sk) {
        try {
            Files.createDirectories(baseDir);
            StringBuilder sb = new StringBuilder();
            sb.append("---\n");
            sb.append("id: ").append(sk.id).append('\n');
            sb.append("name: ").append(escapeYamlScalar(sk.name)).append('\n');
            sb.append("description: ").append(escapeYamlScalar(sk.description)).append('\n');
            sb.append("enabled: ").append(sk.enabled).append('\n');
            sb.append("mode: ").append(sk.mode).append('\n');
            if (sk.builtIn) sb.append("builtIn: true\n");
            if (sk.tags != null && !sk.tags.isEmpty()) {
                sb.append("tags: ").append(String.join(", ", sk.tags)).append('\n');
            }
            sb.append("---\n\n");
            sb.append(sk.content).append('\n');

            Path tmp = baseDir.resolve(sk.id + ".md.tmp");
            Path dst = baseDir.resolve(sk.id + ".md");
            Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable t) {
            Log.error(t);
            throw new IllegalStateException("写入 Skill 文件失败: " + t.getMessage(), t);
        }
    }

    private static String escapeYamlScalar(String val) {
        if (val == null) return "";
        String s = val.replace("\r", "").replace("\n", " ").trim();
        if (s.contains(":") || s.startsWith("\"") || s.startsWith("'")) {
            return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
        return s;
    }

    private static String unquote(String s) {
        if (s == null) return "";
        String t = s.trim();
        if ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'"))) {
            if (t.length() >= 2) {
                return t.substring(1, t.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
            }
        }
        return t;
    }

    public static HarnessSkill parseMarkdownSkill(String raw, String fallbackId) {
        HarnessSkill sk = new HarnessSkill();
        String text = raw == null ? "" : raw.replace("\r\n", "\n");
        String body = text.trim();

        if (text.startsWith("---\n") || text.startsWith("--- ")) {
            int endIdx = text.indexOf("\n---", 3);
            if (endIdx > 0) {
                String fm = text.substring(4, endIdx);
                int bodyStart = text.indexOf('\n', endIdx + 4);
                body = bodyStart >= 0 ? text.substring(bodyStart + 1).trim() : "";
                for (String line : fm.split("\n")) {
                    int colon = line.indexOf(':');
                    if (colon <= 0) continue;
                    String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String v = unquote(line.substring(colon + 1));
                    if ("id".equals(k)) sk.id = v;
                    else if ("name".equals(k)) sk.name = v;
                    else if ("description".equals(k)) sk.description = v;
                    else if ("enabled".equals(k)) sk.enabled = !"false".equalsIgnoreCase(v);
                    else if ("mode".equals(k)) sk.mode = "always".equalsIgnoreCase(v) ? "always" : "manual";
                    else if ("builtin".equals(k)) sk.builtIn = "true".equalsIgnoreCase(v);
                    else if ("tags".equals(k)) {
                        sk.tags = new ArrayList<String>();
                        for (String p : v.replace("[", "").replace("]", "").split("[,，]")) {
                            String pt = unquote(p);
                            if (!pt.isEmpty()) sk.tags.add(pt);
                        }
                    }
                }
            }
        }

        sk.id = normalizeId(sk.id, (fallbackId != null && !fallbackId.trim().isEmpty()) ? fallbackId : sk.name);
        if (sk.name == null || sk.name.trim().isEmpty()) {
            sk.name = sk.id;
        }
        sk.content = body;
        return sk;
    }

    public static HarnessSkill parseFromJson(JsonObject o) {
        return mergeFromJson(null, o);
    }

    public static HarnessSkill mergeFromJson(HarnessSkill existing, JsonObject o) {
        if (o == null) return existing == null ? null : existing.copy();
        if (o.has("markdown") && !o.get("markdown").isJsonNull() && !o.get("markdown").getAsString().trim().isEmpty()) {
            String fid = o.has("id") && !o.get("id").isJsonNull()
                    ? o.get("id").getAsString()
                    : (existing != null ? existing.id : "");
            return parseMarkdownSkill(o.get("markdown").getAsString(), fid);
        }
        HarnessSkill sk = existing != null ? existing.copy() : new HarnessSkill();
        if (o.has("id") && !o.get("id").isJsonNull()) {
            sk.id = o.get("id").getAsString();
        }
        if (o.has("name") && !o.get("name").isJsonNull()) {
            sk.name = o.get("name").getAsString();
        } else if (existing == null) {
            sk.name = "";
        }
        if (o.has("description") && !o.get("description").isJsonNull()) {
            sk.description = o.get("description").getAsString();
        } else if (existing == null) {
            sk.description = "";
        }
        if (o.has("enabled") && !o.get("enabled").isJsonNull()) {
            sk.enabled = jbool(o, "enabled", true);
        } else if (existing == null) {
            sk.enabled = true;
        }
        if (o.has("mode") && !o.get("mode").isJsonNull()) {
            sk.mode = o.get("mode").getAsString();
        } else if (existing == null) {
            sk.mode = "manual";
        }
        if (o.has("content") && !o.get("content").isJsonNull()) {
            sk.content = o.get("content").getAsString();
        } else if (existing == null) {
            sk.content = "";
        }
        if (o.has("builtIn") && !o.get("builtIn").isJsonNull()) {
            sk.builtIn = jbool(o, "builtIn", false);
        } else if (existing == null) {
            sk.builtIn = false;
        }
        if (o.has("tags") && o.get("tags").isJsonArray()) {
            sk.tags = new ArrayList<String>();
            JsonArray arr = o.getAsJsonArray("tags");
            for (JsonElement el : arr) {
                if (el != null && !el.isJsonNull()) {
                    String t = el.getAsString().trim();
                    if (!t.isEmpty()) sk.tags.add(t);
                }
            }
        } else if (existing == null) {
            sk.tags = new ArrayList<String>();
        }
        return sk;
    }

    private static String normalizeId(String rawId, String fallbackName) {
        String cand = (rawId != null && !rawId.trim().isEmpty()) ? rawId.trim() : (fallbackName == null ? "" : fallbackName.trim());
        String slug = cand.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-").replaceAll("^-+|-+$", "");
        if (slug.isEmpty() || !Character.isLetterOrDigit(slug.charAt(0))) {
            slug = "skill-" + Long.toString(System.currentTimeMillis() % 1000000L, 36);
        }
        return slug.length() > 48 ? slug.substring(0, 48) : slug;
    }

    private static String jstr(JsonObject o, String k, String def) {
        if (!o.has(k) || o.get(k).isJsonNull()) return def;
        return o.get(k).getAsString();
    }

    private static boolean jbool(JsonObject o, String k, boolean def) {
        if (!o.has(k) || o.get(k).isJsonNull()) return def;
        try { return o.get(k).getAsBoolean(); } catch (Exception e) { return def; }
    }
}
