#!/bin/bash
# split_quickjs_aar.sh — 可重复的 QuickJS AAR 拆解脚本（零 Gradle 构建链适配）
#
# 目的：把 Nuvio 定制版 quickjs-kt-android AAR 拆解为 cctv-apk 构建链可直接消费的形态：
#   libs/quickjs/java/*.jar   → javac -classpath / d8 输入
#   libs/quickjs/lib/<abi>/*.so → zip 进 APK 的 lib/<abi>/
#   libs/quickjs/meta/*       → 依赖清单 / ABI 矩阵 / 校验指纹（可入库审计）
#
# 用法：
#   bash tools/split_quickjs_aar.sh                 # 拆解 + 自动冒烟
#   bash tools/split_quickjs_aar.sh --smoke-only    # 只验证已拆解产物
#   ABIS="armeabi-v7a" bash tools/split_quickjs_aar.sh   # 只保留指定 ABI
#   QUICKJS_AAR=/path/to/x.aar bash tools/split_quickjs_aar.sh
#
# 设计约束：
#   - 幂等：可重复执行，产物覆盖但不残留旧 ABI 目录
#   - ABI 白名单：默认 armeabi-v7a + arm64-v8a（覆盖 MiTV4A 与主流 TV 盒）
#   - 不修改 build.sh：是否需要接入由评估文档 VOD-QJS-AAR-EVAL.md 决定
#   - 依赖 jar 走 Maven Central，带 HTTP 状态与最小体积校验
set -euo pipefail

PROJ="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$PROJ/libs/quickjs"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# ---- AAR 定位：环境变量 > 常见路径探测 ----
AAR="${QUICKJS_AAR:-}"
if [ -z "$AAR" ] || [ ! -f "$AAR" ]; then
    for cand in \
        "/Users/wangqifei/Documents/stremio/NuvioTV/app/libs/quickjs-kt-android-1.0.5-nuvio.aar" \
        "$PROJ/libs/quickjs-kt-android-1.0.5-nuvio.aar" \
        "$PROJ/../NuvioTV/app/libs/quickjs-kt-android-1.0.5-nuvio.aar"; do
        if [ -f "$cand" ]; then AAR="$cand"; break; fi
    done
fi
if [ ! -f "$AAR" ]; then
    echo "未找到 QuickJS AAR。请用 QUICKJS_AAR=/path/to/x.aar 指定。" >&2
    exit 1
fi

# ---- ABI 白名单 ----
read -r -a ABI_LIST <<< "${ABIS:-armeabi-v7a arm64-v8a}"

# ---- 传递依赖（版本与 NuvioTV libs.versions.toml 对齐：Kotlin 2.3.0 / coroutines 1.8.1）----
# 格式：文件名|URL|最小字节数
DEPS=(
  "kotlin-stdlib-2.3.0.jar|https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.3.0/kotlin-stdlib-2.3.0.jar|1000000"
  "kotlinx-coroutines-core-jvm-1.8.1.jar|https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.1/kotlinx-coroutines-core-jvm-1.8.1.jar|1000000"
  "kotlinx-coroutines-android-1.8.1.jar|https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-android/1.8.1/kotlinx-coroutines-android-1.8.1.jar|15000"
)

SMOKE_ONLY=0
for arg in "$@"; do [ "$arg" = "--smoke-only" ] && SMOKE_ONLY=1; done

echo "AAR      : $AAR"
echo "输出目录 : $OUT"
echo "ABI 白名单: ${ABI_LIST[*]}"
echo ""

if [ "$SMOKE_ONLY" -eq 0 ]; then
    echo "[1/5] 解压 AAR 到临时目录..."
    mkdir -p "$TMP/aar"
    unzip -q "$AAR" -d "$TMP/aar"

    echo "[2/5] 资源/清单审计（零 Gradle 构建需人工合并的部分）..."
    HAS_RES=0
    [ -d "$TMP/aar/res" ] && HAS_RES=1
    if [ -f "$TMP/aar/AndroidManifest.xml" ]; then
        EXTRA=$(grep -cE 'uses-permission|<application|android:name' "$TMP/aar/AndroidManifest.xml" || true)
        echo "  AndroidManifest.xml: $EXTRA 处需合并项"
        [ "$EXTRA" -gt 0 ] && echo "  !! 需人工核对 manifest 合并（权限/application 属性）" >&2
    fi
    [ "$HAS_RES" -eq 1 ] && echo "  !! AAR 含 res/，需合并到 app-tv/res（本 AAR 实测无 res）" >&2
    [ "$HAS_RES" -eq 0 ] && echo "  无 res/ 资源，无需合并"

    echo "[3/5] 提取 classes.jar 与选定 ABI 的 .so..."
    mkdir -p "$OUT/java" "$OUT/lib" "$OUT/meta"
    # 清理旧 ABI 目录，避免白名单收窄后残留
    for old in "$OUT"/lib/*/; do
        [ -d "$old" ] || continue
        keep=0
        for a in "${ABI_LIST[@]}"; do [ "$(basename "$old")" = "$a" ] && keep=1; done
        [ "$keep" -eq 0 ] && rm -rf "$old"
    done
    cp "$TMP/aar/classes.jar" "$OUT/java/quickjs-classes.jar"
    for a in "${ABI_LIST[@]}"; do
        mkdir -p "$OUT/lib/$a"
        cnt=$(find "$TMP/aar/jni/$a" -maxdepth 1 -name '*.so' 2>/dev/null | wc -l | tr -d ' ')
        if [ "$cnt" = "0" ]; then echo "  !! ABI $a 在 AAR 中不存在，跳过" >&2; rm -rf "$OUT/lib/$a"; continue; fi
        cp "$TMP/aar/jni/$a"/*.so "$OUT/lib/$a/"
        sz=$(du -sh "$OUT/lib/$a" | cut -f1)
        echo "  $a: $cnt 个 so, $sz"
    done

    echo "[4/5] 拉取传递依赖 jar（已存在且体积达标则跳过）..."
    for entry in "${DEPS[@]}"; do
        IFS='|' read -r name url minsz <<< "$entry"
        dst="$OUT/java/$name"
        if [ -f "$dst" ] && [ "$(stat -f%z "$dst" 2>/dev/null || stat -c%s "$dst")" -ge "$minsz" ]; then
            echo "  跳过（已存在）: $name"
            continue
        fi
        http=$(curl -sL -m 120 -o "$dst.part" -w '%{http_code}' "$url")
        if [ "$http" != "200" ]; then
            rm -f "$dst.part"
            echo "  下载失败: $name (HTTP $http)" >&2
            exit 1
        fi
        sz=$(stat -f%z "$dst.part" 2>/dev/null || stat -c%s "$dst.part")
        if [ "$sz" -lt "$minsz" ]; then
            rm -f "$dst.part"
            echo "  体积异常: $name ($sz < $minsz)" >&2
            exit 1
        fi
        mv "$dst.part" "$dst"
        echo "  下载完成: $name ($sz bytes)"
    done

    echo "[5/5] 生成依赖清单与 ABI 矩阵..."
    {
        echo "# QuickJS AAR 拆解产物清单（由 split_quickjs_aar.sh 自动生成）"
        echo "# 源 AAR: $AAR"
        echo "# 拆解时间: $(date '+%Y-%m-%d %H:%M:%S')"
        echo ""
        echo "## Java/Jar 产物"
        for f in "$OUT"/java/*.jar; do
            echo "$(basename "$f") | $(stat -f%z "$f" 2>/dev/null || stat -c%s "$f") bytes | sha256=$(shasum -a 256 "$f" | cut -d' ' -f1)"
        done
        echo ""
        echo "## Native 产物（ABI 矩阵）"
        echo "ABI | 文件 | 大小 | 目标设备"
        echo "--- | --- | --- | ---"
        for d in "$OUT"/lib/*/; do
            [ -d "$d" ] || continue
            a=$(basename "$d")
            for f in "$d"/*.so; do
                echo "$a | $(basename "$f") | $(stat -f%z "$f" 2>/dev/null || stat -c%s "$f") bytes | $([ "$a" = "armeabi-v7a" ] && echo 'MiTV4A (API23/32bit)' || echo '主流 TV 盒/手机')"
            done
        done
    } > "$OUT/meta/MANIFEST.txt"
    cat "$OUT/meta/MANIFEST.txt"
    echo ""
fi

# ---- 冒烟测试（拆解后自动执行，或 --smoke-only 单独执行）----
echo "=== 启动冒烟测试 ==="
fail=0

# S1: classes.jar 必须含核心类
if unzip -l "$OUT/java/quickjs-classes.jar" 2>/dev/null | grep -q 'com/dokar/quickjs/QuickJs.class'; then
    echo "  [S1] classes.jar 含 com.dokar.quickjs.QuickJs ......... PASS"
else
    echo "  [S1] classes.jar 缺少核心类 ........................... FAIL"; fail=1
fi

# S2: 依赖 jar 齐全且非空
for entry in "${DEPS[@]}"; do
    IFS='|' read -r name url minsz <<< "$entry"
    f="$OUT/java/$name"
    if [ -f "$f" ] && [ "$(stat -f%z "$f" 2>/dev/null || stat -c%s "$f")" -ge "$minsz" ]; then
        echo "  [S2] 依赖 $name ................................ PASS"
    else
        echo "  [S2] 依赖 $name 缺失/体积异常 ................ FAIL"; fail=1
    fi
done

# S3: so 架构与 ABI 目录名一致（ELF header e_machine: ARM=40, AArch64=183）
for d in "$OUT"/lib/*/; do
    [ -d "$d" ] || continue
    a=$(basename "$d")
    for f in "$d"/*.so; do
        info=$(file -b "$f" 2>/dev/null || true)
        case "$a" in
          armeabi-v7a)  echo "$info" | grep -q 'ARM' && r=PASS || r=FAIL ;;
          arm64-v8a)    echo "$info" | grep -qE 'ARM aarch64|AArch64|arm64' && r=PASS || r=FAIL ;;
          *)            r=SKIP ;;
        esac
        echo "  [S3] $a/$(basename "$f") 架构 ($r) ... ${info:0:60}"
        [ "$r" = "FAIL" ] && fail=1
    done
done

# S4: 未保留多余 ABI（体积检查）
extra=$(find "$OUT/lib" -mindepth 1 -maxdepth 1 -type d | wc -l | tr -d ' ')
if [ "$extra" -eq "${#ABI_LIST[@]}" ]; then
    echo "  [S4] ABI 目录数=$extra 与白名单一致 ............ PASS"
else
    echo "  [S4] ABI 目录数=$extra ≠ 白名单 ${#ABI_LIST[@]} ... FAIL"; fail=1
fi

if [ "$fail" -eq 0 ]; then
    echo "=== 冒烟测试全部通过 ==="
else
    echo "=== 冒烟测试存在失败项 ===" >&2
    exit 1
fi
