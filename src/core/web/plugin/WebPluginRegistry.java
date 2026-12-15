package core.web.plugin;

import core.ApplicationContext;
import core.annotation.PluginAnnotation;
import core.web.plugin.impl.ClassLoaderPlugin;
import core.web.plugin.impl.EvalCodePlugin;
import core.web.plugin.impl.ExecuteAssemblyPlugin;
import core.web.plugin.impl.ExtendedDesktopPlugins;
import core.web.plugin.impl.MemoryShellPlugin;
import core.web.plugin.impl.PortScanPlugin;
import core.web.plugin.impl.PostExploitPlugins;
import core.web.plugin.impl.ShellcodeLoaderPlugin;
import core.web.plugin.impl.ZipCompressPlugin;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Central registry for declarative WebPlugins + desktop plugin catalog discovery.
 */
public final class WebPluginRegistry {

    private final Map<String, WebPlugin> plugins = new LinkedHashMap<String, WebPlugin>();

    public WebPluginRegistry() {
        register(new EvalCodePlugin());
        register(new PortScanPlugin());
        register(new ExecuteAssemblyPlugin());
        register(new ClassLoaderPlugin());
        register(new MemoryShellPlugin());
        register(new ShellcodeLoaderPlugin());
        register(new ZipCompressPlugin());
        for (WebPlugin wp : PostExploitPlugins.all()) {
            register(wp);
        }
        for (WebPlugin wp : ExtendedDesktopPlugins.all()) {
            register(wp);
        }
    }

    public void register(WebPlugin plugin) {
        if (plugin != null && plugin.getId() != null) {
            plugins.put(plugin.getId(), plugin);
        }
    }

    public WebPlugin get(String id) {
        return id == null ? null : plugins.get(id);
    }

    public List<Map<String, Object>> listWebPlugins(String payloadFilter) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (WebPlugin p : plugins.values()) {
            List<String> sup = p.getSupportedPayloads();
            if (payloadFilter == null || payloadFilter.isEmpty()
                    || sup == null || sup.isEmpty() || sup.contains(payloadFilter)) {
                out.add(p.toMetadata());
            }
        }
        return out;
    }

    public List<Map<String, Object>> listDesktopPlugins(String payloadName) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        try {
            List<String> targets = new ArrayList<String>();
            if (payloadName != null && !payloadName.trim().isEmpty()) {
                targets.add(payloadName.trim());
            } else {
                String[] allPayloads = ApplicationContext.getAllPayload();
                if (allPayloads != null) {
                    for (String p : allPayloads) {
                        if (p != null && !p.trim().isEmpty()) targets.add(p);
                    }
                }
            }
            java.util.Set<String> seen = new java.util.HashSet<String>();
            for (String pName : targets) {
                List<Class<?>> classes = ApplicationContext.getAllPluginClasses(pName);
                for (Class<?> cls : classes) {
                    if (cls == null || !seen.add(cls.getName())) continue;
                    PluginAnnotation ann = cls.getAnnotation(PluginAnnotation.class);
                    Map<String, Object> m = new LinkedHashMap<String, Object>();
                    m.put("className", cls.getName());
                    m.put("name", ann != null ? ann.Name() : cls.getSimpleName());
                    m.put("displayName", ann != null ? ann.DisplayName() : cls.getSimpleName());
                    m.put("payloadName", ann != null ? ann.payloadName() : pName);
                    out.add(m);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
