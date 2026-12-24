package com.cctv.live;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * V10.50：频道测速（Java 移植 IPTVChecker 判定模型，最小可用集）。
 *
 * 只测第三方播放列表里带真实直连地址的频道（custom=true 且 urls 非空）；
 * 内置央视/官方频道走 BK+H5E 代理，不参与 HTTP 首片测速。
 *
 * 判定：复用 Http.probe() 走 HTTPDNS/IPv4 池，只读状态行 + 2xx 前 256 字节：
 *   - 2xx 且非 HTML 软错误页  → ALIVE
 *   - 403                      → GEO（地域/鉴权受限，按失效处理）
 *   - 404/5xx/连接失败/超时    → DEAD
 * 多线路取第一条可用线路；全失败才记为失效。
 *
 * 结果内存缓存 + 按播放列表 URL 持久化到 Prefs（键含列表摘要，切列表不串数据）。
 * 并发上限 6，逐个回调进度；全部完成后一次回调。任务在线程池跑，页面退出不影响。
 */
final class StreamCheck {
    private StreamCheck() {}

    /* 状态：0=未测 1=可用 2=失效(地理/鉴权) 3=失效(超时/404/连接) */
    static final int NONE = 0, ALIVE = 1, GEO = 2, DEAD = 3;
    private static final String K_RESULTS = "speed_results";   // map: key=v
    private static final String K_TIME = "speed_time";         // map: listTag=millis
    private static final String SEP = "\u001F";
    private static final String PAIR = "=";
    private static final String ITEM = ";;";

    static final class Result {
        final int status;
        final int latencyMs;
        final int httpCode;
        final int line;          // 命中的线路索引（-1=无）
        final long checkedAt;
        Result(int s, int lat, int code, int line, long at) {
            this.status = s; this.latencyMs = lat; this.httpCode = code;
            this.line = line; this.checkedAt = at;
        }
        boolean alive() { return status == ALIVE; }
        String label() {
            switch (status) {
                case ALIVE: return latencyMs > 0 ? latencyMs + "ms" : "可用";
                case GEO: return "地域受限";
                case DEAD: return httpCode > 0 ? "HTTP " + httpCode : "失效";
                default: return "";
            }
        }
    }

    interface ProgressCb {
        void onProgress(int done, int total, int alive, int dead);
    }
    interface DoneCb {
        void onDone(int alive, int dead, int total);
    }

    private static final Handler ui = new Handler(Looper.getMainLooper());
    /** V10.61 高占用优化：MiTV4A 低端机把并发从 12 降到 6，
     *  避免 258 路测速时 CPU 打满触发系统级卡顿/ANR；仍保持真并发（每频道独立任务）。 */
    private static final ExecutorService POOL = Executors.newFixedThreadPool(6);
    private static final Map<String, String> RESULTS = new HashMap<String, String>();
    private static volatile boolean running = false;
    private static volatile boolean cancelRequested = false;
    // 当前测速进度快照（供测速页轮询显示）
    private static volatile int pgDone = 0, pgTotal = 0, pgAlive = 0, pgDead = 0;
    private static volatile String pgListTag = "";
    private static volatile String overrideHeaders = null;   // 非空时覆盖频道 header

    static void init(android.content.Context c) {
        Preferences.init(c);
        // V10.59：分级缓存——启动时把本地持久化的测速结果加载进内存层，
        // 二次测速前（含隐藏失效频道、频道卡延迟回显）都直接命中内存，不再读文件。
        RESULTS.clear();
        cachedPersisted = mapOf(K_RESULTS);
        RESULTS.putAll(cachedPersisted);
    }

    /** 轻量偏好封装，避免与 Prefs 的默认 SharedPreferences 混放测速大批数据。 */
    private static final class Preferences {
        private static android.content.SharedPreferences sp;
        static void init(android.content.Context c) {
            sp = c.getSharedPreferences("cctv_speed", android.content.Context.MODE_PRIVATE);
        }
        static String str(String k, String def) {
            if (sp == null) return def;
            String v = sp.getString(k, def);
            return v == null ? def : v;
        }
        static void put(String k, String v) {
            if (sp != null) sp.edit().putString(k, v == null ? "" : v).apply();
        }
    }

    static boolean running() { return running; }
    static int progressDone() { return pgDone; }
    static int progressTotal() { return pgTotal; }
    static int progressAlive() { return pgAlive; }
    static int progressDead() { return pgDead; }
    static String progressListTag() { return pgListTag; }

    static String listTag(String url) {
        if (url == null || url.length() == 0) return "builtin";
        return Integer.toHexString(url.hashCode());
    }

    /** 读取某频道结果（内存优先，缺省从持久化缓存恢复）。 */
    static Result resultOf(String key) {
        String v = RESULTS.get(key);
        if (v == null) v = persistedResults().get(key);
        return decode(v);
    }

    /** V10.61 ANR 修复：持久化测速结果只解析一次并缓存，
     *  避免切换播放列表 applyTable 逐频道 mapOf() 触发 258 次正则 split + 读盘。 */
    private static Map<String, String> cachedPersisted = null;
    private static Map<String, String> persistedResults() {
        if (cachedPersisted == null) cachedPersisted = mapOf(K_RESULTS);
        return cachedPersisted;
    }

    static boolean isAlive(String key) {
        Result r = resultOf(key);
        return r != null && r.status == ALIVE;
    }

    /** -listTag 维度的上次测速时间。 */
    static long lastCheckAt(String listTag) {
        String v = mapOf(K_TIME).get(listTag);
        try { return v == null ? 0 : Long.parseLong(v); } catch (Exception e) { return 0; }
    }

    static void clearAll() {
        RESULTS.clear();
        cachedPersisted = null;
        Preferences.put(K_RESULTS, "");
        Preferences.put(K_TIME, "");
    }

    /** 是否可测：第三方频道 + 有真实地址。 */
    static boolean checkable(Channels.Ch c) {
        return c != null && c.custom && c.urls != null && c.urls.length > 0
                && c.urls[0] != null && c.urls[0].length() > 0
                && !c.urls[0].startsWith("builtin:");
    }

    static String headersFor(String key) {
        return PlaylistRepo.headersOf(key);
    }

    /**
     * 对给定频道列表测速；回调都在 UI 线程。
     * silent=true 时由调用方决定是否弹提示，本类只更新数据与回显结果。
     */
    static void check(final List<Channels.Ch> channels, final String listTag,
                      final boolean silent, final ProgressCb progress, final DoneCb done) {
        check(channels, listTag, silent, null, progress, done);
    }

    /**
     * headerSpec 非空时覆盖每个频道的 header（测速页选非当前列表时用该列表的 header）。
     */
    static void check(final List<Channels.Ch> channels, final String listTag,
                      final boolean silent, final String headerSpec,
                      final ProgressCb progress, final DoneCb done) {
        if (running) return;
        overrideHeaders = headerSpec;
        final List<Channels.Ch> targets = new ArrayList<Channels.Ch>();
        if (channels != null) {
            for (Channels.Ch c : channels) if (checkable(c)) targets.add(c);
        }
        if (targets.isEmpty()) {
            if (done != null) done.onDone(0, 0, 0);
            return;
        }
        running = true;
        cancelRequested = false;
        pgDone = 0; pgAlive = 0; pgDead = 0; pgTotal = targets.size(); pgListTag = listTag;
        final int total = targets.size();
        final AtomicInteger doneCnt = new AtomicInteger(0);
        final AtomicInteger aliveCnt = new AtomicInteger(0);
        final AtomicInteger deadCnt = new AtomicInteger(0);
        final long[] lastUi = {0};
        final CountDownLatch latch = new CountDownLatch(total);

        // V10.51 关键修复：每个频道独立提交到线程池，12 路真正并行。
        // 旧版把整个 for 循环塞进一个 Runnable，8 线程形同虚设，实际串行 → 慢。
        for (int i = 0; i < total; i++) {
            final Channels.Ch c = targets.get(i);
            POOL.execute(new Runnable() {
                public void run() {
                    try {
                        if (cancelRequested) return;
                        Result r = checkOne(c);
                        if (cancelRequested) return;
                        RESULTS.put(c.key, encode(r));
                        int d = doneCnt.incrementAndGet();
                        if (r.status == ALIVE) aliveCnt.incrementAndGet();
                        else deadCnt.incrementAndGet();
                        pgDone = d; pgAlive = aliveCnt.get(); pgDead = deadCnt.get();
                        // 进度回调节流：200ms 一次，避免 12 线程刷爆 UI
                        synchronized (lastUi) {
                            if (System.currentTimeMillis() - lastUi[0] >= 200 || d == total) {
                                lastUi[0] = System.currentTimeMillis();
                                final int dd = d, a = aliveCnt.get(), dead = deadCnt.get();
                                ui.post(new Runnable() {
                                    public void run() {
                                        if (progress != null) progress.onProgress(dd, total, a, dead);
                                    }
                                });
                            }
                        }
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }

        // 收尾线程：等全部完成 → 落盘 → 回调
        new Thread(new Runnable() {
            public void run() {
                try { latch.await(); } catch (InterruptedException ignore) {}
                running = false;
                Map<String, String> all = mapOf(K_RESULTS);
                all.putAll(RESULTS);
                saveMap(K_RESULTS, all);
                Map<String, String> times = mapOf(K_TIME);
                times.put(listTag, String.valueOf(System.currentTimeMillis()));
                saveMap(K_TIME, times);
                final int a = aliveCnt.get(), dd = deadCnt.get();
                if (done != null) {
                    ui.post(new Runnable() {
                        public void run() { done.onDone(a, dd, total); }
                    });
                }
                Diag.log("测速完成 " + listTag + "：可用 " + a + " / 失效 " + dd
                        + (silent ? " (静默)" : "") + (cancelRequested ? " (已停止)" : ""));
            }
        }, "speed-finish").start();
    }

    /** 停止当前测速（在途任务检查令牌后自行退出）。 */
    static void cancel() {
        cancelRequested = true;
    }

    private static Result checkOne(Channels.Ch c) {
        Result last = new Result(DEAD, 0, 0, -1, System.currentTimeMillis());
        // 多线路：取第一条可用的线路；最多试 2 条（求快，与 IPTVChecker 单 URL 思路接近）
        for (int i = 0; i < c.urls.length && i < 2; i++) {
            if (cancelRequested) break;
            String url = c.urls[i];
            if (url == null || url.length() == 0) continue;
            String spec = overrideHeaders != null ? overrideHeaders : headersFor(c.key);
            Map<String, String> h = parseHeaders(spec);
            Http.Probe p;
            try {
                // IPTVChecker CLI 默认 5s / benchmark 2s；直播首片可达 3.5s 足够
                p = Http.probe(url, h, 3500);
            } catch (Throwable t) {
                p = new Http.Probe(0, Http.Probe.CONNECT, 0, t.getClass().getSimpleName(), "");
            }
            if (p.alive() && !looksLikeHtmlError(p.head) && !isPlaceholder(url)) {
                return new Result(ALIVE, (int) p.latencyMs, p.code, i, System.currentTimeMillis());
            }
            int st = (p.kind == Http.Probe.GEO) ? GEO : DEAD;
            last = new Result(st, (int) p.latencyMs, p.code, i, System.currentTimeMillis());
            // GEO 多为整域名封锁，换线路也是同样结果，直接返回
            if (st == GEO) break;
        }
        return last;
    }

    /** IPTVChecker：占位视频路径（黑屏/空白 ts）不算有效频道。 */
    private static boolean isPlaceholder(String url) {
        if (url == null) return false;
        String p = url.toLowerCase(Locale.US);
        int q = p.indexOf('?');
        if (q > 0) p = p.substring(0, q);
        String[] names = {"/black.ts", "/blank.ts", "/placeholder.ts", "/null.ts",
                "/video/black.ts", "/video/blank.ts", "/video/placeholder.ts", "/video/null.ts"};
        for (String n : names) if (p.endsWith(n)) return true;
        return false;
    }

    /** 有些源 200 但回一个 HTML 错误/跳板页，不算可播。 */
    private static boolean looksLikeHtmlError(String head) {
        if (head == null || head.length() == 0) return false;
        String s = head.toLowerCase(Locale.US).trim();
        if (s.startsWith("<!doctype html") || s.startsWith("<html")) return true;
        if (s.startsWith("<?xml") && s.indexOf("<html") >= 0) return true;
        return false;
    }

    /** HEADER 规格串 "K: V|K2: V2" → Map。 */
    static Map<String, String> parseHeaders(String spec) {
        Map<String, String> m = new HashMap<String, String>();
        if (spec == null || spec.length() == 0) return m;
        String[] parts = spec.split("\\|");
        for (String p : parts) {
            int i = p.indexOf(':');
            if (i > 0) m.put(p.substring(0, i).trim(), p.substring(i + 1).trim());
        }
        return m;
    }

    /* ==================== 持久化（key=v;;...，值=status,lat,code,line,time） ==================== */

    /** V10.61 ANR 修复：手写逗号扫描替代 split(",") 正则（9590 路逐频道调用）。 */
    private static Result decode(String v) {
        if (v == null || v.length() == 0) return null;
        try {
            int p0 = 0, p1 = v.indexOf(',', p0);
            if (p1 < 0) return null;
            int p2 = v.indexOf(',', p1 + 1);
            if (p2 < 0) return null;
            int p3 = v.indexOf(',', p2 + 1);
            if (p3 < 0) return null;
            int p4 = v.indexOf(',', p3 + 1);
            if (p4 < 0) return null;
            return new Result(
                    Integer.parseInt(v.substring(p0, p1)),
                    Integer.parseInt(v.substring(p1 + 1, p2)),
                    Integer.parseInt(v.substring(p2 + 1, p3)),
                    Integer.parseInt(v.substring(p3 + 1, p4)),
                    Long.parseLong(v.substring(p4 + 1)));
        } catch (Exception e) { return null; }
    }

    private static String encode(Result r) {
        return r.status + "," + r.latencyMs + "," + r.httpCode + "," + r.line + "," + r.checkedAt;
    }

    /** V10.61 ANR 修复：手写 indexOf 扫描替代 String.split() 正则，
     *  ITEM(";;")/PAIR("=") 都是纯字面串，无需正则引擎（低端机 258 路解析从秒级降到毫秒级）。 */
    private static Map<String, String> mapOf(String key) {
        Map<String, String> out = new HashMap<String, String>();
        String raw = Preferences.str(key, "");
        if (raw.length() == 0) return out;
        int from = 0, len = raw.length(), itemLen = ITEM.length();
        while (from < len) {
            int end = raw.indexOf(ITEM, from);
            if (end < 0) end = len;
            String pair = raw.substring(from, end);
            int i = pair.indexOf(PAIR);
            if (i > 0) out.put(pair.substring(0, i), pair.substring(i + 1));
            from = end + itemLen;
        }
        return out;
    }

    private static void saveMap(String key, Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(ITEM);
            sb.append(e.getKey()).append(PAIR).append(e.getValue());
        }
        Preferences.put(key, sb.toString());
        if (K_RESULTS.equals(key)) cachedPersisted = m;   // 同步内存缓存
    }
}
