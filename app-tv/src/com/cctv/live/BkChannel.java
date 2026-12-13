package com.cctv.live;

import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * BK 明文通道（移植自开源项目 ysp-live 的 bkliveinfo 取流逻辑）。
 *
 * 这是绕开 H5E 解密的根治方案：用 TEA 构造 cKey 向官方
 * bkliveinfo.ysp.cctv.cn 换取标准明文 HLS 播放列表，分片为
 * 未加密的 1080p TS（实测解码错误 = 0），TiviMate/VLC/MiPlayer
 * 都能直接流畅播放。
 *
 * 频道参数来自 ysp-live 的 DEFAULT_CHANNELS 表：
 *   name -> (cnlid, livepid, defn)
 */
public final class BkChannel {
    private static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final SecureRandom RND = new SecureRandom();

    private static final int CK_PLATFORM = 4330403;
    private static final String CK_APPVER = "V8.22.1035.3031";
    private static final byte[] CK_TEA  = hex("59b2f7cf725ef43c34fdd7c123411ed3");
    private static final byte[] CK_GTEA = hex("110DBEC10C23E7D2E56A1CAD6914EF1B");
    private static final byte[] CK_XOR  = bytes(132,46,237,8,240,102,230,234,72,180,202,169,145,237,111,243);
    private static final byte[] CK_GXOR = bytes(179,201,83,160,105,19,173,77);
    private static final String BK_H264 = base64("H(30:1080,60:1080|30:1080,60:1080)".getBytes(StandardCharsets.US_ASCII));

    /** channel key -> {cnlid, livepid, defn} */
    private static final Map<String, String[]> CH = new LinkedHashMap<String, String[]>();
    static {
        ch("cctv1","2024078201","600001859","fhd");
        ch("cctv2","2024075401","600001800","fhd");
        ch("cctv3","2024068501","600001801","fhd");
        ch("cctv4","2029797101","600001814","fhd");
        ch("cctv5","2024078401","600001818","fhd");
        ch("cctv5plus","2024078001","600001817","fhd");
        ch("cctv6","2013693901","600108442","fhd");
        ch("cctv7","2024072001","600004092","fhd");
        ch("cctv8","2029793001","600001803","fhd");
        ch("cctvjilu","2024078601","600004078","fhd");
        ch("cctv10","2024078701","600001805","fhd");
        ch("cctv11","2027248701","600001806","fhd");
        ch("cctv12","2027248801","600001807","fhd");
        ch("cctv13","2029797201","600001811","fhd");
        ch("cctvchild","2027248901","600001809","fhd");
        ch("cctv15","2027249001","600001815","fhd");
        ch("cctv16","2027249101","600098637","fhd");
        ch("cctv17","2027249401","600001810","fhd");
        ch("cctv4k","2029810301","600002264","fhd");
        ch("cctv8k","2026774101","600156816","fhd");
        ch("cgtn","2024181701","600014550","fhd");
        ch("cgtnfr","2024181801","600084704","fhd");
        ch("cgtnru","2024181901","600084758","fhd");
        ch("cgtnar","2024182001","600084782","fhd");
        ch("cgtnes","2024182101","600084744","fhd");
        ch("cgtndoc","2024182301","600084781","fhd");

        // 卫视：cnlid/livepid 这一对必须严格匹配（实测错配任一个都返回
        // iretcode=400），所以只能逐台登记。全表 26 路来自 2026-12-13 官方
        // iOS 端「卫视」矩阵逐台播放的 liveinfo 响应，并逐台实测取流：
        // 全部 1920×1080 / H.264 High / 明文 HLS（无 EXT-X-KEY），双线路。
        ch("ahws","2024171401","600002532","fhd");
        ch("bjws","2024052701","600002309","fhd");
        ch("btws","2025990501","600193252","fhd");
        ch("cqws","2024061101","600002531","fhd");
        ch("dfws","2024054501","600002483","fhd");
        ch("dnws","2024061501","600002484","fhd");
        ch("gdws","2024060901","600002485","fhd");
        ch("gxws","2024060701","600002509","fhd");
        ch("gzws","2024061601","600002490","fhd");
        ch("hainanws","2024055601","600002506","fhd");
        ch("hbws","2024171501","600002493","fhd");
        ch("henanws","2029797301","600002525","fhd");
        ch("hubeiws","2024171201","600002508","fhd");
        ch("hunanws","2024054801","600002475","fhd");
        ch("jlws","2029360401","600213139","fhd");
        ch("jsws","2024171101","600002521","fhd");
        ch("jxws","2024061701","600002503","fhd");
        ch("lnws","2024171301","600002505","fhd");
        ch("sdws","2029787901","600002513","fhd");
        ch("sxws","2029797001","600002498","fhd");
        ch("szws","2024061301","600002481","fhd");
        ch("scws","2024061401","600002516","fhd");
        ch("tjws","2019927001","600152137","fhd");
        ch("xjws","2050898601","600152138","fhd");
        ch("ynws","2051121301","600190402","fhd");
        ch("zjws","2024054701","600002520","fhd");
    }
    private static void ch(String k, String a, String b, String c) { CH.put(k, new String[]{a,b,c}); }

    public static boolean supported(String channel) { return CH.containsKey(channel); }

    // playurl 缓存：切台/重进时直接命中，省掉每次同步请求 bkliveinfo 的 1~3 秒握手。
    // BK 的 playurl 是长期有效的 m3u8 地址（真正滚动的是里面的分片），故可安全缓存。
    private static final Map<String, Long> URL_CACHE_TS = new HashMap<String, Long>();
    private static final Map<String, List<String>> URL_CACHE = new HashMap<String, List<String>>();
    private static final long URL_TTL = 25 * 60 * 1000L; // 25 分钟

    /** 返回明文 m3u8 URL 列表（第一个优先），带内存缓存 */
    public static List<String> playurls(String channel) throws Exception {
        Long ts = URL_CACHE_TS.get(channel);
        List<String> cached = URL_CACHE.get(channel);
        if (ts != null && cached != null && !cached.isEmpty()
                && System.currentTimeMillis() - ts < URL_TTL) {
            Diag.log("bkliveinfo 命中缓存 " + channel + " (" + cached.size() + " 条)");
            return cached;
        }
        String[] p = CH.get(channel);
        if (p == null) throw new Exception("channel not supported by BK: " + channel);
        long t0 = System.currentTimeMillis();
        List<String> urls = playurls(p[0], p[1], p[2]);
        Diag.log("bkliveinfo " + channel + " 取流 " + (System.currentTimeMillis() - t0) + "ms，"
                + urls.size() + " 条线路，首选 " + hostOf(urls.get(0)));
        synchronized (URL_CACHE) {
            URL_CACHE.put(channel, urls);
            URL_CACHE_TS.put(channel, System.currentTimeMillis());
        }
        return urls;
    }

    private static final java.util.concurrent.atomic.AtomicInteger ROT =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * 轮转后的 URL 列表。
     * 之前只取 urls.get(0)：万一那台 CDN 边缘在用户网络上不可达（或只解析出坏掉的 IPv6），
     * 就会永远卡在同一个地址上死循环。轮转可以让每次重试换一条线路。
     */
    public static List<String> playurlsRotated(String channel) throws Exception {
        List<String> l = playurls(channel);
        int n = l.size();
        if (n <= 1) return l;
        int r = Math.abs(ROT.getAndIncrement() % n);
        List<String> out = new ArrayList<String>(n);
        for (int i = 0; i < n; i++) out.add(l.get((i + r) % n));
        return out;
    }

    static String hostOf(String url) {
        if (url == null) return "?";
        try { return new java.net.URL(url).getHost(); } catch (Exception e) { return "?"; }
    }

    /** 强制失效缓存（分片拉取连续失败时调用，换取新的 playurl） */
    public static void invalidate(String channel) {
        synchronized (URL_CACHE) {
            URL_CACHE.remove(channel);
            URL_CACHE_TS.remove(channel);
        }
    }

    public static List<String> playurls(String cnlid, String livepid, String defn) throws Exception {
        Map<String,String> ck = ckey(cnlid);
        StringBuilder q = new StringBuilder();
        kv(q,"atime","120");
        kv(q,"livepid",livepid);
        kv(q,"cnlid",cnlid);
        kv(q,"appVer",CK_APPVER);
        kv(q,"app_version","300090");
        kv(q,"caplv","1");
        kv(q,"cmd","2");
        kv(q,"defn",defn);
        kv(q,"device","iPhone");
        kv(q,"encryptVer","4.2");
        kv(q,"getpreviewinfo","0");
        kv(q,"hevclv","0");
        kv(q,"lang","zh-Hans_CN");
        kv(q,"livequeue","0");
        kv(q,"logintype","1");
        kv(q,"nettype","1");
        kv(q,"newnettype","1");
        kv(q,"newplatform",String.valueOf(CK_PLATFORM));
        kv(q,"platform",String.valueOf(CK_PLATFORM));
        kv(q,"sdtfrom","v3021");
        kv(q,"spacode","23");
        kv(q,"spaudio","1");
        kv(q,"spdemuxer","6");
        kv(q,"spdrm","2");
        kv(q,"spdynamicrange","1");
        kv(q,"spflv","1");
        kv(q,"spflvaudio","1");
        kv(q,"sphdrfps","60");
        kv(q,"sphttps","1");
        kv(q,"spvcode",BK_H264);
        kv(q,"spvideo","4");
        kv(q,"stream","1");
        kv(q,"system","1");
        kv(q,"sysver","ios18.2.1");
        kv(q,"uhd_flag","0");
        kv(q,"cKey",ck.get("cKey"));
        kv(q,"guid",ck.get("guid"));
        kv(q,"fntick",ck.get("ts"));
        kv(q,"flowid",ck.get("flowId"));
        kv(q,"playbacktime","0");
        String url = "https://bkliveinfo.ysp.cctv.cn/?" + q;
        Map<String,String> h = new LinkedHashMap<String,String>();
        h.put("User-Agent","qqlive");
        h.put("Accept","application/json");
        // V10.19：取票必须在 4s 内有结论。正确节点实测 170~280ms；
        // 错节点要么秒回 hello/400，要么根本不该等满 8s。换台延迟主要来自这里。
        String body = Cctv.httpGet(url, h, 4000);
        org.json.JSONObject p = new org.json.JSONObject(body);
        int iret = p.optInt("iretcode", -1);
        if (iret != 0) {
            throw new Exception("iretcode=" + iret + " " + p.optString("errinfo")
                    + " " + p.optString("tip_msg"));
        }
        List<String> urls = new ArrayList<String>();
        String pu = p.optString("playurl", null);
        if (pu != null && pu.length() > 0) urls.add(pu);
        addBackUrls(urls, p.opt("backurl_list"));
        addBackUrls(urls, p.opt("backurlList"));
        addBackUrls(urls, p.opt("backurl"));
        List<String> out = new ArrayList<String>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (String u : urls) {
            if (u == null || u.length() == 0 || u.indexOf(".cctv.") < 0) continue;
            if (seen.add(u)) out.add(u);
        }
        // 优先 bklive- 域名
        java.util.Collections.sort(out, new java.util.Comparator<String>() {
            public int compare(String a, String b) {
                int ra = a.contains("bklive-") ? 0 : 1;
                int rb = b.contains("bklive-") ? 0 : 1;
                if (ra != rb) return ra - rb;
                return a.compareTo(b);
            }
        });
        if (out.isEmpty()) throw new Exception("no playurl");
        return out;
    }

    private static void addBackUrls(List<String> out, Object v) {
        if (v instanceof org.json.JSONArray) {
            org.json.JSONArray a = (org.json.JSONArray) v;
            for (int i = 0; i < a.length(); i++) {
                Object it = a.opt(i);
                if (it instanceof String) out.add((String) it);
                else if (it instanceof org.json.JSONObject) {
                    org.json.JSONObject o = (org.json.JSONObject) it;
                    String u = o.optString("url", o.optString("playurl", ""));
                    if (u.length() > 0) out.add(u);
                }
            }
        } else if (v instanceof String) {
            for (String s : ((String) v).split("[;,]")) if (s.trim().length() > 0) out.add(s.trim());
        }
    }

    private static void kv(StringBuilder q, String k, String v) throws Exception {
        if (q.length() > 0) q.append('&');
        q.append(URLEncoder.encode(k, "UTF-8")).append('=').append(URLEncoder.encode(v, "UTF-8"));
    }

    /** 拉明文 m3u8，返回绝对 URL 的分片列表 */
    public static List<String> segments(String playlistUrl) throws Exception {
        Map<String,String> h = new LinkedHashMap<String,String>();
        h.put("User-Agent","qqlive");
        h.put("Referer","https://live.cctv.cn/");
        h.put("Accept","application/vnd.apple.mpegurl,application/json,*/*");
        String text = Cctv.httpGet(playlistUrl, h, 12000);
        List<String> segs = new ArrayList<String>();
        String base = playlistUrl;
        for (String ln : text.split("\\r?\\n")) {
            ln = ln.trim();
            if (ln.length() == 0 || ln.startsWith("#")) continue;
            segs.add(Cctv.absolutize(base, ln));
        }
        return segs;
    }

    private static Map<String,String> ckey(String channelId) throws Exception {
        long ts = System.currentTimeMillis() / 1000L;
        String guid = randomHex(16);
        String guard = ckGuard(ts, guid);
        String uid = randomHex(4).toUpperCase();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(hex("0000004200000004000004d2"));
        body.write(u32be(CK_PLATFORM));
        body.write(u32be(0));
        body.write(u32be(ts));
        lp(body, "dcgh");
        lp(body, "_zj1A5Gh6QYcxWjIUGos2w==");
        lp(body, CK_APPVER);
        lp(body, channelId);
        lp(body, guid);
        body.write(u32be(1));
        body.write(u32be(1));
        lp(body, uid);
        lp(body, "nil");
        lp(body, "57eab0c4-2c58-44c6-8ae9-dd2757525dc5");
        lp(body, "nil");
        lp(body, "v0.1.000");
        lp(body, "com.cctv.yangshipin.app.iphone");
        lp(body, String.valueOf(CK_PLATFORM));
        lp(body, "ex_json_bus");
        lp(body, "ex_json_vs");
        lp(body, guard);
        byte[] bodyArr = body.toByteArray();
        // pkt = 2-byte BE length + body; 第18-21字节写校验和
        byte[] pkt = new byte[2 + bodyArr.length];
        pkt[0] = (byte)(bodyArr.length >> 8); pkt[1] = (byte)bodyArr.length;
        System.arraycopy(bodyArr, 0, pkt, 2, bodyArr.length);
        long ckBody = cksum(pkt);
        pkt[18] = (byte)(ckBody >> 24); pkt[19] = (byte)(ckBody >> 16);
        pkt[20] = (byte)(ckBody >> 8);  pkt[21] = (byte)ckBody;
        byte[] enc = teaPkt(pkt, CK_TEA);
        byte[] ckTail = u32be(cksum(pkt));
        byte[] all = new byte[enc.length + ckTail.length];
        System.arraycopy(enc, 0, all, 0, enc.length);
        System.arraycopy(ckTail, 0, all, enc.length, ckTail.length);
        for (int i = 0; i < all.length; i++) all[i] ^= CK_XOR[i & 15];
        String b64 = base64(all).replace('+','_').replace('/','-').replace("=", "");
        String flowId = UUID.randomUUID().toString().toUpperCase() + "_" + CK_PLATFORM;
        Map<String,String> r = new LinkedHashMap<String,String>();
        r.put("cKey", "--01" + b64);
        r.put("guid", guid);
        r.put("ts", String.valueOf(ts));
        r.put("flowId", flowId);
        return r;
    }

    private static String ckGuard(long ts, String guid) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(u32be(ts));
        lp(body, tail(guid));
        lp(body, tail("null"));
        lp(body, tail("null"));
        lp(body, "-1");
        byte[] bodyArr = body.toByteArray();
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        lp(plain, bodyArr);
        byte[] pArr = plain.toByteArray();
        byte[] enc = teaPkt(pArr, CK_GTEA);
        byte[] ck = u32be(cksum(pArr));
        byte[] all = new byte[enc.length + ck.length];
        System.arraycopy(enc, 0, all, 0, enc.length);
        System.arraycopy(ck, 0, all, enc.length, ck.length);
        for (int i = 0; i < all.length; i++) all[i] ^= CK_GXOR[i & 7];
        return hexUpper(all);
    }

    private static String tail(String v) {
        return v.length() >= 5 ? v.substring(v.length() - 5) : v;
    }

    private static void lp(ByteArrayOutputStream o, String s) throws Exception {
        byte[] d = s.getBytes("UTF-8");
        o.write(d.length >> 8); o.write(d.length & 255);
        o.write(d, 0, d.length);
    }
    private static void lp(ByteArrayOutputStream o, byte[] d) {
        o.write(d.length >> 8); o.write(d.length & 255);
        o.write(d, 0, d.length);
    }

    private static byte[] teaPkt(byte[] data, byte[] key) {
        int pad = (8 - (data.length + 10) % 8) % 8;
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        byte[] first = new byte[1];
        RND.nextBytes(first);
        plain.write((first[0] & 0xF8) | pad);
        byte[] r = new byte[pad + 2];
        RND.nextBytes(r);
        plain.write(r, 0, r.length);
        plain.write(data, 0, data.length);
        plain.write(new byte[7], 0, 7);
        byte[] p = plain.toByteArray();
        byte[] out = new byte[0];
        byte[] pp = new byte[8], pc = new byte[8];
        for (int off = 0; off < p.length; off += 8) {
            byte[] mixed = new byte[8];
            for (int i = 0; i < 8; i++) mixed[i] = (byte)(p[off+i] ^ pc[i]);
            byte[] enc = teaBlk(mixed, key);
            byte[] cipher = new byte[8];
            for (int i = 0; i < 8; i++) cipher[i] = (byte)(enc[i] ^ pp[i]);
            byte[] next = new byte[out.length + 8];
            System.arraycopy(out, 0, next, 0, out.length);
            System.arraycopy(cipher, 0, next, out.length, 8);
            out = next;
            pp = mixed; pc = cipher;
        }
        return out;
    }

    /** TEA 加密 8 字节块（大端），16 轮 */
    private static byte[] teaBlk(byte[] blk, byte[] key) {
        long y = u32beVal(blk, 0), z = u32beVal(blk, 4);
        long[] k = new long[4];
        for (int i = 0; i < 4; i++) k[i] = u32beVal(key, i * 4);
        long s = 0;
        for (int i = 0; i < 16; i++) {
            s = u32(s + 0x9E3779B9L);
            y = u32(y + u32(u32(u32(z << 4) + k[0]) ^ u32(z + s) ^ u32((z >>> 5) + k[1])));
            z = u32(z + u32(u32(u32(y << 4) + k[2]) ^ u32(y + s) ^ u32((y >>> 5) + k[3])));
        }
        byte[] o = new byte[8];
        putU32be(o, 0, y); putU32be(o, 4, z);
        return o;
    }

    private static long cksum(byte[] b) {
        long v = 0;
        for (byte x : b) v = (131 * v + (x & 255)) & 0x7FFFFFFF;
        return v;
    }

    private static long u32(long v) { return v & 0xFFFFFFFFL; }
    private static long u32beVal(byte[] b, int o) {
        return ((b[o] & 255L) << 24) | ((b[o+1] & 255L) << 16) | ((b[o+2] & 255L) << 8) | (b[o+3] & 255L);
    }
    private static byte[] u32be(long v) {
        return new byte[]{(byte)(v>>24),(byte)(v>>16),(byte)(v>>8),(byte)v};
    }
    private static void putU32be(byte[] b, int o, long v) {
        b[o]=(byte)(v>>24); b[o+1]=(byte)(v>>16); b[o+2]=(byte)(v>>8); b[o+3]=(byte)v;
    }
    private static String randomHex(int n) {
        byte[] b = new byte[n]; RND.nextBytes(b); return hex(b);
    }
    private static byte[] hex(String s) {
        int n = s.length()/2; byte[] b = new byte[n];
        for (int i=0;i<n;i++) b[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);
        return b;
    }
    private static String hex(byte[] b) { return hexLower(b); }
    private static String hexLower(byte[] b) {
        char[] H="0123456789abcdef".toCharArray(); char[] c=new char[b.length*2];
        for(int i=0;i<b.length;i++){int v=b[i]&255;c[i*2]=H[v>>>4];c[i*2+1]=H[v&15];}
        return new String(c);
    }
    private static String hexUpper(byte[] b) { return hexLower(b).toUpperCase(); }
    private static byte[] bytes(int... xs) { byte[] b=new byte[xs.length]; for(int i=0;i<xs.length;i++)b[i]=(byte)xs[i]; return b; }
    private static String base64(byte[] b) {
        StringBuilder sb = new StringBuilder((b.length + 2) / 3 * 4);
        int i = 0;
        while (i + 3 <= b.length) {
            int v = ((b[i] & 255) << 16) | ((b[i+1] & 255) << 8) | (b[i+2] & 255);
            sb.append(B64[(v >>> 18) & 63]).append(B64[(v >>> 12) & 63])
              .append(B64[(v >>> 6) & 63]).append(B64[v & 63]);
            i += 3;
        }
        int rem = b.length - i;
        if (rem == 1) {
            int v = (b[i] & 255) << 16;
            sb.append(B64[(v >>> 18) & 63]).append(B64[(v >>> 12) & 63]).append("==");
        } else if (rem == 2) {
            int v = ((b[i] & 255) << 16) | ((b[i+1] & 255) << 8);
            sb.append(B64[(v >>> 18) & 63]).append(B64[(v >>> 12) & 63])
              .append(B64[(v >>> 6) & 63]).append('=');
        }
        return sb.toString();
    }
}
