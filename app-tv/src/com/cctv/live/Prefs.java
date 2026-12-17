package com.cctv.live;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** 轻量设置存储：清晰度、自动预览、收藏、上次频道、UI/调试开关。 */
final class Prefs {
    private Prefs() {}

    private static SharedPreferences sp;

    static void init(Context c) {
        sp = c.getSharedPreferences("cctv_live", Context.MODE_PRIVATE);
    }

    /**
     * 清晰度档位（首选码率）。BK 明文固定 1080P，不受此值影响；
     * 该值决定 BK 不可用时降级的官网 VDN 线路选哪一档。
     */
    static final String[] QUALITIES = {"fhd", "td", "ud", "hd", "md"};
    static final String[] QUALITY_LABELS = {"1080P / 自动", "720P", "576P", "480P", "360P"};

    static String quality() { return sp.getString("quality", "fhd"); }
    static void quality(String q) { sp.edit().putString("quality", q).apply(); }

    static String qualityLabel() {
        String q = quality();
        for (int i = 0; i < QUALITIES.length; i++) {
            if (QUALITIES[i].equals(q)) return QUALITY_LABELS[i];
        }
        return QUALITY_LABELS[0];
    }

    static String nextQuality() {
        String q = quality();
        int i = 0;
        for (int k = 0; k < QUALITIES.length; k++) {
            if (QUALITIES[k].equals(q)) { i = k; break; }
        }
        String next = QUALITIES[(i + 1) % QUALITIES.length];
        quality(next);
        return next;
    }

    /** 0 = BK 优先 / H5E 兜底；1 = 仅官网 H5E。旧 2/3 归一化到合法值。
     *  V10.28 修复：旧代码把合法值 1 也归一化成 0，导致「仅官网」选了不生效、
     *  再点无反应。现在保留 0/1，只把遗留的 2→1、3→0。 */
    static int lineMode() {
        int v = sp.getInt("line_mode", 0);
        if (v == 2) { v = 1; sp.edit().putInt("line_mode", v).apply(); }
        else if (v == 3) { v = 0; sp.edit().putInt("line_mode", v).apply(); }
        if (v != 0 && v != 1) v = 0;
        return v;
    }
    static void lineMode(int v) { sp.edit().putInt("line_mode", v >= 1 ? 1 : 0).apply(); }

    /** V10.27：焦点预热默认开启。 */
    static boolean preview() { return sp.getBoolean("preview", true); }
    static void preview(boolean v) { sp.edit().putBoolean("preview", v).apply(); }

    /* ===== V10.38：播放器内核（复用 softdec 键，避免旧设置丢失） =====
     * CORE_SYSTEM = 系统 VideoView（兼容模式：官方走本地代理 BK/H5E，第三方走本地代理 streamDirect）
     * CORE_IJK    = IJK FFmpeg 通用内核（推荐：官方仍走本地代理 BK/H5E，第三方直连 m3u8，
     *               FFmpeg 全功能处理分片衔接/时间戳/宽高比，根治卡顿、音画不同步、画面不居中） */
    static final int CORE_SYSTEM = 0, CORE_IJK = 1, CORE_MEDIA3 = 2;
    /** V10.45：内核改为独立 int 存储；旧 softdec=true 迁移到 IJK。 */
    static int playerCore() {
        int v = sp.getInt("player_core", -1);
        if (v >= CORE_SYSTEM && v <= CORE_MEDIA3) return v;
        return softDecode() ? CORE_IJK : CORE_SYSTEM;
    }
    static void playerCore(int v) {
        sp.edit().putInt("player_core", v).apply();
        softDecode(v == CORE_IJK);
    }
    /** 兼容旧设置键；新版本请用 playerCore()。 */
    static boolean softDecode() { return sp.getBoolean("softdec", true); }
    static void softDecode(boolean v) { sp.edit().putBoolean("softdec", v).apply(); }

    /**
     * V10.45：第三方频道内核（默认系统 LibVLC；可选 Media3 TextureView 以便系统截屏）。
     * 0=系统 VideoView/LibVLC  1=IJK FFmpeg  2=Media3/ExoPlayer + FFmpeg 扩展
     */
    static int thirdCore() {
        int v = sp.getInt("third_core", CORE_SYSTEM);
        return (v >= CORE_SYSTEM && v <= CORE_MEDIA3) ? v : CORE_SYSTEM;
    }
    static void thirdCore(int v) { sp.edit().putInt("third_core", v).apply(); }

    static boolean colorful() { return sp.getBoolean("colorful", true); }
    static void colorful(boolean v) { sp.edit().putBoolean("colorful", v).apply(); }

    /* ==================== V10.27 新增 ==================== */

    /** 系统按键音（AudioManager.FX_KEYPRESS_STANDARD），默认开启。 */
    static boolean keySound() { return sp.getBoolean("key_sound", true); }
    static void keySound(boolean v) { sp.edit().putBoolean("key_sound", v).apply(); }

    /** 调试信息总开关：关闭后 HUD 不再显示任何过程信息，仅保留必要提示。 */
    static boolean debug() { return sp.getBoolean("debug", true); }
    static void debug(boolean v) { sp.edit().putBoolean("debug", v).apply(); }

    /* V10.50：频道测速 / 隐藏失效频道（默认均关闭） */
    static boolean speedCheck() { return sp.getBoolean("speed_check", false); }
    static void speedCheck(boolean v) { sp.edit().putBoolean("speed_check", v).apply(); }
    static boolean hideDead() { return sp.getBoolean("hide_dead", false); }
    static void hideDead(boolean v) { sp.edit().putBoolean("hide_dead", v).apply(); }

    /* V10.52：启动后自动静默更新当前生效播放列表（默认开启） */
    static boolean autoUpdate() { return sp.getBoolean("auto_update", true); }
    static void autoUpdate(boolean v) { sp.edit().putBoolean("auto_update", v).apply(); }

    /* V10.58/T4：启动后联网自动更新 EPG（默认开启），与按源 autoUpdate 叠加 */
    static boolean epgAutoUpdate() { return sp.getBoolean("epg_auto_update", true); }
    static void epgAutoUpdate(boolean v) { sp.edit().putBoolean("epg_auto_update", v).apply(); }

    /** 频道列表/播放器是否显示台标，默认开启。 */
    static boolean showLogo() { return sp.getBoolean("show_logo", true); }
    static void showLogo(boolean v) { sp.edit().putBoolean("show_logo", v).apply(); }

    /** 自适应帧率（API 30+ 才真正设置刷新率；API 23 显示当前帧率并做解码策略切换）。 */
    static boolean adaptiveFrame() { return sp.getBoolean("adaptive_frame", false); }
    static void adaptiveFrame(boolean v) { sp.edit().putBoolean("adaptive_frame", v).apply(); }

    /* TMDB / 代理：占位配置，供后续功能使用 */
    static String tmdbKey() { return sp.getString("tmdb_key", ""); }
    static void tmdbKey(String v) { sp.edit().putString("tmdb_key", v == null ? "" : v).apply(); }
    static String tmdbProxy() { return sp.getString("tmdb_proxy", "https://api.themoviedb.org/3"); }
    static void tmdbProxy(String v) { sp.edit().putString("tmdb_proxy", v == null ? "" : v).apply(); }
    static String rawProxy() { return sp.getString("raw_proxy", ""); }
    static void rawProxy(String v) { sp.edit().putString("raw_proxy", v == null ? "" : v).apply(); }

    /** 记住上次频道：按 key 存，切换播放列表后不会串台。 */
    static String lastKey() {
        String k = sp.getString("last_key", null);
        if (k != null && k.length() > 0) return k;
        int legacy = sp.getInt("last_ch", 0);
        return legacy >= 0 && legacy < Channels.ALL.size() ? Channels.ALL.get(legacy).key : "";
    }
    static void lastKey(String key) {
        sp.edit().putString("last_key", key == null ? "" : key).apply();
    }
    static int lastChannel() {
        String k = lastKey();
        return Channels.indexOf(k);
    }
    static void lastChannel(int i) {
        if (i >= 0 && i < Channels.ALL.size()) lastKey(Channels.ALL.get(i).key);
    }

    /**
     * 首页焦点记忆：V10.43 首页新增「搜索」按钮（位于「进入直播」左侧），
     * 旧版索引 0..3 整体右移一位；无历史时仍落在「进入直播」（索引 1）。
     */
    static int homeFocus() {
        if (!sp.getBoolean("home_focus_v2", false)) {
            int old = sp.getInt("home_focus", 0);
            int ni = Math.max(0, Math.min(4, old + 1));
            sp.edit().putInt("home_focus", ni).putBoolean("home_focus_v2", true).apply();
            return ni;
        }
        return Math.max(0, Math.min(4, sp.getInt("home_focus", 1)));
    }
    static void homeFocus(int i) {
        sp.edit().putInt("home_focus", i).putBoolean("home_focus_v2", true).apply();
    }

    /* ==================== 收藏（按频道 key 存，兼容播放列表切换） ==================== */

    private static Set<String> favKeys() {
        Set<String> out = new HashSet<String>();
        String s = sp.getString("fav_keys", "");
        if (s == null || s.length() == 0) return out;
        for (String p : s.split(",")) if (p.length() > 0) out.add(p);
        return out;
    }

    private static void saveFavKeys(Set<String> keys) {
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            if (sb.length() > 0) sb.append(',');
            sb.append(k);
        }
        sp.edit().putString("fav_keys", sb.toString()).apply();
    }

    static boolean[] favs() {
        Set<String> keys = favKeys();
        boolean[] out = new boolean[Channels.ALL.size()];
        for (int i = 0; i < out.length; i++) out[i] = keys.contains(Channels.ALL.get(i).key);
        return out;
    }

    static void favs(boolean[] f) {
        Set<String> keys = new HashSet<String>();
        for (int i = 0; i < f.length && i < Channels.ALL.size(); i++) {
            if (f[i]) keys.add(Channels.ALL.get(i).key);
        }
        saveFavKeys(keys);
    }

    static boolean[] toggleFav(boolean[] f, int i) {
        if (i >= 0 && i < f.length) {
            f[i] = !f[i];
            Set<String> keys = favKeys();
            String key = Channels.ALL.get(i).key;
            if (f[i]) keys.add(key); else keys.remove(key);
            saveFavKeys(keys);
        }
        return f;
    }

    /** 清除应用内缓存数据（EPG/播放列表缓存由各自模块处理）。 */
    static void clearUiCache() {
        sp.edit().remove("last_key").apply();
    }

    /* V10.42：通用字符串存取，供 ChannelEdit 等覆盖层使用。 */
    static String str(String key, String def) {
        String v = sp.getString(key, def);
        return v == null ? def : v;
    }

    static void put(String key, String v) {
        sp.edit().putString(key, v == null ? "" : v).apply();
    }
}
