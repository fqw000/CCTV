package com.cctv.live;

import java.io.UnsupportedEncodingException;
import java.util.HashMap;
import java.util.Map;

/**
 * 播放后媒体文件准确判定（V10.61）。
 *
 * 频道语义 / URL 后缀只作粗判定（起播瞬间决定初始控件、保证直播频道可换台）；
 * 真正起播后，解析实际播放的媒体文件（HLS m3u8 清单 / 容器头）做准确终裁：
 *  - #EXT-X-ENDLIST 或 #EXT-X-PLAYLIST-TYPE:VOD → 确定性 VOD
 *  - #EXTM3U 且无 ENDLIST（滑动窗口）→ 确定性 LIVE
 *  - master playlist（#EXT-X-STREAM-INF）→ 跟随首个子 m3u8 再判
 *  - 静态容器（mp4/flv 等）→ 文件本身无法区分伪直播与点播，返回 UNKNOWN 交回语义判定
 *
 * 结果通过 Cb 回调到主线程，不阻塞起播。
 */
final class MediaProbe {

    static final int UNKNOWN = 0, VOD = 1, LIVE = 2;

    interface Cb { void onResult(int kind, String reason); }

    /** 把 "K: V|K2: V2" 规格串解析为请求头 Map（复用 LiveProxy 的格式）。 */
    static Map<String, String> headers(String spec) {
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", Sources.globalUa());
        if (spec != null && spec.length() > 0) {
            for (String part : spec.split("\\|")) {
                int i = part.indexOf(':');
                if (i > 0) h.put(part.substring(0, i).trim(), part.substring(i + 1).trim());
            }
        }
        return h;
    }

    /**
     * 异步探测实际播放 URL 的媒体类型。
     * @param url 播放器实际打开的 URL
     * @param headerSpec m3u 自带 header 规格串
     * @param cat 频道分组（语义兜底用）
     */
    static void probe(final String url, final String headerSpec, final String cat, final Cb cb) {
        new Thread(new Runnable() {
            public void run() {
                int kind = UNKNOWN;
                String reason = "";
                try {
                    String probeUrl = url;
                    Map<String, String> h = headers(headerSpec);
                    // 最多跟随 2 层 master playlist，避免无限重定向
                    for (int hop = 0; hop < 3; hop++) {
                        byte[] body = Http.get(probeUrl, h, 6000, 1024 * 1024);
                        if (body == null || body.length == 0) break;
                        String text = new String(body, "UTF-8");
                        if (text.indexOf("#EXTM3U") < 0) {
                            // 非 m3u8（二进制容器：mp4/flv/ts 等）——文件本身无法区分伪直播与点播
                            break;
                        }
                        if (text.indexOf("#EXT-X-ENDLIST") >= 0
                                || text.indexOf("#EXT-X-PLAYLIST-TYPE:VOD") >= 0) {
                            kind = VOD;
                            reason = "m3u8 ENDLIST/VOD 标记";
                            break;
                        }
                        // master playlist：跟随首个子播放列表
                        String child = firstVariant(text, probeUrl);
                        if (child != null) { probeUrl = child; continue; }
                        // 媒体播放列表且无 ENDLIST → 滑动窗口直播
                        kind = LIVE;
                        reason = "m3u8 无 ENDLIST（滑动窗口直播）";
                        break;
                    }
                } catch (Throwable t) {
                    // 探测失败不覆盖语义粗判定
                    reason = "probe 失败：" + t.getClass().getSimpleName();
                }
                final int k = kind;
                final String r = reason;
                if (cb != null) cb.onResult(k, r);
            }
        }, "media-probe").start();
    }

    /** 从 master playlist 中取第一个 #EXT-X-STREAM-INF 后的子 URI（相对路径转绝对）。 */
    private static String firstVariant(String text, String baseUrl) {
        String[] lines = text.split("\\r?\\n");
        boolean nextIsUri = false;
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i].trim();
            if (ln.length() == 0 || ln.startsWith("#")) {
                nextIsUri = ln.startsWith("#EXT-X-STREAM-INF");
                continue;
            }
            if (nextIsUri) return resolve(baseUrl, ln);
        }
        return null;
    }

    private static String resolve(String base, String ref) {
        try {
            java.net.URL u = new java.net.URL(new java.net.URL(base), ref);
            return u.toString();
        } catch (Throwable t) {
            return ref;
        }
    }
}
