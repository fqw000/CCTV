#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
H5E 解密内核（纯 Python 移植自已验证的 Java/C++ 版本）

央视直播 H5E 是 H.264 NAL 层载荷加密（非标准 HLS AES-128）：
  - type5 (IDR): TEA-16，key@NAL[5:21]
  - type1 (P/B): 4 字节 G 变换 + header flip mask
  - 起点 RBSP[32]，EPB(00 00 03) 网格对齐 + 去 03
  - stride 由 wasm oracle 拟合的决策树给出
  - MPEG-TS：按 video PID 收集 PES，逐 NAL 解密，AF stuffing 吸收长度收缩

严格保持 32 位无符号语义，与 Java 内核字节级一致。
仅供学习与本地播放研究使用。
"""
MASK = 0xFFFFFFFF

# ==================== stride 决策树（wasm oracle 拟合） ====================

# ==================== stride 求解（round4/5/6 实测结论） ====================
#
# 旧版 wasm oracle 拟合的两棵决策树在现网流上会系统性判错（近半数频道无解），
# 已废弃。实测结论：
#   - type1(P/B)：stride 恒 224（f1 闭式 / 决策树 / B 帧区分均无改善，224 即最优）
#   - type5(IDR)：约 75% 可由 key[0]&3==3 闭式算出（key[3]>=128 取 key[3] 否则 256）
#   - type5(IDR) 其余 25%（key[0]&3 != 3）无闭式：用「方向性 ratio」判据 + ffmpeg
#     解码反馈盲试（128~256 共 129 候选），结果按 key16 缓存；无 ffmpeg 时退回
#     BASE 默认（m=0->160 / m=1->192 / m=2->224，命中率低，非 m=3 会花屏）。

_IDR_STRIDE_CACHE = {}   # key16hex -> stride（跨分片/跨请求复用）
BLIND_IDR = True         # 是否对非 m=3 IDR 做盲试（需 ffmpeg）
_HAS_FFMPEG = None


def has_ffmpeg():
    global _HAS_FFMPEG
    if _HAS_FFMPEG is None:
        try:
            import shutil
            _HAS_FFMPEG = shutil.which('ffmpeg') is not None
        except Exception:
            _HAS_FFMPEG = False
    return _HAS_FFMPEG


def live_type1_stride(nal):
    return 224


def idr_key_hex(nal, length):
    r2e = build_rbsp_map(nal, length)
    if len(r2e) < 21:
        return None
    return bytes(nal[r2e[5 + b]] for b in range(16)).hex()


def live_type5_stride(nal, length):
    k0 = nal[5] & 255
    k3 = nal[8] & 255
    m = k0 & 3
    if m == 3:
        return k3 if k3 >= 128 else 256
    key = idr_key_hex(nal, length)
    if key and key in _IDR_STRIDE_CACHE:
        return _IDR_STRIDE_CACHE[key]
    return {0: 160, 1: 192, 2: 224}.get(m, 224)

# ==================== TEA-16 ====================

def le32(b, o):
    return (b[o] & 255) | ((b[o + 1] & 255) << 8) | ((b[o + 2] & 255) << 16) | ((b[o + 3] & 255) << 24)


def put_le32(b, o, v):
    b[o] = v & 255
    b[o + 1] = (v >> 8) & 255
    b[o + 2] = (v >> 16) & 255
    b[o + 3] = (v >> 24) & 255


def tea_decrypt_block(out, out_off, inp, in_off, key):
    v0 = le32(inp, in_off)
    v1 = le32(inp, in_off + 4)
    k0, k1, k2, k3 = le32(key, 0), le32(key, 4), le32(key, 8), le32(key, 12)
    delta = 0x9E3779B9
    s = (delta * 16) & MASK
    for _ in range(16):
        t1 = ((((v0 << 4) & MASK) + k2) & MASK) ^ ((v0 + s) & MASK) ^ (((v0 >> 5) + k3) & MASK)
        v1 = (v1 - t1) & MASK
        t0 = ((((v1 << 4) & MASK) + k0) & MASK) ^ ((v1 + s) & MASK) ^ (((v1 >> 5) + k1) & MASK)
        v0 = (v0 - t0) & MASK
        s = (s - delta) & MASK
    put_le32(out, out_off, v0)
    put_le32(out, out_off + 4, v1)

# ==================== RBSP/EPB 网格 ====================

K_GRID_TAIL_GUARD = 17
K_TYPE1_MIN_LEN = 129


def build_rbsp_map(nal, length):
    """rbsp index -> ebsp index"""
    tmp = []
    i = 0
    while i < length:
        if i + 2 < length and nal[i] == 0 and nal[i + 1] == 0 and nal[i + 2] == 3:
            tmp.append(i); tmp.append(i + 1); i += 3
        else:
            tmp.append(i); i += 1
    return tmp


def collect_epb(nal, length):
    if nal is None or length < 3:
        return []
    out = []
    for i in range(length - 2):
        if nal[i] == 0 and nal[i + 1] == 0 and nal[i + 2] == 3:
            out.append(i)
    return out


def drop_epb03(nal, length, epbs):
    """从后往前删除每个 EPB 的 0x03，返回新长度（原地）"""
    nlen = length
    for e in reversed(epbs):
        if e + 2 >= nlen:
            continue
        nal[e + 2:nlen - 1] = nal[e + 3:nlen]
        nlen -= 1
    return nlen

# ==================== type1 G 变换 ====================

def type1_fbit(W):
    w0 = W & 1
    w8 = (W >> 8) & 1
    w15 = (W >> 15) & 1
    w19 = (W >> 19) & 1
    w25 = (W >> 25) & 1
    w30 = (W >> 30) & 1
    w31 = (W >> 31) & 1
    t = w0 | w8
    return (w31 ^ w15 ^ t ^ (w8 & w19) ^ (w25 & (w0 ^ w19))
            ^ (w0 & (1 ^ w8) & w30) ^ ((1 ^ w0) & w19 & w30)
            ^ (w25 & w30 & (w8 ^ w19))) & 1


def type1_is_bstep(s):
    return s in (2, 8, 9, 10)


def type1_flip_mask(hdr):
    b0, b1, b2 = hdr[0] & 255, hdr[1] & 255, hdr[2] & 255
    m = 0
    if b0 == 0x01 and b1 == 0xA8:
        if (b2 >> 7) & 1: m |= 1 << 0
        if (b2 >> 6) & 1: m |= 1 << 1
        if (1 ^ ((b2 >> 5) & 1)): m |= 1 << 2
        if (b2 >> 4) & 1: m |= 1 << 3
        if (b2 >> 3) & 1: m |= 1 << 4
        if (b2 >> 1) & 1: m |= 1 << 6
        if b2 & 1: m |= 1 << 7
        m |= 1 << 9; m |= 1 << 12
        return m & 0xFFFF
    if b0 == 0x61:
        if (b2 >> 1) & 1: m |= 1 << 0
        if b2 & 1: m |= 1 << 1
        if (1 ^ ((b2 >> 5) & 1)): m |= 1 << 2
        if (b2 >> 3) & 1: m |= 1 << 4
        if (b2 >> 2) & 1: m |= 1 << 5
        if (b2 >> 1) & 1: m |= 1 << 6
        if b2 & 1: m |= 1 << 7
        if (b2 >> 3) & 1: m |= 1 << 14
        if (b2 >> 2) & 1: m |= 1 << 15
        return m & 0xFFFF
    if (b0 & 0x1F) == 1 and (b1 & 0xF0) == 0x90:
        t = (b1 >> 2) & 1
        if (b2 >> 7) & 1: m |= 1 << 0
        if (b2 >> 6) & 1: m |= 1 << 1
        s2 = (b0 & 1) ^ ((b2 >> 5) & 1)
        if t == 0:
            s2 = 1 ^ ((b2 >> 5) & 1)
        if s2: m |= 1 << 2
        if (b2 >> 4) & 1: m |= 1 << 3
        if (b2 >> 3) & 1: m |= 1 << 4
        if (b2 >> 2) & 1: m |= 1 << 5
        if (b2 >> 1) & 1: m |= 1 << 6
        if b2 & 1: m |= 1 << 7
        if t != 0:
            if b0 & 1:
                m |= 1 << 9; m |= 1 << 10; m |= 1 << 11; m |= 1 << 12; m |= 1 << 14
            m |= 1 << 13
        else:
            m |= 1 << 9; m |= 1 << 10; m |= 1 << 11; m |= 1 << 12; m |= 1 << 14
        if b1 & 1: m |= 1 << 15
        return m & 0xFFFF
    if b0 == 0x41 and b1 == 0x88:
        if (b2 >> 7) & 1: m |= 1 << 0
        if (b2 >> 6) & 1: m |= 1 << 1
        if (1 ^ ((b2 >> 5) & 1)): m |= 1 << 2
        if (b2 >> 4) & 1: m |= 1 << 3
        if (b2 >> 3) & 1: m |= 1 << 4
        if (b2 >> 2) & 1: m |= 1 << 5
        if (b2 >> 1) & 1: m |= 1 << 6
        if b2 & 1: m |= 1 << 7
        m |= 1 << 9; m |= 1 << 10; m |= 1 << 12
        if b1 & 1: m |= 1 << 15
        return m & 0xFFFF
    return 0


def type1_gflips(X, Y, flip_mask):
    W = (X & 0xFFFF) | ((Y & 0xFFFF) << 16)
    P1 = 0
    for s in range(16):
        fv = type1_fbit(W) ^ ((flip_mask >> s) & 1)
        b = fv ^ (1 if type1_is_bstep(s) else 0)
        P1 |= b << (15 - s)
        W = ((W << 1) | b) & MASK
    return P1 & 0xFFFF


def type1_decrypt_block_nal(blk, hdr, flip_mask):
    X = (blk[0] & 255) | ((blk[1] & 255) << 8)
    Y = (blk[2] & 255) | ((blk[3] & 255) << 8)
    P1 = type1_gflips(X, Y, flip_mask)
    blk[0] = P1 & 255
    blk[1] = (P1 >> 8) & 255
    blk[2] = X & 255
    blk[3] = (X >> 8) & 255

# ==================== NAL 解密 ====================

def decrypt_type5_live(nal, length, stride):
    if length < 21 or stride < 8:
        return length
    epbs = collect_epb(nal, length)
    r2e = build_rbsp_map(nal, length)
    rbsp_len = len(r2e)
    if rbsp_len < 21:
        return length
    key = bytearray(16)
    for b in range(16):
        key[b] = nal[r2e[5 + b]]
    any_cell = False
    k = 0
    while True:
        o = 32 + k * stride
        if o + K_GRID_TAIL_GUARD > rbsp_len or o + 8 > rbsp_len:
            break
        tmp = bytearray(8)
        for b in range(8):
            tmp[b] = nal[r2e[o + b]]
        tea_decrypt_block(tmp, 0, tmp, 0, key)
        for b in range(8):
            nal[r2e[o + b]] = tmp[b]
        any_cell = True
        k += 1
    if len(epbs) == 0 or not any_cell:
        return length
    return drop_epb03(nal, length, epbs)


def decrypt_type1_new(nal, length, stride):
    if stride < 4 or length < K_TYPE1_MIN_LEN:
        return length
    hdr = bytearray(nal[0:3])
    flip_mask = type1_flip_mask(hdr)
    epbs = collect_epb(nal, length)
    r2e = build_rbsp_map(nal, length)
    rbsp_len = len(r2e)
    k = 0
    while True:
        o = 32 + k * stride
        if o + K_GRID_TAIL_GUARD > rbsp_len or o + 4 > rbsp_len:
            break
        blk = bytearray([nal[r2e[o]], nal[r2e[o + 1]], nal[r2e[o + 2]], nal[r2e[o + 3]]])
        type1_decrypt_block_nal(blk, hdr, flip_mask)
        nal[r2e[o]] = blk[0]; nal[r2e[o + 1]] = blk[1]
        nal[r2e[o + 2]] = blk[2]; nal[r2e[o + 3]] = blk[3]
        k += 1
    if len(epbs) == 0:
        return length
    return drop_epb03(nal, length, epbs)


def on_nal(nal_buf, length):
    """解密单个 NAL（原地），返回新长度。nal_buf[:length] 为 NAL 内容（含头字节）"""
    if length < 1:
        return length
    ntype = nal_buf[0] & 0x1F
    if ntype == 5:
        S = live_type5_stride(nal_buf, length)
        if S >= 8:
            return decrypt_type5_live(nal_buf, length, S)
        return length
    if ntype == 1:
        if length < K_TYPE1_MIN_LEN:
            return length
        S = live_type1_stride(nal_buf)
        if S >= 4:
            return decrypt_type1_new(nal_buf, length, S)
        return length
    return length

# ==================== TS 层 PES 重组 ====================

def expand_af_steal(data, length, pkt_off, need):
    if need == 0 or pkt_off + 188 > length:
        return 0
    afc = (data[pkt_off + 3] & 0x30) >> 4
    if afc == 1:
        if need < 1:
            return 0
        af_len = need - 1
        if af_len > 182:
            af_len = 182
        steal = 1 + af_len
        old = bytearray(data[pkt_off + 4:pkt_off + 4 + 184])
        data[pkt_off + 3] = ((data[pkt_off + 3] & 0xCF) | 0x30) & 255
        data[pkt_off + 4] = af_len & 255
        if af_len > 0:
            data[pkt_off + 5] = 0x00
            for i in range(1, af_len):
                data[pkt_off + 5 + i] = 0xFF
        new_pl = 184 - steal
        data[pkt_off + 5 + af_len:pkt_off + 5 + af_len + new_pl] = old[:new_pl]
        return steal
    if afc == 2 or afc == 3:
        af_len = data[pkt_off + 4] & 255
        pi = 5 + af_len
        if pi >= 188:
            return 0
        old_pl = 188 - pi
        add = need if need < old_pl else old_pl
        if add == 0:
            return 0
        if af_len + add > 182:
            add = 182 - af_len
            if add == 0:
                return 0
        new_af_len = af_len + add
        old = bytearray(data[pkt_off + pi:pkt_off + pi + old_pl])
        for i in range(add):
            data[pkt_off + 5 + af_len + i] = 0xFF
        data[pkt_off + 4] = new_af_len & 255
        new_pl = old_pl - add
        data[pkt_off + 5 + new_af_len:pkt_off + 5 + new_af_len + new_pl] = old[:new_pl]
        if new_pl == 0:
            data[pkt_off + 3] = ((data[pkt_off + 3] & 0xCF) | 0x20) & 255
        else:
            data[pkt_off + 3] = ((data[pkt_off + 3] & 0xCF) | 0x30) & 255
        return add
    return 0


class TsCtx:
    def __init__(self, data):
        self.data = data
        self.pes = bytearray()
        self.spans = []   # [pkt_off, payload_start, payload_len]
        self.nal_count = [0]


def _flush(c):
    pes_arr = bytes(c.pes)
    if len(pes_arr) == 0:
        return
    base_skip = 0
    if len(pes_arr) >= 9 and pes_arr[0] == 0 and pes_arr[1] == 0 and pes_arr[2] == 1:
        base_skip = 9 + (pes_arr[8] & 255)
    if base_skip > len(pes_arr):
        c.pes = bytearray(); c.spans = []; return
    pes_hdr = bytearray(pes_arr[:base_skip])
    es = bytearray(pes_arr[base_skip:])

    starts = []
    i = 0
    es_len = len(es)
    while i + 3 < es_len:
        if i + 4 <= es_len and es[i] == 0 and es[i + 1] == 0 and es[i + 2] == 0 and es[i + 3] == 1:
            starts.append([i, 4]); i += 4
        elif es[i] == 0 and es[i + 1] == 0 and es[i + 2] == 1:
            starts.append([i, 3]); i += 3
        else:
            i += 1

    new_es = bytearray()
    cursor = 0
    for idx, (pos, sc) in enumerate(starts):
        end = starts[idx + 1][0] if idx + 1 < len(starts) else es_len
        if cursor < pos:
            new_es += es[cursor:pos]
        new_es += es[pos:pos + sc]
        if pos + sc >= end:
            cursor = end; continue
        nal = bytearray(es[pos + sc:end])
        nlen = on_nal(nal, len(nal))
        c.nal_count[0] += 1
        new_es += nal[:nlen]
        cursor = end
    if cursor < es_len:
        new_es += es[cursor:]

    new_pes = bytearray(pes_hdr) + new_es
    # 解密去掉 EPB 后 ES 变短：同步更新 PES_packet_length（若原本非 0）
    if len(pes_hdr) >= 6 and pes_hdr[0] == 0 and pes_hdr[1] == 0 and pes_hdr[2] == 1:
        old_len = ((pes_hdr[4] & 255) << 8) | (pes_hdr[5] & 255)
        if old_len > 0:
            new_len = len(new_pes) - 6
            if 0 < new_len <= 0xFFFF:
                new_pes[4] = (new_len >> 8) & 255
                new_pes[5] = new_len & 255

    capacity = sum(sp[2] for sp in c.spans)
    if capacity > len(new_pes):
        remaining = capacity - len(new_pes)
        for k in range(len(c.spans) - 1, -1, -1):
            if remaining <= 0:
                break
            got = expand_af_steal(c.data, len(c.data), c.spans[k][0], remaining)
            remaining -= got
        ns = []
        for sp in c.spans:
            pkt_off = sp[0]
            afc = (c.data[pkt_off + 3] & 0x30) >> 4
            if afc == 0 or afc == 2:
                continue
            pi = 4 if afc == 1 else (5 + (c.data[pkt_off + 4] & 255))
            if pi >= 188:
                continue
            ns.append([pkt_off, pi, 188 - pi])
        c.spans = ns

    off = 0
    for sp in c.spans:
        pkt_off, pi, pl = sp
        chunk = len(new_pes) - off if off < len(new_pes) else 0
        if chunk > pl:
            chunk = pl
        if chunk > 0:
            c.data[pkt_off + pi:pkt_off + pi + chunk] = new_pes[off:off + chunk]
        if chunk < pl:
            c.data[pkt_off + pi + chunk:pkt_off + pi + pl] = bytearray([0xFF] * (pl - chunk))
        off += pl
    c.pes = bytearray()
    c.spans = []


def decrypt_ts_inplace(data, vpid, blind=None):
    """解密整段 TS（原地修改 bytearray），返回处理的 NAL 数。

    blind: 是否对非 m=3 的 IDR 做 stride 盲试（默认取全局 BLIND_IDR；
           仅在 ffmpeg 可用时生效）。盲试结果按 key16 缓存，同 key 复用。
    """
    if data is None or len(data) < 188:
        return 0
    if (BLIND_IDR if blind is None else blind) and has_ffmpeg():
        prescan_idr_strides(data, vpid)
    c = TsCtx(data)
    length = len(data)
    for off in range(0, length - 188 + 1, 188):
        if data[off] != 0x47:
            continue
        pid = ((data[off + 1] & 0x1F) << 8) | (data[off + 2] & 255)
        if pid != vpid:
            continue
        pusi = (data[off + 1] & 0x40) != 0
        afc = (data[off + 3] & 0x30) >> 4
        if afc == 0 or afc == 2:
            continue
        pi = 4 if afc == 1 else (5 + (data[off + 4] & 255))
        if pi >= 188:
            continue
        payload_len = 188 - pi
        if pusi:
            _flush(c)
        c.pes += data[off + pi:off + pi + payload_len]
        c.spans.append([off, pi, payload_len])
    _flush(c)
    return c.nal_count[0]


def detect_video_pid(d):
    """自动从 PMT 检测视频 PID，失败返回 0x100"""
    try:
        pat_off = -1
        for off in range(0, len(d) - 188 + 1, 188):
            if d[off] == 0x47:
                pid = ((d[off + 1] & 0x1F) << 8) | (d[off + 2] & 255)
                if pid == 0:
                    pat_off = off; break
        if pat_off < 0:
            return 0x100
        off = 4
        afc = (d[pat_off + 3] & 0x30) >> 4
        if afc == 2 or afc == 3:
            off += 1 + (d[pat_off + 4] & 255)
        t = pat_off + off
        t += 1 + (d[t] & 255)
        pmt_pid = ((d[t + 10] & 0x1F) << 8) | (d[t + 11] & 255)
        pmt_off = -1
        for o in range(0, len(d) - 188 + 1, 188):
            if d[o] == 0x47:
                pid = ((d[o + 1] & 0x1F) << 8) | (d[o + 2] & 255)
                if pid == pmt_pid:
                    pmt_off = o; break
        if pmt_off < 0:
            return 0x100
        off = 4
        afc = (d[pmt_off + 3] & 0x30) >> 4
        if afc == 2 or afc == 3:
            off += 1 + (d[pmt_off + 4] & 255)
        t = pmt_off + off
        t += 1 + (d[t] & 255)
        sec_len = ((d[t + 1] & 0x0F) << 8) | (d[t + 2] & 255)
        pi_len = ((d[t + 10] & 0x0F) << 8) | (d[t + 11] & 255)
        k = 12 + pi_len
        while k < sec_len + 3 and k + 5 < 188:
            stype = d[t + k] & 255
            ep = ((d[t + k + 1] & 0x1F) << 8) | (d[t + k + 2] & 255)
            es_len = ((d[t + k + 3] & 0x0F) << 8) | (d[t + k + 4] & 255)
            if stype == 0x1B:
                return ep
            k += 5 + es_len
    except Exception:
        return 0x100
    return 0x100


# ==================== 非 m=3 IDR stride 盲试（round6 方向性 ratio 判据） ====================
#
# 判据：正确 stride 解出的 IDR 是自然画面——水平/垂直梯度均衡（gx≈gy，ratio≈1）
# 且能量大；条纹花屏强烈各向异性（ratio>>1）；黑屏能量≈0。
# score = energy / (1 + |ratio-1|*3)。用 ffmpeg 子进程解码 + scale 到 128x72 灰度，
# 128~256 共 129 候选，并发 16。与 verify-h5e.js 逻辑一致。

def _annexb(n):
    return b'\x00\x00\x00\x01' + bytes(n)


def ffmpeg_decode_gray(h264_bytes, timeout=8):
    """ffmpeg 解码 1 帧到 128x72 灰度，返回 (gray_bytes, err_str)。"""
    import subprocess
    try:
        p = subprocess.Popen(
            ['ffmpeg', '-v', 'error', '-f', 'h264', '-i', 'pipe:0',
             '-frames:v', '1', '-vf', 'scale=128:72',
             '-f', 'rawvideo', '-pix_fmt', 'gray', 'pipe:1'],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        out, err = p.communicate(h264_bytes, timeout=timeout)
        return out, err.decode('utf-8', 'replace')
    except Exception as e:
        return b'', str(e)


def gxgy_score(gray, w=128, h=72):
    """方向性 + 能量打分。灰度不足一帧返回 -1。"""
    if not gray or len(gray) < w * h:
        return -1.0
    gx = 0
    gy = 0
    n = 0
    for y in range(h):
        row = y * w
        for x in range(w - 1):
            gx += abs(gray[row + x + 1] - gray[row + x])
            n += 1
    for y in range(h - 1):
        r = y * w
        r2 = (y + 1) * w
        for x in range(w):
            gy += abs(gray[r2 + x] - gray[r + x])
    gx /= n
    gy /= n
    ratio = max(gx, gy) / min(gx, gy) if min(gx, gy) > 0 else 99.0
    energy = gx + gy
    return energy / (1.0 + abs(ratio - 1.0) * 3.0)


def blind_idr_stride(sps, pps, idr, concurrency=16):
    """对单个非 m=3 IDR 盲试 stride，返回最优 S（失败退回 224）。"""
    from concurrent.futures import ThreadPoolExecutor
    best = {'S': 224, 'score': -1.0}

    def worker(S):
        c = bytearray(idr)
        nl = decrypt_type5_live(c, len(c), S)
        h264 = _annexb(sps) + _annexb(pps) + _annexb(c[:nl])
        gray, err = ffmpeg_decode_gray(h264)
        score = gxgy_score(gray) if 'error' not in err else -1.0
        return S, score

    with ThreadPoolExecutor(max_workers=concurrency) as ex:
        for S, score in ex.map(worker, range(128, 257)):
            if score > best['score']:
                best = {'S': S, 'score': score}
    return best['S'] if best['score'] > 0 else 224


def extract_nals(data, vpid):
    """从 TS 提取视频 NAL（只读，不解密），返回 {sps, pps, idrs} 列表。"""
    nals = []
    pes = bytearray()

    def flush():
        nonlocal pes
        if len(pes) == 0:
            return
        pes_arr = bytes(pes)
        base_skip = 0
        if len(pes_arr) >= 9 and pes_arr[0] == 0 and pes_arr[1] == 0 and pes_arr[2] == 1:
            base_skip = 9 + pes_arr[8]
        if base_skip > len(pes_arr):
            pes = bytearray()
            return
        es = pes_arr[base_skip:]
        i = 0
        while i + 3 < len(es):
            sc = 0
            if i + 4 <= len(es) and es[i:i + 4] == b'\x00\x00\x00\x01':
                sc = 4
            elif es[i:i + 3] == b'\x00\x00\x01':
                sc = 3
            if sc == 0:
                i += 1
                continue
            j = i + sc
            next_pos = -1
            while j + 2 < len(es):
                if es[j:j + 3] == b'\x00\x00\x01':
                    next_pos = j
                    break
                if j + 3 < len(es) and es[j:j + 4] == b'\x00\x00\x00\x01':
                    next_pos = j
                    break
                j += 1
            end = next_pos if next_pos >= 0 else len(es)
            nals.append(bytes(es[i + sc:end]))
            i = end
        pes = bytearray()

    length = len(data)
    for off in range(0, length - 188 + 1, 188):
        if data[off] != 0x47:
            continue
        pid = ((data[off + 1] & 0x1F) << 8) | (data[off + 2] & 255)
        if pid != vpid:
            continue
        pusi = (data[off + 1] & 0x40) != 0
        afc = (data[off + 3] & 0x30) >> 4
        if afc == 0 or afc == 2:
            continue
        pi = 4 if afc == 1 else (5 + (data[off + 4] & 255))
        if pi >= 188:
            continue
        payload_len = 188 - pi
        if pusi:
            flush()
        pes += data[off + pi:off + pi + payload_len]
    flush()

    sps = []
    pps = []
    idrs = []
    for n in nals:
        t = n[0] & 0x1F
        if t == 7:
            sps.append(n)
        elif t == 8:
            pps.append(n)
        elif t == 5:
            idrs.append(n)
    return {'sps': sps, 'pps': pps, 'idrs': idrs}


def prescan_idr_strides(data, vpid):
    """预扫描分片，对非 m=3 的 IDR 盲试 stride 并写入全局缓存。返回解决数。"""
    if not isinstance(vpid, int) or vpid <= 0:
        return 0
    info = extract_nals(data, vpid)
    sps, pps, idrs = info['sps'], info['pps'], info['idrs']
    if not sps or not pps or not idrs:
        return 0
    solved = 0
    for idr in idrs:
        if len(idr) < 9:
            continue
        m = idr[5] & 3
        if m == 3:
            continue  # 闭式，无需盲试
        key = idr_key_hex(idr, len(idr))
        if not key or key in _IDR_STRIDE_CACHE:
            continue
        S = blind_idr_stride(sps[0], pps[0], idr)
        if S >= 8:
            _IDR_STRIDE_CACHE[key] = S
            solved += 1
    return solved
