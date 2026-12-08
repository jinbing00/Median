// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.view.View;

/**
 * AlertDialog 的共用样板。
 *
 * <p>只收敛「链式调用逐字相同」的那几种形态。带返回栈、带自定义 View、需要 FLAG_SECURE
 * 的对话框参数各不相同，强行套模板只会多出一层要回查的间接，因此保持原样。
 */
final class Dialogs {
    private Dialogs() {}

    /** 只有「确定」的提示框，用于展示一段无需决策的信息。 */
    static void prompt(Context context, CharSequence title, CharSequence message) {
        prompt(context, title, message, "确定");
    }

    /** 同 {@link #prompt}，按钮文案需要变化时（「知道了」「开始使用」）用这个。 */
    static void prompt(Context context, CharSequence title, CharSequence message, CharSequence label) {
        promptDialog(context, title, message, label).show();
    }

    /** 需要先加 FLAG_SECURE 或挂 onShow 回调时，只创建不显示。 */
    static AlertDialog promptDialog(Context context, CharSequence title, CharSequence message, CharSequence label) {
        return new AlertDialog.Builder(context).setTitle(title).setMessage(message)
                .setPositiveButton(label, null).create();
    }

    /** 标题 + 列表 + 「取消」：选中项交给 pick，取消直接关闭。 */
    static void list(Context context, CharSequence title, CharSequence[] labels,
                     DialogInterface.OnClickListener pick) {
        new AlertDialog.Builder(context).setTitle(title).setItems(labels, pick)
                .setNegativeButton("取消", null).show();
    }

    /**
     * 正按钮需要先校验再决定是否关闭时使用。
     *
     * <p>setPositiveButton 的默认行为是点一下立刻 dismiss，校验失败就没法把输入留在屏幕上；
     * 因此这里在 onShow 之后换成真正的点击回调，由调用方自己决定什么时候 dismiss。
     * 十二处输入对话框此前各抄了一遍这段嵌套。
     */
    static void onPositiveClick(final AlertDialog dialog, final View.OnClickListener listener) {
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(listener);
            }
        });
    }
}
