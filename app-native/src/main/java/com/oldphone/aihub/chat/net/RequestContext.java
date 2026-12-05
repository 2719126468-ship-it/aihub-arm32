package com.oldphone.aihub.chat.net;

import com.oldphone.aihub.chat.data.Message;

import java.util.List;

/**
 * 构造一次请求所需的全部外部输入。
 * 从 ProviderSettings 取值后打包传进来，让 Providers 保持纯函数、可单测。
 */
public final class RequestContext {

    public String baseUrl = "";
    public String model = "";
    public String key = "";
    public String cookie = "";
    /** 智谱签名要求设备 id 长期稳定（32 位 hex） */
    public String deviceId = "";
    /** 多轮上下文由服务端按会话 id 维护，客户端只负责回传 */
    public String conversationId = "";
    /** 元宝路由里的 agentId，主助手默认 naQivTmsDa */
    public String agentId = "naQivTmsDa";
    public List<Message> messages;

    public RequestContext messages(List<Message> list) {
        this.messages = list;
        return this;
    }

    public RequestContext baseUrl(String v) {
        this.baseUrl = v;
        return this;
    }
}
