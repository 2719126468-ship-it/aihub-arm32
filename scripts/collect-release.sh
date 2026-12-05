#!/usr/bin/env bash
# 把各 job 的 APK 收集到 out/，并生成 Release 说明正文。
set -euo pipefail

mkdir -p out
find artifacts -name '*.apk' -exec cp {} out/ \;
ls -la out

cat > out/RELEASE_BODY.md <<'MD'
## 旧机 AI 客户端（armeabi-v7a / Android 8.1）

两个 APK，都**不含任何 native 库**，因此 32 位、64 位设备通吃：

| 文件 | 说明 |
|---|---|
| `app-webview-*-release.apk` | 主交付物。WebView 多站点壳，五个页签：千问 / 元宝 / Kimi / 智谱 / 自定义。minSdk 21 |
| `app-native-*-release.apk` | 原生端。OkHttp + 手写 SSE，直接调接口，minSdk 21 |

### 为什么官方 App 装不上 32 位机

四家官方包的 `lib/` 只有 `arm64-v8a`：

| App | 版本 | .so 数 | ABI |
|---|---|---|---|
| 腾讯元宝 | 2.95.0 | 61 | 仅 arm64-v8a |
| Kimi | 3.2.0 | 24 | 仅 arm64-v8a |
| 智谱清言 | 3.9.0 | 23 | 仅 arm64-v8a |
| 千问 | 7.8.0.3131 | — | 仅 arm64-v8a |

没有源码就重编不出 v7a 机器码，所以只能自建壳。

### 安装

```
adb install -r app-webview-*-release.apk
```

或直接把 APK 拷到手机点击安装（Android 8.1 需允许「未知来源」）。

### 签名

release 包已签名。默认使用仓库内置演示证书（口令 `aihub2026`，别名 `aihub`）。
要换成自己的：在仓库 Settings → Secrets 里配 `RELEASE_KEYSTORE_B64` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS`。
MD
cat out/RELEASE_BODY.md | head -5