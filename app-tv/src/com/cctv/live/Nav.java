package com.cctv.live;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;
import android.view.View;

/** 左侧导航（UHF 的 tvOS 侧边栏）：浮层圆角面板 + 白色焦点胶囊 + 当前页橙色指示条。 */
final class Nav extends View {

    interface Listener {
        void onNavSelect(int index);
        void onNavExit();      // 按 → 离开侧边栏进入内容区
    }

    static final int IT_LIVE = 0, IT_GUIDE = 1, IT_SET = 2;
    private static final String[] LABEL = {"直播频道", "电视指南", "设置"};
    private static final int[] ICON = {Icons.LIVE, Icons.GUIDE, Icons.SLIDERS};

    private Listener listener;
    private int focus = 0;
    private int current = 0;

    private final Paint pPanel = Ui.fill(0xF2171817);
    private final Paint pStroke = Ui.stroke(0x12FFFFFF, Ui.dpf(0.6f));
    private final Paint tBrand = Ui.text(17f, Ui.TEXT, true);
    private final Paint tClock = Ui.text(11f, Ui.TEXT3, false);
    private final Paint tItem = Ui.text(13.5f, Ui.TEXT2, false);
    private final Paint tItemOn = Ui.text(13.5f, 0xFF0A0A0B, true);
    private final Paint tFoot = Ui.text(10f, Ui.TEXT4, false);
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint pWhite = Ui.fill(0xFFFFFFFF);

    Nav(Context c) {
        super(c);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    private String appVersion() {
        try {
            return getContext().getPackageManager()
                    .getPackageInfo(getContext().getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }

    void setListener(Listener l) { listener = l; }

    void setCurrent(int screen) {
        current = screen == MainActivity.S_GUIDE ? IT_GUIDE
                : screen == MainActivity.S_SET ? IT_SET : IT_LIVE;
        focus = current;
        invalidate();
    }

    /** 房间：返回当前焦点项，用于从内容区回到侧边栏时恢复。 */
    int focusIndex() { return focus; }

    void focusTop(int i) { focus = i; invalidate(); }

    @Override
    protected void onDraw(Canvas c) {
        float x = Ui.dpf(20), y = Ui.dpf(16);
        float w = Ui.dpf(130), h = getHeight() - Ui.dpf(32);
        float rad = Ui.dpf(13);

        Ui.rr(c, x, y, x + w, y + h, rad, pPanel);
        Ui.rr(c, x, y, x + w, y + h, rad, pStroke);

        // 品牌 + 时钟
        Ui.textLeft(c, "CCTV", x + Ui.dpf(14), y + Ui.dpf(28), tBrand);
        String clock = MainActivity.clockHM();
        c.drawText(clock, x + w - Ui.dpf(14) - tClock.measureText(clock), y + Ui.dpf(28)
                - (tClock.getFontMetrics().ascent + tClock.getFontMetrics().descent) / 2f, tClock);

        // 导航项
        float iy = y + Ui.dpf(52);
        float ih = Ui.dpf(29), gap = Ui.dpf(3);
        float ix = x + Ui.dpf(7), iw = w - Ui.dpf(14);
        boolean hasFocus = hasFocus();
        for (int i = 0; i < LABEL.length; i++) {
            float top = iy + i * (ih + gap);
            boolean on = hasFocus && focus == i;
            if (on) {
                Ui.rr(c, ix, top, ix + iw, top + ih, Ui.dpf(8), pWhite);
            }
            int col = on ? 0xFF0A0A0B : Ui.TEXT2;
            Icons.draw(c, ICON[i], ix + Ui.dpf(17), top + ih / 2f, Ui.dpf(13.5f), col, 1.7f);
            Ui.textLeft(c, LABEL[i], ix + Ui.dpf(31), top + ih / 2f, on ? tItemOn : tItem);

            if (i == current) {
                float by = top + ih / 2f - Ui.dpf(6);
                Ui.rr(c, x + Ui.dpf(3.5f), by, x + Ui.dpf(5.5f), by + Ui.dpf(12), Ui.dpf(1), pAccent);
            }
        }

        // 底部说明
        String l1 = "CCTV Live V" + BuildInfo.TAG;
        String l2 = Channels.ALL.size() + " 路 · 明文";
        Ui.textLeft(c, l1, x + Ui.dpf(14), y + h - Ui.dpf(34), tFoot);
        Ui.textLeft(c, l2, x + Ui.dpf(14), y + h - Ui.dpf(19), tFoot);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (focus > 0) { focus--; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focus < LABEL.length - 1) { focus++; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (listener != null) listener.onNavExit();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (listener != null) listener.onNavSelect(focus);
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    protected void onFocusChanged(boolean gain, int direction, android.graphics.Rect prev) {
        super.onFocusChanged(gain, direction, prev);
        invalidate();
    }
}
