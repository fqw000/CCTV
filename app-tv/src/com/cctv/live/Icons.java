package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** 图标：用 Path 直绘 24x24 网格矢量，避免引入任何图片资源。 */
final class Icons {
    private Icons() {}

    static final int LIVE = 0, GUIDE = 1, HEART = 2, SLIDERS = 3, PLAY = 4, CHEVRON = 5;
    // VOD-P2：点播入口图标（胶片卷）
    static final int MOVIE = 39;
    // V10.29：设置系统语义图标（参考 UHF IPA 的左图标语言）
    static final int BACK = 6, FOLDER = 7, BOOK = 8, GEAR = 9, REFRESH = 10, PLUS = 11,
            TRASH = 12, CHECK = 13, INFO = 14, DOC = 15, DATABASE = 16, NETWORK = 17,
            SHIELD = 18, BULB = 19, PALETTE = 20, SOUND = 21, SIGNAL = 22, QUALITY = 23,
            CHIP = 24, LINK = 25, STORAGE = 26, HELP = 27, TAG = 28, USER = 29,
            KEY = 30, CLOCK = 31, CHECKCIRCLE = 32, LIST = 33, FLAG = 34,
            TRASH2 = 35, EPG = 36, RADIO = 37, SEARCH = 38;

    private static final Path P = new Path();
    private static final RectF R = new RectF();
    private static final Paint ST = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint FI = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static float s;
    private static float cx, cy;

    static void draw(Canvas c, int which, float cx, float cy, float size, int color, float widthDp) {
        s = size / 24f;
        Icons.cx = cx;
        Icons.cy = cy;
        P.reset();
        Paint st = ST;
        st.setStyle(Paint.Style.STROKE);
        st.setColor(color);
        st.setStrokeWidth(widthDp * Ui.density);
        st.setStrokeCap(Paint.Cap.ROUND);
        st.setStrokeJoin(Paint.Join.ROUND);
        Paint fi = FI;
        fi.setStyle(Paint.Style.FILL);
        fi.setColor(color);

        switch (which) {
            case LIVE: {
                R.set(cx - 10 * s, cy - 7.5f * s, cx + 10 * s, cy + 5.5f * s);
                c.drawRoundRect(R, 2.6f * s, 2.6f * s, st);
                c.drawLine(cx - 4 * s, cy + 8.5f * s, cx - 4 * s, cy + 10.5f * s, st);
                c.drawLine(cx + 4 * s, cy + 8.5f * s, cx + 4 * s, cy + 10.5f * s, st);
                c.drawLine(cx - 6.5f * s, cy + 10.5f * s, cx + 6.5f * s, cy + 10.5f * s, st);
                break;
            }
            case GUIDE: {
                R.set(cx - 9.5f * s, cy - 9 * s, cx + 9.5f * s, cy + 9 * s);
                c.drawRoundRect(R, 2.8f * s, 2.8f * s, st);
                c.drawLine(cx - 9.5f * s, cy - 3.2f * s, cx + 9.5f * s, cy - 3.2f * s, st);
                c.drawLine(cx - 4.5f * s, cy - 9 * s, cx - 4.5f * s, cy - 3.2f * s, st);
                c.drawLine(cx + 4.5f * s, cy - 9 * s, cx + 4.5f * s, cy - 3.2f * s, st);
                break;
            }
            case HEART: {
                P.moveTo(cx, cy + 8.6f * s);
                P.cubicTo(cx - 12.5f * s, cy + 0.6f * s, cx - 7.6f * s, cy - 9.4f * s, cx, cy - 4.2f * s);
                P.cubicTo(cx + 7.6f * s, cy - 9.4f * s, cx + 12.5f * s, cy + 0.6f * s, cx, cy + 8.6f * s);
                P.close();
                c.drawPath(P, st);
                break;
            }
            case SLIDERS: {
                float[] ys = {-6.4f, 0f, 6.4f};
                float[] xs = {cx + 3.6f * s, cx - 3.2f * s, cx + 4.6f * s};
                for (int i = 0; i < 3; i++) {
                    float y = cy + ys[i] * s;
                    c.drawLine(cx - 9.5f * s, y, cx + 9.5f * s, y, st);
                    c.drawCircle(xs[i], y, 2.6f * s, fi);
                    c.drawCircle(xs[i], y, 2.6f * s, st);
                }
                break;
            }
            case PLAY: {
                P.moveTo(cx - 5.2f * s, cy - 7 * s);
                P.lineTo(cx + 7 * s, cy);
                P.lineTo(cx - 5.2f * s, cy + 7 * s);
                P.close();
                c.drawPath(P, fi);
                break;
            }
            case CHEVRON: {
                P.moveTo(cx - 2.6f * s, cy - 5.6f * s);
                P.lineTo(cx + 3.4f * s, cy);
                P.lineTo(cx - 2.6f * s, cy + 5.6f * s);
                c.drawPath(P, st);
                break;
            }
            case BACK: {
                P.moveTo(cx + 3.4f * s, cy - 5.6f * s);
                P.lineTo(cx - 2.6f * s, cy);
                P.lineTo(cx + 3.4f * s, cy + 5.6f * s);
                c.drawPath(P, st);
                break;
            }
            case FOLDER: {
                P.moveTo(cx - 10 * s, cy - 7 * s);
                P.lineTo(cx - 2.6f * s, cy - 7 * s);
                P.lineTo(cx - 0.3f * s, cy - 4 * s);
                P.lineTo(cx + 10 * s, cy - 4 * s);
                P.lineTo(cx + 10 * s, cy + 8 * s);
                P.lineTo(cx - 10 * s, cy + 8 * s);
                P.close();
                c.drawPath(P, st);
                break;
            }
            case BOOK: {
                P.moveTo(cx, cy - 6 * s);
                P.cubicTo(cx - 3 * s, cy - 8.6f * s, cx - 7.4f * s, cy - 8 * s, cx - 9.4f * s, cy - 7 * s);
                P.lineTo(cx - 9.4f * s, cy + 7.3f * s);
                P.cubicTo(cx - 7.4f * s, cy + 6.3f * s, cx - 3 * s, cy + 6.9f * s, cx, cy + 9.3f * s);
                P.cubicTo(cx + 3 * s, cy + 6.9f * s, cx + 7.4f * s, cy + 6.3f * s, cx + 9.4f * s, cy + 7.3f * s);
                P.lineTo(cx + 9.4f * s, cy - 7 * s);
                P.cubicTo(cx + 7.4f * s, cy - 8 * s, cx + 3 * s, cy - 8.6f * s, cx, cy - 6 * s);
                P.lineTo(cx, cy + 9.3f * s);
                c.drawPath(P, st);
                break;
            }
            case GEAR: {
                c.drawCircle(cx, cy, 3.4f * s, st);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    float x1 = cx + (float) (Math.cos(a) * 5.2 * s);
                    float y1 = cy + (float) (Math.sin(a) * 5.2 * s);
                    float x2 = cx + (float) (Math.cos(a) * 8.6 * s);
                    float y2 = cy + (float) (Math.sin(a) * 8.6 * s);
                    c.drawLine(x1, y1, x2, y2, st);
                }
                break;
            }
            case REFRESH: {
                R.set(cx - 8.4f * s, cy - 8.4f * s, cx + 8.4f * s, cy + 8.4f * s);
                c.drawArc(R, 305, 285, false, st);
                P.moveTo(cx + 8.4f * s, cy - 1.2f * s);
                P.lineTo(cx + 8.4f * s, cy - 6.6f * s);
                P.lineTo(cx + 3 * s, cy - 6.6f * s);
                c.drawPath(P, st);
                break;
            }
            case PLUS: {
                c.drawLine(cx - 8 * s, cy, cx + 8 * s, cy, st);
                c.drawLine(cx, cy - 8 * s, cx, cy + 8 * s, st);
                break;
            }
            case TRASH:
            case TRASH2: {
                c.drawLine(cx - 9 * s, cy - 6 * s, cx + 9 * s, cy - 6 * s, st);
                c.drawLine(cx - 3 * s, cy - 6 * s, cx - 3 * s, cy - 9 * s, st);
                c.drawLine(cx + 3 * s, cy - 6 * s, cx + 3 * s, cy - 9 * s, st);
                P.moveTo(cx - 7 * s, cy - 6 * s);
                P.lineTo(cx - 5.5f * s, cy + 9 * s);
                P.lineTo(cx + 5.5f * s, cy + 9 * s);
                P.lineTo(cx + 7 * s, cy - 6 * s);
                c.drawPath(P, st);
                c.drawLine(cx - 3 * s, cy - 2 * s, cx - 3 * s, cy + 5 * s, st);
                c.drawLine(cx + 3 * s, cy - 2 * s, cx + 3 * s, cy + 5 * s, st);
                break;
            }
            case CHECK: {
                P.moveTo(cx - 8 * s, cy + 0.5f * s);
                P.lineTo(cx - 2 * s, cy + 6 * s);
                P.lineTo(cx + 9 * s, cy - 6 * s);
                c.drawPath(P, st);
                break;
            }
            case INFO: {
                c.drawCircle(cx, cy, 8.6f * s, st);
                c.drawCircle(cx, cy - 4.4f * s, 1.05f * s, fi);
                c.drawLine(cx, cy - 1.2f * s, cx, cy + 6 * s, st);
                break;
            }
            case DOC: {
                P.moveTo(cx - 7 * s, cy - 9 * s);
                P.lineTo(cx + 3 * s, cy - 9 * s);
                P.lineTo(cx + 8 * s, cy - 4 * s);
                P.lineTo(cx + 8 * s, cy + 9 * s);
                P.lineTo(cx - 7 * s, cy + 9 * s);
                P.close();
                c.drawPath(P, st);
                c.drawLine(cx + 3 * s, cy - 9 * s, cx + 3 * s, cy - 4 * s, st);
                c.drawLine(cx + 3 * s, cy - 4 * s, cx + 8 * s, cy - 4 * s, st);
                c.drawLine(cx - 3.6f * s, cy + 1 * s, cx + 4 * s, cy + 1 * s, st);
                c.drawLine(cx - 3.6f * s, cy + 4.6f * s, cx + 4 * s, cy + 4.6f * s, st);
                break;
            }
            case DATABASE: {
                R.set(cx - 8.4f * s, cy - 8 * s, cx + 8.4f * s, cy - 2.6f * s);
                c.drawOval(R, st);
                R.set(cx - 8.4f * s, cy - 2.6f * s, cx + 8.4f * s, cy + 2.8f * s);
                c.drawOval(R, st);
                R.set(cx - 8.4f * s, cy + 2.8f * s, cx + 8.4f * s, cy + 8.2f * s);
                c.drawOval(R, st);
                c.drawLine(cx - 8.4f * s, cy - 5.3f * s, cx - 8.4f * s, cy + 5.5f * s, st);
                c.drawLine(cx + 8.4f * s, cy - 5.3f * s, cx + 8.4f * s, cy + 5.5f * s, st);
                break;
            }
            case NETWORK: {
                c.drawCircle(cx, cy, 2.3f * s, fi);
                c.drawCircle(cx, cy - 8 * s, 2.2f * s, st);
                c.drawCircle(cx - 8 * s, cy + 5 * s, 2.2f * s, st);
                c.drawCircle(cx + 8 * s, cy + 5 * s, 2.2f * s, st);
                c.drawLine(cx, cy - 5.8f * s, cx, cy - 2.3f * s, st);
                c.drawLine(cx - 1.2f * s, cy - 1.2f * s, cx - 6.8f * s, cy + 3.2f * s, st);
                c.drawLine(cx + 1.2f * s, cy - 1.2f * s, cx + 6.8f * s, cy + 3.2f * s, st);
                break;
            }
            case SHIELD: {
                P.moveTo(cx, cy - 9.5f * s);
                P.lineTo(cx + 8 * s, cy - 6 * s);
                P.lineTo(cx + 8 * s, cy + 1.5f * s);
                P.cubicTo(cx + 8 * s, cy + 6.7f * s, cx + 4 * s, cy + 9 * s, cx, cy + 10 * s);
                P.cubicTo(cx - 4 * s, cy + 9 * s, cx - 8 * s, cy + 6.7f * s, cx - 8 * s, cy + 1.5f * s);
                P.lineTo(cx - 8 * s, cy - 6 * s);
                P.close();
                c.drawPath(P, st);
                break;
            }
            case BULB: {
                R.set(cx - 6 * s, cy - 8.6f * s, cx + 6 * s, cy + 3.4f * s);
                c.drawArc(R, 90, 360, false, st);
                c.drawLine(cx - 4.6f * s, cy + 2.6f * s, cx - 3.2f * s, cy + 8.4f * s, st);
                c.drawLine(cx + 4.6f * s, cy + 2.6f * s, cx + 3.2f * s, cy + 8.4f * s, st);
                c.drawLine(cx - 3.2f * s, cy + 8.4f * s, cx + 3.2f * s, cy + 8.4f * s, st);
                c.drawLine(cx - 2 * s, cy + 5.4f * s, cx + 2 * s, cy + 5.4f * s, st);
                break;
            }
            case PALETTE: {
                P.moveTo(cx, cy - 9 * s);
                P.cubicTo(cx - 6 * s, cy - 9 * s, cx - 9.5f * s, cy - 5 * s, cx - 9.5f * s, cy + 0.4f * s);
                P.cubicTo(cx - 9.5f * s, cy + 4 * s, cx - 6 * s, cy + 4.4f * s, cx - 5 * s, cy + 2 * s);
                P.cubicTo(cx - 4.5f * s, cy + 0.4f * s, cx - 2 * s, cy + 1 * s, cx - 2 * s, cy + 3.2f * s);
                P.cubicTo(cx - 2 * s, cy + 6.6f * s, cx + 1.4f * s, cy + 9 * s, cx + 4.6f * s, cy + 8 * s);
                P.cubicTo(cx + 8.6f * s, cy + 6.4f * s, cx + 9.4f * s, cy - 0.6f * s, cx + 6 * s, cy - 5.6f * s);
                P.cubicTo(cx + 4 * s, cy - 8.2f * s, cx + 2 * s, cy - 9 * s, cx, cy - 9 * s);
                P.close();
                c.drawPath(P, st);
                c.drawCircle(cx - 4.4f * s, cy - 2.6f * s, 1.1f * s, fi);
                c.drawCircle(cx + 0.6f * s, cy - 5 * s, 1.1f * s, fi);
                c.drawCircle(cx + 5 * s, cy - 2.4f * s, 1.1f * s, fi);
                break;
            }
            case SOUND: {
                P.moveTo(cx - 9 * s, cy - 3 * s);
                P.lineTo(cx - 5 * s, cy - 3 * s);
                P.lineTo(cx - 0.5f * s, cy - 7.4f * s);
                P.lineTo(cx - 0.5f * s, cy + 7.4f * s);
                P.lineTo(cx - 5 * s, cy + 3 * s);
                P.lineTo(cx - 9 * s, cy + 3 * s);
                P.close();
                c.drawPath(P, st);
                R.set(cx + 0.5f * s, cy - 6 * s, cx + 8.6f * s, cy + 6 * s);
                c.drawArc(R, -55, 110, false, st);
                break;
            }
            case SIGNAL: {
                c.drawLine(cx - 9 * s, cy + 8 * s, cx - 9 * s, cy + 3 * s, st);
                c.drawLine(cx - 3 * s, cy + 8 * s, cx - 3 * s, cy - 1 * s, st);
                c.drawLine(cx + 3 * s, cy + 8 * s, cx + 3 * s, cy - 5 * s, st);
                c.drawLine(cx + 9 * s, cy + 8 * s, cx + 9 * s, cy - 9 * s, st);
                break;
            }
            case QUALITY: {
                R.set(cx - 10 * s, cy - 7 * s, cx + 10 * s, cy + 7 * s);
                c.drawRoundRect(R, 2.2f * s, 2.2f * s, st);
                // "HD" 抽象为两组竖+横笔画
                c.drawLine(cx - 6.6f * s, cy - 3.6f * s, cx - 6.6f * s, cy + 3.6f * s, st);
                c.drawLine(cx - 6.6f * s, cy, cx - 3.4f * s, cy, st);
                c.drawLine(cx - 3.4f * s, cy - 3.6f * s, cx - 3.4f * s, cy + 3.6f * s, st);
                c.drawLine(cx + 0.4f * s, cy - 3.6f * s, cx + 0.4f * s, cy + 3.6f * s, st);
                c.drawLine(cx + 5.4f * s, cy - 3.6f * s, cx + 5.4f * s, cy + 3.6f * s, st);
                c.drawLine(cx + 0.4f * s, cy, cx + 5.4f * s, cy, st);
                break;
            }
            case CHIP: {
                R.set(cx - 6.6f * s, cy - 6.6f * s, cx + 6.6f * s, cy + 6.6f * s);
                c.drawRoundRect(R, 1.4f * s, 1.4f * s, st);
                R.set(cx - 3 * s, cy - 3 * s, cx + 3 * s, cy + 3 * s);
                c.drawRoundRect(R, 0.8f * s, 0.8f * s, st);
                for (int k = -1; k <= 1; k++) {
                    float p = k * 3.2f * s;
                    c.drawLine(cx + p, cy - 6.6f * s, cx + p, cy - 9.4f * s, st);
                    c.drawLine(cx + p, cy + 6.6f * s, cx + p, cy + 9.4f * s, st);
                    c.drawLine(cx - 6.6f * s, cy + p, cx - 9.4f * s, cy + p, st);
                    c.drawLine(cx + 6.6f * s, cy + p, cx + 9.4f * s, cy + p, st);
                }
                break;
            }
            case LINK: {
                R.set(cx - 9 * s, cy - 4 * s, cx + 1.4f * s, cy + 4 * s);
                c.drawRoundRect(R, 4 * s, 4 * s, st);
                R.set(cx - 1.4f * s, cy - 4 * s, cx + 9 * s, cy + 4 * s);
                c.drawRoundRect(R, 4 * s, 4 * s, st);
                c.drawLine(cx - 2.4f * s, cy - 3 * s, cx + 2.4f * s, cy + 3 * s, st);
                break;
            }
            case STORAGE: {
                P.moveTo(cx - 8 * s, cy - 8 * s);
                P.lineTo(cx - 6.4f * s, cy + 9 * s);
                P.lineTo(cx + 6.4f * s, cy + 9 * s);
                P.lineTo(cx + 8 * s, cy - 8 * s);
                P.close();
                c.drawPath(P, st);
                c.drawLine(cx - 6.8f * s, cy - 3 * s, cx + 6.8f * s, cy - 3 * s, st);
                c.drawLine(cx - 6.2f * s, cy + 3 * s, cx + 6.2f * s, cy + 3 * s, st);
                break;
            }
            case HELP: {
                c.drawCircle(cx, cy, 9 * s, st);
                R.set(cx - 4.6f * s, cy - 5.4f * s, cx + 1.6f * s, cy + 0.6f * s);
                c.drawArc(R, 180, 130, false, st);
                c.drawLine(cx - 3 * s, cy - 0.2f * s, cx - 1.2f * s, cy + 2.4f * s, st);
                c.drawLine(cx - 1.2f * s, cy + 2.4f * s, cx - 1.2f * s, cy + 4.6f * s, st);
                c.drawCircle(cx - 1.2f * s, cy + 6.8f * s, 1 * s, fi);
                break;
            }
            case TAG: {
                P.moveTo(cx - 8.6f * s, cy - 8 * s);
                P.lineTo(cx + 1 * s, cy - 8 * s);
                P.lineTo(cx + 9 * s, cy);
                P.lineTo(cx + 1 * s, cy + 8 * s);
                P.lineTo(cx - 8.6f * s, cy + 8 * s);
                P.close();
                c.drawPath(P, st);
                c.drawCircle(cx - 4.4f * s, cy, 1.6f * s, fi);
                break;
            }
            case USER: {
                c.drawCircle(cx, cy - 4.6f * s, 4.2f * s, st);
                P.moveTo(cx - 8 * s, cy + 9 * s);
                P.cubicTo(cx - 8 * s, cy + 3 * s, cx + 8 * s, cy + 3 * s, cx + 8 * s, cy + 9 * s);
                c.drawPath(P, st);
                break;
            }
            case KEY: {
                c.drawCircle(cx - 4.4f * s, cy - 3.4f * s, 3.8f * s, st);
                c.drawLine(cx - 1.8f * s, cy - 0.8f * s, cx + 8 * s, cy + 8.4f * s, st);
                c.drawLine(cx + 3.4f * s, cy + 4.6f * s, cx + 6 * s, cy + 2 * s, st);
                break;
            }
            case CLOCK: {
                c.drawCircle(cx, cy, 9 * s, st);
                c.drawLine(cx, cy, cx, cy - 5.6f * s, st);
                c.drawLine(cx, cy, cx + 4.4f * s, cy + 2.2f * s, st);
                break;
            }
            case CHECKCIRCLE: {
                c.drawCircle(cx, cy, 9 * s, st);
                P.moveTo(cx - 4.8f * s, cy + 0.2f * s);
                P.lineTo(cx - 1.2f * s, cy + 3.8f * s);
                P.lineTo(cx + 5.4f * s, cy - 3.6f * s);
                c.drawPath(P, st);
                break;
            }
            case LIST: {
                for (int i = -1; i <= 1; i++) {
                    float y = cy + i * 6 * s;
                    c.drawCircle(cx - 7.6f * s, y, 1.05f * s, fi);
                    c.drawLine(cx - 3.6f * s, y, cx + 9 * s, y, st);
                }
                break;
            }
            case FLAG: {
                c.drawLine(cx - 7 * s, cy - 9.5f * s, cx - 7 * s, cy + 9.5f * s, st);
                P.moveTo(cx - 7 * s, cy - 8.6f * s);
                P.lineTo(cx + 8 * s, cy - 8.6f * s);
                P.lineTo(cx + 3.4f * s, cy - 2.6f * s);
                P.lineTo(cx + 8 * s, cy + 3.4f * s);
                P.lineTo(cx - 7 * s, cy + 3.4f * s);
                P.close();
                c.drawPath(P, st);
                break;
            }
            case EPG: {
                R.set(cx - 9.6f * s, cy - 8 * s, cx + 8 * s, cy + 9 * s);
                c.drawRoundRect(R, 2 * s, 2 * s, st);
                c.drawLine(cx - 9.6f * s, cy - 2.6f * s, cx + 8 * s, cy - 2.6f * s, st);
                c.drawLine(cx - 9.6f * s, cy + 3 * s, cx + 8 * s, cy + 3 * s, st);
                c.drawLine(cx - 2.4f * s, cy - 8 * s, cx - 2.4f * s, cy + 9 * s, st);
                break;
            }
            case RADIO: {
                c.drawCircle(cx, cy + 4 * s, 1.6f * s, fi);
                R.set(cx - 10 * s, cy - 6 * s, cx + 10 * s, cy + 14 * s);
                c.drawArc(R, 210, 120, false, st);
                R.set(cx - 5 * s, cy - 1 * s, cx + 5 * s, cy + 9 * s);
                c.drawArc(R, 210, 120, false, st);
                break;
            }
            case SEARCH: {
                c.drawCircle(cx - 2.4f * s, cy - 2.4f * s, 6.2f * s, st);
                c.drawLine(cx + 2.3f * s, cy + 2.3f * s, cx + 8.4f * s, cy + 8.4f * s, st);
                break;
            }
            case MOVIE: {
                // 胶片卷：圆角矩形 + 两侧齿孔 + 中间竖线
                R.set(cx - 9.5f * s, cy - 7 * s, cx + 9.5f * s, cy + 7 * s);
                c.drawRoundRect(R, 2f * s, 2f * s, st);
                c.drawLine(cx - 5.5f * s, cy - 7 * s, cx - 5.5f * s, cy + 7 * s, st);
                c.drawLine(cx + 5.5f * s, cy - 7 * s, cx + 5.5f * s, cy + 7 * s, st);
                for (int i = -1; i <= 1; i++) {
                    float y = cy + i * 3.6f * s;
                    c.drawLine(cx - 8.2f * s, y - 0.9f * s, cx - 6.6f * s, y - 0.9f * s, fi);
                    c.drawLine(cx + 6.6f * s, y - 0.9f * s, cx + 8.2f * s, y - 0.9f * s, fi);
                }
                break;
            }
            default:
                break;
        }
    }
}
