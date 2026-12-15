package core.web.tunnel;

import com.httpProxy.server.CertPool;
import com.httpProxy.server.core.HttpProxyServer;
import core.ApplicationContext;
import core.imp.Plugin;
import core.shell.ShellEntity;
import core.web.session.AsyncTaskManager;
import core.web.session.ShellSessionManager;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import org.bbottema.javasocksproxyserver.SocksServer;
import shells.plugins.generic.EasySocksProxy;
import shells.plugins.generic.HttpProxy;
import shells.plugins.generic.socket.PortForwardServer;
import shells.plugins.generic.socket.PortReverseServer;
import util.Log;

/**
 * Headless tunnel & proxy manager (SOCKS5, PortForward, PortReverse, HTTP Proxy).
 */
public final class TunnelManager {

    public static final class TunnelEntry {
        public final String id;
        public final String shellId;
        public final String type; // socks5 | forward | reverse | http
        public final String listenHost;
        public final int listenPort;
        public final String targetHost;
        public final int targetPort;
        public final long startedAt;
        public final String owner;
        public volatile boolean running = true;

        SocksServer socksServer;
        PortForwardServer forwardServer;
        PortReverseServer reverseServer;
        HttpProxyServer httpProxyServer;
        EasySocksProxy easySocksProxy;
        HttpProxy httpProxyPlugin;

        TunnelEntry(String id, String shellId, String type, String listenHost, int listenPort,
                    String targetHost, int targetPort, String owner) {
            this.id = id;
            this.shellId = shellId;
            this.type = type;
            this.listenHost = listenHost;
            this.listenPort = listenPort;
            this.targetHost = targetHost;
            this.targetPort = targetPort;
            this.owner = owner;
            this.startedAt = System.currentTimeMillis();
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", id);
            m.put("shellId", shellId);
            m.put("type", type);
            m.put("listenHost", listenHost);
            m.put("listenPort", listenPort);
            m.put("targetHost", targetHost);
            m.put("targetPort", targetPort);
            m.put("owner", owner);
            m.put("startedAt", startedAt);
            m.put("running", isAlive());
            return m;
        }

        public boolean isAlive() {
            if (!running) return false;
            if (socksServer != null) return socksServer.isRunning();
            if (forwardServer != null) return forwardServer.isRunning();
            if (reverseServer != null) return reverseServer.isRunning();
            return running;
        }

        public String readLogs() {
            if (easySocksProxy != null && easySocksProxy.logDocument != null) {
                try {
                    return easySocksProxy.logDocument.getText(0, easySocksProxy.logDocument.getLength());
                } catch (Exception ignored) {
                }
            }
            return "";
        }

        public void stopQuietly() {
            running = false;
            try { if (socksServer != null) socksServer.stop(); } catch (Throwable e) { Log.error(e); }
            try { if (forwardServer != null) forwardServer.stop(); } catch (Throwable e) { Log.error(e); }
            try { if (reverseServer != null) reverseServer.stop(); } catch (Throwable e) { Log.error(e); }
            try {
                if (httpProxyServer != null) {
                    httpProxyServer.setNextSocket(false);
                    httpProxyServer.shutdown();
                }
            } catch (Throwable e) { Log.error(e); }
            try { if (easySocksProxy != null) easySocksProxy.close(); } catch (Throwable ignored) {}
            try { if (httpProxyPlugin != null) httpProxyPlugin.close(); } catch (Throwable ignored) {}
        }
    }

    private final ShellSessionManager sessionManager;
    private final AsyncTaskManager taskManager;
    private final ConcurrentHashMap<String, TunnelEntry> tunnels = new ConcurrentHashMap<String, TunnelEntry>();

    public TunnelManager(ShellSessionManager sessionManager, AsyncTaskManager taskManager) {
        this.sessionManager = sessionManager;
        this.taskManager = taskManager;
    }

    public TunnelEntry startSocks(String shellId, String listenHost, int listenPort, String owner) throws Exception {
        ShellEntity sh = sessionManager.requireInitialized(shellId);
        EasySocksProxy proxy = findEasySocksProxy(sh);
        SocketFactory sf = proxy.getSocketFactory();
        SocksServer socks = new SocksServer();
        socks.setSocketFactory(sf);
        socks.start(listenHost, listenPort);

        String id = newId();
        TunnelEntry entry = new TunnelEntry(id, shellId, "socks5", listenHost, listenPort, "", 0, owner);
        entry.easySocksProxy = proxy;
        entry.socksServer = socks;
        tunnels.put(id, entry);
        taskManager.emitTaskEvent("tunnel.started", entry.toMap());
        return entry;
    }

    public TunnelEntry startPortForward(String shellId, String listenHost, int listenPort,
                                        String targetHost, int targetPort, String owner) throws Exception {
        ShellEntity sh = sessionManager.requireInitialized(shellId);
        EasySocksProxy proxy = findEasySocksProxy(sh);
        PortForwardServer pf = new PortForwardServer();
        pf.setSocketFactory(proxy.getSocketFactory());
        pf.setTargetAddress(new InetSocketAddress(targetHost, targetPort));
        pf.start(listenHost, listenPort);

        String id = newId();
        TunnelEntry entry = new TunnelEntry(id, shellId, "forward", listenHost, listenPort, targetHost, targetPort, owner);
        entry.easySocksProxy = proxy;
        entry.forwardServer = pf;
        tunnels.put(id, entry);
        taskManager.emitTaskEvent("tunnel.started", entry.toMap());
        return entry;
    }

    public TunnelEntry startPortReverse(String shellId, String remoteHost, int remotePort,
                                        String targetHost, int targetPort, String owner) throws Exception {
        ShellEntity sh = sessionManager.requireInitialized(shellId);
        EasySocksProxy proxy = findEasySocksProxy(sh);
        ServerSocketFactory ssf = proxy.getServerSocketFactory();
        if (ssf == null) {
            throw new UnsupportedOperationException("ServerSocketFactory not available for payload " + sh.getPayload());
        }
        PortReverseServer pr = new PortReverseServer();
        pr.setTargetAddress(new InetSocketAddress(targetHost, targetPort));
        pr.start(remoteHost, remotePort, ssf);

        String id = newId();
        TunnelEntry entry = new TunnelEntry(id, shellId, "reverse", remoteHost, remotePort, targetHost, targetPort, owner);
        entry.easySocksProxy = proxy;
        entry.reverseServer = pr;
        tunnels.put(id, entry);
        taskManager.emitTaskEvent("tunnel.started", entry.toMap());
        return entry;
    }

    public TunnelEntry startHttpProxy(String shellId, String listenHost, int listenPort, String owner) throws Exception {
        ShellEntity sh = sessionManager.requireInitialized(shellId);
        HttpProxy httpPlugin = findHttpProxy(sh);
        if (!httpPlugin.load()) {
            throw new IllegalStateException("Failed to load remote HttpProxy plugin for " + sh.getPayload());
        }
        CertPool certPool = new CertPool(ApplicationContext.getHttpsPrivateKey(), ApplicationContext.getHttpsCert());
        HttpProxyServer server = new HttpProxyServer(listenPort, 50, InetAddress.getByName(listenHost), certPool, httpPlugin);
        if (!server.startup()) {
            throw new IllegalStateException("HttpProxyServer failed to bind " + listenHost + ":" + listenPort);
        }

        String id = newId();
        TunnelEntry entry = new TunnelEntry(id, shellId, "http", listenHost, listenPort, "", 0, owner);
        entry.httpProxyPlugin = httpPlugin;
        entry.httpProxyServer = server;
        tunnels.put(id, entry);
        taskManager.emitTaskEvent("tunnel.started", entry.toMap());
        return entry;
    }

    public boolean stopTunnel(String tunnelId) {
        TunnelEntry entry = tunnels.remove(tunnelId);
        if (entry == null) return false;
        entry.stopQuietly();
        taskManager.emitTaskEvent("tunnel.stopped", entry.toMap());
        return true;
    }

    public List<Map<String, Object>> listTunnels(String shellIdFilter) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (TunnelEntry e : tunnels.values()) {
            if (shellIdFilter == null || shellIdFilter.isEmpty() || shellIdFilter.equals(e.shellId)) {
                out.add(e.toMap());
            }
        }
        return out;
    }

    public TunnelEntry getTunnel(String id) {
        return tunnels.get(id);
    }

    public void shutdown() {
        for (TunnelEntry e : tunnels.values()) {
            e.stopQuietly();
        }
        tunnels.clear();
    }

    private static EasySocksProxy findEasySocksProxy(ShellEntity sh) {
        Plugin[] plugins = ApplicationContext.getAllPlugin(sh.getPayload());
        if (plugins != null) {
            for (Plugin p : plugins) {
                if (p instanceof EasySocksProxy) {
                    EasySocksProxy ep = (EasySocksProxy) p;
                    ep.init(sh);
                    return ep;
                }
            }
        }
        throw new UnsupportedOperationException("No EasySocksProxy plugin for payload: " + sh.getPayload());
    }

    private static HttpProxy findHttpProxy(ShellEntity sh) {
        Plugin[] plugins = ApplicationContext.getAllPlugin(sh.getPayload());
        if (plugins != null) {
            for (Plugin p : plugins) {
                if (p instanceof HttpProxy) {
                    HttpProxy hp = (HttpProxy) p;
                    hp.init(sh);
                    return hp;
                }
            }
        }
        throw new UnsupportedOperationException("No HttpProxy plugin for payload: " + sh.getPayload());
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
