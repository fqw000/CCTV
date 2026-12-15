<div align="center">

# CCTV 直播 H5E 解密研究

**央视直播流 H5E 加密机制逆向分析 · 纯 C++ 解密内核 · 实际播放验证**

[![Language](https://img.shields.io/badge/language-C%2B%2B17%20%7C%20Python%20%7C%20JavaScript-orange.svg)]()
[![Platform](https://img.shields.io/badge/platform-Linux%20%7C%20macOS%20%7C%20Windows-blue.svg)]()
[![Status](https://img.shields.io/badge/status-研究验证-green.svg)]()

</div>

---

## 目录

- [这个项目做什么](#这个项目做什么)
- [核心结论（TL;DR）](#核心结论tldr)
- [播放验证截图](#播放验证截图)
- [特性](#特性)
- [目录结构](#目录结构)
- [TV 端 APK（app-tv/）](#tv-端-apkapp-tv)
- [快速开始](#快速开始)
- [接口清单（速查）](#接口清单速查)
- [节目单与回放](#节目单与回放)
- [完整接口手册](docs/06-接口清单与调试手册.md)
- [维护手册](docs/07-维护手册.md)
- [阶段进展](docs/08-阶段进展总结.md)
- [技术原理](#技术原理)
- [逆向与拟合方法](#逆向与拟合方法)
- [验证结果](#验证结果)
- [花屏根因与解决](docs/05-花屏根因确定与解决.md)
- [已知限制](#已知限制)
- [法律与免责声明](#法律与免责声明)
- [致谢与参考](#致谢与参考)

---

## 这个项目做什么

本项目是一套针对 **`tv.cctv.com` 央视直播流** 的完整技术研究，覆盖从取流到解密再到播放验证的全链路：

1. **取流**：逆向频道列表与 m3u8 生成机制，实现带 `auth-key` 签名鉴权的 m3u8 提取脚本。
2. **解密**：确认直播使用 **H5E**（H.264 ES/NAL 载荷层）加密，而非 HLS 标准 AES-128；通过浏览器官方 wasm 作为 **oracle**，拟合出直播专用的 stride 规则，产出**无需 wasm 的纯 C++ 解密内核**。
3. **验证**：将解密结果用 ffmpeg 解码、用 Chrome 实际播放。进一步定位到所谓"花屏"实为**直播切片开头缺参考帧**所致（前约 2 秒），提供 `trim_lead_blocks.py` 自动裁掉开头后即可得到**全程清晰画面**（详见[花屏根因最终确定与解决](docs/05-花屏根因确定与解决.md)）。

> 这是一份**技术研究与验证**成果，目的是理解加密机制并验证算法可实现性。请遵守相关法律法规与服务条款，详见[免责声明](#法律与免责声明)。

---

## 核心结论（TL;DR）

| 结论 | 判定 | 说明 |
|---|---|---|
| 直播 m3u8 不是 HLS 标准 `EXT-X-KEY AES-128` 加密 | ✅ 已证实 | 分片仍是 TS，但视频 ES/NAL 载荷被改写；VLC 花屏源于视频层无法解出 |
| 直播与点播 H5E 属于同一算法家族 | ✅ 已证实 | 直播 wasm 导出 `CNTV_jsdecLive*`，点播为 `CNTV_jsdecVOD*`；均为 TEA/G 变换式 NAL 就地解密 |
| 直播**没有** `CCTVVideoDownloader` 里的 type25 使能门控 | ✅ 已证实 | 官方直播 wasm 对 SPS/IDR/P slice 等 NAL 直接调用解密 |
| 直播可用**纯 C++** 解开，无需 wasm | ✅ 已实现 | 用 wasm oracle 拟合 stride 并内联进内核，配合开头裁剪即可输出全程清晰画面 |
| “直播 classic TEA 可被现有工具直接兼容” | ⚠️ 需修正 | 算法同族，但门控、起点、stride 不同；需要独立 live profile，现有内核默认不能直接用 |
| 当前是否可稳定无花屏播放 | ✅ 是（裁剪开头后） | 花屏源于分片开头缺参考帧（前 ~2s）；用 `trim_lead_blocks.py` 裁掉后全程清晰；stride 依赖 wasm 会话状态但有参考帧后不影响画面 |

**一句话总结**：直播 H5E 与点播同族（TEA-16 + 4 字节 G 变换），但参数 profile 不同。本项目实现了纯 C++ 解密内核；经严格实验确认，所谓"花屏"其实来自直播分片开头缺参考帧（前 ~2s），裁掉后即可全程清晰播放。stride 依赖 wasm 会话状态、无法从头部字节拟合，但有参考帧后并不影响画面清晰度。详见[最终结论](docs/05-花屏根因确定与解决.md)。

---

## 播放验证截图

下图为 **CCTV-1《山水间的家》北京篇** 直播流经本项目纯 C++ 内核解密、并用 `trim_lead_blocks.py` 自动裁掉开头花屏段后，在浏览器中实际播放的四个时间点。**四个时间点画面全部清晰、无马赛克**，节目内容完全可辨认：

![清晰播放截图](evidence/clean_playback_screenshot.png)

> 裁剪后的清晰视频见 [`playback/cctv1_clean.mp4`](playback/cctv1_clean.mp4)。
> 背景：分片开头约 2 秒因不是完整 IDR/GOP、缺参考帧而花屏，与解密正确性无关；裁掉后全程清晰。详见[花屏根因最终确定与解决](docs/05-花屏根因确定与解决.md)。

---

## 特性

- **纯 Python 标准库取流脚本**：`auth-key` 签名、频道列表、主/备/时移 m3u8，零第三方依赖。
- **纯 C++17 解密内核**：header-only，自包含（stride 分类器已内联），无 wasm、无外部库依赖。
- **数据驱动的 stride 拟合**：以官方 wasm 为 oracle，抓取密文→明文对，训练决策树并导出为 C++ 函数。
- **自动 PID 探测**：从 PMT 自动识别视频 PID，也支持手动 `--pid` 指定。
- **完整证据链**：保留 wasm 调用日志、密文/明文对、解码指标、播放验证数据，结论可复核。
- **可复现的分析工具**：hook 脚本、oracle 采集、拟合脚本、播放测试脚本全部收录于 `tools/`。

---

## 目录结构

```
CCTV/
├── README.md                         本文件
├── LICENSE                           MIT 许可证
├── .gitignore
├── docs/
│   ├── 01-深挖报告.md                频道/m3u8/播放器/wasm/auth-key 深挖
│   ├── 02-纯C++解密进展.md           oracle 拟合与内核实现进展
│   ├── 03-播放验证.md                实际播放测试的证据与结论
│   ├── 04-花屏问题诊断.md            花屏根因诊断（阶段性）
│   ├── 05-花屏根因确定与解决.md      最终结论：开头缺参考帧 + 裁剪方案（重要）
│   ├── 06-接口清单与调试手册.md      全部接口：URL/请求头/认证/参数/响应/curl 示例
│   ├── 07-维护手册.md                接口维护与认证体系维护方式
│   ├── 08-阶段进展总结.md            本地测试通过结论 + EPG/回放新增
│   └── ARCHITECTURE.md               技术架构与算法细节
├── app-tv/                          ★ TV 端 APK 工程（Android 6.0.1，V10.44）
│   ├── 00-从这里开始.md              三分钟上手
│   ├── README.md                     架构 / UI / 播放链路 / 版本演进 / 频道表
│   ├── docs/
│   │   ├── HANDOVER.md               交接手册：环境、adb、构建、代码地图、坑点
│   │   ├── COMBAT-LOG.md             403 排错的六轮全过程 + 决策树
│   │   ├── API.md                    接口 / cKey 签名 / vkey 语义 / 52 路频道表
│   │   ├── V10.44-VS-V10.36.md       V10.36→V10.44 变更与实现说明
│   │   └── logs/logcat-V10.9-1213.txt  V10.9 真机全量日志
│   ├── tools/
│   │   ├── ysp_probe.py              PC 端诊断台（不装 APK 复现整条链路）
│   │   ├── check-env.sh              本地环境自检
│   │   └── 说明.txt                  诊断台命令速查
│   ├── src/com/cctv/live/            36 个 Java 文件 / 12928 行
│   ├── res/                          启动图标 + TV banner（无布局文件）
│   ├── AndroidManifest.xml
│   ├── build.sh                      aapt2 → javac → d8 → zipalign → apksigner
│   ├── cctv.jks                      签名密钥（storepass/keypass: cctv2026）
│   └── cctv-live.apk                 V10.44 已签名产物
├── src/
│   ├── fetch/
│   │   ├── cctv_live.py              m3u8 提取脚本（auth-key 签名）
│   │   ├── bk.py                     BK 明文通道（TEA/cKey，免解密直接 1080p）
│   │   └── cctv_epg.py               节目单(EPG) + 回放(timeshift) 查询
│   └── decrypt/
│       ├── cctv_h5e_decrypt_live.hpp 纯 C++ 解密内核（自包含）
│       ├── live_stride_generated.inc 拟合生成的 stride 分类器
│       ├── live_decrypt_cli.cpp      CLI 源码
│       ├── live_decrypt_cli          Linux x64 已编译可执行文件
│       └── Makefile                  编译脚本
├── samples/
│   ├── encrypted/                    原始加密分片
│   │   ├── seg0.ts                   （参与拟合）
│   │   └── fresh_cctv1.ts            （未参与拟合，测泛化）
│   └── decrypted/                    对应纯 C++ 解密输出
├── evidence/
│   ├── cctv_live_h5e_evidence.json   关键抓取数据摘要
│   ├── playback_verification.json    播放验证结构化数据
│   ├── playback_screenshot.png       播放截图（历史）
│   └── clean_playback_screenshot.png 裁剪后清晰播放截图（4 时间点）
├── playback/
│   ├── cctv1_decrypted_playback.mp4  12 秒可播放视频（历史）
│   └── cctv1_clean.mp4               裁剪开头后清晰播放视频
├── media/
│   └── playback_screenshot.png       README 展示图
└── tools/                            逆向分析与拟合工具
    ├── README.md                     工具说明
    ├── hooks/                        浏览器 hook 脚本
    ├── oracle/                       wasm 密文→明文采集脚本与数据
    ├── fit/                          stride 拟合与内核生成脚本
    ├── playtest/                     浏览器播放测试脚本
    └── trim_lead_blocks.py           解密后自动裁剪开头花屏段（交付工具）
```

---

## TV 端 APK（`app-tv/`）

本仓库除了 PC 端的解密研究，还包含一个**能装在电视上的完整播放器**：
`app-tv/`，单 Activity + 纯 `Canvas` 自绘，小米电视 4A / Android 6.0.1（API 23）实测可运行。

| 维度 | 说明 |
|---|---|
| 版本 | **V10.44**（`versionCode 54`），V10.36 之后完成了第三方直连/内核分流/分组管理等一批改动 |
| 频道 | 内置 **52 路**（央视 26 + 卫视 26）；支持第三方 m3u/m3u8/txt 播放列表（本地导入或 URL） |
| 路线 | 官方频道走本地代理（BK 优先 / H5E 兜底），解码内核可选系统 VideoView / IJK FFmpeg；第三方频道由系统 LibVLC 直连 m3u8，失败自动切线路或回退代理 |
| 网络 | 原版 DNSPod HTTPDNS + **官方调度池 `s.yangshipin.cn`**，根治节点级 `403(403666)` |
| 界面 | 五屏纯 `Canvas` 自绘（首页/频道/指南/播放/设置），遥控器焦点状态机 |
| 产物 | `cctv-live.apk`（含 IjkPlayer armeabi-v7a 内核），可由 CI 自动构建 |

### 它解决了什么

C++ 解密内核解决的是「**拿到明文 TS**」，TV 端解决的是「**在电视上连续播放**」——
两者是不同问题：分片时间戳要重写、播放器会被反复重建、CDN 会 403、老系统 IPv6 不可路由……
这些坑在 `app-tv/docs/COMBAT-LOG.md` 里逐条记录了。

### 当前状态（V10.44）

- 播放：官方代理 + 第三方 LibVLC 直连双路线；IJK 探测量不足导致的无声、4:3 不居中、
  断流误报「信号中断」均已修复；第三方支持同台多线路与 catchup 回看。
- 列表：单选生效、纯替换；列表自带 EPG 自动绑定；本地文件浏览器导入并校验；
  更新当前/所有节目单与播放列表统一为「校验有效后才覆盖」。
- 管理：分组改名/合并/排序/隐藏覆盖层，隐藏分组从「全部」/指南/搜索一并移除并重编号，支持恢复默认。
- 交互：首页搜索入口、分组按确定进入移动排序、指南频道循环滚动、全局软键盘避让。

V10.36 → V10.44 的逐项工作与实现说明见
[`app-tv/docs/V10.44-VS-V10.36.md`](app-tv/docs/V10.44-VS-V10.36.md)；
历史证据链见 [`V10.25-FIX.md`](app-tv/docs/V10.25-FIX.md) 与
[`官方取流链路移植可行性评估.md`](app-tv/docs/官方取流链路移植可行性评估.md)。

### 上手

```bash
cd app-tv
bash build.sh                    # 本机构建（需 JDK11 + Android SDK；见 HANDOVER）
adb connect <电视IP>:5555
adb install -r cctv-live.apk
```

也可以直接用 GitHub Actions 云端构建：推送到 `main` 后自动产出 APK，
在 Actions 运行页的 Artifacts 下载，或推送 `v*` tag 自动发 Release。详见
**[`app-tv/docs/CI-BUILD.md`](app-tv/docs/CI-BUILD.md)**。

完整交接资料：**[`app-tv/docs/HANDOVER.md`](app-tv/docs/HANDOVER.md)**
（环境搭建、adb 连电视、代码地图、调试工作流、坑点记录、CI 说明）。

---

## 快速开始

### 1. 取 m3u8（可选）

`cctv_live.py` 仅依赖 Python 标准库，实现 `auth-key` 签名并调用 VDN 调度接口：

```bash
cd src/fetch
python3 cctv_live.py                      # 列出全部频道
python3 cctv_live.py cctv1                # 查询 CCTV-1 的 m3u8
python3 cctv_live.py cctv5 cctv13         # 一次查多个频道
python3 cctv_live.py cctv1 --playlist    # 顺便打印主 m3u8 的多码率内容
```

### 2. 编译解密 CLI

内核 `cctv_h5e_decrypt_live.hpp` 完全自包含（stride 分类器已内联），只需一个 C++17 编译器：

```bash
cd src/decrypt
make
# 或手动：
g++ -std=c++17 -O2 -o live_decrypt_cli live_decrypt_cli.cpp
```

> 包内已附 Linux x64 可执行文件 `live_decrypt_cli`，可直接使用；其他平台按上述命令自行编译。

### 3. 解密测试

```bash
cd src/decrypt
./live_decrypt_cli ../../samples/encrypted/seg0.ts decrypted.ts
# 也可手动指定视频 PID：
./live_decrypt_cli ../../samples/encrypted/seg0.ts decrypted.ts --pid 0x100
```

工具自动从 PMT 探测视频 PID（本样本为 `0x100`）。输出为解密后的 TS，长度与输入一致（就地改写 NAL）。

### 4. 验证画面

```bash
ffmpeg -v error -ss 2 -i decrypted.ts -frames:v 1 shot.png
ffprobe -v error -show_entries stream=codec_name,width,height decrypted.ts
```

`Samples/decrypted/` 中是已验证的解密输出；`evidence/playback_screenshot.png` 是真实播放画面。

---

## 接口清单（速查）

全链路共 6 个接口，详细说明（请求头、认证算法、参数表、响应结构、curl 示例）见
[`docs/06-接口清单与调试手册.md`](docs/06-接口清单与调试手册.md)。

| # | 接口 | 域名 | 作用 | 认证 | 加密 |
|---|---|---|---|---|---|
| 1 | VDN 直播调度 | `vdnx.live.cntv.cn` | 换直播主 m3u8 | `auth-key` 签名 | H5E |
| 2 | 直播 m3u8 / 分片 | `*.bdydns.com` / `*.volcfcdn.com` | 拉直播流 | URL 内嵌签名 | H5E |
| 3 | **BK playurl** | `bkliveinfo.ysp.cctv.cn` | 换明文 HLS 地址 | `cKey`（TEA 构造） | **明文** |
| 4 | **BK m3u8 / 分片** | `*.ysp.cctv.cn` | 拉明文流 | URL 内嵌 | **明文** |
| 5 | EPG 节目单 | `api.cntv.cn` | 按频道+日期查节目单 | 无 | 明文 JSON |
| 6 | 回放时移 m3u8 | VDN 同域 | 按时间点拉历史流 | `auth-key` 签名 | H5E |

**选路建议**：

- **直播优先走 BK 明文通道**（接口 3、4）——解码错误 0，VLC / TiviMate / APK 原生可播，无需解密；
- VDN（1、2）与回放（6）是 H5E 加密线路，必须经本项目解密内核，否则花屏；
- EPG（5）完全公开，无认证。

```bash
# 明文通道（推荐）：换 playurl + 拉 m3u8
cd src/fetch && python3 -c "import bk; print(bk.playurls('cctv5')[0])"
```

### 认证体系两套

| 体系 | 用在哪 | 算法 | 常量 |
|---|---|---|---|
| `auth-key` | 接口 1、2、6 | `ts-rand-md5(channel+ts+rand+SALT)` | `SALT = a4220a71b31746908fa3e7fdd7a6852a` |
| `cKey` | 接口 3、4 | TEA-16 构造，随 `pid/sid/defn` 变化 | 4 个 TEA 常量与 key 表，见 `src/fetch/bk.py` |

两套**互不通用**：接口 3 拿到的是明文地址，不需要再带 `auth-key`；接口 1 拿到的是 H5E 地址，`auth-key` 只用于调度，分片地址自身已内嵌签名。

---

## 节目单与回放

央视官网节目单页面的数据来自 `api.cntv.cn/epg/getEpgInfoByChannelNew`（从页面 `getEpgById()` 提取）。
回放不使用独立接口，而是复用 VDN 的**时移线路**：在 `hls_cdrm_timeshift` 地址后**成对**追加两个**毫秒级**定位参数
`begintimeabs=<startTime×1000>&endtimeabs=<endTime×1000>` 即可定位到历史时段。
完整接口规范见 [`docs/10-回看接口说明.md`](docs/10-回看接口说明.md)。

```bash
cd src/fetch
python3 cctv_epg.py list                         # 列出支持的频道
python3 cctv_epg.py epg cctv5                    # 今天的节目单
python3 cctv_epg.py epg cctv5 2026-12-12         # 指定日期
python3 cctv_epg.py epg cctv5 --now              # 只看当前/未来节目
python3 cctv_epg.py replay cctv5 2026-12-12      # 列出可回看节目 + 回放 m3u8
python3 cctv_epg.py replay cctv5 --pick 3        # 第 3 个节目的回放地址详情

# 回看端到端取流 + H5E 解密 + 本地播放（生成 local.m3u8，VLC 直接打开）：
python3 replay_test.py cctv5                     # 回看今天最近一个已结束节目
python3 replay_test.py cctv5 --pick 3 --n 15     # 选第 3 个节目，取 15 片
python3 replay_test.py cctv5 --stime 1797192000 --etime 1797197400   # 直接指定起止(秒)
```

输出示例（`epg`）：

```text
2026-12-12  CCTV-5 体育
  00:00-00:30  体育新闻
  00:30-02:00  实况录像-2026年世界羽联世界巡回赛总决赛 1
  ...
```

> **注意**：回放 m3u8 走 `hls_cdrm_timeshift`，属 **H5E 加密线路**，VLC 直接打开会花屏，需配合 `src/decrypt` 的解密内核；
> `cctv_epg.py` 已封装取址与 `auth-key`，`replay_test.py` 进一步封装了解密 + 本地播放。
> **回看定位参数必须是毫秒级（13 位）且 `begintimeabs`/`endtimeabs` 成对出现**（旧版秒级写法会定位错乱）。
> 官方宣称回看窗口 7 天，实测当前 CDN 约 13 天（随节点而异）。详见 [`docs/10-回看接口说明.md`](docs/10-回看接口说明.md)。

---

## 技术原理

### H5E 是什么

H5E（H5 Encryption）不是 HLS 的 `#EXT-X-KEY` AES-128，而是**直接改写 H.264 ES/NAL 载荷**的加密：

- TS 容器、PES 结构正常，`ffprobe` 能识别流信息；
- 但视频 NAL 的载荷字节被 TEA / G 变换改写，导致解码器输出花屏；
- 因此 VLC 直接打开加密分片会花屏——它解的是被改写的视频数据。

### 加密参数（实测）

| 项 | type5 / IDR | type1 / P slice |
|---|---|---|
| 算法 | TEA-16，8 字节 cell | 4 字节 G 变换 |
| key 位置 | `nal[5:21]` | 首部字节推导 flip mask |
| 起点 | RBSP 偏移 32 | RBSP 偏移 32 |
| stride | 由 `live_type5_stride()` 拟合 | 由 `live_type1_stride()` 拟合 |
| flip mask | — | 与 `type1_flip_mask_from_header` 一致（58 样本中 55 逐位吻合） |

### 鉴权链路

频道列表静态写在 `tv.cctv.com/live/index.shtml`，流名为 URL 路径段。播放器调用 VDN 调度接口换 m3u8，需带 `auth-key` 签名：

```
GET https://vdnx.live.cntv.cn/api/v3/vdn/live
    ?channel=<流名>&vn=1&pdrm=1&uid=&hbss=<毫秒时间戳>
Header: auth-key = ts + "-" + rand + "-" + md5(channel + ts + rand + SALT)
SALT = a4220a71b31746908fa3e7fdd7a6852a
```

返回 `manifest.hls_cdrm`（主 m3u8）、`backup.hls_cdrm`（备用 CDN）、`manifest.hls_cdrm_timeshift`（时移）等。

### 官方播放器 wasm 调用链

浏览器 hook `CNTVModule` 抓到 150 次关键调用：

| 项 | 实测值 |
|---|---|
| mediaTag / pageHost | `h5player_player` / `https://tv.cctv.com` |
| 初始化 | `_CNTV_InitPlayer("h5player_player")` |
| 会话更新 | `_CNTV_UpdatePlayer("h5player_player")`，97 次 |
| tag 初始化 | `_CNTV_jsdecLive7/6/3/0(...)` 各 1 次 |
| NAL 解密 | `_CNTV_jsdecLive8(addr2, addr, len, 19)`，48 次，就地改写 |

**关键时序**：每个 NAL 解密前必须调用**两次** `_CNTV_UpdatePlayer`，否则后续 NAL 不会被真正解密——这是采集到有效 oracle 的前提。

---

## 逆向与拟合方法

1. **确定加密性质**：TS 明文容器 + NAL 载荷被改写 → 定位到 ES 层 H5E，排除 AES-128。
2. **找到 oracle**：hook 官方播放器 wasm（`CNTV_jsdecLive8`），拿到“密文 → 明文”的字节级对拍能力。
3. **纠正时序**：发现需每个 NAL 前两次 `UpdatePlayer`，重采后得到 type1 58 个、type5 22 个有效样本。
4. **结构判定**：
   - type5 用 `key = nal[5:21]` 解密 `nal[32:40]`，TEA-16 精确命中 → 确认 key 位置与算法；
   - type1 用 C++ `type1_G_flips` 逐块匹配 → 确认 G 变换与 flip mask。
5. **拟合 stride**：点播 F5/F1 公式无法套用，改为从 oracle 精确推导每个 NAL 的 cell 间距，用首部字节训练决策树，导出为纯 C++ 函数 `live_type1_stride()` / `live_type5_stride()`。
6. **写入内核**：新增 `LiveSession`（无 type25 门控、起点 32、key@5），保留原 VOD `Session` 行为不变。
7. **验证**：ffmpeg 解码指标 + Chrome 实际播放。

完整脚本见 [`tools/`](tools/README.md)，细节见 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)。

---

## 验证结果

### 解码指标（ffmpeg 解码错误数，越少越好）

| 分片 | 原始加密 | 纯 C++ 解密 | 说明 |
|---|---:|---:|---|
| `seg0.ts`（参与拟合） | 106 | **14** | 大幅改善，接近可用 |
| `fresh_cctv1.ts`（未参与拟合） | 88 | **50** | 明显改善，泛化有限 |

作为对照，手工用 wasm oracle 重建 TS 的同分片为 82 个错误，纯 C++ 版本反而更少，说明瓶颈已在 stride 样本覆盖度，而非算法结构。

### 浏览器实际播放

| 检查项 | 结果 |
|---|---|
| 浏览器 | Google Chrome（headless new） |
| readyState | 4（HAVE_ENOUGH_DATA） |
| mediaError | null |
| 连续播放推进 | 0.00s → 2.92s（3 秒内推进 2.92s，正常） |
| 画面非黑屏占比 | 94.5% |
| 主观画面 | 裁掉开头花屏段后，四个时间点全部清晰、无马赛克，节目可辨认 |

**最终结论**：纯 C++ 解密的直播流可被浏览器连续播放。经严格实验确认，所谓"花屏"实为**分片开头不是完整 IDR/GOP、缺参考帧**导致（前约 2 秒，灰底占比 94%），与 stride 解密正确性无关——t≥2s 后各 stride 策略画面一致清晰。用 `trim_lead_blocks.py` 自动裁掉开头花屏段后即可**全程清晰播放**。stride 依赖 wasm 会话状态（相同 key 在不同会话可对应不同 stride），无法从头部字节拟合，但有参考帧后不影响画面。详见 [`docs/05-花屏根因确定与解决.md`](docs/05-花屏根因确定与解决.md)。

---

## 已知限制

- **stride 依赖会话状态**：相同 key 在不同 wasm 会话中对应不同 stride，无法从 NAL 头部字节拟合。但实验证明有参考帧后（t≥2s）各 stride 策略画面一致清晰，不影响实际观看。理论上的彻底方案是逆向 wasm VM 字节码中的 stride 计算函数。详见 [`docs/05-花屏根因确定与解决.md`](docs/05-花屏根因确定与解决.md)。
- **分片开头需裁剪**：直播切片开头约 2 秒缺参考帧会花屏，需先用 `tools/trim_lead_blocks.py` 裁掉；这是容器/编码层面问题，与 H5E 解密无关。
- **SPS/PPS/type7 直通**：目前仅处理 type1/type5；直播切片若不从 IDR 起，会出现少量参考帧错误。
- **策略会变**：官方 JS/wasm 与 CDN 策略会更新，本项目基于特定时间点的样本。
- **不同加密体系**：央视频 App 的 CMG 加密与 `tv.cctv.com` 的 H5E 不是同一套，不可混用结论。
- **BK 明文通道也会变**：`bkliveinfo` 的 `cKey` 构造与 TEA 常量可能随版本更新；失效时按 [`docs/07-维护手册.md`](docs/07-维护手册.md) 的排查顺序处理（先看 playurl 是否 200，再看 playlist 是否 403，最后核对常量）。
- **CDN 存在间歇性 IP 级限流**：playlist 偶发 403 属正常，换一次 `cKey` 通常会切到另一节点恢复；脚本已内置重试与旧缓存回退。

---

## 法律与免责声明

本项目仅用于**技术研究与学习交流**，旨在理解视频加密机制与验证解密算法的可实现性。使用者须：

- 遵守所在国家或地区的法律法规；
- 遵守相关服务条款，不用于侵犯版权、盗播或商业牟利；
- 仅对自己合法获取的内容进行分析。

作者不对任何不当使用承担责任。项目以“按原样”提供，不作任何明示或暗示担保。

---

## 致谢与参考

本项目的分析与实现参考了以下公开工作（仅作技术思路参考）：

- [`letr007/CCTVVideoDownloader`](https://github.com/letr007/CCTVVideoDownloader)：点播 H5E 解密内核（TEA、G 变换、EPB、PES/adaptation field 处理），本项目 C++ 内核在此基础上扩展直播 profile。
- [`woshishiq1/drpys`](https://github.com/woshishiq1/drpys) 的 `cctv-h5e-plugin-design.md`：auth-key 公式、直播 classic TEA 判断。
- [`xiaoxi-ij478/cctv-h5e-decrypt`](https://github.com/xiaoxi-ij478/cctv-h5e-decrypt)：wasm 封装、XHR→fetch、TS 重建与对拍方法。

---

<div align="center">

**如果本项目对你有帮助，欢迎 Star ⭐**

</div>
