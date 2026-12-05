package com.oldphone.aihub.gecko;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.mozilla.geckoview.WebResponse;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.Map;

/**
 * 下载：把 Gecko 的 onExternalResponse 落到公共 Download 目录。
 *
 * ============ 两条路 ============
 * 路线 A（默认）：把 response.uri 交给系统 DownloadManager。
 *   优点：断点续传、通知栏进度、无需自建前台服务、零 native。
 *   缺点：DownloadManager 自己发请求，**带不上页面的 Cookie**，
 *        需要登录态的下载会拿到 401/403。
 *
 * 路线 B（兜底）：直接把 response.body（已经连好的 InputStream）写到文件。
 *   优点：天然带上页面当时的 Cookie / Referer / 头。
 *   缺点：没有断点续传，大文件在 32 位进程里要小心（这里用 64KB buffer 流式写，
 *        不整体进内存，所以 100MB 级别也扛得住）。
 *
 * 判定：HTTP 状态 200 且 response.body 非空 → 先试 A；A 失败或 URI 不是 http(s)
 * → 立刻走 B。两条都失败才提示用户。
 */
public final class Downloads {

    private static final String TAG = "GeckoDownload";
    private static final int BUF = 64 * 1024;

    private Downloads() {
    }

    /** 入口：从 Gecko 的 WebResponse 发起下载 */
    public static void enqueueFromResponse(@NonNull Context context,
                                           @NonNull WebResponse response,
                                           @Nullable String userAgent) {
        String uri = response.uri;
        String mime = header(response, "Content-Type");
        String disposition = header(response, "Content-Disposition");
        String fileName = resolveFileName(uri, disposition, mime);

        if (uri != null && (uri.startsWith("http://") || uri.startsWith("https://"))) {
            long id = enqueue(context, uri, userAgent, disposition, mime, null, fileName);
            if (id >= 0) {
                toast(context, "开始下载：" + fileName);
                return;
            }
            Log.w(TAG, "DownloadManager enqueue failed, fallback to body relay");
        }

        // 兜底：直接读已连接的 body
        if (response.body != null) {
            relayToDisk(context, response.body, fileName);
        } else {
            toast(context, "下载失败：无法获取文件流");
        }
    }

    /**
     * 路线 A：系统 DownloadManager。
     *
     * @return 任务 id；负值表示失败
     */
    public static long enqueue(@NonNull Context context, @NonNull String url,
                               @Nullable String userAgent, @Nullable String contentDisposition,
                               @Nullable String mimeType, @Nullable String cookie,
                               @Nullable String explicitName) {
        try {
            String fileName = explicitName != null ? explicitName
                    : resolveFileName(url, contentDisposition, mimeType);
            String mime = normalizeMime(url, mimeType);

            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(fileName);
            request.setDescription("AI 聚合 Gecko 下载");
            request.setMimeType(mime);
            request.allowScanningByMediaScanner();
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, fileName);
            if (userAgent != null && !userAgent.isEmpty()) {
                request.addRequestHeader("User-Agent", userAgent);
            }
            if (cookie != null && !cookie.isEmpty()) {
                request.addRequestHeader("Cookie", cookie);
            }
            request.setAllowedOverMetered(true);
            request.setAllowedOverRoaming(true);

            DownloadManager dm =
                    (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) {
                return -1L;
            }
            return dm.enqueue(request);
        } catch (Throwable t) {
            Log.e(TAG, "enqueue failed for " + url, t);
            return -1L;
        }
    }

    /**
     * 路线 B：把已连接的 body 流式写到公共 Download 目录。
     * 用 64KB buffer，不整体读进内存 —— 32 位机堆上限只有 ~192MB。
     */
    public static void relayToDisk(@NonNull Context context,
                                   @NonNull InputStream body,
                                   @NonNull String fileName) {
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            OutputStream os = null;
            long total = 0;
            try {
                java.io.File dir = Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS);
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new java.io.IOException("cannot create " + dir);
                }
                java.io.File out = new java.io.File(dir, fileName);
                os = new java.io.FileOutputStream(out);
                byte[] buf = new byte[BUF];
                int n;
                while ((n = body.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    total += n;
                }
                os.flush();
                final long size = total;
                Log.i(TAG, "relay done " + out.getAbsolutePath() + " bytes=" + size);
                ui.post(() -> Toast.makeText(context,
                        "已保存到 Download/" + fileName, Toast.LENGTH_LONG).show());
            } catch (Throwable t) {
                Log.e(TAG, "relay failed", t);
                ui.post(() -> Toast.makeText(context,
                        "下载失败：" + t.getMessage(), Toast.LENGTH_LONG).show());
            } finally {
                closeQuietly(os);
                closeQuietly(body);
            }
        }, "gecko-dl").start();
    }

    // ---------------- 文件名 / MIME ----------------

    /**
     * 从 URL / Content-Disposition 推断文件名。
     * 优先 filename*=UTF-8''xxx，其次 filename="xxx"，最后取 URL 最后一段。
     */
    @NonNull
    public static String resolveFileName(@NonNull String url,
                                         @Nullable String contentDisposition,
                                         @Nullable String mimeType) {
        String name = null;

        if (contentDisposition != null) {
            String lower = contentDisposition.toLowerCase(Locale.ROOT);
            int starIdx = lower.indexOf("filename*=");
            if (starIdx >= 0) {
                String raw = contentDisposition.substring(starIdx + "filename*=".length()).trim();
                int semi = raw.indexOf(';');
                if (semi > 0) {
                    raw = raw.substring(0, semi);
                }
                raw = raw.replace("\"", "").trim();
                int quote = raw.indexOf("''");
                if (quote >= 0) {
                    raw = raw.substring(quote + 2);
                }
                name = decodeSafe(raw);
            }
            if (name == null || name.isEmpty()) {
                int idx = lower.indexOf("filename=");
                if (idx >= 0) {
                    String raw = contentDisposition.substring(idx + "filename=".length()).trim();
                    int semi = raw.indexOf(';');
                    if (semi > 0) {
                        raw = raw.substring(0, semi);
                    }
                    name = raw.replace("\"", "").trim();
                }
            }
        }

        if (name == null || name.isEmpty()) {
            try {
                String path = Uri.parse(url).getLastPathSegment();
                if (path != null && !path.isEmpty()) {
                    name = path;
                }
            } catch (Throwable ignored) {
                // URL 非法走兜底名
            }
        }

        if (name == null || name.isEmpty()) {
            String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(
                    mimeType == null ? "application/octet-stream" : mimeType);
            name = "download_" + System.currentTimeMillis() + (ext == null ? "" : "." + ext);
        }

        // 清理 DownloadManager 不接受的字符
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (name.isEmpty()) {
            name = "download_" + System.currentTimeMillis();
        }
        if (name.length() > 120) {
            name = name.substring(name.length() - 120);
        }
        return name;
    }

    @NonNull
    private static String normalizeMime(@NonNull String url, @Nullable String mimeType) {
        String mime = mimeType;
        if (mime != null) {
            // Content-Type 可能带 charset，DownloadManager 只要主类型
            int semi = mime.indexOf(';');
            if (semi > 0) {
                mime = mime.substring(0, semi).trim();
            }
        }
        if (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) {
            String ext = MimeTypeMap.getFileExtensionFromUrl(url);
            mime = (ext == null || ext.isEmpty()) ? null
                    : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        }
        return (mime == null || mime.isEmpty()) ? "application/octet-stream" : mime;
    }

    @Nullable
    private static String header(@NonNull WebResponse response, @NonNull String key) {
        if (response.headers == null) {
            return null;
        }
        for (Map.Entry<String, String> e : response.headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    @NonNull
    private static String decodeSafe(@NonNull String s) {
        try {
            return Uri.decode(s);
        } catch (Throwable t) {
            return s;
        }
    }

    private static void toast(@NonNull Context ctx, @NonNull String msg) {
        new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show());
    }

    private static void closeQuietly(@Nullable java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 提供给外面判断是否有下载管理器（部分旧机禁用了） */
    public static boolean isSupported(@NonNull Context context) {
        return context.getSystemService(Context.DOWNLOAD_SERVICE) != null;
    }

    /** 打开系统下载界面 */
    public static void openDownloadsUi(@NonNull Context context) {
        try {
            android.content.Intent intent =
                    new android.content.Intent(DownloadManager.ACTION_VIEW_DOWNLOADS);
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (Throwable t) {
            toast(context, "系统下载界面不可用，请到文件管理器查看 Download 目录");
        }
    }

    /** 供外部做连通性测试用（保留 API，避免 HttpURLConnection 未使用告警） */
    static boolean probe(@NonNull String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(3000);
            return conn.getResponseCode() > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
