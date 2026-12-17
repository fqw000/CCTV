package com.cctv.live;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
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
        long lastOk;   // V10.13：最近一次成功时刻，用于持久化淘汰
    }

    private static final Map<String, List<String>> IP_LIST = new HashMap<String, List<String>>();
    /** V10.22：DNS 结果按 host 缓存，TTL 用 HTTPDNS 下发的值（缺省 5 分钟）。 */
    private static final Map<String, Long> DNS_EXPIRE = new HashMap<String, Long>();
    private static final long DNS_TTL_FALLBACK = 5 * 60 * 1000L;

    /* ---- V10.25：官方调度池 s.yangshipin.cn ----
     * 实证（2026-12-14）：原版播放时解析的是 s.yangshipin.cn，而不是我们用的
     * bkhlsliveali/hlsliveali/live-dtocnc 三家 CDN 域名。s.yangshipin.cn 通过
     * HTTPDNS 返回一组覆盖全国运营商的健康边缘节点（16 A + 6 AAAA），且用这些
     * IP + CDN 域名的 Host 头请求同一张票的同一路径，5/8 返回 200；而三家 CDN
     * 域名自身的 HTTPDNS/LocalDNS 恰好给出被 403 的 221.204.10.x 那一批。
     * 这就是「原版能播、我们不能」的真正原因 —— 节点池来源不同，不是票/鉴权。
     * 调度池对所有 ysp CDN 域名通用（vkey 是路径级、Host 仍用原 CDN 域名）。
     */
    private static final String SCHED_HOST = "s.yangshipin.cn";
    private static List<String> SCHED_POOL;
    private static long SCHED_EXPIRE = 0L;

    /** 官方调度池节点（带 TTL 缓存）；失败时退回上一次缓存，不返回空导致首屏卡住。 */
    private static String[] schedPool() {
        long now = System.currentTimeMillis();
        List<String> cached = SCHED_POOL;
        if (cached != null && !cached.isEmpty() && SCHED_EXPIRE > now) {
            return cached.toArray(new String[0]);
        }
        HttpDns.Result r = HttpDns.lookup(SCHED_HOST);
        if (r == null || r.ips.isEmpty()) {
            return cached == null ? new String[0] : cached.toArray(new String[0]);
        }
        synchronized (Http.class) {
            SCHED_POOL = new ArrayList<String>(r.ips);
            SCHED_EXPIRE = now + Math.min(r.ttlMs, 120000L);
        }
        Diag.log("官方调度池 " + SCHED_HOST + " → " + r.ips.size() + " 节点");
        return SCHED_POOL.toArray(new String[0]);
    }
    /**
     * V10.19：IP 健康度必须按「域名 + IP」记录。旧版只按 IP 记，
     * 结果某个 IP 在播放 CDN 上成功过，就被当成 bkliveinfo 取票域名的好节点，
     * 取票请求打到它身上只会回 "hello" 或 400 bad request。
     */
    private static final Map<String, IpStat> IP_STAT = new HashMap<String, IpStat>();
    private static String statKey(String host, String ip) { return host + "|" + ip; }

    /* ---- V10.13：学习结果持久化 + 公共 DNS 补充候选 ---- */
    private static SharedPreferences ipStore;
    /** 学到且近期成功过的 IP 保留多久（7 天后淘汰，避免僵尸 IP 越积越多）。 */
    private static final long LEARN_TTL = 7L * 24 * 3600 * 1000;
    /** 公共 DNS 服务器（UDP 53 直接查 A 记录，绕开运营商 LocalDNS 的坏节点调度）。 */
    private static final String[] PUBLIC_DNS = {"223.5.5.5", "114.114.114.114", "119.29.29.29"};

    /** 由 MainActivity.onCreate 调用，恢复上次学到的成功 IP。 */
    static void init(Context c) {
        if (ipStore != null) return;
        try {
            ipStore = c.getApplicationContext().getSharedPreferences("cctv_ips", Context.MODE_PRIVATE);
            String blob = ipStore.getString("good", "");
            long now = System.currentTimeMillis();
            // 格式：ip,ok,lastOk;ip,ok,lastOk;...
            String[] parts = blob.split(";");
            for (String part : parts) {
                if (part.length() == 0) continue;
                String[] f = part.split(",");
                if (f.length != 3) continue;
                // V10.19：落盘格式改为 host|ip,ok,lastOk；旧的纯 IP 记录直接忽略，
                // 避免把播放 CDN 上成功过的 IP 误当成取票域名的好节点。
                int bar = f[0].indexOf('|');
                if (bar <= 0) continue;
                try {
                    long t = Long.parseLong(f[2]);
                    if (now - t > LEARN_TTL) continue;   // 过期，丢弃
                    IpStat s = new IpStat();
                    s.ok = Integer.parseInt(f[1]);
                    s.lastOk = t;
                    IP_STAT.put(statKey(f[0].substring(0, bar), f[0].substring(bar + 1)), s);
                } catch (Throwable ignore) {}
            }
            if (parts.length > 0) Diag.log("恢复已学 IP " + IP_STAT.size() + " 个");
        } catch (Throwable ignore) {}
    }

    /** 把当前成功过的 IP 写回本地（节流：仅在成功时调用，数据量很小）。 */
    private static void saveLearned() {
        if (ipStore == null) return;
        try {
            StringBuilder sb = new StringBuilder(256);
            long now = System.currentTimeMillis();
            synchronized (Http.class) {
                for (Map.Entry<String, IpStat> e : IP_STAT.entrySet()) {
                    IpStat s = e.getValue();
                    if (s.ok <= 0 || s.lastOk <= 0 || now - s.lastOk > LEARN_TTL) continue;
                    if (sb.length() > 0) sb.append(';');
                    sb.append(e.getKey()).append(',').append(s.ok).append(',').append(s.lastOk);
                }
            }
            ipStore.edit().putString("good", sb.toString()).apply();
        } catch (Throwable ignore) {}
    }

    /**
     * V10.13：不再硬编码白名单（静态 IP 会过期，V10.10 已清空）。
     * 改为运行时学习：markGood 成功的 IP 记入 IP_STAT，这里把它们取出来作为
     * "已知可用"候选，与 DNS 结果交错排列。跨重启由 SharedPreferences 恢复。
     */
    private static String[] learnedGoodIps(String host) {
        List<String> good = new ArrayList<String>();
        long now = System.currentTimeMillis();
        String prefix = host + "|";
        synchronized (Http.class) {
            for (Map.Entry<String, IpStat> e : IP_STAT.entrySet()) {
                if (!e.getKey().startsWith(prefix)) continue;  // V10.19：绝不跨域名借用
                IpStat s = e.getValue();
                if (s.ok > 0 && s.badUntil <= now && now - s.lastOk <= LEARN_TTL) {
                    good.add(e.getKey().substring(prefix.length()));
                }
            }
        }
        return good.toArray(new String[0]);
    }

    /** 只有央视的 CDN 域族才套用上面的白名单，别把 api.cntv.cn 也带进去 */
    private static boolean isYspCdn(String host) {
        return host != null && (host.endsWith(".ysp.cctv.cn") || host.endsWith("ysp.cctv.cn"));
    }

    private static synchronized IpStat stat(String host, String ip) {
        String key = statKey(host, ip);
        IpStat s = IP_STAT.get(key);
        if (s == null) { s = new IpStat(); IP_STAT.put(key, s); }
        return s;
    }

    static void markBad(String host, String ip) {
        if (host == null || ip == null) return;
        synchronized (Http.class) {
            IpStat s = stat(host, ip);
            s.bad++;
            // 第一次就给 45s 冷却，连续失败的累加，最多 5 分钟
            long cd = Math.min(45000L * s.bad, 300000L);
            s.badUntil = System.currentTimeMillis() + cd;
        }
    }

    static void markGood(String host, String ip) {
        if (host == null || ip == null) return;
        boolean news = false;
        synchronized (Http.class) {
            IpStat s = stat(host, ip);
            if (s.ok == 0) news = true;   // 第一次成功 -> 值得落盘
            s.ok++;
            s.bad = 0;
            s.badUntil = 0;
            s.lastOk = System.currentTimeMillis();
        }
        if (news) saveLearned();
    }

    /**
     * 用 UDP 直接向公共 DNS 查 A 记录，绕开运营商 LocalDNS。
     * 运营商 DNS 常把整个域名调度到同一套被拒的边缘节点（如 124.163.197.x 全 403），
     * 公共 DNS 给出的是另一组节点（实测 198.0.15.x），能显著扩大可试的候选池。
     * 只查 IPv4 A 记录，2 秒超时；失败就返回空，绝不影响主链路。
     */
    private static void queryPublicDns(String host, List<String> out) {
        byte[] q = buildDnsQuery(host);
        if (q == null) return;
        for (String server : PUBLIC_DNS) {
            DatagramSocket sock = null;
            try {
                sock = new DatagramSocket();
                sock.setSoTimeout(1200);
                InetAddress srv = InetAddress.getByName(server);
                sock.send(new DatagramPacket(q, q.length, srv, 53));
                byte[] buf = new byte[2048];
                DatagramPacket resp = new DatagramPacket(buf, buf.length);
                sock.receive(resp);
                List<String> got = parseDnsA(resp.getData(), resp.getLength());
                for (String ip : got) if (!out.contains(ip)) out.add(ip);
                if (!got.isEmpty()) break;   // 拿到一组就够了
            } catch (Throwable ignore) {
            } finally {
                if (sock != null) try { sock.close(); } catch (Throwable ignore) {}
            }
        }
    }

    /** 构造标准 DNS A 查询包（随机事务 ID）。 */
    private static byte[] buildDnsQuery(String host) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            int id = (int) (Math.random() * 65535);
            b.write((id >> 8) & 0xFF); b.write(id & 0xFF);       // ID
            b.write(0x01); b.write(0x00);                        // flags: RD
            b.write(0x00); b.write(0x01);                        // QDCOUNT=1
            b.write(0); b.write(0); b.write(0); b.write(0);      // AN/NS/AR = 0
            String[] labels = host.split("\\.");
            for (String lab : labels) {
                byte[] lb = lab.getBytes("US-ASCII");
                b.write(lb.length & 0xFF);
                b.write(lb, 0, lb.length);
            }
            b.write(0);                                          // 结束
            b.write(0x00); b.write(0x01);                        // QTYPE=A
            b.write(0x00); b.write(0x01);                        // QCLASS=IN
            return b.toByteArray();
        } catch (Throwable t) { return null; }
    }

    /** 从 DNS 响应里抽出 A 记录（跳过 question 与 answer 的 name 压缩）。 */
    private static List<String> parseDnsA(byte[] d, int len) {
        List<String> out = new ArrayList<String>();
        try {
            if (len < 12) return out;
            int qd = ((d[4] & 0xFF) << 8) | (d[5] & 0xFF);
            int an = ((d[6] & 0xFF) << 8) | (d[7] & 0xFF);
            int pos = 12;
            for (int i = 0; i < qd; i++) { pos = skipDnsName(d, len, pos); pos += 4; }
            for (int i = 0; i < an && pos + 10 <= len; i++) {
                pos = skipDnsName(d, len, pos);
                if (pos + 10 > len) break;
                int type = ((d[pos] & 0xFF) << 8) | (d[pos + 1] & 0xFF);
                int cls = ((d[pos + 2] & 0xFF) << 8) | (d[pos + 3] & 0xFF);
                int rdlen = ((d[pos + 8] & 0xFF) << 8) | (d[pos + 9] & 0xFF);
                pos += 10;
                if (type == 1 && cls == 1 && rdlen == 4 && pos + 4 <= len) {
                    String ip = (d[pos] & 0xFF) + "." + ((d[pos + 1]) & 0xFF) + "."
                            + ((d[pos + 2]) & 0xFF) + "." + ((d[pos + 3]) & 0xFF);
                    if (!out.contains(ip)) out.add(ip);
                }
                pos += rdlen;
            }
        } catch (Throwable ignore) {}
        return out;
    }

    private static int skipDnsName(byte[] d, int len, int pos) {
        while (pos < len) {
            int l = d[pos] & 0xFF;
            if (l == 0) return pos + 1;
            if ((l & 0xC0) == 0xC0) return pos + 2;   // 压缩指针
            pos += 1 + l;
        }
        return pos;
    }

    /**
     * 清空 DNS 缓存（403 时换一批边缘节点再试）。
     * V10.26：**不清** IP_STAT —— badUntil 冷却状态必须跨 clearDns() 保留，
     * 重建候选时由 sortCandidates() 直接排除冷却节点，避免同批坏节点被反复放回。
     */
    static void clearDns() {
        synchronized (Http.class) {
            IP_LIST.clear();
            DNS_EXPIRE.clear();
        }
    }

    /**
     * V10.22：启动时在后台预热常用域名，避免第一次点播时才做 HTTPDNS + 系统 DNS 串联。
     * 预热只填 DNS 缓存，不建立连接、不取票，因此对首屏只有收益没有副作用。
     */
    static void prewarm(String[] hosts) {
        // V10.25：先把官方调度池拉下来（s.yangshipin.cn），后面三套 CDN 域名的
        // candidates() 会直接复用它，避免每个域名各自触发一次 HTTPDNS。
        try {
            String[] s = schedPool();
            Diag.log("预热官方调度池 → " + s.length + " 节点");
        } catch (Throwable t) {
            Diag.log("预热官方调度池失败 " + t.getClass().getSimpleName());
        }
        if (hosts == null || hosts.length == 0) return;
        // 四个域名并行预热：串行时每个域名都要等 HTTPDNS + 系统 DNS 两段，
        // 真机冷启动会白耗 6~7s；并行后总等待约等于最慢的一个域名。
        Thread[] threads = new Thread[hosts.length];
        for (int i = 0; i < hosts.length; i++) {
            final String h = hosts[i];
            threads[i] = new Thread(new Runnable() {
                public void run() {
                    try {
                        List<String> c = candidates(h);
                        Diag.log("预热 DNS " + h + " → " + c.size() + " 个候选");
                    } catch (Throwable t) {
                        Diag.log("预热 DNS 失败 " + h + " " + t.getClass().getSimpleName());
                    }
                }
            }, "prewarm-" + h);
            threads[i].setDaemon(true);
            threads[i].start();
        }
        for (Thread th : threads) {
            try { th.join(2500); } catch (InterruptedException ignore) {}
        }
    }

    /** 域名 -> 候选 IP 列表（原版 HTTPDNS + 系统 DNS + 公共 DNS + 历史成功 IP），按健康度排序 */
    static List<String> candidates(String host) {
        if (host == null || host.length() == 0) return new ArrayList<String>();
        if (host.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) {
            List<String> one = new ArrayList<String>();
            one.add(host);
            return one;
        }
        final String h = host;
        long now = System.currentTimeMillis();
        List<String> base;
        synchronized (Http.class) {
            Long exp = DNS_EXPIRE.get(h);
            if (exp != null && exp > now) {
                base = IP_LIST.get(h);
                if (base != null) {
                    return sortCandidates(h, base, now);
                }
            }
        }

        List<String> v6 = new ArrayList<String>();
        List<String> httpV4 = new ArrayList<String>();
        long ttlMs = DNS_TTL_FALLBACK;
        if (isYspCdn(h)) {
            HttpDns.Result hr = HttpDns.lookup(h);
            if (hr != null && !hr.ips.isEmpty()) {
                ttlMs = hr.ttlMs;
                for (String ip : hr.ips) {
                    if (ip.indexOf(':') >= 0) v6.add(ip); else httpV4.add(ip);
                }
                Diag.log("HTTPDNS " + h + " → A " + httpV4.size()
                        + " / AAAA " + v6.size() + "，TTL " + (ttlMs / 1000) + "s");
            }
        }

        final List<String> got = new ArrayList<String>();
        final boolean[] done = new boolean[1];
        Thread t = new Thread(new Runnable() {
            public void run() {
                // 系统 DNS（运营商 LocalDNS），只收 A；AAAA 统一走 HTTPDNS，避免老电视的
                // resolver 先吐不可路由的 AAAA 把连接超时吃光。
                try {
                    InetAddress[] arr = InetAddress.getAllByName(h);
                    for (InetAddress a : arr) {
                        if (a instanceof Inet4Address) {
                            String ip = a.getHostAddress();
                            if (!got.contains(ip)) got.add(ip);
                        }
                    }
                } catch (Exception ignore) {
                }
                if (isYspCdn(h)) queryPublicDns(h, got);
                synchronized (done) { done[0] = true; done.notifyAll(); }
            }
        }, "dns-" + h);
        t.setDaemon(true);
        t.start();
        synchronized (done) {
            if (!done[0]) {
                try { done.wait(v6.isEmpty() && httpV4.isEmpty() ? 4000 : 1500); }
                catch (InterruptedException ignore) {}
            }
        }
        if (got.isEmpty() && v6.isEmpty() && httpV4.isEmpty()) Diag.log("DNS 失败/超时 " + h);

        String[] learned = isYspCdn(h) ? learnedGoodIps(h) : new String[0];
        // V10.25：官方调度池节点优先。原版用 s.yangshipin.cn 的节点 + CDN 域名 Host
        // 请求同一张票，实测 5/8 成功；而 CDN 域名自身 HTTPDNS 给的 bkhlsliveali
        // 8 个节点全在 403 集合里。所以播 CDN 时把调度池插到最前，显著减少换节点次数。
        String[] sched = isYspCdn(h) ? schedPool() : new String[0];
        List<String> all = new ArrayList<String>();
        // 原版优先 AAAA：调度池 AAAA 排最前，其次 CDN 自身 HTTPDNS AAAA。
        // get0 里限制 AAAA 尝试 2 次、每次 1.2s，不通立刻回 IPv4。
        Set<String> seen = new HashSet<String>();
        for (String ip : sched) if (ip.indexOf(':') >= 0 && seen.add(ip)) all.add(ip);
        for (String ip : v6) if (seen.add(ip)) all.add(ip);
        if (isYspCdn(h)) {
            // 调度池 A → 历史成功 IP → HTTPDNS A → 系统/公共 DNS A，交错排列。
            // 调度池是当前时段官方在用的健康节点，优先级最高；其余作为补充。
            List<String> schedV4 = new ArrayList<String>();
            for (String ip : sched) if (ip.indexOf(':') < 0) schedV4.add(ip);
            int a = 0, b = 0, c = 0, d = 0;
            while (a < schedV4.size() || b < learned.length
                    || c < httpV4.size() || d < got.size()) {
                if (a < schedV4.size()) {
                    String ip = schedV4.get(a++);
                    if (seen.add(ip)) all.add(ip);
                }
                if (b < learned.length) {
                    String ip = learned[b++];
                    if (seen.add(ip)) all.add(ip);
                }
                if (c < httpV4.size()) {
                    String ip = httpV4.get(c++);
                    if (seen.add(ip)) all.add(ip);
                }
                if (d < got.size()) {
                    String ip = got.get(d++);
                    if (seen.add(ip)) all.add(ip);
                }
            }
        } else {
            for (String ip : got) if (seen.add(ip)) all.add(ip);
        }
        now = System.currentTimeMillis();
        synchronized (Http.class) {
            IP_LIST.put(h, all);
            DNS_EXPIRE.put(h, now + ttlMs);
        }
        Diag.log("DNS " + h + " → " + all.size() + " 个候选节点"
                + (all.isEmpty() ? "" : "，首个 " + all.get(0)));
        return sortCandidates(h, all, now);
    }

    private static List<String> sortCandidates(String host, List<String> base, long now) {
        // V10.26：冷却中的节点直接排除，不再只是"排到最后"。
        // 现场证据：403 后 clearDns() 重建候选，冷却中的 118.80.40.x / 221.204.10.x
        // 又被放回并在 60 秒内反复重试。排除后才能真正换到调度池里的健康节点。
        List<String> sorted = new ArrayList<String>(base.size());
        for (String ip : base) {
            IpStat s = IP_STAT.get(statKey(host, ip));
            if (s != null && s.badUntil > now) continue;
            sorted.add(ip);
        }
        // 全部节点都在冷却时不能返回空列表（会被上层误判为 DNS 故障），
        // 此时解禁全部节点再试一轮；冷却本身会在 markBad 时重新计时。
        if (sorted.isEmpty() && !base.isEmpty()) {
            Diag.log("DNS " + host + " 候选全在冷却，暂解禁 " + base.size() + " 个");
            sorted.addAll(base);
        }
        Collections.sort(sorted, new Comparator<String>() {
            public int compare(String a, String b) {
                IpStat sa = IP_STAT.get(statKey(host, a)), sb = IP_STAT.get(statKey(host, b));
                boolean ba = sa != null && sa.badUntil > now;
                boolean bb = sb != null && sb.badUntil > now;
                if (ba != bb) return ba ? 1 : -1;             // 冷却中的排最后
                int oa = sa == null ? 0 : sa.ok, ob = sb == null ? 0 : sb.ok;
                if (oa != ob) return ob - oa;                 // 成功过越多的越靠前
                return 0;                                     // 其余保持 DNS 原序（AAAA 优先）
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
        return request("GET", urlStr, headers, null, timeoutMs);
    }

    /**
     * VOD-P3b：provider 脚本需要 POST（Upstash / Supabase / trybox serverFn）。
     * 与 get 共用同一套 HTTPDNS / IPv4 优先 / 跳节点逻辑，仅请求行与 body 不同；
     * GET 路径的字节输出与原先完全一致（method=GET、body=null 时不写 Content-Length）。
     */
    static byte[] request(String method, String urlStr, Map<String, String> headers,
                          byte[] body, int timeoutMs) throws Exception {
        final String m = (method == null || method.length() == 0) ? "GET" : method.toUpperCase(Locale.US);
        try {
            return get0(urlStr, headers, timeoutMs, m, body);
        } catch (HttpError e) {
            throw e;
        } catch (Exception e) {
            // 连接超时 / 握手失败 / 读到一半断 —— 都归为"HTTP 层面失败"，不冒充播放器断开
            String n = e.getClass().getSimpleName();
            String msg = e.getMessage();
            throw new HttpError(n + (msg == null ? "" : ": " + msg));
        }
    }

    private static byte[] get0(String urlStr, Map<String, String> headers, int timeoutMs,
                               String method, byte[] body) throws Exception {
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

            String reqText = buildRequest(host, path, headers, method, body);
            byte[] resp = null;
            String redirectTo = null;
            Exception lastErr = null;
            int tried = 0;
            int v6Tried = 0;
            final int MAX_V6_TRY = 2;

            for (int k = 0; k < ips.size() && tried < MAX_IP_TRY; k++) {
                String ip = ips.get(k);
                boolean isV6 = ip.indexOf(':') >= 0;
                if (isV6 && v6Tried >= MAX_V6_TRY) continue; //  IPv6 不通就别继续耗首屏
                if (isV6) v6Tried++;
                tried++;
                Socket sock = new Socket();
                try {
                    sock.setTcpNoDelay(true);
                    // 原版 HTTPDNS 拿到 AAAA 后优先连接；老电视上 IPv6 要么秒通，
                    // 要么路由不可达，所以只给 1.2s，失败立刻回 IPv4。
                    sock.connect(new InetSocketAddress(ip, port),
                            Math.min(timeoutMs, isV6 ? 1200 : 3000));
                    sock.setSoTimeout(timeoutMs);

                    if (tls) {
                        SSLSocketFactory f = Cctv.sslFactory();
                        SSLSocket ssl = (SSLSocket) f.createSocket(sock, host, port, true);
                        // SNI 用域名（createSocket(Socket,host,...) 会自动带上），证书我们不校验
                        Cctv.tuneSslSocket(ssl); // V10.10：显式 TLSv1.2，兼容新证书链
                        ssl.setSoTimeout(timeoutMs);
                        ssl.startHandshake();
                        sock = ssl;
                    }

                    OutputStream out = sock.getOutputStream();
                    out.write(reqText.getBytes("ISO-8859-1"));
                    if (body != null && body.length > 0) out.write(body);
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
                        markBad(host, ip);
                        HttpError err = new HttpError("HTTP " + code + " @" + host + " " + status
                                + " [" + brief + "]", code);
                        lastErr = err;
                        // 403/404/5xx 都可能是"这个边缘节点不行"，换 IP 继续；
                        // V10.19：取票域名被错误调度到 Bytedance NSS 边缘时会回 400 bad request，
                        // 这同样是"节点不对"而不是参数错，必须换 IP，不能一 400 就整条链路失败。
                        boolean retryable = code == 403 || code == 404 || code >= 500
                                || (isTicketHost(host) && code == 400);
                        if (retryable) {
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
                    // V10.19：取票域名若落到错误的边缘，HTTP 200 也可能只回一个 "hello"。
                    // 旧代码把它交给 JSONObject 直接抛异常，整次取票结束，剩下的正确 IP 根本没机会试。
                    if (isTicketHost(host) && !isJsonObject(resp)) {
                        String peek = peek(resp);
                        Diag.log("IP 非 JSON " + ip + " @" + host + " body=\"" + peek + "\" → 换节点");
                        markBad(host, ip);
                        lastErr = new HttpError("非 JSON 响应 @" + host + " body=" + peek);
                        continue;
                    }
                    markGood(host, ip);
                    break;
                } catch (HttpError e) {
                    throw e;
                } catch (Exception e) {
                    // 连不上 / TLS 握手失败 / 读一半断：都算这个 IP 不行
                    markBad(host, ip);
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

    /** BK 取票域名：错误边缘会回 "hello" / 400 bad request，必须逐 IP 过滤。 */
    private static boolean isTicketHost(String host) {
        return "bkliveinfo.ysp.cctv.cn".equals(host);
    }

    /** 只看第一个非空白字符，避免为判断响应类型把整包解码。 */
    private static boolean isJsonObject(byte[] b) {
        if (b == null) return false;
        for (int i = 0; i < b.length; i++) {
            byte c = b[i];
            if (c == ' ' || c == '\r' || c == '\n' || c == '\t') continue;
            return c == '{';
        }
        return false;
    }

    private static String peek(byte[] b) {
        if (b == null || b.length == 0) return "";
        int n = Math.min(b.length, 80);
        String s = new String(b, 0, n, java.nio.charset.Charset.forName("UTF-8"));
        return s.replaceAll("[\\r\\n\\t]+", " ").trim() + (b.length > n ? "…" : "");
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

    /** provider POST：在 GET 请求头上只改请求行并补 Content-Length。 */
    private static String buildRequest(String host, String path, Map<String, String> headers,
                                       String method, byte[] body) {
        if ("GET".equals(method) && body == null) return buildRequest(host, path, headers);
        StringBuilder req = new StringBuilder(256);
        req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(host).append("\r\n");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if ("Host".equalsIgnoreCase(e.getKey())) continue;
                req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        req.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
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
        // V10.34：读不满声明的 content-length = 响应被截断（连接中断/坏边缘节点）。
        // 原实现返回部分字节当作成功，EPG 3MB 文件在 46KB 处截断后 XmlPullParser 报
        // Unexpected EOF，但节点未被 markBad，3 次重试仍连同一坏节点、同样截断。
        // 抛异常后由 get0 的 catch 分支 markBad(host,ip) 并换节点重试，才能真正自愈。
        if (left > 0) {
            throw new IOException("响应截断: 期望 " + len + "B, 实得 " + (len - left) + "B");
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

    /* ==================== V10.50：频道测速轻量探测 ==================== */

    /** 探测分类：OK=可播 / GEO=地域限制(403) / TIMEOUT=超时 / DNS=解析失败 / CONNECT=连接失败。 */
    static final class Probe {
        static final int OK = 0, GEO = 1, TIMEOUT = 2, DNS = 3, CONNECT = 4;
        final int code;        // HTTP 状态码（0=网络层失败）
        final int kind;
        final long latencyMs;  // 从发起到拿到状态行的耗时
        final String detail;
        final String head;     // 2xx 时前若干字节预览，用于识别"软 404"HTML 错误页
        Probe(int code, int kind, long latencyMs, String detail, String head) {
            this.code = code; this.kind = kind; this.latencyMs = latencyMs;
            this.detail = detail; this.head = head == null ? "" : head;
        }
        boolean alive() { return code >= 200 && code < 300; }
    }

    private static long probeCost(long t0) { return System.currentTimeMillis() - t0; }

    /**
     * 频道测速专用轻量探测：复用 candidates() 的 HTTPDNS/IPv4 池与 TLS，
     * 但只发一个 GET、只读状态行与 2xx 的前 256 字节，拿到结果立刻断开，
     * 不下载整个 TS/m3u8 流 —— 单频道毫秒级，可高并发跑完整列表。
     * 判定模型来自 IPTVChecker 的 alive / geoblocked / dead 分类（轻便版）。
     */
    static Probe probe(String urlStr, Map<String, String> headers, int timeoutMs) {
        final long t0 = System.currentTimeMillis();
        String url = urlStr;
        try {
            for (int hop = 0; hop <= 3; hop++) {
                URL u = new URL(url);
                boolean tls = "https".equalsIgnoreCase(u.getProtocol());
                String host = u.getHost();
                int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
                String path = u.getFile();
                if (path == null || path.length() == 0) path = "/";
                if (path.charAt(0) == '?') path = "/" + path;

                List<String> ips = candidates(host);
                if (ips.isEmpty())
                    return new Probe(0, Probe.DNS, probeCost(t0), "DNS 解析超时: " + host, "");

                String reqText = buildRequest(host, path, headers);
                Exception lastErr = null;
                int tried = 0;
                boolean redirected = false;
                for (String ip : ips) {
                    if (tried >= 1) break;   // 测速求快：一个 IP 不通就跳下一线路
                    if (ip.indexOf(':') >= 0) continue;   // 测速只走 IPv4，最快
                    tried++;
                    Socket sock = new Socket();
                    try {
                        sock.setTcpNoDelay(true);
                        sock.connect(new InetSocketAddress(ip, port), Math.min(timeoutMs, 1500));
                        sock.setSoTimeout(timeoutMs);
                        if (tls) {
                            SSLSocketFactory f = Cctv.sslFactory();
                            SSLSocket ssl = (SSLSocket) f.createSocket(sock, host, port, true);
                            Cctv.tuneSslSocket(ssl);
                            ssl.setSoTimeout(timeoutMs);
                            ssl.startHandshake();
                            sock = ssl;
                        }
                        OutputStream out = sock.getOutputStream();
                        out.write(reqText.getBytes("ISO-8859-1"));
                        out.flush();

                        InputStream in = new BufferedInputStream(sock.getInputStream(), 4096);
                        String status = readLine(in);
                        if (status == null) throw new IOException("空响应");
                        int code = statusCode(status);

                        Map<String, String> rh = new HashMap<String, String>();
                        String line;
                        while ((line = readLine(in)) != null && line.length() > 0) {
                            int i = line.indexOf(':');
                            if (i > 0) rh.put(line.substring(0, i).trim().toLowerCase(Locale.US),
                                    line.substring(i + 1).trim());
                        }
                        if (code >= 300 && code < 400 && rh.get("location") != null) {
                            String next = Cctv.absolutize(url, rh.get("location"));
                            if (next != null && !next.equals(url)) { url = next; redirected = true; break; }
                        }

                        long lat = probeCost(t0);
                        // IPTVChecker：403/451/426/423 = 地域/鉴权限制
                        if (code == 403 || code == 451 || code == 426 || code == 423)
                            return new Probe(code, Probe.GEO, lat, "HTTP " + code + " (地域/鉴权)", "");
                        if (!aliveOf(code))
                            return new Probe(code, Probe.CONNECT, lat, "HTTP " + code, "");

                        // 2xx：读前 256 字节，识别返回 200 的 HTML 软错误页（m3u8 尤其常见）
                        String head = "";
                        try {
                            byte[] peek = new byte[256];
                            int n = in.read(peek);
                            if (n > 0) head = new String(peek, 0, n, "UTF-8");
                        } catch (Throwable ignore) {}
                        return new Probe(code, Probe.OK, lat, "HTTP " + code, head);
                    } catch (java.net.SocketTimeoutException te) {
                        markBad(host, ip);
                        lastErr = te;
                    } catch (Exception e) {
                        markBad(host, ip);
                        lastErr = e;
                    } finally {
                        try { sock.close(); } catch (Exception ignore) {}
                    }
                }
                if (redirected) continue;
                if (lastErr instanceof java.net.SocketTimeoutException)
                    return new Probe(0, Probe.TIMEOUT, probeCost(t0), "连接/读取超时", "");
                String detail = lastErr == null ? "连接失败"
                        : lastErr.getClass().getSimpleName()
                        + (lastErr.getMessage() == null ? "" : ": " + lastErr.getMessage());
                return new Probe(0, Probe.CONNECT, probeCost(t0), detail, "");
            }
            return new Probe(0, Probe.CONNECT, probeCost(t0), "重定向过多", "");
        } catch (Exception e) {
            return new Probe(0, Probe.CONNECT, probeCost(t0),
                    e.getClass().getSimpleName()
                            + (e.getMessage() == null ? "" : ": " + e.getMessage()), "");
        }
    }

    private static boolean aliveOf(int code) { return code >= 200 && code < 300; }
}
