package com.cctv.live;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 本地 HTTP 代理：把 CCTV H5E 直播流转成系统播放器可直接播放的连续明文 TS。
 *
 * 关键设计（修复"只有声音/首帧花屏"）：
 *   不再用 HLS m3u8 + 滚动分片（会让播放器反复解析、重建、反复解码分片开头花屏段）。
 *   改为 /live.ts 单一长连接：后台按 HTTP 请求线程循环拉取当前分片→纯Java解密→
 *   追加写入同一个响应流，播放器只连接一次、持续读取，像看电视直播一样，永不重建。
 *
 *  - GET /live.ts?ch=<channel>&br=<td|ud|hd|md>  -> 连续明文 TS 流（长连接）
 *  - GET /health                                  -> 健康检查
 *
 * 老系统只访问 http://127.0.0.1:<port>（明文本地回环），外网 HTTPS 在 App 内
 * 用兼容 TLS TrustManager 完成，绕开 mitv4a 证书/TLS/浏览器限制。
 */
public final class LiveProxy {
    private ServerSocket server;
    private ExecutorService pool;
    private volatile boolean running = false;
    private int port = 0;

    // 当前活跃的推流任务；切台时关闭旧的
    private volatile StreamTask activeStream;

    /**
     * BK 频道冷却表（频道 -> 解冻时刻）。
     *
     * ★ V10.5 修正了一条被实测推翻的旧结论。
     *
     * 旧实现假设「BK 的 403 是频道级、确定性的拒绝」，一旦遇到就永久拉黑该频道，
     * 本次进程内再也不走 BK。今天用同一台机器连测 6 次 cctv6：
     *     轮0 OK / 轮1 403(via=ens-cache5) / 轮2 403(via=ens-cache29) / 轮3,4,5 OK
     * 又隔一分钟重测 cctv13（此前两次 403）—— 直接 200，拿到 2.79MB 首片。
     * 403 时 8 种取法（UA/Referer/去 query/http）全部 403，且 100ms 内返回。
     *
     * 结论：403 是**边缘节点粒度**的抖动（阿里云把同一域名轮询到不同 ens-cacheN，
     * 个别节点不认这张票），既不是频道封禁，也不是请求头问题。重连一次换到别的
     * 节点就好了。所以这里改成「冷却 60 秒」，让频道能被重新尝试；403 当场重取
     * 流（约 200ms）比降到 720p 花屏的 VDN 线路划算得多。
     */
    private static final Map<String, Long> BK_COOL = new HashMap<String, Long>();
    /** V10.25：403 是节点级抖动，官方调度池打通后应更快回 BK。冷却 60s→20s。 */
    private static final long BK_COOL_MS = 20 * 1000L;

    private static boolean bkCooling(String channel) {
        synchronized (BK_COOL) {
            Long until = BK_COOL.get(channel);
            if (until == null) return false;
            if (System.currentTimeMillis() < until) return true;
            BK_COOL.remove(channel);
            return false;
        }
    }

    private static void bkCool(String channel) {
        synchronized (BK_COOL) {
            BK_COOL.put(channel, System.currentTimeMillis() + BK_COOL_MS);
        }
    }

    /* ===== V10.16：H5E 花屏 → 受控回切 BK（带退出机制，杜绝死循环） =====
     * H5E 只在 BK 失败后才启用，而 H5E 解密存在已知的 stride 花屏遗留。
     * 所以「正在播 H5E」本身就是花屏风险信号。这里在推片后台周期性尝试
     * 重新取 BK 明文票：成功则无缝切回 BK；失败则继续 H5E。
     *
     * 死循环防护（三层）：
     *  1. 每次失败后 bkCool(channel) 冷却 BK_COOL_MS=20s，期间不重试；
     *  2. 每个频道每次播放周期最多 BK_RECOVER_MAX 次回切尝试，用尽即停；
     *  3. 用户可显式选择「仅官网 H5E」(lineMode==1) 彻底关闭自动回切。
     * 换台 / 重连会创建新的 StreamTask，预算随之重置（那是用户主动行为）。
     * V10.25：配合官方调度池，缩短停留 H5E 花屏的时间 —— 冷却 60→20s，预算 2→4，
     * 首次回切延迟 6→3s。仍是受控回切，不会死循环。
     */
    private static final int BK_RECOVER_MAX = 4;
    private int bkRecoverTries = 0;         // 本推流任务内已尝试的回切次数
    private long nextBkRecoverAt = 0L;      // 下次允许回切的时刻（冷却/节流）
    private static volatile String bkRecoverNote = ""; // 给覆盖层展示的退出提示

    /* ===== V10.30：实际进入 H5E 播放时的一次性提示 =====
     * 提示只挂在 syncPlayInfo 这个线路标签唯一权威写入点上，避免取票/降级/回切
     * 多处重复触发。每次推流开始时重新武装；BK→H5E 或换台后再次进入 H5E
     * 都会提示一次，H5E 内循环拉流/重试不会重复弹。
     */
    private static final Object H5E_NOTICE_LOCK = new Object();
    private static volatile boolean h5eNoticeArmed = true;
    private static volatile Runnable h5eNotice = null;

    /** 由 Activity 注入 UI 线程回调；Activity 销毁时必须清空。 */
    static void setH5eNotice(Runnable r) { h5eNotice = r; }

    private static void armH5eNotice() {
        synchronized (H5E_NOTICE_LOCK) { h5eNoticeArmed = true; }
    }

    private static void notifyH5eOnce() {
        Runnable r;
        synchronized (H5E_NOTICE_LOCK) {
            if (!h5eNoticeArmed) return;
            h5eNoticeArmed = false;
            r = h5eNotice;
        }
        if (r != null) r.run();
    }

    /** 供覆盖层显示：BK 回切用尽时的常驻提示（仅在官网线路时有意义）。 */
    static String recoverNote() { return bkRecoverNote; }

    /** 上一次 fetchSegment 是否因 403 失败（403 只说明这个边缘节点不认，换节点重试）。 */
    private static volatile boolean last403 = false;

    private static final class Cached {
        String url; long expire;
        Cached(String u, long e) { url = u; expire = e; }
    }
    private final Map<String, Cached> masterCache = new HashMap<String, Cached>();
    private static final long MASTER_TTL = 30 * 1000L;
    /** 启动时丢弃的开头分片数：首片缺完整 IDR 参考帧，整帧解码失败会卡死老硬解器 */
    private static final int WARMUP_SEGS = 1;

    /** 启动本地代理，返回实际端口 */
    public synchronized int start() throws Exception {
        if (running) return port;
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress("127.0.0.1", 0));
        port = server.getLocalPort();
        pool = Executors.newCachedThreadPool();
        running = true;
        Thread accept = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try {
                        final Socket s = server.accept();
                        pool.execute(new Runnable() { public void run() { handle(s); } });
                    } catch (Exception e) {
                        if (!running) break;
                    }
                }
            }
        }, "cctv-proxy-accept");
        accept.setDaemon(true);
        accept.start();
        return port;
    }

    public synchronized void stop() {
        running = false;
        if (activeStream != null) activeStream.cancel();
        try { if (server != null) server.close(); } catch (Exception e) {}
        if (pool != null) pool.shutdownNow();
    }

    public int getPort() { return port; }
    public String baseUrl() { return "http://127.0.0.1:" + port; }

    /** 切台时主动取消当前推流，避免旧流占用连接 */
    public void cancelActive() {
        StreamTask t = activeStream;
        if (t != null) t.cancel();
    }

    public String streamUrl(String channel, String br) {
        return baseUrl() + "/live.ts?ch=" + enc(channel) + "&br=" + enc(br == null ? "hd" : br);
    }

    /** V10.33 回看：startSec/endSec 来自 EPG Program（秒），走独立路由不干扰直播。 */
    public String replayUrl(String channel, String br, long startSec, long endSec) {
        return baseUrl() + "/replay.ts?ch=" + enc(channel)
                + "&br=" + enc(br == null ? "hd" : br)
                + "&stime=" + startSec + "&etime=" + endSec;
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    /* ==================== HTTP 请求处理 ==================== */

    private void handle(Socket s) {
        InputStream in = null;
        try {
            s.setTcpNoDelay(true);
            in = s.getInputStream();
            final OutputStream out = s.getOutputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "ISO-8859-1"));
            String line = r.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            String target = parts.length > 1 ? parts[1] : "/";
            while ((line = r.readLine()) != null && line.length() > 0) {}

            int q = target.indexOf('?');
            String path = q >= 0 ? target.substring(0, q) : target;
            Map<String, String> params = parseQuery(q >= 0 ? target.substring(q + 1) : "");

            if ("/health".equals(path)) {
                sendText(out, "200 OK", "text/plain", "ok");
                return;
            }
            if ("/live.ts".equals(path)) {
                String ch = params.get("ch");
                String br = params.get("br");
                if (ch == null) { sendText(out, "400 Bad Request", "text/plain", "missing ch"); return; }
                streamLive(out, ch, br == null ? "hd" : br, null, 0L, 0L);
                return;
            }
            if ("/replay.ts".equals(path)) {
                String ch = params.get("ch");
                String br = params.get("br");
                if (ch == null) { sendText(out, "400 Bad Request", "text/plain", "missing ch"); return; }
                long stime = parseLong(params.get("stime"), 0L);
                long etime = parseLong(params.get("etime"), 0L);
                if (stime <= 0 || etime <= stime) {
                    sendText(out, "400 Bad Request", "text/plain", "bad time range"); return;
                }
                streamLive(out, ch, br == null ? "hd" : br, null, stime, etime);
                return;
            }
            sendText(out, "404 Not Found", "text/plain", "not found");
        } catch (Exception e) {
            // 客户端断开属正常
        } finally {
            try { if (in != null) in.close(); } catch (Exception e) {}
            try { s.close(); } catch (Exception e) {}
        }
    }

    private static long parseLong(String s, long def) {
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (Throwable t) { return def; }
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<String, String>();
        if (q == null || q.length() == 0) return m;
        for (String p : q.split("&")) {
            int i = p.indexOf('=');
            String k = i >= 0 ? p.substring(0, i) : p;
            String v = i >= 0 ? p.substring(i + 1) : "";
            try { k = java.net.URLDecoder.decode(k, "UTF-8"); } catch (Exception e) {}
            try { v = java.net.URLDecoder.decode(v, "UTF-8"); } catch (Exception e) {}
            m.put(k, v);
        }
        return m;
    }

    /* ==================== 连续 TS 直播流 ==================== */

    private static final class StreamTask {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        void cancel() { cancelled.set(true); }
        boolean isCancelled() { return cancelled.get(); }
    }

    /**
     * 持续拉取滚动分片，解密后写入同一个 HTTP 响应流。
     *
     * V3 关键修复：严格按「分片序号」递增发送，绝不重复发送同一分片。
     * 旧实现在 m3u8 尚未滚动出新分片时把 start 重置为 size-1 并重发末分片，
     * 导致输出流 DTS 回跳约一个分片（4 秒）。小米 MiPlayer(libvlc/avformat)
     * 检测到 DTS 回跳后判定为"新流"，疯狂丢弃视频包 —— 这正是
     * "只有 1 帧 + 只有声音 + 切清晰度能好几秒"的根因
     * （日志：meet dts gap current dts 8000001 last 11989334 / packet dropped）。
     */
    /**
     * V10.26：线路标签的单一权威来源。
     * 只按「当前实际推流的 subUrl + bkMode」写入，由推片循环每轮调用。
     * 旧实现在取票/降级/回切等 5 处分散写入，线路切换后残留旧标签，
     * 真机曾出现「实际 BK 1080P 持续推片、HUD 却显示官网 H5E 360P」。
     */
    private static void syncPlayInfo(boolean bk, String url) {
        if (bk) {
            String host = BkChannel.hostOf(url);
            PlayInfo.set("BK·" + (host != null && host.indexOf("dtocnc") >= 0 ? "dtocnc" : "ali"),
                    "1080P", true);
        } else {
            PlayInfo.set("官网 H5E", PlayInfo.qualityOfVariant(url), false);
            // V10.30：线路标签确认已落到 H5E，才弹出一次性网络波动提示。
            notifyH5eOnce();
        }
    }

    /** 自定义播放列表：不走 BK/H5E 取票，直接把第三方 m3u8 的 TS 推给本地播放器。 */
    private void streamDirect(OutputStream out, StreamTask task, String channel,
                              String srcUrl, String headerSpec) throws Exception {
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", Sources.globalUa());
        if (headerSpec != null && headerSpec.length() > 0) {
            for (String part : headerSpec.split("\\|")) {
                int i = part.indexOf(':');
                if (i > 0) h.put(part.substring(0, i).trim(), part.substring(i + 1).trim());
            }
        }
        String playUrl = Sources.applyRawProxy(srcUrl);
        String last = null;
        long nextPull = 0L;
        Diag.step("自定义线路 " + Cctv.hostOfUrl(playUrl));
        PlayInfo.set("自定义源", "直播", true);
        while (running && !task.isCancelled()) {
            try {
                long now = System.currentTimeMillis();
                if (now >= nextPull) {
                    nextPull = now + 4000L;
                    // 直连 TS（部分列表给的是 .ts 而非 m3u8）
                    String lower = playUrl.toLowerCase();
                    int qm = lower.indexOf('?');
                    String pathOnly = qm > 0 ? lower.substring(0, qm) : lower;
                    if (pathOnly.endsWith(".ts")) {
                        // P0 OOM：TS 分片限 8MB，超限换节点而非整包读入撑爆 Dalvik 堆。
                        byte[] raw = Cctv.httpGetBytes(playUrl, h, 12000, 8L << 20);
                        if (raw != null && raw.length > 0) {
                            out.write(raw); out.flush();
                            Diag.bytes += raw.length; Diag.segs++;
                            Diag.clearTransientErr();
                        }
                        Thread.sleep(1000L);
                        continue;
                    }
                    // P0 OOM：m3u8 清单限 1MB（正常几十 KB），杜绝把 66MB 超大响应当清单读入。
                    byte[] m3u8 = Cctv.httpGetBytes(playUrl, h, 12000, 1L << 20);
                    if (m3u8 == null || m3u8.length == 0) throw new Exception("m3u8 清单为空");
                    String body = new String(m3u8, "UTF-8");
                    if (body.indexOf("#EXTM3U") < 0) throw new Exception("不是有效的 m3u8");
                    if (body.indexOf("#EXT-X-STREAM-INF") >= 0) {
                        String[] lines = body.split("\\r?\\n");
                        for (int i = 0; i < lines.length - 1; i++) {
                            if (lines[i].startsWith("#EXT-X-STREAM-INF")) {
                                String v = lines[i + 1].trim();
                                if (v.length() > 0 && !v.startsWith("#")) {
                                    playUrl = Cctv.absolutize(playUrl, v);
                                    break;
                                }
                            }
                        }
                        continue; // 重新拉变体列表
                    }
                    List<String> segs = new ArrayList<String>();
                    String[] lines = body.split("\\r?\\n");
                    for (String line : lines) {
                        String s = line.trim();
                        if (s.length() > 0 && !s.startsWith("#")) segs.add(Cctv.absolutize(playUrl, s));
                    }
                    for (String seg : segs) {
                        if (task.isCancelled()) return;
                        if (seg.equals(last)) continue;
                        // P0 OOM：TS 分片限 8MB，超限跳过该分片而非 OOM。
                        byte[] data = Cctv.httpGetBytes(seg, h, 12000, 8L << 20);
                        if (data == null || data.length == 0) continue;
                        out.write(data);
                        out.flush();
                        Diag.bytes += data.length;
                        Diag.segs++;
                        Diag.clearTransientErr();
                        last = seg;
                    }
                }
                Thread.sleep(500L);
            } catch (Exception e) {
                if (task.isCancelled()) return;
                Diag.failTransient("自定义源取流", e);
                Thread.sleep(1200L);
            }
        }
    }

    /**
     * @param replayMaster null=直播；非 null=回看（由调用方已拼好 timeshift master URL）。
     *                     回看强制走 H5E 线路：跳过 BK 取票、跳过花屏回切 BK，
     *                     其余 selectVariant / fetchSegment / 解密 / retimestampTs 原样复用。
     */
    private void streamLive(OutputStream out, String channel, String brPref,
                            String replayMaster, long stime, long etime) throws Exception {
        final boolean replay = stime > 0L && etime > stime;
        StringBuilder head = new StringBuilder();
        // 直播流没有 Content-Length，用 HTTP/1.0 + close 明确告诉播放器"读到连接关闭为止"。
        // HTTP/1.1 下既无长度又无 chunked 是非法组合，LibVLC（MiPlayer 内核）会判为坏响应。
        head.append("HTTP/1.0 200 OK\r\n");
        head.append("Content-Type: video/mp2t\r\n");
        head.append("Cache-Control: no-store, no-cache\r\n");
        head.append("Connection: close\r\n");
        head.append("\r\n");
        out.write(head.toString().getBytes("ISO-8859-1"));
        out.flush();

        final long tStart = System.currentTimeMillis();
        StreamTask task = new StreamTask();
        activeStream = task;
        PlayInfo.set("线路获取中…", "", false); // V10.17：换台瞬间即给占位，避免残留上一频道线路
        bkRecoverNote = ""; // 新频道/重连：清掉上一频道的回切退出提示
        // V10.33：回看不走 syncPlayInfo（不会触发 H5E 提示），故无需武装。
        if (!replay) armH5eNotice();  // V10.30：每次直播推流只提示一次 H5E 网络波动

        // V10.27：用户播放列表里的频道直接用第三方 m3u8，BK/H5E 不参与。
        String directUrl = PlaylistRepo.urlOf(channel);
        if (PlaylistRepo.custom(channel) && directUrl != null && directUrl.length() > 0) {
            streamDirect(out, task, channel, directUrl, PlaylistRepo.headersOf(channel));
            return;
        }

        String pidHint = null;
        long lastSeq = -1L;    // 已发送的最后一个分片序号，严格递增
        long[] tsBase = new long[]{-1L}; // 时间戳平移基准（本连接内固定，跨分片连续）
        int warmupLeft = 0; // 预热丢片数：BK 明文首片是完整 IDR 无需丢弃；H5E 首片缺参考帧必须丢 1 片
        int failures = 0;
        int bkStrikes = 0;   // BK 累计失败次数（不随换线路重置，用于触发 H5E 兜底）
        int badHits = 0;     // 本连接内 403 命中次数（403 是节点抖动，先重取流换节点）
        int cdnHops = 0;     // 本连接内已换过几家 CDN（转一圈就认输，避免死循环）
        boolean loggedPlaylist = false;
        boolean loggedSeg = false;
        String subUrl = null;  // 锁定的码率播放列表 URL（一次选定，不再变）
        String segPrefix = null; // 分片 URL 前缀（同变体下稳定）

        // ★ V7 根治方案：优先走 BK 明文通道（官方 bkliveinfo cKey 换取的
        //   未加密 1080p HLS，实测解码错误=0），彻底绕开 H5E 解密。
        //   BK 的 m3u8 URL 会定期过期，故用 bkPlaylistUrl 缓存并在失效时刷新。
        boolean bkMode = false;
        Map<String, String> hdr = baseHeaders();
        List<String> cand = null;   // BK 候选线路（每台 CDN 的 https/http 两种写法）
        int bkIdx = 0;
        // V10.18：BK 优先模式下，确保 BK 真正被尝试【BK_INIT_TRY 次】后再降级 H5E。
        // 旧实现只调一次 playurlsRotated：bkliveinfo 偶发 hello/403 时一次失败就直接
        // 落 H5E，用户看到"换台瞬间就是 H5E、没看到 BK 尝试"。这里显式重试并打点。
        final int BK_INIT_TRY = 3;
        // V10.33：回看只有 timeshift master（H5E 加密），BK 明文线路没有回看能力，必须跳过。
        boolean bkWanted = !replay && (Prefs.lineMode() == 0)
                && BkChannel.supported(channel) && !bkCooling(channel);
        if (bkWanted) {
            for (int t = 1; t <= BK_INIT_TRY && !bkMode; t++) {
                try {
                    cand = expand(BkChannel.playurlsRotated(channel));
                    if (!cand.isEmpty()) {
                        subUrl = cand.get(0);
                        bkMode = true;
                        String host = BkChannel.hostOf(subUrl);
                        Diag.step("BK 线路 " + host + schemeOf(subUrl) + "（第 " + t + "/" + BK_INIT_TRY + " 次取票）");
                    }
                } catch (Exception e) {
                    Diag.fail("BK 取票 " + t + "/" + BK_INIT_TRY, e);
                    BkChannel.invalidate(channel);   // 换票重取，避免命中同一张坏票
                    if (t < BK_INIT_TRY) {
                        try { Thread.sleep(200); } catch (Exception ignore) {}
                    }
                }
            }
            if (!bkMode) {
                bkCool(channel); // BK 尝试用尽，本频道冷却，避免在 H5E 里立刻反复回切
                Diag.step("BK " + BK_INIT_TRY + " 次取票均失败 → 切换 H5E 重新拉流");
            }
        }

        if (!bkMode) {
        // ---- 降级：原 H5E 加密线路（master -> 码率 -> 子列表，只解析一次）----
        warmupLeft = WARMUP_SEGS; // V10.10：首片缺参考帧会花屏，丢弃第 1 片
        for (int attempt = 0; attempt < 4 && subUrl == null; attempt++) {
            try {
                String masterUrl;
                if (replay) {
                    // V10.33 回看：master 每次重新签名，不进直播 masterCache（定位参数随时段变）
                    masterUrl = Cctv.getTimeshiftM3u8(channel, stime, etime);
                    Diag.step("回看取流 " + channel + " " + stime + "~" + etime);
                } else {
                    // 每次尝试都强制刷新 master（getMasterUrl 有 30s 缓存，首次失败也缓存了坏值）
                    synchronized (masterCache) { masterCache.remove(channel); }
                    masterUrl = Cctv.getMasterM3u8(channel);
                    synchronized (masterCache) {
                        masterCache.put(channel, new Cached(masterUrl, System.currentTimeMillis() + MASTER_TTL));
                    }
                }
                String masterBody = Cctv.httpGet(masterUrl, hdr, 15000);
                String variantUrl = selectVariant(masterUrl, masterBody, brPref);
                if (variantUrl != null) {
                    subUrl = Cctv.absolutize(masterUrl, variantUrl);
                }
            } catch (Exception e) {
                Diag.fail(replay ? "回看取流" : "H5E 取流", e);
                try { Thread.sleep(600); } catch (Exception ignore) {}
            }
        }
        if (subUrl == null) {
            Diag.fail(replay ? "回看失败：timeshift 线路不可用" : "取流失败：BK 与备用线路均不可用", null);
            if (activeStream == task) activeStream = null;
            return;
        }
        } // end if(!bkMode)

        // V9 关键修复（本地实测确认）：bkliveinfo 下发的 playlist URL 有访问
        // 频率限制——快速重拉（<~5 秒一次）会触发 CDN 403 限流。旧实现"无新片
        // 就 0.4 秒重拉 m3u8"，每 ~1 秒断一次流，正是真机"偶发卡顿/断流"的
        // 真凶。本地实测：0.4 秒重拉 4 次即 403；改为按分片周期(~10s)拉取后，
        // 60 秒播放 0 次 playurl 刷新、0 解码错误、画面连续清晰。
        long nextPull = 0L; // 下次允许拉 playlist 的时刻（BK 专用节流）
        final long BK_PULL_INTERVAL = 10000L;
        while (running && !task.isCancelled()) {
            // V10.26：唯一线路标签写入点。每轮以实际推流状态刷新一次，
            // 任何切换（403 降级 / 回切 BK / BK 取票失败）都在下一轮自动纠正。
            if (replay) {
                PlayInfo.set("回看", PlayInfo.qualityOfVariant(subUrl), false);
            } else {
                syncPlayInfo(bkMode, subUrl);
            }
            try {
                // 首屏加速说明：不再每 90 秒同步调用 playurls 刷新 URL。
                // 那次调用是同步 HTTPS（老 CPU 上 1~3 秒），期间不推数据，
                // 播放器缓冲耗尽即表现为"周期性卡顿"。改为仅在分片连续失败时刷新。
                if (bkMode && nextPull > 0L) {
                    long wait = nextPull - System.currentTimeMillis();
                    if (wait > 0) Thread.sleep(Math.min(wait, BK_PULL_INTERVAL));
                }

                // ---- V10.16：H5E 花屏风险 → 受控回切 BK（无缝，不重启播放器） ----
                // 只有「当前在 H5E + 用户没锁仅官网 + 该频道支持 BK」时才尝试；
                // 每频道本次播放最多 BK_RECOVER_MAX 次，失败先冷却，用尽即停并常驻提示。
                if (!replay && !bkMode && Prefs.lineMode() == 0
                        && BkChannel.supported(channel) && !bkCooling(channel)) {
                    long now = System.currentTimeMillis();
                    if (bkRecoverTries >= BK_RECOVER_MAX) {
                        bkRecoverNote = "官网线路 · 已停止自动回切 BK（换台可重试）";
                    } else if (nextBkRecoverAt == 0L) {
                        nextBkRecoverAt = now + 3000L; // V10.25：进入 H5E 3 秒后就试（原 6s），缩短花屏停留
                    } else if (now >= nextBkRecoverAt && !bkCooling(channel)) {
                        bkRecoverTries++;
                        nextBkRecoverAt = now + BK_COOL_MS; // 无论成败都先冷却，杜绝来回拉锯
                        Diag.step("H5E 花屏风险 → 第 " + bkRecoverTries + "/" + BK_RECOVER_MAX + " 次回切 BK");
                        boolean recovered = false;
                        try {
                            BkChannel.invalidate(channel);
                            Http.clearDns();
                            List<String> fresh = expand(BkChannel.playurlsRotated(channel));
                            if (!fresh.isEmpty()) {
                                cand = fresh;
                                bkIdx = 0;
                                subUrl = fresh.get(0);
                                bkMode = true;
                                lastSeq = -1L;      // 换线路：序号体系与时间戳都重来
                                tsBase[0] = -1L;
                                warmupLeft = 0;     // BK 首片完整 IDR，不丢片
                                failures = 0; badHits = 0; cdnHops = 0; bkStrikes = 0;
                                nextPull = 0L; loggedPlaylist = false; loggedSeg = false;
                                segPrefix = null; pidHint = null;
                                String bh = BkChannel.hostOf(subUrl);
                                Diag.step("已回切 BK 明文 " + bh + schemeOf(subUrl));
                                bkRecoverNote = "";
                                recovered = true;
                            }
                        } catch (Exception e) {
                            Diag.fail("回切 BK", e);
                        }
                        if (!recovered) {
                            bkCool(channel); // 失败也冷却，避免下一轮立刻再撞同一批坏节点
                            Diag.step("回切 BK 失败 → 继续官网线路，已用 " + bkRecoverTries + "/" + BK_RECOVER_MAX + " 次");
                        }
                    }
                }
                Map<String, String> reqHdr = bkMode ? bkHeaders() : hdr;
                String subBody = Cctv.httpGet(subUrl, reqHdr, 15000);
                if (bkMode) nextPull = System.currentTimeMillis() + BK_PULL_INTERVAL;
                List<String> segs = parseSegments(subUrl, subBody);
                if (!loggedPlaylist) {
                    loggedPlaylist = true;
                    long age = pdtAgeSec(subBody);
                    Diag.log("playlist " + subBody.length() + "B / " + segs.size() + " 片 @ "
                            + BkChannel.hostOf(subUrl) + schemeOf(subUrl)
                            + (age >= 0 ? " / 窗口滞后 " + age + "s" : ""));
                    if (age > 20) Diag.log("!! 播放列表比当前时间旧 " + age + "s —— 分片可能已被 CDN 清理");
                }

                if (segs.isEmpty()) {
                    String peek = subBody.length() > 90 ? subBody.substring(0, 90) : subBody;
                    Diag.fail("播放列表为空@" + BkChannel.hostOf(subUrl) + " body=" + peek.replace('\n', ' '), null);
                    if (!bkMode) Thread.sleep(600);
                    failures++;
                    continue;
                }

                if (segPrefix == null) {
                    // 从分片 URL 推断前缀：去掉末尾数字.ts 及查询串
                    String first = segs.get(0);
                    int q = first.indexOf('?');
                    String base = q >= 0 ? first.substring(0, q) : first;
                    int slash = base.lastIndexOf('/');
                    segPrefix = base.substring(0, slash + 1);
                }

                // 解析分片序号；只发送 seq > lastSeq 的（严格递增，绝不重发）
                boolean sentAny = false;
                boolean switchNow = false;   // BK 402/403 → 立刻切备用线路
                for (int i = 0; i < segs.size() && !task.isCancelled(); i++) {
                    String segUrl = segs.get(i);
                    long seq = segSequence(segUrl);
                    if (seq < 0) continue; // 无法解析序号则跳过（不猜，避免重复）
                    if (lastSeq >= 0 && seq <= lastSeq) continue; // 旧的/重复 --> 跳过

                    // 预热丢片：仅 H5E 线路需要（其首片缺完整 IDR 会卡死硬解器）。
                    // BK 明文线路首片即完整 IDR（实测解码错误=0），不丢弃，
                    // 直接推送以加快首屏。
                    if (warmupLeft > 0) {
                        warmupLeft--;
                        lastSeq = seq;
                        continue;
                    }

                    if (!loggedSeg) {
                        loggedSeg = true;
                        Diag.log("首片 " + briefUrl(segUrl));
                    }
                    // V10.21：删掉 400ms 原地重试。真机证据：默认取法 6 个 IP 全部
                    // 403（via=ens-cache*, 403666）时，400ms 后同一批节点仍全 403，
                    // 只是白等 1 秒才走到换 CDN。节点级 403 必须立刻换 CDN。
                    byte[] enc = fetchSegment(segUrl, reqHdr, subUrl);
                    if (enc == null || enc.length < 188) {
                        failures++;
                        // 403 是频道级拒绝：再换取法、再换边缘都是白等，
                        // 而播放器正在干等首片。立刻跳出换备用线路。
                        if (bkMode && last403) { switchNow = true; break; }
                        if (failures >= 8) break;
                        continue;
                    }

                    if (!bkMode) {
                        // H5E 线路：纯 Java 解密（BK 明文线路无需此步）
                        int pid;
                        if (pidHint == null) {
                            int p = H5e.detectVideoPid(enc);
                            pid = p > 0 ? p : 0x100;
                            pidHint = String.valueOf(pid);
                        } else {
                            pid = Integer.parseInt(pidHint);
                        }
                        H5e.decryptTsInplace(enc, pid);
                    }

                    // V6 核心修复：把 CCTV 的大绝对值时间戳平移到从 2 秒
                    // 起步的小基准。MiPlayer/Amlogic 此前用它对齐墙钟，判定
                    // 所有帧迟到而持续丢帧（picture too late / missing 6003ms）。
                    // BK 明文流时间戳同样是绝对值（实测 ~57810s），也需平移。
                    H5e.retimestampTs(enc, tsBase);

                    out.write(enc);
                    out.flush();
                    lastSeq = seq;
                    sentAny = true;
                    failures = 0;
                    cdnHops = 0;
                    Diag.bytes += enc.length;
                    Diag.segs++;
                    // V10.26：推片成功即证明链路健康，撤销分片试探留下的临时错误。
                    Diag.clearTransientErr();
                    if (Diag.segs == 1) {
                        Diag.err = "";
                        // 首片耗时是 This 版最关键的指标：LibVLC 的 network-caching
                        // 只有 1~2 秒，超过 5 秒必然 what=100。
                        long cost = System.currentTimeMillis() - tStart;
                        Diag.step("首片 " + cost + "ms / " + BkChannel.hostOf(subUrl) + schemeOf(subUrl));
                        Diag.log("首片 seq=" + seq + " " + enc.length + "B 用时 " + cost + "ms");
                    } else if (Diag.segs % 20 == 0) {
                        Diag.log("已推 " + Diag.segs + " 片 / " + (Diag.bytes / 1024) + " KB");
                    }
                }

                if (switchNow) {
                    // 403 = 这个边缘节点不认这张票（实测：同频道 6 次里 2 次 403，
                    // via=ens-cache5/29；1 分钟后再测又 200）。所以先换节点重取，
                    // 而不是立刻判死。重取一次约 200ms，比降到 720p 花屏的 VDN 便宜。
                    // V10.8：先在同一张票上换「另一家 CDN」——vkey 是路径级的，
                    // bkhlsliveali / hlsliveali / live-dtocnc 三套集群通用，而它们的
                    // 回源鉴权策略不同。实测家庭宽带下 bkhlsliveali 整段 403 时，
                    // dtocnc 仍能 200 拿到首片，这一步比重新取流便宜且有效。
                    boolean switched = false;
                    if (cand != null && cand.size() > 1 && cdnHops < 3) {
                        String cur = BkChannel.hostOf(subUrl);
                        for (int t = 1; t < cand.size(); t++) {
                            int idx = (bkIdx + t) % cand.size();
                            String nu = cand.get(idx);
                            if (!BkChannel.hostOf(nu).equals(cur)) {
                                bkIdx = idx;
                                subUrl = nu;
                                failures = 0;
                                last403 = false;
                                nextPull = 0L;
                                loggedPlaylist = false;
                                loggedSeg = false;
                                segPrefix = null;
                                cdnHops++;
                                Diag.step("403 → 换 CDN " + BkChannel.hostOf(nu) + " (" + cdnHops + "/3)");
                                switched = true;
                                break;
                            }
                        }
                    }
                    if (switched) continue;
                    // 只有「换不动 CDN」才算一次真正的失败，避免 3 家 CDN 各 403 一次就误判死亡。
                    badHits++;
                    Http.clearDns();
                    BkChannel.invalidate(channel);
                    if (badHits <= 2) {
                        try {
                            List<String> fresh = expand(BkChannel.playurlsRotated(channel));
                            if (!fresh.isEmpty()) {
                                cand = fresh;
                                bkIdx = 0;
                                subUrl = fresh.get(0);
                                failures = 0;
                                last403 = false;
                                nextPull = 0L;
                                loggedPlaylist = false;
                                loggedSeg = false;
                                Diag.step("403 节点抖动 → 换节点重试 " + badHits + "/2 @" + BkChannel.hostOf(subUrl));
                                continue;
                            }
                        } catch (Exception e3) {
                            Diag.fail("403 后重取流", e3);
                        }
                    }
                    // 连着 3 次都被拒：本频道暂时冷却 BK_COOL_MS（V10.25：20 秒）。
                    bkCool(channel);
                    Diag.step("403 连续 " + badHits + " 次 → 冷却 " + (BK_COOL_MS / 1000) + "s，切官网线路");
                    try {
                        String mu = Cctv.getMasterM3u8(channel);
                        String mb = Cctv.httpGet(mu, hdr, 15000);
                        String vu = selectVariant(mu, mb, brPref);
                        if (vu != null) {
                            subUrl = Cctv.absolutize(mu, vu);
                            bkMode = false;
                            cand = null;
                            segPrefix = null;
                            pidHint = null;
                            lastSeq = -1L;      // 换线路后分片序号体系不同，重来
                            tsBase[0] = -1L;    // 时间戳基准也重算，避免跨线路 PTS 跳变
                            warmupLeft = WARMUP_SEGS; // V10.10：H5E 首片缺参考帧，丢 1 片
                            loggedPlaylist = false;
                            loggedSeg = false;
                            failures = 0;
                            bkStrikes = 0;
                            Diag.step("备用线路 " + BkChannel.hostOf(subUrl));
                        } else {
                            Diag.fail("备用线路无可用码率", null);
                            Thread.sleep(800);
                        }
                    } catch (Exception e2) {
                        Diag.fail("备用线路取流", e2);
                        Thread.sleep(800);
                    }
                    continue;
                }

                if (!sentAny && !bkMode) {
                    // H5E：m3u8 尚未滚动出新分片：等待，绝不重发（重发会 DTS 回跳）
                    // BK 线路靠上方 nextPull 节流，不再额外 0.4 秒重拉（会触发 403）。
                    Thread.sleep(400);
                }
            } catch (java.io.IOException ioe) {
                // 播放器断开连接 -> 立即退出推流
                Diag.log("推流结束：播放器断开 (" + ioe.getClass().getSimpleName() + ")");
                break;
            } catch (Exception e) {
                failures++;
                if (bkMode) bkStrikes++;
                if (task.isCancelled()) break;
                Diag.fail(bkMode ? "拉流" : "H5E 拉流", e);
                if (bkMode) {
                    // ★ V10.5：playlist 层 403 同样是边缘节点抖动（实测同频道 6 次里
                    //   2 次 403，via=ens-cacheN 各不相同，1 分钟后重测又 200）。
                    //   此时换 http 协议没用，必须让 cKey 失效重取流、落到别的节点。
                    boolean e403 = (e instanceof Http.HttpError) && ((Http.HttpError) e).code == 403;
                    if (e403 && badHits < 2) {
                        badHits++;
                        Http.clearDns();
                        try {
                            BkChannel.invalidate(channel);
                            List<String> fresh = expand(BkChannel.playurlsRotated(channel));
                            if (!fresh.isEmpty()) {
                                cand = fresh;
                                bkIdx = 0;
                                subUrl = fresh.get(0);
                                failures = 1;      // 不清零：若节点池全是坏的，别无限重取
                                last403 = false;
                                loggedPlaylist = false;
                                loggedSeg = false;
                                nextPull = 0L;
                                Diag.step("403 节点抖动 → 重取流 " + badHits + "/2 @" + BkChannel.hostOf(subUrl));
                                Thread.sleep(300);
                                continue;
                            }
                        } catch (Exception e2) {
                            Diag.fail("403 重取流", e2);
                        }
                    }
                    // 每 3 次失败清一次 DNS 缓存：CDN 的边缘节点鉴权策略不一致，
                    // 换一个节点常常就好了（日志里 ens-cache2/4/13 表现就不同）。
                    if (failures % 3 == 0) Http.clearDns();
                    // 轮转线路：同一台 CDN 换协议、换边缘，别死磕一个地址。
                    if (cand != null && cand.size() > 1) {
                        bkIdx = (bkIdx + 1) % cand.size();
                        subUrl = cand.get(bkIdx);
                        Diag.step("换线路 " + BkChannel.hostOf(subUrl) + schemeOf(subUrl));
                        if (bkIdx == 0 && failures >= 4) {
                            // 转了一圈全失败：让 cKey 失效，重新向 bkliveinfo 取流
                            try {
                                BkChannel.invalidate(channel);
                                cand = expand(BkChannel.playurlsRotated(channel));
                                if (!cand.isEmpty()) { subUrl = cand.get(0); bkIdx = 0; }
                                failures = 0;
                            } catch (Exception e2) {
                                Diag.fail("BK 重新取流", e2);
                            }
                        }
                        if (bkStrikes >= 2) {
                            // 保险绳：BK 反复被 CDN 拒（403/限流）时，退回老的 H5E 加密线路。
                            try {
                                synchronized (masterCache) { masterCache.remove(channel); }
                                String mu = Cctv.getMasterM3u8(channel);
                                String mb = Cctv.httpGet(mu, hdr, 15000);
                                // 降级线路按用户选择的清晰度取档（默认 fhd -> 该线路无 1080P，回退最高档 td=720P）
                                String vu = selectVariant(mu, mb, brPref);
                                if (vu != null) {
                                    subUrl = Cctv.absolutize(mu, vu);
                                    bkMode = false;
                                    segPrefix = null;
                                    warmupLeft = WARMUP_SEGS; // V10.10：首片缺参考帧会花屏，丢 1 片
                                    failures = 0;
                                    bkStrikes = 0;
                                    Diag.step("BK 线路不可用 → 降级 H5E");
                                }
                            } catch (Exception e2) {
                                Diag.fail("降级 H5E", e2);
                            }
                        }
                        nextPull = 0L;
                    } else if (failures >= 2) {
                        // 只有一条线路（如 cctv6 没有 backurl）：没有"换线路"的余地，
                        // 只能让 cKey 失效重新取流 —— 新票通常落到另一个边缘节点。
                        try {
                            BkChannel.invalidate(channel);
                            List<String> fresh = expand(BkChannel.playurlsRotated(channel));
                            if (!fresh.isEmpty()) {
                                cand = fresh;
                                subUrl = fresh.get(0);
                                bkIdx = 0;
                                failures = 0;
                                loggedPlaylist = false;
                                loggedSeg = false;
                                Diag.step("单线路重取流 @" + BkChannel.hostOf(subUrl));
                            }
                        } catch (Exception e2) {
                            Diag.fail("单线路重取流", e2);
                        }
                        nextPull = 0L;
                    }
                } else {
                    // 子列表可能失效：重新解析一次 master（极少发生）
                    try {
                        String masterUrl = getMasterUrl(channel);
                        String masterBody = Cctv.httpGet(masterUrl, hdr, 15000);
                        String variantUrl = selectVariant(masterUrl, masterBody, brPref);
                        subUrl = Cctv.absolutize(masterUrl, variantUrl);
                    } catch (Exception ignore) {}
                }
                // 退避：原来固定 500ms，403 时变成每 0.13s 一轮的拉锯，反而把 CDN 限流越踩越死
                Thread.sleep(Math.min(600L * Math.max(1, failures), 3000L));
            }
            if (failures > 30) {
                Diag.fail("连续失败 30 次，停止推流", null);
                break;
            }
        }
        if (activeStream == task) activeStream = null;
    }

    /**
     * 分片下载的"取法矩阵"。
     *
     * 真机上报 403 而同一 URL 在宿主环境 200 —— 说明被拒的是**请求本身**，不是地址。
     * CDN 的边缘节点、运营商网关对 UA / Referer / query 的校验并不一致，所以这里
     * 按顺序试几种取法，谁先成功就锁定谁，后续分片直接用（正常播放零额外开销）。
     */
    private static volatile int segPolicy = 0;

    private static final String UA_PC =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static byte[] fetchSegment(String segUrl, Map<String, String> baseHdr, String playlistUrl) {
        last403 = false;
        StringBuilder trace = new StringBuilder();
        boolean saw403 = false;      // V10.19：403 是节点级拒绝，不是请求头问题
        boolean allFail403 = true;
        Throwable firstErr = null;   // V10.26：全败时才升级为 HUD 错误
        for (int k = 0; k < POLICIES.length; k++) {
            int pol = (segPolicy + k) % POLICIES.length;
            String name = POLICIES[pol][0];
            String u = segUrl;
            if (name.indexOf("noq") >= 0) u = stripQuery(u);
            if (name.startsWith("nosvrtime")) u = dropParam(u, "svrtime");
            if (name.startsWith("from=web")) u = setFrom(u, "web");
            if (name.startsWith("http")) u = u.startsWith("https://") ? "http://" + u.substring(8) : u;

            Map<String, String> h = new java.util.HashMap<String, String>(baseHdr);
            if (name.contains("PC-UA")) h.put("User-Agent", UA_PC);
            String ref = POLICIES[pol][1];
            if (ref.length() > 0) {
                if ("-".equals(ref)) h.remove("Referer");     // 显式不给 Referer
                else h.put("Referer", ref);
                h.put("Accept", "*/*");
            }
            try {
                byte[] b = Http.get(u, h, 20000);
                if (b != null && b.length >= 188) {
                    if (pol != segPolicy) {
                        segPolicy = pol;
                        Diag.log("分片取法 → " + name);
                    }
                    if (trace.length() > 0) Diag.log("分片前序失败 → " + trace);
                    return b;
                }
            } catch (Exception e) {
                // V10.26：矩阵试探失败只进日志，绝不写 Diag.err。
                // 现场证据：418 后换 http/noq 取法立即成功、分片持续推送，
                // 但旧实现把第一次失败写进 HUD，导致"信号中断"与正常画面长期矛盾。
                if (firstErr == null) firstErr = e;
                if (k == 0) Diag.log("分片(" + name + ") 试探失败 → "
                        + (e instanceof Http.HttpError
                           ? String.valueOf(((Http.HttpError) e).code)
                           : e.getClass().getSimpleName()));
                boolean is403 = e instanceof Http.HttpError && ((Http.HttpError) e).code == 403;
                if (is403) { last403 = true; saw403 = true; } else allFail403 = false;
                if (trace.length() > 0) trace.append(' ');
                trace.append(name).append(':')
                     .append(e instanceof Http.HttpError ? String.valueOf(((Http.HttpError) e).code)
                                                         : e.getClass().getSimpleName());
            }
            // V10.19：真机证据是默认取法 6 个 IP 全 403 时，剩下 10 种取法也全 403，
            // 白等 ~12 秒才换 CDN。403 既然是节点/回源级拒绝，就别再换 UA/Referer，
            // 立即退出让上层换 CDN，换台首屏能省十几秒。
            if (saw403 && allFail403) {
                Diag.log("分片 403 节点级拒绝，跳过剩余取法 → 换 CDN：" + trace);
                break;
            }
        }
        // 所有取法全败：把逐项结果打出来，才能区分「票不对」「路径不对」「节点不对」。
        // V10.26：此时才升级为 HUD 错误，且标记为可恢复 —— 上层换 CDN 成功后
        // clearTransientErr() 会撤销提示，不再出现"提示常驻但播放正常"。
        Diag.failTransient("分片全败(" + (saw403 && allFail403 ? "403 提前退出" : POLICIES.length + " 法") + ") → " + trace,
                firstErr);
        return null;
    }

    /**
     * 分片取法矩阵。{名称, Referer}
     *
     * 403 的成因不止一种：腾讯系 CDN 可能校验 Referer 域名、可能校验 UA、也可能
     * 只要不带 query 就放行。每种取法都是同一个地址换一层皮，成本只有一次请求，
     * 所以全试一遍（约 1.5 秒）比"猜一种死磕"划算——锁定成功后本连接后续分片
     * 直接用，零额外开销。
     */
    private static final String[][] POLICIES = {
            {"默认", ""},
            {"Referer=v.qq.com", "https://v.qq.com/"},
            {"PC-UA", ""},
            {"noq", ""},
            {"Referer=tv.cctv", "https://tv.cctv.com/"},
            {"Referer=live.cctv.cn", "https://live.cctv.cn/"},
            {"noq+Referer=空", "-"},
            {"http", "https://v.qq.com/"},
            {"nosvrtime", ""},
            {"from=web", ""},
            {"noq+PC-UA", ""},
    };

    private static String dropParam(String u, String key) {
        int q = u.indexOf('?');
        if (q < 0) return u;
        String base = u.substring(0, q), qs = u.substring(q + 1);
        StringBuilder sb = new StringBuilder(base);
        boolean first = true;
        for (String kv : qs.split("&")) {
            if (kv.length() == 0) continue;
            int eq = kv.indexOf('=');
            String k = eq > 0 ? kv.substring(0, eq) : kv;
            if (k.equalsIgnoreCase(key)) continue;
            sb.append(first ? '?' : '&').append(kv);
            first = false;
        }
        return sb.toString();
    }

    private static String setFrom(String u, String val) {
        return u.replace("from=player", "from=" + val);
    }

    /** 播放列表自带的 PROGRAM-DATE-TIME 与本机相差多少秒（判定是否拿到旧窗口）。 */
    private static long pdtAgeSec(String body) {
        int i = body.indexOf("#EXT-X-PROGRAM-DATE-TIME:");
        if (i < 0) return -1;
        int e = body.indexOf('\n', i);
        String v = body.substring(i + 25, e < 0 ? body.length() : e).trim();
        if (v.length() < 19) return -1;
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss");
            f.setTimeZone(java.util.TimeZone.getTimeZone("GMT+8"));
            return (System.currentTimeMillis() - f.parse(v.substring(0, 19)).getTime()) / 1000L;
        } catch (Exception ex) {
            return -1;
        }
    }

    private static String stripQuery(String u) {
        int q = u.indexOf('?');
        return q > 0 ? u.substring(0, q) : u;
    }

    /** 日志用：host + 路径尾部 + 是否带 query（完整 URL 太长，也含鉴权参数）。 */
    private static String briefUrl(String u) {
        if (u == null) return "null";
        String noQ = stripQuery(u);
        int sl = noQ.lastIndexOf('/');
        String tail = sl >= 0 ? noQ.substring(sl + 1) : noQ;
        if (tail.length() > 46) tail = "…" + tail.substring(tail.length() - 46);
        String host = BkChannel.hostOf(u);
        return host + "/…/" + tail + (u.length() > noQ.length() ? "?q=" + (u.length() - noQ.length() - 1) + "B" : "");
    }

    /** 把 BK 返回的线路展开成 https/http 两套写法，作为可轮转的候选表。 */
    /**
     * 把 BK 返回的线路展开成可轮转的候选表。
     *
     * 关键：bkliveinfo 的 vkey 是**路径级**的，换 CDN 域名不失效
     * （同一 vkey 在 bkhlsliveali / hlsliveali / live-dtocnc 三套集群上都返回 200，
     *  实测各拿 2.2MB 首片）。而这三套集群的**回源鉴权策略并不一致**：
     * 家庭宽带下 bkhlsliveali 常常整段 403(403666)，dtocnc 却能正常回源。
     * 所以把同一路径移植到多个域名，403 时换的是「另一家 CDN」而不只是「另一个节点」。
     */
    private static final String[] CDN_HOSTS = {
            "bkhlsliveali-cdn.ysp.cctv.cn",
            "hlsliveali-cdn.ysp.cctv.cn",
            "live-dtocnc-cdn.ysp.cctv.cn",
    };

    private static List<String> expand(List<String> urls) {
        List<String> out = new java.util.ArrayList<String>();
        for (String u : urls) {
            if (u == null || u.length() == 0) continue;
            List<String> forms = new java.util.ArrayList<String>();
            forms.add(u);
            int sl = u.indexOf("://");
            if (sl > 0) {
                int he = u.indexOf('/', sl + 3);
                if (he > 0) {
                    String host = u.substring(sl + 3, he);
                    String rest = u.substring(he);
                    for (String h : CDN_HOSTS) {
                        if (!h.equals(host)) forms.add("https://" + h + rest);
                    }
                }
            }
            for (String f : forms) {
                if (!out.contains(f)) out.add(f);
                if (f.startsWith("https://")) {
                    String h = "http://" + f.substring(8);
                    if (!out.contains(h)) out.add(h);
                }
            }
        }
        return out;
    }

    private static String schemeOf(String url) {
        return url != null && url.startsWith("https://") ? " (tls)" : " (http)";
    }

    /**
     * 从分片 URL 提取数字序号（取文件名末尾连续数字）。
     * 兼容两种命名：.../449222505.ts 与 .../cdrmldcctv5_1_td-449222836.ts
     * 失败返回 -1。
     */
    private static long segSequence(String segUrl) {
        if (segUrl == null) return -1;
        int slash = segUrl.lastIndexOf('/');
        int dot = segUrl.lastIndexOf(".ts");
        if (dot < 0 || dot <= slash) dot = segUrl.indexOf('?');
        if (dot < 0 || dot <= slash) dot = segUrl.length();
        String name = segUrl.substring(slash + 1, dot);
        // 从后往前扫描末尾连续数字
        int end = name.length();
        while (end > 0 && !Character.isDigit(name.charAt(end - 1))) end--;
        int start = end;
        while (start > 0 && Character.isDigit(name.charAt(start - 1))) start--;
        if (start == end) return -1;
        try { return Long.parseLong(name.substring(start, end)); }
        catch (NumberFormatException e) { return -1; }
    }

    /**
     * 解析 m3u8。
     *
     * ★ V10.2 关键修复：BK 的 m3u8 里分片只写文件名（如 2024078203-1787057464.ts），
     *   而**鉴权参数挂在 playlist 的 query 上**：
     *       .../<HASH>/2024078203.m3u8?from=player&svrtime=...&pid=...&cdn=5506
     *   播放器必须把这些参数继承到分片 URL 上，否则 CDN 只放行 m3u8、对 .ts 一律 403。
     *   沙箱出口命中的边缘节点校验宽松（不带参数也 200），所以本地怎么测都正常；
     *   而真机（移动宽带）落到 61.242.x / 221.204.x 的节点上就是 403 —— 这就是
     *   "playlist 736B 成功、分片全 403" 的确切成因。
     */
    private static List<String> parseSegments(String subUrl, String body) {
        String baseQuery = "";
        int q = subUrl.indexOf('?');
        if (q > 0) baseQuery = subUrl.substring(q + 1);

        List<String> segs = new java.util.ArrayList<String>();
        for (String ln : body.split("\\r?\\n")) {
            ln = ln.trim();
            if (ln.length() == 0 || ln.startsWith("#")) continue;
            String abs = Cctv.absolutize(subUrl, ln);
            if (baseQuery.length() > 0 && abs.indexOf('?') < 0) abs = abs + "?" + baseQuery;
            segs.add(abs);
        }
        return segs;
    }

    private String getMasterUrl(String ch) throws Exception {
        synchronized (masterCache) {
            Cached c = masterCache.get(ch);
            if (c != null && System.currentTimeMillis() < c.expire) return c.url;
        }
        String url = Cctv.getMasterM3u8(ch);
        synchronized (masterCache) {
            masterCache.put(ch, new Cached(url, System.currentTimeMillis() + MASTER_TTL));
        }
        return url;
    }

    private static String selectVariant(String masterUrl, String body, String pref) {
        String[] lines = body.split("\\r?\\n");
        String first = null, best = null;
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i].trim();
            if (ln.startsWith("#EXT-X-STREAM-INF")) {
                String url = null;
                for (int j = i + 1; j < lines.length; j++) {
                    String u = lines[j].trim();
                    if (u.length() > 0 && !u.startsWith("#")) { url = u; break; }
                }
                if (url == null) continue;
                if (first == null) first = url;
                // VDN 真实 master 的分档写在 URL 后缀（..._td.m3u8 / _ud / _hd / _md），
                // 不是 BR= 参数。两种写法都认，否则选档永远匹配不到、退化成取 first。
                boolean hit = url.indexOf("BR=" + pref) >= 0
                        || url.indexOf("_" + pref + ".m3u8") >= 0
                        || url.indexOf("_" + pref + "_") >= 0;
                if (hit) { best = url; break; }
            }
        }
        // pref=fhd 时该线路没有 1080P 档，回退到 first（实测即 td=720P，该线路最高档）。
        return best != null ? best : first;
    }

    private static Map<String, String> baseHeaders() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", Cctv.UA);
        h.put("Referer", "https://tv.cctv.com/");
        return h;
    }

    /** BK 明文通道的 qqlive 请求头（与 ysp-live 一致） */
    private static Map<String, String> bkHeaders() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", "qqlive");
        h.put("Referer", "https://live.cctv.cn/");
        h.put("Accept", "application/vnd.apple.mpegurl,application/json,*/*");
        // V10.8：边缘节点可能把 m3u8 缓存几分钟，取到旧窗口后分片已被清理 → 403。
        // 显式要求不复用缓存，保证拿到当前滚动窗口。
        h.put("Cache-Control", "no-cache, no-store");
        h.put("Pragma", "no-cache");
        return h;
    }

    private static void sendText(OutputStream out, String status, String type, String body) throws Exception {
        byte[] b = body.getBytes("UTF-8");
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append("\r\n");
        sb.append("Content-Type: ").append(type).append("\r\n");
        sb.append("Content-Length: ").append(b.length).append("\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes("ISO-8859-1"));
        out.write(b);
        out.flush();
    }
}
