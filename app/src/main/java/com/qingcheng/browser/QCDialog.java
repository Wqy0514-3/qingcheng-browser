package com.qingcheng.browser;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 应用自己风格的弹窗工具。
 *
 * 网页里的 alert / confirm / prompt，以及下载完成、需要授权这些提示，
 * 全部用这里的弹窗，不再使用系统自带的对话框样式。
 * 样式：白色 20dp 圆角卡片 + 主色圆角按钮，和 App 整体风格一致。
 */
public class QCDialog {

    /** 输入框回调：用户点"确定"时把输入的文字传回去 */
    public interface OnText {
        void onText(String text);
    }

    /** 多选项弹窗的回调：返回用户点的是第几项 */
    public interface OnPick {
        void onPick(int index);
    }

    /**
     * 多选项弹窗：上面是说明文字，下面是若干个可点的动作，最底下是「取消」。
     *
     * 为什么不用系统的 AlertDialog.setItems：它和 setMessage 一起用时，
     * 消息区会顶掉列表区，用户只能看到一个「取消」按钮（踩过这个坑）。
     * 这里自己排，样式和 App 其它弹窗一致。
     */
    public static void actions(Context ctx, String title, String message,
                               String[] items, OnPick onPick, Runnable onCancel) {
        final Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        View root = LayoutInflater.from(ctx).inflate(R.layout.dialog_actions, null);
        dialog.setContentView(root);

        ((TextView) root.findViewById(R.id.act_title)).setText(title);

        TextView tvMessage = root.findViewById(R.id.act_message);
        if (TextUtils.isEmpty(message)) {
            tvMessage.setVisibility(View.GONE);
        } else {
            tvMessage.setText(message);
        }

        LinearLayout list = root.findViewById(R.id.act_list);
        final float density = ctx.getResources().getDisplayMetrics().density;
        final int padV = (int) (14 * density + 0.5f);
        for (int i = 0; i < items.length; i++) {
            final int index = i;
            TextView row = new TextView(ctx);
            row.setText(items[i]);
            row.setTextSize(15);
            row.setTextColor(ctx.getResources().getColor(
                    i == 0 ? R.color.primary : R.color.text));
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, padV, 0, padV);
            row.setBackgroundResource(R.drawable.bg_ripple);
            if (i == 0) {
                row.setTypeface(row.getTypeface(), Typeface.BOLD);
            }
            row.setOnClickListener(v -> {
                dialog.dismiss();
                if (onPick != null) {
                    onPick.onPick(index);
                }
            });
            list.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        TextView cancel = root.findViewById(R.id.act_cancel);
        cancel.setOnClickListener(v -> dialog.dismiss());
        if (onCancel != null) {
            dialog.setCancelable(true);
            dialog.setOnCancelListener(d -> onCancel.run());
        }

        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (ctx.getResources().getDisplayMetrics().widthPixels * 0.86f);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /**
     * 只有一个「确定」按钮的提示框。
     */
    public static void alert(Context ctx, String title, String message, String okText, Runnable onOk) {
        show(ctx, title, message, null, okText, null, onOk, null, null);
    }

    /**
     * 有「取消」「确定」两个按钮的确认框。
     *
     * @param onCancel 点取消（或按返回键关掉）时执行，可以为 null
     */
    public static void confirm(Context ctx, String title, String message,
                               String okText, String cancelText,
                               Runnable onOk, Runnable onCancel) {
        show(ctx, title, message, null, okText, cancelText, onOk, null, onCancel);
    }

    /**
     * 版本更新弹窗：立即更新 / 稍后 / 不再提示。
     *
     * 用独立的布局，避免给普通确认框也塞一个用不上的第三个按钮。
     */
    public static void update(Context ctx, String title, String message,
                              Runnable onUpdate, Runnable onLater, Runnable onNever) {
        final Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        View root = LayoutInflater.from(ctx).inflate(R.layout.dialog_update, null);
        dialog.setContentView(root);

        ((TextView) root.findViewById(R.id.upd_title)).setText(title);
        TextView tvMessage = root.findViewById(R.id.upd_message);
        if (TextUtils.isEmpty(message)) {
            tvMessage.setVisibility(View.GONE);
        } else {
            tvMessage.setText(message);
        }

        root.findViewById(R.id.upd_ok).setOnClickListener(v -> {
            dialog.dismiss();
            if (onUpdate != null) {
                onUpdate.run();
            }
        });
        root.findViewById(R.id.upd_later).setOnClickListener(v -> {
            dialog.dismiss();
            if (onLater != null) {
                onLater.run();
            }
        });
        root.findViewById(R.id.upd_never).setOnClickListener(v -> {
            dialog.dismiss();
            if (onNever != null) {
                onNever.run();
            }
        });

        dialog.setCancelable(true);
        dialog.setOnCancelListener(d -> {
            if (onLater != null) {
                onLater.run();
            }
        });
        dialog.show();

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (ctx.getResources().getDisplayMetrics().widthPixels * 0.86f);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /**
     * 带输入框的弹窗（对应网页里的 prompt）。
     */
    public static void input(Context ctx, String title, String message, String defaultValue,
                             String okText, String cancelText,
                             OnText onOk, Runnable onCancel) {
        show(ctx, title, message, defaultValue, okText, cancelText, null, onOk, onCancel);
    }

    /**
     * 真正的构建方法。
     *
     * @param defaultValue 不为 null 时显示输入框并填入这个默认值
     * @param cancelText   为 null 时只显示一个按钮
     */
    private static void show(Context ctx, String title, String message, String defaultValue,
                             String okText, String cancelText,
                             final Runnable onOk, final OnText onText, final Runnable onCancel) {

        final Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        View root = LayoutInflater.from(ctx).inflate(R.layout.dialog_qc, null);
        dialog.setContentView(root);

        TextView tvTitle = root.findViewById(R.id.dlg_title);
        TextView tvMessage = root.findViewById(R.id.dlg_message);
        final EditText etInput = root.findViewById(R.id.dlg_input);
        TextView btnOk = root.findViewById(R.id.dlg_ok);
        TextView btnCancel = root.findViewById(R.id.dlg_cancel);

        tvTitle.setText(title);

        // 正文为空时把这一行隐藏，避免留一大块空白
        if (!TextUtils.isEmpty(message)) {
            tvMessage.setText(message);
            tvMessage.setVisibility(View.VISIBLE);
        } else {
            tvMessage.setVisibility(View.GONE);
        }

        // 需要输入内容时（网页 prompt）才显示输入框
        if (defaultValue != null) {
            etInput.setVisibility(View.VISIBLE);
            etInput.setText(defaultValue);
            etInput.setSelection(etInput.getText().length());
        }

        btnOk.setText(okText == null ? "确定" : okText);
        if (cancelText == null) {
            // 只有一个按钮的情况
            btnCancel.setVisibility(View.GONE);
            dialog.setCancelable(false);
        } else {
            btnCancel.setText(cancelText);
            btnCancel.setOnClickListener(v -> {
                dialog.dismiss();
                if (onCancel != null) {
                    onCancel.run();
                }
            });
        }

        btnOk.setOnClickListener(v -> {
            String input = etInput.getText().toString();
            dialog.dismiss();
            if (onText != null) {
                onText.onText(input);
            }
            if (onOk != null) {
                onOk.run();
            }
        });

        // 按返回键 / 点空白处关掉，等同于点了"取消"
        if (onCancel != null) {
            dialog.setCancelable(true);
            dialog.setOnCancelListener(d -> onCancel.run());
        }

        dialog.show();

        // 弹窗宽度占屏幕 86%，去掉系统默认的白底，让圆角卡片露出来
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = (int) (ctx.getResources().getDisplayMetrics().widthPixels * 0.86f);
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (defaultValue != null) {
                // 输入类弹窗自动弹出键盘
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            }
        }
    }
}
