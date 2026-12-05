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

通过 `runtime.sendMessage` 送到 Java 侧（`GateProbe`），最终打到 logcat：

```
adb logcat -s GeckoGate
```

如果 `supported=false`，日志会直接给出缺哪一项，例如：

```
reasonCode=CHROME_VERSION_LOW  reason=chrome less than 71 (61.0)
```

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

预期 APK 约 **70–90 MB**（v7a `.so` 解压 115 MB，APK 内是压缩存储）。
对旧机来说偏大，但这是「能跑」的必要代价 —— 系统 WebView 为零体积但跑不起来。