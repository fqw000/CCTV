package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;
import android.view.View;

import java.util.List;

/**
 * 播放页「菜单键」调出的半屏节目单：覆盖播放画面下方 1/2，
 * 显示当前频道当天节目，上下选择、确定跳到该节目所在频道（无回放则直播）、返回关闭回播放。
 * 不跳转整页电视指南——焦点始终留在播放页。
 */
final class EpgSheet extends Screen {

    interface Cb { void onPlay(EpgRepo.Program p); void onClose(); }

    private Cb cb;
    private int selected = 0;
    private int scroll = 0;

    private final Paint pDim = Ui.fill(0xB3000000);
    private final Paint pPanel = Ui.fill(0xF4141416);
    private final Paint pStroke = Ui.stroke(0x1FFFFFFF, Ui.dpf(0.8f));
    private final Paint pFocus = Ui.fill(0xFFFFFFFF);
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint pNow = Ui.fill(0x2BFF3800);
    private final Paint tTitle = Ui.text(17f, Ui.TEXT, true);
    private final Paint tItem = Ui.text(12.5f, Ui.TEXT2, false);
    private final Paint tItemOn = Ui.text(12.5f, 0xFF0A0A0B, true);
    private final Paint tTime = Ui.text(10f, 0xFF9E9EA3, false);
    private final Paint tTimeOn = Ui.text(10f, 0xFF3A3A3E, false);
    private final Paint tTag = Ui.text(9.5f, 0xFFFF8A70, true);
    private final Paint tHint = Ui.text(9.5f, Ui.TEXT4, false);

    EpgSheet(MainActivity a) { super(a); setWillNotDraw(false); }

    void open(Cb callback) {
        cb = callback;
        List<EpgRepo.Program> l = EpgRepo.cached(act.playingChannel().key);
        selected = 0;
        if (l != null) {
            long now = System.currentTimeMillis() / 1000L;
            for (int i = 0; i < l.size(); i++) {
                if (l.get(i).start <= now && now < l.get(i).end) { selected = i; break; }
            }
        }
        scroll = Math.max(0, selected - 2);
        setVisibility(View.VISIBLE);
        requestFocus();
        invalidate();
    }

    void close() { setVisibility(View.GONE); cb = null; }

    private List<EpgRepo.Program> list() { return EpgRepo.cached(act.playingChannel().key); }

    private static final int ROW_H = 40, VIS = 5;
    private float rowH() { return Ui.dpf(ROW_H); }
    /** 面板占据下方 1/2：top = H/2。 */
    private float panelTop() { return getHeight() * 0.5f; }

    private void ensureVisible() {
        if (selected < scroll) scroll = selected;
        if (selected >= scroll + VIS) scroll = selected - VIS + 1;
        if (scroll < 0) scroll = 0;
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        float top = panelTop();
        c.drawRect(0, 0, W, top, pDim);                       // 上半部半透明（仍见画面）
        Ui.rr(c, 0, top, W, H, Ui.dpf(16), pPanel);
        c.drawLine(0, top, W, top, pStroke);

        Channels.Ch ch = act.playingChannel();
        Ui.drawTextTop(c, "节目单 · " + ch.name, Ui.dpf(30), top + Ui.dpf(16), tTitle);

        List<EpgRepo.Program> l = list();
        float ly = top + Ui.dpf(50);
        if (l == null || l.isEmpty()) {
            Ui.textCenter(c, EpgRepo.isLoading(ch.key) ? "正在获取节目单…" : "暂无节目单",
                    W / 2f, ly + rowH(), tItem);
        } else {
            ensureVisible();
            long now = System.currentTimeMillis() / 1000L;
            for (int i = scroll; i < Math.min(l.size(), scroll + VIS); i++) {
                EpgRepo.Program p = l.get(i);
                float ry = ly + (i - scroll) * rowH();
                boolean on = i == selected;
                boolean airing = p.start <= now && now < p.end;
                if (on) Ui.rr(c, Ui.dpf(20), ry, W - Ui.dpf(20), ry + rowH() - Ui.dpf(3), Ui.dpf(8), pFocus);
                else if (airing) Ui.rr(c, Ui.dpf(20), ry, W - Ui.dpf(20), ry + rowH() - Ui.dpf(3), Ui.dpf(8), pNow);
                String time = GuideScreen.hhmm(p.start) + " - " + GuideScreen.hhmm(p.end);
                c.drawText(time, Ui.dpf(34), ry + rowH() / 2f + Ui.dpf(4), on ? tTimeOn : tTime);
                float tx = Ui.dpf(130);
                if (airing) {
                    Ui.rr(c, tx, ry + rowH() / 2f - Ui.dpf(10), tx + Ui.dpf(30), ry + rowH() / 2f + Ui.dpf(5), Ui.dpf(4), pAccent);
                    Ui.textCenter(c, "直播", tx + Ui.dpf(15), ry + rowH() / 2f - Ui.dpf(2.5f),
                            Ui.text(8.5f, 0xFFFFFFFF, true));
                    tx += Ui.dpf(38);
                }
                c.drawText(Ui.cut(p.title, on ? tItemOn : tItem, W - tx - Ui.dpf(30)),
                        tx, ry + rowH() / 2f + Ui.dpf(4), on ? tItemOn : tItem);
            }
        }
        // 操作提示已取消（按键说明见设置页）
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        List<EpgRepo.Program> l = list();
        int n = l == null ? 0 : l.size();
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (selected > 0) { selected--; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (selected < n - 1) { selected++; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (cb != null && n > 0) cb.onPlay(l.get(selected));
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (cb != null) cb.onClose();
                return true;
            default:
                return true;   // 播放页交互不穿透
        }
    }
}
