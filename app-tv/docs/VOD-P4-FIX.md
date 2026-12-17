# 点播阶段 4：Netflix 式布局 + 多源并行 + 全链路（catalog/meta/search/subtitle/stream）

> 分支：`vod-preview`（直播主线零影响）
> 日期：2026-12-17
> 目标：按用户要求重构点播 UI 与数据模型——
> 1. 页面布局参考 NUVIO / Netflix，**按 catalog 分行**；
> 2. 页面尺寸与直播 guide/settings 一致（**浮层面板，非全屏**）；
> 3. 点播可**同时启用多个 addon 与 provider**（直播是单选生效，点播不是）；
> 4. 覆盖 Stremio 的 catalog / meta / search / subtitle / stream 全部资源链路。

---

## 一、页面与布局

### 1.1 统一浮层面板（非全屏）

三个点播页面（发现 / 详情 / 源管理）与结果页全部改为直播同构：

- 全屏直播画面作背景 + `0xB3000000` 遮罩；
- `Ui.panelX(W)` / `Ui.panelW(W)` 水平居中（上限 820dp）；
- 顶部 `0.30 × H`，底部 `H - 20dp`；
- 圆角 16dp + 1px 描边，与 guide/settings 完全同一套尺寸语言。

### 1.2 发现页：按 catalog 分行的 Netflix 式轨道

`VodBrowseScreen` 重写（不再是"标签行 + 单行卡片"）：

- **每行 = 一个 catalog**，行标题 `目录名 · 来源 addon 名`；
- 行内是横向海报卡片轨道（左右切卡片、上下切目录行）；
- 首屏预加载 3 行，其余行选中时懒加载（异步 + 缓存，单源失败不影响其它）；
- 「我的收藏」作为本地虚拟目录置顶；有收藏时落收藏页，无收藏落第一个真实目录；
- 行高压缩到 88dp，960×540dp 电视屏一屏可见 3 行；
- 右上角两个胶囊：「搜索」「源管理」，从第一行按 ▲ 进入、左右切换。

真机截图：`面板浮层 + 我的收藏 + jpyy-电影(48) + jpyy-电视剧(48)`，海报正常加载、焦点橙色描边。

---

## 二、多源并行（核心差异）

直播是"一个生效列表 / 一个 EPG 源"的单选语义；**点播改为多源同时启用**。

### 2.1 数据模型

- `Vod.Source.enabled` 决定参与聚合，不再有"生效源"索引概念；
- 源管理页选项由「设为生效源」改为「停用该源（可多源同时启用）」；
- 内置源可停用、可编辑（编辑后转自定义），不可删除。

### 2.2 五条资源链路全部聚合

`VodService` 新增：

| 链路 | 方法 | 行为 |
|---|---|---|
| catalog | `allCatalogs()` | 遍历所有启用 addon 的 manifest，逐目录带 `sourceUrl/sourceName`，按 type+id+source 去重 |
| catalog 内容 | `catalogItems(c)` | 用 catalog 自带来源 base 取 metas |
| meta | `mergedMeta(seed)` | 条目自带源为主，其它启用 addon 异步补 poster/backdrop/简介/videos |
| search | `searchAll(q)` | 跨全部启用 addon 的 movie/series 搜索，按 type+id 去重 |
| subtitle | `subtitlesAll(type,id)` | 跨全部启用 addon 的 `/subtitles`，按 url 去重 |
| stream | `mergedStreams(item,v)` | 所有启用 addon 的 stream + 所有启用 provider 的本地 JS 取流，URL 去重 |

### 2.3 源管理页 `VodSourceScreen`（新增）

- 左栏三分组：Stremio 插件 / Provider 仓库 / 数据与缓存；
- 右栏源列表：名称、URL、状态（内置/启用中/已停用），底部「添加」；
- 操作菜单：停用启用 / 编辑 / 删除 / 连通性测试（manifest 目录数或 scrapers 数）；
- 数据页：清除点播缓存、清除观看进度；
- 入口：发现页右上角「源管理」+ 设置页「播放 → 点播源管理」。

---

## 三、新增页面

- `VodListScreen`（新增）：搜索结果与字幕轨道共用的浮层结果页。
  - 搜索：输入关键词 → `searchAll` → 海报网格 → 进详情；
  - 字幕：`/subtitles` 轨道列表 → 选择记录到 Diag + toast 提示。
- `VodDetailScreen`：按钮行扩为 4 个（播放 / 选线路 / **字幕** / 收藏）；
  收藏从占位 toast 改为真实持久化（`VodRepo.toggleFavorite`，cctv_vod 独立存储）。

---

## 四、真机验证（MiTV4A / Android 6 / 960×540dp）

| 项目 | 结果 |
|---|---|
| 发现页浮层面板（非全屏） | ✓ 顶部/底部留黑，居中面板 |
| 多行 catalog | ✓ 我的收藏 / jpyy-电影 48 条 / jpyy-电视剧 48 条，海报加载正常 |
| 右上角 搜索 / 源管理 胶囊 | ✓ 焦点切换正常 |
| 源管理页 | ✓ 左栏三分组、右栏两个内置源（内置标记）、添加按钮 |
| 操作菜单多源语义 | ✓ 「停用该源（可多源同时启用）」，无单选生效项 |
| 详情页浮层 + 4 按钮 | ✓ 浮层面板，播放/选线路/字幕/收藏 |
| 字幕链路 | ✓ 页面正常；两个 addon 未提供字幕 → 空态提示（HTTP 错误属预期） |
| 线路选择 | ✓ 3 条 jpyy 线路（蓝光/高清/标清 + 来源 host） |
| 起播 | ✗ VideoView `error(-10102, 0)`，已回详情页并提示换线路（见第五节） |
| 构建 | ✓ javac/d8/签名全绿，APK 4.6MB，v1/v2/v3 |

---

## 五、已知限制

1. **jpyy 线路与来源 IP 绑定**：stream URL 含 `whip=<addon 服务端看到的请求 IP>` 签名参数。
   addon 在电视端取票得到的 URL 与电视实际出口 IP 一致时可播；若经过不同出口（代理 / IPv4/IPv6 切换）
   会返回 401/403，系统 VideoView 报 -10102。这是 addon 的服务端特性，不是 UI 缺陷。
2. 系统 VideoView 不支持外挂字幕渲染：字幕页仅做展示与选择记录，不叠加到画面。
3. `mergedMeta` 会对其余启用 addon 逐个请求 meta，源多时详情页准备时间变长（异步、不阻塞 UI）。
4. 源管理页连通性测试只做 manifest / scrapers 轻量探测，不验证每条 stream 可播。
5. 未提交推送：按项目约定等待用户确认后批量提交 `vod-preview` 分支。

---

## 六、改动清单

### 新增
- `VodSourceScreen.java`、`VodListScreen.java`、`docs/VOD-P4-FIX.md`

### 重写
- `VodBrowseScreen.java`（标签单轨 → 多行 catalog 轨道 + 浮层面板）

### 修改
- `Vod.java`：Catalog 增加 sourceUrl/sourceName；新增 Subtitle 模型
- `VodApi.java`：subtitlesUrl / parseSubtitles
- `VodService.java`：allCatalogs / catalogItems / searchAll / mergedMeta / subtitlesAll；mergedStreams 改多 addon 聚合
- `VodRepo.java`：收藏持久化、源编辑/新增、currentSource 停用回退
- `VodDetailScreen.java`：浮层面板、字幕按钮、meta 补齐、收藏持久化
- `MainActivity.java`：S_VOD_SRC / S_VOD_LIST 页面栈、搜索/字幕入口、起播错误友好提示
- `SettingsScreen.java`：播放分组新增「点播源管理」入口
