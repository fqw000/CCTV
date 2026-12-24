package com.cctv.live;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 播放列表（m3u）解析与活动频道表。
 *
 * 内置官方频道是默认播放列表；用户选择一个第三方列表后，解析结果整体替换
 * Channels.ALL，全应用按同一份频道表工作。自定义频道不走 BK/H5E 取票，
 * 由系统播放器（LibVLC）直连 m3u8/TS（可带 ua / referer / 自定义 header）。
 *
 * V10.43：
 *  - 砍掉多列表共存：恢复单选生效（交互简单，无合并歧义）
 *  - 分组隐藏真正生效：隐藏分组的频道从「全部」中剔除，剩余频道重新编号
 *  - 分组排序生效：移动分组后「全部」按新分组顺序重排并重新编号
 *  - 列表自带 EPG / catchup / 同台多线路聚合保留
 */
final class PlaylistRepo {
    private PlaylistRepo() {}

    interface Cb { void onDone(boolean custom, int count, String error); }

    /** V10.44：更新所有播放列表回调（currentUpdated=当前生效列表是否成功更新）。 */
    interface AllCb { void onDone(int ok, int fail, boolean currentUpdated, String error); }

    private static SharedPreferences sp;
    private static final String PREFIX = "pl_cache_";
    private static final int[] PALETTE = {
            0xFFE23B3B, 0xFF2E7BD6, 0xFF8E44AD, 0xFF16A085, 0xFFE67E22, 0xFFD35400,
            0xFFC0392B, 0xFF4A6B3A, 0xFFB03A5B, 0xFF2C7873, 0xFF3F51B5, 0xFF9C6B2F,
            0xFF5D4037, 0xFFC62828, 0xFFF9A825, 0xFF7B1FA2, 0xFF00838F, 0xFF558B2F
    };

    /** V10.59：分级缓存第一层——内存缓存（key=cacheKey(url)，value=序列化 JSON）。本地文件层为 SharedPreferences。 */
    private static final Map<String, String> MEM_CACHE = new HashMap<String, String>();
    /** P0-2 修复：解析后的频道对象缓存，避免每次切列表都主线程重解析 6770 路 JSON（实测 Skipped 229 帧）。 */
    private static final Map<String, List<Channels.Ch>> MEM_OBJ_CACHE = new HashMap<String, List<Channels.Ch>>();
    private static final Map<String, String> URLS = new HashMap<String, String>();
    private static final Map<String, String> HEADERS = new HashMap<String, String>();
    /** 每个频道的当前线路索引（同台多线路）。 */
    private static final Map<String, Integer> LINE_SEL = new HashMap<String, Integer>();
    private static String activeUrl = "builtin://official";
    /** 本次加载中新绑定的列表自带 EPG 源名（供上层提示 + 刷新）。 */
    private static volatile String boundEpg = "";

    static void init(Context c) {
        sp = c.getSharedPreferences("cctv_playlists", Context.MODE_PRIVATE);
        Sources.Playlist p = Sources.currentPlaylist();
        activeUrl = p.url == null ? "" : p.url;
        if (!isBuiltin(p)) {
            List<Channels.Ch> cached = fromCache(p.url);
            if (cached != null && !cached.isEmpty()) applyCustom(p, cached);
        }
    }

    static boolean isBuiltin(Sources.Playlist p) {
        if (p == null || p.url == null || p.url.length() == 0) return true;
        // V10.35：判定只看 URL，不看 p.builtin 标记。
        if (p.url.startsWith("builtin:")) return true;
        return false;
    }

    /** 切列表或启动时调用；异步拉取，回调回主线程由调用方处理。 */
    static void reload(final Cb cb) { reload(cb, null); }

    /**
     * V10.60/B2：缓存命中与网络完成回调去重。
     *  - cb：首次就绪回调。缓存命中时立即触发（界面不等网络），无缓存时网络完成后触发一次。
     *  - afterCacheCb：缓存已生效、网络刷新完成后的「轻量回调」。有此回调时网络完成不再重复
     *    触发 cb（避免二次 reconnect / toast / 测速调度），只做数据刷新后的 UI 对齐；可为 null。
     */
    static void reload(final Cb cb, final Cb afterCacheCb) {
        final Sources.Playlist p = Sources.currentPlaylist();
        boundEpg = "";
        if (isBuiltin(p)) {
            URLS.clear(); HEADERS.clear(); LINE_SEL.clear();
            activeUrl = p.url == null ? "builtin://official" : p.url;
            applyBuiltin();
            if (cb != null) cb.onDone(false, Channels.ALL.size(), null);
            return;
        }
        final String url = p.url;
        activeUrl = url;

        // 1) 缓存命中 → 立即出表并回调（不阻塞界面）
        final boolean[] cacheApplied = {false};
        List<Channels.Ch> cached = fromCache(url);
        if (cached != null && !cached.isEmpty()) {
            applyCustom(p, cached);
            cacheApplied[0] = true;
            if (cb != null) cb.onDone(true, Channels.ALL.size(), null);
        }

        // 2) 异步刷新（网络或本地文件）
        new Thread(new Runnable() {
            public void run() {
                List<Channels.Ch> parsed = null;
                String err = null;
                String bindName = "";
                try {
                    String body = fetchValidated(p);
                    if (body == null || body.length() < 32) {
                        err = "播放列表为空或不可达";
                    } else {
                        parsed = parse(body);
                        if (parsed.isEmpty()) err = "播放列表无有效频道";
                        String epg = extractEpgUrl(body);
                        if (epg.length() > 0) {
                            String n = Sources.bindPlaylistEpg(epg, p.name);
                            if (n != null && n.length() > 0) bindName = n;
                        }
                    }
                } catch (Throwable t) {
                    err = t.getClass().getSimpleName()
                            + (t.getMessage() == null ? "" : ": " + t.getMessage());
                }
                if (parsed != null && !parsed.isEmpty()) {
                    toCache(url, parsed);
                } else {
                    List<Channels.Ch> old = fromCache(url);
                    if (old != null && !old.isEmpty()) parsed = old;
                }
                if (bindName.length() > 0) boundEpg = bindName;

                final boolean ok = parsed != null && !parsed.isEmpty();
                final List<Channels.Ch> parsedF = parsed;
                final String errF = err;
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(new Runnable() {
                    public void run() {
                        if (ok) {
                            applyCustom(p, parsedF);
                            if (cacheApplied[0]) {
                                // V10.60/B2：缓存命中已回调过 cb，网络完成只走轻量回调去重，
                                // 不重复 reconnect / toast / 测速调度；无轻量回调则完全静默。
                                if (afterCacheCb != null) {
                                    afterCacheCb.onDone(true, Channels.ALL.size(), null);
                                }
                            } else if (cb != null) {
                                cb.onDone(true, Channels.ALL.size(), null);
                            }
                        } else if (!cacheApplied[0] && cb != null) {
                            // 缓存已生效的网络失败：静默保留缓存表，不再用错误回调打断用户。
                            cb.onDone(true, Channels.ALL.size(), errF == null ? "播放列表加载失败" : errF);
                        }
                    }
                });
            }
        }, "playlist-load").start();
    }

    /** 只从缓存重建（分组改名/隐藏/排序等覆盖层变更后调用，不发网络）。 */
    static void reapply() {
        Sources.Playlist p = Sources.currentPlaylist();
        if (isBuiltin(p)) { applyBuiltin(); return; }
        List<Channels.Ch> cached = fromCache(p.url);
        if (cached != null && !cached.isEmpty()) applyCustom(p, cached);
    }

    /* ==================== V10.44：校验后覆盖（杜绝负更新） ==================== */

    /**
     * 更新当前播放列表：强制重新下载并解析，只有解析出有效频道才覆盖缓存与频道表；
     * 失败时保留原有列表数据和缓存。
     */
    static void refreshCurrent(final Cb cb) {
        final Sources.Playlist p = Sources.currentPlaylist();
        boundEpg = "";
        if (isBuiltin(p)) {
            if (cb != null) cb.onDone(false, Channels.ALL.size(), "内置官方频道无需更新");
            return;
        }
        final String url = p.url;
        new Thread(new Runnable() {
            public void run() {
                List<Channels.Ch> parsed = null;
                String err = null;
                String bindName = "";
                try {
                    String body = fetchValidated(p);
                    if (body == null || body.length() < 32) {
                        err = "播放列表为空或不可达";
                    } else {
                        parsed = parse(body);
                        if (parsed.isEmpty()) err = "播放列表无有效频道";
                        else {
                            String epg = extractEpgUrl(body);
                            if (epg.length() > 0) {
                                String n = Sources.bindPlaylistEpg(epg, p.name);
                                if (n != null && n.length() > 0) bindName = n;
                            }
                        }
                    }
                } catch (Throwable t) {
                    err = t.getClass().getSimpleName()
                            + (t.getMessage() == null ? "" : ": " + t.getMessage());
                }
                final boolean valid = parsed != null && !parsed.isEmpty();
                if (valid) {
                    toCache(url, parsed);
                    if (bindName.length() > 0) boundEpg = bindName;
                }
                final List<Channels.Ch> parsedF = parsed;
                final String errF = err;
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(new Runnable() {
                    public void run() {
                        if (valid) {
                            applyCustom(p, parsedF);
                            if (cb != null) cb.onDone(true, Channels.ALL.size(), null);
                        } else if (cb != null) {
                            cb.onDone(true, Channels.ALL.size(),
                                    errF == null ? "更新失败" : errF);
                        }
                    }
                });
            }
        }, "playlist-refresh").start();
    }

    /**
     * V10.59：重新拉取指定下标的播放列表（单个列表设置页用）——校验后覆盖该列表缓存，
     * 不做生效切换/重连；是否重建频道表由调用方决定是否在当前列表时处理。
     */
    static void refreshOne(final int index, final Cb cb) {
        final List<Sources.Playlist> all = Sources.playlists();
        if (index < 0 || index >= all.size()) {
            if (cb != null) cb.onDone(false, 0, "播放列表不存在");
            return;
        }
        final Sources.Playlist p = all.get(index);
        if (isBuiltin(p)) {
            if (cb != null) cb.onDone(false, Channels.ALL.size(), "内置官方频道无需更新");
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                int count = 0;
                boolean valid = false;
                String bindName = "";
                try {
                    String body = fetchValidated(p);
                    List<Channels.Ch> parsed = parse(body);
                    if (parsed.isEmpty()) err = "播放列表无有效频道";
                    else {
                        count = parsed.size();
                        valid = true;
                        toCache(p.url, parsed);
                        String epg = extractEpgUrl(body);
                        if (epg.length() > 0) {
                            String n = Sources.bindPlaylistEpg(epg, p.name);
                            if (n != null && n.length() > 0) bindName = n;
                        }
                    }
                } catch (Throwable t) {
                    err = t.getClass().getSimpleName()
                            + (t.getMessage() == null ? "" : ": " + t.getMessage());
                }
                final boolean ok = valid;
                final int fCount = count;
                final String errF = err;
                final String bindF = bindName;
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(new Runnable() {
                    public void run() {
                        if (bindF.length() > 0) boundEpg = bindF;
                        if (cb != null) cb.onDone(false, fCount, ok ? null : errF);
                    }
                });
            }
        }, "playlist-refresh-one").start();
    }

    /**
     * 更新所有播放列表：逐个下载解析，成功才覆盖各自缓存；失败保留原缓存。
     * 不在此处重建频道表，由调用方在回调后按需 reapply/重连。
     */
    static void refreshAll(final AllCb cb) {
        final List<Sources.Playlist> all = Sources.playlists();
        final List<Sources.Playlist> targets = new ArrayList<Sources.Playlist>();
        for (int i = 0; i < all.size(); i++) {
            Sources.Playlist pl = all.get(i);
            // V10.59：自动更新只针对自身开启开关的第三方列表
            if (!isBuiltin(pl) && pl.autoUpdate) targets.add(pl);
        }
        if (targets.isEmpty()) {
            if (cb != null) cb.onDone(0, 0, false, "没有可更新的播放列表");
            return;
        }
        final String curUrl = Sources.currentPlaylist().url;
        new Thread(new Runnable() {
            public void run() {
                int ok = 0, fail = 0;
                boolean curUpdated = false;
                for (int i = 0; i < targets.size(); i++) {
                    Sources.Playlist p = targets.get(i);
                    try {
                        String body = fetchValidated(p);
                        if (body == null || body.length() < 32) throw new Exception("为空或不可达");
                        List<Channels.Ch> parsed = parse(body);
                        if (parsed.isEmpty()) throw new Exception("无有效频道");
                        toCache(p.url, parsed);
                        ok++;
                        if (p.url != null && p.url.equals(curUrl)) curUpdated = true;
                    } catch (Throwable t) {
                        fail++;
                    }
                }
                final int fOk = ok, fFail = fail;
                final boolean fCur = curUpdated;
                android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                h.post(new Runnable() {
                    public void run() {
                        if (cb != null) cb.onDone(fOk, fFail, fCur, null);
                    }
                });
            }
        }, "playlist-refresh-all").start();
    }

    /** 本次加载里新绑定的列表自带 EPG 源名（读后清空）。 */
    static String takeBoundEpg() {
        String s = boundEpg;
        boundEpg = "";
        return s == null ? "" : s;
    }

    /* ==================== 构建活动频道表 ==================== */

    private static void applyBuiltin() {
        URLS.clear(); HEADERS.clear();
        applyTable(Channels.builtinList());
    }

    private static void applyCustom(Sources.Playlist p, List<Channels.Ch> raw) {
        URLS.clear(); HEADERS.clear();
        String hdr = buildHeaders(p);
        for (int i = 0; i < raw.size(); i++) {
            Channels.Ch c = raw.get(i);
            URLS.put(c.key, c.stream);
            if (hdr.length() > 0) HEADERS.put(c.key, hdr);
        }
        applyTable(raw);
    }

    /**
     * 统一建表：原始频道 → 分组计算 → 隐藏分组剔除/改名/排序/重编号 → 写回 Channels。
     */
    private static void applyTable(List<Channels.Ch> raw) {
        Set<String> rawCats = new LinkedHashSet<String>();
        for (int i = 0; i < raw.size(); i++) {
            String c = raw.get(i).cat;
            if (c != null && c.length() > 0) rawCats.add(c);
        }
        ChannelEdit.Groups g = ChannelEdit.buildGroups(rawCats);
        List<Channels.Ch> ov = ChannelEdit.applyChannels(raw, g);
        // V10.50：隐藏失效频道——只隐藏不删除，关开关后重新 apply 即全显。
        if (Prefs.hideDead()) {
            List<Channels.Ch> kept = new ArrayList<Channels.Ch>();
            for (int i = 0; i < ov.size(); i++) {
                Channels.Ch c = ov.get(i);
                StreamCheck.Result r = StreamCheck.resultOf(c.key);
                // 未测过 / 可用 / 内置官方频道 一律保留；仅隐藏明确测速失败的第三方频道
                if (r == null || r.status == StreamCheck.NONE || r.status == StreamCheck.ALIVE
                        || !c.custom) {
                    kept.add(c);
                }
            }
            if (!kept.isEmpty()) {
                for (int i = 0; i < kept.size(); i++) {
                    Channels.Ch c = kept.get(i);
                    ov.set(i, new Channels.Ch(i + 1, c.key, c.name, c.tag, c.cat, c.color,
                            c.logo, c.stream, c.epgId, c.custom, c.catchup, c.catchupDays, c.urls));
                }
                while (ov.size() > kept.size()) ov.remove(ov.size() - 1);
            }
        }
        List<String> cats = new ArrayList<String>();
        cats.add(Channels.CAT_FAV);
        cats.add(Channels.CAT_ALL);
        cats.addAll(g.visible);
        Channels.setActive(ov, cats.toArray(new String[0]), g.all);
        Diag.log("播放列表生效：" + ov.size() + " 路 / " + g.visible.size() + " 个分组");
    }

    private static String buildHeaders(Sources.Playlist p) {
        StringBuilder sb = new StringBuilder();
        appendHeader(sb, "User-Agent", p.ua);
        appendHeader(sb, "Referer", p.referer);
        if (p.headers != null && p.headers.length() > 0) {
            String[] parts = p.headers.split("\\|");
            for (int i = 0; i < parts.length; i++) {
                String s = parts[i].trim();
                if (s.length() == 0) continue;
                if (sb.length() > 0) sb.append('|');
                sb.append(s);
            }
        }
        return sb.toString();
    }

    private static void appendHeader(StringBuilder sb, String k, String v) {
        if (v == null || v.length() == 0) return;
        if (sb.length() > 0) sb.append('|');
        sb.append(k).append(": ").append(v);
    }

    static String urlOf(String key) {
        Channels.Ch c = Channels.byKey(key);
        if (c != null && c.custom && c.urls.length > 0) {
            int i = lineSel(key);
            if (i < 0 || i >= c.urls.length) i = 0;
            return c.urls[i];
        }
        return URLS.get(key);
    }

    static String headersOf(String key) { return HEADERS.get(key); }

    /** V10.52：当前生效列表是否有可用缓存（决定启动要不要等网络）。内置官方视为"无需等待"。 */
    static boolean hasUsableCache(Sources.Playlist p) {
        if (isBuiltin(p)) return true;   // 内置官方直接可用，无需联网
        List<Channels.Ch> c = fromCache(p.url);
        return c != null && !c.isEmpty();
    }

    /** V10.50：取指定播放列表的频道（从缓存，不发网络）；内置官方返回空（不测速）。 */
    static List<Channels.Ch> channelsOf(Sources.Playlist p) {
        if (p == null || isBuiltin(p)) return new ArrayList<Channels.Ch>();
        List<Channels.Ch> c = fromCache(p.url);
        return c == null ? new ArrayList<Channels.Ch>() : c;
    }

    /** V10.50：取指定播放列表的请求头规格串（UA/Referer/自定义）。 */
    static String headersOf(Sources.Playlist p) {
        return p == null ? "" : buildHeaders(p);
    }

    static boolean custom(String key) {
        Channels.Ch c = Channels.byKey(key);
        return c != null && c.custom;
    }

    static String activeUrl() { return activeUrl; }

    /* ==================== 多线路 ==================== */

    static int lineCount(String key) {
        Channels.Ch c = Channels.byKey(key);
        return c == null ? 1 : c.lineCount();
    }

    static int lineSel(String key) {
        Integer i = LINE_SEL.get(key);
        return i == null ? 0 : i;
    }

    static void lineSel(String key, int i) {
        if (i <= 0) LINE_SEL.remove(key); else LINE_SEL.put(key, i);
    }

    /* ==================== m3u 解析 ==================== */

    /**
     * 从 m3u 头部提取播放列表自带的 EPG 地址：
     * #EXTM3U url-tvg="..." / x-tvg-url="..." 或 #EXT-X-TV-URL:...
     */
    static String extractEpgUrl(String body) {
        if (body == null) return "";
        int lim = Math.min(body.length(), 4000);
        String head = body.substring(0, lim);
        String[] keys = {"url-tvg=", "x-tvg-url=", "tvg-url="};
        for (int i = 0; i < keys.length; i++) {
            int idx = head.indexOf(keys[i]);
            if (idx < 0) continue;
            int a = idx + keys[i].length();
            if (a >= head.length()) continue;
            char q = head.charAt(a);
            String v;
            if (q == '"' || q == '\'') {
                int e = head.indexOf(q, a + 1);
                if (e < 0) continue;
                v = head.substring(a + 1, e).trim();
            } else {
                int e = a;
                while (e < head.length() && !Character.isWhitespace(head.charAt(e))) e++;
                v = head.substring(a, e).trim();
            }
            if (v.startsWith("http")) return v;
        }
        int tv = head.indexOf("#EXT-X-TV-URL:");
        if (tv >= 0) {
            int a = tv + 15;
            int e = head.indexOf('\n', a);
            String v = (e < 0 ? head.substring(a) : head.substring(a, e)).trim();
            if (v.startsWith("http")) return v;
        }
        return "";
    }

    /**
     * 解析 m3u：
     *  - 同 key（同 tvg-id / 同名）的多条 URL 合并为一个频道的多线路
     *  - 抓 catchup-source / catchup / catchup-days / timeshift
     */
    static List<Channels.Ch> parse(String body) {
        List<Channels.Ch> out = new ArrayList<Channels.Ch>();
        if (body == null) return out;
        Map<String, Integer> byKey = new HashMap<String, Integer>();
        String[] lines = body.split("\\r?\\n");
        String attrs = null, name = null;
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

                // 同台多线路聚合
                Integer exist = byKey.get(key);
                if (exist != null) {
                    Channels.Ch old = out.get(exist);
                    out.set(exist, addLine(old, line));
                    if (old.catchup.length() == 0) {
                        String cs = catchupOf(attrs);
                        if (cs.length() > 0) {
                            Channels.Ch o2 = out.get(exist);
                            out.set(exist, new Channels.Ch(o2.no, o2.key, o2.name, o2.tag, o2.cat,
                                    o2.color, o2.logo, o2.stream, o2.epgId, true,
                                    cs, catchupDaysOf(attrs), o2.urls));
                        }
                    }
                    attrs = null; name = null;
                    continue;
                }

                String cat = categoryOf(group, display);
                int no = out.size() + 1;
                int days = catchupDaysOf(attrs);
                out.add(new Channels.Ch(no, key, display, shortTag(display), cat,
                        PALETTE[(no - 1) % PALETTE.length], logo, line, epg, true,
                        catchupOf(attrs), days, new String[]{line}));
                byKey.put(key, out.size() - 1);
                attrs = null; name = null;
            }
        }
        return out;
    }

    private static Channels.Ch addLine(Channels.Ch c, String url) {
        for (int i = 0; i < c.urls.length; i++) if (c.urls[i].equals(url)) return c;
        String[] nu = Arrays.copyOf(c.urls, c.urls.length + 1);
        nu[c.urls.length] = url;
        return new Channels.Ch(c.no, c.key, c.name, c.tag, c.cat, c.color,
                c.logo, c.stream, c.epgId, c.custom, c.catchup, c.catchupDays, nu);
    }

    /** catchup-source 模板；无占位符时按 append 语义补 start/end。 */
    private static String catchupOf(String attrs) {
        String src = attr(attrs, "catchup-source");
        if (src.length() == 0) {
            String cv = attr(attrs, "catchup");
            if (cv.indexOf('{') >= 0 || cv.startsWith("http")) src = cv;
        }
        if (src.length() == 0) return "";
        if (src.indexOf('{') < 0) {
            src = src + (src.contains("?") ? "&" : "?") + "start={start}&end={end}";
        }
        return src;
    }

    private static int catchupDaysOf(String attrs) {
        int d = parseInt(attr(attrs, "catchup-days"));
        if (d <= 0) d = parseInt(attr(attrs, "timeshift"));
        if (d <= 0) d = parseInt(attr(attrs, "catchup-days"));
        return d;
    }

    private static int parseInt(String s) {
        if (s == null) return 0;
        int v = 0;
        try { v = Integer.parseInt(s.trim()); } catch (Throwable ignore) {}
        return v;
    }

    /** 影视流初筛：URL 路径（去 query）是常见视频文件后缀，或分组名含影视关键词。
     *  仅作初筛，最终由播放时 demux 读到的 duration 裁决（直播流 duration 未定）。
     *  与内核无关——系统/IJK/Media3 均可承载识别后的 VOD 播放。 */
    static boolean isVod(String url, String group) {
        // V10.61：明确的直播分类（央视/卫视/高清/国际）恒为直播，绝不被 URL 后缀误判为 VOD。
        // 部分直播源站用 .mp4/.flv 承载伪直播（如广东卫视的 mp4 地址），
        // 若只按后缀判 VOD 会导致上下键无法换台——直播频道必须保持直播控件。
        if (group != null) {
            if (Channels.CAT_CN.equals(group) || Channels.CAT_WS.equals(group)
                    || Channels.CAT_UHD.equals(group) || Channels.CAT_INTL.equals(group)
                    || Channels.CAT_ALL.equals(group) || Channels.CAT_FAV.equals(group)) return false;
            String g = group.toLowerCase();
            if (g.contains("电影") || g.contains("剧") || g.contains("影视")
                    || g.contains("movie") || g.contains("series") || g.contains("vod")) return true;
        }
        if (url != null && url.length() > 0) {
            String path = url.split("\\?", 2)[0].toLowerCase();
            // 不含 .ts：直播 TS 与点播 TS 无法从后缀区分，交给播放终裁。
            String[] vodExt = {".mp4", ".mkv", ".avi", ".mov", ".flv", ".webm", ".m4v"};
            for (String ext : vodExt) if (path.endsWith(ext)) return true;
        }
        return false;
    }

    /** 按频道 key 判断是否为影视流（从缓存的 URL + 分组推断）。 */
    static boolean isVod(String key) {
        if (key == null) return false;
        int idx = Channels.indexOf(key);
        if (idx < 0) return false;
        Channels.Ch ch = Channels.ALL.get(idx);
        return isVod(ch.stream, ch.cat);
    }

    private static String categoryOf(String group, String name) {
        String g = group == null ? "" : group.toLowerCase();
        String n = name == null ? "" : name.toLowerCase();
        if (g.contains("央视") || g.contains("cctv") || n.startsWith("cctv")) return Channels.CAT_CN;
        if (g.contains("卫视")) return Channels.CAT_WS;
        if (g.contains("4k") || g.contains("8k") || g.contains("高清") || g.contains("uhd")) return Channels.CAT_UHD;
        if (g.contains("国际") || g.contains("international")) return Channels.CAT_INTL;
        if (group != null && group.length() > 0 && group.length() <= 12
                && !Channels.CAT_ALL.equals(group) && !Channels.CAT_FAV.equals(group)) return group;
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

    /* ==================== V10.59：更新安全检测（格式白名单 + 内容正则 + 请求头补齐） ==================== */

    private static final Pattern RE_M3U = Pattern.compile("#EXTM3U", Pattern.CASE_INSENSITIVE);
    /** URL query / 响应文本里的请求头参数：ua / user-agent / referer。 */
    private static final Pattern RE_UA = Pattern.compile(
            "(?:^|[?&;\\s#])(?:ua|user-agent|useragent)\\s*=\\s*([^&\\s\"'#]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RE_REF = Pattern.compile(
            "(?:^|[?&;\\s#])(?:referer|referrer|rf)\\s*=\\s*([^&\\s\"'#]+)", Pattern.CASE_INSENSITIVE);

    /**
     * V10.60/B4：URL 格式白名单——路径里「包含」m3u / m3u8 / txt 即可。
     * 不要求以这些字符结尾（可能是 list.m3u8?id=1 这种带参数地址），参数部分一并参与匹配。
     */
    static boolean allowedUrl(String url) {
        if (url == null || url.length() == 0) return false;
        String path = url.toLowerCase(Locale.US);
        return path.contains("m3u8") || path.contains("m3u") || path.contains("txt");
    }

    /**
     * V10.60/B4：内容校验只取「文件头」——第一个频道（#EXTINF 行，或无 #EXTINF 时首个非注释行）
     * 之前的注释/头信息段，含 #EXTM3U 等注释；第一个频道及其后全是频道信息，一律忽略。
     * 不必整片做正则（列表可达上千行），也不依赖 #EXTINF。
     */
    static boolean isValidPlaylistBody(String body) {
        if (body == null) return false;
        String head = playlistHeader(body);
        return RE_M3U.matcher(head).find();
    }

    /** 提取文件头：首个 #EXTINF 行之前的内容；无 #EXTINF 时取首个非注释非空行之前。 */
    private static String playlistHeader(String body) {
        if (body == null) return "";
        String[] lines = body.split("\\r?\\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.length() == 0) { sb.append('\n'); continue; }
            if (line.startsWith("#EXTINF") || !line.startsWith("#")) break;
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
            sb.append(line);
        }
        return sb.toString();
    }

    /**
     * V10.59：从 URL 路径参数或响应文本嗅探请求头参数（ua / referer）。
     * 用户在添加列表时若已手动配置（p.ua / p.referer 非空）则不覆盖；
     * 否则把嗅探到的值补齐到该列表并持久化。返回是否发生补齐。
     */
    static boolean autoFillHeaders(Sources.Playlist p, String url, String body) {
        if (p == null) return false;
        String ua = p.ua == null ? "" : p.ua.trim();
        String ref = p.referer == null ? "" : p.referer.trim();
        boolean needUa = ua.length() == 0;
        boolean needRef = ref.length() == 0;
        if (!needUa && !needRef) return false;

        // V10.60/B4：嗅探范围收窄到 URL 参数 + 文件头（第一个频道之前的注释区），
        // 频道行及其后全是频道信息，不参与嗅探，避免误抓频道 URL 里的同名参数。
        String hay = (url == null ? "" : url) + "\n" + playlistHeader(body);
        if (needUa) {
            String v = groupOf(RE_UA, hay);
            if (v != null && v.length() > 0) { p.ua = decode(v); ua = p.ua; }
        }
        if (needRef) {
            String v = groupOf(RE_REF, hay);
            if (v != null && v.length() > 0) { p.referer = decode(v); ref = p.referer; }
        }
        if ((needUa && ua.length() > 0) || (needRef && ref.length() > 0)) {
            List<Sources.Playlist> all = Sources.playlists();
            for (int i = 0; i < all.size(); i++) {
                Sources.Playlist q = all.get(i);
                if (q.url != null && q.url.equals(p.url)) { q.ua = p.ua; q.referer = p.referer; break; }
            }
            Sources.savePlaylists(all);
            Diag.log("已为列表「" + p.name + "」自动补齐请求头"
                    + (ua.length() > 0 ? " UA" : "") + (ref.length() > 0 ? " Referer" : ""));
            return true;
        }
        return false;
    }

    private static String groupOf(Pattern p, String s) {
        java.util.regex.Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    private static String decode(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); }
        catch (Throwable t) { return s; }
    }

    /* ==================== 读取（网络 / 本地文件） ==================== */

    private static String fetchBody(String url) throws Exception {
        if (url == null) throw new Exception("空地址");
        if (url.startsWith("file://")) {
            String path = url.substring(7);
            File f = new File(path);
            if (!f.exists()) throw new Exception("本地文件不存在");
            FileInputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                return new String(bo.toByteArray(), "UTF-8");
            } finally { try { in.close(); } catch (Throwable ignore) {} }
        }
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", Sources.globalUa());
        return Cctv.httpGet(Sources.applyRawProxy(url), h, 20000);
    }

    /** V10.59：安全拉取单条播放列表——URL 格式白名单 + 内容正则校验；失败返回 null 并给出原因。 */
    private static String fetchValidated(Sources.Playlist p) throws Exception {
        if (!allowedUrl(p.url)) throw new Exception("非 m3u / m3u8 / txt 播放列表地址");
        String body = fetchBody(p.url);
        if (!isValidPlaylistBody(body)) throw new Exception("响应不是有效的 IPTV m3u 文件");
        autoFillHeaders(p, p.url, body);
        return body;
    }

    /* ==================== 缓存 ==================== */

    private static String cacheKey(String url) {
        int h = url == null ? 0 : url.hashCode();
        return PREFIX + Integer.toHexString(Math.abs(h));
    }

    private static List<Channels.Ch> fromCache(String url) {
        if (url == null) return null;
        String key = cacheKey(url);
        // P0-2：对象层命中直接返回，零 JSON 解析。applyTable 只读取频道并重编号，不就地修改源对象。
        List<Channels.Ch> cachedObj = MEM_OBJ_CACHE.get(key);
        if (cachedObj != null) return cachedObj;
        // V10.59：优先内存层；未命中再读本地文件层并回填内存。播放列表无 TTL。
        String s = MEM_CACHE.get(key);
        if (s == null && sp != null) {
            s = sp.getString(key, null);
            if (s != null) MEM_CACHE.put(key, s);
        }
        if (s == null) return null;
        try {
            JSONArray a = new JSONArray(s);
            List<Channels.Ch> out = new ArrayList<Channels.Ch>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                List<String> us = new ArrayList<String>();
                JSONArray ua = o.optJSONArray("us");
                if (ua != null) {
                    for (int k = 0; k < ua.length(); k++) us.add(ua.optString(k, ""));
                }
                String[] urls = us.isEmpty() ? null : us.toArray(new String[0]);
                out.add(new Channels.Ch(
                        o.optInt("no", i + 1), o.optString("k"), o.optString("n"),
                        o.optString("t"), o.optString("c"), o.optInt("col", PALETTE[i % PALETTE.length]),
                        o.optString("l"), o.optString("u"), o.optString("e"), true,
                        o.optString("cs", ""), o.optInt("cd", 0), urls));
            }
            if (out.isEmpty()) return null;
            MEM_OBJ_CACHE.put(key, out);   // P0-2：回填对象层，后续切列表零解析
            return out;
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
                if (c.catchup.length() > 0) o.put("cs", c.catchup);
                if (c.catchupDays > 0) o.put("cd", c.catchupDays);
                if (c.urls.length > 1) {
                    JSONArray ua = new JSONArray();
                    for (int i = 0; i < c.urls.length; i++) ua.put(c.urls[i]);
                    o.put("us", ua);
                }
                a.put(o);
            }
            String json = a.toString();
            MEM_CACHE.put(cacheKey(url), json);   // V10.59：内存层
            // P0-2：刷新后同步对象层，确保下次切列表用最新数据（防御性副本，避免上层改表影响缓存）。
            MEM_OBJ_CACHE.put(cacheKey(url), new ArrayList<Channels.Ch>(list));
            if (sp != null) sp.edit().putString(cacheKey(url), json).apply();  // 本地文件层
            Sources.touchUpdate("pl", url);   // V10.54：记录上次成功更新时间
        } catch (Throwable ignore) {}
    }

    static void clearCache() {
        if (sp == null) return;
        android.content.SharedPreferences.Editor ed = sp.edit();
        Map<String, ?> all = sp.getAll();
        for (String k : all.keySet()) if (k.startsWith(PREFIX)) ed.remove(k);
        ed.apply();
        MEM_CACHE.clear();   // V10.59：同步清理内存层
        URLS.clear(); HEADERS.clear(); LINE_SEL.clear();
        applyBuiltin();
    }
}
