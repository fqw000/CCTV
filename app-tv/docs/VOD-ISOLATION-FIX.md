# 点播/直播隔离 + 一键总开关 + 指南卡顿修复

> 分支 `vod-preview`（不影响直播主线 `main`）。本批针对用户反馈：
> 「点播引入对直播改了什么 / 电视指南卡顿 / 点播测试功能一键开关彻底关闭 /
> 指南是直播专属不应被点播触发 / 点播 UI 缺乏美感」逐项落实。

## 一、点播引入对直播的改动清单（git diff 实证）

对 `main` 的工作区 diff 显示，点播代码本身（`Vod*.java` 新文件）对直播模块
**零直接引用**（唯一命中是 `VodJs.java` 的注释）。对既有直播文件的改动全部集中在：

| 文件 | 改动 | 性质 |
|---|---|---|
| `MainActivity.java` | +405 行：screen 常量 S_VOD/SRC/LIST、4 个 Screen 字段、启动 init、buildUi 挂载、screenView/showScreen 分支、导航/播放方法、按键分发点播守卫、自检入口 | 生命周期 + 按键（本批重点收口） |
| `HomeScreen.java` | 5→6 按钮，新增「点播」入口 | 入口（本批改为按开关动态） |
| `SettingsScreen.java` | 新增「点播」分组 + A_VOD_SRC 入口 | 入口（本批加总开关） |
| `Icons.java` | 新增 `MOVIE=39` 胶片图标 | 纯新增 |
| `Http.java` | `get()` 重构为 `request(method,...)`，GET 字节输出完全不变 | 兼容改造，直播 GET 路径无行为变化 |

直播软解内核 `SoftPlayer.java` 的 git diff 为空；IJK 引用仅剩直播一处；
点播播放始终为系统 VideoView（VideoView 的 HLS 能力限制另行记录，待 Media3 解决）。

## 二、指南卡顿根因（真机 ANR 实证）

日志实证：`ANR in com.cctv.live`（`Input dispatching timed out`）+ `Choreographer:
Skipped 327 / 311 / 302 frames`，且有点播 mp4 在后台解码。根因两条：

1. **启动期全量初始化**：`onCreate` 无条件 `VodRepo.init` + `VodImageRepo.init` +
   `VodJs.init`（QuickJS native so 后台加载）；`buildUi` 无条件 new + `addView`
   4 个全屏 Screen + 独立 VideoView + HUD。直播首屏与指南与主线程的这些负担竞争。
2. **按键分发穿透**：旧 `dispatchKeyEvent` 仅对数字键/返回键做了点播守卫，
   方向键/确定键/菜单键在点播态仍落入直播 `handlePlayerKey`，其中
   `KEYCODE_MENU → openGuideSheet()` 会呼出直播电视指南——即「指南被点播触发」。

## 三、本批修复

### 1. 点播一键总开关（默认关闭）
- `Prefs.vodEnabled()`：key `vod_enabled`，**默认 false**。点播是测试功能，默认彻底关闭。
- 设置 →「点播（测试功能）」→「点播功能」TOGGLE。切换后 `recreate()` 重建 Activity 生效。
- 开关关闭时：
  - 三套点播存储/引擎（VodRepo/VodImageRepo/VodJs）一律**不初始化**；
  - 4 个 Screen + VideoView + HUD **不创建、不 addView**，直播对象图里不存在点播 View；
  - 首页回到纯直播 5 按钮，无点播入口；设置里「点播源管理」入口隐藏；
  - 所有点播导航/播放方法由 `vodOn()` 守卫，直接返回；
  - 全部点播自检入口（`--es vodselftest/qjsselftest/vodpvselftest/vodnettest/vodplaytest/vodopen`）忽略。

### 2. 按键隔离（指南直播专属）
`dispatchKeyEvent` 在点播域（播放中 / S_VOD / S_VOD_SRC / S_VOD_LIST）统一闭环：
- 数字键（直播换台）吞掉；
- 弹层（线路/源管理菜单）优先消费；
- 播放中交给点播 HUD（快进/暂停/退出）；
- 浏览/详情/列表交给当前点播 Screen。
**绝不落入直播 `handlePlayerKey`**，因此 MENU 键不再呼出直播指南，方向键不再换台。

### 3. UI 与交互
- 上一批 P5 已完成发现页/详情页/侧边线路栏的排版重做（见 VOD-P5-FIX.md）。
- 本批核对焦点语言：点播页焦点为白底反色块，与 UHF 基准设置页（`pRowF`/`tRowF`）
  **完全一致**，保持设计语言统一，不做孤立改色。
- 用户若不接受当前点播 UI，可用总开关**彻底关闭**，首页不留任何点播痕迹。

## 四、验证状态（真机 MiTV4A / Android 6.0.1，全部通过）
- 编译通过，签名 APK 4.6MB；直播软解内核零改动。

| 验证项 | 方法 | 结果 |
|---|---|---|
| 关闭态零初始化 | 冷启动后 grep `VodJs engine ready` / `VodRepo.init` / 点播起播日志 | **空**——三套点播组件未初始化 ✓ |
| 关闭态无卡顿 | 冷启动后 grep ANR / `Skipped N frames` | **空**——零 ANR、零掉帧 ✓ |
| 关闭态首页 | 截图确认底部按钮 | **5 按钮**，无「点播」入口 ✓ |
| 关闭态设置页 | 进入「点播（测试功能）」分组 | 仅「点播功能」一行（灰色关），「点播源管理」隐藏 ✓ |
| 电视指南 | 首页进指南截图 | UHF 面板完好：频道列/时间轴/节目格/橙色时间线/焦点框正常，**零 ANR、零掉帧** ✓ |
| 开关→开启 | 设置切换 + 重启 | 重启后 `VodJs engine ready` 出现；首页恢复 **6 按钮**（含点播）✓ |
| 按键隔离 | 点播发现页按 MENU(82) | 画面字节级无变化，**未呼出直播指南、未弹直播控制** ✓ |
| 开启态点播 UI | `--es vodopen 1` 直达截图 | 发现页面板/海报墙/收藏空态/工具按钮布局正常 ✓ |

> 说明：指南截图显示「数据暂不可用」，是 EPG 源未拉到节目单的既有数据状态，
> 与本次 UI/卡顿无关。设备启动默认进入直播播放态，导航需先按返回退出播放到首页。

## 五、架构边界（重申）
- provider/取流在客户端；server 仅静态分发 + 收日志。
- 官方频道走本地代理 `/live.ts`；第三方列表走 VideoView 直连；
  IJK 仅直播专用，点播固定系统 VideoView（能力限制待 Media3）。
