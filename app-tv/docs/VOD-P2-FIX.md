# VOD-P2 —— 点播浏览与详情 UI（vod-preview 分支）

## 定位
承接 VOD-P1（数据层贯通），本阶段引入点播的**浏览页 / 详情页 / 播放 HUD**，接首页入口。
直播与点播在页面层、数据层完全分离；只共用播放器技术（系统 VideoView），
且点播使用**独立 VideoView 实例**，不触碰直播播放器状态机（reconnect / watchdog / 换台 / EPG）。

本阶段为测试分支阶段性成果，**未提交推送**，待真机验证后再留痕。

## 变更文件
| 文件 | 说明 |
|---|---|
| `VodImageRepo.java`（新） | 海报/背景图仓库：URL → 内存 LRU(64) + 磁盘缓存 `vod-img/`，异步下载 + 主线程回调；与直播台标缓存隔离 |
| `VodBrowseScreen.java`（新） | 发现页：顶部目录标签（横向滚动）+ 横向海报卡片行；左右切卡片、上下切目录、确定进详情、返回回首页；异步加载 + 加载中/错误/空态 |
| `VodDetailScreen.java`（新） | 详情页：backdrop + 渐变遮罩 + 名称/评分/年份/简介/类型；按钮行（播放/选线路/收藏占位）；series 季筛选 + 剧集网格（6 列）；异步加载线路 |
| `VodPlayerHud.java`（新） | 点播播放 HUD：顶部标题、底部进度条与按键提示；左右快退/快进 10s、确定暂停、返回退出 |
| `Icons.java` | 新增 `MOVIE=39`（胶片卷）首页点播入口图标 |
| `HomeScreen.java` | 5 → 6 图标，新增「点播」（索引4，target=`S_VOD`），入口走 `enterVod()` |
| `MainActivity.java` | 新增 `S_VOD=4`；挂载 3 个点播 View；`showScreen` 显隐切换；`showVodDetail/backToVodBrowse/enterVod/pickVodStream/playVodStream/exitVodPlayer` 导航与播放接口；返回键、数字键对点播态隔离 |

## UI 结构
```
首页「点播」→ S_VOD 发现页
  ├─ 标签行：manifest.catalogs（movie/series × top/year/imdbRating…），上下切换，自动横向滚动
  ├─ 海报行：catalog metas，左右切换，焦点卡片放大 + 白色描边，底部显示名称/评分/年份/类型
  └─ 确定 → 详情页
        ├─ backdrop + 元信息 + 简介
        ├─ 按钮行：播放（取首条线路）/ 选线路（ListSheet 半屏弹层）/ 收藏（占位提示）
        ├─ series：季筛选 chip（全部/第N季/特辑）+ 剧集网格
        └─ 确定 → 线路选择 → playVodStream → 独立 VideoView + HUD
                    └─ 返回 → 保存进度 → 回详情页
```

## 关键设计决策
1. **播放实例隔离**：新建独立 `VideoView`（`vodVideo`）+ `VodPlayerHud`，直播的 `video/soft/playerMode/watchdog/reconnect` 一律不参与。点播返回只停自己的 VideoView。
2. **线路选择复用 `ListSheet`**：不新增弹层组件，保持 UHF 视觉语言一致。
3. **请求头注入**：`parseHeaderMap(s.headers)` 复用直播第三方直连的 header 格式（`"K: V|K2: V2"`），视频源可带 UA/Referer。
4. **续播**：`playVodStream` 在 prepared 后 seek 到 `VodRepo.getProgress` 记录位置；退出时按 >95% 判完成并写回进度。
5. **无图容错**：海报/背景异步加载未命中时画深色占位块 + 名称，不阻塞交互。
6. **线路容错**：Cinemeta 等元数据 addon 不提供 stream（HTML 错误页）→ 解析为空列表，详情页显示提示，不崩溃。

## 验证
- **构建**：`build.sh` 全绿（javac source8/target8 + d8 + zipalign + v1/v2/v3 签名验证），产物 2.6MB。
- **数据层（P1 已验）**：本机 JVM 用真实 Cinemeta 响应验证 catalog 50 条 / series 128 集 / stream 容错 0 条。
- **真机**：MiTV4A `t.v:5555` 仍为 offline（ping/端口通，adbd 握手失败，软件侧重置无效），需电视侧重启后补测。

### 真机恢复后待验清单
1. 首页第 6 个「点播」图标可见、焦点橙色、确定进入发现页。
2. 发现页标签上下切换 + 横向滚动；海报异步上屏；确定进详情。
3. 详情页 backdrop、简介、剧集网格正常；季筛选生效。
4. 选线路弹层；点播起播（系统 VideoView）；快退/快进/暂停；返回保存进度。
5. 直播/点播互切：从点播返回后直播频道与播放状态不受影响。

## 待定（下一阶段）
- **nuvio provider**：其 `providers/*.js` 由客户端 JS 引擎执行（NuvioTV 用 QuickJS AAR），与 cctv-apk 零 Gradle 构建链冲突；JS 引擎方案待拍板后再接入 `providerId` 线路。
- **播放内核**：当前点播固定系统 VideoView；Media3 待链路跑通后再评估。
- **收藏 / 下一集 / 进度 UI**：本阶段仅落数据埋点，未做完整交互。
