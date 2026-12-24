package com.cctv.live;

import android.content.Context;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;

import java.util.HashMap;
import java.util.Map;

import tv.danmaku.ijk.media.player.IMediaPlayer;
import tv.danmaku.ijk.media.player.IjkMediaPlayer;

/**
 * V10.13：IjkPlayer 软解播放器包装。
 *
 * 用途：BK 明文线路被拒、降级到官网 H5E 线路时，H5e.java 纯 Java 解密后的 TS
 * 仍残留少量坏宏块；MiTV4A 的 Amlogic 硬解零容错只出首帧。IjkPlayer 的
 * avcodec 软解能靠错误隐藏（error concealment）容错，画面连续可用。
 *
 * 本类只播 LiveProxy 本地代理输出的**明文 TS**（解密已在 LiveProxy 内完成），
 * 不碰 H5E 解密本身。强制 soft decoder（mediacodec=0）。
 */
final class SoftPlayer extends FrameLayout {

    interface Listener {
        void onPrepared(int w, int h);
        void onFirstFrame();
        void onBuffering(int what);
        void onError(int what, int extra);
    }

    private final IjkMediaPlayer player;
    private final SurfaceView surface;
    private final SurfaceHolder holder;
    private Listener listener;
    private boolean released = false;
    private boolean prepared = false;
    private String dataSource;
    // V10.15：ijkmp_reset() 会把 native window 置空（真机日志 set_android_surface(0x0)），
    // 但 SurfaceView 的 surfaceCreated 回调不会重来。换台后必须显式重新绑定，
    // 否则解码器报 `NULL native_window`：音频正常、画面停在上一帧。
    private boolean surfaceBound = false;
    private String pendingUrl = null;
    private String pendingHeaderSpec = null;
    private boolean pendingDirect = false;
    private boolean startWhenReady = false;
    // 诊断开关：true=MediaCodec 硬解（验证长时间播放音画同步）；默认 false=软解（历史稳定配置）。
    private boolean hardDecode = false;
    void setHardDecode(boolean on) { hardDecode = on; }

    SoftPlayer(Context c) {
        super(c);
        IjkMediaPlayer.loadLibrariesOnce(null);
        IjkMediaPlayer.native_profileBegin("libijkplayer.so");
        player = new IjkMediaPlayer();

        // ★ 解码方式：默认软解（历史稳定配置）；诊断开关可切 MediaCodec 硬解。
        // 注意：真实 option 在 applyOptions() 里设置（本处设置早于 setHardDecode 调用）。
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", 0);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 0);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 0);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "opensles", 0);
        // V10.39：显式音频输出。IJK 默认 AudioTrack 在 MiTV4A 上流类型/音量被 ROM
        // 判成静音 → 有画面无声音。走 STREAM_MUSIC 并置满音量，与 VideoView/系统音量一致。
        player.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC);
        player.setVolume(1.0f, 1.0f);
        // NativeWindow 输出（不引入 GL 依赖，API23 稳）
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "overlay-format", 842225234); // SDL_FCC__VTB
        // V10.41：探测参数（与 applyOptions 一致，见该处注释）
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", 300000);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "probesize", 500000);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "min-frames", 2);

        surface = new SurfaceView(c);
        surface.setFocusable(false);
        surface.setFocusableInTouchMode(false);
        surface.setLayoutParams(new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(surface);
        holder = surface.getHolder();

        holder.addCallback(new SurfaceHolder.Callback() {
            public void surfaceCreated(SurfaceHolder h) { onSurfaceReady(); }
            public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { onSurfaceReady(); }
            public void surfaceDestroyed(SurfaceHolder h) {
                surfaceBound = false;
                try { player.setDisplay(null); } catch (Throwable ignore) {}
                Diag.log("IJK Surface 已销毁");
            }
        });

        player.setOnPreparedListener(new IMediaPlayer.OnPreparedListener() {
            public void onPrepared(IMediaPlayer p) {
                prepared = true;
                if (listener != null) listener.onPrepared(p.getVideoWidth(), p.getVideoHeight());
            }
        });
        // 尺寸变化不再上报 onPrepared（onPrepared 里已带 w/h），避免重复刷新日志。
        player.setOnInfoListener(new IMediaPlayer.OnInfoListener() {
            public boolean onInfo(IMediaPlayer p, int what, int extra) {
                if (listener == null) return false;
                if (what == IMediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) listener.onFirstFrame();
                else if (what == IMediaPlayer.MEDIA_INFO_BUFFERING_START
                        || what == IMediaPlayer.MEDIA_INFO_BUFFERING_END) listener.onBuffering(what);
                return false;
            }
        });
        player.setOnErrorListener(new IMediaPlayer.OnErrorListener() {
            public boolean onError(IMediaPlayer p, int what, int extra) {
                if (listener != null) listener.onError(what, extra);
                return true;
            }
        });
    }

    void setListener(Listener l) { listener = l; }

    /** 每次 reset/换台后都要把当前有效的 Surface 重新交给 IJK。 */
    private boolean bindSurface() {
        if (released || holder == null || surfaceBound) return surfaceBound;
        Surface s = holder.getSurface();
        if (s == null || !s.isValid()) {
            Diag.log("IJK Surface 未就绪，等待回调");
            return false;
        }
        try {
            player.setDisplay(holder);
            surfaceBound = true;
            Diag.step("IJK 重新绑定 Surface");
            return true;
        } catch (Throwable t) {
            Diag.fail("IJK 绑定 Surface", t);
            return false;
        }
    }

    /** SurfaceView 从 GONE 切到 VISIBLE 后回调：先绑定，再启动挂起的播放。 */
    private void onSurfaceReady() {
        if (released) return;
        surfaceBound = false; // surfaceChanged 时重新 setDisplay，确保 native window 有效
        if (!bindSurface() || pendingUrl == null) return;
        String url = pendingUrl;
        String hs = pendingHeaderSpec;
        pendingUrl = null;
        pendingHeaderSpec = null;
        try {
            doSetDataSource(url, parseHeaders(hs));
            if (startWhenReady) {
                startWhenReady = false;
                try { player.start(); } catch (Throwable ignore) {}
            }
        } catch (Throwable t) {
            Diag.fail("IJK Surface 就绪后启动", t);
        }
    }

    /** 按取流方式配置 IJK。
     *  两种模式统一软解（mediacodec=0）：本类固定 overlay-format=SDL_FCC__VTB（VTB 直接渲染），
     *  MiTV4A（Amlogic）上硬解输出 buffer 与 VTB native window 不兼容——持续播放会触发
     *  `ANativeWindow_lock: failed -38` + `dequeueBuffer failed`，音频正常但视频渲染线程
     *  死循环失败，画面冻结。官方代理模式一直是软解、从未复现，故第三方直连也统一软解。
     *  FFmpeg HLS demux 仍完整处理分片衔接/时间戳/SAR，与硬解无关。 */
    private void applyOptions(boolean direct) {
        int mc = hardDecode ? 1 : 0;
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", mc);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 0);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 0);
        // V10.41：探测参数必须足够大！之前代理模式用 analyzeduration=1/probesize=65536，
        // ffmpeg 读不出音频流参数（日志 Audio: aac, 0 channels）→ 音频轨没建起来 →
        // 画面正常但完全无声（setVolume 治不了这种无声）。实测 probesize>=262144 才能
        // 正确识别 1080p TS 的 AAC 44.1k/2ch。两种模式统一给足探测量（1MB/1s）。
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", 300000);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "probesize", 500000);
        // 音画同步：framedrop=1 让视频落后时主动丢帧追赶音频；reset 后显式重设，避免 option 丢失。
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "min-frames", 2);
        // V10.39：reset 后音量会被 IJK 复位，每次 setDataSource 前重置音量与流类型。
        player.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC);
        player.setVolume(1.0f, 1.0f);
        Diag.log("IJK " + (direct ? "直连" : "代理") + " · " + (hardDecode ? "MediaCodec硬解" : "软解")
                + " · framedrop=1");
    }

    /** headerSpec 形如 "User-Agent: xxx|Referer: yyy|K: V"，与 PlaylistRepo.buildHeaders 一致。 */
    private static Map<String, String> parseHeaders(String spec) {
        Map<String, String> m = new HashMap<String, String>();
        m.put("User-Agent", "IjkPlayer");
        if (spec != null && spec.length() > 0) {
            String[] parts = spec.split("\\|");
            for (String s : parts) {
                int c = s.indexOf(':');
                if (c > 0) {
                    String k = s.substring(0, c).trim();
                    String v = s.substring(c + 1).trim();
                    if (k.length() > 0 && v.length() > 0) m.put(k, v);
                }
            }
        }
        return m;
    }

    private void doSetDataSource(String url, Map<String, String> headers) throws Exception {
        player.setDataSource(url, headers);
        player.prepareAsync();
    }

    private void doSetDataSource(String url) throws Exception {
        doSetDataSource(url, parseHeaders(null));
    }

    void setDataSource(String url) throws Exception {
        setDataSource(url, null, false);
    }

    /** V10.38：headerSpec 可为空；direct=true 表示第三方 m3u8 直连，交给 FFmpeg 全功能处理。 */
    void setDataSource(String url, String headerSpec, boolean direct) throws Exception {
        dataSource = url;
        applyOptions(direct);
        prepared = false;
        if (!bindSurface()) {
            pendingUrl = url;
            pendingHeaderSpec = headerSpec;
            pendingDirect = direct;
            Diag.log("IJK 数据源已排队，等待 Surface 就绪" + (direct ? "（直连）" : ""));
            return;
        }
        pendingUrl = null;
        pendingHeaderSpec = null;
        doSetDataSource(url, parseHeaders(headerSpec));
    }

    void start() {
        if (pendingUrl != null) {
            startWhenReady = true;
            if (!bindSurface()) return; // onSurfaceReady() 会接着启动
            String url = pendingUrl;
            String hs = pendingHeaderSpec;
            pendingUrl = null;
            pendingHeaderSpec = null;
            try { doSetDataSource(url, parseHeaders(hs)); } catch (Throwable t) { Diag.fail("IJK 启动", t); return; }
        }
        startWhenReady = false;
        bindSurface(); // 再确认一次：reset 后 native window 可能已被置空
        try { player.start(); } catch (Throwable ignore) {}
    }

    /** V10.27：暂停＝冻结当前帧，不释放 Surface。 */
    void pause() {
        try { if (!released && player.isPlaying()) player.pause(); } catch (Throwable ignore) {}
    }

    void stop() {
        try { player.reset(); } catch (Throwable ignore) {}
        // ijkmp_reset() 内部会释放 native window，下次 setDataSource 必须重新绑定
        surfaceBound = false;
        pendingUrl = null;
        pendingHeaderSpec = null;
        pendingDirect = false;
        startWhenReady = false;
        prepared = false;
    }

    void release() {
        if (released) return;
        released = true;
        try { player.stop(); } catch (Throwable ignore) {}
        try { player.release(); } catch (Throwable ignore) {}
        try { IjkMediaPlayer.native_profileEnd(); } catch (Throwable ignore) {}
    }

    boolean isPlaying() { try { return !released && player.isPlaying(); } catch (Throwable t) { return false; } }
    int position() { try { return (int) player.getCurrentPosition(); } catch (Throwable t) { return 0; } }
    String url() { return dataSource; }

    /* ===== VOD 能力（影视流识别后使用，供 IjkCore 适配） ===== */
    long durationMs() { try { return player.getDuration(); } catch (Throwable t) { return 0; } }
    void seekToMs(long ms) { try { player.seekTo(ms); } catch (Throwable ignore) {} }
    void setSpeed(float s) { try { player.setSpeed(s); } catch (Throwable ignore) {} }
    float speed() { return lastSpeed; }
    private float lastSpeed = 1f;
    void rememberSpeed(float s) { lastSpeed = s; }


}
