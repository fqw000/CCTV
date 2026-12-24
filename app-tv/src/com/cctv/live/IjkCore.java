package com.cctv.live;

import android.content.Context;
import android.view.View;

/** IJK 内核适配（FFmpeg demux + 软解容错；VOD 能力由 SoftPlayer 提供）。 */
final class IjkCore implements PlaybackCore {

    private final SoftPlayer p;
    private Listener listener;

    IjkCore(Context ctx) {
        p = new SoftPlayer(ctx);
        p.setListener(new SoftPlayer.Listener() {
            public void onPrepared(int w, int h) {
                if (listener != null) listener.onPrepared(w, h, p.durationMs());
            }
            public void onFirstFrame() { if (listener != null) listener.onFirstFrame(); }
            public void onBuffering(int what) {
                if (listener == null) return;
                listener.onBuffering(what == tv.danmaku.ijk.media.player.IMediaPlayer.MEDIA_INFO_BUFFERING_START);
            }
            public void onError(int what, int extra) {
                if (listener != null) listener.onError("IJK " + what + "/" + extra);
            }
        });
    }

    public View getView() { return p; }
    public void setListener(Listener l) { listener = l; }

    public void open(String url, String headers) throws Exception {
        p.setDataSource(url, headers, false);
    }
    public void start() { p.start(); }
    public void pause() { p.pause(); }
    public boolean isPlaying() { return p.isPlaying(); }
    public void seekTo(long ms) { p.seekToMs(ms); }
    public long position() { return p.position(); }
    public long duration() { return p.durationMs(); }
    public void setSpeed(float s) { p.rememberSpeed(s); p.setSpeed(s); }
    public float speed() { return p.speed(); }
    public void release() { p.release(); }
}
