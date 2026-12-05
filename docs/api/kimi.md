# Kimi kimi.com — Web 对话接口

状态：**接口已定位并实测（无 token 一律 401）；前端已迁到 Connect-RPC（protobuf over POST），不是 JSON SSE。**
匿名不可用：Kimi 没有 guest 通道，必须登录态。

---

## Endpoint

| 用途 | Method | URL | 匿名可用 |
|---|---|---|---|
| **对话/会话 RPC** | POST | `https://www.kimi.com/apiv2/kimi.chat.v1.ChatService/Chat` | ✗ 401 unauthenticated |
| 创建会话 | POST | `.../kimi.chat.v1.ChatService/CreateChat` | ✗ 401 |
| 会话列表 | POST | `.../kimi.chat.v1.ChatService/ListChats` | ✗ 401 |
| 会话消息 | POST | `.../kimi.chat.v1.ChatService/ListMessages` | ✗ 401 |
| 单条消息 | POST | `.../kimi.chat.v1.ChatService/GetMessage` | ✗ 401 |
| 删除会话 | POST | `.../kimi.chat.v1.ChatService/DeleteChat` | ✗ 401 |
| 会话详情 | POST | `.../kimi.chat.v1.ChatService/GetChat` | ✗ 401（带 detail） |
| 文件上传 | POST | `https://www.kimi.com/apiv2-files/file/upload` | ✗ |
| 项目资产 | POST | `https://www.kimi.com/apiv2/projects/{id}/assets:upload` | ✗ |
| 旧版 JSON 对话 | POST | `https://www.kimi.com/api/chat` | ✗ 401 / 422 |
| 旧版完成接口 | GET | `https://www.kimi.com/api/chat/completion` | ✗ 401 |

### 为什么是 Connect-RPC

服务名与消息类型在前端 chunk 里逐字出现（E1）：

```js
let a={$typeName:`kimi.chat.v1.ChatMessage`,id:``,parentId:``,childrenMessageIds:[],
        refVotes:[],role:ss.user,blocks:i,scenario:e.scenario,labels:[],references:e.references,...}
```

```js
{$typeName:`kimi.chat.v1.Block`,id:``,parentId:void 0,messageId:``,
 content:{case:`text`,value:{$typeName:`kimi.chat.v1.TextBlock`,content:e.content}}}
```

wire format 是 **protobuf**，不是 JSON。`/apiv2/...` 的 401 体是 protobuf：

```json
{"code":"unauthenticated","details":[{"type":"common.error.v1.ErrorDetail",
 "value":"CGQSLgoFZW4tVVMSJVNlc3Npb24gZXhwaXJlZC4gUGxlYXNlIGxvZyBpbiBhZ2Fpbi4",
 "debug":{"reason":"REASON_INVALID_AUTH_TOKEN"}}]}
```

`value` base64 解出：`08 64`（field1 varint=100）+ `12 2e`（field2 len=46）+ `en-US` + `Session expired. Please log in again.`。

### 方法枚举实测（E2）

```
POST /apiv2/kimi.chat.v1.ChatService/Chat            -> 401 unauthenticated
POST /apiv2/kimi.chat.v1.ChatService/GetChat         -> 401 (+ REASON_INVALID_AUTH_TOKEN)
POST /apiv2/kimi.chat.v1.ChatService/CreateChat      -> 401
POST /apiv2/kimi.chat.v1.ChatService/ListChats       -> 401
POST /apiv2/kimi.chat.v1.ChatService/ListMessages    -> 401
POST /apiv2/kimi.chat.v1.ChatService/GetMessage      -> 401
POST /apiv2/kimi.chat.v1.ChatService/DeleteChat      -> 401
POST /apiv2/kimi.chat.v1.ChatService/ListModels      -> 404 page not found
POST /apiv2/kimi.chat.v1.ChatService/SendMessage     -> 404 page not found
POST /apiv2/kimi.chat.v1.ChatService/ResumeMessageStream -> 404 page not found
POST /apiv2/kimi.gateway.chat.v1.ChatService/Chat    -> 401
```

**401 与 404 的分界就是方法是否在路由表** —— 401 是真方法，404 是猜测。

### 旧 JSON 端点实测

```
POST /api/chat (JSON {"messages":[...]}) -> 422 {"error_type":"validation.error","detail":["Name is a required field"]}
POST /api/chat (multipart name=chat)     -> 401 {"error_type":"auth.token.empty",...}
GET  /api/chat/completion?name=<uuid>    -> 401 auth.token.empty
GET  /api/chat/completion (Bearer x)     -> 401 auth.token.invalid
GET  /api/chat                           -> 405 Method Not Allowed
POST /api/chat/list                      -> 401 auth.token.empty
```

`422 "Name is a required field"` 说明 `/api/chat` 是 **multipart 接口**，不是对话接口；对话在 `/apiv2` RPC 上。

---

## Headers

| Header | 值 | 必填 | 说明 |
|---|---|---|---|
| `Content-Type` | `application/json` / `application/connect+json` / `application/proto` | 是 | RPC 用后两者 |
| `Accept` | `*/*` | 是 | |
| `Origin` / `Referer` | `https://www.kimi.com` / `https://www.kimi.com/` | 是 | |
| `Authorization` | `Bearer <accessToken>` | **是** | E3 |
| `Connect-Protocol-Version` | `1` | RPC 建议 | |
| `Cookie` | `access_token` / `refresh_token` | 是 | |

Authorization 注入原文（E3）：

```js
async function v4(){let{accessToken:e}=await li();return e?{Authorization:`Bearer ${e}`}:{}}
```

token 落盘与刷新（E4）：

```js
let[n]=await Promise.all([r.switchWorkspace({businessId:l?.id}),gr(2e3)]);
return n.accessToken&&n.refreshToken
  ? (Na(), oi({accessToken:n.accessToken,refreshToken:n.refreshToken}),
     await Promise.race([a.registerDevice({}).catch(()=>{}),gr(5e3)]),
     Ia(()=>{u?.(),window.location.reload()}),{ok:!0})
  : (s(),{ok:!1,failReason:``})
```

---

## Auth

**没有匿名通道。** 需要：

```text
Cookie: access_token=<TOKEN>; refresh_token=<REFRESH>
Authorization: Bearer <TOKEN>
```

实测差异：

```
无 Authorization -> 401 {"error_type":"auth.token.empty","message":"您的授权不存在，请重新登录"}
Bearer x        -> 401 {"error_type":"auth.token.invalid","message":"您的授权已过期，请重新登录"}
```

鉴权在业务层之前，token 真假可区分 —— 链路是活的，只缺凭证。

---

## RequestBody（Chat RPC）

前端构造的 `ChatMessage`（E5）：

```js
function u4(e){let i=[...(e.prependBlocks??[])];
  e.content&&i.push({$typeName:`kimi.chat.v1.Block`,id:``,parentId:void 0,messageId:``,
    content:{case:`text`,value:{$typeName:`kimi.chat.v1.TextBlock`,content:e.content}}});
  for(let t of e.files)i.push({$typeName:`kimi.chat.v1.Block`,id:``,
    content:{case:`file`,value:{$typeName:`kimi.gateway.file.v1.File`,id:t.id,status:da.SUCCESS,failReason:``}}});
  let a={$typeName:`kimi.chat.v1.ChatMessage`,id:``,parentId:``,childrenMessageIds:[],
    refVotes:[],role:ss.user,blocks:i,scenario:e.scenario,labels:[],references:e.references,
    isGoal:(n=e.enableGoal)==null?!1:n};
  ...return a}
```

JSON 等价（Connect JSON 编码）：

```json
{
  "chatId": "<CHAT_ID>",
  "message": {
    "role": "ROLE_USER",
    "blocks": [ { "text": { "content": "你好" } } ],
    "scenario": "CHAT"
  }
}
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `chatId` | string | 否 | 首轮空 |
| `message.role` | enum | 是 | `ss.user` → `ROLE_USER` |
| `message.blocks[]` | repeated Block | 是 | oneof：`text` / `file` / `visualEdit` |
| `message.blocks[].text.content` | string | 是 | 正文 |
| `message.scenario` | enum | 是 | `Wr.CHAT` |
| `message.references` | repeated | 否 | 引用文件 |
| `message.isGoal` | bool | 否 | 目标模式 |

**注意**：字段来自前端 protobuf 构造代码，**未取得 200 响应验证**（缺 token），标为「源码证据，未运行验证」；JSON 名靠 protobuf-es 的 camelCase 约定，proto 字段号未下发。

---

## Response：Connect 流式

不是 SSE。Connect server-streaming 用 **length-prefixed frame**：

```text
[1B flags][4B BE length][payload]
flags: 0x00 = 数据帧, 0x02 = end-stream（payload 是 trailer JSON）
```

前端订阅（E6）：

```js
let i=a.resumeMessageStream({chatId:e,messageId:t,eventOffset:0},{signal:r.signal}), s=x(i);
```

事件模型是 **event + op + mask** 的增量补丁（`google.protobuf.FieldMask`），不是文本 delta：

```js
((n=e.event)==null?void 0:n.case)===`block` && gc(e) && e.op===kc.set &&
 ((r=e.mask)==null||(r=r.paths)==null?void 0:r[0])!==`block` &&
 (e.mask={...e.mask,paths:[`block`],$typeName:`google.protobuf.FieldMask`})
```

客户端要维护 `ChatMessage` 状态树，按 `mask.paths` 做 JSON-Patch 合并。**未取得真实帧**——无 token。

---

## 错误码

| status | error_type / code | 场景 | 实测原文 |
|---|---|---|---|
| 401 | `auth.token.empty` | 没带 token | `{"error_type":"auth.token.empty","message":"您的授权不存在，请重新登录"}` |
| 401 | `auth.token.invalid` | token 无效/过期 | `{"error_type":"auth.token.invalid","message":"您的授权已过期，请重新登录"}` |
| 401 | `unauthenticated` | RPC 层 | `{"code":"unauthenticated","details":[{"type":"common.error.v1.ErrorDetail","value":"<b64 proto>","debug":{"reason":"REASON_INVALID_AUTH_TOKEN"}}]}` |
| 422 | `validation.error` | 缺必填字段 | `{"error_type":"validation.error","message":"参数验证错误","detail":["Name is a required field"]}` |
| 405 | `internal.error` | 方法不对 | `{"error_type":"internal.error","message":"服务内部错误","detail":"Method Not Allowed"}` |
| 404 | `internal.error` | 路径不存在 | `{"error_type":"internal.error","message":"服务内部错误","detail":"Cannot POST /chats"}` |

---

## Gotchas

1. **两套 API 并存**：`/apiv2/<pkg>.<Service>/<Method>`（Connect-RPC，主用）与 `/api/<legacy>`（旧 JSON）。对话只走前者。
2. **`/api/chat` 是上传接口不是对话接口**，422 `Name is a required field` 是 multipart 的 `name` 缺失，会误导。
3. **必须 protobuf 或 connect+json**，JSON SSE 那套在这里不成立。
4. **响应是 length-prefixed frame**，不是 `data:` 行；按 5 字节头解析。
5. **增量是 FieldMask patch**，不是文本 delta；要状态合并，不能直接 append。
6. **token 在 cookie 也在 localStorage**，换 workspace 会换一整套 token 并 reload。
7. **401 先判 `empty` 再判 `invalid`**，可区分「没带」与「带了但过期」。
8. **前端 chunk 在 `statics.moonshot.cn/kimi-web/assets/*.js`**，入口 chunk 名带 hash，随版本变。

---

## 抓 chunk 的正确姿势

```bash
# 1) 首页里提取 preload chunk 列表
curl -s https://www.kimi.com/ | grep -oE 'https://statics\.moonshot\.cn/kimi-web/assets/[^"]+\.js'

# 2) 入口 chunk（data-entry 属性）
curl -s https://www.kimi.com/ | grep -oE 'data-entry="[^"]+"'

# 3) grep 目标
curl -s https://statics.moonshot.cn/kimi-web/assets/cd8a2c06b64e8-DgQ6bP2m.js \
  | grep -o 'kimi\.chat\.v1\.[A-Za-z.]*' | sort -u
```

实测结果（E7）：
`kimi.chat.v1.{Block,ChatMessage,CodeReference,EditOperation,TextBlock,VisualEditBlock,VisualSelection}`，
`kimi.gateway.chat.v1.GetChatResponse`，`kimi.gateway.file.v1.{File,FileBlob,FileMeta,ParseResult}`。

---

## 登录后可直接用的请求样例

```http
POST /apiv2/kimi.chat.v1.ChatService/Chat HTTP/1.1
Host: www.kimi.com
Content-Type: application/connect+json
Connect-Protocol-Version: 1
Authorization: Bearer <TOKEN>
Origin: https://www.kimi.com
Referer: https://www.kimi.com/
Cookie: access_token=<TOKEN>; refresh_token=<REFRESH>

{"chatId":"","message":{"role":"ROLE_USER",
 "blocks":[{"text":{"content":"你好"}}],"scenario":"CHAT"}}
```

---

## Evidence

chunk 文件：`statics.moonshot.cn/kimi-web/assets/cd8a2c06b64e8-DgQ6bP2m.js`（2257541 B，入口 chunk，HTML 的 `data-entry` 指向它）

**E1 — proto 类型名（offset 491780 / 513505）**

```js
let a={$typeName:`kimi.chat.v1.ChatMessage`,id:``,parentId:``,childrenMessageIds:[],refVotes:[],
role:ss.user,blocks:i,scenario:e.scenario,labels:[],references:e.references,isGoal:...}

{$typeName:`kimi.chat.v1.Block`,id:``,parentId:void 0,messageId:``,
 content:{case:`text`,value:{$typeName:`kimi.chat.v1.TextBlock`,content:e.content}}}
```

**E2 — RPC 方法实测（2026-12-05）**

```
POST /apiv2/kimi.chat.v1.ChatService/{Chat,GetChat,CreateChat,ListChats,ListMessages,GetMessage,DeleteChat} -> 401 unauthenticated
POST /apiv2/kimi.chat.v1.ChatService/{ListModels,SendMessage,ResumeMessageStream,RenameChat,StopGeneration,StreamChat} -> 404 page not found
POST /apiv2/kimi.gateway.chat.v1.ChatService/Chat -> 401 unauthenticated
POST /apiv2/chat -> 404 page not found
```

**E3 — Authorization 注入（offset 497031）**

```js
async function v4(){let{accessToken:e}=await li();return e?{Authorization:`Bearer ${e}`}:{}}
```

**E4 — token 落盘与刷新（offset 12090）**

```js
return n.accessToken&&n.refreshToken?(Na(),
  oi({accessToken:n.accessToken,refreshToken:n.refreshToken}),
  await Promise.race([a.registerDevice({}).catch(()=>{}),gr(5e3)]),
  Ia(()=>{u?.(),window.location.reload()}),{ok:!0}):(s(),{ok:!1,failReason:``})
```

**E5 — ChatMessage 构造（offset 491400 起）**

```js
function u4(e){var t,n,r;let i=[...(t=e.prependBlocks)==null?[]:t];
 e.content&&i.push({$typeName:`kimi.chat.v1.Block`,id:``,parentId:void 0,messageId:``,
  content:{case:`text`,value:{$typeName:`kimi.chat.v1.TextBlock`,content:e.content}}});
 for(let t of e.files)i.push({$typeName:`kimi.chat.v1.Block`,id:``,
  content:{case:`file`,value:{$typeName:`kimi.gateway.file.v1.File`,id:t.id,status:da.SUCCESS,failReason:``}}});
 let a={$typeName:`kimi.chat.v1.ChatMessage`,id:``,parentId:``,childrenMessageIds:[],refVotes:[],
  role:ss.user,blocks:i,scenario:e.scenario,labels:[],references:e.references,isGoal:(n=e.enableGoal)==null?!1:n};
 ...}
```

**E6 — 流式订阅与 FieldMask patch（offset 515955）**

```js
let i=a.resumeMessageStream({chatId:e,messageId:t,eventOffset:0},{signal:r.signal}), s=x(i);
...
((n=e.event)==null?void 0:n.case)===`block`&&gc(e)&&e.op===kc.set&&
 ((r=e.mask)==null||(r=r.paths)==null?void 0:r[0])!==`block`&&
 (e.mask={...e.mask,paths:[`block`],$typeName:`google.protobuf.FieldMask`})
```

**E7 — 全部 proto 类型（grep 结果）**

```
kimi.chat.v1.Block                kimi.chat.v1.ChatMessage
kimi.chat.v1.CodeReference        kimi.chat.v1.EditOperation
kimi.chat.v1.TextBlock            kimi.chat.v1.VisualEditBlock
kimi.chat.v1.VisualSelection      kimi.gateway.chat.v1.GetChatResponse
kimi.gateway.file.v1.File         kimi.gateway.file.v1.FileBlob
kimi.gateway.file.v1.FileMeta     kimi.gateway.file.v1.ParseResult
```

**E8 — 401 错误体 base64 解码（实测）**

```
value = "CGQSLgoFZW4tVVMSJVNlc3Npb24gZXhwaXJlZC4gUGxlYXNlIGxvZyBpbiBhZ2Fpbi4"
decoded = 08 64 12 2e "en-US" "Session expired. Please log in again."
（08 64 = field1 varint 100；12 2e = field2 len 46）
```

**E9 — 旧 JSON 端点行为（实测）**

```
POST /api/chat {"messages":[...]}     -> 422 {"error_type":"validation.error","detail":["Name is a required field"]}
POST /api/chat (multipart name=chat)  -> 401 {"error_type":"auth.token.empty"}
GET  /api/chat/completion?name=<uuid> -> 401 {"error_type":"auth.token.empty"}
GET  /api/chat/completion (Bearer x)  -> 401 {"error_type":"auth.token.invalid"}
GET  /api/chat                        -> 405 Method Not Allowed
POST /api/chat/list                   -> 401 auth.token.empty
POST /api/chat/x/completion           -> 404 Cannot POST /chat/x/completion
```

**E10 — 上传接口（offset 87716）**

```js
let n=await e({baseURL:`/apiv2-files`,url:`/file/upload`,data:t,method:`POST`,timeout:0,
               responseType:`text`,onUploadProgress(e){...}});
```
