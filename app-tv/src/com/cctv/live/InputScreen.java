package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * V10.14：自绘文本输入页（遥控器 + 触摸均可），用于自定义 EPG/播放列表 URL、名称、请求头。
 * 采用多行字符表，方向键移动、确定键输入字符；删除键回退；完成键回调。
 */
final class InputScreen extends Screen {

    interface Cb { void onDone(String text); void onCancel(); }

    private static final String[] ROWS = {
            "abcdefghijklm",
            "nopqrstuvwxyz",
            "0123456789-._",
            ":/?=&%,@ +"
    };

    private String title = "";
    private StringBuilder text = new StringBuilder();
    private Cb cb;
    private int row = 0, col = 0;
    private boolean shift = false;

    private final Paint pDim = Ui.fill(0xEE08080A);
    private final Paint pPanel = Ui.fill(0xF21C1C1E);
    private final Paint pStroke = Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f));
    private final Paint pKey = Ui.fill(0x14FFFFFF);
    private final Paint pKeyOn = Ui.fill(0xFFFFFFFF);
    private final Paint pField = Ui.fill(0x0AFFFFFF);
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint tTitle = Ui.text(20f, Ui.TEXT, true);
    private final Paint tField = Ui.text(15f, Ui.TEXT, false);
    private final Paint tKey = Ui.text(13f, Ui.TEXT2, false);
    private final Paint tKeyOn = Ui.text(13f, 0xFF0A0A0B, true);
    private final Paint tHint = Ui.text(10f, Ui.TEXT4, false);

    // 触摸命中
    private float[][] keyX;
    private float[] keyY;
    private float delL, delT, delR, delB, doneL, doneT, doneR, doneB, shiftL, shiftT, shiftR, shiftB;

    InputScreen(MainActivity a) { super(a); setWillNotDraw(false); }

    void open(String t, String initial, Cb callback) {
        title = t == null ? "" : t;
        text = new StringBuilder(initial == null ? "" : initial);
        cb = callback;
        row = 0; col = 0; shift = false;
        setVisibility(View.VISIBLE);
        requestFocus();
        invalidate();
    }

    void close() { setVisibility(View.GONE); cb = null; }

    private String chAt(int r, int c) {
        String s = ROWS[r];
        if (c < 0 || c >= s.length()) return "";
        String ch = String.valueOf(s.charAt(c));
        if (shift) ch = ch.toUpperCase();
        return ch;
    }

    private void typeChar() {
        String s = chAt(row, col);
        if (s.length() > 0) { text.append(s); invalidate(); }
    }

    private void del() { if (text.length() > 0) { text.deleteCharAt(text.length() - 1); invalidate(); } }
    private void done() { String v = text.toString(); close(); if (cb != null) cb.onDone(v); }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, pDim);
        float x = Ui.contentX(), w = Math.min(Ui.dpf(760), W - x - Ui.dpf(40));
        float top = Ui.dpf(80), h = H - top - Ui.dpf(40);
        Ui.rr(c, x, top, x + w, top + h, Ui.dpf(16), pPanel);
        Ui.rr(c, x, top, x + w, top + h, Ui.dpf(16), pStroke);

        Ui.drawTextTop(c, title, x + Ui.dpf(24), top + Ui.dpf(20), tTitle);

        // 输入框
        float fx = x + Ui.dpf(24), fy = top + Ui.dpf(60), fw = w - Ui.dpf(48), fh = Ui.dpf(46);
        Ui.rr(c, fx, fy, fx + fw, fy + fh, Ui.dpf(8), pField);
        String shown = Ui.cut(text.toString(), tField, fw - Ui.dpf(24));
        Ui.textLeft(c, shown, fx + Ui.dpf(12), fy + fh / 2f, tField);
        // 光标
        float caretX = fx + Ui.dpf(12) + tField.measureText(shown);
        c.drawRect(caretX + Ui.dpf(1), fy + Ui.dpf(10), caretX + Ui.dpf(3), fy + fh - Ui.dpf(10), pAccent);

        // 键盘
        float ky = fy + fh + Ui.dpf(24);
        float kh = Ui.dpf(38), kgap = Ui.dpf(8);
        keyX = new float[ROWS.length][];
        keyY = new float[ROWS.length];
        for (int r = 0; r < ROWS.length; r++) {
            String s = ROWS[r];
            int n = s.length();
            keyX[r] = new float[n];
            float total = n * Ui.dpf(46) + (n - 1) * kgap;
            float startX = x + (w - total) / 2f;
            for (int col = 0; col < n; col++) {
                float kx = startX + col * (Ui.dpf(46) + kgap);
                float yy = ky + r * (kh + kgap);
                boolean on = (r == row && col == col) && hasFocus();
                Ui.rr(c, kx, yy, kx + Ui.dpf(46), yy + kh, Ui.dpf(7), on ? pKeyOn : pKey);
                Ui.textCenter(c, chAt(r, col), kx + Ui.dpf(23), yy + kh / 2f, on ? tKeyOn : tKey);
                keyX[r][col] = kx;
            }
            keyY[r] = ky + r * (kh + kgap);
        }

        // 功能键行
        float fy2 = ky + ROWS.length * (kh + kgap) + Ui.dpf(4);
        float fw2 = Ui.dpf(92);
        float gap = Ui.dpf(16);
        float sx = x + Ui.dpf(24);
        shiftL = sx; shiftT = fy2; shiftR = sx + fw2; shiftB = fy2 + kh;
        Ui.rr(c, shiftL, shiftT, shiftR, shiftB, Ui.dpf(7), shift ? pAccent : pKey);
        Ui.textCenter(c, "ABC", (shiftL + shiftR) / 2f, (shiftT + shiftB) / 2f,
                Ui.text(12f, shift ? 0xFF0A0A0B : Ui.TEXT2, true));
        sx += fw2 + gap;
        delL = sx; delT = fy2; delR = sx + fw2; delB = fy2 + kh;
        Ui.rr(c, delL, delT, delR, delB, Ui.dpf(7), pKey);
        Ui.textCenter(c, "删除", (delL + delR) / 2f, (delT + delB) / 2f, tKey);
        sx += fw2 + gap;
        doneL = sx; doneT = fy2; doneR = sx + fw2 * 1.6f; doneB = fy2 + kh;
        Ui.rr(c, doneL, doneT, doneR, doneB, Ui.dpf(7), pAccent);
        Ui.textCenter(c, "完成", (doneL + doneR) / 2f, (doneT + doneB) / 2f,
                Ui.text(12f, 0xFF0A0A0B, true));

        Ui.textCenter(c, "方向键 选择字符 · 确定 输入 · 返回 取消", x + w / 2f,
                top + h - Ui.dpf(16), tHint);
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (col > 0) col--; invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (col < ROWS[row].length() - 1) col++; invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (row > 0) { row--; col = Math.min(col, ROWS[row].length() - 1); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (row < ROWS.length - 1) { row++; col = Math.min(col, ROWS[row].length() - 1); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DEL:
                del(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                typeChar(); return true;
            case KeyEvent.KEYCODE_MENU:
                shift = !shift; invalidate(); return true;
            case KeyEvent.KEYCODE_BACK:
                close(); if (cb != null) cb.onCancel(); return true;
            default:
                // 支持物理键盘直接输入字符
                if (e != null && e.getUnicodeChar() > 0 && e.getUnicodeChar() != 10) {
                    text.append((char) e.getUnicodeChar()); invalidate(); return true;
                }
                return true;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        float x = e.getX(), y = e.getY();
        if (x >= doneL && x <= doneR && y >= doneT && y <= doneB) { done(); return true; }
        if (x >= delL && x <= delR && y >= delT && y <= delB) { del(); return true; }
        if (x >= shiftL && x <= shiftR && y >= shiftT && y <= shiftB) { shift = !shift; invalidate(); return true; }
        if (keyY != null) {
            for (int r = 0; r < keyY.length; r++) {
                for (int cc = 0; cc < keyX[r].length; cc++) {
                    float kx = keyX[r][cc];
                    if (x >= kx && x <= kx + Ui.dpf(46) && y >= keyY[r] && y <= keyY[r] + Ui.dpf(38)) {
                        row = r; col = cc; typeChar(); return true;
                    }
                }
            }
        }
        return true;
    }
}
