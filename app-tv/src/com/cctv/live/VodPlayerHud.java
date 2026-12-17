package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;

/**
 * 点播播放 HUD（VOD-P2）：复用 Screen 焦点框架，覆盖在独立 VideoView 之上。
 * 只画顶部标题与底部进度条；直播播放器状态机完全不参与。
 */
final class VodPlayerHud extends Screen {

    interface Cb {
        void togglePause();
        void seek(int deltaMs);
        void exit();
        boolean playing();
        int position();
        int duration();
    }

    private Cb cb;
    private String title = "", sub = "";
    private int currentEp = -1;

    private final Paint pTop = Ui.fill(0x90000000);
    private final Paint pBottom = Ui.fill(0xC0000000);
    private final Paint pTrack = Ui.fill(0x4DFFFFFF);
    private final Paint pPlayed = Ui.fill(Ui.ACCENT);
    private final Paint pKnob = Ui.fill(0xFFFFFFFF);

    private final Paint tTitle = Ui.text(16f, Ui.TEXT, true);
    private final Paint tSub = Ui.text(11f, 0xFFC8C8CC, false);
    private final Paint tHint = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tTime = Ui.text(10f, Ui.TEXT2, false);

    VodPlayerHud(MainActivity a) { super(a); setWillNotDraw(false); }

    void setCb(Cb c) { cb = c; }

    void setInfo(String t, String s, int ep) {
        title = t == null ? "" : t;
        sub = s == null ? "" : s;
        currentEp = ep;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        float x0 = Ui.contentX();
        c.drawRect(0, 0, W, Ui.dpf(56), pTop);
        Ui.textLeft(c, Ui.cut(title, tTitle, W - x0 - Ui.dpf(40)), x0, Ui.dpf(20), tTitle);
        String s = sub;
        if (currentEp >= 0) s = "第 " + (currentEp + 1) + " 集 · " + s;
        Ui.textLeft(c, Ui.cut(s, tSub, W - x0 - Ui.dpf(40)), x0, Ui.dpf(40), tSub);

        float bh = Ui.dpf(60);
        c.drawRect(0, H - bh, W, H, pBottom);
        int pos = cb == null ? 0 : cb.position();
        int dur = cb == null ? 0 : cb.duration();
        float trackL = x0, trackR = W - Ui.dpf(28), trackY = H - Ui.dpf(34);
        Ui.rr(c, trackL, trackY - Ui.dpf(2), trackR, trackY + Ui.dpf(2), Ui.dpf(2), pTrack);
        if (dur > 0) {
            float ratio = Math.max(0f, Math.min(1f, (float) pos / dur));
            float px = trackL + (trackR - trackL) * ratio;
            Ui.rr(c, trackL, trackY - Ui.dpf(2), px, trackY + Ui.dpf(2), Ui.dpf(2), pPlayed);
            c.drawCircle(px, trackY, Ui.dpf(5), pKnob);
        }
        Ui.textLeft(c, fmt(pos) + " / " + fmt(dur), x0, H - Ui.dpf(16), tTime);
        Ui.textLeft(c, "◀ ▶ 快退/快进  确定 播放/暂停  返回 退出", trackR - Ui.dpf(360), H - Ui.dpf(16), tHint);
    }

    private static String fmt(int ms) {
        int s = ms / 1000;
        return (s / 60) + ":" + String.format(java.util.Locale.US, "%02d", s % 60);
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        if (cb == null) return false;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT: cb.seek(-10000); invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: cb.seek(10000); invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                cb.togglePause(); invalidate(); return true;
            case KeyEvent.KEYCODE_BACK: cb.exit(); return true;
            default: return false;
        }
    }
}
