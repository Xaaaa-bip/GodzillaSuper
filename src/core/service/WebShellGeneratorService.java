package core.service;

import core.ApplicationContext;
import core.EasyI18N;
import core.annotation.GenerateProcessor;
import core.annotation.PropertyAnnotation;
import core.c2profile.C2ProfileContext;
import core.c2profile.C2ProfileLoader;
import core.c2profile.c2annotation.C2ProfileTemplate;
import core.c2profile.cryption.C2Channel;
import core.c2profile.cryption.CryptionContext;
import core.imp.Cryption;
import core.shellprocessor.StartProcessor;
import core.shellprocessor.jspescapes.JspEscapesProcessor;
import core.ui.component.dialog.GOptionPane;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import util.functions;

/**
 * Headless WebShell generator service aligned 1:1 with desktop GenerateShellLoder.java:
 * supports runtime/algorithm ranking, dynamic suffix enumeration, C2 template selection,
 * suffix-filtered StartProcessor obfuscation/encoding, and JspEscapesProcessor options.
 */
public final class WebShellGeneratorService {

    private static final String[] JSP_ENCODINGS = new String[]{
            "cp037", "cp290", "utf-16le", "utf-16be", "utf-32le", "utf-32be", "IBM01145", "IBM01146"
    };

    private WebShellGeneratorService() {
    }

    public static Map<String, Object> describeCapabilities() {
        String[] rawPayloads = ApplicationContext.getAllPayload();
        List<Map<String, Object>> runtimes = new ArrayList<Map<String, Object>>();
        Map<String, List<Map<String, Object>>> algorithmsByPayload = new LinkedHashMap<String, List<Map<String, Object>>>();
        Map<String, List<Map<String, Object>>> c2TemplatesByPayload = new LinkedHashMap<String, List<Map<String, Object>>>();
        LinkedHashSet<String> allSuffixes = new LinkedHashSet<String>(
                Arrays.asList("jsp", "jspx", "php", "aspx", "ashx", "asmx", "soap", "asp", "cshtml", "js", "txt")
        );

        if (rawPayloads != null) {
            List<String> sortedPayloads = new ArrayList<String>();
            for (String p : rawPayloads) {
                if (p != null && !p.trim().isEmpty()) sortedPayloads.add(p.trim());
            }
            Collections.sort(sortedPayloads, (a, b) -> Integer.compare(runtimeRank(a), runtimeRank(b)));

            for (String p : sortedPayloads) {
                Map<String, Object> rt = new LinkedHashMap<String, Object>();
                rt.put("value", p);
                rt.put("label", runtimeDisplay(p));
                runtimes.add(rt);

                List<Map<String, Object>> tpls = describeC2Templates(p, allSuffixes);
                c2TemplatesByPayload.put(p, tpls);

                String[] cs = ApplicationContext.getAllCryption(p);
                List<String> sortedCs = new ArrayList<String>();
                if (cs != null) {
                    for (String c : cs) {
                        if (c != null && !c.trim().isEmpty()) sortedCs.add(c.trim());
                    }
                }
                Collections.sort(sortedCs, (a, b) -> Integer.compare(algoRank(a), algoRank(b)));

                List<Map<String, Object>> algoList = new ArrayList<Map<String, Object>>();
                for (String cName : sortedCs) {
                    Cryption cry = ApplicationContext.getCryption(p, cName);
                    boolean isC2 = cry instanceof C2Channel;
                    List<String> suffixes = isC2
                            ? Collections.<String>emptyList()
                            : readSuffixChoices(p, cry);
                    allSuffixes.addAll(suffixes);
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("value", cName);
                    item.put("label", algoDisplay(cName));
                    item.put("isC2", isC2);
                    item.put("suffixes", suffixes);
                    algoList.add(item);
                }
                algorithmsByPayload.put(p, algoList);
            }
        }

        Map<String, Map<String, Object>> processorsBySuffix = new LinkedHashMap<String, Map<String, Object>>();
        for (String suf : allSuffixes) {
            processorsBySuffix.put(suf, describeProcessorsForSuffix(suf));
        }

        List<Map<String, Object>> escapeMethods = new ArrayList<Map<String, Object>>();
        Map<String, Object> randOpt = new LinkedHashMap<String, Object>();
        randOpt.put("value", "random");
        randOpt.put("label", "随机");
        escapeMethods.add(randOpt);
        try {
            String[] methods = JspEscapesProcessor.listEscapeMethods();
            if (methods != null) {
                for (String m : methods) {
                    Map<String, Object> em = new LinkedHashMap<String, Object>();
                    em.put("value", m);
                    em.put("label", m);
                    escapeMethods.add(em);
                }
            }
        } catch (Throwable ignored) {}

        Map<String, Object> gen = new LinkedHashMap<String, Object>();
        gen.put("runtimes", runtimes);
        gen.put("algorithmsByPayload", algorithmsByPayload);
        gen.put("c2TemplatesByPayload", c2TemplatesByPayload);
        gen.put("processorsBySuffix", processorsBySuffix);
        gen.put("escapeMethods", escapeMethods);
        return gen;
    }

    public static Map<String, Object> generateHeadless(
            String payloadName,
            String cryptionName,
            String password,
            String secretKey,
            String requestedSuffix,
            String obfuscation,
            String escapeMethod,
            String encoding,
            String c2Profile,
            String c2Template,
            boolean doubleConfusion,
            boolean randomConfusion) throws Exception {
        if (password == null || password.trim().isEmpty() || secretKey == null || secretKey.trim().isEmpty()) {
            throw new IllegalArgumentException("Pass 和 Key 不能为空");
        }
        String pass = password.trim();
        String key = secretKey.trim();

        Cryption cryption = ApplicationContext.getCryption(payloadName, cryptionName);
        if (cryption == null) {
            throw new IllegalArgumentException("无法加载加密器: " + payloadName + " / " + cryptionName);
        }

        String normalizedSuffix = normalizeSuffix(requestedSuffix);
        String effectiveSuffix = normalizedSuffix != null
                ? normalizedSuffix
                : defaultSuffixForPayload(payloadName, cryption);
        applySuffix(cryption, effectiveSuffix);

        String obf = (obfuscation == null || obfuscation.trim().isEmpty()) ? "none" : obfuscation.trim();
        String enc = (encoding == null || encoding.trim().isEmpty()) ? "none" : encoding.trim();
        String escMethod = (escapeMethod == null || escapeMethod.trim().isEmpty()) ? "random" : escapeMethod.trim();
        boolean isJspEscape = obf.toLowerCase(Locale.ROOT).contains("jspescapes");

        byte[] data;
        try {
            GOptionPane.setSkipPropertyDialog(true);
            applyJspEscapeAutoOptions(obf, enc, escMethod, doubleConfusion, randomConfusion);
            String processName = obf;
            if (isCharsetEncoding(enc) && !isJspEscape) {
                processName = "none";
            }
            StartProcessor.setAutoProcessor(processName);

            if (cryption instanceof C2Channel) {
                if (c2Profile == null || c2Profile.trim().isEmpty()) {
                    throw new IllegalArgumentException("C2 加密器必须选择 C2Profile");
                }
                String profileText = ApplicationContext.getC2Profile(c2Profile.trim());
                if (profileText == null) {
                    throw new IllegalArgumentException("未找到 C2Profile: " + c2Profile);
                }
                CryptionContext c2Ctx = C2ProfileLoader.loadC2Profile(profileText, payloadName);
                C2ProfileContext ctx = c2Ctx.getC2ProfileContext();
                String resolvedTemplate = (c2Template != null && !c2Template.trim().isEmpty()) ? c2Template.trim() : null;
                if (resolvedTemplate == null) {
                    resolvedTemplate = resolveDefaultC2Template(payloadName, ctx);
                }
                if (resolvedTemplate == null || "none".equalsIgnoreCase(resolvedTemplate)) {
                    throw new IllegalArgumentException("未选中 C2 模板");
                }
                GOptionPane.pushAutoSelection(resolvedTemplate);
                if (effectiveSuffix != null) {
                    GOptionPane.pushAutoSelection(effectiveSuffix);
                }
                data = ((C2Channel) cryption).generate(pass, key, ctx);
            } else {
                if (effectiveSuffix != null) {
                    GOptionPane.pushAutoSelection(effectiveSuffix);
                }
                data = cryption.generate(pass, key);
            }
        } finally {
            StartProcessor.clearAutoProcessor();
            JspEscapesProcessor.clearAutoOptions();
            GOptionPane.clearAutoSelection();
        }

        String finalSuffix = resolveFinalSuffix(cryption, effectiveSuffix);
        if (data != null && !"none".equalsIgnoreCase(enc) && !isCharsetEncoding(enc)) {
            StartProcessor.setAutoProcessor(enc);
            try {
                data = StartProcessor.process(data, finalSuffix);
            } finally {
                StartProcessor.clearAutoProcessor();
            }
        }
        if (data == null || data.length == 0) {
            throw new IllegalStateException("加密器生成结果为空");
        }

        boolean binary = looksBinary(data);
        String preview = toPreview(data, binary);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("filename", "shell." + finalSuffix);
        out.put("suffix", finalSuffix);
        out.put("size", data.length);
        out.put("binary", binary);
        out.put("base64", Base64.getEncoder().encodeToString(data));
        out.put("preview", preview);
        return out;
    }

    @SuppressWarnings("rawtypes")
    private static List<Map<String, Object>> describeC2Templates(String payload, LinkedHashSet<String> allSuffixes) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        try {
            LinkedList<Class> tpls = C2ProfileContext.listC2ProfileTemplate(payload);
            if (tpls != null) {
                for (Class clazz : tpls) {
                    C2ProfileTemplate ann = (C2ProfileTemplate) clazz.getAnnotation(C2ProfileTemplate.class);
                    if (ann == null || ann.templateName() == null) continue;
                    List<String> suffixes = new ArrayList<String>();
                    if (ann.supportType() != null) {
                        for (String st : ann.supportType()) {
                            String norm = normalizeSuffix(st);
                            if (norm != null && !suffixes.contains(norm)) {
                                suffixes.add(norm);
                                allSuffixes.add(norm);
                            }
                        }
                    }
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("value", ann.templateName());
                    item.put("label", EasyI18N.getI18nString(ann.templateName()));
                    item.put("suffixes", suffixes);
                    out.add(item);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    @SuppressWarnings("rawtypes")
    private static Map<String, Object> describeProcessorsForSuffix(String suffix) {
        List<Map<String, Object>> obfs = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> encs = new ArrayList<Map<String, Object>>();
        Map<String, Object> noneOpt = new LinkedHashMap<String, Object>();
        noneOpt.put("value", "none");
        noneOpt.put("label", "关闭");
        obfs.add(noneOpt);
        encs.add(noneOpt);

        if (StartProcessor.processors != null) {
            LinkedHashSet<Class> collected = new LinkedHashSet<Class>();
            for (Map.Entry<String, LinkedHashSet<Class>> entry : StartProcessor.processors.entrySet()) {
                if (sameProcessorFamily(suffix, entry.getKey()) && entry.getValue() != null) {
                    collected.addAll(entry.getValue());
                }
            }
            for (Class clazz : collected) {
                String display = processorDisplay(clazz);
                String simple = clazz.getSimpleName();
                if (isNoneProcessor(display, simple)) continue;
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("value", simple);
                item.put("label", display);
                obfs.add(item);
                if (isEncodingProcessor(display, simple)) {
                    encs.add(item);
                }
            }
        }
        if (isJspFamily(suffix)) {
            for (String enc : JSP_ENCODINGS) {
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("value", enc);
                item.put("label", enc);
                encs.add(item);
            }
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("obfuscations", obfs);
        out.put("encodings", encs);
        return out;
    }

    private static List<String> readSuffixChoices(String payloadName, Cryption cryption) {
        List<String> list = new ArrayList<String>();
        if (cryption != null) {
            try {
                for (Field field : cryption.getClass().getDeclaredFields()) {
                    PropertyAnnotation ann = field.getAnnotation(PropertyAnnotation.class);
                    if (ann != null && "suffix".equalsIgnoreCase(ann.Name()) && ann.Value() != null) {
                        for (String part : ann.Value().split(";")) {
                            String s = normalizeSuffix(part);
                            if (s != null && !list.contains(s)) list.add(s);
                        }
                    }
                }
            } catch (Throwable ignored) {}
            if (list.isEmpty()) {
                try {
                    String s = normalizeSuffix(cryption.getSuffix());
                    if (s != null) list.add(s);
                } catch (Throwable ignored) {}
            }
        }
        if (list.isEmpty()) {
            list.add(defaultSuffixForPayload(payloadName, cryption));
        }
        return list;
    }

    private static void applySuffix(Cryption cryption, String suffix) {
        if (cryption == null || suffix == null) return;
        try {
            functions.setObjectProperty(cryption, "suffix", suffix);
        } catch (Throwable ignored) {}
    }

    private static void applyJspEscapeAutoOptions(
            String obfuscation, String encoding, String method, boolean doubleConfusion, boolean randomConfusion) {
        if (obfuscation == null || !obfuscation.toLowerCase(Locale.ROOT).contains("jspescapes")) {
            return;
        }
        JspEscapesProcessor.EscapesOptions opts = new JspEscapesProcessor.EscapesOptions();
        opts.isRandomConfusion = randomConfusion;
        opts.isDoubleConfusion = doubleConfusion;
        opts.isAppendLitter = false;
        opts.minLitterNumber = 2;
        opts.maxLitterNumber = 5;
        opts.isEncodingHeader = true;
        if (randomConfusion) {
            opts.escapeMethod = "escapesUnicode";
        } else if (method != null && !"none".equalsIgnoreCase(method) && !"random".equalsIgnoreCase(method)) {
            opts.escapeMethod = method;
        } else {
            opts.escapeMethod = "escapesUnicode";
            opts.isRandomConfusion = true;
        }
        opts.EncodingMethod = isCharsetEncoding(encoding) ? encoding : "关闭";
        JspEscapesProcessor.setAutoOptions(opts);
    }

    @SuppressWarnings("rawtypes")
    private static String resolveDefaultC2Template(String payloadName, C2ProfileContext ctx) {
        if (ctx != null && ctx.c2Profile != null && ctx.c2Profile.enabledCustomGenerate && ctx.c2Profile.customGenerate != null) {
            return ctx.c2Profile.customGenerate.customGenerateSuffix;
        }
        LinkedList<Class> tpls = C2ProfileContext.listC2ProfileTemplate(payloadName);
        if (tpls != null && !tpls.isEmpty()) {
            Class chosen = tpls.get(0);
            for (Class candidate : tpls) {
                if (!candidate.getSimpleName().contains("MemoryShell")) {
                    chosen = candidate;
                    break;
                }
            }
            C2ProfileTemplate ann = (C2ProfileTemplate) chosen.getAnnotation(C2ProfileTemplate.class);
            if (ann != null) return ann.templateName();
        }
        return null;
    }

    private static String resolveFinalSuffix(Cryption cryption, String fallback) {
        String fb = normalizeSuffix(fallback);
        if (fb != null) return fb;
        try {
            String cur = normalizeSuffix(cryption.getSuffix());
            if (cur != null) return cur;
        } catch (Throwable ignored) {}
        return "txt";
    }

    private static String normalizeSuffix(String suffix) {
        if (suffix == null) return null;
        String v = suffix.trim();
        if (v.startsWith(".")) v = v.substring(1);
        return v.isEmpty() ? null : v;
    }

    private static String defaultSuffixForPayload(String payloadName, Cryption cryption) {
        try {
            if (cryption != null) {
                String cur = normalizeSuffix(cryption.getSuffix());
                if (cur != null) return cur;
            }
        } catch (Throwable ignored) {}
        String p = payloadName == null ? "" : payloadName.toLowerCase(Locale.ROOT);
        if (p.contains("java")) return "jsp";
        if (p.contains("php")) return "php";
        if (p.contains("csharp")) return "aspx";
        if (p.contains("netcore")) return "cshtml";
        if (p.contains("asp")) return "asp";
        if (p.contains("nodejs")) return "js";
        return "txt";
    }

    private static String runtimeDisplay(String payload) {
        String name = payload;
        if (name.endsWith("DynamicPayload")) {
            name = name.substring(0, name.length() - "DynamicPayload".length());
        } else if (name.endsWith("Payload")) {
            name = name.substring(0, name.length() - "Payload".length());
        }
        if ("Php".equalsIgnoreCase(name)) return "PHP";
        if ("Asp".equalsIgnoreCase(name)) return "ASP";
        if ("Csharp".equalsIgnoreCase(name) || "CSharp".equals(name)) return "CSharp";
        if ("Netcore".equalsIgnoreCase(name)) return "NetCore";
        return name;
    }

    private static int runtimeRank(String payload) {
        String n = payload.toUpperCase(Locale.ROOT);
        if (n.contains("JAVA") && !n.contains("JNDI")) return 0;
        if (n.contains("CSHARP")) return 1;
        if (n.contains("PHP")) return 2;
        if (n.contains("ASP") && !n.contains("ASPX")) return 3;
        if (n.contains("NETCORE")) return 4;
        return 10;
    }

    private static String algoDisplay(String cryptionName) {
        String u = cryptionName.toUpperCase(Locale.ROOT);
        if (u.contains("XOR_IMAGE") || u.endsWith("_IMAGE") || u.contains("IMAGE")) {
            if (u.contains("ASMX")) return "xor_png_asmx";
            if (u.contains("SOAP")) return "xor_png_soap";
            return "xor_png";
        }
        String s = cryptionName;
        for (String prefix : new String[]{"JAVA_", "CSHARP_", "PHP_", "ASP_", "NETCORE_", "ASMX_"}) {
            if (s.toUpperCase(Locale.ROOT).startsWith(prefix)) {
                s = s.substring(prefix.length());
                break;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_' || c == '-' || c == ' ') {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '_') sb.append('_');
            } else if (Character.isUpperCase(c) && i > 0 && Character.isLowerCase(s.charAt(i - 1))) {
                sb.append('_').append(Character.toLowerCase(c));
            } else {
                sb.append(Character.toLowerCase(c));
            }
        }
        String out = sb.toString().replaceAll("__+", "_");
        return out.startsWith("_") ? out.substring(1) : out;
    }

    private static int algoRank(String cryption) {
        String n = cryption.toUpperCase(Locale.ROOT);
        if (n.contains("XOR_IMAGE") && !n.contains("ASMX")) return 0;
        if (n.contains("XOR_IMAGE")) return 1;
        if (n.contains("AES_BASE64") && !n.contains("ASMX") && !n.contains("SOAP") && !n.contains("EVAL")) return 2;
        if (n.contains("GZIP")) return 3;
        return 10;
    }

    @SuppressWarnings("rawtypes")
    private static String processorDisplay(Class clazz) {
        try {
            GenerateProcessor gp = (GenerateProcessor) clazz.getAnnotation(GenerateProcessor.class);
            if (gp != null && gp.DisplayName() != null && !gp.DisplayName().trim().isEmpty()) {
                return gp.DisplayName();
            }
        } catch (Throwable ignored) {}
        return clazz.getSimpleName();
    }

    private static boolean sameProcessorFamily(String selected, String key) {
        if (selected == null || key == null) return false;
        if (selected.equalsIgnoreCase(key)) return true;
        return (isJspFamily(selected) && isJspFamily(key)) || (isAspxFamily(selected) && isAspxFamily(key));
    }

    private static boolean isJspFamily(String suffix) {
        return suffix != null && ("jsp".equalsIgnoreCase(suffix) || "jspx".equalsIgnoreCase(suffix));
    }

    private static boolean isAspxFamily(String suffix) {
        if (suffix == null) return false;
        String s = suffix.toLowerCase(Locale.ROOT);
        return "aspx".equals(s) || "ashx".equals(s) || "asmx".equals(s) || "soap".equals(s);
    }

    private static boolean isCharsetEncoding(String encoding) {
        if (encoding == null || "none".equalsIgnoreCase(encoding) || "关闭".equals(encoding)) return false;
        for (String item : JSP_ENCODINGS) {
            if (item.equalsIgnoreCase(encoding)) return true;
        }
        String lower = encoding.toLowerCase(Locale.ROOT);
        return lower.startsWith("cp") || lower.startsWith("ibm") || lower.startsWith("utf-");
    }

    private static boolean isNoneProcessor(String display, String simple) {
        String d = display == null ? "" : display.trim();
        String s = simple == null ? "" : simple.toLowerCase(Locale.ROOT);
        return "无".equals(d) || "关闭".equals(d) || "none".equalsIgnoreCase(d) || s.endsWith("none") || s.contains("none");
    }

    private static boolean isEncodingProcessor(String display, String simple) {
        String d = (display + " " + simple).toLowerCase(Locale.ROOT);
        return d.contains("unicode") || d.contains("utf7") || d.contains("utf-7");
    }

    private static boolean looksBinary(byte[] data) {
        int limit = Math.min(data.length, 2048);
        int bad = 0;
        for (int i = 0; i < limit; i++) {
            int b = data[i] & 255;
            if (b == 9 || b == 10 || b == 13) continue;
            if (b < 32 || b == 127) bad++;
        }
        return limit > 0 && bad * 10 > limit;
    }

    private static String toPreview(byte[] data, boolean binary) {
        if (binary) {
            StringBuilder sb = new StringBuilder();
            sb.append("[二进制内容 ").append(data.length).append(" bytes，请使用保存到文件]\n");
            int n = Math.min(data.length, 512);
            for (int i = 0; i < n; i++) {
                sb.append(String.format("%02x", data[i] & 255));
                if ((i + 1) % 32 == 0) sb.append('\n');
            }
            if (data.length > n) sb.append("\n...");
            return sb.toString();
        }
        return new String(data, StandardCharsets.UTF_8);
    }
}
