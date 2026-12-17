# VOD-P5：线路侧边栏 / 排版 / 入口 / 返回 / 播放限制实证

分支：`vod-preview`。本轮按用户反馈修 5 项，**直播主线与软解内核零改动**。

## 1. 线路选择改为侧边栏（参考 nuvio）

- `VodDetailScreen.java`：线路选择从居中的 `ListSheet` 半屏弹层改为**页面内右侧抽屉**。
  - 左侧保留影片 backdrop / 标题 / 元信息 / 按钮行，右侧抽屉占面板宽 44%。
  - 抽屉顶部「播放线路」+ 来源过滤 chips（全部 / 各 addon host / provider id，◀▶ 切换）。
  - 线路列表 ▲▼ 选择、确定起播、返回收起；每条显示清晰度名 + 来源 host + 可用性状态。
  - 焦点区新增 `zone=2`（线路抽屉），`drawerOpen` 独立管理，返回只收抽屉不离开详情页。
- 真机验证：右侧栏正常显示「播放线路 / 全部·jpyy·jpyy.wangqifei... / 活跃线路 6 条 / 蓝光720p·可用 ...」，左侧影片信息保留。

## 2. UI 排版（用户："一团糟"）

- `VodBrowseScreen.java`：
  - 行标题去掉重复的 sourceName（catalog 名已带来源前缀，如「jpyy - 电影」），避免「jpyy - 综艺 · jpyy 金牌影视」这种冗余长串。
  - 空收藏行压到 46dp（`FAV_EMPTY_H`），不再用标准 96dp 行高挤掉海报行；默认落收藏，无收藏时直接显示 jpyy 目录。
  - 卡片 74×68 → 80×72dp，名称字号 8.5→9f，底部遮罩加高到 24dp。
  - 底部提示移到面板内底边（`bot - 2dp`），不再落在面板外被截断。
- `VodDetailScreen.java`：
  - 面板内元信息按固定顺序紧凑排列，简介限制 1–2 行；按钮行高 24dp。
  - 季筛选 chips 带横向滚动（`seasonScroll`），不再横向溢出面板。
  - 分集网格 8 列 ×38dp 行高，限制在面板右边界内，不再溢出到屏幕外。
  - 底部提示在面板内，按钮文字不再与「分集」重叠。
- 真机验证（截图 k2/k3/k4）：面板浮层、目录 3 行可见、详情标题/简介/按钮/季/分集均不重叠不溢出。

## 3. 设置页点播源位置

- `SettingsScreen.java`：把「点播源管理」从「播放」分组移到独立的「点播」分组（`Icons.MOVIE`），
  与直播「播放」分组解耦，副标题改为「Stremio 插件 / Provider 仓库 · 启用 / 停用 / 增删」。
- 真机验证：设置左栏出现「点播」分组，进入后为源管理页。

## 4. 原路返回原则

- `MainActivity.java`：新增 `vodSrcFrom`，`showVodSources()` 记录进入前页面；
  `backFromVodSources()` 从哪进回哪——
  - 从发现页进 → 回发现页并 `reload()` 目录；
  - 从设置页进 → 回设置页（`showScreen(vodSrcFrom)` + `settings.requestFocus()`），不再写死回点播。
- 与搜索/字幕页的 `vodListFromDetail` 来源标志同理，形成统一的「原路层级返回」。

## 5. 播放限制实证（关键结论：VideoView 能力问题，留待 Media3）

用户明确：IJK 为直播专用，第三方列表走 VideoView，**不改直播设定**；VideoView 限制先记录，后续引入 Media3 解决。

真机 `vodnettest` 实证（host+path，不含签名值）：

| 来源 | endpoint | 结果 |
|---|---|---|
| jpyy addon | ppvod01.kqgfbs.com/.../index.m3u8 | HTTP 403 `the source ip is forbidden`（TencentEdgeOne CDN 按源 IP 拒绝） |
| provider(trybox) | hls.shegu.net/7715222.m3u8 | HTTP 200，返回 `#EXTM3U` master playlist，子清单 245KB 可下 |
| provider(jpyy) | ppvod011.blbtgg.com/.../index.m3u8 | HTTP 200，`#EXTM3U` 有效 |

`vodplaytest` 实证：
- 系统 VideoView 播 `hls.shegu.net`（网络完全可达）→ `what=100`（4K HDR master + 多音轨）；
- 系统 VideoView 播 `ppvod011.blbtgg.com` → `what=100` / `-10102`。
- 曾经临时用项目内 IJK 内核验证同一 shegu 线路 → **起播成功 duration=8552544**，证明线路本身有效、纯粹是 VideoView 的 HLS 能力不足。
  **该 IJK 点播封装已按用户要求删除**，直播 `SoftPlayer.java` git diff 为空、IJK 引用仅剩 `SoftPlayer.java`，Media3 引入前点播维持 VideoView。

结论：
- jpyy addon 的 403 是 addon/CDN 服务端按源 IP 拒绝，客户端无法绕过（改出口 IP 才可），非 UI 缺陷。
- provider 线路网络可达、m3u8 有效，但系统 VideoView 不支持其现代 HLS（fMP4 / 多音轨 / 4K HDR master），报 `what=100`。
- 后续引入 Media3/ExoPlayer 可解决；本阶段不引入、不复用直播 IJK。

## 6. 线路可用性探测（配套）

- `Vod.java`：Stream 新增 `reachable`（0 未测 / 1 可用 / 2 失效）。
- `VodService.java`：新增 `probeStream()`（Range 只读前 2KB，只验 m3u8 头，不深挖分片避免浪费电视流量）、
  `probeAndSort()`（6 并发探测，可用线路排前）。
- `VodDetailScreen.java`：线路加载后后台探测，抽屉显示「可用 / 失效 / 检测中」，焦点自动落第一条可用线路；
  「播放」直接起播第一条可用线路，用户手选到失效线路时自动跳到本来源第一条可用。
- 诊断入口：`--es vodnettest 1`（线路连通性）、`--es vodplaytest 1`（VideoView 起播，供 Media3 后对比）、保留 `--es vodpvselftest 1`。

## 7. 改动文件

- `VodDetailScreen.java`（侧边抽屉 + 排版 + 探测集成）
- `VodBrowseScreen.java`（排版）
- `MainActivity.java`（原路返回 + 诊断入口 + 友好提示；播放器保持 VideoView）
- `SettingsScreen.java`（点播分组）
- `Vod.java` / `VodService.java`（reachable + 探测 + 线路实时取票不缓存）
- `VodIjkPlayer.java` 曾临时新增验证、已删除；`SoftPlayer.java` 零改动

## 8. 构建 / 状态

- `build.sh` 全绿，v1/v2/v3 签名通过，APK 4.6MB，已安装 MiTV4A。
- 按项目约定：阶段 3a+3b+4+审核修复+本轮 P5 一并等待确认后批量提交 `vod-preview`。
