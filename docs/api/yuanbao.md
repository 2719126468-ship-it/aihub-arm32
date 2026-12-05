# 腾讯元宝（yuanbao.tencent.com）Web API

状态：**需要完整登录态 + 腾讯风控头**。实测 2026-12-05。

## 1. 前端结构

元宝是 Next.js，页面 16 个 chunk，关键命中（grep 原始）：

```
yuanbao_index.9f01f6b124c522b2.js         -> t-userid / x-agentid / authorization / Bearer / traceid
yuanbao_yb_v2_yb-chat.587780ec7ffbe486.js -> traceid
yuanbao_yb_v2_vendor_tencent_core.js      -> 腾讯内部 SDK
```

## 2. 必带请求头

| Header | 说明 |
|---|---|
| `t-userid` | 用户 id，登录后才有明文值 |
| `x-agentid` | 智能体 id |
| `Authorization` | `Bearer <token>` |
| `traceid` / `x-request-id` | 每次随机 |

## 3. 实测证据

```
POST https://yuanbao.tencent.com/api/chat/completions  -> 403（空 body）
POST https://yuanbao.tencent.com/api/v1/chat           -> 404（空 body）
POST https://yuanbao.tencent.com/api/chat              -> 404（空 body）
GET  https://yuanbao.tencent.com/api/user/info         -> 404（空 body）
GET  https://yuanbao.tencent.com/api/config            -> 404（空 body）
```

**关键差异**：元宝错误响应 body 全空，状态码是 403 而不是 401。
说明最前面是腾讯自研网关（TGW / 天御）在拦，不是应用层返回。
没有登录态连路由都枚举不出来。

## 4. 两条可行路

### A. Cookie 直连（客户端已实现）

浏览器登录元宝 → 导出 Cookie（`hy_user` / `hy_token` / `hy_source` 等）→ 客户端带上整串 Cookie + 上面的头。
元宝没有阿里那种 h5 签名体系，鉴权就是 Cookie + `Authorization: Bearer`，所以这条路不需要逆向签名。

### B. 官方混元 API（推荐）

```
POST https://api.hunyuan.cloud.tencent.com/v1/chat/completions
Authorization: Bearer <HUNYUAN_API_KEY>
{"model":"hunyuan-turbos-latest","messages":[{"role":"user","content":"hi"}],"stream":true}
```

纯标准 SSE。`hunyuan-lite` 完全免费。

## 5. 为什么不在客户端硬编码元宝接口

1. body 结构没抓到真实样本，硬编码必然 400
2. 腾讯网关按 UA / 设备指纹 / 频率二次校验
3. 风控一升级客户端就要发版 —— WebView 壳天然免疫

所以 `app-native` 的元宝 provider 只做 Cookie 透传 + 可改 baseURL，稳定通道是方式 B。