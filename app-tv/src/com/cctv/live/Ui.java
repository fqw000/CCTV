package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Typeface;
import android.util.DisplayMetrics;

/**
 * 设计系统：颜色、字号、圆角、文字裁切。
 *
 * 视觉参照 UHF（iOS/tvOS IPTV 播放器）：近黑底 + 深灰浮层 + 白色焦点胶囊 + #FF3800 强调色。
 * 全部使用 Canvas 直绘，不依赖 XML/drawable，APK 体积与内存开销最小。
 */
final class Ui {
    private Ui() {}

    static float density = 2f;
    static float scaled = 2f;
    static float screenW = 1920, screenH = 1080;   // px
    /** V10.14：内容区左边界。宽屏(电视横屏)留侧边栏空间，窄屏(手机竖屏)贴边。 */
    static float contentX() {
        if (screenW < screenH) return dpf(20);            // 竖屏手机
        if (screenW / density < 900) return dpf(24);       // 窄横屏手机
        return dpf(56);
    }

    /**
     * V10.31：统一浮层几何。旧实现把浮层左对齐到 contentX，宽度封顶 820dp 后
     * 右侧留下大片空白，视觉上不居中。现在改为“最大 820dp、水平真正居中”，
     * 左右边距始终相等；窄屏至少保留 20dp 边距。
     */
    static float panelW(float viewW) {
        float w = Math.max(1f, viewW) - contentX() * 2f;
        if (w < dpf(280)) w = Math.max(dpf(240), Math.max(1f, viewW) - dpf(40));
        return Math.min(dpf(820), w);
    }

    static float panelX(float viewW) {
        return (Math.max(1f, viewW) - panelW(viewW)) / 2f;
    }

    static void init(DisplayMetrics m) {
        density = m.density;
        scaled = m.scaledDensity;
        screenW = m.widthPixels;
        screenH = m.heightPixels;
    }

    static int dp(float v) { return Math.round(v * density); }
    static float dpf(float v) { return v * density; }
    static float sp(float v) { return v * scaled; }

    /* ==================== 色板 ==================== */

    static final int BG      = 0xFF0A0A0B;
    static final int PANEL   = 0xFF171817;
    static final int PANEL2  = 0xFF1C1C1E;
    static final int PANEL3  = 0xFF2C2C2E;
    static final int TEXT    = 0xFFFFFFFF;
    static final int TEXT2   = 0xFFB4B4B9;
    static final int TEXT3   = 0xFF8E8E93;
    static final int TEXT4   = 0xFF6E6E73;
    static final int ACCENT  = 0xFFFF3800;
    static final int LINE    = 0x14FFFFFF;
    static final int LINE2   = 0x0AFFFFFF;

    static int alpha(int color, float a) {
        return (color & 0x00FFFFFF) | (Math.round(Math.max(0, Math.min(1, a)) * 255) << 24);
    }

    /** V10.31：通用圆角矩形背景（用于页内输入框等原生控件）。 */
    static GradientDrawable round(int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dpf(10));
        d.setColor(fill);
        d.setStroke(dp(1.5f), stroke);
        return d;
    }

    static int mix(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int aa = (a >>> 24) & 0xFF, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return ((int) (aa + (ba - aa) * t) << 24) | ((int) (ar + (br - ar) * t) << 16)
                | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }

    /* ==================== Paint ==================== */

    private static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    private static final Typeface NORM = Typeface.create("sans-serif", Typeface.NORMAL);

    /** 每次返回独立 Paint，调用方可以长期持有（构造期初始化字段用）。 */
    static Paint fill(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        return p;
    }

    static Paint stroke(int color, float widthPx) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(color);
        p.setStrokeWidth(widthPx);
        p.setStrokeCap(Paint.Cap.ROUND);
        return p;
    }

    /** 电视端字号整体放大（保持页面内字号层级关系，不破坏大小对比）。
     *  1920x1080 宽屏电视远距离观看：整体 ×1.2，并保证最小 11sp（8.5~10sp 当时仅 17~20px 看不清）。
     *  手机/窄屏完全不变。TV_FONT_SCALE 可一处调节全局字号。 */
    private static final float TV_FONT_SCALE = 1.2f;
    private static final float TV_FONT_MIN_SP = 11f;
    private static float tvScaledSp(float sizeSp) {
        boolean tv = screenW >= screenH && screenW / density >= 900f;
        if (!tv) return sizeSp;
        return Math.max(TV_FONT_MIN_SP, sizeSp * TV_FONT_SCALE);
    }

    /** 文字 paint（size 为 sp，内部换算 px）。每次新建，允许并发持有。 */
    static Paint text(float sizeSp, int color, boolean bold) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(bold ? BOLD : NORM);
        p.setTextSize(sp(tvScaledSp(sizeSp)));
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        return p;
    }

    /* ==================== 绘制 ==================== */

    private static final RectF R = new RectF();

    static void rr(Canvas c, float l, float t, float r, float b, float rad, Paint p) {
        R.set(l, t, r, b);
        c.drawRoundRect(R, rad, rad, p);
    }

    /** 渐变：从 (x,y1) 到 (x,y2)，用于播放器遮罩与 hero 蒙版。 */
    static Paint vGradient(float x, float y1, float y2, int[] colors, float[] pos) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.LinearGradient(x, y1, x, y2, colors, pos,
                android.graphics.Shader.TileMode.CLAMP));
        return p;
    }

    /* ==================== 文本 ==================== */

    /** 超出宽度用省略号截断；不做缓存（调用点均为每帧少量文本）。 */
    static String cut(String s, Paint p, float maxW) {
        if (s == null) return "";
        if (maxW <= 0) return "";
        if (p.measureText(s) <= maxW) return s;
        int n = s.length();
        String ell = "…";
        float ellW = p.measureText(ell);
        while (n > 0 && p.measureText(s, 0, n) + ellW > maxW) n--;
        return n <= 0 ? ell : s.substring(0, n) + ell;
    }

    /**
     * V10.45：跑马灯文本。非焦点时用 cut 截断；焦点且超宽时按时间循环左移，
     * 首尾各停顿 PAUSE_MS，滚动速度 SPEED_PX_PER_MS。用 uptime 驱动，无状态、可重入。
     * 调用方在 focused 时需保证持续 invalidate（各屏幕已有 1Hz 时钟或可加帧循环）。
     */
    static void marquee(Canvas c, String s, Paint p, float x, float cy, float maxW,
                        boolean focused, long nowMs) {
        if (s == null || s.length() == 0 || maxW <= 0) return;
        float full = p.measureText(s);
        if (full <= maxW) { textLeft(c, s, x, cy, p); return; }
        if (!focused) { textLeft(c, cut(s, p, maxW), x, cy, p); return; }
        float dist = full - maxW;
        long period = (long) (dist / MARQUEE_SPEED) + 2L * MARQUEE_PAUSE_MS;
        long t = nowMs % period;
        float dx;
        if (t < MARQUEE_PAUSE_MS) dx = 0f;
        else if (t < MARQUEE_PAUSE_MS + dist / MARQUEE_SPEED) {
            dx = (t - MARQUEE_PAUSE_MS) * MARQUEE_SPEED;
        } else dx = dist;
        int save = c.save();
        c.clipRect(x, cy - p.getFontMetrics().descent - dpf(2),
                x + maxW, cy - p.getFontMetrics().ascent + dpf(2));
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, x - dx, cy - (fm.ascent + fm.descent) / 2f, p);
        c.restoreToCount(save);
    }

    private static final long MARQUEE_PAUSE_MS = 1400L;
    private static final float MARQUEE_SPEED = 0.06f;   // px/ms ≈ 60px/s

    /** 基线对齐：把文本画在矩形垂直居中位置。 */
    static void textCenter(Canvas c, String s, float cx, float cy, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        float base = cy - (fm.ascent + fm.descent) / 2f;
        c.drawText(s, cx - p.measureText(s) / 2f, base, p);
    }

    static void textLeft(Canvas c, String s, float x, float cy, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, x, cy - (fm.ascent + fm.descent) / 2f, p);
    }

    /** 以“文字块底边”为基准绘制（基线 = 底边 - descent），便于自下而上排版。 */
    static void drawTextBottom(Canvas c, String s, float x, float bottom, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, x, bottom - fm.descent, p);
    }

    /** 以“文字块顶边”为基准绘制（基线 = 顶边 - ascent）。 */
    static void drawTextTop(Canvas c, String s, float x, float top, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, x, top - fm.ascent, p);
    }

    static float lineHeight(Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return fm.descent - fm.ascent;
    }

    /** 按宽度贪心折行，最多 maxLines 行，末行超宽用省略号。 */
    static String[] wrap(String s, Paint p, float maxW, int maxLines) {
        if (s == null) s = "";
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        int start = 0, n = s.length();
        while (start < n && out.size() < maxLines) {
            int len = p.breakText(s, start, n, true, maxW, null);
            if (len <= 0) break;
            int end = start + len;
            if (out.size() == maxLines - 1 && end < n) {
                out.add(cut(s.substring(start), p, maxW));
                start = n;
                break;
            }
            out.add(s.substring(start, end));
            start = end;
        }
        if (out.isEmpty()) out.add("");
        return out.toArray(new String[0]);
    }

    static float textWidth(Paint p, String s) { return p.measureText(s); }
}
