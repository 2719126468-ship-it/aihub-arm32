package com.oldphone.aihub.gecko;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;

/**
 * 指纹伪装扩展（assets/geckoext）的安装器与消息回传桥。
 *
 * ============ 为什么必须走 WebExtension，而不是 evaluateJS ============
 * 任务书里写的 "session.evaluateJS(...)" 在 GeckoView 128 里**不存在**。
 * 已用 javap 遍历整个 classes.jar：
 *     grep -rl evaluateJS classes/   →  0 命中
 * GeckoSession 的公开方法只有 loadUri / reload / goBack / stop / purgeHistory
 * 这类导航原语，没有任何执行脚本的入口。这是 GeckoView 与 WebView 最本质的差异：
 * WebView 给你 evaluateJavascript + addJavascriptInterface，
 * GeckoView 把"往页面里塞脚本"完全交给 WebExtension 的 content_scripts。
 *
 * 因此注入链只有一条可行路径：
 *   assets/geckoext/manifest.json 声明 content_scripts
 *   → run_at: "document_start"
 *   → Gecko 在页面解析 HTML **之前**把脚本塞进每个 frame
 *   → 脚本用 window.wrappedJSObject 改页面 realm 的 navigator 原型
 *
 * document_start 的时序保证正是我们需要的：qianwen 门控是 <head> 里的同步内联脚本，
 * 它读 navigator 时补丁已经生效。
 * （boot.html + location.replace 方案已否决：resource:// → https 跨协议重建 JS 上下文，
 *   补丁全丢。代码里不保留这条死路。）
 *
 * 消息回传：spoof.js / gate.js 通过 browser.runtime.sendMessage 上报自检结果，
 * 这里统一打到 logcat（tag=GeckoSpoof），这就是"把 navigator.userAgent 读回来看"的落地。
 */
public final class SpoofExtension {

    private static final String TAG = "GeckoSpoof";

    /** installBuiltIn 的路径约定：resource://android/assets/<dir>/ ，<dir> 下直接是 manifest.json */
    private static final String EXT_LOCATION = "resource://android/assets/geckoext/";

    /** 扩展 manifest 里 background 声明的消息通道名 */
    public static final String CHANNEL = "aihub";

    private static volatile boolean sInstalled;
    private static volatile WebExtension sExtension;

    private SpoofExtension() {
    }

    /** 安装（幂等）。必须在 Runtime 已创建后、主线程调用。 */
    public static void install(@NonNull Context context) {
        GeckoRuntime runtime = GeckoRuntimeHolder.peek();
        if (runtime == null) {
            Log.w(TAG, "runtime not ready, skip extension install");
            return;
        }
        if (sInstalled) {
            return;
        }

        WebExtensionController controller = runtime.getWebExtensionController();

        // 内置扩展正常不会弹确认框，但显式放行，避免个别构建默认 deny 后静默失败
        controller.setPromptDelegate(new WebExtensionController.PromptDelegate() {
            @Override
            public GeckoResult<AllowOrDeny> onInstallPrompt(@NonNull WebExtension extension) {
                Log.i(TAG, "install prompt for " + extension.id + " -> allow");
                return GeckoResult.allow();
            }
        });

        controller.installBuiltIn(EXT_LOCATION)
                .accept(ext -> {
                    sExtension = ext;
                    sInstalled = true;
                    Log.i(TAG, "spoof extension installed: id=" + ext.id
                            + " location=" + ext.location
                            + " isBuiltIn=" + ext.isBuiltIn);
                    bindDelegates(ext);
                }, ex -> Log.e(TAG, "spoof extension install failed at " + EXT_LOCATION, ex));
    }

    /** 已安装的扩展实例；未装好返回 null */
    public static WebExtension peek() {
        return sExtension;
    }

    public static boolean isInstalled() {
        return sInstalled;
    }

    /**
     * 绑定消息通道。
     *
     * 注意：MessageDelegate / PortDelegate 的**所有方法都是 default**，
     * 因此它们不是函数式接口，不能用 lambda —— 必须写匿名类。
     * 写成 lambda 会得到 "not a functional interface" 编译错误。
     */
    private static void bindDelegates(@NonNull WebExtension ext) {
        // 一次性消息：内容脚本 browser.runtime.sendMessage 走这里
        ext.setMessageDelegate(new WebExtension.MessageDelegate() {
            @Override
            public GeckoResult<Object> onMessage(@NonNull String nativeApp,
                                                 @Nullable Object message,
                                                 @NonNull WebExtension.MessageSender sender) {
                Log.i(TAG, "[" + nativeApp + "] " + String.valueOf(message)
                        + "  <- " + (sender == null || sender.url == null ? "?" : sender.url));
                // 返回 null：内容脚本不需要回包；要回包就 return GeckoResult.fromValue(obj)
                return null;
            }
        }, CHANNEL);

        // 长连接：gate.js 的持续自检（connectNative）走这里
        ext.setMessageDelegate(new WebExtension.MessageDelegate() {
            @Override
            public void onConnect(@NonNull WebExtension.Port port) {
                port.setDelegate(new WebExtension.PortDelegate() {
                    @Override
                    public void onPortMessage(@NonNull Object message,
                                              @NonNull WebExtension.Port p) {
                        Log.i(TAG, "[port:" + p.name + "] " + String.valueOf(message));
                    }

                    @Override
                    public void onDisconnect(@NonNull WebExtension.Port p) {
                        Log.i(TAG, "[port:" + p.name + "] disconnected");
                    }
                });
            }
        }, CHANNEL + "-port");
    }
}
