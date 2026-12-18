package com.cctv.live;

import java.util.ArrayList;
import java.util.List;

/**
 * 频道表。
 *
 * V10.27：内置官方频道仍是默认数据，但 ALL 改为可替换的活动频道表——
 * 用户指定自定义播放列表后，PlaylistRepo 解析出的频道会整体替换 ALL，
 * 全应用（频道页/指南/播放器/EPG）无需改动即可跟随切换。
 */
final class Channels {
    private Channels() {}

    static final class Ch {
        final int no;
        final String key;
        final String name;
        final String tag;
        final String cat;
        final int color;
        /* V10.27 自定义播放列表字段 */
        final String logo;     // tvg-logo
        final String stream;   // 直连 m3u8/ts（主线路）
        final String epgId;    // tvg-id / tvg-name，用于 XMLTV 匹配
        final boolean custom;  // true = 来自用户播放列表，不走 BK/H5E
        /* V10.42：catchup 回看 + 多线路聚合 */
        final String catchup;     // catchup-source 模板（""=不支持回看）
        final int catchupDays;    // catchup-days（0=未知）
        final String[] urls;      // 全部线路地址（urls[0] = 主线路）

        Ch(int no, String key, String name, String tag, String cat, int color) {
            this(no, key, name, tag, cat, color, "", "", "", false);
        }

        Ch(int no, String key, String name, String tag, String cat, int color,
           String logo, String stream, String epgId, boolean custom) {
            this(no, key, name, tag, cat, color, logo, stream, epgId, custom, "", 0, null);
        }

        Ch(int no, String key, String name, String tag, String cat, int color,
           String logo, String stream, String epgId, boolean custom,
           String catchup, int catchupDays, String[] urls) {
            this.no = no; this.key = key; this.name = name; this.tag = tag;
            this.cat = cat; this.color = color;
            this.logo = logo == null ? "" : logo;
            this.stream = stream == null ? "" : stream;
            this.epgId = epgId == null ? "" : epgId;
            this.custom = custom;
            this.catchup = catchup == null ? "" : catchup;
            this.catchupDays = catchupDays;
            if (urls == null || urls.length == 0) {
                this.urls = this.stream.length() == 0 ? new String[0] : new String[]{this.stream};
            } else {
                this.urls = urls;
            }
        }

        /** 线路数量（至少 1 条有地址的线路）。 */
        int lineCount() { return Math.max(1, urls.length); }

        /** 第 i 条线路地址（越界回退主线路）。 */
        String urlAt(int i) {
            if (urls.length == 0) return stream;
            if (i < 0 || i >= urls.length) return urls[0];
            return urls[i];
        }
    }

    static final String CAT_ALL = "全部";
    static final String CAT_FAV = "收藏";
    static final String CAT_CN = "央视";
    static final String CAT_UHD = "高清";
    static final String CAT_INTL = "国际";
    static final String CAT_WS = "卫视";
    static final String CAT_OTHER = "其他";

    /** 收藏置最左；默认焦点仍在「全部」。 */
    static String[] CATS = {CAT_FAV, CAT_ALL, CAT_CN, CAT_UHD, CAT_INTL, CAT_WS};

    /** 活动频道表（内置或用户播放列表）。 */
    static List<Ch> ALL = builtin();

    /** V10.43：全部分组（按当前排序，含已隐藏分组），供分组管理页展示与恢复。 */
    static List<String> ALL_GROUPS = new ArrayList<String>();

    private static List<Ch> builtin() {
        List<Ch> out = new ArrayList<Ch>();
        out.add(new Ch(1, "cctv1", "CCTV-1 综合", "CCTV-1", CAT_CN, 0xFFE23B3B));
        out.add(new Ch(2, "cctv2", "CCTV-2 财经", "CCTV-2", CAT_CN, 0xFF2E7BD6));
        out.add(new Ch(3, "cctv3", "CCTV-3 综艺", "CCTV-3", CAT_CN, 0xFF8E44AD));
        out.add(new Ch(4, "cctv4", "CCTV-4 中文国际", "CCTV-4", CAT_CN, 0xFF16A085));
        out.add(new Ch(5, "cctv5", "CCTV-5 体育", "CCTV-5", CAT_CN, 0xFFE67E22));
        out.add(new Ch(6, "cctv5plus", "CCTV-5+ 体育赛事", "CCTV-5+", CAT_CN, 0xFFD35400));
        out.add(new Ch(7, "cctv6", "CCTV-6 电影", "CCTV-6", CAT_CN, 0xFFC0392B));
        out.add(new Ch(8, "cctv7", "CCTV-7 国防军事", "CCTV-7", CAT_CN, 0xFF4A6B3A));
        out.add(new Ch(9, "cctv8", "CCTV-8 电视剧", "CCTV-8", CAT_CN, 0xFFB03A5B));
        out.add(new Ch(10, "cctvjilu", "CCTV-9 纪录", "CCTV-9", CAT_CN, 0xFF2C7873));
        out.add(new Ch(11, "cctv10", "CCTV-10 科教", "CCTV-10", CAT_CN, 0xFF3F51B5));
        out.add(new Ch(12, "cctv11", "CCTV-11 戏曲", "CCTV-11", CAT_CN, 0xFF9C6B2F));
        out.add(new Ch(13, "cctv12", "CCTV-12 社会与法", "CCTV-12", CAT_CN, 0xFF5D4037));
        out.add(new Ch(14, "cctv13", "CCTV-13 新闻", "CCTV-13", CAT_CN, 0xFFC62828));
        out.add(new Ch(15, "cctvchild", "CCTV-14 少儿", "CCTV-14", CAT_CN, 0xFFF9A825));
        out.add(new Ch(16, "cctv15", "CCTV-15 音乐", "CCTV-15", CAT_CN, 0xFF7B1FA2));
        out.add(new Ch(17, "cctv16", "CCTV-16 奥林匹克", "CCTV-16", CAT_CN, 0xFF00838F));
        out.add(new Ch(18, "cctv17", "CCTV-17 农业农村", "CCTV-17", CAT_CN, 0xFF558B2F));
        out.add(new Ch(19, "cctv4k", "CCTV-4K 超高清", "CCTV-4K", CAT_UHD, 0xFF455A64));
        out.add(new Ch(20, "cctv8k", "CCTV-8K 超高清", "CCTV-8K", CAT_UHD, 0xFF37474F));
        out.add(new Ch(21, "cgtn", "CGTN 英语", "CGTN", CAT_INTL, 0xFFB71C1C));
        out.add(new Ch(22, "cgtnfr", "CGTN 法语", "CGTN-FR", CAT_INTL, 0xFF283593));
        out.add(new Ch(23, "cgtnru", "CGTN 俄语", "CGTN-RU", CAT_INTL, 0xFF6A1B9A));
        out.add(new Ch(24, "cgtnar", "CGTN 阿语", "CGTN-AR", CAT_INTL, 0xFF00695C));
        out.add(new Ch(25, "cgtnes", "CGTN 西语", "CGTN-ES", CAT_INTL, 0xFFAD1457));
        out.add(new Ch(26, "cgtndoc", "CGTN 纪录", "CGTN-DOC", CAT_INTL, 0xFF4E342E));
        out.add(new Ch(27, "ahws", "安徽卫视", "安徽", CAT_WS, 0xFFC62828));
        out.add(new Ch(28, "bjws", "北京卫视", "北京", CAT_WS, 0xFFD32F2F));
        out.add(new Ch(29, "btws", "兵团卫视", "兵团", CAT_WS, 0xFFB71C1C));
        out.add(new Ch(30, "cqws", "重庆卫视", "重庆", CAT_WS, 0xFFC62828));
        out.add(new Ch(31, "dfws", "东方卫视", "东方", CAT_WS, 0xFFE53935));
        out.add(new Ch(32, "dnws", "东南卫视", "东南", CAT_WS, 0xFF00897B));
        out.add(new Ch(33, "gdws", "广东卫视", "广东", CAT_WS, 0xFF1E88E5));
        out.add(new Ch(34, "gxws", "广西卫视", "广西", CAT_WS, 0xFFF9A825));
        out.add(new Ch(35, "gzws", "贵州卫视", "贵州", CAT_WS, 0xFF6A1B9A));
        out.add(new Ch(36, "hainanws", "海南卫视", "海南", CAT_WS, 0xFFEF6C00));
        out.add(new Ch(37, "hbws", "河北卫视", "河北", CAT_WS, 0xFFEF6C00));
        out.add(new Ch(38, "henanws", "河南卫视", "河南", CAT_WS, 0xFF1565C0));
        out.add(new Ch(39, "hubeiws", "湖北卫视", "湖北", CAT_WS, 0xFF0277BD));
        out.add(new Ch(40, "hunanws", "湖南卫视", "湖南", CAT_WS, 0xFFE65100));
        out.add(new Ch(41, "jlws", "吉林卫视", "吉林", CAT_WS, 0xFFF57C00));
        out.add(new Ch(42, "jsws", "江苏卫视", "江苏", CAT_WS, 0xFFC2185B));
        out.add(new Ch(43, "jxws", "江西卫视", "江西", CAT_WS, 0xFFAD1457));
        out.add(new Ch(44, "lnws", "辽宁卫视", "辽宁", CAT_WS, 0xFF6A1B9A));
        out.add(new Ch(45, "sdws", "山东卫视", "山东", CAT_WS, 0xFF00838F));
        out.add(new Ch(46, "sxws", "陕西卫视", "陕西", CAT_WS, 0xFFBF360C));
        out.add(new Ch(47, "szws", "深圳卫视", "深圳", CAT_WS, 0xFFD81B60));
        out.add(new Ch(48, "scws", "四川卫视", "四川", CAT_WS, 0xFFC62828));
        out.add(new Ch(49, "tjws", "天津卫视", "天津", CAT_WS, 0xFF283593));
        out.add(new Ch(50, "xjws", "新疆卫视", "新疆", CAT_WS, 0xFFEF6C00));
        out.add(new Ch(51, "ynws", "云南卫视", "云南", CAT_WS, 0xFF00695C));
        out.add(new Ch(52, "zjws", "浙江卫视", "浙江", CAT_WS, 0xFF1565C0));
        return out;
    }

    /** V10.33：内置频道表副本，供第三方播放列表"叠加"（而非替换）时使用。 */
    static List<Ch> builtinList() { return builtin(); }

    /** 内置频道的默认分组。 */
    static String[] builtinCats() {
        return new String[]{CAT_FAV, CAT_ALL, CAT_CN, CAT_UHD, CAT_INTL, CAT_WS};
    }

    /** 由 PlaylistRepo 调用，整体替换活动频道表、分组条与全部分组（含隐藏）。 */
    static void setActive(List<Ch> list, String[] cats, List<String> allGroups) {
        ALL = (list == null || list.isEmpty()) ? builtin() : new ArrayList<Ch>(list);
        CATS = (cats == null || cats.length == 0)
                ? new String[]{CAT_FAV, CAT_ALL} : cats;
        ALL_GROUPS = allGroups == null ? new ArrayList<String>() : new ArrayList<String>(allGroups);
    }

    static void resetBuiltin() {
        ALL = builtin();
        CATS = new String[]{CAT_FAV, CAT_ALL, CAT_CN, CAT_UHD, CAT_INTL, CAT_WS};
        ALL_GROUPS = new ArrayList<String>();
        ALL_GROUPS.add(CAT_CN); ALL_GROUPS.add(CAT_UHD);
        ALL_GROUPS.add(CAT_INTL); ALL_GROUPS.add(CAT_WS);
    }

    /**
     * S6 修复：找不到返回 null（原返回首频道，导致 EPG 归属校验把"不存在频道"误判为首频道、
     * 收藏/上次频道错误关联）。全部调用点（ownerOf/urlOf/custom/lineCount/XmltvEpgSource）均已判空。
     */
    static Ch byKey(String key) {
        if (key == null) return null;
        for (int i = 0; i < ALL.size(); i++) if (ALL.get(i).key.equals(key)) return ALL.get(i);
        return null;
    }

    /** S6 修复：找不到返回 -1（原返回 0，与调用方普遍的 idx>=0 检查语义矛盾）。 */
    static int indexOf(String key) {
        if (key == null) return -1;
        for (int i = 0; i < ALL.size(); i++) if (ALL.get(i).key.equals(key)) return i;
        return -1;
    }

    static String nameOf(String key) {
        Ch c = byKey(key);
        return c == null ? key : c.name;
    }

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

    /* ==================== 节目类型配色 ==================== */

    static int tintOf(String title) { return tintOf(title, 0xFF1A1A1C); }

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
