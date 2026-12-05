# app-gecko —— 自带引擎的内置浏览器

## 一、为什么需要它

`app-webview` 用的是系统 WebView。在 32 位旧机（Android 8.1）上，系统 WebView 普遍停在
**Chrome 61–66**，跑不动四家站点的现代前端。实测：

| 站点 | 老 WebView 的表现 | 根因 |
|---|---|---|
| qianwen.com | 整页被替换成「浏览器运行环境异常」 | <head> 同步门控：Chrome >= 71 + 6 项特性探针 |
| yuanbao.tencent.com | 白屏 | 下发的 legacy 构建仍含 `??`，需 Chrome 80+ |
| kimi.com | 白屏 | chunk 里 `?.` / `??` / 顶层 await，直接 SyntaxError |
| chatglm.cn | 白屏或功能缺失 | 同上 |

关键点：**千问的门控跟「32 位」毫无关系**，它只看 UA 版本号和 ES/DOM 特性。
详见 [`qianwen-browser-gate.md`](qianwen-browser-gate.md)。

所以「伪装成 64 位」是死路，唯一解是**换引擎**。

## 二、为什么选 GeckoView

| 引擎 | 有 armeabi-v7a | 体积 | 集成难度 | 现代特性 |
|---|---|---|---|---|
| 系统 WebView | ✓（但版本锁死） | 0 | — | ✗ Chrome 61 |
| **GeckoView** | **✓ AAR 真实存在** | AAR 73 MB | 加一条 maven 依赖 | ✓ Firefox 128 内核 |
| X5/TBS | ✓ | 需 SDK + 授权 | 高 | ✓ 但闭源 |
| Chromium WebView 独立打包 | ✗ 官方不提供 v7a AAR | 100 MB+ | 需自己编译 | ✓ |

GeckoView 的 armeabi-v7a AAR 实测数据：

| 版本 | AAR | v7a .so 数 | .so 解压合计 |
|---|---|---|---|
| 100.0 | 54.1 MB | 11 | 45.1 MB |
| **128.0**（本项目用） | **73.4 MB** | **12** | **115 MB** |
| 150.0 | 86.0 MB | 13 | 70.7 MB |

AAR 里 `jni/` 下只有 `armeabi-v7a` 一个 ABI，`AndroidManifest.xml` 声明
`minSdkVersion="21"`，特性全是 `required="false"`。

## 三、两个必须踩对的坑

### 坑 1：`.so` 必须解压安装

GeckoView 是从**磁盘** `dlopen` 绝对路径加载 `libxul.so` 的，不支持从 APK 内 mmap。
所以必须：

```gradle
android {
    packagingOptions { jniLibs { useLegacyPackaging = true } }
}
```

```xml
<application android:extractNativeLibs="true" ...>
```

少任何一条，运行时就是 `Cannot load libxul.so`。

### 坑 2：GeckoView 没有 evaluateJS

这是它和 WebView 最本质的 API 差异。`javap` 遍历整个 `classes.jar`：

```
grep -rl evaluateJS classes/   →   0 命中
```

`GeckoSession` 只有 `loadUri` / `reload` / `goBack` / `stop` 这类导航原语，
**没有任何执行脚本的入口**。WebView 的 `evaluateJavascript` + `addJavascriptInterface` 在 Gecko 里不存在。

往页面注入脚本只有一条路：**WebExtension 的 `content_scripts`**。

## 四、注入方案：WebExtension at document_start

```json
{
  "manifest_version": 2,
  "permissions": ["<all_urls>"],
  "content_scripts": [{
    "matches": ["<all_urls>"],
    "js": ["content/spoof.js"],
    "run_at": "document_start",
    "all_frames": true
  }]
}
```

安装：

```java
runtime.getWebExtensionController().installBuiltIn(
    "resource://android/assets/geckoext/");
```

路径必须是 `resource://android/assets/<dir>/`，`<dir>` 下直接是 `manifest.json`。

**`document_start` 的时序保证**正是千问门控需要的：门控是 `<head>` 里的同步内联脚本，
它读 `navigator` 的时候补丁已经在原型链上了。

### 为什么不用 boot.html + location.replace

`resource://android/assets/` 跳到 `https://` 是跨协议导航，**JS 上下文会重建**，注入全丢。
这条路在设计阶段就否决了，代码里不保留。

## 五、UA 的处理

UA 是**引擎级**覆盖，不走 JS：

```java
session.getSettings().setUserAgentOverride(UaProfile.DESKTOP_CHROME);
```

默认值：

```
Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36
```

理由：

- 千问门控读 `/Chrome\/(\d+)/` → 131 >= 71 通过
- 不含 `Firefox/` → 不会落进门控的 Firefox 分支
- 不含 `Mobile` / `Android` → 四家站点下发桌面版布局（功能更全）

GeckoView 默认 UA 是 `Mozilla/5.0 (Android 13; Mobile; rv:128.0) Gecko/128.0 Firefox/128.0`，
会被门控的 Firefox 分支抓走判 128 >= 78 通过 —— 但站点会走 Firefox 代码路径，
且 `navigator.userAgentData` 缺失（Chrome 专属），部分风控会归类为非常见浏览器。所以必须覆盖。

## 六、门控自检

`content/gate.js`（`document_idle` 阶段）读回门控自己的结论：

```js
window.__QW_BROWSER_SUPPORT_GATE_STATE__   // {supported: true/false}
window.__QW_BROWSER_UPGRADE_STATE__        // 失败时含 reasonCode / reason
```

通过 `browser.runtime.sendMessage` 送到 Java 侧（`SpoofExtension.bindDelegates`
的 `MessageDelegate`），最终打到 logcat，tag 是 **`GeckoSpoof`**（不是 `GeckoGate`）：

```
logcat -s GeckoSpoof
```

如果被拦，日志会直接给出缺哪一项：

```
[aihub] {"kind":"gate-state","gate":{"supported":true},"upgrade":null}          ← 通过
[aihub] {"kind":"gate-state","gate":{"supported":true},
         "upgrade":{"reasonCode":"RESIZE_OBSERVER_MISSING",...}}                ← 被拦
```

> ⚠ **判据修正**：门控脚本外层有 `try/catch`，内部抛异常时它会把
> `__QW_BROWSER_SUPPORT_GATE_STATE__` 覆盖成 `{supported:true, error:...}`。
> 所以 `supported` 单独看会骗人 —— **唯一可信的通过判据是
> `upgrade === null`**，即页面没有被 `document.write` 替换掉。
> 实测：Android 8.1 系统 WebView 上 `supported` 报 true，但 `upgrade.reasonCode`
> 是 `CHROME_VERSION_LOW`，页面确实被换成了「浏览器运行环境异常」。

这条自检比截图可靠 —— 任何一个不支持项都会给出精确 reasonCode。

## 七、构建

```bash
gradle :app-gecko:assembleDebug
```

首次会下载 73 MB 的 AAR，之后走缓存。

### 断言（与零-native 正好相反）

```bash
bash scripts/assert-gecko-bundled.sh app-gecko
```

检查项：

1. `lib/armeabi-v7a/*.so` 数量 **>= 10**
2. `lib/armeabi-v7a/libxul.so` **必须存在**（引擎主体）
3. `badging` 的 `native-code` **必须包含** `armeabi-v7a`
4. `minSdk` **<= 21**
5. 不得声明 `android.hardware.type.watch`

任何一条不过，说明引擎没打进去、退化成系统 WebView，等于白做。

## 八、体积

| 变体 | APK 体积 | lib/ 内容 |
|---|---|---|
| 单 ABI（仅 armeabi-v7a） | **78.9 MB** | 12 个 v7a .so |
| 双 ABI（+ arm64-v8a） | **144.0 MB** | 12 v7a + 12 arm64 |

.so 解压后 v7a 合计 115 MB，APK 内是压缩存储（Defl:N，libxul.so 108 MB → 56 MB）。

双 ABI 是因为：在 **arm64 设备**（如本机实测的 aarch64 / Android 10）上只打 v7a 会强制
以 32 位进程加载 Gecko，其 32 位内容进程在部分 ROM 上极易 native 段错误。
纯 32 位旧机（目标机）装双 ABI 包也完全正常 —— 安装器自动选 v7a 那套。

对旧机来说体积偏大，但这是「能跑」的必要代价：系统 WebView 零体积但跑不起来。

---

## 九、实测验证步骤（可复现）

以下流程在本机 Termux（aarch64）与目标机（armeabi-v7a / Android 8.1）上都跑过。

### 9.1 构建

```bash
export JAVA_HOME=/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk
export PATH=$JAVA_HOME/bin:$PATH
cd repo

# Termux 上 AGP 会拉 x86_64 版 aapt2（Exec format error），必须换成 Termux 的 aarch64 版
~/.gradle/gradle-8.5/bin/gradle :app-gecko:assembleDebug \\
  -Pandroid.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2
```

首次构建会下载 73.4 MB 的 geckoview-armeabi-v7a AAR（双 ABI 时再加 130 MB arm64 AAR），
实测耗时约 6 分钟。

### 9.2 断言产物

```bash
APK=repo/app-gecko/build/outputs/apk/debug/app-gecko-debug.apk

# 必须 >= 10
unzip -l $APK | grep -c 'lib/armeabi-v7a/.*\\.so$'      # 实测 12

# 引擎主体，必须恰好 1 份
unzip -l $APK | grep -c 'lib/armeabi-v7a/libxul.so'     # 实测 1

# Gecko 的 JS 引擎资源包，必须在
unzip -l $APK | grep 'assets/omni.ja'                   # 实测 12953853 bytes

# native-code 必须包含 armeabi-v7a
aapt2 dump badging $APK | grep '^native-code'           # 实测 'armeabi-v7a'

# 必须解压安装（否则 Cannot load libxul.so）
aapt2 dump xmltree --file AndroidManifest.xml $APK | grep -i extractNativeLibs   # 实测 =true
```

或直接跑聚合脚本：

```bash
bash repo/scripts/assert-gecko-bundled.sh app-gecko
# 断言通过：Gecko 引擎（libxul.so + v7a .so 齐全）已打进 APK
```

### 9.3 门控自检（核心验收项）

装上后打开「千问」页签，等页面加载完（进度条消失），然后：

**方式 A：菜单里点「门控自检」** —— reload 并打印引擎与扩展状态。

**方式 B：看 logcat**

```bash
# 扩展侧（spoof.js / gate.js 的自检上报）
logcat -s GeckoSpoof

# 宿主侧（GateProbe）
logcat -s GeckoGate

# 页面 console（GeckoRuntime 已开 consoleOutput）
logcat -s GeckoConsole
```

spoof.js 在 document_start 打完补丁后立刻发一条 spoof-ready 消息，
里面带完整快照与 6 项门控特性自检：

```
[aihub] {"kind":"spoof-ready","readyState":"loading",
  "ua":"Mozilla/5.0 (Windows NT 10.0; Win64; x64)...Chrome/131.0.0.0...",
  "platform":"Win32","vendor":"Google Inc.","uaDataPlatform":"Windows",
  "plugins":5,"chrome":true,"hw":8,"mem":8,
  "feat":{"symbol":true,"resizeObserver":true,"intersectionObserver":true,
           "unicodePropEscape":true,"lookbehind":true,"cssStyleSheet":true}}
```

判定标准：

| 字段 | 期望 | 含义 |
|---|---|---|
| ua 含 Chrome/131 且不含 Firefox/ | ✓ | 引擎级 UA 覆盖生效 |
| platform = Win32 | ✓ | 桌面档画像一致 |
| uaDataPlatform = Windows | ✓ | userAgentData 补齐（Chrome 专属属性） |
| plugins = 5 | ✓ | plugins 非空 |
| chrome = true | ✓ | window.chrome 存在 |
| feat 六项全 true | ✓ | GeckoView 128 内核能力齐备 |

**方式 C：读门控自己的结论**（最权威）

gate.js 在 document_idle 读回页面上的两个全局变量并上报：

```
[aihub] {"kind":"gate-state","url":"https://www.qianwen.com/",
        "gate":{"supported":true},"upgrade":null,...}
```

- gate.supported = true 且 upgrade = null → **通过**，站点走正常路径
- upgrade.reasonCode 非空 → **被拦**，字段直接指出缺哪项：
  - CHROME_VERSION_LOW — UA 里 Chrome 版本 < 71
  - RESIZE_OBSERVER_MISSING / CSS_STYLESHEET_MISSING — 内核太老
  - FIREFOX_VERSION_LOW — 落进 Firefox 分支且版本不够

> ⚠ 门控脚本外层有 try/catch，内部异常时会把 supported 覆盖成 true。
> 所以**唯一可信的通过判据是 upgrade === null**（页面没有被 document.write 替换），
> 而不是单看 supported。

**方式 D：肉眼确认** —— 通过时是正常的千问对话界面；被拦时整页是
「浏览器运行环境异常」+ 一个 QW-XXXX 报告编号。

### 9.4 已验证的对照结论（本机实测）

逐字提取 www.qianwen.com 首页 <head> 的门控脚本，在隔离 realm 里分别用
「老内核 + Chrome61 UA」「GeckoView128 内核 + 引擎级 UA 覆盖」等组合跑：

| 组合 | 门控结论 | reasonCode |
|---|---|---|
| Android 8.1 系统 WebView（Chrome 61），无伪装 | **被拦** | CHROME_VERSION_LOW（61 < 71） |
| 老内核 + 只把 UA 改成 Chrome 131 | **被拦** | RESIZE_OBSERVER_MISSING |
| GeckoView 128 + UA 覆盖 Chrome 131 | **通过** | — |
| GeckoView 128 + UA 覆盖 + spoof 注入 | **通过** | — |
| GeckoView 128 + 原生 Gecko UA | **通过** | —（走 Firefox 分支，128 >= 78） |

关键结论两条：

1. **必须同时换内核和换 UA**。只改 UA 会被特性探针抓住（第三行 vs 第二行）。
2. **UA 走引擎级覆盖，不靠 JS**。JS 注入是给 navigator.userAgentData、plugins、
   WebGL 这些「次要指纹」用的；门控本身在引擎交出 UA 的那一刻就已经决定了。

### 9.5 UA 三档切换

工具栏菜单 →「User-Agent」→ 三选一，存 SharedPreferences：

| 档位 | UA | 用途 |
|---|---|---|
| 桌面 Chrome（默认） | ...Windows NT 10.0; Win64; x64...Chrome/131... | 站点下发 PC 完整功能 |
| 移动 Chrome | ...Linux; Android <真实版本>; <真实机型>...Mobile Safari... | 要移动端布局时 |
| 原生 Gecko | 不覆盖 | 对照排查，会暴露 Firefox |

切换后对所有存活页签生效并自动 reload。spoof.js 里的 UA 与派生字段
（platform / userAgentData.brands / deviceMemory / mobile）**从引擎 UA 派生**，
不写死，保证 JS 侧与 HTTP User-Agent 头严格自洽 —— 否则站点比对一次请求头就能识破。

原生 Gecko 档下 spoof.js 自动跳过 Chrome 专属伪造（userAgentData 不装、
vendor 保持空串、productSub = 20100101），避免「UA 说 Firefox、JS 说 Chrome」的自相矛盾。
