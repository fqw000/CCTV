# 交接手册 · CCTV 直播 TV 版（V10.44）

> **✅ 当前版本：V10.44（versionCode 54）**。V10.25 的 403 根治方案仍是官方通道路由的基础；
> V10.36 之后新增了第三方直连（LibVLC）、IJK 内核修复、分组/频道覆盖层管理、搜索、
> 本地导入、校验后覆盖更新等，完整清单见 [`V10.44-VS-V10.36.md`](V10.44-VS-V10.36.md)。
> 下文 30 秒总览中的版本/文件数为早期记录，当前为 36 个 Java 文件 / 12928 行。
>
> **历史状态（2026-12-14，V10.25）**：播放链路已打通。冷启动首帧约 3.8s，连续 7 次换台
> BK 第 1 次取票成功、1920×1080，无降级 H5E。关键改动是接入官方调度池 `s.yangshipin.cn`
> 根治节点级 `403(403666)`，并缩短 H5E→BK 回切。证据与改动见 [`V10.25-FIX.md`](V10.25-FIX.md)、
> [`官方取流链路移植可行性评估.md`](官方取流链路移植可行性评估.md)。
> 下方 V10.10/V10.11 的告警是当时的历史更新，第 9 节「双栈改造」方向已被证伪，仅作存档。
>
> **🤖 云端自动构建**：推送 `main` 或打 `v*` tag 后 GitHub Actions 自动构建签名 APK，
> 配置与排错见 [`CI-BUILD.md`](CI-BUILD.md)。
>
> **⚠️ V10.10 实测更新（2026-12-13）**：本篇第 9 节"V10.10 双栈改造"的方向**已被实测证伪**——
> 当前 IPv4/IPv6 全部 403(403666)，根因是 CDN 按出口 IP 段做访问控制，换协议族无效。
> 已改为"快速降级 VDN + 启用预热丢片 + TLSv1.2 加固"，并在 MiTV4A 真机验证首片成功、首帧上屏。
> 详见 [`V10.10-FIX.md`](V10.10-FIX.md)。下面关于"双栈"的内容仅作历史存档，勿再执行。
>
> **⚠️ V10.11 更新（2026-12-13）**：切到手机热点后 BK 明文线路恢复（1080P、解码错误 0），
> 已被证伪的"只有 1 帧"问题随之消失（它本就是 H5E 降级兜底代价，非回归）。
> 本版把"焦点自动预览"改为静默预热取票 + 相邻频道预热，解决浏览频道列表卡顿与换台取票延迟。
> 详见 [`V10.11-CHANNEL-ZAP.md`](V10.11-CHANNEL-ZAP.md)。

> 目的：把项目从云端沙箱搬到**你自己的电脑**，用 `adb` 直连电视继续调试。
> 读完这一份就能独立开工，不需要再问任何背景。
>
> 阅读顺序：**第 1 节**（10 分钟跑通）→ **第 5 节**（代码在哪）→ **第 6 节**（怎么调）
> → **第 9 节**（下一步做什么）。

---

## 目录

1. [30 秒总览](#1-30-秒总览)
2. [环境准备](#2-环境准备)
3. [adb 直连电视](#3-adb-直连电视)
4. [构建 APK](#4-构建-apk)
5. [代码地图](#5-代码地图)
6. [调试工作流（黄金流程）](#6-调试工作流黄金流程)
7. [关键常量与接口](#7-关键常量与接口)
8. [已知坑（踩过的都在这）](#8-已知坑踩过的都在这)
9. [下一步：V10.10 双栈改造](#9-下一步v1010-双栈改造)
10. [历史资产与归档](#10-历史资产与归档)

---

## 1. 30 秒总览

| 项 | 值 |
|---|---|
| 包名 | `com.cctv.live` |
| 当前版本 | `versionCode 54` / `versionName 10.44` |
| 目标机型 | 小米电视 4A（`MiTV4A`），Android 6.0.1 / API 23 |
| 架构 | 单 Activity + 5 个自绘 `View` 页面，零 AndroidX；V10.13 起内置 IjkPlayer 软解内核 |
| 代码量 | 36 个 Java 文件 / 12928 行 |
| 产物 | `cctv-live.apk`（含 armeabi-v7a 软解 so，约 2.6 MB） |
| 播放链路 | 官方：`BkChannel`(取票) → `LiveProxy`(本地代理) → `VideoView`/`SoftPlayer`(可选内核)；第三方：`VideoView`(LibVLC) 直连 m3u8，失败回退代理 |
| **当前状态** | **已打通**：官方调度池 + HTTPDNS 根治 403，冷启动首帧 ~3.8s，连续换台稳定 |
| **H5E 解密状态** | **基本跑通（脚本约 97% / APK 约 92%）**：type5(IDR) stride 约 75% 已闭式（`key[0]&3==3 → key[3]或256`，**APK 已落地**）+ 25% 盲试（验证脚本 `tools/verify-h5e.js` 用「方向性 ratio」判据 + ffmpeg 已闭环，20/20 命中，APK 侧仍 BASE 兜底）；type1 恒 224；剩体育台约 2.5% 帧偶发竖条纹；卫视仍无 VDN 源 → [`H5E-STATUS.md`](H5E-STATUS.md) |

**三句话说明走过的弯路（历史）**：

1. 早期把 `403(403666)` 归咎于协议族：以为 IPv6 走 `live*.l2naXX` 集群正常、IPv4 走 `ens-*` 被拒；
   又发现 V10.1 为绕开「IPv6 不可路由」丢弃了 AAAA。于是 V10.10 做了双栈改造。
2. V10.10 双栈实测**证伪**：IPv4/IPv6 都可能被 403，协议族不是根因。
3. 真正的差异是**节点池来源**：原版查官方调度域名 `s.yangshipin.cn` 拿健康节点，
   我们只查三家 CDN 域名自身 DNS，被调度到被拒节点。V10.25 接入同一调度池后根治。

详见 [`V10.25-FIX.md`](V10.25-FIX.md)。

---

## 2. 环境准备

### 2.1 必需组件

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | **8**（11/17 也可，但需 `--release 8`） | `javac` / `keytool`；项目用 `-source 8 -target 8` |
| Android SDK Build-Tools | **30.0.3** | 提供 `aapt2` / `d8` / `zipalign` / `apksigner` |
| Android Platform | **android-23** | 只需 `android.jar` 作 bootclasspath |
| Python | 3.6+ | 跑 `tools/ysp_probe.py`，**无第三方依赖** |
| adb | 任意较新版本 | platform-tools 里自带 |

> **不需要 Gradle**，也不需要 Android Studio。整个构建就是 `aapt2 → javac → d8 → zipalign → apksigner` 五步，
> 全部写在 `build.sh` 里。

### 2.2 安装（macOS 示例，Windows/Linux 同理）

```bash
# JDK 8
brew install --cask temurin@8
# 或 Linux: sudo apt install openjdk-8-jdk

# Android 命令行工具（只要 build-tools + platform）
brew install --cask android-commandlinetools
sdkmanager "build-tools;30.0.3" "platforms;android-23" "platform-tools"

# 验证
javac -version        # 1.8.x
sdkmanager --list_installed | grep -E "build-tools|platforms"
adb version
```

记住 SDK 根目录，例如：

- macOS：`~/Library/Android/sdk`
- Linux：`~/Android/Sdk`
- Windows：`C:\Users\<你>\AppData\Local\Android\Sdk`

### 2.3 一键自检（推荐先跑这个）

装完上面这些，跑一次：

```bash
bash tools/check-env.sh
```

它会逐项检查 JDK / build-tools 的四个工具 / android-23 / adb 与已连设备 / Python 标准库 /
项目文件完整性，并在 `build.sh` 里的 SDK 路径与实际不符时直接提醒。全绿再往下走。

### 2.4 改 build.sh 的路径

`build.sh` 顶部写死了一个 Linux 路径，**第一件事就是改它**：

```bash
# 原：SDK=/root/android-sdk
SDK=~/Library/Android/sdk          # ← 改成你的
BT="$SDK/build-tools/30.0.3"
AJAR="$SDK/platforms/android-23/android.jar"
```

Windows 下建议装 Git Bash 或 WSL 跑 `build.sh`；如果不想装，手工执行这五条命令也一样（见 4.3）。

---

## 3. adb 直连电视

### 3.1 电视端准备（一次性）

小米电视 4A 路径（其他品牌类似）：

1. **设置 → 关于 → 版本号**，连按 5 次 → 提示「已进入开发者模式」
2. **设置 → 账号与安全** → 允许「ADB 调试」（有的型号叫「USB 调试」/「网络调试」）
3. **设置 → 网络 → 有线/无线** → 记下电视的 IP（例如 `192.168.1.23`）

> 小米电视有时把调试开关藏在「设置 → 系统 → 开发者选项」，且每次重启会关闭，需要重新打开。

### 3.2 连接

```bash
# 同一局域网
adb connect 192.168.1.23:5555

# 确认已连上（会列出设备序列号）
adb devices
# List of devices attached
# 192.168.1.23:5555   device

# 看设备信息，确认型号与系统版本
adb shell getprop ro.product.model      # MiTV4A
adb shell getprop ro.build.version.sdk  # 23
```

**连不上时的排查顺序**：

| 现象 | 原因 | 处理 |
|---|---|---|
| `Connection refused` | 电视没开 ADB 调试 | 回 3.1 打开 |
| `unable to connect ... :5555` | 端口不是 5555 | 试 `adb connect <IP>:4321`，或看设置页显示的端口 |
| 连上但 `offline` | 电视弹了授权框没点 | 电视屏幕上点「允许」（勾选「始终允许」） |
| `more than one device` | 连了多台 | 加 `-s 192.168.1.23:5555` |
| 装不上 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名与已装版本不同 | `adb uninstall com.cctv.live` 再装 |

### 3.3 常用命令

```bash
# 安装 / 覆盖安装
adb install -r cctv-live.apk

# 卸载（清掉设置与缓存）
adb uninstall com.cctv.live

# 启动 App
adb shell monkey -p com.cctv.live -c android.intent.category.LAUNCHER 1
# 或（API 23 上 monkey 更稳，am start 有时被 LEANBACK 拦截）

# 强制停止
adb shell am force-stop com.cctv.live

# 抓日志：只留 App 自己打的（最常用）
adb logcat -c                                  # 先清空
adb logcat -s System.out:I CCTV:I              # 只看 App 输出
adb logcat -s System.out:I > play.log          # 存文件

# 抓全量日志（含 MediaPlayer / 系统报错）
adb logcat > full.log

# 截图 / 录屏
adb exec-out screencap -p > screen.png
adb shell screenrecord --time-limit 20 /sdcard/a.mp4
```

> **电视上用遥控器操作，adb 只负责装包和收日志。** 需要模拟按键时可以：
> `adb shell input keyevent 19`（上）/`20`（下）/`22`（右）/`21`（左）/`23`（确定）/`4`（返回）

---

## 4. 构建 APK

> **云端构建（推荐）**：推送 `main` 或打 `v*` tag，GitHub Actions 自动用同款流程构建、
> 签名并上传 APK，无需本机装 SDK。配置见 [`CI-BUILD.md`](CI-BUILD.md)。

### 4.1 一条命令（本机）

```bash
cd app-tv
bash build.sh
```

`build.sh` 支持 CI 覆盖环境变量：`ANDROID_SDK_ROOT`（SDK 路径）、`JAVA_HOME`、`BUILD_TOOLS_VERSION`
（默认 36.0.0）；本机未设置时沿用你机器上的默认路径。签名口令可用 `KS_PASS`/`KEY_PASS` 覆盖。

输出末尾会打印签名校验和产物路径：

```
=== 验证签名 ===
Verifies
Verified using v1 scheme: true
Verified using v2 scheme: true
=== 产物 ===
-rwxr-xr-x 1 user staff 2.6M cctv-live.apk
构建完成: /path/to/app-tv/cctv-live.apk
```

### 4.2 签名信息（**别丢这个文件**）

| 项 | 值 |
|---|---|
| keystore | `cctv.jks` |
| storePass / keyPass | `cctv2026` |
| alias | （默认第一个） |

换签名会导致 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，必须卸载重装。**`cctv.jks` 已在仓库里，请一并保留。**

重建 keystore（万一丢了）：

```bash
keytool -genkeypair -v -keystore cctv.jks -keyalg RSA -keysize 2048 \
  -validity 10000 -alias cctv -storepass cctv2026 -keypass cctv2026 \
  -dname "CN=CCTV Live, OU=Dev, O=Local, L=NA, ST=NA, C=CN"
```

### 4.3 手工五步（不想用 build.sh 时）

```bash
BT=$SDK/build-tools/30.0.3
AJAR=$SDK/platforms/android-23/android.jar

rm -rf build gen && mkdir -p build/classes build/dex gen

# 1 资源编译
$BT/aapt2 compile --dir res -o build/res.zip

# 2 资源链接 + 生成 R.java
$BT/aapt2 link -I $AJAR --manifest AndroidManifest.xml --java gen \
  --min-sdk-version 23 --target-sdk-version 23 -o build/base.apk build/res.zip

# 3 Java 编译
find src gen -name '*.java' > build/sources.txt
javac -source 8 -target 8 -bootclasspath $AJAR -classpath $AJAR \
  -d build/classes @build/sources.txt

# 4 dex
find build/classes -name '*.class' > build/classes.txt
$BT/d8 --lib $AJAR --min-api 23 --output build/dex @build/classes.txt

# 5 打包 + 对齐 + 签名
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
$BT/apksigner sign --ks cctv.jks --ks-pass pass:cctv2026 --key-pass pass:cctv2026 \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out cctv-live.apk build/aligned.apk
```

### 4.4 升版本号

两处必须同时改，否则装机后分不清是哪版：

| 文件 | 字段 |
|---|---|
| `AndroidManifest.xml` | `android:versionCode` / `android:versionName` |
| `src/com/cctv/live/Nav.java` | `CCTV Live V10.x` 字符串（左下角显示） |

```bash
sed -i '' 's/android:versionCode="19"/android:versionCode="20"/; s/android:versionName="10.9"/android:versionName="10.10"/' AndroidManifest.xml
sed -i '' 's/CCTV Live V10.9/CCTV Live V10.10/' src/com/cctv/live/Nav.java
```

---

## 5. 代码地图

### 5.1 文件职责总表

| 文件 | 行数 | 职责 | 改它的频率 |
|---|---|---|---|
| `MainActivity.java` | 610 | 五屏调度、`VideoView` 生命周期、遥控键分发、`src` 调试钩子 | 低 |
| `LiveProxy.java` | **910** | **本地 HTTP 代理**：取流→拉 playlist→下 TS 分片→拼接推给播放器；403 处理与线路轮转都在这里 | **高** |
| `H5e.java` | 618 | H5E 解密内核（备用线路用，纯 Java 移植）。**结构全通，stride 已换 m=3 闭式 + type1 恒 224**（移除拟合树）；25% 非 m=3 盲试兜底已评估为 ROI 为负、暂缓——[`H5E-STATUS.md`](H5E-STATUS.md) | 低（已收敛，无需再动） |
| `Http.java` | 470 | **自写 HTTP/1.1 客户端**：DNS 解析、IP 池、逐 IP 重试、TLS、302、chunked | **高** |
| `BkChannel.java` | 461 | **取票**：cKey 签名（TEA+XOR）→ `bkliveinfo` → 解析出 playurl 列表；含 52 路频道参数表 | 中 |
| `GuideScreen.java` | 331 | 电视指南（EPG 网格） | 低 |
| `ChannelScreen.java` | 298 | 直播频道页（预览 + 5 列网格） | 低 |
| `EpgRepo.java` | 239 | EPG 拉取与缓存 | 低 |
| `SettingsScreen.java` | 240 | 设置页 | 低 |
| `Cctv.java` | 227 | 官网 VDN 线路调度（`auth-key` 签名）+ HTTP 封装 | 低 |
| `HomeScreen.java` | 175 | 首页 | 低 |
| `Ui.java` | 170 | 设计系统：颜色 / 字号 / 圆角 / 文字裁切 | 低 |
| `Channels.java` | 156 | 频道表（52 路，UI 用） | 中 |
| `PlayerOverlay.java` | 158 | 播放器 HUD（LIVE 胶囊、进度、提示） | 低 |
| `Nav.java` | 125 | 左侧侧边栏 | 低 |
| `Icons.java` | 87 | 矢量图标（Path 直绘） | 低 |
| `Diag.java` | 58 | 诊断输出（同时写 logcat / stdout / 屏幕） | 低 |
| `Prefs.java` | 58 | 设置存储 | 低 |
| `Screen.java` | 60 | 页面基类 | 低 |

> **V10.44 补充**：上表行数为 V10.25 时期快照。此后新增
> `ChannelEdit.java`（分组/频道覆盖层）、`Catchup.java`（catchup 模板展开）；
> `MainActivity` / `SettingsScreen` / `ChannelScreen` / `InputScreen` / `PlaylistRepo` /
> `EpgRepo` / `SoftPlayer` 均有较大改动，当前规模与职责见
> [`V10.44-VS-V10.36.md`](V10.44-VS-V10.36.md) 与 `README.md` 第七节。

### 5.2 播放链路的调用顺序

```
用户点频道
   ↓
MainActivity.play(channel)
   ↓
LiveProxy.start(channel)                      ← 起本地 ServerSocket（127.0.0.1:随机端口）
   ├─ BkChannel.playurls(cnlid, livepid, defn)     ← ① 取票：cKey 签名 → bkliveinfo → 2 条 playurl
   ├─ Http.get(playurl)                            ← ② 拉 playlist（m3u8）
   ├─ 解析出 TS 分片 URL 列表（继承 playlist 的鉴权 query）
   └─ 循环: Http.get(segUrl) → 写入本地 socket  → ③ 播放器读这个本地流
   ↓
VideoView.setVideoURI("http://127.0.0.1:port/stream")
```

**为什么要有 `LiveProxy`**：`VideoView` 只能播 URL，没法在中间插解密/重写 PTS，
而我们需要（a）把分片拼成连续流、（b）重写时间戳、（c）必要时走 H5E 解密。所以自己起一个本地 HTTP 服务喂它。

### 5.3 关键函数索引

| 想改什么 | 去哪个函数 |
|---|---|
| 加频道 | `BkChannel.java` 的 `static { ch("key","cnlid","livepid","defn"); }` + `Channels.java` 的 `add(...)` |
| 改取流签名 | `BkChannel.ckey(String)` / `teaEncrypt` / `xor` |
| 改 DNS / IP 选择 | `Http.candidates()` / `Http.get0()` / `Http.IP_STAT` |
| 改 403 处理 | `LiveProxy` 主循环里的 `switchNow` / `badHits` / `cdnHops` 分支 |
| 改分片取法矩阵 | `LiveProxy.POLICIES`（8 种请求头组合） |
| 改 CDN 域名池 | `LiveProxy.CDN_HOSTS` |
| 改 UI 颜色字号 | `Ui.java` |
| 改按键行为 | `MainActivity.onKeyDown` + 各 `*Screen.onKey` |

---

## 6. 调试工作流（黄金流程）

> **核心原则：先用 PC 验证网络侧，再上真机。** 之前 9 个版本里有 7 个是"机房测着好、真机就挂"，
> 因为沙箱出口和家庭宽带出口完全不同。`ysp_probe.py` 就是为消除这个盲区写的。

### 6.1 五步闭环

```
① PC 诊断（不用装包）
   python3 tools/ysp_probe.py cctv1
   python3 tools/ysp_probe.py cctv1 --v4     # 强制 IPv4
   python3 tools/ysp_probe.py --dns          # 协议族对照
        ↓ 通过
② 改代码
        ↓
③ Java 单元验证（HotSpot 上跑，不用打包）
   cd /tmp/nettest && java -cp out:json.jar com.cctv.live.T23
        ↓ 通过
④ 打包装机
   bash build.sh && adb install -r cctv-live.apk
        ↓
⑤ 真机抓日志
   adb logcat -c; adb logcat -s System.out:I > play.log
```

### 6.2 ① PC 诊断台用法

```bash
cd tools
python3 ysp_probe.py                    # 默认测 CCTV-1，走完整链路
python3 ysp_probe.py cctv5              # 指定频道
python3 ysp_probe.py --list             # 看全部 52 个频道代号
python3 ysp_probe.py --all              # 52 路全量汇总
python3 ysp_probe.py cctv1 --v4         # 强制 IPv4（复现电视 403 用这个）
python3 ysp_probe.py cctv1 --v6         # 强制 IPv6
python3 ysp_probe.py --dns              # 三个 CDN 域名 × A/AAAA 对照表
python3 ysp_probe.py cctv1 --scan       # 域名/请求方式/IP 三段扫描
python3 ysp_probe.py --url "<URL>"      # 只测一条现成 playurl
```

正常输出长这样：

```
[1] bkliveinfo   cctv1  cnlid=2024078201 livepid=600001859
    HTTP 200  193ms  3863B
    iretcode=0  defn=fhd  encrypt=0
    拿到 2 条线路

[2] playlist + 首片
  --- 线路1 ---
    playlist 200  736B  分片=3  EXT-X-KEY=False  107ms
    首片     200  2118196B  1920x1080  396ms
    OK 通了
```

它复刻了什么：cKey 签名（TEA + XOR，与 App 同算法）→ `bkliveinfo` → playlist → TS 分片 →
解 SPS 得分辨率。**改 `Http.java` 前后都先用它对照。**

### 6.3 ③ Java 单元验证（`T23`）

`Http.java` 的 IP 池逻辑不能靠打包试，用反射塞假 IP 列表直接验：

```bash
mkdir -p /tmp/nettest && cd /tmp/nettest
# 需要：Http.java / BkChannel.java / Channels.java / Cctv.java / Diag.java + json.jar
curl -sL -o json.jar https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
javac -encoding UTF-8 -d out -cp out:json.jar com/cctv/live/*.java
java -cp out:json.jar com.cctv.live.T23
```

三个用例与期望：A 正常候选 1 次命中；B 前塞 2 个死 IP 仍能跳过；C 必然 403 的 URL 试满后抛错。

### 6.4 ⑤ 真机日志怎么读

日志全部带 `CCTV|` 前缀。**一次成功播放**是这样的：

```
CCTV| ==== app start, MiTV4A / API 23 / 6.0.1 / 系统时间 2026-12-13 08:58:49 ====
CCTV| DNS bkliveinfo.ysp.cctv.cn → 18 个候选节点，首个 43.142.232.32
CCTV| bkliveinfo cctv1 取流 206ms，2 条线路，首选 hlsliveali-cdn.ysp.cctv.cn
CCTV| DNS hlsliveali-cdn.ysp.cctv.cn → 25 个候选节点，首个 119.167.193.19
CCTV| playlist 736B / 3 片 @ hlsliveali-cdn (tls)
CCTV| 首片 seq=xxx 2118196B / 396ms / 1080p          ← 这行出现就通了
CCTV| 已推 20 片 / 28416 KB
```

**一次失败**（当前状态）：

```
CCTV| IP 403 221.204.10.143 → 换节点
   …（重复 25 次）…
CCTV| 明文 HTTP 也失败 @bkhlsliveali-cdn: HTTP 403 [via=ens-vcache1.cn5275[,403666]]
CCTV| ✗ 拉流 → HTTP 403
CCTV| · 403 节点抖动 → 重取流 1/2 @hlsliveali-cdn.ysp.cctv.cn
   …（再 25 次）…
CCTV| ✗ 降级 H5E → Exception: ack!=yes: 该视频不存在
```

判读要点：

| 关键字 | 含义 |
|---|---|
| `IP 403 xxx → 换节点` | IP 池在换 IP（正常机制） |
| `已试满` | 这个 URL 的 6 个 IP 额度用完了 |
| `via=ens-vcache*/ens-cache*/cache*` | 落到回源被拒的集群 |
| `via=live*.l2naXX / l2nmXX` | 落到正常集群 |
| `403666` | **回源 403 透传码**，不是票过期 |
| `ack!=yes: 该视频不存在` | VDN 官网线路没有该频道（卫视全部如此） |
| `首片 xxxms / 1080p` | **成功标志**，出现即通 |

### 6.5 屏幕上也能看诊断

`Diag.java` 会把**最后一条错误画在播放页左下角**（`↯` 开头那行）。
电视上抓日志不方便时，拍一张照就能定位卡在哪一步 —— 见 `screenshots/` 里的例子。

---

## 7. 关键常量与接口

### 7.1 取流（BK 明文通道）

```
POST https://bkliveinfo.ysp.cctv.cn/  （无路径，只有 query 的 URL 要补 "/"）
参数: cKey / guid / livepid / cnlid / defn / flowId / ...
返回: iretcode=0 + playurl[]（通常 2 条：主 + 备）+ backurl_list
```

| 常量 | 值 | 位置 |
|---|---|---|
| `CK_PLATFORM` | `4330403` | `BkChannel.java` |
| `CK_APPVER` | `V8.22.1035.3031` | `BkChannel.java` |
| TEA 密钥 | `59b2f7cf725ef43c34fdd7c123411ed3` | `BkChannel.java` |
| XOR 掩码 | `110DBEC10C23E7D2E56A1CAD6914EF1B` | `BkChannel.java` |

**`(cnlid, livepid)` 必须严格配对**，错配任一项返回 `iretcode=400`。`cnlid` 只在官方端
`liveinfo` 接口响应里回填，无法反推 —— 加卫视必须抓包，见 README 第十四节。

### 7.2 请求头（CDN 只认这个组合）

```
User-Agent: qqlive
Referer: https://live.cctv.cn/
Accept: application/vnd.apple.mpegurl,application/json,*/*
```

实测：UA 换成浏览器 / 空 / stagefright 在机房出口**也能 200**，所以不是 UA 白名单；
但 `Referer` 与 query 必须保留。详见 README 第十五节。

### 7.3 vkey 语义（重要）

- **只签文件名，不绑设备**：改 `br`/`fmt`/UA 仍 206，去掉 vkey 或改文件名 → 403
- **路径级，跨 CDN 集群通用**：同一张票在 `bkhlsliveali` / `hlsliveali` / `live-dtocnc` 都有效
- **有效期**：`vkey_renew_interval=14400`（4 小时），App 内缓存 25 分钟

### 7.4 三条线路对比

| 线路 | 入口 | 清晰度 | 加密 | 备注 |
|---|---|---|---|---|
| **BK（主）** | `bkliveinfo.ysp.cctv.cn` | 1920×1080 | 明文 | 52 路全覆盖，含卫视 |
| VDN（备） | `vdnx.live.cntv.cn` | 720P | H5E（视频加密/音频不加密） | **只有央视，无卫视** |
| 点播 | `playvinfo.ysp.cctv.cn` | 480P | 明文 MP4 | 与直播无关，勿混 |

> VDN 是黑屏/花屏的元凶：BK 一失败就降级到它，于是「有声音没画面」。
> 卫视降级必然全黑（VDN 没有卫视源，`ack!=yes`）。
>
> 而 VDN 这条线本身要过 H5E 解密。**旧的拟合树会判错 stride，成片马赛克**；
> 现已换成 m=3 闭式（约 75% IDR 直接算对）+ type1 恒 224，端到端复验 5 频道不劣于离线盲试最优。
> 所以「降级成功」不等于「能看」——判断依据见 [`H5E-STATUS.md`](H5E-STATUS.md) 第 3 节。

### 7.5 回看（timeshift）接口状态（2026-12-14 摸清，尚未接 UI）

- 回看与直播**共用 VDN 调度入口**，区别只在：取 `manifest.hls_cdrm_timeshift`，再**成对**拼
  **毫秒级**定位参数 `begintimeabs=<startTime×1000>&endtimeabs=<endTime×1000>`。
- 旧写法（秒级 + 漏 `endtimeabs`）会定位错乱，已勘误并修复 `src/fetch/cctv_epg.py`。
- 回看分片与直播同种 **H5E 加密**，解密链路完全复用 `H5e.java`；TS 时间戳为绝对 Unix 秒，需 `retimestampTs`。
- 回看窗口官方 7 天、实测约 13 天（随 CDN 节点而异）。
- 完整规范（含 auth-key 签名、逐步骤 URL/请求头/响应、curl 示例、APK 接入伪代码）：
  仓库根 [`docs/10-回看接口说明.md`](../../docs/10-回看接口说明.md)。
- 本地端到端测试工具：`src/fetch/replay_test.py`（取流 + H5E 解密 + 生成 `local.m3u8` 供 VLC 播放）。
- **接入 APK 的最小改动**：`Cctv.java` 新增 `getTimeshiftM3u8(channel, startSec, endSec)`，
  `LiveProxy` 取流入口从直播 master 切到回看 master，`selectVariant`/`fetchSegment`/H5e/`retimestampTs` 原样复用；
  入口落点 `GuideScreen` 已结束节目加「回看」动作。

---

## 8. 已知坑（踩过的都在这）

### 8.1 网络与 CDN

| # | 坑 | 真相 |
|---|---|---|
| 1 | 「403 = 频道被封」 | **错**。V10.3 据此永久拉黑频道，一次抖动就永远降级。真因是节点/协议族 |
| 2 | 「403 = 票过期」 | **错**。同一秒同一票换个 IP 就 200 |
| 3 | 「反复重试能好」 | 同一 URL 连打 3 次得 200/403/403 —— 换 IP 才有用，重试同一 IP 没用 |
| 4 | `playlist` 200 但分片 403 | 两套集群：列表走 A 集群、分片走 B 集群，各自独立鉴权 |
| 5 | `liveinfo` 恒 400 | `Http.java` 对无路径 URL（`https://host?k=v`）把请求行写成 `GET ?k=v`，已修 |
| 6 | 机房测得通、真机全灭 | 出口 IP 段不同，CDN 策略不同。**别在机房下结论** |
| 7 | **IPv4 全灭 / IPv6 全通** | 当前主因。联通家庭宽带 IPv4 落到 `ens-*` 集群被回源拒绝 |

### 8.2 播放器

| # | 坑 | 真相 |
|---|---|---|
| 8 | `dts gap 8000001` + `packet dropped new stream` | 分片间 PTS 不连续，必须重写时间戳 |
| 9 | `concealing 3600 errors in I frame` | PES 长度没重算 + 首帧没预热 |
| 10 | `what=100`（`MEDIA_ERROR_UNKNOWN`） | 不是解码失败，是**首片等了 14 秒**（LibVLC caching 仅 1~2 s） |
| 11 | 反复重建播放器 | 每次 `setVideoURI` 都会重建；切台要主动取消旧连接 |
| 12 | 只有声音没画面 | 降级到了 H5E 线路（音频不加密、视频加密），不是 bug 是兜底代价。旧拟合树 type1 准确率仅 55%；现已换 m=3 闭式 + 恒 224，约 75% IDR 直接算对，剩 25% 非 m=3 未盲试（个别反例靠下个 IDR 刷新） |
| 13 | `segSequence()` 只认纯数字 | cctv5 的分片带前缀，曾被整体跳过 |

### 8.3 系统与构建

| # | 坑 | 真相 |
|---|---|---|
| 14 | Android 6 上 IPv6 不可路由时全黑 | 8 秒连接超时被第一条 AAAA 吃光 → V10.1 才改成只走 IPv4。**V10.10 要改成双栈竞速** |
| 15 | 模拟器 SIGILL 崩溃 | TCG 缺 SSE4.2，`libstagefright_soft_avcdec` 直接挂，**与 App 无关**，别去查代码 |
| 16 | `API 23` 的 WebView 不支持 WASM | Chromium 44~51，需要 Chrome 57+。所以不能在电视上跑官网 wasm |
| 17 | 签名不一致装不上 | 必须 `adb uninstall` 重装，keystore 固定为 `cctv.jks` |
| 18 | `am start` 被 LEANBACK 拦截 | 用 `monkey -p com.cctv.live -c android.intent.category.LAUNCHER 1` |

---

## 9. 下一步：V10.10 双栈改造

### 9.1 目标

让 `Http.java` 同时使用 AAAA 与 A：**IPv6 先试，1.2 秒连不上立即回退 IPv4**，
并记住每个 host 的优选协议族，避免每片重赌。

### 9.2 为什么不能简单反转

V10.1 就是因为盲目走 IPv6 而全黑（那次这台电视的 IPv6 恰好不可路由）。
如果直接把 `instanceof Inet4Address` 改成 `instanceof Inet6Address`，一旦 IPv6 不可路由
就会重演「8 秒超时吃光、播放器退出」。所以必须**短超时 + 快速回退 + 记忆**。

### 9.3 具体改法

**（1）`Http.java` 的 `candidates()`（约 145~200 行）**

当前把结果塞进 `List<String>`，需要带上协议族：

```java
// 现在
if (a instanceof Inet4Address) { ... got.add(ip); }

// 改成
if (a instanceof Inet6Address) {
    String ip = a.getHostAddress();
    int p = ip.indexOf('%');                 // 去掉 scope id：fe80::1%wlan0
    if (p > 0) ip = ip.substring(0, p);
    if (!ip.startsWith("fe80")) {            // 链路本地不可用
        if (!v6.contains(ip)) v6.add(ip);
    }
} else if (a instanceof Inet4Address) {
    if (!v4.contains(ip)) v4.add(ip);
}
// 排序：v6 全部在前，v4 在后；各自内部按健康度排
```

**（2）`Http.get0()` 的连接超时按族区分**

```java
boolean isV6 = ip.indexOf(':') >= 0;
int connTimeout = isV6 ? 1200 : 3000;        // IPv6 要么秒通要么不可达
```

**（3）单个 host 的族降权（关键）**

```java
// 静态表：host -> 该族被禁用的截止时间
static final Map<String, Long> FAMILY_BAN = new HashMap<String, Long>();

// IPv6 抛 EHOSTUNREACH / SocketTimeout / ConnectException
// → 这不是"这个 IP 坏了"，是"这个 host 的 IPv6 走不通"
// → 整个族禁 5 分钟，直接跳到 IPv4，不要逐个试 4 个 AAAA 各吃 1.2 秒
if (isV6 && isUnreachable(e)) {
    synchronized (FAMILY_BAN) { FAMILY_BAN.put(host + "|6", now + 300_000L); }
    break;   // 跳出 v6 循环
}
```

**（4）`Prefs.java` 加强制开关**

```java
// "forceIpv4"：老机型 IPv6 坏掉时手动锁死，避免每片先吃 1.2 秒
boolean force4 = prefs.getBoolean("forceIpv4", false);
```

设置页（`SettingsScreen.java`）加一行「网络：自动 / 强制 IPv4」。

### 9.4 顺手该做的第二件事：线路顺序

`bkliveinfo` 返回的 2 条线路**首选是 `bkhlsliveali`**，但实测它最容易 403：

| 环境 | `hlsliveali`（线路1） | `bkhlsliveali`（线路2） |
|---|---|---|
| 沙箱（新加坡 IPv4） | 200 / 首片 1.8 MB | **403 / 238 B** |
| 用户 PC（河南联通 IPv6） | 200 / 首片 2.1 MB | **403 / 238 B** |
| 用户电视（河南联通 IPv4） | 403 全灭 | 403 全灭 |

两处独立环境里 `bkhlsliveali` 都稳定 403，而 `hlsliveali` 稳定 200。
所以 `LiveProxy` 选线路时**不应盲信服务端给的顺序**，建议按域名优先级排序：

```java
// 期望优先级（越靠前越优先试）
1. hlsliveali-cdn.ysp.cctv.cn
2. live-dtocnc-cdn.ysp.cctv.cn
3. mobileliveali-cdn.ysp.cctv.cn   （兵团卫视等单线路频道只有这个）
4. bkhlsliveali-cdn.ysp.cctv.cn    （放最后）
```

这样即使不改协议族，也能省掉每个频道开局先撞一次 403 的 200~400 ms。

### 9.5 验证顺序（严格遵守）

1. **PC 侧先证明假设**（不改代码）：
   ```bash
   python3 tools/ysp_probe.py cctv1 --v4    # 期望：复现 403
   python3 tools/ysp_probe.py cctv1 --v6    # 期望：稳定 200
   python3 tools/ysp_probe.py --dns         # 三个域名 × 两族对照表
   ```
   若 `--v4` 也能 200，说明假设错了 —— 差异在别处（时间/代理/TLS 指纹），**停下来重新分析**。

2. **Java 侧单测**：扩 `T23` 加两个用例
   - D：候选列表前 3 个是假 IPv6（`2001:db8::1`），应 1.2 s×1 后放弃整族、跳 IPv4 成功 —— **总耗时 < 3 s**
   - E：`forceIpv4=true` 时不应出现任何 IPv6 尝试

3. **真机**：装包后看日志应有
   ```
   DNS hlsliveali-cdn... → 30 个候选（v6=4 v4=16）
   IP 不可达 2408:8726:... → 该 host 禁 IPv6 5 分钟   （若 IPv6 确实不通）
   playlist 200 ... / 或直接 v6 命中
   首片 xxxms / 1080p
   ```

### 9.6 如果 IPv6 在电视上根本不通

那就说明电视网络完全没有 IPv6（只有 DNS 返回了 AAAA，实际不可路由）。此时：
- 双栈改造仍然值得做（快速失败，不再吃满 8 秒）
- 但 403 还在 → 需要新思路。备份方向：
  1. 让电视走**手机热点**（不同出口段）验证是否 IPv4 段被封
  2. 抓官方 iOS App 在同网络下的 HAR，看它请求的确切 URL/头（可能与我们的差一个参数）
  3. 检查电视系统时间（偏差 >5 分钟会让 CDN 的 `svrtime` 校验失败）

---

## 10. 历史资产与归档

| 位置 | 内容 |
|---|---|
| `docs/logs/logcat-V10.9-1213.txt` | V10.9 真机全量日志（4528 行），当前 403 的第一现场 |
| `docs/COMBAT-LOG.md` | 403 排错全过程（五轮，含被推翻的结论） |
| `docs/API.md` | 接口与参数速查表 |
| `docs/H5E-STATUS.md` | **H5E 解密进度档案**（拆开了什么 / 卡在哪 / 三条攻关路线 / 复现命令） |
| `tools/ysp_probe.py` | PC 诊断台（v2，含 `--dns` / `--v4` / `--v6`） |
| `tools/check-env.sh` | 环境自检（JDK/SDK/adb/Python/项目文件） |
| `screenshots/` | 模拟器逐屏截图 |
| `README.md` | 主文档：架构、UI、设计系统、版本演进、全卫视登记表 |

### 与大屏无关但可能用到的

| 位置（原沙箱） | 说明 |
|---|---|
| `/workspace/h5e-research/` | 央视频官方 wasm 原件（92 KB，V2.1.1）、`.wat`、导出表。**仅当需要完美化 H5E 时才用** |
| `/workspace/cctv-decrypt-tool/` | C++ 版 H5E 解密工具（PC 端） |
| `/workspace/cctv_epg.py` | EPG + 回看接口脚本（已修复毫秒级成对定位，见 §7.5） |
| `/workspace/cctv-local-test/` | 本地取流/解密验证套件（含 `replay_test.py` 回看端到端测试） |

> H5E 完美化（精确逆向 wasm 求 25% 非 m=3 的闭式）已降级为「BK 全线失效」时才启动的备选，当前优先级在双栈之后。
> **请注意：核心 stride 已大部分解决（m=3 闭式 75% + type1 恒 224，APK 已落地）**，
> 验证脚本 `tools/verify-h5e.js` 已用「方向性 ratio」判据把 25% 非 m=3 盲试闭环（20/20 命中）；
> 剩「APK 侧接盲试（需 MediaCodec）」与「体育台约 2.5% 帧偶发竖条纹」两个尾巴，均评估为 ROI 为负 / 不确定，**暂缓**。
> 进度、分项百分比与可复核数据都在 [`H5E-STATUS.md`](H5E-STATUS.md)，
> 改动前先读那份，不要只看这里的一句话结论。

---

## 附：一分钟自检清单

装包前逐条打勾，能省掉一半返工：

- [ ] `adb devices` 能看到电视
- [ ] `bash build.sh` 末尾是 `构建完成`，无 `error:`
- [ ] `aapt2 dump badging cctv-live.apk | head -1` 的 versionName 是这次要发的版本
- [ ] `python3 tools/ysp_probe.py cctv1` 在本机能 200（否则先解决网络侧，别怪 App）
- [ ] 改过 `Http.java` / `LiveProxy.java` → 先跑 `T23`
- [ ] 装机后 `adb logcat -c` 清一次，再抓新日志
- [ ] 日志里搜 `首片`，出现 `xxxxms / 1080p` 才算通
