package com.cctv.live;

/** 测试版本标识：用于长测/截图时快速定位当前安装的是哪一版。
 *  版本号仍以 AndroidManifest 的 versionName（10.60-media3）为准，此处附加构建标签。 */
final class BuildInfo {
    /** 构建标签：VOD识别/三内核/无中央控件。修改后同步更新此值。 */
    static final String TAG = "10.60-media3 · vod-recog";

    private BuildInfo() {}
}
