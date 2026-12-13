#!/bin/bash
# 构建 CCTV 直播 APK（API23 兼容，无 Gradle / 无 AndroidX / 无 NDK）
# 流程：aapt2 compile -> link -> javac -> d8 -> 合并 dex -> zipalign -> apksigner
set -e

PROJ="$(cd "$(dirname "$0")" && pwd)"
SDK=/root/android-sdk
BT="$SDK/build-tools/30.0.3"
AJAR="$SDK/platforms/android-23/android.jar"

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

echo "[3/6] javac 编译（source 8 / target 8, bootclasspath=android-23）..."
find src gen -name '*.java' > build/sources.txt
javac -source 8 -target 8 \
    -bootclasspath "$AJAR" \
    -classpath "$AJAR" \
    -d build/classes \
    @build/sources.txt 2>&1 | grep -v "bootstrap class path" | grep -v "source value 8" | grep -v "target value 8" || true

echo "[4/6] d8 生成 classes.dex..."
find build/classes -name '*.class' > build/classes.txt
"$BT/d8" --lib "$AJAR" --min-api 23 --output build/dex @build/classes.txt

echo "[5/6] 合并 classes.dex 到 APK..."
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)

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
