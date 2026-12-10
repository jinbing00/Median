// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;
import androidx.webkit.WebViewNavigationWarmupCompat;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

/** Owns request interception, navigation policy and network URL loading. */
final class NavigationRequestController {
    private final BrowserCore core;

    NavigationRequestController(BrowserCore core) {
        this.core = core;
    }

    WebResourceResponse interceptRequest(WebView source, String requestUrl) {
        Uri uri = null;
        try { uri = Uri.parse(requestUrl); } catch (RuntimeException ignored) {}
        return interceptSimpleRequest(source, uri, requestUrl);
    }

    WebResourceResponse interceptRequest(WebView source, Uri requestUri) {
        return interceptSimpleRequest(source, requestUri,
                requestUri == null ? null : requestUri.toString());
    }

    private WebResourceResponse interceptSimpleRequest(WebView source, Uri uri, String rawUrl) {
        WebResourceResponse homeAsset = interceptHomeAsset(source, uri);
        if (homeAsset != null) return homeAsset;
        String pageHost = core.chrome().pageHostFor(source);
        if (cachedAdBlockActive(source, pageHost) &&
                (uri == null ? core.adBlock.shouldBlock(rawUrl, pageHost) : core.adBlock.shouldBlock(uri, pageHost))) {
            return blockedResponse();
        }
        core.media().observeMediaIfLikely(source, uri, "", pageHost);
        return null;
    }

    WebResourceResponse interceptRequest(WebView source, WebResourceRequest request) {
        Uri requestUri = request.getUrl();
        boolean mainFrame = request.isForMainFrame();
        WebResourceResponse homeAsset = interceptHomeAsset(source, requestUri);
        if (homeAsset != null) return homeAsset;
        if (core.customHomeViews.contains(source) && !mainFrame && requestUri != null &&
                ("http".equalsIgnoreCase(requestUri.getScheme()) || "https".equalsIgnoreCase(requestUri.getScheme())) &&
                !"median.invalid".equalsIgnoreCase(requestUri.getHost())) return blockedResponse();
        String pageHost = core.chrome().pageHostFor(source);
        // The context only applies to the main-frame request that starts a navigation. Avoid
        // taking its synchronized lock for every image/script/font/subframe callback; busy pages
        // can dispatch hundreds of those while the navigation ticket remains untouched.
        MainFrameNavigationContext navigationContext = mainFrame ? core.mainFrameNavigationContexts.get(source) : null;
        MainFrameNavigationContext.Snapshot initiating = mainFrame &&
                navigationContext != null && requestUri != null
                ? navigationContext.take(requestUri.toString(), true) : null;
        NavigationGestureGuard gestureGuard = mainFrame ? core.navigationGestureGuards.get(source) : null;
        // Request callbacks run off the UI thread. Read only cached source state here;
        // WebView.getUrl() is forbidden and destination settings may already be applied.
        String sourceDocument = "";
        long requestAt = mainFrame ? SystemClock.uptimeMillis() : 0L;
        if (mainFrame) {
            sourceDocument = core.popupSourceDocuments.get(source);
            if (sourceDocument == null || sourceDocument.length() == 0)
                sourceDocument = core.navigationSourceDocuments.get(source);
            if (sourceDocument == null) sourceDocument = "";
            if (gestureGuard != null)
                sourceDocument = gestureGuard.navigationSourceDocument(sourceDocument, requestAt);
        }
        String sourceHost = mainFrame ? core.hostOf(sourceDocument) : "";
        String ruleHost = initiating != null ? initiating.sourceHost :
                mainFrame && sourceHost.length() > 0 ? sourceHost : pageHost;
        boolean adBlockActive = initiating != null ? initiating.protectionEnabled && core.adBlockEnabled :
                mainFrame && sourceHost.length() > 0 ? core.navigationCoordinator().navigationProtectionActive(sourceHost) :
                        cachedAdBlockActive(source, pageHost);
        // Request.getRequestHeaders() crosses the WebView provider boundary. Read it for rules
        // that need resource type and for a narrow set of extensionless media endpoints. The
        // performance preset never changes blocking or navigation protection.
        boolean readAccept = shouldReadAcceptHeader(requestUri, mainFrame);
        // Only extensionless media header probes need URL classification before blocking.
        // Reuse that result after blocking; ordinary static assets are scanned just once and
        // blocked assets never pay for optional media discovery.
        boolean mediaUrlClassified = source == core.webView && !mainFrame && requestUri != null && readAccept;
        boolean inspectMedia = mediaUrlClassified && MediaResourceSniffer.isLikelyMediaRequest(
                requestUri.getEncodedPath(), requestUri.getEncodedQuery(), "");
        boolean mediaHeaderNeeded = mediaUrlClassified && MediaResourceSniffer.shouldProbeMediaHeaders(
                requestUri.getEncodedPath(), requestUri.getEncodedQuery(), inspectMedia);
        boolean needHeaders = mainFrame ||
                (adBlockActive && core.adBlock.requiresRequestHeaders() && readAccept) ||
                mediaHeaderNeeded;
        Map<String, String> requestHeaders = needHeaders ? request.getRequestHeaders() : null;
        String accept = readAccept ? requestHeader(requestHeaders, "Accept") : "";
        if (adBlockActive && core.adBlock.shouldBlock(requestUri, ruleHost, accept, mainFrame)) {
            boolean preserveDocument = mainFrame && gestureGuard != null && requestUri != null &&
                    gestureGuard.shouldBlockNavigation(sourceDocument, requestUri.toString(), request.hasGesture(),
                            request.isRedirect(), requestAt);
            if (preserveDocument)
                gestureGuard.onNavigationBlocked(sourceDocument, requestUri.toString(), requestAt);
            return preserveDocument ? blockedNavigationResponse() : blockedResponse();
        }
        if (mainFrame && adBlockActive && gestureGuard != null && requestUri != null) {
            String targetUrl = requestUri.toString();
            if (gestureGuard.shouldBlockNavigation(sourceDocument, targetUrl, request.hasGesture(),
                    request.isRedirect(), requestAt) &&
                    !core.adBlock.isExplicitlyAllowed(requestUri, ruleHost, "text/html", true)) {
                gestureGuard.onNavigationBlocked(sourceDocument, targetUrl, requestAt);
                return blockedNavigationResponse();
            }
            gestureGuard.onNavigationAccepted(sourceDocument, targetUrl, request.hasGesture(),
                    request.isRedirect(), requestAt);
        }
        if (source == core.webView && requestUri != null) {
            if (!mediaUrlClassified) inspectMedia = MediaResourceSniffer.isLikelyMediaRequest(
                    requestUri.getEncodedPath(), requestUri.getEncodedQuery(), "");
            String mediaHint = core.media().mediaRequestHint(requestHeaders, accept);
            if (inspectMedia || MediaResourceSniffer.isMediaMimeHint(mediaHint))
                core.media().observeMediaCandidate(source, requestUri, mediaHint, pageHost);
        }
        return null;
    }

    boolean cachedAdBlockActive(WebView source, String pageHost) {
        if (source == null) return core.adPicker().isAdBlockActiveForHost(pageHost);
        Boolean cached = core.adBlockActiveByView.get(source);
        if (cached != null) return cached.booleanValue();
        boolean active = core.adPicker().isAdBlockActiveForHost(pageHost);
        core.adBlockActiveByView.put(source, Boolean.valueOf(active));
        return active;
    }

    static String requestHeader(Map<String, String> headers, String wanted) {
        if (headers == null || headers.size() == 0) return "";
        String exact = headers.get(wanted);
        if (exact != null) return exact;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (wanted.equalsIgnoreCase(entry.getKey())) return entry.getValue() == null ? "" : entry.getValue();
        }
        return "";
    }

    static boolean shouldReadAcceptHeader(Uri uri, boolean mainFrame) {
        if (mainFrame) return true;
        if (uri == null) return false;
        // Keep this request-interception filter allocation-free for the common static assets.
        // Encoded paths are sufficient for suffix classification and avoid Uri's decode step.
        String path = uri.getEncodedPath();
        if (path == null) return true;
        return !(endsWithIgnoreCase(path, ".png") || endsWithIgnoreCase(path, ".jpg") ||
                endsWithIgnoreCase(path, ".jpeg") || endsWithIgnoreCase(path, ".gif") ||
                endsWithIgnoreCase(path, ".webp") || endsWithIgnoreCase(path, ".svg") ||
                endsWithIgnoreCase(path, ".avif") || endsWithIgnoreCase(path, ".css") ||
                endsWithIgnoreCase(path, ".js") || endsWithIgnoreCase(path, ".mjs") ||
                endsWithIgnoreCase(path, ".woff") || endsWithIgnoreCase(path, ".woff2") ||
                endsWithIgnoreCase(path, ".ttf") || endsWithIgnoreCase(path, ".otf") ||
                endsWithIgnoreCase(path, ".ico") || endsWithIgnoreCase(path, ".json") ||
                endsWithIgnoreCase(path, ".xml") || endsWithIgnoreCase(path, ".rss") ||
                endsWithIgnoreCase(path, ".atom") || endsWithIgnoreCase(path, ".html") ||
                endsWithIgnoreCase(path, ".htm") || endsWithIgnoreCase(path, ".mp4") ||
                endsWithIgnoreCase(path, ".webm") || endsWithIgnoreCase(path, ".m3u8") ||
                endsWithIgnoreCase(path, ".mpd") || endsWithIgnoreCase(path, ".mp3") ||
                endsWithIgnoreCase(path, ".m4a") || endsWithIgnoreCase(path, ".aac") ||
                endsWithIgnoreCase(path, ".ogg") || endsWithIgnoreCase(path, ".opus") ||
                endsWithIgnoreCase(path, ".wav") || endsWithIgnoreCase(path, ".m4s") ||
                endsWithIgnoreCase(path, ".ts"));
    }

    static boolean endsWithIgnoreCase(String value, String suffix) {
        int start = value.length() - suffix.length();
        return start >= 0 && value.regionMatches(true, start, suffix, 0, suffix.length());
    }

    void cacheFavicon(final String host, android.graphics.Bitmap icon) {
        if (icon == null || host == null || host.length() == 0 || core.favicons == null ||
                core.scriptNetworkExecutor == null || core.scriptNetworkExecutor.isShutdown()) return;
        final android.graphics.Bitmap copy;
        try { copy = icon.copy(android.graphics.Bitmap.Config.ARGB_8888, false); }
        catch (RuntimeException error) { return; }
        if (!core.executeTask(core.scriptNetworkExecutor, new Runnable() {
            @Override public void run() {
                boolean stored = false;
                try {
                    // File metadata checks can block on cold storage; keep them off the UI
                    // callback that receives the page favicon.
                    if (!core.activityDestroyed && !core.favicons.has(host)) stored = core.favicons.put(host, copy);
                } finally { copy.recycle(); }
                if (stored && !core.activityDestroyed) core.uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!core.activityDestroyed && core.webView != null && core.isHomeUrl(core.webView.getUrl()))
                            core.startup().refreshHomeFavicon(core.webView, host);
                    }
                });
            }
        })) {
            copy.recycle();
        }
    }

    WebResourceResponse interceptHomeAsset(WebView source, Uri uri) {
        if (source == null || uri == null || !core.trustedHomeViews.contains(source) ||
                !"https".equalsIgnoreCase(uri.getScheme()) || !"median.invalid".equalsIgnoreCase(uri.getHost())) return null;
        if ("/home-custom".equals(uri.getPath())) {
            if (!core.customHomeViews.contains(source)) return blockedResponse();
            String html = core.prefs == null ? "" : core.prefs.getString("home_custom_html", "");
            if (!CustomHomeHtml.valid(html)) return blockedResponse();
            byte[] data = CustomHomeHtml.document(html).getBytes(StandardCharsets.UTF_8);
            return new WebResourceResponse("text/html", "UTF-8", new ByteArrayInputStream(data));
        }
        if ("/favicon".equals(uri.getPath())) {
            InputStream input = core.favicons == null ? null : core.favicons.open(uri.getQueryParameter("host"));
            if (input == null) return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                    Collections.<String, String>emptyMap(), new ByteArrayInputStream(BrowserCore.EMPTY_RESPONSE));
            return new WebResourceResponse("image/png", null, input);
        }
        if (core.homeImages == null) return blockedResponse();
        HomeImageStore.Kind kind;
        if ("/home-wallpaper".equals(uri.getPath())) kind = HomeImageStore.Kind.WALLPAPER;
        else if ("/home-logo".equals(uri.getPath())) kind = HomeImageStore.Kind.LOGO;
        else return null;
        try {
            InputStream input = core.homeImages.open(kind);
            return input == null ? blockedResponse() : new WebResourceResponse(core.homeImages.mime(kind), null, input);
        } catch (Exception ignored) {
            return blockedResponse();
        }
    }

    void scheduleCosmeticInjection(final WebView source, final String pageHost) {
        if (source == null || pageHost == null || pageHost.length() == 0) return;
        // YouTube is intentionally excluded from cosmetic filtering because generic selectors
        // can interfere with its player. Avoid even scheduling an empty cleanup script there.
        if (!core.adBlock.cosmeticFilteringAllowed(pageHost)) return;
        final String documentUrl = core.startedPageUrls.get(source);
        if (documentUrl == null || !core.isNetworkPage(documentUrl)) return;
        // Generic subscription selectors are useful after the document has painted, but a large
        // CSS payload can compete with the first interactive frame. Explicit user selectors keep
        // their document-start path; generic selectors yield briefly to first paint.
        final long uiDelay = core.adBlock.requiresEarlyCosmetic(pageHost) ? 0L : 120L;
        final Object ticket = new Object();
        if (core.cosmeticInjected.putIfAbsent(source, ticket) != null) return;
        if (!core.executeTask(core.navigationExecutor, new Runnable() {
            @Override public void run() {
                if (core.cosmeticInjected.get(source) != ticket || core.activityDestroyed ||
                        !documentUrl.equals(core.startedPageUrls.get(source)) ||
                        !pageHost.equalsIgnoreCase(core.chrome().pageHostFor(source))) {
                    core.cosmeticInjected.remove(source, ticket);
                    return;
                }
                final String css = core.adBlock.cosmeticCssForHost(pageHost);
                // Quote and assemble the payload off the UI thread. JSONObject.quote scans the
                // whole CSS string and was visible as a main-thread hitch on large subscriptions.
                final String script = "(function(){var u=" + JSONObject.quote(documentUrl) + ",c=" + JSONObject.quote(css) +
                        ",n=0;function f(){if(location.href.split('#')[0]!==u)return;var p=document.head||document.documentElement;" +
                        "if(!p){if(++n<10)setTimeout(f,30);return;}var s=document.getElementById('__median_adblock');" +
                        "if(!c){if(s)s.remove();return;}if(!s){s=document.createElement('style');s.id='__median_adblock';p.appendChild(s);}if(s.textContent!==c)s.textContent=c;}f();})();";
                Runnable apply = new Runnable() {
                    @Override public void run() {
                        if (core.cosmeticInjected.get(source) != ticket) return;
                        if (core.activityDestroyed || core.chrome().tabForView(source) == null ||
                                !documentUrl.equals(core.startedPageUrls.get(source)) ||
                                !documentUrl.equals(core.navigationDocumentUrl(source.getUrl())) ||
                                !pageHost.equalsIgnoreCase(core.chrome().pageHostFor(source)) || !core.adPicker().isAdBlockActiveForHost(pageHost)) {
                            core.cosmeticInjected.remove(source, ticket);
                            return;
                        }
                        try { source.evaluateJavascript(script, null); }
                        catch (RuntimeException ignored) { core.cosmeticInjected.remove(source, ticket); }
                        // Keep the ticket settled for this document so blocked subresources do not
                        // enqueue another CSS build.
                    }
                };
                if (uiDelay == 0L) core.uiHandler.post(apply); else core.uiHandler.postDelayed(apply, uiDelay);
            }
        })) core.cosmeticInjected.remove(source, ticket);
    }

    void refreshCosmeticFilters() {
        if (core.activityDestroyed) return;
        for (BrowserCore.BrowserTab tab : core.tabs().list) {
            WebView source = tab.liveView;
            if (source == null || !core.isNetworkPage(source.getUrl())) continue;
            String host = core.hostOf(source.getUrl());
            if (!core.adPicker().isAdBlockActiveForHost(host)) continue;
            core.cosmeticInjected.remove(source);
            scheduleCosmeticInjection(source, host);
        }
    }

    WebResourceResponse blockedResponse() {
        return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(BrowserCore.EMPTY_RESPONSE));
    }

    WebResourceResponse blockedNavigationResponse() {
        // A 204 cancels main-frame navigation without committing an empty replacement
        // document. This also covers POST requests that skip the override callback.
        return new WebResourceResponse("text/plain", "UTF-8", 204, "No Content",
                Collections.<String, String>emptyMap(), new ByteArrayInputStream(BrowserCore.EMPTY_RESPONSE));
    }

    void observeNavigationTouch(WebView source, MotionEvent event) {
        NavigationGestureGuard guard = core.navigationGestureGuards.get(source);
        if (guard == null || event == null) return;
        String document = core.navigationCoordinator().navigationSourceDocument(source);
        long now = SystemClock.uptimeMillis();
        int action = event.getActionMasked();
        int pointers = event.getPointerCount();
        if (action == MotionEvent.ACTION_DOWN) {
            guard.onDown(document, now, event.getX(), event.getY(), pointers);
        } else if (action == MotionEvent.ACTION_MOVE) {
            guard.onMove(document, now, event.getX(), event.getY(), pointers);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            guard.reset();
        } else if (action == MotionEvent.ACTION_UP) {
            guard.onUp(document, now, pointers);
        } else if (action == MotionEvent.ACTION_CANCEL) {
            guard.onCancel(document, now);
        }
    }

    void reloadWebView(WebView target) {
        core.navigationCoordinator().clearMainFrameNavigation(target);
        prepareHistoryConnectionHints(target, 0);
        target.reload();
    }

    void goBackWebView(WebView target) {
        core.navigationCoordinator().clearMainFrameNavigation(target);
        prepareHistoryConnectionHints(target, -1);
        target.goBack();
    }

    void goForwardWebView(WebView target) {
        core.navigationCoordinator().clearMainFrameNavigation(target);
        prepareHistoryConnectionHints(target, 1);
        target.goForward();
    }

    void prepareHistoryConnectionHints(WebView target, int offset) {
        if (target == null) return;
        String url = null;
        if (offset == 0) url = target.getUrl();
        else {
            android.webkit.WebBackForwardList history = target.copyBackForwardList();
            int index = history.getCurrentIndex() + offset;
            if (index >= 0 && index < history.getSize()) url = history.getItemAtIndex(index).getUrl();
        }
        if (core.isNetworkPage(url)) {
            core.connectionHints.prepareNavigationConnections(url);
            core.connectionHints.installConnectionHintScript(target, url);
        } else core.connectionHints.removeConnectionHintScript(target);
    }

    boolean shouldBlockPageNavigation(WebView source, String targetUrl, boolean hasGesture,
                                               boolean serverRedirect) {
        if (source == null || !core.isNetworkPage(targetUrl)) return false;
        String sourceDocument = core.navigationCoordinator().protectedNavigationSourceDocument(source);
        String sourceHost = core.navigationCoordinator().navigationSourceHost(source, sourceDocument);
        if (!core.navigationCoordinator().navigationProtectionActive(sourceHost)) return false;
        Uri target;
        try { target = Uri.parse(targetUrl); } catch (RuntimeException ignored) { return false; }
        NavigationGestureGuard guard = core.navigationGestureGuards.get(source);
        long navigationAt = SystemClock.uptimeMillis();
        // Main-frame document rules are evaluated against the page that initiated the request.
        if (core.adBlock.shouldBlock(target, sourceHost, "text/html", true)) {
            if (guard != null && guard.shouldBlockNavigation(sourceDocument, targetUrl, hasGesture,
                    serverRedirect, navigationAt))
                guard.onNavigationBlocked(sourceDocument, targetUrl, navigationAt);
            return true;
        }
        if (guard == null ||
                !guard.shouldBlockNavigation(sourceDocument, targetUrl, hasGesture, serverRedirect,
                        navigationAt)) return false;
        // A navigation heuristic must also respect scoped @@ document allow rules.
        boolean navigationAllowed = core.adBlock.isExplicitlyAllowed(target, sourceHost, "text/html", true);
        if (!navigationAllowed)
            guard.onNavigationBlocked(sourceDocument, targetUrl, navigationAt);
        return !navigationAllowed;
    }

    boolean handleNavigation(WebView source, String url) {
        if (url == null) return false;
        if (!core.startupReady && url.startsWith("median://")) {
            core.requireStartupReady();
            return true;
        }
        Uri parsed;
        try { parsed = Uri.parse(url); } catch (RuntimeException ignored) { return true; }
        if ("median".equalsIgnoreCase(parsed.getScheme())) {
            if (!InternalNavigationPolicy.canHandleCommand(
                    source != null && core.trustedHomeViews.contains(source),
                    source != null && core.customHomeViews.contains(source))) {
                // Internal schemes from ordinary webpages are blocked silently. A legitimate
                // homepage click must never punish the user because WebView exposed a pending URL.
                return true;
            }
            Uri uri = Uri.parse(url);
            String host = uri.getHost();
            if ("engine".equals(host)) {
                core.search().setSearchEngine(uri.getQueryParameter("name"));
            } else if ("search".equals(host)) {
                final String engine = uri.getQueryParameter("engine");
                final String query = uri.getQueryParameter("q");
                core.search().setSearchEngine(engine);
                core.inputCoordinator().prepareSubmittedNavigation(new Runnable() {
                    @Override public void run() { core.startup().loadInput(query); }
                });
            } else if ("open".equals(host)) {
                core.inputCoordinator().prepareSubmittedNavigation(new Runnable() {
                    @Override public void run() { core.startup().loadInput(uri.getQueryParameter("url")); }
                });
            } else if ("bookmarks".equals(host)) {
                core.librarySheet().openBookmarkManager(null);
            } else if ("folders".equals(host)) {
                core.librarySheet().openBookmarkManager(null);
            } else if ("folder".equals(host)) {
                core.bookmarkFolderRootBackAction = null;
                core.siteSettings().showBookmarkFolder(uri.getQueryParameter("id"));
            }
            return true;
        }
        if (core.isReservedInternalHost(url)) {
            core.navigationCoordinator().retireMainFrameNavigation(source, url);
            // Only pages rendered by Median itself may occupy the private internal origin.
            return !core.isHomeUrl(url) && !core.isQrScannerUrl(url);
        }
        if (core.script().looksLikeUserScript(url)) {
            core.navigationCoordinator().retireMainFrameNavigation(source, url);
            core.script().installScriptFromUrl(url);
            return true;
        }
        if (core.isNetworkPage(url)) {
            String cleaned = core.webViewSetup().shouldCleanTracking(core.hostOf(url)) ? UrlCleaner.cleanTracking(url) : url;
            if (!url.equals(cleaned)) {
                loadNetworkUrlFromPage(source, cleaned);
                core.toast("已移除跟踪参数");
                return true;
            }
        }
        if (core.shouldUpgradeHttp(url)) {
            loadNetworkUrlFromPage(source, "https://" + url.substring(7));
            return true;
        }
        if (core.isNetworkPage(url) || "about:blank".equalsIgnoreCase(url) || core.navigationCoordinator().isOfflineUrl(url)) return false;
        if (url.regionMatches(true, 0, "data:", 0, 5) || url.regionMatches(true, 0, "about:", 0, 6)) { core.toast("已阻止网页跳转到不透明内部地址"); return true; }
        core.externalNavigation().handleExternalNavigation(url);
        return true;
    }

    String homeOpenMode() {
        return HomeOpenPolicy.normalize(core.prefs.getString("home_open_mode", ""),
                core.prefs.getBoolean("restore_tabs", false));
    }

    String normalizeConfiguredHomeUrl(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() == 0 || value.length() > 2048) return "";
        if (!OmniboxInput.isExplicitHttpUrl(value)) {
            if (!OmniboxInput.looksLikeWebAddress(value)) return "";
            value = OmniboxInput.withDefaultHttpsScheme(value);
        }
        try { value = NetworkSecurity.parseHttpUrl(value).toString(); }
        catch (Exception invalid) { return ""; }
        if ("median.invalid".equalsIgnoreCase(Uri.parse(value).getHost())) return "";
        if (core.shouldUpgradeHttp(value)) value = "https://" + value.substring(7);
        try { return NetworkSecurity.parseHttpUrl(value).toString(); }
        catch (Exception invalid) { return ""; }
    }

    String configuredHomeUrl() {
        String custom = normalizeConfiguredHomeUrl(core.prefs.getString("home_custom_url", ""));
        return HomeOpenPolicy.usesCustomUrl(homeOpenMode(), false, custom) ? custom : BrowserCore.HOME_URL;
    }

    String homeOpenBehaviorLabel() {
        String mode = homeOpenMode();
        if (HomeOpenPolicy.KEEP_LAST.equals(mode)) return "保留上一次访问的内容";
        if (HomeOpenPolicy.OPEN_CUSTOM_URL.equals(mode)) {
            String custom = normalizeConfiguredHomeUrl(core.prefs.getString("home_custom_url", ""));
            return custom.length() == 0 ? "自定义页面（未设置）" : "自定义页面 · " + core.hostOf(custom);
        }
        return "打开主页";
    }

    void openConfiguredHome() {
        String target = configuredHomeUrl();
        if (core.isHomeUrl(target)) core.startup().showHome();
        else {
            core.tabs().updateCurrentTab(target, "主页");
            core.startup().loadInput(target);
        }
    }

    void applyPageAccessPolicy(WebView target, String url) {
        if (target == null) return;
        boolean offline = core.navigationCoordinator().isOfflineUrl(url);
        WebSettings settings = target.getSettings();
        settings.setAllowContentAccess(offline);
        settings.setBlockNetworkLoads(offline);
    }

    void prepareHomeDestination(WebView target) {
        if (target == null) return;
        core.connectionHints.removeConnectionHintScript(target);
        core.navigationCoordinator().clearMainFrameNavigation(target);
        applyPageAccessPolicy(target, BrowserCore.HOME_URL);
        core.appliedSiteSettings.remove(target);
        WebSettings settings = target.getSettings();
        target.setBackgroundColor(core.nightMode ? BrowserCore.DARK_WEB : BrowserCore.WHITE);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            try { WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false); }
            catch (RuntimeException ignored) {}
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try { settings.setForceDark(WebSettings.FORCE_DARK_OFF); }
            catch (RuntimeException ignored) {}
        }
        settings.setJavaScriptEnabled(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setBlockNetworkImage(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setTextZoom(100);
    }

    void prepareOfflineDestination(WebView target, String url) {
        if (target == null || !core.navigationCoordinator().isOfflineUrl(url)) return;
        core.connectionHints.removeConnectionHintScript(target);
        core.navigationCoordinator().clearMainFrameNavigation(target);
        applyPageAccessPolicy(target, url);
        // A cached settings key must never suppress re-applying JavaScript/image policy when the
        // user returns to the same online host.
        core.appliedSiteSettings.remove(target);
        WebSettings settings = target.getSettings();
        settings.setJavaScriptEnabled(false);
        settings.setLoadsImagesAutomatically(true);
        settings.setBlockNetworkImage(false);
    }

    void prepareNetworkDestination(WebView target, String url) {
        if (target == null || !core.isNetworkPage(url)) return;
        prepareNetworkDestination(target, url, core.hostOf(url));
    }

    void prepareNetworkDestination(WebView target, String url, String host) {
        core.trustedHomeViews.remove(target);
        core.customHomeViews.remove(target);
        applyPageAccessPolicy(target, url);
        core.webViewSetup().applySiteSettings(target, host);
        core.connectionHints.installConnectionHintScript(target, url);
    }

    void loadNetworkUrl(WebView target, String url) {
        core.navigationCoordinator().clearMainFrameNavigation(target);
        String host = core.hostOf(url);
        loadNetworkUrl(target, url, host, core.navigationCoordinator().navigationProtectionActive(host));
    }

    void loadNetworkUrlFromPage(WebView source, String url) {
        String sourceHost = core.navigationCoordinator().navigationSourceHost(source, core.navigationCoordinator().protectedNavigationSourceDocument(source));
        core.navigationCoordinator().rememberAcceptedTouchNavigation(source, url, false, false);
        loadNetworkUrl(source, url, sourceHost, core.navigationCoordinator().navigationProtectionActive(sourceHost));
    }

    void loadNetworkUrl(WebView target, String url, String sourceHost, boolean protectionEnabled) {
        if (target == null || url == null) return;
        String host = core.hostOf(url);
        if (host.length() == 0 || !(url.regionMatches(true, 0, "https://", 0, 8) ||
                url.regionMatches(true, 0, "http://", 0, 7))) return;

        // Let Chromium prepare its own reusable connection while the destination's settings and
        // navigation bookkeeping are applied. This is an origin hint for an accepted navigation.
        core.connectionHints.prepareNavigationConnections(url);

        // Mark that user has navigated when loading a network URL
        if (target == core.webView && !core.isHomeUrl(url)) {
            core.userHasNavigated = true;
        }

        core.navigationCoordinator().rememberMainFrameNavigation(target, url, sourceHost, protectionEnabled);
        prepareNetworkDestination(target, url, host);
        watchInitialNetworkNavigation(target, url);
        if (target == core.webView) {
            core.currentPageUrl = url;
            core.currentPageHost = host;
        }
        core.startedPageUrls.remove(target);
        target.loadUrl(url);
    }

    void watchInitialNetworkNavigation(final WebView target, String url) {
        if (target == null || target != core.webView || !core.startupReady) return;
        // Every caller has already accepted an HTTP(S) main-frame destination. Re-parsing it into
        // java.net.URL here only allocates on the first-navigation path and cannot make loadUrl safer.
        InitialNavigationGuard guard = core.initialNavigationGuards.get(target);
        if (guard == null) {
            InitialNavigationGuard created = new InitialNavigationGuard();
            InitialNavigationGuard existing = core.initialNavigationGuards.putIfAbsent(target, created);
            guard = existing == null ? created : existing;
        }
        long generation = guard.arm(url);
        if (generation != 0L) {
            if (core.startupNavigationAt == 0L) core.startupNavigationAt = SystemClock.elapsedRealtime();
            // A cold Chromium provider can spend a short interval before it dispatches
            // onPageStarted. Recovery remains bounded, while startedPageUrls prevents a second
            // socket once the provider has accepted the request.
            scheduleInitialNavigationRetry(target, generation, BrowserCore.INITIAL_NAVIGATION_ACK_MS);
        }
    }

    void scheduleInitialNavigationRetry(final WebView target, final long generation, long delayMs) {
        if (generation == 0L) return;
        core.uiHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (core.activityDestroyed || target != core.webView) return;
                InitialNavigationGuard guard = core.initialNavigationGuards.get(target);
                if (guard == null || guard.pendingGeneration() != generation || !core.activityResumed) return;
                // onPageStarted means the provider accepted the document, but it can remain at
                // the initial 10% progress for a slow origin. Reloading an already-started page
                // here creates a second connection and is the main source of cold-start stalls.
                if (core.startedPageUrls.get(target) != null) return;
                String providerUrl = target.getUrl();
                if (target.getProgress() > 10 && providerUrl != null &&
                        providerUrl.equals(core.currentPageUrl) && core.isNetworkPage(providerUrl)) {
                    // Some WebView versions update getUrl() before dispatching onPageStarted.
                    // Treat that state as an acknowledgement instead of issuing a duplicate
                    // socket request during the cold provider window.
                    if (guard.acknowledge(providerUrl))
                        recordStartupNavigation("首航已接受", providerUrl);
                    return;
                }
                // Several System WebView builds publish the destination URL before their first
                // progress callback. That is already an accepted navigation; reloading it here
                // creates a second socket and can make a cold page appear to take several
                // seconds. Retire the watchdog and let the provider finish its queued request.
                if (providerUrl != null && providerUrl.equals(core.currentPageUrl) &&
                        core.isNetworkPage(providerUrl)) {
                    if (guard.acknowledge(providerUrl))
                        recordStartupNavigation("首航已接受", providerUrl);
                    return;
                }
                if (!target.isAttachedToWindow()) {
                    scheduleInitialNavigationRetry(target, generation, 220L);
                    return;
                }
                String retryUrl = guard.claimRetry(generation);
                if (retryUrl.length() == 0) return;
                recordStartupNavigation("首航重载", retryUrl);
                String retryHost = core.hostOf(retryUrl);
                core.navigationCoordinator().clearMainFrameNavigation(target);
                prepareNetworkDestination(target, retryUrl, retryHost);
                core.currentPageUrl = retryUrl;
                core.currentPageHost = retryHost;
                if (retryUrl.equals(target.getUrl())) reloadWebView(target);
                else target.loadUrl(retryUrl);
            }
        }, Math.max(0L, delayMs));
    }

    void recordStartupNavigation(String result, String url) {
        if (core.prefs == null || core.startupNavigationAt == 0L) return;
        long now = SystemClock.elapsedRealtime();
        PackageInfo provider = WebView.getCurrentWebViewPackage();
        String webViewVersion = provider == null ? "未知" : provider.packageName + " " + provider.versionName;
        String report = result + "\n就绪：" + Math.max(0L, core.startupReadyAt - core.startupStartedAt) +
                " ms · 首次导航：" + Math.max(0L, core.startupNavigationAt - core.startupStartedAt) +
                " ms · 当前：" + Math.max(0L, now - core.startupStartedAt) + " ms\n目标站点：" +
                core.hostOf(url) + "\nSystem WebView：" + webViewVersion + "\n引擎准备：" + core.webViewStartupDiagnostic +
                "\n连接准备：" + WebViewNavigationWarmupCompat.getDiagnosticReport();
        core.prefs.edit().putString(BrowserCore.PREF_STARTUP_DIAGNOSTIC, report).apply();
    }

}
