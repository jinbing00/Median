// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Message;
import android.os.SystemClock;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.JsPromptResult;
import android.webkit.PermissionRequest;

import android.webkit.ValueCallback;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.Locale;
import android.content.pm.ActivityInfo;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;
import java.util.ArrayList;

/**
 * Everything a freshly constructed WebView needs before its first URL: settings, cookies,
 * document-start hooks, navigation guards and the client callbacks Android dispatches back into.
 * Behaviour shared by several callbacks lives in a named method so a fix lands in one place.
 */
final class WebViewSetupController {
    private final BrowserCore core;

    WebViewSetupController(BrowserCore core) {
        this.core = core;
    }

    /** Native renderer setup, guards and clients for one view. */
    void apply(WebView target) {
        applySettings(target);
        installGuards(target);
        installClients(target);
        installDownloadListener(target);
    }

    /** Settings, cookies and document-start hooks. Must run before any URL can load. */
    private void applySettings(WebView target) {
        core.initialNavigationGuards.put(target, new InitialNavigationGuard());
        core.navigationGestureGuards.put(target, new NavigationGestureGuard(
                ViewConfiguration.get(core).getScaledTouchSlop()));
        core.mainFrameNavigationContexts.put(target, new MainFrameNavigationContext());
        WebSettings settings = target.getSettings();
        WebViewPolicy.applySecureDefaults(settings, WebSettings.LOAD_DEFAULT);
        settings.setLoadsImagesAutomatically(true);
        settings.setLoadWithOverviewMode(false);
        settings.setUseWideViewPort(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        // target=_blank and user-gesture popups are promoted to real browser tabs.
        settings.setSupportMultipleWindows(true);
        settings.setTextZoom(100);
        String initialUserAgent = settings.getUserAgentString();
        String mobileUserAgent = WebViewPolicy.mobileUserAgent(initialUserAgent);
        core.mobileUserAgents.put(target, mobileUserAgent);
        applyDesktopMode(target, settings, initialUserAgent);
        applyPerformanceMode(target, settings);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(target, core.acceptThirdPartyCookies);
        // Configure the native renderer before any URL can be loaded. No page-wide JavaScript or
        // DOM traversal is involved in dark mode.
        applyDarkMode(target, settings);
        core.script().installDocumentStartUserScripts(target);
    }

    /** Edge navigation, long press and the renderer watchdog (API 29+ only). */
    private void installGuards(WebView target) {
        EdgeNavigationController.attach(target, new EdgeNavigationController.Callback() {
            @Override public void onTouchEvent(MotionEvent event) {
                // Tapping the page while the native home field is focused must dismiss
                // the IME. The WebView is unfocusable in this mode (so it cannot steal a
                // stray input connection), which also means it will not clear the native
                // field's focus on its own — do it explicitly here.
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    core.homeSearch().dismissKeyboardOnOutsideTouch();
                }
                core.nav().observeNavigationTouch(target, event);
                core.chrome().observeImmersiveTouch(target, event);
            }
            @Override public boolean isEnabled() { return core.edgeNavigationEnabled; }
            @Override public boolean canGoBack() { return target.canGoBack(); }
            @Override public boolean canGoForward() { return target.canGoForward(); }
            @Override public void goBack() {
                core.nav().goBackWebView(target);
                core.startup().scheduleRestoredHomeRepair(target);
            }
            @Override public void goForward() { core.nav().goForwardWebView(target); }
        });
        target.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View ignored) { return core.chrome().handleWebViewLongPress(target); }
        });

        if (Build.VERSION.SDK_INT >= 29) {
            RendererWatchdog.attach(target, core.getMainExecutor(), new RendererWatchdog.Callback() {
                @Override public void onUnresponsive(final WebView view, final RendererWatchdog.Terminator terminateRenderer) {
                    if (view == null || !core.unresponsiveWebViews.add(view)) return;
                    core.uiHandler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (!core.unresponsiveWebViews.remove(view) || core.isFinishing()) return;
                            if (!terminateRenderer.terminate()) {
                                try { view.stopLoading(); } catch (RuntimeException ignored) {}
                            }
                            core.toast("页面无响应，正在重启渲染器");
                        }
                    }, 4500L);
                }

                @Override public void onResponsive(WebView view) {
                    if (view != null) core.unresponsiveWebViews.remove(view);
                }
            });
        }
    }

    /** The navigation, resource, permission and window callbacks Chromium dispatches to. */
    private void installClients(WebView target) {
        target.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                core.navigationCoordinator().clearMainFrameRequest(view);
                if (core.adPickerSessions.containsKey(view)) {
                    core.navigationCoordinator().clearMainFrameNavigation(view);
                    return true;
                }
                // Check using the source document before destination settings replace its host.
                // Native touch state also protects providers using the legacy callback.
                if (core.nav().shouldBlockPageNavigation(view, url, false, false)) return true;
                core.navigationCoordinator().rememberAcceptedTouchNavigation(view, url, false, false);
                core.navigationCoordinator().rememberMainFrameNavigation(view, url);
                return finishUrlOverride(view, url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (core.adPickerSessions.containsKey(view)) {
                    core.navigationCoordinator().clearMainFrameNavigation(view);
                    return true;
                }
                if (request == null) return false;
                // Subframe navigation must never change the active page host or its
                // WebSettings. Doing so breaks SPA controls while scrolling still works.
                if (!request.isForMainFrame()) return false;
                core.navigationCoordinator().clearMainFrameRequest(view);
                String url = request.getUrl().toString();
                if (core.nav().shouldBlockPageNavigation(view, url, request.hasGesture(), request.isRedirect())) return true;
                core.navigationCoordinator().rememberAcceptedTouchNavigation(view, url, request.hasGesture(), request.isRedirect());
                core.navigationCoordinator().rememberMainFrameNavigation(view, url);
                return finishUrlOverride(view, url);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return core.nav().interceptRequest(view, url);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request == null) return null;
                return core.nav().interceptRequest(view, request);
            }

            @Override
            public void onLoadResource(WebView view, String url) {
                super.onLoadResource(view, url);
                // shouldInterceptRequest() already observes media candidates off the UI
                // thread. onLoadResource is a redundant UI-thread callback for every static
                // asset; scanning it here makes image/script-heavy pages compete with Chromium
                // for the frame budget. The explicit media probe still covers DOM/blob players
                // when the media center is opened.
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                // URL changes from pushState/replaceState keep this generation. A real main-frame
                // navigation advances it before cancelling requests from the outgoing document.
                core.script().advanceScriptDocumentGeneration(view);
                NavigationGestureGuard gestureGuard = core.navigationGestureGuards.get(view);
                String initiatingDocument = core.navigationCoordinator().protectedNavigationSourceDocument(view);
                long startedAt = SystemClock.uptimeMillis();
                // POST may skip override, and some providers start the page before the
                // request callback. Preserve a verified drag before replacing source state.
                if (gestureGuard != null && gestureGuard.hasRecentDrag(initiatingDocument, startedAt) &&
                        core.navigationCoordinator().navigationProtectionActive(core.navigationCoordinator().navigationSourceHost(view, initiatingDocument))) {
                    gestureGuard.onNavigationAccepted(initiatingDocument, url, true, false, startedAt);
                    core.navigationCoordinator().rememberMainFrameNavigation(view, url);
                }
                if (view == core.webView && !core.isHomeUrl(url)) core.homeSearch().hide();
                MainFrameNavigationContext navigationContext = core.mainFrameNavigationContexts.get(view);
                if (navigationContext != null) navigationContext.onPageStarted(url);
                if (gestureGuard != null) gestureGuard.onPageStarted(url);
                core.popupSourceDocuments.remove(view);
                core.navigationCoordinator().rememberNavigationSourceDocument(view, url);
                if (view == core.webView) core.chrome().showBrowserChrome(false);
                // A chooser belongs to the document that opened it. If that document
                // navigates before Android returns a result, never deliver the selected
                // URI to the replacement page.
                if (core.fileChooserCallback != null && core.fileChooserView == view) core.finishFileChooser(null);
                String startedHost = core.hostOf(url);
                core.nav().cacheFavicon(startedHost, favicon);
                core.startedPageUrls.put(view, core.navigationDocumentUrl(url));
                core.unresponsiveWebViews.remove(view);
                core.adPickerViews.remove(view);
                core.adPickerSessions.remove(view);
                if (core.isQrScannerUrl(url)) core.qrScannerViews.add(view); else core.qrScannerViews.remove(view);
                core.script().cancelScriptRequests(view);
                if (InternalNavigationPolicy.shouldClearHomeTrust(core.isHomeUrl(url), url)) {
                    core.trustedHomeViews.remove(view);
                    core.customHomeViews.remove(view);
                }
                boolean offline = core.navigationCoordinator().isOfflineUrl(url);
                if (offline) core.nav().prepareOfflineDestination(view, url);
                else if (core.isInternalBrowserUrl(url)) core.nav().prepareHomeDestination(view);
                else {
                    core.nav().applyPageAccessPolicy(view, url);
                    applySiteSettings(view, startedHost);
                    // POST and history/provider navigations can bypass shouldOverrideUrlLoading.
                    core.connectionHints.prepareNavigationConnections(url);
                    core.connectionHints.installConnectionHintScript(view, url, true);
                }
                core.chrome().updateTabForView(view, url, view.getTitle());
                core.cosmeticInjected.remove(view);
                if (url != null) rememberPageHost(view, startedHost);
                if (view != core.webView) return;
                // Cancel queued work from the previous document before arranging any early
                // cosmetic task for this one. The old ordering could enqueue the task and then
                // immediately clear it in advanceNavigationSequence().
                core.startup().advanceNavigationSequence();
                if (url != null) {
                    core.currentPageUrl = url;
                    core.currentPageHost = startedHost;
                    if (core.stagedCredential != null && !core.currentPageHost.equalsIgnoreCase(core.stagedCredential.host)) {
                        core.stagedCredential.clear();
                        core.stagedCredential = null;
                        core.stagedCredentialAt = 0L;
                    }
                    core.mediaSniffer.beginPage(url);
                }
                // Stop the previous document's terminal fade before the new page
                // starts reporting progress. Regular progress updates must not
                // cancel this animation on every callback.
                core.chrome().cancelViewAnimationIfRunning(core.progressBar);
                core.blockedAtPageStart = core.adBlock.getBlockedCount();
                if (view == core.webView && core.refreshButton != null) {
                    core.chrome().cancelViewAnimationIfRunning(core.refreshButton);
                    core.refreshButton.animate().rotationBy(180f).setDuration(core.reduceMotion() ? 100L : 220L).start();
                }
                core.pageCommitted = false;
                core.pageFinished = false;
                core.preparedInjection = null;
                core.startup().schedulePageEnhancements(url, core.navigationSequence);
                if (url != null && core.adPicker().isAdBlockActiveForHost(core.currentPageHost) &&
                        core.adBlock.requiresEarlyCosmetic(core.currentPageHost)) {
                    // Let document-start user scripts claim the navigation worker first; CSS
                    // construction remains off the UI thread and can follow in the same window.
                    core.nav().scheduleCosmeticInjection(view, core.currentPageHost);
                }
                core.requestChromeUpdate();
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                if (view == core.webView) core.inputCoordinator().unfreezeNavigationMargins();
                super.onPageCommitVisible(view, url);
                core.navigationCoordinator().retireMainFrameNavigation(view, url);
                String expectedDocument = core.startedPageUrls.get(view);
                if (expectedDocument != null && !expectedDocument.equals(core.navigationDocumentUrl(url))) return;
                NavigationGestureGuard gestureGuard = core.navigationGestureGuards.get(view);
                if (gestureGuard != null) gestureGuard.onNavigationCommitted(url);
                InitialNavigationGuard guard = core.initialNavigationGuards.get(view);
                if (guard != null && guard.acknowledge(url) && view == core.webView && core.startupNavigationAt != 0L)
                    core.nav().recordStartupNavigation("首航已提交", url);
                if (view != core.webView) return;
                core.pageCommitted = true;
                core.startup().injectPreparedStart(core.navigationSequence);
                // Cached rules compile independently of this callback. Only their network
                // refresh waits for the completed document's idle window.
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                core.navigationCoordinator().retireMainFrameNavigation(view, url);
                // History can restore the cached home document without onPageStarted. Its
                // last started URL then still belongs to the page we just left; authenticate
                // the restored document before that stale-callback guard returns.
                String settledUrl = view.getUrl() == null ? url : view.getUrl();
                if (core.isHomeUrl(settledUrl)) {
                    core.startup().verifyTrustedHome(view);
                    core.startup().applyHomeNightMode(view);
                }
                String expectedDocument = core.startedPageUrls.get(view);
                if (expectedDocument != null && !expectedDocument.equals(core.navigationDocumentUrl(url))) {
                    // Cached back restoration can omit onPageStarted. Re-apply the runtime
                    // palette instead of rebuilding the document into the back stack.
                    if (view == core.webView && (core.isHomeUrl(url) || core.isHomeUrl(view.getUrl())))
                        postStaleHomeRepair(view, true);
                    return;
                }
                NavigationGestureGuard gestureGuard = core.navigationGestureGuards.get(view);
                if (gestureGuard != null) gestureGuard.onNavigationCommitted(url);
                if (core.isHomeUrl(url) || core.isHomeUrl(settledUrl)) {
                    // Content-only repairs still rebuild a stale home document; the palette
                    // itself was already re-applied as a runtime paint state above.
                    if (view == core.webView && !core.startup().isHomeRenderCurrent(view)) {
                        postStaleHomeRepair(view, false);
                        return;
                    }
                }
                InitialNavigationGuard guard = core.initialNavigationGuards.get(view);
                if (guard != null && guard.acknowledge(settledUrl) && view == core.webView && core.startupNavigationAt != 0L)
                    core.nav().recordStartupNavigation("首航已完成", settledUrl);
                core.chrome().updateTabForView(view, settledUrl, view.getTitle());
                if (settledUrl != null) {
                    String finishedHost = core.hostOf(settledUrl);
                    rememberPageHost(view, finishedHost);
                    if (core.isNetworkPage(settledUrl) && core.adPicker().isAdBlockActiveForHost(finishedHost)) {
                        // An explicit site rule may already have been scheduled at page start.
                        // Keep that ticket for the same document so the CSS is built only once;
                        // generic subscription selectors still start at page finish.
                        boolean earlyCosmetic = core.adBlock.requiresEarlyCosmetic(finishedHost);
                        if (!earlyCosmetic || core.cosmeticInjected.get(view) == null) {
                            if (!earlyCosmetic) core.cosmeticInjected.remove(view);
                            core.nav().scheduleCosmeticInjection(view, finishedHost);
                        }
                    }
                }
                if (view != core.webView) return;
                if (settledUrl != null) {
                    core.currentPageUrl = settledUrl;
                    core.currentPageHost = core.hostOf(settledUrl);
                }
                core.pageFinished = true;
                core.pageCommitted = true;
                // onPageFinished can precede window load. The media scheduler verifies the
                // actual load end, then an idle/frame boundary, before wrapping fetch/XHR.
                core.media().scheduleLiveMediaCapture(view, settledUrl, core.navigationSequence);
                if (view == core.webView && core.isNetworkPage(settledUrl)) core.startup().scheduleDeferredStartupWork();
                core.connectionHints.collectConnectionHints(view, settledUrl, core.navigationSequence);
                if (core.refreshButton != null) core.refreshButton.animate().rotation(0f).setDuration(120L).start();
                core.startup().injectPreparedStart(core.navigationSequence);
                core.startup().injectPreparedEnd(core.navigationSequence);
                if (core.dataStore != null && !core.isInternalBrowserUrl(settledUrl))
                    core.dataStore.recordVisit(view.getTitle(), settledUrl);
                core.tabs().updateCurrentTab(settledUrl, view.getTitle());
                core.persistSession();
                core.requestChromeUpdate();
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                // pushState/replaceState can change the page identity without onPageStarted.
                // Keep this separate from startedPageUrls, which also guards page callbacks.
                if (url != null) core.navigationCoordinator().rememberNavigationSourceDocument(view, url);
                core.chrome().updateTabForView(view, url, view.getTitle());
                if (url != null) core.pageHosts.put(view, core.hostOf(url));
                // Cached history restoration may also skip onPageFinished. A URL alone does
                // not grant command access: the probe checks the document's private token.
                if (core.isHomeUrl(view.getUrl())) {
                    core.startup().verifyTrustedHome(view);
                    core.startup().applyHomeNightMode(view);
                }
                if (view != core.webView) return;
                String previousUrl = core.currentPageUrl;
                if (url != null) {
                    core.currentPageUrl = url;
                    core.currentPageHost = core.hostOf(url);
                }
                String historyUrl = url == null ? view.getUrl() : url;
                if ((core.isHomeUrl(historyUrl) || core.isHomeUrl(view.getUrl())) &&
                        !core.startup().isHomeRenderCurrent(view)) {
                    // History restoration may use the provider's cached document and skip
                    // onPageFinished. Rebuild only when the home content itself is stale.
                    postStaleHomeRepair(view, false);
                    return;
                }
                core.tabs().updateCurrentTab(url, view.getTitle());
                core.requestChromeUpdate();
            }

            public boolean onRenderProcessGone(final WebView view, android.webkit.RenderProcessGoneDetail detail) {
                // A renderer callback can arrive after a tab was closed or frozen. Such a
                // detached view must not tear down the surviving tab set during recovery.
                if (core.activityDestroyed || view == null || core.chrome().tabForView(view) == null) return true;
                if (!core.rendererRecoveryPending) {
                    core.rendererRecoveryPending = true;
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() { recoverFromRendererLoss(); }
                    });
                }
                return true;
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                if (view == core.webView && !core.activityDestroyed) {
                    core.toast("证书验证失败，已停止加载");
                    String failed = error == null ? core.currentPageUrl : error.getUrl();
                    String current = view.getUrl();
                    if (failed != null && current != null &&
                            core.sameCredentialDocument(failed, current) &&
                            core.hostOf(failed).equalsIgnoreCase(core.currentPageHost)) {
                        core.siteSettings().maybeOfferCompatibilityMode(failed, "主页面证书或 HTTPS 加载失败");
                    }
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame() && request.getUrl() != null)
                    core.navigationCoordinator().retireMainFrameNavigation(view, request.getUrl().toString());
                if (view == core.webView && request != null && request.isForMainFrame() &&
                        error != null && core.compatibilityRelevantError(error.getErrorCode())) {
                    String failed = request.getUrl() == null ? core.currentPageUrl : request.getUrl().toString();
                    String current = view.getUrl();
                    if (current != null && core.sameCredentialDocument(failed, current))
                        core.siteSettings().maybeOfferCompatibilityMode(failed, "主页面加载失败（" + error.getErrorCode() + "）");
                }
            }

            @Override
            public void onReceivedHttpAuthRequest(WebView view, final android.webkit.HttpAuthHandler handler, String host, String realm) {
                if (view != core.webView || handler == null) { if (handler != null) handler.cancel(); return; }
                final String expectedUrl = view.getUrl();
                final String expectedHost = host == null ? "" : host.toLowerCase(Locale.US);
                final EditText username = new EditText(core);
                username.setHint("用户名");
                username.setSingleLine(true);
                final EditText password = new EditText(core);
                password.setHint("密码");
                password.setSingleLine(true);
                password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                LinearLayout fields = new LinearLayout(core);
                fields.setOrientation(LinearLayout.VERTICAL);
                fields.setPadding(core.dp(18), 0, core.dp(18), 0);
                fields.addView(username);
                fields.addView(password);
                BrowserCore.DenyDialog deny = new BrowserCore.DenyDialog(handler, null);
                AlertDialog dialog = new AlertDialog.Builder(core).setTitle("网站身份验证")
                        .setMessage(host + (realm == null || realm.length() == 0 ? "" : " · " + realm)).setView(fields)
                        .setPositiveButton("登录", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dialog, int which) {
                                String current = view.getUrl();
                                if (core.activityDestroyed || view != core.webView || !core.sameCredentialDocument(expectedUrl, current) ||
                                        !expectedHost.equalsIgnoreCase(core.hostOf(current))) {
                                    handler.cancel();
                                    core.toast("页面已经变化，已取消身份验证");
                                    return;
                                }
                                handler.proceed(username.getText().toString(), password.getText().toString());
                            }
                        }).setNegativeButton("取消", deny).setOnCancelListener(deny).create();
                core.secureDialog(dialog);
                dialog.show();
            }
        });

        target.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (view == core.webView) {
                    // A queued or merely accepted navigation commonly reports exactly 10%.
                    // Crossing that boundary proves the main-frame load made forward progress.
                    InitialNavigationGuard guard = core.initialNavigationGuards.get(view);
                    if (newProgress > 10 && guard != null && !guard.isAcknowledged()) {
                        String url = view.getUrl();
                        if (guard.acknowledge(url) && core.startupNavigationAt != 0L)
                            core.nav().recordStartupNavigation("首航已响应", url);
                    }
                    core.scheduleProgressUpdate(newProgress);
                }
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                core.chrome().updateTabForView(view, view.getUrl(), title);
                if (view == core.webView) core.requestChromeUpdate();
            }

            @Override
            public void onReceivedIcon(WebView view, android.graphics.Bitmap icon) {
                core.nav().cacheFavicon(core.hostOf(view == null ? null : view.getUrl()), icon);
            }

            @Override
            public boolean onJsPrompt(final WebView view, String url, String message,
                                      final String defaultValue, JsPromptResult result) {
                if (core.qr().handleQrScannerPrompt(view, message, defaultValue, result)) return true;
                if (core.adPicker().handleAdPickerPrompt(view, message, defaultValue, result)) return true;
                if (message != null && (message.startsWith("__MEDIAN_CREDENTIAL__") ||
                        message.startsWith("__MEDIAN_AUTOFILL__"))) {
                    // Legacy page-controlled password markers are inert. Do not parse them or
                    // let them reach Chromium's prompt UI.
                    if (result != null) result.confirm("");
                    return true;
                }
                if (core.homeToken != null && core.homeToken.equals(message)) {
                    boolean accepted = result != null && view == core.webView && core.isHomeUrl(view.getUrl()) &&
                            core.trustedHomeViews.contains(view) && !core.customHomeViews.contains(view) &&
                            defaultValue != null && defaultValue.startsWith("median://");
                    if (result != null) result.confirm("");
                    if (accepted) view.post(new Runnable() {
                        @Override public void run() {
                            if (core.activityDestroyed || view != core.webView || !core.isHomeUrl(view.getUrl()) ||
                                    !core.trustedHomeViews.contains(view) || core.customHomeViews.contains(view)) return;
                            core.nav().handleNavigation(view, defaultValue);
                        }
                    });
                    return true;
                }
                if (core.script().handleScriptBridgePrompt(view, url, message, result)) return true;
                return super.onJsPrompt(view, url, message, defaultValue, result);
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (target != core.webView) { callback.onCustomViewHidden(); return; }
                enterFullscreen(view, callback);
            }

            @Override
            public void onHideCustomView() {
                if (target == core.webView) exitFullscreen();
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                core.permissions().handleWebPermissionRequest(target, request);
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest request) {
                if (request != null && request == core.pendingPermissionRequest) {
                    core.pendingPermissionRequest = null;
                    core.pendingWebPermissionResources = null;
                    core.pendingPermissionView = null;
                    core.pendingPermissionOrigin = null;
                }
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                core.permissions().handleGeolocationRequest(target, origin, callback);
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                if (core.adPickerSessions.containsKey(view)) return false;
                SiteSettingsStore.SiteSettings site = core.siteSettingsStore == null
                        ? new SiteSettingsStore.SiteSettings() : core.siteSettingsStore.forHost(core.chrome().pageHostFor(view));
                int popups = site.get(SiteSettingsStore.POPUPS);
                if (popups == SiteSettingsStore.BLOCK || (!isUserGesture && popups != SiteSettingsStore.ALLOW) ||
                        resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) return false;
                // A drag is not an intentional request for a new window. Explicit per-site
                // ALLOW continues to permit automatic popups as the user requested.
                NavigationGestureGuard gestureGuard = core.navigationGestureGuards.get(view);
                String sourceDocument = core.navigationCoordinator().navigationSourceDocument(view);
                if (popups != SiteSettingsStore.ALLOW && isUserGesture &&
                        core.navigationCoordinator().navigationProtectionActive(core.navigationCoordinator().navigationSourceHost(view, sourceDocument)) &&
                        gestureGuard != null && gestureGuard.hasRecentDrag(sourceDocument, SystemClock.uptimeMillis())) return false;
                if (core.tabs().list.size() >= core.MAX_TABS) {
                    if (isUserGesture) core.toast("标签页已达到 " + core.MAX_TABS + " 个上限");
                    return false;
                }
                BrowserCore.BrowserTab tab = new BrowserCore.BrowserTab();
                WebView popup = core.chrome().createConfiguredWebView();
                if (sourceDocument.length() > 0) core.popupSourceDocuments.put(popup, sourceDocument);
                core.chrome().bindWebViewToTab(tab, popup);
                tab.lastActiveAt = SystemClock.uptimeMillis();
                core.tabs().list.add(tab);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popup);
                resultMsg.sendToTarget();
                core.tabs().activateTab(core.tabs().list.size() - 1);
                return true;
            }

            @Override
            public void onCloseWindow(WebView window) {
                BrowserCore.BrowserTab tab = core.chrome().tabForView(window);
                if (tab == null) return;
                int index = core.tabs().list.indexOf(tab);
                if (index == core.tabs().activeIndex) {
                    core.tabs().closeCurrentTab();
                } else if (index >= 0) {
                    core.tabs().list.remove(index);
                    core.tabs().destroyTabView(tab, false);
                    if (index < core.tabs().activeIndex) core.tabs().activeIndex--;
                    core.renderedTabCount = null;
                    core.persistSession();
                    core.requestChromeUpdate();
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (view != core.webView) {
                    try { if (callback != null) callback.onReceiveValue(null); } catch (RuntimeException ignored) {}
                    return true;
                }
                core.finishFileChooser(null);
                core.fileChooserCallback = callback;
                core.fileChooserView = view;
                core.fileChooserDocumentUrl = core.navigationDocumentUrl(view.getUrl());
                Intent intent;
                try {
                    intent = params.createIntent();
                } catch (Exception e) {
                    intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                }
                try {
                    core.startActivityForResult(intent, core.FILE_CHOOSER_REQUEST);
                    return true;
                } catch (Exception e) {
                    core.finishFileChooser(null);
                    core.toast("没有可用的文件选择器");
                    return true;
                }
            }
        });
    }

    /** A ".user.js" link installs instead of landing in the download centre. */
    private void installDownloadListener(WebView target) {
        target.setDownloadListener(new DownloadListener() {
            @Override public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                                  String mimetype, long contentLength) {
                if (core.adPickerSessions.containsKey(target)) return;
                if (core.script().looksLikeUserScript(url)) {
                    core.script().installScriptFromUrl(url);
                    return;
                }
                core.downloads().enqueueDownload(target, url, userAgent, contentDisposition, mimetype, contentLength);
            }
        });
    }

    /**
     * History restores and cached documents can surface a home document whose runtime palette
     * no longer matches the app theme. Re-apply the palette off the current frame; rebuild the
     * document only when its content is stale.
     *
     * <p>{@code themeOnly} keeps the narrower trigger used by the replaced-document branch, where
     * the page callback itself already ran for a document we no longer trust.
     */
    private void postStaleHomeRepair(final WebView view, final boolean themeOnly) {
        view.post(new Runnable() {
            @Override public void run() {
                if (core.activityDestroyed || core.webView != view ||
                        !core.isHomeUrl(core.currentPageUrl) || !core.isHomeUrl(view.getUrl())) return;
                core.startup().applyHomeNightMode(view);
                if (!themeOnly && !core.startup().isHomeRenderCurrent(view)) core.startup().showHome(true);
            }
        });
    }

    /** The host of the document a view currently shows, and whether blocking is armed for it. */
    private void rememberPageHost(WebView view, String host) {
        core.pageHosts.put(view, host);
        core.adBlockActiveByView.put(view, Boolean.valueOf(core.adPicker().isAdBlockActiveForHost(host)));
    }

    /** Only the live tab owns page state; background views load without touching the chrome. */
    private boolean finishUrlOverride(WebView view, String url) {
        if (view != core.webView) return false;
        if (core.isNetworkPage(url)) {
            core.nav().prepareNetworkDestination(view, url);
            core.nav().watchInitialNetworkNavigation(view, url);
        }
        return core.nav().handleNavigation(view, url);
    }

    // ---- WebView lifecycle & policy (moved from BrowserCore, B12) ----

    void recoverFromRendererLoss() {
        if (core.activityDestroyed || core.isFinishing() || core.webContainer == null) {
            core.rendererRecoveryPending = false;
            return;
        }
        // Renderer loss invalidates every pending page enhancement. Advance the generation
        // before replacing views so work queued for the dead renderer cannot target its replacement.
        core.startup().advanceNavigationSequence();
        core.preparedInjection = null;
        String reloadUrl = core.currentPageUrl;
        if (reloadUrl == null || reloadUrl.length() == 0) reloadUrl = BrowserCore.HOME_URL;
        if (core.customView != null) exitFullscreen();
        ArrayList<WebView> affected = new ArrayList<WebView>();
        for (BrowserCore.BrowserTab tab : core.tabs().list) {
            if (tab.liveView != null && !affected.contains(tab.liveView)) {
                core.chrome().updateTabForView(tab.liveView, tab.liveView.getUrl(), tab.liveView.getTitle());
                affected.add(tab.liveView);
            }
            tab.liveView = null;
            tab.state = null;
        }
        for (WebView view : affected) destroyWebView(view);

        BrowserCore.BrowserTab active = core.tabs().activeIndex >= 0 && core.tabs().activeIndex < core.tabs().list.size() ? core.tabs().list.get(core.tabs().activeIndex) : null;
        core.webView = core.chrome().createConfiguredWebView();
        applyPerformanceMode(core.webView);
        if (active != null) {
            core.chrome().bindWebViewToTab(active, core.webView);
            active.lastActiveAt = SystemClock.uptimeMillis();
        }
        core.webContainer.removeAllViews();
        core.webContainer.addView(core.webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (core.activityResumed) core.webView.onResume();
        core.currentPageUrl = reloadUrl;
        core.currentPageHost = core.hostOf(reloadUrl);
        core.pageHosts.put(core.webView, core.currentPageHost);
        core.adBlockActiveByView.put(core.webView, Boolean.valueOf(core.adPicker().isAdBlockActiveForHost(core.currentPageHost)));
        core.rendererRecoveryPending = false;
        if (core.isHomeUrl(reloadUrl)) core.startup().showHome();
        else if (core.isQrScannerUrl(reloadUrl)) core.qr().showQrScannerPage();
        else core.nav().loadNetworkUrl(core.webView, reloadUrl);
        core.requestChromeUpdate();
        core.toast("网页渲染进程已恢复");
    }

    protected void destroyWebView(WebView view) {
        if (view == null) return;
        core.initialNavigationGuards.remove(view);
        core.navigationGestureGuards.remove(view);
        core.navigationSourceDocuments.remove(view);
        core.mainFrameNavigationContexts.remove(view);
        core.popupSourceDocuments.remove(view);
        core.startedPageUrls.remove(view);
        core.unresponsiveWebViews.remove(view);
        core.scriptTabIds.remove(view);
        core.scriptDocumentGenerations.remove(view);
        core.script().removeDocumentStartUserScripts(view);
        core.connectionHints.removeConnectionHintScript(view);
        core.pageHosts.remove(view);
        core.adBlockActiveByView.remove(view);
        core.mobileUserAgents.remove(view);
        core.appliedSiteSettings.remove(view);
        core.cosmeticInjected.remove(view);
        core.trustedHomeViews.remove(view);
        core.customHomeViews.remove(view);
        core.adPickerViews.remove(view);
        core.adPickerSessions.remove(view);
        core.qrScannerViews.remove(view);
        core.renderedHomeKeys.remove(view);
        try { view.stopLoading(); } catch (RuntimeException ignored) {}
        try { view.onPause(); } catch (RuntimeException ignored) {}
        view.setOnTouchListener(null);
        view.setOnLongClickListener(null);
        view.setDownloadListener(null);
        if (Build.VERSION.SDK_INT >= 29) {
            RendererWatchdog.detach(view);
        }
        view.setWebChromeClient(null);
        view.setWebViewClient(null);
        view.destroy();
    }

    void enterFullscreen(View view, WebChromeClient.CustomViewCallback callback) {
        if (core.customView != null) {
            callback.onCustomViewHidden();
            return;
        }
        core.customView = view;
        core.customViewCallback = callback;
        // 全部固定竖屏：不再记录/恢复进入全屏前的方向
        // previousOrientation = getRequestedOrientation();
        core.previousSystemUi = core.getWindow().getDecorView().getSystemUiVisibility();
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        core.browserChrome.setVisibility(View.GONE);
        core.rootFrame.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        view.requestFocus(View.FOCUS_DOWN);
        core.getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        core.chrome().setImmersiveSystemBars(true);
        core.rootFrame.requestApplyInsets();
        // 全部固定竖屏：全屏视频也保持竖屏，不再强制横屏
        // setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        core.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }

    protected void exitFullscreen() {
        if (core.customView == null) return;
        core.rootFrame.removeView(core.customView);
        core.customView = null;
        core.browserChrome.setVisibility(View.VISIBLE);
        core.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        core.getWindow().getDecorView().setSystemUiVisibility(core.previousSystemUi);
        core.chrome().setImmersiveSystemBars(core.chromeHiddenByScroll);
        core.rootFrame.requestApplyInsets();
        // 全部固定竖屏：退出全屏无需恢复方向，继续保持竖屏
        // setRequestedOrientation(previousOrientation);
        core.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        if (core.customViewCallback != null) core.customViewCallback.onCustomViewHidden();
        core.customViewCallback = null;
        core.chrome().resetWebViewTransform(core.webView);
        if (core.webView != null) core.webView.requestFocus(View.FOCUS_DOWN);
    }

    protected void applyPerformanceMode() {
        for (BrowserCore.BrowserTab tab : core.tabs().list) if (tab.liveView != null) applyPerformanceMode(tab.liveView);
        core.tabs().enforceHotWebViewLimit();
    }

    protected void applyPerformanceMode(WebView target) {
        if (target == null) return;
        applyPerformanceMode(target, target.getSettings());
    }

    protected void applyPerformanceMode(WebView target, WebSettings settings) {
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);

        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        // Chromium rasterizes visible content on demand. Hidden hot tabs().list do not need
        // pre-rasterized tiles competing with the active page for memory and GPU work.
        settings.setOffscreenPreRaster(false);
        settings.setLoadsImagesAutomatically(true);

        try {
            // Only the visible renderer stays IMPORTANT. Hot background tabs().list remain
            // restorable but cannot compete at the same OOM/CPU scheduling class.
            boolean active = target == core.webView;
            target.setRendererPriorityPolicy(active ? WebView.RENDERER_PRIORITY_IMPORTANT : WebView.RENDERER_PRIORITY_BOUND, !active);
        } catch (RuntimeException ignored) {
        }
    }

    void applyDesktopMode() {
        for (BrowserCore.BrowserTab tab : core.tabs().list) if (tab.liveView != null) applyDesktopMode(tab.liveView);
    }

    void applyDesktopMode(WebView target) {
        if (target == null) return;
        applyDesktopMode(target, target.getSettings());
    }

    void applyDesktopMode(WebView target, WebSettings settings) {
        applyDesktopMode(target, settings, settings.getUserAgentString());
    }

    void applyDesktopMode(WebView target, WebSettings settings, String currentUserAgent) {
        SiteSettingsStore.SiteSettings site = core.siteSettingsStore == null ? new SiteSettingsStore.SiteSettings() : core.siteSettingsStore.forHost(core.chrome().pageHostFor(target));
        int desktop = site.get(SiteSettingsStore.DESKTOP);
        boolean enabled = desktop == SiteSettingsStore.ALLOW || (desktop == SiteSettingsStore.INHERIT && core.desktopMode);
        String mobile = core.mobileUserAgents.get(target);
        if (mobile == null || mobile.length() == 0) {
            mobile = WebViewPolicy.mobileUserAgent(currentUserAgent);
            core.mobileUserAgents.put(target, mobile);
        }
        String desiredUserAgent = mobile;
        if (enabled) {
            desiredUserAgent = desktopUserAgent(mobile);
            settings.setUseWideViewPort(true);
            settings.setLoadWithOverviewMode(true);
        } else {
            settings.setUseWideViewPort(false);
            settings.setLoadWithOverviewMode(false);
        }
        if (!desiredUserAgent.equals(currentUserAgent)) settings.setUserAgentString(desiredUserAgent);
    }

    String desktopUserAgent(String mobile) {
        String chrome = "Chrome/120.0.0.0";
        int start = mobile == null ? -1 : mobile.indexOf("Chrome/");
        if (start >= 0) {
            int end = mobile.indexOf(' ', start);
            chrome = mobile.substring(start, end < 0 ? mobile.length() : end);
        }
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " + chrome + " Safari/537.36";
    }

    void applySiteSettings(WebView target, String host) {
        if (target == null) return;
        String normalized = host == null ? "" : host;
        core.pageHosts.put(target, normalized);
        if (target == core.webView) core.currentPageHost = normalized;
        core.adBlockActiveByView.put(target, Boolean.valueOf(core.adPicker().isAdBlockActiveForHost(normalized)));
        SiteSettingsStore.SiteSettings site = core.siteSettingsStore == null ? new SiteSettingsStore.SiteSettings() : core.siteSettingsStore.forHost(normalized);
        String configKey = normalized + '|' + site.packedStates() +
                '|' + core.desktopMode + '|' + core.nightMode + '|' + core.acceptThirdPartyCookies;
        if (configKey.equals(core.appliedSiteSettings.get(target))) return;
        WebSettings settings = target.getSettings();
        boolean compatibility = site.compatibilityMode();
        settings.setMixedContentMode(compatibility ? WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE : WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        int javascript = site.get(SiteSettingsStore.JAVASCRIPT);
        int images = site.get(SiteSettingsStore.IMAGES);
        int popups = site.get(SiteSettingsStore.POPUPS);
        int autoplay = site.get(SiteSettingsStore.AUTOPLAY);
        int thirdPartyCookies = site.get(SiteSettingsStore.THIRD_PARTY_COOKIES);
        settings.setJavaScriptEnabled(javascript != SiteSettingsStore.BLOCK);
        settings.setLoadsImagesAutomatically(images != SiteSettingsStore.BLOCK);
        settings.setBlockNetworkImage(images == SiteSettingsStore.BLOCK);
        settings.setTextZoom(site.textZoom());
        settings.setSupportMultipleWindows(compatibility || popups != SiteSettingsStore.BLOCK);
        settings.setJavaScriptCanOpenWindowsAutomatically(popups == SiteSettingsStore.ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(autoplay != SiteSettingsStore.ALLOW);
        boolean allowThirdParty = compatibility || thirdPartyCookies == SiteSettingsStore.ALLOW ||
                (thirdPartyCookies == SiteSettingsStore.INHERIT && core.acceptThirdPartyCookies);
        CookieManager.getInstance().setAcceptThirdPartyCookies(target, allowThirdParty);
        applyDesktopMode(target, settings);
        applyDarkMode(target, settings);
        core.appliedSiteSettings.put(target, configKey);
    }

    boolean shouldCleanTracking(String host) {
        SiteSettingsStore.SiteSettings site = core.siteSettingsStore == null ? null : core.siteSettingsStore.forHost(host);
        if (site != null && site.compatibilityMode()) return false;
        int tracking = site == null ? SiteSettingsStore.INHERIT : site.get(SiteSettingsStore.TRACKING_PROTECTION);
        return tracking == SiteSettingsStore.ALLOW ||
                (tracking == SiteSettingsStore.INHERIT && core.cleanTrackingParameters);
    }

    void applyCookiePolicyToAll() {
        for (BrowserCore.BrowserTab tab : core.tabs().list) {
            if (tab.liveView == null) continue;
            core.appliedSiteSettings.remove(tab.liveView);
            applySiteSettings(tab.liveView, core.chrome().pageHostFor(tab.liveView));
        }
        core.scheduleCookieFlush();
    }

    protected void applyDarkMode(WebView target) {
        if (target == null) return;
        applyDarkMode(target, target.getSettings());
    }

    protected void applyDarkMode(WebView target, WebSettings settings) {
        boolean enabled = darkModeEnabled(target);
        target.setBackgroundColor(enabled ? BrowserCore.DARK_WEB : BrowserCore.WHITE);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            try {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, enabled);
            } catch (RuntimeException ignored) {
            }
        }
        // Android 10-12 WebView builds commonly expose the support-library feature flag but
        // still implement darkening through the platform Force Dark API. Explicitly clear the
        // flag on every transition too; otherwise a site-level light override can remain dark.
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                settings.setForceDark(enabled ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
            } catch (RuntimeException ignored) {
            }
        }
        target.postInvalidateOnAnimation();
    }

    boolean darkModeEnabled(WebView target) {
        String host = core.chrome().pageHostFor(target);
        SiteSettingsStore.SiteSettings site = core.siteSettingsStore == null
                ? new SiteSettingsStore.SiteSettings() : core.siteSettingsStore.forHost(host);
        int dark = site.get(SiteSettingsStore.DARK);
        boolean enabled = dark == SiteSettingsStore.ALLOW || (dark == SiteSettingsStore.INHERIT && core.nightMode);
        return enabled && !core.isInternalBrowserUrl(target == null ? null : target.getUrl());
    }

    boolean isMediaCompatibilityHost(String host) {
        if (host == null) return false;
        String value = host.toLowerCase(Locale.US);
        return value.equals("youtube.com") || value.endsWith(".youtube.com") || value.equals("youtu.be") ||
                value.equals("youtube-nocookie.com") || value.endsWith(".youtube-nocookie.com");
    }

}
