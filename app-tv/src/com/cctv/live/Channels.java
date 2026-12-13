package com.cctv.live;

import java.util.ArrayList;
import java.util.List;

/** 频道表（与 BkChannel 明文通道逐路对应）。 */
final class Channels {
    private Channels() {}

    static final class Ch {
        final int no;
        final String key;
        final String name;
        final String tag;   // CCTV-5
        final String cat;   // 央视 / 高清 / 国际
        final int color;

        Ch(int no, String key, String name, String tag, String cat, int color) {
            this.no = no; this.key = key; this.name = name; this.tag = tag; this.cat = cat; this.color = color;
        }
    }

    static final String CAT_ALL = "全部";
    static final String CAT_FAV = "收藏";
    static final String CAT_CN = "央视";
    static final String CAT_UHD = "高清";
    static final String CAT_INTL = "国际";
    static final String CAT_WS = "卫视";

    static final String[] CATS = {CAT_ALL, CAT_CN, CAT_UHD, CAT_INTL, CAT_WS, CAT_FAV};

    static final List<Ch> ALL = new ArrayList<Ch>();

    private static void add(int no, String key, String name, String tag, String cat, int color) {
        ALL.add(new Ch(no, key, name, tag, cat, color));
    }

    static {
        add(1, "cctv1", "CCTV-1 综合", "CCTV-1", CAT_CN, 0xFFE23B3B);
        add(2, "cctv2", "CCTV-2 财经", "CCTV-2", CAT_CN, 0xFF2E7BD6);
        add(3, "cctv3", "CCTV-3 综艺", "CCTV-3", CAT_CN, 0xFF8E44AD);
        add(4, "cctv4", "CCTV-4 中文国际", "CCTV-4", CAT_CN, 0xFF16A085);
        add(5, "cctv5", "CCTV-5 体育", "CCTV-5", CAT_CN, 0xFFE67E22);
        add(6, "cctv5plus", "CCTV-5+ 体育赛事", "CCTV-5+", CAT_CN, 0xFFD35400);
        add(7, "cctv6", "CCTV-6 电影", "CCTV-6", CAT_CN, 0xFFC0392B);
        add(8, "cctv7", "CCTV-7 国防军事", "CCTV-7", CAT_CN, 0xFF4A6B3A);
        add(9, "cctv8", "CCTV-8 电视剧", "CCTV-8", CAT_CN, 0xFFB03A5B);
        add(10, "cctvjilu", "CCTV-9 纪录", "CCTV-9", CAT_CN, 0xFF2C7873);
        add(11, "cctv10", "CCTV-10 科教", "CCTV-10", CAT_CN, 0xFF3F51B5);
        add(12, "cctv11", "CCTV-11 戏曲", "CCTV-11", CAT_CN, 0xFF9C6B2F);
        add(13, "cctv12", "CCTV-12 社会与法", "CCTV-12", CAT_CN, 0xFF5D4037);
        add(14, "cctv13", "CCTV-13 新闻", "CCTV-13", CAT_CN, 0xFFC62828);
        add(15, "cctvchild", "CCTV-14 少儿", "CCTV-14", CAT_CN, 0xFFF9A825);
        add(16, "cctv15", "CCTV-15 音乐", "CCTV-15", CAT_CN, 0xFF7B1FA2);
        add(17, "cctv16", "CCTV-16 奥林匹克", "CCTV-16", CAT_CN, 0xFF00838F);
        add(18, "cctv17", "CCTV-17 农业农村", "CCTV-17", CAT_CN, 0xFF558B2F);
        add(19, "cctv4k", "CCTV-4K 超高清", "CCTV-4K", CAT_UHD, 0xFF455A64);
        add(20, "cctv8k", "CCTV-8K 超高清", "CCTV-8K", CAT_UHD, 0xFF37474F);
        add(21, "cgtn", "CGTN 英语", "CGTN", CAT_INTL, 0xFFB71C1C);
        add(22, "cgtnfr", "CGTN 法语", "CGTN-FR", CAT_INTL, 0xFF283593);
        add(23, "cgtnru", "CGTN 俄语", "CGTN-RU", CAT_INTL, 0xFF6A1B9A);
        add(24, "cgtnar", "CGTN 阿语", "CGTN-AR", CAT_INTL, 0xFF00695C);
        add(25, "cgtnes", "CGTN 西语", "CGTN-ES", CAT_INTL, 0xFFAD1457);
        add(26, "cgtndoc", "CGTN 纪录", "CGTN-DOC", CAT_INTL, 0xFF4E342E);
        add(27, "ahws", "安徽卫视", "安徽", CAT_WS, 0xFFC62828);
        add(28, "bjws", "北京卫视", "北京", CAT_WS, 0xFFD32F2F);
        add(29, "btws", "兵团卫视", "兵团", CAT_WS, 0xFFB71C1C);
        add(30, "cqws", "重庆卫视", "重庆", CAT_WS, 0xFFC62828);
        add(31, "dfws", "东方卫视", "东方", CAT_WS, 0xFFE53935);
        add(32, "dnws", "东南卫视", "东南", CAT_WS, 0xFF00897B);
        add(33, "gdws", "广东卫视", "广东", CAT_WS, 0xFF1E88E5);
        add(34, "gxws", "广西卫视", "广西", CAT_WS, 0xFFF9A825);
        add(35, "gzws", "贵州卫视", "贵州", CAT_WS, 0xFF6A1B9A);
        add(36, "hainanws", "海南卫视", "海南", CAT_WS, 0xFFEF6C00);
        add(37, "hbws", "河北卫视", "河北", CAT_WS, 0xFFEF6C00);
        add(38, "henanws", "河南卫视", "河南", CAT_WS, 0xFF1565C0);
        add(39, "hubeiws", "湖北卫视", "湖北", CAT_WS, 0xFF0277BD);
        add(40, "hunanws", "湖南卫视", "湖南", CAT_WS, 0xFFE65100);
        add(41, "jlws", "吉林卫视", "吉林", CAT_WS, 0xFFF57C00);
        add(42, "jsws", "江苏卫视", "江苏", CAT_WS, 0xFFC2185B);
        add(43, "jxws", "江西卫视", "江西", CAT_WS, 0xFFAD1457);
        add(44, "lnws", "辽宁卫视", "辽宁", CAT_WS, 0xFF6A1B9A);
        add(45, "sdws", "山东卫视", "山东", CAT_WS, 0xFF00838F);
        add(46, "sxws", "陕西卫视", "陕西", CAT_WS, 0xFFBF360C);
        add(47, "szws", "深圳卫视", "深圳", CAT_WS, 0xFFD81B60);
        add(48, "scws", "四川卫视", "四川", CAT_WS, 0xFFC62828);
        add(49, "tjws", "天津卫视", "天津", CAT_WS, 0xFF283593);
        add(50, "xjws", "新疆卫视", "新疆", CAT_WS, 0xFFEF6C00);
        add(51, "ynws", "云南卫视", "云南", CAT_WS, 0xFF00695C);
        add(52, "zjws", "浙江卫视", "浙江", CAT_WS, 0xFF1565C0);
    }

    static Ch byKey(String key) {
        for (int i = 0; i < ALL.size(); i++) if (ALL.get(i).key.equals(key)) return ALL.get(i);
        return ALL.get(0);
    }

    static int indexOf(String key) {
        for (int i = 0; i < ALL.size(); i++) if (ALL.get(i).key.equals(key)) return i;
        return 0;
    }

    static String nameOf(String key) { return byKey(key).name; }

    /** 分类过滤；收藏集合由 Prefs 提供。 */
    static List<Ch> filter(String cat, boolean[] favs) {
        List<Ch> out = new ArrayList<Ch>();
        for (int i = 0; i < ALL.size(); i++) {
            Ch c = ALL.get(i);
            if (CAT_ALL.equals(cat)) out.add(c);
            else if (CAT_FAV.equals(cat)) { if (i < favs.length && favs[i]) out.add(c); }
            else if (c.cat.equals(cat)) out.add(c);
        }
        return out;
    }

    /* ==================== 节目类型配色（EPG 块） ==================== */

    /** 按节目标题关键词推导类型，返回暗色调背景。UHF 的节目块用极暗的类型色，不刺眼。 */
    static int tintOf(String title) {
        return tintOf(title, 0xFF1A1A1C);
    }

    /**
     * 同上，但类型不明时用频道色的极暗版本兜底：
     * EPG 里大量节目标题（影视剧名、专题名）不含类型关键词，
     * 一律给中性灰会显得整屏发灰；用频道色压暗可保留一点色相，更接近 UHF 的质感。
     */
    static int tintOf(String title, int chColor) {
        if (title == null) return darkOf(chColor);
        String t = title;
        if (has(t, "新闻", "联播", "时讯", "报道", "访谈", "1+1", "直播间", "观察")) return 0xFF2A0E0E;
        if (has(t, "体育", "足球", "篮球", "乒乓", "羽", "赛事", "决赛", "奥运", "联赛", "WTT")) return 0xFF2A1508;
        if (has(t, "电影", "佳片", "影院", "剧场版")) return 0xFF25100C;
        if (has(t, "电视剧", "剧场", "强档", "连续剧")) return 0xFF260D17;
        if (has(t, "综艺", "盛典", "开门大吉", "晚会", "艺览")) return 0xFF1D0E28;
        if (has(t, "纪录", "探索", "发现", "寰宇", "大地")) return 0xFF0C1F1D;
        if (has(t, "动画", "少儿", "卡通")) return 0xFF2A2005;
        if (has(t, "音乐", "歌声", "演唱会")) return 0xFF1E0B26;
        if (has(t, "财经", "经济", "股市", "消费")) return 0xFF0B1726;
        return darkOf(chColor);
    }

    /** 频道色压到极暗底（保留色相），亮度控制在与其余类型色同一区间。 */
    private static int darkOf(int c) {
        int r = (int) (((c >> 16) & 0xFF) * 0.13f);
        int g = (int) (((c >> 8) & 0xFF) * 0.13f);
        int b = (int) ((c & 0xFF) * 0.13f);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static boolean has(String s, String... kw) {
        for (int i = 0; i < kw.length; i++) if (s.contains(kw[i])) return true;
        return false;
    }
}
