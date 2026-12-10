// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.webkit.WebViewNavigationWarmupCompat;
import org.json.JSONObject;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Owns cold-start orchestration, the native chrome/UI construction, and the local home page plus omnibox input and page-enhancement scheduling. */
final class StartupController {
    private final BrowserCore core;

    StartupController(BrowserCore core) {
        this.core = core;
    }

    void initializeInitialWebView() {
        if (core.activityDestroyed || core.isFinishing() || core.webView != null || core.webContainer == null) return;

        core.webView = core.chrome().createConfiguredWebView();
        // Keep the startup surface until view construction has actually succeeded.
        if (core.startupSurface != null && core.startupSurface.getParent() == core.webContainer) {
            Motion.fadeOutStartup(core.startupSurface, core.reduceMotion(), new Runnable() {
                @Override public void run() {
                    if (core.startupSurface != null && core.startupSurface.getParent() == core.webContainer) {
                        core.webContainer.removeView(core.startupSurface);
                        core.startupSurface = null;
                    }
                }
            });
        } else {
            core.webContainer.removeAllViews();
        }

        final WebView initialView = core.webView;
        // Keep the startup surface above the newly created view until its short fade completes.
        core.webContainer.addView(initialView, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // WebView already renders through the provider's hardware pipeline. A temporary forced
        // layer duplicates its backing surface and delays the first useful frame on cold startup,
        // so let the view draw immediately while the startup surface fades away.
        initialView.setAlpha(1f);

        // The view setup runs before this field is assigned, so its generic renderer policy
        // cannot yet know that this is the visible tab. Promote it immediately after binding;
        // otherwise the first homepage/network navigation may run at background priority.
        core.webViewSetup().applyPerformanceMode(core.webView);
        BrowserCore.BrowserTab first = core.tabs().list.get(0);
        core.chrome().bindWebViewToTab(first, core.webView);
        first.lastActiveAt = SystemClock.uptimeMillis();
        if (core.activityResumed) core.webView.onResume();
        // Do not start a placeholder navigation here. maybeStartFastStartup() owns the first
        // useful navigation and can run before the background stores have finished decoding.
        core.startupReadiness.set(StartupReadiness.VIEW, true);
        core.updateChrome();
        maybeStartFastStartup();
        maybeCompleteStartup();
    }

    /** Both startup paths consume the saved state exactly once before completing startup. */
    private void launchStartupCompletion() {
        Bundle savedState = core.startupSavedState;
        String externalUrl = core.startupExternalUrl;
        core.startupSavedState = null;
        core.startupExternalUrl = "";
        completeStartup(savedState, externalUrl);
    }

    protected void maybeStartFastStartup() {
        if (core.startupReady || core.startupFastStarted || core.startupFastPosted || core.webView == null || !core.activityResumed ||
                !core.startupCustomRulesReady)
            return;
        core.startupFastPosted = true;
        final Runnable launch = new Runnable() {
            @Override public void run() {
                if (core.activityDestroyed || core.isFinishing() || core.webView == null || !core.activityResumed) {
                    core.startupFastPosted = false;
                    return;
                }
                core.startupFastPosted = false;
                core.startupFastStarted = true;
                launchStartupCompletion();
            }
        };
        // An attached WebView is ready to accept the first navigation now. A second queue hop
        // adds main-thread latency without warming Chromium or improving renderer readiness.
        // Keep the attach-aware frame fallback for OEMs that resume before the first attach.
        if (core.webView.isAttachedToWindow()) launch.run();
        else core.postAfterUiTransition(launch);
    }

    protected void beginStartupLoad(final Bundle savedState, Intent intent) {
        final String externalUrl = core.isExternalHttpIntent(intent) ? intent.getData().toString() : "";
        if (externalUrl.length() > 0) WebViewNavigationWarmupCompat.enqueueForStartup(externalUrl);
        core.startupSavedState = savedState;
        core.startupExternalUrl = externalUrl;
        core.startupDataLoader = new StartupDataLoader(core.getApplicationContext(), core.prefs, core.uiHandler,
                new StartupDataLoader.TaskQueue() {
                    @Override public boolean execute(Runnable task) { return core.executeTask(core.startupExecutor, task); }
                }, new StartupDataLoader.Listener() {
                    @Override public void onConnectionHintsReady(ConnectionHintsStore hints) {
                        if (core.activityDestroyed || core.exitDataCleared || !core.connectionHints.publishRestored(hints)) return;
                        if (core.webView != null && !core.pageFinished && core.isNetworkPage(core.currentPageUrl)) {
                            core.connectionHints.prepareNavigationConnections(core.currentPageUrl);
                            core.connectionHints.installConnectionHintScript(core.webView, core.currentPageUrl, true);
                        }
                    }

                    @Override public boolean onLoaded(StartupDataLoader.Result load) {
                        if (core.activityDestroyed || core.isFinishing()) return false;
                        core.dataStore = load.data;
                        core.bookmarkFolders = load.folders;
                        core.siteSettingsStore = load.sites;
                        core.scriptStore = load.scripts;
                        core.connectionHints.publishRestored(load.connectionHints);
                        core.startupScriptToken = load.scriptToken;
                        core.startupScriptPayloads = load.scriptPayloads;
                        core.startupDataReady = true;
                        core.startupReadiness.set(StartupReadiness.DATA, true);
                        onStartupDataReady();
                        maybeCompleteStartup();
                        return true;
                    }

                    @Override public void onFailed() {
                        if (core.activityDestroyed || core.isFinishing()) return;
                        core.toast("本地浏览数据无法读取，请重新启动 Median");
                        core.finishAfterTransition();
                    }

                    @Override public void onWorkersFinished() {
                        if (core.startupExecutor != null) core.startupExecutor.shutdown();
                    }
                });
        core.startupDataLoader.start();
    }

    protected void maybeCompleteStartup() {
        if (core.startupReady || core.startupFastPosted || core.startupFastStarted || core.webView == null ||
                !core.startupReadiness.claimPost()) return;
        core.postAfterUiTransition(new Runnable() {
            @Override public void run() {
                if (!core.startupReadiness.begin() || core.activityDestroyed || core.isFinishing() || core.webView == null) return;
                launchStartupCompletion();
            }
        });
    }

    void completeStartup(Bundle savedState, String externalUrl) {
        core.startupReady = true;
        core.startupReadyAt = SystemClock.elapsedRealtime();
        if (core.startupDataReady) core.script().installPreparedDocumentStartUserScripts(core.webView);
        boolean restoredTabs = core.tabs().restoreTabMetadata(savedState);
        BrowserCore.BrowserTab active = core.tabs().list.get(core.tabs().activeIndex);
        Bundle webViewState = savedState == null ? null :
                (savedState.containsKey(BrowserCore.STATE_WEBVIEW) ? savedState.getBundle(BrowserCore.STATE_WEBVIEW) :
                        savedState.containsKey(BrowserCore.STATE_TABS) ? null : savedState);
        String directInput = StartupNavigationPolicy.preferredInput(core.pendingStartupInput, externalUrl);
        core.pendingStartupInput = null;
        if (directInput.length() > 0) {
            // Typed input is newer than an external launch intent. Loading the homepage/session
            // first and this destination immediately afterwards recreates the cold-start race
            // fixed above, so execute only the selected direct navigation.
            core.startupSessionPending = false;
            loadInput(directInput);
        } else if (core.restoreWebViewState(core.webView, webViewState)) {
            core.startupSessionPending = false;
            active.url = core.webView.getUrl() == null ? BrowserCore.HOME_URL : core.webView.getUrl();
            if (core.isHomeUrl(active.url)) {
                // A restored WebView can contain the placeholder homepage rendered before the
                // bookmark stores finished loading. Always rebuild internal home pages from the
                // now-ready stores so long-idle/process-death restores cannot show stale/empty data.
                core.renderedHomeKeys.remove(core.webView);
                showHome();
            } else if (core.isQrScannerUrl(active.url)) {
                core.qr().showQrScannerPage();
            } else if (core.isNetworkPage(active.url)) {
                core.currentPageUrl = active.url;
                core.currentPageHost = core.hostOf(active.url);
                core.nav().prepareNetworkDestination(core.webView, active.url, core.currentPageHost);
                core.nav().watchInitialNetworkNavigation(core.webView, active.url);
            } else if (core.navigationCoordinator().isOfflineUrl(active.url)) {
                core.currentPageUrl = active.url;
                core.currentPageHost = "";
                core.nav().prepareOfflineDestination(core.webView, active.url);
            } else {
                core.currentPageUrl = active.url;
                core.currentPageHost = "";
                core.nav().applyPageAccessPolicy(core.webView, active.url);
                core.appliedSiteSettings.remove(core.webView);
            }
        } else if (restoredTabs) {
            // Activity recreation is independent of the fresh-launch homepage preference.
            // Metadata also retains the selected URL if Chromium could not save its history.
            core.startupSessionPending = false;
            if (core.isHomeUrl(active.url)) showHome();
            else if (core.isQrScannerUrl(active.url)) core.qr().showQrScannerPage();
            else core.nav().loadNetworkUrl(core.webView, active.url);
        } else {
            core.startupSessionPending = core.restoreTabs && core.dataStore == null;
            if (!restoreStartupSession()) {
                active.url = core.nav().configuredHomeUrl();
                if (core.isHomeUrl(active.url)) showHome();
                else core.nav().loadNetworkUrl(core.webView, active.url);
            }
        }
        core.requestChromeUpdate();
        core.settingsPanels().showCommunityNoticeOnFirstLaunch(savedState);
    }

    boolean restoreStartupSession() {
        if (!core.restoreTabs || core.dataStore == null || core.webView == null) return false;
        List<BrowserDataStore.SessionTab> saved = core.dataStore.restoreSession();
        if (saved.isEmpty()) return false;
        core.tabs().list.clear();
        for (BrowserDataStore.SessionTab item : saved) {
            BrowserCore.BrowserTab restored = new BrowserCore.BrowserTab();
            restored.title = item.title;
            restored.url = item.url;
            restored.pinned = item.pinned;
            core.tabs().list.add(restored);
        }
        core.tabs().activeIndex = Math.min(core.dataStore.restoredSessionIndex(), core.tabs().list.size() - 1);
        BrowserCore.BrowserTab active = core.tabs().list.get(core.tabs().activeIndex);
        core.chrome().bindWebViewToTab(active, core.webView);
        active.lastActiveAt = SystemClock.uptimeMillis();
        if (core.isHomeUrl(active.url)) showHome();
        else core.nav().loadNetworkUrl(core.webView, active.url);
        return true;
    }

    void onStartupDataReady() {
        if (core.activityDestroyed || core.webView == null) return;
        core.script().installPreparedDocumentStartUserScripts(core.webView);
        if (core.startupSessionPending && core.isHomeUrl(core.currentPageUrl) && core.isHomeUrl(core.webView.getUrl())) {
            core.startupSessionPending = false;
            if (restoreStartupSession()) {
                core.requestChromeUpdate();
                return;
            }
        }
        // The cache key includes every persisted site setting. Publishing the stores does not
        // invalidate an identical default policy; avoid resending settings during the first load.
        // A real site override changes the key and is still applied below.
        // Only apply settings or show home if the current page matches what WebView is actually showing
        // AND the user hasn't navigated away from the initial state
        String actualUrl = core.webView.getUrl();
        if (!core.pageFinished && core.isNetworkPage(core.currentPageUrl)) core.connectionHints.prepareNavigationConnections(core.currentPageUrl);
        if (core.isNetworkPage(core.currentPageUrl) && core.isNetworkPage(actualUrl)) {
            core.webViewSetup().applySiteSettings(core.webView, core.currentPageHost);
        } else if (!core.userHasNavigated && core.isHomeUrl(core.currentPageUrl) && core.isHomeUrl(actualUrl)) {
            showHome();
        }
    }

    protected void scheduleDeferredStartupWork() {
        if (!core.startupReady) return;
        if (core.deferredStartupComplete || core.deferredStartupPending) return;
        core.deferredStartupPending = true;
        core.uiHandler.postDelayed(core.deferredStartup, BrowserCore.FILTER_SUBSCRIPTION_IDLE_DELAY_MS);
    }

    protected void migrateLegacyLogoExample() {
        final String migrationKey = "home_logo_example_migrated_v216";
        if (core.prefs.getBoolean(migrationKey, false)) return;
        String code = LogoMarkup.clean(core.prefs.getString("home_logo_code", ""));
        String title = HomePageConfig.cleanTitle(core.prefs.getString("home_title", HomePageConfig.DEFAULT_TITLE));
        SharedPreferences.Editor editor = core.prefs.edit().putBoolean(migrationKey, true);
        if (LogoMarkup.LEGACY_GRADIENT_EXAMPLE.equals(code) && HomePageConfig.DEFAULT_TITLE.equals(title)) {
            editor.remove("home_logo_code");
            if ("custom".equals(core.prefs.getString("home_logo_style", "median")))
                editor.putString("home_logo_style", "median");
        }
        editor.apply();
    }

    protected void buildUi() {
        core.rootFrame = new FrameLayout(core);
        core.rootFrame.setBackgroundColor(core.nightMode ? BrowserCore.DARK_WEB : BrowserCore.WHITE);
        int chromeBackground = core.nightMode ? BrowserCore.DARK_BACKGROUND : BrowserCore.WHITE;
        int chromeSurface = core.nightMode ? BrowserCore.DARK_SURFACE : BrowserCore.SURFACE;
        int chromeText = core.nightMode ? BrowserCore.DARK_TEXT : BrowserCore.TEXT;
        int chromeHint = core.nightMode ? BrowserCore.DARK_MUTED : 0xff80868b;

        core.browserChrome = new FrameLayout(core);
        core.browserChrome.setBackgroundColor(chromeBackground);
        core.rootFrame.addView(core.browserChrome, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        core.topBar = new LinearLayout(core);
        core.topBar.setOrientation(LinearLayout.HORIZONTAL);
        core.topBar.setGravity(Gravity.CENTER_VERTICAL);
        core.topBar.setPadding(core.dp(12), core.dp(8), core.dp(12), core.dp(8));
        core.topBar.setBackgroundColor(chromeBackground);

        core.addressPill = new LinearLayout(core);
        core.addressPill.setOrientation(LinearLayout.HORIZONTAL);
        core.addressPill.setGravity(Gravity.CENTER_VERTICAL);
        core.addressPill.setPadding(core.dp(4), 0, core.dp(4), 0);
        core.addressPill.setBackground(core.roundRect(chromeSurface, 999));
        core.addressPill.setElevation(0.5f * core.getResources().getDisplayMetrics().density);

        core.shieldButton = core.chrome().iconButton(BrowserIconView.SHIELD, "保护与脚本");
        core.addressPill.addView(core.shieldButton, new LinearLayout.LayoutParams(core.dp(42), core.dp(42)));

        core.addressBar = new EditText(core);
        core.addressBar.setSingleLine(true);
        core.addressBar.setTextSize(15.5f);
        core.addressBar.setTextColor(chromeText);
        core.addressBar.setHintTextColor(chromeHint);
        core.addressBar.setHint("搜索或输入网址");
        core.addressBar.setSelectAllOnFocus(true);
        core.addressBar.setImeOptions(EditorInfo.IME_ACTION_GO);
        core.addressBar.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        core.addressBar.setBackgroundColor(Color.TRANSPARENT);
        core.addressBar.setPadding(core.dp(8), 0, core.dp(8), 0);
        core.addressPill.addView(core.addressBar, new LinearLayout.LayoutParams(0, core.dp(46), 1f));

        core.goButton = core.chrome().iconButton(BrowserIconView.GO, "搜索");
        core.addressPill.addView(core.goButton, new LinearLayout.LayoutParams(core.dp(42), core.dp(42)));

        core.refreshButton = core.chrome().iconButton(BrowserIconView.RELOAD, "刷新");
        core.addressPill.addView(core.refreshButton, new LinearLayout.LayoutParams(core.dp(42), core.dp(42)));
        core.topBar.addView(core.addressPill, new LinearLayout.LayoutParams(0, core.dp(46), 1f));

        core.topBar.setElevation(core.dp(8));
        core.browserChrome.addView(core.topBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, core.dp(62), Gravity.TOP));

        core.progressBar = new ProgressBar(core, null, android.R.attr.progressBarStyleHorizontal);
        core.progressBar.setMax(100);
        core.progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(BrowserCore.BLUE));
        core.progressBar.setVisibility(View.GONE);
        core.progressBar.setElevation(core.dp(9));
        FrameLayout.LayoutParams progressParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, core.dp(2), Gravity.TOP);
        progressParams.topMargin = core.dp(62);
        core.browserChrome.addView(core.progressBar, progressParams);

        core.webContainer = new FrameLayout(core);
        core.webContainer.setBackgroundColor(core.nightMode ? BrowserCore.DARK_WEB : BrowserCore.WHITE);
        core.startupSurface = new LinearLayout(core);
        ((LinearLayout) core.startupSurface).setOrientation(LinearLayout.VERTICAL);
        ((LinearLayout) core.startupSurface).setGravity(Gravity.CENTER);
        core.startupSurface.setPadding(core.dp(24), core.dp(24), core.dp(24), core.dp(24));
        core.startupSurface.setBackgroundColor(core.nightMode ? BrowserCore.DARK_WEB : BrowserCore.WHITE);
        ImageView startupMark = new ImageView(core);
        startupMark.setImageResource(R.drawable.ic_launcher_foreground);
        startupMark.setContentDescription("Median");
        startupMark.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        ((LinearLayout) core.startupSurface).addView(startupMark, new LinearLayout.LayoutParams(core.dp(88), core.dp(88)));
        TextView startupName = new TextView(core);
        startupName.setText("median");
        startupName.setTextColor(chromeText);
        startupName.setTextSize(23f);
        startupName.setGravity(Gravity.CENTER);
        startupName.setLetterSpacing(0.08f);
        ((LinearLayout) core.startupSurface).addView(startupName, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        core.startupStatus = new TextView(core);
        core.startupStatus.setText("正在准备网页引擎…");
        core.startupStatus.setTextColor(core.nightMode ? BrowserCore.DARK_MUTED : BrowserCore.MUTED);
        core.startupStatus.setTextSize(12f);
        core.startupStatus.setGravity(Gravity.CENTER);
        core.startupStatus.setPadding(0, core.dp(8), 0, 0);
        ((LinearLayout) core.startupSurface).addView(core.startupStatus, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        core.webContainer.addView(core.startupSurface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Apply smooth fade-in animation to startup screen
        Motion.fadeInStartup(core.startupSurface, core.reduceMotion(), null);

        FrameLayout.LayoutParams pageParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        pageParams.topMargin = core.dp(62);
        pageParams.bottomMargin = core.dp(62);
        core.browserChrome.addView(core.webContainer, 0, pageParams);
        core.homeSearch().build();

        core.bottomBar = new LinearLayout(core);
        core.bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        core.bottomBar.setGravity(Gravity.CENTER);
        core.bottomBar.setPadding(core.dp(10), core.dp(4), core.dp(10), core.dp(4));
        core.bottomBar.setBackgroundColor(chromeBackground);
        core.bottomBar.setElevation(core.dp(8));

        core.backButton = core.chrome().iconButton(BrowserIconView.BACK, "后退");
        core.forwardButton = core.chrome().iconButton(BrowserIconView.FORWARD, "前进");
        BrowserIconView home = core.chrome().iconButton(BrowserIconView.HOME, "主页");
        core.tabButton = core.chrome().iconButton(BrowserIconView.TABS, "标签页");
        BrowserIconView menu = core.chrome().iconButton(BrowserIconView.MENU, "菜单");
        BrowserIconView[] bottomButtons = new BrowserIconView[] { core.backButton, core.forwardButton, home, core.tabButton, menu };
        for (BrowserIconView button : bottomButtons) core.bottomBar.addView(button, new LinearLayout.LayoutParams(0, core.dp(54), 1f));
        core.browserChrome.addView(core.bottomBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, core.dp(62), Gravity.BOTTOM));

        core.statusBarBackground = new View(core);
        core.navigationBarBackground = new View(core);
        core.statusBarBackground.setBackgroundColor(chromeBackground);
        core.navigationBarBackground.setBackgroundColor(chromeBackground);
        core.statusBarBackground.setElevation(core.dp(8));
        core.navigationBarBackground.setElevation(core.dp(8));
        core.browserChrome.addView(core.statusBarBackground, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.TOP));
        core.browserChrome.addView(core.navigationBarBackground, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.BOTTOM));

        core.setContentView(core.rootFrame);
        core.chrome().installSystemBarInsets(core.rootFrame);

        core.addressBar.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH ||
                        (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    core.inputCoordinator().submitAddressBar();
                    return true;
                }
                return false;
            }
        });
        core.goButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { core.inputCoordinator().submitAddressBar(); }
        });
        core.addressBar.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                if (hasFocus) core.chrome().showBrowserChrome(false);
                Motion.focusPill(core.addressPill, hasFocus, core.reduceMotion());
                if (hasFocus) {
                    String url = core.currentPageUrl;
                    if (core.isInternalBrowserUrl(url) || "about:blank".equalsIgnoreCase(url)) core.addressBar.setText("");
                    else if (url != null && !url.contentEquals(core.addressBar.getText())) core.addressBar.setText(url);
                    core.addressBar.selectAll();
                } else {
                    core.updateAddressBar();
                    core.inputCoordinator().hideKeyboard();
                }
            }
        });
        core.refreshButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (core.webView == null) return;
                if (core.isHomeUrl(core.currentPageUrl)) {
                    core.renderedHomeKeys.remove(core.webView);
                    showHome();
                } else if (core.isQrScannerUrl(core.currentPageUrl)) core.qr().showQrScannerPage();
                else core.nav().reloadWebView(core.webView);
            }
        });
        core.refreshButton.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                if (core.webView == null) return true;
                core.webView.stopLoading();
                core.toast("已停止加载");
                return true;
            }
        });
        core.shieldButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { core.protection().showProtectionPanel(); }
        });
        core.backButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (core.webView != null && core.webView.canGoBack()) {
                    core.nav().goBackWebView(core.webView);
                    scheduleRestoredHomeRepair(core.webView);
                }
            }
        });
        core.forwardButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (core.webView != null && core.webView.canGoForward()) {
                    core.nav().goForwardWebView(core.webView);
                    scheduleRestoredHomeRepair(core.webView);
                }
            }
        });
        home.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { core.nav().openConfiguredHome(); }
        });
        home.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { core.tabs().newTab(); return true; }
        });
        core.tabButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { core.sheetContent().showTabs(); }
        });
        core.tabButton.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { core.tabs().newTab(); return true; }
        });
        menu.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { core.menuSheet().showMainMenu(); }
        });
        core.appearance().applyChromeTheme();
    }

    protected void loadInput(String input) {
        if (input == null) return;
        if (!core.startupReady) {
            core.pendingStartupInput = input;
            return;
        }
        core.startupSessionPending = false;
        String text = input.trim();
        if (text.length() == 0) return;
        boolean explicitHttp = OmniboxInput.isExplicitHttpUrl(text);
        if (explicitHttp) {
            try { text = NetworkSecurity.parseHttpUrl(text).toString(); }
            catch (Exception invalidUrl) { core.toast("网页地址无效"); return; }
        }
        if (core.shouldUpgradeHttp(text)) text = "https://" + text.substring(7);
        if (explicitHttp || "about:blank".equals(text)) {
            if (explicitHttp) {
                if (core.webViewSetup().shouldCleanTracking(core.hostOf(text))) text = UrlCleaner.cleanTracking(text);
                core.nav().loadNetworkUrl(core.webView, text);
            } else {
                core.navigationCoordinator().clearMainFrameNavigation(core.webView);
                core.trustedHomeViews.remove(core.webView);
                core.customHomeViews.remove(core.webView);
                core.nav().applyPageAccessPolicy(core.webView, text);
                core.currentPageUrl = text;
                core.currentPageHost = "";
                core.webView.loadUrl(text);
            }
        } else if (OmniboxInput.looksLikeWebAddress(text)) {
            String candidate;
            try { candidate = NetworkSecurity.parseHttpsUrl(OmniboxInput.withDefaultHttpsScheme(text)).toString(); }
            catch (Exception invalidUrl) { core.toast("网页地址无效"); return; }
            core.nav().loadNetworkUrl(core.webView, candidate);
        } else {
            core.search().loadSearch(text, core.searchEngine);
        }
    }

    void showHome() {
        showHome(false);
    }

    void showHome(boolean resetHistory) {
        if (core.webView == null) return;
        core.nav().prepareHomeDestination(core.webView);
        core.currentPageUrl = BrowserCore.HOME_URL;
        core.trustedHomeViews.add(core.webView);
        HomePageConfig config = homePageConfig();
        if (config.customHtmlEnabled) core.customHomeViews.add(core.webView);
        else core.customHomeViews.remove(core.webView);
        List<BrowserDataStore.Bookmark> bookmarks = core.dataStore == null
                ? Collections.<BrowserDataStore.Bookmark>emptyList() : core.dataStore.bookmarks();
        List<HomePage.Shortcut> shortcuts = homeShortcuts(bookmarks);
        String renderKey = homeRenderKey(config, shortcuts);
        boolean alreadyRendered = renderKey.equals(core.renderedHomeKeys.get(core.webView)) &&
                core.isHomeUrl(core.webView.getUrl()) && core.trustedHomeViews.contains(core.webView);
        if (!alreadyRendered) {
            if (!renderKey.equals(core.cachedHomeKey)) {
                core.cachedHomeHtml = HomePage.html(core.searchEngine, bookmarks, core.nightMode, core.homeToken(), config,
                        core.searchEngines.customEngines(), shortcuts);
                core.cachedHomeKey = renderKey;
            }
            core.renderedHomeKeys.put(core.webView, renderKey);

            if (resetHistory) {
                // A stale cached home document (content changed after a restore) must not
                // leave the previous entry recoverable in the WebView back stack. Ordinary
                // home refreshes keep the user's navigation stack intact.
                try {
                    core.webView.stopLoading();
                    core.webView.clearHistory();
                } catch (RuntimeException ignored) {
                }
            }
            // A null history URL becomes about:blank. On back, the visible home still has
            // its search form but fails the native home-origin check, so commands are lost.
            core.webView.loadDataWithBaseURL(BrowserCore.HOME_URL, core.cachedHomeHtml, "text/html", "UTF-8", BrowserCore.HOME_URL);
        }
        // Optional icon downloads are best-effort and never part of the render critical path.
        if (core.startupReady) scheduleHomeFaviconPrefetch(core.webView, shortcuts, renderKey);
        core.currentPageHost = "";
        if (core.webView != null) core.pageHosts.put(core.webView, "");
        core.tabs().updateCurrentTab(BrowserCore.HOME_URL, "主页");
        core.requestChromeUpdate();
    }

    List<HomePage.Shortcut> homeShortcuts(List<BrowserDataStore.Bookmark> bookmarks) {
        ArrayList<HomePage.Shortcut> result = new ArrayList<HomePage.Shortcut>();
        if (bookmarks != null) for (BrowserDataStore.Bookmark item : bookmarks) {
            String parent = core.bookmarkFolders == null ? BookmarkFolderStore.ROOT : core.bookmarkFolders.parentForUrl(item.url);
            if (parent.length() == 0)
                result.add(new HomePage.Shortcut(false, "", item.title, item.url, item.createdAt));
        }
        if (core.bookmarkFolders != null) for (BookmarkFolderStore.Folder folder : core.bookmarkFolders.homeFolders())
            result.add(new HomePage.Shortcut(true, folder.id, folder.name, "", folder.createdAt));
        Collections.sort(result, new java.util.Comparator<HomePage.Shortcut>() {
            @Override public int compare(HomePage.Shortcut a, HomePage.Shortcut b) {
                return a.createdAt == b.createdAt ? 0 : (a.createdAt > b.createdAt ? -1 : 1);
            }
        });
        return result;
    }

    void scheduleHomeFaviconPrefetch(final WebView target, List<HomePage.Shortcut> shortcuts,
                                             final String renderKey) {
        if (target == null || shortcuts == null || core.favicons == null || core.scriptNetworkExecutor == null ||
                core.scriptNetworkExecutor.isShutdown() || core.activityDestroyed) return;
        int scheduled = 0;
        for (HomePage.Shortcut item : shortcuts) {
            if (scheduled >= 12) break;
            if (item == null || item.folder) continue;
            final String host = HomePage.faviconHostForUrl(item.url);
            if (host.length() == 0 || core.favicons.has(host) || !core.faviconFetchQueued.add(host)) continue;
            scheduled++;
            if (!core.executeTask(core.scriptNetworkExecutor, new Runnable() {
                @Override public void run() {
                    boolean stored = false;
                    try { stored = core.favicons.fetchAndStore(host); }
                    finally { core.faviconFetchQueued.remove(host); }
                    if (!stored || core.activityDestroyed) return;
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (core.activityDestroyed || target != core.webView || !core.isHomeUrl(target.getUrl()) ||
                                    !core.trustedHomeViews.contains(target) ||
                                    !renderKey.equals(core.renderedHomeKeys.get(target))) return;
                            refreshHomeFavicon(target, host);
                        }
                    });
                }
            })) core.faviconFetchQueued.remove(host);
        }
    }

    void refreshHomeFavicon(WebView target, String host) {
        if (target == null || host == null || host.length() == 0) return;
        String script = "(function(h){var a=document.querySelectorAll('img[data-favicon-host]'),i,x,f;" +
                "for(i=0;i<a.length;i++){x=a[i];if(x.getAttribute('data-favicon-host')===h){" +
                "x.hidden=false;x.src='/favicon?host='+encodeURIComponent(h)+'&v=1';" +
                "f=x.nextElementSibling;if(f)f.hidden=true;}}})(" + JSONObject.quote(host) + ");";
        try { target.evaluateJavascript(script, null); } catch (RuntimeException ignored) {}
    }

    /**
     * The home document carries both palettes and selects one with a {@code data-night}
     * attribute. Theme is therefore a runtime paint state rather than document content:
     * re-apply it whenever a home document can become visible, so back/forward, history
     * restoration and tab switches cannot surface a stale light page behind dark chrome.
     */
    void applyHomeNightMode(WebView view) {
        if (view == null || core.activityDestroyed || !core.isHomeUrl(view.getUrl())) return;
        String script = "document.documentElement.setAttribute('data-night','" +
                (core.nightMode ? "1" : "0") + "')";
        try { view.evaluateJavascript(script, null); } catch (RuntimeException ignored) {}
    }

    String homeRenderKey(HomePageConfig value, List<HomePage.Shortcut> shortcuts) {
        StringBuilder key = new StringBuilder(512);
        key.append(core.searchEngine).append('|').append(core.searchEngines.signature()).append('|')
                .append(value.title).append('|').append(value.subtitle).append('|')
                .append(value.logoStyle).append('|').append(value.logoCode).append('|')
                .append(value.logoMode).append('|').append(value.logoLetterSpacing).append('|')
                .append(value.logoGradientAngle).append('|').append(value.logoFontSize).append('|')
                .append(value.logoFontWeight).append('|').append(value.logoImageWidth).append('|')
                .append(value.logoImageHeight).append('|').append(value.logoImageRadius).append('|')
                .append(value.accent).append('|').append(value.wallpaperDim).append('|')
                .append(value.wallpaperBlur).append('|').append(value.wallpaperFit).append('|')
                .append(value.searchStyle).append('|').append(value.layout).append('|')
                .append(value.tileShape).append('|').append(value.shortcutColumns).append('|')
                .append(value.showSearch).append('|').append(value.showEngines).append('|')
                .append(value.showShortcuts).append('|').append(value.showCornerBrand).append('|')
                .append(value.showClock).append('|').append(value.customHtmlEnabled).append('|')
                .append(value.hasWallpaper).append('|').append(value.hasLogo).append('|')
                .append(value.customHtmlVersion).append('|').append(value.wallpaperVersion).append('|')
                .append(value.logoVersion).append('|').append(value.customCss.length()).append(':')
                .append(value.customCss.hashCode());
        int count = Math.min(12, shortcuts == null ? 0 : shortcuts.size());
        for (int i = 0; i < count; i++) {
            HomePage.Shortcut item = shortcuts.get(i);
            key.append('|').append(item.folder).append(':').append(item.id).append('\u001f')
                    .append(item.title).append('\u001f').append(item.url);
        }
        return key.toString();
    }

    boolean isHomeRenderCurrent(WebView view) {
        if (view == null) return false;
        String rendered = core.renderedHomeKeys.get(view);
        if (rendered == null) return false;
        List<BrowserDataStore.Bookmark> bookmarks = core.dataStore == null
                ? Collections.<BrowserDataStore.Bookmark>emptyList() : core.dataStore.bookmarks();
        return rendered.equals(homeRenderKey(homePageConfig(), homeShortcuts(bookmarks)));
    }

    void scheduleRestoredHomeRepair(final WebView target) {
        if (target == null || target != core.webView || core.activityDestroyed) return;
        Runnable repair = new Runnable() {
            @Override public void run() {
                if (core.activityDestroyed || core.webView != target || !core.isHomeUrl(target.getUrl())) return;
                verifyTrustedHome(target);
                applyHomeNightMode(target);
                if (!isHomeRenderCurrent(target)) showHome(true);
            }
        };
        target.postDelayed(repair, 180L);
        target.postDelayed(repair, 520L);
    }

    protected HomePageConfig homePageConfig() {
        String customHtml = core.prefs.getString("home_custom_html", "");
        boolean customHtmlEnabled = core.prefs.getBoolean("home_custom_html_enabled", false) &&
                CustomHomeHtml.valid(customHtml);
        boolean hasLogo = core.homeImages != null && core.homeImages.has(HomeImageStore.Kind.LOGO);
        String logoMode = core.prefs.getString("home_logo_mode", "");
        if (!"text".equals(logoMode) && !"image".equals(logoMode) && !"none".equals(logoMode))
            logoMode = hasLogo ? "image" : "text";
        return HomePageConfig.createPersonalized(
                core.prefs.getString("home_title", HomePageConfig.DEFAULT_TITLE),
                core.prefs.getString("home_subtitle", ""),
                core.prefs.getString("home_logo_style", "median"),
                core.prefs.getString("home_logo_code", ""),
                core.prefs.getInt("home_logo_letter_spacing", 0),
                core.prefs.getInt("home_logo_gradient_angle", 90),
                core.prefs.getString("home_accent", "blue"),
                core.prefs.getInt("home_wallpaper_dim", 28),
                core.prefs.getInt("home_wallpaper_blur", 0),
                core.prefs.getString("home_wallpaper_fit", "cover"),
                core.prefs.getString("home_search_style", "solid"),
                core.prefs.getString("home_layout", "center"),
                core.prefs.getString("home_tile_shape", "rounded"),
                core.prefs.getInt("home_shortcut_columns", 4),
                core.prefs.getBoolean("home_show_search", true),
                core.prefs.getBoolean("home_show_engines", true),
                core.prefs.getBoolean("home_show_shortcuts", true),
                core.prefs.getBoolean("home_show_corner", true),
                core.prefs.getBoolean("home_show_clock", false),
                customHtmlEnabled,
                core.homeImages != null && core.homeImages.has(HomeImageStore.Kind.WALLPAPER),
                hasLogo,
                core.prefs.getLong("home_custom_html_version", 0L),
                core.homeImages == null ? 0L : core.homeImages.version(HomeImageStore.Kind.WALLPAPER),
                core.homeImages == null ? 0L : core.homeImages.version(HomeImageStore.Kind.LOGO),
                logoMode,
                core.prefs.getInt("home_logo_font_size", 47),
                core.prefs.getInt("home_logo_font_weight", 720),
                core.prefs.getInt("home_logo_image_width", 132),
                core.prefs.getInt("home_logo_image_height", 96),
                core.prefs.getInt("home_logo_image_radius", 0),
                core.prefs.getString("home_custom_css", ""));
    }

    /** A stale renderer result must not resurrect trust for a replaced view. */
    private void dropHomeTrust(WebView view) {
        core.trustedHomeViews.remove(view);
        core.customHomeViews.remove(view);
    }

    void verifyTrustedHome(final WebView view) {
        if (view == null || core.activityDestroyed || core.chrome().tabForView(view) == null) return;
        String probe = "(function(){var m=document.querySelector('meta[name=median-home-token]');return !!m&&m.content===" +
                JSONObject.quote(core.homeToken()) + ";})();";
        view.evaluateJavascript(probe, new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                try {
                    // The renderer may finish the probe after this tab was switched, frozen,
                    // or closed. Ignore that result instead of resurrecting a stale trusted view.
                    if (core.activityDestroyed || core.chrome().tabForView(view) == null) {
                        dropHomeTrust(view);
                        return;
                    }
                    if ("true".equals(value) && core.isHomeUrl(view.getUrl())) {
                        core.trustedHomeViews.add(view);
                        if (homePageConfig().customHtmlEnabled) core.customHomeViews.add(view);
                        else core.customHomeViews.remove(view);
                    } else {
                        dropHomeTrust(view);
                    }
                } catch (RuntimeException ignored) {
                    dropHomeTrust(view);
                }
            }
        });
    }

    void schedulePageEnhancements(final String url, final long sequence) {
        if (!core.isNetworkPage(url)) return;
        final WebView target = core.webView;
        final boolean ensureScripts = core.scriptStore != null && core.scriptStore.hasEnabledScripts();
        final String bridgeToken = target == null || core.scriptBridgeTokens.get(target) == null ? "" :
                core.scriptBridgeTokens.get(target);
        // Cosmetic CSS has its own document-scoped path; this worker only prepares userscripts.
        if (!ensureScripts) return;
        core.navigationExecutor.execute(new Runnable() {
            @Override public void run() {
                if (sequence != core.navigationSequence) return;
                try { Process.setThreadPriority(core.script().scriptThreadPriority()); } catch (RuntimeException ignored) {}
                StringBuilder start = new StringBuilder(4096);
                // A number of OEM providers advertise document-start support and accept a
                // registration, but occasionally fail to execute it. Every registered payload
                // sets a per-script page marker; this post-commit payload only runs missing
                // scripts, so working providers stay fast while broken providers recover.
                String startScripts = ensureScripts ? core.scriptStore.buildInjection(url, true, bridgeToken) : "";
                if (startScripts.length() > 0) start.append(startScripts);
                if (sequence != core.navigationSequence) return;
                final BrowserCore.PreparedInjection prepared = new BrowserCore.PreparedInjection(sequence, url, start.toString(),
                        ensureScripts ? core.scriptStore.buildInjection(url, false, bridgeToken) : "");
                core.uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (sequence != core.navigationSequence || core.webView == null) return;
                        core.preparedInjection = prepared;
                        if (core.pageCommitted) injectPreparedStart(sequence);
                        if (core.pageFinished) injectPreparedEnd(sequence);
                    }
                });
            }
        });
    }

    long advanceNavigationSequence() {
        long next = ++core.navigationSequence;
        if (core.navigationExecutor != null) core.navigationExecutor.getQueue().clear();
        return next;
    }

    void injectPreparedStart(long sequence) {
        BrowserCore.PreparedInjection prepared = core.preparedInjection;
        if (prepared == null || prepared.sequence != sequence || core.injectedStartSequence == sequence) return;
        core.injectedStartSequence = sequence;
        if (prepared.startScript.length() > 0) core.script().executeUserScriptPayload(prepared.startScript);
    }

    void injectPreparedEnd(final long sequence) {
        final BrowserCore.PreparedInjection prepared = core.preparedInjection;
        if (prepared == null || prepared.sequence != sequence || core.injectedEndSequence == sequence) return;
        core.injectedEndSequence = sequence;
        Runnable inject = new Runnable() {
            @Override public void run() {
                if (sequence == core.navigationSequence && prepared.endScript.length() > 0 && core.webView != null) {
                    core.script().executeUserScriptPayload(prepared.endScript);
                }
                if (sequence == core.navigationSequence) core.preparedInjection = null;
            }
        };
        if (BrowserCore.MODE_POWER_SAVE.equals(core.performanceMode)) core.uiHandler.postDelayed(inject, 160L); else inject.run();
    }

}
