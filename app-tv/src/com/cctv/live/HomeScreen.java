package com.cctv.live;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.KeyEvent;

/** 首页：全屏直播画面作背景 + UHF 式大标题与操作按钮。 */
final class HomeScreen extends Screen {

    private int focus = 0;                 // 0=进入直播 1=电视指南
    private Shader leftScrim, bottomScrim;

    private final Paint pLeft = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pBottom = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Paint tTitle = Ui.text(50f, Ui.TEXT, true);
    private final Paint tMeta = Ui.text(14f, 0xFFD6D6DA, false);
    private final Paint tMeta2 = Ui.text(14f, Ui.TEXT3, false);
    private final Paint tDesc = Ui.text(12.5f, 0xFF9E9EA3, false);
    private final Paint tBtn = Ui.text(13f, 0xFF0A0A0B, true);
    private final Paint tBtn2 = Ui.text(13f, Ui.TEXT, true);
    private final Paint tPill = Ui.text(10.5f, Ui.TEXT, true);
    private final Paint tHint = Ui.text(10.5f, Ui.TEXT3, false);
    private final Paint tErr = Ui.text(10.5f, 0xFFFF8A70, false);

    private final Paint pPill = Ui.fill(Ui.ACCENT);
    private final Paint pWhite = Ui.fill(0xFFFFFFFF);
    private final Paint pGlass = Ui.fill(0x24FFFFFF);
    private final Paint pGlassStroke = Ui.stroke(0x33FFFFFF, Ui.dpf(0.8f));
    private final Paint pRing = Ui.stroke(0xFFFFFFFF, Ui.dpf(2f));

    HomeScreen(MainActivity a) {
        super(a);
    }

    void resetFocus() { focus = 0; invalidate(); }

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
        float x0 = Ui.dpf(170);

        pLeft.setShader(leftScrim);
        c.drawRect(0, 0, W, H, pLeft);
        pBottom.setShader(bottomScrim);
        c.drawRect(0, 0, W, H, pBottom);

        Channels.Ch ch = act.playingChannel();
        String nowTitle = act.nowTitle(ch.key);
        String timeRange = act.nowRange(ch.key);

        float yBtnTop = H - Ui.dpf(70);
        float btnH = Ui.dpf(32);

        // 描述（接下来播什么）
        String nxt = act.nextLine(ch.key);
        float descBottom = yBtnTop - Ui.dpf(20);
        Paint.FontMetrics dfm = tDesc.getFontMetrics();
        float lineH = dfm.descent - dfm.ascent;
        Ui.drawTextBottom(c, Ui.cut(nxt, tDesc, Ui.dpf(360)), x0, descBottom, tDesc);
        float descTop = descBottom - lineH;

        // 元信息：现在播出 · 节目  |  19:00-19:30
        float metaBottom = descTop - Ui.dpf(8);
        Paint.FontMetrics mfm = tMeta.getFontMetrics();
        float metaTop = metaBottom - (mfm.descent - mfm.ascent);
        float mx = x0;
        String s1 = "现在播出 · ";
        c.drawText(s1, mx, metaBottom - mfm.descent, tMeta2);
        mx += tMeta2.measureText(s1);
        String s2 = nowTitle != null ? nowTitle
                : (EpgRepo.isLoading(ch.key) ? "正在获取节目单…" : "精彩节目");
        c.drawText(s2, mx, metaBottom - mfm.descent, tMeta);
        mx += tMeta.measureText(s2);
        if (timeRange != null) {
            String s3 = "   " + timeRange;
            c.drawText(s3, mx, metaBottom - mfm.descent, tMeta2);
        }

        // 大标题
        Paint.FontMetrics tfm = tTitle.getFontMetrics();
        float titleBottom = metaTop - Ui.dpf(18);
        float titleTop = titleBottom - (tfm.descent - tfm.ascent);
        c.drawText(ch.name, x0, titleBottom - tfm.descent, tTitle);

        // LIVE 胶囊
        float pillH = Ui.dpf(17), pillY = titleTop - Ui.dpf(16) - pillH;
        String pillText = "直播中";
        float pillW = Ui.dpf(12) + Ui.dpf(6) + tPill.measureText(pillText) + Ui.dpf(11);
        Ui.rr(c, x0, pillY, x0 + pillW, pillY + pillH, pillH / 2f, pPill);
        c.drawCircle(x0 + Ui.dpf(11), pillY + pillH / 2f, Ui.dpf(2.6f), pWhite);
        Ui.textLeft(c, pillText, x0 + Ui.dpf(18), pillY + pillH / 2f, tPill);

        // 按钮
        drawButton(c, 0, x0, yBtnTop, btnH, "进入直播", true);
        float w1 = btnWidth(tBtn, "进入直播");
        drawButton(c, 1, x0 + w1 + Ui.dpf(9), yBtnTop, btnH, "电视指南", false);

        // 左下：播放链路出错时把原因留在首页上（黑屏时用户按返回就能看到）
        String dl = Diag.line();
        if (dl != null && dl.length() > 0) {
            boolean bad = Diag.err != null && Diag.err.length() > 0;
            c.drawText(Ui.cut(dl, tErr, W - Ui.dpf(400)), Ui.dpf(170), H - Ui.dpf(12),
                    bad ? tErr : tHint);
        }

        // 右下提示
        String hint = "上下键 选择 · 确定 播放 · 返回 退出";
        float hw = tHint.measureText(hint);
        c.drawText(hint, W - Ui.dpf(26) - hw, H - Ui.dpf(26), tHint);
    }

    private float btnWidth(Paint p, String label) {
        return Ui.dpf(18) + Ui.dpf(13) + Ui.dpf(7) + p.measureText(label) + Ui.dpf(18);
    }

    private void drawButton(Canvas c, int idx, float x, float y, float h, String label, boolean primary) {
        Paint tp = primary ? tBtn : tBtn2;
        float w = btnWidth(tp, label);
        if (primary) Ui.rr(c, x, y, x + w, y + h, h / 2f, pWhite);
        else {
            Ui.rr(c, x, y, x + w, y + h, h / 2f, pGlass);
            Ui.rr(c, x, y, x + w, y + h, h / 2f, pGlassStroke);
        }
        int col = primary ? 0xFF0A0A0B : Ui.TEXT;
        if (primary) {
            Icons.draw(c, Icons.PLAY, x + Ui.dpf(18) + Ui.dpf(6), y + h / 2f, Ui.dpf(12), col, 1.8f);
        }
        Ui.textLeft(c, label, x + Ui.dpf(18) + (primary ? Ui.dpf(13) + Ui.dpf(7) : 0),
                y + h / 2f, tp);

        if (hasFocus() && focus == idx) {
            float o = Ui.dpf(3.5f);
            Ui.rr(c, x - o, y - o, x + w + o, y + h + o, h / 2f + o, pRing);
        }
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focus > 0) { focus--; invalidate(); return true; }
                act.focusNav();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focus < 1) { focus++; invalidate(); return true; }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                act.focusNav();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (focus == 0) act.enterPlayer();
                else act.showScreen(MainActivity.S_GUIDE);
                return true;
            default:
                return false;
        }
    }
}
