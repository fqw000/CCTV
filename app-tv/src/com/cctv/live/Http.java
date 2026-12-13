package com.cctv.live;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 极简 HTTP/1.1 客户端（只跑 IPv4）。
 *
 * 为什么不用 HttpURLConnection：
 * Android 6 的 HttpsURLConnection 走 OkHttp，DNS 由它自己做。央视的 CDN 同时有 A/AAAA 记录，
 * 而多数家用宽带对这几个 IPv6 地址实际不可路由 —— OkHttp 会先把 8 秒连接超时耗在 IPv6 上，
 * 然后抛 EHOSTUNREACH，明明是"网络正常"却一个字节都下不来（真机日志与模拟器均可复现）。
 *
 * 这里自己解析 A 记录、自己建 socket、再套 TLS（SNI 仍用域名），行为完全可控：
 *   · 强制 IPv4；
 *   · 连接/读取超时明确；
 *   · 支持 302 跳转、Content-Length、chunked（CDN 三种都会用）。
 */
final class Http {
    private Http() {}

    /**
     * 服务器回了非 2xx（或连不上/超时），但**不是**"播放器断开"。
     *
     * 单独一个类型很关键：LiveProxy 用 catch(IOException) 判断"播放器关掉了连接"，
     * 而 HTTP 403 原来也是 IOException，于是被当成播放器断开、推流线程直接退出 —— 
     * 表现就是每 5 秒重连一次的黑屏循环。现在凡是"网络/HTTP 层面失败"一律走这个类型。
     */
    static final class HttpError extends Exception {
        final int code;
        HttpError(String m, int c) { super(m); this.code = c; }
        HttpError(String m) { this(m, 0); }
    }

    private static final int MAX_REDIRECT = 4;
    /** 一个 URL 最多试几个 IP。403 的响应才 238B，一次约 100ms，试 6 个也只多花 0.6s。 */
    private static final int MAX_IP_TRY = 6;

    /* ==================================================================
     * IP 池
     *
     * 2026-12-13 实测：`*-cdn.ysp.cctv.cn` 同一个域名后面挂着**两套 CDN**：
     *   · 180.97.214.183~192 / 221.231.47.26~33  →  via=live3.l2na63-2，200
     *   · 部分 221.231.47.x                       →  via=ens-cacheN.cn7444，403(403666)
     * 同一时刻、同一张 vkey、同一个域名，只因为 DNS 返回顺序不同，结果就在
     * 200 和 403 之间跳。所以"403 是频道被封 / 票过期"的说法是错的 ——
     * **403 只说明"当前这个边缘节点回源被拒"，换一个 IP 就通。**
     * Python 侧实测：随机撞 + 失败换 IP，8/8 全部拿到 200。
     *
     * 真机上 DNS 由运营商 LocalDNS 调度，给出的常常整组都是 ens 节点（山西联通
     * 给的是 221.204.10.140~144），那就会稳定 403。所以除了 DNS 结果，还要带上
     * 一组"已知能回源成功"的 IP 兜底。
     * ================================================================== */
    private static final class IpStat {
        int ok;
        int bad;
        long badUntil;
    }

    private static final Map<String, List<String>> IP_LIST = new HashMap<String, List<String>>();
    private static final Map<String, IpStat> IP_STAT = new HashMap<String, IpStat>();

    /** 已知能回源的节点。只在 DNS 给的整组都失效时才轮到它们。 */
    private static final String[] KNOWN_GOOD = {
            // 2026-12-13 实测：这一组走 l2na63 集群，直接回源，16 个里 13 个稳定 200
            // （坏的是 221.231.47.30/32/33，走 ens-cache 回源被拒）
            "180.97.214.183", "180.97.214.184", "180.97.214.187", "180.97.214.188",
            "180.97.214.189", "180.97.214.190", "180.97.214.191", "180.97.214.192",
            "221.231.47.26", "221.231.47.27", "221.231.47.28", "221.231.47.29", "221.231.47.31",
            // dtocnc 集群（另一套源站），实测同样认这张票
            "61.147.211.52", "61.147.210.30", "61.147.211.37", "114.232.222.130",
    };

    /** 只有央视的 CDN 域族才套用上面的白名单，别把 api.cntv.cn 也带进去 */
    private static boolean isYspCdn(String host) {
        return host != null && (host.endsWith(".ysp.cctv.cn") || host.endsWith("ysp.cctv.cn"));
    }

    private static synchronized IpStat stat(String ip) {
        IpStat s = IP_STAT.get(ip);
        if (s == null) { s = new IpStat(); IP_STAT.put(ip, s); }
        return s;
    }

    static void markBad(String ip) {
        if (ip == null) return;
        synchronized (Http.class) {
            IpStat s = stat(ip);
            s.bad++;
            // 第一次就给 45s 冷却，连续失败的累加，最多 5 分钟
            long cd = Math.min(45000L * s.bad, 300000L);
            s.badUntil = System.currentTimeMillis() + cd;
        }
    }

    static void markGood(String ip) {
        if (ip == null) return;
        synchronized (Http.class) {
            IpStat s = stat(ip);
            s.ok++;
            s.bad = 0;
            s.badUntil = 0;
        }
    }

    /**
     * 清空 DNS 缓存（403 时换一批边缘节点再试）。
     * 注意：**不清** IP_STAT —— 哪些 IP 坏过必须记住，否则每次都要重新踩一遍。
     */
    static void clearDns() {
        synchronized (Http.class) {
            IP_LIST.clear();
        }
    }

    /** 域名 -> 候选 IP 列表（DNS 全量 A 记录 + 已知可用兜底），按健康度排序 */
    static List<String> candidates(String host) {
        if (host == null || host.length() == 0) return new ArrayList<String>();
        if (host.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) {
            List<String> one = new ArrayList<String>();
            one.add(host);
            return one;
        }
        List<String> base;
        synchronized (Http.class) {
            base = IP_LIST.get(host);
        }
        if (base == null) {
            List<String> all = new ArrayList<String>();
            final List<String> got = new ArrayList<String>();
            final boolean[] done = new boolean[1];
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        InetAddress[] arr = InetAddress.getAllByName(host);
                        for (InetAddress a : arr) {
                            if (a instanceof Inet4Address) {
                                String ip = a.getHostAddress();
                                if (!got.contains(ip)) got.add(ip);
                            }
                        }
                    } catch (Exception ignore) {
                    } finally {
                        synchronized (done) { done[0] = true; done.notifyAll(); }
                    }
                }
            }, "dns-" + host);
            t.setDaemon(true);
            t.start();
            synchronized (done) {
                if (!done[0]) {
                    try { done.wait(4000); } catch (InterruptedException ignore) {}
                }
            }
            if (got.isEmpty()) Diag.log("DNS 失败/超时 " + host);
            if (isYspCdn(host)) {
                // 交错排列：dns0, known0, dns1, known1 ...
                // 运营商的 LocalDNS 常常整组调度到同一套 ens 节点（那套回源被拒），
                // 所以不能"先试完 DNS 再试白名单"，那样要 8 次才轮到好的；交错后
                // 最坏 2 次就能落在一个能回源的节点上。
                int a = 0, b = 0;
                Set<String> seen = new HashSet<String>();
                while (a < got.size() || b < KNOWN_GOOD.length) {
                    if (a < got.size()) {
                        String ip = got.get(a++);
                        if (seen.add(ip)) all.add(ip);
                    }
                    if (b < KNOWN_GOOD.length) {
                        String ip = KNOWN_GOOD[b++];
                        if (seen.add(ip)) all.add(ip);
                    }
                }
            } else {
                all.addAll(got);
            }
            synchronized (Http.class) { IP_LIST.put(host, all); }
            Diag.log("DNS " + host + " → " + all.size() + " 个候选节点，首个 " + all.get(0));
            base = all;
        }
        List<String> sorted = new ArrayList<String>(base);
        final long now = System.currentTimeMillis();
        Collections.sort(sorted, new Comparator<String>() {
            public int compare(String a, String b) {
                IpStat sa = IP_STAT.get(a), sb = IP_STAT.get(b);
                boolean ba = sa != null && sa.badUntil > now;
                boolean bb = sb != null && sb.badUntil > now;
                if (ba != bb) return ba ? 1 : -1;             // 冷却中的排最后
                int oa = sa == null ? 0 : sa.ok, ob = sb == null ? 0 : sb.ok;
                if (oa != ob) return ob - oa;                 // 成功过越多的越靠前
                return 0;                                     // 其余保持 DNS 原序
            }
        });
        return sorted;
    }

    /** 兼容旧调用：返回当前最优 IP（不做探测，探测在 get0 里做） */
    static String ipv4(final String host) throws IOException {
        if (host == null || host.length() == 0) throw new IOException("空主机名");
        List<String> c = candidates(host);
        if (c.isEmpty()) throw new IOException("DNS 解析超时: " + host);
        return c.get(0);
    }

    static byte[] get(String urlStr, Map<String, String> headers, int timeoutMs) throws Exception {
        try {
            return get0(urlStr, headers, timeoutMs);
        } catch (HttpError e) {
            throw e;
        } catch (Exception e) {
            // 连接超时 / 握手失败 / 读到一半断 —— 都归为"HTTP 层面失败"，不冒充播放器断开
            String n = e.getClass().getSimpleName();
            String m = e.getMessage();
            throw new HttpError(n + (m == null ? "" : ": " + m));
        }
    }

    private static byte[] get0(String urlStr, Map<String, String> headers, int timeoutMs) throws Exception {
        String url = urlStr;
        for (int hop = 0; hop <= MAX_REDIRECT; hop++) {
            URL u = new URL(url);
            boolean tls = "https".equalsIgnoreCase(u.getProtocol());
            String host = u.getHost();
            int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
            String path = u.getFile();
            if (path == null || path.length() == 0) path = "/";
            // URL 形如 https://host?k=v 时 getFile() 只返回 "?k=v"，请求行若写
            // "GET ?k=v" 会被网关判 400（liveinfo.ysp.cctv.cn 就是这么被拒的）。
            if (path.charAt(0) == '?') path = "/" + path;

            List<String> ips = candidates(host);
            if (ips.isEmpty()) throw new HttpError("DNS 解析超时: " + host);

            String reqText = buildRequest(host, path, headers);
            byte[] resp = null;
            String redirectTo = null;
            Exception lastErr = null;
            int tried = 0;

            for (int k = 0; k < ips.size() && tried < MAX_IP_TRY; k++) {
                String ip = ips.get(k);
                tried++;
                Socket sock = new Socket();
                try {
                    sock.setTcpNoDelay(true);
                    sock.connect(new InetSocketAddress(ip, port), Math.min(timeoutMs, 3000));
                    sock.setSoTimeout(timeoutMs);

                    if (tls) {
                        SSLSocketFactory f = Cctv.sslFactory();
                        SSLSocket ssl = (SSLSocket) f.createSocket(sock, host, port, true);
                        // SNI 用域名（createSocket(Socket,host,...) 会自动带上），证书我们不校验
                        ssl.setSoTimeout(timeoutMs);
                        ssl.startHandshake();
                        sock = ssl;
                    }

                    OutputStream out = sock.getOutputStream();
                    out.write(reqText.getBytes("ISO-8859-1"));
                    out.flush();

                    InputStream in = new BufferedInputStream(sock.getInputStream(), 16384);
                    String status = readLine(in);
                    if (status == null) throw new IOException("空响应 @" + host);
                    int code = statusCode(status);

                    Map<String, String> rh = new HashMap<String, String>();
                    String line;
                    while ((line = readLine(in)) != null && line.length() > 0) {
                        int i = line.indexOf(':');
                        if (i > 0) rh.put(line.substring(0, i).trim().toLowerCase(Locale.US),
                                line.substring(i + 1).trim());
                    }

                    if (code >= 300 && code < 400 && rh.get("location") != null) {
                        redirectTo = Cctv.absolutize(url, rh.get("location"));
                        Diag.log("HTTP " + code + " 跳转 → " + Cctv.hostOfUrl(redirectTo));
                        break;
                    }
                    if (code < 200 || code >= 300) {
                        String brief = brief(rh, in);
                        markBad(ip);
                        HttpError err = new HttpError("HTTP " + code + " @" + host + " " + status
                                + " [" + brief + "]", code);
                        lastErr = err;
                        // 403/404/5xx 都可能是"这个边缘节点不行"，换 IP 继续；
                        // 其它 4xx（400 参数错、401 鉴权）换 IP 也没用，直接抛。
                        if (code == 403 || code == 404 || code >= 500) {
                            Diag.log("IP " + code + " " + ip
                                    + (tried < MAX_IP_TRY ? " → 换节点" : " (已试满)"));
                            continue;
                        }
                        throw err;
                    }

                    String te = rh.get("transfer-encoding");
                    if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
                        resp = readChunked(in);
                    } else {
                        String cl = rh.get("content-length");
                        long len = -1;
                        if (cl != null) {
                            try { len = Long.parseLong(cl.trim()); } catch (Exception ignore) {}
                        }
                        resp = len >= 0 ? readN(in, len) : readAll(in);
                    }
                    markGood(ip);
                    break;
                } catch (HttpError e) {
                    throw e;
                } catch (Exception e) {
                    // 连不上 / TLS 握手失败 / 读一半断：都算这个 IP 不行
                    markBad(ip);
                    lastErr = e;
                    Diag.log("IP 失败 " + ip + " " + e.getClass().getSimpleName()
                            + (tried < MAX_IP_TRY ? " → 换节点" : " (已试满)"));
                } finally {
                    try { sock.close(); } catch (Exception ignore) {}
                }
            }

            if (redirectTo != null) {
                url = redirectTo;
                continue;
            }
            if (resp == null) {
                if (lastErr instanceof Exception) throw lastErr;
                throw new IOException("全部节点失败 @" + host);
            }
            return resp;
        }
        throw new IOException("重定向过多");
    }

    private static String buildRequest(String host, String path, Map<String, String> headers) {
        StringBuilder req = new StringBuilder(256);
        req.append("GET ").append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(host).append("\r\n");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if ("Host".equalsIgnoreCase(e.getKey())) continue;
                req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        req.append("Accept-Encoding: identity\r\n");
        req.append("Connection: close\r\n\r\n");
        return req.toString();
    }

    /**
     * 把 4xx/5xx 的响应压成一行，用来判断到底是谁在拒绝我们：
     *   · srv=AliyunOSS / cache=Hit → CDN 自己拒（防盗链、鉴权、路径不对）
     *   · srv=nginx 且 body 是 HTML → 多半是运营商/网关劫持
     * 正文最多 110 字符，去掉控制字符，避免污染 logcat。
     */
    private static String brief(Map<String, String> rh, InputStream in) {
        StringBuilder sb = new StringBuilder(180);
        appendIf(sb, "srv", rh.get("server"));
        appendIf(sb, "via", rh.get("via"));
        appendIf(sb, "cache", rh.get("x-cache"));
        appendIf(sb, "sw", rh.get("x-switch"));
        appendIf(sb, "ct", rh.get("content-type"));
        try {
            byte[] body = new byte[256];
            int n = 0;
            in.mark(512);
            while (n < body.length) {
                int c = in.read();
                if (c < 0) break;
                body[n++] = (byte) c;
            }
            String txt = new String(body, 0, n, "UTF-8").replaceAll("[\\r\\n\\t]+", " ").trim();
            if (txt.length() > 110) txt = txt.substring(0, 110) + "…";
            if (txt.length() > 0) sb.append(" body=\"").append(txt).append('"');
        } catch (Exception ignore) {}
        return sb.length() == 0 ? "no-headers" : sb.toString();
    }

    private static void appendIf(StringBuilder sb, String k, String v) {
        if (v == null || v.length() == 0) return;
        if (sb.length() > 0) sb.append(' ');
        sb.append(k).append('=').append(v.length() > 40 ? v.substring(0, 40) : v);
    }

    /* ==================== 解析工具 ==================== */

    private static int statusCode(String status) {
        // "HTTP/1.1 200 OK"
        String[] p = status.split(" ");
        if (p.length < 2) return -1;
        try { return Integer.parseInt(p[1].trim()); } catch (Exception e) { return -1; }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(64);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
            if (bos.size() > 8192) break;   // 防御：异常超长行
        }
        if (c == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), "ISO-8859-1");
    }

    private static byte[] readN(InputStream in, long len) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(len, 1 << 20));
        byte[] buf = new byte[16384];
        long left = len;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) break;
            bos.write(buf, 0, n);
            left -= n;
        }
        return bos.toByteArray();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    /** chunked 编码：每段 "长度(hex)\r\n数据\r\n"，长度 0 结束。 */
    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
        while (true) {
            String sz = readLine(in);
            if (sz == null) break;
            int semi = sz.indexOf(';');
            if (semi >= 0) sz = sz.substring(0, semi);
            sz = sz.trim();
            if (sz.length() == 0) continue;
            int n;
            try { n = Integer.parseInt(sz, 16); } catch (Exception e) { break; }
            if (n == 0) {
                while (true) {                     // 吃掉 trailer
                    String t = readLine(in);
                    if (t == null || t.length() == 0) break;
                }
                break;
            }
            byte[] part = readN(in, n);
            bos.write(part, 0, part.length);
            readLine(in);                          // 段尾 CRLF
        }
        return bos.toByteArray();
    }
}
