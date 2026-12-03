//
// Source code recreated from a .class file by IntelliJ IDEA
// (powered by FernFlower decompiler)
//

package shells.channel;

import core.ProxyT;
import core.shell.ShellEntity;
import java.io.ByteArrayOutputStream;
import java.net.Proxy;
import util.functions;
import util.http.Http;
import util.http.HttpResponse;

public class HttpRequestChannel extends RequestChannel {
    protected Http http;
    protected Proxy proxy;

    public HttpRequestChannel(ShellEntity ctx) {
        super(ctx);
        this.proxy = ProxyT.getProxy(ctx);
        this.http = new Http(ctx);
        ctx.setMergeResponseCookie(true);
    }

    public byte[] sendRequest(byte[] data) {
        String left = this.ctx.getReqLeft();
        String right = this.ctx.getReqRight();
        if (this.ctx.isSendLRReqData()) {
            byte[] leftData = left.getBytes();
            byte[] rightData = right.getBytes();

            try {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                Throwable var7 = null;

                try {
                    buffer.write(leftData);
                    buffer.write(this.cryption.encode(data));
                    buffer.write(rightData);
                    data = buffer.toByteArray();
                } catch (Throwable var17) {
                    var7 = var17;
                    throw var17;
                } finally {
                    if (buffer != null) {
                        if (var7 != null) {
                            try {
                                buffer.close();
                            } catch (Throwable var16) {
                                var7.addSuppressed(var16);
                            }
                        } else {
                            buffer.close();
                        }
                    }

                }
            } catch (Exception var19) {
                var19.printStackTrace();
            }
        } else {
            data = this.cryption.encode(data);

        }

        String url = this.ctx.getUrl();
        if (url != null) {
            int queryIndex = url.indexOf(63);
            String baseUrl = queryIndex >= 0 ? url.substring(0, queryIndex) : url;
            String query = queryIndex >= 0 ? url.substring(queryIndex) : "";
            if (baseUrl.endsWith("/*")) {
                baseUrl = baseUrl.substring(0, baseUrl.length() - 1) + functions.getRandomApiPath();
                url = baseUrl + query;
            }
        }

        HttpResponse httpResponse = this.sendRequest(url, "POST", data);

        byte[] body = httpResponse.getResult();
        byte[] decoded = this.cryption.decode(body);
        if (decoded == null) {
            // decode 内部吞掉了异常，这里补一条带响应特征（状态/长度/Content-Type/正文头）的日志，
            // 否则上层只能看到误导性的「HTTP response is empty」。
            StringBuilder sb = new StringBuilder("[channel] 响应解码失败 len=")
                    .append(body == null ? 0 : body.length)
                    .append(" contentType=").append(httpResponse.getHeader("Content-Type"));
            if (body != null && body.length > 0) {
                sb.append(" head=");
                int n = Math.min(body.length, 160);
                for (int i = 0; i < n; i++) {
                    int b = body[i] & 0xFF;
                    sb.append(b >= 32 && b < 127 ? (char) b : '.');
                }
            }
            util.Log.error(sb.toString());
        }
        return decoded;
    }

    public HttpResponse sendRequest(String url, String method, byte[] data) {
        return this.http.SendOkHttpConn(url, method, this.ctx.getHeaders(), data, this.ctx.getConnTimeout(), this.ctx.getReadTimeout(), this.proxy);

    }

    public Proxy getProxy() {
        return this.proxy;
    }

    public Http getHttp() {
        return this.http;
    }
}
