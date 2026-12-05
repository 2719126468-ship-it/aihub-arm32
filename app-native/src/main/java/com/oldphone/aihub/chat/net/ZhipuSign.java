package com.oldphone.aihub.chat.net;

import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;

/**
 * 智谱清言（chatglm.cn）请求签名。
 *
 * 算法从 www.chatglm.cn 主 bundle（index-*.js）静态还原，2026-12-05 实测通过：
 *
 * <pre>
 * function _G(){const t=Date.now().toString(),n=t.length,r=t.split("").map(s=>Number(s)),
 *   a=(r.reduce((s,i)=>s+i,0)-r[n-2])%10;
 *   return t.substring(0,n-2)+a+t.substring(n-1,n)}
 * function wG(){return(cr.genV4()+"").replace(/-/g,"")}
 * function nb(){const e=_G(),t=wG();
 *   return{timestamp:e,xNonce:t,sign:gG(`${e}-${t}-8a1317a7468aa3ad86e997d08f3f31cb`)}}
 * </pre>
 *
 * 即 X-Timestamp 不是裸时间戳：把毫秒串倒数第二位替换成「各位数字和减去原倒数第二位，取模 10」的校验位。
 * X-Sign 是 md5("ts-nonce-SALT") 的小写 hex，盐硬编码在 bundle 里，不是 HMAC。
 */
public final class ZhipuSign {

    /** bundle 里硬编码的 md5 盐 */
    private static final String SALT = "8a1317a7468aa3ad86e997d08f3f31cb";

    public static final String APP_NAME = "chatglm";
    public static final String APP_PLATFORM = "pc";
    public static final String APP_VERSION = "0.0.1";

    private ZhipuSign() {
    }

    /** _G()：带校验位的时间戳字符串 */
    public static String timestamp() {
        String t = String.valueOf(System.currentTimeMillis());
        int n = t.length();
        int sum = 0;
        for (int i = 0; i < n; i++) {
            sum += t.charAt(i) - '0';
        }
        int check = (sum - (t.charAt(n - 2) - '0')) % 10;
        if (check < 0) {
            check += 10;
        }
        return t.substring(0, n - 2) + check + t.charAt(n - 1);
    }

    /** wG()：UUIDv4 去横线 */
    public static String nonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** gG()：md5 小写 hex */
    public static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 不可用", e);
        }
    }

    /** nb()：一次签名三元组 */
    public static String[] sign() {
        String ts = timestamp();
        String nc = nonce();
        String sg = md5(ts + "-" + nc + "-" + SALT);
        return new String[]{ts, nc, sg};
    }

    /**
     * 把签名写进请求头。deviceId 必须长期稳定（至少在 token 生命周期内），
     * 否则服务端会判设备漂移。
     */
    public static void apply(java.util.Map<String, String> headers, String deviceId) {
        String[] s = sign();
        headers.put("Content-Type", "application/json;charset=utf-8");
        headers.put("App-Name", APP_NAME);
        headers.put("X-Device-Id", deviceId != null ? deviceId : nonce());
        headers.put("X-Request-Id", nonce());
        headers.put("X-App-Platform", APP_PLATFORM);
        headers.put("X-App-Version", APP_VERSION);
        headers.put("X-Timestamp", s[0]);
        headers.put("X-Nonce", s[1]);
        headers.put("X-Sign", s[2]);
    }

    /** 匿名 guest token 端点（实测 200，返回 result.access_token） */
    public static final String GUEST_ACCESS_PATH = "/chatglm/user-api/guest/access";

    /** 桌面 Chrome UA：智谱按 UA 推断 X-App-Platform，用桌面 UA 才走 pc 分支 */
    public static final String UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";

    /** 生成一个新的设备 id（32 位 hex，无横线） */
    public static String newDeviceId() {
        return nonce();
    }
}