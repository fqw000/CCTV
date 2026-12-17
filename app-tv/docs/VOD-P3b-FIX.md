# 点播阶段 3b：jpyy addon + PV provider 线路合流

> 分支：`vod-preview`（直播主线零影响）
> 日期：2026-12-17
> 目标：用用户提供的真实 addon / provider 打通「详情页线路 → 本地 JS 取流 → 系统 VideoView」的前半段，
> 并修复 QuickJS 桥接在真机上暴露的两个契约缺陷。

---

## 一、测试源（用户提供）

| 类型 | URL | 实际形态 | 用途 |
|---|---|---|---|
| Stremio addon | https://jpyy.wangqifei.eu.org/manifest.json | 标准 manifest/catalog/meta/stream；configurable（bd / tk / stream） | 目录、海报、详情、直连 m3u8 线路 |
| nuvio provider 仓库 | https://pv.wangqifei.eu.org/manifest.json | `scrapers[]` 声明 + `providers/*.js`，**不是 JSON API** | 客户端 QuickJS 执行 `getStreams()`，绕过 streamURL 的 IP 校验 |

PV 仓库实测声明两个 scraper：

- `wangqifei.eu.org.tryboxpv` → `providers/trybox.js`
- `wangqifei.eu.org.jpyypv` → `providers/jpyy.js`

jpyy addon 实测响应：manifest 5 个目录（movie / series / 综艺 / 动漫 / 短剧），
catalog 48 条，meta 的 `videos[]` 用 `number`/`firstAired`，stream 的 `title` 才是清晰度标签（`name` 是长片名）。

---

## 二、真机暴露的两个桥接缺陷（本阶段修复）

### 2.1 `setTimeout` 立即回调 → provider 全线误判超时

两份 provider 都用 `setTimeout + Promise.race` 给 fetch 做熔断。阶段 3a 的桥接把 `setTimeout`
实现成"立刻调用 fn"，导致超时分支在同步 fetch 的微任务之前 reject，`getStreams()` 恒返回 `[]`。

**修复**：`bridge.js` 的 `setTimeout` 只登记 id、不执行回调；硬超时交给 QuickJS
`evaluationTimeoutMillis`。provider 的 fetch 由 Java 侧 socket 超时兜底（15s）。

### 2.2 `evaluateInternal(awaitPromise=true)` 不返回 Promise 解包值

真机最小用例（`getStreams()` 返回 `Promise.resolve([{url:...}])`）经返回值模式调用得到 `[]`；
同一用例改用 `__vodOnDone` 回调后得到完整 JSON 字符串。属于 quickjs-kt 0.14.0 真机行为，
与 node 沙箱不同。

**修复**：`VodJs.callProvider()` 改为回调采集：Promise 链末尾调用 `__vodOnDone(JSON.stringify(v), null)`，
Java 侧在 `synchronized(self)` 内重置并读取 `bridgeResult`；`awaitPromise=true` 保留，用于驱动 job 队列。
`qjsselftest` 增加 mock 用例回归这一点。

### 2.3 配套修正

- `VodFetch`：支持 POST + body（trybox 的 Upstash / Supabase / serverFn 请求），透传 `Http.HttpError.code`
  给 JS 的 `res.status`（provider 靠 404 判断"无结果"）；不再把非 2xx 一律记为 status=0。
- `Http.request()`：在既有 HTTPDNS / IPv4 优先 / 跳节点链路上增加 method + body；GET 的字节输出与原实现一致。
- `VodJs` 引擎硬超时 20s → 60s（trybox 本地一次实测 17.6s，电视端需留余量）。

---

## 三、新增/改动清单

### 新增
- `VodProviderService.java`：PV 仓库 manifest / 脚本拉取与缓存（复用 `VodRepo.Kind.MANIFEST` 24h），
  按 `supportedTypes` 过滤，调用 `VodJs.callProvider()`，把 provider 流对象归一为 `Vod.Stream`；
  非 http(s) 的诊断流过滤，按 URL 去重、上限 80 条。
- `docs/VOD-P3b-FIX.md`（本文件）。

### 改动
- `VodRepo`：内置测试源 jpyy addon + PV provider 仓库，分别存 `vod_sources` / `vod_providers`；
  `Vod.Source` 新增 `provider` 字段区分两类源。
- `VodService.mergedStreams(item, video)`：addon 线路 + provider JS 线路合流；单源失败不影响其他源。
- `VodDetailScreen`：剧集切换/播放前按当前集重新解析 provider（`season`/`episode` 透传），
  线路标签显示 providerId；"播放"对剧集默认从第 1 集开始。
- `VodApi.parseStreams()`：线路显示名优先取 `title`（jpyy 的清晰度在 title 里）。
- `MainActivity`：`VodJs.init(this)` 后台惰性加载；新增 `--es vodpvselftest 1` 入口。
- `assets/cctv_vod/bridge.js`、`VodFetch.java`、`Http.java`、`VodJs.java`：见第二节。

---

## 四、验证结果

### 4.1 本地沙箱（node vm + 项目 bridge.js + 同步 curl 网络）

| provider | 入参 | 结果 |
|---|---|---|
| jpyy.js | `jp148841` / movie | 3 条线路，首条蓝光 1080p，URL 可播放 |
| trybox.js | `tt0111161` / movie | 6 条线路，首条 4K，URL 可播放 |

### 4.2 MiTV4A 真机（Android 6 / armeabi-v7a）

`adb shell am start -n com.cctv.live/.MainActivity --es qjsselftest 1`

```
引擎就绪 version=0.14.0
evaluate(1+1) = 2
bridge probe = function,function,function
callProvider mock = [{"url":"https://x.test/a.m3u8","name":"mock"}]
完成 ✓
```

`adb shell am start -n com.cctv.live/.MainActivity --es vodpvselftest 1`

```
jpyy catalogs=5 / catalog jinpai-movie items=48 / first=复仇者联盟5 / jp148841
addon streams=3
PV scrapers=2
provider(jpyy id) streams=3 首=蓝光 1080p ⏱2.6s
provider(tt0111161) streams=9 首=[4K] [主源] ... ⏱3.2s
merged streams=6
完成 ✓
```

> 修复前同一自检两个 provider 均为 0；根因即 2.1 / 2.2。
> `merged=6` 小于 `3+9`，因为 addon 与 provider 返回了重复 URL，已按 URL 去重。

### 4.3 构建

`build.sh` 全绿，v1/v2/v3 签名通过；APK 4.6 MB；`lib/<abi>/libquickjs.so` 与
`assets/cctv_vod/bridge.js` 路径正确。main 分支无 `libs/quickjs`，条件接入不受影响。

---

## 五、已知限制 / 待办

1. provider 的 `setTimeout` 不触发：任何**依赖定时器才能完成**的 provider 逻辑在本桥接下不会执行；
   当前两个 PV 脚本只把 setTimeout 用作 fetch 熔断，已验证可用。
2. trybox 需要 Redis / Supabase / TMDB 多次往返，首次冷启动较慢；电视端实测 3.2s，
   但不同网络下可能接近 60s 引擎上限。
3. 点播源管理 UI 尚未做：本阶段内置 jpyy addon + PV 仓库作为测试源，切换源仍需改代码/配置。
4. 播放器仍是系统 `VideoView`，URL 直连；YouTube / externalUrl 线路仍提示不支持。
5. 未提交推送：按约定等待确认后批量提交 `vod-preview` 分支。

---

## 六、与直播体系隔离确认

- `Http.request()` 的 GET 路径输出与原先一致；直播播放、取票、EPG 逻辑未改。
- `VodJs` 仅在后台线程初始化/执行，失败只写 Diag；直播播放器状态机、watchdog、reconnect 零改动。
- 点播失败源只影响点播线路列表，不弹 toast 打断直播。
