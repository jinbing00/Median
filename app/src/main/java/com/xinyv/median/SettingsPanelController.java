// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import org.json.JSONObject;

/** Owns the secondary settings/utility panels: performance, storage, find-in-page, about, diagnostics and first-launch notices. */
final class SettingsPanelController {
    private final BrowserCore core;

    SettingsPanelController(BrowserCore core) {
        this.core = core;
    }

    void showPerformancePanel(final Runnable backAction) {
        String[] modes = new String[] {
                "流畅模式",
                "标准模式",
                "低功耗模式",
                "流畅模式保持广告拦截（始终开启）",
                "立即释放后台网页内存"
        };
        int[] icons = new int[] { BrowserIconView.SPEED, BrowserIconView.HOME, BrowserIconView.SHIELD, BrowserIconView.SHIELD, BrowserIconView.STORAGE };
        int[] kinds = new int[] { BrowserCore.SHEET_ROW_ACTION, BrowserCore.SHEET_ROW_ACTION, BrowserCore.SHEET_ROW_ACTION,
                BrowserCore.SHEET_ROW_TOGGLE_ON, BrowserCore.SHEET_ROW_ACTION };
        core.chrome().showActionSheet("性能调度", modeLabel(), modes, icons,
                kinds, null, backAction, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 3) {
                    core.toast("广告拦截与跳转保护始终开启");
                    showPerformancePanel(backAction);
                    return;
                }
                if (which == 4) {
                    core.tabs().releaseInactiveTabStates();
                    if (core.services != null) core.services.trimMemory();
                    core.toast("已释放后台网页内存，标签页仍会保留");
                    return;
                }
                setPerformanceMode(which == 0 ? BrowserCore.MODE_PERFORMANCE : (which == 2 ? BrowserCore.MODE_POWER_SAVE : BrowserCore.MODE_STANDARD));
                core.postAfterUiTransition(new Runnable() {
                    @Override public void run() { showPerformancePanel(backAction); }
                });
            }
        });
    }

    void setPerformanceMode(String mode) {
        if (!BrowserCore.MODE_PERFORMANCE.equals(mode) && !BrowserCore.MODE_POWER_SAVE.equals(mode)) mode = BrowserCore.MODE_STANDARD;
        if (mode.equals(core.performanceMode)) return;
        core.performanceMode = mode;
        core.prefs.edit().putString("performance_mode", core.performanceMode).apply();
        core.webViewSetup().applyPerformanceMode();
        core.renderedProgress = -1;
        core.renderedAddress = null;
        core.renderedBackEnabled = null;
        core.renderedForwardEnabled = null;
        core.renderedTabCount = null;
        core.renderedShieldActive = null;
        core.requestChromeUpdate();
        core.toast("已切换为" + modeLabel());
    }

    String modeLabel() {
        if (BrowserCore.MODE_PERFORMANCE.equals(core.performanceMode)) return "流畅模式";
        if (BrowserCore.MODE_POWER_SAVE.equals(core.performanceMode)) return "低功耗模式";
        return "标准模式";
    }

    int progressStep() {
        return BrowserCore.MODE_POWER_SAVE.equals(core.performanceMode) ? 12 : 8;
    }

    /** Dialog buttons must override the default dismiss behaviour; null-safe binding in one place. */
    private void bindDialogButton(AlertDialog dialog, int which, View.OnClickListener listener) {
        Button button = dialog.getButton(which);
        if (button != null) button.setOnClickListener(listener);
    }

    void showFindDialog() {
        final WebView target = core.webView;
        if (target == null) return;
        final EditText input = new EditText(core);
        input.setSingleLine(true);
        input.setHint("输入要查找的内容");
        input.setContentDescription("页面内查找内容");
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(core.dp(18), core.dp(8), core.dp(18), core.dp(8));
        final AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle("页面内查找")
                .setView(input)
                .setPositiveButton("查找", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                core.centerDialogTitle(dialog, "页面内查找");
                bindDialogButton(dialog, AlertDialog.BUTTON_POSITIVE, new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        String query = input.getText().toString().trim();
                        if (query.length() == 0) {
                            input.setError("请输入要查找的内容");
                            return;
                        }
                        if (target != core.webView) {
                            core.toast("页面已经变化，请重新查找");
                            dialog.dismiss();
                            return;
                        }
                        dialog.dismiss();
                        target.clearMatches();
                        target.findAllAsync(query);
                        target.showFindDialog(query, false);
                    }
                });
            }
        });
        dialog.show();
    }

    void sharePage() {
        String url = core.webView.getUrl();
        if (!core.isNetworkPage(url)) return;
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_TEXT, (core.webView.getTitle() == null ? "" : core.webView.getTitle() + "\n") + url);
        core.startActivity(Intent.createChooser(share, "分享页面"));
    }

    void showStoragePanel(final Runnable backAction) {
        core.toast("正在统计浏览数据");
        core.executeTask(core.scriptExecutor, new Runnable() {
            @Override public void run() {
                final StoragePolicy.Snapshot snapshot = StoragePolicy.snapshot(core);
                core.uiHandler.post(new Runnable() {
                    @Override public void run() { showStorageSnapshot(snapshot, backAction); }
                });
            }
        });
    }

    void showStorageSnapshot(final StoragePolicy.Snapshot snapshot, final Runnable backAction) {
        String subtitle = "总计 " + StoragePolicy.format(snapshot.totalBytes) +
                " · 临时缓存 " + StoragePolicy.format(snapshot.transientBytes) +
                " · 站点及设置 " + StoragePolicy.format(snapshot.siteBytes);
        String[] items = new String[] {
                "清理临时缓存（保留登录）",
                "清除 Cookie 与站点数据（会退出登录）",
                "清除全部浏览数据",
                "重新统计"
        };
        int[] icons = new int[] { BrowserIconView.RELOAD, BrowserIconView.SHIELD, BrowserIconView.CLOSE, BrowserIconView.SEARCH };
        core.chrome().showActionSheet("存储与数据", subtitle, items, icons, null, null, backAction, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    core.webView.clearCache(true);
                    core.connectionHints.clearConnectionHints();
                    core.toast("临时缓存已清理");
                    showStoragePanel(backAction);
                } else if (which == 1) {
                    CookieManager.getInstance().removeAllCookies(null);
                    CookieManager.getInstance().flush();
                    android.webkit.WebStorage.getInstance().deleteAllData();
                    core.toast("Cookie 与站点数据已清除");
                    showStoragePanel(backAction);
                } else if (which == 2) {
                    confirmClearData(new Runnable() {
                        @Override public void run() { showStoragePanel(backAction); }
                    });
                } else {
                    showStoragePanel(backAction);
                }
            }
        });
    }

    protected void maybeTrimTransientCache() {
        if (core.scriptExecutor == null || core.scriptExecutor.isShutdown()) return;
        if (core.webViewSetup().isMediaCompatibilityHost(core.currentPageHost)) return;
        long now = System.currentTimeMillis();
        long last = core.prefs.getLong("last_cache_check", 0L);
        if (now - last < 24L * 60L * 60L * 1000L) return;
        core.prefs.edit().putLong("last_cache_check", now).apply();
        final String mode = core.performanceMode;
        core.executeTask(core.scriptExecutor, new Runnable() {
            @Override public void run() {
                StoragePolicy.Snapshot snapshot = StoragePolicy.snapshot(core);
                long budget = StoragePolicy.budgetBytes(core, mode);
                final boolean substantiallyOverBudget = snapshot.transientBytes > budget + budget / 4L;
                if (!substantiallyOverBudget) return;
                core.uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (core.webView != null) core.webView.clearCache(false);
                    }
                });
            }
        });
    }

    void confirmClearData(final Runnable returnAction) {
        DialogReturn back = new DialogReturn(core, returnAction);
        new AlertDialog.Builder(core)
                .setTitle("清除浏览数据")
                .setMessage("将清除 Cookie、缓存、表单、HTTP 身份验证、历史、下载索引、网站权限与本地存储。下载文件、书签、离线页面、密码和用户脚本不会删除。")
                .setPositiveButton("清除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        CookieManager.getInstance().removeAllCookies(new ValueCallback<Boolean>() {
                            @Override public void onReceiveValue(Boolean value) { CookieManager.getInstance().flush(); }
                        });
                        for (BrowserCore.BrowserTab tab : core.tabs().list) if (tab.liveView != null) {
                            tab.liveView.clearCache(true);
                            tab.liveView.clearFormData();
                            tab.liveView.clearHistory();
                        }
                        if (core.dataStore != null) core.dataStore.clearHistory();
                        core.connectionHints.clearConnectionHints();
                        core.services.downloads().clear();
                        if (core.siteSettingsStore != null) core.siteSettingsStore.clearAll();
                        core.appliedSiteSettings.clear();
                        for (BrowserCore.BrowserTab tab : core.tabs().list) if (tab.liveView != null) core.webViewSetup().applySiteSettings(tab.liveView, core.chrome().pageHostFor(tab.liveView));
                        android.webkit.WebStorage.getInstance().deleteAllData();
                        android.webkit.GeolocationPermissions.getInstance().clearAll();
                        android.webkit.WebViewDatabase database = android.webkit.WebViewDatabase.getInstance(core);
                        database.clearHttpAuthUsernamePassword();
                        database.clearFormData();
                        core.toast("浏览数据已清除");
                        core.continueSettingsPanel(returnAction);
                    }
                })
                .setNegativeButton("取消", back)
                .setOnCancelListener(back)
                .show();
    }

    void clearDataForExit() {
        if (core.exitDataCleared) return;
        core.exitDataCleared = true;
        core.connectionHints.clearConnectionHints();
        try {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
        } catch (RuntimeException ignored) {}
        try { WebStorage.getInstance().deleteAllData(); } catch (RuntimeException ignored) {}
        for (BrowserCore.BrowserTab tab : core.tabs().list) if (tab.liveView != null) {
            try { tab.liveView.clearCache(true); } catch (RuntimeException ignored) {}
            try { tab.liveView.clearFormData(); } catch (RuntimeException ignored) {}
            try { tab.liveView.clearHistory(); } catch (RuntimeException ignored) {}
        }
        if (core.dataStore != null) core.dataStore.clearHistory();
        if (core.dataStore != null) core.dataStore.clearSession();
        if (core.siteSettingsStore != null) core.siteSettingsStore.clearAll();
        try { GeolocationPermissions.getInstance().clearAll(); } catch (RuntimeException ignored) {}
        try { WebViewDatabase.getInstance(core).clearHttpAuthUsernamePassword(); } catch (RuntimeException ignored) {}
    }

    void showCommunityNoticeOnFirstLaunch(Bundle state) {
        if (state != null || core.prefs.getBoolean(BrowserCore.PREF_COMMUNITY_NOTICE_SHOWN, false)) return;
        core.prefs.edit().putBoolean(BrowserCore.PREF_COMMUNITY_NOTICE_SHOWN, true).apply();
        // Never put a large dialog allocation into the launch/first-interaction window.
        core.uiHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (core.isFinishing() || (Build.VERSION.SDK_INT >= 17 && core.isDestroyed())) return;
                showCommunityNotice();
            }
        }, 2400L);
    }

    void showCommunityNotice() {
        final AlertDialog dialog = Dialogs.promptDialog(core, "欢迎使用 Median Browser", "轻量、本地优先、无广告与遥测。\n\n" + BrowserCore.COMMUNITY_INFO, "开始使用");
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) { enableDialogLinks(dialog); }
        });
        dialog.show();
    }

    void enableDialogLinks(AlertDialog dialog) {
        TextView message = dialog.findViewById(android.R.id.message);
        if (message == null) return;
        android.text.util.Linkify.addLinks(message, android.text.util.Linkify.WEB_URLS);
        message.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
        message.setLinksClickable(true);
    }

    void showAbout(final Runnable returnAction) {
        String profile = core.deviceProfile == null ? "设备策略：尚未初始化" : core.deviceProfile.summary();
        final AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle("Median Browser " + appVersionName())
                .setMessage("轻量、无广告、无分析与遥测 SDK。\n" + profile
                        + "\n网页能力取决于 Android System WebView。\n" + BrowserCore.COMMUNITY_INFO)
                .setPositiveButton("确定", null)
                .setNeutralButton("隐私说明", null)
                .setNegativeButton("兼容诊断", null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                enableDialogLinks(dialog);
                bindDialogButton(dialog, AlertDialog.BUTTON_NEUTRAL, new View.OnClickListener() {
                    @Override public void onClick(View v) { showPrivacyNotice(); }
                });
                bindDialogButton(dialog, AlertDialog.BUTTON_NEGATIVE, new View.OnClickListener() {
                    @Override public void onClick(View v) { showCompatibilityDiagnostics(); }
                });
            }
        });
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface ignored) {
                core.continueSettingsPanel(returnAction);
            }
        });
        dialog.show();
    }

    void showCompatibilityDiagnostics() {
        final String report = WebViewCompat.getDocumentStartDiagnosticReport()
                + "\n\n不支持 document-start 时会安全降级；无可信桥接时禁用跨域、下载与剪贴板能力。\n\n最近首导航：\n"
                + core.prefs.getString(BrowserCore.PREF_STARTUP_DIAGNOSTIC, "尚无网络首导航记录");
        final AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle("WebView 兼容诊断")
                .setMessage(report)
                .setPositiveButton("运行注入自测", null)
                .setNeutralButton("复制", null)
                .setNegativeButton("关闭", null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                bindDialogButton(dialog, AlertDialog.BUTTON_NEUTRAL, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        ClipboardManager clipboard = (ClipboardManager) core.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(ClipData.newPlainText("Median WebView diagnostics", report));
                            core.toast("诊断信息已复制");
                        }
                    }
                });
                bindDialogButton(dialog, AlertDialog.BUTTON_POSITIVE, new View.OnClickListener() {
                    @Override public void onClick(View v) { runDocumentStartSelfTest(); }
                });
            }
        });
        dialog.show();
    }

    void runDocumentStartSelfTest() {
        if (core.activityDestroyed || core.rootFrame == null) return;
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            core.toast("当前 System WebView 不支持安全的 document-start 注入");
            return;
        }
        final WebView probe = new WebView(core);
        final String token = UrlCleaner.randomToken();
        final ScriptHandler[] registration = new ScriptHandler[1];
        final boolean[] finished = new boolean[] { false };
        WebSettings settings = probe.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        probe.setAlpha(0f);
        core.rootFrame.addView(probe, new FrameLayout.LayoutParams(1, 1));

        final Runnable cleanup = new Runnable() {
            @Override public void run() {
                if (finished[0]) return;
                finished[0] = true;
                if (registration[0] != null) try { registration[0].remove(); } catch (RuntimeException ignored) {}
                if (probe.getParent() instanceof ViewGroup) ((ViewGroup) probe.getParent()).removeView(probe);
                try { probe.stopLoading(); } catch (RuntimeException ignored) {}
                probe.destroy();
            }
        };

        probe.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript("String(window.__medianCompatOrder||'missing')", new ValueCallback<String>() {
                    @Override public void onReceiveValue(String value) {
                        boolean passed = value != null && value.contains("before");
                        cleanup.run();
                        if (!core.activityDestroyed)
                            core.toast(passed ? "document-start 自测通过" : "document-start 自测失败，已保持安全降级");
                    }
                });
            }
        });
        try {
            registration[0] = WebViewCompat.addDocumentStartJavaScript(
                    probe, "window.__medianCompatToken=" + JSONObject.quote(token) + ";",
                    "https://median-compat.invalid");
            String html = "<!doctype html><meta charset=utf-8><script>"
                    + "window.__medianCompatOrder=(window.__medianCompatToken===" + JSONObject.quote(token)
                    + ")?'before':'after';</script>compat";
            probe.loadDataWithBaseURL("https://median-compat.invalid/", html, "text/html", "UTF-8", null);
            core.uiHandler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (finished[0]) return;
                    cleanup.run();
                    if (!core.activityDestroyed) core.toast("document-start 自测超时，已保持安全降级");
                }
            }, 6000L);
        } catch (RuntimeException error) {
            cleanup.run();
            core.toast("自测无法启动：" + core.safeMessage(error));
        }
    }

    String appVersionName() {
        try {
            PackageInfo info = core.getPackageManager().getPackageInfo(core.getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (Exception ignored) { return ""; }
    }

    void showPrivacyNotice() {
        Dialogs.prompt(core, "隐私与数据处理", "书签、历史、标签、设置、脚本与过滤规则保存在本机；Median 不含广告、分析、遥测或同步服务。\n\n网站、搜索、翻译和订阅服务会收到正常网络请求。摄像头、麦克风与位置仅在 HTTPS 页面请求且你授权后提供。\n\n密码库使用 Keystore 与 AES-GCM。用户脚本是第三方代码，请只安装可信脚本。导出文件请自行保管。", "知道了");
    }

}
