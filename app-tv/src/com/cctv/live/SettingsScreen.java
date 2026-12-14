package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 设置（V10.27）：与频道/指南同语言的 HUD 浮层。
 * 层级返回由本页自行消费，Activity 不再抢先回首页。
 */
final class SettingsScreen extends Screen {

    private static final int HEADER = 0, ROW = 1, TOGGLE = 2, VALUE = 3, ACTION = 4;

    private static final int M_MAIN = 0, M_EPG = 1, M_PL = 2, M_PL_EDIT = 3,
            M_UA = 4, M_KEYS = 5, M_ADV = 6;
    private int mode = M_MAIN;

    private static final class Item {
        int kind, action;
        String title, desc, value;
        float y;
        boolean focusable;
    }

    private static final int A_PREVIEW = 1, A_COLOR = 2, A_QUALITY = 3, A_REFRESH = 4,
            A_RECONNECT = 5, A_SOFT = 6, A_EPG_MANAGE = 7, A_PL_MANAGE = 8,
            A_UA = 9, A_KEYS = 10, A_LINE = 11, A_KEYSOUND = 12, A_DEBUG = 13,
            A_LOGO = 14, A_CLEAR = 15, A_TMDB = 16, A_PROXY = 17, A_ADV = 18,
            A_VERSION = 19;

    private final List<Item> items = new ArrayList<Item>();
    private final List<Integer> focusables = new ArrayList<Integer>();
    private int focusIdx = 0;
    private float scroll = 0;

    private int sel = 0;
    private int editingIndex = 0;

    private final Paint pDim = Ui.fill(0x9E000000);
    private final Paint pPanel = Ui.fill(0xF0171719);
    private final Paint pStroke = Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f));
    private final Paint pRow = Ui.fill(0xEC1D1D20);
    private final Paint pRowF = Ui.fill(0xFFFFFFFF);
    private final Paint pTrack = Ui.fill(0xFF3A3A3C);
    private final Paint pTrackOn = Ui.fill(Ui.ACCENT);
    private final Paint pKnob = Ui.fill(0xFFFFFFFF);
    private final Paint pChevron = Ui.stroke(0xFF8E8E93, Ui.dpf(1.4f));
    private final Paint pAccent = Ui.fill(Ui.ACCENT);

    private final Paint tH1 = Ui.text(28f, Ui.ACCENT, true);   // V10.28：主标题统一橙色 28sp
    private final Paint tH2 = Ui.text(19f, Ui.ACCENT, true);   // 二级标题同主题橙
    private final Paint tSec = Ui.text(10f, Ui.ACCENT, true);
    private final Paint tRow = Ui.text(12.5f, Ui.TEXT, false);
    private final Paint tRowF = Ui.text(12.5f, 0xFF0A0A0B, true);
    private final Paint tDesc = Ui.text(9f, Ui.TEXT3, false);
    private final Paint tDescF = Ui.text(9f, 0xFF5A5A5E, false);
    private final Paint tVal = Ui.text(11f, Ui.TEXT3, false);
    private final Paint tValF = Ui.text(11f, 0xFF3A3A3E, false);
    private final Paint tBody = Ui.text(11f, Ui.TEXT2, false);
    private final Paint tKeyCap = Ui.text(11f, Ui.TEXT, true);

    SettingsScreen(MainActivity a) { super(a); }

    void onEnterScreen() {
        mode = M_MAIN;
        build();
        focusIdx = 0;
        scroll = 0;
        invalidate();
    }

    private void build() {
        items.clear(); focusables.clear();

        head("界面");
        row("焦点预热", "焦点停留即预取线路，默认开启", TOGGLE, A_PREVIEW);
        row("彩色元素", "关闭后统一灰度", TOGGLE, A_COLOR);
        row("按键音", "使用系统按键音，默认开启", TOGGLE, A_KEYSOUND);

        head("电视指南");
        row("管理电视指南", "生效 / 编辑 / 删除 / 添加 EPG 源", VALUE, A_EPG_MANAGE)
                .value = Sources.currentEpg().name;
        row("立即刷新节目单", "清缓存并重新拉取", ACTION, A_REFRESH);

        head("播放列表");
        row("管理播放列表", "自定义 m3u；生效后仅显示列表内频道", VALUE, A_PL_MANAGE)
                .value = Sources.currentPlaylist().name;
        row("全局 User Agent", "播放列表未定义时使用", VALUE, A_UA).value = "已设置";

        head("播放");
        row("清晰度", "切换后重新拉流", VALUE, A_QUALITY);
        row("播放线路", "自定义列表不参与 BK/H5E", VALUE, A_LINE)
                .value = new String[]{"BK 优先·兜底", "仅官网"}[Prefs.lineMode()];
        row("软解内核", "IJK 软解，重启生效", TOGGLE, A_SOFT);
        row("重新连接", "强制重建当前推流", ACTION, A_RECONNECT);

        head("高级");
        row("TMDB / 代理", "占位配置：API Key、TMDB 代理、raw 代理", VALUE, A_ADV).value = "配置";
        row("调试信息", "关闭后 HUD 不显示运行过程信息", TOGGLE, A_DEBUG);
        row("清除缓存", "EPG / 播放列表 / 台标缓存", ACTION, A_CLEAR);

        head("帮助与关于");
        row("按键功能说明", "遥控器 / 触摸操作一览", ACTION, A_KEYS);
        row("版本信息", "CCTV Live 版本号与构建信息", VALUE, A_VERSION).value = appVersion();
    }

    private String appVersion() {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
        } catch (Exception e) { return "unknown"; }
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

    /** 列表可用区顶部：标题（panelTop+10 起、约 34dp 高）下方留 10dp 间距。 */
    private float listTop() { return panelTop() + Ui.dpf(54); }

    private void layout() {
        float y = listTop();
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.kind == HEADER) { y += Ui.dpf(2); it.y = y; y += Ui.dpf(16); }
            else { it.y = y; y += Ui.dpf(34) + Ui.dpf(3); }
        }
    }

    private float panelTop() { return getHeight() * 0.30f; }   // V10.28：与电视指南/直播频道浮层顶部对齐

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, pDim);
        float px = Ui.contentX() - Ui.dpf(6), pw = Math.min(Ui.dpf(820), W - px - Ui.dpf(20));
        Ui.rr(c, px, panelTop(), px + pw, H, Ui.dpf(16), pPanel);
        Ui.rr(c, px, panelTop(), px + pw, H, Ui.dpf(16), pStroke);
        c.drawRect(px, H - Ui.dpf(16), px + pw, H, pPanel);

        if (mode == M_EPG) { drawSources(c, true); return; }
        if (mode == M_PL) { drawSources(c, false); return; }
        if (mode == M_PL_EDIT) { drawPlEdit(c); return; }
        if (mode == M_UA) { drawTextPage(c, "全局 User Agent", Sources.globalUa(), true); return; }
        if (mode == M_KEYS) { drawKeys(c); return; }
        if (mode == M_ADV) { drawAdv(c); return; }

        layout();
        float x0 = px + Ui.dpf(18);
        float w = pw - Ui.dpf(36);
        Ui.drawTextTop(c, "设置", x0, panelTop() + Ui.dpf(10), tH1);

        int focusedItem = -1;
        if (focusIdx >= 0 && focusIdx < focusables.size()) focusedItem = focusables.get(focusIdx);

        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            float y = it.y - scroll;
            if (y < listTop() || y > H - Ui.dpf(10)) continue;
            if (it.kind == HEADER) { c.drawText(it.title, x0, y + Ui.dpf(12), tSec); continue; }

            boolean f = hasFocus() && i == focusedItem;
            Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(34), Ui.dpf(7), f ? pRowF : pRow);
            float tx = x0 + Ui.dpf(12);
            boolean hasDesc = it.desc != null && it.desc.length() > 0;
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            if (hasDesc) {
                c.drawText(it.title, tx, y + Ui.dpf(14), tp);
                c.drawText(Ui.cut(it.desc, dp, w - Ui.dpf(180)), tx, y + Ui.dpf(26), dp);
            } else Ui.textLeft(c, it.title, tx, y + Ui.dpf(17), tp);

            float rx = x0 + w - Ui.dpf(12);
            if (it.kind == TOGGLE) {
                boolean on = toggleOn(it.action);
                float tw = Ui.dpf(28), th = Ui.dpf(16);
                float ty = y + (Ui.dpf(34) - th) / 2f;
                Ui.rr(c, rx - tw, ty, rx, ty + th, th / 2f, on ? pTrackOn : pTrack);
                float kr = th / 2f - Ui.dpf(1.5f);
                float kx = on ? rx - th / 2f : rx - tw + th / 2f;
                c.drawCircle(kx, ty + th / 2f, kr, pKnob);
            } else if (it.kind == VALUE) {
                String v = valueOf(it);
                Paint vp = f ? tValF : tVal;
                float vw = vp.measureText(v);
                c.drawText(Ui.cut(v, vp, Ui.dpf(210)), rx - vw - Ui.dpf(10), y + Ui.dpf(21), vp);
                Icons.draw(c, Icons.CHEVRON, rx - Ui.dpf(3), y + Ui.dpf(17), Ui.dpf(9),
                        f ? 0xFF8E8E93 : 0xFF6E6E73, 1.4f);
            }
            // ACTION 项没有二级菜单，不画 >
        }
        // V10.28：版本信息已从水印改为「帮助与关于 - 版本信息」行，此处不再绘制水印。
    }

    private boolean toggleOn(int a) {
        switch (a) {
            case A_PREVIEW: return Prefs.preview();
            case A_LOGO: return Prefs.showLogo();
            case A_KEYSOUND: return Prefs.keySound();
            case A_DEBUG: return Prefs.debug();
            case A_COLOR: return Prefs.colorful();
            case A_SOFT: return Prefs.softDecode();
            default: return false;
        }
    }

    private String valueOf(Item it) {
        switch (it.action) {
            case A_QUALITY: return Prefs.qualityLabel();
            case A_LINE: return new String[]{"BK 优先·兜底", "仅官网"}[Prefs.lineMode()];
            case A_EPG_MANAGE: return Sources.currentEpg().name;
            case A_PL_MANAGE: return Sources.currentPlaylist().name;
            case A_UA: return "已设置";
            case A_ADV: return "配置";
            default: return it.value;
        }
    }

    /* ==================== EPG / 播放列表管理 ==================== */

    private void drawSources(Canvas c, boolean epg) {
        float W = getWidth(), H = getHeight();
        float x0 = Ui.contentX(), w = Math.min(Ui.dpf(820), W - x0 - Ui.dpf(20));
        Ui.drawTextTop(c, epg ? "管理电视指南" : "管理播放列表", x0, panelTop() + Ui.dpf(10), tH2);
        int n = sourceCount(epg);
        float y = panelTop() + Ui.dpf(52);
        for (int i = 0; i < n; i++) {
            String name = sourceName(epg, i), url = sourceUrl(epg, i);
            boolean f = hasFocus() && sel == i;
            Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(50), Ui.dpf(8), f ? pRowF : pRow);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            c.drawText(name, x0 + Ui.dpf(14), y + Ui.dpf(20), tp);
            c.drawText(Ui.cut(url, dp, w - Ui.dpf(170)), x0 + Ui.dpf(14), y + Ui.dpf(38), dp);
            if (isActive(epg, i)) {
                Ui.rr(c, x0 + w - Ui.dpf(72), y + Ui.dpf(12), x0 + w - Ui.dpf(12), y + Ui.dpf(30),
                        Ui.dpf(9), pAccent);
                Ui.textCenter(c, "生效", x0 + w - Ui.dpf(42), y + Ui.dpf(21),
                        Ui.text(9.5f, 0xFF0A0A0B, true));
            }
            y += Ui.dpf(56);
        }
        boolean addF = hasFocus() && sel == n;
        Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(42), Ui.dpf(8), addF ? pRowF : pRow);
        Ui.textCenter(c, "+ 添加" + (epg ? "电视指南" : "播放列表"), x0 + w / 2f, y + Ui.dpf(21),
                addF ? tRowF : tRow);
        // V10.28：不再显示按键操作说明。
    }

    private int sourceCount(boolean epg) {
        return epg ? Sources.epgSources().size() : Sources.playlists().size();
    }
    private String sourceName(boolean epg, int i) {
        return epg ? Sources.epgSources().get(i).name : Sources.playlists().get(i).name;
    }
    private String sourceUrl(boolean epg, int i) {
        return epg ? Sources.epgSources().get(i).url : Sources.playlists().get(i).url;
    }
    private boolean isActive(boolean epg, int i) {
        return epg ? Sources.epgSel() == i : Sources.plSel() == i;
    }

    private void drawPlEdit(Canvas c) {
        float W = getWidth(), H = getHeight();
        float x0 = Ui.contentX(), w = Math.min(Ui.dpf(820), W - x0 - Ui.dpf(20));
        Sources.Playlist p = Sources.playlists().get(editingIndex);
        Ui.drawTextTop(c, "编辑 · " + p.name, x0, panelTop() + Ui.dpf(10), tH2);
        String[] labels = {"名称", "URL", "User-Agent", "Referer", "自定义 Header"};
        String[] vals = {p.name, p.url, p.ua, p.referer, p.headers};
        float y = panelTop() + Ui.dpf(48);
        for (int i = 0; i < labels.length; i++) {
            boolean f = hasFocus() && sel == i;
            Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(48), Ui.dpf(8), f ? pRowF : pRow);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            String v = vals[i] == null || vals[i].length() == 0 ? "（未设置）" : vals[i];
            c.drawText(labels[i], x0 + Ui.dpf(14), y + Ui.dpf(18), tp);
            c.drawText(Ui.cut(v, dp, w - Ui.dpf(160)), x0 + Ui.dpf(14), y + Ui.dpf(37), dp);
            y += Ui.dpf(54);
        }
        Ui.drawTextTop(c, "Header 格式：Name: Value，多条用 | 分隔", x0, H - Ui.dpf(20), tBody);
    }

    /** V10.28：文本详情页；showReset=true 时提供「恢复默认」可焦点按钮（全局 UA）。 */
    private void drawTextPage(Canvas c, String title, String value, boolean showReset) {
        float W = getWidth(), H = getHeight();
        float x0 = Ui.contentX(), w = Math.min(Ui.dpf(820), W - x0 - Ui.dpf(20));
        Ui.drawTextTop(c, title, x0, panelTop() + Ui.dpf(10), tH2);
        Ui.rr(c, x0, panelTop() + Ui.dpf(48), x0 + w, panelTop() + Ui.dpf(132), Ui.dpf(8), pRow);
        String[] lines = Ui.wrap(value, tBody, w - Ui.dpf(28), 3);
        for (int i = 0; i < lines.length; i++)
            c.drawText(lines[i], x0 + Ui.dpf(14), panelTop() + Ui.dpf(72) + i * Ui.lineHeight(tBody), tBody);

        if (showReset) {
            boolean on = hasFocus() && sel == 1;
            float by = panelTop() + Ui.dpf(146);
            Ui.rr(c, x0, by, x0 + Ui.dpf(160), by + Ui.dpf(40), Ui.dpf(8), on ? pRowF : pRow);
            Ui.textCenter(c, "恢复默认", x0 + Ui.dpf(80), by + Ui.dpf(20),
                    on ? tRowF : tRow);
        }
    }

    private void drawAdv(Canvas c) {
        float W = getWidth(), H = getHeight();
        float x0 = Ui.contentX(), w = Math.min(Ui.dpf(820), W - x0 - Ui.dpf(20));
        Ui.drawTextTop(c, "TMDB / 代理（占位配置）", x0, panelTop() + Ui.dpf(10), tH2);
        String[] labels = {"TMDB API Key", "TMDB 代理地址", "raw 代理地址"};
        String[] vals = {Prefs.tmdbKey(), Prefs.tmdbProxy(), Prefs.rawProxy()};
        float y = panelTop() + Ui.dpf(48);
        for (int i = 0; i < labels.length; i++) {
            boolean f = hasFocus() && sel == i;
            Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(48), Ui.dpf(8), f ? pRowF : pRow);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            String v = vals[i] == null || vals[i].length() == 0 ? "（未设置）" : vals[i];
            c.drawText(labels[i], x0 + Ui.dpf(14), y + Ui.dpf(18), tp);
            c.drawText(Ui.cut(v, dp, w - Ui.dpf(160)), x0 + Ui.dpf(14), y + Ui.dpf(37), dp);
            y += Ui.dpf(54);
        }
        Ui.drawTextTop(c, "raw 代理用于 raw.githubusercontent.com 地址，可留空", x0, H - Ui.dpf(20), tBody);
    }

    private void drawKeys(Canvas c) {
        float W = getWidth(), H = getHeight();
        // 与主面板坐标系对齐：px=contentX-6, pw=min(820, ...)，子区 x0=px+18, w=pw-36
        float px = Ui.contentX() - Ui.dpf(6), pw = Math.min(Ui.dpf(820), W - px - Ui.dpf(20));
        float x0 = px + Ui.dpf(18), w = pw - Ui.dpf(36);
        Ui.drawTextTop(c, "按键功能说明", x0, panelTop() + Ui.dpf(10), tH2);
        String[][] groups = {
                {"首页", "左右 选择 · 确定 进入 · 上下 换台 · 返回 二次确认退出"},
                {"直播频道", "上下左右 移动焦点 · 确定 全屏播放 · 菜单 收藏\n返回 先回分组按钮，再回首页；分组左右循环"},
                {"播放页 · HUD 收起", "上下 换台 · 确定 暂停/播放（恢复重新拉实时流）\n左 频道列表 · 右 播放控件 · 菜单 电视指南 · 返回 退出"},
                {"播放页 · 控件 HUD", "上下左右 移动焦点 · 确定 执行 · 返回 关闭\n线路/分辨率就地选择；进度条左右微调、长按快进快退"},
                {"播放控件", "媒体信息 / 外部播放器 / 硬件解码 / 软解码 / 自适应帧率 / 直播进度"},
                {"电视指南", "上下 频道 · 左右 节目 · 确定 播放 · 菜单 回到当前时间 · 返回 上层"},
                {"设置", "上下 选择 · 确定 进入/切换 · 返回 逐层返回上级"},
                {"手机触摸", "滑动 = 方向键 · 轻点 = 确定；横竖屏自适应"}
        };
        // V10.28：标签宽度随文字自适应、正文裁切到剩余宽度、卡片高度按行数算，
        // 解决「文字溢出标签、内部背景溢出父面板」。
        Paint tKeyTag = Ui.text(9.5f, 0xFF0A0A0B, true);
        float y = panelTop() + Ui.dpf(46);
        float bottomLimit = H - Ui.dpf(14);
        for (String[] g : groups) {
            String[] lines = g[1].split("\\n");
            int lineN = Math.min(2, lines.length);
            float cardH = Ui.dpf(12 + 15 * lineN + 10);
            if (y + cardH > bottomLimit) break;
            Ui.rr(c, x0, y, x0 + w, y + cardH, Ui.dpf(8), pRow);

            // 标签：宽度按文字度量，最多占卡片 34%
            float maxTagW = w * 0.34f;
            String tagText = Ui.cut(g[0], tKeyTag, maxTagW - Ui.dpf(12));
            float tagW = Math.min(maxTagW, tKeyTag.measureText(tagText) + Ui.dpf(14));
            Ui.rr(c, x0 + Ui.dpf(10), y + Ui.dpf(9), x0 + Ui.dpf(10) + tagW,
                    y + Ui.dpf(9) + Ui.dpf(19), Ui.dpf(6), pAccent);
            Ui.textCenter(c, tagText, x0 + Ui.dpf(10) + tagW / 2f,
                    y + Ui.dpf(9) + Ui.dpf(9.5f), tKeyTag);

            // 正文：从标签右侧 + 间距开始，裁切到卡片右边界内
            float textX = x0 + Ui.dpf(10) + tagW + Ui.dpf(10);
            float textW = x0 + w - Ui.dpf(12) - textX;
            for (int i = 0; i < lineN; i++)
                c.drawText(Ui.cut(lines[i], tBody, textW), textX,
                        y + Ui.dpf(15 + i * 15), tBody);
            y += cardH + Ui.dpf(5);
        }
    }

    private void ensureVisible() {
        if (mode != M_MAIN) return;
        layout();
        if (focusIdx < 0 || focusIdx >= focusables.size()) return;
        Item it = items.get(focusables.get(focusIdx));
        float H = getHeight();
        float top = it.y - scroll, bottom = top + Ui.dpf(34);
        if (top < listTop()) scroll -= (listTop() - top);
        if (bottom > H - Ui.dpf(24)) scroll += (bottom - (H - Ui.dpf(24)));
        if (scroll < 0) scroll = 0;
    }

    /* ==================== 按键 ==================== */

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            switch (mode) {
                case M_MAIN: act.goHome(); break;
                case M_PL_EDIT: mode = M_PL; sel = editingIndex; break;
                default: mode = M_MAIN; build(); break;
            }
            invalidate(); return true;
        }
        if (mode == M_KEYS || mode == M_UA || mode == M_ADV) {
            if (mode == M_KEYS) return true;
            int n = mode == M_ADV ? 3 : mode == M_UA ? 2 : 1;
            if (isConfirm(keyCode)) {
                if (mode == M_UA) {
                    if (sel == 1) {
                        Sources.globalUa("");
                        toast("User Agent 已恢复默认");
                    } else editGlobalUa();
                } else editAdv(sel);
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(n - 1, sel + 1);
            invalidate(); return true;
        }
        if (mode == M_PL_EDIT) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(4, sel + 1);
            else if (isConfirm(keyCode)) editPlField(sel);
            invalidate(); return true;
        }
        if (mode == M_EPG || mode == M_PL) {
            boolean epg = mode == M_EPG;
            int n = sourceCount(epg);
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(n, sel + 1);
            else if (isConfirm(keyCode)) {
                if (sel < n) activateSource(epg, sel); else addSource(epg);
            } else if (keyCode == KeyEvent.KEYCODE_MENU && sel < n) deleteSource(epg, sel);
            else if (keyCode == KeyEvent.KEYCODE_INFO && sel < n) {
                if (epg) editEpg(sel);
                else { editingIndex = sel; sel = 0; mode = M_PL_EDIT; }
            }
            invalidate(); return true;
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (focusIdx > 0) { focusIdx--; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focusIdx < focusables.size() - 1) { focusIdx++; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_BACK:
                act.goHome(); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                activate(); return true;
            default:
                return false;
        }
    }

    private static boolean isConfirm(int c) {
        return c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER
                || c == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private void toast(String s) { act.toast(s); }

    private void activateSource(boolean epg, final int i) {
        if (epg) {
            activateEpgValidated(i);
        } else {
            Sources.plSel(i);
            toast("正在切换播放列表…");
            act.applyPlaylistChange();
            invalidate();
        }
    }

    /** V10.28：选中 EPG 后先临时切源并验证，拉到有效节目单才清缓存生效；
     *  失败则回滚到原来源，绝不「负更新」（不覆盖当前可用数据）。 */
    private void activateEpgValidated(final int target) {
        final int old = Sources.epgSel();
        Sources.epgSel(target);
        toast("正在验证节目单…");
        EpgRepo.probe(new EpgRepo.ProbeCb() {
            public void onResult(boolean ok) {
                if (ok) {
                    EpgRepo.clear();
                    toast("电视指南已生效 · " + Sources.epgSources().get(target).name);
                    act.refreshEpg();
                } else {
                    Sources.epgSel(old);
                    toast("节目单无效，已保留原来源");
                }
                invalidate();
            }
        });
    }

    private void addSource(final boolean epg) {
        // V10.28：名称 + URL 合并到同一弹窗（参考 UHF），不再分两次弹窗。
        act.promptPair(epg ? "添加电视指南" : "添加播放列表", "", "https://",
                new InputScreen.Cb2() {
            public void onDone(String name, String url) {
                if (epg) {
                    List<Sources.EpgSource> l = Sources.epgSources();
                    l.add(new Sources.EpgSource(name, url, false));
                    Sources.saveEpgSources(l);
                    activateEpgValidated(l.size() - 1);
                } else {
                    List<Sources.Playlist> l = Sources.playlists();
                    l.add(new Sources.Playlist(name, url, false));
                    Sources.savePlaylists(l);
                    Sources.plSel(l.size() - 1);
                    act.applyPlaylistChange();
                }
                toast("已添加并生效"); invalidate();
            }
            public void onCancel() {}
        });
    }

    private void deleteSource(boolean epg, int i) {
        if (epg) {
            List<Sources.EpgSource> l = Sources.epgSources();
            if (l.get(i).builtin) { toast("内置来源不可删除"); return; }
            l.remove(i); Sources.saveEpgSources(l);
            if (Sources.epgSel() >= l.size()) Sources.epgSel(Math.max(0, l.size() - 1));
        } else {
            List<Sources.Playlist> l = Sources.playlists();
            if (l.get(i).builtin) { toast("内置列表不可删除"); return; }
            l.remove(i); Sources.savePlaylists(l);
            if (Sources.plSel() >= l.size()) Sources.plSel(Math.max(0, l.size() - 1));
        }
        sel = Math.max(0, Math.min(sel, sourceCount(epg)));
        toast("已删除"); invalidate();
    }

    private void editEpg(final int i) {
        final List<Sources.EpgSource> l = Sources.epgSources();
        final Sources.EpgSource s = l.get(i);
        act.promptPair("编辑电视指南", s.name, s.url, new InputScreen.Cb2() {
            public void onDone(String name, String url) {
                s.name = name; s.url = url;
                Sources.saveEpgSources(l);
                invalidate();
                // 编辑后按「验证有效才生效」的语义处理
                if (Sources.epgSel() == i) activateEpgValidated(i);
                else toast("已保存");
            }
            public void onCancel() {}
        });
    }

    private void editPlField(final int which) {
        final List<Sources.Playlist> l = Sources.playlists();
        final Sources.Playlist p = l.get(editingIndex);
        String[] titles = {"名称", "URL", "User-Agent", "Referer", "自定义 Header"};
        String init = which == 0 ? p.name : which == 1 ? p.url
                : which == 2 ? p.ua : which == 3 ? p.referer : p.headers;
        String vtype = which == 0 ? "name" : which == 1 ? "url" : "text";
        act.promptInput(titles[which], init, vtype, new InputScreen.Cb() {
            public void onDone(String v) {
                if (which == 0) p.name = v;
                else if (which == 1) p.url = v;
                else if (which == 2) p.ua = v;
                else if (which == 3) p.referer = v;
                else p.headers = v;
                Sources.savePlaylists(l);
                // URL 变更且该列表正在使用 → 立即生效
                if (which == 1 && Sources.plSel() == editingIndex) act.applyPlaylistChange();
                toast("已保存"); invalidate();
            }
            public void onCancel() {}
        });
    }

    private void editGlobalUa() {
        act.promptInput("全局 User Agent", Sources.globalUa(), "ua", new InputScreen.Cb() {
            public void onDone(String v) { Sources.globalUa(v); toast("已保存 User Agent"); invalidate(); }
            public void onCancel() {}
        });
    }

    private void editAdv(final int i) {
        String[] titles = {"TMDB API Key", "TMDB 代理地址", "raw 代理地址"};
        String init = i == 0 ? Prefs.tmdbKey() : i == 1 ? Prefs.tmdbProxy() : Prefs.rawProxy();
        act.promptInput(titles[i], init, "text", new InputScreen.Cb() {
            public void onDone(String v) {
                if (i == 0) Prefs.tmdbKey(v);
                else if (i == 1) Prefs.tmdbProxy(v);
                else Prefs.rawProxy(v);
                toast("已保存（占位配置）"); invalidate();
            }
            public void onCancel() {}
        });
    }

    private void activate() {
        if (focusIdx < 0 || focusIdx >= focusables.size()) return;
        Item it = items.get(focusables.get(focusIdx));
        switch (it.action) {
            case A_PREVIEW: Prefs.preview(!Prefs.preview()); toast(Prefs.preview() ? "已开启焦点预热" : "已关闭焦点预热"); break;
            case A_LOGO: Prefs.showLogo(!Prefs.showLogo()); break;
            case A_COLOR: Prefs.colorful(!Prefs.colorful()); break;
            case A_KEYSOUND: Prefs.keySound(!Prefs.keySound()); toast(Prefs.keySound() ? "按键音已开启" : "按键音已关闭"); break;
            case A_DEBUG: Prefs.debug(!Prefs.debug()); Diag.uiEnabled = Prefs.debug(); toast(Prefs.debug() ? "调试信息已开启" : "调试信息已关闭"); break;
            case A_SOFT: Prefs.softDecode(!Prefs.softDecode()); toast("软解内核" + (Prefs.softDecode() ? "已开启" : "已关闭") + " · 重启生效"); break;
            case A_QUALITY: act.cycleQuality(); break;
            case A_LINE: act.openLinePickerFromSettings(); break;
            case A_REFRESH: EpgRepo.gc(); act.refreshEpg(); toast("正在重新拉取节目单…"); break;
            case A_RECONNECT: act.reconnect(); toast("正在重新连接…"); break;
            case A_CLEAR: act.clearCache(); break;
            case A_EPG_MANAGE: sel = Sources.epgSel(); mode = M_EPG; break;
            case A_PL_MANAGE: sel = Sources.plSel(); mode = M_PL; break;
            case A_UA: sel = 0; mode = M_UA; break;
            case A_ADV: sel = 0; mode = M_ADV; break;
            case A_KEYS: mode = M_KEYS; break;
            case A_VERSION: toast("CCTV Live V" + appVersion()); break;
            default: break;
        }
        invalidate();
    }
}
