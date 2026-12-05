# aihub-arm32 — 旧机（armeabi-v7a / Android 8.1）可用的 AI 客户端

千问、腾讯元宝、Kimi、智谱清言四家官方 App 的安装包**只有 arm64-v8a**。
32 位旧机（armeabi-v7a + Android 8.1）连安装器这一关都过不去 —— 这不是配置问题，
是根本没有对应的 `.so` 机器码。本仓库用两条**零 native 库**的路线绕开它。

## 一、官方包到底缺什么（实测数据）

解 ZIP 中央目录统计 `lib/<abi>/*.so`，不是猜的：

| App | 包名 | 版本 | lib/ 里只有 | .so 数 | .so 解压总大小 | minSdk |
|---|---|---|---|---|---|---|
| 腾讯元宝 | `com.tencent.hunyuan.app.chat` | 2.95.0 | `arm64-v8a` | 61 | 236.8 MB | 23 |
| Kimi | `com.moonshot.kimichat` | 3.2.0 | `arm64-v8a` | 24 | 37.6 MB | 26 |
| 智谱清言 | `com.zhipuai.qingyan` | 3.9.0 | `arm64-v8a` | 23 | 40.8 MB | 24 |
| 千问 | `com.aliyun.tongyi` | 7.8.0.3131 | `arm64-v8a` | — | — | 24 |

结论三条：

1. 元宝 61 个 `.so` 里含 TFLite、播放器、加密、WebRTC，全是 arm64 机器码。**没有源码就重编不出 v7a**。
2. dex 有 VM 级加固（含 `libdexvmp` 一类），反编译出来的 Java 方法体大量只是 native 转发，还原了也跑不动。
3. 把 arm64 `.so` 改名塞进 `lib/armeabi-v7a/`，安装器会通过，但 `dlopen` 立刻崩在指令集上。

所以本仓库不碰官方 APK 的 native 层，改走下面两条路。

取证数据与复现步骤见 [`docs/OFFICIAL-ABI.md`](docs/OFFICIAL-ABI.md)（含 CI 里可复现的 harvest job）。

## 二、两个产出

| 模块 | 性质 | minSdk | native 库 | 32 位可装 |
|---|---|---|---|---|
| **`app-webview`** | WebView 多站点壳（主交付物） | 21 | 无 | 是 |
| **`app-native`** | OkHttp + 手写 SSE 原生对话端 | 21 | 无 | 是 |

两个 APK 的 `lib/` 目录都是空的。Android 对无 native 库的 APK 不做 ABI 过滤，
所以 armeabi-v7a / arm64-v8a / x86 全都能装、都能跑。

### app-webview（推荐先用这个）

五个页签：千问 / 元宝 / Kimi / 智谱 / 自定义。每个页签一个 WebView，实测要点：

- `setJavaScriptEnabled(true)` + `setDomStorageEnabled(true)` + `setDatabaseEnabled(true)` —— 三家都强依赖 localStorage
- `setSupportMultipleWindows(false)` —— 站点大量 `window.open`，否则会弹出无地址栏裸窗口
- `setMixedContentMode(ALWAYS_ALLOW)` —— 旧站点的 http 子资源
- `CookieManager.setAcceptThirdPartyCookies(true)` + `flush()` —— 登录态跨域
- `setDownloadListener` → 系统 `DownloadManager` 落 `/sdcard/Download/`
- `WebView.setDataDirectorySuffix()`（API 28+）—— 防多进程数据目录崩溃
- 非本站 scheme（`tel` / `mailto` / `intent` / `market`）外抛给系统 Intent
- `ViewPager2.setOffscreenPageLimit(1)` —— 32 位进程内存吃紧，5 个 WebView 常驻会 OOM

### app-native（可选，需要 Cookie/Token）

纯 Java 的 OkHttp 客户端，手写 SSE 解析（不依赖 okhttp-sse）。
四家 provider 的接口规范见 [`docs/api/`](docs/api/)。

## 三、安装

```bash
adb install -r app-webview-release.apk
```

或把 APK 拷进手机点安装。Android 8.1 需在设置里允许「未知来源」。

## 四、自己构建

### 本地（已装 Android SDK）

```bash
gradle :app-webview:assembleRelease
```

仓库里没有 `gradlew` / `gradle-wrapper.jar`，本地请直接用系统 `gradle`（8.7+）。
CI 侧由 `gradle/actions/setup-gradle` 装 8.7，不依赖 wrapper。

### 本地（Termux，无 SDK）

```bash
pkg install openjdk-17 gradle
# 仍需要 Android SDK：sdkmanager "platforms;android-34" "build-tools;34.0.0"
gradle :app-webview:assembleDebug
```

没有 SDK 时至少可以做静态校验：

```bash
bash scripts/assert-zero-native.sh app-webview   # 需要已构建的 APK
```

### GitHub Actions

推到 `main` 即自动构建（[`.github/workflows/build.yml`](.github/workflows/build.yml)），产物在 Actions artifact 与 Release 页。

流水线里有三条硬断言，任何一条不过就红：

1. `unzip -l <apk> | grep -c ' lib/'` 必须为 0
2. `aapt2 dump badging` 输出里不得出现 `native-code` 行
3. `minSdk` ≤ 27（否则 Android 8.1 装不上）

这三条就是「32 位旧机一定能装」的机器可验证保证，不是口头承诺。

## 五、签名

release 包默认用仓库内置的演示证书签名（`signing/demo-keystore.b64`，口令 `aihub2026`，别名 `aihub`）。
这样任何人 clone 下来都能产出**可直接安装**的 release APK。

换成自己的证书：仓库 Settings → Secrets and variables → Actions，加三个：

| Secret | 内容 |
|---|---|
| `RELEASE_KEYSTORE_B64` | `base64 -w0 your.keystore` |
| `RELEASE_STORE_PASSWORD` | keystore 口令 |
| `RELEASE_KEY_ALIAS` | 别名 |

本地自签：

```bash
keytool -genkeypair -v -keystore my.keystore -storepass 你的口令 -keypass 你的口令 \
  -alias aihub -keyalg RSA -keysize 2048 -validity 10950 -dname "CN=aihub"
apksigner sign --ks my.keystore --ks-pass pass:你的口令 --out signed.apk app-webview-release.apk
```

## 六、接自建反代

`app-webview` 的第五个页签「自定义」可以直接填任意 URL，包括你自己搭的反代：

```
https://your-proxy.example.com/qianwen/
https://your-proxy.example.com/yuanbao/
```

反代要做的三件事（否则站点会判定异常）：

1. 透传 `Cookie` / `Set-Cookie`（`proxy_cookie_domain` 或 Nginx 默认行为）
2. 重写 `Origin` / `Referer` 回到官方域名
3. 保留 `text/event-stream` 不缓冲：`proxy_buffering off;` + `X-Accel-Buffering: no`

`app-native` 侧改 `SettingsActivity` 里的 baseURL 指向同一反代即可。

## 七、目录

```
repo/
├── app-webview/          主交付物：WebView 壳
├── app-native/           次交付物：OkHttp + SSE
├── docs/api/             四家 Web 接口逆向规范
├── scripts/              CI 用的签名 / 断言 / 取证脚本
├── signing/              演示签名证书（base64）
└── .github/workflows/
    ├── build.yml         构建 + 三条零-native 断言 + Release
    └── harvest.yml       取证：实测官方包 ABI
```

## 八、已经踩过的坑

- **应用宝 `imtt2.dd.qq.com` 有腾讯 EdgeOne Bot 防护**：返回 987 字节混淆 JS + HTTP 567。换 `imtt.dd.qq.com` 节点即直出。
- **应用宝详情页的 APK 链接混着推荐位**：元宝页面里第一个 apk 是 QQ 浏览器。必须按 `?fsname=<pkg>_` 精确匹配包名。
- **apkpure / apkmirror / apkcombo / f-droid 在国内网络全超时**，所以取证脚本首选 apkeep(apkpure)，回落应用宝。
- **`jarsigner` 重签前必须先删 `META-INF/MANIFEST.MF`**，否则报 `invalid SHA-256 signature file digest`。