// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.WebStorage;
import java.util.ArrayList;
import java.util.List;

/** Owns bookmark folders, backup intents and per-site settings panels. */
final class SiteSettingsController {
    private final BrowserCore core;

    SiteSettingsController(BrowserCore core) {
        this.core = core;
    }

    void showBookmarkFolder(String requestedId) {
        if (core.dataStore == null || core.bookmarkFolders == null) return;
        final BookmarkFolderStore.Folder current = core.bookmarkFolders.folder(requestedId);
        final String folderId = current == null ? BookmarkFolderStore.ROOT : current.id;
        final List<BookmarkFolderStore.Folder> childFolders = core.bookmarkFolders.foldersIn(folderId);
        final ArrayList<BrowserDataStore.Bookmark> childBookmarks = new ArrayList<BrowserDataStore.Bookmark>();
        for (BrowserDataStore.Bookmark item : core.dataStore.bookmarks())
            if (folderId.equals(core.bookmarkFolders.parentForUrl(item.url))) childBookmarks.add(item);

        ArrayList<String> labels = new ArrayList<String>();
        ArrayList<Integer> iconList = new ArrayList<Integer>();
        ArrayList<Integer> kindList = new ArrayList<Integer>();
        labels.add("新建收藏网站\n无需先打开网页"); iconList.add(BrowserIconView.PLUS); kindList.add(BrowserCore.SHEET_ROW_ACTION);
        labels.add("新建子文件夹"); iconList.add(BrowserIconView.STORAGE); kindList.add(BrowserCore.SHEET_ROW_ACTION);
        if (current != null) {
            labels.add("当前文件夹设置\n重命名与主页显示"); iconList.add(BrowserIconView.SETTINGS); kindList.add(BrowserCore.SHEET_ROW_ACTION);
            labels.add("删除当前文件夹\n子文件夹一并删除，网站移回全部收藏"); iconList.add(BrowserIconView.CLOSE); kindList.add(BrowserCore.SHEET_ROW_ACTION);
        }
        final int actionCount = labels.size();
        for (BookmarkFolderStore.Folder folder : childFolders) {
            labels.add(folder.name + "\n文件夹" + (folder.showOnHome ? " · 已显示在主页" : ""));
            iconList.add(BrowserIconView.STORAGE); kindList.add(BrowserCore.SHEET_ROW_NAVIGATE);
        }
        for (BrowserDataStore.Bookmark item : childBookmarks) {
            labels.add(item.title + "\n" + core.hostOf(item.url));
            iconList.add(BrowserIconView.BOOKMARK); kindList.add(BrowserCore.SHEET_ROW_NAVIGATE);
        }
        String[] items = labels.toArray(new String[labels.size()]);
        int[] icons = new int[iconList.size()];
        int[] kinds = new int[kindList.size()];
        String[] sections = new String[items.length];
        for (int i = 0; i < icons.length; i++) { icons[i] = iconList.get(i).intValue(); kinds[i] = kindList.get(i).intValue(); }
        if (items.length > 0) sections[0] = "操作";
        if (!childFolders.isEmpty()) sections[actionCount] = "文件夹";
        if (!childBookmarks.isEmpty()) sections[actionCount + childFolders.size()] = "网站";
        Runnable back = current == null ? core.bookmarkFolderRootBackAction : new Runnable() {
            @Override public void run() { showBookmarkFolder(current.parentId); }
        };
        core.chrome().showActionSheet(current == null ? "收藏与文件夹" : current.name,
                core.bookmarkFolders.path(folderId), items, icons, kinds, sections, back, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.librarySheet().showBookmarkEditor(null, "", "", folderId);
                else if (which == 1) core.librarySheet().showBookmarkFolderEditor(null, folderId);
                else if (current != null && which == 2) core.librarySheet().showBookmarkFolderEditor(current, current.parentId);
                else if (current != null && which == 3) core.librarySheet().confirmDeleteBookmarkFolder(current, false);
                else {
                    int index = which - actionCount;
                    if (index < childFolders.size()) showBookmarkFolder(childFolders.get(index).id);
                    else core.librarySheet().showBookmarkActions(childBookmarks.get(index - childFolders.size()), folderId);
                }
            }
        });
    }

    void refreshHomeAfterLibraryChange() {
        core.cachedHomeKey = "";
        core.renderedHomeKeys.clear();
        if (core.isHomeUrl(core.currentPageUrl)) core.startup().showHome();
    }

    void beginBackupExport() {
        createBackupDocument("Median-bookmarks.json", BrowserCore.BACKUP_EXPORT_REQUEST);
    }

    void beginFullBackupExport() {
        core.persistSession();
        createBackupDocument("Median-encrypted-backup.json", BrowserCore.FULL_BACKUP_EXPORT_REQUEST);
    }

    void beginBackupImport() {
        openBackupDocument("*/*", new String[] {
                "application/json", "text/html", "application/xhtml+xml",
                "application/x-netscape-bookmark", "text/plain"
        }, BrowserCore.BACKUP_IMPORT_REQUEST);
    }

    void beginFullBackupImport() {
        if (core.filterUpdateInProgress || core.scriptDownloadInProgress) { core.toast("请等待过滤器或脚本任务完成后再恢复"); return; }
        openBackupDocument("application/json", null, BrowserCore.FULL_BACKUP_IMPORT_REQUEST);
    }

    private void createBackupDocument(String title, int request) {
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, title);
            core.startActivityForResult(intent, request);
        } catch (Exception e) { core.toast("没有可用的文件保存器"); }
    }

    private void openBackupDocument(String type, String[] mimes, int request) {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType(type);
            if (mimes != null) intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes);
            core.startActivityForResult(intent, request);
        } catch (Exception e) { core.toast("没有可用的文件选择器"); }
    }

    void showSiteSettings() {
        final String host = core.currentHost();
        if (host.length() == 0) { core.toast("当前页面没有网站设置"); return; }
        final SiteSettingsStore.SiteSettings settings = core.siteSettingsStore.forHost(host);
        String[] items = new String[] {
                "兼容模式\n放宽兼容限制并暂停本站过滤",
                "内容与隐私\nJavaScript、图片、Cookie、弹窗与跟踪清理",
                "网站权限\n位置、摄像头与麦克风",
                "显示方式\n桌面模式、深色模式与文字缩放",
                "重置此网站设置",
                "清除此网站 Cookie 与存储"
        };
        int[] icons = new int[] { BrowserIconView.SPEED, BrowserIconView.SHIELD,
                BrowserIconView.KEY, BrowserIconView.APPEARANCE, BrowserIconView.RELOAD, BrowserIconView.CLOSE };
        int[] kinds = new int[] {
                settings.compatibilityMode() ? BrowserCore.SHEET_ROW_TOGGLE_ON : BrowserCore.SHEET_ROW_TOGGLE_OFF,
                BrowserCore.SHEET_ROW_NAVIGATE, BrowserCore.SHEET_ROW_NAVIGATE, BrowserCore.SHEET_ROW_NAVIGATE,
                BrowserCore.SHEET_ROW_ACTION, BrowserCore.SHEET_ROW_ACTION
        };
        core.chrome().showActionSheet("网站设置", host + " · 仅影响当前网站", items, icons,
                kinds, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (!siteStillCurrent(host)) return;
                if (which == 0) {
                    toggleCompatibilityMode(host, settings);
                    core.postAfterUiTransition(new Runnable() {
                        @Override public void run() { showSiteSettings(); }
                    });
                }
                else if (which == 1) showSiteContentSettings(host);
                else if (which == 2) showSitePermissionSettings(host);
                else if (which == 3) showSiteDisplaySettings(host);
                else if (which == 4) {
                    core.siteSettingsStore.clear(host);
                    applySiteSettingsToLive(host);
                    core.toast("已重置此网站设置");
                } else confirmClearCurrentSiteData();
            }
        });
    }

    boolean siteStillCurrent(final String host) {
        if (host.equalsIgnoreCase(core.currentHost())) return true;
        core.chrome().dismissOverlayForNavigation();
        core.toast("页面已经变化，请重新打开网站设置");
        return false;
    }

    Runnable backToSiteSettings() {
        return new Runnable() {
            @Override public void run() { showSiteSettings(); }
        };
    }

    void showSiteContentSettings(final String host) {
        final SiteSettingsStore.SiteSettings settings = core.siteSettingsStore.forHost(host);
        String[] items = new String[] {
                "JavaScript：" + core.triStateLabel(settings.get(SiteSettingsStore.JAVASCRIPT), "跟随全局"),
                "图片加载：" + core.triStateLabel(settings.get(SiteSettingsStore.IMAGES), "跟随全局"),
                "第三方 Cookie：" + core.triStateLabel(settings.get(SiteSettingsStore.THIRD_PARTY_COOKIES), "跟随全局"),
                "弹窗：" + core.triStateLabel(settings.get(SiteSettingsStore.POPUPS), "仅允许用户触发"),
                "媒体自动播放：" + core.triStateLabel(settings.get(SiteSettingsStore.AUTOPLAY), "需要用户操作"),
                "跟踪参数清理：" + core.triStateLabel(settings.get(SiteSettingsStore.TRACKING_PROTECTION),
                        core.cleanTrackingParameters ? "跟随全局开启" : "跟随全局关闭")
        };
        showTriStateSettings(host, "内容与隐私", host + " · 轻触依次切换：跟随、允许、阻止", settings, items,
                new int[] { BrowserIconView.SCRIPT, BrowserIconView.INFO, BrowserIconView.COOKIE,
                        BrowserIconView.SHIELD, BrowserIconView.SPEED, BrowserIconView.CLEAN },
                new int[] { SiteSettingsStore.JAVASCRIPT, SiteSettingsStore.IMAGES,
                        SiteSettingsStore.THIRD_PARTY_COOKIES, SiteSettingsStore.POPUPS,
                        SiteSettingsStore.AUTOPLAY, SiteSettingsStore.TRACKING_PROTECTION },
                new Runnable() {
                    @Override public void run() { showSiteContentSettings(host); }
                });
    }

    void showSitePermissionSettings(final String host) {
        final SiteSettingsStore.SiteSettings settings = core.siteSettingsStore.forHost(host);
        String[] items = new String[] {
                "位置：" + core.triStateLabel(settings.get(SiteSettingsStore.LOCATION), "每次询问"),
                "摄像头：" + core.triStateLabel(settings.get(SiteSettingsStore.CAMERA), "每次询问"),
                "麦克风：" + core.triStateLabel(settings.get(SiteSettingsStore.MICROPHONE), "每次询问")
        };
        showTriStateSettings(host, "网站权限", host + " · 跟随表示每次询问", settings, items,
                new int[] { BrowserIconView.SHIELD, BrowserIconView.SHIELD, BrowserIconView.SHIELD },
                new int[] { SiteSettingsStore.LOCATION, SiteSettingsStore.CAMERA, SiteSettingsStore.MICROPHONE },
                new Runnable() {
                    @Override public void run() { showSitePermissionSettings(host); }
                });
    }

    /** Shared renderer for the per-site tri-state lists (content & privacy, permissions). */
    private void showTriStateSettings(final String host, String title, String subtitle,
            final SiteSettingsStore.SiteSettings settings, String[] items, int[] icons,
            final int[] keys, final Runnable reopen) {
        core.chrome().showActionSheet(title, subtitle, items, icons, actionKinds(items.length), null,
                backToSiteSettings(), new BrowserCore.SheetHandler() {
                    @Override public void onItem(int which) {
                        if (!siteStillCurrent(host)) return;
                        settings.set(keys[which], core.nextTriState(settings.get(keys[which])));
                        saveSiteSettingsAndReturn(host, settings, reopen);
                    }
                });
    }

    void showSiteDisplaySettings(final String host) {
        final SiteSettingsStore.SiteSettings settings = core.siteSettingsStore.forHost(host);
        String[] items = new String[] {
                "桌面模式：" + core.triStateLabel(settings.get(SiteSettingsStore.DESKTOP), "跟随全局"),
                "深色模式：" + core.triStateLabel(settings.get(SiteSettingsStore.DARK), "跟随全局"),
                "文字缩放：" + settings.textZoom() + "%"
        };
        int[] icons = new int[] { BrowserIconView.DESKTOP, BrowserIconView.APPEARANCE, BrowserIconView.SEARCH };
        core.chrome().showActionSheet("显示方式", host, items, icons, actionKinds(items.length), null,
                backToSiteSettings(), new BrowserCore.SheetHandler() {
                    @Override public void onItem(int which) {
                        if (!siteStillCurrent(host)) return;
                        if (which < 2) {
                            int key = which == 0 ? SiteSettingsStore.DESKTOP : SiteSettingsStore.DARK;
                            settings.set(key, core.nextTriState(settings.get(key)));
                        }
                        else {
                            showTextZoomDialog(host, settings, new Runnable() {
                                @Override public void run() { showSiteDisplaySettings(host); }
                            });
                            return;
                        }
                        if (which == 1) {
                            core.siteSettingsStore.save(host, settings);
                            core.appliedSiteSettings.remove(core.webView);
                            core.webViewSetup().applySiteSettings(core.webView, host);
                            core.postAfterUiTransition(new Runnable() {
                                @Override public void run() { showSiteDisplaySettings(host); }
                            });
                            return;
                        }
                        saveSiteSettingsAndReturn(host, settings, new Runnable() {
                            @Override public void run() { showSiteDisplaySettings(host); }
                        });
                    }
                });
    }

    static int[] actionKinds(int count) {
        int[] result = new int[Math.max(0, count)];
        java.util.Arrays.fill(result, BrowserCore.SHEET_ROW_ACTION);
        return result;
    }

    void saveSiteSettingsAndReturn(String host, SiteSettingsStore.SiteSettings settings,
                                           Runnable returnAction) {
        if (!host.equalsIgnoreCase(core.currentHost())) {
            core.toast("页面已经变化，请重新打开网站设置");
            return;
        }
        persistSiteSettings(host, settings);
        core.postAfterUiTransition(returnAction);
    }

    /** Save a site override, invalidate the cached filter state and re-apply it to the live page. */
    private void persistSiteSettings(String host, SiteSettingsStore.SiteSettings settings) {
        core.siteSettingsStore.save(host, settings);
        applySiteSettingsToLive(host);
    }

    /** Invalidate the cached filter state and re-apply the current host's settings to the live page. */
    private void applySiteSettingsToLive(String host) {
        core.adBlockActiveByView.clear();
        core.webViewSetup().applySiteSettings(core.webView, host);
        core.nav().reloadWebView(core.webView);
    }

    void toggleCompatibilityMode(String host, SiteSettingsStore.SiteSettings settings) {
        if (host == null || host.length() == 0 || settings == null) return;
        if (settings.compatibilityMode()) {
            settings.compatibilityMode(false);
            persistSiteSettings(host, settings);
            core.toast("兼容模式已关闭");
            return;
        }
        enableCompatibilityForHost(host, true);
    }

    void enableCompatibilityForHost(String host, boolean reload) {
        if (host == null || host.length() == 0 || core.siteSettingsStore == null) return;
        SiteSettingsStore.SiteSettings settings = core.siteSettingsStore.forHost(host);
        settings.compatibilityMode(true);
        core.siteSettingsStore.save(host, settings);
        core.adBlockActiveByView.clear();
        if (core.webView != null) core.webViewSetup().applySiteSettings(core.webView, host);
        if (reload && core.webView != null) core.nav().reloadWebView(core.webView);
        core.toast("已为此网站启用兼容模式");
    }

    void maybeOfferCompatibilityMode(final String failedUrl, String reason) {
        if (core.isFinishing() || !core.activityResumed || core.compatibilityDialogShowing ||
                failedUrl == null || failedUrl.length() == 0 || !core.isNetworkPage(failedUrl)) return;
        final String host = core.hostOf(failedUrl);
        if (host.length() == 0 || core.siteSettingsStore == null) return;
        SiteSettingsStore.SiteSettings existing = core.siteSettingsStore.forHost(host);
        if (existing.compatibilityMode()) return;
        long now = SystemClock.uptimeMillis();
        if (host.equals(core.lastCompatibilityOfferHost) && now - core.lastCompatibilityOfferAt < 15000L) return;
        core.lastCompatibilityOfferHost = host;
        core.lastCompatibilityOfferAt = now;
        AlertDialog.Builder builder = new AlertDialog.Builder(core)
                .setTitle("启用兼容模式重试？")
                .setMessage(reason + "：" + host + "\n\n将仅对这个网站放宽第三方 Cookie、用户触发弹窗和混合内容，并暂停本站广告/跟踪过滤。")
                .setPositiveButton("兼容重试", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        enableCompatibilityForHost(host, false);
                        if (core.webView != null) core.nav().loadNetworkUrl(core.webView, failedUrl);
                    }
                })
                .setNegativeButton("取消", null);
        if (failedUrl.regionMatches(true, 0, "https://", 0, 8)) {
            builder.setNeutralButton("HTTP 重试（不安全）", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface dialog, int which) {
                    enableCompatibilityForHost(host, false);
                    if (core.webView != null) core.nav().loadNetworkUrl(core.webView, "http://" + failedUrl.substring(8));
                }
            });
        }
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface dialog) { core.compatibilityDialogShowing = false; }
        });
        core.compatibilityDialogShowing = true;
        dialog.show();
    }

    void showTextZoomDialog(final String host, final SiteSettingsStore.SiteSettings settings,
                                    final Runnable returnAction) {
        DialogReturn back = new DialogReturn(core, returnAction);
        final int[] values = new int[] { 80, 90, 100, 110, 125, 150, 175, 200 };
        String[] labels = new String[values.length];
        int checked = 2;
        for (int i = 0; i < values.length; i++) { labels[i] = values[i] + "%"; if (values[i] == settings.textZoom()) checked = i; }
        new AlertDialog.Builder(core).setTitle("文字缩放").setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) {
                if (!host.equalsIgnoreCase(core.currentHost())) {
                    dialog.dismiss();
                    core.toast("页面已经变化，请重新打开网站设置");
                    return;
                }
                settings.textZoom(values[which]);
                core.siteSettingsStore.save(host, settings);
                core.webViewSetup().applySiteSettings(core.webView, host);
                core.nav().reloadWebView(core.webView);
                dialog.dismiss();
                core.continueSettingsPanel(returnAction);
            }
        }).setNegativeButton("取消", back).setOnCancelListener(back).show();
    }

    void confirmClearCurrentSiteData() {
        final String url = core.currentPageUrl;
        final String host = core.currentHost();
        if (url == null || host.length() == 0) return;
        DialogReturn back = new DialogReturn(core, new Runnable() {
            @Override public void run() { showSiteSettings(); }
        });
        new AlertDialog.Builder(core).setTitle("清除此网站数据？").setMessage("将尝试删除 " + host + " 的 Cookie 和本地存储，网站可能会退出登录。")
                .setPositiveButton("清除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        CookieManager cookies = CookieManager.getInstance();
                        String raw = cookies.getCookie(url);
                        if (raw != null) {
                            String[] pairs = raw.split(";");
                            for (String pair : pairs) {
                                int equals = pair.indexOf('=');
                                String name = (equals < 0 ? pair : pair.substring(0, equals)).trim();
                                if (name.length() > 0) {
                                    String expired = name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/";
                                    cookies.setCookie(url, expired);
                                    cookies.setCookie(url, expired + "; Secure");
                                    String domain = host;
                                    while (domain.indexOf('.') > 0) {
                                        cookies.setCookie(url, expired + "; Domain=" + domain);
                                        cookies.setCookie(url, expired + "; Domain=." + domain);
                                        cookies.setCookie(url, expired + "; Secure; Domain=." + domain);
                                        domain = domain.substring(domain.indexOf('.') + 1);
                                    }
                                }
                            }
                            cookies.flush();
                        }
                        Uri uri = null;
                        try { uri = Uri.parse(url); } catch (RuntimeException ignored) {}
                        if (uri != null) {
                            String origin = uri.getScheme() + "://" + uri.getAuthority();
                            android.webkit.WebStorage.getInstance().deleteOrigin(origin);
                            android.webkit.GeolocationPermissions.getInstance().clear(origin);
                        }
                        if (core.webView != null && host.equalsIgnoreCase(core.currentHost())) core.nav().reloadWebView(core.webView);
                        core.toast("此网站数据已清除");
                    }
                }).setNegativeButton("取消", back).setOnCancelListener(back).show();
    }

}
