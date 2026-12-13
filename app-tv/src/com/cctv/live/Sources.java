package com.cctv.live;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * V10.14 数据源管理：EPG 来源、直播播放列表、全局 User-Agent。
 * 结构与 UHF「设置 - EPG / 播放列表 / User Agent」一致：多条可增删、选择一条生效。
 * 全部存 SharedPreferences（JSON），无数据库、无网络依赖。
 */
final class Sources {
    private Sources() {}

    private static SharedPreferences sp;
    private static final String KEY_EPG = "epg_sources";
    private static final String KEY_PL = "playlists";
    private static final String KEY_EPG_SEL = "epg_sel";
    private static final String KEY_PL_SEL = "pl_sel";
    private static final String KEY_UA = "global_ua";

    static final String DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";

    static final class EpgSource {
        String name, url;
        boolean builtin;
        EpgSource(String n, String u, boolean b) { name = n; url = u; builtin = b; }
    }

    static final class Playlist {
        String name, url, ua, referer, headers;
        boolean builtin;
        Playlist(String n, String u, boolean b) {
            name = n; url = u; builtin = b; ua = ""; referer = ""; headers = "";
        }
    }

    static void init(Context c) {
        sp = c.getSharedPreferences("cctv_sources", Context.MODE_PRIVATE);
    }

    /* ==================== EPG 来源 ==================== */

    static List<EpgSource> epgSources() {
        List<EpgSource> out = new ArrayList<EpgSource>();
        String s = sp.getString(KEY_EPG, null);
        if (s != null) {
            try {
                JSONArray a = new JSONArray(s);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    out.add(new EpgSource(o.optString("n", ""), o.optString("u", ""), o.optBoolean("b", false)));
                }
            } catch (Throwable ignore) {}
        }
        if (out.isEmpty()) {
            out.add(new EpgSource("央视官方 (api.cntv.cn)", "https://api.cntv.cn", true));
            out.add(new EpgSource("EPG 社区 (pl.xml)",
                    "https://raw.githubusercontent.com/litiande03/epg/refs/heads/master/pl.xml", true));
        }
        return out;
    }

    static void saveEpgSources(List<EpgSource> list) {
        try {
            JSONArray a = new JSONArray();
            for (EpgSource s : list) {
                JSONObject o = new JSONObject();
                o.put("n", s.name); o.put("u", s.url); o.put("b", s.builtin);
                a.put(o);
            }
            sp.edit().putString(KEY_EPG, a.toString()).apply();
        } catch (Throwable ignore) {}
    }

    static int epgSel() { return sp.getInt(KEY_EPG_SEL, 0); }
    static void epgSel(int i) { sp.edit().putInt(KEY_EPG_SEL, i).apply(); }
    static EpgSource currentEpg() {
        List<EpgSource> l = epgSources();
        int i = epgSel();
        return l.get(i < 0 || i >= l.size() ? 0 : i);
    }

    /* ==================== 播放列表 ==================== */

    static List<Playlist> playlists() {
        List<Playlist> out = new ArrayList<Playlist>();
        String s = sp.getString(KEY_PL, null);
        if (s != null) {
            try {
                JSONArray a = new JSONArray(s);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Playlist p = new Playlist(o.optString("n", ""), o.optString("u", ""), o.optBoolean("b", false));
                    p.ua = o.optString("ua", ""); p.referer = o.optString("rf", "");
                    p.headers = o.optString("hd", "");
                    out.add(p);
                }
            } catch (Throwable ignore) {}
        }
        if (out.isEmpty()) {
            out.add(new Playlist("央视官方 (api.cntv.cn)", "https://api.cntv.cn", true));
        }
        return out;
    }

    static void savePlaylists(List<Playlist> list) {
        try {
            JSONArray a = new JSONArray();
            for (Playlist p : list) {
                JSONObject o = new JSONObject();
                o.put("n", p.name); o.put("u", p.url); o.put("b", p.builtin);
                o.put("ua", p.ua == null ? "" : p.ua);
                o.put("rf", p.referer == null ? "" : p.referer);
                o.put("hd", p.headers == null ? "" : p.headers);
                a.put(o);
            }
            sp.edit().putString(KEY_PL, a.toString()).apply();
        } catch (Throwable ignore) {}
    }

    static int plSel() { return sp.getInt(KEY_PL_SEL, 0); }
    static void plSel(int i) { sp.edit().putInt(KEY_PL_SEL, i).apply(); }
    static Playlist currentPlaylist() {
        List<Playlist> l = playlists();
        int i = plSel();
        return l.get(i < 0 || i >= l.size() ? 0 : i);
    }

    /* ==================== 全局 UA ==================== */

    static String globalUa() {
        String s = sp.getString(KEY_UA, null);
        return s == null || s.length() == 0 ? DEFAULT_UA : s;
    }
    static void globalUa(String v) { sp.edit().putString(KEY_UA, v == null ? "" : v).apply(); }
}
