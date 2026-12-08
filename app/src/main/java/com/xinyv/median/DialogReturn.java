// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.content.DialogInterface;

/**
 * 对话框的「返回 / 取消」都回到上一层。
 *
 * <p>setNegativeButton 要 OnClickListener，setOnCancelListener 要 OnCancelListener，
 * 面板里的惯例是两者传同一个实例，点返回和手势取消走同一条返回栈。BrowserCore 与
 * 两个控制器此前各写了一份同构的内部类，现在共用这一个。
 */
final class DialogReturn implements DialogInterface.OnClickListener, DialogInterface.OnCancelListener {
    private final BrowserCore core;
    private final Runnable action;

    DialogReturn(BrowserCore core, Runnable action) {
        this.core = core;
        this.action = action;
    }

    @Override public void onClick(DialogInterface dialog, int which) { core.continueSettingsPanel(action); }
    @Override public void onCancel(DialogInterface dialog) { core.continueSettingsPanel(action); }
}
