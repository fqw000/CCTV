package com.cctv.live;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 播放列表（m3u）解析与活动频道表。
 *
 * 内置官方频道是默认播放列表；用户指定第三方列表后，解析结果整体替换
 * Channels.ALL，全应用按同一份频道表工作。自定义频道不走 BK/H5E 取票，
 * 由 LiveProxy 直连 m3u8/TS（可带 ua / referer / 自定义 header）。
 */
final class PlaylistRepo {
    private PlaylistRepo() {}

    interface Cb { void onDone(boolean custom, int count, String error); }

    private static SharedPreferences sp;
    private static final String PREFIX = "pl_cache_";
    private static final int[] PALETTE = {
            0xFFE23B3B, 0xFF2E7BD6, 0xFF8E44AD, 0xFF16A085, 0xFFE67E22, 0xFFD35400,
            0xFFC0392B, 0xFF4A6B3A, 0xFFB03A5B, 0xFF2C7873, 0xFF3F51B5, 0xFF9C6B2F,
            0xFF5D4037, 0xFFC62828, 0xFFF9A825, 0xFF7B1FA2, 0xFF00838F, 0xFF558B2F
    };

    private static final Map<String, String> URLS = new HashMap<String, String>();
    private static final Map<String, String> HEADERS = new HashMap<String, String>();
    private static String activeUrl = "builtin://official";

    static void init(Context c) {
        sp = c.getSharedPreferences("cctv_playlists", Context.MODE_PRIVATE);
        Sources.Playlist p = Sources.currentPlaylist();
        activeUrl = p.url == null ? "" : p.url;
        if (!isBuiltin(p)) {
            List<Channels.Ch> cached = fromCache(activeUrl);
            if (cached != null && !cached.isEmpty()) apply(cached, p);
        }
    }

    static boolean isBuiltin(Sources.Playlist p) {
        if (p == null || p.url == null || p.url.length() == 0) return true;
        // V10.35：判定只看 URL，不看 p.builtin 标记。
        // Sources 里 IPTVFlow 虽标记 builtin=true（语义=系统预置不可删除），
        // 但它带真实 m3u URL，必须走第三方解析叠加频道；原实现因 p.builtin=true
        // 误判为内置，reload 走 resetBuiltin() 只剩 52 路，第三方列表从未真正生效。
        if (p.url.startsWith("builtin:")) return true;
        return false;
    }

    /** 切列表或启动时调用；异步拉取，回调回主线程由调用方处理。 */
    static void reload(final Cb cb) {
        final Sources.Playlist p = Sources.currentPlaylist();
        activeUrl = p.url == null ? "" : p.url;
        URLS.clear(); HEADERS.clear();
        if (isBuiltin(p)) {
            Channels.resetBuiltin();
            if (cb != null) cb.onDone(false, Channels.ALL.size(), null);
            return;
        }
        List<Channels.Ch> cached = fromCache(activeUrl);
        if (cached != null && !cached.isEmpty()) {
            apply(cached, p);
            if (cb != null) cb.onDone(true, Channels.ALL.size(), null);
        }
        final String url = Sources.applyRawProxy(activeUrl);
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                List<Channels.Ch> parsed = null;
                try {
                    Map<String, String> h = new HashMap<String, String>();
                    h.put("User-Agent", Sources.globalUa());
                    String body = Cctv.httpGet(url, h, 20000);
                    if (body == null || body.length() < 32) err = "播放列表为空或不可达";
                    else parsed = parse(body);
                    if (parsed != null && parsed.isEmpty()) err = "播放列表无有效频道";
                } catch (Throwable t) {
                    err = t.getClass().getSimpleName()
                            + (t.getMessage() == null ? "" : ": " + t.getMessage());
                }
                final List<Channels.Ch> got = parsed;
                final String errF = err;
                if (got != null && !got.isEmpty()) {
                    toCache(activeUrl, got);
                    android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                    h.post(new Runnable() {
                        public void run() {
                            apply(got, p);
                            if (cb != null) cb.onDone(true, Channels.ALL.size(), null);
                        }
                    });
                } else if (cb != null) {
                    android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                    h.post(new Runnable() {
                        public void run() { cb.onDone(true, Channels.ALL.size(), errF); }
                    });
                }
            }
        }, "playlist-load").start();
    }

    private static void apply(List<Channels.Ch> list, Sources.Playlist p) {
        String group = headerOf(p, "group-title", "");
        Set<String> cats = new LinkedHashSet<String>();
        // V10.33：内置央视频道作为基线保留（走 BK/H5E 独家链路），第三方频道叠加在后（走直连）。
        // 这样一份 ALL 同时承载"央视增强 + 通用 IPTV"，取流层按 Ch.custom 自动分流。
        List<Channels.Ch> merged = new ArrayList<Channels.Ch>();
        Set<String> keys = new LinkedHashSet<String>();
        List<Channels.Ch> builtin = Channels.builtinList();
        for (int i = 0; i < builtin.size(); i++) {
            Channels.Ch c = builtin.get(i);
            merged.add(c);
            keys.add(c.key);
            if (!Channels.CAT_FAV.equals(c.cat) && !Channels.CAT_ALL.equals(c.cat)) cats.add(c.cat);
        }
        // 第三方频道编号接续内置；key 若与内置撞车则加后缀，避免覆盖内置取流映射。
        int no = merged.size();
        for (int i = 0; i < list.size(); i++) {
            Channels.Ch c = list.get(i);
            String key = c.key;
            int dup = 1;
            while (keys.contains(key)) key = c.key + "_x" + (++dup);
            merged.add(new Channels.Ch(++no, key, c.name, c.tag, c.cat, c.color,
                    c.logo, c.stream, c.epgId, true));
            keys.add(key);
            cats.add(c.cat);
        }
        cats.add(Channels.CAT_FAV);
        cats.add(Channels.CAT_ALL);
        Channels.setActive(merged, cats.toArray(new String[0]));
        String hdr = buildHeaders(p);
        for (int i = 0; i < merged.size(); i++) {
            Channels.Ch c = merged.get(i);
            if (!c.custom) continue;
            URLS.put(c.key, c.stream);
            if (hdr.length() > 0) HEADERS.put(c.key, hdr);
        }
        Diag.log("播放列表 " + p.name + "：内置 " + builtin.size() + " + 第三方 " + list.size()
                + " = " + merged.size() + " 路" + (group.length() > 0 ? " / " + group : ""));
    }

    private static String buildHeaders(Sources.Playlist p) {
        StringBuilder sb = new StringBuilder();
        appendHeader(sb, "User-Agent", p.ua);
        appendHeader(sb, "Referer", p.referer);
        if (p.headers != null && p.headers.length() > 0) {
            String[] parts = p.headers.split("\\|");
            for (String s : parts) if (s.trim().length() > 0) {
                if (sb.length() > 0) sb.append('|');
                sb.append(s.trim());
            }
        }
        return sb.toString();
    }

    private static void appendHeader(StringBuilder sb, String k, String v) {
        if (v == null || v.length() == 0) return;
        if (sb.length() > 0) sb.append('|');
        sb.append(k).append(": ").append(v);
    }

    private static String headerOf(Sources.Playlist p, String key, String def) {
        String all = buildHeaders(p);
        // 播放列表自身的 group-title 不来自 header，保留接口以便将来扩展
        return def;
    }

    static String urlOf(String key) { return URLS.get(key); }
    static String headersOf(String key) { return HEADERS.get(key); }
    static boolean custom(String key) {
        Channels.Ch c = Channels.byKey(key);
        return c != null && c.custom;
    }
    static String activeUrl() { return activeUrl; }

    /* ==================== m3u 解析 ==================== */

    static List<Channels.Ch> parse(String body) {
        List<Channels.Ch> out = new ArrayList<Channels.Ch>();
        String[] lines = body.split("\\r?\\n");
        String attrs = null, name = null;
        Set<String> used = new LinkedHashSet<String>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.length() == 0) continue;
            if (line.startsWith("#EXTINF:")) {
                String rest = line.substring(8);
                int comma = rest.lastIndexOf(',');
                attrs = comma >= 0 ? rest.substring(0, comma) : rest;
                name = comma >= 0 ? rest.substring(comma + 1).trim() : "";
            } else if (!line.startsWith("#") && attrs != null) {
                String id = attr(attrs, "tvg-id");
                String tvgName = attr(attrs, "tvg-name");
                String logo = attr(attrs, "tvg-logo");
                String group = attr(attrs, "group-title");
                String display = name != null && name.length() > 0 ? name
                        : (tvgName != null && tvgName.length() > 0 ? tvgName : "频道" + (out.size() + 1));
                String epg = id != null && id.length() > 0 ? id
                        : (tvgName != null && tvgName.length() > 0 ? tvgName : display);
                String base = id != null && id.length() > 0 ? id : display;
                String key = slug(base);
                int dup = 1;
                while (used.contains(key)) key = slug(base) + "_" + (++dup);
                used.add(key);
                String cat = categoryOf(group, display);
                int no = out.size() + 1;
                out.add(new Channels.Ch(no, key, display, shortTag(display), cat,
                        PALETTE[(no - 1) % PALETTE.length], logo, line, epg, true));
                attrs = null; name = null;
            }
        }
        return out;
    }

    private static String categoryOf(String group, String name) {
        String g = group == null ? "" : group.toLowerCase();
        String n = name == null ? "" : name.toLowerCase();
        if (g.contains("央视") || g.contains("cctv") || n.startsWith("cctv")) return Channels.CAT_CN;
        if (g.contains("卫视")) return Channels.CAT_WS;
        if (g.contains("4k") || g.contains("8k") || g.contains("高清") || g.contains("uhd")) return Channels.CAT_UHD;
        if (g.contains("国际") || g.contains("international")) return Channels.CAT_INTL;
        if (group != null && group.length() > 0 && group.length() <= 12) return group;
        return Channels.CAT_OTHER;
    }

    private static String shortTag(String name) {
        if (name == null) return "";
        String s = name.trim();
        int i = s.indexOf(' ');
        return i > 0 ? s.substring(0, i) : s;
    }

    private static String slug(String s) {
        if (s == null) return "ch";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '-') b.append(Character.toLowerCase(c));
        }
        return b.length() == 0 ? "ch" : b.toString();
    }

    private static String attr(String attrs, String key) {
        if (attrs == null) return "";
        int i = attrs.indexOf(key + "=");
        if (i < 0) return "";
        int a = i + key.length() + 1;
        if (a >= attrs.length()) return "";
        char q = attrs.charAt(a);
        if (q != '"' && q != '\'') {
            int e = a;
            while (e < attrs.length() && !Character.isWhitespace(attrs.charAt(e))) e++;
            return attrs.substring(a, e).trim();
        }
        int e = attrs.indexOf(q, a + 1);
        return e < 0 ? "" : attrs.substring(a + 1, e).trim();
    }

    /* ==================== 缓存 ==================== */

    private static String cacheKey(String url) {
        int h = url == null ? 0 : url.hashCode();
        return PREFIX + Integer.toHexString(Math.abs(h));
    }

    private static List<Channels.Ch> fromCache(String url) {
        if (sp == null || url == null) return null;
        String s = sp.getString(cacheKey(url), null);
        if (s == null) return null;
        try {
            JSONArray a = new JSONArray(s);
            List<Channels.Ch> out = new ArrayList<Channels.Ch>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Channels.Ch(
                        o.optInt("no", i + 1), o.optString("k"), o.optString("n"),
                        o.optString("t"), o.optString("c"), o.optInt("col", PALETTE[i % PALETTE.length]),
                        o.optString("l"), o.optString("u"), o.optString("e"), true));
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void toCache(String url, List<Channels.Ch> list) {
        if (sp == null) return;
        try {
            JSONArray a = new JSONArray();
            for (Channels.Ch c : list) {
                JSONObject o = new JSONObject();
                o.put("no", c.no); o.put("k", c.key); o.put("n", c.name);
                o.put("t", c.tag); o.put("c", c.cat); o.put("col", c.color);
                o.put("l", c.logo); o.put("u", c.stream); o.put("e", c.epgId);
                a.put(o);
            }
            sp.edit().putString(cacheKey(url), a.toString()).apply();
        } catch (Throwable ignore) {}
    }

    static void clearCache() {
        if (sp == null) return;
        android.content.SharedPreferences.Editor ed = sp.edit();
        Map<String, ?> all = sp.getAll();
        for (String k : all.keySet()) if (k.startsWith(PREFIX)) ed.remove(k);
        ed.apply();
        URLS.clear(); HEADERS.clear();
        Channels.resetBuiltin();
    }
}
