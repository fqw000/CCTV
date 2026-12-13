package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;
import android.view.View;

/**
 * 通用选择面板（播放页弹出）：频道列表 / 清晰度 / 线路。
 * 半屏浮层，上下选择、确定选中、返回关闭。UHF 风格：深灰圆角面板 + 白色焦点胶囊。
 */
final class ListSheet extends Screen {

    interface Cb { void onPick(int index); void onCancel(); }

    private String title = "";
    private String[] items = new String[0];
    private int selected = 0;
    private int scroll = 0;
    private Cb cb;

    private final Paint pDim = Ui.fill(0xC0000000);
    private final Paint pPanel = Ui.fill(0xF21C1C1E);
    private final Paint pStroke = Ui.stroke(0x1FFFFFFF, Ui.dpf(0.8f));
    private final Paint pFocus = Ui.fill(0xFFFFFFFF);
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint tTitle = Ui.text(18f, Ui.TEXT, true);
    private final Paint tItem = Ui.text(13f, Ui.TEXT2, false);
    private final Paint tItemOn = Ui.text(13f, 0xFF0A0A0B, true);
    private final Paint tHint = Ui.text(9.5f, Ui.TEXT4, false);

    ListSheet(MainActivity a) { super(a); setWillNotDraw(false); }

    void show(String t, String[] its, int sel, Cb callback) {
        title = t == null ? "" : t;
        items = its == null ? new String[0] : its;
        selected = Math.max(0, Math.min(sel, items.length - 1));
        scroll = 0;
        cb = callback;
        setVisibility(View.VISIBLE);
        requestFocus();
        ensureVisible();
        invalidate();
    }

    void close() { setVisibility(View.GONE); cb = null; }

    private static final int ROW_H = 38, PANEL_TOP_DP = 150, VIS = 9;

    private float panelTop() { return Ui.dpf(PANEL_TOP_DP); }
    private float rowH() { return Ui.dpf(ROW_H); }

    private void ensureVisible() {
        if (items.length == 0) return;
        if (selected < scroll) scroll = selected;
        if (selected >= scroll + VIS) scroll = selected - VIS + 1;
        if (scroll < 0) scroll = 0;
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, pDim);
        float x = Ui.contentX();
        float w = Math.min(Ui.dpf(560), W - x - Ui.dpf(40));
        float top = panelTop();
        float bottomH = Ui.dpf(34) + Math.min(items.length, VIS) * rowH() + Ui.dpf(34);
        Ui.rr(c, x, top, x + w, top + bottomH, Ui.dpf(14), pPanel);
        Ui.rr(c, x, top, x + w, top + bottomH, Ui.dpf(14), pStroke);

        Ui.drawTextTop(c, title, x + Ui.dpf(20), top + Ui.dpf(14), tTitle);
        float ly = top + Ui.dpf(52);
        for (int i = scroll; i < Math.min(items.length, scroll + VIS); i++) {
            float ry = ly + (i - scroll) * rowH();
            boolean on = i == selected;
            if (on) Ui.rr(c, x + Ui.dpf(12), ry, x + w - Ui.dpf(12), ry + rowH() - Ui.dpf(3), Ui.dpf(8), pFocus);
            Ui.textLeft(c, items[i], x + Ui.dpf(24), ry + rowH() / 2f - Ui.dpf(1.5f), on ? tItemOn : tItem);
        }
        if (selected < items.length) {
            float barY = top + bottomH - Ui.dpf(20);
            Ui.rr(c, x + Ui.dpf(20), barY, x + w - Ui.dpf(20), barY + Ui.dpf(2), Ui.dpf(1), pAccent);
        }
        Ui.textCenter(c, "上下 选择 · 确定 播放 · 返回 关闭", x + w / 2f, top + bottomH - Ui.dpf(9), tHint);
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (selected > 0) { selected--; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (selected < items.length - 1) { selected++; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (cb != null && selected >= 0 && selected < items.length) cb.onPick(selected);
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (cb != null) cb.onCancel();
                return true;
            default:
                return true;
        }
    }
}
