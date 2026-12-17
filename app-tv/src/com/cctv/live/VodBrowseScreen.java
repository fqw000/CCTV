package com.cctv.live;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 点播发现页（VOD-P4）：Netflix 式按 catalog 分行，每行一条横向海报轨道。
 *
 * 与直播 guide/settings 同构：整屏直播画面作背景 + 0x9E 遮罩 + 居中浮层面板，
 * 面板几何复用 Ui.panelX/panelW，顶部 30%H 起，不做全屏纯色底。
 *
 * 焦点：▲▼ 切 catalog 行、◀▶ 切行内卡片、确定进详情；
 *      顶部「搜索 / 源管理」胶囊由 ▼ 到顶后再 ▲ 进入，左右切换。
 * 多源并行：catalogs 来自所有启用 addon 的 manifest；「我的收藏」置顶。
 */
final class VodBrowseScreen extends Screen {

    /** 一行目录的取数状态 */
    private static final class Row {
        Vod.Catalog cat;
        List<Vod.Item> items = null;
        boolean loading = false;
        String err = "";
        int scroll = 0;
    }

    private final List<Row> rows = new ArrayList<Row>();
    private int rowSel = 0, cardSel = 0, toolSel = -1;  // toolSel: -1=在海报区, 0=搜索, 1=源管理
    private boolean loading = false;
    private String err = "";

    private final Paint pDim = Ui.fill(0xB3000000);
    private final Paint pPanel = Ui.fill(0xF2171719);
    private final Paint pStroke = Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f));
    private final Paint pCard = Ui.fill(Ui.PANEL2);
    private final Paint pMask = Ui.fill(0x90000000);
    private final Paint pFocus = Ui.stroke(0xFFFFFFFF, Ui.dpf(2.2f));
    private final Paint pAccent = Ui.fill(Ui.ACCENT);

    private final Paint tTitle = Ui.text(22f, Ui.ACCENT, true);
    private final Paint tSec = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tRow = Ui.text(13f, Ui.TEXT, true);
    private final Paint tRowOn = Ui.text(13f, Ui.ACCENT, true);
    private final Paint tCardName = Ui.text(9f, Ui.TEXT, false);
    private final Paint tMeta = Ui.text(11f, Ui.TEXT2, false);
    private final Paint tHint = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tErr = Ui.text(12f, 0xFFFF8A70, false);

    private final VodImageRepo.Cb imgCb = new VodImageRepo.Cb() {
        public void onImage(String key, Bitmap b) { invalidate(); }
    };

    VodBrowseScreen(MainActivity a) { super(a); setWillNotDraw(false); }

    private float panelX() { return Ui.panelX(getWidth()); }
    private float panelW() { return Ui.panelW(getWidth()); }
    private float panelTop() { return getHeight() * 0.30f; }
    private float panelBottom() { return getHeight() - Ui.dpf(20); }
    private float x0() { return panelX() + Ui.dpf(18); }
    private float contentW() { return panelW() - Ui.dpf(36); }
    private float right() { return x0() + contentW(); }

    void onEnter() {
        if (rows.isEmpty() && !loading) loadRows();
        else invalidate();
    }

    /** 源管理增删/生效后回到发现页：重建所有目录行。 */
    void reload() {
        rows.clear(); err = ""; rowSel = 0; cardSel = 0; toolSel = -1;
        loadRows();
    }

    /* ==================== 取数 ==================== */

    private void loadRows() {
        loading = true;
        err = "";
        invalidate();
        new Thread(new Runnable() {
            public void run() {
                final List<Vod.Catalog> cats = VodService.allCatalogs();
                final List<Row> built = new ArrayList<Row>();
                Vod.Catalog fav = new Vod.Catalog();
                fav.type = "fav"; fav.id = "fav"; fav.name = "我的收藏"; fav.sourceName = "本地";
                Row favRow = new Row(); favRow.cat = fav; built.add(favRow);
                for (Vod.Catalog c : cats) {
                    Row r = new Row(); r.cat = c; built.add(r);
                }
                uiPost(new Runnable() {
                    public void run() {
                        loading = false;
                        rows.clear(); rows.addAll(built);
                        if (rows.isEmpty()) err = "没有可用的点播源，请到「源管理」添加";
                        invalidate();
                        if (!rows.isEmpty()) {
                            // 预加载首屏 3 行，避免行标题下空着"暂无内容"
                            for (int i = 0; i < Math.min(3, rows.size()); i++) loadRow(i);
                        }
                    }
                });
            }
        }, "vod-rows").start();
    }

    /** 逐行懒加载：只在选中行取内容，避免首屏并发打爆 addon。 */
    private void loadRow(final int idx) {
        if (idx < 0 || idx >= rows.size()) return;
        final Row r = rows.get(idx);
        if ("fav".equals(r.cat.type)) {
            List<Vod.Item> f = VodRepo.favorites();
            r.items = f.isEmpty() ? null : f;
            r.err = f.isEmpty() ? "还没有收藏 · 详情页点「收藏」加入" : "";
            r.loading = false;
            invalidate();
            return;
        }
        if (r.items != null || r.loading) { invalidate(); return; }
        r.loading = true; r.err = "";
        invalidate();
        new Thread(new Runnable() {
            public void run() {
                List<Vod.Item> got = null;
                String e = null;
                try { got = VodService.catalogItems(r.cat); }
                catch (Throwable t) { e = t.getClass().getSimpleName(); }
                final List<Vod.Item> gotF = got;
                final String errF = e;
                uiPost(new Runnable() {
                    public void run() {
                        r.loading = false;
                        r.items = (gotF == null || gotF.isEmpty()) ? null : gotF;
                        r.err = r.items == null ? (errF != null ? errF : "该目录暂无内容") : "";
                        invalidate();
                    }
                });
            }
        }, "vod-row-" + idx).start();
    }

    private static void uiPost(Runnable r) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    /* ==================== 绘制 ==================== */

    // 540dp 高屏幕：面板高约 358dp，紧凑行高保证一屏 3 行（Netflix 式）
    private static final float CW = 80, CH = 72, GAP = 9;
    private float cardW() { return Ui.dpf(CW); }
    private float cardH() { return Ui.dpf(CH); }
    private float gap() { return Ui.dpf(GAP); }
    private static final float ROW_H = 96f;   // 目录标题(18) + 卡片(72) + 留白(6)
    private static final float FAV_EMPTY_H = 46f;  // 空收藏只占半行，不挤掉海报行

    /** 空收藏行压缩显示，其余行标准高度。 */
    private float rowHeight(Row r) {
        return ("fav".equals(r.cat.type) && (r.items == null || r.items.isEmpty()))
                ? FAV_EMPTY_H : ROW_H;
    }

    @Override
    protected void onDraw(Canvas c) {
        float H = getHeight();
        c.drawRect(0, 0, getWidth(), H, pDim);
        float top = panelTop(), bot = panelBottom();
        Ui.rr(c, panelX(), top, panelX() + panelW(), bot, Ui.dpf(16), pPanel);
        Ui.rr(c, panelX(), top, panelX() + panelW(), bot, Ui.dpf(16), pStroke);
        c.drawRect(panelX(), bot - Ui.dpf(16), panelX() + panelW(), bot, pPanel);

        Ui.drawTextTop(c, "点播", x0(), top + Ui.dpf(12), tTitle);
        drawTools(c, top);

        float ry = top + Ui.dpf(50);
        float avail = bot - Ui.dpf(28) - ry;   // 面板内底部留给提示
        int scroll = rowSel;
        float back = 0;
        while (scroll > 0) {
            float rh = Ui.dpf(rowHeight(rows.get(scroll - 1)));
            if (back + rh > avail) break;
            back += rh; scroll--;
        }

        if (loading) {
            Ui.textLeft(c, "正在读取点播源目录…", x0(), ry + Ui.dpf(20), tMeta);
        } else if (err.length() > 0 && rows.isEmpty()) {
            Ui.textLeft(c, err, x0(), ry + Ui.dpf(20), tErr);
        } else {
            float y = ry + back;
            for (int k = scroll; k < rows.size(); k++) {
                float rh = Ui.dpf(rowHeight(rows.get(k)));
                if (y - ry > avail) break;
                drawRow(c, rows.get(k), k == rowSel && toolSel < 0, y, rh);
                y += rh;
            }
        }
        Ui.drawTextBottom(c, "◀ ▶ 选片  ▲ ▼ 切换目录  确定 详情  返回 首页",
                x0(), bot - Ui.dpf(2), tHint);
    }

    private void drawTools(Canvas c, float top) {
        String[] labels = {"搜索", "源管理"};
        float w = Ui.dpf(76), h = Ui.dpf(26);
        float x = right();
        for (int i = labels.length - 1; i >= 0; i--) {
            x -= w + Ui.dpf(8);
            boolean on = toolSel == i;
            Ui.rr(c, x, top + Ui.dpf(12), x + w, top + Ui.dpf(12) + h, h / 2f,
                    on ? Ui.fill(0xFFFFFFFF) : pCard);
            Ui.textCenter(c, labels[i], x + w / 2f, top + Ui.dpf(12) + h / 2f,
                    on ? Ui.text(11f, 0xFF0A0A0B, true) : tSec);
        }
    }

    private void drawRow(Canvas c, Row r, boolean focus, float y, float rh) {
        // catalog 名称本身已带来源前缀（如 "jpyy - 综艺"），不再重复追加 sourceName
        String label = r.cat.name;
        Ui.textLeft(c, Ui.cut(label, focus ? tRowOn : tRow, contentW() - Ui.dpf(20)),
                x0(), y + Ui.dpf(8), focus ? tRowOn : tRow);
        if ("fav".equals(r.cat.type) && (r.items == null || r.items.isEmpty())) {
            Ui.textLeft(c, r.err, x0(), y + Ui.dpf(28), tErr);
            return;
        }
        float cardY = y + Ui.dpf(18);
        if (r.loading) {
            Ui.textLeft(c, "加载中…", x0(), cardY + Ui.dpf(20), tHint);
            return;
        }
        if (r.items == null || r.items.isEmpty()) {
            Ui.textLeft(c, r.err.length() > 0 ? r.err : "该目录暂无内容",
                    x0(), cardY + Ui.dpf(20), tErr);
            return;
        }
        float avail = contentW() - Ui.dpf(8);
        int visible = Math.max(1, (int) (avail / (cardW() + gap())));
        if (focus) {
            if (cardSel < r.scroll) r.scroll = cardSel;
            if (cardSel >= r.scroll + visible) r.scroll = cardSel - visible + 1;
            if (r.scroll < 0) r.scroll = 0;
        }
        for (int i = r.scroll; i < Math.min(r.items.size(), r.scroll + visible); i++) {
            float cx = x0() + (i - r.scroll) * (cardW() + gap());
            drawCard(c, cx, cardY, r.items.get(i), focus && i == cardSel);
        }
    }

    private void drawCard(Canvas c, float x, float y, Vod.Item it, boolean on) {
        Ui.rr(c, x, y, x + cardW(), y + cardH(), Ui.dpf(6), pCard);
        Bitmap b = VodImageRepo.get(it.poster, imgCb);
        if (b != null) {
            c.drawBitmap(b, centerCrop(b, cardW(), cardH()),
                    new Rect((int) x, (int) y, (int) (x + cardW()), (int) (y + cardH())), null);
        }
        Ui.rr(c, x, y + cardH() - Ui.dpf(24), x + cardW(), y + cardH(), Ui.dpf(6), pMask);
        Ui.textLeft(c, Ui.cut(it.name, tCardName, cardW() - Ui.dpf(8)),
                x + Ui.dpf(4), y + cardH() - Ui.dpf(10), tCardName);
        if (on) Ui.rr(c, x - Ui.dpf(2), y - Ui.dpf(2), x + cardW() + Ui.dpf(2),
                y + cardH() + Ui.dpf(2), Ui.dpf(7), pFocus);
    }

    private static Rect centerCrop(Bitmap b, float dw, float dh) {
        int bw = b.getWidth(), bh = b.getHeight();
        float target = dw / dh, cur = (float) bw / bh;
        if (cur > target) {
            int nw = Math.round(bh * target), left = (bw - nw) / 2;
            return new Rect(left, 0, left + nw, bh);
        }
        int nh = Math.round(bw / target), top = (bh - Math.min(bh, nh)) / 2;
        return new Rect(0, top, bw, top + Math.min(bh, nh));
    }

    /* ==================== 按键 ==================== */

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                // 视觉顺序：搜索(0)在左、源管理(1)在右；左键从右往左
                if (toolSel == 1) { toolSel = 0; invalidate(); return true; }
                if (toolSel == 0) return true;
                if (cardSel > 0) { cardSel--; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                // 右键从左往右
                if (toolSel == 0) { toolSel = 1; invalidate(); return true; }
                if (toolSel == 1) return true;
                Row r = current();
                if (r != null && r.items != null && cardSel < r.items.size() - 1) {
                    cardSel++; invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (toolSel >= 0) return true;
                if (rowSel > 0) {
                    rowSel--; cardSel = 0; loadRow(rowSel);
                } else { toolSel = 1; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (toolSel >= 0) { toolSel = -1; invalidate(); return true; }
                if (rowSel < rows.size() - 1) {
                    rowSel++; cardSel = 0; loadRow(rowSel);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (toolSel == 1) { act.showVodSources(); return true; }
                if (toolSel == 0) { act.showVodSearch(); return true; }
                Row cur = current();
                if (cur != null && cur.items != null && cardSel < cur.items.size())
                    act.showVodDetail(cur.items.get(cardSel));
                return true;
            case KeyEvent.KEYCODE_BACK:
                return false;
            default:
                return false;
        }
    }

    private Row current() {
        return rowSel >= 0 && rowSel < rows.size() ? rows.get(rowSel) : null;
    }
}
