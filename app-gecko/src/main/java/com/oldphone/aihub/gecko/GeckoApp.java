package com.oldphone.aihub.gecko;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.mozilla.geckoview.GeckoRuntime;

/**
 * 应用入口。
 *
 * 这里**不**像 app-webview 那样调 WebView.setDataDirectorySuffix ——
 * 本模块完全不用系统 WebView，Gecko 有自己的 profile 目录
 * （getFilesDir()/mozilla），两者互不干扰。
 *
 * Runtime 预热放在主线程 post 里：Application.onCreate 虽然也在主线程，
 * 但此时 Activity 还没起来，先建 Runtime 会让冷启动被 libxul 加载阻塞 2~5 秒，
 * 表现为白屏。改成 post 到主线程队列尾部，让首帧先画出来（遮罩层），
 * 用户体验上就是"正在启动 Gecko 引擎…"。
 */
public class GeckoApp extends Application {

    private static final String TAG = "GeckoApp";

    @Override
    public void onCreate() {
        super.onCreate();

        // 目标 ROM 把 logcat 掐了，异常必须自己落盘
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((th, e) -> {
            CrashLog.record(this, "uncaught/" + th.getName(), e);
            if (prev != null) {
                prev.uncaughtException(th, e);
            }
        });

        CrashLog.checkpoint(this, "Application.onCreate 起点");

        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                CrashLog.checkpoint(this, "即将创建 GeckoRuntime");

                // 先单独验证 native 库能否加载：这是 32 位引擎在 64 位机上最典型的死法
                CrashLog.text(this, "nativeProbe", "attempt System.loadLibrary(libmozglue)");
                try {
                    System.loadLibrary("mozglue");
                    CrashLog.text(this, "nativeProbe", "libmozglue OK");
                } catch (Throwable t) {
                    CrashLog.record(this, "nativeProbe/libmozglue", t);
                }

                GeckoRuntime runtime = GeckoRuntimeHolder.get(GeckoApp.this);
                CrashLog.checkpoint(this, "GeckoRuntime 创建成功 pid=" + android.os.Process.myPid());
                Log.i(TAG, "GeckoRuntime ready, pid=" + android.os.Process.myPid());

                // 装完扩展才有 JS 层伪装；UA 是引擎级的，不依赖它
                SpoofExtension.install(GeckoApp.this);
                CrashLog.checkpoint(this, "SpoofExtension 安装完成");
            } catch (Throwable t) {
                CrashLog.record(this, "GeckoRuntime init", t);
                Log.e(TAG, "GeckoRuntime init failed", t);
            }
        });
    }
}
