package util.http;

import core.ApplicationContext;
import core.shell.ShellEntity;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;
import okhttp3.ConnectionPool;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import util.Log;

/**
 * HTTP client transport.
 * - Scopes custom SSL configuration strictly to this class's connections without
 *   overriding JVM-global HttpsURLConnection defaults.
 * - Reuses a shared OkHttpClient (shared ConnectionPool + Dispatcher) and caches
 *   lightweight derived builders keyed by (proxy, sslSocketFactory, timeouts).
 */
public class Http {
    private static final HostnameVerifier hostnameVerifier = new TrustAnyHostnameVerifier();
    private static final X509TrustManager SCOPED_TRUST_MANAGER = new miTM();
    private static final SSLSocketFactory SCOPED_SSL_SOCKET_FACTORY = createScopedSslSocketFactory();
    private static final OkHttpClient SHARED_OKHTTP_CLIENT = createSharedOkHttpClient();
    private static final int CLIENT_CACHE_MAX_SIZE = 64;
    private static final LinkedHashMap<ClientCacheKey, OkHttpClient> CLIENT_CACHE =
            new LinkedHashMap<ClientCacheKey, OkHttpClient>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<ClientCacheKey, OkHttpClient> eldest) {
                    return size() > CLIENT_CACHE_MAX_SIZE;
                }
            };

    private final Proxy proxy;
    private final ShellEntity shellContext;
    private CookieManager cookieManager;
    private URI uri;
    public String requestMethod = "POST";
    private boolean chunked = false;
    private int chunklen = 1024;
    private SSLSocketFactory sslSocketFactory;

    public Http(ShellEntity shellContext) {
        this.shellContext = shellContext;
        this.proxy = ApplicationContext.getProxy(this.shellContext);
        this.setSslSocketFactory(shellContext.getClientCertAuthSSLSocketFactory());
    }

    private static SSLSocketFactory createScopedSslSocketFactory() {
        try {
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init((KeyManager[]) null, new TrustManager[]{SCOPED_TRUST_MANAGER}, new SecureRandom());
            return sc.getSocketFactory();
        } catch (Exception e) {
            Log.error(e);
            return null;
        }
    }

    private static OkHttpClient createSharedOkHttpClient() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectionPool(new ConnectionPool(32, 2, TimeUnit.MINUTES))
                .followRedirects(false)
                .followSslRedirects(false)
                .hostnameVerifier(hostnameVerifier);
        if (SCOPED_SSL_SOCKET_FACTORY != null) {
            builder.sslSocketFactory(SCOPED_SSL_SOCKET_FACTORY, SCOPED_TRUST_MANAGER);
        }
        final OkHttpClient client = builder.build();
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    client.connectionPool().evictAll();
                    client.dispatcher().executorService().shutdownNow();
                } catch (Throwable ignored) {
                }
            }
        }, "gsl5-okhttp-shutdown"));
        return client;
    }

    private static OkHttpClient resolveOkHttpClient(Proxy proxy, SSLSocketFactory socketFactory, int connTimeOut, int readTimeOut) {
        Proxy effectiveProxy = proxy != null ? proxy : Proxy.NO_PROXY;
        SSLSocketFactory effectiveSf = socketFactory != null ? socketFactory : SCOPED_SSL_SOCKET_FACTORY;
        int effConn = Math.max(0, connTimeOut);
        int effRead = Math.max(0, readTimeOut);
        ClientCacheKey key = new ClientCacheKey(effectiveProxy, effectiveSf, effConn, effRead);
        synchronized (CLIENT_CACHE) {
            OkHttpClient cached = CLIENT_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
        }
        OkHttpClient.Builder builder = SHARED_OKHTTP_CLIENT.newBuilder()
                .proxy(effectiveProxy);
        if (effectiveSf != null && effectiveSf != SCOPED_SSL_SOCKET_FACTORY) {
            builder.sslSocketFactory(effectiveSf, SCOPED_TRUST_MANAGER);
        }
        if (effConn > 0) {
            builder.connectTimeout((long) effConn, TimeUnit.MILLISECONDS);
        }
        if (effRead > 0) {
            builder.readTimeout((long) effRead, TimeUnit.MILLISECONDS);
            builder.writeTimeout((long) effRead, TimeUnit.MILLISECONDS);
        }
        OkHttpClient derived = builder.build();
        synchronized (CLIENT_CACHE) {
            CLIENT_CACHE.put(key, derived);
        }
        return derived;
    }

    public static OkHttpClient getSharedOkHttpClient() {
        return SHARED_OKHTTP_CLIENT;
    }

    public static int getCachedOkHttpClientCount() {
        synchronized (CLIENT_CACHE) {
            return CLIENT_CACHE.size();
        }
    }

    private static final class ClientCacheKey {
        final Proxy proxy;
        final SSLSocketFactory sf;
        final int connTimeOut;
        final int readTimeOut;

        ClientCacheKey(Proxy proxy, SSLSocketFactory sf, int connTimeOut, int readTimeOut) {
            this.proxy = proxy;
            this.sf = sf;
            this.connTimeOut = connTimeOut;
            this.readTimeOut = readTimeOut;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ClientCacheKey)) return false;
            ClientCacheKey that = (ClientCacheKey) o;
            return connTimeOut == that.connTimeOut
                    && readTimeOut == that.readTimeOut
                    && Objects.equals(proxy, that.proxy)
                    && sf == that.sf;
        }

        @Override
        public int hashCode() {
            return Objects.hash(proxy, System.identityHashCode(sf), connTimeOut, readTimeOut);
        }
    }

    public HttpResponse SendHttpConn(String urlString, String method, LinkedHashMap<String, LinkedList<String>> header, byte[] requestData, int connTimeOut, int readTimeOut, Proxy proxy) {
        try {
            URL url = new URL(urlString);
            HttpURLConnection httpConn = (HttpURLConnection) url.openConnection(proxy);
            httpConn.setInstanceFollowRedirects(false);
            if (!"GET".equalsIgnoreCase(method)) {
                if (this.isChunked()) {
                    httpConn.setChunkedStreamingMode(this.chunklen);
                } else {
                    httpConn.setFixedLengthStreamingMode(requestData.length);
                }
            }

            if (httpConn instanceof HttpsURLConnection) {
                HttpsURLConnection httpsConn = (HttpsURLConnection) httpConn;
                httpsConn.setHostnameVerifier(hostnameVerifier);
                SSLSocketFactory sf = this.sslSocketFactory != null ? this.sslSocketFactory : SCOPED_SSL_SOCKET_FACTORY;
                if (sf != null) {
                    httpsConn.setSSLSocketFactory(sf);
                }
            }

            httpConn.setDoInput(true);
            httpConn.setDoOutput(!"GET".equalsIgnoreCase(method));
            if (connTimeOut > 0) {
                httpConn.setConnectTimeout(connTimeOut);
            }

            if (readTimeOut > 0) {
                httpConn.setReadTimeout(readTimeOut);
            }

            httpConn.setRequestMethod(method.toUpperCase());
            LinkedHashMap<String, LinkedList<String>> headerMap = (LinkedHashMap) ApplicationContext.getGloballHttpHeaderX().clone();
            headerMap.putAll(header);
            addHttpHeader(httpConn, headerMap);
            if (httpConn.getDoOutput()) {
                httpConn.getOutputStream().write(requestData);
                httpConn.getOutputStream().flush();
            }

            return new HttpResponse(httpConn, this.shellContext, this.getUri(), this.getCookieManager());
        } catch (Exception e) {
            Log.error(e);
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    public HttpResponse SendOkHttpConn(String urlString, String method, LinkedHashMap<String, LinkedList<String>> header, byte[] requestData, int connTimeOut, int readTimeOut, Proxy proxy) {
        try {
            URL url = new URL(urlString);
            String host = url.getHost();
            int port = url.getPort();
            if (port != -1) {
                host += ":" + port;
            }

            OkHttpClient client = resolveOkHttpClient(proxy, this.sslSocketFactory, connTimeOut, readTimeOut);

            LinkedHashMap<String, LinkedList<String>> headerMap = (LinkedHashMap) ApplicationContext.getGloballHttpHeaderX().clone();
            headerMap.putAll(header);

            Request.Builder requestBuilder = new Request.Builder();
            requestBuilder.addHeader("Host", host);
            requestBuilder.url(urlString);

            Iterator<String> names = headerMap.keySet().iterator();
            while (names.hasNext()) {
                String name = names.next();
                if (name != null && !name.equalsIgnoreCase("Content-Length")) {
                    LinkedList<String> values = headerMap.get(name);
                    if (values != null && !values.isEmpty()) {
                        requestBuilder.header(name, values.getFirst());
                        Iterator<String> it = values.iterator();
                        if (it.hasNext()) {
                            it.next();
                        }
                        while (it.hasNext()) {
                            requestBuilder.addHeader(name, it.next());
                        }
                    }
                }
            }

            String methodUpper = method == null ? "GET" : method.toUpperCase();
            if ("GET".equalsIgnoreCase(methodUpper)) {
                requestBuilder.get();
            } else {
                String contentTypeHeader = getFirstHeaderValueIgnoreCase(headerMap, "Content-Type");
                final MediaType mediaType = contentTypeHeader != null && !contentTypeHeader.isEmpty() ? MediaType.parse(contentTypeHeader) : null;
                final byte[] data = requestData != null ? requestData : new byte[0];
                final boolean chunkedBody = this.isChunked();
                RequestBody body = new RequestBody() {
                    @Override
                    public MediaType contentType() {
                        return mediaType;
                    }

                    @Override
                    public long contentLength() {
                        return chunkedBody ? -1L : (long) data.length;
                    }

                    @Override
                    public void writeTo(BufferedSink sink) throws java.io.IOException {
                        if (data.length > 0) {
                            sink.write(data);
                        }
                    }
                };
                requestBuilder.method(methodUpper, body);
            }

            try (Response response = client.newCall(requestBuilder.build()).execute()) {
                Headers respHeaders = response.headers();
                LinkedHashMap<String, List<String>> responseHeaderMap = new LinkedHashMap<String, List<String>>();
                LinkedList<String> statusList = new LinkedList<String>();
                statusList.add("HTTP/1.1 " + response.code() + " " + response.message());
                responseHeaderMap.put((String) null, statusList);
                Set<String> headerNames = respHeaders.names();
                for (String name : headerNames) {
                    responseHeaderMap.put(name, respHeaders.values(name));
                }

                ResponseBody responseBody = response.body();
                byte[] result = responseBody != null ? responseBody.bytes() : new byte[0];
                return new HttpResponse(result, responseHeaderMap, response.code(), this.shellContext, this.getUri(), this.getCookieManager(), response.header("Content-Encoding"));
            }
        } catch (Exception e) {
            Log.error(e);
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    public static void addHttpHeader(HttpURLConnection connection, LinkedHashMap<String, LinkedList<String>> headerMap) {
        if (headerMap != null) {
            for (Map.Entry<String, LinkedList<String>> entry : headerMap.entrySet()) {
                String name = entry.getKey();
                LinkedList<String> list = entry.getValue();
                if (list == null || list.isEmpty()) continue;
                Iterator<String> values = list.iterator();
                connection.setRequestProperty(name, values.next());

                while (values.hasNext()) {
                    try {
                        connection.addRequestProperty(name, values.next());
                    } catch (Exception e) {
                        Log.error(e);
                    }
                }
            }
        }
    }

    public static void addHttpHeader(HttpURLConnection connection, Map<String, String> headerMap) {
        if (headerMap != null) {
            for (Map.Entry<String, String> entry : headerMap.entrySet()) {
                connection.setRequestProperty(entry.getKey(), entry.getValue());
            }
        }
    }

    private static String getFirstHeaderValueIgnoreCase(LinkedHashMap<String, LinkedList<String>> headerMap, String headerName) {
        if (headerMap == null) {
            return null;
        }
        for (Map.Entry<String, LinkedList<String>> entry : headerMap.entrySet()) {
            String name = entry.getKey();
            if (name != null && name.equalsIgnoreCase(headerName)) {
                LinkedList<String> values = entry.getValue();
                return values != null && !values.isEmpty() ? values.getFirst() : null;
            }
        }
        return null;
    }

    public synchronized URI getUri() {
        if (this.uri == null) {
            try {
                this.uri = URI.create(this.shellContext.getUrl());
            } catch (Exception e) {
                Log.error(e);
            }
        }
        return this.uri;
    }

    public synchronized CookieManager getCookieManager() {
        if (this.cookieManager == null) {
            this.cookieManager = new CookieManager();
            try {
                LinkedList<String> cookieList = (LinkedList) this.shellContext.getHeaders().get("Cookie");
                if (cookieList == null) {
                    cookieList = (LinkedList) this.shellContext.getHeaders().get("cookie");
                }
                if (cookieList != null) {
                    String cookieStr = cookieList.getFirst();
                    if (cookieStr != null) {
                        for (String cookieStr2 : cookieStr.split(";")) {
                            String[] cookieAtt = cookieStr2.split("=");
                            if (cookieAtt.length == 2) {
                                HttpCookie httpCookie = new HttpCookie(cookieAtt[0], cookieAtt[1]);
                                this.cookieManager.getCookieStore().add(this.getUri(), httpCookie);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.error(e);
            }
        }
        return this.cookieManager;
    }

    public boolean isChunked() {
        return this.chunked;
    }

    public void setChunked(boolean chunked) {
        this.chunked = chunked;
    }

    public int getChunkLen() {
        return this.chunklen;
    }

    public void setChunkLen(int chunklen) {
        if (chunklen < 1024) {
            this.chunklen = 1024;
        } else {
            this.chunklen = chunklen;
        }
    }

    public SSLSocketFactory getSslSocketFactory() {
        return this.sslSocketFactory;
    }

    public void setSslSocketFactory(SSLSocketFactory sslSocketFactory) {
        this.sslSocketFactory = sslSocketFactory;
    }

    public static class TrustAnyHostnameVerifier implements HostnameVerifier {
        public TrustAnyHostnameVerifier() {
        }

        public boolean verify(String hostname, SSLSession session) {
            return true;
        }
    }

    public static class miTM extends X509ExtendedTrustManager implements TrustManager, X509TrustManager {
        public miTM() {
        }

        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }

        public boolean isServerTrusted(X509Certificate[] certs) {
            return true;
        }

        public boolean isClientTrusted(X509Certificate[] certs) {
            return true;
        }

        public void checkServerTrusted(X509Certificate[] certs, String authType) throws CertificateException {
        }

        public void checkClientTrusted(X509Certificate[] certs, String authType) throws CertificateException {
        }

        public void checkClientTrusted(X509Certificate[] x509Certificates, String s, Socket socket) throws CertificateException {
        }

        public void checkServerTrusted(X509Certificate[] x509Certificates, String s, Socket socket) throws CertificateException {
        }

        public void checkClientTrusted(X509Certificate[] x509Certificates, String s, SSLEngine sslEngine) throws CertificateException {
        }

        public void checkServerTrusted(X509Certificate[] x509Certificates, String s, SSLEngine sslEngine) throws CertificateException {
        }
    }
}
