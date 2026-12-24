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
import java.util.concurrent.ConcurrentHashMap;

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

    /** V10.44：更新节目单回调（ok=false 时原有数据保持不变）。 */
    interface RefreshCb { void onDone(boolean ok, String message); }

    private static final EpgSource CNTV = new CntvEpgSource();
    private static final EpgSource XMLTV = new XmltvEpgSource();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    /** 网络/解析失败信号：与「该频道合法无节目单（返回 null）」区分，
     *  避免把无 EPG 频道误当源故障触发全局冷却。 */
    static final class FetchError extends RuntimeException {
        FetchError(String msg) { super(msg); }
    }

    /** V10.61 高占用优化：EPG 源整体不可用（DNS/网络失败）时进入冷却，
     *  仅统计真正的网络/解析失败（FetchError），不含合法空节目单。 */
    private static volatile int failStreak = 0;
    private static volatile long coolUntil = 0L;
    private static final int FAIL_LIMIT = 4;              // 连续网络失败 4 次即冷却
    private static final long COOL_MS = 60_000L;          // 冷却 60 秒
    private static final Handler UI = new Handler(Looper.getMainLooper());

    // C1 修复：主线程(prefetch/绘制)与 POOL 工作线程并发读写，改用并发容器杜绝 HashMap/HashSet 竞态。
    private static final Map<String, List<Program>> CACHE = new ConcurrentHashMap<String, List<Program>>();
    private static final Set<String> LOADING = ConcurrentHashMap.newKeySet();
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

    /**
     * V10.59：节目单缓存有效期——缓存到"节目清单最后一条结束时间"前。
     * 超过有效期（最后节目已结束）视为过期，触发重新拉取，避免显示昨日残留。
     */
    private static boolean withinValidity(List<Program> list) {
        if (list == null || list.isEmpty()) return false;
        long maxEnd = 0;
        for (int i = 0; i < list.size(); i++) {
            long e = list.get(i).end;
            if (e > maxEnd) maxEnd = e;
        }
        if (maxEnd <= 0) return true;   // 无有效结束时间，沿用原逻辑
        long now = System.currentTimeMillis() / 1000L;
        // 留 5 分钟余量：节目单最后节目结束前 5 分钟即视为临期，提前刷新
        return now < maxEnd - 300L;
    }

    /** 已缓存且仍在节目单有效期内则直接返回，否则返回 null 并触发后台加载。 */
    static List<Program> get(final String ch, final Cb cb) {
        String d = dayKey();
        List<Program> list = CACHE.get(ch);
        if (list != null && withinValidity(list)) return list;

        list = fromPrefs(ch, d, sourceTag());
        if (list != null && withinValidity(list)) {
            CACHE.put(ch, list);
            return list;
        }
        // V10.61：源整体失败冷却期内不再发请求（缓存/本地已优先返回）
        if (System.currentTimeMillis() < coolUntil) return null;
        if (!LOADING.contains(ch)) {
            LOADING.add(ch);
            POOL.execute(new Runnable() {
                public void run() {
                    List<Program> got = null;
                    final boolean[] netErr = {false};
                    for (int attempt = 0; attempt < 3 && got == null && !netErr[0]; attempt++) {
                        if (attempt > 0) {
                            try { Thread.sleep(1200L * attempt); } catch (InterruptedException ignore) {}
                        }
                        try {
                            got = fetch(ch, dayKey());
                        } catch (FetchError e) {
                            netErr[0] = true;   // 网络/源故障：计入失败冷却，不再无谓重试
                        }
                    }
                    final List<Program> gotF = got;
                    UI.post(new Runnable() {
                        public void run() {
                            LOADING.remove(ch);
                            if (gotF != null && !gotF.isEmpty()) {
                                CACHE.put(ch, gotF);
                                failStreak = 0; coolUntil = 0L;   // 有成功即解除冷却
                            } else if (netErr[0]) {
                                // 仅网络/源故障计入冷却；合法空节目单不触发
                                long now = System.currentTimeMillis();
                                if (now >= coolUntil) {   // 冷却期内不重复累加/刷屏
                                    failStreak++;
                                    if (failStreak >= FAIL_LIMIT) {
                                        coolUntil = now + COOL_MS;
                                        Diag.log("EPG 连续网络失败 " + failStreak + " 次 → 冷却 " + (COOL_MS / 1000) + "s");
                                    }
                                }
                            }
                            // V10.46：无论成功/失败都通知 UI 重绘。
                            // 原实现仅在成功时回调，失败时 LOADING 已清除但画面仍停在
                            // "正在获取节目单…"（isLoading 已 false，却无刷新触发），
                            // 国际频道等无 EPG 频道会一直显示"正在获取"。
                            if (cb != null) cb.onLoaded(ch);
                            if (global != null) global.onLoaded(ch);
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
        return tagOf(Sources.currentEpg());
    }

    private static String tagOf(Sources.EpgSource s) {
        if (s == null || s.url == null) return "cntv";
        if (s.url.equals(Sources.EPG_CCTV)) return "cntv";
        if (s.url.equals(Sources.EPG_XMLTV)) return "xmltv";
        return "x" + Integer.toHexString(Math.abs(s.url.hashCode()));
    }

    /* ==================== V10.44：校验后覆盖（杜绝负更新） ==================== */

    /** 只更新当前生效的 EPG 源：先完整下载解析，有效才覆盖本地缓存与内存缓存。 */
    static void refreshCurrent(final RefreshCb cb) {
        final Sources.EpgSource src = Sources.currentEpg();
        final String d = dayKey();
        POOL.execute(new Runnable() {
            public void run() {
                Object[] r = refreshOne(src, d, true);
                final boolean ok = (Boolean) r[0];
                final String msg = (String) r[1];
                UI.post(new Runnable() {
                    public void run() { if (cb != null) cb.onDone(ok, msg); }
                });
            }
        });
    }

    /** 更新所有已配置的 EPG 源：逐个下载校验，成功才覆盖该源自己的缓存，失败保留旧数据。 */
    static void refreshAll(final RefreshCb cb) {
        final List<Sources.EpgSource> list = Sources.epgSources();
        final String d = dayKey();
        final int cur = Sources.epgSel();
        POOL.execute(new Runnable() {
            public void run() {
                int okN = 0, failN = 0, skipN = 0;
                for (int i = 0; i < list.size(); i++) {
                    // V10.57：按源自动更新开关——关闭的源跳过（当前生效源始终更新，不影响在看的节目单）
                    Sources.EpgSource src = list.get(i);
                    if (!src.autoUpdate && i != cur) { skipN++; continue; }
                    Object[] r = refreshOne(src, d, i == cur);
                    if ((Boolean) r[0]) okN++; else failN++;
                }
                final int fOk = okN, fFail = failN, fSkip = skipN;
                final String msg = (fOk == 0 && fFail == 0)
                        ? "没有可更新的 EPG 源（已关闭自动更新）"
                        : fOk == 0
                        ? "全部 " + fFail + " 个 EPG 源更新失败（已保留原数据）"
                        : "已更新 " + fOk + " 个 EPG 源"
                                + (fFail > 0 ? "，失败 " + fFail + " 个" : "")
                                + (fSkip > 0 ? "，跳过 " + fSkip + " 个（已关闭）" : "")
                                + (fFail > 0 || fSkip > 0 ? "（已保留原数据）" : "");
                UI.post(new Runnable() {
                    public void run() { if (cb != null) cb.onDone(fOk > 0, msg); }
                });
            }
        });
    }

    /**
     * V10.58/T4：启动后台自动更新 EPG——严格按每个源的 autoUpdate 开关过滤，
     * 当前生效源也尊重其开关（与手动「更新所有EPG」强制刷当前源不同）。
     * 静默执行，无需 UI 回调。
     */
    static void autoRefreshAll() {
        if (!Prefs.epgAutoUpdate()) return;
        final List<Sources.EpgSource> list = Sources.epgSources();
        final String d = dayKey();
        final int cur = Sources.epgSel();
        POOL.execute(new Runnable() {
            public void run() {
                for (int i = 0; i < list.size(); i++) {
                    Sources.EpgSource src = list.get(i);
                    if (!src.autoUpdate) continue;               // 按源开关，当前源同样遵守
                    refreshOne(src, d, i == cur);
                }
            }
        });
    }

    /**
     * 刷新单个 EPG 源。返回 {Boolean ok, String message}。
     * 只有下载并解析出有效节目单后才写入缓存；失败时不动任何已有缓存。
     */
    private static Object[] refreshOne(final Sources.EpgSource src, final String d, final boolean current) {
        final String tag = tagOf(src);
        try {
            if (Sources.isXmltv(src)) {
                // V10.60/B4：EPG 源 URL 路径必须是 xml 文件，避免把任意链接当节目单拉。
                if (!Sources.allowedEpgUrl(src.url)) {
                    return new Object[]{Boolean.FALSE, "EPG 地址不是 xml 文件"};
                }
                final XmlTv.Data data = XmltvEpgSource.download(src);
                if (data == null || data.programs.isEmpty()) {
                    return new Object[]{Boolean.FALSE, "节目单为空"};
                }
                // V10.58/T10：只要成功下载到节目数据就记录更新时间——
                // 原实现把 touchUpdate 放在 keys.isEmpty() 之后，fanmingming 的 e.xml
                // 若 tvg-id 没匹配上任何频道，就提前 return 导致「上次更新」始终不显示。
                Sources.touchUpdate("ep", src.url);
                final List<String> keys = new ArrayList<String>();
                final List<List<Program>> vals = new ArrayList<List<Program>>();
                for (int i = 0; i < Channels.ALL.size(); i++) {
                    Channels.Ch c = Channels.ALL.get(i);
                    String epgId = c.epgId.length() > 0 ? c.epgId : c.key;
                    List<Program> out = XmlTv.programsFor(data, epgId, c.name, c.tag);
                    if (out == null || out.isEmpty()) continue;
                    save(c.key, d, tag, out);
                    keys.add(c.key);
                    vals.add(out);
                }
                if (keys.isEmpty()) return new Object[]{Boolean.FALSE, "未匹配到任何频道"};
                if (current) {
                    final String url = Sources.applyRawProxy(src.url);
                    UI.post(new Runnable() {
                        public void run() {
                            XmlTv.set(url, d, data);
                            for (int i = 0; i < keys.size(); i++) CACHE.put(keys.get(i), vals.get(i));
                        }
                    });
                }
                Sources.touchUpdate("ep", src.url);   // V10.54：记录上次成功更新时间
                return new Object[]{Boolean.TRUE, keys.size() + " 路"};
            } else {
                final List<String> keys = new ArrayList<String>();
                final List<List<Program>> vals = new ArrayList<List<Program>>();
                CntvEpgSource s = new CntvEpgSource();
                for (int i = 0; i < Channels.ALL.size(); i++) {
                    Channels.Ch c = Channels.ALL.get(i);
                    List<Program> got = s.fetch(c.key, d, tag);
                    if (got == null || got.isEmpty()) continue;
                    keys.add(c.key);
                    vals.add(got);
                }
                if (keys.isEmpty()) return new Object[]{Boolean.FALSE, "全部频道拉取失败"};
                if (current) {
                    UI.post(new Runnable() {
                        public void run() {
                            for (int i = 0; i < keys.size(); i++) CACHE.put(keys.get(i), vals.get(i));
                        }
                    });
                }
                Sources.touchUpdate("ep", src.url);   // V10.54：记录上次成功更新时间
                return new Object[]{Boolean.TRUE, keys.size() + " 路"};
            }
        } catch (Throwable t) {
            return new Object[]{Boolean.FALSE, t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage())};
        }
    }

    /** 当前正在播出的节目（无 EPG 返回 null）。 */
    static Program now(String ch) {
        List<Program> l = CACHE.get(ch);
        if (l == null) return null;
        long t = nowAdj();   // V10.53：按 EPG 源偏移对齐"正在播出"
        for (int i = 0; i < l.size(); i++) {
            Program p = l.get(i);
            if (p.start <= t && t < p.end) return p;
        }
        return null;
    }

    static Program next(String ch) {
        List<Program> l = CACHE.get(ch);
        if (l == null) return null;
        long t = nowAdj();   // V10.53：按 EPG 源偏移对齐"接下来"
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

    /**
     * V10.53：按当前 EPG 源的偏移量返回"用于比对节目表的当前时间"（秒）。
     * 节目 start/end 仍是源原始时间戳；偏移只作用于比较基准，改偏移无需重拉缓存、即时生效。
     * 正值=源时间整体偏慢（节目表落后真实时间），把比较基准前移，使"正在播出"对齐真实。
     */
    static long nowAdj() {
        Sources.EpgSource s = Sources.currentEpg();
        int offMin = s == null ? 0 : s.offsetMin;
        return System.currentTimeMillis() / 1000L - offMin * 60L;
    }

    /* ==================== 本地缓存 ==================== */

    /**
     * V10.46：缓存格式版本。旧格式（裸 JSON 数组）无归属校验，历史版本里
     * programsFor 包含匹配过宽，把北京卫视节目写进了大量国际频道的 key 下，
     * 造成「无节目单频道显示其他频道节目」。版本 2 写入归属摘要，读取时比对，
     * 不匹配即丢弃并重新拉取，从根本上杜绝脏缓存串台。
     */
    private static final int CACHE_VER = 2;

    /** 归属摘要：当前频道 identity（epgId + name），用于判定缓存是否属于本频道。 */
    private static String ownerOf(String ch) {
        Channels.Ch c = Channels.byKey(ch);
        if (c == null) return "";
        String epgId = c.epgId == null ? "" : c.epgId;
        String name = c.name == null ? "" : c.name;
        return epgId + "|" + name;
    }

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
            JSONObject wrapper = new JSONObject();
            wrapper.put("v", CACHE_VER);
            wrapper.put("c", ownerOf(ch));
            wrapper.put("p", a);
            sp.edit().putString("e_" + tag + "_" + ch + "_" + d, wrapper.toString()).apply();
        } catch (Throwable ignore) {}
    }

    private static List<Program> fromPrefs(String ch, String d, String tag) {
        if (sp == null) return null;
        String s = sp.getString("e_" + tag + "_" + ch + "_" + d, null);
        if (s == null) return null;
        try {
            JSONObject wrapper = new JSONObject(s);
            // 旧格式（裸数组）无归属字段 → 一律丢弃，强制重拉，清除历史脏数据
            if (wrapper.optInt("v", 0) != CACHE_VER) return null;
            String owner = wrapper.optString("c", "");
            String nowOwner = ownerOf(ch);
            // 归属不匹配（含频道 identity 变化）→ 丢弃脏缓存
            if (owner == null || !owner.equals(nowOwner)) return null;
            JSONArray a = wrapper.optJSONArray("p");
            if (a == null) return null;
            List<Program> out = new ArrayList<Program>(a.length());
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                out.add(new Program(o.getLong("s"), o.getLong("e"), o.getString("t")));
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable t) {
            // 解析失败（含旧格式裸数组抛 JSONException）→ 丢弃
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
