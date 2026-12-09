#!/usr/bin/env python3
"""用 wasm oracle 对拍结果拟合直播 H5E 的 stride。"""
import json, collections, sys, itertools

BASE = '/root/.codebuddy/artifact/2f8a7d30-9c21-4f0b-1d91-b59374dc3000/'
MASK32 = 0xffffffff

def fbit(W):
    w0 = W & 1; w8 = (W >> 8) & 1; w15 = (W >> 15) & 1
    w19 = (W >> 19) & 1; w25 = (W >> 25) & 1
    w30 = (W >> 30) & 1; w31 = (W >> 31) & 1
    t = w0 | w8
    return (w31 ^ w15 ^ t ^ (w8 & w19) ^ (w25 & (w0 ^ w19))
            ^ (w0 & (1 ^ w8) & w30) ^ ((1 ^ w0) & w19 & w30)
            ^ (w25 & w30 & (w8 ^ w19))) & 1

BSTEP = {2, 8, 9, 10}

def cpp_mask(h):
    b0, b1, b2 = h
    m = 0
    def st(s):
        nonlocal m
        m |= 1 << s
    if b0 == 0x01 and b1 == 0xA8:
        if (b2 >> 7) & 1: st(0)
        if (b2 >> 6) & 1: st(1)
        if 1 ^ ((b2 >> 5) & 1): st(2)
        if (b2 >> 4) & 1: st(3)
        if (b2 >> 3) & 1: st(4)
        if (b2 >> 1) & 1: st(6)
        if (b2 & 1): st(7)
        st(9); st(12); return m
    if b0 == 0x61:
        if (b2 >> 1) & 1: st(0)
        if (b2 & 1): st(1)
        if 1 ^ ((b2 >> 5) & 1): st(2)
        if (b2 >> 3) & 1: st(4)
        if (b2 >> 2) & 1: st(5)
        if (b2 >> 1) & 1: st(6)
        if (b2 & 1): st(7)
        if (b2 >> 3) & 1: st(14)
        if (b2 >> 2) & 1: st(15)
        return m
    if (b0 & 0x1f) == 1 and (b1 & 0xf0) == 0x90:
        t = (b1 >> 2) & 1
        if (b2 >> 7) & 1: st(0)
        if (b2 >> 6) & 1: st(1)
        s2 = ((b0 >> 0) & 1) ^ ((b2 >> 5) & 1)
        if not t: s2 = 1 ^ ((b2 >> 5) & 1)
        if s2: st(2)
        if (b2 >> 4) & 1: st(3)
        if (b2 >> 3) & 1: st(4)
        if (b2 >> 2) & 1: st(5)
        if (b2 >> 1) & 1: st(6)
        if (b2 & 1): st(7)
        if t:
            if b0 & 1: st(9); st(10); st(11); st(12); st(14)
            st(13)
        else:
            st(9); st(10); st(11); st(12); st(14)
        if b1 & 1: st(15)
        return m
    return 0

def G(X, Y, mask):
    W = X | (Y << 16)
    P = 0
    for s in range(16):
        fv = fbit(W) ^ ((mask >> s) & 1)
        b = fv ^ (1 if s in BSTEP else 0)
        P |= b << (15 - s)
        W = ((W << 1) | b) & MASK32
    return P

def match_offsets(b, a, mask):
    """返回所有满足 type1 块变换的 offset（按字节对齐扫描）。"""
    hits = []
    n = min(len(b), len(a)) - 4
    for o in range(32, n + 1):
        X = b[o] | (b[o + 1] << 8)
        Y = b[o + 2] | (b[o + 3] << 8)
        P = G(X, Y, mask)
        if a[o] == (P & 0xff) and a[o + 1] == ((P >> 8) & 0xff) \
           and a[o + 2] == (X & 0xff) and a[o + 3] == ((X >> 8) & 0xff):
            hits.append(o)
    return hits

def tea_dec_block(ct, key):
    import struct
    v0, v1 = struct.unpack('<II', bytes(ct))
    k0, k1, k2, k3 = struct.unpack('<IIII', bytes(key))
    delta = 0x9E3779B9
    s = (delta * 16) & MASK32
    for _ in range(16):
        t1 = (((v0 << 4) & MASK32) + k2) ^ (v0 + s) ^ (((v0 >> 5) & MASK32) + k3)
        v1 = (v1 - t1) & MASK32
        t0 = (((v1 << 4) & MASK32) + k0) ^ (v1 + s) ^ (((v1 >> 5) & MASK32) + k1)
        v0 = (v0 - t0) & MASK32
        s = (s - delta) & MASK32
    return struct.pack('<II', v0, v1)

def main():
    pairs = json.load(open(BASE + 'oracle_pairs2_v2.json'))['out']
    rows = []
    for x in pairs:
        if x['type'] != 1 or x['diffCount'] == 0:
            continue
        b = bytes(v & 0xff for v in x['before'])
        a = bytes(v & 0xff for v in x['after'])
        mask = cpp_mask(b[:3])
        hits = match_offsets(b, a, mask)
        if len(hits) < 3:
            continue
        gaps = [hits[i + 1] - hits[i] for i in range(min(len(hits) - 1, 30))]
        # 取前 12 个 gap 的众数（越靠前越少 EPB 干扰）
        c = collections.Counter(gaps[:12])
        stride = c.most_common(1)[0][0]
        key = bytes(b[1:7])
        rows.append({
            'len': x['len'], 'hdr': b[:4].hex(), 'stride': stride,
            'key': key.hex(), 'hits': hits[:8], 'gaps': gaps[:12]
        })
    print('可用 type1 样本:', len(rows))
    for r in rows[:40]:
        print(r['hdr'], 'len', r['len'], 'stride', r['stride'], 'key', r['key'], 'gaps', r['gaps'][:6])

if __name__ == '__main__':
    main()
