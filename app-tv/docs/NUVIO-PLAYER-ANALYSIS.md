# NuvioTV 播放页完整分析（逐行读源码，非推测）

> 源码：`/tmp/nuvio-src`（NuvioMedia/NuvioTV，dev 分支，Kotlin + Compose + Media3）
> 核心文件：`PlayerScreen.kt`(4894行)、`PlayerUiState.kt`(519行)、
> `PlayerRuntimeControllerPlaybackEvents.kt`(2563行)、`PauseOverlay.kt`(410行)、`PlayerScrubRates.kt`(40行)
> 分析日期：2026-12-19

---

## 一、NuvioTV 的三态 UI 模型（这是关键，我之前搞混了）

NuvioTV 不是"控件显示/隐藏"两态，而是**三个独立状态**：

| 状态字段 | 含义 | 触发 |
|---|---|---|
| `showControls` | 完整控件层（标题+进度条+按钮行） | 上下键/确定键/触摸 |
| `showSeekOverlay` | 仅进度条+时间的快进覆盖层 | 左右键快进时 |
| `showPauseOverlay` | 暂停信息页（影片信息+演员） | 暂停 |

三者互斥优先级（PlayerScreen.kt:1096-1113）：
- `seekOverlayVisible = showSeekOverlay && !showControls && !showPauseOverlay && !isLive`
- `playerControlsVisible = showControls && !showPauseOverlay && !showStreamInfoOverlay && ...`
- 暂停页单独一层，出现时控件层和 seek 层都隐藏

**我之前的问题**：把 seek 和控件层混成一个 `overlay.show()`，导致"快进后控件层显示但焦点状态不清"，遥控逻辑混乱。

---

## 二、遥控交互完整规则（PlayerScreen.kt:754-1010，逐键）

### 前置：`panelOrDialogOpen` 时所有键交给面板（含各类弹窗、剧集页、错误态）

### ACTION_UP（松手）
- 左右键 + `!showControls` → `OnCommitPreviewSeek`（提交真实 seek）
- 其余不处理

### ACTION_DOWN（按下）
按 `showPauseOverlay`（暂停页）优先：
- 确定/ENTER/媒体播放键 → 一键恢复播放
- 媒体暂停/停止键 → 空操作
- 其他键 → 先 dismiss 暂停页，再正常处理

正常态：
| 键 | `!showControls`（控件隐藏） | `showControls`（控件显示） |
|---|---|---|
| 确定/ENTER | `OnPlayPause` | 交给焦点按钮（return false） |
| 左/右 | `OnPreviewSeekBy(delta)` 分级 | 交给焦点系统导航（return false） |
| 上 | `OnToggleControls` 呼出控件 | 焦点移到进度条 |
| 下 | `OnToggleControls` 呼出控件 | 交给焦点系统导航 |
| MEDIA_PLAY_PAUSE | `OnPlayPause` | 同 |
| MEDIA_PLAY / PAUSE | 直接设播放/暂停 | 同 |
| MEDIA_NEXT/PREV、CHANNEL_UP/DOWN | 切章节（有章节时） | 同 |
| MEDIA_FAST_FORWARD / REWIND | `OnSeekBy` 分级 | 同 |
| INFO | 显示/隐藏流信息页 | 同 |

**核心结论**：
1. 控件隐藏时左右键 = 快进（且是 preview）
2. 控件显示时左右键 = 焦点导航（不快进），确定键 = 执行焦点按钮
3. 快进是**松手才真正 seek**（ACTION_UP 的 OnCommitPreviewSeek）

---

## 三、快进机制（PlayerRuntimeControllerPlaybackEvents.kt:1764-1815）

`OnPreviewSeekBy(delta)`：
```
if (isLive) return                       // 直播不可快进
base = pendingPreviewSeekPosition ?: 当前真实位置
target = clamp(base + delta, 0, duration)
pendingPreviewSeekPosition = target
updatePlaybackTimeline(currentPosition = target)   // ★只改 UI 时间线，不碰播放器
显示 seekOverlay
```

`OnCommitPreviewSeek`（松手）：
```
requested = pendingPreviewSeekPosition
seekPlaybackTo(target, CLOSEST_SYNC)    // ★只在松手时做一次真实 Seek
pendingPreviewSeekPosition = null
恢复进度同步
```

步进分级（`PlayerScrubRates.kt`）：
- 短按 10s / repeat≥3 → 20s / ≥8 → 30s / ≥15 → 60s
- 注意：`deltaMsForKeyRepeat` 每次都基于 `pendingPreviewSeekPosition` 累加

**核心结论**：NuvioTV 从不在 long-press 期间反复 seek 播放器——那样对 HLS 会卡顿/失效。只在松手时 seek 一次。这正是我们的 LibVLC 第三方 HLS 需要的。

---

## 四、三态的定时器（PlayerRuntimeControllerTrackSelection.kt:26-38 + PlaybackEvents:1518）

- `showControlsTemporarily()`：showControls=true、showSeekOverlay=false，3秒后自动隐藏（scheduleHideControls）
- `showSeekOverlayTemporarily()`：showSeekOverlay=true，1.5秒后自动消失
- `hideControls()`：三态全关

---

## 五、控件行布局（PlayerScreen.kt:2904-3420，对照截图 nt/nt5）

底部 Column，左对齐，padding=xxl：
1. **标题**（headlineMedium 白色）— 对应截图"什么意思夫妇"
2. **剧集信息**（S1·E1 • 标题，titleMedium）— 系列才有
3. **badges**（来源标签）
4. **年份**（bodyMedium，68% 白）— 对应截图"2026"
5. **进度条**（绿色填充，可显示章节标题）
6. **按钮行**（Row，SpaceBetween，但整体内容左聚）：
   - 左组：播放/暂停（大圆形白底按钮）、下一集、字幕(CC)、音轨、章节、来源、剧集
   - 右组：倍速、比例、切换内核、外部播放、流信息、更多
   - 时间 `4:50 / 1:46:45` 在按钮行**最右**
7. 右上角：`PlayerClockOverlay` = 当前时钟 + 结束时间（"下午9:43 / 结束于 下午11:25"）

**焦点态**：焦点按钮变大（大圆形白底），非焦点是线条图标。

---

## 六、暂停信息页（PauseOverlay.kt，对照截图 nt2）

不是中央暂停图标，是整页影片信息：
- 右上角大时钟（34sp）
- "您正在观看"（TextTertiary）
- 影片标题（headlineLarge 白色，有 logo 则显示 logo 图）
- 年份 + 剧集号
- 剧集标题
- 简介（description）
- "演员" + 演员横向 chips 行（可焦点选中查看详情）
- 底部对齐（Arrangement.Bottom）
- 确定/播放键一键恢复

---

## 七、媒体信息页（对照截图 nt4）

`StreamInfoOverlay`：来源(name+logo)、播放引擎、文件名、视频(编解码器/分辨率)、音频(编解码器/声道/采样率/语言)、字幕(名称/来源)。对应 `StreamInfoData` 数据类(PlayerUiState.kt:480-509)。INFO 键触发。

---

## 八、结合我们 APK 的实现建议（UHF 设计语言 + 工程约束）

### 我们的约束
- Java 手写 Canvas（PlayerOverlay），无 Compose
- 三内核（系统 LibVLC / IJK / Media3），当前第三方默认 LibVLC
- 无影片元数据（无演员、简介、logo），只有频道名+分组
- API23、小而美、低占用

### 建议实现（对齐 NuvioTV 但适配我们）

**1. 三态分离**（解决混乱的核心）
- `overlay` 增加 `seekOverlay` 独立状态，与 `controlsVisible` 互斥
- 左右键（控件隐藏）→ 只显示进度条+时间（seek 覆盖层），preview 累加
- 松手 → 一次真实 seek，seek 覆盖层 1.5s 后消失
- 上下键 → 呼出完整控件层（焦点在播放键），此时左右键移焦点
- 暂停 → 独立信息页

**2. 快进 = preview→commit**（必须）
- 我们在 LibVLC 第三方 HLS 上反复 seek 会失效，NuvioTV 的"松手一次 seek"正合适
- 分级步进：10/20/30/60s 累加到 preview 位置

**3. 控件行布局**（对齐截图）
- 左对齐紧凑排列（不是 SpaceBetween 铺满）
- 播放键大圆形白底，其余图标
- 时间移到右下角
- 标题+年份在进度条上方
- 右上角时钟+结束时间
- 保持 UHF 橙色焦点约定

**4. 暂停信息页**（适配）
- 我们没有演员/简介数据 → 显示：频道名(大)+ 分组/年份 + 播放状态 + 大时钟
- 确定键恢复

**5. 媒体信息页**（INFO 键）
- 显示：频道名、内核、分辨率、URL、时长（我们有这些数据）

### 待你确认的决策
1. 暂停信息页：我们没有演员/简介，用"频道名+分组+内核+时钟"代替，是否接受？
2. 上游直播频道（LIVE）：按 NuvioTV 规则左右键不可快进，保持换台，是否接受？
3. 控件行右组（倍速/内核/比例等）：我们现有 8 项，是否保持不增？
