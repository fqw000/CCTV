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
    private final Paint pArrow = Ui.stroke(0xFFFFFFFF, 2.5f);   // 更多> / 收起< 箭头
    private final Paint pLogo = Ui.fill(0xFFFFFFFF);

    private final Paint tLive = Ui.text(10f, Ui.TEXT, true);
    private final Paint tClock = Ui.text(12f, 0xFFDDDDDD, false);
    private final Paint tChan = Ui.text(15f, Ui.TEXT, true);
    private final Paint tChip = Ui.text(9.5f, 0xFFE6E6EA, false);
    private final Paint tProg = Ui.text(19f, Ui.TEXT, true);
    private final Paint tNext = Ui.text(10.5f, 0xFFB8B8BE, false);
    private final Paint tTime = Ui.text(10.5f, 0xFFB0B0B5, false);
    private final Paint tSeekTime = Ui.text(17f, 0xFFFFFFFF, true);   // 快进层大字时间
    private final Paint tHint = Ui.text(9f, 0xFF9A9A9F, false);
    private final Paint tLoad = Ui.text(12f, 0xFFEDEDF0, false);
    private final Paint tDiag = Ui.text(10.5f, 0x99FFFFFF, false);
    private final Paint tDiagErr = Ui.text(10.5f, 0xFFFF8A70, false);
    private final Paint tLogo = Ui.text(11f, 0xFF0A0A0B, true);
    private final Paint tOn = Ui.text(11f, 0xFF0A0A0B, true);   // 焦点高亮 chip 上的深色字
    private final Paint pVodFocus = Ui.fill(0xCCFF3800);        // VOD 焦点态：主题橙半透明背景
    private final Paint pPauseShade = Ui.fill(0x99000000);      // 暂停信息页半透明遮罩
    private final Paint tPauseTitle = Ui.text(30f, 0xFFFFFFFF, true);
    private final Paint tPauseClock = Ui.text(24f, 0xFFF0F0F0, false);   // meta 页大时钟

    /* ===== VOD 模式：对齐 NuvioTV 三态（控件层/快进覆盖层/暂停页互斥） ===== */
    private boolean vodMode = false;
    private boolean replayMode = false;   // 回看（复用 VOD 控件，角标显示「回看」）
    private String vodTitle = "";
    private long vodPosMs = 0, vodDurMs = 0;
    private long vodPreviewMs = -1;   // 快进预览时间，>=0 时覆盖真实进度显示
    private float vodSpeed = 1f;
    private boolean vodPaused = false;
    private int vodFocus = 1;         // 焦点：0=进度条，1..N=按钮行项；默认1=播放/暂停
    private int vodFocusReturn = 1;   // 从按钮行上移到进度条时记住来路，下移回到该按钮
    private boolean vodMoreOpen = false;  // 次要功能折叠展开
    private boolean vodSpeedOpen = false; // 倍速选择列表
    private int vodSpeedSel = 2;          // 倍速列表选中索引（默认1.0x）
    private float vodSpeedBtnX = 0, vodSpeedBtnY = 0;  // 倍速按钮位置（弹出定位）
    static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    // NuvioTV 三态：完整控件层 / 快进覆盖层 / 暂停信息页（互斥）
    private boolean vodControlsOpen = false;   // 完整控件层（标题+进度条+按钮行）
    private boolean vodSeekOpen = false;       // 快进覆盖层（仅进度条+时间）
    private boolean vodMetaOpen = false;       // 暂停超时后的 meta 信息页（占位）
    private boolean vodInfoOpen = false;       // 媒体信息占位页
    private boolean playerMenuOpen = false;    // 直播播放页 menu 透明弹窗（直播频道/电视指南）
    private int playerMenuSel = 0;             // 弹窗选中项：0=直播频道 1=电视指南
    private int vodAspectMode = 0;             // 画面比例：0原始 1拉伸 2适应 3填充
    private static final String[] ASPECT_NAMES = {"原始", "拉伸", "适应", "填充"};

    /** VOD 控件项：id 用于回调，iconRes=VectorDrawable 资源，label 焦点时显示。 */
    static final class VodItem {
        final int id; final int iconRes; final String label;
        VodItem(int id, int iconRes, String label) { this.id = id; this.iconRes = iconRes; this.label = label; }
    }
    // NuvioTV 焦点序列：进度条(id=-2) + 按钮行。进度条是第一个焦点项，左右键调进度。
    static final int VOD_FOCUS_PROGRESS = -2;
    // 主行（NuvioTV 布局）：左侧播放/功能组 + 右侧更多组，左对齐紧凑排列
    static final VodItem[] VOD_MAIN = {
            new VodItem(0, R.drawable.ic_player_play, "播放/暂停"),
            new VodItem(12, R.drawable.ic_player_subtitles, "字幕"),
            new VodItem(13, R.drawable.ic_player_audio_filled, "音轨"),
            new VodItem(3, R.drawable.ic_vod_speed, "播放速度"),
            new VodItem(16, R.drawable.ic_player_aspect_ratio, "画面比例"),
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
    // 命中区（按当前显示的项动态填充）
    private final float[] vodHitL = new float[16], vodHitT = new float[16];
    private final float[] vodHitR = new float[16], vodHitB = new float[16];
    private final int[] vodHitId = new int[16];
    private int vodHitCount = 0;

    void setVodMode(boolean on) { vodMode = on; invalidate(); }
    void setReplayMode(boolean on) { replayMode = on; invalidate(); }
    void setVodTitle(String t) { vodTitle = t == null ? "" : t; }
    boolean isVodMode() { return vodMode; }
    void setVodProgress(long pos, long dur) { vodPosMs = pos; vodDurMs = dur; invalidate(); }
    /** 粗扫预览：数字与进度条连续滚动；传 -1 结束预览恢复正常进度。 */
    void setVodPreview(long pos, long dur) { vodPreviewMs = pos; if (dur > 0) vodDurMs = dur; invalidate(); }
    void setVodSpeed(float sp) { vodSpeed = sp; invalidate(); }
    void setVodPaused(boolean p) { vodPaused = p; invalidate(); }
    boolean isVodPaused() { return vodPaused; }
    /** 打开完整控件层（焦点落在指定项）；关闭快进层。 */
    void openVodControls(int focus) {
        vodControlsOpen = true; vodSeekOpen = false; vodFocus = focus; invalidate();
    }
    /** 打开快进覆盖层（关闭完整控件层与焦点）。 */
    void openVodSeek() { vodControlsOpen = false; vodSeekOpen = true; vodFocus = -1; invalidate(); }
    /** 关闭所有覆盖层（暂停/恢复由 setVodPaused 单独控制）。 */
    void closeVodOverlays() { vodControlsOpen = false; vodSeekOpen = false; vodMetaOpen = false; vodInfoOpen = false; vodSpeedOpen = false; playerMenuOpen = false; vodFocus = -1; invalidate(); }
    void openPlayerMenu() { playerMenuOpen = true; playerMenuSel = 0; invalidate(); }
    void closePlayerMenu() { playerMenuOpen = false; invalidate(); }
    boolean playerMenuOpen() { return playerMenuOpen; }
    void movePlayerMenuSel(int d) { playerMenuSel = Math.max(0, Math.min(1, playerMenuSel + d)); invalidate(); }
    int playerMenuSel() { return playerMenuSel; }
    boolean vodControlsOpen() { return vodControlsOpen; }
    boolean vodSeekOpen() { return vodSeekOpen; }
    void openVodMeta() { vodMetaOpen = true; vodControlsOpen = false; vodSeekOpen = false; vodFocus = -1; invalidate(); }
    boolean vodMetaOpen() { return vodMetaOpen; }
    void closeVodMeta() { vodMetaOpen = false; invalidate(); }
    void toggleVodInfo() { vodInfoOpen = !vodInfoOpen; invalidate(); }
    boolean vodInfoOpen() { return vodInfoOpen; }
    int cycleAspect() { vodAspectMode = (vodAspectMode + 1) % ASPECT_NAMES.length; invalidate(); return vodAspectMode; }
    String aspectName() { return ASPECT_NAMES[vodAspectMode]; }
    int vodAspectMode() { return vodAspectMode; }
    int vodFocus() { return vodFocus; }
    void vodFocus(int f) { vodFocus = f; invalidate(); }
    /** 按钮行上移到进度条：记住来路。 */
    void vodFocusToProgress() { vodFocusReturn = vodFocus; vodFocus = 0; invalidate(); }
    /** 进度条下移：回到上移前的按钮（默认播放/暂停）。 */
    void vodFocusFromProgress() { vodFocus = Math.max(1, vodFocusReturn); invalidate(); }

    /** 倍速选择列表：按当前速度定位选中项。 */
    void openVodSpeedList(float cur) {
        vodSpeedOpen = true;
        vodSpeedSel = 2;
        for (int i = 0; i < SPEEDS.length; i++) if (Math.abs(SPEEDS[i] - cur) < 0.01f) vodSpeedSel = i;
        invalidate();
    }
    void closeVodSpeedList() { vodSpeedOpen = false; invalidate(); }
    boolean vodSpeedOpen() { return vodSpeedOpen; }
    void moveVodSpeedSel(int d) { vodSpeedSel = Math.max(0, Math.min(SPEEDS.length - 1, vodSpeedSel + d)); invalidate(); }
    float vodSpeedSelValue() { return SPEEDS[vodSpeedSel]; }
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

        // 右上：LIVE/VOD 角标 + 时钟。全屏覆盖页（meta/info/倍速）不画，由各页自己画大时钟，避免重叠
        boolean fullScreenOverlay = vodMode && (vodMetaOpen || vodInfoOpen) || playerMenuOpen;
        if (!fullScreenOverlay) {
            String clock = MainActivity.clockHM();
            String badge = replayMode ? "回看" : (vodMode ? "VOD" : "LIVE");
            float cx = W - Ui.dpf(28);
            float cy = Ui.dpf(34);
            c.drawText(clock, cx - tClock.measureText(clock), cy + Ui.dpf(4), tClock);
            float textW = tLive.measureText(badge);
            float dotW = vodMode ? 0 : Ui.dpf(7);   // LIVE 带圆点，VOD 不带
            float pad = Ui.dpf(9);
            float pw = pad + dotW + textW + pad;     // 左右等距，文字+圆点整体居中
            float px = cx - tClock.measureText(clock) - Ui.dpf(16) - pw;
            Ui.rr(c, px, cy - Ui.dpf(8.5f), px + pw, cy + Ui.dpf(8.5f), Ui.dpf(8.5f), pPill);
            float contentX = px + pad;
            if (!vodMode) { c.drawCircle(contentX + Ui.dpf(2.4f), cy, Ui.dpf(2.4f), pWhite); contentX += dotW; }
            Ui.textLeft(c, badge, contentX, cy, tLive);
        }

        // ---------- 底部信息（NuvioTV 三态：暂停页 / 快进层 / 控件层 / 纯播放）----------
        float x = Ui.dpf(28);
        float bottom = H - Ui.dpf(20);
        // 控件层按钮行在进度条下方，需把进度条整体上移留出空间
        float barY = (vodMode && (vodControlsOpen || vodSpeedOpen))
                ? bottom - Ui.dpf(72) : bottom - Ui.dpf(11) - Ui.dpf(16);
        float barW = W - Ui.dpf(56);

        // 公共诊断信息（取流失败/缓冲/诊断行）在下方统一处理，暂停页会盖住它
        EpgRepo.Program p = vodMode ? null : a.currentProgram();

        if (playerMenuOpen) {
            // ===== 直播播放页 menu 透明弹窗（直播频道 / 电视指南）=====
            drawLiveInfo(c, a, ch, p, W, H, x, barY, barW);
            drawPlayerMenu(c, W, H);
        } else if (vodMode && vodSpeedOpen) {
            // ===== 倍速选择列表（NuvioTV SpeedSelectionDialog）=====
            drawSpeedList(c, W, H);
        } else if (vodMode && vodInfoOpen) {
            // ===== 媒体信息占位页（NuvioTV StreamInfoOverlay）=====
            drawInfoPage(c, W, H);
        } else if (vodMode && vodMetaOpen) {
            // ===== 暂停超时 meta 信息页（NuvioTV PauseOverlay，占位）=====
            drawMetaInfoPage(c, W, H);
        } else if (vodMode && vodSeekOpen) {
            // ===== 快进覆盖层（大字时间在进度条上一行左对齐 + 进度条）=====
            long shown = vodPreviewMs >= 0 ? vodPreviewMs : vodPosMs;
            c.drawText(vodFmt(shown) + " / " + vodFmt(vodDurMs), x, barY - Ui.dpf(14), tSeekTime);
            drawProgress(c, x, barY, barW, shown, vodDurMs, false);
        } else if (vodMode && vodControlsOpen) {
            // ===== 态1：完整控件层（标题+剧集+年份+进度条+按钮行+频道标签）=====
            drawVodControls(c, a, ch, W, H, x, barY, barW);
        } else {
            // ===== 态0：纯播放 / 直播（保留原有信息标签）=====
            drawLiveInfo(c, a, ch, p, W, H, x, barY, barW);
        }

        // 公共诊断信息（暂停页或 menu 透明弹窗时不画，避免文字压在弹窗上）
        if (!(vodMode && vodPaused) && !playerMenuOpen) {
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
            String rec = LiveProxy.recoverNote();
            if (rec != null && rec.length() > 0 && !a.isBuffering()) {
                Ui.textCenter(c, Ui.cut(rec, tDiagErr, W - Ui.dpf(100)), W / 2f,
                        H / 2f + Ui.dpf(32), tDiagErr);
            }
        }

        // 测试版本标识（右下角，长测截图定位用）；VOD 控件层右下有时间数字，避免重叠不画
        if (!vodMode) {
            String ver = "V" + BuildInfo.TAG;
            c.drawText(ver, W - Ui.dpf(20) - tHint.measureText(ver), H - Ui.dpf(12), tHint);
        }
    }

    /** 进度条（轨道+填充+旋钮）。showTime=true 时在进度条下方左侧画时间。 */
    private void drawProgress(Canvas c, float x, float barY, float barW,
                              long pos, long dur, boolean showTime) {
        float frac = 0f;
        if (dur > 0) {
            frac = (float) pos / dur;
            if (frac < 0) frac = 0;
            if (frac > 1) frac = 1;
        }
        Ui.rr(c, x, barY, x + barW, barY + Ui.dpf(3), Ui.dpf(1.5f), pTrack);
        if (frac > 0) {
            Ui.rr(c, x, barY, x + barW * frac, barY + Ui.dpf(3), Ui.dpf(1.5f), pFill);
            c.drawCircle(x + barW * frac, barY + Ui.dpf(1.5f), Ui.dpf(4), pKnob);
        }
        if (showTime) {
            c.drawText(vodFmt(pos) + "  /  " + vodFmt(dur), x, barY - Ui.dpf(9), tTime);
        }
    }

    /** 时间右对齐（NuvioTV 快进层/控件层右下角）。 */
    private void drawTimeRight(Canvas c, float W, float barY, long pos, long dur, float y) {
        String s = vodFmt(pos) + " / " + vodFmt(dur);
        c.drawText(s, W - Ui.dpf(28) - tTime.measureText(s), y, tTime);
    }
    private void drawTimeRight(Canvas c, float W, float barY, long pos, long dur) {
        drawTimeRight(c, W, barY, pos, dur, barY + Ui.dpf(6));
    }

    /** 态1：完整控件层（标题+剧集+年份+进度条+按钮行+频道标签），左对齐（NuvioTV 布局）。 */
    private void drawVodControls(Canvas c, MainActivity a, Channels.Ch ch,
                                 float W, float H, float x, float barY, float barW) {
        // 与 LIVE 完全相同的结构：标题行 + 副标题行 + 频道名/chips；只是信息不同
        String title = vodTitle;
        String meta = (ch.cat != null && ch.cat.length() > 0) ? ch.cat : "影视";
        drawInfoRows(c, a, ch, title, meta, x, barY, barW);

        // 时间数字在进度条左上方、字体放大
        long shown = vodPreviewMs >= 0 ? vodPreviewMs : vodPosMs;
        c.drawText(vodFmt(shown) + " / " + vodFmt(vodDurMs), x, barY - Ui.dpf(14), tSeekTime);
        // 进度条（焦点时高亮变粗）+ 按钮行
        drawProgressFocusable(c, x, barY, barW, shown, vodDurMs, vodProgressFocused());
        float btnY = barY + Ui.dpf(42);
        drawVodBar(c, x, btnY, barW);
    }

    /** LIVE/VOD 共用的信息区（结构一致，信息不同）：标题 + 副标题 + 频道名 + chips。
     *  行间距 34dp，避免各行拥挤。返回频道名命中区所需的 chanBottom/chipX。 */
    private void drawInfoRows(Canvas c, MainActivity a, Channels.Ch ch,
                              String title, String subtitle, float x, float barY, float barW) {
        float rowGap = Ui.dpf(34);   // 行间距加大（原24太近）
        // 标题让开进度条上方的时间数字（时间在 barY-14），标题从 barY-42 起
        float titleBottom = barY - Ui.dpf(42);
        c.drawText(Ui.cut(title, tProg, barW), x, titleBottom, tProg);
        float subBottom = titleBottom - rowGap;
        c.drawText(Ui.cut(subtitle, tNext, barW), x, subBottom, tNext);

        // 频道名 + 内核/线路/清晰度 chips（LIVE/VOD 一致）
        float chanBottom = subBottom - rowGap;
        c.drawText(ch.name, x, chanBottom, tChan);
        chL = x - Ui.dpf(3); chT = chanBottom - Ui.dpf(20);
        chR = x + tChan.measureText(ch.name) + Ui.dpf(3); chB = chanBottom + Ui.dpf(5);
        float chipX = chR + Ui.dpf(10);
        float chipCy = chanBottom - Ui.dpf(4);
        String core = a.currentCoreLabel();
        chipX = chip(c, chipX, chipCy, core, pChip) + Ui.dpf(6);
        String line = (PlayInfo.line != null && PlayInfo.line.length() > 0) ? PlayInfo.line : "线路";
        lineL = chipX; lineT = chipCy - Ui.dpf(8);
        chipX = chip(c, chipX, chipCy, line, pChip) + Ui.dpf(6);
        lineR = chipX - Ui.dpf(6); lineB = chipCy + Ui.dpf(8);
        String qual = (PlayInfo.quality != null && PlayInfo.quality.length() > 0)
                ? PlayInfo.quality : a.qualityLabel();
        qL = chipX; qT = chipCy - Ui.dpf(8);
        chipX = chip(c, chipX, chipCy, qual, pChipHi) + Ui.dpf(6);
        qR = chipX - Ui.dpf(6); qB = chipCy + Ui.dpf(8);
    }

    /** 进度条：焦点时更粗更亮（NuvioTV 焦点态）。 */
    private void drawProgressFocusable(Canvas c, float x, float barY, float barW,
                                       long pos, long dur, boolean focused) {
        float frac = dur > 0 ? Math.max(0f, Math.min(1f, (float) pos / dur)) : 0f;
        float h = focused ? Ui.dpf(5) : Ui.dpf(3);
        Ui.rr(c, x, barY, x + barW, barY + h, Ui.dpf(1.5f), focused ? pChipHi : pTrack);
        if (frac > 0) {
            Ui.rr(c, x, barY, x + barW * frac, barY + h, Ui.dpf(1.5f), pFill);
            c.drawCircle(x + barW * frac, barY + h / 2, Ui.dpf(focused ? 6 : 4), pKnob);
        }
    }

    /** 态0：纯播放/直播——保留原频道名+线路/清晰度标签，VOD 纯播放再补一条进度条。 */
    private void drawLiveInfo(Canvas c, MainActivity a, Channels.Ch ch, EpgRepo.Program p,
                              float W, float H, float x, float barY, float barW) {
        float frac = 0f;
        String t1 = "--:--", t2 = "--:--";
        if (vodMode) {
            // VOD 纯播放：精简进度条（不显示，保持纯画面；进度在快进层/控件层看）
            frac = 0f;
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
        if (!vodMode) c.drawText(t1 + "  /  " + t2, x, barY - Ui.dpf(9), tTime);

        // 与 VOD 完全相同的结构（标题 + 副标题 + 频道名 + chips）
        String title = p == null ? (a.isBuffering() ? "正在连接…" : ch.name) : p.title;
        String subtitle = a.nextLine(ch.key);
        drawInfoRows(c, a, ch, title, subtitle, x, barY, barW);
        // 缓冲提示由 onDraw 公共区"正在连接"文字承担，此处不再重复画 chip
    }

    /** 态3：暂停信息页（NuvioTV PauseOverlay 适配版：频道名+分组+内核+时钟）。 */
    /** 态3：暂停超时 meta 信息页——对齐 NuvioTV PauseOverlay（占位数据测试）。 */
    private void drawMetaInfoPage(Canvas c, float W, float H) {
        c.drawRect(0, 0, W, H, pPauseShade);
        MainActivity a = (MainActivity) getContext();
        Channels.Ch ch = a.playingChannel();
        float x = Ui.dpf(48);

        // 右上角大时钟（NuvioTV PauseOverlayClock）
        String clock = MainActivity.clockHM();
        c.drawText(clock, W - Ui.dpf(28) - tPauseClock.measureText(clock), Ui.dpf(60), tPauseClock);

        // 底部对齐的信息块（Arrangement.Bottom）
        float y = H - Ui.dpf(90);
        // 演员行（占位 chips）
        String[] cast = {"演员占位 A", "演员占位 B", "演员占位 C", "演员占位 D"};
        c.drawText("演员", x, y - Ui.dpf(56), tNext);
        float cx = x;
        for (String name : cast) {
            float w = tChip.measureText(name) + Ui.dpf(20);
            Ui.rr(c, cx, y - Ui.dpf(44), cx + w, y - Ui.dpf(18), Ui.dpf(13), pChip);
            Ui.textCenter(c, name, cx + w / 2, y - Ui.dpf(26), tChip);
            cx += w + Ui.dpf(10);
        }
        // 简介（占位）
        c.drawText("简介占位：暂无影片元数据，后续接入。", x, y - Ui.dpf(70), tNext);
        // 年份 + 分组
        String meta = (ch != null && ch.cat != null && ch.cat.length() > 0) ? ch.cat : "影视";
        c.drawText(meta + "  ·  年份占位", x, y - Ui.dpf(100), tNext);
        // 标题（大）
        String title = vodTitle == null || vodTitle.length() == 0 ? "" : vodTitle;
        if (title.length() > 0) {
            c.drawText(Ui.cut(title, tPauseTitle, W - Ui.dpf(96)), x, y - Ui.dpf(136), tPauseTitle);
        }
        // "您正在观看"
        c.drawText("您正在观看", x, y - Ui.dpf(166), tHint);
        // 恢复提示
        c.drawText("确定键继续播放", x, y + Ui.dpf(6), tHint);
    }

    /** 倍速选择列表（NuvioTV SpeedSelectionDialog 风格：居中卡片+竖列，选中橙色）。 */
    /** 直播播放页 menu 透明弹窗：两个选项「直播频道」「电视指南」，图标+文字，选中橙色。 */
    private void drawPlayerMenu(Canvas c, float W, float H) {
        c.drawRect(0, 0, W, H, Ui.fill(0x66000000));   // 半透明遮罩，画面仍可见
        float cardW = Ui.dpf(240), rowH = Ui.dpf(56);
        float cardH = rowH * 2 + Ui.dpf(12);
        float left = W / 2f - cardW / 2;
        float top = H / 2f - cardH / 2;
        Ui.rr(c, left, top, left + cardW, top + cardH, Ui.dpf(14), Ui.fill(0xE618181A));
        String[] labels = {"直播频道", "电视指南"};
        int[] icons = {Icons.LIVE, Icons.GUIDE};
        for (int i = 0; i < 2; i++) {
            float ry = top + Ui.dpf(6) + i * rowH;
            boolean sel = i == playerMenuSel;
            if (sel) Ui.rr(c, left + Ui.dpf(6), ry, left + cardW - Ui.dpf(6), ry + rowH - Ui.dpf(4), Ui.dpf(10), pVodFocus);
            Icons.draw(c, icons[i], left + Ui.dpf(32), ry + (rowH - Ui.dpf(4)) / 2,
                    Ui.dpf(16), 0xFFFFFFFF, 1.8f);
            c.drawText(labels[i], left + Ui.dpf(58), ry + rowH / 2 + Ui.dpf(4), sel ? tNext : tChip);
        }
    }

    /** 倍速小弹出：位于倍速按钮上方，三行（上一个/当前/下一个），选中橙色圆角。 */
    private void drawSpeedList(Canvas c, float W, float H) {
        // 先画完整控件层作为背景（不画全屏遮罩）
        MainActivity a = (MainActivity) getContext();
        Channels.Ch ch = a.playingChannel();
        float x = Ui.dpf(28);
        float bottom = H - Ui.dpf(20);
        float barY = bottom - Ui.dpf(72);
        float barW = W - Ui.dpf(56);
        drawVodControls(c, a, ch, W, H, x, barY, barW);

        // 小弹出定位在倍速按钮上方
        float cardW = Ui.dpf(96);
        float rowH = Ui.dpf(32);
        float cardH = rowH * 3 + Ui.dpf(8);
        float left = Math.max(Ui.dpf(12), Math.min(W - cardW - Ui.dpf(12), vodSpeedBtnX - cardW / 2 + Ui.dpf(18)));
        float top = vodSpeedBtnY - cardH - Ui.dpf(14);
        Ui.rr(c, left, top, left + cardW, top + cardH, Ui.dpf(10), Ui.fill(0xF01C1C1E));
        for (int row = 0; row < 3; row++) {
            int idx = vodSpeedSel - 1 + row;   // 上一/当前/下一
            float ry = top + Ui.dpf(4) + row * rowH;
            boolean sel = row == 1;            // 中间行=当前选中
            if (sel) Ui.rr(c, left + Ui.dpf(4), ry, left + cardW - Ui.dpf(4), ry + rowH - Ui.dpf(2), Ui.dpf(8), pVodFocus);
            if (idx >= 0 && idx < SPEEDS.length) {
                String label = SPEEDS[idx] == 1f ? "1.0x" : SPEEDS[idx] + "x";
                c.drawText(label, left + cardW / 2 - tChip.measureText(label) / 2,
                        ry + rowH / 2 + Ui.dpf(4), sel ? tNext : tChip);
            }
        }
    }

    /** 媒体信息占位页（对齐 NuvioTV StreamInfoOverlay / 截图 nt4）。 */
    /** 媒体信息页（对齐 NuvioTV StreamInfoOverlay / 截图 nt4：分组标签 + 值层级）。 */
    private void drawInfoPage(Canvas c, float W, float H) {
        c.drawRect(0, 0, W, H, pPauseShade);
        String clk = MainActivity.clockHM();
        c.drawText(clk, W - Ui.dpf(28) - tPauseClock.measureText(clk), Ui.dpf(60), tPauseClock);
        MainActivity a = (MainActivity) getContext();
        float x = Ui.dpf(48);
        float y = Ui.dpf(100);

        // 来源：小标签 + 图标 + 来源名 + 说明
        c.drawText("来源", x, y, tHint); y += Ui.dpf(24);
        float iconS = Ui.dpf(38);
        vodIcons.draw(c, R.drawable.ic_player_source, x, y, x + iconS, y + iconS, 0xFFFFFFFF, 255);
        c.drawText("频道播放列表", x + iconS + Ui.dpf(14), y + Ui.dpf(24), tChan);
        c.drawText(vodTitle, x + iconS + Ui.dpf(14), y + Ui.dpf(40), tNext);
        y += iconS + Ui.dpf(24);

        // 播放引擎
        c.drawText("播放引擎", x, y, tHint); y += Ui.dpf(24);
        c.drawText(a.currentCoreLabel(), x, y + Ui.dpf(4), tChan); y += Ui.dpf(30);

        // 文件
        c.drawText("文件", x, y, tHint); y += Ui.dpf(24);
        c.drawText("文件名", x, y, tNext); y += Ui.dpf(20);
        c.drawText("占位测试.m3u8", x, y + Ui.dpf(4), tChan); y += Ui.dpf(30);

        // 视频：编解码器 / 分辨率 两列
        c.drawText("视频", x, y, tHint); y += Ui.dpf(24);
        c.drawText("编解码器", x, y, tNext);
        c.drawText("分辨率", x + Ui.dpf(130), y, tNext); y += Ui.dpf(20);
        c.drawText("AVC（占位）", x, y + Ui.dpf(4), tChan);
        String res = "1920 x 1080 (1080p)";
        c.drawText(res, x + Ui.dpf(130), y + Ui.dpf(4), tChan); y += Ui.dpf(30);

        // 音频：4 列
        c.drawText("音频", x, y, tHint); y += Ui.dpf(24);
        c.drawText("编解码器", x, y, tNext);
        c.drawText("声道", x + Ui.dpf(130), y, tNext);
        c.drawText("采样率", x + Ui.dpf(260), y, tNext);
        c.drawText("语言", x + Ui.dpf(390), y, tNext); y += Ui.dpf(20);
        c.drawText("AAC", x, y + Ui.dpf(4), tChan);
        c.drawText("Stereo", x + Ui.dpf(130), y + Ui.dpf(4), tChan);
        c.drawText("44 kHz", x + Ui.dpf(260), y + Ui.dpf(4), tChan);
        c.drawText("Unknown", x + Ui.dpf(390), y + Ui.dpf(4), tChan); y += Ui.dpf(30);

        // 字幕
        c.drawText("字幕", x, y, tHint); y += Ui.dpf(24);
        c.drawText("名称", x, y, tNext);
        c.drawText("来源", x + Ui.dpf(130), y, tNext); y += Ui.dpf(20);
        c.drawText("字幕 1", x, y + Ui.dpf(4), tChan);
        c.drawText("内嵌", x + Ui.dpf(130), y + Ui.dpf(4), tChan);

        c.drawText("返回键关闭", x, H - Ui.dpf(30), tHint);
    }

    /** 进度条下方图标行：NuvioTV 左对齐紧凑排列，播放按钮大圆钮，其余小图标。 */
    private void drawVodBar(Canvas c, float x, float y, float maxW) {
        VodItem[] items = vodBarItems();
        // 焦点 0=进度条，按钮项焦点 = i+1； vodFocus 最大 = items.length
        if (vodFocus > items.length) vodFocus = items.length;
        float cx = x;
        float gap = Ui.dpf(10);
        for (int i = 0; i < items.length; i++) {
            if (items[i].id == 3) { vodSpeedBtnX = cx; vodSpeedBtnY = y; }  // 记录倍速按钮位置
            float w = drawVodItem(c, items[i], i + 1, cx, y);  // 传入焦点索引 i+1
            cx += w + gap;
            if (cx > x + maxW) break;
        }
        vodHitCount = items.length + 1;   // 命中数组按焦点索引 1..N 存，0 号留空
    }

    /** 项宽度：NuvioTV 风格固定 36dp（无文字）。 */
    private float vodItemWidth(VodItem it, int idx) {
        return Ui.dpf(36);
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

    /** 绘制单个图标项（NuvioTV 风格：无文字，固定尺寸白色图标）。返回宽度。 */
    private float drawVodItem(Canvas c, VodItem it, int idx, float cx, float cy) {
        boolean focused = idx == vodFocus;
        // 播放/暂停图标随状态切换（暂停态显示 play，播放态显示 pause）
        int icon = it.id == 0 ? (vodPaused ? R.drawable.ic_player_play : R.drawable.ic_player_pause) : it.iconRes;

        // NuvioTV 风格：按钮框固定 36dp，图标 24dp 居中；无文字标签
        float w = Ui.dpf(36);
        float h = Ui.dpf(36);
        vodHitL[idx] = cx; vodHitT[idx] = cy - h / 2;
        vodHitR[idx] = cx + w; vodHitB[idx] = cy + h / 2;
        vodHitId[idx] = it.id;
        if (focused) {
            // 焦点态：主题橙圆形背景（与首页按钮一致）+ 白色图标
            c.drawCircle(cx + w / 2, cy, w / 2, pVodFocus);
        }
        float is = Ui.dpf(24);
        if (it.id == 7) {
            // 更多：收起时 >（展开），展开时 <（收缩）——用两条线画箭头
            float ax = cx + w / 2, ay = cy;
            float len = Ui.dpf(7), half = Ui.dpf(6);
            float dir = vodMoreOpen ? -1 : 1;   // 展开后显示 < 表示可收缩
            c.drawLine(ax - dir * len / 2, ay - half, ax + dir * len / 2, ay, pArrow);
            c.drawLine(ax + dir * len / 2, ay, ax - dir * len / 2, ay + half, pArrow);
        } else {
            vodIcons.draw(c, icon, cx + (w - is) / 2, cy - is / 2,
                    cx + (w + is) / 2, cy + is / 2, 0xFFFFFFFF, 255);
        }
        return w;
    }

    /** 焦点项总数 = 进度条(1) + 按钮行项数。 */
    int vodItemCount() { return 1 + vodBarItems().length; }

    /** 当前焦点项 id：0=进度条，其余为按钮项 id。 */
    int vodFocusId() {
        if (vodFocus == 0) return VOD_FOCUS_PROGRESS;
        VodItem[] items = vodBarItems();
        int idx = vodFocus - 1;
        if (idx < 0 || idx >= items.length) return -1;
        return items[idx].id;
    }

    /** 进度条是否处于焦点（focus==0）。 */
    boolean vodProgressFocused() { return vodFocus == 0; }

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
            int hit = vodHitTest(x, y);
            if (hit >= 0) cb.onVodChip(hit);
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
