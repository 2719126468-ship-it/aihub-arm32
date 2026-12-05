#!/usr/bin/env bash
# 生成 ABI 取证报告 report.md。
# 用法: harvest-report.sh <name> <pkg>
set -euo pipefail

NAME="${1:?}"
PKG="${2:?}"

{
  echo "# $NAME ($PKG)"
  echo ""
  echo "采集时间: $(date -u '+%Y-%m-%dT%H:%M:%SZ')"
  echo ""
} > report.md

found=0
shopt -s nullglob
for f in apk/*.apk; do
  found=1
  {
    echo "## $(basename "$f")  $(stat -c%s "$f") bytes"
    echo ''
    echo '```'
  } >> report.md

  if unzip -l "$f" >/dev/null 2>&1; then
    abis=$(unzip -l "$f" | awk '{print $4}' | grep -oE '^lib/[^/]+/' | sort -u | tr '\n' ' ')
    so_count=$(unzip -l "$f" | grep -c '\.so$' || true)
    so_bytes=$(unzip -l "$f" | grep '\.so$' | awk '{s+=$1} END {print s+0}')
    {
      echo "ABI: ${abis:-<无 native 库>}"
      echo ".so 数量: $so_count"
      echo ".so 解压大小: $so_bytes bytes"
    } >> report.md
  else
    echo "不是合法 ZIP（可能是下载页/挑战页）" >> report.md
  fi

  aapt dump badging "$f" 2>/dev/null \
    | grep -E '^(package|sdkVersion|targetSdkVersion|native-code)' >> report.md || true

  echo '```' >> report.md
  echo '' >> report.md
done

if [ "$found" = 0 ]; then
  echo "未下载到任何 APK（下载源不可达或包名变更）" >> report.md
fi

cat report.md