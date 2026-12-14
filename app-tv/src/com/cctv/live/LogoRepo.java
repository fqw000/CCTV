package com.cctv.live;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 台标仓库：assets/logos.json 内置 200 条官方台标；自定义播放列表若带
 * tvg-logo 则优先使用；无网络或设置关闭时不显示。
 * 内存 LRU + 磁盘缓存，避免每次重绘都触发下载。
 */
final class LogoRepo {
    private LogoRepo() {}

    interface Cb { void onLogo(String key, Bitmap b); }

    private static final int MEM_MAX = 48;
    private static final Map<String, Bitmap> MEM = new HashMap<String, Bitmap>();
    private static final Map<String, String> BUILTIN = new HashMap<String, String>();
    private static final Map<String, Boolean> TRIED = new HashMap<String, Boolean>();
    private static Context ctx;
    private static File dir;

    static void init(Context c) {
        ctx = c;
        dir = new File(c.getCacheDir(), "logos");
        if (!dir.exists()) dir.mkdirs();
        if (!BUILTIN.isEmpty()) return;
        try {
            byte[] b = readAsset("logos.json");
            JSONObject root = new JSONObject(new String(b, "UTF-8"));
            JSONArray arr = root.optJSONArray("logos");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String ch = o.optString("channel", "");
                String url = o.optString("url", "");
                if (ch.length() > 0 && url.length() > 0) BUILTIN.put(XmlTv.norm(ch), url);
            }
            Diag.log("内置台标 " + BUILTIN.size() + " 条");
        } catch (Throwable t) {
            Diag.log("台标清单载入失败: " + t.getClass().getSimpleName());
        }
    }

    private static byte[] readAsset(String name) throws Exception {
        java.io.InputStream in = ctx.getAssets().open(name);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    /** 自定义 tvg-logo 优先；否则按 tvg-name / 显示名 / 频道 tag 匹配内置表。 */
    static String urlOf(Channels.Ch ch) {
        if (ch == null) return null;
        if (ch.logo != null && ch.logo.length() > 0) return Sources.applyRawProxy(ch.logo);
        String a = urlExact(ch.name);
        if (a != null) return a;
        a = urlExact(ch.tag);
        if (a != null) return a;
        a = urlExact(ch.epgId);
        if (a != null) return a;
        // 包含匹配：如「CCTV-10科教」对「CCTV-10 科教」
        String n = XmlTv.norm(ch.name);
        for (Map.Entry<String, String> e : BUILTIN.entrySet()) {
            String k = e.getKey();
            if ((n.length() > 3 && (n.contains(k) || k.contains(n)))) return e.getValue();
        }
        return null;
    }

    private static String urlExact(String s) {
        if (s == null || s.length() == 0) return null;
        String v = XmlTv.norm(s);
        String direct = BUILTIN.get(v);
        if (direct != null) return direct;
        // "CCTV10" vs "CCTV-1O" 等：去掉常见后缀再做一次精确匹配
        for (int i = v.length(); i > 4; i--) {
            String t = v.substring(0, i);
            String hit = BUILTIN.get(t);
            if (hit != null) return hit;
        }
        return null;
    }

    /** 同步取缓存；没有则异步下载并在回调中返回。 */
    static Bitmap get(Channels.Ch ch, Cb cb) {
        if (ch == null) return null;
        String url = urlOf(ch);
        if (url == null) return null;
        String key = XmlTv.norm(url);
        Bitmap b = MEM.get(key);
        if (b != null) return b;
        File f = new File(dir, key + ".png");
        if (f.exists()) {
            try {
                b = BitmapFactory.decodeFile(f.getAbsolutePath());
                if (b != null) { put(key, b); return b; }
            } catch (Throwable ignore) {}
        }
        if (Boolean.TRUE.equals(TRIED.get(key))) return null;
        TRIED.put(key, Boolean.TRUE);
        final String urlF = url, keyF = key;
        new Thread(new Runnable() {
            public void run() {
                Bitmap got = null;
                try {
                    Map<String, String> h = new HashMap<String, String>();
                    h.put("User-Agent", Sources.globalUa());
                    byte[] data = Cctv.httpGetBytes(urlF, h, 12000);
                    got = BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (got != null) {
                        FileOutputStream fo = new FileOutputStream(new File(dir, keyF + ".png"));
                        got.compress(Bitmap.CompressFormat.PNG, 100, fo);
                        fo.close();
                    }
                } catch (Throwable ignore) {}
                final Bitmap bmp = got;
                if (bmp != null) {
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        public void run() { put(keyF, bmp); if (cb != null) cb.onLogo(keyF, bmp); }
                    });
                }
            }
        }, "logo-" + key).start();
        return null;
    }

    private static void put(String key, Bitmap b) {
        MEM.put(key, b);
        while (MEM.size() > MEM_MAX) {
            String oldest = MEM.keySet().iterator().next();
            MEM.remove(oldest);
        }
    }

    static void clearCache() {
        MEM.clear();
        TRIED.clear();
        if (dir != null && dir.exists()) {
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
        }
    }
}
