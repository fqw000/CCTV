package com.cctv.live;

import android.content.Context;
import android.content.SharedPreferences;

/** 轻量设置存储：清晰度、自动预览、收藏、上次频道。 */
final class Prefs {
    private Prefs() {}

    private static SharedPreferences sp;

    static void init(Context c) {
        sp = c.getSharedPreferences("cctv_live", Context.MODE_PRIVATE);
    }

    /**
     * 清晰度档位（首选码率）。BK 明文固定 1080P，不受此值影响；
     * 该值决定 BK 不可用时降级的官网 VDN 线路选哪一档：
     *   fhd -> VDN 无 1080P，回退到其最高档 td(720P)
     *   td  -> 720P（VDN 最高）
     *   ud  -> 576P
     *   hd  -> 480P
     *   md  -> 360P（老电视最流畅）
     */
    static final String[] QUALITIES = {"fhd", "td", "ud", "hd", "md"};
    static final String[] QUALITY_LABELS = {"1080P / 自动", "720P", "576P", "480P", "360P"};

    static String quality() { return sp.getString("quality", "fhd"); }

    static void quality(String q) { sp.edit().putString("quality", q).apply(); }

    static String qualityLabel() {
        String q = quality();
        for (int i = 0; i < QUALITIES.length; i++) {
            if (QUALITIES[i].equals(q)) return QUALITY_LABELS[i];
        }
        return QUALITY_LABELS[0];
    }

    /** 循环切到下一档（高 -> 低 -> 回到最高）。 */
    static String nextQuality() {
        String q = quality();
        int i = 0;
        for (int k = 0; k < QUALITIES.length; k++) {
            if (QUALITIES[k].equals(q)) { i = k; break; }
        }
        String next = QUALITIES[(i + 1) % QUALITIES.length];
        quality(next);
        return next;
    }

    /**
     * V10.18 播放线路模式（仅 2 项）：
     *   0 = BK 优先 / H5E 兜底（BK 按预期次数尝试，全失败才切 H5E 重新拉流）
     *   1 = 仅官网 H5E
     * 历史版本存过 0/1/2/3，这里做归一化：
     *   旧 2（仅官网）→ 新 1；旧 0/1/3（都是 BK 优先语义）→ 新 0。
     */
    static int lineMode() {
        int v = sp.getInt("line_mode", 0);
        if (v == 2) { v = 1; sp.edit().putInt("line_mode", v).apply(); }
        else if (v == 1 || v == 3) { v = 0; sp.edit().putInt("line_mode", v).apply(); }
        return v;
    }
    static void lineMode(int v) { sp.edit().putInt("line_mode", v >= 1 ? 1 : 0).apply(); }

    static boolean preview() { return sp.getBoolean("preview", true); }

    static void preview(boolean v) { sp.edit().putBoolean("preview", v).apply(); }

    /** V10.13：IJK 软解内核开关。降级 H5E 花屏/卡顿时开启，用 avcodec 软解容错。 */
    static boolean softDecode() { return sp.getBoolean("softdec", false); }

    static void softDecode(boolean v) { sp.edit().putBoolean("softdec", v).apply(); }

    static boolean colorful() { return sp.getBoolean("colorful", true); }

    static void colorful(boolean v) { sp.edit().putBoolean("colorful", v).apply(); }

    static int lastChannel() { return sp.getInt("last_ch", 0); }

    static void lastChannel(int i) { sp.edit().putInt("last_ch", i).apply(); }

    static boolean[] favs() {
        String s = sp.getString("favs", "");
        boolean[] out = new boolean[Channels.ALL.size()];
        if (s.length() == 0) return out;
        for (String p : s.split(",")) {
            try {
                int i = Integer.parseInt(p.trim());
                if (i >= 0 && i < out.length) out[i] = true;
            } catch (Throwable ignore) {}
        }
        return out;
    }

    static void favs(boolean[] f) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < f.length; i++) {
            if (f[i]) { if (sb.length() > 0) sb.append(','); sb.append(i); }
        }
        sp.edit().putString("favs", sb.toString()).apply();
    }

    static boolean[] toggleFav(boolean[] f, int i) {
        if (i >= 0 && i < f.length) f[i] = !f[i];
        favs(f);
        return f;
    }
}
