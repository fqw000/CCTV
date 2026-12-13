#!/bin/bash
# 环境自检：本地开工前跑一遍，缺什么它会直接告诉你
# 用法: bash tools/check-env.sh

echo "=============================================="
echo " CCTV Live 本地开发环境自检"
echo "=============================================="
FAIL=0
ok()   { printf "  [OK]   %s\n" "$1"; }
bad()  { printf "  [缺]   %s\n" "$1"; FAIL=$((FAIL+1)); }
warn() { printf "  [注意] %s\n" "$1"; }

# ---------- JDK ----------
echo
echo "-- JDK --"
if command -v javac >/dev/null 2>&1; then
    V=$(javac -version 2>&1 | awk '{print $2}')
    MAJ=${V%%.*}
    case "$MAJ" in
        1.8|8)  ok "javac $V" ;;
        9|10|11|12|13|14|15|16|17|18|19|20|21) warn "javac $V（可用，但 build.sh 是 -source 8；JDK 9+ 若报错改用 --release 8）" ;;
        *)      warn "javac $V（版本较新，可能不认 -source 8）" ;;
    esac
else
    bad "javac 未安装 —— macOS: brew install --cask temurin@8 / Linux: apt install openjdk-8-jdk"
fi
command -v keytool >/dev/null 2>&1 && ok "keytool" || bad "keytool（随 JDK 提供）"

# ---------- Android SDK ----------
echo
echo "-- Android SDK --"
SDK_GUESS=""
for p in "$ANDROID_HOME" "$ANDROID_SDK_ROOT" "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" /root/android-sdk; do
    [ -n "$p" ] && [ -d "$p" ] && SDK_GUESS="$p" && break
done

if [ -z "$SDK_GUESS" ]; then
    bad "找不到 SDK 根目录 —— 装 commandline-tools 后设 ANDROID_HOME，或改 build.sh 顶部 SDK="
else
    ok "SDK 根目录 $SDK_GUESS"
    BT="$SDK_GUESS/build-tools/30.0.3"
    if [ -d "$BT" ]; then
        ok "build-tools/30.0.3"
        for t in aapt2 d8 zipalign apksigner; do
            [ -x "$BT/$t" ] && ok "  $t" || bad "  $t（在 $BT 里没找到）"
        done
    else
        bad "build-tools/30.0.3 —— sdkmanager \"build-tools;30.0.3\""
        ls "$SDK_GUESS/build-tools" 2>/dev/null | sed 's/^/         已有: /'
    fi
    if [ -f "$SDK_GUESS/platforms/android-23/android.jar" ]; then
        ok "platforms/android-23"
    else
        bad "platforms/android-23 —— sdkmanager \"platforms;android-23\""
    fi
    # build.sh 里的路径是否一致
    CUR_SDK=$(grep -E '^SDK=' "$(dirname "$0")/../build.sh" 2>/dev/null | head -1 | cut -d= -f2-)
    if [ -n "$CUR_SDK" ] && [ "$CUR_SDK" != "$SDK_GUESS" ]; then
        warn "build.sh 里写的是 SDK=$CUR_SDK，与实际不一致 —— 请改成 $SDK_GUESS"
    fi
fi

# ---------- adb ----------
echo
echo "-- adb / 电视 --"
if command -v adb >/dev/null 2>&1; then
    ok "adb $(adb version 2>/dev/null | head -1 | awk '{print $NF}')"
    DEV=$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device"{print $1}')
    if [ -n "$DEV" ]; then
        ok "已连设备: $DEV"
        for d in $DEV; do
            M=$(adb -s "$d" shell getprop ro.product.model 2>/dev/null | tr -d '\r')
            S=$(adb -s "$d" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')
            echo "         $d → $M / API $S"
            [ "$S" = "23" ] || warn "  目标机型是 API 23，这台是 API $S，行为可能不同"
        done
    else
        warn "没有设备 —— adb connect <电视IP>:5555（电视需先开 ADB 调试）"
    fi
else
    bad "adb 未安装 —— sdkmanager \"platform-tools\""
fi

# ---------- Python ----------
echo
echo "-- Python（诊断台）--"
if command -v python3 >/dev/null 2>&1; then
    ok "python3 $(python3 -V 2>&1 | awk '{print $2}')"
    python3 - <<'EOF' 2>/dev/null && ok "标准库依赖齐全（urllib/ssl/struct）" || bad "标准库缺失"
import urllib.request, ssl, struct, socket, base64, hashlib, uuid
EOF
else
    bad "python3 未安装 —— https://www.python.org/downloads/"
fi

# ---------- 项目自身 ----------
echo
echo "-- 项目文件 --"
D="$(cd "$(dirname "$0")/.." && pwd)"
for f in AndroidManifest.xml build.sh cctv.jks src/com/cctv/live/MainActivity.java \
         src/com/cctv/live/Http.java src/com/cctv/live/LiveProxy.java \
         src/com/cctv/live/BkChannel.java README.md docs/HANDOVER.md; do
    [ -f "$D/$f" ] && ok "$f" || bad "$f 缺失（包不完整？）"
done
[ -f "$D/cctv-live.apk" ] && ok "cctv-live.apk（$(du -h "$D/cctv-live.apk" | cut -f1)）" || warn "cctv-live.apk 不存在，需先构建"

# ---------- 端口占用（代理用 127.0.0.1 随机端口，一般无冲突） ----------
echo
echo "=============================================="
if [ "$FAIL" -eq 0 ]; then
    echo " 全部就绪。下一步："
    echo "   1) python3 tools/ysp_probe.py cctv1 --v4   # 先确认网络侧"
    echo "   2) bash build.sh                           # 构建"
    echo "   3) adb install -r cctv-live.apk            # 装机"
else
    echo " 有 $FAIL 项待处理，按上面的 [缺] 逐条装。"
fi
echo "=============================================="
