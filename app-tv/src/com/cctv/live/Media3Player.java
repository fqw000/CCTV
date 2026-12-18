package com.cctv.live;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.view.Gravity;
import android.view.TextureView;
import android.widget.FrameLayout;

import java.util.HashMap;
import java.util.Map;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

/**
 * V10.45：Media3 / ExoPlayer + FFmpeg 扩展内核（TextureView 输出）。
 *
 * 与系统 VideoView（硬件 overlay，系统截屏抓不到）不同，TextureView 作为普通 View 参与
 * 窗口合成，screencap / MediaProjection 都能截到画面。
 *
 * 输出能力：
 * - 平台硬解（H.264/HEVC）+ NextLib FFmpeg 软解扩展（AC3/EAC3/DTS/TrueHD 音频、
 *   H.264/HEVC/VP8/VP9 视频，含 MPEG-TS 中常见的 mp2/mpeg2video），扩展加载失败自动降级到
 *   平台解码，不阻断播放。
 * - 官方频道：本地代理明文 TS（ProgressiveMediaSource）
 * - 第三方频道：m3u8 直连（HlsMediaSource）+ 播放列表 Header 注入
 *
 * minSdk：Media3 1.5.1 与 NextLib 均声明 minSdk21，本应用 minSdk23，API23 可用。
 */
final class Media3Player extends FrameLayout {

    interface Listener {
        void onPrepared(int w, int h);
        void onFirstFrame();
        void onBuffering(boolean on);
        void onError(int code, String message);
    }

    private final TextureView texture;
    private final ExoPlayer player;
    private final Context context;
    private Listener listener;
    private boolean released = false;
    private boolean surfaceReady = false;
    private String pendingUrl = null;
    private Map<String, String> pendingHeaders = null;
    private boolean pendingHls = false;
    private boolean pendingStart = false;
    private int lastW = 0, lastH = 0;

    Media3Player(Context c) {
        super(c);
        context = c;
        setBackgroundColor(Color.BLACK);

        texture = new TextureView(c);
        texture.setFocusable(false);
        texture.setFocusableInTouchMode(false);
        texture.setOpaque(true);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        tp.gravity = Gravity.CENTER;
        texture.setLayoutParams(tp);
        addView(texture);

        // FFmpeg 扩展：ON = 平台解码器优先、不支持时用 FFmpeg；失败时退回默认渲染器。
        androidx.media3.exoplayer.RenderersFactory rf;
        try {
            rf = new io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory(c);
            ((DefaultRenderersFactory) rf).setExtensionRendererMode(
                    DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
            Diag.log("Media3 FFmpeg 扩展已加载");
        } catch (Throwable t) {
            rf = new DefaultRenderersFactory(c);
            Diag.log("Media3 FFmpeg 扩展不可用，使用平台解码：" + t.getClass().getSimpleName());
        }

        player = new ExoPlayer.Builder(c, rf).build();
        player.addListener(new Player.Listener() {
            public void onPlaybackStateChanged(int state) {
                if (listener == null) return;
                if (state == Player.STATE_BUFFERING) listener.onBuffering(true);
                else if (state == Player.STATE_READY) {
                    listener.onBuffering(false);
                    // VOD 识别数据：STATE_READY 时上报 duration（直播为 TIME_UNSET/负值，VOD 为固定正值）。
                    // 独立于 onPrepared（onPrepared 只报一次且可能早于 duration 就绪）。
                    long d = player.getDuration();
                    Diag.step("Media3 READY duration=" + d + " (" + (d > 0 ? "VOD候选" : "直播/未定") + ")");
                    if (lastW <= 0 && player.getVideoSize() != null) {
                        VideoSize vs = player.getVideoSize();
                        lastW = vs.width;
                        lastH = vs.height;
                        listener.onPrepared(lastW, lastH);
                    }
                }
            }

            public void onIsPlayingChanged(boolean playing) {
                if (playing && listener != null) listener.onBuffering(false);
            }

            public void onVideoSizeChanged(VideoSize size) {
                if (size == null || size.width <= 0 || size.height <= 0) return;
                lastW = size.width;
                lastH = size.height;
                fitTexture();
                if (listener != null) listener.onPrepared(lastW, lastH);
            }

            public void onRenderedFirstFrame() {
                if (listener != null) listener.onFirstFrame();
            }

            public void onPlayerError(PlaybackException error) {
                if (listener == null) return;
                String msg = error == null ? "unknown" : error.getMessage();
                Diag.fail("Media3 播放器错误", error);
                listener.onError(error == null ? -1 : error.errorCode, msg);
            }
        });

        texture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st, int w, int h) {
                surfaceReady = true;
                bindTexture(true);
                fitTexture();
                if (pendingUrl != null) startPending();
            }

            public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st, int w, int h) {
                fitTexture();
            }

            public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st) {
                surfaceReady = false;
                bindTexture(false);
                return true;
            }

            public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st) {}
        });
    }

    void setListener(Listener l) { listener = l; }

    /** 通过反射绑定 TextureView（ExoPlayerImpl 为包私有类，公开接口未暴露该方法）。 */
    private void bindTexture(boolean attach) {
        try {
            Class<?> c = player.getClass();
            String name = attach ? "setVideoTextureView" : "clearVideoTextureView";
            java.lang.reflect.Method m = null;
            Class<?> k = c;
            while (k != null && m == null) {
                try { m = k.getDeclaredMethod(name, TextureView.class); } catch (Throwable ignore) { k = k.getSuperclass(); }
            }
            if (m == null) { Diag.log("Media3 " + name + " 方法不可用（反射失败）"); return; }
            m.setAccessible(true);
            m.invoke(player, texture);
        } catch (Throwable t) {
            Diag.log("Media3 绑定 TextureView 失败：" + t.getClass().getSimpleName());
        }
    }

    /** 按显示宽高比（含 SAR）居中缩放 TextureView，避免 4:3 频道被横向拉满。 */
    private void fitTexture() {
        post(new Runnable() {
            public void run() {
                if (released || lastW <= 0 || lastH <= 0) return;
                int pw = getWidth(), ph = getHeight();
                if (pw <= 0 || ph <= 0) return;
                float sar = 1f;
                try {
                    VideoSize vs = player.getVideoSize();
                    if (vs != null && vs.pixelWidthHeightRatio > 0f) sar = vs.pixelWidthHeightRatio;
                } catch (Throwable ignore) {}
                float dar = (float) lastW * sar / (float) lastH;
                float par = (float) pw / ph;
                int tw, th;
                if (dar > par) { tw = pw; th = Math.round(pw / dar); }
                else { th = ph; tw = Math.round(ph * dar); }
                if (tw <= 0 || th <= 0) return;
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(tw, th);
                lp.gravity = Gravity.CENTER;
                texture.setLayoutParams(lp);
            }
        });
    }

    private MediaSource buildSource(String url, Map<String, String> headers, boolean hls) {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory();
        http.setConnectTimeoutMs(12000);
        http.setReadTimeoutMs(12000);
        if (headers != null && !headers.isEmpty()) http.setDefaultRequestProperties(headers);
        DataSource.Factory ds = new DefaultDataSource.Factory(context, http);
        MediaItem item = MediaItem.fromUri(Uri.parse(url));
        if (hls || url.contains(".m3u8")) {
            return new HlsMediaSource.Factory(http).createMediaSource(item);
        }
        return new ProgressiveMediaSource.Factory(ds).createMediaSource(item);
    }

    private void startPending() {
        String url = pendingUrl;
        Map<String, String> headers = pendingHeaders;
        boolean hls = pendingHls;
        pendingUrl = null;
        pendingHeaders = null;
        if (url == null) return;
        try {
            player.setMediaSource(buildSource(url, headers, hls));
            player.setPlayWhenReady(pendingStart);
            pendingStart = true;
            player.prepare();
        } catch (Throwable t) {
            Diag.fail("Media3 启动失败", t);
            if (listener != null) listener.onError(-2, t.getMessage());
        }
    }

    /** headers 为 null 时用默认 UA；direct=true 表示第三方 m3u8 直连。 */
    void setDataSource(String url, String headerSpec, boolean direct) throws Exception {
        if (released) return;
        pendingUrl = url;
        pendingHeaders = parseHeaders(headerSpec);
        pendingHls = direct || url.contains(".m3u8");
        pendingStart = true;
        lastW = lastH = 0;
        player.stop();
        player.clearMediaItems();
        if (surfaceReady) startPending();
    }

    void setDataSource(String url) throws Exception {
        setDataSource(url, null, false);
    }

    private static Map<String, String> parseHeaders(String spec) {
        Map<String, String> m = new HashMap<String, String>();
        // 不依赖 Sources.globalUa()（未初始化 SharedPreferences 时会 NPE）；
        // 第三方列表的 UA/Referer 由 headerSpec 覆盖，这里只是安全默认值。
        m.put("User-Agent", "VLC/3.0.18 LibVLC/3.0.18");
        if (spec == null || spec.length() == 0) return m;
        String[] parts = spec.split("\\|");
        for (String p : parts) {
            int i = p.indexOf(':');
            if (i > 0) {
                String k = p.substring(0, i).trim();
                String v = p.substring(i + 1).trim();
                if (k.length() > 0 && v.length() > 0) m.put(k, v);
            }
        }
        return m;
    }

    void start() {
        pendingStart = true;
        if (player != null) player.setPlayWhenReady(true);
    }

    void pause() {
        if (player != null) player.setPlayWhenReady(false);
    }

    void stop() {
        pendingUrl = null;
        if (player == null) return;
        player.stop();
        player.clearMediaItems();
        lastW = lastH = 0;
    }

    boolean isPlaying() {
        return player != null && player.isPlaying();
    }

    long position() {
        return player == null ? 0 : player.getCurrentPosition();
    }

    /** VOD POC：时长。直播流可能返回 C.TIME_UNSET，调用方需判 <=0。 */
    long duration() {
        return player == null ? 0 : player.getDuration();
    }

    /** VOD POC：跳转（seek）。VOD 模式下由 PlaybackController 调用，不影响直播链路。 */
    void seekTo(long ms) {
        if (player != null && ms >= 0) player.seekTo(ms);
    }

    /** VOD POC：倍速。0.5x~2.0x 由 UI 层约束。 */
    void setSpeed(float speed) {
        if (player == null) return;
        player.setPlaybackParameters(new androidx.media3.common.PlaybackParameters(speed));
    }

    float speed() {
        return player == null ? 1f : player.getPlaybackParameters().speed;
    }

    String coreName() {
        return "Media3/ExoPlayer + FFmpeg · TextureView";
    }

    void release() {
        if (released) return;
        released = true;
        try { player.release(); } catch (Throwable ignore) {}
    }
}
