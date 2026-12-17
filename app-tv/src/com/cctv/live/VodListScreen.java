package com.cctv.live;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 点播通用结果页（VOD-P4）：搜索结果与字幕轨道共用。
 * 与发现页同构的浮层面板（非全屏），复用 Ui.panelX/panelW。
 *
 * mode=0 搜索结果（海报卡片网格）；mode=1 字幕轨道（文字列表）。
 * 字幕仅作展示/选择：系统 VideoView 不支持外挂字幕渲染，选择结果写入 Diag + toast。
 */
final class VodListScreen extends Screen {

    private static final int MODE_SEARCH = 0, MODE_SUBTITLE = 1;

    private int mode = MODE_SEARCH;
    private List<Vod.Item> items = new ArrayList<Vod.Item>();
    private List<Vod.Subtitle> subs = new ArrayList<Vod.Subtitle>();
    private String title = "";
    private int sel = 0, scroll = 0;
    private boolean loading = false;
    private String err = "";
    private Vod.Item openItem = null;
    private int subPicked = -1;

    private final Paint pDim = Ui.fill(0xB3000000);
    private final Paint pPanel = Ui.fill(0xF2171719);
    private final Paint pStroke = Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f));
    private final Paint pCard = Ui.fill(Ui.PANEL2);
    private final Paint pMask = Ui.fill(0x90000000);
    private final Paint pFocus = Ui.stroke(0xFFFFFFFF, Ui.dpf(2.2f));

    private final Paint tTitle = Ui.text(22f, Ui.ACCENT, true);
    private final Paint tCardName = Ui.text(10.5f, Ui.TEXT, false);
    private final Paint tRow = Ui.text(12.5f, Ui.TEXT, false);
    private final Paint tRowOn = Ui.text(12.5f, 0xFF0A0A0B, true);
    private final Paint tHint = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tErr = Ui.text(12f, 0xFFFF8A70, false);

    private final VodImageRepo.Cb imgCb = new VodImageRepo.Cb() {
        public void onImage(String key, Bitmap b) { invalidate(); }
    };

    VodListScreen(MainActivity a) { super(a); setWillNotDraw(false); }

    private float panelX() { return Ui.panelX(getWidth()); }
    private float panelW() { return Ui.panelW(getWidth()); }
    private float panelTop() { return getHeight() * 0.30f; }
    private float panelBottom() { return getHeight() - Ui.dpf(20); }
    private float x0() { return panelX() + Ui.dpf(18); }
    private float contentW() { return panelW() - Ui.dpf(36); }

    void showSearch(final String query) {
        mode = MODE_SEARCH;
        title = "搜索：" + query;
        items.clear(); subs.clear(); sel = 0; scroll = 0; err = "";
        openItem = null;
        loading = true;
        invalidate();
        new Thread(new Runnable() {
            public void run() {
                final List<Vod.Item> got = VodService.searchAll(query);
                uiPost(new Runnable() {
                    public void run() {
                        loading = false;
                        items = got;
                        err = got.isEmpty() ? "没有找到匹配内容" : "";
                        invalidate();
                    }
                });
            }
        }, "vod-search").start();
    }

    void showSubtitles(Vod.Item it) {
        mode = MODE_SUBTITLE;
        openItem = it;
        title = "字幕 · " + (it == null ? "" : it.name);
        items.clear(); subs.clear(); sel = 0; scroll = 0; err = "";
        loading = true;
        invalidate();
        final String type = it == null ? Vod.TYPE_MOVIE : it.type;
        final String id = it == null ? "" : it.id;
        new Thread(new Runnable() {
            public void run() {
                final List<Vod.Subtitle> got = VodService.subtitlesAll(type, id);
                uiPost(new Runnable() {
                    public void run() {
                        loading = false;
                        subs = got;
                        err = got.isEmpty() ? "这些点播源未提供字幕" : "";
                        invalidate();
                    }
                });
            }
        }, "vod-subs").start();
    }

    private static void uiPost(Runnable r) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    private int count() { return mode == MODE_SEARCH ? items.size() : subs.size(); }

    @Override
    protected void onDraw(Canvas c) {
        float H = getHeight();
        c.drawRect(0, 0, getWidth(), H, pDim);
        float top = panelTop(), bot = panelBottom();
        Ui.rr(c, panelX(), top, panelX() + panelW(), bot, Ui.dpf(16), pPanel);
        Ui.rr(c, panelX(), top, panelX() + panelW(), bot, Ui.dpf(16), pStroke);
        Ui.drawTextTop(c, title, x0(), top + Ui.dpf(16), tTitle);

        float y = top + Ui.dpf(54);
        if (loading) {
            Ui.textLeft(c, "正在加载…", x0(), y + Ui.dpf(20), tHint);
            Ui.drawTextBottom(c, "返回 上一页", x0(), H - Ui.dpf(8), tHint);
            return;
        }
        if (count() == 0) {
            Ui.textLeft(c, err, x0(), y + Ui.dpf(20), tErr);
            Ui.drawTextBottom(c, "返回 上一页", x0(), H - Ui.dpf(8), tHint);
            return;
        }
        if (mode == MODE_SEARCH) drawGrid(c, y, bot);
        else drawSubs(c, y, bot);
        Ui.drawTextBottom(c, mode == MODE_SEARCH
                ? "◀ ▶ ▲ ▼ 选择  确定 详情  返回 上一页"
                : "▲ ▼ 选择  确定 选用字幕  返回 上一页", x0(), H - Ui.dpf(8), tHint);
    }

    private static final float CW = 110, CH = 152, GAP = 10;
    private static final int COLS = 6;

    private void drawGrid(Canvas c, float top, float bot) {
        float cw = Ui.dpf(CW), ch = Ui.dpf(CH), g = Ui.dpf(GAP);
        int cols = Math.max(1, Math.min(COLS, (int) ((contentW() + g) / (cw + g))));
        int visRows = Math.max(1, (int) ((bot - top - Ui.dpf(16)) / (ch + g)));
        int vis = cols * visRows;
        if (sel < scroll) scroll = sel;
        if (sel >= scroll + vis) scroll = (sel / cols - visRows + 1) * cols;
        if (scroll < 0) scroll = 0;
        for (int i = scroll; i < Math.min(items.size(), scroll + vis); i++) {
            int k = i - scroll;
            float x = x0() + (k % cols) * (cw + g);
            float y = top + (k / cols) * (ch + g);
            Vod.Item it = items.get(i);
            boolean on = i == sel;
            Ui.rr(c, x, y, x + cw, y + ch, Ui.dpf(6), pCard);
            Bitmap b = VodImageRepo.get(it.poster, imgCb);
            if (b != null) {
                c.drawBitmap(b, crop(b, cw, ch),
                        new Rect((int) x, (int) y, (int) (x + cw), (int) (y + ch)), null);
            }
            Ui.rr(c, x, y + ch - Ui.dpf(26), x + cw, y + ch, Ui.dpf(6), pMask);
            Ui.textLeft(c, Ui.cut(it.name, tCardName, cw - Ui.dpf(10)),
                    x + Ui.dpf(5), y + ch - Ui.dpf(12), tCardName);
            if (on) Ui.rr(c, x - Ui.dpf(2), y - Ui.dpf(2), x + cw + Ui.dpf(2),
                    y + ch + Ui.dpf(2), Ui.dpf(7), pFocus);
        }
    }

    private void drawSubs(Canvas c, float top, float bot) {
        float rh = Ui.dpf(42);
        int vis = Math.max(1, (int) ((bot - top - Ui.dpf(16)) / rh));
        if (sel < scroll) scroll = sel;
        if (sel >= scroll + vis) scroll = sel - vis + 1;
        for (int i = scroll; i < Math.min(subs.size(), scroll + vis); i++) {
            float y = top + (i - scroll) * rh;
            boolean on = i == sel;
            if (on) Ui.rr(c, x0(), y, x0() + contentW(), y + rh - Ui.dpf(2), Ui.dpf(8), pFocus);
            String label = (i + 1) + ". " + subs.get(i).label
                    + " · " + subs.get(i).lang
                    + " · " + subs.get(i).sourceUrl;
            Ui.textLeft(c, Ui.cut(label, on ? tRowOn : tRow, contentW() - Ui.dpf(20)),
                    x0() + Ui.dpf(10), y + rh / 2f, on ? tRowOn : tRow);
        }
    }

    private static Rect crop(Bitmap b, float dw, float dh) {
        int bw = b.getWidth(), bh = b.getHeight();
        float target = dw / dh, cur = (float) bw / bh;
        if (cur > target) {
            int nw = Math.round(bh * target), left = (bw - nw) / 2;
            return new Rect(left, 0, left + nw, bh);
        }
        int nh = Math.round(bw / target), top = (bh - Math.min(bh, nh)) / 2;
        return new Rect(0, top, bw, top + Math.min(bh, nh));
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (mode == MODE_SEARCH && sel % COLS > 0) { sel--; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (mode == MODE_SEARCH && sel < count() - 1) { sel++; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (sel >= (mode == MODE_SEARCH ? COLS : 1)) { sel -= mode == MODE_SEARCH ? COLS : 1; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (sel + (mode == MODE_SEARCH ? COLS : 1) < count()) {
                    sel += mode == MODE_SEARCH ? COLS : 1; invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (mode == MODE_SEARCH) {
                    if (sel < items.size()) act.showVodDetail(items.get(sel));
                } else if (sel < subs.size()) {
                    subPicked = sel;
                    Vod.Subtitle s = subs.get(sel);
                    Diag.log("VOD 字幕选择 " + s.label + " / " + s.lang + " / " + s.url);
                    act.toast("已选字幕：" + s.label + "（系统播放器不支持外挂渲染）");
                    act.backFromVodSubtitles();
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                return false;
            default:
                return false;
        }
    }
}
