#!/data/data/com.termux/files/usr/bin/bash
# ============================================================================
# 在 Termux (aarch64, Android) 本机构建 repo/ 下的两个模块。
#
# 为什么不用 ./gradlew：
#   AGP 默认从 Maven 拉 linux-x86_64 版 aapt2，在 Android/aarch64 上必然
#   "Exec format error"。本脚本直接调用自备的 Gradle 8.7 可执行文件，
#   并用 local.properties 的 android.aapt2FromMavenOverride 指向 Termux 的
#   aarch64 aapt2。
#
# 依赖（pkg install）：
#   openjdk-17 gradle unzip aapt2 fmt protobuf
#
# Android SDK（需要 platforms;android-34 + build-tools;34.0.0）：
#   默认读 $ANDROID_HOME，未设置时回落到 ~/android-sdk。
# ============================================================================
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_DIR"

GRADLE_BIN="${GRADLE_BIN:-}"
if [ -z "$GRADLE_BIN" ]; then
    if command -v gradle >/dev/null 2>&1; then
        GRADLE_BIN="$(command -v gradle)"
    elif [ -x "$HOME/gradle-dist/gradle-8.7/bin/gradle" ]; then
        GRADLE_BIN="$HOME/gradle-dist/gradle-8.7/bin/gradle"
    else
        echo "找不到 gradle。请 pkg install gradle，或设置 GRADLE_BIN=/path/to/gradle-8.7/bin/gradle"
        exit 1
    fi
fi

SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
if [ ! -d "$SDK_DIR/platforms/android-34" ]; then
    echo "缺少 Android SDK platform 34：$SDK_DIR/platforms/android-34"
    echo "安装：sdkmanager 'platforms;android-34' 'build-tools;34.0.0'"
    exit 1
fi

AAPT2_BIN=""
for cand in "$(command -v aapt2 || true)" "${PREFIX:-/data/data/com.termux/files/usr}/bin/aapt2"; do
    if [ -n "$cand" ] && [ -x "$cand" ]; then
        AAPT2_BIN="$cand"
        break
    fi
done
if [ -z "$AAPT2_BIN" ]; then
    echo "找不到 aarch64 版 aapt2。请 pkg install aapt2（Termux 官方包）。"
    exit 1
fi

cat > local.properties <<EOF
# 由 scripts/build-local.sh 自动生成
sdk.dir=$SDK_DIR
android.aapt2FromMavenOverride=$AAPT2_BIN
EOF

echo "== Gradle : $GRADLE_BIN"
echo "== SDK    : $SDK_DIR"
echo "== aapt2  : $AAPT2_BIN"

TASKS="${*:-:app-webview:assembleDebug :app-native:assembleDebug}"

"$GRADLE_BIN" --no-daemon --stacktrace $TASKS

echo
echo "== 产物 =="
find "$REPO_DIR" -name '*.apk' -path '*outputs/apk*' -exec ls -lh {} \;

echo
echo "== 零 native 断言 =="
for apk in $(find "$REPO_DIR" -name '*.apk' -path '*outputs/apk*'); do
    n=$(unzip -l "$apk" | grep -c 'lib/' || true)
    echo "$(basename "$apk"): lib/ 条目数 = $n"
    if [ "$n" -ne 0 ]; then
        echo "  !! 该 APK 含有 native 库，与设计不符"
    fi
done
