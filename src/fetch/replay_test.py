#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
CCTV 回看（timeshift）本地测试工具

完整复刻回看接口链路（与 APK 未来接入路径一致）：
  ① VDN 调度（auth-key 签名）拿 manifest.hls_cdrm_timeshift
  ② 拼毫秒级定位参数 begintimeabs / endtimeabs（★必须成对、毫秒）
  ③ 主 m3u8（多码率）→ 选 BR → 子 m3u8（分片列表）
  ④ 下载分片 → H5E 解密 → 时间戳重写 → 生成 local.m3u8

与直播差异：回看分片是 H5E 加密 TS（与直播同一种加密），需 h5e 解密内核；
时间戳为绝对 Unix 秒，需 retimestamp 平移到 2 秒起步。

用法：
  python3 replay_test.py cctv5                          # 回看今天最近一个已结束节目
  python3 replay_test.py cctv5 2026-12-14               # 指定日期（约 13 天窗口内）
  python3 replay_test.py cctv5 --pick 3                 # 选第 3 个已结束节目
  python3 replay_test.py cctv5 --stime 1797192000 --etime 1797197400   # 直接指定起止(秒)
  python3 replay_test.py cctv5 --br td --n 15           # 码率 td/ud/hd/md，取 15 片
  python3 replay_test.py cctv5 --no-decrypt             # 只下载不解密（花屏对照）
  python3 replay_test.py cctv5 --no-blind               # 关闭非 m=3 IDR stride 盲试
  python3 replay_test.py cctv5 --out out_c5_replay      # 输出目录
  python3 replay_test.py cctv5 --curl                   # 每个请求回显 curl 命令

生成物（输出目录）：
  local.m3u8          本地播放列表（VLC 打开这个）
  seg_000.ts ...      解密后的明文分片（已 retimestamp）
  original.m3u8       原始回看子播放列表（备查）
  README.txt          打开说明 + 回看定位信息
"""
import sys
import os
import time
import json
import random
import hashlib
import argparse
import datetime
import urllib.request
import urllib.error
import urllib.parse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import h5e
from ts_util import retimestamp_ts

SALT = "a4220a71b31746908fa3e7fdd7a6852a"
API = "https://vdnx.live.cntv.cn/api/v3/vdn/live"
EPG_API = "https://api.cntv.cn/epg/getEpgInfoByChannelNew"
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

CHANNELS = {
    "cctv1": "CCTV-1 综合", "cctv2": "CCTV-2 财经", "cctv3": "CCTV-3 综艺",
    "cctv4": "CCTV-4 中文国际(亚)", "cctv5": "CCTV-5 体育", "cctv5plus": "CCTV-5+ 体育赛事",
    "cctv6": "CCTV-6 电影", "cctv7": "CCTV-7 国防军事", "cctv8": "CCTV-8 电视剧",
    "cctvjilu": "CCTV-9 纪录", "cctv10": "CCTV-10 科教", "cctv11": "CCTV-11 戏曲",
    "cctv12": "CCTV-12 社会与法", "cctv13": "CCTV-13 新闻", "cctvchild": "CCTV-14 少儿",
    "cctv15": "CCTV-15 音乐", "cctv16": "CCTV-16 奥林匹克", "cctv17": "CCTV-17 农业农村",
    "cctveurope": "CCTV-4 中文国际(欧)", "cctvamerica": "CCTV-4 中文国际(美)",
}

G = {'curl': False}


def log(msg):
    print(msg, flush=True)


def curl_cmd(url, headers):
    """把请求转成 curl 命令（用于本地复现/排障）。"""
    parts = ["curl -sS '%s'" % url]
    for k, v in headers.items():
        parts.append("-H '%s: %s'" % (k, v))
    return " \\\n  ".join(parts)


def md5(s):
    return hashlib.md5(s.encode("utf-8")).hexdigest()


def make_auth_key(channel, ts, rand_num):
    return "%s-%s-%s" % (ts, rand_num, md5(channel + ts + str(rand_num) + SALT))


def http_get(url, headers, timeout=20, retries=3):
    if G['curl']:
        log("  [curl] %s" % curl_cmd(url, headers))
    last = None
    for _ in range(retries):
        req = urllib.request.Request(url, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return resp.read()
        except Exception as e:
            last = e
            time.sleep(0.4)
    raise last


def get_schedule(channel, timeout=20):
    """① VDN 调度：拿 manifest（含 hls_cdrm_timeshift）。"""
    last = None
    for _ in range(4):
        ts = str(int(time.time() * 1000))
        rand_num = random.randint(100, 1100)
        auth_key = make_auth_key(channel, ts, rand_num)
        url = "%s?channel=%s&vn=1&pdrm=1&uid=&hbss=%s" % (API, channel, ts)
        headers = {
            "User-Agent": UA,
            "Referer": "https://tv.cctv.com/",
            "Origin": "https://tv.cctv.com",
            "auth-key": auth_key,
            "Accept": "*/*",
        }
        try:
            data = json.loads(http_get(url, headers, timeout, retries=1).decode("utf-8"))
            if data.get("ack") == "yes":
                return {"manifest": data.get("manifest", {}),
                        "backup": data.get("backup", {}),
                        "auth_key": auth_key, "api": url}
            last = data.get("tip_msg", "unknown")
        except Exception as e:
            last = str(e)
        time.sleep(0.5)
    raise RuntimeError("VDN 调度失败: %s" % last)


def get_epg(channel, date=None):
    """查节目单（无认证）。date: YYYY-MM-DD，None=今天。"""
    date = date or datetime.date.today().strftime("%Y-%m-%d")
    d = date.replace("-", "")
    url = "%s?c=%s&serviceId=tvcctv&d=%s&t=json" % (EPG_API, channel, d)
    headers = {"User-Agent": UA, "Referer": "https://tv.cctv.com/"}
    data = json.loads(http_get(url, headers, 20).decode("utf-8"))
    node = (data.get("data") or {}).get(channel) or {}
    programs = []
    for p in node.get("list") or []:
        s, e = p.get("startTime"), p.get("endTime")
        if not s or not e:
            continue
        programs.append({"title": p.get("title", ""), "start": s, "end": e,
                         "showTime": p.get("showTime", ""), "length": p.get("length")})
    return {"channel": channel, "channelName": node.get("channelName", CHANNELS.get(channel, "?")),
            "date": date, "programs": programs}


def build_replay_master(timeshift_url, start_sec, end_sec):
    """② 拼回看定位参数（毫秒级成对）。"""
    sep = "&" if "?" in timeshift_url else "?"
    return "%s%sbegintimeabs=%d&endtimeabs=%d" % (
        timeshift_url, sep, int(start_sec) * 1000, int(end_sec) * 1000)


def fetch_text(url, timeout=20):
    return http_get(url, {"User-Agent": UA, "Referer": "https://tv.cctv.com/"}, timeout).decode("utf-8", "ignore")


def select_variant(master_url, body, pref):
    lines = body.splitlines()
    first = None
    for i, ln in enumerate(lines):
        ln = ln.strip()
        if ln.startswith("#EXT-X-STREAM-INF"):
            for j in range(i + 1, len(lines)):
                u = lines[j].strip()
                if u and not u.startswith("#"):
                    if first is None:
                        first = u
                    if "BR=" + pref in u or "BR=" + pref in ln:
                        return urllib.parse.urljoin(master_url, u)
                    break
    return urllib.parse.urljoin(master_url, first) if first else None


def parse_segments(sub_url, body):
    segs = []
    for ln in body.splitlines():
        ln = ln.strip()
        if not ln or ln.startswith("#"):
            continue
        segs.append(urllib.parse.urljoin(sub_url, ln))
    return segs


def run(channel, date=None, pick=None, stime=None, etime=None, br="td", n=12,
        out_dir=None, decrypt=True, blind=True, timeout=20):
    channel = channel.strip()

    # ---- 确定回看时段（start/end 秒）----
    if stime is not None:
        start_sec, end_sec = int(stime), int(etime) if etime else int(stime) + 3600
        prog_title = "手动指定时段"
        show_time = datetime.datetime.fromtimestamp(start_sec).strftime("%H:%M")
    else:
        epg = get_epg(channel, date)
        progs = [p for p in epg["programs"] if p["start"] < int(time.time())]  # 已结束/进行中
        if not progs:
            raise RuntimeError("该日期无已结束节目可回看")
        idx = pick if pick is not None else len(progs) - 1  # 默认最近一个已结束节目
        if not (0 <= idx < len(progs)):
            raise RuntimeError("--pick %d 越界（共 %d 个已结束节目）" % (idx, len(progs)))
        p = progs[idx]
        start_sec, end_sec = p["start"], p["end"]
        prog_title = p["title"]
        show_time = p["showTime"]
        log("[节目] %s  %s  %s  (stime=%d etime=%d)" %
            (epg["channelName"], show_time, prog_title, start_sec, end_sec))

    log("[时段] %s ~ %s  (%d 秒)"
        % (datetime.datetime.fromtimestamp(start_sec).strftime("%Y-%m-%d %H:%M:%S"),
           datetime.datetime.fromtimestamp(end_sec).strftime("%H:%M:%S"),
           end_sec - start_sec))

    # ---- ① VDN 调度 ----
    log("\n[1/5] VDN 调度拿 hls_cdrm_timeshift ...")
    sched = get_schedule(channel, timeout)
    manifest = sched["manifest"]
    ts_url = manifest.get("hls_cdrm_timeshift") or manifest.get("hls_cdrm")
    if not ts_url:
        raise RuntimeError("调度未返回时移 m3u8")
    log("      时移 m3u8: %s" % ts_url)
    log("      备用时移:  %s" % (sched["backup"].get("hls_cdrm_timeshift", "-")))

    # ---- ② 拼回看主 m3u8 ----
    replay_master = build_replay_master(ts_url, start_sec, end_sec)
    log("\n[2/5] 回看主 m3u8（毫秒级 begintimeabs + endtimeabs）...")
    log("      %s" % replay_master)
    master_body = fetch_text(replay_master, timeout)
    log("      主 m3u8 首行: %s" % (master_body.splitlines()[0] if master_body else "(空)"))

    # ---- ③ 选 BR 拉子 m3u8 ----
    sub = select_variant(replay_master, master_body, br)
    if not sub:
        raise RuntimeError("未找到 BR=%s 的码率变体" % br)
    log("\n[3/5] 子 m3u8（BR=%s）...\n      %s" % (br, sub))
    sub_body = fetch_text(sub, timeout)
    segs = parse_segments(sub, sub_body)
    if not segs:
        raise RuntimeError("子播放列表里没有分片（可能超出回看窗口，返回 404/空）")
    log("      分片数: %d（取最近 %d 片）" % (len(segs), n))
    # 回看定位锚点：取子 m3u8 的 PROGRAM-DATE-TIME 核对
    pdt = ""
    for ln in sub_body.splitlines():
        if ln.strip().startswith("#EXT-X-PROGRAM-DATE-TIME"):
            pdt = ln.split(":", 1)[1].strip()
            break
    if pdt:
        log("      首片绝对时间锚点 PROGRAM-DATE-TIME: %s" % pdt)

    segs = segs[-n:] if n > 0 else segs

    # ---- ④ 下载 + 解密 + retimestamp ----
    out_dir = out_dir or "out_%s_replay" % channel
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, "original.m3u8"), "w", encoding="utf-8") as f:
        f.write(sub_body)

    h5e.BLIND_IDR = blind
    log("\n[4/5] 下载并%s ...（盲试=%s，ffmpeg=%s）" %
        ("解密" if decrypt else "原样保存", blind, h5e.has_ffmpeg()))
    seg_headers = {"User-Agent": UA, "Referer": "https://tv.cctv.com/"}
    names = []
    pid_used = None
    total_nals = 0
    ts_base = [-1]  # 跨分片共享，保证回看时间轴连续（同直播）
    for i, seg_url in enumerate(segs):
        raw = http_get(seg_url, seg_headers, timeout)
        name = "seg_%03d.ts" % i
        if decrypt:
            data = bytearray(raw)
            pid = h5e.detect_video_pid(data)
            if pid_used is None:
                pid_used = pid
            nnals = h5e.decrypt_ts_inplace(data, pid, blind=blind)
            total_nals += nnals
            retimestamp_ts(data, ts_base)
            with open(os.path.join(out_dir, name), "wb") as f:
                f.write(data)
            log("      [%d/%d] %s  %8d B  vpid=0x%x  NAL=%d"
                % (i + 1, len(segs), name, len(data), pid, nnals))
        else:
            with open(os.path.join(out_dir, name), "wb") as f:
                f.write(raw)
            log("      [%d/%d] %s  %8d B  (未解密-花屏对照)" % (i + 1, len(segs), name, len(raw)))
        names.append(name)
        time.sleep(0.1)

    # ---- ⑤ 生成本地 m3u8 + 说明 ----
    lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:10", "#EXT-X-MEDIA-SEQUENCE:0"]
    for name in names:
        lines.append("#EXTINF:10.000,")
        lines.append(name)
    lines.append("#EXT-X-ENDLIST")
    m3u8_path = os.path.join(out_dir, "local.m3u8")
    with open(m3u8_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")

    readme = (
        "频道: %s (%s)\n"
        "节目: %s %s\n"
        "时段: %s ~ %s\n"
        "回看主 m3u8: %s\n"
        "码率: %s\n"
        "分片数: %d\n"
        "解密: %s\n"
        "视频PID: %s\n"
        "处理 NAL 总数: %d\n"
        "生成时间: %s\n"
        "\n打开方式:\n"
        "  VLC: 媒体 -> 打开文件 -> 选择 local.m3u8\n"
        "  或: vlc local.m3u8\n"
        "  或: ffplay local.m3u8\n"
        "\n提示:\n"
        "  - 开头 1~2 个分片可能缺参考帧而花屏，属正常（分片边界切在 GOP 中间）；\n"
        "  - 若全程花屏：非 m=3 IDR 的 stride 未盲试（--no-blind 时）或需 ffmpeg；\n"
        "  - 体育类大运动画面偶发竖条纹为 type1 恒 224 的已知近似误差。\n"
    ) % (channel, CHANNELS.get(channel, "?"), prog_title, show_time,
         datetime.datetime.fromtimestamp(start_sec).strftime("%Y-%m-%d %H:%M:%S"),
         datetime.datetime.fromtimestamp(end_sec).strftime("%Y-%m-%d %H:%M:%S"),
         replay_master, br, len(segs),
         "是 (H5E 纯 Python 内核)" if decrypt else "否 (原始加密，预期花屏)",
         ("0x%x" % pid_used) if pid_used else "-", total_nals,
         time.strftime("%Y-%m-%d %H:%M:%S"))
    with open(os.path.join(out_dir, "README.txt"), "w", encoding="utf-8") as f:
        f.write(readme)

    log("\n[5/5] 完成。")
    log("      播放列表: %s" % os.path.abspath(m3u8_path))
    log("      用 VLC 打开 local.m3u8 验证回看解密质量。")
    return m3u8_path


def main():
    ap = argparse.ArgumentParser(description="CCTV 回看（timeshift）本地测试")
    ap.add_argument("channel", nargs="?", default="cctv5")
    ap.add_argument("date", nargs="?", default=None, help="YYYY-MM-DD（约 13 天窗口内）")
    ap.add_argument("--pick", type=int, default=None, help="选第几个已结束节目")
    ap.add_argument("--stime", type=int, default=None, help="直接指定开始时间（秒）")
    ap.add_argument("--etime", type=int, default=None, help="直接指定结束时间（秒）")
    ap.add_argument("--br", default="td", help="码率 td/ud/hd/md")
    ap.add_argument("--n", type=int, default=12, help="取最近 N 个分片")
    ap.add_argument("--out", default=None, help="输出目录")
    ap.add_argument("--no-decrypt", action="store_true", help="只下载不解密")
    ap.add_argument("--no-blind", action="store_true", help="关闭非 m=3 IDR stride 盲试")
    ap.add_argument("--curl", action="store_true", help="每个请求回显 curl 命令")
    a = ap.parse_args()

    G['curl'] = a.curl
    if a.date and not (len(a.date) == 10 and a.date[4] == "-" and a.date[7] == "-"):
        print("[错误] 日期格式应为 YYYY-MM-DD")
        sys.exit(1)
    try:
        run(a.channel, a.date, a.pick, a.stime, a.etime, a.br, a.n,
            a.out, not a.no_decrypt, not a.no_blind)
    except Exception as e:
        print("[错误] %s: %s" % (type(e).__name__, e))
        sys.exit(1)


if __name__ == "__main__":
    main()
