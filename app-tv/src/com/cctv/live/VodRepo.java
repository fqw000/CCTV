package com.cctv.live;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 点播仓库（VOD-P1）：addon 源配置、分级缓存、观看进度。
 *
 * 设计沿用项目既有约定：
 *  - 源配置存 SharedPreferences（cctv_vod，与直播 cctv_sources 隔离），JSON 数组，键名短。
 *  - 缓存两级：内存 LRU（无 TTL，命中即用）+ 磁盘 JSON（cache/vod，重启可复用）；
 *    TTL 分层在 VodCache 内实现：manifest/catalog 长、meta 中、stream 短。
 *  - 全部静态无 AndroidX、API23 兼容；异步线程 + 主线程回调，与 LogoRepo 同风格。
 */
final class VodRepo {
    private VodRepo() {}

    interface Cb<T> { void onDone(T value, String error); }

    private static SharedPreferences sp;
    private static File cacheDir;
    private static final String KEY_SOURCES = "vod_sources";
    private static final String KEY_PROVIDERS = "vod_providers";
    private static final String KEY_SEL = "vod_sel";
    private static final String KEY_PROGRESS = "vod_progress";
    private static final String KEY_FAV = "vod_fav";

    /** 内置元数据 addon：Cinemeta（官方 movie/series catalog，无 stream，需另加 stream addon）。 */
    static final String ADDON_CINEMETA = "https://v3-cinemeta.strem.io";
    /** P3b 实测 addon：jpyy（movie/series catalog + m3u8 stream，带可选配置）。 */
    static final String ADDON_JPY = "https://jpyy.wangqifei.eu.org";
    /** P3b 实测 provider 仓库：nuvio scrapers manifest + providers/*.js。 */
    static final String PROVIDER_PV = "https://pv.wangqifei.eu.org";

    static void init(Context c) {
        sp = c.getSharedPreferences("cctv_vod", Context.MODE_PRIVATE);
        cacheDir = new File(c.getCacheDir(), "vod");
        if (!cacheDir.exists()) cacheDir.mkdirs();
    }

    /* ==================== 源配置 ==================== */

    static List<Vod.Source> sources() {
        return loadSources(KEY_SOURCES, false);
    }

    /** P3b：provider 仓库（nuvio scrapers）与 Stremio addon 分开存、分开选。 */
    static List<Vod.Source> providers() {
        return loadSources(KEY_PROVIDERS, true);
    }

    private static List<Vod.Source> loadSources(String key, boolean providerKind) {
        List<Vod.Source> out = new ArrayList<Vod.Source>();
        String s = sp.getString(key, null);
        if (s != null) {
            try {
                JSONArray a = new JSONArray(s);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Vod.Source src = new Vod.Source(o.optString("n", ""), o.optString("u", ""),
                            o.optBoolean("b", false));
                    src.enabled = o.optBoolean("e", true);
                    src.provider = o.optInt("k", 0) == 1;
                    if (src.provider == providerKind && src.url.length() > 0) out.add(src);
                }
            } catch (Throwable ignore) {}
        }
        // 内置测试源：jpyy 提供实际 stream；Cinemeta 保留为元数据补充。
        Vod.Source[] builtins = providerKind
                ? new Vod.Source[]{ new Vod.Source("PV provider 仓库", PROVIDER_PV, true) }
                : new Vod.Source[]{
                        new Vod.Source("jpyy 金牌影视", ADDON_JPY, true),
                        new Vod.Source("Cinemeta 影视元数据", ADDON_CINEMETA, true) };
        for (Vod.Source b : builtins) {
            b.provider = providerKind;
            boolean exists = false;
            for (Vod.Source x : out) if (b.url.equals(x.url)) { exists = true; break; }
            if (!exists) out.add(b);
        }
        return out;
    }

    static void saveSources(List<Vod.Source> list) {
        // VOD-P4：按 URL 定位当前生效源，增删后索引不串位（内置源编辑后也保持指向）
        Vod.Source cur = null;
        List<Vod.Source> old = sources();
        int oi = sel();
        if (oi >= 0 && oi < old.size()) cur = old.get(oi);
        saveList(KEY_SOURCES, list);
        if (cur != null) {
            int idx = indexOfUrl(list, cur.url);
            if (idx >= 0) sel(idx);
        }
    }
    static void saveProviders(List<Vod.Source> list) { saveList(KEY_PROVIDERS, list); }

    private static int indexOfUrl(List<Vod.Source> list, String url) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).url.equals(url)) return i;
        return -1;
    }

    /** VOD-P4：新增源；providerKind=true 写入 provider 仓库，否则写 addon。 */
    static void addSource(String name, String url, boolean providerKind) {
        List<Vod.Source> l = providerKind ? providers() : sources();
        Vod.Source s = new Vod.Source(name, url, false);
        s.provider = providerKind;
        l.add(s);
        if (providerKind) saveProviders(l); else saveSources(l);
    }

    private static void saveList(String key, List<Vod.Source> list) {
        try {
            JSONArray a = new JSONArray();
            for (Vod.Source s : list) {
                JSONObject o = new JSONObject();
                o.put("n", s.name); o.put("u", s.url);
                o.put("b", s.builtin); o.put("e", s.enabled);
                o.put("k", s.provider ? 1 : 0);
                a.put(o);
            }
            sp.edit().putString(key, a.toString()).apply();
        } catch (Throwable ignore) {}
    }

    static int sel() { return sp.getInt(KEY_SEL, 0); }
    static void sel(int i) { sp.edit().putInt(KEY_SEL, i).apply(); }

    static Vod.Source currentSource() {
        List<Vod.Source> l = sources();
        int i = sel();
        if (i < 0 || i >= l.size()) i = 0;
        // VOD-P4：停用的源不再被选为发现页生效源，自动回退到第一个启用源
        if (!l.get(i).enabled) {
            for (int k = 0; k < l.size(); k++) if (l.get(k).enabled) { i = k; break; }
        }
        return l.get(i);
    }

    /* ==================== 观看进度 ==================== */

    private static String progressKey(String itemId, String videoId) {
        return itemId + "|" + (videoId == null ? "" : videoId);
    }

    static void saveProgress(String itemId, String videoId, long pos, long dur, boolean watched) {
        try {
            JSONObject m = new JSONObject(sp.getString(KEY_PROGRESS, "{}"));
            JSONObject p = new JSONObject();
            p.put("p", pos); p.put("d", dur); p.put("w", watched);
            m.put(progressKey(itemId, videoId), p);
            sp.edit().putString(KEY_PROGRESS, m.toString()).apply();
        } catch (Throwable ignore) {}
    }

    static Vod.Progress getProgress(String itemId, String videoId) {
        Vod.Progress out = new Vod.Progress();
        out.itemId = itemId; out.videoId = videoId == null ? "" : videoId;
        try {
            JSONObject m = new JSONObject(sp.getString(KEY_PROGRESS, "{}"));
            JSONObject p = m.optJSONObject(progressKey(itemId, videoId));
            if (p != null) {
                out.positionMs = p.optLong("p", 0);
                out.durationMs = p.optLong("d", 0);
                out.watched = p.optBoolean("w", false);
            }
        } catch (Throwable ignore) {}
        return out;
    }

    static void clearProgress() { sp.edit().putString(KEY_PROGRESS, "{}").apply(); }

    /* ==================== 收藏 ==================== */

    static List<Vod.Item> favorites() {
        List<Vod.Item> out = new ArrayList<Vod.Item>();
        try {
            JSONArray a = new JSONArray(sp.getString(KEY_FAV, "[]"));
            for (int i = 0; i < a.length(); i++) out.add(decodeItem(a.optJSONObject(i)));
        } catch (Throwable ignore) {}
        return out;
    }

    static boolean isFavorite(String id) {
        if (id == null || id.length() == 0) return false;
        try {
            JSONArray a = new JSONArray(sp.getString(KEY_FAV, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && id.equals(o.optString("id"))) return true;
            }
        } catch (Throwable ignore) {}
        return false;
    }

    /** 收藏 / 取消收藏，返回切换后是否处于收藏态。 */
    static boolean toggleFavorite(Vod.Item it) {
        if (it == null || it.id.length() == 0) return false;
        List<Vod.Item> l = favorites();
        boolean on = false;
        int hit = -1;
        for (int i = 0; i < l.size(); i++) if (it.id.equals(l.get(i).id)) { hit = i; break; }
        if (hit >= 0) l.remove(hit);
        else { l.add(it); on = true; }
        try {
            JSONArray a = new JSONArray();
            for (Vod.Item x : l) a.put(encodeItem(x));
            sp.edit().putString(KEY_FAV, a.toString()).apply();
        } catch (Throwable ignore) {}
        return on;
    }

    private static JSONObject encodeItem(Vod.Item it) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", it.id); o.put("t", it.type); o.put("n", it.name);
            o.put("p", it.poster); o.put("b", it.backdrop);
            o.put("r", it.releaseInfo); o.put("rt", it.runtime);
            o.put("sc", it.rating); o.put("d", it.description);
            o.put("a", it.addonUrl);
            JSONArray gs = new JSONArray();
            for (String g : it.genres) gs.put(g);
            o.put("g", gs);
            JSONArray vs = new JSONArray();
            for (Vod.Video v : it.videos) {
                JSONObject x = new JSONObject();
                x.put("id", v.id); x.put("t", v.title); x.put("s", v.season);
                x.put("e", v.episode); x.put("rel", v.released);
                vs.put(x);
            }
            o.put("v", vs);
        } catch (Throwable ignore) {}
        return o;
    }

    private static Vod.Item decodeItem(JSONObject o) {
        Vod.Item it = new Vod.Item();
        if (o == null) return it;
        it.id = o.optString("id");
        it.type = o.optString("t");
        it.name = o.optString("n");
        it.poster = o.optString("p");
        it.backdrop = o.optString("b");
        it.releaseInfo = o.optString("r");
        it.runtime = o.optString("rt");
        it.rating = o.optString("sc");
        it.description = o.optString("d");
        it.addonUrl = o.optString("a");
        JSONArray gs = o.optJSONArray("g");
        if (gs != null) for (int i = 0; i < gs.length(); i++) it.genres.add(String.valueOf(gs.opt(i)));
        JSONArray vs = o.optJSONArray("v");
        if (vs != null) for (int i = 0; i < vs.length(); i++) {
            JSONObject x = vs.optJSONObject(i);
            if (x == null) continue;
            Vod.Video v = new Vod.Video();
            v.id = x.optString("id"); v.title = x.optString("t");
            v.season = x.optInt("s", -1); v.episode = x.optInt("e", -1);
            v.released = x.optString("rel");
            it.videos.add(v);
        }
        return it;
    }

    /* ==================== 分级缓存 ==================== */

    /** 缓存 TTL 分层：manifest/catalog 长、meta 中、stream 短（线路易失效）。 */
    enum Kind { MANIFEST(24 * 3600L), CATALOG(6 * 3600L), META(12 * 3600L), STREAM(10 * 60L);
        final long ttlSec;
        Kind(long t) { ttlSec = t; }
    }

    private static final int MEM_MAX = 120;
    private static final Map<String, CacheEntry> MEM = new LinkedHashMap<String, CacheEntry>();

    private static final class CacheEntry {
        String json;
        long savedAt;
        CacheEntry(String j, long t) { json = j; savedAt = t; }
    }

    private static String ck(Kind kind, String key) { return kind.name() + "|" + key; }

    private static String fromMem(String k, long ttlMs) {
        CacheEntry e = MEM.get(k);
        if (e == null) return null;
        if (ttlMs > 0 && System.currentTimeMillis() - e.savedAt > ttlMs) { MEM.remove(k); return null; }
        return e.json;
    }

    private static void toMem(String k, String json) {
        MEM.put(k, new CacheEntry(json, System.currentTimeMillis()));
        while (MEM.size() > MEM_MAX) {
            String oldest = MEM.keySet().iterator().next();
            MEM.remove(oldest);
        }
    }

    private static File fileOf(String k) {
        // 键含 / ? = 等字符，统一换成安全文件名
        String safe = k.replaceAll("[^A-Za-z0-9_.-]", "_");
        return new File(cacheDir, safe + ".json");
    }

    private static String fromDisk(String k, long ttlMs) {
        File f = fileOf(k);
        if (!f.exists()) return null;
        if (ttlMs > 0 && System.currentTimeMillis() - f.lastModified() > ttlMs) return null;
        try {
            byte[] b = readAll(f);
            String s = new String(b, "UTF-8");
            toMem(k, s);
            return s;
        } catch (Throwable t) { return null; }
    }

    private static void toDisk(String k, String json) {
        try {
            FileOutputStream fo = new FileOutputStream(fileOf(k));
            fo.write(json.getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {}
    }

    private static byte[] readAll(File f) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally { in.close(); }
    }

    /** 取缓存（内存→磁盘），过期返回 null。 */
    static String cacheGet(Kind kind, String key) {
        String k = ck(kind, key);
        String v = fromMem(k, kind.ttlSec * 1000L);
        return v != null ? v : fromDisk(k, kind.ttlSec * 1000L);
    }

    /** 写缓存（内存+磁盘）。 */
    static void cachePut(Kind kind, String key, String json) {
        String k = ck(kind, key);
        toMem(k, json);
        toDisk(k, json);
    }

    static void clearCache() {
        MEM.clear();
        if (cacheDir != null && cacheDir.exists()) {
            File[] fs = cacheDir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
        }
    }
}
