// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import static com.xinyv.median.ByteFormat.humanBytes;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebView;
import org.json.JSONObject;
import java.util.List;

/** Owns the page-tools sheet, offline page library and page actions. */
final class PageToolsController {
    private final BrowserCore core;

    PageToolsController(BrowserCore core) {
        this.core = core;
    }

    void showPageTools() {
        if (core.isInternalBrowserUrl(core.currentPageUrl)) { core.toast("当前页面没有网页工具"); return; }
        int offlineCount = core.services.offlinePages().getAll().size();
        PageAssistant assistant = core.services.assistant();
        String[] items = new String[] {
                "页面内查找", "切换沉浸阅读模式", assistant.isSpeaking() ? "停止朗读" : "朗读正文",
                "页面结构与统计", "TLS 证书与 SHA-256", "保存完整离线页面", "离线页面库 · " + offlineCount + " 页",
                "分享当前页面", "复制页面地址", "复制无跟踪参数地址", "翻译为简体中文",
                "打印或另存为 PDF", "媒体中心 · 已发现 " + core.mediaSniffer.size() + " 项", "当前页脚本命令",
                "使用系统浏览器打开\n可用于 Passkey 等系统凭据登录",
                "收起工具栏\n全屏浏览，向下轻滑恢复"
        };
        int[] icons = new int[] { BrowserIconView.SEARCH, BrowserIconView.INFO, BrowserIconView.SPEED, BrowserIconView.INFO,
                BrowserIconView.SHIELD, BrowserIconView.STORAGE, BrowserIconView.STORAGE, BrowserIconView.SHARE, BrowserIconView.PLUS,
                BrowserIconView.SHIELD, BrowserIconView.INFO, BrowserIconView.STORAGE,
                BrowserIconView.SPEED, BrowserIconView.SCRIPT, BrowserIconView.PLUS, BrowserIconView.APPEARANCE };
        core.chrome().showActionSheet("页面工具", core.currentHost(), items, icons, null, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.settingsPanels().showFindDialog();
                else if (which == 1) toggleReaderMode();
                else if (which == 2) toggleReadAloud();
                else if (which == 3) showPageInfo();
                else if (which == 4) showTlsInfo();
                else if (which == 5) saveOfflinePage();
                else if (which == 6) showOfflinePages();
                else if (which == 7) core.settingsPanels().sharePage();
                else if (which == 8) core.copyPageUrl();
                else if (which == 9) copyCleanPageUrl();
                else if (which == 10) core.translatePage();
                else if (which == 11) core.printPage();
                else if (which == 12) core.media().probeAndShowMediaCenter();
                else if (which == 13) core.script().showPageScriptCommands();
                else if (which == 14) openCurrentPageInSystemBrowser();
                else {
                    core.immersiveScrollChrome = true;
                    core.prefs.edit().putBoolean("immersive_scroll_chrome", true).apply();
                    core.chrome().updateImmersivePageLayout();
                    core.chrome().settleImmersiveChrome(true, false);
                }
            }
        });
    }

    void openCurrentPageInSystemBrowser() {
        if (!core.isNetworkPage(core.currentPageUrl)) { core.toast("当前页面没有可打开的网页"); return; }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(core.currentPageUrl));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            core.startActivity(intent);
        } catch (Exception e) { core.toast("没有可用的系统浏览器"); }
    }

    void toggleReaderMode() {
        if (core.webView == null || !core.isNetworkPage(core.currentPageUrl)) { core.toast("当前页面不支持阅读模式"); return; }
        final WebView source = core.webView;
        final long sequence = core.navigationSequence;
        core.services.assistant().toggleReader(source, core.nightMode, new PageAssistant.Callback<String>() {
            @Override public void onResult(String value, Exception error) {
                if (!core.isCurrentPageCallback(source, sequence)) return;
                if (error != null) core.toast("阅读模式失败：" + core.safeMessage(error));
                else if ("none".equals(value)) core.toast("没有识别到足够长的正文");
                else core.toast("on".equals(value) ? "阅读模式已开启" : "阅读模式已关闭");
            }
        });
    }

    void toggleReadAloud() {
        final PageAssistant assistant = core.services.assistant();
        if (assistant.isSpeaking()) { assistant.stop(); core.toast("朗读已停止"); return; }
        final WebView source = core.webView;
        final long sequence = core.navigationSequence;
        assistant.speak(source, new PageAssistant.Callback<Boolean>() {
            @Override public void onResult(Boolean value, Exception error) {
                if (!core.isCurrentPageCallback(source, sequence)) {
                    assistant.stop();
                    return;
                }
                if (error == null && Boolean.TRUE.equals(value)) core.toast("开始朗读正文");
                else core.toast(error == null ? "无法开始朗读" : "朗读失败：" + core.safeMessage(error));
            }
        });
    }

    void showPageInfo() {
        if (core.webView == null) return;
        final WebView source = core.webView;
        final long sequence = core.navigationSequence;
        core.services.assistant().pageInfo(source, new PageAssistant.Callback<JSONObject>() {
            @Override public void onResult(JSONObject info, Exception error) {
                if (!core.isCurrentPageCallback(source, sequence)) return;
                if (error != null || info == null) { core.toast("无法分析页面"); return; }
                Dialogs.prompt(core, "页面信息", "标题：" + info.optString("title", "") +
                                "\n语言：" + info.optString("lang", "未声明") +
                                "\n编码：" + info.optString("charset", "") +
                                "\n字符：" + info.optLong("characters", 0L) +
                                "\n词语估算：" + info.optLong("words", 0L) +
                                "\n链接：" + info.optInt("links", 0) +
                                "\n图片：" + info.optInt("images", 0) +
                                "\n表单：" + info.optInt("forms", 0) +
                                "\n脚本：" + info.optInt("scripts", 0) + "\n\n" + info.optString("url", ""));
            }
        });
    }

    void showTlsInfo() {
        final String url = core.currentPageUrl;
        final WebView source = core.webView;
        final long sequence = core.navigationSequence;
        if (url == null || !url.regionMatches(true, 0, "https://", 0, 8) ||
                core.scriptExecutor == null || core.scriptExecutor.isShutdown()) {
            core.toast("当前页面不是可检查的 HTTPS 页面");
            return;
        }
        final String userAgent = source == null ? null : source.getSettings().getUserAgentString();
        core.toast("正在独立探测服务器证书（结果不代表当前页面加载响应）…");
        core.executeTask(core.scriptExecutor, new Runnable() {
            @Override public void run() {
                TlsInspector.Result value = null;
                Exception failure = null;
                try { value = TlsInspector.inspect(url, userAgent); } catch (Exception e) { failure = e; }
                final TlsInspector.Result result = value;
                final Exception error = failure;
                core.uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!core.isCurrentPageCallback(source, sequence) || !url.equals(core.currentPageUrl)) return;
                        if (error != null) { core.toast("证书检查失败：" + core.safeMessage(error)); return; }
                        Dialogs.prompt(core, "TLS 证书", result.summary());
                    }
                });
            }
        });
    }

    void saveOfflinePage() {
        if (core.webView == null || !core.isNetworkPage(core.currentPageUrl)) { core.toast("仅支持保存 HTTP(S) 页面"); return; }
        core.toast("正在保存完整离线页面…");
        core.services.offlinePages().save(core.webView, core.webView.getTitle(), core.currentPageUrl, new OfflinePageStore.Callback() {
            @Override public void onComplete(OfflinePageStore.Entry entry, Exception error) {
                if (core.activityDestroyed) return;
                core.toast(error == null ? "离线页面已保存 · " + humanBytes(entry.size) : "保存失败：" + core.safeMessage(error));
            }
        });
    }

    void showOfflinePages() {
        final List<OfflinePageStore.Entry> entries = core.services.offlinePages().getAll();
        if (entries.size() == 0) { core.toast("还没有离线页面"); return; }
        String[] labels = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            OfflinePageStore.Entry entry = entries.get(i);
            labels[i] = core.safeTitle(entry.title, entry.url) + " · " + humanBytes(entry.size) + "\n" + core.hostOf(entry.url);
        }
        new AlertDialog.Builder(core).setTitle("离线页面").setItems(labels, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) { showOfflineActions(entries.get(which)); }
        }).setNegativeButton("返回", new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) { core.librarySheet().showBrowserLibrary(); }
        }).setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface dialog) { core.librarySheet().showBrowserLibrary(); }
        }).show();
    }

    void showOfflineActions(final OfflinePageStore.Entry entry) {
        String[] items = new String[] { "离线打开", "打开原网页", "分享归档文件", "删除离线页面" };
        core.chrome().showActionSheet(entry.title, entry.url, items, new int[] { BrowserIconView.PLUS, BrowserIconView.RELOAD,
                BrowserIconView.SHARE, BrowserIconView.CLOSE }, null, null,
                new Runnable() { @Override public void run() { showOfflinePages(); } }, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    String offlineUrl = core.services.offlinePages().uriFor(entry).toString();
                    core.nav().prepareOfflineDestination(core.webView, offlineUrl);
                    core.webView.loadUrl(offlineUrl);
                }
                else if (which == 1) core.startup().loadInput(entry.url);
                else if (which == 2) {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("application/x-mimearchive");
                    share.putExtra(Intent.EXTRA_STREAM, core.services.offlinePages().uriFor(entry));
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try { core.startActivity(Intent.createChooser(share, "分享离线页面")); }
                    catch (Exception e) { core.toast("没有可用的分享应用"); }
                } else {
                    confirmDeleteOfflinePage(entry);
                }
            }
        });
    }

    void confirmDeleteOfflinePage(final OfflinePageStore.Entry entry) {
        new AlertDialog.Builder(core).setTitle("删除离线页面？").setMessage(entry.title)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        core.services.offlinePages().remove(entry.file);
                        core.toast("离线页面已删除");
                        if (core.services.offlinePages().getAll().isEmpty()) core.librarySheet().showBrowserLibrary();
                        else showOfflinePages();
                    }
                }).setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { showOfflineActions(entry); }
                }).setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface dialog) { showOfflineActions(entry); }
                }).show();
    }

    void copyCleanPageUrl() {
        String url = core.currentPageUrl;
        if (url == null || !core.isNetworkPage(url)) return;
        String cleaned = UrlCleaner.cleanTracking(url);
        core.copyText("无跟踪参数地址", cleaned,
                url.equals(cleaned) ? "地址中没有已知跟踪参数" : "已复制清理后的地址");
    }

}
