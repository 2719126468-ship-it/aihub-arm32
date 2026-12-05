# 四家 → OpenAI `/v1/chat/completions` 适配表

`app-native` 用一层 `Provider` 抽象统一四家。能落到 OpenAI 兼容端点的直接走通用实现；
落到 Web 端的走 Cookie 透传 + 各家差异补丁。

## 1. 总表

| Provider | 接入方式 | 鉴权 | 签名 | 难度 |
|---|---|---|---|---|
| 千问 Web | `chat-side.qianwen.com/api/chat` | Cookie | 可能需 `_m_h5_tk` | 中 |
| 千问 官方 | `dashscope.aliyuncs.com/compatible-mode/v1` | Bearer | 无 | **易** |
| 元宝 Web | `yuanbao.tencent.com/api/*` | Cookie + Bearer | 无（过腾讯网关） | 难 |
| 元宝 官方 | `api.hunyuan.cloud.tencent.com/v1` | Bearer | 无 | **易** |
| Kimi Web | `kimi.moonshot.cn/api/chat/{id}/completion/stream` | Bearer | 无 | 中 |
| Kimi 官方 | `api.moonshot.cn/v1` | Bearer | 无 | **易** |
| 智谱 Web | `chatglm.cn/chatglm/agent-api/chat/stream` | Bearer（可匿名 guest） | **有 x-sign** | 中 |
| 智谱 官方 | `open.bigmodel.cn/api/paas/v4` | Bearer | 无 | **易** |

## 2. 字段映射

| OpenAI 字段 | 千问 | 元宝 | Kimi | 智谱 |
|---|---|---|---|---|
| `messages[].content` | string 或 `[{type:text,text}]` | string | string | **必须** `[{type:\\"text\\",text:...}]` |
| `stream` | `true` | `true` | 端点自带流 | 端点自带流 |
| `model` | 不需要 | hunyuan 系 | 不需要 | glm-4-* |
| 会话 id | 服务端下发 | 服务端下发 | **在 URL 里** | `conversation_id` 字段 |

## 3. SSE 帧差异

```
OpenAI : data: {"choices":[{"delta":{"content":"..."}}]}\n\n   ...   data: [DONE]
千问    : data: {"result":{"output":{"text":"..."}}}         （包两层）
Kimi   : data: {"event":"cmpl","text":"..."}
智谱    : data: {"parts":[{"content":[{"type":"text","text":"..."}]}]}
```

`SseParser` 只做通用 `data:` 拆帧，各 provider 在 `Provider#extractDelta(json)` 里自己取字段。

## 4. 错误体差异

| Provider | 结构 | 判断方式 |
|---|---|---|
| 千问 | `{errorCode, errorMsg, httpCode, success}` | **HTTP 恒 200**，看 `success` |
| 元宝 | 空 body + 403 | 只能看状态码 |
| Kimi | `{error_type, message, detail}` | HTTP + `error_type` |
| 智谱 | `{status, message, result, rid}` | `status != 0` 即失败 |

## 5. 旧机推荐组合

1. **WebView 壳**看网页版 —— 零维护，站点改版不影响
2. **原生端 + 官方 API**（DashScope / 混元 / Moonshot / 智谱开放平台）—— 稳定、有免费额度、无风控
3. 原生端 + Web Cookie 直连 —— 没有 API Key 时兜底