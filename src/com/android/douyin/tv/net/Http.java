package com.android.douyin.tv.net;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.Inet6Address;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.ConnectionSpec;
import okhttp3.Dns;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Arrays;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * 统一走 OkHttp：4.4 老设备上 HttpURLConnection 只会挑 IPv6 地址，
 * 没有 v6 路由时直接 EHOSTUNREACH；这里用自带 Dns 强制只取 IPv4。
 */
public final class Http {
    public static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    public static final class Resp {
        public int status;
        public String url;
        public String text;
        public byte[] bytes;
        public Map<String, List<String>> headers;
        public String header(String name) {
            if (headers == null) return null;
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && e.getValue() != null && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return null;
        }
    }

    private static final MediaType FORM = MediaType.parse("application/x-www-form-urlencoded; charset=utf-8");

    /** 只保留 IPv4 地址；没有 A 记录时退回原始列表。系统 DNS 解析失败时用公共 DNS 兜底。 */
    private static final Dns IPV4_ONLY = new Dns() {
        @Override public List<InetAddress> lookup(String hostname) throws UnknownHostException {
            List<InetAddress> all;
            try {
                all = Dns.SYSTEM.lookup(hostname);
            } catch (UnknownHostException e) {
                List<InetAddress> fallback = fallbackLookup(hostname);
                if (fallback == null || fallback.isEmpty()) throw e;
                all = fallback;
            }
            List<InetAddress> v4 = new ArrayList<>(all.size());
            for (InetAddress a : all) {
                if (!(a instanceof Inet6Address)) v4.add(a);
            }
            return v4.isEmpty() ? all : v4;
        }
    };

    // ---- 系统 DNS 失败时的兜底：直连公共 DNS 发一次 A 记录查询 ----
    // 车机/电视常见问题是 DNS 没下发或被路由器丢掉，系统解析直接 UnknownHostException，
    // 这里自己发 UDP 问一次，成功就把 IP 交给 OkHttp 去连（TLS 的 SNI 仍按域名走）。
    private static final String[] FALLBACK_DNS = {"223.5.5.5", "119.29.29.29", "114.114.114.114"};
    private static final Map<String, List<InetAddress>> fallbackCache = new LinkedHashMap<>();
    private static final Map<String, Long> fallbackCacheAt = new LinkedHashMap<>();
    /** 一轮兜底全失败就歇 30 秒，避免每次连接都白等多一轮超时。 */
    private static long fallbackCooldownUntil;

    private static List<InetAddress> fallbackLookup(String hostname) {
        if (hostname == null || hostname.isEmpty()) return null;
        synchronized (fallbackCache) {
            Long at = fallbackCacheAt.get(hostname);
            if (at != null && System.currentTimeMillis() - at < 300000L) {
                List<InetAddress> hit = fallbackCache.get(hostname);
                if (hit != null && !hit.isEmpty()) return hit;
            }
            if (System.currentTimeMillis() < fallbackCooldownUntil) return null;
        }
        for (String server : FALLBACK_DNS) {
            try {
                List<InetAddress> addrs = parseDnsAnswer(udpDnsQuery(server, hostname));
                if (addrs != null && !addrs.isEmpty()) {
                    android.util.Log.i("dytv-dns", "fallback " + server + " -> " + hostname
                            + " (" + addrs.size() + ")");
                    synchronized (fallbackCache) {
                        if (fallbackCache.size() > 64) {
                            fallbackCache.clear();
                            fallbackCacheAt.clear();
                        }
                        fallbackCache.put(hostname, addrs);
                        fallbackCacheAt.put(hostname, System.currentTimeMillis());
                    }
                    return addrs;
                }
            } catch (Throwable ignored) {}
        }
        synchronized (fallbackCache) {
            fallbackCooldownUntil = System.currentTimeMillis() + 30000L;
        }
        return null;
    }

    private static byte[] udpDnsQuery(String server, String hostname) throws IOException {
        byte[] query = buildDnsQuery(hostname);
        java.net.DatagramSocket socket = new java.net.DatagramSocket();
        try {
            socket.setSoTimeout(900);
            InetAddress addr = InetAddress.getByName(server);
            socket.send(new java.net.DatagramPacket(query, query.length, addr, 53));
            byte[] buf = new byte[1500];
            java.net.DatagramPacket packet = new java.net.DatagramPacket(buf, buf.length);
            socket.receive(packet);
            byte[] reply = new byte[packet.getLength()];
            System.arraycopy(buf, 0, reply, 0, reply.length);
            return reply;
        } finally {
            try { socket.close(); } catch (Throwable ignored) {}
        }
    }

    private static byte[] buildDnsQuery(String hostname) throws IOException {
        byte[] name = new byte[256];
        int len = 0;
        for (String part : hostname.split("\\.")) {
            if (part.isEmpty()) continue;
            byte[] b = part.getBytes("US-ASCII");
            if (b.length > 63 || len + b.length + 2 > name.length) throw new IOException("bad name");
            name[len++] = (byte) b.length;
            System.arraycopy(b, 0, name, len, b.length);
            len += b.length;
        }
        name[len++] = 0;
        byte[] q = new byte[12 + len + 4];
        q[0] = 0x12; q[1] = 0x34;   // 请求 ID
        q[2] = 0x01;                // flags: 标准查询 + 期望递归
        q[5] = 0x01;                // QDCOUNT = 1
        System.arraycopy(name, 0, q, 12, len);
        q[12 + len] = 0; q[12 + len + 1] = 1;   // QTYPE = A
        q[12 + len + 3] = 1;                    // QCLASS = IN
        return q;
    }

    private static List<InetAddress> parseDnsAnswer(byte[] r) {
        if (r == null || r.length < 12) return null;
        int questions = ((r[4] & 0xFF) << 8) | (r[5] & 0xFF);
        int answers = ((r[6] & 0xFF) << 8) | (r[7] & 0xFF);
        int off = 12;
        for (int i = 0; i < questions; i++) {
            off = skipDnsName(r, off) + 4;
            if (off > r.length) return null;
        }
        List<InetAddress> out = new ArrayList<>(2);
        for (int i = 0; i < answers && off + 10 <= r.length; i++) {
            off = skipDnsName(r, off);
            if (off + 10 > r.length) break;
            int type = ((r[off] & 0xFF) << 8) | (r[off + 1] & 0xFF);
            int rdlen = ((r[off + 8] & 0xFF) << 8) | (r[off + 9] & 0xFF);
            off += 10;
            if (type == 1 && rdlen == 4 && off + 4 <= r.length) {
                try {
                    out.add(InetAddress.getByAddress(
                            new byte[]{r[off], r[off + 1], r[off + 2], r[off + 3]}));
                } catch (Throwable ignored) {}
            }
            off += rdlen;
        }
        return out;
    }

    private static int skipDnsName(byte[] r, int off) {
        while (off < r.length) {
            int l = r[off] & 0xFF;
            if (l == 0) return off + 1;
            if ((l & 0xC0) == 0xC0) return off + 2;   // 压缩指针
            off += 1 + l;
        }
        return r.length;
    }

    /** 4.4 的默认 SSL 只启用 TLS1.0；这里给每个 socket 强制只开 TLS1.2（抖音侧只接受 1.2）。 */
    private static void forceTls12(SSLSocket s) {
        try { s.setEnabledProtocols(new String[]{"TLSv1.2"}); } catch (Throwable ignored) { }
    }

    private static final class Tls12SocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory base;
        Tls12SocketFactory(SSLSocketFactory base) { this.base = base; }

        @Override public String[] getDefaultCipherSuites() { return base.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return base.getSupportedCipherSuites(); }

        @Override public Socket createSocket() throws IOException {
            SSLSocket s = (SSLSocket) base.createSocket();
            forceTls12(s);
            return s;
        }
        @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            SSLSocket ss = (SSLSocket) base.createSocket(s, host, port, autoClose);
            forceTls12(ss);
            return ss;
        }
        @Override public Socket createSocket(String host, int port) throws IOException {
            SSLSocket ss = (SSLSocket) base.createSocket(host, port);
            forceTls12(ss);
            return ss;
        }
        @Override public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            SSLSocket ss = (SSLSocket) base.createSocket(host, port, localHost, localPort);
            forceTls12(ss);
            return ss;
        }
        @Override public Socket createSocket(InetAddress host, int port) throws IOException {
            SSLSocket ss = (SSLSocket) base.createSocket(host, port);
            forceTls12(ss);
            return ss;
        }
        @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            SSLSocket ss = (SSLSocket) base.createSocket(address, port, localAddress, localPort);
            forceTls12(ss);
            return ss;
        }
    }

    private static X509TrustManager trustManager(boolean lenient) throws Exception {
        if (lenient) {
            return new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            };
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore) null);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
        }
        throw new IllegalStateException("no X509TrustManager");
    }

    private static OkHttpClient build(boolean follow, boolean lenient, int connectSec, int readSec) {
        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .dns(IPV4_ONLY)
                .connectTimeout(connectSec, TimeUnit.SECONDS)
                .readTimeout(readSec, TimeUnit.SECONDS)
                .writeTimeout(readSec, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .followRedirects(follow)
                .followSslRedirects(follow);
        try {
            X509TrustManager tm = trustManager(lenient);
            SSLContext ctx = SSLContext.getInstance("TLSv1.2");
            ctx.init(null, new TrustManager[]{tm}, new SecureRandom());
            b.sslSocketFactory(new Tls12SocketFactory(ctx.getSocketFactory()), tm)
                    .connectionSpecs(Arrays.asList(
                            new ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS).tlsVersions("TLSv1.2").build(),
                            ConnectionSpec.CLEARTEXT));
        } catch (Throwable t) {
            // 极端情况下构造失败就退回默认配置，别让整个网络层不可用
        }
        return b.build();
    }

    private static final OkHttpClient FOLLOW = build(true, false, 12, 20);
    private static final OkHttpClient NO_FOLLOW = build(false, false, 12, 20);
    private static final OkHttpClient RELAXED = build(true, true, 12, 20);
    /** 探测视频地址是否可达：短超时，避免拖慢信息流。 */
    private static final OkHttpClient PROBE = build(true, true, 2, 2);

    private Http() {}

    public static OkHttpClient client() { return FOLLOW; }

    public static OkHttpClient probeClient() { return PROBE; }

    public static Resp request(String method, String url, Map<String, String> headers, String body,
                               CookieStore cookies, boolean follow, boolean binary) throws IOException {
        return request(method, url, headers, body == null ? null : body.getBytes(StandardCharsets.UTF_8),
                cookies, follow, binary);
    }

    public static Resp request(String method, String url, Map<String, String> headers, byte[] body,
                               CookieStore cookies, boolean follow, boolean binary) throws IOException {
        Headers.Builder hb = new Headers.Builder();
        hb.set("User-Agent", UA);
        hb.set("Accept-Language", "zh-CN,zh;q=0.9");
        hb.set("Accept-Encoding", "identity");
        if (cookies != null) {
            String ck = cookies.headerFor(url);
            if (!ck.isEmpty()) hb.set("Cookie", ck);
        }
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) hb.set(e.getKey(), e.getValue());
            }
        }
        RequestBody reqBody = body == null ? null : RequestBody.create(FORM, body);
        Request req = new Request.Builder()
                .url(url)
                .headers(hb.build())
                .method(method, reqBody)
                .build();

        Response resp;
        try {
            resp = (follow ? FOLLOW : NO_FOLLOW).newCall(req).execute();
        } catch (SSLException e) {
            // 证书链（老电视根证书过期/不全）校验失败时，用宽松校验再走一次；协议仍是 TLS1.2
            resp = RELAXED.newCall(req).execute();
        }
        try {
            Resp r = new Resp();
            r.status = resp.code();
            r.url = resp.request().url().toString();
            Map<String, List<String>> hm = new LinkedHashMap<>();
            for (String name : resp.headers().names()) hm.put(name, resp.headers().values(name));
            r.headers = hm;
            if (cookies != null) cookies.mergeResponseHeaders(r.url, hm);
            ResponseBody rb = resp.body();
            byte[] data = rb == null ? new byte[0] : rb.bytes();
            r.bytes = data;
            if (!binary) r.text = new String(data, StandardCharsets.UTF_8);
            return r;
        } finally {
            resp.close();
        }
    }

    public static Resp get(String url, Map<String, String> headers, CookieStore cookies) throws IOException {
        return request("GET", url, headers, (String) null, cookies, true, false);
    }

    public static Resp getNoRedirect(String url, Map<String, String> headers, CookieStore cookies) throws IOException {
        return request("GET", url, headers, (String) null, cookies, false, false);
    }

    public static Resp postForm(String url, Map<String, String> headers, String body, CookieStore cookies) throws IOException {
        return request("POST", url, headers, body, cookies, true, false);
    }

    public static Resp postFormNoRedirect(String url, Map<String, String> headers, String body,
                                          CookieStore cookies) throws IOException {
        return request("POST", url, headers, body, cookies, false, false);
    }

    public static Resp getBytes(String url, Map<String, String> headers, CookieStore cookies) throws IOException {
        return request("GET", url, headers, (String) null, cookies, true, true);
    }

/** JS encodeURIComponent equivalent for ASCII/UTF-8. */
    public static String enc(String s) {
        if (s == null) return "";
        try {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            StringBuilder sb = new StringBuilder(bytes.length * 3);
            for (byte b : bytes) {
                int c = b & 0xff;
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '_' || c == '.' || c == '!' || c == '~'
                        || c == '*' || c == '\'' || c == '(' || c == ')') {
                    sb.append((char) c);
                } else {
                    sb.append('%');
                    sb.append(Character.toUpperCase(Character.forDigit((c >> 4) & 0xf, 16)));
                    sb.append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return s;
        }
    }

    public static String query(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (e.getValue() == null) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return sb.toString();
    }

    public static Map<String, String> map(Object... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        return m;
    }
}
