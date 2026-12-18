package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;
import android.view.View;

/**
 * 播放控件 HUD（V10.27）：向右键呼出。
 * 焦点可在按钮间四向移动；线路/分辨率就地弹出选择；进度条左右微调、长按快进快退。
 */
final class ControlHud extends Screen {

    interface Cb {
        void onAction(int index);       // 见 ACTION_*
        void onSeek(int minutes);
        void onBack();
    }

    static final int A_CHANNEL = 0, A_LINE = 1, A_QUALITY = 2, A_INFO = 3,
            A_EXTERNAL = 4, A_HW = 5, A_SW = 6, A_FRAME = 7, A_PROGRESS = 8;

    private static final String[] LABEL = {
            "频道列表", "线路", "分辨率", "媒体信息",
            "外部播放器", "系统内核", "IJK内核", "自适应帧率", "直播进度"
    };
    private static final int COLS = 4;

    private Cb cb;
    private int focus = 0;
    private long downAt = 0;

    private final Paint pDim = Ui.fill(0x9A000000);
    private final Paint pPanel = Ui.fill(0xF01A1A1D);
    private final Paint pStroke = Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f));
    private final Paint pCard = Ui.fill(0x16FFFFFF);
    private final Paint pFocus = Ui.fill(0xFFFFFFFF);
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint pTrack = Ui.fill(0x38FFFFFF);
    private final Paint tTitle = Ui.text(17f, Ui.TEXT, true);
    private final Paint tLabel = Ui.text(12f, Ui.TEXT2, false);
    private final Paint tLabelOn = Ui.text(12f, 0xFF0A0A0B, true);
    private final Paint tValue = Ui.text(9.5f, Ui.TEXT3, false);
    private final Paint tValueOn = Ui.text(9.5f, 0xFF5A5A5E, false);
    private final Paint tHint = Ui.text(9.5f, Ui.TEXT4, false);

    ControlHud(MainActivity a) { super(a); setWillNotDraw(false); }

    void setCb(Cb callback) { cb = callback; }

    void open(Cb callback) {
        cb = callback;
        focus = 0;
        downAt = System.currentTimeMillis();
        setVisibility(View.VISIBLE);
        requestFocus();
        invalidate();
    }

    void close() { setVisibility(View.GONE); cb = null; }

    String valueOf(int i) {
        switch (i) {
            case A_LINE:
                // V10.40：第三方频道固定 LibVLC 直连，不走 BK/H5E，显示真实状态避免误导。
                MainActivity a = (MainActivity) getContext();
                if (PlaylistRepo.custom(a.currentKey())) {
                    int ln = PlaylistRepo.lineCount(a.currentKey());
                    if (ln > 1) {
                        return "第三方线路 " + (PlaylistRepo.lineSel(a.currentKey()) + 1) + "/" + ln;
                    }
                    return "第三方直连 · LibVLC";
                }
                String[] lines = {"BK 优先 · H5E 兜底", "仅官网 H5E"};
                return lines[Prefs.lineMode()];
            case A_QUALITY: return Prefs.qualityLabel();
            case A_HW: return coreLabel(Prefs.CORE_SYSTEM, false);
            case A_SW: return coreLabel(Prefs.CORE_IJK, false);
            case A_FRAME: return Prefs.adaptiveFrame() ? "已开启" : "已关闭";
            default: return "";
        }
    }

    /** V10.45：内核按钮按频道类型显示真实状态（官方 / 第三方分开）。 */
    private String coreLabel(int which, boolean unused) {
        MainActivity a = (MainActivity) getContext();
        boolean third = PlaylistRepo.custom(a.currentKey());
        int cur = third ? Prefs.thirdCore() : Prefs.playerCore();
        String who = third ? "第三方" : "官方";
        return who + (cur == which ? "·使用中" : "·点击切换");
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, pDim);
        float x = Ui.panelX(W);
        float w = Ui.panelW(W);
        float top = H * 0.42f;
        Ui.rr(c, x, top, x + w, H, Ui.dpf(16), pPanel);
        Ui.rr(c, x, top, x + w, H, Ui.dpf(16), pStroke);
        // 下边框贴底去圆角
        c.drawRect(x, H - Ui.dpf(16), x + w, H, pPanel);

        Ui.drawTextTop(c, "播放控制", x + Ui.dpf(20), top + Ui.dpf(14), tTitle);
        Paint clock = Ui.text(11f, Ui.TEXT3, false);
        String t = MainActivity.clockHM();
        c.drawText(t, x + w - Ui.dpf(20) - clock.measureText(t), top + Ui.dpf(28), clock);

        float gx = x + Ui.dpf(20);
        float gy = top + Ui.dpf(56);
        float gap = Ui.dpf(10);
        float cw = (w - Ui.dpf(40) - gap * (COLS - 1)) / COLS;
        float ch = Ui.dpf(58);
        for (int i = 0; i < LABEL.length - 1; i++) {
            int r = i / COLS, col = i % COLS;
            float bx = gx + col * (cw + gap);
            float by = gy + r * (ch + gap);
            boolean on = hasFocus() && focus == i;
            Ui.rr(c, bx, by, bx + cw, by + ch, Ui.dpf(10), on ? pFocus : pCard);
            Ui.textCenter(c, LABEL[i], bx + cw / 2f, by + ch / 2f - Ui.dpf(5), on ? tLabelOn : tLabel);
            String v = valueOf(i);
            if (v.length() > 0) Ui.textCenter(c, Ui.cut(v, on ? tValueOn : tValue, cw - Ui.dpf(12)),
                    bx + cw / 2f, by + ch / 2f + Ui.dpf(11), on ? tValueOn : tValue);
        }

        // 进度条（直播时移标记，仅作定位提示，不缓存过去的分片）
        int i = A_PROGRESS;
        float py = gy + 2 * (ch + gap);
        boolean on = hasFocus() && focus == i;
        Ui.rr(c, gx, py, gx + w - Ui.dpf(40), py + Ui.dpf(44), Ui.dpf(10), on ? pFocus : pCard);
        Ui.textLeft(c, "直播进度", gx + Ui.dpf(12), py + Ui.dpf(14),
                on ? tLabelOn : tLabel);
        Ui.rr(c, gx + Ui.dpf(12), py + Ui.dpf(30), gx + w - Ui.dpf(52), py + Ui.dpf(33),
                Ui.dpf(1.5f), on ? Ui.fill(Ui.mix(0xFF3A3A3C, 0xFF0A0A0B, 0.55f)) : pTrack);
        c.drawCircle(gx + (w - Ui.dpf(40)) * 0.72f, py + Ui.dpf(31.5f), Ui.dpf(4), pAccent);

        // V10.28：不再显示按键操作说明。
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            close(); if (cb != null) cb.onBack(); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            // M1 修复：焦点越界。第二行（4~7）上移到第一行同列；进度条(8)上移到第二行首列。
            if (focus == A_PROGRESS) focus = A_EXTERNAL;
            else if (focus >= COLS) focus -= COLS;
            invalidate(); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            // M1 修复：第一行（0~3）下移到第二行同列（clamp 到 7，杜绝 9/10/11 越界）；
            // 第二行下移到进度条(8)。
            if (focus == A_PROGRESS) { /* 已在底部，不动 */ }
            else if (focus < COLS) focus = Math.min(focus + COLS, A_FRAME);
            else focus = A_PROGRESS;
            invalidate(); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (focus == A_PROGRESS) {
                // V10.28：点按=回退 1 分钟；长按（连续 repeat）=快退，按 repeat 段递增
                int rep = e == null ? 0 : e.getRepeatCount();
                int m = rep > 0 ? -Math.min(60, 2 + rep * 2) : -1;
                if (cb != null) cb.onSeek(m);
            } else if (focus % COLS > 0) focus--;
            invalidate(); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (focus == A_PROGRESS) {
                // V10.28：点按=前进 1 分钟；长按（连续 repeat）=快进，按 repeat 段递增
                int rep = e == null ? 0 : e.getRepeatCount();
                int m = rep > 0 ? Math.min(60, 2 + rep * 2) : 1;
                if (cb != null) cb.onSeek(m);
            } else if (focus % COLS < COLS - 1 && focus + 1 < LABEL.length) focus++;
            invalidate(); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (cb != null) cb.onAction(focus);
            return true;
        }
        return true;
    }
}
