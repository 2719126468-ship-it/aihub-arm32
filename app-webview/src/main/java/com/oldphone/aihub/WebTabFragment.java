package com.oldphone.aihub;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

/**
 * 单页签容器：一个 WebView + 进度条 + 错误重试层。
 *
 * 生命周期策略：ViewPager2 用 FragmentStateAdapter，滑出窗口的页签会被销毁，
 * 这里在 onDestroyView 前把 URL 与滚动位置写回 SharedPreferences，
 * 下次重建时恢复 —— 32 位低内存旧机上保持 5 个 WebView 常驻会 OOM。
 */
public class WebTabFragment extends Fragment {

    private static final String ARG_INDEX = "index";
    /** 文件选择回调的 requestCode，必须在 0x1000 以下以避免与库冲突 */
    private static final int REQ_FILE_CHOOSER = 0x0F01;
    private static final int REQ_PERMISSION = 0x0F02;

    private int tabIndex;
    private WebView webView;
    private ProgressBar progressBar;
    private View errorLayer;
    private TextView errorText;
    private ValueCallback<Uri[]> filePathCallback;
    private PermissionRequest pendingPermission;

    private Settings settings;
    private SiteTab tab;
    private boolean desktopUa;
    private String lastUrl;
    private boolean loadedOnce;
    /** 滚动位置是否已恢复过（每个 View 生命周期只恢复一次） */
    private boolean scrollRestored;

    public static WebTabFragment newInstance(int index) {
        WebTabFragment f = new WebTabFragment();
        Bundle b = new Bundle();
        b.putInt(ARG_INDEX, index);
        f.setArguments(b);
        return f;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        tabIndex = getArguments() == null ? 0 : getArguments().getInt(ARG_INDEX, 0);
        if (tabIndex < 0 || tabIndex >= SiteTab.ALL.length) {
            tabIndex = 0;
        }
        tab = SiteTab.ALL[tabIndex];
        settings = new Settings(requireContext());
        desktopUa = settings.isDesktopUa();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_web, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        progressBar = view.findViewById(R.id.progress);
        errorLayer = view.findViewById(R.id.error_layer);
        errorText = view.findViewById(R.id.error_text);
        FrameLayout holder = view.findViewById(R.id.web_holder);

        // 必须用 Activity context。用 getApplicationContext() 建 WebView 会丢掉窗口与主题关联，
        // 部分 ROM 上直接抛 BadTokenException 或主题解析失败（本机 EMUI 系实测闪退）。
        // 生命周期由 onDestroyView 的 destroy() 保证，不会泄漏 Activity。
        webView = new WebView(requireContext());
        holder.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        configureWebView(webView);

        Button retry = view.findViewById(R.id.btn_retry);
        retry.setOnClickListener(v -> {
            errorLayer.setVisibility(View.GONE);
            webView.reload();
        });

        String target = tab.resolveUrl(settings);
        lastUrl = target;
        webView.loadUrl(target);
        loadedOnce = true;
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void configureWebView(WebView wv) {
        WebSettings s = wv.getSettings();

        // ---- 基础能力 ----
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(false);      // window.open 一律在本 WebView 内打开
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setTextZoom(100);

        // ---- 混合内容：旧站点大量 http 子资源，必须放开 ----
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        // ---- UA ----
        if (desktopUa) {
            s.setUserAgentString(Settings.UA_DESKTOP_STRING);
        } else {
            s.setUserAgentString(null); // 交还系统默认移动 UA
        }

        // ---- Cookie：允许第三方 Cookie（登录态经常跨域） ----
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptThirdPartyCookies(wv, true);
        }

        wv.setWebViewClient(new WebViewClient() {

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(view, url);
            }

            @TargetApi(Build.VERSION_CODES.N)
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(view, request.getUrl().toString());
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                lastUrl = url;
                progressBar.setVisibility(View.VISIBLE);
                errorLayer.setVisibility(View.GONE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                lastUrl = url;
                progressBar.setVisibility(View.GONE);
                if (url != null) {
                    settings.setTabUrl(tab.id, url);
                }
                // 恢复滚动位置。
                // 原来的实现有 bug：先调 setScrollY(tab.id, 0) 把存档清掉了，
                // 而 persistState() 里存的又是 webView.getScrollY()，两者互相覆盖，
                // 实际效果是「存了永远读不到」。这里只在真正跑过一次 load 之后恢复一次。
                if (!scrollRestored) {
                    scrollRestored = true;
                    final int y = settings.getScrollY(tab.id);
                    if (y > 0) {
                        view.post(() -> {
                            try {
                                view.scrollTo(0, y);
                            } catch (Throwable ignored) {
                            }
                        });
                    }
                }
            }

            /**
             * 渲染进程崩溃处理。
             *
             * 不重写这个方法的话，渲染进程一死（OOM / 站点脚本把 renderer 打崩），
             * 整个 WebView 变成一块白板，用户只能杀 App。32 位进程地址空间紧张时这是常态。
             * 返回 true 表示「我自己处理了」，系统不会把整个 App 一起干掉。
             */
            @TargetApi(Build.VERSION_CODES.O)
            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                showError("页面渲染进程已退出（" + (detail.didCrash() ? "崩溃" : "被系统回收") + "）\n点重试重新加载");
                try {
                    FrameLayout parent = (FrameLayout) view.getParent();
                    if (parent != null) {
                        parent.removeView(view);
                    }
                } catch (Throwable ignored) {
                }
                view.destroy();
                if (webView == view) {
                    webView = null;
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                                        String failingUrl) {
                showError("加载失败 (" + errorCode + ")\n" + description + "\n" + failingUrl);
            }

            @TargetApi(Build.VERSION_CODES.M)
            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request.isForMainFrame()) {
                    showError("加载失败 (" + error.getErrorCode() + ")\n"
                            + error.getDescription() + "\n" + request.getUrl());
                }
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
                progressBar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                // 允许多选；accept 类型透传给系统选择器
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(Intent.createChooser(intent, "选择文件"), REQ_FILE_CHOOSER);
                    return true;
                } catch (ActivityNotFoundException e) {
                    filePathCallback = null;
                    Toast.makeText(requireContext(), "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }

            @TargetApi(Build.VERSION_CODES.LOLLIPOP)
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                // 摄像头/麦克风：站点直接申请时立刻放行（壳应用无额外授权 UI）
                pendingPermission = request;
                Activity act = getActivity();
                if (act == null) {
                    request.deny();
                    return;
                }
                act.runOnUiThread(() -> {
                    try {
                        request.grant(request.getResources());
                    } catch (Throwable t) {
                        request.deny();
                    } finally {
                        pendingPermission = null;
                    }
                });
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                          android.os.Message resultMsg) {
                // setSupportMultipleWindows(false) 下正常不会走到这里；
                // 万一站点强行弹窗，这里把它变成同 WebView 跳转，避免弹出无地址栏的裸窗口。
                WebView.WebViewTransport transport =
                        (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(view);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                // 标题留给 Activity 的 Tab 文案使用（保持固定中文名，不覆盖）
            }
        });

        // ---- 下载：交给系统 DownloadManager ----
        wv.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            String cookie = Downloads.cookieFor(url);
            long id = Downloads.enqueue(requireContext(), url, userAgent,
                    contentDisposition, mimeType, cookie);
            if (id >= 0) {
                Toast.makeText(requireContext(), "已加入下载队列", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(requireContext(), "下载失败", Toast.LENGTH_SHORT).show();
            }
        });

        wv.setLongClickable(true);
        wv.setHapticFeedbackEnabled(false);
    }

    /**
     * 站内 http(s) 导航留在 WebView；tel/mailto/intent/apk/market 等交给系统。
     *
     * @return true 表示已被本方法处理（WebView 不再加载）
     */
    /**
     * 判断某个 host 是否应留在当前页签的 WebView 里。
     *
     * 规则：与页签默认域同域（含子域）就留下；再白名单放行几类「必须内嵌」的登录/静态域，
     * 其余一律外抛系统浏览器 —— 否则 OAuth 回调会被困死。
     */
    private boolean isInAppHost(String host) {
        String base = tab.hostOf(tab.defaultUrl).toLowerCase();
        if (!base.isEmpty()) {
            // 同域或子域
            if (host.equals(base) || host.endsWith("." + base)) {
                return true;
            }
            // 主域相同（如 www.qianwen.com 与 chat-side.qianwen.com 共享 qianwen.com）
            String root = base.startsWith("www.") ? base.substring(4) : base;
            if (host.equals(root) || host.endsWith("." + root)) {
                return true;
            }
        }
        // 这些域必须内嵌，外抛会导致登录链断掉
        String[] allow = {
                "passport.taobao.com", "login.taobao.com", "login.m.taobao.com",
                "open.weixin.qq.com", "res.wx.qq.com", "wx.qq.com",
                "graph.qq.com", "ptlogin2.qq.com",
                "accounts.google.com", "challenges.cloudflare.com"
        };
        for (String d : allow) {
            if (host.equals(d) || host.endsWith("." + d)) {
                return true;
            }
        }
        return false;
    }

    private boolean handleUrl(WebView view, String url) {
        if (url == null) {
            return false;
        }
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();

        if ("http".equals(scheme) || "https".equals(scheme)) {
            // 放行规则要收窄到「本页签所属域名的同域」或「明确允许的第三方登录域」，
            // 不能像原来那样「只要是 http(s) 就一律吃下」——
            // 那会把支付宝/微信/QQ 的 OAuth 回调全困在 WebView 里，登录永远走不完。
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
            if (host.isEmpty() || isInAppHost(host)) {
                return false;
            }
            // 其它域的 http(s)：先试系统浏览器，失败再退回来内嵌打开
            try {
                Intent out = new Intent(Intent.ACTION_VIEW, uri);
                out.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                requireContext().startActivity(out);
                return true;
            } catch (Throwable t) {
                return false;
            }
        }

        // 非 http(s)：外抛给系统处理（支付宝/微信/应用市场/电话/邮件…）

        // 非 http(s)：外抛给系统处理（支付宝/微信/应用市场/电话/邮件…）
        try {
            Intent intent;
            if ("intent".equals(scheme)) {
                intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            } else {
                intent = new Intent(Intent.ACTION_VIEW, uri);
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            requireContext().startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(requireContext(), "未安装可处理该链接的应用", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(requireContext(), "无法打开链接", Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private void showError(final String msg) {
        progressBar.setVisibility(View.GONE);
        errorLayer.setVisibility(View.VISIBLE);
        errorText.setText(msg);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback == null) {
                return;
            }
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    // ---------------- 供 Activity 调用的操作 ----------------

    /** 页签 id（qianwen / yuanbao / kimi / zhipu / custom），用于偏好存储键 */
    @NonNull
    public String getTabId() {
        return tab.id;
    }

    /** 当前页签的 WebView（可能为 null，比如已销毁） */
    @Nullable
    public WebView getWebView() {
        return webView;
    }

    public WebView requireWebView() {
        return webView;
    }

    /** 刷新（失败页直接重载） */
    public void refresh() {
        if (webView == null) {
            return;
        }
        errorLayer.setVisibility(View.GONE);
        webView.reload();
    }

    /** 切换 UA 并重新加载（UA 变更必须 reload 才生效） */
    public void applyUaMode(boolean desktop) {
        desktopUa = desktop;
        if (webView == null) {
            return;
        }
        if (desktop) {
            webView.getSettings().setUserAgentString(Settings.UA_DESKTOP_STRING);
        } else {
            webView.getSettings().setUserAgentString(null);
        }
        webView.reload();
    }

    /** 重新加载某个 URL（自定义页签改地址后调用） */
    public void loadUrl(String url) {
        if (webView == null) {
            return;
        }
        lastUrl = url;
        webView.loadUrl(url);
    }

    /** 清除本页签 Cookie + 缓存并回首页 */
    public void clearCookieAndReload() {
        CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(null);
        cm.flush();
        if (webView != null) {
            webView.clearCache(true);
            webView.clearHistory();
            webView.clearFormData();
            webView.loadUrl(tab.resolveUrl(settings));
        }
    }

    /** 返回键处理：能回退就回退 */
    public boolean goBackIfPossible() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return false;
    }

    @Override
    public void onPause() {
        super.onPause();
        persistState();
        if (webView != null) {
            webView.onPause();
            webView.pauseTimers();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (webView != null) {
            webView.resumeTimers();
            webView.onResume();
        }
    }

    @Override
    public void onDestroyView() {
        persistState();
        CookieManager.getInstance().flush();
        if (webView != null) {
            FrameLayout parent = (FrameLayout) webView.getParent();
            if (parent != null) {
                parent.removeView(webView);
            }
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.removeAllViews();
            webView.destroy();
            webView = null;
        }
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        super.onDestroyView();
    }

    private void persistState() {
        if (!loadedOnce) {
            return;
        }
        if (lastUrl != null && lastUrl.startsWith("http")) {
            settings.setTabUrl(tab.id, lastUrl);
        }
        if (webView != null) {
            settings.setScrollY(tab.id, webView.getScrollY());
        }
    }

    /** UI 线程延迟执行的小工具（供 Activity 操作 WebView 前确保已布局） */
    void post(Runnable r) {
        new Handler(Looper.getMainLooper()).post(r);
    }
}
