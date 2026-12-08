// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.content.Context;
import android.content.Intent;
import android.webkit.WebView;

/**
 * Owns the browser menu dashboard and the settings root panels. Behavior and text are
 * identical to the original MainActivity methods; state and shared UI primitives arrive
 * through Host so the panels can be evolved without growing the Activity god class.
 */
final class MenuSheetController {
    interface SheetHandler { void onItem(int index); }

    interface Host {
        boolean requireStartupReady();
        void clearStartupSessionPending();
        String currentHost();
        String modeLabel();
        String currentPageUrl();
        WebView webView();
        boolean isNetworkPage(String url);
        boolean isCurrentPageBookmarked();
        boolean desktopMode();
        boolean nightMode();
        boolean adBlockEnabled();
        boolean edgeNavigationEnabled();
        boolean httpsOnly();
        boolean cleanTrackingParameters();
        boolean acceptThirdPartyCookies();
        boolean immersiveScrollChrome();
        boolean clearDataOnExit();
        String externalAppMode();
        int customSearchEngineCount();
        String homeOpenBehaviorLabel();
        String searchEngineLabel();
        void toggleDesktopMode();
        void toggleAdBlock();
        void toggleEdgeNavigation();
        void toggleHttpsOnly();
        void toggleCleanTrackingParameters();
        void toggleAcceptThirdPartyCookies();
        void toggleImmersiveScrollChrome();
        void toggleClearDataOnExit();
        void toggleNightMode();
        void toast(String message);
        Context context();
        void startActivity(Intent intent) throws Exception;

        void showDashboardSheet(String title, String subtitle, String[] items, int[] icons,
                                int[] rowKinds, int columns, int[] sectionStarts,
                                String[] sectionTitles, Runnable backAction,
                                Runnable footerAction, String footerText, int footerIcon,
                                SheetHandler handler);
        void showActionSheet(String title, String subtitle, String[] items, int[] icons,
                             int[] rowKinds, String[] sectionHeaders, Runnable backAction,
                             SheetHandler handler);

        void newTab();
        void showTabTools();
        void showBrowserLibrary();
        void showDownloadCenter();
        void toggleCurrentBookmark();
        void showProtectionPanel(Runnable backAction);
        void showPageTools();
        void startQrScan();
        void showBrowserSettings();
        void showBrowsingSettings();
        void showExtensionSettings();
        void showPrivacyDataSettings();
        void showSearchSettings();
        void showHomeCustomization(Runnable backAction);
        void showDownloadSettings();
        void showPerformancePanel(Runnable backAction);
        void showAbout(Runnable backAction);
        void startAdPicker();
        void showFilterCenter(Runnable backAction);
        void showScriptCenter(Runnable backAction);
        void showPasswordMenu(Runnable backAction);
        void showSiteSettings();
        void showExternalAppModeChoice();
        void showStoragePanel(Runnable backAction);
        void showHomeOpenBehaviorChoice(boolean returnToCustomization);
        void showSearchEngineDialog(Runnable returnAction);
        void showCustomSearchList(Runnable returnAction);
    }

    private static final int SHEET_ROW_NAVIGATE = 0;
    private static final int SHEET_ROW_ACTION = 1;
    private static final int SHEET_ROW_TOGGLE_OFF = 2;
    private static final int SHEET_ROW_TOGGLE_ON = 3;

    private final Host host;

    MenuSheetController(Host host) { this.host = host; }

    private void toast(String message) { host.toast(message); }

    private Runnable settingsBack() {
        return new Runnable() {
            @Override public void run() { host.showBrowserSettings(); }
        };
    }

    void showMainMenu() {
        if (!host.requireStartupReady()) return;
        host.clearStartupSessionPending();
        String subtitle = host.currentHost().length() == 0 ? host.modeLabel()
                : host.currentHost() + " · " + host.modeLabel();
        boolean bookmarked = host.isCurrentPageBookmarked();
        String[] items = new String[] {
                "新建标签页",
                "标签页工具",
                "书签与历史",
                "下载中心",
                bookmarked ? "管理收藏" : "收藏本页",
                "保护与脚本",
                "桌面网站",
                "深色模式",
                "广告拦截",
                "页面工具",
                "扫描二维码",
                "隐私窗口"
        };
        int[] icons = new int[] {
                BrowserIconView.PLUS, BrowserIconView.TABS, BrowserIconView.HISTORY,
                BrowserIconView.DOWNLOAD, BrowserIconView.BOOKMARK, BrowserIconView.SHIELD,
                BrowserIconView.DESKTOP, BrowserIconView.APPEARANCE, BrowserIconView.SHIELD,
                BrowserIconView.MENU, BrowserIconView.QR, BrowserIconView.SHIELD
        };
        int[] kinds = new int[] {
                SHEET_ROW_ACTION, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                SHEET_ROW_ACTION, SHEET_ROW_NAVIGATE,
                host.desktopMode() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                host.nightMode() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                host.adBlockEnabled() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                SHEET_ROW_NAVIGATE, SHEET_ROW_ACTION, SHEET_ROW_ACTION
        };
        host.showDashboardSheet("Median", subtitle, items, icons, kinds, 3,
                new int[] { 0, 6, 9 }, new String[] { "常用", "快捷开关", "工具" },
                null, new Runnable() {
                    @Override public void run() { host.showBrowserSettings(); }
                }, "浏览器设置", BrowserIconView.SETTINGS, new SheetHandler() {
            @Override public void onItem(int which) {
                switch (which) {
                    case 0: host.newTab(); break;
                    case 1: host.showTabTools(); break;
                    case 2: host.showBrowserLibrary(); break;
                    case 3: host.showDownloadCenter(); break;
                    case 4: host.toggleCurrentBookmark(); break;
                    case 5:
                        host.showProtectionPanel(new Runnable() {
                            @Override public void run() { showMainMenu(); }
                        });
                        break;
                    case 6:
                        host.toggleDesktopMode();
                        showMainMenu();
                        break;
                    case 7:
                        host.toggleNightMode();
                        showMainMenu();
                        break;
                    case 8:
                        host.toggleAdBlock();
                        toast(host.adBlockEnabled() ? "广告拦截已开启" : "广告拦截已关闭");
                        showMainMenu();
                        break;
                    case 9: host.showPageTools(); break;
                    case 10: host.startQrScan(); break;
                    case 11: openPrivateWindow(); break;
                    default: break;
                }
            }
        });
    }

    void showPrivacyTools() {
        String[] items = new String[] {
                "广告与隐私过滤器\n订阅、例外与规则诊断",
                "用户脚本\n安装、更新、启停与脚本命令",
                "密码管理器\n本地加密保存与填充"
        };
        int[] icons = new int[] { BrowserIconView.SHIELD, BrowserIconView.SCRIPT, BrowserIconView.KEY };
        host.showActionSheet("隐私与扩展", "全部数据默认只保存在本机", items, icons,
                null, null, new Runnable() {
                    @Override public void run() { showMainMenu(); }
                }, new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) host.showFilterCenter(new Runnable() {
                    @Override public void run() { showPrivacyTools(); }
                });
                else if (which == 1) host.showScriptCenter(new Runnable() {
                    @Override public void run() { showPrivacyTools(); }
                });
                else host.showPasswordMenu(new Runnable() {
                    @Override public void run() { showPrivacyTools(); }
                });
            }
        });
    }

    void openPrivateWindow() {
        if (android.os.Build.VERSION.SDK_INT < 28) {
            toast("Android 8 的系统 WebView 不支持可靠的数据目录隔离；为避免伪无痕，本机不开放隐私窗口");
            return;
        }
        try { host.startActivity(new Intent(host.context(), PrivateActivity.class)); }
        catch (Exception e) { toast("无法启动隐私窗口"); }
    }

    void showBrowserSettings() {
        host.clearStartupSessionPending();
        String[] items = new String[] {
                "广告拦截\n" + (host.adBlockEnabled() ? "已开启" : "已关闭"),
                "深色模式\n" + (host.nightMode() ? "已开启" : "已关闭"),
                "侧滑导航\n" + (host.edgeNavigationEnabled() ? "已开启" : "已关闭"),
                "标记广告\n" + (host.isNetworkPage(host.currentPageUrl()) ? "点选并隐藏网页元素" : "请先打开网页"),
                "浏览与搜索\n连接、启动和地址栏",
                "主页与外观\n主页、布局和主题",
                "脚本与拦截\n过滤器、规则和脚本",
                "隐私与密码\n密码库、权限与数据",
                "下载设置\n目录与下载策略",
                "性能模式\n当前：" + host.modeLabel(),
                "关于 Median\n版本信息与社区"
        };
        int[] icons = new int[] {
                BrowserIconView.SHIELD, BrowserIconView.APPEARANCE, BrowserIconView.BACK,
                BrowserIconView.CLEAN, BrowserIconView.SEARCH, BrowserIconView.HOME,
                BrowserIconView.SCRIPT, BrowserIconView.KEY, BrowserIconView.DOWNLOAD,
                BrowserIconView.SPEED, BrowserIconView.INFO
        };
        int[] kinds = new int[] {
                host.adBlockEnabled() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                host.nightMode() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                host.edgeNavigationEnabled() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                SHEET_ROW_ACTION,
                SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                SHEET_ROW_NAVIGATE
        };
        host.showDashboardSheet("设置", "常用开关与分类设置", items, icons, kinds, 2,
                new int[] { 0, 4, 10 }, new String[] { "常用操作", "设置分类", "其他" },
                new Runnable() {
                    @Override public void run() { showMainMenu(); }
                }, null, null, 0, new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    host.toggleAdBlock();
                    toast(host.adBlockEnabled() ? "广告拦截已开启" : "广告拦截已关闭");
                    showBrowserSettings();
                } else if (which == 3) {
                    if (!host.isNetworkPage(host.currentPageUrl())) {
                        toast("请先打开普通网页再标记广告");
                        showBrowserSettings();
                        return;
                    }
                    host.startAdPicker();
                } else if (which == 1) {
                    host.toggleNightMode();
                    // Keep the settings dashboard in place after a live theme switch so the
                    // user can continue adjusting options without reopening the menu.
                    showBrowserSettings();
                } else if (which == 2) {
                    host.toggleEdgeNavigation();
                    toast(host.edgeNavigationEnabled() ? "网页边缘手势已开启" : "网页边缘手势已关闭");
                    showBrowserSettings();
                } else if (which == 4) host.showBrowsingSettings();
                else if (which == 5) host.showHomeCustomization(settingsBack());
                else if (which == 6) host.showExtensionSettings();
                else if (which == 7) host.showPrivacyDataSettings();
                else if (which == 8) host.showDownloadSettings();
                else if (which == 9) host.showPerformancePanel(settingsBack());
                else host.showAbout(settingsBack());
            }
        });
    }

    void showBrowsingSettings() {
        String[] items = new String[] {
                "HTTPS 优先",
                "清理跟踪参数",
                "第三方 Cookie",
                "启动时\n" + host.homeOpenBehaviorLabel(),
                "默认搜索\n" + host.searchEngineLabel(),
                "沉浸式滚动栏\n下滑隐藏顶栏和底栏，上滑显示"
        };
        int[] icons = new int[] { BrowserIconView.SHIELD, BrowserIconView.CLEAN,
                BrowserIconView.COOKIE, BrowserIconView.STARTUP, BrowserIconView.SEARCH, BrowserIconView.APPEARANCE };
        int[] kinds = new int[] {
                host.httpsOnly() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                host.cleanTrackingParameters() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                host.acceptThirdPartyCookies() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                host.immersiveScrollChrome() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF
        };
        host.showActionSheet("浏览与搜索", "连接、启动和地址栏", items, icons, kinds, null,
                settingsBack(), new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) host.toggleHttpsOnly();
                else if (which == 1) host.toggleCleanTrackingParameters();
                else if (which == 2) {
                    host.toggleAcceptThirdPartyCookies();
                    toast(host.acceptThirdPartyCookies() ? "第三方 Cookie 已全局允许" :
                            "第三方 Cookie 已默认阻止，可按网站放行");
                } else if (which == 3) host.showHomeOpenBehaviorChoice(false);
                else if (which == 4) host.showSearchSettings();
                else {
                    host.toggleImmersiveScrollChrome();
                    toast(host.immersiveScrollChrome() ? "沉浸式滚动栏已开启" : "沉浸式滚动栏已关闭");
                }
            }
        });
    }

    void showExtensionSettings() {
        String[] items = new String[] {
                "广告拦截",
                "手动屏蔽页面元素",
                "过滤器订阅与规则",
                "用户脚本"
        };
        int[] icons = new int[] { BrowserIconView.SHIELD, BrowserIconView.CLEAN,
                BrowserIconView.STORAGE, BrowserIconView.SCRIPT };
        int[] kinds = new int[] { host.adBlockEnabled() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                SHEET_ROW_ACTION, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE };
        host.showActionSheet("脚本与广告拦截", "规则与脚本均在本机处理", items, icons,
                kinds, null, settingsBack(), new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    host.toggleAdBlock();
                    toast(host.adBlockEnabled() ? "广告拦截已开启" : "广告拦截已关闭");
                } else if (which == 1) {
                    if (!host.isNetworkPage(host.currentPageUrl())) {
                        toast("请先打开普通网页再标记广告");
                        showExtensionSettings();
                    } else host.startAdPicker();
                } else if (which == 2) host.showFilterCenter(new Runnable() {
                    @Override public void run() { showExtensionSettings(); }
                });
                else host.showScriptCenter(new Runnable() {
                    @Override public void run() { showExtensionSettings(); }
                });
            }
        });
    }

    void showPrivacyDataSettings() {
        String hostName = host.currentHost();
        String[] items = new String[] {
                "当前网站权限\n" + (hostName.length() == 0 ? "请先打开网页" : hostName),
                "打开外部应用\n当前：" + ExternalAppPolicy.label(host.externalAppMode()),
                "密码库",
                "书签与历史",
                "存储与数据",
                "隐私窗口",
                "退出时清理浏览数据\n不删除书签、密码、下载与脚本"
        };
        int[] icons = new int[] { BrowserIconView.SHIELD, BrowserIconView.SHARE, BrowserIconView.KEY,
                BrowserIconView.HISTORY, BrowserIconView.STORAGE, BrowserIconView.SHIELD, BrowserIconView.CLOSE };
        int[] kinds = new int[] { SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                host.clearDataOnExit() ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF };
        host.showActionSheet("隐私与数据", "本地优先", items, icons,
                kinds, null, settingsBack(), new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) host.showSiteSettings();
                else if (which == 1) host.showExternalAppModeChoice();
                else if (which == 2) host.showPasswordMenu(new Runnable() {
                    @Override public void run() { showPrivacyDataSettings(); }
                });
                else if (which == 3) host.showBrowserLibrary();
                else if (which == 4) host.showStoragePanel(settingsBack());
                else if (which == 5) openPrivateWindow();
                else {
                    host.toggleClearDataOnExit();
                    toast(host.clearDataOnExit() ? "退出时将清理浏览数据" : "退出时不自动清理浏览数据");
                }
            }
        });
    }

    void showSearchSettings() {
        int customCount = host.customSearchEngineCount();
        String[] items = new String[] {
                "默认搜索引擎\n当前：" + host.searchEngineLabel(),
                "管理自定义搜索引擎\n已保存 " + customCount + " 个"
        };
        int[] icons = new int[] { BrowserIconView.SEARCH, BrowserIconView.SETTINGS };
        final Runnable returnHere = new Runnable() {
            @Override public void run() { showSearchSettings(); }
        };
        host.showActionSheet("搜索设置", "地址栏与主页共用", items, icons,
                null, null, settingsBack(), new SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) host.showSearchEngineDialog(returnHere);
                else host.showCustomSearchList(returnHere);
            }
        });
    }
}
