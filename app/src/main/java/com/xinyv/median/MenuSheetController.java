// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.content.Context;
import android.content.Intent;
import android.webkit.WebView;

/**
 * Owns the browser menu dashboard and the settings root panels. Behavior and text are
 * identical to the original MainActivity methods; state and shared UI primitives arrive
 * through the shared BrowserCore instance.
 */
final class MenuSheetController {

    private static final int SHEET_ROW_NAVIGATE = 0;
    private static final int SHEET_ROW_ACTION = 1;
    private static final int SHEET_ROW_TOGGLE_OFF = 2;
    private static final int SHEET_ROW_TOGGLE_ON = 3;

    private final BrowserCore core;

    MenuSheetController(BrowserCore core) { this.core = core; }

    private void toast(String message) { core.toast(message); }

    private Runnable settingsBack() {
        return new Runnable() {
            @Override public void run() { core.menuSheet().showBrowserSettings(); }
        };
    }

    /**
     * 过滤掉深色模式入口后显示菜单面板。
     *
     * 菜单由 items / icons / kinds 三个平行数组构成，渲染层把数组下标直接当作
     * SheetHandler#onItem 的参数，sectionStarts 也按同一套下标插入分组标题。
     * 因此不能简单地从数组里删掉「深色模式」这一行，否则后续点击与分组会整体错位
     * （例如主菜单点「广告拦截」会变成「页面工具」）。这里统一处理：
     *   1) 剔除标题含「深色模式」的行，同步裁剪 icons / kinds，并让每个分组起点
     *      前移「其之前被隐藏的行数」；
     *   2) 建立「过滤后下标 -> 原始下标」映射并包装 handler，把点击还原成原始位置，
     *      这样各面板原有的 switch / if 分支完全不用改。
     *
     * 当前命中两处，均已在下方 items 数组就地用注释标注：
     *   - 主菜单「快捷开关」中间的「深色模式」
     *   - 设置「常用操作」中的「深色模式」
     * 底层深色逻辑、偏好与资源保持不变，仅不再向用户暴露入口。
     */
    private void showMenuWithoutDarkMode(String title, String subtitle, String[] items,
            int[] icons, int[] kinds, int columns, int[] sectionStarts, String[] sectionTitles,
            Runnable backAction, Runnable footerAction, String footerText, int footerIcon,
            final BrowserCore.SheetHandler handler) {
        // 标记所有涉及深色模式的行
        boolean[] hidden = new boolean[items.length];
        int visible = items.length;
        for (int i = 0; i < items.length; i++) {
            hidden[i] = items[i] != null && items[i].contains("深色模式");
            if (hidden[i]) visible--;
        }
        if (visible == items.length) {
            core.sheetContent().showDashboardSheet(title, subtitle, items, icons, kinds, columns,
                    sectionStarts, sectionTitles, backAction, footerAction, footerText, footerIcon, handler);
            return;
        }

        String[] rows = new String[visible];
        int[] rowIcons = new int[visible];
        int[] rowKinds = new int[visible];
        final int[] originalIndex = new int[visible];
        for (int i = 0, p = 0; i < items.length; i++) {
            if (hidden[i]) continue;
            rows[p] = items[i];
            rowIcons[p] = icons[i];
            rowKinds[p] = kinds[i];
            originalIndex[p] = i;
            p++;
        }

        // 分组起点跟随被隐藏的行前移；分组标题数量不变（两处调用均无分组被清空）
        int[] starts = new int[sectionStarts.length];
        for (int s = 0; s < sectionStarts.length; s++) {
            int shift = 0;
            for (int i = 0; i < sectionStarts[s] && i < items.length; i++) if (hidden[i]) shift++;
            starts[s] = sectionStarts[s] - shift;
        }

        // 点击下标映射回原始数组位置，原有 switch / if 分支无需改动
        BrowserCore.SheetHandler mapped = new BrowserCore.SheetHandler() {
            @Override public void onItem(int index) {
                if (index >= 0 && index < originalIndex.length) handler.onItem(originalIndex[index]);
            }
        };
        core.sheetContent().showDashboardSheet(title, subtitle, rows, rowIcons, rowKinds, columns,
                starts, sectionTitles, backAction, footerAction, footerText, footerIcon, mapped);
    }

    void showMainMenu() {
        if (!core.requireStartupReady()) return;
        core.startupSessionPending = false;
        String subtitle = core.currentHost().length() == 0 ? core.settingsPanels().modeLabel()
                : core.currentHost() + " · " + core.settingsPanels().modeLabel();
        boolean bookmarked = (core.dataStore != null && core.dataStore.isBookmarked(core.currentPageUrl));
        String[] items = new String[] {
                "新建标签页",
                "标签页工具",
                "书签与历史",
                "下载中心",
                bookmarked ? "管理收藏" : "收藏本页",
                "保护与脚本",
                "桌面网站",
                "深色模式", // 深色模式入口：由 showMenuWithoutDarkMode() 运行时过滤隐藏（主菜单「快捷开关」中间）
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
                core.desktopMode ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                core.nightMode ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                core.adBlockEnabled ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                SHEET_ROW_NAVIGATE, SHEET_ROW_ACTION, SHEET_ROW_ACTION
        };
        showMenuWithoutDarkMode("Median", subtitle, items, icons, kinds, 3,
                new int[] { 0, 6, 9 }, new String[] { "常用", "快捷开关", "工具" },
                null, new Runnable() {
                    @Override public void run() { core.menuSheet().showBrowserSettings(); }
                }, "浏览器设置", BrowserIconView.SETTINGS, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                switch (which) {
                    case 0: core.tabs().newTab(); break;
                    case 1: core.tabs().showTabTools(); break;
                    case 2: core.librarySheet().showBrowserLibrary(); break;
                    case 3: core.downloads().showDownloadCenter(); break;
                    case 4: core.librarySheet().toggleCurrentBookmark(); break;
                    case 5:
                        core.protection().showProtectionPanel(new Runnable() {
                            @Override public void run() { showMainMenu(); }
                        });
                        break;
                    case 6:
                        core.toggleDesktopMode();
                        showMainMenu();
                        break;
                    case 7:
                        core.appearance().toggleNightMode();
                        showMainMenu();
                        break;
                    case 8:
                        core.toggleAdBlock();
                        toast(core.adBlockEnabled ? "广告拦截已开启" : "广告拦截已关闭");
                        showMainMenu();
                        break;
                    case 9: core.pageTools().showPageTools(); break;
                    case 10: core.qr().startQrScan(); break;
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
        core.chrome().showActionSheet("隐私与扩展", "全部数据默认只保存在本机", items, icons,
                null, null, new Runnable() {
                    @Override public void run() { showMainMenu(); }
                }, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.protection().showFilterCenter(new Runnable() {
                    @Override public void run() { showPrivacyTools(); }
                });
                else if (which == 1) core.showScriptCenter(new Runnable() {
                    @Override public void run() { showPrivacyTools(); }
                });
                else core.credentials().showPasswordMenu(new Runnable() {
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
        try { core.startActivity(new Intent(core, PrivateActivity.class)); }
        catch (Exception e) { toast("无法启动隐私窗口"); }
    }

    void showBrowserSettings() {
        core.startupSessionPending = false;
        String[] items = new String[] {
                "广告拦截\n" + (core.adBlockEnabled ? "已开启" : "已关闭"),
                "深色模式\n" + (core.nightMode ? "已开启" : "已关闭"), // 深色模式入口：由 showMenuWithoutDarkMode() 运行时过滤隐藏（设置「常用操作」）
                "侧滑导航\n" + (core.edgeNavigationEnabled ? "已开启" : "已关闭"),
                "标记广告\n" + (core.isNetworkPage(core.currentPageUrl) ? "点选并隐藏网页元素" : "请先打开网页"),
                "浏览与搜索\n连接、启动和地址栏",
                "主页与外观\n主页、布局和主题",
                "脚本与拦截\n过滤器、规则和脚本",
                "隐私与密码\n密码库、权限与数据",
                "下载设置\n目录与下载策略",
                "性能模式\n当前：" + core.settingsPanels().modeLabel(),
                "关于 Median\n版本信息与社区"
        };
        int[] icons = new int[] {
                BrowserIconView.SHIELD, BrowserIconView.APPEARANCE, BrowserIconView.BACK,
                BrowserIconView.CLEAN, BrowserIconView.SEARCH, BrowserIconView.HOME,
                BrowserIconView.SCRIPT, BrowserIconView.KEY, BrowserIconView.DOWNLOAD,
                BrowserIconView.SPEED, BrowserIconView.INFO
        };
        int[] kinds = new int[] {
                core.adBlockEnabled ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                core.nightMode ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                core.edgeNavigationEnabled ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                SHEET_ROW_ACTION,
                SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                SHEET_ROW_NAVIGATE
        };
        showMenuWithoutDarkMode("设置", "常用开关与分类设置", items, icons, kinds, 2,
                new int[] { 0, 4, 10 }, new String[] { "常用操作", "设置分类", "其他" },
                new Runnable() {
                    @Override public void run() { showMainMenu(); }
                }, null, null, 0, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    core.toggleAdBlock();
                    toast(core.adBlockEnabled ? "广告拦截已开启" : "广告拦截已关闭");
                    showBrowserSettings();
                } else if (which == 3) {
                    if (!core.isNetworkPage(core.currentPageUrl)) {
                        toast("请先打开普通网页再标记广告");
                        showBrowserSettings();
                        return;
                    }
                    core.adPicker().startAdPicker();
                } else if (which == 1) {
                    core.appearance().toggleNightMode();
                    // Keep the settings dashboard in place after a live theme switch so the
                    // user can continue adjusting options without reopening the menu.
                    showBrowserSettings();
                } else if (which == 2) {
                    core.toggleEdgeNavigation();
                    toast(core.edgeNavigationEnabled ? "网页边缘手势已开启" : "网页边缘手势已关闭");
                    showBrowserSettings();
                } else if (which == 4) core.showBrowsingSettings();
                else if (which == 5) core.homeCustomization().show(settingsBack());
                else if (which == 6) core.showExtensionSettings();
                else if (which == 7) core.showPrivacyDataSettings();
                else if (which == 8) core.downloads().showDownloadSettings();
                else if (which == 9) core.settingsPanels().showPerformancePanel(settingsBack());
                else core.settingsPanels().showAbout(settingsBack());
            }
        });
    }

    void showBrowsingSettings() {
        String[] items = new String[] {
                "HTTPS 优先",
                "清理跟踪参数",
                "第三方 Cookie",
                "启动时\n" + core.nav().homeOpenBehaviorLabel(),
                "默认搜索\n" + core.search().searchEngineLabel(),
                "沉浸式滚动栏\n下滑隐藏顶栏和底栏，上滑显示"
        };
        int[] icons = new int[] { BrowserIconView.SHIELD, BrowserIconView.CLEAN,
                BrowserIconView.COOKIE, BrowserIconView.STARTUP, BrowserIconView.SEARCH, BrowserIconView.APPEARANCE };
        int[] kinds = new int[] {
                core.httpsOnly ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                core.cleanTrackingParameters ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                core.acceptThirdPartyCookies ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE,
                core.immersiveScrollChrome ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF
        };
        core.chrome().showActionSheet("浏览与搜索", "连接、启动和地址栏", items, icons, kinds, null,
                settingsBack(), new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.toggleHttpsOnly();
                else if (which == 1) core.toggleCleanTrackingParameters();
                else if (which == 2) {
                    core.toggleAcceptThirdPartyCookies();
                    toast(core.acceptThirdPartyCookies ? "第三方 Cookie 已全局允许" :
                            "第三方 Cookie 已默认阻止，可按网站放行");
                } else if (which == 3) core.showHomeOpenBehaviorChoice(false);
                else if (which == 4) core.menuSheet().showSearchSettings();
                else {
                    core.toggleImmersiveScrollChrome();
                    toast(core.immersiveScrollChrome ? "沉浸式滚动栏已开启" : "沉浸式滚动栏已关闭");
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
        int[] kinds = new int[] { core.adBlockEnabled ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF,
                SHEET_ROW_ACTION, SHEET_ROW_NAVIGATE, SHEET_ROW_NAVIGATE };
        core.chrome().showActionSheet("脚本与广告拦截", "规则与脚本均在本机处理", items, icons,
                kinds, null, settingsBack(), new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) {
                    core.toggleAdBlock();
                    toast(core.adBlockEnabled ? "广告拦截已开启" : "广告拦截已关闭");
                } else if (which == 1) {
                    if (!core.isNetworkPage(core.currentPageUrl)) {
                        toast("请先打开普通网页再标记广告");
                        showExtensionSettings();
                    } else core.adPicker().startAdPicker();
                } else if (which == 2) core.protection().showFilterCenter(new Runnable() {
                    @Override public void run() { showExtensionSettings(); }
                });
                else core.showScriptCenter(new Runnable() {
                    @Override public void run() { showExtensionSettings(); }
                });
            }
        });
    }

    void showPrivacyDataSettings() {
        String hostName = core.currentHost();
        String[] items = new String[] {
                "当前网站权限\n" + (hostName.length() == 0 ? "请先打开网页" : hostName),
                "打开外部应用\n当前：" + ExternalAppPolicy.label(core.externalAppMode()),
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
                core.clearDataOnExit ? SHEET_ROW_TOGGLE_ON : SHEET_ROW_TOGGLE_OFF };
        core.chrome().showActionSheet("隐私与数据", "本地优先", items, icons,
                kinds, null, settingsBack(), new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.siteSettings().showSiteSettings();
                else if (which == 1) core.permissions().showExternalAppModeChoice();
                else if (which == 2) core.credentials().showPasswordMenu(new Runnable() {
                    @Override public void run() { showPrivacyDataSettings(); }
                });
                else if (which == 3) core.librarySheet().showBrowserLibrary();
                else if (which == 4) core.settingsPanels().showStoragePanel(settingsBack());
                else if (which == 5) openPrivateWindow();
                else {
                    core.toggleClearDataOnExit();
                    toast(core.clearDataOnExit ? "退出时将清理浏览数据" : "退出时不自动清理浏览数据");
                }
            }
        });
    }

    void showSearchSettings() {
        int customCount = core.searchEngines.customEngines().size();
        String[] items = new String[] {
                "默认搜索引擎\n当前：" + core.search().searchEngineLabel(),
                "管理自定义搜索引擎\n已保存 " + customCount + " 个"
        };
        int[] icons = new int[] { BrowserIconView.SEARCH, BrowserIconView.SETTINGS };
        final Runnable returnHere = new Runnable() {
            @Override public void run() { showSearchSettings(); }
        };
        core.chrome().showActionSheet("搜索设置", "地址栏与主页共用", items, icons,
                null, null, settingsBack(), new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.search().showSearchEngineDialog(returnHere);
                else core.search().showCustomSearchList(returnHere);
            }
        });
    }
}
