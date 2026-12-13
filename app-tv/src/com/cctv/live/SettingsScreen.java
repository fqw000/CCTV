package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 设置：UHF 式分组行列表。V10.14 加入数据源管理：
 *  - 电视指南（EPG 来源管理，对齐 UHF 设置-EPG-管理电视指南）
 *  - 播放列表（m3u8/txt 增删，每条可自定义 UA/Referer/Header）
 *  - 全局 User Agent（播放列表无自定义时使用）
 *  - 按键功能说明
 */
final class SettingsScreen extends Screen {

    private static final int HEADER = 0, ROW = 1, TOGGLE = 2, VALUE = 3, ACTION = 4;

    // 页面模式
    private static final int M_MAIN = 0, M_EPG = 1, M_PL = 2, M_PL_DETAIL = 3, M_UA = 4, M_KEYS = 5;
    private int mode = M_MAIN;

    private static final class Item {
        int kind;
        String title, desc, value;
        int action;
        float y;
        boolean focusable;
    }

    private static final int A_PREVIEW = 1, A_COLOR = 2, A_QUALITY = 3, A_REFRESH = 4,
            A_RECONNECT = 5, A_SOFT = 6, A_EPG_MANAGE = 7, A_PL_MANAGE = 8,
            A_UA = 9, A_KEYS = 10, A_LINE = 11;

    private final List<Item> items = new ArrayList<Item>();
    private final List<Integer> focusables = new ArrayList<Integer>();
    private int focusIdx = 0;
    private float scroll = 0;

    // 子页状态
    private int sel = 0;                 // 当前子页选中项
    private int editingPl = 0;           // 正在编辑的播放列表索引
    private boolean editingWhich = false; // detail: false=UA true=Referer/Headers

    private final Paint pRow = Ui.fill(0xEB1C1C1E);
    private final Paint pRowF = Ui.fill(0xFFFFFFFF);
    private final Paint pTrack = Ui.fill(0xFF3A3A3C);
    private final Paint pTrackOn = Ui.fill(Ui.ACCENT);
    private final Paint pKnob = Ui.fill(0xFFFFFFFF);
    private final Paint pChevron = Ui.stroke(0xFF8E8E93, Ui.dpf(1.4f));
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint pDelete = Ui.fill(0xFFFF5A4D);

    private final Paint tH1 = Ui.text(28f, Ui.TEXT, true);
    private final Paint tH2 = Ui.text(22f, Ui.TEXT, true);
    private final Paint tSec = Ui.text(10f, Ui.TEXT4, true);
    private final Paint tRow = Ui.text(13f, Ui.TEXT, false);
    private final Paint tRowF = Ui.text(13f, 0xFF0A0A0B, true);
    private final Paint tDesc = Ui.text(9.5f, Ui.TEXT3, false);
    private final Paint tDescF = Ui.text(9.5f, 0xFF5A5A5E, false);
    private final Paint tVal = Ui.text(11.5f, Ui.TEXT3, false);
    private final Paint tValF = Ui.text(11.5f, 0xFF3A3A3E, false);
    private final Paint tBody = Ui.text(12f, Ui.TEXT2, false);
    private final Paint tDel = Ui.text(11f, 0xFFFFFFFF, true);

    SettingsScreen(MainActivity a) { super(a); }

    void onEnterScreen() {
        mode = M_MAIN;
        build();
        focusIdx = 0;
        scroll = 0;
        invalidate();
    }

    private void build() {
        items.clear();
        focusables.clear();

        head("界面");
        row("焦点预热", "焦点停留即预取该频道线路，换台更快（不切换画面）", TOGGLE, A_PREVIEW);
        row("彩色台标与节目块", "关闭后统一灰度，降低视觉干扰", TOGGLE, A_COLOR);

        head("电视指南");
        row("管理电视指南", "自定义 / 删除 EPG 来源，选择一条生效", VALUE, A_EPG_MANAGE)
                .value = Sources.currentEpg().name;
        row("立即刷新节目单", "清除缓存并重新拉取", ACTION, A_REFRESH);

        head("播放列表");
        row("管理播放列表", "m3u8/txt 频道列表，每条可自定义请求头", VALUE, A_PL_MANAGE)
                .value = Sources.currentPlaylist().name;
        row("全局 User Agent", "播放列表未定义请求头时使用", VALUE, A_UA).value = "已设置";

        head("播放");
        row("清晰度", "按确定切换 · 同时作用于降级线路", VALUE, A_QUALITY);
        row("播放线路", "BK 优先·H5E 兜底 / 仅官网", VALUE, A_LINE)
                .value = new String[]{"BK 优先·兜底", "仅官网"}[Prefs.lineMode()];
        row("软解内核", "IJK 软解，解决降级 H5E 花屏/卡顿（重启生效）", TOGGLE, A_SOFT);
        row("重新连接", "强制重建当前频道推流", ACTION, A_RECONNECT);

        head("帮助与关于");
        row("按键功能说明", "遥控器 / 触摸操作一览", ACTION, A_KEYS);
        // 版本号从 APK manifest 读取，避免界面字符串与实际安装版本脱节。
        String ver;
        try {
            android.content.pm.PackageInfo pi = act.getPackageManager()
                    .getPackageInfo(act.getPackageName(), 0);
            ver = pi.versionName;
        } catch (Exception e) {
            ver = "unknown";
        }
        row("版本", "CCTV Live V" + ver, VALUE, 0).value = ver;
    }

    private void head(String title) {
        Item it = new Item();
        it.kind = HEADER; it.title = title; it.focusable = false;
        items.add(it);
    }

    private Item row(String title, String desc, int kind, int action) {
        Item it = new Item();
        it.kind = kind; it.title = title; it.desc = desc; it.action = action; it.focusable = true;
        items.add(it); focusables.add(items.size() - 1);
        return it;
    }

    private void layout() {
        float y = Ui.dpf(92);
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.kind == HEADER) { y += Ui.dpf(3); it.y = y; y += Ui.dpf(18); }
            else { it.y = y; y += Ui.dpf(37) + Ui.dpf(4); }
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        if (mode == M_EPG) { drawEpg(c); return; }
        if (mode == M_PL) { drawPl(c); return; }
        if (mode == M_PL_DETAIL) { drawPlDetail(c); return; }
        if (mode == M_UA) { drawUa(c); return; }
        if (mode == M_KEYS) { drawKeys(c); return; }
        layout();
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(Ui.BG));
        float x0 = Ui.contentX();
        float w = Math.min(Ui.dpf(700), W - x0 - Ui.dpf(40));

        Ui.drawTextTop(c, "设置", x0, Ui.dpf(36), tH1);

        int focusedItem = -1;
        if (focusIdx >= 0 && focusIdx < focusables.size()) focusedItem = focusables.get(focusIdx);

        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            float y = it.y - scroll;
            if (y < Ui.dpf(70) || y > H - Ui.dpf(10)) continue;
            if (it.kind == HEADER) { c.drawText(it.title, x0, y + Ui.dpf(14), tSec); continue; }

            boolean f = hasFocus() && i == focusedItem;
            Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(37), Ui.dpf(8), f ? pRowF : pRow);
            float tx = x0 + Ui.dpf(14);
            boolean hasDesc = it.desc != null && it.desc.length() > 0;
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            if (hasDesc) {
                c.drawText(it.title, tx, y + Ui.dpf(15.5f), tp);
                c.drawText(Ui.cut(it.desc, dp, w - Ui.dpf(190)), tx, y + Ui.dpf(28), dp);
            } else Ui.textLeft(c, it.title, tx, y + Ui.dpf(18.5f), tp);

            float rx = x0 + w - Ui.dpf(14);
            if (it.kind == TOGGLE) {
                boolean on = it.action == A_PREVIEW ? Prefs.preview()
                        : it.action == A_SOFT ? Prefs.softDecode() : Prefs.colorful();
                drawToggle(c, rx, y, on);
            } else if (it.kind == VALUE) {
                String v = valueOf(it);
                Paint vp = f ? tValF : tVal;
                float vw = vp.measureText(v);
                c.drawText(Ui.cut(v, vp, Ui.dpf(220)), rx - vw - Ui.dpf(10), y + Ui.dpf(22.5f), vp);
                Icons.draw(c, Icons.CHEVRON, rx - Ui.dpf(3), y + Ui.dpf(18.5f), Ui.dpf(9),
                        f ? 0xFF8E8E93 : 0xFF6E6E73, 1.4f);
            } else if (it.kind == ACTION) {
                Icons.draw(c, Icons.CHEVRON, rx - Ui.dpf(3), y + Ui.dpf(18.5f), Ui.dpf(9),
                        f ? 0xFF8E8E93 : 0xFF6E6E73, 1.4f);
            }
        }

        Ui.drawTextTop(c, "上下 选择 · 确定 进入 · 返回 首页", x0, H - Ui.dpf(22),
                Ui.text(10f, Ui.TEXT4, false));
    }

    private String valueOf(Item it) {
        switch (it.action) {
            case A_QUALITY: return Prefs.qualityLabel();
            case A_LINE: return new String[]{"BK 优先·兜底", "仅官网"}[Prefs.lineMode()];
            case A_EPG_MANAGE: return Sources.currentEpg().name;
            case A_PL_MANAGE: return Sources.currentPlaylist().name;
            case A_UA: return "已设置";
            default: return it.value;
        }
    }

    private void drawToggle(Canvas c, float rx, float y, boolean on) {
        float tw = Ui.dpf(28), th = Ui.dpf(16);
        float ty = y + (Ui.dpf(37) - th) / 2f;
        Ui.rr(c, rx - tw, ty, rx, ty + th, th / 2f, on ? pTrackOn : pTrack);
        float kr = th / 2f - Ui.dpf(1.5f);
        float kx = on ? rx - th / 2f : rx - tw + th / 2f;
        c.drawCircle(kx, ty + th / 2f, kr, pKnob);
    }

    /* ==================== 子页：EPG 来源 ==================== */

    private void drawEpg(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(Ui.BG));
        float x0 = Ui.contentX(), w = Math.min(Ui.dpf(760), W - x0 - Ui.dpf(40));
        Ui.drawTextTop(c, "管理电视指南", x0, Ui.dpf(36), tH2);
        List<Sources.EpgSource> l = Sources.epgSources();
        int cur = Sources.epgSel();
        float y = Ui.dpf(96);
        for (int i = 0; i < l.size(); i++) {
            Sources.EpgSource s = l.get(i);
            boolean f = hasFocus() && i == sel;
            Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(52), Ui.dpf(8), f ? pRowF : pRow);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            c.drawText(s.name, x0 + Ui.dpf(14), y + Ui.dpf(20), tp);
            c.drawText(Ui.cut(s.url, dp, w - Ui.dpf(160)), x0 + Ui.dpf(14), y + Ui.dpf(38), dp);
            if (i == cur) {
                Ui.rr(c, x0 + w - Ui.dpf(70), y + Ui.dpf(14), x0 + w - Ui.dpf(14), y + Ui.dpf(32),
                        Ui.dpf(9), pAccent);
                Ui.textCenter(c, "生效", x0 + w - Ui.dpf(42), y + Ui.dpf(23),
                        Ui.text(9.5f, 0xFF0A0A0B, true));
            }
            y += Ui.dpf(58);
        }
        // 添加按钮
        boolean addF = hasFocus() && sel == l.size();
        Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(44), Ui.dpf(8), addF ? pRowF : pRow);
        Ui.textCenter(c, "+ 添加电视指南来源", x0 + w / 2f, y + Ui.dpf(22), addF ? tRowF : tRow);
        Ui.drawTextTop(c, "确定 选择/添加 · 菜单 删除 · 返回 后退", x0, H - Ui.dpf(22), tBody);
    }

    /* ==================== 子页：播放列表 ==================== */

    private void drawPl(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(Ui.BG));
        float x0 = Ui.contentX(), w = Math.min(Ui.dpf(760), W - x0 - Ui.dpf(40));
        Ui.drawTextTop(c, "播放列表", x0, Ui.dpf(36), tH2);
        List<Sources.Playlist> l = Sources.playlists();
        int cur = Sources.plSel();
        float y = Ui.dpf(96);
        for (int i = 0; i < l.size(); i++) {
            Sources.Playlist p = l.get(i);
            boolean f = hasFocus() && i == sel;
            Ui.rr(c, x0, y, x0 + w, y + Ui.contentX(), Ui.dpf(8), f ? pRowF : pRow);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            c.drawText(p.name, x0 + Ui.dpf(14), y + Ui.dpf(20), tp);
            c.drawText(Ui.cut(p.url, dp, w - Ui.dpf(160)), x0 + Ui.dpf(14), y + Ui.dpf(38), dp);
            if (p.ua != null && p.ua.length() > 0)
                c.drawText("自定义请求头", x0 + w - Ui.dpf(120), y + Ui.dpf(20),
                        Ui.text(9f, f ? 0xFF0A0A0B : Ui.ACCENT, true));
            if (i == cur) Ui.rr(c, x0 + w - Ui.dpf(3), y + Ui.dpf(8), x0 + w, y + Ui.dpf(48), Ui.dpf(1.5f), pAccent);
            y += Ui.dpf(62);
        }
        boolean addF = hasFocus() && sel == l.size();
        Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(44), Ui.dpf(8), addF ? pRowF : pRow);
        Ui.textCenter(c, "+ 添加播放列表", x0 + w / 2f, y + Ui.dpf(22), addF ? tRowF : tRow);
        Ui.drawTextTop(c, "确定 选择 · 信息 编辑请求头 · 菜单 删除 · 返回 后退", x0, H - Ui.dpf(22), tBody);
    }

    private void drawPlDetail(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(Ui.BG));
        float x0 = Ui.contentX(), w = Math.min(Ui.dpf(760), W - x0 - Ui.dpf(40));
        Sources.Playlist p = Sources.playlists().get(editingPl);
        Ui.drawTextTop(c, "请求头 · " + p.name, x0, Ui.dpf(36), tH2);
        String[] labels = {"User-Agent", "Referer", "自定义 Header"};
        String[] vals = {p.ua, p.referer, p.headers};
        float y = Ui.dpf(100);
        for (int i = 0; i < 3; i++) {
            boolean f = hasFocus() && i == sel;
            Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(54), Ui.dpf(8), f ? pRowF : pRow);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            String v = (vals[i] == null || vals[i].length() == 0) ? "（使用全局默认）" : vals[i];
            c.drawText(labels[i], x0 + Ui.dpf(14), y + Ui.dpf(20), tp);
            c.drawText(Ui.cut(v, dp, w - Ui.dpf(160)), x0 + Ui.dpf(14), y + Ui.dpf(40), dp);
            y += Ui.dpf(60);
        }
        Ui.drawTextTop(c, "自定义 Header 格式：Name: Value，多条用 | 分隔", x0, H - Ui.dpf(40), tBody);
        Ui.drawTextTop(c, "确定 编辑 · 返回 后退", x0, H - Ui.dpf(22), tBody);
    }

    private void drawUa(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(Ui.BG));
        float x0 = Ui.contentX(), w = Math.min(Ui.dpf(760), W - x0 - Ui.dpf(40));
        Ui.drawTextTop(c, "全局 User Agent", x0, Ui.dpf(36), tH2);
        Ui.drawTextTop(c, "播放列表未定义自己的 User-Agent 时使用", x0, Ui.dpf(70), tBody);
        Ui.rr(c, x0, Ui.dpf(104), x0 + w, Ui.dpf(190), Ui.dpf(10), pRow);
        String[] lines = Ui.wrap(Sources.globalUa(), tBody, w - Ui.dpf(28), 3);
        for (int i = 0; i < lines.length; i++)
            c.drawText(lines[i], x0 + Ui.dpf(14), Ui.dpf(130) + i * Ui.lineHeight(tBody), tBody);
        Ui.drawTextTop(c, "确定 编辑 · 返回 后退", x0, H - Ui.dpf(22), tBody);
    }

    private void drawKeys(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(Ui.BG));
        float x0 = Ui.contentX();
        Ui.drawTextTop(c, "按键功能说明", x0, Ui.dpf(30), tH2);
        String[] lines = {
                "【首页】 左右 选择 · 确定 进入 · 返回 二次确认退出",
                "【直播频道】 上下左右 移动焦点 · 确定 全屏播放 · 菜单 收藏/取消",
                "  进入频道页焦点在分组，向下进入频道区；返回先回分组再回首页",
                "【播放页】 上/下 换台 · 左/右 回放（无回放则不响应）",
                "  确定 显示/隐藏信息 · 信息 清晰度 · 菜单 半屏节目单",
                "  音量+/- 调节音量 · 返回 退出播放",
                "  点击频道名：频道列表 · 点击线路/清晰度标签：选择",
                "【电视指南】 上下左右 选择节目 · 确定 播放 · 返回 首页",
                "【设置】 上下 选择 · 确定 进入/切换 · 返回 首页",
                "【手机】 直接触摸按钮/卡片；横竖屏自适应"
        };
        float y = Ui.dpf(74);
        for (String s : lines) {
            if (y > H - Ui.dpf(20)) break;
            c.drawText(s, x0, y, tBody);
            y += Ui.dpf(26);
        }
    }

    private void ensureVisible() {
        if (mode != M_MAIN) return;
        layout();
        if (focusIdx < 0 || focusIdx >= focusables.size()) return;
        Item it = items.get(focusables.get(focusIdx));
        float H = getHeight();
        float top = it.y - scroll, bottom = top + Ui.dpf(37);
        if (top < Ui.dpf(90)) scroll -= (Ui.dpf(90) - top);
        if (bottom > H - Ui.dpf(34)) scroll += (bottom - (H - Ui.dpf(34)));
        if (scroll < 0) scroll = 0;
    }

    private int subCount() {
        if (mode == M_EPG) return Sources.epgSources().size() + 1;
        if (mode == M_PL) return Sources.playlists().size() + 1;
        if (mode == M_PL_DETAIL) return 3;
        return 1;
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        if (mode == M_KEYS) {
            if (keyCode == KeyEvent.KEYCODE_BACK) { mode = M_MAIN; invalidate(); }
            return true;
        }
        if (mode == M_UA) {
            if (keyCode == KeyEvent.KEYCODE_BACK) { mode = M_MAIN; invalidate(); return true; }
            if (isConfirm(keyCode)) {
                act.promptInput("全局 User Agent", Sources.globalUa(), new InputScreen.Cb() {
                    public void onDone(String v) { Sources.globalUa(v); toast("已保存 User Agent"); invalidate(); }
                    public void onCancel() {}
                });
            }
            return true;
        }
        if (mode == M_PL_DETAIL) {
            if (keyCode == KeyEvent.KEYCODE_BACK) { mode = M_PL; sel = editingPl; invalidate(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { sel = Math.max(0, sel - 1); invalidate(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { sel = Math.min(2, sel + 1); invalidate(); return true; }
            if (isConfirm(keyCode)) { editHeader(sel); return true; }
            return true;
        }
        if (mode == M_EPG) {
            int n = subCount();
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { sel = Math.max(0, sel - 1); invalidate(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { sel = Math.min(n - 1, sel + 1); invalidate(); return true; }
            if (keyCode == KeyEvent.KEYCODE_BACK) { mode = M_MAIN; build(); invalidate(); return true; }
            if (isConfirm(keyCode)) {
                List<Sources.EpgSource> l = Sources.epgSources();
                if (sel < l.size()) { Sources.epgSel(sel); toast("已选择 " + l.get(sel).name); invalidate(); }
                else addEpg();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) { deleteEpg(); return true; }
            return true;
        }
        if (mode == M_PL) {
            int n = subCount();
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { sel = Math.max(0, sel - 1); invalidate(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { sel = Math.min(n - 1, sel + 1); invalidate(); return true; }
            if (keyCode == KeyEvent.KEYCODE_BACK) { mode = M_MAIN; build(); invalidate(); return true; }
            if (isConfirm(keyCode)) {
                List<Sources.Playlist> l = Sources.playlists();
                if (sel < l.size()) { Sources.plSel(sel); toast("已选择 " + l.get(sel).name); invalidate(); }
                else addPl();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_INFO) { editPlHeaders(); return true; }
            if (keyCode == KeyEvent.KEYCODE_MENU) { deletePl(); return true; }
            return true;
        }

        // 主列表
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (focusIdx > 0) { focusIdx--; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focusIdx < focusables.size() - 1) { focusIdx++; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_BACK:
                act.goHome();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                activate();
                return true;
            default:
                return false;
        }
    }

    private static boolean isConfirm(int c) {
        return c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER || c == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private void toast(String s) { act.toast(s); }

    /* ==================== 数据源操作 ==================== */

    private void addEpg() {
        act.promptInput("电视指南名称", "", new InputScreen.Cb() {
            public void onDone(final String name) {
                act.promptInput("电视指南 URL", "https://", new InputScreen.Cb() {
                    public void onDone(String url) {
                        List<Sources.EpgSource> l = Sources.epgSources();
                        l.add(new Sources.EpgSource(name, url, false));
                        Sources.saveEpgSources(l);
                        Sources.epgSel(l.size() - 1);
                        toast("已添加"); invalidate();
                    }
                    public void onCancel() {}
                });
            }
            public void onCancel() {}
        });
    }

    private void deleteEpg() {
        List<Sources.EpgSource> l = Sources.epgSources();
        if (sel >= l.size()) { toast("没有可删除的项"); return; }
        Sources.EpgSource s = l.get(sel);
        if (s.builtin) { toast("内置来源不可删除"); return; }
        l.remove(sel); Sources.saveEpgSources(l);
        if (Sources.epgSel() >= l.size()) Sources.epgSel(Math.max(0, l.size() - 1));
        sel = Math.min(sel, Math.max(0, l.size()));
        toast("已删除 " + s.name); invalidate();
    }

    private void addPl() {
        act.promptInput("播放列表名称", "", new InputScreen.Cb() {
            public void onDone(final String name) {
                act.promptInput("播放列表 URL (m3u8/txt)", "https://", new InputScreen.Cb() {
                    public void onDone(String url) {
                        List<Sources.Playlist> l = Sources.playlists();
                        l.add(new Sources.Playlist(name, url, false));
                        Sources.savePlaylists(l);
                        Sources.plSel(l.size() - 1);
                        toast("已添加"); invalidate();
                    }
                    public void onCancel() {}
                });
            }
            public void onCancel() {}
        });
    }

    private void deletePl() {
        List<Sources.Playlist> l = Sources.playlists();
        if (sel >= l.size()) { toast("没有可删除的项"); return; }
        Sources.Playlist p = l.get(sel);
        if (p.builtin) { toast("内置列表不可删除"); return; }
        l.remove(sel); Sources.savePlaylists(l);
        if (Sources.plSel() >= l.size()) Sources.plSel(Math.max(0, l.size() - 1));
        sel = Math.min(sel, Math.max(0, l.size()));
        toast("已删除 " + p.name); invalidate();
    }

    private void editPlHeaders() {
        List<Sources.Playlist> l = Sources.playlists();
        if (sel >= l.size()) { toast("请先选择播放列表"); return; }
        editingPl = sel; sel = 0; mode = M_PL_DETAIL; invalidate();
    }

    private void editHeader(int which) {
        final List<Sources.Playlist> l = Sources.playlists();
        final Sources.Playlist p = l.get(editingPl);
        String title = which == 0 ? "User-Agent" : which == 1 ? "Referer" : "自定义 Header";
        String init = which == 0 ? p.ua : which == 1 ? p.referer : p.headers;
        act.promptInput(title, init, new InputScreen.Cb() {
            public void onDone(String v) {
                if (which == 0) p.ua = v; else if (which == 1) p.referer = v; else p.headers = v;
                Sources.savePlaylists(l);
                toast("已保存"); invalidate();
            }
            public void onCancel() {}
        });
    }

    private void activate() {
        if (focusIdx < 0 || focusIdx >= focusables.size()) return;
        Item it = items.get(focusables.get(focusIdx));
        switch (it.action) {
            case A_PREVIEW:
                Prefs.preview(!Prefs.preview());
                toast(Prefs.preview() ? "已开启焦点预热" : "已关闭焦点预热");
                break;
            case A_COLOR: Prefs.colorful(!Prefs.colorful()); break;
            case A_SOFT:
                Prefs.softDecode(!Prefs.softDecode());
                toast(Prefs.softDecode() ? "软解内核已开启 · 重启生效" : "软解内核已关闭 · 重启生效");
                break;
            case A_QUALITY: act.cycleQuality(); break;
            case A_LINE: act.openLinePickerFromSettings(); break;
            case A_REFRESH: EpgRepo.gc(); act.refreshEpg(); toast("正在重新拉取节目单…"); break;
            case A_RECONNECT: act.reconnect(); toast("正在重新连接…"); break;
            case A_EPG_MANAGE: sel = Sources.epgSel(); mode = M_EPG; invalidate(); return;
            case A_PL_MANAGE: sel = Sources.plSel(); mode = M_PL; invalidate(); return;
            case A_UA: mode = M_UA; invalidate(); return;
            case A_KEYS: mode = M_KEYS; invalidate(); return;
            default: break;
        }
        invalidate();
    }
}
