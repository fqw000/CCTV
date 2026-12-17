package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.KeyEvent;

/**
 * 首页（UHF 式枢纽）：全屏直播画面作背景 + 5 个图标按钮。
 *
 * V10.27：图标缩小；聚焦态文字改主题橙；无历史时焦点在最左「进入直播」，
 * 有历史时原路恢复到离开时的按钮；上下键直接换台。
 * V10.43：新增「搜索」按钮，位于「进入直播」左侧；默认焦点仍是「进入直播」。
 */
final class HomeScreen extends Screen {

    private static final int N_LIVE = 5;   // 点播关闭：纯直播首页
    private static final int N_VOD = 6;    // 点播开启：多一个「点播」入口（索引4）
    private static final int FOCUS_PLAY = 1;
    // VOD-GATE：点播入口仅开关开启时存在；关闭时索引4直接是「设置」，回到纯直播 5 按钮。
    private static final int[] ICONS_ON = {Icons.SEARCH, Icons.PLAY, Icons.LIVE, Icons.GUIDE, Icons.MOVIE, Icons.SLIDERS};
    private static final String[] LABELS_ON = {"搜索", "进入直播", "直播频道", "电视指南", "点播", "设置"};
    private static final int[] ICONS_OFF = {Icons.SEARCH, Icons.PLAY, Icons.LIVE, Icons.GUIDE, Icons.SLIDERS};
    private static final String[] LABELS_OFF = {"搜索", "进入直播", "直播频道", "电视指南", "设置"};
    private static final int[] TARGET_ON = {-1, -1, MainActivity.S_CH, MainActivity.S_GUIDE,
            MainActivity.S_VOD, MainActivity.S_SET};
    private static final int[] TARGET_OFF = {-1, -1, MainActivity.S_CH, MainActivity.S_GUIDE, MainActivity.S_SET};

    private boolean vodOn() { return act.vodEnabled(); }
    private int n() { return vodOn() ? N_VOD : N_LIVE; }
    private int[] icons() { return vodOn() ? ICONS_ON : ICONS_OFF; }
    private String[] labels() { return vodOn() ? LABELS_ON : LABELS_OFF; }
    private int[] target() { return vodOn() ? TARGET_ON : TARGET_OFF; }

    private int focus = FOCUS_PLAY;
    private Shader leftScrim, bottomScrim;

    private final Paint pLeft = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pBottom = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Paint tTitle = Ui.text(46f, Ui.TEXT, true);
    private final Paint tMeta = Ui.text(14f, 0xFFD6D6DA, false);
    private final Paint tMeta2 = Ui.text(14f, Ui.TEXT3, false);
    private final Paint tDesc = Ui.text(12.5f, 0xFF9E9EA3, false);
    private final Paint tLabel = Ui.text(12f, Ui.ACCENT, true);
    private final Paint tPill = Ui.text(10.5f, Ui.TEXT, true);
    private final Paint tHint = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tErr = Ui.text(10.5f, 0xFFFF8A70, false);

    private final Paint pPill = Ui.fill(Ui.ACCENT);
    private final Paint pWhite = Ui.fill(0xFFFFFFFF);
    private final Paint pCircleOff = Ui.fill(0x22FFFFFF);
    private final Paint pCircleStroke = Ui.stroke(0x30FFFFFF, Ui.dpf(1f));
    private final Paint pRing = Ui.stroke(0xFFFFFFFF, Ui.dpf(1.6f));
    private final Paint pAccent = Ui.fill(Ui.ACCENT);

    HomeScreen(MainActivity a) { super(a); }

    void resetFocus() { focus = FOCUS_PLAY; invalidate(); }

    /** 从其它页返回时恢复离开首页时的焦点。 */
    void onEnter(int saved) {
        focus = Math.max(0, Math.min(saved, n() - 1));
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        leftScrim = new LinearGradient(0, 0, w * 0.72f, 0,
                new int[]{0xF2000000, 0xC8000000, 0x40000000, 0x00000000},
                new float[]{0f, 0.38f, 0.72f, 1f}, Shader.TileMode.CLAMP);
        bottomScrim = new LinearGradient(0, h, 0, h * 0.52f,
                new int[]{0xF5000000, 0x90000000, 0x00000000},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        float x0 = Ui.contentX();

        pLeft.setShader(leftScrim);
        c.drawRect(0, 0, W, H, pLeft);
        pBottom.setShader(bottomScrim);
        c.drawRect(0, 0, W, H, pBottom);

        Channels.Ch ch = act.playingChannel();
        String nowTitle = act.nowTitle(ch.key);
        String timeRange = act.nowRange(ch.key);

        // ---------- 5 图标按钮 ----------
        // V10.44：新增搜索后按钮变多，整体缩小圆底、图标与间距，保持轻盈
        float r = Ui.dpf(17.5f);
        float gap = Ui.dpf(22);
        float cy = H - Ui.dpf(78);
        float cx0 = x0;
        boolean hasFocus = hasFocus();
        for (int i = 0; i < n(); i++) {
            float cx = cx0 + i * (r * 2 + gap) + r;
            boolean on = hasFocus && focus == i;
            if (on) {
                c.drawCircle(cx, cy, r + Ui.dpf(2.5f), pRing);
                c.drawCircle(cx, cy, r, pWhite);
            } else {
                c.drawCircle(cx, cy, r, pCircleOff);
                c.drawCircle(cx, cy, r, pCircleStroke);
            }
            int iconColor = on ? 0xFF0A0A0B : Ui.TEXT;
            Icons.draw(c, icons()[i], cx, cy, Ui.dpf(16), iconColor, 1.6f);
            if (on) Ui.textCenter(c, labels()[i], cx, cy + r + Ui.dpf(14), tLabel);
        }
        if (hasFocus) {
            float fx = cx0 + focus * (r * 2 + gap) + r;
            c.drawCircle(fx, cy + r + Ui.dpf(24), Ui.dpf(2), pAccent);
        }

        // ---------- 节目信息 ----------
        float yInfoBottom = cy - r - Ui.dpf(22);
        String nxt = act.nextLine(ch.key);
        float descBottom = yInfoBottom;
        Ui.drawTextBottom(c, Ui.cut(nxt, tDesc, Ui.dpf(420)), x0, descBottom, tDesc);
        float lineH = Ui.lineHeight(tDesc);

        float metaBottom = descBottom - lineH - Ui.dpf(8);
        Paint.FontMetrics mfm = tMeta.getFontMetrics();
        float mx = x0;
        String s1 = "现在播出 · ";
        c.drawText(s1, mx, metaBottom - mfm.descent, tMeta2);
        mx += tMeta2.measureText(s1);
        String s2 = nowTitle != null ? nowTitle
                : (EpgRepo.isLoading(ch.key) ? "正在获取节目单…" : "缺少有效电视指南");
        c.drawText(Ui.cut(s2, tMeta, Ui.dpf(700)), mx, metaBottom - mfm.descent, tMeta);
        mx += tMeta.measureText(Ui.cut(s2, tMeta, Ui.dpf(700)));
        if (timeRange != null) c.drawText("   " + timeRange, mx, metaBottom - mfm.descent, tMeta2);

        Paint.FontMetrics tfm = tTitle.getFontMetrics();
        float titleBottom = metaBottom - lineH - Ui.dpf(10) - (mfm.descent - mfm.ascent) - Ui.dpf(16);
        c.drawText(ch.name, x0, titleBottom - tfm.descent, tTitle);

        float pillH = Ui.dpf(17);
        String pillText = "直播中";
        float pillW = Ui.dpf(12) + Ui.dpf(6) + tPill.measureText(pillText) + Ui.dpf(11);
        float pillY = titleBottom - (tfm.descent - tfm.ascent) - Ui.dpf(14) - pillH;
        Ui.rr(c, x0, pillY, x0 + pillW, pillY + pillH, pillH / 2f, pPill);
        c.drawCircle(x0 + Ui.dpf(11), pillY + pillH / 2f, Ui.dpf(2.6f), pWhite);
        Ui.textLeft(c, pillText, x0 + Ui.dpf(18), pillY + pillH / 2f, tPill);

        // 左下：诊断（调试关闭时 Diag.line() 返回空）
        String dl = Diag.line();
        if (dl != null && dl.length() > 0) {
            boolean bad = Diag.err != null && Diag.err.length() > 0;
            c.drawText(Ui.cut(dl, tErr, W - x0 - Ui.dpf(20)), x0, H - Ui.dpf(12), bad ? tErr : tHint);
        }

        // 启动后 1 分钟内在右下角显示版本行（V10.28：字符串去掉斜杠）
        if (act.versionLineVisible()) {
            String v = "V" + appVersion() + " @wangqifei.eu.org";
            c.drawText(v, W - Ui.dpf(26) - tHint.measureText(v), H - Ui.dpf(26), tHint);
        }
    }

    private String appVersion() {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
        } catch (Exception e) { return "unknown"; }
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                focus = (focus - 1 + n()) % n(); act.rememberHomeFocus(focus); invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                focus = (focus + 1) % n(); act.rememberHomeFocus(focus); invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                act.zapPublic(-1); invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                act.zapPublic(1); invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                act.rememberHomeFocus(focus);
                if (focus == 0) { act.showChannelSearch(); return true; }
                int t = target()[focus];
                if (t == -1) act.enterPlayer();
                else if (t == MainActivity.S_VOD) act.enterVod();
                else act.showScreen(t);
                return true;
            default:
                return false;
        }
    }
}
