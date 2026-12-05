package com.oldphone.aihub;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 系统 DownloadManager 封装：把 WebView 的下载请求落到公共 Download 目录。
 * 走系统 DownloadManager 的好处：断点续传、通知栏进度、无需自建前台服务，
 * 且不依赖任何 native 库。
 */
public final class Downloads {

    private Downloads() {
    }

    /**
     * 发起一次下载。
     *
     * @return 下载任务 id；负值表示提交失败
     */
    public static long enqueue(@NonNull Context context, @NonNull String url,
                               @Nullable String userAgent, @Nullable String contentDisposition,
                               @Nullable String mimeType, @Nullable String cookie) {
        try {
            String fileName = resolveFileName(url, contentDisposition, mimeType);

            String mime = mimeType;
            if (mime == null || mime.isEmpty() || "application/octet-stream".equals(mime)) {
                String ext = MimeTypeMap.getFileExtensionFromUrl(url);
                mime = ext == null || ext.isEmpty() ? null
                        : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            }
            if (mime == null || mime.isEmpty()) {
                mime = "application/octet-stream";
            }

            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(fileName);
            request.setDescription("AI 客户端下载");
            request.setMimeType(mime);
            request.allowScanningByMediaScanner();
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(
                    android.os.Environment.DIRECTORY_DOWNLOADS, fileName);
            if (userAgent != null && !userAgent.isEmpty()) {
                request.addRequestHeader("User-Agent", userAgent);
            }
            if (cookie != null && !cookie.isEmpty()) {
                request.addRequestHeader("Cookie", cookie);
            }
            request.setAllowedOverMetered(true);
            request.setAllowedOverRoaming(true);

            DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            return dm == null ? -1L : dm.enqueue(request);
        } catch (Throwable t) {
            return -1L;
        }
    }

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
            String lower = contentDisposition.toLowerCase();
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
                // URL 非法时走兜底名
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

    private static String decodeSafe(String s) {
        try {
            return Uri.decode(s);
        } catch (Throwable t) {
            return s;
        }
    }

    /** 读取当前 WebView 会话的 Cookie 头，供下载请求复用登录态 */
    @Nullable
    public static String cookieFor(@NonNull String url) {
        try {
            return CookieManager.getInstance().getCookie(url);
        } catch (Throwable t) {
            return null;
        }
    }
}
