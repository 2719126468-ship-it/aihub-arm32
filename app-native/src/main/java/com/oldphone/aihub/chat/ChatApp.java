package com.oldphone.aihub.chat;

import android.app.Application;

/**
 * 原生客户端入口。
 * 这里不做 WebView 相关初始化（本模块不使用 WebView），
 * 只保留一个统一的 Application 供后续加全局配置。
 */
public class ChatApp extends Application {

    private static ChatApp instance;

    public static ChatApp get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
    }
}
