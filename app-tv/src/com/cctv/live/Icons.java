package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** 图标：用 Path 直绘 24x24 网格矢量，避免引入任何图片资源。 */
final class Icons {
    private Icons() {}

    static final int LIVE = 0, GUIDE = 1, HEART = 2, SLIDERS = 3, PLAY = 4, CHEVRON = 5;

    private static final Path P = new Path();
    private static final RectF R = new RectF();
    private static final Paint ST = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint FI = new Paint(Paint.ANTI_ALIAS_FLAG);

    static void draw(Canvas c, int which, float cx, float cy, float size, int color, float widthDp) {
        float s = size / 24f;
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
            default:
                break;
        }
    }
}
