package shells.plugins.generic.mcp;

import cn.hutool.json.JSON;
import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONConfig;
import cn.hutool.json.JSONNull;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import core.ui.component.model.DbInfo;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Thread-safe JSON parsing/serialization (via Hutool JSON) and thread-isolated
 * SafeConstructor YAML helpers. Completely replaces the unsafe static SnakeYAML instance.
 */
public final class McpJsonUtil {

    private McpJsonUtil() {}

    private static JSONConfig defaultConfig() {
        return JSONConfig.create().setIgnoreNullValue(false).setOrder(true);
    }

    /**
     * Strictly parse a JSON object or array string into standard Java Map/List/primitives.
     * Throws IllegalArgumentException on malformed JSON.
     */
    public static Object parseJson(String text) {
        if (text == null) {
            throw new IllegalArgumentException("Empty JSON body");
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Empty JSON body");
        }
        char first = trimmed.charAt(0);
        if (first != '{' && first != '[') {
            throw new IllegalArgumentException("JSON payload must be an object or array");
        }
        try {
            JSON parsed = JSONUtil.parse(trimmed, defaultConfig());
            return fromHutool(parsed);
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed JSON: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseJsonObject(String text) {
        Object parsed = parseJson(text);
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        return (Map<String, Object>) parsed;
    }

    private static Object fromHutool(Object v) {
        if (v == null || v instanceof JSONNull || JSONNull.NULL.equals(v)) {
            return null;
        }
        if (v instanceof JSONObject) {
            JSONObject jo = (JSONObject) v;
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, Object> entry : jo.entrySet()) {
                map.put(entry.getKey(), fromHutool(entry.getValue()));
            }
            return map;
        }
        if (v instanceof JSONArray) {
            JSONArray ja = (JSONArray) v;
            List<Object> list = new ArrayList<Object>(ja.size());
            for (Object item : ja) {
                list.add(fromHutool(item));
            }
            return list;
        }
        return v;
    }

    /**
     * Thread-safe JSON serialization supporting Map, Collection, arrays, primitives, and nulls.
     */
    public static String toJson(Object value) {
        if (value == null) return "null";
        if (value instanceof CharSequence) return quote(value.toString());
        if (value instanceof Boolean || value instanceof Number) return value.toString();
        if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> map = (Map<Object, Object>) value;
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<Object, Object> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(quote(String.valueOf(e.getKey()))).append(':').append(toJson(e.getValue()));
            }
            return sb.append('}').toString();
        }
        if (value instanceof Collection) {
            Collection<?> col = (Collection<?>) value;
            StringBuilder sb = new StringBuilder("[");
            boolean first = true;
            for (Object item : col) {
                if (!first) sb.append(',');
                first = false;
                sb.append(toJson(item));
            }
            return sb.append(']').toString();
        }
        if (value.getClass().isArray()) {
            int len = java.lang.reflect.Array.getLength(value);
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < len; i++) {
                if (i > 0) sb.append(',');
                sb.append(toJson(java.lang.reflect.Array.get(value, i)));
            }
            return sb.append(']').toString();
        }
        return quote(String.valueOf(value));
    }

    public static String quote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /**
     * Thread-isolated safe YAML load (only basic YAML types: Map, List, String, Number, Boolean).
     */
    public static Object loadSafeYaml(String yamlText) {
        if (yamlText == null || yamlText.trim().isEmpty()) return null;
        Yaml local = new Yaml(new SafeConstructor());
        return local.load(yamlText);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> loadSafeYamlMap(String yamlText) {
        Object obj = loadSafeYaml(yamlText);
        if (obj == null) return new LinkedHashMap<String, Object>();
        if (obj instanceof Map) return (Map<String, Object>) obj;
        throw new IllegalArgumentException("Expected YAML mapping");
    }

    public static String dumpSafeYaml(Object obj) {
        DumperOptions opts = new DumperOptions();
        opts.setDefaultFlowStyle(DumperOptions.FlowStyle.AUTO);
        Yaml local = new Yaml(new SafeConstructor(), new org.yaml.snakeyaml.representer.Representer(), opts);
        return local.dump(obj);
    }

    /**
     * Safe DbInfo YAML loader: uses pure SafeConstructor (zero arbitrary class instantiation).
     * Supports legacy `!!core.ui.component.model.DbInfo` root tag emitted by prior versions,
     * while rejecting any other YAML type tag anywhere in the document.
     */
    public static DbInfo loadSafeDbInfo(String yamlText) {
        if (yamlText == null || yamlText.trim().isEmpty()) return null;
        String sanitized = yamlText.trim();
        String allowedTag = "!!" + DbInfo.class.getName();
        if (sanitized.startsWith(allowedTag)) {
            int after = allowedTag.length();
            if (after == sanitized.length() || Character.isWhitespace(sanitized.charAt(after))) {
                sanitized = sanitized.substring(after).trim();
            }
        }
        if (sanitized.isEmpty()) return new DbInfo();
        Object parsed = loadSafeYaml(sanitized);
        if (parsed == null) return null;
        if (parsed instanceof Map) {
            return dbInfoFromMap((Map<?, ?>) parsed);
        }
        throw new IllegalArgumentException("Expected YAML mapping for DbInfo");
    }

    public static DbInfo dbInfoFromMap(Map<?, ?> map) {
        if (map == null) return null;
        DbInfo info = new DbInfo();
        if (map.get("configName") != null) info.setConfigName(String.valueOf(map.get("configName")));
        if (map.get("databaseType") != null) info.setDatabaseType(String.valueOf(map.get("databaseType")));
        if (map.get("databaseDrive") != null) info.setDatabaseDrive(String.valueOf(map.get("databaseDrive")));
        if (map.get("host") != null) info.setHost(String.valueOf(map.get("host")));
        if (map.get("port") != null) {
            try { info.setPort(Integer.parseInt(String.valueOf(map.get("port")).trim())); } catch (Exception ignored) {}
        }
        if (map.get("username") != null) info.setUsername(String.valueOf(map.get("username")));
        if (map.get("password") != null) info.setPassword(String.valueOf(map.get("password")));
        if (map.get("databaseCharset") != null) info.setDatabaseCharset(String.valueOf(map.get("databaseCharset")));
        if (map.get("currentDatabase") != null) info.setCurrentDatabase(String.valueOf(map.get("currentDatabase")));
        if (map.get("connectionString") != null) info.setConnectionString(String.valueOf(map.get("connectionString")));
        if (map.get("oracleIsSid") != null) info.setOracleIsSid(Boolean.parseBoolean(String.valueOf(map.get("oracleIsSid"))));
        if (map.get("oracleServiceName") != null) info.setOracleServiceName(String.valueOf(map.get("oracleServiceName")));
        if (map.get("customDatabaseList") instanceof Collection) {
            Collection<?> col = (Collection<?>) map.get("customDatabaseList");
            String[] arr = new String[col.size()];
            int idx = 0;
            for (Object o : col) arr[idx++] = o == null ? "" : String.valueOf(o);
            info.setCustomDatabaseList(arr);
        }
        return info;
    }
}
