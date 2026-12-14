#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
CCTV 节目单(EPG) + 回放(timeshift) 查询工具

两个能力：
  1) 节目单：调 api.cntv.cn/epg/getEpgInfoByChannelNew 拿某频道某天的完整节目列表
  2) 回放：基于 VDN 调度返回的 hls_cdrm_timeshift
           + begintimeabs=<startTime*1000>&endtimeabs=<endTime*1000>（均为毫秒，成对）
           拿到该时段的历史时移 m3u8（H5E 加密线路，需配合 h5e 解密）

用法：
  python3 cctv_epg.py list                       # 列出频道
  python3 cctv_epg.py epg cctv5                  # 查 cctv5 今天节目单
  python3 cctv_epg.py epg cctv5 2026-12-12        # 指定日期
  python3 cctv_epg.py epg cctv5 --now             # 只看当前/未来节目
  python3 cctv_epg.py replay cctv5                # 列出今天可回看节目及回放m3u8
  python3 cctv_epg.py replay cctv5 2026-12-12     # 指定日期
  python3 cctv_epg.py replay cctv5 --pick 3       # 输出第3个节目的回放m3u8完整信息

说明：
  - EPG 接口返回 startTime/endTime 为 Unix 秒级时间戳
  - 回放 m3u8 走 VDN 时移线路(H5E 加密)，VLC 直接开会花屏，需本项目 h5e 解密内核
  - 日期范围：央视一般提供最近 7 天的回看
"""
import sys
import os
import json
import time
import datetime
import urllib.request
import urllib.parse

UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36'
EPG_API = 'https://api.cntv.cn/epg/getEpgInfoByChannelNew'

# 频道流名（与 cctv_live.py / bk.py 一致）
CHANNELS = {
    'cctv1': 'CCTV-1 综合', 'cctv2': 'CCTV-2 财经', 'cctv3': 'CCTV-3 综艺',
    'cctv4': 'CCTV-4 中文国际(亚)', 'cctv5': 'CCTV-5 体育', 'cctv5plus': 'CCTV-5+ 体育赛事',
    'cctv6': 'CCTV-6 电影', 'cctv7': 'CCTV-7 国防军事', 'cctv8': 'CCTV-8 电视剧',
    'cctvjilu': 'CCTV-9 纪录', 'cctv10': 'CCTV-10 科教', 'cctv11': 'CCTV-11 戏曲',
    'cctv12': 'CCTV-12 社会与法', 'cctv13': 'CCTV-13 新闻', 'cctvchild': 'CCTV-14 少儿',
    'cctv15': 'CCTV-15 音乐', 'cctv16': 'CCTV-16 奥林匹克', 'cctv17': 'CCTV-17 农业农村',
    'cctveurope': 'CCTV-4 中文国际(欧)', 'cctvamerica': 'CCTV-4 中文国际(美)',
}


def http_get(url, timeout=20):
    req = urllib.request.Request(url, headers={
        'User-Agent': UA, 'Referer': 'https://tv.cctv.com/'})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def today_str():
    return datetime.date.today().strftime('%Y-%m-%d')


def get_epg(channel, date=None, timeout=20):
    """查节目单。date 格式 YYYY-MM-DD 或 YYYYMMDD，None=今天。
    返回 {'channel','channelName','date','isLive','liveSt','programs':[...]}"""
    date = date or today_str()
    d = date.replace('-', '')
    url = '%s?c=%s&serviceId=tvcctv&d=%s&t=json' % (EPG_API, channel, d)
    data = json.loads(http_get(url, timeout).decode('utf-8'))
    node = (data.get('data') or {}).get(channel) or {}
    programs = []
    for p in node.get('list') or []:
        programs.append({
            'title': p.get('title', ''),
            'start': p.get('startTime'),
            'end': p.get('endTime'),
            'showTime': p.get('showTime', ''),
            'length': p.get('length'),
            'isLive': p.get('isLive', ''),
            'status': _status(p.get('startTime'), p.get('endTime')),
            'back_url': p.get('columnBackvideourl', ''),
        })
    return {
        'channel': channel,
        'channelName': node.get('channelName', CHANNELS.get(channel, '?')),
        'date': d,
        'isLive': node.get('isLive', ''),
        'liveSt': node.get('liveSt'),
        'lvUrl': node.get('lvUrl', ''),
        'programs': programs,
        'api': url,
    }


def _status(start, end):
    now = int(time.time())
    if start and end:
        if now < start:
            return '未开始'
        if now > end:
            return '已结束'
        return '直播中'
    return ''


def get_replay_m3u8(channel, start_time, end_time=None, br=None, timeout=20):
    """取某时段回放 m3u8（VDN 时移线路，H5E 加密）。

    复用 cctv_live.get_m3u8 拿到调度结果，再拼回看定位参数。
    ★ 关键：begintimeabs / endtimeabs 均为【毫秒级（13 位）】，且必须成对：
        begintimeabs = startTime(秒) * 1000
        endtimeabs   = endTime(秒)   * 1000
    只传秒级或漏传 endtimeabs 会定位到回看窗口最早位置（实测，见文档）。"""
    import cctv_live as C
    sched = C.get_m3u8(channel, timeout=timeout)
    if not sched.get('ok'):
        return {'ok': False, 'error': sched.get('error')}
    tsurl = sched.get('hls_timeshift') or sched.get('hls_cdrm')
    if not tsurl:
        return {'ok': False, 'error': '调度未返回时移 m3u8'}
    start = int(start_time)
    end = int(end_time) if end_time else start + 3600
    sep = '&' if '?' in tsurl else '?'
    replay_url = '%s%sbegintimeabs=%d&endtimeabs=%d' % (tsurl, sep, start * 1000, end * 1000)
    if br:
        replay_url += '&BR=%s' % br
    return {
        'ok': True,
        'channel': channel,
        'start_time': start,
        'start_time_str': datetime.datetime.fromtimestamp(start).strftime('%Y-%m-%d %H:%M:%S'),
        'end_time': end,
        'end_time_str': datetime.datetime.fromtimestamp(end).strftime('%Y-%m-%d %H:%M:%S'),
        'master_m3u8': replay_url,
        'auth_key': sched.get('auth_key'),
        'headers': {'User-Agent': UA, 'Referer': 'https://tv.cctv.com/'},
        'note': 'H5E 加密线路，需用本项目 h5e 解密内核；br 可选 td/ud/hd/md',
    }


def replay_list(channel, date=None, now_only=True, timeout=20):
    epg = get_epg(channel, date, timeout)
    items = []
    for p in epg['programs']:
        if now_only and p['status'] != '已结束':
            continue
        if not p['start']:
            continue
        items.append({
            'title': p['title'],
            'showTime': p['showTime'],
            'start': p['start'],
            'end': p['end'],
            'replay_url_page': 'https://tv.cctv.com/live/%s/index.shtml?stime=%s&etime=%s&type=lbacks' %
                               (channel, p['start'], p['end']),
        })
    return {'channel': channel, 'channelName': epg['channelName'], 'date': epg['date'], 'items': items}


def _print_epg(epg, now_only=False):
    print('频道: %s (%s)  日期: %s' % (epg['channel'], epg['channelName'], epg['date']))
    print('直播中: %s' % epg['isLive'])
    print('-' * 78)
    for p in epg['programs']:
        if now_only and p['status'] in ('未开始',):
            continue
        st = p['start']
        sts = datetime.datetime.fromtimestamp(st).strftime('%H:%M:%S') if st else '--:--:--'
        mark = ' <<<' if p['status'] == '直播中' else ''
        print('%s  %-8s  %-42s %ss%s' % (sts, p['status'], p['title'][:42], p['length'], mark))
    print('-' * 78)
    print('API: %s' % epg['api'])


def main():
    argv = sys.argv[1:]
    if not argv or argv[0] in ('-h', '--help'):
        print(__doc__)
        return
    cmd = argv[0]
    if cmd in ('list', '-l'):
        print('可用频道:')
        for k, v in CHANNELS.items():
            print('  %-12s %s' % (k, v))
        return

    channel = argv[1] if len(argv) > 1 else 'cctv5'
    date = None
    for a in argv[2:]:
        if a.startswith('20') and ('-' in a or len(a) == 8):
            date = a
    if cmd == 'epg':
        epg = get_epg(channel, date)
        _print_epg(epg, now_only='--now' in argv)
    elif cmd == 'replay':
        rl = replay_list(channel, date)
        print('频道: %s (%s)  日期: %s  可回看: %d 个' %
              (rl['channel'], rl['channelName'], rl['date'], len(rl['items'])))
        print('-' * 78)
        for i, it in enumerate(rl['items']):
            print('[%d] %s  %-40s stime=%s' % (i, it['showTime'], it['title'][:40], it['start']))
        print('-' * 78)
        if '--pick' in argv:
            idx = int(argv[argv.index('--pick') + 1])
            it = rl['items'][idx]
            info = get_replay_m3u8(channel, it['start'], it['end'])
            print('\n节目: %s' % it['title'])
            print(json.dumps(info, ensure_ascii=False, indent=2))
        else:
            print('提示: 加 --pick <序号> 查看某节目的回放 m3u8（H5E 加密，需解密内核）')
    elif cmd == 'raw':
        epg = get_epg(channel, date)
        print(json.dumps(epg, ensure_ascii=False, indent=2))
    else:
        print('未知命令: %s' % cmd)
        print(__doc__)


if __name__ == '__main__':
    main()
