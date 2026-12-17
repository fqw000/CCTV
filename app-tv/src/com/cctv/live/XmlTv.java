package com.cctv.live;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.InputStream;
import java.io.StringReader;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** XMLTV（e.xml）解析器：仅用系统 XmlPullParser，无第三方依赖。 */
final class XmlTv {
    private XmlTv() {}

    static final class Data {
        final Map<String, String> aliases = new HashMap<String, String>(); // alias -> canonical id
        final Map<String, List<EpgRepo.Program>> programs = new HashMap<String, List<EpgRepo.Program>>();
    }

    private static Data cached;
    private static volatile boolean loading;
    private static String cachedUrl = "";
    private static String cachedDay = "";

    static Data get(String url, String day) {
        if (cached != null && url.equals(cachedUrl) && day.equals(cachedDay)) return cached;
        return null;
    }

    static void set(String url, String day, Data d) {
        cached = d; cachedUrl = url; cachedDay = day; loading = false;
    }

    static boolean beginLoad() {
        synchronized (XmlTv.class) {
            if (loading) return false;
            loading = true; return true;
        }
    }

    static void abortLoad() { loading = false; }

    static Data parse(String xml) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setInput(new StringReader(xml));
        return parse(p);
    }

    /**
     * V10.33：从字节流解析（支持 xml / xml.gz）。
     * 用 XmlPullParser 直接吃 InputStream，配合 GZIPInputStream 边解压边解析，
     * 避免把 6.8MB 解压结果整体读入内存（低占用，兼容 API23）。
     * @param gzipped true=字节流是 gzip（.gz），false=纯文本 xml
     */
    static Data parse(InputStream in, boolean gzipped) throws Exception {
        InputStream src = gzipped ? new java.util.zip.GZIPInputStream(in) : in;
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(src, "UTF-8");
            return parse(p);
        } finally {
            if (gzipped) { try { src.close(); } catch (Throwable ignore) {} }
        }
    }

    /** 解析核心：XmlPullParser 一次遍历，channel 别名 + programme 落 map。
     *  V10.34 修复：原实现在 display-name / programme 分支调用 nextText() 后
     *  直接 continue，跳过了循环末尾的 type=p.next()，导致 type 变量停留在陈旧的
     *  START_TAG，而 parser 实际已到 END_TAG；下一轮再次进入 display-name 分支时
     *  nextText() 在 END_TAG 上抛 "precondition: START_TAG"，XMLTV 解析 100% 失败。
     *  改为：不用 nextText()，手动 readText() 读文本；分支结束后用
     *  type=p.getEventType() 同步真实状态，由循环末尾统一推进。 */
    private static Data parse(XmlPullParser p) throws Exception {
        Data d = new Data();
        int type = p.getEventType();
        String curId = null;
        while (type != XmlPullParser.END_DOCUMENT) {
            if (type == XmlPullParser.START_TAG) {
                String tag = p.getName();
                if ("channel".equals(tag)) {
                    curId = p.getAttributeValue(null, "id");
                    if (curId != null && curId.length() > 0) d.aliases.put(norm(curId), curId);
                } else if ("display-name".equals(tag) && curId != null) {
                    String v = readText(p);
                    if (v != null && v.length() > 0) d.aliases.put(norm(v), curId);
                    // readText 结束于 END_TAG，同步 type 后由循环末尾推进
                    type = p.getEventType();
                } else if ("programme".equals(tag)) {
                    String cid = p.getAttributeValue(null, "channel");
                    String start = p.getAttributeValue(null, "start");
                    String stop = p.getAttributeValue(null, "stop");
                    String title = null;
                    int inner = p.next();
                    while (inner != XmlPullParser.END_DOCUMENT) {
                        if (inner == XmlPullParser.START_TAG && "title".equals(p.getName())) {
                            title = readText(p);
                            break;
                        }
                        if (inner == XmlPullParser.END_TAG && "programme".equals(p.getName())) break;
                        inner = p.next();
                    }
                    long s = ts(start), e = ts(stop);
                    if (cid != null && s > 0 && e > s) {
                        String canon = d.aliases.get(norm(cid));
                        if (canon == null) canon = cid;
                        List<EpgRepo.Program> l = d.programs.get(canon);
                        if (l == null) { l = new ArrayList<EpgRepo.Program>(); d.programs.put(canon, l); }
                        l.add(new EpgRepo.Program(s, e, title == null || title.length() == 0 ? "节目" : title.trim()));
                    }
                    // 内层可能停在 </title> 或 </programme> 的 END_TAG，统一同步真实状态
                    type = p.getEventType();
                }
            } else if (type == XmlPullParser.END_TAG && "channel".equals(p.getName())) {
                curId = null;
            }
            type = p.next();
        }
        return d;
    }

    /** 从当前 START_TAG 读取文本内容，遇到首个 END_TAG 返回。
     *  不使用 nextText()：它对 START_TAG 前置状态有强断言，遇到嵌套/空标签易抛异常。 */
    private static String readText(XmlPullParser p) throws Exception {
        StringBuilder sb = null;
        int t = p.next();
        while (t == XmlPullParser.TEXT) {
            String s = p.getText();
            if (s != null && s.length() > 0) {
                if (sb == null) sb = new StringBuilder(s.length());
                sb.append(s);
            }
            t = p.next();
        }
        return sb == null ? "" : sb.toString();
    }

    /** 把频道显示名归一化后注册为别名，供直连频道匹配（tvg-name 常不在 channel 表里）。 */
    static void registerAlias(Data d, String name, String canonical) {
        if (d == null || name == null || canonical == null) return;
        d.aliases.put(norm(name), canonical);
    }

    /**
     * V10.36：两级频道匹配（抄 UHF 的 tvg-id 精确 + 名称包含兜底）。
     *
     * 第一级：tvg-id / 别名精确匹配（norm 后查 aliases），覆盖官方源与规范 m3u。
     * 第二级：台名去括号、去清晰度、去非字母数字并转小写后做包含匹配，
     *        覆盖 "CCTV-1 综合高清" ↔ "CCTV1"、"湖南卫视(1080P)" ↔ "湖南卫视" 这类源。
     *        aliases 可能很大，只在第一级全未命中时才走第二级，且取最长命中项，
     *        避免短别名（如 "cctv"）误伤其它频道。
     */
    static List<EpgRepo.Program> programsFor(Data d, String... names) {
        if (d == null || names == null) return null;
        // 第一级：精确
        for (int pass = 0; pass < 2; pass++) {
            for (String n : names) {
                if (n == null || n.length() == 0) continue;
                String key = pass == 0 ? norm(n) : matchKey(n);
                if (key.length() == 0) continue;
                String canon = d.aliases.get(key);
                if (canon == null) canon = key;
                List<EpgRepo.Program> l = d.programs.get(canon);
                if (l != null && !l.isEmpty()) return l;
            }
        }
        // 第二级：包含（取最长命中的别名，最具体者优先）
        // V10.46：加语言一致性约束。原双向包含中 key 包含 alias 的方向过宽——
        // 一个长英文台名只要含有某个 4 字母别名子串就会误命中（历史脏缓存即由此产生）。
        // 现在要求：① 中英文不交叉匹配；② key 包含 alias 时 alias 必须是独立词
        // （前后为分隔符或边界，避免 "abcnews" 命中 "news"）；③ 仅保留 alias 包含 key 的方向用于
        // "CCTV-1 综合高清" ↔ "cctv1" 这类后缀扩展。
        for (String n : names) {
            if (n == null || n.length() == 0) continue;
            String key = matchKey(n);
            if (key.length() < 3) continue;
            boolean keyLatin = isLatin(key);
            String best = null;
            for (Map.Entry<String, String> e : d.aliases.entrySet()) {
                String alias = e.getKey();
                if (alias == null || alias.length() < 3) continue;
                if (isLatin(alias) != keyLatin) continue;   // 中英文不交叉
                boolean hit;
                if (containsChannel(alias, key)) {
                    // alias 包含 key：允许（"cctv1综合" ⊃ "cctv1"）
                    hit = true;
                } else {
                    // key 包含 alias：仅当 alias 在 key 中是独立片段（避免 news ⊂ oneamericannews）
                    hit = alias.length() >= 4 && containsWhole(key, alias);
                }
                if (!hit) continue;
                if (best == null || alias.length() > best.length()) best = alias;
            }
            if (best == null) continue;
            String canon = d.aliases.get(best);
            if (canon == null) canon = best;
            List<EpgRepo.Program> l = d.programs.get(canon);
            if (l != null && !l.isEmpty()) return l;
        }
        return null;
    }

    /** V10.46：是否纯拉丁字母/数字（判断中英文，避免跨语言误匹配）。 */
    private static boolean isLatin(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            // norm 后只剩 letter/digit；非 ASCII letter 视为中文/其他文字
            if (c > 127) return false;
        }
        return true;
    }

    /** V10.46：part 是否是 text 中「独立片段」——前面须是分隔符/数字边界或串首，
     *  后面须是串尾或数字边界。避免 "news" 在 "oneamericannews" 中间命中。 */
    private static boolean containsWhole(String text, String part) {
        if (part.length() == 0 || text.length() < part.length()) return false;
        int i = text.indexOf(part);
        while (i >= 0) {
            int end = i + part.length();
            boolean leftOk = i == 0 || Character.isDigit(text.charAt(i - 1));
            boolean rightOk = end == text.length() || Character.isDigit(text.charAt(end));
            if (leftOk && rightOk) return true;
            i = text.indexOf(part, end);
        }
        return false;
    }

    /** 包含匹配时排除数字续接：cctv1 不得命中 cctv10 / cctv100。
     *  alias/key 均为 norm 后的纯字母数字串，命中位置之后若紧跟数字视为不同频道。 */
    private static boolean containsChannel(String text, String part) {
        if (part.length() == 0 || text.length() < part.length()) return false;
        int i = text.indexOf(part);
        while (i >= 0) {
            int end = i + part.length();
            if (end == text.length() || !Character.isDigit(text.charAt(end))) return true;
            i = text.indexOf(part, end);
        }
        return false;
    }

    /** 台名归一化：去括号内容、去清晰度标记，再按 norm 去符号转小写。
     *  V10.42：补「CCTV-5+ → cctv5plus」「中央1台 → cctv1」「XX频道/直播/测试/备用」等杂乱源写法。 */
    static String matchKey(String s) {
        if (s == null) return "";
        String v = s;
        v = v.replaceAll("\\([^)]*\\)", " ")
             .replaceAll("\\[[^]]*\\]", " ")
             .replaceAll("（[^）]*）", " ")
             .replaceAll("【[^】]*】", " ")
             .replaceAll("［[^］]*］", " ");
        v = v.replaceAll("(?i)\\b(4k|8k|uhd|fhd|1080p|720p|576p|480p|360p|hd|sd)\\b", " ");
        v = v.replaceAll("高清|超清|蓝光|标清|原画", " ");
        v = v.replace("+", " plus ").replace("＋", " plus ");
        v = v.replace("中央电视台", "cctv").replace("中央", "cctv");
        v = v.replaceAll("(频道|直播|测试|备用|剧场|台)$", " ");
        return norm(v);
    }

    static String norm(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) b.append(Character.toLowerCase(c));
        }
        return b.toString();
    }

    /* V10.34：SimpleDateFormat 构造昂贵，原实现每个 programme 都 new 两次
     * （39305 个节目 ≈ 8 万次构造）。用 ThreadLocal 复用，解析线程池内零重复构造。 */
    private static final ThreadLocal<SimpleDateFormat> TS_TZ =
            new ThreadLocal<SimpleDateFormat>() {
                protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.CHINA);
                }
            };
    private static final ThreadLocal<SimpleDateFormat> TS_PLAIN =
            new ThreadLocal<SimpleDateFormat>() {
                protected SimpleDateFormat initialValue() {
                    return new SimpleDateFormat("yyyyMMddHHmmss", Locale.CHINA);
                }
            };

    private static long ts(String s) {
        if (s == null || s.length() < 12) return 0;
        try {
            String v = s.trim();
            if (v.length() >= 18 && (v.charAt(14) == ' ' || v.charAt(14) == '+' || v.charAt(14) == '-')) {
                return TS_TZ.get().parse(v).getTime() / 1000L;
            }
            return TS_PLAIN.get().parse(v.substring(0, 14)).getTime() / 1000L;
        } catch (ParseException e) {
            return 0;
        }
    }
}
