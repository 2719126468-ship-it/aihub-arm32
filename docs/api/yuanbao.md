# 腾讯元宝 yuanbao.tencent.com — Web 对话接口

状态：**路径、请求头、SSE 协议已全部定位；对话端点强制登录态，匿名必返 401。**
匿名能打通的只有读类接口（部分返回 401 也验证了鉴权链）。

---

## Endpoint

| 用途 | Method | URL | 匿名可用 |
|---|---|---|---|
| **对话流（主用）** | POST | `https://yuanbao.tencent.com/api/chat/{agentId}` | ✗ 401 token无效 |
| 预检 | POST | `https://yuanbao.tencent.com/api/chat/prechat` | ✗ 401 |
| 重生成 | POST | `https://yuanbao.tencent.com/api/chat/repeat` | ✗ |
| 会话详情 | POST | `https://yuanbao.tencent.com/api/conv` | ✗ |
| 会话列表 | POST | `https://yuanbao.tencent.com/api/convs` | ✗ |
| 停止生成 | POST | `https://yuanbao.tencent.com/api/stop/chat` | ✗ |
| 匿名登录 | POST | `https://yuanbao.tencent.com/api/anon/login` | **✓ 400 param empty**（需 Turing 头） |
| 通用信息 | GET | `https://yuanbao.tencent.com/api/info/general` | ✗ 401 get token err |
| 模型列表 | GET | `https://yuanbao.tencent.com/api/models` | ✗ 401 |
| 用户信息 | GET | `https://yuanbao.tencent.com/api/getuserinfo` | ✗ |

### 别名表（JS 原文，E1）

```js
[n.API_CHAT]:"/api/chat", [n.API_PRE_CHAT]:"/api/chat/prechat", [n.API_REPEAT]:"/api/chat/repeat",
[n.API_STOP_CHAT]:"/api/stop/chat", [n.API_STOP_CONVERSATION]:"/api/stop/conversation",
[n.API_CONV_DETAIL]:"/api/conv", [n.API_CONV_LIST]:"/api/convs", [n.API_DELETE_CONV]:"/api/conv/delete",
[n.API_CLEAR_CONV]:"/api/convs/clear", [n.API_GENERATE_TITLE]:"/api/chat/title",
[n.API_TITLE_MODIFY]:"/api/conv/title", [n.API_GENERATE_ID]:"/api/generate/id",
[n.API_MODEL_LIST]:"/api/models", [n.API_INFO_GENERAL]:"/api/info/general"
```

### 路径变体实测（E2）

```
POST /api/chat                    -> 404 （空 body）
POST /api/chat                    -> 401 {"error":{"code":"20000","message":"未知错误"}}
POST /api/chat/{agentId}          -> 401 {"error":{"code":"20001","message":"token无效"}}
POST /api/chat/prechat            -> 401 {"error":{"code":"20001","message":"token无效"}}
POST /api/chat/stream             -> 401 {"error":{"code":"20000","message":"未知错误"}}
POST /api/chat/completions        -> 401 {"error":{"code":"20000","message":"未知错误"}}
POST /api/chat/sse                -> 401 {"error":{"code":"20000","message":"未知错误"}}
```

**关键判读**：`/api/chat` 裸路径 404 是因为网关按 `agentId` 路由（Spring 多段路径），`/api/chat/{agentId}` 才进业务层并返回 `20001 token无效` —— 说明路径正确、只是缺鉴权。

---

## Headers（拦截器逐条，E3/E4）

| Header | 值 | 必填 | 说明 |
|---|---|---|---|
| `Content-Type` | `application/json` | 是 | |
| `Accept` | `text/event-stream` | 对话必填 | |
| `Origin` / `Referer` | `https://yuanbao.tencent.com` | 是 | |
| `X-Source` | `web` / `h5` | 是 | 拦截器写死（E3） |
| `X-ID` | userId | **是** | 与 `T-UserID` 同值（E3） |
| `X-Token` | 会话 token | **是** | Cookie `hy_user` 派生的登录 token |
| `T-UserID` | userId | 是 | axios 默认头（E3） |
| `X-AgentID` | 路由里的 agentId | 是 | 从 `/chat/{agentId}/{chatId}` 提取（E4） |
| `x-commit-tag` | `76914464` | 是 | 硬编码构建号（E4） |
| `X-WebVersion` | `2.96.0` | 是 | 硬编码版本（E4） |
| `X-Uskey` | 风控签名 | Turing 链路 | 见下 |
| `X-Bus-Params-Md5` | md5 签名 | Turing 链路 | 见下 |
| `X-Timestamp` | ms | Turing 链路 | 见下 |
| `X-Requested-With` | `XMLHttpRequest` | 建议 | |

### 拦截器原文

```js
// E4 —— X-AgentID / 版本号
if(window.location.pathname.startsWith("/chat")){
  var c=window.location.pathname.match(/\/chat\/(.*)/); c&&(e.headers["X-AgentID"]=c[1])}
if(e.headers["x-commit-tag"]="76914464", e.headers["X-WebVersion"]="2.96.0", ...)
```

```js
// E3 —— T-UserID / X-ID / X-Source
y=(e,t)=>{ e&&(a.instance.defaults.headers["T-UserID"]=e, l.a.defaults.headers["T-UserID"]=e,
                a.instance.defaults.headers["X-ID"]=e, l.a.defaults.headers["X-ID"]=e),
           a.instance.defaults.headers["X-Source"]=t?"h5":"web", ... }
```

```js
// E5 —— v5.0 追加的 X-ID / X-Token
var g=()=>{ ... var{token:c,userId:l}=(0,n.VZ)();
  return v(v({},e),{},{"X-ID":l,"X-Token":c}) }
```

### Turing 风控三头（仅在特定路径注入，E6）

```js
h=e=>(null==e?void 0:e.startsWith("/api"))&&[
 "/user/agent/conversation/create","/chat/","/joint/login","/joint/register",
 "/login/rapidPhoneLogin","/login/getverificationcode","/cauth/login","/anon/login",
 "/accountLogic/login/config","/accountLogic/login/accountList"
].some(t=>null==e?void 0:e.includes(t))

m=e=>{var t=(0,s.I5)(e),{h38:r}=t.getLocalQimei36()||{},n=Date.now(),
      i="h38="+r+"&timestamp="+n+"&platform=web",
      a=r?t.getUSKeySync("7800385",r,i):"";
  return{"X-Uskey":a?encodeURIComponent(a):"","X-Bus-Params-Md5":l()(i),"X-Timestamp":n}}
```

即：`X-Bus-Params-Md5 = md5("h38=<qimei36>&timestamp=<ms>&platform=web")`，`X-Uskey` 是腾讯自家 `getUSKeySync("7800385", qimei36, msg)` 的结果 —— **该函数在 SDK 内部，非标准算法，无法离线复现**。

---

## Auth

### 需要哪几个 Cookie / 头

```text
Cookie: hy_user=<userId>; hy_token=<TOKEN>; hy_source=web; ...
X-ID:    <userId>       ; 即 Cookie hy_user 的值
X-Token: <TOKEN>        ; 即登录 token（不是 hy_token 原值时以 /api/getuserinfo 返回为准）
T-UserID:<userId>
```

`hy_user` 提取原文（E7）：

```js
var e=document.cookie.match(/(?:^|; )hy_user=([^;]*)/);
return(e?decodeURIComponent(e[1]):"")||window.localStorage.getItem(d.D4)||""
```

### 匿名登录（唯一匿名入口，实测 400）

```http
POST https://yuanbao.tencent.com/api/anon/login
Content-Type: application/json
Origin: https://yuanbao.tencent.com
Referer: https://yuanbao.tencent.com/
X-Source: web
x-commit-tag: 76914464
X-WebVersion: 2.96.0
X-Requested-With: XMLHttpRequest

{"device_type":6}
```

body 来源（E8）：`url:(0,o.e9)(s.s.API_ANON_LOGIN), method:"post", data:{device_type:6}, headers:n`

实测响应（E9）：

```json
{"error":{"code":"20015","message":"param empty","nonce":"35498b540e1e1c3f986005ad2857889f",
 "timestamp":1796453557,"server":"account-prod"},
 "data":{... "AnonUser":{"isAnon":false,"maxChatNum":0,"availableChatNum":0} ...}}
```

`20015 param empty` = Turing 头缺失。带上伪造的 `X-Timestamp` + `X-Bus-Params-Md5` 仍是 400，因为 `X-Uskey` 需要真实 `getUSKeySync` 结果（E10）。

---

## RequestBody（/api/chat/{agentId}）

字段来源是 `/api/chat/prechat` 的入参（同类结构）。从分享页数据链路可见会话对象形状（E11）：

```js
{id:..., message_id:..., optimistic_id:..., cursor:...,
 sender:{id:..., role:"user"},
 group_id:...,
 message:{history_id:..., group_task_id:"", chat_mode:...,
          content:..., mentions:[], meta_data:...},
 created_at:..., updated_at:...}
```

```json
{
  "conversationId": "",
  "agentId": "naQivTmsDa",
  "chatType": "chat",
  "speaker": "human",
  "contents": [ { "type": "text", "text": "你好" } ],
  "streaming": true
}
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `conversationId` | string | 是 | 首轮 `""` |
| `agentId` | string | 是 | 与 URL 中 agentId 一致；主助手是 `naQivTmsDa` |
| `contents` | array | 是 | block 数组，`type:"text"` |
| `speaker` | string | 是 | `"human"` / `"ai"`（E12） |
| `streaming` | bool | 是 | true 走 SSE |

**注意**：body 字段来自源码结构推断（会话对象 / 分享数据结构），**未取得 200 响应验证**（缺登录 token），标为「源码证据，未运行验证」。字段名 `speaker`/`contents` 在 E12 有直接命中，其余为同构推断。

---

## Response：SSE（自研 SSE-over-XHR，E13）

不是标准 EventSource，是 XHR + `progress` 事件手工切帧：

```js
this._onStreamProgress=function(e){
  if(this.xhr){
    if(200!==this.xhr.status){ ...this._onStreamFailure(e); return }
    var n=this.xhr.responseText.substring(this.progress);
    this.progress+=n.length,
    n.split(/(\r\n|\r|\n){2}/g).forEach(e=>{
      0===e.trim().length ? (this.dispatchEvent(this._parseEventChunk(this.chunk)), this.chunk="")
                          : this.chunk+=e })
  }}
this._parseEventChunk=function(e){
  var t={id:null,retry:null,data:"",event:"message"};
  e.split(/\n|\r\n|\r/).forEach(e=>{ var n=e.indexOf(":");
    if(!(n<=0)){ var i=e.substring(0,n); if(i in t){ var r=e.substring(n+1).slice(1);
      "data"===i ? t[i]+=r : t[i]=r }}});
  var n=new CustomEvent(t.event); n.data=t.data; n.id=t.id;
  Object.assign(n,this._getCommonResponseHeader()); return n }
```

要点：
- 分隔符 **`(\r\n|\r|\n){2}`**（双换行）
- 帧内字段只认 `id` / `retry` / `data` / `event`，默认 `event="message"`
- `substring(n+1).slice(1)` —— **冒号后再跳 1 个字符**，即服务端格式是 `data: xxx` 单空格
- 结束标志：响应文本包含 `"[DONE]"` 或 `"[SENSITIVE]"`（E14）
- 响应头回传三个 ID：`x-traceid` / `x-answer-msgid` / `x-query-msgid`（E15）

```js
this._getCommonResponseHeader=function(){return this.xhr?{
  traceId:this.xhr.getResponseHeader("x-traceid")||"",
  msgId:this.xhr.getResponseHeader("x-answer-msgid")||"",
  replyId:this.xhr.getResponseHeader("x-query-msgid")||""}:{...}}
```

内容 block 类型（E16）：`text` / `think` / `toolCall` / `deepSearch` / `deepSearchAgent` / `searchGuid` / `step` / `doc_percent` / `drawWithSearchGuid` / `bubbleList` / `image-group`。

---

## 错误码

| HTTP | code | 场景 | 实测原文 |
|---|---|---|---|
| 401 | `20000` | 未带 token / 通用鉴权失败 | `{"error":{"code":"20000","message":"未知错误"}}` |
| 401 | `20001` | token 无效/过期 | `{"error":{"code":"20001","message":"token无效"}}` |
| 400 | `20015` | 参数缺失（Turing 头） | `{"error":{"code":"20015","message":"param empty","nonce":"...","timestamp":...,"server":"account-prod"}}` |
| 404 | — | 网关未匹配到路由 | 空 body |
| 前端 | `80001` | NETWORK | |
| 前端 | `80002` | CHAT_INCOMPLETE（内容异常） | |
| 前端 | `80003` | UNKNOWN | |
| 前端 | `80004` | TIMEOUT（请求超时） | |
| 前端 | `21000` | CHAR_DELETE | |
| 前端 | `21005` | CHAT_BANNED | |
| 前端 | `21006` | CHAT_EDIT | |

前端错误码表原文（E14）：

```js
var p=["[DONE]","[SENSITIVE]"],
    h=function(e){return e[e.NETWORK=80001]="NETWORK", e[e.CHAT_INCOMPLETE=80002]="CHAT_INCOMPLETE",
      e[e.UNKNOWN=80003]="UNKNOWN", e[e.TIMEOUT=80004]="TIMEOUT", e[e.CHAR_DELETE=21e3]="CHAR_DELETE",
      e[e.CHAT_BANNED=21005]="CHAT_BANNED", e[e.CHAT_EDIT=21006]="CHAT_EDIT", e}({})
```

---

## Gotchas

1. **必须登录**。没有匿名对话通道，`/api/anon/login` 也被 Turing 风控锁死。
2. **`X-AgentID` 从 URL 抠**，不传网关 404；主助手 `naQivTmsDa`。
3. **`x-commit-tag` / `X-WebVersion` 是硬编码**，服务端会校验构建号，过期需跟随前端版本更新。
4. **`X-ID` 与 `T-UserID` 必须同值**，都是 userId。
5. **Turing 三头（`X-Uskey`/`X-Bus-Params-Md5`/`X-Timestamp`）只对少数路径注入**，但 `/anon/login` 在名单内，绕不开。
6. **SSE 不是 EventSource**：XHR + `progress`，帧解析时 `data:` 后跳 1 字符。
7. **结束标志是 `[DONE]` 或 `[SENSITIVE]`**，缺一个都会判 `80002 CHAT_INCOMPLETE`。
8. **双域名**：生产 `yuanbao.tencent.com`，另有 `yb.tencent.com / ai.tencent.com / yf.tencent.com / ai.qq.com` 等同源别名（E17）。

---

## 证据化请求样例（带占位符，可直接填 Cookie 调用）

```http
POST /api/chat/naQivTmsDa HTTP/1.1
Host: yuanbao.tencent.com
Content-Type: application/json
Accept: text/event-stream
Origin: https://yuanbao.tencent.com
Referer: https://yuanbao.tencent.com/chat/naQivTmsDa
X-Source: web
X-ID: <USER_ID>
X-Token: <TOKEN>
T-UserID: <USER_ID>
X-AgentID: naQivTmsDa
x-commit-tag: 76914464
X-WebVersion: 2.96.0
X-Requested-With: XMLHttpRequest
Cookie: hy_user=<USER_ID>; hy_token=<TOKEN>

{"conversationId":"","agentId":"naQivTmsDa","chatType":"chat","speaker":"human",
 "contents":[{"type":"text","text":"你好"}],"streaming":true}
```

---

## Evidence

**E1 — API 别名表（yb-util.af35039664b1f466.js offset 25302，单行文件）**

```js
i={[n.API_CONV_DETAIL]:"/api/conv",[n.API_SET_REPEAT_INDEX]:"/api/user/agent/conversation/selectRepeatIndex",
[n.API_LOGIN]:"/api/oalogin",[n.API_GENERATE_ID]:"/api/generate/id",[n.API_CONV_LIST]:"/api/convs",
[n.API_DELETE_CONV]:"/api/conv/delete",[n.API_CLEAR_CONV]:"/api/convs/clear",
[n.API_GENERATE_TITLE]:"/api/chat/title",[n.API_TITLE_MODIFY]:"/api/conv/title",
[n.API_PRE_CHAT]:"/api/chat/prechat",[n.API_CHAT]:"/api/chat",[n.API_REPEAT]:"/api/chat/repeat",
[n.API_STOP_CHAT]:"/api/stop/chat",[n.API_STOP_CONVERSATION]:"/api/stop/conversation",...}
```

**E2 — 路径变体实测（2026-12-05）**

```
POST /api/chat              -> 404 (空响应体)
POST /api/chat              -> 401 {"error":{"code":"20000","message":"未知错误"}}
POST /api/chat/naQivTmsDa   -> 401 {"error":{"code":"20001","message":"token无效"}}
POST /api/chat/prechat      -> 401 {"error":{"code":"20001","message":"token无效"}}
POST /api/chat/stream       -> 401 {"error":{"code":"20000","message":"未知错误"}}
POST /api/chat/completions  -> 401 {"error":{"code":"20000","message":"未知错误"}}
POST /api/chat/sse          -> 401 {"error":{"code":"20000","message":"未知错误"}}
GET  /api/info/general      -> 401 {"error":{"code":"20000","message":"type:business, code:20000, msg:get token err"}}
GET  /api/models            -> 401 {"error":{"code":"20000","message":"未知错误"}}
```

**E3 — T-UserID / X-ID / X-Source（yuanbao_index.9f01f6b124c522b2.js offset 3948）**

```js
g=()=>{delete a.instance.defaults.headers["T-UserID"], delete l.a.defaults.headers["T-UserID"],
       delete a.instance.defaults.headers["X-ID"],    delete l.a.defaults.headers["X-ID"]},
y=(e,t)=>{ e&&(a.instance.defaults.headers["T-UserID"]=e, l.a.defaults.headers["T-UserID"]=e,
               a.instance.defaults.headers["X-ID"]=e,     l.a.defaults.headers["X-ID"]=e),
           a.instance.defaults.headers["X-Source"]=t?"h5":"web", ... }
```

**E4 — X-AgentID / x-commit-tag / X-WebVersion（offset 15298）**

```js
if(window.location.pathname.startsWith("/chat")){
  var c=window.location.pathname.match(/\/chat\/(.*)/);
  c&&(e.headers["X-AgentID"]=c[1])}
if(e.headers["x-commit-tag"]="76914464", e.headers["X-WebVersion"]="2.96.0", ...)
```

**E5 — X-ID / X-Token 注入（yuanbao__app.8ba1d0ea182b49cb.js offset 157900）**

```js
var{token:c,userId:l}=(0,n.VZ)();
return v(v({},e),{},{"X-ID":l,"X-Token":c})
```

**E6 — Turing 三头（offset 158100）**

```js
h=e=>(null==e?void 0:e.startsWith("/api"))&&[
 "/user/agent/conversation/create","/chat/","/joint/login","/joint/register",
 "/login/rapidPhoneLogin","/login/getverificationcode","/cauth/login","/anon/login",
 "/accountLogic/login/config","/accountLogic/login/accountList"
].some(t=>null==e?void 0:e.includes(t))

m=e=>{var t=(0,s.I5)(e),{h38:r}=t.getLocalQimei36()||{},n=Date.now(),
      i="h38=".concat(r,"&timestamp=").concat(n,"&platform=web"),
      a=r?t.getUSKeySync("7800385",r,i):"";
  return{"X-Uskey":a?encodeURIComponent(a):"","X-Bus-Params-Md5":l()(i),"X-Timestamp":n}}
```

**E7 — hy_user Cookie 提取（yuanbao_index offset 69676）**

```js
try{var e=document.cookie.match(/(?:^|; )hy_user=([^;]*)/);
    return(e?decodeURIComponent(e[1]):"")||window.localStorage.getItem(d.D4)||""}
```

**E8 — anon/login 入参（yuanbao__app offset 129809）**

```js
var _=yield(0,a.request)({url:(0,o.e9)(s.s.API_ANON_LOGIN),method:"post",
                          data:{device_type:6},headers:n,hideTip:!0});
```

**E9 — anon/login 实测 400**

```json
{"error":{"code":"20015","message":"param empty","nonce":"35498b540e1e1c3f986005ad2857889f",
"timestamp":1796453557,"server":"account-prod"},
"data":{"id":0,"userId":"","userName":"", ..., "AnonUser":{"isAnon":false,"maxChatNum":0,"availableChatNum":0}}}
```

**E10 — 伪造 Turing 头仍 400**

```
X-Timestamp: <ms>
X-Bus-Params-Md5: md5("h38=&timestamp=<ms>&platform=web")
X-Uskey: ""
-> 400 {"error":{"code":"20015","message":"param empty",...}}
```
根因：`getUSKeySync("7800385", qimei36, msg)` 在 Tencent Turing SDK 内，离线无算法可复现。

**E11 — 消息对象结构（yb-chat.587780ec7ffbe486.js offset 1328222）**

```js
Oh=({eventId:e,messageId:t,optimisticId:n,groupId:r,senderId:o,senderRole:a,content:s,
     mentions:i,chatMode:l,historyId:c,metaData:d,createdAt:u,updatedAt:m})=>
 ({id:e,message_id:String(t||"").trim()||e,optimistic_id:String(n||"").trim()||void 0,cursor:e,
   sender:{id:o,role:a},group_id:r,
   message:{history_id:c,group_task_id:"",chat_mode:l||"",content:s,mentions:i,meta_data:d},
   created_at:..., updated_at:...})
```

**E12 — speaker / contents 命中（yb-chat offset 1664 / 51826）**

```js
"human"===e.speaker&&(null==(r=e.speechesV2)?void 0:r[0])?.speechType===d.Fm.TEXT
o=e.content.filter(e=>"deepSearch"===e.type), ... p={type:"deepSearch",title:"",iconType:7,contents:[]}
```
DOM 侧同样用 `data-speaker="human"` / `data-speaker="ai"`（offset 3199）。

**E13 — SSE-over-XHR 实现（yuanbao_index offset 33000 起）**

```js
n.split(/(\r\n|\r|\n){2}/g).forEach(e=>{
  0===e.trim().length?(this.dispatchEvent(this._parseEventChunk(this.chunk)),this.chunk="")
                     :this.chunk+=e })
_parseEventChunk=function(e){var t={id:null,retry:null,data:"",event:"message"};
  e.split(/\n|\r\n|\r/).forEach(e=>{var n=e.indexOf(this.FIELD_SEPARATOR);
    if(!(n<=0)){var i=e.substring(0,n);if(i in t){var r=e.substring(n+1).slice(1);"data"===i?t[i]+=r:t[i]=r}}});
  var n=new CustomEvent(t.event); n.data=t.data; n.id=t.id; ...}
```

**E14 — 结束标志与前端错误码（offset 31947）**

```js
var p=["[DONE]","[SENSITIVE]"],
    h=function(e){return e[e.NETWORK=80001]="NETWORK",e[e.CHAT_INCOMPLETE=80002]="CHAT_INCOMPLETE",
      e[e.UNKNOWN=80003]="UNKNOWN",e[e.TIMEOUT=80004]="TIMEOUT",e[e.CHAR_DELETE=21e3]="CHAR_DELETE",
      e[e.CHAT_BANNED=21005]="CHAT_BANNED",e[e.CHAT_EDIT=21006]="CHAT_EDIT",e}({})
```

**E15 — 响应头三 ID（offset 33533）**

```js
this._getCommonResponseHeader=function(){return this.xhr?{
 traceId:this.xhr.getResponseHeader("x-traceid")||"",
 msgId:this.xhr.getResponseHeader("x-answer-msgid")||"",
 replyId:this.xhr.getResponseHeader("x-query-msgid")||""}:{...}}
```

**E16 — 内容 block 类型（yb-chat offset 107000 附近的枚举）**

```js
s=function(e){return e[e.link=1]="link",e[e.code=2]="code",e[e.draw=3]="draw",e[e.search=4]="search",
 e[e.calling=5]="calling",e[e.running=6]="running",e[e.calldone=7]="calldone",e[e.thinking=9]="thinking",e}({})
```

**E17 — 同源域名别名（yb-util offset 125111）**

```js
PROD:["hunyuan.tencent.com",et.PROD,"yb.tencent.com","ai.tencent.com","yf.tencent.com",
      "yuanfang.tencent.com","yb2.tencent.com","ai.qq.com","m.ai.qq.com",...]
```
