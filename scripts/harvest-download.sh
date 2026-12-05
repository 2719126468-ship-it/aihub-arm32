#!/usr/bin/env bash
# 下载官方 APK。三级回落：apkeep(apkpure) → 应用宝 imtt 节点 → 小米商店。
# 用法: harvest-download.sh <pkg>
set -euo pipefail

PKG="${1:?用法: harvest-download.sh <pkg>}"
mkdir -p apk

echo "=== [1/3] apkeep 走 apkpure"
if python -m pip install --quiet apkeep 2>/dev/null; then
  python -m apkeep -a "$PKG" -d apkpure apk/ || true
fi
ls -la apk || true

if ! ls apk/*.apk >/dev/null 2>&1; then
  echo "=== [2/3] 应用宝 imtt 节点"
  bash scripts/harvest-yyb.sh "$PKG" || true
fi

if ! ls apk/*.apk >/dev/null 2>&1; then
  echo "=== [3/3] 均失败，保留日志供排查"
fi
ls -la apk || true