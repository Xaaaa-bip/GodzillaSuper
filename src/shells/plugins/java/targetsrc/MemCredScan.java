package plugin;

import java.io.File;
import java.io.FileInputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MemCredScan
{
    private static final char NL = (char) 10;
    private static final char SQ = (char) 0x27;

    private Map parameters;
    private static boolean looseMode = true;

    public boolean equals(Object o)
    {
        if (o instanceof Map)
        {
            parameters = (Map) o;
            return true;
        }
        return false;
    }

    private String get(String k)
    {
        if (parameters == null) return null;
        Object v = parameters.get(k);
        if (v == null) return null;
        if (v instanceof byte[])
        {
            try { return new String((byte[]) v, "UTF-8"); }
            catch (Exception e) { return new String((byte[]) v); }
        }
        return String.valueOf(v);
    }

    private static final String DEFAULT_PATTERN =
            "password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key"
            + "|jdbc:[a-z]+://|redis://|mongodb([+]srv)?://|mysql://|postgres://"
            + "|AKIA[0-9A-Z]{16}|BEGIN (RSA|OPENSSH|EC) PRIVATE KEY";

    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        long t0 = System.currentTimeMillis();
        String pid = "unknown";
        try { pid = ManagementFactory.getRuntimeMXBean().getName(); } catch (Throwable t) { }
        sb.append("[*] pid=").append(pid).append(NL);

        boolean live = !"false".equalsIgnoreCase(get("live"));
        int maxMB = 256;
        try { String m = get("maxScanMB"); if (m != null) maxMB = Integer.parseInt(m.trim()); } catch (Exception e) { }
        boolean mask = !"false".equalsIgnoreCase(get("mask"));
        looseMode = !"false".equalsIgnoreCase(get("loose"));
        String custom = get("pattern");
        String patStr = (custom != null && custom.trim().length() > 0) ? custom : DEFAULT_PATTERN;
        Pattern pat;
        try { pat = Pattern.compile("(?i)(" + patStr + ")"); }
        catch (Exception e)
        {
            sb.append("[!] 正则无效: ").append(e.getMessage()).append(NL).append("    使用默认规则").append(NL);
            pat = Pattern.compile("(?i)(" + DEFAULT_PATTERN + ")");
        }

        Set seen = new HashSet();
        StringBuilder hits = new StringBuilder();
        int[] counter = new int[] { 0 };
        scanEnvProps(pat, hits, seen, mask, counter);

        File dump = null;
        try
        {
            Object bean = ManagementFactory.getPlatformMXBean(
                    (Class) Class.forName("com.sun.management.HotSpotDiagnosticMXBean"));
            Method m = bean.getClass().getMethod("dumpHeap", new Class[] { String.class, boolean.class });
            String tmp = System.getProperty("java.io.tmpdir");
            dump = new File(tmp, "gsl_memcred_" + System.nanoTime() + ".hprof");
            if (dump.exists()) dump.delete();
            sb.append("[*] dumpHeap -> ").append(dump.getAbsolutePath())
              .append(" (live=").append(live).append(") ... ").append(NL);
            long td = System.currentTimeMillis();
            m.invoke(bean, new Object[] { dump.getAbsolutePath(), Boolean.valueOf(live) });
            sb.append("[*] dump 完成, ").append(dump.length() / 1024L / 1024L).append(" MB, 用时 ")
              .append(System.currentTimeMillis() - td).append(" ms").append(NL);
            long limit = maxMB <= 0 ? Long.MAX_VALUE : (long) maxMB * 1024L * 1024L;
            long scanned = scanFile(dump, limit, pat, hits, seen, mask, counter);
            sb.append("[*] 扫描 ").append(scanned / 1024L / 1024L).append(" MB (上限 ")
              .append(maxMB <= 0 ? "无" : String.valueOf(maxMB)).append(" MB)").append(NL);
        }
        catch (Throwable t)
        {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            sb.append("[!] dumpHeap 失败: ").append(c.getClass().getName()).append(": ").append(c.getMessage()).append(NL);
            sb.append("    常见原因: 无写权限/tmp 空间不足/堆太大被拒; 可调小 maxScanMB 或重试").append(NL);
        }
        finally
        {
            if (dump != null)
            {
                try { dump.delete(); sb.append("[*] 临时 dump 已删除").append(NL); }
                catch (Throwable t) { sb.append("[!] 删除 dump 失败: ").append(dump.getAbsolutePath()).append(NL); }
            }
        }
        sb.append("[*] 命中 ").append(counter[0]).append(" 条, 用时 ").append(System.currentTimeMillis() - t0).append(" ms").append(NL);
        sb.append("==== 结果 ====").append(NL);
        sb.append(hits.toString());
        String out = sb.toString();
        try { parameters.put("result", out.getBytes("UTF-8")); }
        catch (Exception e) { parameters.put("result", out.getBytes()); }
        return out;
    }

    public byte[] scan()
    {
        String text = toString();
        try { return text.getBytes("UTF-8"); }
        catch (Exception e) { return text.getBytes(); }
    }

    private void scanEnvProps(Pattern pat, StringBuilder hits, Set seen, boolean mask, int[] counter)
    {
        try
        {
            Properties props = System.getProperties();
            Iterator it = props.keySet().iterator();
            while (it.hasNext())
            {
                Object k = it.next();
                String kn = String.valueOf(k);
                if ("PWD".equals(kn) || "OLDPWD".equals(kn)) continue;
                addHit("prop " + kn + "=" + props.get(k), pat, hits, seen, mask, counter);
            }
            Map env = System.getenv();
            Iterator it2 = env.keySet().iterator();
            while (it2.hasNext())
            {
                Object k = it2.next();
                String kn = String.valueOf(k);
                if ("PWD".equals(kn) || "OLDPWD".equals(kn)) continue;
                addHit("env " + kn + "=" + env.get(k), pat, hits, seen, mask, counter);
            }
        }
        catch (Throwable t) { }
    }

    private static long scanFile(File f, long limit, Pattern pat, StringBuilder hits, Set seen, boolean mask, int[] counter)
    {
        FileInputStream in = null;
        long total = 0;
        try
        {
            in = new FileInputStream(f);
            int chunk = 4 * 1024 * 1024;
            int overlap = 8192;
            byte[] buf = new byte[chunk + overlap];
            int carry = 0;
            while (counter[0] < 200)
            {
                int n = in.read(buf, carry, chunk);
                if (n <= 0) break;
                int avail = carry + n;
                total += n;
                scanText(new String(buf, 0, avail, "ISO-8859-1"), pat, hits, seen, mask, counter);
                int even = avail & ~1;
                if (even > 1)
                {
                    scanText(new String(buf, 0, even, "UTF-16LE"), pat, hits, seen, mask, counter);
                }
                int keep = Math.min(overlap, avail);
                System.arraycopy(buf, avail - keep, buf, 0, keep);
                carry = keep;
                if (total >= limit) break;
            }
        }
        catch (Throwable t) { }
        finally
        {
            if (in != null) try { in.close(); } catch (Throwable t) { }
        }
        return total;
    }

    private static void scanText(String text, Pattern pat, StringBuilder hits, Set seen, boolean mask, int[] counter)
    {
        try
        {
            Matcher m = pat.matcher(text);
            int from = 0;
            while (from < text.length() && counter[0] < 200 && m.find(from))
            {
                int s = m.start();
                int e = m.end();
                if (e - s > 400) { from = e; continue; }
                String match = text.substring(s, e);
                String run = printableRun(text, s, e);
                if (acceptMatch(text, s, e, match, run))
                {
                    boolean isUri = match.indexOf("://") >= 0;
                    boolean isPriv = match.indexOf("PRIVATE KEY") >= 0;
                    boolean isAws = match.startsWith("AKIA");
                    if (isUri || isPriv || isAws)
                    {
                        String name = isPriv ? "private_key" : (isAws ? "aws_key" : schemeOf(match));
                        int idx = run.indexOf(match);
                        String value = idx >= 0 ? run.substring(idx) : match;
                        if (isAws) value = maskValue(value, mask);
                        addItem(hits, seen, counter, "heap", name, value);
                    }
                    else
                    {
                    int sep = findSep(run, match);
                    String name;
                    String value;
                    if (sep > 0)
                    {
                        name = run.substring(0, sep).trim();
                        int mi = name.indexOf(match);
                        if (mi >= 0) name = name.substring(mi);
                        name = stripQuotes(name);
                        while (name.length() > 0 && !Character.isLetterOrDigit(name.charAt(0))) name = name.substring(1);
                        while (name.length() > 0 && !Character.isLetterOrDigit(name.charAt(name.length() - 1)))
                            name = name.substring(0, name.length() - 1);
                        if (name.length() > 60) name = name.substring(name.length() - 60);
                        value = valueAfter(run, sep);
                        value = maskValue(value, mask && isSecretName(name));
                    }
                    else if (looseMode && nextToken(run, match) != null && looksSecret(nextToken(run, match)))
                    {
                        name = match;
                        value = maskValue(nextToken(run, match), mask);
                    }
                    else
                    {
                        name = "type";
                        value = run;
                    }
                    addItem(hits, seen, counter, "heap", name, value);
                    }
                }
                from = e > from ? e : from + 1;
            }
        }
        catch (Throwable t) { }
    }

    private static boolean isIdent(char c)
    {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean acceptMatch(String text, int s, int e, String match, String run)
    {
        if (run.length() < 6) return false;
        boolean special = match.indexOf("://") >= 0 || match.indexOf("PRIVATE KEY") >= 0
                || match.startsWith("AKIA");
        if (special)
        {
            // 只过滤规则自身的字面量，保留真实 URI/私钥/AKIA
            if (run.indexOf("jdbc:[a-z]") >= 0 || run.indexOf("mongodb([+]srv)") >= 0
                    || run.indexOf("AKIA[0-9A-Z]") >= 0 || run.indexOf("BEGIN (RSA|OPENSSH") >= 0
                    || run.indexOf("|mysql://|") >= 0 || run.indexOf("|postgres://|") >= 0
                    || run.indexOf("|redis://|") >= 0) return false;
            return true;
        }
        if (s > 0 && isIdent(text.charAt(s - 1))) return false;
        if (e < text.length() && isIdent(text.charAt(e))) return false;
        if (run.indexOf("%s") >= 0 || run.indexOf("%d") >= 0 || run.indexOf("%u") >= 0
                || run.indexOf("%w") >= 0 || run.indexOf("0x%") >= 0) return false;
        if (run.indexOf("ERROR kuhl_m") >= 0 || run.indexOf("unrecognized token") >= 0
                || run.indexOf("incomplete input") >= 0) return false;
        if (run.indexOf("password|passwd|pwd|secret|token") >= 0) return false;
        if (run.indexOf("jdbc:[a-z]+://") >= 0 || run.indexOf("AKIA[0-9A-Z]") >= 0
                || run.indexOf("mongodb([+]srv)") >= 0 || run.indexOf("BEGIN (RSA|OPENSSH") >= 0) return false;
        if (run.indexOf("****") >= 0) return false;
        if (match.equals("PWD") || match.equals("OLDPWD")) return false;

        String low = match.toLowerCase();
        boolean keyword = low.equals("password") || low.equals("passwd") || low.equals("pwd")
                || low.equals("secret") || low.equals("token")
                || low.equals("api_key") || low.equals("api-key") || low.equals("apikey")
                || low.equals("access_key") || low.equals("access-key") || low.equals("accesskey");
        if (keyword)
        {
            int sep = findSep(run, match);
            if (sep < 0)
            {
                if (!looseMode) return false;
                String token = nextToken(run, match);
                if (token == null || !looksSecret(token)) return false;
                return true;
            }
            String v = valueAfter(run, sep);
            if (v == null || v.length() == 0) return false;
            if (v.charAt(0) == '%') return false;
        }
        return true;
    }

    /** 从命中关键词后找分隔符：跳过空格/引号，接受 = : > */
    private static int findSep(String run, String match)
    {
        int i = run.indexOf(match);
        if (i < 0) return -1;
        i += match.length();
        while (i < run.length())
        {
            char c = run.charAt(i);
            if (c == ' ' || c == '"' || c == SQ || c == 0x60) { i++; continue; }
            if (c == '=' || c == ':' || c == '>') return i;
            return -1;
        }
        return -1;
    }

    /** 取分隔符后的值：跳过空格/引号，截到下一个空格/引号/逗号。 */
    private static String valueAfter(String run, int sep)
    {
        int i = sep + 1;
        while (i < run.length())
        {
            char c = run.charAt(i);
            if (c == ' ' || c == '"' || c == SQ || c == 0x60 || c == '=' || c == '>') { i++; continue; }
            break;
        }
        int st = i;
        while (i < run.length())
        {
            char c = run.charAt(i);
            if (c == ' ' || c == '"' || c == SQ || c == 0x60 || c == ',' ) break;
            if (c == ';' || c == ')' || c == '}' || c == ']') break;
            i++;
        }
        return run.substring(st, i).trim();
    }

    /** 宽松模式：取关键词后第一个 token。 */
    private static String nextToken(String run, String match)
    {
        int i = run.indexOf(match);
        if (i < 0) return null;
        i += match.length();
        while (i < run.length() && (run.charAt(i) == ' ' || run.charAt(i) == '"' || run.charAt(i) == SQ)) i++;
        int st = i;
        while (i < run.length() && run.charAt(i) != ' ' && run.charAt(i) != '"' && run.charAt(i) != SQ) i++;
        if (i <= st) return null;
        return run.substring(st, i);
    }

    private static boolean looksSecret(String v)
    {
        if (v == null || v.length() < 6) return false;
        boolean letter = false, digit = false;
        for (int i = 0; i < v.length(); i++)
        {
            char c = v.charAt(i);
            if (Character.isLetter(c)) letter = true;
            else if (Character.isDigit(c)) digit = true;
            if (c == '%' || c == '(' || c == ')' || c == '{' || c == '}' || c == ';' || c == '/') return false;
        }
        if (!letter) return false;
        return digit || v.length() >= 10;
    }
    private static String printableRun(String text, int s, int e)
    {
        int a = s;
        while (a > 0)
        {
            char c = text.charAt(a - 1);
            if (c >= 32 && c <= 126) a--;
            else break;
        }
        int b = e;
        while (b < text.length())
        {
            char c = text.charAt(b);
            if (c >= 32 && c <= 126) b++;
            else break;
        }
        if (b - a > 180)
        {
            int mid = (s + e) / 2;
            a = Math.max(a, mid - 90);
            b = Math.min(b, a + 180);
        }
        return text.substring(a, b).trim();
    }

    private static void addHit(String line, Pattern pat, StringBuilder hits, Set seen, boolean mask, int[] counter)
    {
        if (line == null || counter[0] >= 200) return;
        Matcher m = pat.matcher(line);
        if (!m.find()) return;
        String source = "heap";
        String body = line;
        if (line.startsWith("env ")) { source = "env"; body = line.substring(4); }
        else if (line.startsWith("prop ")) { source = "prop"; body = line.substring(5); }
        int sep = body.indexOf('=');
        String name;
        String value;
        if (sep > 0)
        {
            name = body.substring(0, sep).trim();
            value = body.substring(sep + 1).trim();
            value = stripQuotes(value);
        }
        else
        {
            name = "raw";
            value = body.trim();
        }
        value = maskValue(value, mask && isSecretName(name));
        addItem(hits, seen, counter, source, name, value);
    }

    private static void addItem(StringBuilder hits, Set seen, int[] counter, String source,
                                String name, String value)
    {
        if (counter[0] >= 200) return;
        String n = name == null ? "" : name.trim();
        String v = value == null ? "" : value.trim();
        if (v.length() > 160) v = v.substring(0, 160) + "...";
        String key = source + "|" + n + "|" + v;
        if (!seen.add(key)) return;
        hits.append("[").append(counter[0]).append("] ").append(source).append(NL);
        hits.append("    name:  ").append(trimTo(n, 60)).append(NL);
        hits.append("    value: ").append(v).append(NL);
        counter[0]++;
    }

    private static String schemeOf(String match)
    {
        int i = match.indexOf(':');
        if (i > 0) return match.substring(0, i);
        return "uri";
    }

    private static String stripQuotes(String v)
    {
        if (v == null) return null;
        v = v.trim();
        while (v.length() >= 2 && (v.charAt(0) == '"' || v.charAt(0) == SQ || v.charAt(0) == 0x60)
                && (v.charAt(v.length() - 1) == '"' || v.charAt(v.length() - 1) == SQ || v.charAt(v.length() - 1) == 0x60))
        {
            v = v.substring(1, v.length() - 1).trim();
        }
        return v;
    }

    private static boolean isSecretName(String name)
    {
        if (name == null) return false;
        String l = name.toLowerCase();
        return l.indexOf("password") >= 0 || l.indexOf("passwd") >= 0 || l.indexOf("pwd") >= 0
                || l.indexOf("secret") >= 0 || l.indexOf("token") >= 0
                || l.indexOf("api_key") >= 0 || l.indexOf("api-key") >= 0 || l.indexOf("apikey") >= 0
                || l.indexOf("access_key") >= 0 || l.indexOf("access-key") >= 0 || l.indexOf("accesskey") >= 0;
    }

    private static String maskValue(String v, boolean mask)
    {
        if (!mask || v == null) return v;
        if (v.length() <= 4) return "****";
        return v.substring(0, 2) + "****" + v.substring(v.length() - 1);
    }

    private static String trimTo(String s, int max)
    {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static String maskText(String s, boolean mask)
    {
        if (!mask || s == null) return s;
        int eq = s.indexOf('=');
        if (eq < 0) eq = s.indexOf(':');
        if (eq < 0 || eq >= s.length() - 2) return s;
        String head = s.substring(0, eq + 1);
        String lowHead = head.toLowerCase();
        boolean secretKey = lowHead.indexOf("password") >= 0 || lowHead.indexOf("passwd") >= 0
                || lowHead.indexOf("pwd") >= 0 || lowHead.indexOf("secret") >= 0
                || lowHead.indexOf("token") >= 0 || lowHead.indexOf("api_key") >= 0
                || lowHead.indexOf("api-key") >= 0 || lowHead.indexOf("apikey") >= 0
                || lowHead.indexOf("access_key") >= 0 || lowHead.indexOf("access-key") >= 0
                || lowHead.indexOf("accesskey") >= 0;
        if (!secretKey) return s;
        String v = s.substring(eq + 1);
        if (v.length() <= 4) return head + "****";
        return head + v.substring(0, 2) + "****" + v.substring(v.length() - 1);
    }
}
