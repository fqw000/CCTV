# 点播阶段 3a：QuickJS 引擎加载 + 最小宿主层

> 分支：`vod-preview`（直播主线零影响）
> 日期：2026-12-17
> 目标：在不改直播体系、不引入 kotlinc / AndroidX 的前提下，把 QuickJS 引擎接入 cctv-apk，
> 并完成「引擎加载 → bridge.js 注入 → provider getStreams 调用链」的闭环验证。

---

## 一、本阶段解决了什么

### 1.1 Java 调用 Kotlin suspend API（核心技术难点）

QuickJs 的 `evaluate()` 是 Kotlin suspend 函数（JVM 签名带 `Continuation`），且 Kotlin 2.3.0 的
metadata 使 javac 11 **无法解析** `evaluate` / `DslAliasKt.eval` 的泛型 suspend 重载。

**解法（JVM 实测通过）**：
- 用 `BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, Function2)` 创建协程作用域；
- 在 `Function2.invoke(scope, cont)` 里把外层 `cont` **透传**给 `QuickJs.evaluateInternal(...)`——
  后者是非泛型公开方法，javac 可见；
- `runBlocking` 驱动事件循环直到 `resumeWith`，返回解包后的值。

JVM 最小用例验证：透传 150ms delay 的 suspend 函数，runBlocking 正常返回（184ms，含线程启动开销）。

### 1.2 d8 兼容性（实测）

4 个 jar（quickjs-classes + kotlin-stdlib 2.3.0 + coroutines core/android 1.8.1）经
`d8 --min-api 23` 成功 dex 化（3.6 MB dex）。有 Kotlin metadata 2.3.0 > R8 支持上限 2.2.0 的
Info/Warning，**不阻断构建**。属于评估文档记录的待验项，现已验证为「可用但告警」。

### 1.3 so 打包路径 bug（本阶段修复）

初版把 `libquickjs.so` 从 ABI 子目录直接 zip，导致 so 落到 APK 根且两个 ABI 同名互相覆盖。
Android 只从 `lib/<abi>/` 加载 native 库——这会导致 `System.loadLibrary` 失败。
已改为 cd 到 `libs/quickjs` 根，按 `lib/<abi>/libquickjs.so` 相对路径打包，与 IJK 一致。
最终 APK 内确认：
```
lib/arm64-v8a/libquickjs.so   (962008 B)
lib/armeabi-v7a/libquickjs.so (708996 B)
assets/cctv_vod/bridge.js     (4512 B)
```

---

## 二、新增/改动清单

### 新增类
- `VodJs.java`：引擎适配层。后台线程惰性初始化（单例），`runBlocking` 同步化 evaluate，
  `defineBinding` 注入 `__vodFetch` / `__vodLog` / `__vodOnDone` 三个桥接，`callProvider()`
  加载 provider 源码并调用 `getStreams(id,type,s,e)`。
  **结果采集方式已在 P3b 修订**：阶段 3a 曾采用返回值模式（`awaitPromise=true` 解包 Promise），
  真机 quickjs-kt 0.14.0 实测无法解包（最小 mock 返回 `[]`）；P3b 改为 `__vodOnDone` 回调采集，
  详见 `VOD-P3b-FIX.md` 2.2。
- `VodFetch.java`：JS fetch 的同步 HTTP 桥接，走 `Http.get`，返回 `{ok,status,text,headersJson}` JSON。

### 新增资源
- `assets/cctv_vod/bridge.js`（4.5 KB）：极简 JS 宿主层，提供 console / fetch / atob / btoa /
  TextDecoder / setTimeout / URL。参考 Hikari boot.js 思想但契约自控、体积极小。
  相比直接移植 Hikari 的 boot.js(41K)+harness.js(67K)+cheerio.js(450K)+crypto-js.js(219K)，
  **避免了 jsoup 依赖与 730 KB 资源**——本机 3 个 provider 中 cheerio/crypto 使用为 0。

### 改动
- `build.sh`：条件接入（仅当 `libs/quickjs/java/*.jar` 存在时）——classpath + d8 输入加 4 个 jar，
  zip 按 `lib/<abi>/` 打包 QuickJS so。**main 分支无此目录，构建不受影响**。
- `MainActivity.java`：新增 `--es qjsselftest 1` 自检入口（后台线程，加载 so → 建引擎 →
  evaluate(1+1) → JSON → bridge probe），不阻塞首屏、不触碰直播状态机。

---

## 三、验证结果

| 项 | 方法 | 结果 |
|---|---|---|
| Java suspend 适配 | JVM 最小用例 | ✅ runBlocking 透传正常 |
| Kotlin jars dex 化 | d8 --min-api 23 | ✅ 3.6 MB dex（metadata 告警不阻断） |
| bridge.js 语法 | node --check | ✅ 通过 |
| bridge+provider 调用链 | node vm 沙箱（mock 三个 binding） | ✅ getStreams 导出/调用/返回值采集全通 |
| APK 构建 | build.sh | ✅ 全绿，签名 v1/v2/v3 |
| so/资源路径 | unzip -l | ✅ lib/<abi>/ + assets 正确 |
| APK 体积 | ls -lh | 2.6 MB → 4.2 MB（+1.6 MB） |
| 真机自检 | adb qjsselftest | ⏳ 设备 t.v:5555 仍 offline（端口通/握手失败），待恢复 |

### 关于 node 沙箱返回 []
调用链验证中 getStreams 返回 `[]` 是因为 mock 的 fetch 响应不符合 cctv.js 期望的 VDN API 字段
（真实 API 返回 hls_url 等），**不是桥接缺陷**。桥接契约（函数注入、Promise 链、结果回调）已完整验证。
真机自检将用真实网络验证实际取流。

---

## 四、待验（设备恢复后）

1. `adb shell am start -n com.cctv.live/.MainActivity --es qjsselftest 1` → 抓 `CCTV` tag：
   - `[QJS-SELFTEST] 引擎就绪 version=...`
   - `evaluate(1+1) = 2`
   - `bridge probe = function,function,function`
2. 若 so 加载失败，检查 `System.loadLibrary("quickjs")` 路径与 armeabi-v7a 匹配。
3. 真机跑一次 cctv provider 的 getStreams，确认网络取流与结果 JSON。

## 五、与直播体系隔离确认

- VodJs/VodFetch 只被点播 `callProvider` 使用，不引用 Channels / 播放器 / reconnect / watchdog。
- 引擎惰性初始化（仅 qjsselftest 或点播详情页触发），正常直播启动零开销。
- build.sh 条件接入：main 分支（无 libs/quickjs）行为完全不变。

## 六、状态

未提交推送（测试分支阶段性成果，按约定待确认）。阶段 3b 已完成：callProvider 已接入
VodDetailScreen 线路加载并在真机取到实际流，详见 `VOD-P3b-FIX.md`。
