package com.cctv.live;

import android.content.Context;
import android.media.MediaPlayer;
import android.view.View;
import android.widget.VideoView;

/** 系统 VideoView 内核（LibVLC/MediaPlayer 硬解，零新增依赖，APK 不增大）。
 *  API23 原生支持 setPlaybackSpeed / seekTo / getDuration。 */
final class SystemCore implements PlaybackCore {

    private final VideoView v;
    private Listener listener;

    SystemCore(Context ctx) {
        v = new VideoView(ctx);
        v.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            public void onPrepared(MediaPlayer mp) {
                if (listener != null) listener.onPrepared(mp.getVideoWidth(), mp.getVideoHeight(), mp.getDuration());
                // 系统内核音频已在 MediaPlayer 内部按 STREAM_MUSIC 处理
            }
        });
        v.setOnInfoListener(new MediaPlayer.OnInfoListener() {
            public boolean onInfo(MediaPlayer mp, int what, int extra) {
                if (listener == null) return false;
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) listener.onFirstFrame();
                else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) listener.onBuffering(true);
                else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) listener.onBuffering(false);
                return false;
            }
        });
        v.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            public boolean onError(MediaPlayer mp, int what, int extra) {
                if (listener != null) listener.onError("系统内核 " + what + "/" + extra);
                return true;
            }
        });
        v.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            public void onCompletion(MediaPlayer mp) {
                if (listener != null) listener.onCompletion();
            }
        });
    }

    public View getView() { return v; }
    public void setListener(Listener l) { listener = l; }

    public void open(String url, String headers) throws Exception {
        // VideoView 原生 setVideoURI 不直接支持 header；影视直链 mp4 通常无需 header。
        v.setVideoPath(url);
    }
    public void start() { v.start(); }
    public void pause() { v.pause(); }
    public boolean isPlaying() { return v.isPlaying(); }
    public void seekTo(long ms) { v.seekTo((int) ms); }
    public long position() { return v.getCurrentPosition(); }
    public long duration() { return v.getDuration(); }
    public void setSpeed(float s) {
        // VideoView.setPlaybackSpeed 是 API28+；目标 API23 用反射调 MediaPlayer.setSpeed。
        // 取不到时静默忽略（系统内核倍速不可用，不影响播放）。
        try {
            java.lang.reflect.Field f = android.widget.VideoView.class.getDeclaredField("mMediaPlayer");
            f.setAccessible(true);
            Object mp = f.get(v);
            if (mp != null) {
                android.media.MediaPlayer.class.getMethod("setSpeed", float.class).invoke(mp, s);
            }
        } catch (Throwable ignore) { Diag.log("系统内核倍速不可用（API23 反射受限）"); }
    }
    public float speed() { return 1f; }  // VideoView 无 getter，由调用方记住设定值
    public void release() { v.stopPlayback(); }
}
