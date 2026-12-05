package com.oldphone.aihub.gecko;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 崩溃落盘。
 *
 * 为什么需要这个类：
 * 目标 ROM（EMUI / HarmonyOS 系）对 Termux 的 SELinux 域几乎掐断了 logcat，
 * `logcat -d` 只能看到本进程自己的几行 libc 噪声，看不到 ActivityManager、看
 * 不到 AndroidRuntime，连 `dumpsys package` 都是空的。也就是说**外部观察通道全废**。
 *
 * 所以异常必须由 app 自己写进 /sdcard/Download/aihub-crash/ ，
 * 那个目录 Termux 有读写权限，能直接读出来看。
 *
 * 不用 Thread.setDefaultUncaughtExceptionHandler 就漏掉 native 崩溃 ——
 * 那类崩溃不会走 Java handler。所以额外在 Application 里主动写一份「启动检查点」，
 * 每过一个阶段就覆盖写，这样即使进程被 native 层打死，也能从最后一条
 * checkpoint 看出死在哪一步。
 */
public final class CrashLog {

    private static final String TAG = "GeckoCrash";

    /** Termux 可读的落盘目录 */
    private static final String DIR = "/sdcard/Download/aihub-crash";

    private static File dirFor(Context ctx) {
        // 优先公共目录（Termux 能读）；不可写时退到 app 私有目录
        File pub = new File(DIR);
        if (pub.exists() || pub.mkdirs()) {
            return pub;
        }
        File priv = new File(ctx.getFilesDir(), "crash");
        priv.mkdirs();
        return priv;
    }

    private static String stamp() {
        return new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
    }

    /** 启动检查点：每过一个阶段调用一次，覆盖写，最后一条就是死点 */
    public static void checkpoint(Context ctx, String stage) {
        try {
            File f = new File(dirFor(ctx), "checkpoint.txt");
            FileWriter w = new FileWriter(f, false);
            w.write(stamp() + "  " + stage + "\n");
            w.write(deviceInfo());
            w.close();
            Log.i(TAG, "checkpoint: " + stage);
        } catch (Throwable ignored) {
            // 落盘失败不能反过来把 app 搞崩
        }
    }

    /** 追加一条带堆栈的异常 */
    public static void record(Context ctx, String stage, Throwable t) {
        Log.e(TAG, "crash at " + stage, t);
        try {
            File dir = dirFor(ctx);
            File f = new File(dir, "crash.log");
            FileWriter w = new FileWriter(f, true);
            w.write("\n===== " + stamp() + "  @ " + stage + " =====\n");
            w.write(deviceInfo());
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            w.write(sw.toString());
            w.write("\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 纯文本记录（用于 native 库加载这类拿不到 Throwable 的场景） */
    public static void text(Context ctx, String stage, String msg) {
        Log.i(TAG, stage + ": " + msg);
        try {
            File dir = dirFor(ctx);
            FileWriter w = new FileWriter(new File(dir, "crash.log"), true);
            w.write(stamp() + "  [" + stage + "] " + msg + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 设备与 APK 关键信息，崩溃时一并写入 */
    public static String deviceInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("  SDK=").append(Build.VERSION.SDK_INT)
          .append("  RELEASE=").append(Build.VERSION.RELEASE)
          .append("  MODEL=").append(Build.MODEL)
          .append("\n");
        sb.append("  ABI(64)=").append(join(Build.SUPPORTED_64_BIT_ABIS))
          .append("  ABI(32)=").append(join(Build.SUPPORTED_32_BIT_ABIS))
          .append("\n");
        sb.append("  ABI()=").append(join(Build.SUPPORTED_ABIS))
          .append("  myPid=").append(android.os.Process.myPid())
          .append("  64bitProcess=").append(is64BitProcess())
          .append("\n");
        return sb.toString();
    }

    private static String join(String[] a) {
        if (a == null || a.length == 0) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(a[i]);
        }
        return sb.append("]").toString();
    }

    /** 当前进程是不是 64 位（决定该用哪套 .so） */
    public static boolean is64BitProcess() {
        if (Build.VERSION.SDK_INT >= 23) {
            return android.os.Process.is64Bit();
        }
        // API 21/22 没有 Process.is64Bit：看 lib 目录能不能找到 64 位库
        try {
            String path = System.getProperty("java.library.path", "");
            return path != null && path.contains("lib64") && !path.contains("lib/arm");
        } catch (Throwable t) {
            return false;
        }
    }
}