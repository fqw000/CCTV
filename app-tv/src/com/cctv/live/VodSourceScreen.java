package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;

import java.util.List;

/**
 * 点播源管理（VOD-P4）：管理 Stremio 插件与 nuvio Provider 仓库。
 *
 * 与设置页同一套 UHF 语言：左栏分组导航 + 右栏源列表 / 数据操作，
 * 焦点恒在一侧，左右切栏、上下换行、确定打开操作菜单。
 * 源操作：设为生效 / 启用停用 / 编辑 / 删除 / 连通性测试；内置源不可删除。
 * 数据操作：清除点播缓存、清除观看进度。
 */
final class VodSourceScreen extends Screen {

    private static final String[] GROUPS = {"Stremio 插件", "Provider 仓库", "数据与缓存"};
    private static final int[] GROUP_ICONS = {Icons.LINK, Icons.DATABASE, Icons.STORAGE};

    private int group = 0;
    private boolean left = true;
    private int sel = 0;
    private int scroll = 0;
    private boolean showingSheet = false;

    private final Paint pBg = Ui.fill(Ui.BG);
    private final Paint pPanel = Ui.fill(0xF0171719);
    private final Paint pStroke = Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f));
    private final Paint pCard = Ui.fill(0xFF2C2C2E);
    private final Paint pSep = Ui.fill(0x14FFFFFF);
    private final Paint pRow = Ui.fill(0xEC1D1D20);
    private final Paint pRowF = Ui.fill(0xFFFFFFFF);
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint pTrack = Ui.fill(0xFF3A3A3C);

    private final Paint tH1 = Ui.text(28f, Ui.ACCENT, true);
    private final Paint tH2 = Ui.text(19f, Ui.ACCENT, true);
    private final Paint tSec = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tRow = Ui.text(12.5f, Ui.TEXT, false);
    private final Paint tRowF = Ui.text(12.5f, 0xFF0A0A0B, true);
    private final Paint tDesc = Ui.text(9f, Ui.TEXT3, false);
    private final Paint tDescF = Ui.text(9f, 0xFF5A5A5E, false);
    private final Paint tHint = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tBadge = Ui.text(9.5f, Ui.TEXT2, false);

    VodSourceScreen(MainActivity a) { super(a); setWillNotDraw(false); }

    @Override
    void onEnter() {
        group = 0;          // 每次进入默认回到第一个分组，不保留上次的停留位置
        left = true;
        sel = 0;
        scroll = 0;
        showingSheet = false;
        invalidate();
    }

    /** Activity 的返回键关闭菜单后同步状态。 */
    void menuClosed() { showingSheet = false; invalidate(); }

    private boolean isProviderGroup() { return group == 1; }
    private boolean isDataGroup() { return group == 2; }

    private List<Vod.Source> list() {
        return isProviderGroup() ? VodRepo.providers() : VodRepo.sources();
    }

    /** 当前组的可聚焦行数：源列表 = 源数 + 添加按钮；数据页 = 2 个操作按钮。 */
    private int rowCount() {
        if (isDataGroup()) return 2;
        return list().size() + 1;
    }

    // 与直播 guide/settings 统一：整屏遮罩 + 居中浮层面板（非全屏）
    private float panelX() { return Ui.panelX(getWidth()); }
    private float panelW() { return Ui.panelW(getWidth()); }
    private float panelTop() { return getHeight() * 0.30f; }
    private float panelBottom() { return getHeight() - Ui.dpf(20); }
    private float navLeft() { return panelX() + Ui.dpf(18); }
    private float navRight() { return navLeft() + Math.min(Ui.dpf(170), panelW() * 0.34f); }
    private float colLeft() { return navRight() + Ui.dpf(14); }
    private float colRight() { return panelX() + panelW() - Ui.dpf(18); }
    private static final float ROW_H = 50f;

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(0xB3000000));
        float top = panelTop(), bottom = panelBottom();
        Ui.rr(c, panelX(), top, panelX() + panelW(), bottom, Ui.dpf(16), pPanel);
        Ui.rr(c, panelX(), top, panelX() + panelW(), bottom, Ui.dpf(16), pStroke);

        Ui.drawTextTop(c, "点播源", navLeft() + Ui.dpf(2), top + Ui.dpf(14), tH1);
        Ui.drawTextTop(c, "插件与仓库可同时启用 · 目录/线路自动聚合",
                navLeft() + Ui.dpf(2), top + Ui.dpf(50), tSec);
        float navTop = top + Ui.dpf(80);

        // ---------- 左栏分组导航 ----------
        float nh = Ui.dpf(42);
        float nb = Math.min(navTop + GROUPS.length * nh, bottom - Ui.dpf(60));
        Ui.rr(c, navLeft(), navTop, navRight(), nb, Ui.dpf(10), pCard);
        c.drawRect(navRight() + Ui.dpf(8), navTop, navRight() + Ui.dpf(8) + Ui.dpf(0.7f),
                bottom - Ui.dpf(16), pSep);
        for (int g = 0; g < GROUPS.length; g++) {
            float y = navTop + g * nh;
            if (y + nh > nb + Ui.dpf(2)) break;
            boolean f = hasFocus() && left && g == group;
            if (f) Ui.rr(c, navLeft() + Ui.dpf(3), y + Ui.dpf(2), navRight() - Ui.dpf(3),
                    y + nh - Ui.dpf(2), Ui.dpf(8), pRowF);
            else if (g == group) Ui.rr(c, navLeft() + Ui.dpf(3), y + Ui.dpf(2), navRight() - Ui.dpf(3),
                    y + nh - Ui.dpf(2), Ui.dpf(8), pRow);
            Paint tp = f ? tRowF : (g == group ? tRow : tSec);
            Icons.draw(c, GROUP_ICONS[g], navLeft() + Ui.dpf(15), y + nh / 2f, Ui.dpf(13),
                    f ? 0xFF0A0A0B : (g == group ? Ui.ACCENT : Ui.TEXT2), 1.6f);
            Ui.textLeft(c, GROUPS[g], navLeft() + Ui.dpf(28), y + nh / 2f, tp);
        }

        // ---------- 右栏 ----------
        Ui.drawTextTop(c, GROUPS[group], colLeft(), navTop + Ui.dpf(2), tH2);
        float ry = navTop + Ui.dpf(28);
        int n = rowCount();
        float rh = Ui.dpf(ROW_H);
        float viewH = bottom - Ui.dpf(48) - ry;
        int vis = Math.max(1, (int) (viewH / rh));
        if (sel < scroll) scroll = sel;
        if (sel >= scroll + vis) scroll = sel - vis + 1;
        if (scroll < 0) scroll = 0;
        float cardBottom = ry + Math.min(n, vis) * rh;
        Ui.rr(c, colLeft(), ry, colRight(), cardBottom, Ui.dpf(10), pCard);

        for (int k = scroll; k < Math.min(n, scroll + vis); k++) {
            float y = ry + (k - scroll) * rh;
            boolean f = hasFocus() && !left && k == sel;
            if (f) Ui.rr(c, colLeft() + Ui.dpf(3), y + Ui.dpf(2), colRight() - Ui.dpf(3),
                    y + rh - Ui.dpf(2), Ui.dpf(8), pRowF);
            if (k > scroll) c.drawRect(colLeft() + Ui.dpf(12), y, colRight() - Ui.dpf(12),
                    y + Ui.dpf(0.6f), pSep);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            float cy = y + rh / 2f;
            if (isDataGroup()) {
                int icon = k == 0 ? Icons.STORAGE : Icons.CHECKCIRCLE;
                String title = k == 0 ? "清除点播缓存" : "清除观看进度";
                String sub = k == 0 ? "删除海报/详情/manifest/脚本缓存（不影响源配置）"
                        : "清空所有影片的播放进度与续播位置";
                Icons.draw(c, icon, colLeft() + Ui.dpf(16), cy, Ui.dpf(15),
                        f ? 0xFF0A0A0B : Ui.TEXT2, 1.7f);
                c.drawText(title, colLeft() + Ui.dpf(36), cy - Ui.dpf(2), tp);
                c.drawText(sub, colLeft() + Ui.dpf(36), cy + Ui.dpf(11), dp);
                continue;
            }
            List<Vod.Source> l = list();
            if (k == l.size()) {
                Icons.draw(c, Icons.PLUS, colLeft() + Ui.dpf(16), cy, Ui.dpf(15),
                        f ? 0xFF0A0A0B : Ui.ACCENT, 1.8f);
                c.drawText(isProviderGroup() ? "添加 Provider 仓库" : "添加 Stremio 插件",
                        colLeft() + Ui.dpf(36), cy, tp);
                continue;
            }
            Vod.Source s = l.get(k);
            Icons.draw(c, isProviderGroup() ? Icons.DATABASE : Icons.LINK,
                    colLeft() + Ui.dpf(16), cy, Ui.dpf(15),
                    f ? 0xFF0A0A0B : Ui.TEXT2, 1.7f);
            c.drawText(Ui.cut(s.name, tp, Ui.dpf(260)), colLeft() + Ui.dpf(36), cy - Ui.dpf(2), tp);
            c.drawText(Ui.cut(s.url, dp, Ui.dpf(360)), colLeft() + Ui.dpf(36), cy + Ui.dpf(11), dp);

            String badge;
            if (!s.enabled) badge = "已停用";
            else if (s.builtin) badge = "内置";
            else badge = "启用中";
            Paint bp = f ? tDescF : tDesc;
            Ui.textLeft(c, badge, colRight() - Ui.dpf(14) - bp.measureText(badge), cy, bp);
            if (!s.enabled) {
                float lw = bp.measureText(badge);
                c.drawRect(colRight() - Ui.dpf(14) - lw, cy + Ui.dpf(1),
                        colRight() - Ui.dpf(14), cy + Ui.dpf(2), f ? pRowF : pTrack);
            }
        }

        String hint = "◀ ▶ 切换栏  ▲ ▼ 选择  确定 操作  返回 发现页";
        Ui.drawTextBottom(c, hint, navLeft(), H - Ui.dpf(8), tHint);
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        if (showingSheet) return false;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (!left) { left = true; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (left) { left = false; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (left) {
                    group = (group - 1 + GROUPS.length) % GROUPS.length;
                    sel = 0; scroll = 0;
                } else if (sel > 0) { sel--; }
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (left) {
                    group = (group + 1) % GROUPS.length;
                    sel = 0; scroll = 0;
                } else if (sel < rowCount() - 1) { sel++; }
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (left) { left = false; invalidate(); }
                else confirm();
                return true;
            case KeyEvent.KEYCODE_BACK:
                return false;   // Activity 统一回发现页
            default:
                return false;
        }
    }

    private void confirm() {
        if (isDataGroup()) {
            if (sel == 0) { VodRepo.clearCache(); act.toast("点播缓存已清除"); }
            else { VodRepo.clearProgress(); act.toast("观看进度已清除"); }
            invalidate();
            return;
        }
        List<Vod.Source> l = list();
        if (sel == l.size()) { addSource(); return; }
        if (sel < 0 || sel >= l.size()) return;
        final int idx = sel;
        final boolean pv = isProviderGroup();
        final Vod.Source s = l.get(idx);
        java.util.ArrayList<String> ops = new java.util.ArrayList<String>();
        ops.add(s.enabled ? "停用该源（可多源同时启用）" : "启用该源");
        ops.add("编辑名称与地址");
        if (!s.builtin) ops.add("删除该源");
        else ops.add("内置源（不可删除）");
        ops.add("连通性测试");
        final String[] labels = ops.toArray(new String[0]);
        showingSheet = true;
        act.showVodSourceMenu(labels, new ListSheet.Cb() {
            public void onPick(int which) {
                showingSheet = false;
                switch (which) {
                    case 0: toggle(idx, pv, s); break;
                    case 1: edit(idx, pv, s); break;
                    case 2:
                        if (s.builtin) act.toast("内置源不能删除，可停用");
                        else remove(idx, pv, s);
                        break;
                    case 3: test(s, pv); break;
                    default: break;
                }
                invalidate();
            }
            public void onCancel() { showingSheet = false; }
        });
    }

    private void toggle(int idx, boolean pv, Vod.Source s) {
        List<Vod.Source> l = list();
        if (idx < 0 || idx >= l.size()) return;
        boolean willEnable = !s.enabled;   // s 与 l.get(idx) 为同一对象，先记目标态再改
        l.get(idx).enabled = willEnable;
        if (pv) VodRepo.saveProviders(l); else VodRepo.saveSources(l);
        act.toast(willEnable ? "已启用 · 参与目录与线路聚合" : "已停用 · 不再参与聚合");
    }

    private void edit(final int idx, final boolean pv, final Vod.Source s) {
        act.promptPair("编辑点播源", s.name, s.url, new InputScreen.Cb2() {
            public void onDone(String name, String url) {
                List<Vod.Source> l = list();
                if (idx < 0 || idx >= l.size()) return;
                Vod.Source t = l.get(idx);
                t.name = name;
                t.url = url;
                // 内置源一旦改址即转为自定义，避免 loadSources 再把原内置源加回来
                t.builtin = false;
                if (pv) { t.provider = true; VodRepo.saveProviders(l); }
                else { t.provider = false; VodRepo.saveSources(l); }
                act.toast("已保存");
                invalidate();
            }
            public void onCancel() {}
        });
    }

    private void remove(int idx, boolean pv, Vod.Source s) {
        List<Vod.Source> l = list();
        if (idx < 0 || idx >= l.size()) return;
        l.remove(idx);
        if (pv) VodRepo.saveProviders(l); else VodRepo.saveSources(l);
        act.toast("已删除 " + s.name);
    }

    private void addSource() {
        final boolean pv = isProviderGroup();
        act.promptPair(pv ? "添加 Provider 仓库" : "添加 Stremio 插件", "", "https://",
                new InputScreen.Cb2() {
                    public void onDone(String name, String url) {
                        VodRepo.addSource(name, url, pv);
                        act.toast("已添加 " + name);
                        sel = Math.max(0, list().size() - 1);
                        invalidate();
                    }
                    public void onCancel() {}
                });
    }

    /** 连通性测试：插件看 manifest 目录数，仓库看 scrapers 数；只打日志 + toast，不改播放状态。 */
    private void test(final Vod.Source s, final boolean pv) {
        act.toast("正在测试 " + s.name + "…");
        new Thread(new Runnable() {
            public void run() {
                String tmp;
                try {
                    if (pv) {
                        int n = VodProviderService.scrapers(s.url).size();
                        tmp = "正常 · " + n + " 个 provider 脚本";
                    } else {
                        int n = VodService.catalogs(s.url).size();
                        tmp = "正常 · " + n + " 个目录";
                    }
                } catch (Throwable t) {
                    tmp = "失败 · " + t.getClass().getSimpleName();
                }
                final String result = tmp;
                act.runOnUiThread(new Runnable() {
                    public void run() { act.toast(s.name + " " + result); }
                });
            }
        }, "vod-source-test").start();
    }
}
