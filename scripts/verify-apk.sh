#!/data/data/com.termux/files/usr/bin/bash
# ============================================================================
# APK 静态校验：ABI 无关性 + 清单特征。
#
# 用法: scripts/verify-apk.sh path/to/app.apk
#
# 校验项：
#   1) ZIP 里没有任何 lib/ 条目（零 native 库 -> 全 ABI 可装）
#   2) aapt2 dump badging 没有 native-code: 行
#   3) 没有 android.hardware.type.watch 之类的 required feature
# ============================================================================
set -uo pipefail

APK="${1:-}"
if [ -z "$APK" ] || [ ! -f "$APK" ]; then
    echo "用法: $0 <apk>"
    exit 2
fi

AAPT2="$(command -v aapt2 || true)"
if [ -z "$AAPT2" ] && [ -n "${PREFIX:-}" ] && [ -x "$PREFIX/bin/aapt2" ]; then
    AAPT2="$PREFIX/bin/aapt2"
fi
if [ -z "$AAPT2" ] && [ -n "${ANDROID_HOME:-}" ] && [ -x "$ANDROID_HOME/build-tools/34.0.0/aapt2" ]; then
    AAPT2="$ANDROID_HOME/build-tools/34.0.0/aapt2"
fi

FAIL=0

echo "=== 1. native 库检查 ==="
LIBN="$(unzip -l "$APK" | grep -c 'lib/' || true)"
echo "lib/ 条目数: $LIBN"
if [ "$LIBN" -ne 0 ]; then
    echo "FAIL: APK 含 native 库"
    unzip -l "$APK" | grep 'lib/' | head -20
    FAIL=1
else
    echo "PASS: 零 native 库，任何 ABI 设备都能安装"
fi

if [ -n "$AAPT2" ]; then
    echo
    echo "=== 2. badging ==="
    BADGING="$("$AAPT2" dump badging "$APK" 2>/dev/null)"
    echo "$BADGING" | grep -E "^(package|sdkVersion|targetSdkVersion|native-code|uses-feature)" || true

    if echo "$BADGING" | grep -q '^native-code'; then
        echo "FAIL: badging 出现 native-code 行"
        FAIL=1
    else
        echo "PASS: badging 无 native-code 行"
    fi

    if echo "$BADGING" | grep -q 'hardware.type.watch'; then
        echo "FAIL: 声明了 watch feature"
        FAIL=1
    else
        echo "PASS: 无 watch feature"
    fi
else
    echo "（缺少 aapt2，跳过 badging 校验）"
fi

echo
if [ "$FAIL" -eq 0 ]; then
    echo "全部校验通过"
else
    echo "校验失败"
fi
exit "$FAIL"
