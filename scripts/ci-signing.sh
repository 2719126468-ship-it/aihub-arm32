#!/usr/bin/env bash
# 在 CI 里准备 release 签名证书。
# 优先 secrets：RELEASE_KEYSTORE_B64 / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS
# 回落仓库内置演示证书 signing/demo-keystore.b64（口令 aihub2026，别名 aihub）
set -euo pipefail

KS_DIR="${RUNNER_TEMP:-/tmp}/sign"
mkdir -p "$KS_DIR"

if [ -n "${KS_B64_SECRET:-}" ]; then
  printf '%s' "$KS_B64_SECRET" | base64 -d > "$KS_DIR/release.keystore"
  STORE_PASS="${KS_PASS_SECRET:?secrets.RELEASE_STORE_PASSWORD 未设置}"
  ALIAS="${KS_ALIAS_SECRET:-aihub}"
  echo "使用 secrets 里的签名证书"
else
  base64 -d signing/demo-keystore.b64 > "$KS_DIR/release.keystore"
  STORE_PASS='aihub2026'
  ALIAS='aihub'
  echo "使用仓库内置演示签名证书（口令 aihub2026 / 别名 aihub）"
fi

keytool -list -keystore "$KS_DIR/release.keystore" -storepass "$STORE_PASS" | tail -3

GITHUB_ENV="${GITHUB_ENV:-/dev/null}"
{
  echo "RELEASE_STORE_FILE=$KS_DIR/release.keystore"
  echo "RELEASE_STORE_PASSWORD=$STORE_PASS"
  echo "RELEASE_KEY_ALIAS=$ALIAS"
  echo "RELEASE_KEY_PASSWORD=$STORE_PASS"
} >> "$GITHUB_ENV"