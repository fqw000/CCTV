package com.cctv.live;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * VOD 核心 POC（阶段 0）：统一播放控制抽象，包装 Media3Player 提供点播能力。
 *
 * 设计要点：
 * - pause() 只调底层 setPlayWhenReady(false)，**不重新 setDataSource**，根治"暂停恢复从头播放"。
 * - seek/speed/position/duration 统一入口，后续可适配 IJK / VideoView。
 * - 进度每 1s 回调 + 记忆到 SharedPreferences（cctv_vod_progress），退出后可续播。
 *
 * 生命周期由调用方管理：open() 创建内核 → play/pause/seek → close() 释放。
 */
final class VodPlayer {

    interface Listener {
        void onPrepared(int w, int h);
        void onFirstFrame();
        void onProgress(long posMs, long durMs);
        void onEnded();
        void onError(String message);
    }

    private static final String PREFS = "cctv_vod_progress";
    private static final long TICK_MS = 1000L;

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private PlaybackCore player;
    private int coreType = Prefs.CORE_MEDIA3;
    private Listener listener;
    private String contentKey = "";
    private boolean prepared = false;
    private boolean endedNotified = false;

    private final Runnable tick = new Runnable() {
        public void run() {
            if (player == null) return;
            long pos = player.position();
            long dur = player.duration();
            if (dur > 0 && pos >= dur - 1500L) {
                if (!endedNotified) {
                    endedNotified = true;
                    saveProgress(pos, dur);
                    if (listener != null) listener.onEnded();
                }
            } else {
                endedNotified = false;
                if (dur > 0 && pos > 0) saveProgress(pos, dur);
                if (listener != null) listener.onProgress(pos, dur);
            }
            ui.postDelayed(this, TICK_MS);
        }
    };

    VodPlayer(Context c) { ctx = c; }

    /** 指定播放内核（系统/IJK/Media3），三内核均支持 VOD 能力。 */
    void setCore(int type) { coreType = type; }

    private PlaybackCore createCore(int type) {
        if (type == Prefs.CORE_SYSTEM) return new SystemCore(ctx);
        if (type == Prefs.CORE_IJK) return new IjkCore(ctx);
        return new Media3Core(ctx);
    }

    void setListener(Listener l) { listener = l; }

    /** 播放器 View，由调用方 addView 到 root 才能在屏幕上渲染。 */
    android.view.View getView() { return player == null ? null : player.getView(); }

    /** 开始播放一个 VOD URL。headers 为 "K: V|K2: V2" 串。 */
    void open(String key, String url, String headers) {
        close();
        contentKey = key == null ? "" : key;
        prepared = false;
        endedNotified = false;
        player = createCore(coreType);
        player.setListener(new PlaybackCore.Listener() {
            public void onPrepared(int w, int h, long d) {
                prepared = true;
                Diag.step("VOD 识别 duration=" + d + " → " + (d > 0 ? "点播流" : "非点播/未定"));
                long saved = savedPosition();
                if (saved > 0 && d > 0 && saved < d - 30000L) player.seekTo(saved);
                if (listener != null) listener.onPrepared(w, h);
            }
            public void onFirstFrame() { if (listener != null) listener.onFirstFrame(); }
            public void onBuffering(boolean on) { /* VOD 不单独展示缓冲 */ }
            public void onError(String message) { if (listener != null) listener.onError("VOD 错误：" + message); }
            public void onCompletion() { if (listener != null) listener.onEnded(); }
        });
        try {
            player.open(url, headers);
            player.start();
            ui.removeCallbacks(tick);
            ui.postDelayed(tick, TICK_MS);
        } catch (Throwable t) {
            if (listener != null) listener.onError("VOD 启动失败：" + t.getMessage());
        }
    }

    /** 真正的暂停：不重新拉流。 */
    void pause() { if (player != null) player.pause(); }

    /** 恢复：不重新拉流，从暂停点继续。 */
    void resume() { if (player != null) player.start(); }

    boolean isPlaying() { return player != null && player.isPlaying(); }

    void seekBy(long deltaMs) {
        if (player == null) return;
        long target = player.position() + deltaMs;
        long dur = player.duration();
        if (target < 0) target = 0;
        if (dur > 0 && target > dur - 1000L) target = dur - 1000L;
        player.seekTo(target);
    }

    void setSpeed(float speed) {
        if (player != null) player.setSpeed(speed);
    }

    float speed() { return player == null ? 1f : player.speed(); }

    long position() { return player == null ? 0 : player.position(); }
    long duration() { return player == null ? 0 : player.duration(); }

    /** 跳到片头（0s）/片尾（末尾 30s），供后续"跳过片头片尾"使用。 */
    void skipToIntro() { if (player != null) player.seekTo(0); }
    void skipToOutro() {
        if (player == null) return;
        long dur = player.duration();
        if (dur > 30000L) player.seekTo(dur - 30000L);
    }

    void close() {
        ui.removeCallbacks(tick);
        if (player != null) {
            if (contentKey.length() > 0 && prepared) saveProgress(player.position(), player.duration());
            player.release();
            player = null;
        }
        prepared = false;
    }

    /* ==================== 进度记忆 ==================== */

    private String keyPos() { return contentKey + "_pos"; }
    private String keyDur() { return contentKey + "_dur"; }

    private void saveProgress(long pos, long dur) {
        if (contentKey.length() == 0 || pos <= 0) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(keyPos(), pos).putLong(keyDur(), dur).apply();
        } catch (Throwable ignore) {}
    }

    private long savedPosition() {
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(keyPos(), 0L);
        } catch (Throwable t) { return 0L; }
    }

    /** 供 UI 显示"继续观看"用。 */
    static long savedPosition(Context c, String key) {
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(key + "_pos", 0L);
        } catch (Throwable t) { return 0L; }
    }
}
