package core;

/**
 * JVM entry. Must not extend Swing or import AWT: {@code java -jar} loads
 * Main-Class before {@code main()}, which is why {@code MainActivity extends JFrame}
 * crashed Linux hosts with no DISPLAY.
 *
 * <p>{@code java -jar gsl5.jar} → GUI.
 * {@code java -jar gsl5.jar web [port] [bindHost]} → Headless Web + WebSocket server.
 * {@code java -jar gsl5.jar mcp [port] [bindHost]} → MCP server (always headless).
 */
public class Gsl5Main {

    public static void main(String[] args) {
        if (args != null && args.length >= 1 && "web".equalsIgnoreCase(args[0])) {
            System.setProperty("java.awt.headless", "true");
            core.ui.component.dialog.GOptionPane.SUPPRESS_UI = true;
            startWeb(args);
            return;
        }
        if (args != null && args.length >= 1 && "mcp".equals(args[0])) {
            System.setProperty("java.awt.headless", "true");
            startMcp(args);
            return;
        }
        // GUI mode needs a display. On headless hosts (no X11/DISPLAY) fall back
        // to the Web server if -Dgsl5.headless.mode=web, otherwise MCP server.
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            System.setProperty("java.awt.headless", "true");
            if ("web".equalsIgnoreCase(System.getProperty("gsl5.headless.mode", ""))) {
                core.ui.component.dialog.GOptionPane.SUPPRESS_UI = true;
                System.err.println("[GSL5] 无显示环境（headless），自动进入 Web 模式");
                startWeb(args);
            } else {
                System.err.println("[GSL5] 无显示环境（headless），自动进入 MCP 模式（默认 127.0.0.1:9123）");
                startMcp(args);
            }
            return;
        }
        core.ui.component.dialog.SafeFileSystemView.install();
        core.ui.MainActivity.main(args);
    }

    static void startWeb(String[] args) {
        EndpointArgs ep = parseEndpointArgs(args, null, null);
        initApplicationContextOrExit();
        core.web.WebServerBootstrap.startHeadless(ep.port, ep.host);
    }

    static void startMcp(String[] args) {
        EndpointArgs ep = parseEndpointArgs(args, 9123, "127.0.0.1");
        initApplicationContextOrExit();
        shells.plugins.generic.McpService.startHeadless(ep.port != null ? ep.port : 9123, ep.host);
    }

    private static void initApplicationContextOrExit() {
        try {
            Class.forName("core.ApplicationContext", true, Thread.currentThread().getContextClassLoader());
        } catch (Exception e) {
            util.Log.error(e);
            System.exit(1);
        }
    }

    private static final class EndpointArgs {
        Integer port;
        String host;
    }

    /**
     * Parses CLI endpoint arguments in either order (e.g. {@code 8088 0.0.0.0},
     * {@code 0.0.0.0 8088}, or {@code 0.0.0.0:8088}) without misinterpreting a
     * port number as a bind host.
     */
    private static EndpointArgs parseEndpointArgs(String[] args, Integer defaultPort, String defaultHost) {
        EndpointArgs res = new EndpointArgs();
        res.port = defaultPort;
        res.host = defaultHost;
        if (args == null || args.length == 0) {
            return res;
        }
        int startIdx = ("web".equalsIgnoreCase(args[0]) || "mcp".equalsIgnoreCase(args[0])) ? 1 : 0;
        for (int i = startIdx; i < args.length && i < startIdx + 2; i++) {
            String tok = args[i] == null ? "" : args[i].trim();
            if (tok.isEmpty()) continue;
            if (tok.matches("^\\d{1,5}$")) {
                try {
                    int parsed = Integer.parseInt(tok);
                    if (parsed > 0 && parsed <= 65535) {
                        res.port = parsed;
                        continue;
                    }
                } catch (NumberFormatException ignored) {}
            }
            if (tok.startsWith("[") && tok.contains("]:")) {
                int split = tok.lastIndexOf("]:");
                String h = tok.substring(1, split).trim();
                if (!h.isEmpty()) res.host = h;
                try {
                    int parsed = Integer.parseInt(tok.substring(split + 2).trim());
                    if (parsed > 0 && parsed <= 65535) res.port = parsed;
                } catch (NumberFormatException ignored) {}
                continue;
            }
            int firstColon = tok.indexOf(':');
            int lastColon = tok.lastIndexOf(':');
            if (firstColon > 0 && firstColon == lastColon) {
                String h = tok.substring(0, lastColon).trim();
                if (!h.isEmpty()) res.host = h;
                try {
                    int parsed = Integer.parseInt(tok.substring(lastColon + 1).trim());
                    if (parsed > 0 && parsed <= 65535) res.port = parsed;
                } catch (NumberFormatException ignored) {}
            } else {
                res.host = tok;
            }
        }
        return res;
    }
}
