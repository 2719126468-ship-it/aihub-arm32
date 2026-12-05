package com.oldphone.aihub.gecko;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;

/**
 * GeckoRuntime 单例。
 *
 * 为什么必须单例：GeckoRuntime 背后是**一个** GeckoThread + 一组 content 子进程
 * （AAR 清单里 :tab0 ~ :tab39 那些 GeckoChildProcessServices）。
 * 建两个 Runtime 会得到两套进程，32 位机上直接 OOM。
 *
 * 线程约束：javap 反编译 GeckoRuntime.create() 第一行就是
 *   ThreadUtils.assertOnUiThread()
 * 所以只能在主线程调用。这里用 synchronized + 缓存保证幂等。
 */
public final class GeckoRuntimeHolder {

    private static final String TAG = "GeckoApp";

    /**
     * 引擎参数。
     *
     * 逐条说明（全部经 javap 核对 GeckoRuntimeSettings$Builder 真实签名）：
     *  - javaScriptEnabled(true)      : 页面 JS。默认就是 true，显式写出来防止后续被改。
     *  - consoleOutput(true)          : 页面 console.log/warn/error 转发到 logcat，
     *                                   tag 为 "GeckoConsole"。排查门控为什么不通过全靠它。
     *  - aboutConfigEnabled(true)     : 允许 about:config，现场改 pref 排查。
     *  - remoteDebuggingEnabled(true) : 打开 about:debugging 远程调试。
     *                                   注意它不监听 TCP，只把 socket 名写进
     *                                   <filesDir>/debugger-info.json，需 adb forward 才能连。
     *  - preferredColorScheme(LIGHT)  : 强制浅色。AI 站点深色适配普遍稀烂。
     *
     * 关于 DOM Storage：GeckoView **没有** setDomStorageEnabled —— 已 grep 整个
     * classes.jar，GeckoRuntimeSettings / GeckoSessionSettings 里没有任何 storage 布尔开关。
     * 因为 Gecko 是完整浏览器引擎，localStorage / sessionStorage / IndexedDB / OPFS
     * 是内核原生能力，永远开启，不像 WebView 需要手动打开。
     *
     * 关于 WebContentIsolationStrategy：128 里**不存在**。
     * GeckoSessionSettings 只有 chromeUri / screenId / usePrivateMode / useTrackingProtection /
     * userAgentMode / userAgentOverride / displayMode / suspendMediaWhenInactive /
     * allowJavascript / fullAccessibilityTree / viewportMode 这些键。
     * 现代的 STP（状态分区）在 128 里是 defaultPrefs 的事，不是 Java API，故按任务要求用默认。
     */
    @Nullable
    private static GeckoRuntime sRuntime;

    private GeckoRuntimeHolder() {
    }

    /** 取（必要时创建）Runtime。必须在主线程调用。 */
    @NonNull
    public static synchronized GeckoRuntime get(@NonNull Context context) {
        if (sRuntime != null) {
            return sRuntime;
        }

        GeckoRuntimeSettings.Builder builder = new GeckoRuntimeSettings.Builder()
                .javaScriptEnabled(true)
                .consoleOutput(true)
                .aboutConfigEnabled(true)
                .remoteDebuggingEnabled(true)
                .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_LIGHT)
                // 中文优先：Accept-Language 会是 zh-CN,zh;q=0.9，站点直接下发中文版
                .locales(new String[]{"zh-CN", "zh", "en-US", "en"})
                .contentBlocking(new ContentBlocking.Settings.Builder()
                        .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_ALL)
                        .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_ALL)
                        // ETP 关掉：国内 AI 站点的静态资源大量挂第三方 CDN，
                        // 默认 ETP（DEFAULT=1）会把它们判为 tracker 拦掉，页面直接白屏。
                        .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.NONE)
                        // SafeBrowsing 关掉：需要联网拉 Google 列表，国内不可达，
                        // 只会让每个页面多等一次超时。
                        .safeBrowsing(ContentBlocking.SafeBrowsing.NONE)
                        .build());

        Log.i(TAG, "creating GeckoRuntime, default UA override=" + UaProfile.UA_DESKTOP_CHROME);
        sRuntime = GeckoRuntime.create(context.getApplicationContext(), builder.build());
        return sRuntime;
    }

    /** 已创建则返回，不触发创建 */
    @Nullable
    public static synchronized GeckoRuntime peek() {
        return sRuntime;
    }

    public static synchronized void shutdown() {
        if (sRuntime != null) {
            try {
                sRuntime.shutdown();
            } catch (Throwable t) {
                Log.w(TAG, "shutdown failed", t);
            }
            sRuntime = null;
        }
    }
}
