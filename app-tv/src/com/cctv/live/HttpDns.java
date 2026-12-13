package com.cctv.live;

import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * 原版央视频 APK 内 TVK 播放器使用的 DNSPod HTTPDNS 协议移植。
 *
 * 证据（不是猜测）：从 cctv.apk 的 classes5.dex 反汇编得到：
 *   · 请求端点 http://119.29.29.98/d
 *   · 参数 alg=des & dn=<DES(域名)> & id=4669 & ttl=1 & type=addrs
 *   · DES key "Ok6i5ump"，ECB/PKCS5Padding，密文转大写 HEX
 *   · 响应同样是 DES 密文 HEX，解密后是 "ip;ip,ttl-ip6;ip6,ttl"
 *
 * 本机按该格式实调：
 *   bkliveinfo.ysp.cctv.cn → 43.142.232.32 + 2402:4e00:...
 *   bkhlsliveali-cdn...    → 8 个 A + 2 个 AAAA
 *   hlsliveali-cdn...      → 12 个 A + 6 个 AAAA
 *
 * 这比系统 LocalDNS 更接近原版的调度结果，且能拿到 AAAA。
 */
final class HttpDns {
    private HttpDns() {}

    private static final String SERVER = "119.29.29.98";
    private static final String ID = "4669";
    private static final String DES_KEY = "Ok6i5ump";

    /** ttl 由服务端下发，返回给 Http 做按 host 缓存。 */
    static final class Result {
        final List<String> ips;
        final long ttlMs;
        Result(List<String> ips, long ttlMs) { this.ips = ips; this.ttlMs = ttlMs; }
    }

    static Result lookup(String host) {
        if (host == null || host.length() == 0) return null;
        try {
            String dn = hex(des(true, host.getBytes("UTF-8")));
            String url = "http://" + SERVER + "/d?alg=des&dn=" + dn
                    + "&id=" + ID + "&ttl=1&type=addrs";
            byte[] body = Http.get(url, null, 1800);
            if (body == null || body.length == 0) return null;
            String text = new String(body, "US-ASCII").trim();
            byte[] cipher = unhex(text);
            if (cipher.length == 0) return null;
            String plain = new String(des(false, cipher), "UTF-8");
            return parse(plain);
        } catch (Throwable t) {
            Diag.log("HTTPDNS 失败 " + host + " " + t.getClass().getSimpleName());
            return null;
        }
    }

    private static byte[] des(boolean encrypt, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("DES/ECB/PKCS5Padding");
        c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                new SecretKeySpec(DES_KEY.getBytes("UTF-8"), "DES"));
        return c.doFinal(data);
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02X", x & 0xFF));
        return sb.toString();
    }

    private static byte[] unhex(String s) {
        s = s.trim();
        if ((s.length() & 1) != 0) return new byte[0];
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return new byte[0];
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** "a;b,60-c;d,60" → 全部 IP，TTL 取最大值并限制在 [60s, 30min]。 */
    private static Result parse(String plain) {
        List<String> ips = new ArrayList<String>();
        long ttl = 60;
        String[] groups = plain.split("-");
        for (String g : groups) {
            String[] items = g.split(";");
            for (String item : items) {
                item = item.trim();
                if (item.length() == 0) continue;
                int comma = item.indexOf(',');
                String ip = comma > 0 ? item.substring(0, comma).trim() : item;
                if (comma > 0) {
                    try {
                        long t = Long.parseLong(item.substring(comma + 1).trim());
                        if (t > ttl) ttl = t;
                    } catch (Throwable ignore) {}
                }
                if (isIp(ip) && !ips.contains(ip)) ips.add(ip);
            }
        }
        long ttlMs = Math.min(Math.max(ttl, 60) * 1000L, 30 * 60 * 1000L);
        return new Result(ips, ttlMs);
    }

    private static boolean isIp(String s) {
        if (s == null || s.length() == 0) return false;
        if (s.indexOf(':') >= 0) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (!(Character.isDigit(c) || (c >= 'a' && c <= 'f')
                        || (c >= 'A' && c <= 'F') || c == ':' || c == '.')) return false;
            }
            return true;
        }
        String[] p = s.split("\\.");
        if (p.length != 4) return false;
        for (String x : p) {
            try {
                int v = Integer.parseInt(x);
                if (v < 0 || v > 255) return false;
            } catch (Throwable t) { return false; }
        }
        return true;
    }
}
