#!/usr/bin/env bash
# 从应用宝详情页解析目标包自己的 APK 直链并下载。
#
# 要点：
#   1) 页面里的 apk 链接带 ?fsname=<pkg>_<ver>.apk，必须按 pkg 精确匹配，
#      否则会拿到推荐位里的其它 App（实测踩过：元宝页面下载到的是 QQ 浏览器）。
#   2) imtt2.dd.qq.com 有腾讯 EdgeOne Bot 防护，返回 987 字节混淆 JS + HTTP 567；
#      换 imtt.dd.qq.com 节点即可直出。
set -euo pipefail

PKG="${1:?用法: harvest-yyb.sh <pkg>}"
UA='Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Mobile Safari/537.36'

html=$(curl -sSL --max-time 60 -A "$UA" "https://android.myapp.com/myapp/detail.htm?apkName=$PKG")

url=$(printf '%s' "$html" \
  | grep -oE 'https?://[^"'\''<> ]+\.apk\?fsname=[^"'\''<> ]+' \
  | grep "fsname=${PKG}_" \
  | head -1 || true)

if [ -z "$url" ]; then
  echo "未从详情页解析到 $PKG 的直链"
  exit 0
fi

echo "直链: $url"

dl() {
  curl -fSL --max-time 900 -A "$UA" -H 'Referer: https://a.app.qq.com/' -o "apk/$PKG.apk" "$1"
}

if ! dl "$url"; then
  echo "imtt2 节点失败，换 imtt.dd.qq.com"
  alt=$(printf '%s' "$url" | sed 's#//imtt2\.dd\.qq\.com#//imtt.dd.qq.com#')
  dl "$alt" || true
fi

mkdir -p apk
if [ -f "apk/$PKG.apk" ]; then
  magic=$(head -c2 "apk/$PKG.apk" | od -An -tx1 | tr -d ' \n')
  echo "magic=$magic size=$(stat -c%s "apk/$PKG.apk")"
  if [ "$magic" != "504b" ]; then
    echo "不是 ZIP，丢弃（很可能是 Bot 挑战页）"
    mv "apk/$PKG.apk" "apk/$PKG.rejected.html" || true
  fi
fi