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
 * 央视节目单（EPG）。
 *
 * 接口：https://api.cntv.cn/epg/getEpgInfoByChannelNew?c=<ch>&serviceId=tvcctv&d=yyyyMMdd&t=json
 * 返回 data.<ch>.list[]，含 title / startTime / endTime（Unix 秒）。
 * 无认证，按天缓存到 SharedPreferences，跨进程重启免重复请求。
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

    private static final String API = "https://api.cntv.cn/epg/getEpgInfoByChannelNew";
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
                List<Program> got = fetch("cctv1", dayKey());
                final boolean ok = got != null && !got.isEmpty();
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

    /* ==================== 网络 ==================== */

    private static List<Program> fetch(String ch, String d) {
        if (Sources.isXmltv(Sources.currentEpg())) return fetchXmltv(ch, d);
        try {
            String url = API + "?c=" + ch + "&serviceId=tvcctv&d=" + d + "&t=json";
            Map<String, String> h = new HashMap<String, String>();
            h.put("User-Agent", Sources.globalUa());
            h.put("Referer", "https://tv.cctv.com/");
            String body = Cctv.httpGet(url, h, 15000);
            if (body == null || body.length() == 0) return null;
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return null;
            JSONObject node = data.optJSONObject(ch);
            if (node == null) return null;
            JSONArray arr = node.optJSONArray("list");
            if (arr == null) return null;

            List<Program> out = new ArrayList<Program>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                long s = o.optLong("startTime", 0);
                long e = o.optLong("endTime", 0);
                String t = o.optString("title", "").trim();
                if (s <= 0 || e <= s) continue;
                out.add(new Program(s, e, t.length() == 0 ? "节目" : t));
            }
            if (out.isEmpty()) return null;
            save(ch, d, sourceTag(), out);
            return out;
        } catch (Throwable t) {
            // 只记日志，不覆盖播放链路的错误提示（EPG 挂了不影响看直播）
            Diag.log("EPG " + ch + " 拉取失败: " + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " " + t.getMessage()));
            return null;
        }
    }

    /** XMLTV 源：整份 e.xml 只拉一次/天，再按 tvg-id / tvg-name / 显示名匹配频道。 */
    private static List<Program> fetchXmltv(String ch, String d) {
        Sources.EpgSource src = Sources.currentEpg();
        String url = Sources.applyRawProxy(src.url);
        XmlTv.Data data = XmlTv.get(url, d);
        if (data == null) {
            if (!XmlTv.beginLoad()) return null;
            try {
                Map<String, String> h = new HashMap<String, String>();
                h.put("User-Agent", Sources.globalUa());
                // V10.33：按字节流读取，gzip 魔数(1f 8b)判断，流式解压解析，低内存。
                byte[] raw = Cctv.httpGetBytes(url, h, 25000);
                if (raw == null || raw.length < 100) throw new Exception("XMLTV 为空");
                boolean gz = raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B;
                data = XmlTv.parse(new java.io.ByteArrayInputStream(raw), gz);
                XmlTv.set(url, d, data);
                Diag.log("XMLTV " + (gz ? "gzip " : "") + raw.length + "B → "
                        + data.programs.size() + " 频道");
            } catch (Throwable t) {
                XmlTv.abortLoad();
                Diag.log("EPG XMLTV 解析失败: " + t.getClass().getSimpleName()
                        + (t.getMessage() == null ? "" : " " + t.getMessage()));
                return null;
            }
        }
        Channels.Ch c = Channels.byKey(ch);
        String epgId = c == null ? ch : (c.epgId.length() > 0 ? c.epgId : ch);
        List<Program> out = XmlTv.programsFor(data, epgId,
                c == null ? "" : c.name, c == null ? "" : c.tag);
        if (out == null || out.isEmpty()) return null;
        save(ch, d, sourceTag(), out);
        return out;
    }

    /* ==================== 本地缓存 ==================== */

    private static void save(String ch, String d, String tag, List<Program> list) {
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
