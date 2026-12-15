package com.cctv.live;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V10.43：分组与频道的内容管理（覆盖层，不改播放列表原文）。
 *
 * 语义（V10.43 修正）：
 *   - 分组改名 / 合并：两个分组改成同名 → 频道归入同一分组
 *   - 分组排序：保存分组顺序；「全部」里的频道按分组顺序重排并重新编号
 *   - 分组隐藏：隐藏后该分组频道从「全部」、频道页、电视指南中一并移除，剩余频道重新编号
 *   - 分组/频道隐藏、频道改名均在构建活动频道表时套用，播放列表重新拉取后仍生效
 *
 * 所有键以“显示名”（别名应用后的分组名）存储；改名时同步迁移排序与隐藏状态。
 */
final class ChannelEdit {
    private ChannelEdit() {}

    private static final String K_CAT_ALIAS = "edit_cat_alias";   // raw=display;;...
    private static final String K_CAT_ORDER = "edit_cat_order";   // display us display
    private static final String K_CAT_HIDE  = "edit_cat_hide";    // display us display
    private static final String K_CH_HIDE   = "edit_ch_hide";     // key1,key2
    private static final String K_CH_RENAME = "edit_ch_rename";   // key=v;;key2=v2

    /** 列表分隔符：分组名可能含逗号，用不可见控制符避免冲突。 */
    private static final String SEP = "\u001F";

    /** 分组计算结果：all = 含隐藏分组的完整顺序；visible = 可见分组（保持相对顺序）。 */
    static final class Groups {
        final List<String> all;
        final List<String> visible;
        Groups(List<String> a, List<String> v) { all = a; visible = v; }
    }

    /* ==================== 分组 ==================== */

    static String catAlias(String raw) {
        if (raw == null || raw.length() == 0) return "";
        String v = mapOf(K_CAT_ALIAS).get(raw);
        return v == null || v.length() == 0 ? raw : v;
    }

    /**
     * V10.43：按显示名改名（可能同时改了别名合并后的多个原始分组）。
     * 改名后原分组的排序位置与隐藏状态迁移到新名字；改回原名则视为取消别名。
     */
    static void renameGroup(String oldDisplay, String newDisplay) {
        if (oldDisplay == null || oldDisplay.length() == 0) return;
        if (newDisplay == null) newDisplay = "";
        newDisplay = newDisplay.trim();
        if (newDisplay.length() == 0 || newDisplay.equals(oldDisplay)) return;

        Map<String, String> alias = mapOf(K_CAT_ALIAS);
        List<String> keys = new ArrayList<String>(alias.keySet());
        for (String k : keys) {
            if (oldDisplay.equals(alias.get(k))) alias.put(k, newDisplay);
        }
        // 原分组本身没有别名时，也记录一条（原分组名 → 新名）
        if (!oldDisplay.equals(newDisplay)) alias.put(oldDisplay, newDisplay);
        // 清理恒等映射
        List<String> dup = new ArrayList<String>();
        for (Map.Entry<String, String> e : alias.entrySet()) {
            if (e.getKey().equals(e.getValue())) dup.add(e.getKey());
        }
        for (String k : dup) alias.remove(k);
        saveMap(K_CAT_ALIAS, alias);

        migrateOrder(oldDisplay, newDisplay);
        migrateHide(oldDisplay, newDisplay);
    }

    private static void migrateOrder(String oldName, String newName) {
        List<String> order = catOrder();
        if (order.isEmpty()) return;
        if (!order.contains(oldName)) return;
        List<String> out = new ArrayList<String>();
        for (String s : order) {
            String n = s.equals(oldName) ? newName : s;
            if (!out.contains(n)) out.add(n);
        }
        setCatOrder(out);
    }

    private static void migrateHide(String oldName, String newName) {
        Set<String> hide = setOf(K_CAT_HIDE);
        if (!hide.contains(oldName)) return;
        hide.remove(oldName);
        hide.add(newName);
        saveSet(K_CAT_HIDE, hide);
    }

    static boolean catHidden(String display) {
        if (display == null) return false;
        return setOf(K_CAT_HIDE).contains(display);
    }

    static void setCatHidden(String display, boolean hide) {
        if (display == null || display.length() == 0) return;
        Set<String> s = setOf(K_CAT_HIDE);
        if (hide) s.add(display); else s.remove(display);
        saveSet(K_CAT_HIDE, s);
    }

    static List<String> catOrder() {
        return loadList(K_CAT_ORDER);
    }

    static void setCatOrder(List<String> order) {
        saveList(K_CAT_ORDER, order);
    }

    /** 在当前分组顺序里上移(-1)/下移(+1)，并落库。 */
    static void moveCat(String display, int dir) {
        List<String> order = new ArrayList<String>(catOrder());
        if (!order.contains(display)) return;
        int i = order.indexOf(display);
        int j = i + dir;
        if (j < 0 || j >= order.size()) return;
        order.set(i, order.get(j));
        order.set(j, display);
        setCatOrder(order);
    }

    /** 由显示名反查原始分类名（保留兼容）。 */
    static String rawCat(String display) {
        if (display == null) return "";
        Map<String, String> m = mapOf(K_CAT_ALIAS);
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (display.equals(e.getValue())) return e.getKey();
        }
        return display;
    }

    /* ==================== 频道 ==================== */

    static boolean chHidden(String key) {
        if (key == null) return false;
        return setOf(K_CH_HIDE).contains(key);
    }

    static void setChHidden(String key, boolean hide) {
        if (key == null || key.length() == 0) return;
        Set<String> s = setOf(K_CH_HIDE);
        if (hide) s.add(key); else s.remove(key);
        saveSet(K_CH_HIDE, s);
    }

    static String chRename(String key) {
        if (key == null) return "";
        String v = mapOf(K_CH_RENAME).get(key);
        return v == null ? "" : v;
    }

    static void setChRename(String key, String name) {
        if (key == null || key.length() == 0) return;
        Map<String, String> m = mapOf(K_CH_RENAME);
        if (name == null || name.trim().length() == 0) m.remove(key);
        else m.put(key, name.trim());
        saveMap(K_CH_RENAME, m);
    }

    /* ==================== 覆盖层应用 ==================== */

    /**
     * 由原始分组集合算出：含隐藏分组的完整顺序 all + 可见分组 visible。
     * 顺序 = 已保存顺序 ∩ 当前分组，其余按原文出现顺序追加。
     */
    static Groups buildGroups(Set<String> rawCats) {
        Map<String, String> alias = mapOf(K_CAT_ALIAS);
        Set<String> merged = new LinkedHashSet<String>();
        if (rawCats != null) {
            for (String c : rawCats) {
                if (c == null || c.length() == 0) continue;
                String name = alias.get(c);
                if (name == null || name.length() == 0) name = c;
                if (Channels.CAT_ALL.equals(name) || Channels.CAT_FAV.equals(name)) continue;
                merged.add(name);
            }
        }
        List<String> all = new ArrayList<String>();
        for (String o : catOrder()) {
            if (merged.remove(o)) all.add(o);
        }
        all.addAll(merged);

        Set<String> hide = setOf(K_CAT_HIDE);
        List<String> visible = new ArrayList<String>();
        for (String s : all) if (!hide.contains(s)) visible.add(s);
        return new Groups(all, visible);
    }

    /**
     * 过一遍频道列表：
     *  - 隐藏分组里的频道整条剔除（「全部」/指南/搜索同步消失）
     *  - 频道改名、分组别名
     *  - 按分组顺序稳定排序，并重新编号 1..N
     */
    static List<Channels.Ch> applyChannels(List<Channels.Ch> in, Groups g) {
        List<Channels.Ch> out = new ArrayList<Channels.Ch>();
        if (in == null || g == null) return out;
        Map<String, String> rename = mapOf(K_CH_RENAME);
        Set<String> hideCh = setOf(K_CH_HIDE);
        Set<String> visible = new LinkedHashSet<String>(g.visible);
        Map<String, Integer> orderIdx = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < g.all.size(); i++) orderIdx.put(g.all.get(i), i);

        List<Channels.Ch> kept = new ArrayList<Channels.Ch>();
        List<String> keptCats = new ArrayList<String>();
        for (int i = 0; i < in.size(); i++) {
            Channels.Ch c = in.get(i);
            if (hideCh.contains(c.key)) continue;
            String disp = catAlias(c.cat);
            if (disp == null || disp.length() == 0) disp = c.cat;
            if (disp == null || disp.length() == 0) continue;
            if (Channels.CAT_ALL.equals(disp) || Channels.CAT_FAV.equals(disp)) continue;
            if (!visible.contains(disp)) continue;     // 分组已隐藏 → 频道一并隐藏
            String newName = c.name;
            String r = rename.get(c.key);
            if (r != null && r.length() > 0) newName = r;
            Channels.Ch nc = new Channels.Ch(c.no, c.key, newName, c.tag, disp, c.color,
                    c.logo, c.stream, c.epgId, c.custom, c.catchup, c.catchupDays, c.urls);
            kept.add(nc);
            keptCats.add(disp);
        }

        // 稳定排序：按分组顺序（组内保持原顺序）
        Integer[] idx = new Integer[kept.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        final Map<String, Integer> ord = orderIdx;
        final List<String> cats = keptCats;
        java.util.Arrays.sort(idx, new java.util.Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                int ia = ord.containsKey(cats.get(a)) ? ord.get(cats.get(a)) : Integer.MAX_VALUE;
                int ib = ord.containsKey(cats.get(b)) ? ord.get(cats.get(b)) : Integer.MAX_VALUE;
                if (ia != ib) return ia - ib;
                return a - b;
            }
        });
        for (int k = 0; k < idx.length; k++) {
            Channels.Ch c = kept.get(idx[k]);
            out.add(new Channels.Ch(k + 1, c.key, c.name, c.tag, c.cat, c.color,
                    c.logo, c.stream, c.epgId, c.custom, c.catchup, c.catchupDays, c.urls));
        }
        return out;
    }

    /* ==================== 存储 ==================== */

    private static Map<String, String> mapOf(String key) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        String raw = Prefs.str(key, "");
        if (raw == null || raw.length() == 0) return out;
        String[] pairs = raw.split(";;");
        for (String p : pairs) {
            int i = p.indexOf('=');
            if (i <= 0) continue;
            out.put(p.substring(0, i), p.substring(i + 1));
        }
        return out;
    }

    private static void saveMap(String key, Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(";;");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        Prefs.put(key, sb.toString());
    }

    private static List<String> loadList(String key) {
        List<String> out = new ArrayList<String>();
        String raw = Prefs.str(key, "");
        if (raw == null || raw.length() == 0) return out;
        for (String p : raw.split(SEP)) if (p.length() > 0) out.add(p);
        return out;
    }

    private static void saveList(String key, List<String> list) {
        StringBuilder sb = new StringBuilder();
        if (list != null) {
            for (String v : list) {
                if (v == null || v.length() == 0) continue;
                if (sb.length() > 0) sb.append(SEP);
                sb.append(v);
            }
        }
        Prefs.put(key, sb.toString());
    }

    private static Set<String> setOf(String key) {
        return new LinkedHashSet<String>(loadList(key));
    }

    private static void saveSet(String key, Set<String> s) {
        saveList(key, new ArrayList<String>(s));
    }

    /** 清空全部覆盖层（恢复默认 / 清除缓存时一并重置）。 */
    static void clear() {
        Prefs.put(K_CAT_ALIAS, "");
        Prefs.put(K_CAT_ORDER, "");
        Prefs.put(K_CAT_HIDE, "");
        Prefs.put(K_CH_HIDE, "");
        Prefs.put(K_CH_RENAME, "");
    }
}
