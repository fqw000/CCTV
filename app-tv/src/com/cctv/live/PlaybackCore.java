package com.cctv.live;

import android.view.View;

/**
 * 播放内核统一抽象（VOD 能力并集）。
 *
 * 三内核实现：Media3Core / IjkCore / SystemCore。
 * 设计目标：影视流识别后，无论当前设置用哪个内核，都能获得一致的
 * seek / 倍速 / 暂停 / 时长能力，UI 层（PlayerOverlay）不感知内核差异。
 *
 * 直播流仍走原有链路（LiveProxy 代理 / 第三方直连），本接口只在 VOD 模式使用。
 */
interface PlaybackCore {

    interface Listener {
        void onPrepared(int w, int h, long durationMs);
        void onFirstFrame();
        void onBuffering(boolean on);
        void onError(String message);
        void onCompletion();
    }

    /** 内核渲染 View（TextureView / SurfaceView），由调用方 addView 到 root。 */
    View getView();

    void setListener(Listener l);

    /** 打开媒体。headers 为 "K: V|K2: V2" 串，可为 null。 */
    void open(String url, String headers) throws Exception;

    void start();
    void pause();
    boolean isPlaying();

    void seekTo(long ms);
    long position();
    long duration();

    void setSpeed(float speed);
    float speed();

    void release();
}
