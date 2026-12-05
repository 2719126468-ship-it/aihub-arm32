# 千问（qianwen.com）Web API

状态：**端点已确认，需登录 Cookie**。实测 2026-12-05。

## 1. 域名分工

从 `www.qianwen.com` 首页静态资源里抓到的域名（原文 grep）：

```
https://chat-side.qianwen.com     # 对话业务 API
https://chat2-api.qianwen.com     # 新版 chat API 网关（Spring Boot）
https://api.qianwen.com           # 旧接口
https://p.qianwen.com             # 支付/会员
https://sec.qianwen.com           # 风控
https://pc-unet.qianwen.com       # 网络探测
```

## 2. 实测证据

```
POST https://chat-side.qianwen.com/api/chat
  -> 200 {"errorCode":"NOT_LOGIN","errorMsg":"User not logged in","httpCode":401,"success":false,"traceId":"2150..."}

POST https://chat-side.qianwen.com/api/v1/chat
  -> 200 同样的 NOT_LOGIN 结构

GET  https://chat2-api.qianwen.com/
  -> 200 "<h1>It works.</h1>"            # Spring Boot 默认欢迎页，网关活着

POST https://chat2-api.qianwen.com/api/v1/chat
  -> 404 {"timestamp":"...","status":404,"error":"Not Found","path":"/api/v1/chat"}
```

关键结论：

- `chat-side.qianwen.com` 的响应结构是 `{errorCode, errorMsg, httpCode, success, traceId}`，**HTTP 永远是 200，错误在 body 里**。客户端判断成功必须看 `success`，不能只看 HTTP 码。
- 未登录直接返回 `NOT_LOGIN`，说明没有额外签名门槛拦在最前面。
- `chat2-api.qianwen.com` 是标准 Spring Boot，真实路径需按前端抓包确定。

## 3. 鉴权

登录 www.qianwen.com 后从 Cookie 取。千问走阿里系统一登录，关键 Cookie：

| Cookie | 作用 |
|---|---|
| `cookie2` | 淘宝统一登录票据 |
| `_m_h5_tk` | h5 接口签名 token，`_` 后半段是时间戳 |
| `_m_h5_tk_enc` | 配套加密串 |
| `munb` / `cna` / `t` / `csg` | 设备与跟踪 |

阿里 h5 签名（`_m_h5_tk` 体系）：

```
token = _m_h5_tk.split("_")[0]
sign  = md5(token + "&" + t + "&" + appKey + "&" + dataJson)
请求带 ?jsv=2.7.2&appKey=<APPKEY>&t=<ts>&sign=<sign>
```

实测匿名请求先被 NOT_LOGIN 拦下，走不到签名校验，所以客户端可先不带签名直连。

## 4. 客户端接法

`app-native` 千问用 `AuthKind.COOKIE`，整串 Cookie 丢请求头。若后续被签名拦，按上面公式补 `sign()`。

## 5. 备选：DashScope（推荐）

```
POST https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions
Authorization: Bearer <DASHSCOPE_API_KEY>
{"model":"qwen-plus","messages":[{"role":"user","content":"hi"}],"stream":true}
```

纯标准 SSE，字段与 OpenAI 完全一致，OpenAI 兼容层直接可用，不需要任何逆向。
每月 100 万 token 免费额度。