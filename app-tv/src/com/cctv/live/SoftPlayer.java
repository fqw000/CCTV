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
    private boolean startWhenReady = false;

    SoftPlayer(Context c) {
        super(c);
        IjkMediaPlayer.loadLibrariesOnce(null);
        IjkMediaPlayer.native_profileBegin("libijkplayer.so");
        player = new IjkMediaPlayer();

        // ★ 强制软解：这是本类存在的唯一理由
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", 0);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 0);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 0);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "opensles", 0);
        // NativeWindow 输出（不引入 GL 依赖，API23 稳）
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "overlay-format", 842225234); // SDL_FCC__VTB
        // 本地回环低延迟起播
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "analyzeduration", 1);
        player.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "probesize", 65536);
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
        pendingUrl = null;
        try {
            doSetDataSource(url);
            if (startWhenReady) {
                startWhenReady = false;
                try { player.start(); } catch (Throwable ignore) {}
            }
        } catch (Throwable t) {
            Diag.fail("IJK Surface 就绪后启动", t);
        }
    }

    private void doSetDataSource(String url) throws Exception {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("User-Agent", "IjkPlayer");
        player.setDataSource(url, headers);
        player.prepareAsync();
    }

    void setDataSource(String url) throws Exception {
        dataSource = url;
        prepared = false;
        if (!bindSurface()) {
            pendingUrl = url;
            Diag.log("IJK 数据源已排队，等待 Surface 就绪");
            return;
        }
        pendingUrl = null;
        doSetDataSource(url);
    }

    void start() {
        if (pendingUrl != null) {
            startWhenReady = true;
            if (!bindSurface()) return; // onSurfaceReady() 会接着启动
            String url = pendingUrl;
            pendingUrl = null;
            try { doSetDataSource(url); } catch (Throwable t) { Diag.fail("IJK 启动", t); return; }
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
}
