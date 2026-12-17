package com.cctv.live;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 点播海报/背景图仓库（VOD-P2）：按 URL 取图，复用 LogoRepo 的内存 LRU + 磁盘缓存模式。
 * 与直播台标隔离（独立目录 vod-img / 独立内存表），零新依赖、API23 兼容。
 *
 * 同步命中返回 Bitmap；未命中异步下载并主线程回调。TRIED 去重避免同一 URL 每帧重下。
 */
final class VodImageRepo {
    private VodImageRepo() {}

    interface Cb { void onImage(String key, Bitmap b); }

    private static final int MEM_MAX = 64;
    private static final Map<String, Bitmap> MEM = new HashMap<String, Bitmap>();
    private static final Map<String, Boolean> TRIED = new HashMap<String, Boolean>();
    private static Context ctx;
    private static File dir;

    static void init(Context c) {
        ctx = c;
        dir = new File(c.getCacheDir(), "vod-img");
        if (!dir.exists()) dir.mkdirs();
    }

    private static String keyOf(String url) {
        if (url == null || url.length() == 0) return "";
        // 文件名安全化，与 VodRepo.fileOf 同策略
        return url.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    /** 同步取缓存；未命中返回 null 并异步下载，完成后回调。 */
    static Bitmap get(String url, Cb cb) {
        if (url == null || url.length() == 0) return null;
        final String urlF = Sources.applyRawProxy(url);
        final String key = keyOf(urlF);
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
        new Thread(new Runnable() {
            public void run() { download(urlF, key, cb); }
        }, "vod-img-" + key.hashCode()).start();
        return null;
    }

    private static void download(String url, final String key, final Cb cb) {
        Bitmap got = null;
        try {
            Map<String, String> h = new HashMap<String, String>();
            h.put("User-Agent", Sources.globalUa());
            byte[] data = Cctv.httpGetBytes(url, h, 12000);
            if (data != null && data.length > 0) got = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (got != null) {
                FileOutputStream fo = new FileOutputStream(new File(dir, key + ".png"));
                got.compress(Bitmap.CompressFormat.PNG, 100, fo);
                fo.close();
            }
        } catch (Throwable ignore) {}
        final Bitmap bmp = got;
        if (bmp != null && ctx != null) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                public void run() { put(key, bmp); if (cb != null) cb.onImage(key, bmp); }
            });
        }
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
