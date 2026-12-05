# Kimi（kimi.moonshot.cn / www.kimi.com）Web API

状态：**端点已确认存在，全部要求登录态**。实测 2026-12-05。

## 1. 端点

```
POST https://kimi.moonshot.cn/api/chat                     创建会话（需 auth）
POST https://kimi.moonshot.cn/api/chat/{chat_id}/completion/stream   发消息（SSE，需 auth）
GET  https://kimi.moonshot.cn/api/chat/list                会话列表（需 auth）
GET  https://kimi.moonshot.cn/api/user                     用户信息（需 auth）
```

`www.kimi.com/api/*` 与 `kimi.moonshot.cn/api/*` 走同一后端，任选。

## 2. 实测证据

```
POST /api/chat  {}                          -> 422 {"error_type":"validation.error","detail":["Name is a required field"]}
POST /api/chat  {"name":"t"}               -> 401 {"error_type":"auth.token.empty"}
GET  /api/chat/list                         -> 401 auth.token.empty
GET  /api/user                              -> 401 auth.token.empty
POST /api/chat/abc/completion/stream        -> 401 auth.token.empty
```

关键信息：

- `422` + `"Name is a required field"` 证明创建会话必须带 `name` 字段（且此时已过 schema 校验，说明路由正确）
- 所有接口统一 `error_type: auth.token.empty`，说明**鉴权只依赖 token，不依赖额外签名**
- 错误体结构：`{"error_type":"...","message":"...","detail":"..."}`

## 3. 鉴权

只需要一个 Bearer token，来源是登录后的 Cookie / localStorage。
抓法：登录 kimi.com → DevTools → Network → 任一 `/api/` 请求 → 复制 `Authorization` 头。

```
Authorization: Bearer <token>
```

**没有 x-sign / x-umidtoken 一类签名**，这是四家里最好接的。

## 4. 客户端接法

`app-native` 的 `SettingsActivity` 里填 token，`Providers.java` 里 Kimi 的 `AuthKind.BEARER`。
发消息体（推断，需一次真实抓包确认）：

```json
{"messages":[{"role":"user","content":"hi"}],"refs":[],"use_search":false}
```

## 5. 为什么不走官方开放平台

`platform.moonshot.cn` 的 OpenAI 兼容接口要 API Key 且按量计费；
Web 端的 `/api/chat` 是会员套餐制，token 直接复用登录态。两条路都写进客户端，用户自己选。