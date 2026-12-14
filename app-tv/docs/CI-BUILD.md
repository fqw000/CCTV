# GitHub Actions 自动构建 APK

本仓库配置了云端自动构建：推送代码或打 tag 后，GitHub Actions 用与本机
`build.sh` **完全相同的流程**编译、签名并产出 `cctv-live.apk`，无需在电视旁配 SDK。

工作流文件：[`.github/workflows/build-apk.yml`](../../.github/workflows/build-apk.yml)

## 一、触发方式

| 事件 | 结果 |
|---|---|
| 推送到 `main` | 构建 APK，上传为 Artifact |
| 新建 `v*` tag（如 `v10.25`） | 构建 APK，上传 Artifact **并发布 GitHub Release**（带版本包） |
| Pull Request 到 `main` | 仅构建验证，上传 Artifact |
| 手动 `workflow_dispatch` | 按需构建（Actions 页面 Run workflow） |

## 二、下载 APK

1. 打开仓库 **Actions** 页，点进最新的 `Build TV APK` 运行。
2. 页面底部 **Artifacts** → 下载 `cctv-live-apk-V<版本号>.zip`。
3. 解压得到 `cctv-live.apk` 和 `cctv-live-v<版本号>.apk`，adb 安装：

```bash
adb connect <电视IP>:5555
adb install -r cctv-live.apk
```

打过 `v*` tag 的版本也可在仓库 **Releases** 页直接下载，无需登录 Actions。

## 三、CI 环境做了什么

工作流在 `ubuntu-latest` 上依次执行：

1. `actions/checkout@v4` 拉取源码。
2. `actions/setup-java@v4` 安装 **Temurin JDK 17**（`sdkmanager` 16+ 要求 JDK 17）。
3. 直接调用 runner 预装的 `sdkmanager` 安装 `platforms;android-23` 与 `build-tools;36.0.0`
   （与本机构建工具链一致）。不依赖 `setup-android` action——它与新版 cmdline-tools 不兼容，
   会去找已不存在的 `tools` 包而失败。
4. 再切回 **Temurin JDK 11** 用于编译（`build.sh` 的 `-source/-target 8 -bootclasspath` 在 11 下验证通过）。
5. `cd app-tv && bash build.sh`：aapt2（含 `-A assets` 打包内置台标）→ javac → d8 → 合并 so → zipalign → apksigner。
6. 从 `AndroidManifest.xml` 读取 `versionName`，重命名带版本的产物。
7. 上传 Artifact；若为 `v*` tag，另发 Release。

`build.sh` 通过环境变量适配 CI：`ANDROID_SDK_ROOT` / `ANDROID_HOME` / `JAVA_HOME`
由 Actions 注入，`BUILD_TOOLS_VERSION` 默认 `36.0.0`。本机不设置这些时沿用各自默认路径。

## 四、签名说明（重要）

- 签名用的 `cctv.jks` 已提交在 `app-tv/`，口令写在 `build.sh` 默认值（`cctv2026`）。
- **换签名会导致 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，必须卸载重装旧版。** 因此 CI 必须复用
  仓库里的同一份 keystore，不要重新生成。
- 若要把口令保密：在仓库 **Settings → Secrets and variables → Actions** 新增 `KS_PASS`
  （以及可选的 `KEY_PASS`），工作流会优先读取 Secret，未配置时回退到默认值。
  注意：keystore 本身已在仓库中，仅隐藏口令并不能真正保护签名，仅避免口令明文扩散。

## 五、版本发布流程

1. 修改 `AndroidManifest.xml` 的 `versionCode` / `versionName`（如 35 / 10.25）。
2. 提交并推送到 `main`，确认 Actions 构建成功、Artifact 里有对应版本包。
3. 打 tag 并推送，自动发 Release：

```bash
git tag v10.25
git push origin v10.25
```

## 六、排错

| 现象 | 原因 / 处理 |
|---|---|
| `缺少构建依赖：...android.jar` | sdkmanager 未装上 `platforms;android-23`，检查安装步骤日志 |
| `javac 编译失败` | 工作流会打印完整 `javac.log`，按报错修源码；脚本已不会再吞错误 |
| `缺少 native 库` | `libs/ijkplayer/lib/armeabi-v7a/*.so` 未入库；这三个 so 已加入白名单，勿再从 gitignore 排除 |
| 签名失败 `keystore password was incorrect` | Secret `KS_PASS` 配错；删除或改正后重跑 |
| 安装到电视报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名变了；用仓库 `cctv.jks` 重建，或先卸载旧版 |
| Release 没生成 | 只在 `v*` tag 触发；确认 tag 已 push，且 workflow 权限为 `contents: write` |

本机构建与坑点记录见 [`HANDOVER.md`](HANDOVER.md) 第 4 节；版本变更细节见
[`V10.25-FIX.md`](V10.25-FIX.md)。
