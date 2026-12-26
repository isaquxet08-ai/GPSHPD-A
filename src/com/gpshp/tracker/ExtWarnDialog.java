package com.gpshp.tracker;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;

/**
 * v1.9.11 「额外内容插件执行命令批准」从关→开时的风险警告弹窗。
 *
 * 触发时机：用户点击层4开关准备开启，且层3已开。
 * 文案见 {@link ExtApproval#WARN_BODY}。
 * 用户确认 → onConfirm；取消 → onCancel（调用方应回滚开关）。
 */
public final class ExtWarnDialog {
    private ExtWarnDialog() {}

    public static void show(Activity act, final Runnable onConfirm, final Runnable onCancel) {
        if (act == null) {
            if (onCancel != null) onCancel.run();
            return;
        }
        new AlertDialog.Builder(act)
                .setTitle(ExtApproval.WARN_TITLE)
                .setMessage(ExtApproval.WARN_BODY)
                .setPositiveButton(ExtApproval.WARN_CONFIRM, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (onConfirm != null) onConfirm.run();
                    }
                })
                .setNegativeButton(ExtApproval.WARN_CANCEL, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (onCancel != null) onCancel.run();
                    }
                })
                .setCancelable(false)
                .show();
    }
}
