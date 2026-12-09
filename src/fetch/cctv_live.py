#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
CCTV 直播 m3u8 提取脚本

原理：
  1. 频道列表写死在 tv.cctv.com/live/index.shtml，频道"流名"即 URL 中的路径段（cctv1 / cctv5plus / cctvjilu ...）
  2. 播放器 js.player.cntv.cn/creator/liveplayer.js 用流名调用 VDN 调度接口换 m3u8：
       GET https://vdnx.live.cntv.cn/api/v3/vdn/live
           ?channel=<流名>&vn=1&pdrm=1&uid=&hbss=<毫秒时间戳>
       Header: auth-key: <ts>-<rand>-<md5(channel+ts+rand+SALT)>
     SALT = a4220a71b31746908fa3e7fdd7a6852a
  3. 返回 JSON 的 manifest.hls_cdrm 即主 m3u8（多码率列表），backup 为备用 CDN

用法：
  python3 cctv_live.py                 # 列出全部频道
  python3 cctv_live.py cctv1           # 查询 CCTV-1 的 m3u8
  python3 cctv_live.py cctv5 cctv13    # 一次查多个频道
  python3 cctv_live.py cctv1 --playlist  # 顺便打印主 m3u8 的多码率内容
"""

import sys
import time
import random
import hashlib
import json
import urllib.request
import urllib.error

SALT = "a4220a71b31746908fa3e7fdd7a6852a"
API = "https://vdnx.live.cntv.cn/api/v3/vdn/live"
UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

# 频道列表（来自 index.shtml 静态页面）
CHANNELS = {
    "cctv1": "CCTV-1 综合", "cctv2": "CCTV-2 财经", "cctv3": "CCTV-3 综艺",
    "cctv4": "CCTV-4 中文国际(亚)", "cctv5": "CCTV-5 体育", "cctv5plus": "CCTV-5+ 体育赛事",
    "cctv6": "CCTV-6 电影", "cctv7": "CCTV-7 国防军事", "cctv8": "CCTV-8 电视剧",
    "cctvjilu": "CCTV-9 纪录", "cctv10": "CCTV-10 科教", "cctv11": "CCTV-11 戏曲",
    "cctv12": "CCTV-12 社会与法", "cctv13": "CCTV-13 新闻", "cctvchild": "CCTV-14 少儿",
    "cctv15": "CCTV-15 音乐", "cctv16": "CCTV-16 奥林匹克", "cctv17": "CCTV-17 农业农村",
    "cctveurope": "CCTV-4 中文国际(欧)", "cctvamerica": "CCTV-4 中文国际(美)",
}


def md5(s: str) -> str:
    return hashlib.md5(s.encode("utf-8")).hexdigest()


def make_auth_key(channel: str, ts: str, rand_num: int) -> str:
    """auth-key = ts-rand-md5(channel+ts+rand+SALT)"""
    return f"{ts}-{rand_num}-{md5(channel + ts + str(rand_num) + SALT)}"


def get_m3u8(channel: str, pdrm: int = 1, timeout: int = 15, retries: int = 3):
    """查询频道 m3u8；服务端偶发限流，失败时自动重试。"""
    last = None
    for attempt in range(retries):
        ts = str(int(time.time() * 1000))
        rand_num = random.randint(100, 1100)  # JS: Math.round(random*1000)，<100 时 +100
        auth_key = make_auth_key(channel, ts, rand_num)
        url = f"{API}?channel={channel}&vn=1&pdrm={pdrm}&uid=&hbss={ts}"

        req = urllib.request.Request(url, headers={
            "User-Agent": UA,
            "Referer": "https://tv.cctv.com/",
            "Origin": "https://tv.cctv.com",
            "auth-key": auth_key,
            "Accept": "*/*",
        })
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                data = json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            last = {"ok": False, "error": f"HTTP {e.code}", "url": url}
            continue
        except Exception as e:
            last = {"ok": False, "error": str(e), "url": url}
            continue

        if data.get("ack") == "yes":
            break
        last = {"ok": False, "error": data.get("tip_msg", "unknown"), "raw": data, "url": url}
    else:
        return last

    manifest = data.get("manifest", {})
    return {
        "ok": True,
        "channel": channel,
        "name": CHANNELS.get(channel, "?"),
        "auth_key": auth_key,
        "api": url,
        "drm": data.get("drm"),
        "bitrate": data.get("bitrate"),
        "hls_cdrm": manifest.get("hls_cdrm"),
        "hls_timeshift": manifest.get("hls_cdrm_timeshift"),
        "hls_pic": manifest.get("hls_pic"),
        "backup": data.get("backup", {}).get("hls_cdrm"),
    }


def fetch_playlist(url: str, timeout: int = 15) -> str:
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Referer": "https://tv.cctv.com/"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.read().decode("utf-8", "ignore")
    except Exception as e:
        return f"[拉取失败] {e}"


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    show_pl = "--playlist" in sys.argv

    if not args or args[0] in ("-h", "--help", "list", "-l"):
        print("可用频道（流名 -> 频道）：")
        for k, v in CHANNELS.items():
            print(f"  {k:14s} {v}")
        print("\n用法: python3 cctv_live.py cctv1 [--playlist]")
        return

    for ch in args:
        print(f"\n{'='*60}\n查询: {ch} ({CHANNELS.get(ch,'?')})")
        r = get_m3u8(ch)
        if not r["ok"]:
            print("  ❌ 失败:", r.get("error"))
            print("  API:", r.get("url"))
            continue
        print("  ✅ 成功")
        print("  auth-key :", r["auth_key"])
        print("  DRM      :", r["drm"], " 码率档:", r["bitrate"])
        print("  主 m3u8  :", r["hls_cdrm"])
        print("  备用 CDN :", r["backup"])
        print("  时移 m3u8:", r["hls_timeshift"])
        print("  频道图标 :", r["hls_pic"])
        if show_pl and r["hls_cdrm"]:
            print("\n  --- 主 m3u8 内容（多码率）---")
            print("  " + fetch_playlist(r["hls_cdrm"]).replace("\n", "\n  "))


if __name__ == "__main__":
    main()
