# 影视流（VOD）播放能力整改方案

> 2026-12-18。`feat/media3-exoplayer` 分支。用户明确：不参考 `vod-preview`（不成熟）。
> 本报告先给完整整改方案，再交付**阶段 0 核心 POC**（暂停不重拉流 / seek / 倍速 / 进度记忆）。

## 一、问题定义

当前播放链路是为 **IPTV 直播流**设计的：

- `ControlHud.onSeek(minutes)` 是 EPG 回看（catchup）语义，不是点播进度 seek
- `PlayerOverlay` 进度条是"直播进度"（当前时间在节目中的位置）
- `restartPlayer()` 每次都 `stop()` + `setDataSource()` + `start()`
- 三内核只暴露 `start/pause/stop`（Media3 多一个 `position()`），**没有统一的 seek / duration / speed 抽象**

后果：第三方列表中的影视流（mp4 / HLS 点播）暂停后恢复，走的是 `restartPlayer` → 重新拉流 → **从头播放**。

用户要求支持：快进、快退、播放历史、倍速播放、跳过片头片尾、为后续剧集做准备。这需要重新设计播放器抽象与遥控交互。

## 二、行业方案与 UHF 参考

### 2.1 行业方案（Android 官方 / Media3）

Android 媒体应用架构的核心思想：**播放器接口统一 + 控制层与界面分离**。

- Media3 `Player` 接口统一定义：play/pause/seekTo、`getCurrentPosition`/`getDuration`、播放列表、`setPlaybackSpeed`
- `MediaSession` + `MediaController`：界面只与控制器通信，不直接碰播放器；系统遥控/耳机/车机都能统一控制
- `SimpleBasePlayer`：自定义播放器时只需实现 `getState()` + 声明支持的命令，减少实现量
- 进度条 UI 不用事件回调，按固定间隔轮询 `getCurrentPosition()`

### 2.2 UHF.ipa 可借鉴点

从 `Player.strings` 提取的功能集：
- `TAB_HISTORY`（观看历史）、`TAB_EPISODES`（剧集）、`TAB_NEXT`/`Play next episode` / `Autoplay next episode`
- `COMMAND_PALETTE` 分区：Controls / Audio track / Video track / Video settings / Statistics
- `MENU_DELAY_ROW`（音画延迟）、`Allow pausing live streams`
- 多内核切换（AVKit / VLCKit / KSPlayer）

**注意**：UHF 本质是 IPTV 客户端，其"剧集/下一集"是 EPG 剧集概念，不是真正的 VOD 点播。本项目只借鉴**交互层设计**（历史、剧集入口、按键面板分区），内容模型另建。

## 三、总体架构（整改后目标态）

```
                    ┌─────────────────────────┐
                    │   PlaybackRequest       │  统一播放请求
                    │  {url, headers, kind,   │  kind = LIVE | VOD
                    │   title, startPosMs,    │
                    │   onProgress, onEnded}  │
                    └───────────┬─────────────┘
                                │
                ┌───────────────┴───────────────┐
                │                               │
        ┌───────▼────────┐            ┌─────────▼────────┐
        │ LivePlayback   │            │ VodPlayback       │
        │ - 频道/EPG     │            │ - 影视元数据/分集 │
        │ - BK/H5E 线路  │            │ - 历史/续播/片头  │
        │ - 直播回看     │            │ - 倍速/seek/下一集│
        └───────┬────────┘            └─────────┬────────┘
                └───────────────┬───────────────┘
                                │
                    ┌───────────▼─────────────┐
                    │  PlaybackController     │  统一抽象（新增）
                    │  play/pause/seek/speed  │
                    │  position/duration      │
                    └───────────┬─────────────┘
                                │
              ┌─────────────────┼─────────────────┐
              │                 │                 │
      ┌───────▼──────┐  ┌───────▼──────┐  ┌───────▼──────┐
      │ VideoView适配│  │ IJK 内核适配 │  │ Media3适配   │
      │ (默认/首选)  │  │ (备选)       │  │ (可选/非默认)│
      └──────────────┘  └──────────────┘  └──────────────┘
```

**关键设计原则**：
1. 直播逻辑**零改动**（BK/H5E、EPG、线路切换继续走原链路）
2. VOD 是新增的 PlaybackKind，只在 VOD 分支启用新交互
3. 统一抽象只做"能力并集"，各内核按支持情况声明；**不绑定 Media3**
4. **不依赖 Media3**：Media3 仅作为可选适配（唯一价值是可系统截屏），默认/首选是系统 VideoView（LibVLC，API23 原生 seekTo/getDuration/setPlaybackSpeed），IJK 为备选。APK 体积与构建链不被 Media3 绑架——用户明确最终版可能不保留 Media3

## 四、核心抽象设计（阶段 0 POC 落地）

新增 `PlaybackController`（包装 Media3Player 实例），提供：

| 能力 | 方法 | 说明 |
|---|---|---|
| 播放/暂停 | `play()` / `pause()` | 真正的 ExoPlayer pause，**不再重新 setDataSource** |
| 跳转 | `seekTo(long ms)` | 快进/快退 |
| 时长 | `duration()` | 新增到 Media3Player |
| 位置 | `position()` | 已有 |
| 倍速 | `setSpeed(float)` / `speed()` | 0.5x ~ 2.0x |
| 进度回调 | `onProgress` 轮询 | 每 1s 更新 UI + 记忆 |
| 结束回调 | `onEnded()` | 触发续播/下一集 |

暂停恢复的根治：VOD 模式下 `pause()` 只调 `player.setPlayWhenReady(false)`；恢复只调 `setPlayWhenReady(true)`，**完全不进入 restartPlayer**。

## 五、遥控交互设计（Nuvio / NuvioTV / UHF 参考）

用户提供的 NuvioTV 截图（IMG_7985~7991）确立目标交互形态：

### 5.1 主播放界面（三层结构，全部在**同一个 overlay** 上，不新建窗口）

```
┌────────────────────────────────────────────┐
│ 顶部：                    投屏 锁屏 返回    │
│              1.25x（倍速状态常驻显示）      │
│                                            │
│           ⏪10s      [▶/❚❚]      ⏩10s    │  ← 中央三大控件（大号）
│                                            │
│  走马上任                                   │
│  第1季 第26集                               │
│  ━━━━━━━━━━━━●━━━━━━━━━━━━━━━━━ 16:23/32:35│  ← 进度条 + 时间（右侧）
│  ▶| CC [倍速] ☁ 画中画 编辑 比例 ⓘ 工具 ⚑ < │  ← 底部工具栏（图标行）
└────────────────────────────────────────────┘
```

- **中央三大控件**：快退 10s / 播放暂停（大号）/ 快进 10s —— 焦点在此三键间左右移动
- **倍速**：顶部居中常驻显示（1x/1.25x/2x），底部工具栏有倍速图标进入选择
- **进度条**：绿色填充 + 右侧 `当前/总时长`；遥控左右快进快退时进度条实时动
- **底部工具栏**：下一集 / CC 字幕 / 倍速 / 云端 / 画中画 / 编辑 / 比例 / 信息 / 设置 / 标记 / 更多
- **左上**：影片名 + 季/集信息；**右上**：投屏 / 锁屏 / 返回

### 5.2 右侧半屏抽屉面板（不遮住影片主体）

- **剧集面板**（IMG_7989）：季度 tab + 分集列表（当前集高亮绿框），选集即播
- **来源/线路面板**（IMG_7988）：按源 tab 过滤 + 线路列表（当前线路标"播放中"），包括 1080P/4K 官方线路
- **字幕面板**（IMG_7987）：语言选择 + "点按获取字幕"

### 5.3 技术信息浮层

切换倍速时短暂显示详细技术信息：来源、视频编码器（AVC/分辨率/帧率）、音频编码器（AAC/Stereo/采样率）——借鉴自 Nuvio 长按倍速的表现。

### 5.4 遥控键位映射

| 按键 | 直播（现状不变） | VOD（目标态） |
|---|---|---|
| 左 / 右 | 快退/快进 1 分钟（回看） | 中央控件左右移动；在进度条焦点时快退/快进 10s |
| 上 / 下 | 换台 | 中央控件 ↔ 底部工具栏 ↔ 进度条 焦点切换 |
| 确定 | 暂停/恢复 | 播放/暂停；在图标/分集/线路项上则选中 |
| 菜单键 | 频道 HUD | 打开右侧抽屉（剧集/来源/字幕 tab） |
| 返回 | 退出 | 关抽屉 → 退出（保存进度） |

**POC 阶段简化**：先做"中央三控件 + 进度条 + 倍速 chip"（复用 PlayerOverlay 绘制），抽屉面板与技术浮层留到阶段 2/3。

## 六、数据模型（阶段 1+，POC 先不做）

- `VodProgress`：`{contentKey, positionMs, durationMs, watched, updatedAt}` → SharedPreferences `cctv_vod_progress`
- `VodHistory`：最近观看列表
- 影视流识别：从 m3u 的 `#EXTINF` group-title / 文件扩展名 / API 响应 `stream.url` 识别
- 剧集信息：阶段 2 从 m3u 标题解析或 API 元数据获取（用户确认两种形态都存在）

## 七、分阶段实施计划

| 阶段 | 内容 | 交付 | 状态 |
|---|---|---|---|
| **0 · 核心 POC** | 统一抽象（VodPlayer）；Media3 适配器（仅验证用）；**复用 PlayerOverlay** 在进度条区扩展 VOD 控件（不新建窗口）；调试入口 | 真机验证：暂停不从头、seek、倍速、duration 识别 | **本次实施** |
| 1 · 流识别与接入 | m3u 影视流识别（`#EXTGRP:电影/xxx` + `.mp4` 后缀 + 头部注释）；API/addon stream URL 接入；PlaybackRequest | 第三方列表里的影视流自动走 VOD 模式 | 待做 |
| 2 · 历史与续播 | VodProgress 持久化；播放历史页；继续观看；剧集/下一集 + 右侧剧集抽屉 | 关闭后重进可续播（Nuvio 式剧集面板） | 待做 |
| 3 · 片头片尾与交互 | 跳过片头片尾（记忆 + 手动）；中央三控件 + 底部工具栏 + 来源/字幕抽屉；技术信息浮层 | Nuvio 级遥控体验 | 待做 |
| 4 · 内核适配（去 Media3 依赖） | **系统 VideoView 适配（默认）** + IJK 适配（备选）；Media3 仅保留可选；最终版可移除 | 三内核通用、APK 不被 Media3 绑架 | 待做 |
| 5 · 回归与优化 | 直播链路零回归验证；性能与内存 | 稳定版本 | 待做 |

## 八、POC 范围与验收标准

**本次 POC 只做阶段 0**，明确不包含：影视流自动识别、剧集/下一集、历史页、片头片尾自动检测、IJK/VideoView 适配。

验收标准：
1. 通过调试入口播放一个 mp4/HLS 点播流
2. 暂停 5 秒后恢复，进度从暂停点继续（不从头）
3. 左右键 seek ±10s，进度条与 position 同步
4. 倍速切换 1x → 2x → 0.5x，播放速度真实变化
5. 退出后重进，从记忆位置续播
6. 直播频道播放完全不受影响（回归验证）

## 九、风险与约束

- **APK 体积**：POC 复用已引入的 Media3，不新增依赖
- **API23 兼容**：Media3 1.5.1 minSdk21，seek/speed 在 API23 可用
- **直播零回归**：VOD 走独立入口，不改 `playCurrent/restartPlayer` 主链路
- **影视流识别**：阶段 1 才做，POC 用调试入口指定 URL，避免误伤直播

---

## 九、阶段 0 POC 实施结果（2026-12-18）

### 已交付

- `VodPlayer.java`：统一播放抽象（open/pause/resume/seekBy/setSpeed/position/duration/skipToIntro/skipToOutro + 进度记忆）——**暂停只调底层 `setPlayWhenReady(false)`，不重新 setDataSource，根治"暂停恢复从头播放"**
- `Media3Player.java`：加 `duration()/seekTo()/setSpeed()/speed()`，STATE_READY 时上报 duration（识别数据）
- **复用 `PlayerOverlay`**：在原有进度条区域扩展 VOD 模式——进度条显示 position/duration，chip 标签区显示「倍速/跳片头/跳片尾」，**未新建任何 HUD 窗口**（用户明确要求）
- MainActivity：`--es vodurl <url> --es vodname <name>` 调试入口；VOD 按键独立路由；直播链路在 VOD 模式下不启动

### 真机验证（MiTV4A，本地 3 分钟 mp4）

| 验收项 | 结果 | 证据 |
|---|---|---|
| duration 识别 | ✓ | `VOD 识别 duration=180000 → 点播流`、`Media3 READY duration=180000 (VOD候选)` |
| 暂停不从头 | ✓ | 暂停 5s：pos 仅 +1.8s；恢复后从 22269ms 继续，未回 0 |
| 快进快退 | ✓ | 右键 +10s（33991→46300）、左键 -10s（46300→39356） |
| 倍速 | ✓ | 菜单键 1x→1.25x；9s 内 pos +10.7s（≈1.25x）；chip 显示「倍速 1.25x」 |
| 进度条 UI | ✓ | `0:50 / 3:00` + 橙色进度点，复用 PlayerOverlay 原进度条位置 |
| 直播无干扰 | ✓ | VOD 模式不启动 proxy/EPG/watchdog；直播频道播放未受影响 |

### 已知边界（非 bug）

- 进度记忆会把测试片定位到上次位置；若记忆位置接近末尾，tick 首帧即进入 ended 分支，进度条停留在旧值。换 URL（加查询参数）即可验证正常流程。阶段 2 需完善"续播起点距末尾 <30s 则从头播"的规则。

### 关于 Media3 的定位（用户明确）

POC 用 Media3 作为**验证载体**，但**不是最终依赖**：
- 统一抽象 `VodPlayer` 不绑定 Media3，阶段 4 将补系统 VideoView（默认）与 IJK 适配器
- Media3 唯一价值是可系统截屏；APK 2.6MB→13MB + Gradle/JDK17 构建链的代价，用户仍在评估最终版是否保留
- 若最终移除 Media3，只需替换 VodPlayer 内部适配器，UI/交互/进度记忆代码零改动

### 交互目标态（Nuvio 参考，用户截图 IMG_7985~7991）

已在第五节更新：中央三大控件（⏪10s/播放暂停/⏩10s）+ 顶部倍速 + 底部工具栏 + 右侧半屏抽屉（剧集/来源/字幕）+ 技术信息浮层。POC 先做"中央三控件 + 进度条 + 倍速 chip"，抽屉与浮层留阶段 2/3。

---

## 十、控件交互定稿（2026-12-18，commit 320b409）

用户明确：控件放**进度条下方**、**默认显示图标、焦点才显示文字**、**次要信息折叠**、**原有信息标签（频道名/线路/清晰度）保留不变**。

### 最终布局（自下而上）
```
频道名 · 线路 · 清晰度        ← 原有标签，原样保留
影片名
━━━━━━●━━━━━━━━━━━  0:29 / 3:00   ← 进度条
[暂停/播放] << >> 1x |< |> 剧 多   ← 图标行（焦点项显文字，其余显图标）
```
按「多」展开折叠行：`媒体信息 网 CC 音 源 比 <`（焦点显文字），按返回收起。

### 功能覆盖清单（用户列举的功能逐项归类）
| 功能 | 处理 |
|---|---|
| 暂停/播放、快退、快进 | ✅ 真实现（POC） |
| 播放速度、跳过片头、片尾 | ✅ 真实现（POC） |
| 剧集 | ⏳ 占位 toast「阶段2」（需剧集数据源） |
| 媒体信息、网络质量、填充拉伸 | ⏳ 占位 toast「阶段3」（显示类，可做） |
| 字幕、音轨、来源 | ⏳ 占位 toast「阶段1-3」（需数据源/线路/字幕文件） |

### 关键约束
- 图标必须用 ASCII/中文（`<< >> 1x 剧 多 网 CC 音 源 比`），电视字体不支持 Unicode 图形符号（❚◀▶ⓘ♫ 等会显示成方框）——这是本项目第二次踩坑（前次 EPG 偏移量箭头），列为长期约定。
- 原有信息标签任何模式下都不被 VOD 控件替换。
