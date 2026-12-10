#!/usr/bin/env python3
"""
央视直播 H5E 解密 TS 的开头花屏自动裁剪工具。

背景：直播切片常不从完整 IDR/GOP 起始，分片开头若干秒因缺参考帧而花屏（大面积灰底+色块），
与 H5E 解密是否正确无关。本工具在解密之后运行：逐帧检测"灰底占比"，找到首个清晰帧的时间点，
裁掉其前的花屏段，输出开头即清晰的 TS。

用法：
  python3 trim_lead_blocks.py input.ts output.ts [--step 0.2] [--threshold 0.5] [--keep 0.0]

依赖：ffmpeg/ffprobe 在 PATH 中；Python 仅用标准库 + subprocess（不需要 Pillow/numpy）。
"""
import argparse, os, subprocess, sys, tempfile

def run(cmd):
    return subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)

def probe_duration(path):
    r = run(['ffprobe','-v','error','-show_entries','format=duration',
             '-of','default=nw=1:nk=1',path])
    try:
        return float(r.stdout.decode().strip().splitlines()[0])
    except Exception:
        return 0.0

def gray_ratio(ppm_path):
    """直接解析 ffmpeg 输出的 PPM(P6) 像素，统计中性灰底占比，避免第三方依赖。"""
    with open(ppm_path,'rb') as f:
        data = f.read()
    if not data.startswith(b'P6'):
        return 1.0
    # P6: magic, W, H, maxval, then raw RGB
    parts = data.split(None, 4)
    if len(parts) < 5:
        return 1.0
    w = int(parts[1]); h = int(parts[2])
    px = parts[4][1:] if parts[4][:1] == b'\n' else parts[4].lstrip(b'\r\n')
    n = min(w*h, len(px)//3)
    gray = 0
    for i in range(n):
        r,g,b = px[3*i],px[3*i+1],px[3*i+2]
        mx = max(r,g,b); mn = min(r,g,b)
        # 中性灰：通道差小，且亮度中等（花屏灰底约 128）
        if (mx-mn) < 18 and 80 <= mx <= 180:
            gray += 1
    return gray / n if n else 1.0

def frame_gray_ratio(ts, t, tmpdir, scale=160):
    p = os.path.join(tmpdir,'f.ppm')
    if os.path.exists(p):
        os.remove(p)
    run(['ffmpeg','-v','error','-i',ts,'-ss',f'{t:.3f}','-frames:v','1',
         '-vf',f'scale={scale}:-1','-pix_fmt','rgb24','-f','image2',
         '-update','1','-y',p])
    if not os.path.exists(p):
        return None
    return gray_ratio(p)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('input')
    ap.add_argument('output')
    ap.add_argument('--step',type=float,default=0.2,help='检测步长(秒)')
    ap.add_argument('--threshold',type=float,default=0.5,help='灰底占比低于此值视为清晰')
    ap.add_argument('--keep',type=float,default=0.0,help='裁剪后额外保留的前导秒数')
    ap.add_argument('--max-scan',type=float,default=8.0,help='最多扫描前多少秒')
    args = ap.parse_args()

    dur = probe_duration(args.input)
    print(f'[trim] duration={dur:.2f}s')
    with tempfile.TemporaryDirectory() as td:
        cutoff = None
        t = 0.0
        while t <= min(args.max_scan, max(0.0, dur-0.1)):
            gr = frame_gray_ratio(args.input, t, td)
            print(f'[trim] t={t:5.2f}s gray={gr:.3f}' if gr is not None else f'[trim] t={t:5.2f}s no frame')
            if gr is not None and gr < args.threshold:
                cutoff = max(0.0, t - args.step - args.keep)
                break
            t += args.step
        if cutoff is None:
            print('[trim] 未检测到花屏段，直接复制输入。', file=sys.stderr)
            import shutil; shutil.copyfile(args.input,args.output)
            return
        print(f'[trim] 花屏段约 {cutoff:.2f}s，从此处裁剪。')
        # 用 -ss 前置 + copy 裁剪（TS 关键帧对齐可能略有偏差，取稍早）
        run(['ffmpeg','-v','error','-ss',f'{cutoff:.3f}','-i',args.input,
             '-c','copy','-avoid_negative_ts','make_zero','-y',args.output])
        print(f'[trim] 输出: {args.output}')

if __name__=='__main__':
    main()
