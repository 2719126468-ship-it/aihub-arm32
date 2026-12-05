# OpenAI /v1/chat/completions 兼容映射（四家国产 Web 端）

目标：客户端只写一套 OkHttp 调用，后端/中间层按 provider 分流到四家 Web 端接口。

| provider | 上游端点 | 鉴权形态 | 流式协议 | 线上可用性（2026-12-05 实测） |
|---|---|---|---|---|
| zhipu（智谱清言） | `POST chatglm.cn/chatglm/backend-api/assistant/stream` | 签名头 + Bearer(guest/登录) | SSE `data:`（JSON 对象） | **匿名可跑通** |
| qianwen（千问） | `POST chat2.qianwen.com/api/v2/chat` | ACS 头 + query `sign` | SSE `data` 数组 | 需签名（读接口匿名 200） |
| yuanbao（元宝） | `POST yuanbao.tencent.com/api/chat/{agentId}` | Cookie + `X-ID`/`X-Token` + Turing | SSE over XHR（`data:`） | 需登录 |
| kimi | `POST www.kimi.com/apiv2/kimi.chat.v1.ChatService/Chat` | `Authorization: Bearer` | Connect-RPC length-prefixed frame | 需登录 |

---

## 1. 请求字段映射

### 1.1 OpenAI → 各家（入站）

| OpenAI 字段 | zhipu | qianwen | yuanbao | kimi |
|---|---|---|---|---|
| `model` | 忽略（服务端自选，实测回 `moe_53f`） | 无对应字段，靠 `agent_id`/`scene` | 无，靠 `agentId` | 无，靠 `chatType`/`scenario` |
| `messages[]` | **只取最后一条 user**；`content` 转 block 数组 | `messages[]` 原样，`content` 是 block 数组 | `contents[]`（仅本轮） | `message.blocks[]`（仅本轮） |
| `stream` | 恒为流式，无开关 | body 里 `stream: true` | `streaming: true` | 恒为流式（RPC） |
| `temperature`/`top_p`/`max_tokens` | 无字段，忽略 | 无字段，忽略 | 无字段，忽略 | 无字段，忽略 |
| `system` 角色 | 不支持，塞进首条 user 文本 | 同 | 同 | 同 |
| `conversation_id`（扩展） | `conversation_id` | `session_id` | `conversationId` | `chatId` |

### 1.2 各家 → OpenAI（出站 chunk）

| OpenAI `choices[0].delta.content` 来源 | zhipu | qianwen | yuanbao | kimi |
|---|---|---|---|---|
| 增量字段 | `parts[0].content[].text`（type=text） | `data[].content`（`content_type`=text） | `contents[].msg` / `contents[].text` | FieldMask patch 后的 `blocks[].text.content` |
| 是否 delta | 是（**末两帧例外，是全量**） | 未知（未取到帧） | 是 | 是（但需先合并 patch） |
| 结束判定 | `status == "finish"` | 无 `[DONE]`，靠流关闭 | 文本含 `[DONE]` 或 `[SENSITIVE]` | 收到 flags=0x02 结束帧 |
| 错误标识 | `status == "error"` / `"intervene"` | `code != 0` | `error.code` 非空 | Connect trailer 的 `error` |

---

## 2. 统一适配规则（最小实现）

### 2.1 统一入站 schema（客户端只用这个）

```json
{
  "model": "auto",
  "messages": [{"role":"user","content":"你好"}],
  "stream": true,
  "conversation_id": "",
  "provider": "zhipu"
}
```

`provider` 是扩展字段，决定分流；不传则按 `model` 前缀猜（`glm*`→zhipu，`qwen*`→qianwen，`hunyuan*`→yuanbao，`kimi*`/`moonshot*`→kimi）。

### 2.2 统一出站 SSE（伪装成 OpenAI 流）

```text
data: {"id":"chatcmpl-<uuid>","object":"chat.completion.chunk","created":<ts>,
       "model":"<upstream model>","choices":[{"index":0,"delta":{"content":"<增量>"},
       "finish_reason":null}]}

data: {"id":"chatcmpl-<uuid>","object":"chat.completion.chunk","created":<ts>,
       "model":"<upstream model>","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

data: [DONE]
```

### 2.3 适配器骨架（Python，server 侧或 OkHttp 前置）

```python
import json, uuid, time

def to_openai_chunk(text, model, cid, finish=False):
    return "data: " + json.dumps({
        "id": cid, "object": "chat.completion.chunk",
        "created": int(time.time()), "model": model,
        "choices": [{"index": 0,
                     "delta": {} if finish else {"content": text},
                     "finish_reason": "stop" if finish else None}],
    }, ensure_ascii=False)

def zhipu_to_openai(line, state):
    if not line.startswith("data:"):
        return None
    raw = line[5:].strip()
    if not raw:
        return None
    j = json.loads(raw)
    st = j.get("status")
    parts = j.get("parts") or []
    text = ""
    if parts and parts[0].get("content"):
        for c in parts[0]["content"]:
            if c.get("type") == "text":
                text += c.get("text", "")
    model = (parts[0].get("model") if parts else "") or "glm"
    cid = "chatcmpl-" + str(uuid.uuid4())
    if st == "finish":
        return [to_openai_chunk(text, model, cid, finish=True), "data: [DONE]"]
    if st in ("error", "intervene"):
        return ["data: " + json.dumps({"error": {"message": "upstream fatal", "type": st}})]
    if not text:
        return None
    return [to_openai_chunk(text, model, cid)]
```

**注意**：`to_openai_chunk` 的 `cid` 必须一次请求内固定，不能每帧新建 —— 上面为演示简化，实际应在请求开始时生成一次。

### 2.4 各家的转换要点

| provider | 关键差异 | 适配动作 |
|---|---|---|
| zhipu | 末两帧是全量覆盖；无 `[DONE]` | `status==finish` 时发 `finish_reason:"stop"` + `[DONE]`；**不要**把 finish 帧的文本再当 delta 追加 |
| qianwen | 签名在 query；`data` 是数组；`content_type` 区分多模态 | 逐条 `data[]` 取 `content_type=="text"` 拼串；遇到非 text（卡片/搜索）转成 `delta.annotations` 或直接丢弃 |
| yuanbao | SSE over XHR，帧内 `data: ` 后跳 1 字符；结束靠 `[DONE]`/`[SENSITIVE]` | 保留 `x-traceid`/`x-answer-msgid` 到 `id`；`[SENSITIVE]` 映射为 `finish_reason:"content_filter"` |
| kimi | Connect 帧；增量是 FieldMask patch | 先本地维护 `ChatMessage` 状态树，每次 patch 后 diff 出新增文本再发 chunk；结束帧 flags=0x02 |

---

## 3. 流式差异对照（客户端要处理的分支）

| 维度 | zhipu | qianwen | yuanbao | kimi |
|---|---|---|---|---|
| 传输 | HTTP SSE | HTTP SSE | XHR progress | HTTP/1.1 chunked（Connect） |
| 帧分隔 | `\n\n` | `\n\n` | `(\r\n|\r|\n){2}` | 5 字节长度头 |
| `data:` 前缀 | 有，后跟 2 空格 | 有，后跟 1 空格 | 有，后跟 1 空格 | 无 |
| 结束信号 | JSON `status=finish` | 连接关闭 | `[DONE]` / `[SENSITIVE]` | flags `0x02` 帧 |
| 增量语义 | 文本 delta（末 2 帧全量） | 文本 delta（推断） | 文本 delta | 结构 patch |
| 心跳/保活 | 无 | 未知 | 有 `continuousTimeout` | 无 |
| 断线重连 | `continue_stream` | 无 | 无 | `resumeMessageStream(eventOffset)` |

---

## 4. 鉴权差异 → 统一 Header 策略

| provider | 客户端需要准备的 | OkHttp 做法 |
|---|---|---|
| zhipu | deviceId（32 hex，持久化）+ guest token | 拦截器里实时算 `X-Timestamp`/`X-Nonce`/`X-Sign`，见 `docs/api/zhipu.md` |
| qianwen | `ut`（utdid）+ Cookie + 页面内签名 | 走 WebView 桥，Java 侧不加签名（签名原语未下发） |
| yuanbao | Cookie `hy_user`/`hy_token` + `X-ID`/`X-Token` | 手动加头；`X-AgentID`/`x-commit-tag`/`X-WebVersion` 常量 |
| kimi | `access_token` / `refresh_token` | `Authorization: Bearer`；401 `auth.token.invalid` 时刷新一次 |

统一策略：把 provider 鉴权封装成 `AuthProvider` 接口，`apply(Request.Builder)` 一个方法；签名类（zhipu）在 `apply` 里现算，Cookie 类直接透传。

```kotlin
interface AuthProvider { fun apply(b: okhttp3.Request.Builder) }

class ZhipuAuth(private val deviceId: String, private val token: String) : AuthProvider {
    override fun apply(b: okhttp3.Request.Builder) {
        val ts = xTimestamp()                       // 带校验位的变形时间戳
        val nonce = java.util.UUID.randomUUID().toString().replace("-", "")
        val sign = md5Hex("$ts-$nonce-8a1317a7468aa3ad86e997d08f3f31cb")
        b.header("App-Name", "chatglm")
         .header("X-Device-Id", deviceId)
         .header("X-App-Platform", "pc")
         .header("X-App-Version", "0.0.1")
         .header("X-Request-Id", java.util.UUID.randomUUID().toString().replace("-", ""))
         .header("X-Timestamp", ts).header("X-Nonce", nonce).header("X-Sign", sign)
         .header("Authorization", "Bearer $token")
         .header("Accept", "text/event-stream")
    }
}
```

---

## 5. 能力缺口（必须由适配层补，不要假装支持）

| OpenAI 能力 | 四家 Web 端现状 | 适配层做法 |
|---|---|---|
| 多轮历史重放（`messages` 全量） | 全部靠服务端 `conversation_id` 维护，客户端重放会被忽略或串话 | 客户端只发最后一条，自己维护 `conversation_id` 映射 |
| `system` 指令 | 无 `system` 角色 | 拼进首条 user 文本，前缀 `[system] ...\n\n` |
| `temperature` / `top_p` / `max_tokens` | 无对应字段 | 丢弃（或记录但不发） |
| `tools` / `function_calling` | zhipu 有 `tool_calls` 字段但未在 Web 端开放 | 不做 |
| `n > 1` | 不支持 | 拒绝或串行发 n 次 |
| `logprobs` | 不支持 | 不返回该字段 |
| 精确 `model` 选择 | zhipu 由服务端路由（`moe_53f`）；其余无 | `model` 只作为 provider 选择器 |
| 用量统计 `usage` | 无 | 自己按字符数估算，或直接省略 |

---

## 6. provider 选择与降级顺序

```text
1. zhipu    —— 唯一匿名可跑通，作为默认 / 兜底
2. qianwen  —— 有 Cookie 时可用（需 WebView 签名桥）
3. yuanbao  —— 有 Cookie 时可用
4. kimi     —— 有 token 时可用
```

失败分类与降级：

| 上游返回 | 归类 | 动作 |
|---|---|---|
| zhipu `40011` / qianwen `EX015` / kimi `auth.token.*` | 鉴权类 | 刷新 token 后重试一次，再失败则换 provider |
| zhipu `10061` | 并发限制 | 退避 2s 重试 |
| zhipu `-1001` | 配额耗尽 | 换 provider |
| yuanbao `20001` | token 失效 | 重新登录 |
| 404 | 路径错（版本升级） | 重新抓 chunk 更新路径表 |

---

## 7. 最小可运行参考

仓库内 `tools/zhipu_api.py` 是唯一已实测跑通的实现（`sign_headers()` / `guest_token()` / `ask()`）。
其余三家按各自 md 的「请求样例」节填 Cookie / TOKEN 即可。
