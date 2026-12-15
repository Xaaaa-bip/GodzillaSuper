package core.web.api;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import core.ApplicationContext;
import core.Encoding;
import core.imp.Payload;
import core.imp.Plugin;
import core.shell.ShellEntity;
import core.web.WebJson;
import core.web.session.ShellSessionManager;
import io.undertow.websockets.WebSocketConnectionCallback;
import io.undertow.websockets.core.AbstractReceiveListener;
import io.undertow.websockets.core.BufferedTextMessage;
import io.undertow.websockets.core.WebSocketChannel;
import io.undertow.websockets.core.WebSockets;
import io.undertow.websockets.spi.WebSocketHttpExchange;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import shells.plugins.generic.RealCmd;
import shells.plugins.generic.SuperTerminal;
import util.Log;

/**
 * Interactive WebSocket <-> RealCmd / SuperTerminal PTY bridge for xterm.js (/ws/terminal/{id}).
 */
public final class TerminalWsHandler implements WebSocketConnectionCallback {

    private final ShellSessionManager sessionManager;

    public TerminalWsHandler(ShellSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    @Override
    public void onConnect(WebSocketHttpExchange exchange, WebSocketChannel channel) {
        String reqUri = exchange.getRequestURI();
        String shellId = extractShellId(reqUri);
        Map<String, List<String>> params = exchange.getRequestParameters();
        String mode = param(params, "mode", "raw");
        String execFile = param(params, "exec", "");
        String charsetOverride = param(params, "charset", "Auto");
        int sleepMs = intParam(params, "sleep", 100);

        if (shellId == null || shellId.isEmpty()) {
            sendJson(channel, "status", "error", "Missing shellId");
            closeQuietly(channel);
            return;
        }

        final AtomicBoolean closed = new AtomicBoolean(false);
        final SocketHolder holder = new SocketHolder();

        Thread starter = new Thread(() -> {
            try {
                ShellEntity sh = sessionManager.requirePayloadInitialized(shellId);
                Payload pl = sh.getPayloadModule();
                boolean isWin = false;
                try { isWin = pl.isWindows(); } catch (Throwable ignored) {}
                holder.isWindows = isWin;
                holder.charsetMode = (charsetOverride != null && !charsetOverride.trim().isEmpty())
                        ? charsetOverride.trim()
                        : (sh.getEncoding() != null ? sh.getEncoding() : "Auto");
                holder.writeCharset = Charset.forName(isWin ? "GBK" : Encoding.resolveIoCharset(holder.charsetMode));

                RealCmd realCmd = findRealCmd(sh);
                if (realCmd == null) {
                    sendJson(channel, "status", "error", "No RealCmd plugin available for payload " + sh.getPayload());
                    closeQuietly(channel);
                    return;
                }
                realCmd.init(sh);
                holder.realCmd = realCmd;

                SuperTerminal st = "raw".equalsIgnoreCase(mode) ? null : findSuperTerminal(sh, realCmd);
                ExecResolution resolved = resolveExecCommand(sh, pl, st, mode, execFile, channel);
                holder.ptyActive = resolved.ptyActive;

                sendJson(channel, "status", "connecting",
                        "Starting " + (resolved.ptyActive ? "PTY" : "Raw") + " shell (" + resolved.command + ")...");
                InetSocketAddress addr = realCmd.startRealCmd(0, "127.0.0.1", resolved.command, sleepMs);
                if (addr == null) {
                    sendJson(channel, "status", "error", "RealCmd failed to bind loopback socket");
                    closeQuietly(channel);
                    return;
                }

                Socket sock = new Socket(addr.getAddress(), addr.getPort());
                holder.socket = sock;
                holder.out = sock.getOutputStream();

                sendReady(channel, sh.getPayload(), resolved.ptyActive, resolved.note);

                InputStream in = sock.getInputStream();
                byte[] buf = new byte[4096];
                byte[] pending = new byte[0];
                Encoding autoEnc = Encoding.getEncoding("Auto");

                while (!closed.get() && channel.isOpen()) {
                    int n = in.read(buf);
                    if (n < 0) break;
                    if (n > 0) {
                        byte[] combined;
                        if (pending.length > 0) {
                            combined = new byte[pending.length + n];
                            System.arraycopy(pending, 0, combined, 0, pending.length);
                            System.arraycopy(buf, 0, combined, pending.length, n);
                        } else {
                            combined = Arrays.copyOf(buf, n);
                        }

                        // Hold back incomplete trailing 1-2 UTF-8/GBK byte sequence across RealCmd chunks
                        int safeLen = findCompleteBoundary(combined, holder);
                        if (safeLen <= 0 && combined.length < 4 && in.available() == 0) {
                            safeLen = combined.length;
                        }
                        byte[] slice = (safeLen == combined.length) ? combined : Arrays.copyOf(combined, safeLen);
                        pending = (safeLen < combined.length)
                                ? Arrays.copyOfRange(combined, safeLen, combined.length)
                                : new byte[0];

                        String text = decodeTerminalChunk(slice, holder, autoEnc);
                        if (!text.isEmpty()) {
                            sendOutput(channel, text);
                        }
                    }
                }
                if (pending.length > 0 && channel.isOpen()) {
                    sendOutput(channel, decodeTerminalChunk(pending, holder, autoEnc));
                }
            } catch (Throwable t) {
                if (!closed.get()) {
                    Log.error(t);
                    sendJson(channel, "status", "error", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                }
            } finally {
                cleanup(holder, closed);
                if (channel.isOpen()) {
                    sendJson(channel, "status", "closed", "Terminal session closed");
                    closeQuietly(channel);
                }
            }
        }, "gsl5-web-term-" + shellId);
        starter.setDaemon(true);
        starter.start();

        channel.addCloseTask(ch -> cleanup(holder, closed));
        channel.getReceiveSetter().set(new AbstractReceiveListener() {
            @Override
            protected void onFullTextMessage(WebSocketChannel ch, BufferedTextMessage message) {
                String raw = message.getData();
                if (raw == null) return;
                String dataToWrite = raw;
                if (raw.startsWith("{")) {
                    try {
                        JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
                        String type = WebJson.str(obj, "type", "");
                        if ("ping".equals(type)) {
                            sendJson(ch, "pong", "ok", "");
                            return;
                        }
                        if ("resize".equals(type)) {
                            return;
                        }
                        if ("input".equals(type)) {
                            dataToWrite = WebJson.str(obj, "data", "");
                        }
                    } catch (Exception ignored) {
                    }
                }
                OutputStream os = holder.out;
                if (os != null && dataToWrite != null && !dataToWrite.isEmpty()) {
                    String payload = normalizeOutboundInput(dataToWrite, holder.ptyActive, holder.isWindows);
                    try {
                        synchronized (holder.writeLock) {
                            os.write(payload.getBytes(holder.writeCharset));
                            os.flush();
                        }
                    } catch (Exception e) {
                        cleanup(holder, closed);
                    }
                }
            }
        });
        channel.resumeReceives();
    }

    private static String normalizeOutboundInput(String data, boolean ptyActive, boolean isWin) {
        if (ptyActive) return data;
        // Raw process pipe expects CRLF on Windows / LF on POSIX rather than bare CR
        if ("\r".equals(data)) {
            return isWin ? "\r\n" : "\n";
        }
        if (data.endsWith("\r") && !data.endsWith("\r\n")) {
            return data.substring(0, data.length() - 1) + (isWin ? "\r\n" : "\n");
        }
        return data;
    }

    private static int findCompleteBoundary(byte[] buf, SocketHolder holder) {
        if (buf.length < 2) return buf.length;
        // Check if last 1..2 bytes look like truncated UTF-8 lead/cont
        int trim = 0;
        for (int back = 1; back <= Math.min(3, buf.length); back++) {
            int b = buf[buf.length - back] & 0xFF;
            if ((b & 0xE0) == 0xC0 && back < 2) { trim = back; break; }
            if ((b & 0xF0) == 0xE0 && back < 3) { trim = back; break; }
            if ((b & 0xF8) == 0xF0 && back < 4) { trim = back; break; }
        }
        if (trim > 0 && trim < buf.length) {
            // Only hold back if prefix isn't valid GBK ending in complete pair
            if (strictDecode("UTF-8", buf) == null && strictDecode("UTF-8", Arrays.copyOf(buf, buf.length - trim)) != null) {
                return buf.length - trim;
            }
        }
        if (holder.isWindows && strictDecode("UTF-8", buf) == null) {
            if (strictDecode("GBK", buf) == null && strictDecode("GBK", Arrays.copyOf(buf, buf.length - 1)) != null) {
                return buf.length - 1;
            }
        }
        return buf.length;
    }

    private static String decodeTerminalChunk(byte[] slice, SocketHolder holder, Encoding autoEnc) {
        String mode = holder.charsetMode;
        if (mode != null && !"Auto".equalsIgnoreCase(mode)) {
            String strict = strictDecode(mode, slice);
            if (strict != null) {
                holder.writeCharset = Charset.forName(mode);
                return strict;
            }
            if (!"UTF-8".equalsIgnoreCase(mode)) {
                return new String(slice, Charset.forName(mode));
            }
        }
        // Auto mode (or UTF-8 fallback on GBK bytes)
        String utf8 = strictDecode("UTF-8", slice);
        if (utf8 != null) {
            if (hasHighBytes(slice) && !holder.isWindows) {
                holder.writeCharset = StandardCharsets.UTF_8;
            }
            return utf8;
        }
        String gbk = strictDecode("GBK", slice);
        if (gbk != null) {
            try { holder.writeCharset = Charset.forName("GBK"); } catch (Throwable ignored) {}
            return gbk;
        }
        return autoEnc.Decoding(slice);
    }

    private static boolean hasHighBytes(byte[] b) {
        for (byte v : b) {
            if ((v & 0x80) != 0) return true;
        }
        return false;
    }

    private static String strictDecode(String cs, byte[] bytes) {
        try {
            CharsetDecoder dec = Charset.forName(cs).newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static SuperTerminal findSuperTerminal(ShellEntity sh, RealCmd realCmd) {
        try {
            Plugin[] plugins = ApplicationContext.getAllPlugin(sh.getPayload());
            if (plugins != null) {
                for (Plugin p : plugins) {
                    if (p instanceof SuperTerminal) {
                        SuperTerminal st = (SuperTerminal) p;
                        st.init(sh);
                        ensureHeadlessSuperTerminalDeps(sh, st, plugins, realCmd);
                        return st;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void ensureHeadlessSuperTerminalDeps(
            ShellEntity sh, SuperTerminal st, Plugin[] plugins, RealCmd realCmd) {
        if (realCmd != null) {
            setFieldIfExists(st, "realCmd", realCmd);
        }
        try {
            Field jlField = findField(st.getClass(), "jarLoader");
            if (jlField != null) {
                jlField.setAccessible(true);
                if (jlField.get(st) == null) {
                    Object jl = null;
                    if (plugins != null) {
                        for (Plugin p : plugins) {
                            if ("shells.plugins.java.JarLoader".equals(p.getClass().getName())) {
                                jl = p;
                                break;
                            }
                        }
                    }
                    if (jl == null) {
                        jl = Class.forName("shells.plugins.java.JarLoader").getDeclaredConstructor().newInstance();
                    }
                    if (jl instanceof Plugin) {
                        ((Plugin) jl).init(sh);
                    }
                    jlField.set(st, jl);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static Field findField(Class<?> cls, String fieldName) {
        Class<?> c = cls;
        while (c != null) {
            try {
                return c.getDeclaredField(fieldName);
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static void setFieldIfExists(Object target, String fieldName, Object value) {
        try {
            Field f = findField(target.getClass(), fieldName);
            if (f != null) {
                f.setAccessible(true);
                f.set(target, value);
            }
        } catch (Throwable ignored) {}
    }

    private static RealCmd findRealCmd(ShellEntity sh) {
        Plugin[] plugins = ApplicationContext.getAllPlugin(sh.getPayload());
        if (plugins != null) {
            for (Plugin p : plugins) {
                if (p instanceof RealCmd) {
                    return (RealCmd) p;
                }
            }
        }
        return null;
    }

    private static ExecResolution resolveExecCommand(
            ShellEntity sh,
            Payload pl,
            SuperTerminal st,
            String mode,
            String requestedExec,
            WebSocketChannel ch) {
        boolean isWin = false;
        try { isWin = pl.isWindows(); } catch (Throwable ignored) {}

        if (requestedExec != null && !requestedExec.trim().isEmpty() && !"raw".equalsIgnoreCase(mode)) {
            boolean customPty = "pty".equalsIgnoreCase(mode) || "winshellhost".equalsIgnoreCase(mode)
                    || "winpty".equalsIgnoreCase(mode) || "linpty".equalsIgnoreCase(mode);
            if (!customPty) {
                return new ExecResolution(requestedExec.trim(), false, "Custom exec");
            }
        }

        if ("raw".equalsIgnoreCase(mode)) {
            String cmd = (requestedExec != null && !requestedExec.trim().isEmpty())
                    ? requestedExec.trim()
                    : (isWin ? "C:\\Windows\\System32\\cmd.exe" : "/bin/sh");
            return new ExecResolution(cmd, false, "Raw pipe");
        }

        // PTY paths backed by desktop SuperTerminal helpers
        if (isWin && st != null) {
            if ("winshellhost".equalsIgnoreCase(mode) || "pty".equalsIgnoreCase(mode)) {
                try {
                    sendJson(ch, "status", "connecting", "Uploading/initializing WinShellhost PTY...");
                    if (st.winshellhostInit("winShellhost cmd.exe")) {
                        String cmd = readProtectedField(st, "realCmdCommand", "cmd.exe");
                        return new ExecResolution(cmd, true, "winShellhost PTY");
                    }
                } catch (Throwable t) {
                    Log.error(t);
                }
            }
            if ("winpty".equalsIgnoreCase(mode) || "pty".equalsIgnoreCase(mode)) {
                try {
                    sendJson(ch, "status", "connecting", "Uploading/initializing WinPTY...");
                    if (st.winptyInit("winpty cmd.exe")) {
                        String cmd = readProtectedField(st, "realCmdCommand", "cmd.exe");
                        return new ExecResolution(cmd, true, "winpty PTY");
                    }
                } catch (Throwable t) {
                    Log.error(t);
                }
            }
            return new ExecResolution("C:\\Windows\\System32\\cmd.exe", false, "PTY init failed, fell back to Raw cmd.exe");
        }

        if (!isWin) {
            if (st != null && ("linpty".equalsIgnoreCase(mode) || "pty".equalsIgnoreCase(mode))) {
                try {
                    sendJson(ch, "status", "connecting", "Initializing LinPTY / Python PTY...");
                    if (st.linptyInit("linpty bash")) {
                        String cmd = readProtectedField(st, "realCmdCommand", "/bin/sh");
                        return new ExecResolution(cmd, true, "linpty / python PTY");
                    }
                } catch (Throwable t) {
                    Log.error(t);
                }
            }
            return new ExecResolution(
                    (requestedExec != null && !requestedExec.trim().isEmpty()) ? requestedExec.trim() : "/bin/sh",
                    false,
                    "Raw /bin/sh");
        }

        return new ExecResolution("C:\\Windows\\System32\\cmd.exe", false, "Raw cmd.exe");
    }

    private static String readProtectedField(Object target, String fieldName, String fallback) {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                Object v = f.get(target);
                if (v != null && !String.valueOf(v).trim().isEmpty()) {
                    return String.valueOf(v).trim();
                }
                return fallback;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static void sendOutput(WebSocketChannel ch, String data) {
        if (!ch.isOpen()) return;
        java.util.LinkedHashMap<String, Object> msg = new java.util.LinkedHashMap<String, Object>();
        msg.put("type", "output");
        msg.put("data", data);
        WebSockets.sendText(WebJson.GSON.toJson(msg), ch, null);
    }

    private static void sendReady(WebSocketChannel ch, String payload, boolean ptyActive, String note) {
        if (!ch.isOpen()) return;
        java.util.LinkedHashMap<String, Object> msg = new java.util.LinkedHashMap<String, Object>();
        msg.put("type", "status");
        msg.put("state", "ready");
        msg.put("ptyActive", ptyActive);
        msg.put("message", "Terminal connected (" + payload + " · " + note + ")");
        WebSockets.sendText(WebJson.GSON.toJson(msg), ch, null);
    }

    private static void sendJson(WebSocketChannel ch, String type, String state, String message) {
        if (!ch.isOpen()) return;
        java.util.LinkedHashMap<String, Object> msg = new java.util.LinkedHashMap<String, Object>();
        msg.put("type", type);
        msg.put("state", state);
        msg.put("message", message);
        WebSockets.sendText(WebJson.GSON.toJson(msg), ch, null);
    }

    private static void cleanup(SocketHolder holder, AtomicBoolean closed) {
        if (!closed.compareAndSet(false, true)) return;
        try { if (holder.out != null) holder.out.close(); } catch (Exception ignored) {}
        try { if (holder.socket != null) holder.socket.close(); } catch (Exception ignored) {}
        try { if (holder.realCmd != null) holder.realCmd.close(); } catch (Exception ignored) {}
    }

    private static void closeQuietly(WebSocketChannel ch) {
        try { ch.close(); } catch (Exception ignored) {}
    }

    private static String extractShellId(String uri) {
        if (uri == null) return null;
        int q = uri.indexOf('?');
        String path = q >= 0 ? uri.substring(0, q) : uri;
        String prefix = "/ws/terminal/";
        int idx = path.indexOf(prefix);
        if (idx < 0) return null;
        String rest = path.substring(idx + prefix.length());
        int slash = rest.indexOf('/');
        return slash >= 0 ? rest.substring(0, slash) : rest;
    }

    private static String param(Map<String, List<String>> params, String k, String def) {
        if (params == null) return def;
        List<String> v = params.get(k);
        return (v == null || v.isEmpty()) ? def : v.get(0);
    }

    private static int intParam(Map<String, List<String>> params, String k, int def) {
        try {
            return Integer.parseInt(param(params, k, String.valueOf(def)));
        } catch (Exception e) {
            return def;
        }
    }

    private static final class ExecResolution {
        final String command;
        final boolean ptyActive;
        final String note;

        ExecResolution(String command, boolean ptyActive, String note) {
            this.command = command;
            this.ptyActive = ptyActive;
            this.note = note;
        }
    }

    private static final class SocketHolder {
        final Object writeLock = new Object();
        volatile boolean isWindows;
        volatile boolean ptyActive;
        volatile String charsetMode = "Auto";
        volatile Charset writeCharset = StandardCharsets.UTF_8;
        volatile RealCmd realCmd;
        volatile Socket socket;
        volatile OutputStream out;
    }
}
