// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Owns the protection panel and filter-center UI. Rule compilation/startup methods stay
 * in MainActivity because JS harnesses extract them verbatim; this controller owns the
 * panels that drive those rules and reaches them through Host.
 */
final class ProtectionController {
    interface SheetHandler { void onItem(int index); }

    interface Host {
        Context context();
        SharedPreferences prefs();
        void toast(String message);
        boolean requireStartupReady();
        String currentHost();
        String matchingSiteException(String host);
        boolean adBlockEnabled();
        int pageBlockedCount();
        int enabledScriptCount();
        FilterSubscriptionStore filters();
        AdBlockEngine.Stats adBlockStats();
        boolean filterUpdateInProgress();
        void setFilterUpdateInProgress(boolean value);
        void updateEnabledSubscriptions(boolean automatic, FilterSubscriptionStore.Callback callback);
        void rebuildAdBlockRulesAsync(boolean notifyUser);
        void toggleAdBlockFromProtection();
        void toggleSiteExceptionForHost(String host, String matchedException);
        void startAdPicker();
        void showScriptCenter(Runnable backAction);
        void loadNetworkUrlOnActive(String url);
        void dismissOverlayForNavigation();
        void continueSettingsPanel(Runnable action);
        int dp(int value);
        String safeMessage(Exception error);
        void showActionSheet(String title, String subtitle, String[] items, int[] icons,
                             int[] rowKinds, String[] sectionHeaders, Runnable backAction,
                             SheetHandler handler);
    }

    private static final int SHEET_ROW_NAVIGATE = 0;
    private static final int SHEET_ROW_ACTION = 1;
    private static final int SHEET_ROW_TOGGLE_OFF = 2;
    private static final int SHEET_ROW_TOGGLE_ON = 3;

    private final Host host;
    private Runnable filterCenterBackAction;

    ProtectionController(Host host) { this.host = host; }

    private void toast(String message) { host.toast(message); }
    private int dp(int value) { return host.dp(value); }

    private final class DialogReturn implements DialogInterface.OnClickListener,
            DialogInterface.OnCancelListener {
        private final Runnable action;
        DialogReturn(Runnable action) { this.action = action; }
        @Override public void onClick(DialogInterface dialog, int which) {
            host.continueSettingsPanel(action);
        }
        @Override public void onCancel(DialogInterface dialog) {
            host.continueSettingsPanel(action);
        }
    }

    boolean appendCustomFilterRule(String rule) {
        String raw = host.prefs().getString("custom_filter_rules", "");
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            if (rule.equals(line.trim())) {
                return true;
            }
        }
        String next = raw.trim().length() == 0 ? rule : raw.replaceFirst("\\s+$", "") + "\n" + rule;
        if (next.getBytes(StandardCharsets.UTF_8).length > 256 * 1024) {
            toast("自定义规则已达到 256 KB 上限");
            return false;
        }
        host.prefs().edit().putString("custom_filter_rules", next).apply();
        return true;
    }

    void showProtectionPanel() {
        showProtectionPanel(null);
    }

    void showProtectionPanel(final Runnable backAction) {
        if (!host.requireStartupReady()) return;
        final String hostName = host.currentHost();
        final String matchedException = host.matchingSiteException(hostName);
        final boolean sitePaused = hostName.length() > 0 && matchedException != null;
        final boolean blockingActive = host.adBlockEnabled();
        int pageBlocked = host.pageBlockedCount();
        String subtitle = hostName.length() == 0 ? "当前为主页"
                : hostName + (blockingActive ? " · 本页拦截 " + pageBlocked + " 项" : " · 广告拦截当前未开启");
        String[] items = new String[] {
                "全局广告拦截：" + (host.adBlockEnabled() ? "已开启" : "已关闭"),
                hostName.length() == 0 ? "当前页面没有站点设置" :
                        (!blockingActive ? "此网站拦截：全局拦截未开启" :
                                (sitePaused ? "恢复此网站拦截" : "暂停此网站拦截")),
                hostName.length() == 0 ? "当前页面无法标记广告\n请先打开普通网页" :
                        "标记页面广告\n点选元素并生成当前网站隐藏规则",
                "过滤器中心 · 已加载 " + host.filters().enabledCount() + " 个订阅" + (blockingActive ? "" : "（未参与拦截）"),
                "用户脚本 · 已启用 " + host.enabledScriptCount() + " 个",
                "浏览适用于当前网站的脚本",
                "自定义拦截规则"
        };
        int[] icons = new int[] { BrowserIconView.SHIELD, BrowserIconView.SHIELD,
                BrowserIconView.CLEAN, BrowserIconView.STORAGE, BrowserIconView.SCRIPT,
                BrowserIconView.SEARCH, BrowserIconView.STORAGE };
        int[] kinds = new int[] {
                host.adBlockEnabled() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                hostName.length() == 0 || !blockingActive ? SHEET_ROW_ACTION :
                        (sitePaused ? SHEET_ROW_TOGGLE_OFF : SHEET_ROW_TOGGLE_ON),
                SHEET_ROW_ACTION, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                SHEET_ROW_ACTION, SHEET_ROW_NAVIGATE
        };
        host.showActionSheet("保护与脚本", subtitle, items, icons, kinds, null, backAction,
                new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    host.toggleAdBlockFromProtection();
                    showProtectionPanel(backAction);
                } else if (which == 1 && hostName.length() > 0 && blockingActive) {
                    host.toggleSiteExceptionForHost(hostName, matchedException);
                    showProtectionPanel(backAction);
                } else if (which == 1) {
                    toast(hostName.length() == 0 ? "打开网页后才能设置站点例外" : "请先开启全局广告拦截");
                    showProtectionPanel(backAction);
                } else if (which == 2) {
                    if (hostName.length() == 0) {
                        toast("请先打开普通网页再标记广告");
                        showProtectionPanel(backAction);
                    } else host.startAdPicker();
                } else if (which == 3) {
                    showFilterCenter(new Runnable() {
                        @Override public void run() { showProtectionPanel(backAction); }
                    });
                } else if (which == 4) {
                    host.showScriptCenter(new Runnable() {
                        @Override public void run() { showProtectionPanel(backAction); }
                    });
                } else if (which == 5) {
                    String target = hostName.length() == 0 ? "https://greasyfork.org/zh-CN/scripts"
                            : "https://greasyfork.org/zh-CN/scripts/by-site/" + hostName;
                    host.loadNetworkUrlOnActive(target);
                } else if (which == 6) {
                    showCustomFilterRules(new Runnable() {
                        @Override public void run() { showProtectionPanel(backAction); }
                    });
                }
            }
        });
    }

    void updateFilterSubscriptions(final boolean automatic) {
        if (host.filterUpdateInProgress()) {
            if (!automatic) toast("过滤订阅正在更新，无需重复操作");
            return;
        }
        host.setFilterUpdateInProgress(true);
        if (!automatic) toast("正在更新过滤订阅…");
        host.updateEnabledSubscriptions(automatic, new FilterSubscriptionStore.Callback() {
            @Override public void onComplete(int updated, int unchanged, int failed, String message) {
                host.setFilterUpdateInProgress(false);
                if (updated > 0) host.rebuildAdBlockRulesAsync(false);
                if (!automatic) {
                    String result = "订阅更新完成：" + updated + " 个更新，" + unchanged + " 个未变化";
                    if (failed > 0) result += "，" + failed + " 个失败" + (message.length() == 0 ? "" : "（" + message + "）");
                    if (updated > 0) result += "；外观规则已更新";
                    toast(result);
                }
            }
        });
    }

    void showFilterCenter() {
        showFilterCenter(filterCenterBackAction);
    }

    void showFilterCenter(final Runnable backAction) {
        filterCenterBackAction = backAction;
        final List<FilterSubscriptionStore.Subscription> subscriptions = host.filters().getAll();
        final AdBlockEngine.Stats stats = host.adBlockStats();
        String[] items = new String[subscriptions.size() + 4];
        int[] icons = new int[items.length];
        items[0] = host.filterUpdateInProgress() ? "过滤订阅正在更新" : "立即更新全部已启用订阅";
        items[1] = "添加 HTTPS 过滤订阅";
        items[2] = "编辑自定义规则";
        for (int i = 0; i < subscriptions.size(); i++) {
            FilterSubscriptionStore.Subscription item = subscriptions.get(i);
            String state = item.enabled ? "已启用" : "已停用";
            String count = item.ruleCount > 0 ? " · " + item.ruleCount + " 行" : " · 尚未下载";
            items[i + 3] = item.name + "：" + state + count + (item.error.length() == 0 ? "" : " · 上次失败");
        }
        items[items.length - 1] = "过滤诊断 · " + stats.networkRules + " 条网络 / " + stats.cosmeticRules + " 条外观规则";
        for (int i = 0; i < icons.length; i++) icons[i] = i == 1 ? BrowserIconView.PLUS : (i == items.length - 1 ? BrowserIconView.INFO : BrowserIconView.SHIELD);
        host.showActionSheet("过滤器中心", "HTTPS 订阅与本地规则",
                items, icons, null, null, backAction, new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    updateFilterSubscriptions(false);
                    showFilterCenter();
                } else if (which == 1) showAddFilterSubscription();
                else if (which == 2) showCustomFilterRules();
                else if (which == subscriptions.size() + 3) showFilterDiagnostics();
                else {
                    int index = which - 3;
                    if (index >= 0 && index < subscriptions.size()) showFilterSubscriptionActions(subscriptions.get(index));
                }
            }
        });
    }

    void showFilterSubscriptionActions(final FilterSubscriptionStore.Subscription item) {
        boolean custom = item.id.startsWith("custom-");
        String[] actions = custom
                ? new String[] { item.enabled ? "停用此订阅" : "启用此订阅", "立即更新所有已启用订阅", "删除此订阅" }
                : new String[] { item.enabled ? "停用此订阅" : "启用此订阅", "立即更新所有已启用订阅" };
        int[] icons = custom
                ? new int[] { BrowserIconView.SHIELD, BrowserIconView.RELOAD, BrowserIconView.CLOSE }
                : new int[] { BrowserIconView.SHIELD, BrowserIconView.RELOAD };
        int[] kinds = custom
                ? new int[] { item.enabled ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                        SHEET_ROW_ACTION, SHEET_ROW_ACTION }
                : new int[] { item.enabled ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                        SHEET_ROW_ACTION };
        String subtitle = item.url + (item.error.length() == 0 ? "" : "\n上次错误：" + item.error);
        host.showActionSheet(item.name, subtitle, actions, icons, kinds, null,
                new Runnable() { @Override public void run() { showFilterCenter(); } }, new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    host.dismissOverlayForNavigation();
                    host.filters().setEnabled(item.id, !item.enabled);
                    host.rebuildAdBlockRulesAsync(true);
                    showFilterCenter();
                } else if (which == 1) {
                    updateFilterSubscriptions(false);
                    showFilterCenter();
                } else confirmDeleteFilterSubscription(item);
            }
        });
    }

    void confirmDeleteFilterSubscription(final FilterSubscriptionStore.Subscription item) {
        DialogReturn back = new DialogReturn(new Runnable() {
            @Override public void run() { showFilterSubscriptionActions(item); }
        });
        new AlertDialog.Builder(host.context()).setTitle("删除过滤订阅？")
                .setMessage(item.name + "\n" + item.url)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        host.filters().remove(item.id);
                        host.rebuildAdBlockRulesAsync(true);
                        showFilterCenter();
                    }
                }).setNegativeButton("取消", back).setOnCancelListener(back).show();
    }

    void showAddFilterSubscription() {
        final EditText name = new EditText(host.context());
        name.setHint("名称（可选）");
        name.setSingleLine(true);
        final EditText url = new EditText(host.context());
        url.setHint("https://example.com/filter.txt");
        url.setSingleLine(true);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout content = new LinearLayout(host.context());
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), 0, dp(18), 0);
        content.addView(name);
        content.addView(url);
        final AlertDialog dialog = new AlertDialog.Builder(host.context()).setTitle("添加过滤订阅")
                .setMessage("仅接受 HTTPS 文本规则，单个订阅上限 12 MB。")
                .setView(content).setPositiveButton("添加并更新", null)
                .setNegativeButton("取消", null).create();
        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface ignored) { showFilterCenter(); }
        });
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) { dialog.dismiss(); showFilterCenter(); }
                });
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        try {
                            host.filters().add(name.getText().toString(), url.getText().toString().trim());
                            dialog.dismiss();
                            showFilterCenter();
                            updateFilterSubscriptions(false);
                        } catch (Exception e) { url.setError(host.safeMessage(e)); }
                    }
                });
            }
        });
        dialog.show();
    }

    void showFilterDiagnostics() {
        AdBlockEngine.Stats stats = host.adBlockStats();
        DialogReturn back = new DialogReturn(new Runnable() {
            @Override public void run() { showFilterCenter(); }
        });
        new AlertDialog.Builder(host.context()).setTitle("过滤诊断")
                .setMessage("已编译网络规则：" + stats.networkRules +
                        "\n已编译外观规则：" + stats.cosmeticRules +
                        "\n读取源文件行数：" + stats.sourceLines +
                        "\n容量状态：" + (stats.capacityLimited ? "部分规则因安全上限未载入" : "全部位于安全上限内") +
                        "\n本次运行检查请求：" + stats.inspectedRequests +
                        "\n已拦截请求：" + stats.blockedRequests +
                        "\n例外放行请求：" + stats.allowedRequests +
                        "\n\n支持 hosts、ABP 网络规则和 ## / #@# 外观规则；不执行列表中的脚本。")
                .setPositiveButton("确定", back).setOnCancelListener(back).show();
    }

    void showCustomFilterRules() {
        showCustomFilterRules(new Runnable() {
            @Override public void run() { showFilterCenter(); }
        });
    }

    void showCustomFilterRules(final Runnable returnAction) {
        final EditText input = new EditText(host.context());
        input.setText(host.prefs().getString("custom_filter_rules", ""));
        input.setHint("每行一条，例如：\n||ads.example.com^\n@@||trusted.example.com^");
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setMinLines(8);
        input.setMaxLines(14);
        input.setHorizontallyScrolling(false);
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        final AlertDialog dialog = new AlertDialog.Builder(host.context()).setTitle("自定义拦截规则")
                .setMessage("支持 hosts、ABP 网络与外观规则，上限 256 KB。")
                .setView(input).setPositiveButton("保存", null)
                .setNegativeButton("取消", null).create();
        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface ignored) {
                host.continueSettingsPanel(returnAction);
            }
        });
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        dialog.dismiss();
                        host.continueSettingsPanel(returnAction);
                    }
                });
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        String raw = input.getText().toString();
                        if (raw.getBytes(StandardCharsets.UTF_8).length > 256 * 1024) {
                            input.setError("规则不能超过 256 KB");
                            return;
                        }
                        host.prefs().edit().putString("custom_filter_rules", raw).apply();
                        dialog.dismiss();
                        host.rebuildAdBlockRulesAsync(true);
                        host.continueSettingsPanel(returnAction);
                    }
                });
            }
        });
        dialog.show();
    }
}
