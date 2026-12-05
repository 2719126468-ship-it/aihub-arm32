#!/usr/bin/env bash
# app-gecko 的反向断言：必须**带** native 库，而且必须是 armeabi-v7a。
#
# 与 assert-zero-native.sh 正好相反：那边要求 lib/ 为空（零 native 壳），
# 这边要求 lib/armeabi-v7a/ 下有足够多的 .so（自带引擎）。
# 弄反了就会得到一个「表面上能装、实际退化回 Chrome 61 系统 WebView」的假货。
#
# 用法: assert-gecko-bundled.sh <module>
set -euo pipefail

MODULE="${1:?用法: assert-gecko-bundled.sh <module>}"
APK_ROOT="$MODULE/build/outputs/apk"
MIN_SO=${MIN_SO:-10}

if [ ! -d "$APK_ROOT" ]; then
  echo "::error::找不到 $APK_ROOT"
  exit 1
fi

PY="$(command -v python3 || true)"
axml_probe="$(cd "$(dirname "$0")" && pwd)/apk_min_sdk.py"
if [ -z "$PY" ] || [ ! -f "$axml_probe" ]; then
  echo "::warning::缺 python3 或 scripts/apk_min_sdk.py，minSdk 检查跳过"
  PY=""
  axml_probe=""
fi
AAPT2=""
for cand in "${ANDROID_SDK_ROOT:-}/build-tools"/*/aapt2 "${ANDROID_HOME:-}/build-tools"/*/aapt2; do
  # Termux(aarch64) 上 SDK 里带的是 linux-x86_64 版，直接跑会 Exec format error，
  # 所以这里先试探一下能不能执行，不能就跳过（badging 检查降级为跳过，不影响 .so 断言）。
  if [ -x "$cand" ] && "$cand" version >/dev/null 2>&1; then AAPT2="$cand"; fi
done
if [ -z "$AAPT2" ]; then
  c="$(command -v aapt2 || true)"
  if [ -n "$c" ] && "$c" version >/dev/null 2>&1; then AAPT2="$c"; fi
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

  v7a_so=$(unzip -l "$f" | grep -cE ' lib/armeabi-v7a/[^/]+\.so$' || true)
  any_so=$(unzip -l "$f" | grep -cE ' lib/[^/]+/[^/]+\.so$' || true)
  echo "lib/armeabi-v7a/*.so = $v7a_so（要求 >= $MIN_SO）"
  echo "lib/*/*.so 总数      = $any_so"

  if [ "$v7a_so" -lt "$MIN_SO" ]; then
    echo "::error file=$f::armeabi-v7a 下只有 $v7a_so 个 .so，少于 $MIN_SO"
    echo "这通常意味着 GeckoView 依赖没解析成功，或者 ABI 过滤把它裁掉了。"
    unzip -l "$f" | grep ' lib/' || true
    fail=1
  fi

  # 32 位旧机上如果还混进 arm64 库，APK 体积翻倍但一点用没有
  arm64_so=$(unzip -l "$f" | grep -cE ' lib/arm64-v8a/[^/]+\.so$' || true)
  if [ "$arm64_so" -gt 0 ]; then
    echo "::warning file=$f::混入了 $arm64_so 个 arm64-v8a .so，旧机用不到，白增体积"
  fi

  # 关键：libxul.so 是 Gecko 的引擎主体，缺了就等于没打引擎
  # 注意：不能写 unzip -l | grep -q——set -o pipefail 下 grep -q 提前退出会让 unzip 收到 SIGPIPE，
  # 整条管道被判为失败，误报「缺少 libxul.so」。实测踩过。
  xul_line=$(unzip -l "$f" | grep ' lib/armeabi-v7a/libxul\.so$' || true)
  if [ -z "$xul_line" ]; then
    echo "::error file=$f::缺少 lib/armeabi-v7a/libxul.so —— Gecko 引擎主体不在包里"
    fail=1
  else
    size=$(echo "$xul_line" | awk '{print $1}')
    echo "libxul.so = $size bytes（压缩后）"
  fi

  if [ -n "$AAPT2" ]; then
    badging=$("$AAPT2" dump badging "$f")
    echo "$badging" | grep -E '^(package|sdkVersion|targetSdkVersion|native-code|uses-feature)' || true

    if ! echo "$badging" | grep -q "native-code:.*armeabi-v7a"; then
      echo "::error file=$f::badging 的 native-code 不含 armeabi-v7a"
      fail=1
    fi

    # aapt2 dump badging 不输出 sdkVersion 行（那是老 aapt 的行为），
    # 所以 minSdk 直接从 APK 里的二进制 manifest 解，用仓库自带的 axml 解析器。
    min=""
    if [ -n "$PY" ]; then min=$("$PY" "$axml_probe" "$f" 2>/dev/null | sed -n "s/^minSdk=//p"); fi
    echo "minSdk=$min（要求 <= 21）"
    if [ -n "$min" ] && [ "$min" -gt 21 ]; then
      echo "::error file=$f::minSdk=$min 高于 21，Android 5/8.1 装不上"
      fail=1
    fi

    if echo "$badging" | grep -q 'android.hardware.type.watch'; then
      echo "::error file=$f::声明了手表硬件特性"
      fail=1
    fi
  fi
done

[ "$fail" -eq 0 ] && echo "" && echo "断言通过：Gecko 引擎（libxul.so + v7a .so 齐全）已打进 APK"
exit "$fail"