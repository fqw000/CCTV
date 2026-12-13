# CCTV 直播取流 + H5E 解密 本地验证脚本

`verify-h5e.js` —— 纯 Node.js（零第三方依赖），完整复刻 APK 内三块核心逻辑，供本地验证。

## 复刻来源（逐行对齐）

| 脚本模块                                     | 对应 APK 源码        |
| ---------------------------------------- | ---------------- |
| BK cKey 构造 + bkliveinfo 取流               | `BkChannel.java` |
| VDN 调度（auth-key 签名）                      | `Cctv.java`      |
| H5E 解密内核（TEA16 + type1 + TS PES + 时间戳平移） | `H5e.java`       |
| 本地解密代理                                   | `LiveProxy.java` |

## 快速开始

```bash
node verify-h5e.js selftest        # 自检 TEA/解密核心（6 项，应全过）
node verify-h5e.js full cctv5      # 全流程：BK + H5E + 代理，汇总所有 URL
```

`full` 会打印两类 URL：

- **原始 stream URL**：BK 明文 m3u8（可直接 VLC 打开）、H5E 加密 m3u8
- **解密后 stream URL**：`http://127.0.0.1:PORT/live.ts?ch=...`（H5E 解密流）、  
  `http://127.0.0.1:PORT/bk.ts?ch=...`（BK 明文流）

## 播放器测试

```bash
# H5E 解密流（本地代理实时解密）
vlc "http://127.0.0.1:8899/live.ts?ch=cctv5&br=td"
ffplay "http://127.0.0.1:8899/live.ts?ch=cctv5&br=td"

# BK 明文流（无需解密，1080p）
vlc "http://127.0.0.1:8899/bk.ts?ch=cctv5"
```

浏览器直接打开上面的 URL 也能播（代理已带 `Access-Control-Allow-Origin: *`）。

## 命令速览

```bash
node verify-h5e.js list
node verify-h5e.js bk cctv5            # 只取 BK 明文 URL
node verify-h5e.js h5e cctv5 td        # 只取 H5E 加密 URL
node verify-h5e.js proxy cctv5 td 8899 # 只起解密代理
node verify-h5e.js decrypt in.ts out.ts # 解密本地 TS（逐字节比对用）
```

|                                             |   |                  |
| ------------------------------------------- | - | ---------------- |
| 全局开关：`-v`（完整响应体）、`-q`（只打印 URL）、\`--family 4 | 6 | 0\`（复现 IPv4/IPv6 |
| 集群差异）、`--no-retimestamp`、`--no-color`。      |   |                  |

## 已验证结果（沙箱实测）

| 线路     | 结果                                |
| ------ | --------------------------------- |
| BK 明文  | ✅ 完美。1080p，`errorMB=0`，9.9MB/9s   |
| H5E 解密 | ✅ IDR 100% 正确（m=3 闭式 + 非 m=3 盲试），画面从「全程花屏」改善到「体育台偶发局部伪影」 |

**IDR stride 求解（已闭环，round6 修正判据）**：
- 约 75% IDR：`key[0]&3==3 → key[3]或256` 闭式直出（0 成本，65+ 样本 0 误判）。
- 约 25% IDR（非 m=3）：**自动盲试**——对 128~256 逐个候选 stride 解密 IDR，交给
  `ffmpeg` 解码成 128×72 灰度，用**「方向性 + 能量」判据**挑最优。正确 stride 解出
  自然画面，水平/垂直梯度均衡（`ratio=gx/gy≈1`）且能量大；条纹花屏强烈各向异性
  （`ratio≫1`，竖直条纹 gx≫gy）；黑屏则能量≈0。
  `score = energy / (1 + |ratio-1|*3)`，并发 16、单 IDR ≈50ms。结果按 `key16` 缓存。

  > **为什么不用 hf（拉普拉斯高频均值）**：round6 实测发现 hf 会系统性选错——条纹
  > 花屏的高频能量（hf≈60）远高于清晰画面（hf≈16），会把最花的噪声当最优。方向性
  > 判据（ratio）才能把「各向同性的自然画面」和「各向异性的条纹噪声」干净分开。

**残留（type1 体育伪影，非 IDR 花屏）**：P 帧 stride 恒 224 是实测最优值（`f1` 闭式、
决策树、B 帧区分均无改善），但体育类大运动画面（足球/乒乓球快速移动）约 2.5% 帧
出现整帧竖条纹闪烁，每 10~20 秒一次、每次 0.4~0.6 秒，下个 IDR 立即刷新。这是 type1
稀疏加密（只加密 ~1.8% 数据）stride 逐帧浮动的近似误差，属已知、可接受的尾巴。

**依赖**：盲试需要本机有 `ffmpeg`（`ffplay` 自带，装了 ffmpeg 就有）。若无 ffmpeg，
自动退回 BASE 默认（160/192/224），行为同旧版。

## 调试说明

- 每个网络请求完整回显：URL、请求头、`curl` 等价命令、响应状态/头/体、解析到的 IP
- `-v` 打印完整响应体；`--family 4` 可复现「IPv4 落坏集群 403、IPv6 落好集群 200」
- `selftest` 的 TEA/type1 向量与 Python 参考实现逐字节一致，改动代码后先跑它

仅供学习与本地播放研究使用。
