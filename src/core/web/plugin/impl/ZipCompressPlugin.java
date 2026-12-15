package core.web.plugin.impl;

import core.ApplicationContext;
import core.Encoding;
import core.imp.Payload;
import core.imp.Plugin;
import core.shell.ShellEntity;
import core.web.plugin.WebPlugin;
import core.web.session.ShellSession;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import shells.plugins.generic.ZipCompress;
import util.http.ReqParameter;

/**
 * Headless remote ZIP archive compress/decompress plugin (JZip / CZip / PZip / NZip).
 */
public final class ZipCompressPlugin implements WebPlugin {

    @Override
    public String getId() {
        return "zip_compress";
    }

    @Override
    public String getName() {
        return "远程 ZIP 打包/解压 (ZipCompress)";
    }

    @Override
    public String getCategory() {
        return "other";
    }

    @Override
    public String getDescription() {
        return "在目标端打包压缩目录或解压 ZIP 归档文件（支持通配符过滤）";
    }

    @Override
    public List<String> getSupportedPayloads() {
        return Collections.emptyList();
    }

    @Override
    public List<Map<String, Object>> getSchemaFields() {
        return Arrays.asList(
                WebPlugin.field("action", "操作动作", "select", "compress", true,
                        Arrays.asList("compress", "decompress", "getTask", "stopTask"), null, null),
                WebPlugin.field("targetFile", "ZIP 文件路径", "text", "", true,
                        null, "如 /tmp/archive.zip 或 C:\\Windows\\Temp\\out.zip", null),
                WebPlugin.field("targetDir", "目标目录路径", "text", "", false,
                        null, "压缩时为源目录，解压时为输出目录", null),
                WebPlugin.field("wildcard", "包含通配符", "text", "*", false, null, "如 * 或 *.conf", null),
                WebPlugin.field("blackWildcard", "排除通配符", "text", "", false, null, "如 *.log,*.tmp", null)
        );
    }

    @Override
    public Map<String, Object> execute(ShellSession session, Map<String, Object> params) throws Exception {
        ShellEntity sh = session.ensureInitialized();
        Payload pl = sh.getPayloadModule();
        Encoding enc = Encoding.getEncoding(sh);
        String action = params.get("action") == null ? "compress" : String.valueOf(params.get("action")).trim();
        if (!("compress".equalsIgnoreCase(action) || "decompress".equalsIgnoreCase(action)
                || "getTask".equalsIgnoreCase(action) || "stopTask".equalsIgnoreCase(action))) {
            throw new IllegalArgumentException("Unsupported zip action: " + action);
        }
        String targetFile = params.get("targetFile") == null ? "" : String.valueOf(params.get("targetFile")).trim();
        String targetDir = params.get("targetDir") == null ? "" : String.valueOf(params.get("targetDir")).trim();
        String wildcard = params.get("wildcard") == null ? "*" : String.valueOf(params.get("wildcard")).trim();
        String blackWildcard = params.get("blackWildcard") == null ? "" : String.valueOf(params.get("blackWildcard")).trim();

        ZipCompress zip = findZipPlugin(sh);
        zip.init(sh);
        Method mName = ZipCompress.class.getDeclaredMethod("getPluginName");
        mName.setAccessible(true);
        String pluginName = (String) mName.invoke(zip);

        Method mBytes = ZipCompress.class.getDeclaredMethod("getPlugin");
        mBytes.setAccessible(true);
        byte[] bytes = (byte[]) mBytes.invoke(zip);
        if (bytes != null && !session.ensureIncluded(pluginName, bytes)) {
            throw new IllegalStateException("Failed to include Zip plugin: " + pluginName);
        }

        ReqParameter rp = new ReqParameter();
        if (!targetFile.isEmpty()) rp.add("targetFile", targetFile);
        if (!targetDir.isEmpty()) rp.add("targetDir", targetDir);
        if ("compress".equalsIgnoreCase(action)) {
            rp.add("wildcard", wildcard.isEmpty() ? "*" : wildcard);
            rp.add("blackWildcard", blackWildcard);
        }

        byte[] res = pl.evalFunc(pluginName, action, rp);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("action", action);
        out.put("output", res == null ? "" : enc.Decoding(res));
        return out;
    }

    private static ZipCompress findZipPlugin(ShellEntity sh) {
        Plugin[] arr = ApplicationContext.getAllPlugin(sh.getPayload());
        if (arr != null) {
            for (Plugin p : arr) {
                if (p instanceof ZipCompress) {
                    return (ZipCompress) p;
                }
            }
        }
        throw new UnsupportedOperationException("ZipCompress not supported for payload: " + sh.getPayload());
    }
}
