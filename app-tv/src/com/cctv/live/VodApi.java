package com.cctv.live;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Stremio addon 协议：URL 拼装 + 纯 JSON 解析（VOD-P1）。不发网络、不缓存、不碰 UI。
 *
 * 网络与缓存由 VodService 统一负责（Http.get 支持 307 重定向 / HTTPDNS / UA）。
 * CCTV 实测兼容点：
 *  - Cinemeta manifest id 为 com.linvo.cinemeta；catalog 走 307 跟随。
 *  - series.videos 真实字段 number/firstAired，协议名 episode/released → 双读。
 *  - season=0 为特辑，保留由 UI 单列。
 *  - stream.behaviorHints.proxyHeaders.request → headers 串（"K: V|..."）。
 */
final class VodApi {
    private VodApi() {}

    /** base 归一：去尾斜杠，兼容用户粘贴带 / 的地址。 */
    static String normalizeBase(String url) {
        if (url == null) return "";
        String u = url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (UnsupportedEncodingException e) { return s == null ? "" : s; }
    }

    static String manifestUrl(String base) { return normalizeBase(base) + "/manifest.json"; }

    static String catalogUrl(String base, String type, String catalogId, String search) {
        StringBuilder u = new StringBuilder(normalizeBase(base))
                .append("/catalog/").append(enc(type)).append('/').append(enc(catalogId));
        if (search != null && search.trim().length() > 0) u.append("/search=").append(enc(search.trim()));
        return u.append(".json").toString();
    }

    static String metaUrl(String base, String type, String id) {
        return normalizeBase(base) + "/meta/" + enc(type) + "/" + enc(id) + ".json";
    }

    static String streamUrl(String base, String type, String id) {
        return normalizeBase(base) + "/stream/" + enc(type) + "/" + enc(id) + ".json";
    }

    /** VOD-P4/Stremio：字幕资源 /subtitles/{type}/{id}.json。 */
    static String subtitlesUrl(String base, String type, String id) {
        return normalizeBase(base) + "/subtitles/" + enc(type) + "/" + enc(id) + ".json";
    }

    /** 字幕 JSON → 轨道列表；langs 可含 srt/vtt  capsules，只保留有 url 的。 */
    static List<Vod.Subtitle> parseSubtitles(String json, String base) throws Exception {
        List<Vod.Subtitle> out = new ArrayList<Vod.Subtitle>();
        if (json == null) return out;
        JSONObject root;
        try { root = new JSONObject(json); }
        catch (Throwable t) { return out; }
        JSONArray arr = root.optJSONArray("subtitles");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String url = str(o, "url");
            if (url.length() == 0) continue;
            Vod.Subtitle s = new Vod.Subtitle();
            s.url = url;
            s.lang = firstStr(o, "lang", "language");
            s.label = firstStr(o, "label", "lang");
            s.id = s.label + "|" + url;
            s.sourceUrl = normalizeBase(base);
            out.add(s);
        }
        return out;
    }

    private static String str(JSONObject o, String key) {
        if (o == null) return "";
        Object v = o.opt(key);
        return v == null ? "" : String.valueOf(v);
    }

    private static String firstStr(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = str(o, k);
            if (v != null && v.length() > 0) return v;
        }
        return "";
    }

    private static int optInt(JSONObject o, String key, int def) {
        Object v = o == null ? null : o.opt(key);
        if (v == null) return def;
        try { return Integer.parseInt(String.valueOf(v)); }
        catch (NumberFormatException e) { return def; }
    }

    /** manifest JSON → 目录入口列表；只保留 movie/series。 */
    static List<Vod.Catalog> parseCatalogs(String json) throws Exception {
        JSONObject m = new JSONObject(json);
        List<Vod.Catalog> out = new ArrayList<Vod.Catalog>();
        JSONArray arr = m.optJSONArray("catalogs");
        if (arr == null) {
            Vod.Catalog c = new Vod.Catalog();
            c.type = Vod.TYPE_MOVIE; c.id = "top"; c.name = "热门";
            out.add(c);
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String type = str(o, "type");
            if (!Vod.TYPE_MOVIE.equals(type) && !Vod.TYPE_SERIES.equals(type)) continue;
            Vod.Catalog c = new Vod.Catalog();
            c.type = type;
            c.id = str(o, "id");
            c.name = firstStr(o, "name", "id");
            if (c.id.length() > 0) out.add(c);
        }
        return out;
    }

    /** catalog JSON → Item 卡片列表。 */
    static List<Vod.Item> parseCatalog(String json, String base) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONArray arr = root.optJSONArray("metas");
        List<Vod.Item> out = new ArrayList<Vod.Item>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Vod.Item it = parsePreview(o);
            if (it.id.length() > 0) { it.addonUrl = normalizeBase(base); out.add(it); }
        }
        return out;
    }

    /** meta JSON → 详情 + videos[]。 */
    static Vod.Item parseMeta(String json, String base) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONObject o = root.optJSONObject("meta");
        if (o == null) return null;
        Vod.Item it = parsePreview(o);
        it.addonUrl = normalizeBase(base);
        it.backdrop = firstStr(o, "background", "poster");
        it.logo = str(o, "logo");
        it.runtime = str(o, "runtime");
        JSONArray vs = o.optJSONArray("videos");
        if (vs != null) {
            for (int i = 0; i < vs.length(); i++) {
                JSONObject v = vs.optJSONObject(i);
                if (v == null) continue;
                Vod.Video vv = new Vod.Video();
                vv.id = str(v, "id");
                vv.title = firstStr(v, "title", "name");
                vv.released = firstStr(v, "released", "firstAired");
                vv.thumbnail = str(v, "thumbnail");
                vv.overview = firstStr(v, "overview", "description");
                vv.season = optInt(v, "season", -1);
                vv.episode = optInt(v, "episode", -1);
                if (vv.episode < 0) vv.episode = optInt(v, "number", -1);
                if (vv.id.length() > 0) it.videos.add(vv);
            }
        }
        return it;
    }

    /** stream JSON → 线路列表。容错：addon 不支持 stream 资源时常返回 HTML 错误页，视为空线路。 */
    static List<Vod.Stream> parseStreams(String json, String base) throws Exception {
        List<Vod.Stream> out = new ArrayList<Vod.Stream>();
        if (json == null) return out;
        JSONObject root;
        try { root = new JSONObject(json); }
        catch (Throwable t) { return out; }   // 非 JSON（HTML 错误页）→ 空线路，不打断聚合
        JSONArray arr = root.optJSONArray("streams");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Vod.Stream s = new Vod.Stream();
            s.url = str(o, "url");
            s.ytId = str(o, "ytId");
            s.externalUrl = str(o, "externalUrl");
            // Stremio 语义：name=addon 名、title=线路清晰度；jpyy 实测如此。
            // 优先 title，避免选择器里所有线路都显示成一长串片名。
            s.name = firstStr(o, "title", "name");
            s.description = firstStr(o, "description", "name");
            s.addonUrl = normalizeBase(base);
            JSONObject hints = o.optJSONObject("behaviorHints");
            if (hints != null) {
                s.notWebReady = hints.optBoolean("notWebReady", false);
                JSONObject proxy = hints.optJSONObject("proxyHeaders");
                if (proxy != null) {
                    JSONObject req = proxy.optJSONObject("request");
                    if (req != null) s.headers = joinHeaders(req);
                }
            }
            if (s.url.length() > 0 || s.ytId.length() > 0 || s.externalUrl.length() > 0) out.add(s);
        }
        return out;
    }

    private static String joinHeaders(JSONObject req) {
        StringBuilder b = new StringBuilder();
        JSONArray names = req.names();
        if (names == null) return "";
        for (int i = 0; i < names.length(); i++) {
            String k = names.optString(i);
            String v = str(req, k);
            if (k.length() == 0 || v.length() == 0) continue;
            if (b.length() > 0) b.append('|');
            b.append(k).append(": ").append(v);
        }
        return b.toString();
    }

    private static Vod.Item parsePreview(JSONObject o) {
        Vod.Item it = new Vod.Item();
        it.id = str(o, "id");
        it.type = str(o, "type");
        it.name = firstStr(o, "name", "title");
        it.poster = str(o, "poster");
        it.releaseInfo = str(o, "releaseInfo");
        it.rating = str(o, "imdbRating");
        it.description = str(o, "description");
        JSONArray g = o.optJSONArray("genres");
        if (g != null) for (int i = 0; i < g.length(); i++) {
            String s = g.optString(i);
            if (s != null && s.length() > 0) it.genres.add(s);
        }
        return it;
    }
}
