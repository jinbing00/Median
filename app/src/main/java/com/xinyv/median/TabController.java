// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.os.Parcel;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.webkit.WebView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 标签页状态机：标签列表与选中项、切换/关闭/恢复、热渲染器预算、跨进程恢复的标签元数据。
 *
 * <p>这里是标签列表唯一的持有者。{@code BrowserCore} 只在真正需要读写标签时通过
 * {@code tabs()} 取用，避免出现第二份状态。
 *
 * <p>允许访问的 {@code core} 成员（新增访问就要先改这份清单）：
 * 视图与容器 {@code webView/webContainer/addressBar}、页面状态
 * {@code currentPageUrl/currentPageHost/pageHosts/renderedHomeKeys/appliedSiteSettings/
 * preparedInjection/pageCommitted/pageFinished/injectedStartSequence/injectedEndSequence}、
 * 渲染器预算 {@code deviceProfile/performanceMode/acquireWebView/applyPerformanceMode/
 * destroyWebView/resetWebViewTransform/createConfiguredWebView/makeRoomForRenderer}、
 * WebView 状态 {@code captureWebViewState/restoreWebViewState}、
 * 导航与页面装载 {@code showHome/showQrScannerPage/loadNetworkUrl/prepareNetworkDestination/
 * watchInitialNetworkNavigation/prepareOfflineDestination/applyPageAccessPolicy/
 * advanceNavigationSequence/openConfiguredHome/isHomeUrl/isQrScannerUrl/isOfflineUrl/
 * isNetworkPage/hostOf}、
 * 会话 {@code persistSession/dataStore/restoreTabs}、
 * 脚本标签值 {@code scriptTabValues}、
 * UI {@code toast/showActionSheet/sheetContent/centerDialogTitle/safeTitle/updateAddressBar/
 * requestChromeUpdate/hideKeyboard/resumeQrScannerIfNeeded/dismissOverlay/renderedTabCount}。
 */
final class TabController {
    private static final int HOT_WINDOW_BEFORE = 3;
    private static final int HOT_WINDOW_AFTER = 2;
    private static final long HOT_WINDOW_IDLE_MS = 300_000L;

    private final BrowserCore core;
    /** 打开中的标签，顺序即标签栏顺序。 */
    final ArrayList<BrowserCore.BrowserTab> list = new ArrayList<BrowserCore.BrowserTab>();
    /** 最近关闭的标签，索引 0 最新。 */
    private final ArrayList<BrowserCore.BrowserTab> closedTabs = new ArrayList<BrowserCore.BrowserTab>();
    int activeIndex = 0;
    private boolean hotTrimPending;

    TabController(BrowserCore core) { this.core = core; }

    protected void openUrlInNewTab(String url, boolean foreground) {
        if (!core.isNetworkPage(url)) return;
        if (list.size() >= BrowserCore.MAX_TABS) { core.toast("最多允许 " + BrowserCore.MAX_TABS + " 个标签页"); return; }
        BrowserCore.BrowserTab tab = new BrowserCore.BrowserTab();
        tab.url = url;
        String host = core.hostOf(url);
        tab.title = host.length() == 0 ? "新标签页" : host;
        list.add(tab);
        if (foreground) activateTab(list.size() - 1);
        else {
            core.renderedTabCount = null;
            core.persistSession();
            core.requestChromeUpdate();
            core.toast("已在后台标签页打开");
        }
    }

    protected void closeTabAt(int index) {
        if (index < 0 || index >= list.size()) return;
        if (list.size() <= 1) {
            core.chrome().dismissOverlay();
            resetOnlyTabToHome(true);
            return;
        }
        if (index == activeIndex) {
            core.chrome().dismissOverlay();
            closeCurrentTab();
            return;
        }
        BrowserCore.BrowserTab removed = list.remove(index);
        rememberClosedTab(removed);
        destroyTabView(removed, false);
        if (index < activeIndex) activeIndex--;
        core.renderedTabCount = null;
        core.persistSession();
        core.sheetContent().showTabs();
    }

    protected void newTab() {
        if (!core.requireStartupReady()) return;
        if (list.size() >= BrowserCore.MAX_TABS) { core.toast("最多允许 " + BrowserCore.MAX_TABS + " 个标签页"); return; }
        BrowserCore.BrowserTab tab = new BrowserCore.BrowserTab();
        tab.url = core.nav().configuredHomeUrl();
        list.add(tab);
        activateTab(list.size() - 1);
        if (core.webView != null) core.webView.clearHistory();
    }

    protected void switchTab(int index) {
        if (index < 0 || index >= list.size() || index == activeIndex) return;
        activateTab(index);
    }

    protected void activateTab(int index) {
        if (index < 0 || index >= list.size()) return;
        BrowserCore.BrowserTab previous = activeIndex >= 0 && activeIndex < list.size() ? list.get(activeIndex) : null;
        BrowserCore.BrowserTab targetTab = list.get(index);
        WebView previousView = core.webView;
        boolean singleRendererSwap = targetTab.liveView == null && previous != null && previousView != null &&
                core.deviceProfile != null && core.deviceProfile.hotWebViewLimit(core.performanceMode) <= 1;
        if (previous != null && previousView != null) {
            core.chrome().updateTabForView(previousView, previousView.getUrl(), previousView.getTitle());
            previous.lastActiveAt = SystemClock.uptimeMillis();
            previousView.onPause();
            if (previousView.getParent() == core.webContainer) core.webContainer.removeView(previousView);
        }

        activeIndex = index;
        // In the one-renderer policy, capture and destroy the old surface before allocating the
        // target. The former create-first/trim-next-frame order briefly doubled Chromium memory
        // and produced exactly the tab-switch peaks users could feel as jank.
        if (singleRendererSwap) {
            previous.state = core.captureWebViewState(previousView);
            previous.liveView = null;
            core.webView = null;
            core.webViewSetup().destroyWebView(previousView);
            trimColdTabStates();
        }
        boolean created = targetTab.liveView == null;
        if (created) {
            makeRoomForRenderer();
            core.chrome().bindWebViewToTab(targetTab, core.chrome().acquireWebView());
        }
        core.webView = targetTab.liveView;
        if (!singleRendererSwap && previousView != null && previousView != core.webView) core.webViewSetup().applyPerformanceMode(previousView);
        core.webViewSetup().applyPerformanceMode(core.webView);
        targetTab.lastActiveAt = SystemClock.uptimeMillis();
        if (core.webView.getParent() instanceof ViewGroup) ((ViewGroup) core.webView.getParent()).removeView(core.webView);
        core.webContainer.addView(core.webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        core.webView.onResume();
        core.chrome().resetWebViewTransform(core.webView);
        core.webView.requestFocus(View.FOCUS_DOWN);

        core.startup().advanceNavigationSequence();
        core.preparedInjection = null;
        core.pageCommitted = true;
        core.pageFinished = core.webView.getProgress() >= 100;
        core.injectedStartSequence = -1;
        core.injectedEndSequence = -1;

        if (created) {
            boolean restored = core.restoreWebViewState(core.webView, targetTab.state);
            targetTab.state = null;
            if (!restored) {
                if (core.isHomeUrl(targetTab.url)) core.startup().showHome();
                else if (core.isQrScannerUrl(targetTab.url)) core.qr().showQrScannerPage();
                else core.nav().loadNetworkUrl(core.webView, targetTab.url);
            } else {
                core.currentPageUrl = core.webView.getUrl() == null ? targetTab.url : core.webView.getUrl();
                core.currentPageHost = core.hostOf(core.currentPageUrl);
                if (core.isHomeUrl(core.currentPageUrl)) {
                    core.renderedHomeKeys.remove(core.webView);
                    core.startup().showHome();
                } else if (core.isQrScannerUrl(core.currentPageUrl)) {
                    core.qr().showQrScannerPage();
                } else if (core.isNetworkPage(core.currentPageUrl)) {
                    core.nav().prepareNetworkDestination(core.webView, core.currentPageUrl, core.currentPageHost);
                    core.nav().watchInitialNetworkNavigation(core.webView, core.currentPageUrl);
                } else if (core.navigationCoordinator().isOfflineUrl(core.currentPageUrl)) {
                    core.nav().prepareOfflineDestination(core.webView, core.currentPageUrl);
                } else {
                    core.nav().applyPageAccessPolicy(core.webView, core.currentPageUrl);
                    core.appliedSiteSettings.remove(core.webView);
                }
            }
        } else {
            core.currentPageUrl = core.webView.getUrl() == null ? targetTab.url : core.webView.getUrl();
            core.currentPageHost = core.hostOf(core.currentPageUrl);
        }

        // A tab kept alive in the background may still show the palette from before a
        // theme switch. Re-apply the runtime home palette when it becomes visible again.
        core.startup().applyHomeNightMode(core.webView);
        core.pageHosts.put(core.webView, core.currentPageHost == null ? "" : core.currentPageHost);
        if (core.addressBar != null && core.addressBar.hasFocus()) {
            core.addressBar.clearFocus();
            core.inputCoordinator().hideKeyboard();
        }
        core.updateAddressBar(true);
        core.qr().resumeQrScannerIfNeeded();
        scheduleHotWebViewTrim();
        core.requestChromeUpdate();
        core.persistSession();
    }

    protected void closeCurrentTab() {
        if (list.size() <= 1) {
            resetOnlyTabToHome(true);
            return;
        }
        int closingIndex = activeIndex;
        BrowserCore.BrowserTab closing = list.get(closingIndex);
        rememberClosedTab(closing);
        if (core.webView != null && core.webView.getParent() == core.webContainer) core.webContainer.removeView(core.webView);
        destroyTabView(closing, false);
        list.remove(closingIndex);
        int target = Math.min(closingIndex, list.size() - 1);
        activeIndex = -1;
        core.webView = null;
        activateTab(target);
    }

    private void resetOnlyTabToHome(boolean remember) {
        if (list.size() == 0) list.add(new BrowserCore.BrowserTab());
        BrowserCore.BrowserTab tab = list.get(0);
        if (remember) rememberClosedTab(tab);
        tab.title = "新标签页";
        final String target = core.nav().configuredHomeUrl();
        tab.url = target;
        tab.state = null;
        tab.pinned = false;
        if (core.webView != null) {
            try { core.webView.stopLoading(); core.webView.clearHistory(); } catch (RuntimeException ignored) {}
        }
        activeIndex = 0;
        core.nav().openConfiguredHome();
        core.uiHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (core.webView != null && (core.isHomeUrl(target) ? core.isHomeUrl(core.webView.getUrl()) : target.equals(core.webView.getUrl())))
                    core.webView.clearHistory();
            }
        }, 250L);
        core.persistSession();
    }

    protected void rememberClosedTab(BrowserCore.BrowserTab tab) {
        if (tab == null || tab.url == null || core.isInternalBrowserUrl(tab.url)) return;
        BrowserCore.BrowserTab copy = new BrowserCore.BrowserTab();
        copy.title = tab.title;
        copy.url = tab.url;
        copy.pinned = tab.pinned;
        closedTabs.add(0, copy);
        while (closedTabs.size() > 12) closedTabs.remove(closedTabs.size() - 1);
    }

    protected void showTabTools() {
        String[] items = new String[] {
                "搜索标签页",
                "重新打开最近关闭的标签" + (closedTabs.size() == 0 ? " · 无记录" : " · " + closedTabs.size()),
                "复制当前标签",
                "关闭其他未固定标签",
                "冻结未固定的后台标签",
                "关闭全部并返回主页"
        };
        int[] icons = new int[] { BrowserIconView.SEARCH, BrowserIconView.RELOAD, BrowserIconView.PLUS,
                BrowserIconView.CLOSE, BrowserIconView.SPEED, BrowserIconView.HOME };
        core.chrome().showActionSheet("标签页工具", list.size() + " 个标签", items, icons, null, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) showTabSearch();
                else if (which == 1) reopenClosedTab();
                else if (which == 2) duplicateCurrentTab();
                else if (which == 3) closeOtherTabs();
                else if (which == 4) {
                    int frozen = 0;
                    for (int i = 0; i < list.size(); i++) {
                        BrowserCore.BrowserTab tab = list.get(i);
                        if (i != activeIndex && !tab.pinned && tab.liveView != null) {
                            freezeTab(tab);
                            frozen++;
                        }
                    }
                    if (frozen == 0) {
                        core.toast("没有可冻结的未固定后台标签");
                        showTabTools();
                    } else core.toast("已冻结 " + frozen + " 个后台标签");
                } else closeAllTabs();
            }
        });
    }

    private void reopenClosedTab() {
        if (closedTabs.size() == 0) { core.toast("没有最近关闭的标签"); showTabTools(); return; }
        if (list.size() >= BrowserCore.MAX_TABS) { core.toast("标签页已达到上限"); showTabTools(); return; }
        BrowserCore.BrowserTab closed = closedTabs.remove(0);
        BrowserCore.BrowserTab tab = new BrowserCore.BrowserTab();
        tab.title = closed.title;
        tab.url = closed.url;
        tab.pinned = closed.pinned;
        list.add(tab);
        activateTab(list.size() - 1);
    }

    private void duplicateCurrentTab() {
        if (activeIndex < 0 || activeIndex >= list.size()) return;
        if (list.size() >= BrowserCore.MAX_TABS) { core.toast("标签页已达到上限"); showTabTools(); return; }
        saveCurrentTab();
        BrowserCore.BrowserTab current = list.get(activeIndex);
        BrowserCore.BrowserTab duplicate = new BrowserCore.BrowserTab();
        duplicate.title = current.title;
        duplicate.url = current.url;
        list.add(duplicate);
        activateTab(list.size() - 1);
    }

    private void closeOtherTabs() {
        if (list.size() <= 1) { core.toast("没有其他标签"); showTabTools(); return; }
        BrowserCore.BrowserTab current = list.get(activeIndex);
        int closed = 0;
        for (int i = list.size() - 1; i >= 0; i--) {
            BrowserCore.BrowserTab tab = list.get(i);
            if (tab == current || tab.pinned) continue;
            rememberClosedTab(tab);
            destroyTabView(tab, false);
            list.remove(i);
            closed++;
        }
        activeIndex = list.indexOf(current);
        core.renderedTabCount = null;
        core.persistSession();
        core.requestChromeUpdate();
        if (closed == 0) {
            core.toast("其他标签均已固定");
            showTabTools();
        } else core.toast("已关闭 " + closed + " 个标签");
    }

    private void closeAllTabs() {
        BrowserCore.BrowserTab active = activeIndex >= 0 && activeIndex < list.size() ? list.get(activeIndex) : null;
        for (BrowserCore.BrowserTab tab : new ArrayList<BrowserCore.BrowserTab>(list)) {
            rememberClosedTab(tab);
            if (tab != active) destroyTabView(tab, false);
        }
        list.clear();
        if (active == null) active = new BrowserCore.BrowserTab();
        else core.scriptTabValues.removeTab(active.scriptTabId);
        list.add(active);
        activeIndex = 0;
        resetOnlyTabToHome(false);
    }

    private void showTabSearch() {
        final EditText input = new EditText(core);
        input.setSingleLine(true);
        input.setHint("标题或网址");
        final AlertDialog dialog = new AlertDialog.Builder(core).setTitle("搜索标签页").setView(input)
                .setPositiveButton("搜索", null)
                .setNegativeButton("取消", null).create();
        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface ignored) { showTabTools(); }
        });
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                core.centerDialogTitle(dialog, "搜索标签页");
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) { dialog.dismiss(); showTabTools(); }
                });
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        String query = input.getText().toString().trim().toLowerCase(Locale.US);
                        final ArrayList<Integer> matches = new ArrayList<Integer>();
                        for (int i = 0; i < list.size(); i++) {
                            BrowserCore.BrowserTab tab = list.get(i);
                            if (query.length() == 0 || tab.title.toLowerCase(Locale.US).contains(query) || tab.url.toLowerCase(Locale.US).contains(query)) matches.add(Integer.valueOf(i));
                        }
                        if (matches.size() == 0) { input.setError("没有匹配的标签"); return; }
                        String[] labels = new String[matches.size()];
                        for (int i = 0; i < labels.length; i++) {
                            BrowserCore.BrowserTab tab = list.get(matches.get(i).intValue());
                            labels[i] = core.safeTitle(tab.title, tab.url) + "\n" + tab.url;
                        }
                        dialog.dismiss();
                        new AlertDialog.Builder(core).setTitle("匹配标签").setItems(labels, new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dialog, int which) { activateTab(matches.get(which).intValue()); }
                        }).setNegativeButton("返回", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dialog, int which) { showTabSearch(); }
                        }).setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override public void onCancel(DialogInterface dialog) { showTabSearch(); }
                        }).show();
                    }
                });
            }
        });
        dialog.show();
    }

    protected void saveCurrentTab() {
        if (list.size() == 0 || activeIndex < 0 || activeIndex >= list.size() || core.webView == null) return;
        BrowserCore.BrowserTab tab = list.get(activeIndex);
        core.chrome().updateTabForView(core.webView, core.webView.getUrl(), core.webView.getTitle());
        tab.lastActiveAt = SystemClock.uptimeMillis();
    }

    protected void updateCurrentTab(String url, String title) {
        if (list.size() == 0 || activeIndex < 0 || activeIndex >= list.size()) return;
        BrowserCore.BrowserTab tab = list.get(activeIndex);
        if (url != null) tab.url = url;
        if (title != null && title.length() > 0) tab.title = title;
    }

    private void scheduleHotWebViewTrim() {
        if (hotTrimPending || core.webContainer == null) return;
        hotTrimPending = true;
        core.webContainer.postOnAnimation(new Runnable() {
            @Override public void run() {
                hotTrimPending = false;
                enforceHotWebViewLimit();
            }
        });
    }

    protected BrowserCore.BrowserTab hotFreezeCandidate() {
        long now = SystemClock.uptimeMillis();
        BrowserCore.BrowserTab outside = null;
        BrowserCore.BrowserTab stale = null;
        BrowserCore.BrowserTab oldest = null;
        for (int i = 0; i < list.size(); i++) {
            BrowserCore.BrowserTab candidate = list.get(i);
            if (i == activeIndex || candidate.liveView == null || candidate.liveView == core.webView) continue;
            boolean insideWindow = inHotWindow(i);
            if (!insideWindow && (outside == null || candidate.lastActiveAt < outside.lastActiveAt)) outside = candidate;
            if (insideWindow && now - candidate.lastActiveAt > HOT_WINDOW_IDLE_MS &&
                    (stale == null || candidate.lastActiveAt < stale.lastActiveAt)) stale = candidate;
            if (oldest == null || candidate.lastActiveAt < oldest.lastActiveAt) oldest = candidate;
        }
        if (outside != null) return outside;
        if (stale != null) return stale;
        return oldest;
    }

    /** 热渲染器窗口：活动标签两侧各留几个，其余标签优先冻结。 */
    private boolean inHotWindow(int index) {
        return index >= activeIndex - HOT_WINDOW_BEFORE && index <= activeIndex + HOT_WINDOW_AFTER;
    }

    private void makeRoomForRenderer() {
        if (core.deviceProfile == null) return;
        int limit = core.deviceProfile.hotWebViewLimit(core.performanceMode);
        while (liveWebViewCount() >= limit) {
            BrowserCore.BrowserTab victim = hotFreezeCandidate();
            if (victim == null) return;
            freezeTab(victim);
        }
    }

    protected void enforceHotWebViewLimit() {
        if (core.deviceProfile == null) return;
        int limit = core.deviceProfile.hotWebViewLimit(core.performanceMode);
        while (liveWebViewCount() > limit) {
            BrowserCore.BrowserTab victim = hotFreezeCandidate();
            if (victim == null) break;
            freezeTab(victim);
        }
        // Via also reclaims a retained page once it goes stale, even below the hard ceiling.
        long now = SystemClock.uptimeMillis();
        for (int i = 0; i < list.size(); i++) {
            BrowserCore.BrowserTab candidate = list.get(i);
            if (i == activeIndex || candidate.liveView == null || candidate.liveView == core.webView) continue;
            boolean insideWindow = inHotWindow(i);
            if (insideWindow && now - candidate.lastActiveAt > HOT_WINDOW_IDLE_MS) freezeTab(candidate);
        }
    }

    private int liveWebViewCount() {
        int count = 0;
        for (BrowserCore.BrowserTab tab : list) if (tab.liveView != null) count++;
        return count;
    }

    protected void freezeTab(BrowserCore.BrowserTab tab) {
        if (tab == null || tab.liveView == null || tab.liveView == core.webView) return;
        WebView view = tab.liveView;
        core.chrome().updateTabForView(view, view.getUrl(), view.getTitle());
        tab.state = core.captureWebViewState(view);
        destroyTabView(tab, true);
        trimColdTabStates();
    }

    protected static boolean isBoundedTabState(Bundle state) {
        Parcel parcel = null;
        try {
            parcel = Parcel.obtain();
            state.writeToParcel(parcel, 0);
            return parcel.dataSize() <= BrowserCore.MAX_WEBVIEW_STATE_BYTES;
        } catch (RuntimeException ignored) { return false; }
        finally { if (parcel != null) parcel.recycle(); }
    }

    private boolean isRestorableTabUrl(String url) {
        if (url == null || url.length() == 0 || url.length() > BrowserCore.MAX_SAVED_TAB_URL_CHARS) return false;
        if (core.isHomeUrl(url) || core.isQrScannerUrl(url) || core.navigationCoordinator().isOfflineUrl(url)) return true;
        if (!core.isNetworkPage(url)) return false;
        try { NetworkSecurity.parseHttpUrl(url); return true; }
        catch (Exception ignored) { return false; }
    }

    protected Bundle captureTabMetadata() {
        int count = Math.min(list.size(), BrowserCore.MAX_TABS);
        if (count == 0) return null;
        int selected = Math.max(0, Math.min(activeIndex, count - 1));
        byte[][] urls = new byte[count][];
        byte[][] titles = new byte[count][];
        boolean[] replaced = new boolean[count];
        byte[] home = BrowserCore.HOME_URL.getBytes(StandardCharsets.UTF_8);
        int bytes = 16 + count * 9;
        for (int i = 0; i < count; i++) {
            BrowserCore.BrowserTab tab = list.get(i);
            replaced[i] = !isRestorableTabUrl(tab.url);
            urls[i] = replaced[i] ? home : tab.url.getBytes(StandardCharsets.UTF_8);
            String title = tab.title == null ? "" : tab.title;
            if (title.length() > BrowserCore.MAX_SAVED_TAB_TITLE_CHARS) title = title.substring(0, BrowserCore.MAX_SAVED_TAB_TITLE_CHARS);
            titles[i] = title.getBytes(StandardCharsets.UTF_8);
            bytes += urls[i].length + titles[i].length;
        }
        // Reserve ample room for Bundle/key/byte-array parcel headers. UTF-8 retains ordinary
        // ASCII URLs efficiently. If pathological URLs exceed the total budget, retain every
        // tab slot and prefer preserving the selected URL, rather than truncating valid URLs.
        while (bytes > BrowserCore.MAX_TAB_METADATA_BYTES - 1024) {
            int largest = -1;
            for (int i = 0; i < count; i++) {
                if (i != selected && urls[i].length > home.length &&
                        (largest < 0 || urls[i].length > urls[largest].length)) largest = i;
            }
            if (largest < 0 && urls[selected].length > home.length) largest = selected;
            if (largest < 0) return null;
            bytes -= urls[largest].length - home.length;
            urls[largest] = home;
            replaced[largest] = true;
        }
        Parcel parcel = null;
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(bytes);
            DataOutputStream output = new DataOutputStream(buffer);
            output.writeInt(1);
            output.writeInt(count);
            output.writeInt(selected);
            int replacements = 0;
            for (boolean value : replaced) if (value) replacements++;
            output.writeInt(replacements);
            for (int i = 0; i < count; i++) {
                output.writeInt(urls[i].length);
                output.write(urls[i]);
                output.writeInt(titles[i].length);
                output.write(titles[i]);
                output.writeBoolean(list.get(i).pinned);
            }
            Bundle metadata = new Bundle();
            metadata.putByteArray("data", buffer.toByteArray());
            parcel = Parcel.obtain();
            metadata.writeToParcel(parcel, 0);
            return parcel.dataSize() <= BrowserCore.MAX_TAB_METADATA_BYTES ? metadata : null;
        } catch (IOException | RuntimeException ignored) { return null; }
        finally { if (parcel != null) parcel.recycle(); }
    }

    private static String readTabMetadataString(DataInputStream input, int maxChars) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > maxChars * 4 || length > input.available()) throw new IOException("Invalid tab string");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        String value = new String(bytes, StandardCharsets.UTF_8);
        if (value.length() > maxChars) throw new IOException("Tab string too long");
        return value;
    }

    protected boolean restoreTabMetadata(Bundle savedState) {
        if (savedState == null) return false;
        try {
            Bundle metadata = savedState.getBundle(BrowserCore.STATE_TABS);
            byte[] bytes = metadata == null ? null : metadata.getByteArray("data");
            if (bytes == null || bytes.length > BrowserCore.MAX_TAB_METADATA_BYTES - 1024) return false;
            DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes));
            if (input.readInt() != 1) return false;
            int count = input.readInt();
            int selected = input.readInt();
            int replacements = input.readInt();
            if (count < 1 || count > BrowserCore.MAX_TABS || selected < 0 || selected >= count ||
                    replacements < 0 || replacements > count) return false;
            ArrayList<BrowserCore.BrowserTab> restored = new ArrayList<BrowserCore.BrowserTab>(count);
            for (int i = 0; i < count; i++) {
                BrowserCore.BrowserTab tab = new BrowserCore.BrowserTab();
                tab.url = readTabMetadataString(input, BrowserCore.MAX_SAVED_TAB_URL_CHARS);
                tab.title = readTabMetadataString(input, BrowserCore.MAX_SAVED_TAB_TITLE_CHARS);
                tab.pinned = input.readBoolean();
                if (!isRestorableTabUrl(tab.url)) return false;
                restored.add(tab);
            }
            if (input.available() != 0) return false;
            list.clear();
            list.addAll(restored);
            activeIndex = selected;
            BrowserCore.BrowserTab active = list.get(selected);
            core.chrome().bindWebViewToTab(active, core.webView);
            active.lastActiveAt = SystemClock.uptimeMillis();
            if (replacements > 0) core.toast("部分超长标签地址已恢复为主页，请从历史记录重新打开");
            return true;
        } catch (IOException | RuntimeException ignored) { return false; }
    }

    private void trimColdTabStates() {
        int limit = core.deviceProfile == null ? 2 : core.deviceProfile.coldTabStateLimit(core.performanceMode);
        int count = 0;
        for (int i = 0; i < list.size(); i++) if (i != activeIndex && list.get(i).state != null) count++;
        while (count > limit) {
            BrowserCore.BrowserTab oldest = null;
            for (int i = 0; i < list.size(); i++) {
                BrowserCore.BrowserTab candidate = list.get(i);
                if (i == activeIndex || candidate.state == null) continue;
                if (oldest == null || candidate.lastActiveAt < oldest.lastActiveAt) oldest = candidate;
            }
            if (oldest == null) return;
            oldest.state = null;
            count--;
        }
    }

    protected void destroyTabView(BrowserCore.BrowserTab tab, boolean keepState) {
        if (tab == null) return;
        if (!keepState) {
            tab.state = null;
            core.scriptTabValues.removeTab(tab.scriptTabId);
        }
        if (tab.liveView == null) return;
        WebView view = tab.liveView;
        tab.liveView = null;
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        core.webViewSetup().destroyWebView(view);
    }

    protected void applyRestoredTabs() {
        core.webContainer.removeAllViews();
        ArrayList<WebView> oldViews = new ArrayList<WebView>();
        for (BrowserCore.BrowserTab tab : list) if (tab.liveView != null && !oldViews.contains(tab.liveView)) oldViews.add(tab.liveView);
        for (WebView old : oldViews) core.webViewSetup().destroyWebView(old);
        core.scriptTabValues.clear();
        list.clear();
        closedTabs.clear();
        if (core.restoreTabs) {
            List<BrowserDataStore.SessionTab> restored = core.dataStore.restoreSession();
            for (BrowserDataStore.SessionTab item : restored) {
                BrowserCore.BrowserTab tab = new BrowserCore.BrowserTab();
                tab.title = item.title;
                tab.url = item.url;
                tab.pinned = item.pinned;
                list.add(tab);
            }
        }
        if (list.size() == 0) {
            BrowserCore.BrowserTab home = new BrowserCore.BrowserTab();
            home.url = core.nav().configuredHomeUrl();
            list.add(home);
        }
        activeIndex = core.restoreTabs ? Math.min(core.dataStore.restoredSessionIndex(), list.size() - 1) : 0;
        BrowserCore.BrowserTab active = list.get(activeIndex);
        core.webView = core.chrome().createConfiguredWebView();
        core.chrome().bindWebViewToTab(active, core.webView);
        core.webViewSetup().applyPerformanceMode(core.webView);
        active.lastActiveAt = SystemClock.uptimeMillis();
        core.webContainer.addView(core.webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        core.currentPageUrl = active.url;
        core.currentPageHost = core.hostOf(active.url);
        core.pageHosts.put(core.webView, core.currentPageHost);
        if (core.isHomeUrl(active.url)) core.startup().showHome();
        else if (core.isQrScannerUrl(active.url)) core.qr().showQrScannerPage();
        else core.nav().loadNetworkUrl(core.webView, active.url);
        core.renderedTabCount = null;
        core.requestChromeUpdate();
    }

    protected void releaseInactiveTabStates() {
        ArrayList<BrowserCore.BrowserTab> inactive = new ArrayList<BrowserCore.BrowserTab>();
        for (int i = 0; i < list.size(); i++) if (i != activeIndex && list.get(i).liveView != null) inactive.add(list.get(i));
        for (BrowserCore.BrowserTab tab : inactive) freezeTab(tab);
    }

    protected void clearColdTabBundles() {
        for (int i = 0; i < list.size(); i++) if (i != activeIndex) list.get(i).state = null;
    }
}
