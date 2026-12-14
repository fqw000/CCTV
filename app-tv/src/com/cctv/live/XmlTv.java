package com.cctv.live;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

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
        Data d = new Data();
        XmlPullParser p = Xml.newPullParser();
        p.setInput(new StringReader(xml));
        // channel 表：id + display-name 都作为匹配别名
        Map<String, String> pendingNames = new HashMap<String, String>();
        int type = p.getEventType();
        String curId = null;
        while (type != XmlPullParser.END_DOCUMENT) {
            if (type == XmlPullParser.START_TAG) {
                String tag = p.getName();
                if ("channel".equals(tag)) {
                    curId = p.getAttributeValue(null, "id");
                    if (curId != null && curId.length() > 0) d.aliases.put(norm(curId), curId);
                } else if ("display-name".equals(tag) && curId != null) {
                    String v = p.nextText();
                    if (v != null && v.length() > 0) {
                        d.aliases.put(norm(v), curId);
                        pendingNames.put(norm(v), curId);
                    }
                    continue;
                } else if ("programme".equals(tag)) {
                    String cid = p.getAttributeValue(null, "channel");
                    String start = p.getAttributeValue(null, "start");
                    String stop = p.getAttributeValue(null, "stop");
                    String title = null;
                    int inner = p.next();
                    while (inner != XmlPullParser.END_DOCUMENT) {
                        if (inner == XmlPullParser.START_TAG && "title".equals(p.getName())) {
                            title = p.nextText(); break;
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
                    continue;
                }
            } else if (type == XmlPullParser.END_TAG && "channel".equals(p.getName())) {
                curId = null;
            }
            type = p.next();
        }
        return d;
    }

    /** 把频道显示名归一化后注册为别名，供直连频道匹配（tvg-name 常不在 channel 表里）。 */
    static void registerAlias(Data d, String name, String canonical) {
        if (d == null || name == null || canonical == null) return;
        d.aliases.put(norm(name), canonical);
    }

    static List<EpgRepo.Program> programsFor(Data d, String... names) {
        if (d == null) return null;
        for (String n : names) {
            if (n == null || n.length() == 0) continue;
            String canon = d.aliases.get(norm(n));
            if (canon == null) canon = norm(n);
            List<EpgRepo.Program> l = d.programs.get(canon);
            if (l != null && !l.isEmpty()) return l;
        }
        return null;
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

    private static long ts(String s) {
        if (s == null || s.length() < 12) return 0;
        try {
            String v = s.trim();
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss Z", Locale.CHINA);
            if (v.length() >= 18 && (v.charAt(14) == ' ' || v.charAt(14) == '+' || v.charAt(14) == '-')) {
                return f.parse(v).getTime() / 1000L;
            }
            return new SimpleDateFormat("yyyyMMddHHmmss", Locale.CHINA).parse(v.substring(0, 14)).getTime() / 1000L;
        } catch (ParseException e) {
            return 0;
        }
    }
}
