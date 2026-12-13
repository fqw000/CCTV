package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.KeyEvent;

/**
 * 首页（UHF 式枢纽）：全屏直播画面作背景 + 大标题 + 4 个图标按钮。
 *
 * 4 按钮：进入直播 / 直播频道 / 电视指南 / 设置。
 * 默认只显示图标；焦点落到某个图标时才显示对应文字（居中），其余不显示文字——
 * 与 UHF 主界面的图标聚焦行为一致。首页是所有返回的兜底页，再按返回二次确认退出。
 */
final class HomeScreen extends Screen {

    private static final int N = 4;
    // 图标与文案：与 UHF 设计语言一致
    private static final int[] ICONS = {Icons.PLAY, Icons.LIVE, Icons.GUIDE, Icons.SLIDERS};
    private static final String[] LABELS = {"进入直播", "直播频道", "电视指南", "设置"};
    // 目标页：0=播放器 1=频道 2=指南 3=设置
    private static final int[] TARGET = {0, MainActivity.S_CH, MainActivity.S_GUIDE, MainActivity.S_SET};

    private int focus = 0;
    private Shader leftScrim, bottomScrim;

    private final Paint pLeft = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pBottom = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Paint tTitle = Ui.text(46f, Ui.TEXT, true);
    private final Paint tMeta = Ui.text(14f, 0xFFD6D6DA, false);
    private final Paint tMeta2 = Ui.text(14f, Ui.TEXT3, false);
    private final Paint tDesc = Ui.text(12.5f, 0xFF9E9EA3, false);
    private final Paint tLabel = Ui.text(12f, Ui.TEXT, true);
    private final Paint tPill = Ui.text(10.5f, Ui.TEXT, true);
    private final Paint tHint = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tErr = Ui.text(10.5f, 0xFFFF8A70, false);

    private final Paint pPill = Ui.fill(Ui.ACCENT);
    private final Paint pWhite = Ui.fill(0xFFFFFFFF);
    private final Paint pCircleOff = Ui.fill(0x2AFFFFFF);
    private final Paint pCircleStroke = Ui.stroke(0x38FFFFFF, Ui.dpf(1f));
    private final Paint pRing = Ui.stroke(0xFFFFFFFF, Ui.dpf(2f));
    private final Paint pAccent = Ui.fill(Ui.ACCENT);

    HomeScreen(MainActivity a) { super(a); }

    void resetFocus() { focus = 0; invalidate(); }

    /** 从其它页返回首页时，默认聚焦「直播频道」，方便继续浏览。 */
    void focusChannels() { focus = 1; invalidate(); }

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

        // ---------- 4 图标按钮（底部居中偏左，横向排布） ----------
        float r = Ui.dpf(30);                 // 圆半径
        float gap = Ui.dpf(30);               // 圆心间距
        float cy = H - Ui.dpf(96);            // 圆心 Y
        float totalW = (N - 1) * (r * 2 + gap);
        float cx0 = x0;                       // 第一个圆心 X
        boolean hasFocus = hasFocus();
        for (int i = 0; i < N; i++) {
            float cx = cx0 + i * (r * 2 + gap) + r;
            boolean on = hasFocus && focus == i;
            if (on) {
                c.drawCircle(cx, cy, r + Ui.dpf(4), pRing);
                c.drawCircle(cx, cy, r, pWhite);
            } else {
                c.drawCircle(cx, cy, r, pCircleOff);
                c.drawCircle(cx, cy, r, pCircleStroke);
            }
            int iconColor = on ? 0xFF0A0A0B : Ui.TEXT;
            Icons.draw(c, ICONS[i], cx, cy, Ui.dpf(26), iconColor, 1.9f);
            // 仅聚焦项显示文字，居中对齐
            if (on) {
                Ui.textCenter(c, LABELS[i], cx, cy + r + Ui.dpf(18), tLabel);
            }
        }
        // 聚焦按钮下方橙色指示点
        if (hasFocus) {
            float fx = cx0 + focus * (r * 2 + gap) + r;
            c.drawCircle(fx, cy + r + Ui.dpf(31), Ui.dpf(2.2f), pAccent);
        }

        // ---------- 节目信息（按钮上方） ----------
        float yInfoBottom = cy - r - Ui.dpf(26);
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
                : (EpgRepo.isLoading(ch.key) ? "正在获取节目单…" : "精彩节目");
        c.drawText(s2, mx, metaBottom - mfm.descent, tMeta);
        mx += tMeta.measureText(s2);
        if (timeRange != null) {
            c.drawText("   " + timeRange, mx, metaBottom - mfm.descent, tMeta2);
        }

        Paint.FontMetrics tfm = tTitle.getFontMetrics();
        float titleBottom = metaBottom - lineH - Ui.dpf(10) - (mfm.descent - mfm.ascent) - Ui.dpf(16);
        c.drawText(ch.name, x0, titleBottom - tfm.descent, tTitle);

        // LIVE 胶囊
        float pillH = Ui.dpf(17);
        String pillText = "直播中";
        float pillW = Ui.dpf(12) + Ui.dpf(6) + tPill.measureText(pillText) + Ui.dpf(11);
        float pillY = titleBottom - (tfm.descent - tfm.ascent) - Ui.dpf(14) - pillH;
        Ui.rr(c, x0, pillY, x0 + pillW, pillY + pillH, pillH / 2f, pPill);
        c.drawCircle(x0 + Ui.dpf(11), pillY + pillH / 2f, Ui.dpf(2.6f), pWhite);
        Ui.textLeft(c, pillText, x0 + Ui.dpf(18), pillY + pillH / 2f, tPill);

        // 左下：播放诊断（黑屏时告知原因）
        String dl = Diag.line();
        if (dl != null && dl.length() > 0) {
            boolean bad = Diag.err != null && Diag.err.length() > 0;
            c.drawText(Ui.cut(dl, tErr, W - x0 - Ui.dpf(20)), x0, H - Ui.dpf(12), bad ? tErr : tHint);
        }

        String hint = "左右 选择 · 确定 进入 · 返回 退出";
        c.drawText(hint, W - Ui.dpf(26) - tHint.measureText(hint), H - Ui.dpf(26), tHint);
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                focus = (focus - 1 + N) % N; invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                focus = (focus + 1) % N; invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                invalidate(); return true;   // 首页无上下导航，吞掉避免丢焦
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                int t = TARGET[focus];
                if (t == 0) act.enterPlayer();
                else act.showScreen(t);
                return true;
            default:
                return false;
        }
    }
}
