// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.net.Uri;
import android.os.SystemClock;
import android.webkit.WebView;

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Owns per-WebView navigation bookkeeping and the URL classification helpers that
 * feed the navigation guard. The guard itself (shouldBlockPageNavigation,
 * handleNavigation, loadNetworkUrl, the initial-navigation watchdog and tab
 * activation) stays in MainActivity because behavior tests pin those method bodies
 * verbatim. The host supplies only state maps and shared predicates; the
 * source-document/host resolution logic lives here.
 */
final class NavigationCoordinator {
    interface Host {
        ConcurrentHashMap<WebView, NavigationGestureGuard> gestureGuards();
        ConcurrentHashMap<WebView, String> sourceDocuments();
        ConcurrentHashMap<WebView, String> popupDocuments();
        ConcurrentHashMap<WebView, MainFrameNavigationContext> frameContexts();
        String pageHostFor(WebView view);
        String documentUrlOf(String url);
        boolean adBlockActiveForHost(String host);
    }

    private final Host host;

    NavigationCoordinator(Host host) { this.host = host; }

    String navigationSourceDocument(WebView source) {
        if (source == null) return "";
        String opener = host.popupDocuments().get(source);
        if (opener != null && opener.length() > 0) return opener;
        String remembered = host.sourceDocuments().get(source);
        if (remembered != null && remembered.length() > 0) return remembered;
        String current = source.getUrl();
        return current == null ? "" : host.documentUrlOf(current);
    }

    void rememberNavigationSourceDocument(WebView source, String url) {
        String document = host.documentUrlOf(url);
        String previous = host.sourceDocuments().put(source, document);
        if (document.equals(previous)) return;
        NavigationGestureGuard guard = host.gestureGuards().get(source);
        if (guard != null) guard.migrateDocument(previous, document);
    }

    String protectedNavigationSourceDocument(WebView source) {
        String document = navigationSourceDocument(source);
        NavigationGestureGuard guard = host.gestureGuards().get(source);
        return guard == null ? document : guard.navigationSourceDocument(document, SystemClock.uptimeMillis());
    }

    void rememberAcceptedTouchNavigation(WebView source, String targetUrl,
                                         boolean hasGesture, boolean serverRedirect) {
        NavigationGestureGuard guard = host.gestureGuards().get(source);
        if (guard == null) return;
        String document = protectedNavigationSourceDocument(source);
        if (navigationProtectionActive(navigationSourceHost(source, document)))
            guard.onNavigationAccepted(document, targetUrl, hasGesture, serverRedirect, SystemClock.uptimeMillis());
    }

    String navigationSourceHost(WebView source, String document) {
        String hostName = hostOf(document);
        if (hostName.length() > 0) return hostName;
        return host.pageHostFor(source);
    }

    boolean navigationProtectionActive(String sourceHost) {
        return sourceHost != null && sourceHost.length() > 0 && host.adBlockActiveForHost(sourceHost);
    }

    void rememberMainFrameNavigation(WebView source, String targetUrl) {
        String sourceHost = navigationSourceHost(source, protectedNavigationSourceDocument(source));
        rememberMainFrameNavigation(source, targetUrl, sourceHost, navigationProtectionActive(sourceHost));
    }

    void rememberMainFrameNavigation(WebView source, String targetUrl, String sourceHost,
                                     boolean protectionEnabled) {
        MainFrameNavigationContext context = host.frameContexts().get(source);
        if (context != null) context.arm(targetUrl, sourceHost, protectionEnabled);
    }

    void clearMainFrameRequest(WebView source) {
        MainFrameNavigationContext context = host.frameContexts().get(source);
        if (context != null) context.clear();
    }

    void clearMainFrameNavigation(WebView source) {
        clearMainFrameRequest(source);
        NavigationGestureGuard guard = host.gestureGuards().get(source);
        if (guard != null) guard.reset();
    }

    void retireMainFrameNavigation(WebView source, String url) {
        MainFrameNavigationContext context = host.frameContexts().get(source);
        if (context != null) context.clearForUrl(url);
    }

    String hostOf(String url) {
        try {
            if (url == null) return "";
            Uri uri = Uri.parse(url);
            String hostName = uri.getHost();
            if ("content".equalsIgnoreCase(uri.getScheme()) &&
                    OfflineContentProvider.AUTHORITY.equals(uri.getAuthority())) return "";
            return hostName == null || "median.invalid".equalsIgnoreCase(hostName)
                    ? "" : hostName.toLowerCase(Locale.US);
        } catch (RuntimeException e) {
            return "";
        }
    }

    boolean isOfflineUrl(String url) {
        try {
            Uri uri = Uri.parse(url);
            String name = uri.getLastPathSegment();
            return "content".equalsIgnoreCase(uri.getScheme()) &&
                    OfflineContentProvider.AUTHORITY.equals(uri.getAuthority()) &&
                    name != null && name.matches("[A-Za-z0-9._-]+") && name.endsWith(".mht");
        } catch (RuntimeException ignored) { return false; }
    }

    boolean isReservedInternalHost(String url) {
        if (url == null) return false;
        try { return "median.invalid".equalsIgnoreCase(Uri.parse(url).getHost()); }
        catch (RuntimeException ignored) { return false; }
    }

    boolean isUserScriptInstallUrl(String url) {
        return UserScriptInstallPolicy.looksLikeInstallUrl(url);
    }

    boolean isQrScannerUrl(String url) {
        if (!UrlCleaner.isHttpsOrigin(url, "median.invalid")) return false;
        try {
            Uri uri = Uri.parse(url);
            return "/scan".equals(uri.getPath()) && uri.getQuery() == null;
        } catch (RuntimeException ignored) { return false; }
    }
}
