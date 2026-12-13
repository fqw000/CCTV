package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/** 播放器覆盖层：顶部 LIVE/时钟，底部频道 + 节目 + 进度。4 秒无操作自动淡出。 */
final class PlayerOverlay extends View {

    private Shader topScrim, bottomScrim;
    private boolean shown = true;

    private final Paint pTop = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pBottom = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pPill = Ui.fill(Ui.ACCENT);
    private final Paint pTrack = Ui.fill(0x38FFFFFF);
    private final Paint pFill = Ui.fill(Ui.ACCENT);
    private final Paint pKnob = Ui.fill(0xFFFFFFFF);
    private final Paint pChip = Ui.fill(0x33FFFFFF);
    private final Paint pWhite = Ui.fill(0xFFFFFFFF);

    private final Paint tLive = Ui.text(10f, Ui.TEXT, true);
    private final Paint tClock = Ui.text(12f, 0xFFDDDDDD, false);
    private final Paint tChan = Ui.text(15f, Ui.TEXT, true);
    private final Paint tChip = Ui.text(9.5f, 0xFFE6E6EA, false);
    private final Paint tProg = Ui.text(19f, Ui.TEXT, true);
    private final Paint tTime = Ui.text(10.5f, 0xFFB0B0B5, false);
    private final Paint tHint = Ui.text(10f, 0xFF9A9A9F, false);
    private final Paint tLoad = Ui.text(12f, 0xFFEDEDF0, false);
    private final Paint tDiag = Ui.text(10.5f, 0x99FFFFFF, false);
    private final Paint tDiagErr = Ui.text(10.5f, 0xFFFF8A70, false);

    PlayerOverlay(MainActivity a) {
        super(a);
        setWillNotDraw(false);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        topScrim = new LinearGradient(0, 0, 0, h * 0.26f,
                new int[]{0xD9000000, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        bottomScrim = new LinearGradient(0, h, 0, h * 0.62f,
                new int[]{0xF2000000, 0xB0000000, 0x00000000},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP);
    }

    /** 覆盖层当前是否可见（与 View.isShown 区分，避免同名覆盖）。 */
    boolean overlayVisible() { return shown; }

    void show() {
        if (shown && getAlpha() > 0.9f) return;
        shown = true;
        animate().alpha(1f).setDuration(140).withEndAction(null).start();
        invalidate();
    }

    void hide() {
        if (!shown) return;
        shown = false;
        animate().alpha(0f).setDuration(220).start();
        invalidate();
    }

    void toggle() { if (shown) hide(); else show(); }

    @Override
    protected void onDraw(Canvas c) {
        MainActivity a = (MainActivity) getContext();
        float W = getWidth(), H = getHeight();
        Channels.Ch ch = a.playingChannel();

        pTop.setShader(topScrim);
        c.drawRect(0, 0, W, H * 0.26f, pTop);
        pBottom.setShader(bottomScrim);
        c.drawRect(0, H * 0.38f, W, H, pBottom);

        // 右上：LIVE + 时钟
        String clock = MainActivity.clockHM();
        float cx = W - Ui.dpf(28);
        float cy = Ui.dpf(34);
        c.drawText(clock, cx - tClock.measureText(clock), cy + Ui.dpf(4), tClock);
        float pw = Ui.dpf(10) + Ui.dpf(5) + tLive.measureText("LIVE") + Ui.dpf(9);
        float px = cx - tClock.measureText(clock) - Ui.dpf(16) - pw;
        Ui.rr(c, px, cy - Ui.dpf(8.5f), px + pw, cy + Ui.dpf(8.5f), Ui.dpf(8.5f), pPill);
        c.drawCircle(px + Ui.dpf(9), cy, Ui.dpf(2.4f), pWhite);
        Ui.textLeft(c, "LIVE", px + Ui.dpf(15), cy, tLive);

        // 底部信息
        float x = Ui.dpf(28);
        float bottom = H - Ui.dpf(26);

        boolean failed = Diag.err != null && Diag.err.length() > 0 && !a.isBuffering();
        String hint = failed
                ? "确定 重试 · 左右 换台 · 菜单 节目单 · 返回 退出"
                : "确定 显示/隐藏 · 左右 换台 · 菜单 节目单 · 返回 退出";
        c.drawText(hint, x, bottom, tHint);

        float barY = bottom - Ui.dpf(10) - Ui.dpf(16);
        float barW = W - Ui.dpf(56);

        EpgRepo.Program p = a.currentProgram();
        float frac = 0f;
        String t1 = "--:--", t2 = "--:--";
        if (p != null) {
            long n = System.currentTimeMillis() / 1000L;
            frac = (n - p.start) / (float) Math.max(1, p.end - p.start);
            if (frac < 0) frac = 0;
            if (frac > 1) frac = 1;
            t1 = GuideScreen.hhmm(p.start);
            t2 = GuideScreen.hhmm(p.end);
        }

        Ui.rr(c, x, barY, x + barW, barY + Ui.dpf(3), Ui.dpf(1.5f), pTrack);
        if (frac > 0) {
            Ui.rr(c, x, barY, x + barW * frac, barY + Ui.dpf(3), Ui.dpf(1.5f), pFill);
            c.drawCircle(x + barW * frac, barY + Ui.dpf(1.5f), Ui.dpf(4), pKnob);
        }

        String times = t1 + "  —  " + t2;
        c.drawText(times, x, barY - Ui.dpf(9), tTime);

        float titleBottom = barY - Ui.dpf(30);
        String title = p == null ? (a.isBuffering() ? "正在连接…" : "精彩节目") : p.title;
        c.drawText(Ui.cut(title, tProg, W - Ui.dpf(56)), x, titleBottom, tProg);

        float chanBottom = titleBottom - Ui.dpf(31);
        c.drawText(ch.name, x, chanBottom, tChan);
        float chipX = x + tChan.measureText(ch.name) + Ui.dpf(10);
        chipX = chip(c, chipX, chanBottom - Ui.dpf(4), a.qualityLabel());
        if (a.isBuffering()) chipX = chip(c, chipX + Ui.dpf(6), chanBottom - Ui.dpf(4), "缓冲中");

        if (a.isBuffering()) {
            String s = "正在连接 " + ch.name + " …";
            Ui.textCenter(c, s, W / 2f, H / 2f, tLoad);
        }

        // 链路状态一行：正常时是当前步骤，出错时是失败原因。
        // 电视端抓日志麻烦，把原因直接画在屏幕上，用户拍一张照就能定位。
        String dl = Diag.line();
        if (dl != null && dl.length() > 0) {
            boolean bad = Diag.err != null && Diag.err.length() > 0;
            Paint dPaint = bad ? tDiagErr : tDiag;
            float dy = H / 2f + (a.isBuffering() ? Ui.dpf(30) : Ui.dpf(14));
            Ui.textCenter(c, Ui.cut(dl, dPaint, W - Ui.dpf(100)), W / 2f, dy, dPaint);
        }
    }

    private float chip(Canvas c, float x, float cy, String text) {
        float w = tChip.measureText(text) + Ui.dpf(14);
        float h = Ui.dpf(16);
        Ui.rr(c, x, cy - h / 2f, x + w, cy + h / 2f, h / 2f, pChip);
        Ui.textCenter(c, text, x + w / 2f, cy, tChip);
        return x + w;
    }
}
