# 接口契约（app-native 期望的形态）

本文是 `app-native` 网络层实际消费的协议形态。实现落在
`app-native/src/main/java/com/oldphone/aihub/chat/net/`：

| 关注点 | 类 |
|---|---|
| 服务商静态定义 | `Provider` / `Providers` |
| 请求体构造 | `Providers.buildRequestBody` |
| 增量提取 | `Providers.extractDelta` |
| SSE 解析 | `SseParser` |
| 传输与状态机 | `ChatClient` |

当 `docs/api/` 下的规范更新时，**只改 `Providers` 的两个方法**，其它层不用动。

---

## 1. 请求

```
POST {baseUrl}{chatPath}
Content-Type: application/json; charset=utf-8
Accept: text/event-stream
Cache-Control: no-cache
User-Agent: Mozilla/5.0 (Linux; Android 8.1.0; armeabi-v7a) ...
Origin:  {baseUrl}
Referer: {baseUrl}/
Authorization: Bearer {token}      # 仅 BEARER / BOTH / OPENAI_COMPAT
Cookie: {cookie}                   # 仅 COOKIE / BOTH
```

请求体最小骨架：

```json
{
  "model": "<model>",
  "stream": true,
  "messages": [
    {"role": "user", "content": "..."}
  ]
}
```

各服务商附加字段（在 `buildRequestBody` 内）：

| provider | 附加字段 |
|---|---|
| `qianwen` | `stream_options: {include_usage: true}` |
| `yuanbao` | `chat_id: "conv-<ts>"` |
| `zhipu`  | `conversation_id: "conv-<ts>"` |
| `kimi` / `custom` | 无 |

## 2. 响应

`Content-Type: text/event-stream`，逐帧：

```
data: {"choices":[{"delta":{"content":"你"}}]}

data: {"choices":[{"delta":{"content":"好"}}]}

data: [DONE]

```

解析规则（`SseParser`，符合 WHATWG SSE 核心子集）：

- `\r\n` / `\r` / `\n` 三种行结束符都支持
- 多行 `data:` 以 `\n` 拼接
- `:` 开头为注释/心跳，丢弃
- 空行派发一个事件
- 流结束未带空行时，`flush()` 也会把残留事件派发出去

增量提取（`extractDelta`）：

| provider | 字段路径 |
|---|---|
| `qianwen` / `custom` / 兜底 | `choices[0].delta.content` → `choices[0].message.content` → `choices[0].text` |
| `zhipu`  | `parts[*].content[*].text`（type == "text"），退化到 `text` 再退化到 OpenAI 形态 |
| `kimi`   | `text`，退化到 OpenAI 形态 |
| `yuanbao`| `content`（字符串），退化到 OpenAI 形态 |

统一错误帧：任何 provider 的 JSON 里出现 `error` 字段，会以 `\n[错误] <message>` 追加到文本流中，
不抛异常（这样用户能看到服务端原话）。

## 3. 认证方式

| AuthKind | 发出的头部 |
|---|---|
| `BEARER` | `Authorization: Bearer <key>` |
| `COOKIE` | `Cookie: <cookie>` |
| `BOTH` | 两者 |
| `OPENAI_COMPAT` | `Authorization: Bearer <key>` |

`ChatActivity` 在发请求前检查：`COOKIE` 型 provider 缺 cookie、`BEARER` 型缺 key 时，
直接写一条本地错误消息，不发出请求。

## 4. 自建反代

把 `baseUrl` 改成自己的反代地址即可，例如：

```
baseUrl = https://ai.example.com/qwen
chatPath 保持 /api/v2/chat/completions
```

反代负责：Cookie 注入、UA 改写、SSE 透传（必须关闭响应缓冲，
Nginx 需 `proxy_buffering off`，否则流式会被攒成一整块）。

## 5. 已知不稳定点

- 各家的 Web 端端点不带版本号，改版即失效；失效时只改 `Providers` 里对应常量与 `extractDelta` 分支。
- Cookie 型 provider 有 CSRF/设备指纹校验，纯 Cookie 未必够，必要时把 `AuthKind` 改成 `BOTH` 并在反代补齐。
- `ChatClient` 的读超时是 180s，长回答靠 `cancel()` 中断，不依赖超时。
