# 智谱清言 chatglm.cn — Web 对话接口

状态：**实测跑通（匿名 guest 可直连）**。签名算法已完全静态还原，并经服务端接受。

---

## Endpoint

| 用途 | Method | URL |
|---|---|---|
| 取匿名访客令牌 | POST | `https://chatglm.cn/chatglm/user-api/guest/access` |
| **对话流（主用，匿名可用）** | POST | `https://chatglm.cn/chatglm/backend-api/assistant/stream` |
| 对话流（agent 模式，用 prompt 字段） | POST | `https://chatglm.cn/chatglm/agent-api/chat/stream` |
| 对话流（engine 模式） | POST | `https://chatglm.cn/chatglm/mainchat-api/engine/stream` |
| 续写/重连 | POST | `https://chatglm.cn/chatglm/agent-api/stream/continue_stream` |
| 停止生成 | POST | `https://chatglm.cn/chatglm/agent-api/stream/stop_stream` |
| 历史消息 | GET | `https://chatglm.cn/chatglm/agent-api/conversation/page_messages_v2` |

路径由 `chat_mode` 决定，不是猜的（Evidence E5）：

```js
_u="",wte={[ni]:"/chatglm/mainchat-api/engine/stream",[Ia]:"/chatglm/agent-api/chat/stream",
[Fl]:"/chatglm/backend-api/assistant/stream",chat:"/chatglm/agent-api/chat/stream"},yte="/chatglm/agent-api/stream"
```

其中 `ni="engine_agent", Ia="chat_agent", Nb="work_agent", Or="main_chat", Fl="deep_thinking"`。

实测：**`/chatglm/backend-api/assistant/stream` 匿名可用且最稳**；`/chatglm/agent-api/chat/stream` 要 `prompt` 而不是 `messages`，guest 打会返 `{"status":500}`。

---

## Headers

| Header | 值 | 必填 | 说明 |
|---|---|---|---|
| `Content-Type` | `application/json;charset=utf-8` | 是 | |
| `Accept` | `text/event-stream` | 是 | 不带给 JSON |
| `App-Name` | `chatglm` | 是 | 固定常量 |
| `X-Device-Id` | 32 位 hex | 是 | localStorage `chatglm-deid`，首次 uuid4 去横线并持久化（E9） |
| `X-Request-Id` | 32 位 hex | 是 | 每请求新 uuid4 去横线 |
| `X-App-Platform` | `pc` / `h5` / `mac` / `win` | 是 | UA 推断，默认 pc |
| `X-App-Version` | `0.0.1` | 是 | UA 无 `AppVersion/x.y.z` 时兜底 |
| `X-Timestamp` | 13 位，带校验位 | 是 | 见下方算法 |
| `X-Nonce` | 32 位 hex | 是 | uuid4 去横线 |
| `X-Sign` | 32 位 md5 | 是 | 见下方算法 |
| `Authorization` | `Bearer <access_token>` | 对话必填 | guest token 或登录 token |
| `Origin` / `Referer` | `https://chatglm.cn` / `https://chatglm.cn/main/alltoolsdetail` | 建议 | |

---

## Auth：签名算法（静态还原 + 实测通过）

### X-Timestamp：带校验位的变形时间戳

不是裸 `Date.now()`。把毫秒串**倒数第二位数字替换成「除它以外所有数字之和 mod 10」**，长度不变：

```python
def x_timestamp() -> str:
    t = str(int(time.time() * 1000))       # 1796452497347
    n = len(t)
    d = [int(c) for c in t]
    a = (sum(d) - d[n - 2]) % 10           # 去掉倒数第二位后求和取个位
    return t[:n - 2] + str(a) + t[n - 1:]  # 用 a 覆盖倒数第二位
```

### X-Nonce

`uuid4().hex`（32 hex）。

### X-Sign

```python
sign = hashlib.md5((X-Timestamp + "-" + X-Nonce + "-8a1317a7468aa3ad86e997d08f3f31cb").encode()).hexdigest()
```

盐 `8a1317a7468aa3ad86e997d08f3f31cb` 为硬编码常量（E1）。

### 为什么是 md5

JS 走 `var vG=mG();const gG=tf(vG)`，`mG()` 内是完整 md5 实现（含 `W.md5=W,W.md5.hmac=P()`），`tf()` 只是 ESM default 解包器（E2）。

### 匿名令牌获取（无需任何 Cookie）

```http
POST https://chatglm.cn/chatglm/user-api/guest/access
Content-Type: application/json;charset=utf-8
Accept: text/event-stream
App-Name: chatglm
X-Device-Id: aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
X-Request-Id: <uuid4 hex>
X-App-Platform: pc
X-App-Version: 0.0.1
X-Timestamp: <x_timestamp()>
X-Nonce: <uuid4 hex>
X-Sign: <md5>

{}
```

真实响应（2026-12-05 实测，token 打码）：

```json
{"status":0,"message":"success","result":{
  "user_id":"6a3399cfd966fee42408fe48",
  "access_token":"eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiI...<MASKED>",
  "refresh_token":"eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiI...<MASKED>",
  "is_guest":true,"mode":1},
 "rid":"272728ed1d2d4407855cfaf4c58d53a2"}
```

JWT payload 关键字段（解码实测）：`{"uid":"...","device_id":"aaa...","is_guest":true,"mode":1,"type":"access","exp":...,"nbf":...,"iat":...,"jti":"..."}`
access_token 有效期 24h（exp-nbf=86400），refresh 180 天。

**签名是硬门槛**：同样请求去掉三件套后实测 →

```json
{"status":40011,"message":"bad request(40011)","result":null,"rid":"a15b691d769148729d04af5d4d642d32"}
```

---

## RequestBody

```json
{
  "assistant_id": "65940acff94777010aa6b796",
  "conversation_id": "",
  "messages": [
    { "role": "user",
      "content": [ { "type": "text", "text": "用一句话说明你是哪个模型" } ] }
  ]
}
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `assistant_id` | string | 是 | 默认助手 ID = `65940acff94777010aa6b796`（E4） |
| `conversation_id` | string | 是 | 首轮传 `""`，后续回传响应值；上下文服务端维护 |
| `messages` | array | 是 | **只放当前这一条 user 消息**，不要重放历史 |
| `messages[].content` | array | 是 | 必须 block 数组；传纯字符串 → 400 `invalid param` |
| `chat_mode` | string | 否 | 仅 `agent-api/*` 用 |

实测反例（均 400 `invalid param`）：`content` 传 `"hi"` 字符串；`prompt` 打 `backend-api/assistant/stream`；`messages` 打 `agent-api/chat/stream`。

---

## Response：SSE

`Content-Type: text/event-stream; charset=utf-8`，帧格式 `data:  {json}` + 空行（**`data:` 后两个空格**），**无 `event:` 行、无 `[DONE]`**，结束看 JSON 的 `status`。

真实抓包（2026-12-05，问「从1数到五」，19 帧，节选）：

```
data:  {"id":"6b13b29728b24658973f0c54","conversation_id":"6b13b29728b24658973f0c53","assistant_id":"65940acff94777010aa6b796","parts":[],"created_at":"2026-12-05 14:43:35","status":"init","last_error":{},"meta_data":{"if_plus_model":false,"plus_model_available":true,"if_increase_push":false}}

data:  {"id":"6b13b29728b24658973f0c54","conversation_id":"6b13b29728b24658973f0c53","assistant_id":"65940acff94777010aa6b796","parts":[{"id":"6b13b29728b24658973f0c54","logic_id":"9307d9b7-87bf-4ace-97aa-a20bb5866bec","role":"assistant","content":[{"type":"text","text":"1","tool_calls":{}}],"model":"moe_53f","meta_data":{"auto_glm_data":{}},"status":"init"}],"created_at":"2026-12-05 14:43:37","status":"init"}

... 中间每帧 text 为 1~2 字符增量 ...

data:  {"id":"6b13b29728b24658973f0c54","conversation_id":"6b13b29728b24658973f0c53","parts":[{"id":"6b13b29728b24658973f0c54","logic_id":"9307d9b7-...","role":"assistant","content":[{"type":"text","text":"好的，我来数：1、2、3、4、5 ✅","tool_calls":{}}],"model":"moe_53f","status":"finish"}],"status":"finish"}
```

逐帧实测统计（19 帧）：帧0 `status=init len=0`；帧1–16 为增量（`好的` / `，` / `1` / `、` ...）；**帧17 len=18 全文、帧18 `status=finish` 也是 len=18 全文**。

| 字段 | 含义 |
|---|---|
| 顶层 `status` | `init` 生成中 / `finish` 完成 / `intervene` 被风控打断 / `error` 失败 |
| `parts[0].content[].text` | **增量 delta**（末两帧例外，是全量） |
| `parts[0].model` | 实际路由模型，实测 `moe_53f` |
| `parts[0].logic_id` | 本轮逻辑 ID，续写要用 |
| `conversation_id` | 首帧返回，多轮必须回传 |

**核心坑**：末两帧把 text 换成完整全文，按 delta 拼会重复。正确姿势：

```python
if frame.get("status") == "finish":
    result = text_of(frame)   # 全量覆盖
else:
    buf += text_of(frame)     # 增量追加
```

### 多轮上下文实测

```
turn1  conversation_id=""                          "记住数字 42"
       -> conversation_id=6b13b5171bb3ace1f2b0e63e
turn2  conversation_id=6b13b5171bb3ace1f2b0e63e  "我刚才说记住的数字是多少？只答数字"
       -> "42"
```

上下文完全由服务端按 `conversation_id` 维护。

---

## 错误码

| status | 场景 | 实测原文 |
|---|---|---|
| `400` | 参数结构错 | `{"status":400,"message":"invalid param","result":null,"rid":"..."}` |
| `500` | 端点与 body 不匹配 | `{"status":500,"message":"internal server error",...}` |
| `40011` | 缺签名 | `{"status":40011,"message":"bad request(40011)",...}` |
| `10061` | 并发对话限制 | `{"status":10061,"message":"请等待其他对话生成完毕",...}` |
| `-1001` | 积分不足 | 前端弹充值框（E6 的 `v6()`） |
| SSE `event: FatalError` | 致命错误帧 | 前端直接抛 `FatalError` |
| `401` | token 过期 | 前端 refresh 后重试一次 |

常量文案（E10）：`cte="剩余积分不足，可购买积分充值包获得更多积分"`；上下文超限 `J_e="当前对话上下文长度已超出上限，无法继续处理..."`。

---

## Gotchas

1. `data:` 后**两个空格**，解析用 `line[5:].strip()`。
2. **没有 `[DONE]`**，靠 `status=="finish"` 收尾。
3. **末帧全量覆盖**，按 delta 拼会得到重复文本。
4. **每请求重签**，复用同一组 sign 会失败。
5. **X-Device-Id 必须稳定**，换 id 等于换设备，guest 配额/会话绑定失效。
6. **同 token 并发只允许 1 路**，第 2 路 `10061`；并发需多个 guest token。
7. `agent-api/chat/stream` 用 `prompt`，与 `backend-api` 的 `messages` 不通用。
8. `_u=""`：所有 URL 都相对 `https://chatglm.cn`，无独立 API 域名。

---

## 可运行实现

已落地 `tools/zhipu_api.py`（`sign_headers() / guest_token() / ask()`），可直接 import。核心函数：

```python
import hashlib, time, uuid

SALT = "8a1317a7468aa3ad86e997d08f3f31cb"

def sign_headers(device_id, token=None):
    t = str(int(time.time() * 1000))
    n = len(t); d = [int(c) for c in t]
    a = (sum(d) - d[n - 2]) % 10
    ts = t[:n - 2] + str(a) + t[n - 1:]
    nonce = uuid.uuid4().hex
    sign = hashlib.md5((ts + "-" + nonce + "-" + SALT).encode()).hexdigest()
    h = {
        "Content-Type": "application/json;charset=utf-8",
        "Accept": "text/event-stream",
        "App-Name": "chatglm",
        "X-Device-Id": device_id,
        "X-App-Platform": "pc",
        "X-App-Version": "0.0.1",
        "X-Request-Id": uuid.uuid4().hex,
        "X-Timestamp": ts, "X-Nonce": nonce, "X-Sign": sign,
        "Origin": "https://chatglm.cn",
        "Referer": "https://chatglm.cn/main/alltoolsdetail",
    }
    if token:
        h["Authorization"] = "Bearer " + token
    return h
```

### Java / OkHttp 移植要点

- `X-Timestamp`：`String t = String.valueOf(System.currentTimeMillis());`，对每个 `charAt(i)-'0'` 求和，减去 `charAt(n-2)-'0'`，`% 10`，再 `t.substring(0,n-2) + a + t.substring(n-1)`。**别用 Integer 回拼**（会丢位数）。
- `X-Nonce` / `X-Request-Id`：`UUID.randomUUID().toString().replace("-", "")`。
- `X-Sign`：`MessageDigest.getInstance("MD5")`，输入 `(ts+"-"+nonce+"-"+SALT).getBytes(UTF_8)`，输出 `%02x` 逐字节转小写 hex，**别用 `BigInteger.toString(16)`**（丢前导 0）。
- 流式：`Response.body().source().readUtf8Line()` 逐行，`startsWith("data:")` → `substring(5).trim()` → `JSONObject`；`status=="finish"` 时 break。
- OkHttp 默认透明 gzip 对 SSE 无障碍，不用额外处理。

---

## Evidence

文件 `probe/web/zhipu_index-65hz4Ce6.js`（1478393 B，md5 `905d24c19758a723fc1350ea603e1c72`；构建产物为超长行，给字节偏移 + 行号）

**E1 — 时间戳/Nonce/Sign 三件套（offset 511880, line 26）**

```js
function _G(){const t=Date.now().toString(),n=t.length,r=t.split("").map(s=>Number(s)),
a=(r.reduce((s,i)=>s+i,0)-r[n-2])%10;return t.substring(0,n-2)+a+t.substring(n-1,n)}
function wG(){return(cr.genV4()+"").replace(/-/g,"")}
function nb(){const e=_G(),t=wG();return{timestamp:e,xNonce:t,sign:gG(TPL)}}
```
（TPL 原文为反引号模板串：ts + "-" + nonce + "-8a1317a7468aa3ad86e997d08f3f31cb）

**E2 — md5 来源（offset 501469 / 511606, line 26；tf 定义 offset 357714）**

```js
var z5;function mG(){...var W=E();W.md5=W,W.md5.hmac=P(),i?e.exports=W:o.md5=W...}
var vG=mG();const gG=tf(vG);
```

**E3 — 固定头组装（offset 512050, line 26）**

```js
const Yd=()=>{const e=nb();return{"Content-Type":"application/json;charset=utf-8","App-Name":"chatglm",
"X-Device-Id":Gs(),"X-Request-Id":B1(),"X-App-Platform":ii,"X-App-Version":l9,
"X-Timestamp":e.timestamp,"X-Nonce":e.xNonce,"X-Sign":e.sign}}
```

**E4 — 默认助手 ID（offset 930250, line 45）**

```js
Z_e="69a8eb8b07d52ba3d6ba0baf",sk="65940acff94777010aa6b796",ch="68f0b8c110eea3e78b0e0e5e"
```

**E5 — 端点映射（offset 832880, line 37）**

```js
ni="engine_agent",Ia="chat_agent",Nb="work_agent",Or="main_chat",Fl="deep_thinking"
_u="",wte={[ni]:"/chatglm/mainchat-api/engine/stream",[Ia]:"/chatglm/agent-api/chat/stream",
[Fl]:"/chatglm/backend-api/assistant/stream",chat:"/chatglm/agent-api/chat/stream"},yte="/chatglm/agent-api/stream"
```

**E6 — SSE 帧解析与 status 判定（offset 830900, line 37）**

```js
onmessage(R){const M=fte(R.data);
 if(v6(M))throw S.onFinish("error_fatal"),new Sc(cte,...);
 if(R.event==="FatalError")throw S.onFinish("error_fatal"),new Sc(R.data);
 s&&s(R.data,R),S.onChunk(),
 (M==null?void 0:M.status)==="finish"?S.onFinish("success")
 :(M==null?void 0:M.status)==="intervene"?S.onFinish("error_fatal")
 :(M==null?void 0:M.status)==="error"&&S.onFinish("error_stream")}
```
`v6=e=>(e==null?void 0:e.status)!==-1001?!1:(ite.openPointsRechargeDialog(),lte.getUserInfo(),!0)`（offset 828779）

**E7 — guest 令牌接口（offset 512740, line 26）**

```js
xG=async()=>(await dn.post("/chatglm/user-api/guest/access",{},{headers:Yd(),timeout:1e4})).data
```

**E8 — Authorization 注入（offset 829780, line 37）**

```js
v&&(P?T.set("Authorization",BC+"Bearer "+P+BC):T.delete("Authorization"))
```
（BC 原文为反引号；`pr=()=>Nl.get("chatglm_token")` 见 offset 518262）

**E9 — 设备 ID 持久化（offset 128838, line 3）**

```js
function B1(){return(cr.genV4()+"").replace(/-/g,"")}
function Gs(){let e=localStorage.getItem("chatglm-deid");return e||(e=B1(),localStorage.setItem("chatglm-deid",e),e)}
```

**E10 — 错误文案常量（offset 828700 / 930300）**

```js
cte="剩余积分不足，可购买积分充值包获得更多积分"
J_e="当前对话上下文长度已超出上限，无法继续处理。建议您开启一段新对话，或精简输入内容后再试"
```
