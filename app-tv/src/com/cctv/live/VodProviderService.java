package com.cctv.live;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * VOD-P3b：nuvio provider 仓库（PV）解析门面。
 *
 * 仓库不是 HTTP JSON API：manifest.json 只声明 scrapers[]，真正的取流脚本由客户端
 * QuickJS 执行（见 {@link VodJs}）。本类负责：
 *   1. 拉 manifest / provider 脚本并按 URL 缓存（与 Stremio addon 共用 VodRepo 分级缓存）；
 *   2. 按 supportedTypes 过滤，调用 getStreams(id, type, season, episode)；
 *   3. 把 provider 的流对象归一成 {@link Vod.Stream}，与 addon 线路合流。
 *
 * 全部为同步方法，调用方必须在后台线程执行；不触碰直播播放器状态机。
 */
final class VodProviderService {
    private VodProviderService() {}

    private static final int TIMEOUT = 15000;
    private static final int MAX_STREAMS = 80;

    static final class Scraper {
        String id = "";
        String name = "";
        String filename = "";
        boolean enabled = true;
        List<String> types = new ArrayList<String>();
    }

    private static Map<String, String> headers() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", Sources.globalUa());
        return h;
    }

    /** 等待 QuickJS 引擎就绪（onCreate 已后台惰性初始化；这里只做有界等待）。 */
    private static boolean waitEngine() {
        for (int i = 0; i < 100 && !VodJs.isReady(); i++) {
            try { Thread.sleep(100); } catch (InterruptedException ignore) { break; }
        }
        if (!VodJs.isReady()) {
            Diag.log("VodProvider QuickJS 未就绪: " + VodJs.initError());
            return false;
        }
        return true;
    }

    /** 播放列表 manifest → scrapers[]。缓存 24h（与 addon manifest 同一层）。 */
    static List<Scraper> scrapers(String base) throws Exception {
        String b = VodApi.normalizeBase(base);
        String key = "pv-manifest|" + b;
        String raw = VodRepo.cacheGet(VodRepo.Kind.MANIFEST, key);
        if (raw == null) {
            byte[] body = Http.get(VodApi.manifestUrl(b), headers(), TIMEOUT);
            if (body == null || body.length == 0) throw new Exception("空 provider manifest: " + b);
            raw = new String(body, "UTF-8");
            VodRepo.cachePut(VodRepo.Kind.MANIFEST, key, raw);
        }
        JSONObject root = new JSONObject(raw);
        JSONArray arr = root.optJSONArray("scrapers");
        List<Scraper> out = new ArrayList<Scraper>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Scraper s = new Scraper();
            s.id = str(o, "id");
            s.name = firstStr(o, "name", "id");
            s.filename = firstStr(o, "filename", "file");
            s.enabled = o.optBoolean("enabled", true);
            JSONArray ts = o.optJSONArray("supportedTypes");
            if (ts != null) for (int j = 0; j < ts.length(); j++) s.types.add(String.valueOf(ts.opt(j)));
            if (s.filename.length() > 0) out.add(s);
        }
        return out;
    }

    /** 取单个 provider 脚本源码，缓存 24h；脚本远小于 1MB。 */
    static String script(String base, String filename) throws Exception {
        String b = VodApi.normalizeBase(base);
        String path = "/" + (filename.startsWith("/") ? filename.substring(1) : filename);
        String key = "pv-script|" + b + path;
        String raw = VodRepo.cacheGet(VodRepo.Kind.MANIFEST, key);
        if (raw == null) {
            byte[] body = Http.get(b + path, headers(), TIMEOUT);
            if (body == null || body.length == 0) throw new Exception("空 provider 脚本: " + path);
            raw = new String(body, "UTF-8");
            VodRepo.cachePut(VodRepo.Kind.MANIFEST, key, raw);
        }
        return raw;
    }

    /** 所有已启用 provider 仓库的线路合流（后台线程调用）。 */
    static List<Vod.Stream> resolveAll(String id, String type, Integer season, Integer ep) {
        List<Vod.Stream> out = new ArrayList<Vod.Stream>();
        List<Vod.Source> repos = VodRepo.providers();
        for (Vod.Source repo : repos) {
            if (!repo.enabled) continue;
            try { out.addAll(resolveOne(repo.url, id, type, season, ep)); }
            catch (Throwable t) { Diag.log("VodProvider " + repo.name + " 失败: " + brief(t)); }
        }
        return dedupe(out);
    }

    /** 单个仓库的全部 scraper 线路（自检也用它做分源计数）。 */
    static List<Vod.Stream> resolveOne(String base, String id, String type,
                                       Integer season, Integer ep) throws Exception {
        List<Vod.Stream> out = new ArrayList<Vod.Stream>();
        if (!waitEngine()) return out;
        String b = VodApi.normalizeBase(base);
        List<Scraper> list = scrapers(b);
        String providerType = Vod.TYPE_SERIES.equals(type) ? "tv" : "movie";
        for (Scraper s : list) {
            if (!s.enabled || !supports(s, type)) continue;
            try {
                String source = script(b, s.filename);
                String json = VodJs.callProvider(source, id, providerType, season, ep);
                out.addAll(parse(json, b + "/" + s.filename, s.id));
            } catch (Throwable t) {
                Diag.log("VodProvider scraper " + s.name + " 失败: " + brief(t));
            }
        }
        return dedupe(out);
    }

    private static boolean supports(Scraper s, String type) {
        if (s.types.isEmpty()) return true;
        for (String t : s.types) {
            if (type.equalsIgnoreCase(t)) return true;
            if (Vod.TYPE_SERIES.equals(type) && ("tv".equalsIgnoreCase(t) || "show".equalsIgnoreCase(t))) return true;
        }
        return false;
    }

    /** provider 流对象 → Vod.Stream；过滤诊断流（URL 不是 http(s) 的一律丢弃）。 */
    static List<Vod.Stream> parse(String json, String origin, String defaultProviderId) {
        List<Vod.Stream> out = new ArrayList<Vod.Stream>();
        if (json == null) return out;
        JSONArray arr;
        try { arr = new JSONArray(json); }
        catch (Throwable t) {
            Diag.log("VodProvider 非数组返回: " + (json.length() > 160 ? json.substring(0, 160) : json));
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String url = str(o, "url");
            if (!url.startsWith("http://") && !url.startsWith("https://")) continue;
            Vod.Stream s = new Vod.Stream();
            String quality = firstStr(o, "quality", "resolution");
            String title = firstStr(o, "title", "name");
            s.name = title.length() > 0 ? title : quality;
            s.url = url;
            s.description = firstStr(o, "description", "name") + (str(o, "size").length() > 0 ? " · " + str(o, "size") : "");
            s.ytId = str(o, "ytId");
            s.externalUrl = str(o, "externalUrl");
            s.providerId = firstStr(o, "provider", defaultProviderId);
            s.addonUrl = origin;
            JSONObject hj = o.optJSONObject("headers");
            if (hj != null) s.headers = joinHeaders(hj);
            out.add(s);
        }
        return out;
    }

    private static List<Vod.Stream> dedupe(List<Vod.Stream> in) {
        List<Vod.Stream> out = new ArrayList<Vod.Stream>();
        Set<String> seen = new HashSet<String>();
        for (Vod.Stream s : in) {
            String key = s.url.length() > 0 ? s.url : (s.ytId + "|" + s.externalUrl);
            if (key.length() == 0 || !seen.add(key)) continue;
            out.add(s);
            if (out.size() >= MAX_STREAMS) break;
        }
        return out;
    }

    private static String joinHeaders(JSONObject o) {
        StringBuilder b = new StringBuilder();
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            String v = str(o, k);
            if (k.length() == 0 || v.length() == 0) continue;
            if (b.length() > 0) b.append('|');
            b.append(k).append(": ").append(v);
        }
        return b.toString();
    }

    private static String str(JSONObject o, String key) {
        if (o == null) return "";
        Object v = o.opt(key);
        return v == null ? "" : String.valueOf(v);
    }

    private static String firstStr(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = str(o, k);
            if (v.length() > 0) return v;
        }
        return "";
    }

    private static String brief(Throwable t) {
        String m = t.getMessage();
        if (m != null && m.length() > 160) m = m.substring(0, 160);
        return t.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }
}
