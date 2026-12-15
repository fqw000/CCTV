package com.cctv.live;

import android.util.Log;

/**
 * 极简诊断通道。
 *
 * 电视上没法 attach 调试器，用户能提供的只有 logcat 和一张屏幕照片，
 * 所以这里做两件事：
 *   1. 每条状态/异常同时写 Log.i("CCTV", …) 和 System.out（`*:S` 的过滤里也留有 System.out:V 就能抓到）；
 *   2. 把最后一条错误留在内存里，播放器 HUD 直接画在屏幕上——用户拍张照我们就知道卡在哪一步。
 */
final class Diag {
    private Diag() {}

    static volatile String where = "";   // 当前处于哪一步
    static volatile String err = "";     // 最后一条错误（空 = 正常）
    /** V10.26：err 是否来自可恢复的试探失败。此类错误在成功推片后自动清除，
     *  避免"分片试探失败但换一种取法就成功"的 418 常驻成"信号中断"。 */
    static volatile boolean errTransient = false;
    static volatile String src = "";     // 当前线路 host / 协议
    static volatile long bytes = 0;      // 已推给播放器的字节数
    static volatile int segs = 0;        // 已推送分片数
    /** V10.27：调试总开关。关闭后诊断行不再上屏，logcat 仍保留以便排障。 */
    static volatile boolean uiEnabled = true;

    static void log(String s) {
        Log.i("CCTV", s);
        System.out.println("CCTV| " + s);
    }

    static void step(String s) {
        where = s;
        log("· " + s);
    }

    static void fail(String at, Throwable t) {
        String msg = t == null ? "未知错误" : (t.getClass().getSimpleName()
                + (t.getMessage() == null ? "" : ": " + t.getMessage()));
        // V10.39：换台/重连/直连失败时播放器会断开本地代理写流，抛 broken pipe /
        // connection reset / socket closed。这是正常结束信号，不是取流故障；
        // 若写进 err 会让"正在正常播放"的页面误报"信号中断"黑遮罩。
        String low = msg.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("broken pipe") || low.contains("connection reset")
                || low.contains("connection aborted") || low.contains("socket closed")
                || low.contains("socket is closed")) {
            log("· 播放端断开（" + msg + "），忽略");
            return;
        }
        err = at + " → " + msg;
        errTransient = false;
        log("✗ " + err);
        if (t != null) t.printStackTrace(System.out);
    }

    /** 可恢复的试探失败：同样写 HUD，但打上标记，成功推片后自动撤销。 */
    static void failTransient(String at, Throwable t) {
        fail(at, t);
        errTransient = true;
    }

    /** 推流已恢复：撤销试探类错误。真实故障（errTransient=false）不受影响。 */
    static void clearTransientErr() {
        if (errTransient) err = "";
        errTransient = false;
    }

    static void drop(Throwable t) {
        if (t != null) t.printStackTrace(System.out);
    }

    static void reset() {
        err = "";
        errTransient = false;
        where = "";
        src = "";
        bytes = 0;
        segs = 0;
    }

    /** HUD 上显示的一行：有错报错，没错报进度；调试关闭时完全不显示。 */
    static String line() {
        if (!uiEnabled) return "";
        if (err != null && err.length() > 0) return "✗ " + err;
        if (where != null && where.length() > 0) return where;
        return "";
    }

    /** 失败遮罩的错误文本：调试关闭时只保留简要回显。 */
    static String errorText() {
        if (err == null || err.length() == 0) return "";
        return uiEnabled ? err : "取流失败，请换台或重新连接";
    }
}
