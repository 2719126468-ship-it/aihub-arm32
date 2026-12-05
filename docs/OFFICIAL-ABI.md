# 官方 APK 的 ABI 实测（为什么不能直接逆向出 32 位版）

结论先说：四家官方 App 的 `lib/` 只有 `arm64-v8a`。32 位旧机装不上，
不是权限/签名/兼容性问题，而是**根本没有 v7a 机器码**。

## 一、实测数据

方法：拉官方 APK → 解 ZIP 中央目录统计 `lib/<abi>/*.so` → 解二进制 AXML 取 minSdk。

| App | 包名 | 版本 | 体积 | lib/ 里的 ABI | .so 数 | .so 解压大小 | minSdk | targetSdk | dex |
|---|---|---|---|---|---|---|---|---|---|
| 腾讯元宝 | `com.tencent.hunyuan.app.chat` | 2.95.0 | 141.9 MB | **仅 arm64-v8a** | 61 | 236.8 MB | 23 | 36 | 9 |
| Kimi | `com.moonshot.kimichat` | 3.2.0 | 42.2 MB | **仅 arm64-v8a** | 24 | 37.6 MB | 26 | 36 | 3 |
| 智谱清言 | `com.zhipuai.qingyan` | 3.9.0 | 69.1 MB | **仅 arm64-v8a** | 23 | 40.8 MB | 24 | 33 | 3 |
| 千问 | `com.aliyun.tongyi` | 7.8.0.3131 | 143.3 MB | **仅 arm64-v8a** | — | — | 24 | 30 | — |

复现方式：`.github/workflows/harvest.yml`（workflow_dispatch 手动触发），
产出的 report.md 就是 `unzip -l | grep .so` 与 `aapt dump badging` 的原始输出。

## 二、为什么「逆向 + 重编」这条路走不通

1. **61 个 .so（元宝）里是 TFLite / 播放器 / 加密 / WebRTC**，全为 arm64 指令集。
   没有源码就不可能产出 v7a 机器码，反编译 `.so` 得到的是汇编，不是可移植源码。
2. **dex 有 VM 级加固**（`libdexvmp`、`libcovode_number` 一类），Java 方法体大量只是 native 转发，
   Java 层还原了也跑不动 —— 真正的逻辑在 arm64 `.so` 里。
3. **改 ABI 目录没有用**：把 `lib/arm64-v8a/x.so` 拷到 `lib/armeabi-v7a/`，
   安装器会通过（它只看目录名），但 `dlopen` 会在第一条 arm64 指令上崩。
4. 即使只做 Java 层，元宝 9 个 dex + 加固壳，脱壳产物也无法在 32 位 ART 上稳定运行。

## 三、本仓库的做法：不碰 native 层

| 模块 | 做法 | 为什么能上 32 位 |
|---|---|---|
| `app-webview` | WebView 加载四家网页版 | 零 `.so`，Android 对无 native 库的 APK 不做 ABI 过滤 |
| `app-native` | OkHttp + 手写 SSE 直调接口 | 同上，OkHttp 是纯 Java |

CI 里有三条硬断言兜底（`.github/workflows/build.yml`）：

1. `unzip -l <apk> | grep -c ' lib/'` 必须为 0
2. `aapt2 dump badging` 不得出现 `native-code`
3. `minSdk` ≤ 27

任何一条不过就红，所以「32 位旧机一定能装」是机器验证过的，不是口头承诺。

## 四、踩过的坑（下载侧）

- **应用宝 `imtt2.dd.qq.com` 有腾讯 EdgeOne Bot 防护**：返回 987 字节混淆 JS + HTTP 567。
  换 `imtt.dd.qq.com` 节点即直出（`scripts/harvest-yyb.sh` 里做了多节点回落）。
- **应用宝详情页的 apk 链接混着推荐位**：元宝页面的第一个 apk 是 QQ 浏览器。
  必须按 `?fsname=<pkg>_` 精确匹配包名。
- **apkpure / apkmirror / apkcombo / f-droid 在国内网络全超时**，只有 apkeep(apkpure) 在 CI 上偶发可用。