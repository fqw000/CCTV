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
        void onVodChip(int which);   // VOD: 控件 id
        void onVodCenter(int which); // VOD 中央三控件: 0=快退 1=播放暂停 2=快进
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
    private final Paint tOn = Ui.text(11f, 0xFF0A0A0B, true);   // 焦点高亮 chip 上的深色字
    private final Paint pVodFocus = Ui.fill(0xCCFF3800);        // VOD 焦点态：主题橙半透明背景

    /* ===== VOD 模式：复用本 overlay，进度条下方图标行（默认图标/焦点文字/次要折叠） ===== */
    private boolean vodMode = false;
    private String vodTitle = "";
    private long vodPosMs = 0, vodDurMs = 0;
    private float vodSpeed = 1f;
    private boolean vodPaused = false;
    private int vodFocus = 0;         // 图标索引（0=第一项），-1=无焦点
    private boolean vodMoreOpen = false;  // 次要功能折叠展开

    /** VOD 控件项：id 用于回调，iconRes=VectorDrawable 资源，label 焦点时显示。 */
    static final class VodItem {
        final int id; final int iconRes; final String label;
        VodItem(int id, int iconRes, String label) { this.id = id; this.iconRes = iconRes; this.label = label; }
    }
    // 主行（功能类）—— 播放/快退/快进已在中央三控件，这里只放功能入口（对齐 Nuvio 截图）
    static final VodItem[] VOD_MAIN = {
            new VodItem(3, R.drawable.ic_vod_speed, "播放速度"),
            new VodItem(12, R.drawable.ic_player_subtitles, "字幕"),
            new VodItem(13, R.drawable.ic_player_audio_filled, "音轨"),
            new VodItem(14, R.drawable.ic_player_source, "来源"),
            new VodItem(6, R.drawable.ic_player_episodes, "剧集"),
            new VodItem(4, R.drawable.ic_vod_skip_prev, "跳过片头"),
            new VodItem(5, R.drawable.ic_vod_skip_next, "跳过片尾"),
            new VodItem(7, R.drawable.ic_vod_more, "更多"),
    };
    // 折叠行（次要功能）
    static final VodItem[] VOD_MORE = {
            new VodItem(10, R.drawable.ic_vod_info, "媒体信息"),
            new VodItem(11, R.drawable.ic_vod_network, "网络质量"),
            new VodItem(15, R.drawable.ic_player_aspect_ratio, "填充拉伸"),
            new VodItem(9, R.drawable.ic_vod_replay10, "返回"),
    };
    // 中央三控件（进度条上方居中）：快退10s / 播放暂停 / 快进10s —— 参考 Nuvio PlayerControls
    int vodCenterFocus = -1;  // -1=无焦点 0=快退 1=播放暂停 2=快进
    float cBackL, cBackT, cBackR, cBackB, cPlayL, cPlayT, cPlayR, cPlayB, cFwdL, cFwdT, cFwdR, cFwdB;
    void vodCenterFocus(int f) { vodCenterFocus = f; invalidate(); }
    int vodCenterFocus() { return vodCenterFocus; }

    // 命中区（按当前显示的项动态填充）
    private final float[] vodHitL = new float[16], vodHitT = new float[16];
    private final float[] vodHitR = new float[16], vodHitB = new float[16];
    private final int[] vodHitId = new int[16];
    private int vodHitCount = 0;

    void setVodMode(boolean on) { vodMode = on; invalidate(); }
    void setVodTitle(String t) { vodTitle = t == null ? "" : t; }
    boolean isVodMode() { return vodMode; }
    void setVodProgress(long pos, long dur) { vodPosMs = pos; vodDurMs = dur; invalidate(); }
    void setVodSpeed(float sp) { vodSpeed = sp; invalidate(); }
    void setVodPaused(boolean p) { vodPaused = p; invalidate(); }
    int vodFocus() { return vodFocus; }
    void vodFocus(int f) { vodFocus = f; invalidate(); }
    boolean vodMoreOpen() { return vodMoreOpen; }
    /** 展开：焦点停在原"更多"位置（index7=延续第一项）；收起：焦点回到"更多"位置。 */
    void toggleVodMore(boolean open) {
        vodMoreOpen = open;
        vodFocus = VOD_MAIN.length - 1;   // 7
        invalidate();
    }

    private final VodIcons vodIcons;

    PlayerOverlay(MainActivity a) {
        super(a);
        setWillNotDraw(false);
        vodIcons = new VodIcons(a);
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

        // VOD：进度条下方图标行（默认图标、焦点显文字、次要折叠）——Nuvio 风格。
        if (vodMode) drawVodBar(c, x, barY + Ui.dpf(24), barW);

        float nextBottom;
        float titleBottom;
        if (vodMode) {
            // VOD：进度条上方只显示影片名（原有信息标签行不受影响）。
            nextBottom = barY - Ui.dpf(24);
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
        // ★ 原有信息标签（频道名/线路/清晰度/缓冲）在任何模式下都原样保留，不被 VOD 控件替换。
        float chanBottom = titleBottom - Ui.dpf(30);
        float chanX = x;
        c.drawText(ch.name, chanX, chanBottom, tChan);
        chL = chanX - Ui.dpf(3); chT = chanBottom - Ui.dpf(20);
        chR = chanX + tChan.measureText(ch.name) + Ui.dpf(3); chB = chanBottom + Ui.dpf(5);

        float chipX = chR + Ui.dpf(10);
        float chipCy = chanBottom - Ui.dpf(4);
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

        // VOD：进度条上方居中的三大控件（快退/播放暂停/快进）
        if (vodMode) drawVodCenter(c, W, H);
    }

    /** 中央三控件：快退10s / 播放暂停 / 快进10s，位于屏幕垂直中心偏下、进度条上方。 */
    private void drawVodCenter(Canvas c, float W, float H) {
        float cy = H * 0.5f + Ui.dpf(20);
        float gap = Ui.dpf(90);          // 控件间距
        float size = Ui.dpf(40);         // 图标尺寸（放大让 Replay10/Forward10 的数字"10"可辨）
        float focusHalo = Ui.dpf(30);    // 焦点圈
        int playIcon = vodPaused ? R.drawable.ic_player_play : R.drawable.ic_player_pause;
        // 快退
        cBackL = W / 2f - gap - size / 2; cBackR = cBackL + size;
        cBackT = cy - size / 2; cBackB = cy + size / 2;
        vodIcons.draw(c, R.drawable.ic_vod_replay10, cBackL, cBackT, cBackR, cBackB,
                0xFFFFFFFF, 255);
        // 播放/暂停（大号）
        float playSize = Ui.dpf(40);
        cPlayL = W / 2f - playSize / 2; cPlayR = cPlayL + playSize;
        cPlayT = cy - playSize / 2; cPlayB = cy + playSize / 2;
        Ui.rr(c, cPlayL - Ui.dpf(8), cPlayT - Ui.dpf(8),
                cPlayR + Ui.dpf(8), cPlayB + Ui.dpf(8), Ui.dpf(40),
                Ui.fill(0x44FFFFFF));
        vodIcons.draw(c, playIcon, cPlayL, cPlayT, cPlayR, cPlayB, 0xFFFFFFFF, 255);
        // 快进
        cFwdL = W / 2f + gap - size / 2; cFwdR = cFwdL + size;
        cFwdT = cy - size / 2; cFwdB = cy + size / 2;
        vodIcons.draw(c, R.drawable.ic_vod_forward10, cFwdL, cFwdT, cFwdR, cFwdB,
                0xFFFFFFFF, 255);
        // 焦点圈（主题橙）
        if (vodCenterFocus == 0) focusRing(c, cBackL, cBackT, cBackR, cBackB, focusHalo);
        else if (vodCenterFocus == 1) focusRing(c, cPlayL, cPlayT, cPlayR, cPlayB, focusHalo);
        else if (vodCenterFocus == 2) focusRing(c, cFwdL, cFwdT, cFwdR, cFwdB, focusHalo);
    }

    private void focusRing(Canvas c, float l, float t, float r, float b, float pad) {
        Paint ring = Ui.stroke(Ui.ACCENT, Ui.dpf(2.5f));
        c.drawCircle((l + r) / 2, (t + b) / 2, Math.max(r - l, b - t) / 2 + pad / 2, ring);
    }

    /** 中央三控件命中测试：0=快退 1=播放暂停 2=快进，-1=未命中。 */
    int vodCenterHit(float px, float py) {
        if (px >= cBackL && px <= cBackR && py >= cBackT && py <= cBackB) return 0;
        if (px >= cPlayL && px <= cPlayR && py >= cPlayT && py <= cPlayB) return 1;
        if (px >= cFwdL && px <= cFwdR && py >= cFwdT && py <= cFwdB) return 2;
        return -1;
    }

    /** 进度条下方图标行：默认显示 VectorDrawable 图标，焦点项显示 label+图标。
     *  点击"更多"后在同一行后面延续展开（收起时末尾是"更多">，展开后末尾是"返回"<），
     *  不是换行、也不是覆盖。 */
    private void drawVodBar(Canvas c, float x, float y, float maxW) {
        VodItem[] items = vodBarItems();
        float cx = x;
        for (int i = 0; i < items.length; i++) {
            float w = drawVodItem(c, items[i], i, cx, y);
            cx += w + Ui.dpf(6);
            if (cx > x + maxW) break;   // 超出右边界截断
        }
        vodHitCount = items.length;
        if (vodFocus >= items.length) vodFocus = items.length - 1;
    }

    /** 当前显示的图标项：收起=主行8项；展开=主行前7项 + 折叠行（"更多"位置被延续替换）。 */
    private VodItem[] vodBarItems() {
        if (!vodMoreOpen) return VOD_MAIN;
        VodItem[] out = new VodItem[VOD_MAIN.length - 1 + VOD_MORE.length];
        int k = 0;
        for (int i = 0; i < VOD_MAIN.length - 1; i++) out[k++] = VOD_MAIN[i];
        for (int i = 0; i < VOD_MORE.length; i++) out[k++] = VOD_MORE[i];
        return out;
    }

    /** 绘制单个图标项，返回其宽度。 */
    private float drawVodItem(Canvas c, VodItem it, int idx, float cx, float cy) {
        boolean focused = idx == vodFocus;
        float w = focused ? tChip.measureText(it.label) + Ui.dpf(34) : Ui.dpf(34);
        float h = Ui.dpf(24);
        vodHitL[idx] = cx; vodHitT[idx] = cy - h / 2;
        vodHitR[idx] = cx + w; vodHitB[idx] = cy + h / 2;
        vodHitId[idx] = it.id;
        Ui.rr(c, cx, cy - h / 2, cx + w, cy + h / 2, Ui.dpf(8),
                focused ? pVodFocus : pChip);
        float iconSize = Ui.dpf(15);
        float iconY = cy - iconSize / 2;
        if (focused) {
            // 焦点态：主题橙背景 + 白色图标/文字（Nuvio 白图标风格 + UHF 橙色焦点约定）。
            vodIcons.draw(c, it.iconRes, cx + Ui.dpf(5), iconY,
                    cx + Ui.dpf(5) + iconSize, iconY + iconSize, 0xFFFFFFFF, 255);
            c.drawText(it.label, cx + Ui.dpf(23), cy + Ui.dpf(4), tNext);
        } else {
            vodIcons.draw(c, it.iconRes, cx + (w - iconSize) / 2, iconY,
                    cx + (w + iconSize) / 2, iconY + iconSize, 0xFFFFFFFF, 255);
        }
        return w;
    }

    /** 当前焦点项总数。 */
    int vodItemCount() { return vodBarItems().length; }

    /** 当前焦点项 id，供 MainActivity 分发动作。 */
    int vodFocusId() {
        VodItem[] items = vodBarItems();
        if (vodFocus < 0 || vodFocus >= items.length) return -1;
        return items[vodFocus].id;
    }

    /** 命中测试：返回 VodItem.id，未命中返回 -1。 */
    int vodHitTest(float px, float py) {
        for (int i = 0; i < vodHitCount; i++) {
            if (px >= vodHitL[i] && px <= vodHitR[i] && py >= vodHitT[i] && py <= vodHitB[i])
                return vodHitId[i];
        }
        return -1;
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
            int centerHit = vodCenterHit(x, y);
            if (centerHit >= 0) cb.onVodCenter(centerHit);
            else {
                int hit = vodHitTest(x, y);
                if (hit >= 0) cb.onVodChip(hit);
                else if (System.currentTimeMillis() - touchT < 500) cb.onKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER);
            }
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
