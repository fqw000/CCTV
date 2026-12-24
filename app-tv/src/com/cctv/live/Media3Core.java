package com.cctv.live;

import android.content.Context;
import android.view.View;

/** Media3/ExoPlayer 内核适配（可截屏；当前保留，最终版可移除而不影响其他内核）。 */
final class Media3Core implements PlaybackCore {

    private final Media3Player p;
    private Listener listener;

    Media3Core(Context ctx) {
        p = new Media3Player(ctx);
        p.setListener(new Media3Player.Listener() {
            public void onPrepared(int w, int h) {
                if (listener != null) listener.onPrepared(w, h, p.duration());
            }
            public void onFirstFrame() { if (listener != null) listener.onFirstFrame(); }
            public void onBuffering(boolean on) { if (listener != null) listener.onBuffering(on); }
            public void onError(int code, String msg) {
                if (listener != null) listener.onError("Media3 " + code + "：" + msg);
            }
        });
    }

    public View getView() { return p; }
    public void setListener(Listener l) { listener = l; }

    public void open(String url, String headers) throws Exception {
        // direct=false：按 URL 后缀判断（mp4→Progressive，m3u8→HLS）
        p.setDataSource(url, headers, false);
    }
    public void start() { p.start(); }
    public void pause() { p.pause(); }
    public boolean isPlaying() { return p.isPlaying(); }
    public void seekTo(long ms) { p.seekTo(ms); }
    public long position() { return p.position(); }
    public long duration() { return p.duration(); }
    public void setSpeed(float s) { p.setSpeed(s); }
    public float speed() { return p.speed(); }
    public void release() { p.release(); }
}
