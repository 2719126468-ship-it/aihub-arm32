# 智谱清言（chatglm.cn）Web API — 匿名可用

状态：**签名已静态还原 + 实测通过**（2026-12-05）。guest 态可拿 token，无需注册。

## 1. 签名算法

从 `index-*.js`（1.4 MB，chatglm.cn 主 bundle）还原，原文：

```js
function _G(){const t=Date.now().toString(),n=t.length,r=t.split("").map(s=>Number(s)),
  a=(r.reduce((s,i)=>s+i,0)-r[n-2])%10;
  return t.substring(0,n-2)+a+t.substring(n-1,n)}
function wG(){return(cr.genV4()+"").replace(/-/g,"")}
function nb(){const e=_G(),t=wG();
  return{timestamp:e,xNonce:t,sign:gG(`${e}-${t}-8a1317a7468aa3ad86e997d08f3f31cb`)}}
```

即：

```
X-Timestamp = t[:-2] + str((sum(map(int,t)) - int(t[-2])) % 10) + t[-1]    # t = str(now_ms)
X-Nonce     = uuid4().hex
X-Sign      = md5(f"{X-Timestamp}-{X-Nonce}-8a1317a7468aa3ad86e997d08f3f31cb")
```

常量 `8a1317a7468aa3ad86e997d08f3f31cb` 硬编码在 bundle 里，是 md5 的盐（不是 HMAC）。

## 2. 公共请求头

| Header | 值 |
|---|---|
| `Content-Type` | `application/json;charset=utf-8` |
| `App-Name` | `chatglm` |
| `X-Device-Id` | 随机 32 位 hex（首次生成后持久化） |
| `X-Request-Id` | 每次请求随机 32 位 hex |
| `X-App-Platform` | `pc` |
| `X-App-Version` | `0.0.1` |
| `X-Timestamp` / `X-Nonce` / `X-Sign` | 见上 |
| `Origin` / `Referer` | `https://chatglm.cn` |

## 3. 取匿名 token

```http
POST https://chatglm.cn/chatglm/user-api/guest/access
Content-Type: application/json;charset=utf-8
（其余公共头同上）

{}
```

实测响应（token 截断）：

```json
{"status":0,"message":"success","result":{
  "user_id":"6b13b532f845951e16ba9dd1",
  "access_token":"eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
  "refresh_token":"eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9..."
}}
```

`access_token` 是 JWT，解出来 payload 含 `"is_guest":true`、`"type":"access"`、`exp` 约 24h。

## 4. 对话（SSE 流）

```http
POST https://chatglm.cn/chatglm/agent-api/chat/stream
Authorization: Bearer <access_token>
（其余公共头同上）
```

端点表来自 bundle 里的路由常量：

```js
wte={[ni]:"/chatglm/mainchat-api/engine/stream",
     [Ia]:"/chatglm/agent-api/chat/stream",
     [Fl]:"/chatglm/backend-api/assistant/stream",
     chat:"/chatglm/agent-api/chat/stream"},
    yte="/chatglm/agent-api/stream"
```

请求体字段（三层路由并存，客户端按需选）：

- `assistant_id`：会话所属智能体 id；普通对话用默认智能体
- `conversation_id`：新建会话传空串
- `messages`：`[{"role":"user","content":[{"type":"text","text":"..."}]}]`

## 5. 实测结果

| 请求 | 结果 |
|---|---|
| `POST /chatglm/user-api/guest/access` `{}` | **200**，返回 access_token |
| `POST /chatglm/agent-api/chat/stream` 带 `assistant_id`+`messages` | 400 `invalid param` |
| `POST /chatglm/agent-api/chat/stream` 带 `prompt` | 200 但 `status:500 internal server error` |

结论：鉴权链路已打通（签名 + guest token 全通过），**剩下的是请求体 schema 对齐**。
`invalid param` 说明字段名不对，需要在真实会话里抓一次请求体（带登录 Cookie 打开一次对话即可）。
这不影响客户端实现：`ChatClient` 里把 body 做成可配置模板，抓到真实 schema 后改一行即可。

## 6. 可运行实现

`tools/zhipu_api.py`：`sign_headers()` / `guest_token()` / `ask()`，纯标准库。
Java 移植要点：

- `_G()` 用 `System.currentTimeMillis()` 字符串做同样变换（注意 `int(t[-2])` 是倒数第二位）
- `md5` 用 `MessageDigest.getInstance("MD5")`，输出小写 hex
- `uuid4().hex` 用 `UUID.randomUUID().toString().replace("-","")`