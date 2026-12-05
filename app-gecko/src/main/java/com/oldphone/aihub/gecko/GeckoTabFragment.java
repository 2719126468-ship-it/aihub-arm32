package com.oldphone.aihub.gecko;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;
import org.mozilla.geckoview.WebResponse;

import java.util.List;

/**
 * 一个页签的 GeckoView 承载。
 *
 * 生命周期铁律（与 WebView 差异最大的地方）：
 *   onViewCreated → session = new GeckoSession(settings); session.open(runtime);
 *                   geckoView.setSession(session)
 *   onStart       → session.setActive(true)    恢复渲染与计时器
 *   onStop        → session.setActive(false)   暂停渲染，省电省内存
 *   onDestroyView → geckoView.releaseSession(); session.close()
 *
 * close() 之后 session 对象**不可复用**，必须重建。
 * ViewPager2 的 FragmentStateAdapter 会销毁离屏页，所以这里完整重建，
 * 这也是 32 位机上 setOffscreenPageLimit 只能给 1 的原因。
 */
public class GeckoTabFragment extends Fragment {

    private static final String TAG = "GeckoTab";
    private static final String ARG_POSITION = "position";

    private GeckoView geckoView;
    private ProgressBar progress;
    private View errorLayer;
    private TextView errorText;

    private GeckoSession session;
    private SiteTab tab;
    private Settings settings;

    /** 还在加载 / 将要加载的地址，用于重试 */
    private String pendingUrl;
    /** 当前实际地址（GeckoSession 没有 getCurrentUri，只能靠 onLocationChange 追踪） */
    private String lastLocation;
    private boolean canGoBack;
    /** 保留引用，onActivityResult 回填文件选择结果要用 */
    private GeckoTabPromptDelegate promptDelegate;

    public static GeckoTabFragment newInstance(int position) {
        GeckoTabFragment f = new GeckoTabFragment();
        Bundle args = new Bundle();
        args.putInt(ARG_POSITION, position);
        f.setArguments(args);
        return f;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_gecko, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        int position = getArguments() == null ? 0 : getArguments().getInt(ARG_POSITION, 0);
        tab = SiteTab.of(position);
        settings = new Settings(requireContext());

        geckoView = view.findViewById(R.id.geckoview);
        progress = view.findViewById(R.id.progress);
        errorLayer = view.findViewById(R.id.error_layer);
        errorText = view.findViewById(R.id.error_text);
        Button retry = view.findViewById(R.id.btn_retry);
        retry.setOnClickListener(v -> {
            errorLayer.setVisibility(View.GONE);
            if (pendingUrl != null) {
                loadUrl(pendingUrl);
            }
        });

        createSession();

        // 引擎一创建就直奔站点，用户看到的是加载进度而不是空白
        pendingUrl = tab.resolveUrl(settings);
        loadUrl(pendingUrl);
    }

    /**
     * 建 session 并装全部 delegate。
     *
     * UA 设置顺序是技术关键：走 Builder 而不是事后 session.getSettings().setX()。
     * 虽然 userAgentOverride 的 Key 不是 initOnly（javap 确认只有 chromeUri / screenId
     * 这类是 initOnly），事后改不会抛 IllegalStateException，但
     * 「先设好再 open」能保证页面第一个网络请求就带对 UA —— 千问门控读的是
     * 首个请求的 UA，晚一步就是"运行环境异常"整页替换。
     */
    private void createSession() {
        GeckoRuntime runtime = GeckoRuntimeHolder.get(requireContext());
        UaProfile uaProfile = settings.getUaProfile();
        String uaOverride = uaProfile.resolveUserAgent();

        GeckoSessionSettings.Builder sb = new GeckoSessionSettings.Builder()
                // 完整浏览器模式：站点按 PC 浏览器对待
                .displayMode(GeckoSessionSettings.DISPLAY_MODE_BROWSER)
                // 离屏时挂起页面媒体，32 位机上很关键
                .suspendMediaWhenInactive(true)
                .allowJavascript(true)
                // viewport 必须与 UA 自洽：UA 说 Windows 而 viewport 是移动视口，
                // 站点会命中 "UA 与能力不符" 的异常分支
                .viewportMode(uaProfile.isDesktopLike()
                        ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                        : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);

        if (uaOverride != null) {
            sb.userAgentOverride(uaOverride);
            sb.userAgentMode(uaProfile.isDesktopLike()
                    ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                    : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
        } else {
            sb.userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
        }

        session = new GeckoSession(sb.build());
        installDelegates();
        session.open(runtime);
        geckoView.setSession(session);

        Log.i(TAG, "[" + tab.id + "] session opened, ua="
                + (uaOverride == null ? "<native>" : uaOverride));
    }

    private void installDelegates() {
        // ---------------- 进度 ----------------
        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStart(@NonNull GeckoSession s, @NonNull String url) {
                Log.d(TAG, "[" + tab.id + "] onPageStart " + url);
                showProgress(5);
            }

            @Override
            public void onPageStop(@NonNull GeckoSession s, boolean success) {
                Log.d(TAG, "[" + tab.id + "] onPageStop success=" + success);
                showProgress(-1);
                if (success) {
                    hideError();
                    if (lastLocation != null && !lastLocation.startsWith("about:")) {
                        settings.setTabUrl(tab.id, lastLocation);
                    }
                }
            }

            @Override
            public void onProgressChange(@NonNull GeckoSession s, int value) {
                showProgress(value);
            }

            @Override
            public void onSecurityChange(@NonNull GeckoSession s,
                                         @NonNull GeckoSession.ProgressDelegate.SecurityInformation info) {
                if (info.isException) {
                    Log.w(TAG, "[" + tab.id + "] security exception host=" + info.host);
                }
            }
        });

        // ---------------- 导航 ----------------
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            /**
             * 拦非 web scheme 外抛系统 Intent。
             * 典型场景：页面点 tel: / mailto: / weixin:// / intent:// / 应用市场。
             * 返回 ALLOW 会让 Gecko 自己尝试，结果是白屏或错误页，必须自己接。
             */
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(
                    @NonNull GeckoSession s,
                    @NonNull GeckoSession.NavigationDelegate.LoadRequest request) {
                String uri = request.uri;
                if (uri == null || isWebScheme(uri)) {
                    return GeckoResult.allow();
                }
                Log.i(TAG, "[" + tab.id + "] external scheme -> " + uri);
                dispatchExternal(uri);
                return GeckoResult.deny();
            }

            @Override
            public void onLocationChange(@NonNull GeckoSession s, @Nullable String url,
                                         @NonNull List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                                         @NonNull Boolean hasUserGesture) {
                lastLocation = url;
            }

            @Override
            public void onCanGoBack(@NonNull GeckoSession s, boolean value) {
                canGoBack = value;
            }

            /**
             * window.open / target=_blank：直接在当前页签打开，
             * 否则会冒出一个没有 UI 承载的空白页签，用户看到的是"点了没反应"。
             */
            @Override
            public GeckoResult<GeckoSession> onNewSession(@NonNull GeckoSession s,
                                                          @NonNull String uri) {
                Log.i(TAG, "[" + tab.id + "] new session -> load in place: " + uri);
                if (isWebScheme(uri)) {
                    s.loadUri(uri);
                } else {
                    dispatchExternal(uri);
                }
                return GeckoResult.fromValue(null);
            }

            @Override
            public GeckoResult<String> onLoadError(@NonNull GeckoSession s,
                                                    @Nullable String uri,
                                                    @NonNull WebRequestError error) {
                Log.e(TAG, "[" + tab.id + "] load error uri=" + uri
                        + " code=" + error.code + " category=" + error.category);
                showError(describeError(error));
                return GeckoResult.fromValue(null);
            }
        });

        // ---------------- 内容 ----------------
        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            /**
             * 下载接管：Gecko 判定是附件时触发（Content-Disposition: attachment
             * 或无法内联渲染的 MIME），body 是已连接的 InputStream。
             *
             * 这里不直接读流 —— 32 位机内存扛不住大文件，改把 URI 交系统
             * DownloadManager（断点续传 + 通知栏进度 + 零 native）。
             * 需要鉴权的下载会丢 Cookie，见 Downloads.enqueueFromResponse 的
             * Cookie 注入与 body-relay 兜底说明。
             */
            @Override
            public void onExternalResponse(@NonNull GeckoSession s,
                                            @NonNull WebResponse response) {
                String mime = response.headers == null ? null
                        : response.headers.get("Content-Type");
                Log.i(TAG, "[" + tab.id + "] external response " + response.uri
                        + " status=" + response.statusCode + " mime=" + mime);
                Downloads.enqueueFromResponse(requireContext(), response, currentUa());
            }

            @Override
            public void onTitleChange(@NonNull GeckoSession s, @Nullable String title) {
                Log.d(TAG, "[" + tab.id + "] title=" + title);
            }

            @Override
            public void onCrash(@NonNull GeckoSession s) {
                Log.e(TAG, "[" + tab.id + "] content process crashed");
                showError("页面渲染进程崩溃，请点重试");
            }

            @Override
            public void onKill(@NonNull GeckoSession s) {
                Log.e(TAG, "[" + tab.id + "] content process killed");
                showError("页面进程被系统回收（内存不足），请点重试");
            }
        });

        /**
         * 权限：摄像头 / 麦克风无条件放行（AI 语音输入的前提）。
         *
         * API 形态必须精确：onMediaPermissionRequest 是 void + MediaCallback，
         * onContentPermissionRequest 是返回 GeckoResult&lt;Integer&gt;。
         * 写错形态会编译通过但运行时静默 deny。
         */
        session.setPermissionDelegate(new GeckoSession.PermissionDelegate() {
            @Override
            public void onAndroidPermissionsRequest(@NonNull GeckoSession s,
                                                     @Nullable String[] permissions,
                                                     @NonNull Callback callback) {
                // Android 运行时权限：Manifest 已声明 CAMERA / RECORD_AUDIO，
                // 系统级授权对话框由 MainActivity 首次使用时弹（见 ensureRuntimePermissions）。
                callback.grant();
            }

            @Override
            public GeckoResult<Integer> onContentPermissionRequest(
                    @NonNull GeckoSession s,
                    @NonNull GeckoSession.PermissionDelegate.ContentPermission perm) {
                return GeckoResult.fromValue(
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW);
            }

            @Override
            public void onMediaPermissionRequest(
                    @NonNull GeckoSession s,
                    @NonNull String uri,
                    @Nullable GeckoSession.PermissionDelegate.MediaSource[] video,
                    @Nullable GeckoSession.PermissionDelegate.MediaSource[] audio,
                    @NonNull GeckoSession.PermissionDelegate.MediaCallback callback) {
                GeckoSession.PermissionDelegate.MediaSource v =
                        (video != null && video.length > 0) ? video[0] : null;
                GeckoSession.PermissionDelegate.MediaSource a =
                        (audio != null && audio.length > 0) ? audio[0] : null;
                if (v == null && a == null) {
                    callback.reject();
                    return;
                }
                Log.i(TAG, "[" + tab.id + "] media grant " + uri
                        + " video=" + (v != null) + " audio=" + (a != null));
                callback.grant(v, a);
            }
        });

        /**
         * Prompt：alert / confirm / prompt / 文件选择 / HTTP 认证。
         * 不实现的话 Gecko **静默失败**：alert() 卡住、confirm 永远 false、
         * 上传文件点了没反应。全部实现在 GeckoTabPromptDelegate 里。
         */
        promptDelegate = new GeckoTabPromptDelegate(this);
        session.setPromptDelegate(promptDelegate);
    }

    private static boolean isWebScheme(@NonNull String uri) {
        return uri.startsWith("http://") || uri.startsWith("https://")
                || uri.startsWith("about:") || uri.startsWith("data:")
                || uri.startsWith("file:") || uri.startsWith("blob:")
                || uri.startsWith("resource:") || uri.startsWith("javascript:");
    }

    // ---------------- 进度 / 错误 UI ----------------

    private void showProgress(int value) {
        if (progress == null) {
            return;
        }
        if (value < 0 || value >= 100) {
            progress.setVisibility(View.GONE);
        } else {
            progress.setVisibility(View.VISIBLE);
            progress.setProgress(Math.max(1, value));
        }
    }

    private void showError(@NonNull String msg) {
        if (errorLayer == null) {
            return;
        }
        errorLayer.setVisibility(View.VISIBLE);
        if (errorText != null) {
            errorText.setText(msg);
        }
    }

    private void hideError() {
        if (errorLayer != null) {
            errorLayer.setVisibility(View.GONE);
        }
    }

    @NonNull
    private String describeError(@NonNull WebRequestError e) {
        switch (e.code) {
            case WebRequestError.ERROR_UNKNOWN_HOST:
                return "域名解析失败（DNS）：请检查网络，或该站点在当前网络被拦截";
            case WebRequestError.ERROR_NET_TIMEOUT:
                return "连接超时：该站点在当前网络下不可达";
            case WebRequestError.ERROR_CONNECTION_REFUSED:
                return "连接被拒绝";
            case WebRequestError.ERROR_OFFLINE:
                return "设备离线";
            case WebRequestError.ERROR_SECURITY_SSL:
            case WebRequestError.ERROR_SECURITY_BAD_CERT:
                return "证书校验失败（SSL）";
            case WebRequestError.ERROR_NET_RESET:
                return "连接被重置（可能被中间设备干扰）";
            default:
                return "加载失败：code=" + e.code + " category=" + e.category;
        }
    }

    // ---------------- 外抛 Intent ----------------

    private void dispatchExternal(@NonNull String uri) {
        Context ctx = getContext();
        if (ctx == null) {
            return;
        }
        try {
            Intent intent;
            if (uri.startsWith("intent:")) {
                intent = Intent.parseUri(uri, Intent.URI_INTENT_SCHEME);
            } else {
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(ctx, "没有可处理该链接的应用", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Log.w(TAG, "dispatchExternal failed: " + uri, t);
        }
    }

    // ---------------- 对外操作 ----------------

    @Nullable
    public GeckoSession getSession() {
        return session;
    }

    @Nullable
    public String getCurrentUrl() {
        return lastLocation != null ? lastLocation : pendingUrl;
    }

    public void loadUrl(@NonNull String url) {
        pendingUrl = url;
        if (session == null || !session.isOpen()) {
            return;
        }
        hideError();
        session.loadUri(url);
    }

    public void refresh() {
        if (session != null && session.isOpen()) {
            session.reload();
        }
    }

    public boolean goBackIfPossible() {
        if (session != null && session.isOpen() && canGoBack) {
            session.goBack();
            return true;
        }
        return false;
    }

    /**
     * 切换 UA 档位后必须 reload：UA 只在发请求时读取，
     * 已加载的页面不会自己变。
     */
    public void applyUaProfile(@NonNull UaProfile profile) {
        if (session == null || !session.isOpen()) {
            return;
        }
        GeckoSessionSettings s = session.getSettings();
        String ua = profile.resolveUserAgent();
        try {
            s.setUserAgentOverride(ua);
            s.setUserAgentMode(profile.isDesktopLike()
                    ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                    : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
            s.setViewportMode(profile.isDesktopLike()
                    ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                    : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
        } catch (Throwable t) {
            Log.e(TAG, "applyUaProfile failed", t);
        }
        session.reload();
    }

    @NonNull
    private String currentUa() {
        String ua = settings.getUaProfile().resolveUserAgent();
        return ua == null ? UaProfile.mobileChromeUa() : ua;
    }

    // ---------------- 生命周期 ----------------

    @Override
    public void onStart() {
        super.onStart();
        if (session != null && session.isOpen()) {
            session.setActive(true);
        }
    }

    @Override
    public void onStop() {
        if (session != null && session.isOpen()) {
            session.setActive(false);
        }
        super.onStop();
    }

    /**
     * 文件选择回填。
     * FilePrompt 的正确签名是 confirm(Context, Uri[])（javap 确认），
     * 选完必须走这里 confirm，否则页面里的 &lt;input type=file&gt; 永远等不到结果。
     */
    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != GeckoTabPromptDelegate.REQ_FILE_PICK) {
            return;
        }
        if (promptDelegate == null) {
            return;
        }
        if (resultCode != android.app.Activity.RESULT_OK || data == null) {
            promptDelegate.onFilePicked(null, null);
            return;
        }
        android.net.Uri single = data.getData();
        java.util.List<android.net.Uri> multi = null;
        android.content.ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            multi = new java.util.ArrayList<>();
            for (int i = 0; i < clip.getItemCount(); i++) {
                android.net.Uri u = clip.getItemAt(i).getUri();
                if (u != null) {
                    multi.add(u);
                }
            }
        }
        promptDelegate.onFilePicked(single, multi);
    }

    @Override
    public void onDestroyView() {
        // 顺序关键：先 release（GeckoView 松开 Surface），再 close session。
        // 反了会看到 "Display was not released" 的 native 警告。
        if (geckoView != null) {
            try {
                geckoView.releaseSession();
            } catch (Throwable t) {
                Log.w(TAG, "releaseSession failed", t);
            }
            geckoView = null;
        }
        if (session != null) {
            try {
                if (session.isOpen()) {
                    session.close();
                }
            } catch (Throwable t) {
                Log.w(TAG, "session.close failed", t);
            }
            session = null;
        }
        super.onDestroyView();
    }
}
