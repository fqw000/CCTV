package com.cctv.live;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 节目单（EPG）调度与缓存层。
 *
 * V10.36：拉取逻辑按源抽到 {@link EpgSource} 实现（央视 JSON / XMLTV）；
 * 本类只负责选源、并发调度、内存与 SharedPreferences 缓存、主线程回调。
 * 新增 EPG 源时只需实现 EpgSource 并在 source() 注册，不再改本类。
 */
final class EpgRepo {
    private EpgRepo() {}

    static final class Program {
        final long start;   // 秒
        final long end;
        final String title;

        Program(long s, long e, String t) { start = s; end = e; title = t; }
    }

    interface Cb { void onLoaded(String channel); }

    private static final EpgSource CNTV = new CntvEpgSource();
    private static final EpgSource XMLTV = new XmltvEpgSource();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private static final Map<String, List<Program>> CACHE = new HashMap<String, List<Program>>();
    private static final Set<String> LOADING = new HashSet<String>();
    private static Cb global;
    private static String day = "";
    private static SharedPreferences sp;

    static void setListener(Cb l) { global = l; }

    static void init(Context ctx) {
        sp = ctx.getSharedPreferences("cctv_epg", Context.MODE_PRIVATE);
        day = today();
    }

    private static String today() {
        return new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
    }

    static String dayKey() {
        String d = today();
        if (!d.equals(day)) {  // 跨天自动清空
            CACHE.clear();
            day = d;
        }
        return day;
    }

    /** 已缓存则直接返回，否则返回 null 并触发后台加载。 */
    static List<Program> get(final String ch, final Cb cb) {
        String d = dayKey();
        List<Program> list = CACHE.get(ch);
        if (list != null) return list;

        list = fromPrefs(ch, d, sourceTag());
        if (list != null) {
            CACHE.put(ch, list);
            return list;
        }
        if (!LOADING.contains(ch)) {
            LOADING.add(ch);
            POOL.execute(new Runnable() {
                public void run() {
                    List<Program> got = null;
                    for (int attempt = 0; attempt < 3 && (got == null || got.isEmpty()); attempt++) {
                        if (attempt > 0) {
                            try { Thread.sleep(1200L * attempt); } catch (InterruptedException ignore) {}
                        }
                        got = fetch(ch, dayKey());
                    }
                    final List<Program> gotF = got;
                    UI.post(new Runnable() {
                        public void run() {
                            LOADING.remove(ch);
                            if (gotF != null && !gotF.isEmpty()) {
                                CACHE.put(ch, gotF);
                                if (cb != null) cb.onLoaded(ch);
                                if (global != null) global.onLoaded(ch);
                            }
                        }
                    });
                }
            });
        }
        return null;
    }

    static boolean isLoading(String ch) { return LOADING.contains(ch); }

    /** V10.28：探测「当前 EPG 源」是否能拉到有效节目单，不改内存缓存。
     *  供设置页「生效 EPG」使用：只有真的拉到有效节目单才允许清除缓存切换。 */
    interface ProbeCb { void onResult(boolean ok); }
    static void probe(final ProbeCb cb) {
        POOL.execute(new Runnable() {
            public void run() {
                final boolean ok = source().available(dayKey(), sourceTag());
                UI.post(new Runnable() {
                    public void run() { if (cb != null) cb.onResult(ok); }
                });
            }
        });
    }

    /** 清空内存缓存（设置页“立即刷新”）。 */
    static void clear() {
        CACHE.clear();
        XmlTv.set("", "", null);
    }

    /** 当前 EPG 来源标识，作为本地缓存 key 的一部分；切源后旧缓存不会串用。 */
    private static String sourceTag() {
        Sources.EpgSource s = Sources.currentEpg();
        if (s == null || s.url == null) return "cntv";
        if (s.url.equals(Sources.EPG_CCTV)) return "cntv";
        if (s.url.equals(Sources.EPG_XMLTV)) return "xmltv";
        return "x" + Integer.toHexString(Math.abs(s.url.hashCode()));
    }

    /** 当前正在播出的节目（无 EPG 返回 null）。 */
    static Program now(String ch) {
        List<Program> l = CACHE.get(ch);
        if (l == null) return null;
        long t = System.currentTimeMillis() / 1000L;
        for (int i = 0; i < l.size(); i++) {
            Program p = l.get(i);
            if (p.start <= t && t < p.end) return p;
        }
        return null;
    }

    static Program next(String ch) {
        List<Program> l = CACHE.get(ch);
        if (l == null) return null;
        long t = System.currentTimeMillis() / 1000L;
        for (int i = 0; i < l.size(); i++) {
            Program p = l.get(i);
            if (p.start > t) return p;
        }
        return null;
    }

    static List<Program> cached(String ch) { return CACHE.get(ch); }

    /** 预热：进频道页时把可见频道拉一遍。 */
    static void prefetch(String ch) { get(ch, null); }

    /* ==================== 选源 / 调度 ==================== */

    /** 单一选源点：央视 JSON 与 XMLTV 由各自 EpgSource 实现，本类不再分支解析。 */
    private static EpgSource source() {
        return Sources.isXmltv(Sources.currentEpg()) ? XMLTV : CNTV;
    }

    private static List<Program> fetch(String ch, String d) {
        return source().fetch(ch, d, sourceTag());
    }

    /* ==================== 本地缓存 ==================== */

    static void save(String ch, String d, String tag, List<Program> list) {
        if (sp == null) return;
        try {
            JSONArray a = new JSONArray();
            for (int i = 0; i < list.size(); i++) {
                Program p = list.get(i);
                JSONObject o = new JSONObject();
                o.put("s", p.start);
                o.put("e", p.end);
                o.put("t", p.title);
                a.put(o);
            }
            sp.edit().putString("e_" + tag + "_" + ch + "_" + d, a.toString()).apply();
        } catch (Throwable ignore) {}
    }

    private static List<Program> fromPrefs(String ch, String d, String tag) {
        if (sp == null) return null;
        String s = sp.getString("e_" + tag + "_" + ch + "_" + d, null);
        if (s == null) return null;
        try {
            JSONArray a = new JSONArray(s);
            List<Program> out = new ArrayList<Program>(a.length());
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Program(o.getLong("s"), o.getLong("e"), o.getString("t")));
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 清除全部 EPG 本地缓存（设置页“清除缓存”）。 */
    static void clearAll() {
        CACHE.clear();
        XmlTv.set("", "", null);
        if (sp != null) sp.edit().clear().apply();
    }

    /** 清理 3 天前的缓存，避免 SharedPreferences 无限增长。 */
    static void gc() {
        if (sp == null) return;
        try {
            long cut = (System.currentTimeMillis() / 1000L - 3 * 86400L) * 1000L;
            Map<String, ?> all = sp.getAll();
            SharedPreferences.Editor ed = sp.edit();
            for (Map.Entry<String, ?> e : all.entrySet()) {
                String k = e.getKey();
                int i = k.lastIndexOf('_');
                if (i < 0 || k.length() < i + 9) continue;
                String ds = k.substring(i + 1);
                try {
                    long t = new SimpleDateFormat("yyyyMMdd", Locale.CHINA).parse(ds).getTime();
                    if (t < cut) ed.remove(k);
                } catch (Throwable ignore) {}
            }
            ed.apply();
        } catch (Throwable ignore) {}
    }
}
