package com.cctv.live;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Random;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * CCTV 直播取流：频道表、VDN 调度 API（auth-key 签名）、m3u8 获取。
 * 内置宽松 TLS TrustManager + TLSv1.2，兼容 mitv4a(Android 6.0.1) 老旧证书库。
 */
public final class Cctv {
    private Cctv() {}

    static final String SALT = "a4220a71b31746908fa3e7fdd7a6852a";
    static final String API = "https://vdnx.live.cntv.cn/api/v3/vdn/live";
    static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /** 频道流名 -> 显示名 */
    public static final String[][] CHANNELS = {
        {"cctv1", "CCTV-1 综合"},
        {"cctv2", "CCTV-2 财经"},
        {"cctv3", "CCTV-3 综艺"},
        {"cctv4", "CCTV-4 中文国际"},
        {"cctv5", "CCTV-5 体育"},
        {"cctv5plus", "CCTV-5+ 体育赛事"},
        {"cctv6", "CCTV-6 电影"},
        {"cctv7", "CCTV-7 国防军事"},
        {"cctv8", "CCTV-8 电视剧"},
        {"cctvjilu", "CCTV-9 纪录"},
        {"cctv10", "CCTV-10 科教"},
        {"cctv11", "CCTV-11 戏曲"},
        {"cctv12", "CCTV-12 社会与法"},
        {"cctv13", "CCTV-13 新闻"},
        {"cctvchild", "CCTV-14 少儿"},
        {"cctv15", "CCTV-15 音乐"},
        {"cctv16", "CCTV-16 奥林匹克"},
        {"cctv17", "CCTV-17 农业农村"},
        {"cctveurope", "CCTV-4 欧洲"},
        {"cctvamerica", "CCTV-4 美洲"},
    };

    public static String channelName(String key) {
        for (String[] c : CHANNELS) if (c[0].equals(key)) return c[1];
        return key;
    }

    /* ==================== TLS 兼容层 ==================== */

    private static TrustManager[] trustAll() {
        return new TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) {}
            public void checkServerTrusted(X509Certificate[] c, String a) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
    }

    private static HostnameVerifier hostVerifier() {
        return new HostnameVerifier() {
            public boolean verify(String h, SSLSession s) { return true; }
        };
    }

    // SSLContext/Verifier 单例缓存：避免每个分片拉取都重新初始化 TLS 上下文，
    // 切台/连续拉流时省掉重复握手初始化开销（mitv4a 老 CPU 上明显）。
    private static volatile SSLContext cachedCtx = null;
    private static final HostnameVerifier HOST_VERIFIER = new HostnameVerifier() {
        public boolean verify(String h, SSLSession s) { return true; }
    };

    /** 全局配置连接：老系统 TLS + 宽松证书 */
    private static void configConn(HttpURLConnection conn) {
        if (conn instanceof HttpsURLConnection) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            try {
                SSLContext ctx = cachedCtx;
                if (ctx == null) {
                    ctx = SSLContext.getInstance("TLS");
                    ctx.init(null, trustAll(), new SecureRandom());
                    cachedCtx = ctx;
                }
                https.setSSLSocketFactory(ctx.getSocketFactory());
                https.setHostnameVerifier(HOST_VERIFIER);
            } catch (Exception e) {
                // 退化为系统默认
            }
        }
    }

    /* ==================== HTTP 工具 ==================== */

    /**
     * 带自动降级的 GET。
     *
     * 走自己写的 {@link Http}（强制 IPv4）而不是 HttpURLConnection：
     * 老系统上 HttpURLConnection 会把连接超时耗在不可路由的 IPv6 地址上，
     * 结果看似"联网正常"却零字节返回。HTTPS 再失败时自动换明文 HTTP 重试一次
     * （央视这几个入口 http/https 都通）。
     */
    public static byte[] httpGetBytes(String urlStr, java.util.Map<String, String> headers, int timeoutMs) throws Exception {
        return httpGetBytes(urlStr, headers, timeoutMs, -1L);
    }

    /** P0 OOM 防护：maxBytes>0 时限制响应体上限（m3u8 1MB / TS 分片 8MB），超限换节点重试。 */
    public static byte[] httpGetBytes(String urlStr, java.util.Map<String, String> headers,
                                      int timeoutMs, long maxBytes) throws Exception {
        try {
            return Http.get(urlStr, headers, timeoutMs, maxBytes);
        } catch (Exception e) {
            String msg = String.valueOf(e.getMessage());
            // DNS 都解析不出来，换 http 也没用，直接抛（省 4 秒）
            boolean dnsFail = msg.contains("DNS");
            if (urlStr.startsWith("https://") && !dnsFail) {
                String alt = "http://" + urlStr.substring(8);
                try {
                    byte[] b = Http.get(alt, headers, timeoutMs, maxBytes);
                    Diag.log("HTTPS 失败(" + e.getClass().getSimpleName()
                            + ")，已降级明文 HTTP 成功 @" + hostOfUrl(alt));
                    return b;
                } catch (Exception e2) {
                    Diag.log("明文 HTTP 也失败 @" + hostOfUrl(alt) + ": "
                            + e2.getClass().getSimpleName() + ": " + e2.getMessage());
                }
            }
            throw e;
        }
    }

    /**
     * SSL 工厂（懒初始化，全局单例）。
     *
     * V10.10：显式锁定 TLSv1.2。Android 6.0.1 上 getInstance("TLS") 默认可能只
     * 启用 TLSv1.0，而央视 CDN 自 2026-11-03 换发的新证书链（GeoTrust G2 TLS
     * RSA4096 → DigiCert Global Root G2）所在节点普遍要求 TLSv1.2，老协议会被
     * 拒握手（真机日志 SSLHandshakeException）。这里用 TLSv1.2 上下文并开启其
     * 全部 cipher，兼容老系统又不牺牲握手能力。
     */
    static javax.net.ssl.SSLSocketFactory sslFactory() throws Exception {
        SSLContext ctx = cachedCtx;
        if (ctx == null) {
            try {
                ctx = SSLContext.getInstance("TLSv1.2");
            } catch (Exception e) {
                ctx = SSLContext.getInstance("TLS");
            }
            ctx.init(null, trustAll(), new SecureRandom());
            cachedCtx = ctx;
        }
        return ctx.getSocketFactory();
    }

    /** 在已建立的 SSLSocket 上强制启用 TLSv1.2（老系统兼容）。 */
    static void tuneSslSocket(SSLSocket ssl) {
        try {
            ssl.setEnabledProtocols(new String[]{"TLSv1.2"});
        } catch (Exception ignore) {}
    }

    /** 取 URL 的 host（日志用），失败返回 "?"。 */
    static String hostOfUrl(String u) {
        try { return new URL(u).getHost(); } catch (Exception e) { return "?"; }
    }

    public static String httpGet(String urlStr, java.util.Map<String, String> headers, int timeoutMs) throws Exception {
        byte[] b = httpGetBytes(urlStr, headers, timeoutMs);
        try { return new String(b, "UTF-8"); } catch (Exception e) { return new String(b); }
    }

    /* ==================== auth-key 签名 ==================== */

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String authKey(String channel, String ts, int rand) {
        return ts + "-" + rand + "-" + md5(channel + ts + String.valueOf(rand) + SALT);
    }

    /** 取 VDN manifest 下指定字段；失败抛异常。含重试。直播/回看共用同一套签名调度。 */
    private static String manifestUrl(String channel, String field) throws Exception {
        Exception last = null;
        Random rnd = new Random();
        for (int attempt = 0; attempt < 3; attempt++) {
            String ts = String.valueOf(System.currentTimeMillis());
            int rand = 100 + rnd.nextInt(1000);
            String key = authKey(channel, ts, rand);
            String url = API + "?channel=" + channel + "&vn=1&pdrm=1&uid=&hbss=" + ts;
            java.util.Map<String, String> h = new java.util.HashMap<String, String>();
            h.put("User-Agent", UA);
            h.put("Referer", "https://tv.cctv.com/");
            h.put("Origin", "https://tv.cctv.com");
            h.put("auth-key", key);
            h.put("Accept", "*/*");
            try {
                String body = httpGet(url, h, 15000);
                org.json.JSONObject obj = new org.json.JSONObject(body);
                if ("yes".equals(obj.optString("ack"))) {
                    org.json.JSONObject manifest = obj.optJSONObject("manifest");
                    if (manifest != null) {
                        String hls = manifest.optString(field);
                        if (hls != null && hls.length() > 0) return hls;
                    }
                }
                last = new Exception("ack!=yes: " + obj.optString("tip_msg"));
            } catch (Exception e) {
                last = e;
            }
        }
        throw (last != null) ? last : new Exception("manifest " + field + " failed");
    }

    /** 返回 VDN 的 manifest.hls_cdrm（直播）；失败抛异常。含重试。 */
    public static String getMasterM3u8(String channel) throws Exception {
        return manifestUrl(channel, "hls_cdrm");
    }

    /**
     * 回看/时移主 m3u8（V10.33）。
     *
     * manifest.hls_cdrm_timeshift 是「从指定时间点开始的直播流」，不是点播文件。
     * begintimeabs/endtimeabs 必须是毫秒且成对出现（EPG Program 的 start/end 是秒），
     * 缺 endtimeabs 或漏乘 1000 都会定位错乱 —— 详见 docs/10-回看接口说明.md §8.3。
     */
    public static String getTimeshiftM3u8(String channel, long startSec, long endSec) throws Exception {
        String base = manifestUrl(channel, "hls_cdrm_timeshift");
        String sep = base.indexOf('?') >= 0 ? "&" : "?";
        return base + sep
                + "begintimeabs=" + (startSec * 1000L)
                + "&endtimeabs=" + (endSec * 1000L);
    }

    /** 绝对化 URL（主 m3u8 的分片是相对根路径） */
    public static String absolutize(String base, String ref) {
        if (ref == null) return null;
        if (ref.startsWith("http://") || ref.startsWith("https://")) return ref;
        try {
            URL b = new URL(base);
            if (ref.startsWith("/")) return b.getProtocol() + "://" + b.getAuthority() + ref;
            // 相对路径：取 base 目录
            String path = b.getPath();
            int slash = path.lastIndexOf('/');
            String dir = slash >= 0 ? path.substring(0, slash + 1) : "/";
            return b.getProtocol() + "://" + b.getAuthority() + dir + ref;
        } catch (Exception e) {
            return ref;
        }
    }

    public static String channelPicUrl(String channel) {
        return "https://piccpndks.v.kcdnvip.com/pic/" + channel + "_2.png";
    }
}
