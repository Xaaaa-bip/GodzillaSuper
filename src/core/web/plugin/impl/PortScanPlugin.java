package core.web.plugin.impl;

import core.ApplicationContext;
import core.Encoding;
import core.imp.Payload;
import core.imp.Plugin;
import core.shell.ShellEntity;
import core.web.plugin.WebPlugin;
import core.web.session.ShellSession;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import shells.plugins.generic.PortScan;
import util.http.ReqParameter;

/**
 * Headless TCP port scanner backed by payload-native PortScan plugin bytecode.
 */
public final class PortScanPlugin implements WebPlugin {

    @Override
    public String getId() {
        return "port_scan";
    }

    @Override
    public String getName() {
        return "内网端口扫描 (PortScan)";
    }

    @Override
    public String getCategory() {
        return "network";
    }

    @Override
    public String getDescription() {
        return "通过目标服务端直连探测内网主机开放端口";
    }

    @Override
    public List<String> getSupportedPayloads() {
        return Collections.emptyList();
    }

    @Override
    public List<Map<String, Object>> getSchemaFields() {
        return Arrays.asList(
                WebPlugin.field("ip", "目标 IP / 网段", "text", "127.0.0.1", true,
                        null, "如 127.0.0.1 或 192.168.1.1-254 或 10.0.0.0/24", null),
                WebPlugin.field("ports", "端口列表", "text",
                        "21,22,80-81,88,443,445,873,1433,3306,3389,6379,8080,8088,8888", true,
                        null, "逗号与区间组合，如 22,80,443,8000-8090", null)
        );
    }

    @Override
    public Map<String, Object> execute(ShellSession session, Map<String, Object> params) throws Exception {
        ShellEntity sh = session.ensureInitialized();
        Payload pl = sh.getPayloadModule();
        Encoding enc = Encoding.getEncoding(sh);
        String ip = params.get("ip") != null ? String.valueOf(params.get("ip")).trim() : "127.0.0.1";
        String ports = params.get("ports") != null ? String.valueOf(params.get("ports")).trim() : "80,443,445,3306,3389,8080";
        if (ip.isEmpty() || ports.isEmpty()) {
            throw new IllegalArgumentException("ip and ports are required");
        }

        PortScan ps = findPortScan(sh);
        ps.init(sh);
        String clsName = ps.getClassName();
        byte[] pluginBytes = ps.readPlugin();
        if (!session.ensureIncluded(clsName, pluginBytes)) {
            throw new IllegalStateException("Failed to include PortScan plugin: " + clsName);
        }

        ReqParameter rp = new ReqParameter();
        rp.add("ip", ip);
        rp.add("ports", ports);
        byte[] raw = pl.evalFunc(clsName, "run", rp);
        String text = raw == null ? "" : enc.Decoding(raw);

        List<Map<String, Object>> openPorts = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> allPorts = new ArrayList<Map<String, Object>>();
        if (text != null && !text.trim().isEmpty()) {
            String[] lines = text.split("\\r?\\n");
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) continue;
                String[] parts = trimmed.split("\\t+");
                if (parts.length >= 3) {
                    String rawSt = parts[2].trim();
                    boolean isOpen = "1".equals(rawSt) || "Open".equalsIgnoreCase(rawSt);
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("ip", parts[0].trim());
                    row.put("port", parts[1].trim());
                    row.put("status", isOpen ? "OPEN" : "CLOSED");
                    row.put("open", isOpen);
                    allPorts.add(row);
                    if (isOpen) {
                        openPorts.add(row);
                    }
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("ip", ip);
        out.put("ports", ports);
        out.put("openCount", openPorts.size());
        out.put("openPorts", openPorts);
        out.put("results", allPorts);
        out.put("output", text == null ? "" : text);
        return out;
    }

    private static PortScan findPortScan(ShellEntity sh) {
        Plugin[] plugins = ApplicationContext.getAllPlugin(sh.getPayload());
        if (plugins != null) {
            for (Plugin p : plugins) {
                if (p instanceof PortScan) {
                    return (PortScan) p;
                }
            }
        }
        throw new UnsupportedOperationException("PortScan not supported for payload: " + sh.getPayload());
    }
}
