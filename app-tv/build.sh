#!/bin/bash
# 构建 CCTV 直播 APK（API23 兼容，无 Gradle / 无 AndroidX / 无 NDK）
# 流程：aapt2 compile -> link -> javac -> d8 -> 合并 dex -> zipalign -> apksigner
#
# 本机与 CI 通用。可用环境变量覆盖（CI 无需改动脚本即可构建）：
#   ANDROID_SDK_ROOT   Android SDK 路径（CI 由 setup-android 注入）
#   JAVA_HOME          JDK 11 路径（CI 由 setup-java 注入）
#   BUILD_TOOLS_VERSION build-tools 版本，默认 36.0.0
#   KS_PASS / KEY_PASS 签名口令，默认 cctv2026
set -e

PROJ="$(cd "$(dirname "$0")" && pwd)"

# ---- SDK / 工具链定位：环境变量优先，回退到本机默认路径 ----
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
BT_VER="${BUILD_TOOLS_VERSION:-36.0.0}"
BT="$SDK/build-tools/$BT_VER"

# 优先 API23 的 android.jar；没有则挑机器上最新的 platform，并给出警告
if [ -f "$SDK/platforms/android-23/android.jar" ]; then
    AJAR="$SDK/platforms/android-23/android.jar"
else
    AJAR="$(ls -1 "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)"
    if [ -z "$AJAR" ] || [ ! -f "$AJAR" ]; then
        echo "缺少 android.jar：请在 $SDK/platforms 安装 android-23" >&2
        exit 1
    fi
    echo "注意：未找到 android-23/android.jar，使用 $AJAR 编译（API 兼容性需真机验证）"
fi

# JDK：环境变量优先，回退到本机内置 toolchain
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    JH="$JAVA_HOME"
else
    JH="$PROJ/.toolchain/jdk-11.0.33.1+1/Contents/Home"
fi
export JAVA_HOME="$JH"
export PATH="$JH/bin:$PATH"

IJK_JAR="$PROJ/libs/ijkplayer/java/ijkplayer-java.jar"
KS_PASS="${KS_PASS:-cctv2026}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"

# VOD-P3a：点播 QuickJS 引擎（条件接入——仅当拆解产物存在时纳入，main 分支无此目录不受影响）
VOD_LIB="$PROJ/libs/quickjs"
VOD_CP=""
VOD_D8=""
if [ -f "$VOD_LIB/java/quickjs-classes.jar" ]; then
    for j in "$VOD_LIB"/java/*.jar; do
        VOD_CP="$VOD_CP:$j"
        VOD_D8="$VOD_D8 $j"
    done
    echo "点播 QuickJS 引擎已检测到：$VOD_D8"
fi

for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$AJAR" "$JH/bin/javac" "$IJK_JAR" "$PROJ/cctv.jks"; do
    if [ ! -f "$f" ]; then
        echo "缺少构建依赖：$f" >&2
        exit 1
    fi
done
for so in libijkffmpeg.so libijkplayer.so libijksdl.so; do
    if [ ! -f "$PROJ/libs/ijkplayer/lib/armeabi-v7a/$so" ]; then
        echo "缺少 native 库：$PROJ/libs/ijkplayer/lib/armeabi-v7a/$so" >&2
        exit 1
    fi
done

cd "$PROJ"
rm -rf build
mkdir -p build/flat build/classes build/dex gen

echo "[1/6] aapt2 compile 资源..."
"$BT/aapt2" compile --dir res -o build/res.zip

echo "[2/6] aapt2 link（R.java + 基础 APK）..."
"$BT/aapt2" link \
    -I "$AJAR" \
    --manifest AndroidManifest.xml \
    --java gen \
    -A assets \
    --min-sdk-version 23 \
    --target-sdk-version 23 \
    -o build/base.apk \
    build/res.zip

echo "[3/6] javac 编译（source 8 / target 8, bootclasspath=$(basename "$(dirname "$AJAR")")）..."
find src gen -name '*.java' > build/sources.txt
# 不能用 `javac ... | grep ... || true`：管道会吞掉编译错误，最终打出旧 APK。
# 先保存完整输出并检查 javac 自己的退出码，失败必须终止构建。
if ! javac -source 8 -target 8 \
    -bootclasspath "$AJAR" \
    -classpath "$AJAR:$IJK_JAR$VOD_CP" \
    -d build/classes \
    @build/sources.txt > build/javac.log 2>&1; then
    echo "javac 编译失败，完整输出：" >&2
    cat build/javac.log >&2
    exit 1
fi
grep -vE "bootstrap class path|source value 8|target value 8" build/javac.log || true

echo "[4/6] d8 生成 classes.dex（含 IjkPlayer Java 层 + 点播 QuickJS 引擎）..."
find build/classes -name '*.class' > build/classes.txt
# shellcheck disable=SC2086
"$BT/d8" --lib "$AJAR" --min-api 23 --output build/dex @build/classes.txt "$IJK_JAR" $VOD_D8

echo "[5/6] 合并 classes.dex + native so 到 APK..."
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
# V10.13：IjkPlayer 软解内核（APK 内标准路径 lib/armeabi-v7a/，3 个 so）
(cd "$PROJ/libs/ijkplayer" && zip -q "$PROJ/build/unsigned.apk" \
    lib/armeabi-v7a/libijkffmpeg.so \
    lib/armeabi-v7a/libijkplayer.so \
    lib/armeabi-v7a/libijksdl.so)
# VOD-P3a：QuickJS native 库（按拆解脚本白名单的 ABI 目录打包）
# 注意：必须保留 lib/<abi>/ 路径前缀（Android 只从该结构加载）。cd 到 VOD_LIB 根再 zip 相对路径，
# 与 IJK 的打包方式一致；若 cd 到 ABI 子目录会导致 so 落到 APK 根且多名互相覆盖。
if [ -d "$VOD_LIB/lib" ]; then
    VOD_SO_LIST=""
    for abi_dir in "$VOD_LIB"/lib/*/; do
        [ -d "$abi_dir" ] || continue
        abi="$(basename "$abi_dir")"
        [ -f "$VOD_LIB/lib/$abi/libquickjs.so" ] && VOD_SO_LIST="$VOD_SO_LIST lib/$abi/libquickjs.so"
    done
    if [ -n "$VOD_SO_LIST" ]; then
        # shellcheck disable=SC2086
        (cd "$VOD_LIB" && zip -q "$PROJ/build/unsigned.apk" $VOD_SO_LIST)
        echo "  打包 QuickJS so:$VOD_SO_LIST"
    fi
fi

echo "[6/6] zipalign + apksigner 签名..."
"$BT/zipalign" -f 4 build/unsigned.apk build/unsigned-aligned.apk
"$BT/apksigner" sign \
    --ks cctv.jks \
    --ks-pass "pass:$KS_PASS" \
    --key-pass "pass:$KEY_PASS" \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --out cctv-live.apk \
    build/unsigned-aligned.apk

echo "=== 验证签名 ==="
"$BT/apksigner" verify --verbose --print-certs cctv-live.apk 2>&1 | head -15
echo "=== 产物 ==="
ls -lh "$PROJ/cctv-live.apk"
echo "构建完成: $PROJ/cctv-live.apk"
