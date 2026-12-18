package com.cctv.live;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

/**
 * VOD 播放器控件图标：加载 VectorDrawable 资源并绘制到 Canvas。
 *
 * 用 Android 框架原生 VectorDrawable（API21+，本项目 API23 兼容），
 * 不依赖 AndroidX/AppCompat。图标来源：NuvioMobile 播放器图标 + Google Material Icons。
 * 主线手写 build.sh 的 aapt2 link 会自动生成 R.drawable.*，Gradle 构建同理。
 */
final class VodIcons {

    private final Context ctx;
    private final android.util.SparseArray<Drawable> cache = new android.util.SparseArray<Drawable>();

    VodIcons(Context c) { ctx = c; }

    /** 在指定区域绘制图标。id=R.drawable.xxx；tint 为 0 表示用图标自身颜色。 */
    void draw(Canvas c, int id, float left, float top, float right, float bottom, int tint, int alpha) {
        Drawable d = get(id);
        if (d == null) return;
        d.setBounds((int) left, (int) top, (int) right, (int) bottom);
        if (tint != 0) d.setColorFilter(tint, PorterDuff.Mode.SRC_IN);
        else d.clearColorFilter();
        if (alpha >= 0) d.setAlpha(alpha);
        d.draw(c);
    }

    private Drawable get(int id) {
        Drawable cached = cache.get(id);
        if (cached != null) return cached;
        try {
            Resources res = ctx.getResources();
            XmlPullParser parser = res.getXml(id);
            // VectorDrawable.createFromXml 是 API21+ 框架方法，直接可用
            Drawable d = android.graphics.drawable.VectorDrawable.createFromXml(res, parser);
            if (d != null) cache.put(id, d.mutate());
            return d;
        } catch (Throwable t) {
            Diag.log("VOD 图标加载失败 id=" + id + "：" + t.getMessage());
            return null;
        }
    }
}
