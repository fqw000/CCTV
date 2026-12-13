#!/bin/bash
# 构建 CCTV 直播 APK（API23 兼容，无 Gradle / 无 AndroidX / 无 NDK）
# 流程：aapt2 compile -> link -> javac -> d8 -> 合并 dex -> zipalign -> apksigner
set -e

PROJ="$(cd "$(dirname "$0")" && pwd)"
# V10.10：改为本机工具链（原沙箱路径 /root/android-sdk 在本机不存在）
SDK=/Users/wangqifei/Library/Android/sdk
BT="$SDK/build-tools/36.0.0"
# 优先用 API23 的 android.jar；本机只装了高版本时给出警告（编译期可能放过 API23 之上调用）
if [ -f "$SDK/platforms/android-23/android.jar" ]; then
    AJAR="$SDK/platforms/android-23/android.jar"
else
    AJAR="$SDK/platforms/android-37.0/android.jar"
fi
JH="$PROJ/.toolchain/jdk-11.0.33.1+1/Contents/Home"
IJK_JAR="$PROJ/libs/ijkplayer/java/ijkplayer-java.jar"
export JAVA_HOME="$JH"
export PATH="$JH/bin:$PATH"

for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$AJAR" "$JH/bin/javac" "$IJK_JAR"; do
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
if [ "$AJAR" != "$SDK/platforms/android-23/android.jar" ]; then
    echo "注意：未找到 android-23/android.jar，使用 $AJAR 编译（API 兼容性需真机验证）"
fi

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
    -classpath "$AJAR:$IJK_JAR" \
    -d build/classes \
    @build/sources.txt > build/javac.log 2>&1; then
    echo "javac 编译失败，完整输出：" >&2
    cat build/javac.log >&2
    exit 1
fi
grep -vE "bootstrap class path|source value 8|target value 8" build/javac.log || true

echo "[4/6] d8 生成 classes.dex（含 IjkPlayer Java 层）..."
find build/classes -name '*.class' > build/classes.txt
"$BT/d8" --lib "$AJAR" --min-api 23 --output build/dex @build/classes.txt "$IJK_JAR"

echo "[5/6] 合并 classes.dex + native so 到 APK..."
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
# V10.13：IjkPlayer 软解内核（APK 内标准路径 lib/armeabi-v7a/，3 个 so）
(cd "$PROJ/libs/ijkplayer" && zip -q "$PROJ/build/unsigned.apk" \
    lib/armeabi-v7a/libijkffmpeg.so \
    lib/armeabi-v7a/libijkplayer.so \
    lib/armeabi-v7a/libijksdl.so)

echo "[6/6] zipalign + apksigner 签名..."
"$BT/zipalign" -f 4 build/unsigned.apk build/unsigned-aligned.apk
"$BT/apksigner" sign \
    --ks cctv.jks \
    --ks-pass pass:cctv2026 \
    --key-pass pass:cctv2026 \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --out cctv-live.apk \
    build/unsigned-aligned.apk

echo "=== 验证签名 ==="
"$BT/apksigner" verify --verbose --print-certs cctv-live.apk 2>&1 | head -15
echo "=== 产物 ==="
ls -lh "$PROJ/cctv-live.apk"
echo "构建完成: $PROJ/cctv-live.apk"
