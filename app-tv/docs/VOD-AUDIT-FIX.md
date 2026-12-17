# 点播 UI 与影视功能审核 + 真机测试（vod-preview 分支）

日期：2026-12-17　设备：MiTV4A / Android 6.0.1 / API23 / 960×540dp(density 320)

## 一、审核范围

静态审核全部 Vod* 源码 + MainActivity 交互 + SettingsScreen 入口 + 直播 Combo 桥接（Http/VodFetch/VodJs），
随后在 MiTV4A 真机按「发现页 → 搜索 → 源管理 → 详情 → 字幕 → 选集线路 → 设置页入口」逐项走查。

## 二、发现并修复的问题（7 项，全部真机回归通过）

### 1. 发现页工具胶囊左右方向反了
- 现象：右上角「搜索」在左、「源管理」在右，但按左键从搜索跳到源管理、按右键反而回搜索。
- 原因：`VodBrowseScreen.handleKey` 里 toolSel 0/1 的左右分支写反。
- 修复：左键 `toolSel 1→0`、右键 `toolSel 0→1`。
- 回归：从源管理按左键正确高亮搜索。

### 2. 源管理启停 toast 文案反了
- 现象：点「停用该源」却提示「已启用」，点「启用」却提示「已停用」。
- 原因：`s` 与 `l.get(idx)` 为同一对象，赋值 `enabled=!s.enabled` 后再用 `s.enabled` 判断文案，取到的是目标态而非动作前态。
- 修复：先记 `willEnable = !s.enabled`，再用 willEnable 决定文案。
- 回归：停用提示「已停用 · 不再参与聚合」，启用提示「已启用 · 参与目录与线路聚合」，状态标记同步。

### 3. 搜索页返回错回详情页
- 现象：从发现页进搜索，按返回跳到影片详情页（而非回发现页）。
- 原因：搜索页与字幕页共用 `S_VOD_LIST`，返回分支统一调 `backFromVodSubtitles()`（强制回详情）。
- 修复：MainActivity 加 `vodListFromDetail` 来源标志；搜索返回 `vodPlayingDetail=false; showScreen(S_VOD)`，字幕返回仍回详情。
- 回归：搜索页返回发现页、字幕页返回详情页，两条链路都正确。

### 4. 源管理页每次进入不回第一个分组
- 现象：上次停在「数据与缓存」，下次进入仍停在该组。
- 原因：`VodSourceScreen.onEnter()` 重置了 left/sel/scroll，漏了 group。
- 修复：`onEnter()` 增加 `group = 0`。
- 回归：从发现页/设置页两次进入都默认落「Stremio 插件」。

### 5. 剧集详情页分集永远为 0（最重要影视功能缺陷）
- 现象：jpyy 电视剧详情页显示「剧集0集」，无分集网格、无简介、无背景。
- 根因：catalog preview 不带 videos；`mergedMeta()` 只从「其它」addon 补 meta，跳过 item 自带源，而 Cinemeta 无 jpyy 自定义 id（如 `jp148846:1:1`）的条目 → 分集永远补不上。
- 修复：`mergedMeta()` 先用 item 自带 addonUrl 取 `/meta` 补 videos/简介/背景/评分/年份/类型，再用其它启用源补空缺。
- 实证：jpyy `/meta/series/jp148846:1:1.json` 返回 4 集（season=1, episode=1..4）。
- 回归：详情页显示「剧集4集」+ 简介 + 背景 + 季筛选（全部/第1季）+ S01E01~E04 网格；选集后弹出 3 条 jpyy 线路。

### 6. 起播错误提示不友好（P4 已做，本轮复核）
- jpyy stream URL 带 `whip=<addon 服务端看到的请求 IP>` 签名，电视端出口 IP 与取票 IP 不一致会 401/403 → VideoView error(-10102)。
- 提示已为「该线路无法播放（可能已过期或绑定来源 IP）· 试试其它线路」，属 addon 服务端特性，非 UI 缺陷。

### 7. 输入弹窗「未弹出」疑点（排查后非缺陷）
- 自动化测试中偶发按键无响应，logcat 有 `Dropped event because it is stale`，为 MiTV4A 系统 InputDispatcher 丢弃过快的 adb 注入，非代码问题；放慢按键间隔后搜索弹窗、输入、焦点切换全部正常。

## 三、真机测试结果（修复后）

| 项目 | 结果 |
|---|---|
| 发现页浮层面板 + 多行 catalog（jpyy 电影 48 / 电视剧 48，海报加载） | ✓ |
| 工具胶囊左右方向 | ✓ 已修复 |
| 搜索：输入弹窗/软键盘/关键词 fanren → 6 条结果/海报 | ✓ |
| 搜索页返回发现页 | ✓ 已修复 |
| 源管理：三分组 / 内置标记 / 操作菜单多源语义 | ✓ |
| 源启停 toast 文案 + 状态标记 | ✓ 已修复 |
| Provider 仓库分组（PV 内置源）/ 添加按钮 | ✓ |
| 数据缓存分组：清缓存 toast「点播缓存已清除」 | ✓ |
| 进入源管理默认分组 | ✓ 已修复 |
| 设置页「播放 → 点播源管理」入口 | ✓ |
| 电影详情：四按钮 / 字幕空态 / 字幕返回详情 | ✓ 已修复返回链路 |
| 剧集详情：分集 4 集 / 季筛选 / 选集线路（3 条） | ✓ 已修复分集补齐 |
| 构建 / 签名 | ✓ 全绿，APK 4.6MB |

## 四、已知限制（非本轮缺陷）

- 系统 VideoView 不支持外挂字幕渲染，字幕页仅做展示/选择记录。
- jpyy whip IP 绑定，跨网络播放受限；需后续评估自建取票通道或 IJK/Media3。
- provider 脚本必须能在同步桥接下完成（依赖 setTimeout 异步 Promise.race 的脚本不兼容）。
- 直播仍为后台自动起播，从首页进子页需先退出直播（既有设计，非本轮改动）。

## 五、状态

未提交推送（按约定等待确认）。改动均在 vod-preview 分支。
