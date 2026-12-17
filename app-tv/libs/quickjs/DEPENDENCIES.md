# QuickJS 拆解产物依赖清单

> 由 `app-tv/tools/split_quickjs_aar.sh` 生成，sha256 见 `meta/MANIFEST.txt`。
> 源 AAR：`quickjs-kt-android-1.0.5-nuvio.aar`（Nuvio 定制版）

## Java 依赖（加入 javac -classpath 与 d8 输入）

| jar | 坐标 / 用途 | 大小 | 是否必需 |
|---|---|---|---|
| `quickjs-classes.jar` | `com.dokar.quickjs.QuickJs` 引擎 Java 层（AAR 内 classes.jar） | 148 KB | 必需 |
| `kotlin-stdlib-2.3.0.jar` | Kotlin 运行时（AAR 为 Kotlin 编译，引用 Intrinsics/Metadata） | 1.80 MB | 必需 |
| `kotlinx-coroutines-core-jvm-1.8.1.jar` | 协程核心（suspend evaluate / Dispatcher / Mutex） | 1.55 MB | 必需 |
| `kotlinx-coroutines-android-1.8.1.jar` | Android 主线程 Dispatcher（可选，若用 Main dispatcher 则需要） | 20 KB | 视实现 |

## Native 依赖（zip 进 APK 的 lib/<abi>/）

| ABI | 文件 | 大小 | 目标 |
|---|---|---|---|
| `armeabi-v7a` | `libquickjs.so` | 693 KB | MiTV4A / API23 / 32 位 |
| `arm64-v8a` | `libquickjs.so` | 940 KB | 主流 TV 盒 / 手机（可选保留） |

## 未纳入（已裁剪）

| ABI | 原大小 | 原因 |
|---|---|---|
| `x86` | 916 KB | 电视端无此架构 |
| `x86_64` | 952 KB | 电视端无此架构 |

## 传递依赖来源

- Kotlin 版本锚点：NuvioTV `gradle/libs.versions.toml` → `kotlin = "2.3.0"`
- Coroutines 版本锚点：同上 → `coroutines = "1.8.1"`
- 下载源：Maven Central（脚本内置 URL 与最小体积校验）

## 版本兼容待验

- Kotlin 2.3.0 class 文件版本与 `d8 --min-api 23` 的兼容性需构建验证；若不兼容，回退 Kotlin 1.9.x 并同步调整 quickjs-kt 版本。
- AAR 为 Nuvio 定制版，升级时需重跑拆解脚本并比对 `meta/MANIFEST.txt` 的 sha256。
