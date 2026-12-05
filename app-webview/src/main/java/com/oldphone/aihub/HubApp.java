package com.oldphone.aihub;

import android.app.Application;
import android.os.Build;
import android.webkit.CookieManager;
import android.webkit.WebView;

/**
 * 应用入口。
 *
 * 关键点 1：Android P (API 28) 起，WebView 数据目录按进程名派生；
 * 同应用多进程共享同一 data-dir 会抛 IllegalStateException 直接崩溃，
 * 必须在任何 WebView 实例创建之前调用 setDataDirectorySuffix。
 *
 * 关键点 2：这个 App 不声明任何多进程组件（无 :remote 进程），
 * 但 HUAWEI/EMUI 8.1 的 WebView 实现同样会在部分机型上校验目录，
 * 所以用版本判断而不是"只在多进程时调用"。
 */
public class HubApp extends Application {

    /** WebView 独立数据目录后缀（仅 API 28+ 生效） */
    private static final String WEBVIEW_DATA_SUFFIX = "aihub_web";

    @Override
    public void onCreate() {
        super.onCreate();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                WebView.setDataDirectorySuffix(WEBVIEW_DATA_SUFFIX);
            } catch (Throwable ignored) {
                // 已有 WebView 实例时系统会抛异常，说明目录早已确定，忽略
            }
        }

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
    }
}
