#!/usr/bin/env bash
# CI 里准备 Android SDK。
#
# 为什么不用 android-actions/setup-android@v3：
# 它会执行 `sdkmanager tools`，而新版 cmdline-tools 已移除 `tools` 包，
# 结果是 "Warning: Failed to find package 'tools'" 后 exit 1（实测日志 47492786546）。
# ubuntu-latest runner 自带完整 SDK，直接用它即可。
set -euo pipefail

SDK_ROOT="${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}"
if [ ! -d "$SDK_ROOT" ]; then
  echo "::error::找不到 Android SDK：$SDK_ROOT"
  exit 1
fi

echo "ANDROID_SDK_ROOT=$SDK_ROOT" >> "$GITHUB_ENV"
echo "ANDROID_HOME=$SDK_ROOT" >> "$GITHUB_ENV"
echo "$SDK_ROOT/platform-tools" >> "$GITHUB_PATH"

ls "$SDK_ROOT"

SDKMGR=""
for c in "$SDK_ROOT"/cmdline-tools/*/bin/sdkmanager; do
  [ -x "$c" ] && SDKMGR="$c"
done

if [ -n "$SDKMGR" ]; then
  echo "sdkmanager = $SDKMGR"
  yes | "$SDKMGR" --licenses > /dev/null 2>&1 || true
  "$SDKMGR" "platform-tools" "platforms;android-34" "build-tools;34.0.0" 2>&1 | tail -5 || true
fi

echo "sdk.dir=$SDK_ROOT" > local.properties
echo "build-tools:"
ls "$SDK_ROOT/build-tools" || true
echo "platforms:"
ls "$SDK_ROOT/platforms" || true