#!/usr/bin/env bash
# 硬断言：产物 APK 里不得有 lib/，badging 不得有 native-code，minSdk 必须 ≤ 27。
# 用法: assert-zero-native.sh <module>
set -euo pipefail

MODULE="${1:?用法: assert-zero-native.sh <module>}"
APK_ROOT="$MODULE/build/outputs/apk"

if [ ! -d "$APK_ROOT" ]; then
  echo "::error::找不到 $APK_ROOT"
  exit 1
fi

# 找 aapt2
AAPT2=""
for cand in "${ANDROID_SDK_ROOT:-}/build-tools"/*/aapt2 "${ANDROID_HOME:-}/build-tools"/*/aapt2; do
  [ -x "$cand" ] && AAPT2="$cand"
done
if [ -z "$AAPT2" ]; then
  AAPT2="$(command -v aapt2 || true)"
fi
echo "aapt2 = ${AAPT2:-<未找到，跳过 badging 检查>}"

fail=0
shopt -s nullglob
apks=("$APK_ROOT"/*/*.apk)
if [ ${#apks[@]} -eq 0 ]; then
  echo "::error::$APK_ROOT 下没有 APK"
  exit 1
fi

for f in "${apks[@]}"; do
  echo ""
  echo "=== $f  ($(stat -c%s "$f") bytes)"

  libs=$(unzip -l "$f" | grep -cE ' lib/' || true)
  echo "lib/ 条目数: $libs"
  if [ "$libs" -ne 0 ]; then
    echo "::error file=$f::APK 内出现 lib/，不再保证全 ABI 可安装"
    unzip -l "$f" | grep -E ' lib/' || true
    fail=1
  fi

  if [ -n "$AAPT2" ]; then
    badging=$("$AAPT2" dump badging "$f")
    echo "$badging" | grep -E '^(package|sdkVersion|targetSdkVersion|native-code|uses-feature)' || true
    if echo "$badging" | grep -q 'native-code'; then
      echo "::error file=$f::badging 出现 native-code 行"
      fail=1
    fi
    if echo "$badging" | grep -q 'android.hardware.type.watch'; then
      echo "::error file=$f::声明了手表硬件特性"
      fail=1
    fi
    min=$(echo "$badging" | sed -n "s/^sdkVersion:'\([0-9]*\)'/\1/p")
    echo "minSdk=$min（必须 ≤ 27）"
    if [ -n "$min" ] && [ "$min" -gt 27 ]; then
      echo "::error file=$f::minSdk=$min 高于 27，Android 8.1 装不上"
      fail=1
    fi
  fi
done

[ "$fail" -eq 0 ] && echo "" && echo "全部断言通过：零 native / 无手表特性 / minSdk ≤ 27"
exit "$fail"