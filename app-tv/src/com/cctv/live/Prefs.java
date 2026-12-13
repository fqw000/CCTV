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

    static String quality() { return sp.getString("quality", "fhd"); }

    static void quality(String q) { sp.edit().putString("quality", q).apply(); }

    static boolean preview() { return sp.getBoolean("preview", true); }

    static void preview(boolean v) { sp.edit().putBoolean("preview", v).apply(); }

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
