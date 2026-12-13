#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
ysp_probe.py —— 央视频 BK 明文链路 · 本地诊断台  (v2)

不装 APK、不改一行 Java，就在电脑上完整走一遍 App 的拉流链路：
    cKey 签名 -> bkliveinfo -> playlist -> TS 分片 -> 解分辨率

用法
    python3 ysp_probe.py                   取 CCTV-1 跑一遍（默认）
    python3 ysp_probe.py cctv5             指定频道
    python3 ysp_probe.py hunanws --scan    取卫视 + 全域名/全 IP 扫描
    python3 ysp_probe.py --list            列出全部内置频道
    python3 ysp_probe.py --url "<playurl>" 只测一条现成 URL
    python3 ysp_probe.py --all             连测全部 52 路，出汇总表

只依赖 Python 3.6+ 标准库（Windows / macOS / Linux 通用）。
"""
import sys, os, json, time, random, socket, ssl, struct, base64, uuid, re
import urllib.request, urllib.error
from urllib.parse import urlsplit

# ======================================================== 常量（逐字对应 BkChannel.java）
CK_PLATFORM = 4330403
CK_APPVER   = "V8.22.1035.3031"
CK_TEA      = bytes.fromhex("59b2f7cf725ef43c34fdd7c123411ed3")
CK_GTEA     = bytes.fromhex("110DBEC10C23E7D2E56A1CAD6914EF1B")
CK_XOR      = bytes([132, 46, 237, 8, 240, 102, 230, 234, 72, 180, 202, 169, 145, 237, 111, 243])
CK_GXOR     = bytes([179, 201, 83, 160, 105, 19, 173, 77])
BK_H264     = "12"
MAGIC       = bytes.fromhex("0000004200000004000004d2")

# App 里已知的 CDN 域名池（vkey 是路径级的，同一条路径可原样换域名）
CDN_POOL = [
    "bkhlsliveali-cdn.ysp.cctv.cn",
    "hlsliveali-cdn.ysp.cctv.cn",
    "live-dtocnc-cdn.ysp.cctv.cn",
    "bklive-dtocnc-cdn.ysp.cctv.cn",
    "mobileliveali-cdn.ysp.cctv.cn",
]

# ======================================================== TEA / cKey
def _u32(v): return v & 0xFFFFFFFF

def _tea_blk(blk, key):
    y = struct.unpack(">I", blk[0:4])[0]
    z = struct.unpack(">I", blk[4:8])[0]
    k = list(struct.unpack(">4I", key))
    s = 0
    for _ in range(16):
        s = _u32(s + 0x9E3779B9)
        y = _u32(y + _u32(_u32(_u32(z << 4) + k[0]) ^ _u32(z + s) ^ _u32((z >> 5) + k[1])))
        z = _u32(z + _u32(_u32(_u32(y << 4) + k[2]) ^ _u32(y + s) ^ _u32((y >> 5) + k[3])))
    return struct.pack(">II", y, z)

def _tea_pkt(data, key):
    pad = (8 - (len(data) + 10) % 8) % 8
    buf = bytearray()
    buf.append(random.getrandbits(8) & 0xF8 | pad)
    buf += bytes(random.getrandbits(8) for _ in range(pad + 2))
    buf += data
    buf += b"\x00" * 7
    p = bytes(buf)
    out = b""
    pp, pc = b"\x00" * 8, b"\x00" * 8
    for off in range(0, len(p), 8):
        mixed = bytes(p[off + i] ^ pc[i] for i in range(8))
        enc = _tea_blk(mixed, key)
        cipher = bytes(enc[i] ^ pp[i] for i in range(8))
        out += cipher
        pp, pc = mixed, cipher
    return out

def _cksum(b):
    v = 0
    for x in b:
        v = (131 * v + x) & 0x7FFFFFFF
    return v

def _lp(s):
    d = s.encode("utf-8") if isinstance(s, str) else s
    return struct.pack(">H", len(d)) + d

def _rand_hex(n):
    return "".join(random.choice("0123456789abcdef") for _ in range(n))

def _tail(v):
    return v[-5:] if len(v) >= 5 else v

def ck_guard(ts, guid):
    body = struct.pack(">I", ts) + _lp(_tail(guid)) + _lp(_tail("null")) + _lp(_tail("null")) + _lp("-1")
    pkt = _lp(body)
    enc = _tea_pkt(pkt, CK_GTEA)
    allx = bytearray(enc + struct.pack(">I", _cksum(pkt)))
    for i in range(len(allx)):
        allx[i] ^= CK_GXOR[i & 7]
    return allx.hex().upper()

def make_ckey(cnlid):
    ts = int(time.time())
    guid = _rand_hex(16)
    guard = ck_guard(ts, guid)
    uid = _rand_hex(4).upper()
    body = bytearray(MAGIC)
    body += struct.pack(">III", CK_PLATFORM, 0, ts)
    for s in ("dcgh", "_zj1A5Gh6QYcxWjIUGos2w==", CK_APPVER, cnlid, guid):
        body += _lp(s)
    body += struct.pack(">II", 1, 1)
    for s in (uid, "nil", "57eab0c4-2c58-44c6-8ae9-dd2757525dc5", "nil", "v0.1.000",
              "com.cctv.yangshipin.app.iphone", str(CK_PLATFORM), "ex_json_bus", "ex_json_vs", guard):
        body += _lp(s)
    pkt = bytearray(struct.pack(">H", len(body)) + body)
    pkt[18:22] = struct.pack(">I", _cksum(pkt))
    enc = _tea_pkt(bytes(pkt), CK_TEA)
    allx = bytearray(enc + struct.pack(">I", _cksum(pkt)))
    for i in range(len(allx)):
        allx[i] ^= CK_XOR[i & 15]
    b64 = base64.b64encode(bytes(allx)).decode().replace("+", "_").replace("/", "-").replace("=", "")
    return {"cKey": "--01" + b64, "guid": guid, "ts": str(ts),
            "flowId": str(uuid.uuid4()).upper() + "_" + str(CK_PLATFORM)}

# ======================================================== 协议族开关
FORCE_FAMILY = None          # None = 系统默认 / socket.AF_INET / socket.AF_INET6
_ORIG_GAI = socket.getaddrinfo

def _gai(host, port, family=0, type=0, proto=0, flags=0):
    if FORCE_FAMILY is not None:
        family = FORCE_FAMILY
    return _ORIG_GAI(host, port, family, type, proto, flags)

socket.getaddrinfo = _gai

def resolve_family(host):
    """分别取 A 与 AAAA，返回 (v4list, v6list)"""
    v4, v6 = [], []
    try:
        for r in _ORIG_GAI(host, None, socket.AF_INET):
            ip = r[4][0]
            if ip not in v4: v4.append(ip)
    except Exception: pass
    try:
        for r in _ORIG_GAI(host, None, socket.AF_INET6):
            ip = r[4][0]
            if ip not in v6: v6.append(ip)
    except Exception: pass
    return v4, v6

# ======================================================== HTTP
def http_get(url, headers=None, timeout=15):
    h = {"User-Agent": "qqlive"}
    if headers:
        h.update(headers)
    t0 = time.time()
    try:
        r = urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=timeout)
        return {"ok": True, "code": r.status, "body": r.read(), "hdr": dict(r.headers),
                "ms": int((time.time() - t0) * 1000)}
    except urllib.error.HTTPError as e:
        b = b""
        try: b = e.read()
        except Exception: pass
        return {"ok": False, "code": e.code, "body": b, "hdr": dict(e.headers or {}),
                "ms": int((time.time() - t0) * 1000)}
    except Exception as e:
        return {"ok": False, "code": -1, "body": str(e).encode(), "hdr": {},
                "ms": int((time.time() - t0) * 1000), "err": str(e)}

def raw_get(ip, host, path, headers=None, timeout=10, use_tls=True, port=None):
    """直连指定 IP，SNI 与 Host 都用域名 —— 用来绕过本地 DNS 的调度"""
    h = {"User-Agent": "qqlive", "Accept": "*/*", "Connection": "close"}
    if headers:
        for k, v in headers.items():
            h[k] = v
    port = port or (443 if use_tls else 80)
    t0 = time.time()
    s = None
    try:
        s = socket.create_connection((ip, port), timeout=timeout)
        if use_tls:
            ctx = ssl._create_unverified_context()
            s = ctx.wrap_socket(s, server_hostname=host)
        req = "GET %s HTTP/1.1\r\n" % path
        req += "Host: %s\r\n" % host
        for k, v in h.items():
            req += "%s: %s\r\n" % (k, v)
        req += "\r\n"
        s.sendall(req.encode())
        data = b""
        while True:
            c = s.recv(65536)
            if not c:
                break
            data += c
            if len(data) > 8 * 1024 * 1024:
                break
        head, _, body = data.partition(b"\r\n\r\n")
        first = head.split(b"\r\n")[0].decode("latin1")
        m = re.search(r" (\d{3})", first)
        code = int(m.group(1)) if m else -1
        hdrs = {}
        for line in head.split(b"\r\n")[1:]:
            if b":" in line:
                k, v = line.split(b":", 1)
                hdrs[k.decode("latin1").strip()] = v.decode("latin1").strip()
        if hdrs.get("Transfer-Encoding", "").lower() == "chunked":
            body = _dechunk(body)
        return {"ok": 200 <= code < 300, "code": code, "body": body, "hdr": hdrs,
                "ms": int((time.time() - t0) * 1000)}
    except Exception as e:
        return {"ok": False, "code": -1, "body": str(e).encode(), "hdr": {},
                "ms": int((time.time() - t0) * 1000), "err": str(e)}
    finally:
        try:
            if s: s.close()
        except Exception:
            pass

def _dechunk(b):
    out = b""
    while b:
        i = b.find(b"\r\n")
        if i < 0: break
        try: n = int(b[:i], 16)
        except Exception: break
        if n == 0: break
        out += b[i + 2:i + 2 + n]
        b = b[i + 2 + n + 2:]
    return out

# ======================================================== bkliveinfo
def bkliveinfo(cnlid, livepid, defn="fhd"):
    ck = make_ckey(cnlid)
    q = [("atime", "120"), ("livepid", livepid), ("cnlid", cnlid), ("appVer", CK_APPVER),
         ("app_version", "300090"), ("caplv", "1"), ("cmd", "2"), ("defn", defn), ("device", "iPhone"),
         ("encryptVer", "4.2"), ("getpreviewinfo", "0"), ("hevclv", "0"), ("lang", "zh-Hans_CN"),
         ("livequeue", "0"), ("logintype", "1"), ("nettype", "1"), ("newnettype", "1"),
         ("newplatform", str(CK_PLATFORM)), ("platform", str(CK_PLATFORM)), ("sdtfrom", "v3021"),
         ("spacode", "23"), ("spaudio", "1"), ("spdemuxer", "6"), ("spdrm", "2"), ("spdynamicrange", "1"),
         ("spflv", "1"), ("spflvaudio", "1"), ("sphdrfps", "60"), ("sphttps", "1"), ("spvcode", BK_H264),
         ("spvideo", "4"), ("stream", "1"), ("system", "1"), ("sysver", "ios18.2.1"), ("uhd_flag", "0"),
         ("cKey", ck["cKey"]), ("guid", ck["guid"]), ("fntick", ck["ts"]), ("flowid", ck["flowId"]),
         ("playbacktime", "0")]
    url = "https://bkliveinfo.ysp.cctv.cn/?" + "&".join("%s=%s" % (k, v) for k, v in q)
    return http_get(url, {"Accept": "application/json"}, timeout=10)

def parse_playurls(res):
    if not res["ok"]:
        return []
    try:
        j = json.loads(res["body"].decode("utf-8", "ignore"))
    except Exception:
        return []
    if j.get("iretcode", -1) != 0:
        return []
    out = []
    if j.get("playurl"):
        out.append(j["playurl"])
    for key in ("backurl_list", "backurlList", "backurl"):
        v = j.get(key)
        if isinstance(v, list):
            for it in v:
                if isinstance(it, str):
                    out.append(it)
                elif isinstance(it, dict):
                    for kk in ("url", "playurl"):
                        if it.get(kk):
                            out.append(it[kk])
    return out

def parse_m3u8(text, base):
    from urllib.parse import urljoin
    segs = []
    for ln in text.splitlines():
        ln = ln.strip()
        if not ln or ln.startswith("#"):
            continue
        segs.append(ln if ln.startswith("http") else urljoin(base, ln))
    return segs

# ======================================================== TS 分辨率（无 ffmpeg 也能看是不是 1080P）
class _BR(object):
    def __init__(self, d): self.d = d; self.p = 0
    def u(self, n):
        v = 0
        for _ in range(n):
            if (self.p >> 3) >= len(self.d):
                raise IndexError("eof")
            v = (v << 1) | ((self.d[self.p >> 3] >> (7 - (self.p & 7))) & 1)
            self.p += 1
        return v
    def ue(self):
        z = 0
        while self.u(1) == 0:
            z += 1
            if z > 31: raise ValueError("bad ue")
        return (1 << z) - 1 + (self.u(z) if z else 0)
    def se(self):
        k = self.ue()
        return (k + 1) // 2 if k & 1 else -(k // 2)

def _parse_sps(nal):
    try:
        bs = _BR(nal)
        bs.u(8)
        profile = bs.u(8)
        bs.u(8); bs.u(8)
        bs.ue()
        chroma = 1
        if profile in (100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135):
            chroma = bs.ue()
            if chroma == 3:
                bs.u(1)
            bs.ue(); bs.ue(); bs.u(1)
            if bs.u(1):
                for i in range(8 if chroma != 3 else 12):
                    if bs.u(1):
                        last, nxt = 8, 8
                        for _ in range(16 if i < 6 else 64):
                            if nxt != 0:
                                nxt = (last + bs.se() + 256) % 256
                            last = nxt if nxt != 0 else last
        bs.ue()
        poc = bs.ue()
        if poc == 0:
            bs.ue()
        elif poc == 1:
            bs.u(1); bs.se(); bs.se()
            for _ in range(bs.ue()):
                bs.se()
        bs.ue(); bs.u(1)
        w = bs.ue() + 1
        h = bs.ue() + 1
        fmo = bs.u(1)
        if not fmo:
            bs.u(1)
        bs.u(1)
        cl = cr = ct = cb = 0
        if bs.u(1):
            cl, cr, ct, cb = bs.ue(), bs.ue(), bs.ue(), bs.ue()
        sub_w = 1 if chroma == 0 else 2
        sub_h = 2 if chroma == 1 else 1
        cux = sub_w
        cuy = sub_h * (2 - fmo)
        W = w * 16 - (cl + cr) * cux
        H = (2 - fmo) * h * 16 - (ct + cb) * cuy
        if 320 <= W <= 4096 and 180 <= H <= 2304:
            return "%dx%d" % (W, H)
        return None
    except Exception:
        return None

def ts_resolution(buf):
    for m in re.finditer(b"\x00\x00\x01", buf[:400000]):
        i = m.start()
        if i + 4 >= len(buf):
            break
        if buf[i + 3] & 0x1F != 7:
            continue
        j = buf.find(b"\x00\x00\x01", i + 4)
        nal = buf[i + 3: j if j > 0 else i + 120]
        r = _parse_sps(nal)
        if r:
            return r
    return "?"

# ======================================================== 单条 URL 探测
def probe_one(pu, headers=None, get_seg=True):
    r = http_get(pu, headers, timeout=15)
    out = {"url": pu, "code": r["code"], "ms": r["ms"], "pl": len(r["body"])}
    out["via"] = r["hdr"].get("Via") or r["hdr"].get("via") or ""
    if not r["ok"]:
        out["note"] = r["body"][:160].decode("utf-8", "ignore").replace("\n", " ")
        return out
    txt = r["body"].decode("utf-8", "ignore")
    out["enc"] = "#EXT-X-KEY" in txt
    segs = parse_m3u8(txt, pu)
    out["segs"] = len(segs)
    if get_seg and segs:
        s = http_get(segs[0], headers, timeout=25)
        out["seg_code"] = s["code"]
        out["seg_len"] = len(s["body"])
        out["seg_ms"] = s["ms"]
        if s["ok"] and len(s["body"]) > 1880:
            out["res"] = ts_resolution(s["body"])
        elif not s["ok"]:
            out["note"] = s["body"][:160].decode("utf-8", "ignore").replace("\n", " ")
    return out

# ======================================================== 扫描
def _first_ip(host):
    try:
        return socket.getaddrinfo(host, None, socket.AF_INET)[0][4][0]
    except Exception:
        try:
            return socket.gethostbyname(host)
        except Exception:
            return host

def scan_domains(pu, headers=None):
    sp = urlsplit(pu)
    path = (sp.path or "/") + (("?" + sp.query) if sp.query else "")
    print("\n── 域名扫描：同一张票，换 CDN 集群 ──")
    best = []
    hosts = [sp.hostname] + [h for h in CDN_POOL if h != sp.hostname]
    for h in hosts:
        for scheme, tls in (("https", True), ("http", False)):
            r = raw_get(_first_ip(h), h, path, headers, use_tls=tls, port=443 if tls else 80)
            tag = "OK " if (r["ok"] and len(r["body"]) > 100) else "   "
            print("  [%s] %-5s %-32s %4d %7dB  %s" % (
                tag, scheme, h, r["code"], len(r["body"]),
                (r["hdr"].get("Via") or r["hdr"].get("via") or "")[:28]))
            if r["ok"] and len(r["body"]) > 100:
                best.append((h, scheme, path))
    return best

def scan_ips(host, path, headers=None, limit=8):
    print("\n── IP 扫描：%s ──" % host)
    try:
        infos = socket.getaddrinfo(host, None, socket.AF_INET)
    except Exception as e:
        print("  解析失败 %s" % e)
        return []
    ips = []
    for it in infos:
        ip = it[4][0]
        if ip not in ips:
            ips.append(ip)
    print("  DNS 给出 %d 个 IPv4：%s" % (len(ips), ", ".join(ips[:limit])))
    ok = []
    for ip in ips[:limit]:
        r = raw_get(ip, host, path, headers)
        tag = "OK " if (r["ok"] and len(r["body"]) > 100) else "   "
        print("  [%s] %-16s %4d %7dB  %s" % (
            tag, ip, r["code"], len(r["body"]),
            (r["hdr"].get("Via") or r["hdr"].get("via") or "")[:30]))
        if r["ok"] and len(r["body"]) > 100:
            ok.append(ip)
    return ok

def scan_variants(pu):
    print("\n── 请求方式扫描 ──")
    V = [
        ("基线 qqlive", {"User-Agent": "qqlive"}),
        ("+Referer live.cctv.cn", {"User-Agent": "qqlive", "Referer": "https://live.cctv.cn/"}),
        ("+Accept-Encoding identity", {"User-Agent": "qqlive", "Accept-Encoding": "identity"}),
        ("+Accept application/json", {"User-Agent": "qqlive", "Accept": "application/json"}),
        ("UA=stagefright", {"User-Agent": "stagefright/1.2 (Linux;Android 6.0.1)"}),
        ("UA=Chrome Win", {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"}),
        ("UA=空", {}),
        ("UA=yangshipin-android", {"User-Agent": "com.cctv.yangshipin.app.androidp/300090"}),
        ("no-query", {"User-Agent": "qqlive"}),
    ]
    ok = []
    for name, h in V:
        u = pu.split("?")[0] if name == "no-query" else pu
        r = http_get(u, h, timeout=12)
        tag = "OK " if (r["ok"] and len(r["body"]) > 100) else "   "
        print("  [%s] %-26s %4d %7dB  %s" % (
            tag, name, r["code"], len(r["body"]), (r["hdr"].get("Via") or "")[:26]))
        if r["ok"] and len(r["body"]) > 100:
            ok.append(name)
    return ok

# ======================================================== 频道表
CHANTAB = {
    "cctv1":       ("2024078201", "600001859"),
    "cctv2":       ("2024075401", "600001800"),
    "cctv3":       ("2024068501", "600001801"),
    "cctv4":       ("2029797101", "600001814"),
    "cctv5":       ("2024078401", "600001818"),
    "cctv5plus":   ("2024078001", "600001817"),
    "cctv6":       ("2013693901", "600108442"),
    "cctv7":       ("2024072001", "600004092"),
    "cctv8":       ("2029793001", "600001803"),
    "cctvjilu":    ("2024078601", "600004078"),
    "cctv10":      ("2024078701", "600001805"),
    "cctv11":      ("2027248701", "600001806"),
    "cctv12":      ("2027248801", "600001807"),
    "cctv13":      ("2029797201", "600001811"),
    "cctvchild":   ("2027248901", "600001809"),
    "cctv15":      ("2027249001", "600001815"),
    "cctv16":      ("2027249101", "600098637"),
    "cctv17":      ("2027249401", "600001810"),
    "cctv4k":      ("2029810301", "600002264"),
    "cctv8k":      ("2026774101", "600156816"),
    "cgtn":        ("2024181701", "600014550"),
    "cgtnfr":      ("2024181801", "600084704"),
    "cgtnru":      ("2024181901", "600084758"),
    "cgtnar":      ("2024182001", "600084782"),
    "cgtnes":      ("2024182101", "600084744"),
    "cgtndoc":     ("2024182301", "600084781"),
    "ahws":        ("2024171401", "600002532"),
    "bjws":        ("2024052701", "600002309"),
    "btws":        ("2025990501", "600193252"),
    "cqws":        ("2024061101", "600002531"),
    "dfws":        ("2024054501", "600002483"),
    "dnws":        ("2024061501", "600002484"),
    "gdws":        ("2024060901", "600002485"),
    "gxws":        ("2024060701", "600002509"),
    "gzws":        ("2024061601", "600002490"),
    "hainanws":    ("2024055601", "600002506"),
    "hbws":        ("2024171501", "600002493"),
    "henanws":     ("2029797301", "600002525"),
    "hubeiws":     ("2024171201", "600002508"),
    "hunanws":     ("2024054801", "600002475"),
    "jlws":        ("2029360401", "600213139"),
    "jsws":        ("2024171101", "600002521"),
    "jxws":        ("2024061701", "600002503"),
    "lnws":        ("2024171301", "600002505"),
    "sdws":        ("2029787901", "600002513"),
    "sxws":        ("2029797001", "600002498"),
    "szws":        ("2024061301", "600002481"),
    "scws":        ("2024061401", "600002516"),
    "tjws":        ("2019927001", "600152137"),
    "xjws":        ("2050898601", "600152138"),
    "ynws":        ("2051121301", "600190402"),
    "zjws":        ("2024054701", "600002520"),
}

# ======================================================== 主流程
def banner():
    print("=" * 80)
    print(" 央视频 BK 明文链路 · 本地诊断台 v2    本机 %s" % time.strftime("%H:%M:%S"))
    print("=" * 80)

def show_egress():
    txt = None
    for url, hdr in [("https://myip.ipip.net/", {"User-Agent": "curl/7.8"}),
                     ("http://cip.cc", {"User-Agent": "curl/7.8"})]:
        r = http_get(url, hdr, timeout=6)
        if r["ok"]:
            txt = r["body"].decode("utf-8", "ignore").strip().replace("\n", " ")
            break
    print("出口 IP ： %s" % (txt[:110] if txt else "取不到"))

def run_channel(key, do_scan=False):
    cnlid, livepid = CHANTAB[key]
    print("\n[1] bkliveinfo   %s  cnlid=%s livepid=%s" % (key, cnlid, livepid))
    r = bkliveinfo(cnlid, livepid, "fhd")
    print("    HTTP %s  %dms  %dB" % (r["code"], r["ms"], len(r["body"])))
    if r["ok"]:
        try:
            j = json.loads(r["body"].decode("utf-8", "ignore"))
            print("    iretcode=%s  defn=%s  encrypt=%s" % (
                j.get("iretcode"), j.get("defn"), j.get("encrypt")))
        except Exception:
            print("    非 JSON： %s" % r["body"][:200])
    else:
        print("    响应： %s" % r["body"][:240].decode("utf-8", "ignore"))
    urls = parse_playurls(r)
    if not urls:
        print("    x 没拿到 playurl")
        return False
    print("    拿到 %d 条线路" % len(urls))

    print("\n[2] playlist + 首片")
    any_ok = False
    for i, u in enumerate(urls, 1):
        p = probe_one(u)
        print("  --- 线路%d ---" % i)
        print("    URL: %s" % u)
        if p["code"] == 200:
            print("    playlist 200  %dB  分片=%s  EXT-X-KEY=%s  %dms" % (
                p["pl"], p.get("segs"), p.get("enc"), p["ms"]))
            if p.get("seg_code") is not None:
                print("    首片     %s  %dB  %s  %dms" % (
                    p["seg_code"], p.get("seg_len"), p.get("res", "-"), p.get("seg_ms", 0)))
            if p.get("seg_code") == 200 and p.get("seg_len", 0) > 1880:
                any_ok = True
                print("    OK 通了")
        else:
            print("    x playlist %s  %s" % (p["code"], p.get("note", "")[:100]))
            print("      Via: %s" % p.get("via", "")[:90])

    if do_scan and urls:
        sp = urlsplit(urls[0])
        path = (sp.path or "/") + (("?" + sp.query) if sp.query else "")
        scan_domains(urls[0])
        scan_variants(urls[0])
        scan_ips(sp.hostname, path)
    return any_ok

def cmd_dns():
    """逐个 CDN 域名，分别用 IPv4 / IPv6 直连同一张票，看回源是否放行。
    这是定位「电视全 403、电脑正常」的第一现场工具。"""
    print("\n[协议族对照] 同一张票，分别走 IPv4 与 IPv6\n")
    r = bkliveinfo(CHANTAB["cctv1"][0], CHANTAB["cctv1"][1], "fhd")
    us = parse_playurls(r)
    if not us:
        print("  取流失败")
        return
    base = urlsplit(us[0])
    path = (base.path or "/") + (("?" + base.query) if base.query else "")
    hosts = []
    for u in us:
        h = urlsplit(u).hostname
        if h not in hosts: hosts.append(h)
    for h in ["hlsliveali-cdn.ysp.cctv.cn", "bkhlsliveali-cdn.ysp.cctv.cn",
              "live-dtocnc-cdn.ysp.cctv.cn"]:
        if h not in hosts: hosts.append(h)

    for h in hosts:
        v4, v6 = resolve_family(h)
        print("  %s" % h)
        print("    A   %d 个：%s" % (len(v4), ", ".join(v4[:4]) + (" ..." if len(v4) > 4 else "")))
        print("    AAAA %d 个：%s" % (len(v6), ", ".join(v6[:3]) + (" ..." if len(v6) > 3 else "")))
        for fam, ips, tag in (("IPv4", v4, "v4"), ("IPv6", v6, "v6")):
            if not ips:
                print("    %s : 无记录" % fam)
                continue
            hits = []
            for ip in ips[:6]:
                g = raw_get(ip, h, path)
                ok = g["ok"] and g["code"] == 200 and len(g["body"]) > 100
                via = (g["hdr"].get("Via") or g["hdr"].get("via") or "")[:30]
                hits.append((ip, g["code"], via, len(g["body"])))
            good = sum(1 for x in hits if x[1] == 200)
            print("    %s : 试 %d 个 → 通 %d 个" % (fam, len(hits), good))
            for ip, code, via, n in hits:
                print("       %-22s %s %6dB  %s" % (ip, code, n, via))
        print()

def main():
    global FORCE_FAMILY
    a = sys.argv[1:]
    if "--help" in a or "-h" in a:
        print(__doc__)
        return
    if "--v4" in a:
        FORCE_FAMILY = socket.AF_INET
    if "--v6" in a:
        FORCE_FAMILY = socket.AF_INET6
    if "--list" in a:
        print("内置频道 %d 个：" % len(CHANTAB))
        for k in sorted(CHANTAB):
            print("  %-12s cnlid=%s  livepid=%s" % (k, CHANTAB[k][0], CHANTAB[k][1]))
        return

    url = None
    if "--url" in a:
        i = a.index("--url")
        url = a[i + 1]
        a = a[:i] + a[i + 2:]
    do_scan = "--scan" in a
    do_all = "--all" in a
    keys = [x for x in a if not x.startswith("--")]

    banner()
    show_egress()
    if FORCE_FAMILY == socket.AF_INET:
        print("  [强制 IPv4] 只使用 A 记录")
    elif FORCE_FAMILY == socket.AF_INET6:
        print("  [强制 IPv6] 只使用 AAAA 记录")

    if "--dns" in a:
        cmd_dns()
        return

    if url:
        print("\n[1] 使用命令行给的 URL")
        p = probe_one(url)
        print("    %s  %dB  分片=%s  首片=%s %s" % (
            p["code"], p["pl"], p.get("segs"), p.get("seg_code"), p.get("res", "")))
        if p["code"] != 200:
            print("    错误体： %s" % p.get("note", "")[:150])
        if do_scan:
            sp = urlsplit(url)
            path = (sp.path or "/") + (("?" + sp.query) if sp.query else "")
            scan_domains(url)
            scan_variants(url)
            scan_ips(sp.hostname, path)
        return

    if do_all:
        print("\n全部 %d 路，每路只测第一条线路……\n" % len(CHANTAB))
        okn = 0
        for k in sorted(CHANTAB):
            cnlid, livepid = CHANTAB[k]
            r = bkliveinfo(cnlid, livepid, "fhd")
            us = parse_playurls(r)
            if not us:
                print("  %-12s 取流失败" % k)
                continue
            p = probe_one(us[0])
            good = p["code"] == 200 and p.get("seg_code") == 200
            if good:
                okn += 1
            print("  %-12s %s/%s  %sKB  %s" % (
                k, p["code"], p.get("seg_code"),
                (p.get("seg_len", 0) // 1024) if p.get("seg_len") else 0,
                p.get("res", "")))
        print("\n通过 %d / %d" % (okn, len(CHANTAB)))
        return

    key = keys[0] if keys else "cctv1"
    if key not in CHANTAB:
        print("未知频道 %r，用 --list 看全部" % key)
        return
    ok = run_channel(key, do_scan)
    print("\n" + "=" * 80)
    if ok:
        print("结论：这台机器链路正常。若电视仍 403，差异在设备侧（时间 / IPv6 / 代理）。")
    else:
        print("结论：这台机器也不通 —— 与设备无关，是网络出口或票的问题。")
        print("      请把上面全部输出（尤其 URL 与 Via 两行）发回来。")
    print("=" * 80)

if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("\n中断")
