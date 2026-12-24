package com.cctv.live;

/**
 * VOD 快进快退：对齐 NuvioTV 的 PreviewSeek → Commit 机制。
 *
 * 按键期间（含长按 repeat）：只累加预览位置并刷新 UI 数字/进度条，
 * 不触碰播放器（LibVLC/系统内核对第三方流频繁 seek 会失效或卡顿）。
 * 松手：一次性 EXACT seek 到预览目标（seekPlaybackTo）。
 *
 * 步进按 repeatCount 分级（NuvioTV PlayerScrubRates）：
 * 短按 10s / repeat≥3 → 20s / ≥8 → 30s / ≥15 → 60s。
 * 松手后 3s 微调窗口：短按 ±3s 精准定位。
 */
final class SeekScrubber {

    interface Cb {
        long basePosition();                       // 开始预览时内核真实位置
        long duration();                           // 总时长（<=0 视为不可 seek）
        void onPreview(long previewMs, long dur);  // 刷新 UI 预览（不碰播放器）
        void onCommit(long targetMs);              // 松手：一次性 EXACT Seek
    }

    private static final long STEP_SHORT = 10000L;
    private static final long STEP_MEDIUM = 20000L;
    private static final long STEP_LONG = 30000L;
    private static final long STEP_VERY_LONG = 60000L;
    private static final int TH_MEDIUM = 3, TH_LONG = 8, TH_VERY_LONG = 15;
    private static final long FINE_STEP = 3000L;

    private final Cb cb;
    private boolean previewing = false;
    private long previewMs = 0;

    SeekScrubber(Cb cb) { this.cb = cb; }

    /** 方向键按下：direction -1 后退 / +1 前进；repeatCount 分级加速。 */
    void onKey(int direction, int repeatCount) {
        long dur = cb.duration();
        if (dur <= 0) return;   // 直播/未定不可 seek（对齐 NuvioTV isLive return）
        if (!previewing) {
            previewMs = cb.basePosition();   // 首次按下取真实位置
            previewing = true;
        }
        long step = stepForRepeat(repeatCount);
        previewMs = Math.max(0, Math.min(dur, previewMs + direction * step));
        cb.onPreview(previewMs, dur);
    }

    private long stepForRepeat(int count) {
        if (count >= TH_VERY_LONG) return STEP_VERY_LONG;
        if (count >= TH_LONG) return STEP_LONG;
        if (count >= TH_MEDIUM) return STEP_MEDIUM;
        return STEP_SHORT;
    }

    /** 松手：一次性提交 Seek（微调由微调态用 FINE_STEP 再次 onKey 实现）。 */
    void onRelease() {
        if (!previewing) return;
        previewing = false;
        cb.onCommit(previewMs);
    }

    /** 取消（退出/换台）：丢弃预览，恢复正常进度。 */
    void cancel() {
        previewing = false;
    }

    boolean previewing() { return previewing; }
}
