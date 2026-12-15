package core.web.plugin;

import core.web.session.AsyncTaskManager;
import core.web.session.ShellSession;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative headless plugin contract for Web UI schema rendering and REST dispatch.
 */
public interface WebPlugin {

    String getId();

    String getName();

    String getCategory();

    String getDescription();

    /**
     * Empty list means supported on all payloads.
     */
    List<String> getSupportedPayloads();

    /**
     * Declarative form field definitions (name, label, type, defaultValue, required, options, language).
     */
    List<Map<String, Object>> getSchemaFields();

    Map<String, Object> execute(ShellSession session, Map<String, Object> params) throws Exception;

    default Map<String, Object> execute(ShellSession session, Map<String, Object> params, AsyncTaskManager.TaskHandle handle) throws Exception {
        return execute(session, params);
    }

    default Map<String, Object> toMetadata() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", getId());
        m.put("name", getName());
        m.put("category", getCategory());
        m.put("description", getDescription());
        m.put("supportedPayloads", getSupportedPayloads());
        m.put("fields", getSchemaFields());
        return m;
    }

    static Map<String, Object> field(String name, String label, String type, Object defaultValue,
                                     boolean required, List<String> options, String placeholder, String language) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("name", name);
        f.put("label", label);
        f.put("type", type);
        f.put("defaultValue", defaultValue);
        f.put("required", required);
        if (options != null) f.put("options", options);
        if (placeholder != null) f.put("placeholder", placeholder);
        if (language != null) f.put("language", language);
        return f;
    }
}
