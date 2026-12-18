package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

/**
 * 播放器覆盖层：顶部 LIVE/时钟，底部台标+频道+节目+进度+线路/清晰度标签。
 * 4 秒无操作自动淡出。V10.14：标签可点击（频道名→频道列表，清晰度/线路→选择弹窗）。
 */
final class PlayerOverlay extends View {

    interface Cb {
        void onChannelClick();
        void onQualityClick();
        void onLineClick();
        void onKey(int keyCode);
        void onVodChip(int which);   // VOD: 0=倍速 1=跳片头 2=跳片尾
    }
    private float touchX, touchY, touchT;

    private Cb cb;
    private Shader topScrim, bottomScrim;
    private boolean shown = true;

    // 点击命中区域（px），由 onDraw 填充
    float chL, chT, chR, chB;       // 频道名
    float qL, qT, qR, qB;           // 清晰度标签
    float lineL, lineT, lineR, lineB; // 线路标签

    private final Paint pTop = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pBottom = new Paint(Paint.ANTI_ALIAS_FLAG);
    // V10.15：取流失败时用全屏黑幕盖住冻结的旧帧（否则看起来像花屏）
    private final Paint pFailScrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pPill = Ui.fill(Ui.ACCENT);
    private final Paint pTrack = Ui.fill(0x38FFFFFF);
    private final Paint pFill = Ui.fill(Ui.ACCENT);
    private final Paint pKnob = Ui.fill(0xFFFFFFFF);
    private final Paint pChip = Ui.fill(0x33FFFFFF);
    private final Paint pChipHi = Ui.fill(0x55FFFFFF);
    private final Paint pWhite = Ui.fill(0xFFFFFFFF);
    private final Paint pLogo = Ui.fill(0xFFFFFFFF);

    private final Paint tLive = Ui.text(10f, Ui.TEXT, true);
    private final Paint tClock = Ui.text(12f, 0xFFDDDDDD, false);
    private final Paint tChan = Ui.text(15f, Ui.TEXT, true);
    private final Paint tChip = Ui.text(9.5f, 0xFFE6E6EA, false);
    private final Paint tProg = Ui.text(19f, Ui.TEXT, true);
    private final Paint tNext = Ui.text(10.5f, 0xFFB8B8BE, false);
    private final Paint tTime = Ui.text(10.5f, 0xFFB0B0B5, false);
    private final Paint tHint = Ui.text(9f, 0xFF9A9A9F, false);
    private final Paint tLoad = Ui.text(12f, 0xFFEDEDF0, false);
    private final Paint tDiag = Ui.text(10.5f, 0x99FFFFFF, false);
    private final Paint tDiagErr = Ui.text(10.5f, 0xFFFF8A70, false);
    private final Paint tLogo = Ui.text(11f, 0xFF0A0A0B, true);

    /* ===== VOD 模式（阶段0 POC）：复用本 overlay 的进度条与 chip 标签，不新建窗口 ===== */
    private boolean vodMode = false;
    private String vodTitle = "";
    private long vodPosMs = 0, vodDurMs = 0;
    private float vodSpeed = 1f;
    private boolean vodPaused = false;
    private int vodFocus = 0;   // 0=进度条 1=倍速 2=跳片头 3=跳片尾
    float spL, spT, spR, spB;   // 倍速 chip 命中区
    float inL, inT, inR, inB;   // 跳片头 chip 命中区
    float outL, outT, outR, outB; // 跳片尾 chip 命中区

    void setVodMode(boolean on) { vodMode = on; invalidate(); }
    void setVodTitle(String t) { vodTitle = t == null ? "" : t; }
    boolean isVodMode() { return vodMode; }
    void setVodProgress(long pos, long dur) { vodPosMs = pos; vodDurMs = dur; invalidate(); }
    void setVodSpeed(float sp) { vodSpeed = sp; invalidate(); }
    void setVodPaused(boolean p) { vodPaused = p; invalidate(); }
    int vodFocus() { return vodFocus; }
    void vodFocus(int f) { vodFocus = Math.max(0, Math.min(3, f)); invalidate(); }

    PlayerOverlay(MainActivity a) {
        super(a);
        setWillNotDraw(false);
    }

    void setCb(Cb c) { cb = c; }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        topScrim = new LinearGradient(0, 0, 0, h * 0.26f,
                new int[]{0xD9000000, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        bottomScrim = new LinearGradient(0, h, 0, h * 0.62f,
                new int[]{0xF2000000, 0xB0000000, 0x00000000},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP);
    }

    boolean overlayVisible() { return shown; }

    void show() {
        if (shown && getAlpha() > 0.9f) return;
        shown = true;
        animate().alpha(1f).setDuration(140).start();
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

        boolean failed = Diag.err != null && Diag.err.length() > 0 && !a.isBuffering();
        if (failed) {
            // 盖住冻结/花屏的旧帧，明确告诉用户当前频道取流失败
            pFailScrim.setColor(0xDE08080A);
            c.drawRect(0, 0, W, H, pFailScrim);
            Ui.textCenter(c, "信号中断", W / 2f, H / 2f - Ui.dpf(30), tProg);
            Ui.textCenter(c, Ui.cut(Diag.errorText(), tHint, W - Ui.dpf(120)),
                    W / 2f, H / 2f + Ui.dpf(2), tHint);
        }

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

        // ---------- 底部信息 ----------
        float x = Ui.dpf(28);
        float bottom = H - Ui.dpf(20);

        // V10.28：不再显示按键操作说明。

        float barY = bottom - Ui.dpf(11) - Ui.dpf(16);
        float barW = W - Ui.dpf(56);

        EpgRepo.Program p = vodMode ? null : a.currentProgram();
        float frac = 0f;
        String t1 = "--:--", t2 = "--:--";
        if (vodMode) {
            // VOD：进度条 = 影片播放进度（position/duration）
            if (vodDurMs > 0) {
                frac = (float) vodPosMs / vodDurMs;
                if (frac < 0) frac = 0;
                if (frac > 1) frac = 1;
            }
            t1 = vodFmt(vodPosMs);
            t2 = vodFmt(vodDurMs);
        } else if (p != null) {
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
        c.drawText(t1 + "  /  " + t2 + (vodMode && vodPaused ? "  [已暂停]" : ""),
                x, barY - Ui.dpf(9), tTime);

        float nextBottom;
        float titleBottom;
        if (vodMode) {
            // VOD：进度条上方只显示影片名 + 倍速提示，不显示 EPG 的"接下来"
            nextBottom = barY - Ui.dpf(24);
            c.drawText("点播 · " + (vodSpeed == 1f ? "正常速度" : vodSpeed + "x"),
                    x, nextBottom, tNext);
            titleBottom = nextBottom - Ui.dpf(24);
            c.drawText(Ui.cut(vodTitle, tProg, W - Ui.dpf(56)), x, titleBottom, tProg);
        } else {
            String next = a.nextLine(ch.key);
            nextBottom = barY - Ui.dpf(24);
            c.drawText(Ui.cut(next, tNext, W - Ui.dpf(56)), x, nextBottom, tNext);
            String title = p == null ? (a.isBuffering() ? "正在连接…" : "精彩节目") : p.title;
            titleBottom = nextBottom - Ui.dpf(24);
            c.drawText(Ui.cut(title, tProg, W - Ui.dpf(56)), x, titleBottom, tProg);
        }

        // V10.28：取消频道名上方的台标/logo，只保留频道名 + 线路/清晰度标签
        float chanBottom = titleBottom - Ui.dpf(30);
        float chanX = x;
        String nameTxt = vodMode ? "影片" : ch.name;
        c.drawText(nameTxt, chanX, chanBottom, tChan);
        chL = chanX - Ui.dpf(3); chT = chanBottom - Ui.dpf(20);
        chR = chanX + tChan.measureText(nameTxt) + Ui.dpf(3); chB = chanBottom + Ui.dpf(5);

        float chipX = chR + Ui.dpf(10);
        float chipCy = chanBottom - Ui.dpf(4);
        if (vodMode) {
            // VOD：同一行 chip 区放「倍速 / 跳片头 / 跳片尾」，与进度条同屏，不新开窗口。
            spL = chipX; spT = chipCy - Ui.dpf(8);
            chipX = chip(c, chipX, chipCy, "倍速 " + vodSpeed + "x",
                    vodFocus == 1 ? pChipHi : pChip) + Ui.dpf(6);
            spR = chipX - Ui.dpf(6); spB = chipCy + Ui.dpf(8);
            inL = chipX; inT = chipCy - Ui.dpf(8);
            chipX = chip(c, chipX, chipCy, "跳片头", vodFocus == 2 ? pChipHi : pChip) + Ui.dpf(6);
            inR = chipX - Ui.dpf(6); inB = chipCy + Ui.dpf(8);
            outL = chipX; outT = chipCy - Ui.dpf(8);
            chipX = chip(c, chipX, chipCy, "跳片尾", vodFocus == 3 ? pChipHi : pChip) + Ui.dpf(6);
            outR = chipX - Ui.dpf(6); outB = chipCy + Ui.dpf(8);
            if (vodFocus == 0) { // 进度条焦点提示
                Ui.rr(c, x, barY - Ui.dpf(2), x + barW, barY + Ui.dpf(5), Ui.dpf(1f), pChipHi);
            }
        } else {
            // 线路标签（命中区 lineL..lineB）
            String lineTxt = (PlayInfo.line != null && PlayInfo.line.length() > 0) ? PlayInfo.line : "线路";
            lineL = chipX; lineT = chipCy - Ui.dpf(8);
            chipX = chip(c, chipX, chipCy, lineTxt, pChip) + Ui.dpf(6);
            lineR = chipX - Ui.dpf(6); lineB = chipCy + Ui.dpf(8);
            // 清晰度标签（真实档位优先；命中区 qL..qB）
            String qual = (PlayInfo.quality != null && PlayInfo.quality.length() > 0)
                    ? PlayInfo.quality : a.qualityLabel();
            qL = chipX; qT = chipCy - Ui.dpf(8);
            chipX = chip(c, chipX, chipCy, qual, pChipHi) + Ui.dpf(6);
            qR = chipX - Ui.dpf(6); qB = chipCy + Ui.dpf(8);
            if (a.isBuffering()) chip(c, chipX + Ui.dpf(6), chipCy, "缓冲中", pChip);
        }

        if (a.isBuffering()) {
            String s = "正在连接 " + ch.name + " …";
            Ui.textCenter(c, s, W / 2f, H / 2f, tLoad);
        }

        String dl = Diag.line();
        if (dl != null && dl.length() > 0) {
            boolean bad = Diag.err != null && Diag.err.length() > 0;
            Paint dPaint = bad ? tDiagErr : tDiag;
            float dy = H / 2f + (a.isBuffering() ? Ui.dpf(30) : Ui.dpf(14));
            Ui.textCenter(c, Ui.cut(dl, dPaint, W - Ui.dpf(100)), W / 2f, dy, dPaint);
        }
        // V10.16：BK 回切预算用尽时的常驻提示（只在官网线路出现，换台即清）
        String rec = LiveProxy.recoverNote();
        if (rec != null && rec.length() > 0 && !a.isBuffering()) {
            Ui.textCenter(c, Ui.cut(rec, tDiagErr, W - Ui.dpf(100)), W / 2f,
                    H / 2f + Ui.dpf(32), tDiagErr);
        }
    }

    private static String vodFmt(long ms) {
        if (ms <= 0) return "0:00";
        long sec = ms / 1000L;
        return (sec / 60L) + ":" + String.format("%02d", sec % 60L);
    }

    private float chip(Canvas c, float x, float cy, String text, Paint bg) {
        float w = tChip.measureText(text) + Ui.dpf(16);
        float h = Ui.dpf(17);
        Ui.rr(c, x, cy - h / 2f, x + w, cy + h / 2f, h / 2f, bg);
        Ui.textCenter(c, text, x + w / 2f, cy, tChip);
        return x + w;
    }

    /** 点击命中：频道名 / 清晰度 / 线路；返回 true 表示已消费。 */
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (cb == null) return true;
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            touchX = e.getX(); touchY = e.getY(); touchT = System.currentTimeMillis();
            return true;
        }
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        float x = e.getX(), y = e.getY();
        float dx = x - touchX, dy = y - touchY;
        float adx = Math.abs(dx), ady = Math.abs(dy);
        int TH = (int) Ui.dpf(40);
        if (adx > ady && adx > TH) {
            cb.onKey(dx > 0 ? android.view.KeyEvent.KEYCODE_DPAD_RIGHT : android.view.KeyEvent.KEYCODE_DPAD_LEFT);
        } else if (ady > TH) {
            cb.onKey(dy > 0 ? android.view.KeyEvent.KEYCODE_DPAD_DOWN : android.view.KeyEvent.KEYCODE_DPAD_UP);
        } else if (vodMode) {
            if (x >= spL && x <= spR && y >= spT && y <= spB) cb.onVodChip(0);
            else if (x >= inL && x <= inR && y >= inT && y <= inB) cb.onVodChip(1);
            else if (x >= outL && x <= outR && y >= outT && y <= outB) cb.onVodChip(2);
            else if (System.currentTimeMillis() - touchT < 500) cb.onKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER);
        } else if (x >= qL && x <= qR && y >= qT && y <= qB) cb.onQualityClick();
        else if (x >= lineL && x <= lineR && y >= lineT && y <= lineB) cb.onLineClick();
        else if (x >= chL && x <= chR && y >= chT && y <= chB) cb.onChannelClick();
        else if (System.currentTimeMillis() - touchT < 500) {
            cb.onKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER);
        }
        invalidate();
        return true;
    }
}
