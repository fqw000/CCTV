package com.cctv.live;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.view.View;

/**
 * 应用内即时消息条。
 *
 * 替代系统 Toast：多次触发时直接替换文本并重置计时，不会出现
 * "多条消息排队、延迟依次弹出、显示时长累加"的问题。
 */
final class MsgView extends View {
    private final Handler ui = new Handler();
    private final Runnable hide = new Runnable() {
        public void run() { text = ""; setVisibility(View.GONE); invalidate(); }
    };
    private String text = "";
    private final Paint pBg = Ui.fill(0xEE2A2A2E);
    private final Paint pStroke = Ui.stroke(0x30FFFFFF, Ui.dpf(0.8f));
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint tMsg = Ui.text(12.5f, Ui.TEXT, false);

    MsgView(Context c) {
        super(c);
        setWillNotDraw(false);
        setVisibility(View.GONE);
    }

    /** 结果态：显示 1.8s 后消失（原有行为）。 */
    void show(String s) {
        if (s == null || s.length() == 0) return;
        text = s;
        setVisibility(View.VISIBLE);
        ui.removeCallbacks(hide);
        ui.postDelayed(hide, 1800L);
        invalidate();
    }

    /** V10.52 过程态：常驻显示"正在…"，直到被结果 show() 替换；30s 兜底防悬挂。
     *  视觉不变（橙色圆点 + 单行 + 32dp）。 */
    void showProgress(String s) {
        if (s == null || s.length() == 0) return;
        text = s;
        setVisibility(View.VISIBLE);
        ui.removeCallbacks(hide);
        ui.postDelayed(hide, 30000L);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        if (text.length() == 0) return;
        float maxW = Math.min(Ui.dpf(900), getWidth() - Ui.dpf(80));
        float w = Math.max(Ui.dpf(220), Math.min(maxW, tMsg.measureText(text) + Ui.dpf(70)));
        float h = Ui.dpf(32);   // V10.31：消息条进一步压低，保持单行与底部位置
        float x = (getWidth() - w) / 2f;
        // V10.28：即时消息由顶部改到底部显示，避免遮挡画面上方 LIVE/台标。
        float y = getHeight() - Ui.dpf(64) - h;
        Ui.rr(c, x, y, x + w, y + h, h / 2f, pBg);
        Ui.rr(c, x, y, x + w, y + h, h / 2f, pStroke);
        c.drawCircle(x + Ui.dpf(17), y + h / 2f, Ui.dpf(4), pAccent);
        Ui.textCenter(c, Ui.cut(text, tMsg, w - Ui.dpf(56)), x + w / 2f + Ui.dpf(6), y + h / 2f, tMsg);
    }
}
