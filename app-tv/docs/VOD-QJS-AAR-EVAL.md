# 点播阶段 3：QuickJS 引擎接入方案评估（三方案对比）

> 分支：`vod-preview`（直播主线零影响）
> 评估日期：2026-12-17
> 结论先行：**推荐方案 A（拆解 AAR）作为主路径**——它与现有构建链同构（IJKPlayer 已是手动拆 AAR 的先例），改动最小、可回滚；方案 C（Hikari，`github.com/codegeasse1/hikari`）经源码实证**与 NuvioTV 使用同一个 AAR**，故不是独立引擎路径，而是方案 A 的成熟参考实现，其「资源 JS 化 + 按需加载 + 字节码缓存」做法可直接借鉴；方案 B（NDK + 手写 JNI）体积更优但需改造本机与 CI 工具链，且宿主层工作量更大。

---

## 一、实证基线（所有结论的数据来源）

### 1.1 AAR 结构（实测解压）

源：`NuvioTV/app/libs/quickjs-kt-android-1.0.5-nuvio.aar`（1.7 MB，Nuvio 定制版，非 Maven 原版）

| 组成 | 实测结果 | 对零 Gradle 构建的含义 |
|---|---|---|
| `AndroidManifest.xml` | 仅 `package=com.dokar.quickjs` + `minSdkVersion=23` | **无需合并**（无权限、无 application 节点），且 minSdk 与目标设备 API23 一致 |
| `res/` | **不存在** | **无需资源合并**（你担心的 res 问题在本 AAR 中不存在） |
| `classes.jar` | 148 KB / 85 个 class，Kotlin 编译 | 需进 `javac -classpath` 与 `d8` |
| `jni/` | 4 个 ABI，各 1 个 `libquickjs.so` | 按白名单挑选，其余可砍 |
| `proguard.txt` | keep QuickJs / binding / `kotlin.UByteArray` | 本项目不做 R8/混淆，无需处理 |
| `R.txt` | 空 | 无需处理 |

### 1.2 传递依赖（实测扫描 class 常量池）

不是「零依赖」。实测外部引用：

- `kotlin.Metadata` / `kotlin.jvm.internal.Intrinsics` / `DefaultConstructorMarker` → **kotlin-stdlib**
- `kotlin.coroutines.Continuation` / `kotlinx.coroutines.CoroutineDispatcher` / `CoroutineExceptionHandler` / `Mutex` → **kotlinx-coroutines-core**
- QuickJs 主 API `evaluate()` / `compile()` 是 **Kotlin suspend 函数**（签名带 `Continuation`）

版本锚点（来自 NuvioTV `libs.versions.toml`）：Kotlin `2.3.0`、coroutines `1.8.1`。三个 jar 均已验证可从 Maven Central 下载，合计 **3.37 MB**。

### 1.3 JS 宿主层（实测 NuvioTV 调用面）

`NuvioTV/app/src/full/java/com/nuvio/tv/core/plugin/PluginRuntime.kt` 共 **1694 行**。它并非只「加载 AAR」，而是注入了整套宿主环境：

- 原生桥接：`console`、`__native_fetch` / `__abort_fetch`、`__text_encode` / `__text_decode`、`__native_delay`、`__parse_url`
- DOM 桥接（基于 jsoup）：`__cheerio_load/select/find/text/html/inner_html/attr/next/prev`
- 状态注入：`__capture_result`、`__get_scraper_id`、`__get_scraper_settings`、`__get_tmdb_api_key`、`__get_call_args`
- JS polyfill：`fetch` / `AbortController` / `atob` / `btoa` / `URL` / `URLSearchParams` / `TextEncoder` / `TextDecoder` / `setTimeout` / `setInterval`
- 预编译字节码：crypto-js、polyfill、call 三段
- CommonJS `require` shim（cheerio → 自实现、crypto-js → 预编译字节码）
- 导出约定：`module.exports.getStreams(tmdbId, mediaType, season, episode)` 或 `globalThis.getStreams`

**关键缓和因素**：实际 `nuvioProvider/providers` 只有 3 个脚本（合计 224 KB：cctv.js 14K / jpyy.js 87K / trybox.js 30K），实测 API 使用频率为 `fetch`(20)、`console`(12)、`require`(5，仅 `pinyin-pro`)、`atob`(5)、`setTimeout`(5)、`URL`(5)、`TextDecoder`(2)、`__native_fetch`(2)；**cheerio / crypto / Buffer 使用为 0**。因此宿主层可按最小集复刻，不必照搬 1694 行。

---

## 二、三方案对比

| 维度 | A. 拆解 AAR（含 Hikari 经验） | B. NDK 编译 + 手写 JNI | C. Hikari 方式（= A 的参考实现） |
|---|---|---|---|
| **与现有构建链契合度** | 高：IJKPlayer 已用同模式（jar + so） | 低：需新增 NDK 编译步骤 | 高：同一 AAR、同一引擎 |
| **本机工具链** | 已具备（unzip/javac/d8/zip） | **缺失**：本机无 NDK/ndk-build，仅有系统 clang | 已具备 |
| **CI 改造** | 无需改 workflow | **必须改**：加 `sdkmanager "ndk;25.x"` | 无需改 |
| **传递依赖** | kotlin-stdlib + coroutines，约 3.37 MB | **零 Kotlin 依赖** | 同 A（Hikari 亦带 kotlin + coroutines + gson/jsoup 等） |
| **引擎 so 体积** | 696 KB (v7a) | 可裁剪编译（预计 400–700 KB） | 同 A |
| **Java 调用难度** | 中：suspend 需 `Continuation` 适配；Hikari 证明可用 `runBlocking`（Kotlin）/ assets JS 规避大部分 binding | 高：需自定义 JNI 签名、JSValue 转换、异常/内存/异步回调 | Kotlin 侧简单（suspend 原生），Java 侧需适配 |
| **宿主层工作量** | 中→低：Hikari 的 boot.js/harness.js 可直接移植，Java 只需 3 个桥接函数 | 高：需手写 JNI 回调注入每个宿主函数 | 已实现，可复用设计 |
| **升级/维护** | 换 AAR 重跑脚本即可 | 需跟 QuickJS 上游 + 维护补丁 | 同 A |
| **可控性** | 中（依赖 Nuvio 定制 AAR） | 高（源码自主） | 中（同 A） |
| **可回滚性** | 高（不改 build.sh 即可回退） | 低（构建链已改） | 高 |

---

## 三、方案 A 详细评估（推荐主路径）

### 3.1 可行性结论
**可行，且是改动最小的路径。** 现有 `build.sh` 已具备两个必需机制：
1. `javac -classpath "$AJAR:$IJK_JAR"` → 加入 `libs/quickjs/java/*.jar` 即可；
2. `(cd libs/ijkplayer && zip ... lib/armeabi-v7a/*.so)` → 对 `libs/quickjs/lib/` 做同样操作即可。

`res/` 与 manifest 合并问题经实测不存在，你列出的第 3 项风险可消除。

### 3.2 已交付工具
- `tools/split_quickjs_aar.sh`：可重复拆解脚本，已实际运行通过。
  - 幂等覆盖、ABI 白名单（默认 v7a + arm64）、旧 ABI 目录自动清理；
  - 自动下载并校验 3 个传递依赖 jar（HTTP 状态 + 最小体积）；
  - 生成 `libs/quickjs/meta/MANIFEST.txt`（sha256 + ABI 矩阵）；
  - 内置启动冒烟 S1–S4（核心类 / 依赖齐全 / so 架构匹配 / ABI 目录数），实测全 PASS。
- `--smoke-only` 支持仅验证产物，便于 CI 或真机前置检查。

### 3.3 仍需解决的两个真实难点
1. **suspend → Java 适配**：`QuickJs.evaluate()` 带 `Continuation`。实现 `kotlin.coroutines.Continuation<T>`（`getContext()` 返回 `EmptyCoroutineContext.INSTANCE`，`resumeWith(Object)` 接收结果）即可从纯 Java 调用；或用 `QuickJsKt.quickJs(dispatcher, Function1)` 同步入口。**不需要引入 kotlinc**，但适配层需真机验证。
2. **宿主层最小复刻**：按 1.3 的频率表，优先实现 `console` + `fetch`（含 `Response.status/ok/text/json/headers`）+ `setTimeout` + `atob` + `URL` + `TextDecoder`，`require('pinyin-pro')` 可先以空实现/降级处理（需确认 jpyy.js 是否强依赖）。

### 3.4 风险与缓解
- **Kotlin 2.3.0 与 API23 兼容**：kotlin-stdlib 2.3.0 的 class 文件版本需确认 d8 --min-api 23 能处理；构建验证时若 d8 报错，回退到 Kotlin 1.9.x 配套版本（需同步换 quickjs-kt 版本）。
- **依赖 Nuvio 定制 AAR**：脚本已记录 sha256，AAR 变更会体现在 MANIFEST，可审计。

---

## 四、方案 B 详细评估（NDK + 手写 JNI）

### 4.1 环境实证
- 本机：`~/Library/Android/sdk/ndk` **不存在**；PATH 无 `ndk-build`；系统有 `/usr/bin/clang`（非 Android NDK clang，缺 sysroot/头文件）。
- CI：`.github/workflows/build-apk.yml` 仅安装 `platforms;android-23` 与 `build-tools;36.0.0`，**未安装 NDK**。
- 结论：方案 B 必须同时改造本机与 CI，属于构建链级变更，与「零 Gradle、手写 javac→d8→zip」的既有约定冲突最大。

### 4.2 工作量拆解
1. 引入 QuickJS C 源码（bellard 原版或 quickjs-ng），用 NDK clang 交叉编译 `libquickjs.so`（仅 armeabi-v7a，API23）；
2. 手写 JNI 桥接：`JSRuntime` / `JSContext` 生命周期、`JS_Eval` 调用、`JSValue` ↔ Java 对象转换、异常映射、内存释放；
3. 手写宿主 API 注入：方案 A 用 binding DSL 声明的约 20 个函数，JNI 方案需逐个写 `Java_*` 回调 + JS 侧 stub；
4. `build.sh` 增加 NDK 编译阶段与 `.so` 合入；CI workflow 增加 NDK 安装；
5. 异步：`fetch`/`setTimeout` 的回调需要 JNI 跨线程回调，复杂度显著高于方案 A。

### 4.3 优势与适用条件
**优势**：省去 3.37 MB Kotlin 依赖；完全掌控引擎版本与补丁；无第三方 AAR 分发依赖。
**适用条件**：仅当「APK 体积」或「完全自主可控」成为硬约束，且愿意承担构建链改造与长期维护成本时，才值得选 B。否则 A 的性价比明显更高。

### 4.4 关于「避免 AAR 分发」
方案 B 的确避免了 AAR 分发，但代价是把「AAR 的二进制分发」换成「QuickJS C 源码 + JNI 桥接代码的分发与维护」。对本项目而言，AAR 拆解脚本已经把分发变成可审计的 jar + so + sha256 清单，与源码分发的可控性差距有限。

---

## 五、方案 C（Hikari）实证评估

源码：`github.com/codegeasse1/hikari`（已克隆分析）。

### 5.1 核心发现：同一引擎、同一 AAR

- `app/build.gradle.kts:218` → `implementation(files("libs/quickjs-kt-android-1.0.5-nuvio.aar"))`，与 NuvioTV **完全相同的定制 AAR 与版本**。
- `NuvioRuntime.kt:288` → `QuickJs.create(jobDispatcher = engineDispatcher)`，引擎 API 一致。
- `app/src/main/jniLibs/` 下**无** `libquickjs.so`（so 由 AAR 的 `jni/` 提供），其余 `libcryptox/libcxx_shared/libsslx/libtdjni` 属其他功能，与本方案无关。
- 结论：**方案 C 不是一个「避免 AAR」的独立方案**，它印证了方案 A 的选型；用户若期望 Hikari 提供免 AAR 路径，实测不成立。

### 5.2 值得直接借鉴的三条工程经验

1. **宿主 polyfill 资源 JS 化**：Hikari 把 `console` / `URL` / `AbortController` / `TextEncoder/Decoder` / `Blob` / `fetch` 写在 `assets/nuvio/boot.js`(41 KB) 与 `harness.js`(67 KB)，通过 `evaluateCached()` 加载，而非硬编码在 Kotlin 中。→ cctv-apk 用纯 Java + `Http.get` 也能把这些 JS 作为 assets 载入，绕开「Kotlin binding DSL 难在 Java 复刻」的问题。
2. **字节码缓存**：`evaluateCached(name, source)` 先 `qjs.compile()` 缓存编译字节码，后续 `evaluate(byte[])`，重复启动更快。
3. **cheerio 按需加载**：`needsCheerio(source)` 检测源码是否含 `cheerio` / `$("`，先不带 cheerio 跑；失败后才重试加载 `cheerio.js`(450 KB)。实测本机 3 个 provider 中 cheerio 使用为 0 → **可直接砍掉 cheerio.js 与 jsoup 依赖**，宿主层大幅瘦身。

### 5.3 Hikari 中需注意但不适用的部分

- `app.cash.quickjs.QuickJs` 是针对 extension 扩展的**签名兼容包装层**（用 `runBlocking` 把 suspend 转同步），本项目无 extension 生态，不需要复刻。
- `crypto-js.js`(219 KB) + `NuvioCryptoBridge.kt`(158 行)：本机 3 个 provider 中 `crypto` 使用为 0，可暂不引入。
- Hikari 的 WebView 池仅用于「视频链接兜底抓取」与 provider 验证，主取流仍走 QuickJS，**不构成免除 AAR 的第四路径**。

### 5.4 对方案 A 的修正

原 3.3 节「宿主层最小复刻」可升级为更省事的路径：**boot.js + harness.js 作为 assets 直接加载（Hikari 已验证可用），Java 侧只需注入 fetch / 结果回调 / log 三个桥接函数**。这把宿主层从「复刻 1694 行 Kotlin」降低为「移植 3 个 Java 桥接 + 2 个 JS 资源」。

cctv-apk 侧需要解决的唯一差异：Hikari 的 JS 文件与桥接是 Kotlin suspend，Java 侧需用 `Continuation` 适配（见 3.3）；但 polyfill 本体是纯 JS，可原样复用。

---

## 六、ABI 矩阵与裁剪建议

AAR 原含 4 个 ABI，实测体积：

| ABI | so 大小 | 是否保留 | 理由 |
|---|---|---|---|
| `armeabi-v7a` | 696 KB | ✅ 保留 | MiTV4A（API23 / 32 位 Amlogic）目标设备 |
| `arm64-v8a` | 940 KB | ✅ 保留 | 主流 TV 盒/手机，成本仅 940 KB |
| `x86` | 916 KB | ❌ 裁剪 | 电视端无此架构 |
| `x86_64` | 952 KB | ❌ 裁剪 | 电视端无此架构 |

裁剪收益：**约 1.86 MB**。脚本默认保留 v7a + arm64；若严格只面向 MiTV4A，可用 `ABIS="armeabi-v7a"` 再省 940 KB。

注意：APK 一旦只含 v7a，`arm64` 设备会以 32 位兼容模式运行（若有）。保留两个 ABI 是稳妥折中。

---

## 七、建议路径

1. **先走方案 A**（吸收 Hikari 经验）：用已交付脚本拆解产物，在 `vod-preview` 分支做阶段 3a——
   - 把 Hikari 的 `assets/nuvio/boot.js`、`harness.js` 作为点播专用资源引入（去掉 WebView 相关分支）；
   - Java 侧注入 fetch / `onGetStreamsDone` / log 三个桥接（`Continuation` 适配）；
   - 本项目的 3 个 provider 不需要 cheerio / crypto-js → **不引入** jsoup 与 450 KB+219 KB 资源；
   - 真机冒烟验证 so 加载与 `getStreams` 调用链。
2. **冒烟测试两层**：
   - 构建期：脚本 S1–S4（已实现，全 PASS）；
   - 启动期：App 入口加 `--es qjsselftest 1` intent 触发，加载 so → 创建引擎 → `evaluate("1+1")` → 打印版本/内存 → 退出，不污染直播状态（与阶段 1 `vodselftest` 同模式）。
3. **方案 B 作为备选**：若阶段 3a 实测发现 3.37 MB 依赖不可接受，或 Kotlin 2.3.0 与 API23 不兼容无法回退，再评估 NDK 方案。
4. **方案 C 结论**：Hikari 与主路径同引擎同 AAR，不作为独立备选；其工程做法已并入方案 A 第 1 条。

---

## 八、本轮改动清单（未提交）

- 新增 `tools/split_quickjs_aar.sh`（已运行通过，含冒烟 S1–S4）
- 新增 `libs/quickjs/java/*.jar`（4 个，含 sha256 清单）
- 新增 `libs/quickjs/lib/{armeabi-v7a,arm64-v8a}/libquickjs.so`
- 新增 `libs/quickjs/meta/MANIFEST.txt`
- 新增 `docs/VOD-QJS-AAR-EVAL.md`（本文档）

**未改动**：`build.sh`、CI workflow、`AndroidManifest.xml`、版本变量。按项目约定，测试分支阶段性成果待你确认后再留痕。
