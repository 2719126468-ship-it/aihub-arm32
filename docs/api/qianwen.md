# 千问 qianwen.com — Web 对话接口

状态：**路径与请求体已定位；对话端点有强制签名（baxia/ACS），匿名直连被 403。**
匿名能跑通的只有读类接口（会话列表 / 消息列表）。

---

## Endpoint

| 用途 | Method | URL | 匿名可用 |
|---|---|---|---|
| **对话流（主用）** | POST | `https://chat2.qianwen.com/api/v2/chat` | ✗ 403 签名错误 |
| 取消生成 | POST | `https://chat2.qianwen.com/api/v1/chat/cancel` | ✗ |
| 会话列表 | POST | `https://chat2-api.qianwen.com/api/v2/session/page/list` | **✓ 200** |
| 消息列表 | GET | `https://chat2-api.qianwen.com/api/v1/session/msg/list` | **✓ 200**（code 10008 = session 不存在） |
| 会话增量 | POST | `https://chat2-api.qianwen.com/api/v2/session/changes` | ✓ |
| 删除会话 | POST | `https://chat2-api.qianwen.com/api/v1/session/delete` | ✓ |
| 标记已读 | POST | `https://chat2-api.qianwen.com/api/v1/session/read` | ✓ |
| 安全令牌注册 | POST | `https://sec.qianwen.com/security/external/access/register` | 需真实设备指纹 |

**两个域名分工**（E1）：
- `chat2.qianwen.com` = QX.CHAT，**写/对话**，带签名闸门
- `chat2-api.qianwen.com` = QX.CHAT_NA，**读/无签**（NA = No Auth），只校验公共参数 `ut`

实测 `/api/v2/chat` 打到 `chat2-api.qianwen.com` 是 404（E2），路径确实只挂 chat2。

---

## Headers

| Header | 值 | 必填 | 说明 |
|---|---|---|---|
| `Content-Type` | `application/json` | 是 | |
| `Accept` | `*/*` 或 `text/event-stream` | 是 | 对话流给 SSE |
| `Origin` / `Referer` | `https://www.qianwen.com` / `https://www.qianwen.com/` | 是 | |
| `User-Agent` | 桌面 Chrome UA | 是 | 影响 `fr` 判定 |
| `x-user-id` | 用户 uId | 登录后 | 仅 host ∈ chat2 系列时由 `E()` 注入（E3） |
| `bx-umidtoken` | umid token | 签名链路 | AWSC SDK 生成（E15） |
| `eo-clt-*` 系列 | — | 签名链路 | 见 ACS 表（E12） |

**没有 `X-Sign` 头**。千问把签名放在 **query string**（E5）：

```js
p=_(p,{nonce:i.nonce,sign_type:i.sign_type,timestamp:i.timestamp,sign:i.sign})
```

---

## Query 公共参数（必填，读接口也要）

JS 原文（E6）：

```js
return{biz_id:i,chat_client:"h5",device:"pc",fr:o,pr:a,ut:l,la:c,tz:...,wv:...}
```

| 参数 | 值 | 说明 |
|---|---|---|
| `biz_id` | `ai_qwen` | 主站业务线；Quark 端 `ai_chat_v2` |
| `chat_client` | `h5` | 固定 |
| `device` | `pc` | 固定 |
| `fr` | `pc` / `h5` / `mac` / `win` | 客户端形态 |
| `pr` | `qwen` / `qwen-i18n` / `kkpcweb` | 产品线 |
| `ut` | 32 位 hex | **utdid，必须给**（缺了返 `10001 msg:"ut"`） |
| `la` | `zh-CN` | 语言 |
| `tz` | `Asia/Shanghai` | 时区 |
| `wv` | `4.17.1` | 前端版本 |

实测：加 `ut` 后 `/api/v2/session/page/list` 从 `400 {"code":10001,"msg":"ut"}` 变 `200 {"code":0,"msg":"success"}`（E7）。

---

## RequestBody（/api/v2/chat）

字段来源 JS（E8）：

```js
return{...s.paramsExtra?{params_extra:L(s.paramsExtra)}:{},
 req_id:n, parent_req_id:w, relate_req_id:R, messages:b,
 scene:...||"chat", sub_scene:...||"", scene_param:x,
 ...P?{operation_type:P}:{},
 ...void 0!==T?{res_id:T,..."mos"===s.aiToolScene?{rebind:1}:{}}:{},
 session_id:e.id, ...s.groupId?{group_id:s.groupId}:{},
 biz_id:...||"", agent_id:..., topic_id:...}
```

```json
{
  "req_id": "<32 hex 随机>",
  "session_id": "",
  "biz_id": "ai_qwen",
  "scene": "chat",
  "scene_param": "first_turn",
  "messages": [
    { "role": "user", "content": [ { "type": "text", "text": "你好" } ] }
  ]
}
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `req_id` | string | 是 | 每轮新 32 hex；取消/续写复用 |
| `session_id` | string | 是 | 首轮 `""`，之后回传 |
| `messages` | array | 是 | 结构化消息数组，`content` 是 block 数组 |
| `scene` | string | 是 | 默认 `chat` |
| `scene_param` | string | 否 | `first_turn` / `continue_chat` / `retry`（E9） |
| `parent_req_id` / `relate_req_id` | string | 否 | 重生成/分支时指向前一轮 |
| `res_id` | string | 否 | 重新推理时指定被替换的答案 |
| `biz_id` | string | 是 | `ai_qwen` |

**注意**：字段全部来自 JS 原文，**未取得 200 响应验证**（签名先拦），标为「源码证据，未运行验证」。

---

## Response：SSE

`/api/v2/chat` 走 SSE（前端自研 SSE-over-XHR，重试配置见 E10）。帧内是 `data` 数组，`content` 用 `content_type` 区分 text / thinking / 搜索卡片。

**未取得真实帧**——被 403 挡在门外，此处不臆测。

---

## Auth：两层签名

### 第 1 层 ACS（baxia）——签名头，已静态还原

`calculateSignature` 原文（E11）：

```js
async calculateSignature(e,t,i,r,n,s){
  let a=${r}:${n},
      o=this.processBody({body:s,secretKey:a}),
      c=${e}${t}${this.kp||""}${i}${o||""};
  F("加签原文: ",c), F("加签盐: ",a);
  let h=new U("SHA-256","TEXT",{hmacKey:{value:a,format:"TEXT"}});
  h.update(c);
  return {sign:h.getHMAC("B64"), bodySign:o};
}
```

算法：

```text
key      = sacsft + ":" + timestamp
bodySign = Base64( HMAC-SHA256( key, rawBody ) )      # rawBody 空则省略
signText = dvidn + ve + kp + keysJoinedByComma + bodySign
sign     = Base64( HMAC-SHA256( key, signText ) )
```

对应请求头（E12）：

```js
{"clt-acs-sign":n,"clt-acs-reqt":t.toString(),"clt-acs-request-params":e,
 "eo-clt-dvidn":...,"eo-clt-sacsft":s,"eo-clt-snver":...,
 "eo-clt-actkn":h["eo-clt-actkn"],"eo-clt-acs-ve":o,"clt-acs-caer":"vrad",
 "eo-clt-acs-kp":this.kp||"", ...a?{"clt-acs-bfg":a}:{}}
```

`sacsft` 来自 `/security/external/access/register?chid=<chid>`（E13），body 需浏览器指纹：

```js
o=JSON.stringify({...r,unifyRelateGenerate:config.scenes,fingerprint:a,businessScene:...,chid:i}),
c=f().baApi.host+"/security/external/access/register?chid="+i
```
`baApi.host` = `https://sec.qianwen.com`（prod/cn，E14）
公共头：`bx-umidtoken` / `eo-clt-sftcnt` / `clt-acs-caer:"vrad"` / `eo-clt-acs-bx-intss`（E15）

### 第 2 层 `sign` query 参数 —— **原语未下发，静态不能还原**

```js
let u=i.toUpperCase(), d=${u}${n}${l}${c};
return{timestamp:r,nonce:o,sign_type:2,sign:await y.default.sign({text:d,salt:"quark"})}
```

`n`=path，`l`=按 key 升序拼接的 `k=v&...`（值 URL 编码），`c`=body 的 md5 hex（E16）。

`y = t(802488)` 是 **webpack 懒加载模块**。我扫了主包 3 个文件 + 全部 **252 个 `js/async/*.js` chunk，模块 802488 零命中 —— 原语不在任何已下发文件里。

> **结论：`sign` 原语为 JS 懒加载/独立下发，静态无法还原。**

已实测 7 种猜测（md5 / sha1 / sha256 / hmac-sha256 / hmac-sha1，盐前/盐后），全 `403 EX015`（E17）。

### 回落方案 A（推荐）：WebView 内让页面自己算

Android 侧唯一稳的路：**WebView 打开 `https://www.qianwen.com`，注入 JS 发请求，把 SSE 文本经 `addJavascriptInterface` 回传**。Cookie 与签名都由页面持有，Kotlin 不碰签名。

```javascript
// 页面控制台 / WebView evaluateJavascript
const body = {
  req_id: crypto.randomUUID().replace(/-/g,''),
  session_id: "", biz_id: "ai_qwen", scene: "chat", scene_param: "first_turn",
  messages: [{ role: "user", content: [{ type: "text", text: "你好" }] }]
};
const q = new URLSearchParams({
  biz_id: "ai_qwen", chat_client: "h5", device: "pc", fr: "pc", pr: "qwen",
  ut: "<UTDID>", la: "zh-CN", tz: "Asia/Shanghai", wv: "4.17.1"
});
const resp = await fetch("https://chat2.qianwen.com/api/v2/chat?" + q, {
  method: "POST", credentials: "include",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify(body)
});
const reader = resp.body.getReader(), dec = new TextDecoder();
for (;;) { const {done, value} = await reader.read(); if (done) break;
  window.AndroidBridge.onChunk(dec.decode(value)); }
```

### 回落方案 B：Cookie + UA 直连（只能打通读接口）

```http
POST /api/v2/session/page/list?biz_id=ai_qwen&chat_client=h5&device=pc&fr=pc&pr=qwen
     &ut=<UTDID>&la=zh-CN&tz=Asia%2FShanghai&wv=4.17.1
Content-Type: application/json
Origin: https://www.qianwen.com
Referer: https://www.qianwen.com/
Cookie: tongyi_sso_ticket=<TOKEN>; cna=<CNA>; xlly_s=<XLLY>

{"page":1,"page_size":20}
```

### 回落方案 C：手搓 ACS + sign 占位（结构完整，sign 层待补原语）

```http
POST /api/v2/chat?biz_id=ai_qwen&chat_client=h5&device=pc&fr=pc&pr=qwen
    &ut=<UTDID>&la=zh-CN&tz=Asia%2FShanghai&wv=4.17.1
    &timestamp=<ms>&nonce=<11位 [0-9a-z]>&sign_type=2&sign=<SIGN>
Content-Type: application/json
Origin: https://www.qianwen.com
Referer: https://www.qianwen.com/
Cookie: tongyi_sso_ticket=<TOKEN>; cna=<CNA>; xlly_s=<XLLY>
x-user-id: <UID>
bx-umidtoken: <UMID>
clt-acs-sign: <B64>
clt-acs-reqt: <MS>
clt-acs-request-params: req_id,session_id,biz_id,scene,scene_param,messages
eo-clt-dvidn: <DEVID>
eo-clt-sacsft: <SACSFT>
eo-clt-snver: <SNVER>
eo-clt-actkn: <ACTKN>
eo-clt-acs-ve: 1.0.0
clt-acs-caer: vrad
eo-clt-acs-kp: <KP>

{"req_id":"...","session_id":"","biz_id":"ai_qwen","scene":"chat","scene_param":"first_turn",
 "messages":[{"role":"user","content":[{"type":"text","text":"你好"}]}]}
```

---

## 错误码

| HTTP | code | 场景 | 实测原文 |
|---|---|---|---|
| 403 | `EX015` | 签名错/缺 | `{"status":1,"code":"EX015","msg":"签名错误","data":{}}` |
| 400 | `10001` | 缺公共参数 | `{"code":10001,"httpCode":400,"msg":"ut","success":false,"trace_id":"..."}` |
| 400 | `10008` | session 不存在 | `{"code":10008,"httpCode":400,"msg":"session不存在","success":false,...}` |
| 200 | `0` | 成功 | `{"trace_id":"...","code":0,"msg":"success","success":true,"httpCode":200}` |
| 404 | — | 路径不在该 host | `{"timestamp":"...","status":404,"error":"Not Found","message":"No message available","path":"..."}` |

---

## Gotchas

1. **两个 host 别混**：写走 `chat2.qianwen.com`（签名），读走 `chat2-api.qianwen.com`（只要 `ut`）。
2. **`ut` 是硬门槛**：缺了全 400 `10001`；AWSC 的 `ucparams` 可取，直接给 32 hex 也实测通过。
3. **签名在 query 不在 header**：`timestamp/nonce/sign_type/sign`。
4. **`sign` 前会重排 query**：key 升序、值 URL 编码、`sign` 自身排除。
5. **读接口不要 ACS**：`/api/v2/session/page/list` 匿名 200，可做连通性活体检测。
6. **对话有 baxia 闸门**：`shouldGateBaxia` 强制等 baxia ready，超时报 `BaxiaReadyTimeout`（E18）。
7. **SSE 重试**：`initialInterval:2000, exponentialThreshold:6000, linearIncrement:1000, maxInterval:10000, maxRetries:3`（E10）。
8. **`biz_id` 随入口变**：Quark 浏览器是 `ai_chat_v2`，别写死。

---

## Evidence

主包：`g.alicdn.com/code/npm/@ali/qianwen-web/4.17.1/web/js/{pre,core-libs,main}.js`
pre.js 336650 B / 8 行；chunk 为超长单行，给字节偏移。

**E1 — 域名表（pre.js offset 120101）**

```js
(0,k.ng)({[_.QX.CHAT]:{prod:"chat2.qianwen.com",pre:"pre-chat2-ea.qianwen.com"},
[_.QX.CHAT_NA]:{prod:"chat2-api.qianwen.com",pre:"pre-chat2-api-na.qianwen.com"},
[_.QX.QUARK_MOS]:{prod:"quark-mos-api.qianwen.com",...}, ...})
```

**E2 — 路径只挂 chat2（实测）**

```
POST chat2-api.qianwen.com/api/v2/chat  -> 404 {"timestamp":"...","status":404,"error":"Not Found","path":"/api/v2/chat"}
POST chat2.qianwen.com/api/v2/chat       -> 403 {"status":1,"code":"EX015","msg":"签名错误","data":{}}
```

**E3 — x-user-id 注入（pre.js offset 201300）**

```js
function E(e,n){if(!P(e))return;let i=null==(t=(0,A.ed)())?void 0:t.uId;i&&(n["x-user-id"]=i)}
```
`P(e)` 白名单含 `chat2-api-router.qianwen.com, chat2-api.qianwen.com, chat2.qianwen.com, pre-chat2-api-na.qianwen.com ...`

**E4 — 签名触发条件（pre.js offset 206188）**

```js
if(null!=n?n:["/api/v1/session/msg/list","/api/v1/chat/snap","/api/v2/chat","/api/v1/chat/cancel","/ws/v1/web/asr"].includes(f))
{ ... let n=await N({signData:e,signScene:a,businessScene:s,body:h?d:void 0});
      w={...n.signedHeaders}, p=_(p,{nonce:n.nonce,timestamp:n.timestamp}) }
```

**E5 — sign 进 query（pre.js offset 205264）**

```js
p=_(p,{nonce:i.nonce,sign_type:i.sign_type,timestamp:i.timestamp,sign:i.sign})
```

**E6 — 公共参数构造（pre.js offset 201400 附近）**

```js
let a=n?"kkpcweb":location.hostname.endsWith("qwen.com")?"qwen-i18n":"qwen",
 o=n?u.cX?"mac":"win":(t=(0,u.BM)())||((0,u.Fr)()?"h5":u.cX&&u.Uw?"mac":u.uF&&u.Uw?"win":"pc"),
 l=await k(), c=(0,s.UK)()||"";
return{biz_id:i,chat_client:"h5",device:"pc",fr:o,pr:a,ut:l,la:c,tz:...,wv:...}
```

**E7 — 读接口匿名 200（实测）**

```
POST chat2-api.qianwen.com/api/v2/session/page/list?biz_id=ai_qwen&chat_client=h5&device=pc&fr=pc&pr=qwen&ut=0123456789abcdef0123456789abcdef&la=zh-CN&tz=Asia%2FShanghai&wv=4.17.1
-> 200 {"trace_id":"213e027917964540776918664e0efb","code":0,"msg":"success","success":true,"httpCode":200}

GET chat2-api.qianwen.com/api/v1/session/msg/list?<同上>&session_id=&page_size=2&return_response_messages=true&event_filter=all
-> 200 {"code":10008,"httpCode":400,"msg":"session不存在","success":false,"trace_id":"..."}
```

**E8 — 对话 body 字段（chunk 24628 offset 55653）**

```js
return{...s.paramsExtra?{params_extra:L(s.paramsExtra)}:{},req_id:n,parent_req_id:w,relate_req_id:R,
messages:b,scene:...||"chat",sub_scene:...,scene_param:x,...P?{operation_type:P}:{},
...void 0!==T?{res_id:T,..."mos"===s.aiToolScene?{rebind:1}:{}}:{},session_id:e.id,
...s.groupId?{group_id:s.groupId}:{},biz_id:...||"",agent_id:...,topic_id:...}
```

**E9 — scene_param 三态（chunk 24628 offset 55200）**

```js
return(i.relateReqId)?{sceneParam:"retry",operationType:i.regenerateType||"regenerate"}
                     :{sceneParam:s.length<=1?"first_turn":"continue_chat"}
```

**E10 — SSE 重试配置（pre.js offset 118865）**

```js
{sse:{disable:!1,initialInterval:2e3,exponentialThreshold:6e3,linearIncrement:1e3,maxInterval:1e4,maxRetries:3},http:{...}}
```

**E11 — ACS 签名算法（chunk 27542 offset 31484）逐字**

```js
async calculateSignature(e,t,i,r,n,s){
 let a=${r}:${n},
     o=this.processBody({body:s,secretKey:a}),
     c=${e}${t}${this.kp||""}${i}${o||""};
 F("加签原文: ",c),F("加签盐: ",a);
 let h=new U("SHA-256","TEXT",{hmacKey:{value:a,format:"TEXT"}});
 h.update(c);
 return{sign:h.getHMAC("B64"),bodySign:o}
}
```

`processBody`（同文件 offset 32500）：`new U("SHA-256","UINT8ARRAY",{hmacKey:{value:i,format:"TEXT"}}); n.update(e); return n.getHMAC("B64")`

**E12 — ACS 头表（chunk 27542 offset 31755）**

```js
return{"clt-acs-sign":n,"clt-acs-reqt":t.toString(),"clt-acs-request-params":e,
"eo-clt-dvidn":this.baseBaxiaInfo["eo-clt-dvidn"],"eo-clt-sacsft":s,
"eo-clt-snver":this.baseBaxiaInfo["eo-clt-snver"],"eo-clt-actkn":h["eo-clt-actkn"],
"eo-clt-acs-ve":o,"clt-acs-caer":"vrad","eo-clt-acs-kp":this.kp||"",...a?{"clt-acs-bfg":a}:{}}
```

**E13 — 令牌注册（chunk 27542 offset 28704）**

```js
let t,i=j(),r=await this.getBrowserFeatures(),n=await this.getCommonBaxiaHeaders(),
    s=...,a=await this.getBrowserFP(),
    o=JSON.stringify({...r,unifyRelateGenerate:...,fingerprint:a,businessScene:...,chid:i}),
    c=f().baApi.host+"/security/external/access/register?chid="+i;
```

**E14 — baApi host（chunk 27542 offset 325）**

```js
prod:{cn:{baApi:{host:"https://sec.qianwen.com"},timestampApi:{host:"https://sec.qianwen.com"},
cookieConfig:{domain:".qianwen.com"},USER_ID_COOKIE_KEY:"tongyi_sso_ticket_hash",...}}
```

**E15 — baxia 公共头（chunk 27542 offset 26482）**

```js
async getCommonBaxiaHeaders(){let e=await this.tryGetUmidToken();
 return{"bx-umidtoken":e,"eo-clt-sftcnt":this.config.signCount,"clt-acs-caer":"vrad",
        "eo-clt-acs-bx-intss":this.useBack||!e?2:1}}
```

**E16 — sign 原文拼接（pre.js offset 200700）**

```js
let c=""; a&&(... "object"==typeof a&&Object.keys(a).length>0?c=q()(JSON.stringify(a)):...);
let u=i.toUpperCase(), d=${u}${n}${l}${c};
return{timestamp:r,nonce:o,sign_type:2,sign:await y.default.sign({text:d,salt:"quark"})}
```
`l` 构造（offset 200560）：`Object.entries(s).sort(...).filter(...).map(([n,t])=>n+"="+encodeURIComponent(t)).join("&")`

**E17 — 原语未下发 + 7 种猜测全败（实测）**

```
md5(t+salt) / md5(salt+t) / md5(t) / sha256(t+salt) / hmac_sha256(t,"quark") / hmac_sha1(t,"quark") / sha1(t+salt)
-> 全部 403 {"status":1,"code":"EX015","msg":"签名错误","data":{}}

扫描范围：主包 3 个 + js/async/*.js 共 252 个 chunk
搜索 "802488(" / "802488:" / salt:"quark"
结果：0 命中，模块定义不在任何已下发文件里
```

**E18 — baxia 就绪闸门（chunk 12088 offset 91800）**

```js
let eW="/api/v2/chat",eB=!1;
class eG extends eF.v{ send(e){ this.shouldGateBaxia="POST"===e.method&&new URL(e.url,location.href).pathname===eW; super.send(e) }
 ... if(!e){let e=Error("Timed out waiting for Baxia before sending chat"); e.name="BaxiaReadyTimeout"; ...} }
```
