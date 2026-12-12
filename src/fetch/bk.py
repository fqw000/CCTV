#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
BK 明文通道（移植自开源项目 ysp-live 的 bkliveinfo 取流逻辑）。

用 TEA 构造 cKey -> 向官方 bkliveinfo.ysp.cctv.cn 换取标准明文 HLS
播放列表。分片是未加密的 1080p TS（实测解码错误=0），VLC/TiviMate/
MiPlayer 都能直接流畅播放，彻底绕开 H5E 解密。

频道参数：name -> (cnlid, livepid, defn)
"""
import os
import time
import uuid
import base64
import struct
import urllib.request
import urllib.parse
import json

_CK_PLATFORM = 4330403
_CK_APPVER = 'V8.22.1035.3031'
_CK_TEA = bytes.fromhex('59b2f7cf725ef43c34fdd7c123411ed3')
_CK_GTEA = bytes.fromhex('110DBEC10C23E7D2E56A1CAD6914EF1B')
_CK_XOR = bytes([132, 46, 237, 8, 240, 102, 230, 234, 72, 180, 202, 169, 145, 237, 111, 243])
_CK_GXOR = bytes([179, 201, 83, 160, 105, 19, 173, 77])
_BK_H264 = base64.b64encode(b'H(30:1080,60:1080|30:1080,60:1080)').decode()
UA = 'qqlive'

# name -> (cnlid, livepid, defn)
CHANNELS = {
    'cctv1': ('2024078201', '600001859', 'fhd'),
    'cctv2': ('2024075401', '600001800', 'fhd'),
    'cctv3': ('2024068501', '600001801', 'fhd'),
    'cctv4': ('2029797101', '600001814', 'fhd'),
    'cctv5': ('2024078401', '600001818', 'fhd'),
    'cctv5plus': ('2024078001', '600001817', 'fhd'),
    'cctv6': ('2013693901', '600108442', 'fhd'),
    'cctv7': ('2024072001', '600004092', 'fhd'),
    'cctv8': ('2029793001', '600001803', 'fhd'),
    'cctvjilu': ('2024078601', '600004078', 'fhd'),
    'cctv10': ('2024078701', '600001805', 'fhd'),
    'cctv11': ('2027248701', '600001806', 'fhd'),
    'cctv12': ('2027248801', '600001807', 'fhd'),
    'cctv13': ('2029797201', '600001811', 'fhd'),
    'cctvchild': ('2027248901', '600001809', 'fhd'),
    'cctv15': ('2027249001', '600001815', 'fhd'),
    'cctv16': ('2027249101', '600098637', 'fhd'),
    'cctv17': ('2027249401', '600001810', 'fhd'),
    'cctv4k': ('2029810301', '600002264', 'fhd'),
    'cctv8k': ('2026774101', '600156816', 'fhd'),
    'cgtn': ('2024181701', '600014550', 'fhd'),
    'cgtnfr': ('2024181801', '600084704', 'fhd'),
    'cgtnru': ('2024181901', '600084758', 'fhd'),
    'cgtnar': ('2024182001', '600084782', 'fhd'),
    'cgtnes': ('2024182101', '600084744', 'fhd'),
    'cgtndoc': ('2024182301', '600084781', 'fhd'),
}


def _u32(v):
    return v & 0xFFFFFFFF


def _tea_blk(blk, key):
    y, z = struct.unpack('>2I', blk)
    k = struct.unpack('>4I', key)
    s = 0
    for _ in range(16):
        s = _u32(s + 2654435769)
        y = _u32(y + _u32(_u32(_u32(z << 4) + k[0]) ^ _u32(z + s) ^ _u32((z >> 5) + k[1])))
        z = _u32(z + _u32(_u32(_u32(y << 4) + k[2]) ^ _u32(y + s) ^ _u32((y >> 5) + k[3])))
    return struct.pack('>2I', y, z)


def _cksum(buf):
    v = 0
    for b in buf:
        v = 131 * v + b & 0x7FFFFFFF
    return v


def _tea_pkt(data, key):
    pad = (8 - (len(data) + 10) % 8) % 8
    plain = bytes([os.urandom(1)[0] & 248 | pad]) + os.urandom(pad) + os.urandom(2) + data + bytes(7)
    out, pp, pc = b'', bytes(8), bytes(8)
    for off in range(0, len(plain), 8):
        mixed = bytes((a ^ b for a, b in zip(plain[off:off + 8], pc)))
        enc = _tea_blk(mixed, key)
        cipher = bytes((a ^ b for a, b in zip(enc, pp)))
        out += cipher
        pp, pc = mixed, cipher
    return out


def _lp(s):
    d = s.encode() if isinstance(s, str) else s
    return struct.pack('>H', len(d)) + d


def _ck_guard(ts, guid):
    def tail(v):
        t = str(v)
        return t[-5:] if len(t) >= 5 else ''
    body = struct.pack('>I', ts) + _lp(tail(guid)) + _lp(tail('null')) + _lp(tail('null')) + _lp('-1')
    plain = _lp(body)
    enc = _tea_pkt(plain, _CK_GTEA) + struct.pack('>I', _cksum(plain))
    enc = bytes((a ^ _CK_GXOR[i & 7] for i, a in enumerate(enc)))
    return enc.hex().upper()


def _ckey(channel_id):
    ts = int(time.time())
    guid = os.urandom(16).hex()
    guard = _ck_guard(ts, guid)
    uid = os.urandom(4).hex().upper()
    body = (bytes.fromhex('0000004200000004000004d2')
            + struct.pack('>I', _CK_PLATFORM) + struct.pack('>I', 0) + struct.pack('>I', ts)
            + _lp('dcgh') + _lp('_zj1A5Gh6QYcxWjIUGos2w==') + _lp(_CK_APPVER)
            + _lp(str(channel_id)) + _lp(guid) + struct.pack('>I', 1) + struct.pack('>I', 1)
            + _lp(uid) + _lp('nil') + _lp('57eab0c4-2c58-44c6-8ae9-dd2757525dc5')
            + _lp('nil') + _lp('v0.1.000') + _lp('com.cctv.yangshipin.app.iphone')
            + _lp(str(_CK_PLATFORM)) + _lp('ex_json_bus') + _lp('ex_json_vs') + _lp(guard))
    pkt = bytearray(struct.pack('>H', len(body)) + body)
    pkt[18:22] = struct.pack('>I', _cksum(bytes(pkt)))
    pkt = bytes(pkt)
    enc = _tea_pkt(pkt, _CK_TEA) + struct.pack('>I', _cksum(pkt))
    enc = bytes((a ^ _CK_XOR[i & 15] for i, a in enumerate(enc)))
    b64 = base64.b64encode(enc).decode().replace('+', '_').replace('/', '-').rstrip('=')
    return {'cKey': '--01' + b64, 'guid': guid, 'ts': ts,
            'flowId': '%s_%d' % (uuid.uuid4().hex.upper(), _CK_PLATFORM)}


def playurls(channel):
    """返回明文 m3u8 URL 列表（第一个优先）"""
    if channel not in CHANNELS:
        raise RuntimeError(f'频道 {channel} 不支持 BK 通道')
    cnlid, livepid, defn = CHANNELS[channel]
    t = _ckey(cnlid)
    q = urllib.parse.urlencode({
        'atime': '120', 'livepid': livepid, 'cnlid': cnlid, 'appVer': _CK_APPVER,
        'app_version': '300090', 'caplv': '1', 'cmd': '2', 'defn': defn,
        'device': 'iPhone', 'encryptVer': '4.2', 'getpreviewinfo': '0', 'hevclv': '0',
        'lang': 'zh-Hans_CN', 'livequeue': '0', 'logintype': '1', 'nettype': '1',
        'newnettype': '1', 'newplatform': str(_CK_PLATFORM), 'platform': str(_CK_PLATFORM),
        'sdtfrom': 'v3021', 'spacode': '23', 'spaudio': '1', 'spdemuxer': '6',
        'spdrm': '2', 'spdynamicrange': '1', 'spflv': '1', 'spflvaudio': '1',
        'sphdrfps': '60', 'sphttps': '1', 'spvcode': _BK_H264, 'spvideo': '4',
        'stream': '1', 'system': '1', 'sysver': 'ios18.2.1', 'uhd_flag': '0',
        'cKey': t['cKey'], 'guid': t['guid'], 'fntick': str(t['ts']),
        'flowid': t['flowId'], 'playbacktime': '0',
    })
    req = urllib.request.Request('https://bkliveinfo.ysp.cctv.cn/?' + q,
                                 headers={'User-Agent': 'qqlive', 'Accept': 'application/json'})
    with urllib.request.urlopen(req, timeout=8) as r:
        p = json.loads(r.read().decode())
    if int(p.get('iretcode', -1)) != 0:
        raise RuntimeError('iretcode=%s %s' % (p.get('iretcode'), p.get('errinfo', '')))
    urls = []
    if p.get('playurl'):
        urls.append(p['playurl'])
    bu = p.get('backurl_list') or p.get('backurlList') or p.get('backurl')
    if isinstance(bu, list):
        for it in bu:
            urls.append(it if isinstance(it, str) else it.get('url') or it.get('playurl') or '')
    elif isinstance(bu, str):
        urls += [x for x in __import__('re').split('[;,]', bu) if x.strip()]
    urls = [u for u in dict.fromkeys(urls) if u and '.cctv.' in u]
    urls.sort(key=lambda u: (0 if 'bklive-' in u else 1, u))
    if not urls:
        raise RuntimeError('no playurl')
    return urls


def fetch_text(url, timeout=15):
    req = urllib.request.Request(url, headers={
        'User-Agent': 'qqlive', 'Referer': 'https://live.cctv.cn/',
        'Accept': 'application/vnd.apple.mpegurl,application/json,*/*'})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read().decode('utf-8', 'replace')


def segments(playlist_url):
    text = fetch_text(playlist_url)
    return [urllib.parse.urljoin(playlist_url, ln.strip())
            for ln in text.splitlines()
            if ln.strip() and not ln.strip().startswith('#')]
