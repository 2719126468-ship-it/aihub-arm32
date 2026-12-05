package com.oldphone.aihub.chat.net;

/**
 * 流式对话回调。所有方法都在主线程调用（ChatClient 负责线程切换）。
 */
public interface ChatCallback {

    /** 请求已发出，等待首个字节 */
    void onStart();

    /** 收到一段增量文本 */
    void onDelta(String delta);

    /** 正常结束 */
    void onComplete(String fullText);

    /** 出错：网络异常、HTTP 非 2xx、解析失败等 */
    void onError(Throwable error, String partialText);

    /** 用户主动停止 */
    void onCancelled(String partialText);
}
