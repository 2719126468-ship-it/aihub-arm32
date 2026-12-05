package com.oldphone.aihub.gecko;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.WebExtension;

/**
 * 门控自检的宿主侧半成品。
 *
 * ============ 重要事实 ============
 * 任务书要求"加载 qianwen 后 2 秒用 session.evaluateJS 执行一段脚本"。
 * GeckoView 128 **没有 evaluateJS**（javap 遍历 classes.jar，零命中）。
 * 所以这个自检没法从 Java 主动发起 —— 必须由页面侧的 content script 发起。
 *
 * 实现方式：见 assets/geckoext/content/gate.js。
 *   document_idle → 读 window.__QW_BROWSER_SUPPORT_GATE_STATE__ /
 *                   window.__QW_BROWSER_UPGRADE_STATE__
 *   → browser.runtime.sendMessage(JSON) → SpoofExtension 的 MessageDelegate
 *   → Log.i(TAG=GeckoSpoof)
 * 所以看结果的方式是：
 *   adb logcat -s GeckoSpoof
 *   或本机 Termux：logcat -s GeckoSpoof
 *
 * 这个类只提供"重载页面以重新触发自检"和"读扩展状态"两个宿主能力。
 */
public final class GateProbe {

    private static final String TAG = "GeckoGate";

    private GateProbe() {
    }

    /**
     * 重新加载并触发一次自检。
     * 清 cache 不用清数据：门控脚本本身在 HTML 里，reload 就会重跑。
     */
    public static void recheck(@Nullable GeckoSession session) {
        if (session == null || !session.isOpen()) {
            Log.w(TAG, "session not ready");
            return;
        }
        Log.i(TAG, "reloading to re-run gate self-check");
        session.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE);
    }

    /** 扩展是否已装好 —— 没装好说明 content script 不会跑，自检必然没输出 */
    public static boolean extensionReady() {
        WebExtension ext = SpoofExtension.peek();
        return ext != null && SpoofExtension.isInstalled();
    }

    /** 打印一次诊断摘要，方便现场判断 */
    public static void dumpDiagnostics(@NonNull GeckoRuntime runtime) {
        Log.i(TAG, "runtime=" + (runtime != null)
                + " extension=" + (SpoofExtension.peek() == null ? "null"
                : SpoofExtension.peek().id)
                + " installed=" + SpoofExtension.isInstalled()
                + " uaProfile=" + UaProfile.UA_DESKTOP_CHROME);
    }

    /** 清站点数据（Cookie + 缓存 + localStorage），换账号/换站点时用 */
    public static void clearSiteData(@NonNull GeckoRuntime runtime) {
        try {
            runtime.getStorageController().clearData(
                    org.mozilla.geckoview.StorageController.ClearFlags.ALL);
            Log.i(TAG, "site data cleared");
        } catch (Throwable t) {
            Log.e(TAG, "clearData failed", t);
        }
    }
}
