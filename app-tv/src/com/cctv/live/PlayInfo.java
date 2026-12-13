package com.cctv.live;

/**
 * 当前播放链路的真实信息（由 LiveProxy 在锁定变体后回填）。
 * UI（覆盖层/设置）读这里显示「实际线路 + 实际分辨率」，而不是写死值。
 */
final class PlayInfo {
    private PlayInfo() {}

    static volatile String line = "";        // 线路名：BK·ali / BK·dtocnc / 官网H5E
    static volatile String quality = "";     // 实际档位标签：1080P / 720P / 576P / 480P / 360P
    static volatile boolean bk = false;      // 是否 BK 明文通道

    static void set(String lineName, String qualityLabel, boolean isBk) {
        line = lineName == null ? "" : lineName;
        quality = qualityLabel == null ? "" : qualityLabel;
        bk = isBk;
    }

    static void reset() { line = ""; quality = ""; bk = false; }

    /** 变体 URL → 实际分辨率标签（VDN 档位后缀）。 */
    static String qualityOfVariant(String url) {
        if (url == null) return "";
        if (url.indexOf("BR=fhd") >= 0 || url.indexOf("_fhd") >= 0 || url.indexOf("1920") >= 0) return "1080P";
        if (url.indexOf("_td") >= 0 || url.indexOf("BR=td") >= 0 || url.indexOf("1280x720") >= 0) return "720P";
        if (url.indexOf("_ud") >= 0 || url.indexOf("BR=ud") >= 0) return "576P";
        if (url.indexOf("_hd") >= 0 || url.indexOf("BR=hd") >= 0) return "480P";
        if (url.indexOf("_md") >= 0 || url.indexOf("BR=md") >= 0) return "360P";
        return "";
    }
}
