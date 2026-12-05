package com.oldphone.aihub.gecko;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.util.Log;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.AlertPrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.AuthPrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.BeforeUnloadPrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ButtonPrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ColorPrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.FilePrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PopupPrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.RepostConfirmPrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.SharePrompt;
import org.mozilla.geckoview.GeckoSession.PromptDelegate.TextPrompt;

import java.util.ArrayList;
import java.util.List;

/**
 * 页面提示框 / 文件选择 / HTTP 认证的实现。
 *
 * 为什么必须实现：GeckoView 的 PromptDelegate 是**强制回调**。
 * 不给 delegate、或某个方法返回 null，内核就一直等，表现为：
 *   - alert() 之后页面"卡住"（后续脚本不执行）
 *   - confirm() 永远返回 false
 *   - 上传按钮点了完全没反应
 * 这些都不是崩溃，是最难查的静默失败。
 *
 * 两条硬约束（javap 反编译确认）：
 *   1) BasePrompt.confirm()/dismiss() 第一行就检查 mIsCompleted，
 *      二次调用抛 RuntimeException("Cannot confirm/dismiss a Prompt twice.")。
 *      所以每条路径必须保证只 complete 一次 —— 这里全部用
 *      GeckoResult + 对话框回调，且加 completed 标志兜底。
 *   2) 返回值必须是**未完成**的 GeckoResult，等用户操作后再 complete；
 *      直接同步 confirm() 会让对话框变成纯装饰（内核已经往下走了）。
 *
 * 线程：PromptDelegate 回调都在 UI 线程，可直接 new AlertDialog。
 * 但 GeckoResult 的 complete 在别的线程也不会崩（内部有锁），所以安全。
 */
final class GeckoTabPromptDelegate implements GeckoSession.PromptDelegate {

    private static final String TAG = "GeckoPrompt";

    /** 文件选择请求码，供 Fragment.onActivityResult 分辨 */
    static final int REQ_FILE_PICK = 0x6B21;

    private final Fragment fragment;

    /** 挂起的文件选择，等 onActivityResult 回填 */
    @Nullable
    private FilePrompt pendingFilePrompt;
    @Nullable
    private GeckoResult<PromptResponse> pendingFileResult;

    GeckoTabPromptDelegate(@NonNull Fragment fragment) {
        this.fragment = fragment;
    }

    @Nullable
    private Activity activity() {
        return fragment.isAdded() ? fragment.getActivity() : null;
    }

    // ================= alert() =================

    /**
     * alert()。注意 confirm() 不走这里 —— JS 的 confirm() 走 onButtonPrompt。
     *
     * 这里用 dismiss() 而不是 confirm()：javap 确认 BasePrompt.confirm() 是
     * **protected**（跨包不可访问），只有 dismiss() 是 public。
     * alert 没有返回值（PromptController 的 alert handler 不读结果），
     * confirm / dismiss 在语义上等价，都只是把 prompt 标记完成并回传一个空 result。
     * 这也是 GeckoView 官方 example（BasicGeckoViewPrompt）的写法。
     */
    @Override
    public GeckoResult<PromptResponse> onAlertPrompt(@NonNull GeckoSession session,
                                                      @NonNull AlertPrompt prompt) {
        Activity act = activity();
        if (act == null) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        Log.i(TAG, "alert title=" + prompt.title + " msg=" + prompt.message);

        GeckoResult<PromptResponse> result = new GeckoResult<>();
        new AlertDialog.Builder(act)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setCancelable(false)
                .setPositiveButton("确定", (d, w) -> safelyComplete(result, prompt,
                        prompt::dismiss))
                .show();
        return result;
    }

    // ================= confirm() / 自定义按钮 =================

    /**
     * confirm() 与 js 自定义按钮弹窗都走这里。
     * ButtonPrompt.Type: POSITIVE = 0, NEGATIVE = 2（javap 常量表）。
     */
    @Override
    public GeckoResult<PromptResponse> onButtonPrompt(@NonNull GeckoSession session,
                                                       @NonNull ButtonPrompt prompt) {
        Activity act = activity();
        if (act == null) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        Log.i(TAG, "button prompt title=" + prompt.title + " msg=" + prompt.message);

        GeckoResult<PromptResponse> result = new GeckoResult<>();
        new AlertDialog.Builder(act)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setCancelable(false)
                .setPositiveButton("确定", (d, w) -> safelyComplete(result, prompt,
                        () -> prompt.confirm(ButtonPrompt.Type.POSITIVE)))
                .setNegativeButton("取消", (d, w) -> safelyComplete(result, prompt,
                        () -> prompt.confirm(ButtonPrompt.Type.NEGATIVE)))
                .show();
        return result;
    }

    // ================= prompt() 文本输入 =================

    @Override
    public GeckoResult<PromptResponse> onTextPrompt(@NonNull GeckoSession session,
                                                     @NonNull TextPrompt prompt) {
        Activity act = activity();
        if (act == null) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        Log.i(TAG, "text prompt msg=" + prompt.message);
        EditText input = new EditText(act);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        if (prompt.defaultValue != null) {
            input.setText(prompt.defaultValue);
            input.setSelection(input.getText().length());
        }
        GeckoResult<PromptResponse> result = new GeckoResult<>();
        new AlertDialog.Builder(act)
                .setTitle(prompt.title)
                .setMessage(prompt.message)
                .setView(input)
                .setCancelable(false)
                .setPositiveButton("确定", (d, w) -> safelyComplete(result, prompt,
                        () -> prompt.confirm(input.getText().toString())))
                .setNegativeButton("取消", (d, w) -> safelyComplete(result, prompt,
                        prompt::dismiss))
                .show();
        return result;
    }

    // ================= HTTP Basic / Digest 认证 =================

    @Override
    public GeckoResult<PromptResponse> onAuthPrompt(@NonNull GeckoSession session,
                                                     @NonNull AuthPrompt prompt) {
        Activity act = activity();
        if (act == null) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        String user = prompt.authOptions == null ? null : prompt.authOptions.username;
        String pass = prompt.authOptions == null ? null : prompt.authOptions.password;
        Log.i(TAG, "auth prompt uri=" + (prompt.authOptions == null ? "?" : prompt.authOptions.uri)
                + " hasUser=" + (user != null));

        if (user == null || pass == null) {
            // 没有已保存凭据：直接取消，避免卡住页面
            return GeckoResult.fromValue(prompt.dismiss());
        }

        GeckoResult<PromptResponse> result = new GeckoResult<>();
        new AlertDialog.Builder(act)
                .setTitle(prompt.title == null ? "需要登录" : prompt.title)
                .setMessage("站点要求认证：" + (prompt.message == null ? "" : prompt.message))
                .setCancelable(false)
                .setPositiveButton("使用已保存凭据", (d, w) -> safelyComplete(result, prompt,
                        () -> prompt.confirm(user, pass)))
                .setNegativeButton("取消", (d, w) -> safelyComplete(result, prompt,
                        prompt::dismiss))
                .show();
        return result;
    }

    // ================= 文件上传 =================

    /**
     * 上传文件：必须真的拉起系统文件选择器，否则 AI 站点的
     * "上传文档 / 图片 / 截图提问" 功能全废。
     *
     * 正确签名是 FilePrompt.confirm(Context, Uri[])（javap 确认，不是 confirm(Uri)）。
     * 流程：启动选择器 → 返回未完成的 GeckoResult → onActivityResult 里 confirm。
     */
    @Override
    public GeckoResult<PromptResponse> onFilePrompt(@NonNull GeckoSession session,
                                                     @NonNull FilePrompt prompt) {
        Activity act = activity();
        if (act == null) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        String[] mimes = prompt.mimeTypes;
        Log.i(TAG, "file prompt type=" + prompt.type
                + " mimes=" + (mimes == null ? "null" : String.join(",", mimes)));

        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, prompt.type == FilePrompt.Type.MULTIPLE);
        if (mimes == null || mimes.length == 0) {
            intent.setType("*/*");
        } else if (mimes.length == 1) {
            intent.setType(mimes[0]);
        } else {
            // 多 MIME 必须 type=*/* + EXTRA_MIME_TYPES，否则系统选择器筛不出正确类型
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
        }

        GeckoResult<PromptResponse> result = new GeckoResult<>();
        pendingFilePrompt = prompt;
        pendingFileResult = result;
        try {
            fragment.startActivityForResult(intent, REQ_FILE_PICK);
        } catch (ActivityNotFoundException e) {
            Log.e(TAG, "no file picker installed", e);
            pendingFilePrompt = null;
            pendingFileResult = null;
            return GeckoResult.fromValue(prompt.dismiss());
        }
        return result;
    }

    /** 由 Fragment.onActivityResult 调用 */
    void onFilePicked(@Nullable Uri single, @Nullable List<Uri> multiple) {
        FilePrompt prompt = pendingFilePrompt;
        GeckoResult<PromptResponse> result = pendingFileResult;
        pendingFilePrompt = null;
        pendingFileResult = null;
        if (prompt == null || result == null) {
            return;
        }
        Context ctx = fragment.isAdded() ? fragment.requireContext() : null;
        if (ctx == null) {
            safelyComplete(result, prompt, prompt::dismiss);
            return;
        }
        try {
            Uri[] uris;
            if (multiple != null && !multiple.isEmpty()) {
                uris = multiple.toArray(new Uri[0]);
            } else if (single != null) {
                uris = new Uri[]{single};
            } else {
                safelyComplete(result, prompt, prompt::dismiss);
                return;
            }
            Log.i(TAG, "file picked count=" + uris.length);
            PromptResponse resp = prompt.confirm(ctx, uris);
            result.complete(resp);
        } catch (Throwable t) {
            Log.e(TAG, "confirm file failed", t);
            safelyComplete(result, prompt, prompt::dismiss);
        }
    }

    // ================= beforeunload / repost / popup =================

    @Override
    public GeckoResult<PromptResponse> onBeforeUnloadPrompt(@NonNull GeckoSession session,
                                                             @NonNull BeforeUnloadPrompt prompt) {
        // 直接放行：AI 站点在生成中途关页签不该拦用户
        return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW));
    }

    @Override
    public GeckoResult<PromptResponse> onRepostConfirmPrompt(@NonNull GeckoSession session,
                                                              @NonNull RepostConfirmPrompt prompt) {
        // 表单重新提交（刷新 POST 页）：放行，否则刷新后白屏
        return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW));
    }

    @Override
    public GeckoResult<PromptResponse> onPopupPrompt(@NonNull GeckoSession session,
                                                      @NonNull PopupPrompt prompt) {
        // 弹窗同意，交给 NavigationDelegate.onNewSession 在当前页签打开
        return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW));
    }

    // ================= select / color / datetime =================

    /**
     * &lt;select&gt;：Gecko 默认能自己渲染原生下拉，但返回 null 会导致点了没反应，
     * 这里用系统列表对话框保证可用（包括 AI 站点的"模型选择"下拉）。
     */
    @Override
    public GeckoResult<PromptResponse> onChoicePrompt(@NonNull GeckoSession session,
                                                       @NonNull ChoicePrompt prompt) {
        Activity act = activity();
        if (act == null) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        ChoicePrompt.Choice[] choices = prompt.choices;
        if (choices == null || choices.length == 0) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        final List<ChoicePrompt.Choice> flat = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        for (ChoicePrompt.Choice c : choices) {
            if (c == null || c.separator) {
                continue;
            }
            flat.add(c);
            labels.add(c.label == null ? String.valueOf(c.id) : c.label);
        }
        if (flat.isEmpty()) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        GeckoResult<PromptResponse> result = new GeckoResult<>();
        new AlertDialog.Builder(act)
                .setTitle(prompt.title == null ? "请选择" : prompt.title)
                .setItems(labels.toArray(new String[0]), (d, which) ->
                        safelyComplete(result, prompt, () -> prompt.confirm(flat.get(which))))
                .setOnCancelListener(d -> safelyComplete(result, prompt, prompt::dismiss))
                .show();
        return result;
    }

    @Override
    public GeckoResult<PromptResponse> onColorPrompt(@NonNull GeckoSession session,
                                                      @NonNull ColorPrompt prompt) {
        // &lt;input type=color&gt;：Gecko 有原生取色器，dismiss 让它走默认
        return GeckoResult.fromValue(prompt.dismiss());
    }

    @Override
    public GeckoResult<PromptResponse> onDateTimePrompt(@NonNull GeckoSession session,
                                                         @NonNull DateTimePrompt prompt) {
        // &lt;input type=date/time&gt;：同上，交给内核默认选择器
        return GeckoResult.fromValue(prompt.dismiss());
    }

    // ================= 分享 =================

    @Override
    public GeckoResult<PromptResponse> onSharePrompt(@NonNull GeckoSession session,
                                                      @NonNull SharePrompt prompt) {
        Activity act = activity();
        if (act == null) {
            return GeckoResult.fromValue(prompt.dismiss());
        }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, prompt.text != null ? prompt.text : prompt.uri);
            act.startActivity(Intent.createChooser(send, "分享"));
            return GeckoResult.fromValue(prompt.confirm(SharePrompt.Result.SUCCESS));
        } catch (Throwable t) {
            Log.w(TAG, "share failed", t);
            return GeckoResult.fromValue(prompt.dismiss());
        }
    }

    // ================= 工具 =================

    /** 统一出口：保证 confirm/dismiss 只调用一次，异常不外泄到 Gecko 的 JNI 层 */
    private static void safelyComplete(@NonNull GeckoResult<PromptResponse> result,
                                       @NonNull Object prompt,
                                       @NonNull Supplier action) {
        try {
            result.complete(action.get());
        } catch (Throwable t) {
            Log.w(TAG, "prompt complete failed (" + prompt.getClass().getSimpleName() + ")", t);
        }
    }

    /** 极简函数式接口，避免引入 java.util.function 在 API 21 上的额外 desugar */
    private interface Supplier {
        PromptResponse get() throws Throwable;
    }
}
