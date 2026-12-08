// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;

/** AlertDialog 的共用样板，收住各面板里重复的 setOnShowListener 嵌套。 */
final class Dialogs {
    private Dialogs() {}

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
