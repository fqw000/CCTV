#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
TS 时间戳重写：严格逐行移植自 APK 的 H5e.retimestampTs / tsRead33 /
tsWrite33 / tsReadPcr / tsWritePcr（Java 版本已在该工程验证）。

作用：把 CCTV 直播流的绝对 PCR/PTS/DTS(约 57500~69500 秒) 平移到
从 2 秒起步的小基准。MiPlayer/Amlogic 用绝对时间戳对齐墙钟会判定
所有帧"迟到"而持续丢帧 —— 这正是"只有声音 / 卡首帧"的根因。

跨分片共用同一个 base（base_holder[0]），保证时间轴连续不回跳。
不改变任何帧的相对时序 / 音画同步。
"""
TS_PTS_MASK = 0x1FFFFFFFF  # 33 bit


def ts_read33(b, o):
    return (((b[o] >> 1) & 0x07) << 30) \
         | ((b[o + 1] & 0xFF) << 22) \
         | (((b[o + 2] >> 1) & 0x7F) << 15) \
         | ((b[o + 3] & 0xFF) << 7) \
         | ((b[o + 4] >> 1) & 0x7F)


def ts_write33(b, o, v, prefix):
    v &= TS_PTS_MASK
    b[o]     = ((prefix << 4) | (((v >> 30) & 0x07) << 1) | 1) & 0xFF
    b[o + 1] = (v >> 22) & 0xFF
    b[o + 2] = ((((v >> 15) & 0x7F) << 1) | 1) & 0xFF
    b[o + 3] = (v >> 7) & 0xFF
    b[o + 4] = (((v & 0x7F) << 1) | 1) & 0xFF


def ts_read_pcr(b, o):
    return ((b[o] & 0xFF) << 25) \
         | ((b[o + 1] & 0xFF) << 17) \
         | ((b[o + 2] & 0xFF) << 9) \
         | ((b[o + 3] & 0xFF) << 1) \
         | ((b[o + 4] >> 7) & 1)


def ts_write_pcr(b, o, v):
    v &= TS_PTS_MASK
    ext_msb = b[o + 4] & 1  # 保留原 extension 最高位
    b[o]     = (v >> 25) & 0xFF
    b[o + 1] = (v >> 17) & 0xFF
    b[o + 2] = (v >> 9) & 0xFF
    b[o + 3] = (v >> 1) & 0xFF
    b[o + 4] = (((v & 1) << 7) | 0x7E | ext_msb) & 0xFF


def retimestamp_ts(data, base_holder):
    """
    data: bytearray, 一个分片(188*N 字节)
    base_holder: [int], 跨分片共享；<0 时从本分片最小 PTS 建立基准
    """
    if data is None or len(data) < 188:
        return
    n = len(data)
    if base_holder[0] < 0:
        mn = None
        for o in range(0, n - 188 + 1, 188):
            if data[o] != 0x47:
                continue
            afc = (data[o + 3] & 0x30) >> 4
            if (afc & 1) == 0:
                continue
            p = o + 4
            if (afc & 2) != 0:
                if p >= o + 188:
                    continue
                p += 1 + data[p]
            if p + 14 > o + 188:
                continue
            if data[p] != 0 or data[p + 1] != 0 or data[p + 2] != 1:
                continue
            f = (data[p + 7] >> 6) & 0xFF
            if f == 2 or f == 3:
                v = ts_read33(data, p + 9)
                if mn is None or v < mn:
                    mn = v
        if mn is None or mn > (1 << 33):
            return
        base = mn - 2 * 90000  # 2 秒起步余量
        if base < 0:
            base = 0
        base_holder[0] = base

    base = base_holder[0]
    for o in range(0, n - 188 + 1, 188):
        if data[o] != 0x47:
            continue
        afc = (data[o + 3] & 0x30) >> 4
        p = o + 4
        if (afc & 2) != 0:
            if p >= o + 188:
                continue
            af_len = data[p]
            if p + 1 + af_len > o + 188:
                continue
            if af_len >= 7 and (data[p + 1] & 0x10) != 0:
                pcr = ts_read_pcr(data, p + 2)
                ts_write_pcr(data, p + 2, (pcr - base) & TS_PTS_MASK)
            p += 1 + af_len
        if (afc & 1) == 0:
            continue
        if p + 9 > o + 188:
            continue
        if data[p] != 0 or data[p + 1] != 0 or data[p + 2] != 1:
            continue
        f = (data[p + 7] >> 6) & 0xFF
        if f == 2 and p + 14 <= o + 188:
            pts = ts_read33(data, p + 9)
            ts_write33(data, p + 9, (pts - base) & TS_PTS_MASK, 0x2)
        elif f == 3 and p + 19 <= o + 188:
            pts = ts_read33(data, p + 9)
            dts = ts_read33(data, p + 14)
            ts_write33(data, p + 9, (pts - base) & TS_PTS_MASK, 0x3)
            ts_write33(data, p + 14, (dts - base) & TS_PTS_MASK, 0x1)
