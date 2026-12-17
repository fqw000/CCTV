# 点播（movie / series）体系设计

> 分支 `vod-preview`（从 main 切出，不影响直播主线）。阶段 1 数据层已落地并验证。

## 一、总体架构决策

直播与点播**数据模型与页面层完全分离，只在播放层汇合**：

- 直播：IPTV m3u/m3u8 播放列表 → `PlaylistRepo` → `Channels`，内容形态单一（一条 URL + 台名 + EPG）。
- 点播：元数据树（目录 → 影片 → 分集 → 多线路）→ `VodRepo/VodService/VodApi` → 待建 UI。
- 汇合点：统一 `PlaybackRequest { url, headers, title, subTitle, positionMs, onProgress, onEnded, kind }`，
  直播与点播各自构造，共用底层 `VideoView / SoftPlayer`。点播首期固定系统 VideoView，
  链路跑通后再评估 Media3（不引入 AAR，保持既有构建链）。

## 二、内容源策略（用户 2026-12-17 确认）

1. **Stremio 生态现成 addon**：标准四段 JSON（manifest / catalog / meta / stream），
   服务端只做静态分发，取流在客户端 —— 与既有架构红线一致。
2. **nuvio provider**：本地 JS 服务，解决部分 streamURL 的 IP 校验（用本地 IP 取内容）。
   关键事实：`nuvioProvider` 不是 HTTP JSON API，而是脚本仓库 —— `server.js` 静态分发
   `manifest.json` + `providers/*.js`，真正的 `getStreams(mediaId, ...)` 由客户端 JS 引擎执行
   （NuvioTV 用 QuickJS AAR）。cctv-apk 为手写 javac→d8→zip、零 Gradle/零 AndroidX，
   引入 JS 引擎需改造构建链（与"不引入 Media3 AAR"同类决策）。**该方案待播放合流阶段前拍板。**
3. **meta 信息**：addon 返回为主 + 内置接口补充（内置补字段的钩子预留，阶段 1 未接）。

## 三、数据模型（Vod.java）

- `Vod.Item`：id/type(movie|series)/name/poster/backdrop/releaseInfo/runtime/rating/description/genres/videos
- `Vod.Video`：分集（season/episode/id/title/released/thumbnail/overview），season=0 为特辑
- `Vod.Stream`：url/ytId/externalUrl/name/description/headers/providerId/notWebReady
  - `providerId` 非空 = 该线路需经本地 provider 解析（nuvio 钩子，阶段 1 只标记不执行）
- `Vod.Progress`：itemId + videoId → positionMs/durationMs/watched（继续观看）
- `Vod.Source` / `Vod.Catalog`：addon 源配置与目录入口

## 四、Stremio 协议兼容要点（真实数据实证）

- Cinemeta manifest id 为 `com.linvo.cinemeta`（非旧值），catalog 走 307 重定向（Http.get 已支持）。
- series.videos 真实字段是 `number` / `firstAired`，协议名为 `episode` / `released` → 双读兼容。
- `season=0` 为特辑（占 ~43%），UI 需单列。
- Cinemeta 只提供 metadata，**不提供 stream**（返回 HTML 错误页）→ parseStreams 容错为 0 条。
- stream 请求头：`behaviorHints.proxyHeaders.request` → `"K: V|K2: V2"` 串，交播放器。

## 五、缓存分层（VodRepo.Kind）

| 资源 | TTL | 理由 |
|---|---|---|
| manifest | 24h | addon 能力极少变 |
| catalog | 6h | 目录更新不频繁 |
| meta | 12h | 详情/分集较稳定 |
| stream | 10min | 线路易失效，短缓存 |

两级：内存 LRU（120 条，无 TTL 命中即用）+ 磁盘 `cache/vod/*.json`（重启可复用）。
源配置与进度存 `SharedPreferences("cctv_vod")`，与直播 `cctv_sources` 隔离。

## 六、UI 规划（后续阶段，Canvas 自绘复用现有组件）

- 首页枢纽新增「点播」图标 → `S_VOD`
- 发现页：横向海报墙 + 行切换（复用 `Screen` 焦点框架 / `Ui` / `LogoRepo` 图片缓存）
- 详情页：背景 + 简介 + [播放/选线路/收藏]，series 显示季度 + 分集网格
- 选线路：半屏浮层复用 `ListSheet`（多 addon 线路 + 清晰度标注）
- 播放器：统一 PlaybackRequest + 进度记忆 + 继续观看/下一集

## 七、阶段状态

- **阶段 1（数据贯通）· 已完成**：Vod.java / VodApi.java / VodService.java / VodRepo.java，
  MainActivity 挂载 VodRepo.init + `--es vodselftest 1` 自检入口。
  本机用真实 Cinemeta 响应验证四段解析（详见 VOD-P1-FIX.md）。
- **阶段 2（浏览与详情）· 已完成**：VodBrowseScreen / VodDetailScreen / VodPlayerHud / VodImageRepo，
  独立 VideoView 播放与进度记忆（详见 VOD-P2-FIX.md）。
- **阶段 3a（QuickJS 引擎）· 已完成**：无 Gradle/AAR 改造前提下接入 quickjs-kt；真机自检通过（详见 VOD-P3a-FIX.md）。
- **阶段 3b（addon + provider 合流）· 已完成**：jpyy addon + PV provider 真实取流，
  详情页线路合流；真机 provider 分别返回 3 / 9 条，合流去重后 6 条（详见 VOD-P3b-FIX.md）。
- **阶段 4（已完成）**：Netflix 式多行 catalog 布局（浮层面板非全屏）、多 addon/provider 并行启用、
  源管理页 / 搜索页 / 字幕页 / 收藏持久化，覆盖 catalog/meta/search/subtitle/stream 五条链路
  （详见 VOD-P4-FIX.md）。
- **阶段 5（待做）**：线路测速与失效过滤、Media3 评估（仅在线路跑稳后）。
  已知限制：jpyy stream URL 绑定来源 IP，跨网络出口会 401/403；系统 VideoView 不支持外挂字幕渲染。
