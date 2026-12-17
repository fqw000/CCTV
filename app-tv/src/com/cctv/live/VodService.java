package com.cctv.live;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 点播取数门面（VOD-P1）：缓存 → 网络 → 解析，三段串联。
 * 同步方法（供后台线程调用），主线程调用方需自行开线程。
 */
final class VodService {
    private VodService() {}

    private static final int TIMEOUT = 15000;

    private static Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", Sources.globalUa());
        return h;
    }

    /** 取 JSON：缓存命中直接用，否则 Http.get 拉取并回写缓存。 */
    private static String json(VodRepo.Kind kind, String key, String url) throws Exception {
        String hit = VodRepo.cacheGet(kind, key);
        if (hit != null) return hit;
        byte[] body = Http.get(url, headers(), TIMEOUT);
        if (body == null || body.length == 0) throw new Exception("空响应: " + url);
        String s = new String(body, "UTF-8");
        VodRepo.cachePut(kind, key, s);
        return s;
    }

    static List<Vod.Catalog> catalogs(String base) throws Exception {
        String b = VodApi.normalizeBase(base);
        return VodApi.parseCatalogs(json(VodRepo.Kind.MANIFEST, b, VodApi.manifestUrl(b)));
    }

    static List<Vod.Item> catalog(String base, String type, String catId, String search) throws Exception {
        String b = VodApi.normalizeBase(base);
        String url = VodApi.catalogUrl(b, type, catId, search);
        String key = url;
        return VodApi.parseCatalog(json(VodRepo.Kind.CATALOG, key, url), b);
    }

    static Vod.Item meta(String base, String type, String id) throws Exception {
        String b = VodApi.normalizeBase(base);
        String url = VodApi.metaUrl(b, type, id);
        String key = url;
        return VodApi.parseMeta(json(VodRepo.Kind.META, key, url), b);
    }

    /**
     * 线路取票必须实时：jpyy 等 addon 把请求 IP 签进 URL（whip=...），
     * 磁盘缓存里的旧签名换网络出口即 401/403。此接口不走 cacheGet/cachePut。
     */
    static List<Vod.Stream> streams(String base, String type, String id) throws Exception {
        String b = VodApi.normalizeBase(base);
        String url = VodApi.streamUrl(b, type, id);
        byte[] body = Http.get(url, headers(), TIMEOUT);
        if (body == null || body.length == 0) throw new Exception("空响应: " + url);
        return VodApi.parseStreams(new String(body, "UTF-8"), b);
    }

    /* ==================== VOD-P4：多源并行聚合 ==================== */

    /** 所有启用 addon 的 manifest 目录聚合，逐目录带来源名；单源失败不影响其余。 */
    static List<Vod.Catalog> allCatalogs() {
        List<Vod.Catalog> out = new ArrayList<Vod.Catalog>();
        Set<String> seen = new HashSet<String>();
        List<Vod.Source> all = VodRepo.sources();
        for (Vod.Source src : all) {
            if (!src.enabled) continue;
            try {
                List<Vod.Catalog> cs = catalogs(src.url);
                for (Vod.Catalog c : cs) {
                    String key = c.type + "|" + c.id + "|" + VodApi.normalizeBase(src.url);
                    if (!seen.add(key)) continue;
                    c.sourceUrl = VodApi.normalizeBase(src.url);
                    c.sourceName = src.name;
                    out.add(c);
                }
            } catch (Throwable t) {
                Diag.log("VOD catalogs " + src.name + " 失败: " + t.getClass().getSimpleName());
            }
        }
        return out;
    }

    /** 单个 catalog 取内容（catalog 自带来源 base），用于 Netflix 式多行目录。 */
    static List<Vod.Item> catalogItems(Vod.Catalog c) throws Exception {
        if (c == null || c.sourceUrl.length() == 0) return new ArrayList<Vod.Item>();
        return catalog(c.sourceUrl, c.type, c.id, null);
    }

    /** 跨全部启用 addon 搜索 movie/series，按 id 去重；Cinemeta 等无 search 的源自然返回空。 */
    static List<Vod.Item> searchAll(String query) {
        List<Vod.Item> out = new ArrayList<Vod.Item>();
        Set<String> seen = new HashSet<String>();
        for (Vod.Source src : VodRepo.sources()) {
            if (!src.enabled) continue;
            for (String type : new String[]{Vod.TYPE_MOVIE, Vod.TYPE_SERIES}) {
                try {
                    for (Vod.Item it : catalog(src.url, type, "top", query)) {
                        if (seen.add(it.type + "|" + it.id)) out.add(it);
                    }
                } catch (Throwable t) {
                    Diag.log("VOD search " + src.name + "/" + type + " 失败: " + t.getClass().getSimpleName());
                }
            }
        }
        return out;
    }

    /** 详情 meta：先用 item 自带 addon 补全（分集往往只在自带源），再用其它启用 addon 补空缺字段。 */
    static Vod.Item mergedMeta(Vod.Item seed) {
        if (seed == null) return null;
        Vod.Item best = seed;
        String own = VodApi.normalizeBase(best.addonUrl);
        // 自带源优先：catalog preview 不带 videos，剧集分集必须回到该 addon 的 /meta 取
        if (own.length() > 0 && seed.id.length() > 0) {
            try {
                Vod.Item m = meta(own, seed.type, seed.id);
                if (m != null) {
                    if (best.backdrop.length() == 0) best.backdrop = m.backdrop;
                    if (best.description.length() == 0) best.description = m.description;
                    if (best.poster.length() == 0) best.poster = m.poster;
                    if (best.rating.length() == 0) best.rating = m.rating;
                    if (best.releaseInfo.length() == 0) best.releaseInfo = m.releaseInfo;
                    if (best.runtime.length() == 0) best.runtime = m.runtime;
                    if (best.genres.isEmpty() && !m.genres.isEmpty()) best.genres = m.genres;
                    if (best.videos.isEmpty() && !m.videos.isEmpty()) best.videos = m.videos;
                }
            } catch (Throwable ignore) {}
        }
        List<Vod.Source> srcs = VodRepo.sources();
        for (Vod.Source s : srcs) {
            if (!s.enabled) continue;
            String b = VodApi.normalizeBase(s.url);
            if (b.equals(own)) continue;
            try {
                Vod.Item m = meta(b, seed.type, seed.id);
                if (m == null) continue;
                if (best.backdrop.length() == 0) best.backdrop = m.backdrop;
                if (best.description.length() == 0) best.description = m.description;
                if (best.poster.length() == 0) best.poster = m.poster;
                if (best.rating.length() == 0) best.rating = m.rating;
                if (best.releaseInfo.length() == 0) best.releaseInfo = m.releaseInfo;
                if (best.genres.isEmpty() && !m.genres.isEmpty()) best.genres = m.genres;
                if (best.videos.isEmpty() && !m.videos.isEmpty()) {
                    best.videos = m.videos;
                    best.addonUrl = b;
                }
            } catch (Throwable ignore) {}
        }
        return best;
    }

    /** 字幕：全部启用 addon 的 /subtitles 聚合，按 url 去重。 */
    static List<Vod.Subtitle> subtitlesAll(String type, String id) {
        List<Vod.Subtitle> out = new ArrayList<Vod.Subtitle>();
        Set<String> seen = new HashSet<String>();
        for (Vod.Source src : VodRepo.sources()) {
            if (!src.enabled) continue;
            try {
                String b = VodApi.normalizeBase(src.url);
                List<Vod.Subtitle> l = VodApi.parseSubtitles(
                        json(VodRepo.Kind.META, "sub|" + b + "|" + type + "|" + id,
                                VodApi.subtitlesUrl(b, type, id)), b);
                for (Vod.Subtitle s : l) if (seen.add(s.url)) out.add(s);
            } catch (Throwable t) {
                Diag.log("VOD subtitles " + src.name + " 失败: " + t.getClass().getSimpleName());
            }
        }
        return out;
    }

    /**
     * P3b：addon 线路 + 本地 provider JS 线路合流。后台线程调用。
     * 单源失败不影响其他源；剧集场景下 season/episode 由调用方从 Vod.Video 传入。
     */
    static List<Vod.Stream> mergedStreams(Vod.Item item, Vod.Video v) {
        java.util.List<Vod.Stream> out = new java.util.ArrayList<Vod.Stream>();
        if (item == null) return out;
        // VOD-P4：所有启用的 addon 同时参与线路合流（条目自带源优先）
        List<String> bases = new ArrayList<String>();
        if (item.addonUrl != null && item.addonUrl.length() > 0) bases.add(item.addonUrl);
        for (Vod.Source src : VodRepo.sources()) {
            if (!src.enabled) continue;
            String b = VodApi.normalizeBase(src.url);
            if (!bases.contains(b)) bases.add(b);
        }
        for (String b : bases) {
            try { out.addAll(streams(b, item.type, item.id)); }
            catch (Throwable t) { Diag.log("VOD addon streams " + b + " 失败: " + t.getClass().getSimpleName()); }
        }
        Integer season = v == null ? null : Integer.valueOf(v.season);
        Integer ep = v == null ? null : Integer.valueOf(v.episode);
        out.addAll(VodProviderService.resolveAll(item.id, item.type, season, ep));
        // URL 级去重（addon 与 provider 常返回同一条线路）
        java.util.Set<String> seen = new java.util.HashSet<String>();
        java.util.List<Vod.Stream> uniq = new java.util.ArrayList<Vod.Stream>();
        for (Vod.Stream s : out) {
            String key = s.url.length() > 0 ? s.url : (s.ytId + "|" + s.externalUrl);
            if (key.length() == 0 || !seen.add(key)) continue;
            uniq.add(s);
            if (uniq.size() >= 80) break;
        }
        return uniq;
    }

    /** 阶段1自检：验证 manifest/catalog/meta/stream 四段解析。后台线程调用，结果写 Diag。 */
    static void selfTest() {
        final String base = VodRepo.ADDON_CINEMETA;
        new Thread(new Runnable() {
            public void run() {
                try {
                    Diag.log("[VOD-SELFTEST] 开始 base=" + base);
                    List<Vod.Catalog> cats = catalogs(base);
                    Diag.log("[VOD-SELFTEST] manifest catalogs=" + cats.size()
                            + (cats.isEmpty() ? "" : " 首=" + cats.get(0).type + "/" + cats.get(0).id));
                    if (!cats.isEmpty()) {
                        Vod.Catalog c = cats.get(0);
                        List<Vod.Item> items = catalog(base, c.type, c.id, null);
                        Diag.log("[VOD-SELFTEST] catalog " + c.id + " items=" + items.size()
                                + (items.isEmpty() ? "" : " 首=" + items.get(0).name + " / " + items.get(0).id));
                    }
                    Vod.Item movie = meta(base, Vod.TYPE_MOVIE, "tt0111161");
                    Diag.log("[VOD-SELFTEST] meta movie=" + (movie == null ? "null" : movie.name)
                            + " videos=" + (movie == null ? 0 : movie.videos.size()));
                    Vod.Item series = meta(base, Vod.TYPE_SERIES, "tt0944947");
                    Diag.log("[VOD-SELFTEST] meta series=" + (series == null ? "null" : series.name)
                            + " videos=" + (series == null ? 0 : series.videos.size()));
                    List<Vod.Stream> ss = streams(base, Vod.TYPE_MOVIE, "tt0111161");
                    Diag.log("[VOD-SELFTEST] streams(movie)=" + ss.size() + "（Cinemeta 无 stream，预期 0）");
                    Diag.log("[VOD-SELFTEST] 完成 ✓");
                } catch (Throwable t) {
                    Diag.fail("[VOD-SELFTEST] 异常", t);
                }
            }
        }, "vod-selftest").start();
    }

    /**
     * P3b 自检：jpyy addon 四段协议 + PV provider 仓库 JS 取流。
     * --es vodpvselftest 1 触发；只打日志，不改直播状态、不自动播点播。
     */
    static void selfTestSources() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    final String addon = VodRepo.ADDON_JPY;
                    Diag.log("[VOD-PV-SELFTEST] addon=" + addon);
                    List<Vod.Catalog> cats = catalogs(addon);
                    Diag.log("[VOD-PV-SELFTEST] jpyy catalogs=" + cats.size());
                    if (cats.isEmpty()) throw new Exception("jpyy manifest 无目录");
                    Vod.Catalog c = cats.get(0);
                    List<Vod.Item> items = catalog(addon, c.type, c.id, null);
                    Diag.log("[VOD-PV-SELFTEST] catalog " + c.id + " items=" + items.size());
                    if (items.isEmpty()) throw new Exception("jpyy catalog 无内容");
                    Vod.Item first = items.get(0);
                    Diag.log("[VOD-PV-SELFTEST] first=" + first.name + " / " + first.id);
                    List<Vod.Stream> addonStreams = streams(addon, first.type, first.id);
                    Diag.log("[VOD-PV-SELFTEST] addon streams=" + addonStreams.size());

                    List<VodProviderService.Scraper> ss = VodProviderService.scrapers(VodRepo.PROVIDER_PV);
                    Diag.log("[VOD-PV-SELFTEST] PV scrapers=" + ss.size());
                    List<Vod.Stream> pvJpy = VodProviderService.resolveOne(
                            VodRepo.PROVIDER_PV, first.id, first.type, null, null);
                    Diag.log("[VOD-PV-SELFTEST] provider(jpyy id) streams=" + pvJpy.size()
                            + (pvJpy.isEmpty() ? "" : " 首=" + pvJpy.get(0).name));
                    List<Vod.Stream> pvTrial = VodProviderService.resolveOne(
                            VodRepo.PROVIDER_PV, "tt0111161", Vod.TYPE_MOVIE, null, null);
                    Diag.log("[VOD-PV-SELFTEST] provider(tt0111161) streams=" + pvTrial.size()
                            + (pvTrial.isEmpty() ? "" : " 首=" + pvTrial.get(0).name));
                    List<Vod.Stream> merged = mergedStreams(first, null);
                    Diag.log("[VOD-PV-SELFTEST] merged streams=" + merged.size());
                    Diag.log("[VOD-PV-SELFTEST] 完成 ✓");
                } catch (Throwable t) {
                    Diag.fail("[VOD-PV-SELFTEST] 异常", t);
                }
            }
        }, "vod-pv-selftest").start();
    }

    /**
     * --es vodnettest 1：线路连通性实证。只打印 host+path（不输出 whip 签名值），
     * 用与播放器同源的 Http 链路请求，区分「线路失效」与「VideoView 能力不足」。
     */
    static void selfTestNetwork() {
        new Thread(new Runnable() {
            public void run() {
                Diag.log("[VOD-NET] 开始线路连通性实测");
                try {
                    List<Vod.Catalog> cats = catalogs(VodRepo.ADDON_JPY);
                    Vod.Catalog c = null;
                    for (Vod.Catalog x : cats) if (Vod.TYPE_MOVIE.equals(x.type)) { c = x; break; }
                    if (c == null && !cats.isEmpty()) c = cats.get(0);
                    if (c == null) throw new Exception("jpyy 无 movie 目录");
                    List<Vod.Item> items = catalog(VodRepo.ADDON_JPY, c.type, c.id, null);
                    if (items.isEmpty()) throw new Exception("jpyy 目录为空");
                    Vod.Item it = items.get(0);
                    List<Vod.Stream> ss = streams(VodRepo.ADDON_JPY, it.type, it.id);
                    Diag.log("[VOD-NET] jpyy 实时取票 streams=" + ss.size() + " item=" + it.name);
                    for (int i = 0; i < Math.min(2, ss.size()); i++) probe(ss.get(i), "jpyy#" + i);
                } catch (Throwable t) {
                    Diag.log("[VOD-NET] jpyy 失败 " + t.getClass().getSimpleName() + ": " + t.getMessage());
                }
                try {
                    List<Vod.Stream> ps = VodProviderService.resolveOne(
                            VodRepo.PROVIDER_PV, "tt0111161", Vod.TYPE_MOVIE, null, null);
                    Diag.log("[VOD-NET] provider 实时取流 streams=" + ps.size());
                    for (int i = 0; i < Math.min(2, ps.size()); i++) probe(ps.get(i), "provider#" + i);
                } catch (Throwable t) {
                    Diag.log("[VOD-NET] provider 失败 " + t.getClass().getSimpleName() + ": " + t.getMessage());
                }
                Diag.log("[VOD-NET] 完成");
            }
        }, "vod-nettest").start();
    }

    private static void probe(Vod.Stream s, String tag) {
        if (s == null || s.url == null || s.url.length() == 0) {
            Diag.log("[VOD-NET] " + tag + " 无 URL");
            return;
        }
        Diag.log("[VOD-NET] " + tag + " name=" + s.name + " endpoint=" + safeUrl(s.url)
                + " hdr=" + s.headers + " probeStream=" + probeStream(s));
        try {
            Map<String, String> h = new HashMap<String, String>(headers());
            if (s.headers.length() > 0) {
                for (String part : s.headers.split("\\|")) {
                    int k = part.indexOf(':');
                    if (k > 0) h.put(part.substring(0, k).trim(), part.substring(k + 1).trim());
                }
            }
            byte[] b = Http.get(s.url, h, 12000);
            int n = b == null ? 0 : b.length;
            String head = n == 0 ? "" : new String(b, 0, Math.min(60, n), "UTF-8")
                    .replace("\r", " ").replace("\n", " ");
            Diag.log("[VOD-NET] " + tag + " HTTP 200 bytes=" + n + " head=" + head);
        } catch (Throwable t) {
            Diag.log("[VOD-NET] " + tag + " FAIL " + t.getClass().getSimpleName()
                    + ": " + t.getMessage());
        }
    }

    private static String safeUrl(String u) {
        try {
            java.net.URL x = new java.net.URL(u);
            return x.getProtocol() + "://" + x.getHost() + x.getPath();
        } catch (Throwable t) { return "(invalid)"; }
    }

    /** 单条线路连通性探测：Range 只读前 2KB，避免直链 mp4 整片下载。 */
    static boolean probeStream(Vod.Stream s) {
        if (s == null || s.url == null || s.url.length() == 0) return false;
        try {
            Map<String, String> h = headers();
            h.put("Range", "bytes=0-2047");
            if (s.headers.length() > 0) {
                for (String part : s.headers.split("\\|")) {
                    int k = part.indexOf(':');
                    if (k > 0) h.put(part.substring(0, k).trim(), part.substring(k + 1).trim());
                }
            }
            byte[] b = Http.get(s.url, h, 10000);
            if (b == null || b.length == 0) return false;
            // 只探主清单（Range 限前 2KB）：403 源 IP 拒绝或 HTML 错误页不算可用。
            // 不深挖分片：那会整片下载，白白消耗电视流量；VideoView 的流格式限制另行记录。
            if (s.url.toLowerCase(java.util.Locale.US).contains(".m3u8")) {
                String head = new String(b, 0, Math.min(16, b.length), "UTF-8");
                return head.startsWith("#EXTM3U");
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 并发探测全部线路并把可用线路排到前面；在后台线程调用。 */
    static void probeAndSort(final List<Vod.Stream> list) {
        if (list == null || list.isEmpty()) return;
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(list.size());
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(6);
        for (final Vod.Stream s : list) {
            pool.execute(new Runnable() {
                public void run() {
                    try { s.reachable = probeStream(s) ? 1 : 2; }
                    catch (Throwable t) { s.reachable = 2; }
                    finally { latch.countDown(); }
                }
            });
        }
        try { latch.await(25000, java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (InterruptedException ignore) { Thread.currentThread().interrupt(); }
        pool.shutdownNow();
        java.util.Collections.sort(list, new java.util.Comparator<Vod.Stream>() {
            public int compare(Vod.Stream a, Vod.Stream b) {
                int ka = a.reachable == 1 ? 0 : (a.reachable == 0 ? 1 : 2);
                int kb = b.reachable == 1 ? 0 : (b.reachable == 0 ? 1 : 2);
                return ka - kb;
            }
        });
    }
}
