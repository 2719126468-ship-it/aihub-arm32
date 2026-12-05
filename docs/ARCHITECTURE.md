# 架构说明

## 模块划分

```
repo/
├── app-webview/   主交付物，纯 Java WebView 多站点壳，minSdk 21，零 native
├── app-native/    次交付物，OkHttp + 手写 SSE 原生对话客户端，版本 0.1.0-alpha
├── scripts/       本机构建与 APK 校验脚本
└── docs/          接口契约与架构说明
```

两个模块互不依赖，各自 `build.gradle` 独立，任一模块编译失败不影响另一个模块的产物。

## app-webview

```
MainActivity (AppCompatActivity)
  ├── Toolbar       刷新 / UA 切换 / 清 Cookie / 下载管理 / 改自定义地址
  ├── TabLayout     五个页签：千问 / 元宝 / Kimi / 智谱 / 自定义
  └── ViewPager2
        └── FragmentStateAdapter → WebTabFragment × 5
              └── WebView（每个页签一个）
```

关键设计：

- **FragmentStateAdapter 而非 FragmentPagerAdapter**：滑出窗口的页签会被回收，
  32 位旧机（Java 堆上限往往只有 128~192MB）同时常驻 5 个 WebView 会直接 OOM。
  `setOffscreenPageLimit(1)` 再压一层。
- **WebView 用 Application Context 创建**，手动 addView 到布局里：
  避免持有一个 Activity context 导致的泄漏，也方便 `onDestroyView` 里彻底 destroy。
- **状态回写**：`onPause` 与 `onDestroyView` 都把当前 URL 与 scrollY 写进
  SharedPreferences，重建时恢复。
- **Cookie**：`CookieManager.setAcceptThirdPartyCookies(webView, true)` 是按 WebView 实例配置的，
  必须在每个 WebView 上单独设；`flush()` 在 `onPause`/`onDestroy` 调用，保证进程被杀也不丢登录态。
- **file chooser**：`WebChromeClient.onShowFileChooser` → `startActivityForResult`
  → `onActivityResult` 回填 `ValueCallback<Uri[]>`。
- **权限**：`onPermissionRequest` 直接 grant（麦克风/摄像头），壳应用不做二次确认 UI。
- **window.open**：`setSupportMultipleWindows(false)` + `onCreateWindow` 兜底把
  WebViewTransport 指回同一个 WebView。
- **非 http(s) scheme**：`tel/mailto/intent/market` 用 Intent 外抛；`intent://`
  用 `Intent.parseUri(..., URI_INTENT_SCHEME)` 解析。
- **下载**：`setDownloadListener` → 系统 `DownloadManager` → 公共 Download 目录，
  Cookie 一并带上，保证带鉴权的下载能过。
- **多进程崩溃**：`HubApp.onCreate` 里 API 28+ 调 `WebView.setDataDirectorySuffix("aihub_web")`。

## app-native

```
ChatClient（OkHttp 4.12 + 手写 SseParser）
   ├── Providers.buildRequestBody   →  各家请求体差异
   ├── Providers.extractDelta       →  各家增量字段差异
   └── 回调统一切主线程（Handler(Looper.getMainLooper())）
```

状态机：

```
IDLE ──send()──> STREAMING ──onComplete/onError──> IDLE
                     │
                     └──cancel()──> onCancelled ──> IDLE
```

- `streaming` 期间发送按钮变成「停止」（`ic_delete`），避免并发请求。
- 停止用 `Call.cancel()`，行循环里每读一行再检查一次 `cancelled` 标志。
- 不使用 OkHttp 的 SSE `EventSource`，因为需要手工控制"每帧提取增量 + 取消"的时机。

## 零 native 库保证

1. 两个模块都没有 `externalNativeBuild` / `ndkVersion` / `jni` 目录。
2. 依赖全部是纯 Java / 纯 class 的 AAR：AppCompat、Material、RecyclerView、ViewPager2、OkHttp。
3. `scripts/verify-apk.sh` 与 CI 都对产物做 `unzip -l | grep -c 'lib/'` 必须为 0 的断言。
4. `aapt2 dump badging` 输出不含 `native-code` 行 —— 这是 Android 侧判断
   "此 APK 是否 ABI 受限"的直接依据。

## 清单里刻意不做的事

- 不声明任何 `android:required="true"` 的 `uses-feature`
  （尤其不声明 `android.hardware.type.watch`，否则手表/部分 ROM 直接拒装）。
- 不声明 `<uses-sdk tools:overrideLibrary>`。
- 不设 `android:extractNativeLibs`（无 native 库，无意义）。
