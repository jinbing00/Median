// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import static com.xinyv.median.ByteFormat.humanBytes;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.app.DownloadManager;
import android.app.PictureInPictureParams;
import android.print.PrintManager;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.Rational;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.view.ViewPropertyAnimator;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.HttpAuthHandler;
import android.webkit.JsPromptResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebResourceError;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.widget.Button;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import androidx.webkit.WebViewNavigationWarmupCompat;
import androidx.webkit.WebViewStartupCompat;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.security.MessageDigest;
import java.util.Iterator;

public final class MainActivity extends BrowserCore {

    @Override
    protected void onCreate(Bundle state) {
        // Select the real Activity theme before WebView or window content is constructed. WebView
        // reads isLightTheme to expose prefers-color-scheme to websites.
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        nightMode = prefs.getBoolean("night_mode", false);
        setTheme(nightMode ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(state);
        // Prepare the provider before any WebView API, in parallel with native UI and disk work.
        beginWebViewStartup();
        Window window = getWindow();
        // Use modern surface colors instead of harsh white/black
        int startupChrome = nightMode ? 0xFF0A0D12 : 0xFFFAFBFC;
        window.setStatusBarColor(startupChrome);
        window.setNavigationBarColor(startupChrome);
        int layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        window.getDecorView().setSystemUiVisibility(layoutFlags | (nightMode ? 0 :
                (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams attributes = window.getAttributes();
            // DEFAULT letterboxes a fullscreen window around the camera cutout on some
            // devices. Showing/hiding the status bar would then still resize the page.
            attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(attributes);
        }

        deviceProfile = DeviceProfile.detect(this);
        migrateLegacyLogoExample();
        homeImages = new HomeImageStore(this);
        favicons = new FaviconStore(this);
        searchEngines = new SearchEngineStore(prefs);
        adBlockEnabled = prefs.getBoolean("adblock", true);
        startupCustomRulesReady = !adBlockEnabled;
        startupReadiness.set(StartupReadiness.FILTERS, startupCustomRulesReady);
        desktopMode = prefs.getBoolean("desktop", false);
        edgeNavigationEnabled = prefs.getBoolean("edge_navigation", true);
        httpsOnly = prefs.getBoolean("https_only", true);
        restoreTabs = HomeOpenPolicy.restoresLast(prefs.getString("home_open_mode", ""),
                prefs.getBoolean("restore_tabs", false));
        acceptThirdPartyCookies = prefs.getBoolean("accept_third_party_cookies", false);
        searchEngine = prefs.getString("search_engine", "google");
        if (!searchEngines.contains(searchEngine)) searchEngine = "google";
        performanceMode = prefs.getString("performance_mode", MODE_STANDARD);
        autoPictureInPicture = prefs.getBoolean("auto_picture_in_picture", false);
        immersiveScrollChrome = prefs.getBoolean("immersive_scroll_chrome", true);
        clearDataOnExit = prefs.getBoolean("clear_data_on_exit", false);
        cleanTrackingParameters = prefs.getBoolean("clean_tracking_parameters", true);
        passwordAutofillEnabled = prefs.getBoolean("password_autofill", true);
        passwordSavePromptsEnabled = prefs.getBoolean("password_save_prompts", true);
        if (!MODE_PERFORMANCE.equals(performanceMode) && !MODE_POWER_SAVE.equals(performanceMode)) performanceMode = MODE_STANDARD;
        siteExceptions = new HashSet<String>(prefs.getStringSet("site_exceptions", new HashSet<String>()));
        services = new BrowserServices(this);
        startupExecutor = BackgroundExecutor.create(2, 8, "median-startup", false);
        navigationExecutor = BackgroundExecutor.create(1, 2, "median-navigation", true);
        scriptExecutor = BackgroundExecutor.create(1, 64, "median-work", false);
        scriptNetworkExecutor = BackgroundExecutor.create(3, 96, "median-network", false);
        connectionHints = new NavigationConnectionHints(uiHandler, prefs, adBlock,
                new NavigationConnectionHints.Host() {
                    @Override public boolean isCurrentPageCallback(WebView source, long sequence) {
                        return !exitDataCleared && MainActivity.this.isCurrentPageCallback(source, sequence);
                    }
                    @Override public boolean isAdBlockEnabled() { return adBlockEnabled; }
                });
        adBlockRuleLoader = new AdBlockRuleLoader(adBlock, prefs, services, uiHandler,
                new AdBlockRuleLoader.TaskQueue() {
                    @Override public boolean execute(Runnable task) { return executeTask(scriptExecutor, task); }
                }, new AdBlockRuleLoader.Listener() {
                    @Override public void onPublished(boolean notifyUser) { onAdBlockRulesLoaded(notifyUser); }
                    @Override public void onFailed() { onAdBlockRulesLoadFailed(); }
                });
        // Publish the small custom-rule snapshot first, then compile cached subscriptions in
        // the same background task. Neither operation waits for onPageFinished or uses the UI.
        rebuildAdBlockRulesAsync(false);

        BrowserTab first = new BrowserTab();
        tabs().list.add(first);
        // Start both disk decoders before constructing the view hierarchy and WebView. Previously
        // the synchronous Chromium startup completed first, so the advertised parallel path was
        // actually serialized on every cold launch.
        beginStartupLoad(state, getIntent());
        buildUi();
        registerPredictiveBack();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (isExternalHttpIntent(intent)) loadInput(intent.getData().toString());
        else if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())) toast("已拒绝非 HTTP(S) 外部地址");
        else if (intent != null && Intent.ACTION_MAIN.equals(intent.getAction()) &&
                intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
                !HomeOpenPolicy.KEEP_LAST.equals(homeOpenMode())) {
            // A fresh tap on the launcher follows the selected startup destination even
            // when Android reuses this task. Returning from another app keeps the page.
            dismissOverlayForNavigation();
            startupSessionPending = false;
            if (startupReady) openConfiguredHome();
            else {
                startupSavedState = null;
                startupExternalUrl = "";
                pendingStartupInput = null;
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        tabs().saveCurrentTab();
        Bundle webViewState = captureWebViewState(webView);
        Bundle tabMetadata = tabs().captureTabMetadata();
        Bundle browserState = new Bundle();
        if (webViewState != null) browserState.putBundle(STATE_WEBVIEW, webViewState);
        if (tabMetadata != null) browserState.putBundle(STATE_TABS, tabMetadata);
        // Keep the combined browser contribution within the original history-only budget.
        // Tab identity/selection and a reloadable URL take precedence over optional history.
        if (!tabs().isBoundedTabState(browserState)) webViewState = null;
        if (webViewState != null) outState.putBundle(STATE_WEBVIEW, webViewState);
        if (tabMetadata != null) outState.putBundle(STATE_TABS, tabMetadata);
        persistSession();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (nativeQrScanner != null && nativeQrScanner.handleGalleryResult(requestCode, resultCode, data)) return;
        if (requestCode == DOWNLOAD_DIRECTORY_REQUEST) {
            DownloadDirectory.handlePickerResult(this, resultCode, data, new Runnable() {
                @Override public void run() { downloads().showDownloadSettings(); }
            });
        } else if (requestCode == QR_SCANNER_ACTIVITY_REQUEST) {
            if (resultCode != RESULT_OK || data == null) return;
            String scanned = data.getStringExtra(QrScannerActivity.EXTRA_RESULT);
            String value = scanned == null ? "" : scanned.trim();
            if (value.length() > 16 * 1024) toast("二维码内容异常过长");
            else if (value.length() > 0) showQrResult(value);
        } else if (requestCode == QR_SCAN_REQUEST) {
            String scanned = "";
            if (resultCode == RESULT_OK && data != null) {
                scanned = data.getStringExtra("SCAN_RESULT");
                if (scanned == null || scanned.trim().length() == 0) scanned = data.getDataString();
                if (scanned == null || scanned.trim().length() == 0) scanned = data.getStringExtra("result");
            }
            String value = scanned == null ? "" : scanned.trim();
            if (value.length() > 16 * 1024) {
                toast("二维码内容异常过长");
                if (webView != null && isQrScannerUrl(webView.getUrl())) showQrScannerPage();
            } else if (value.length() > 0) showQrResult(value);
            else if (webView != null && isQrScannerUrl(webView.getUrl())) showQrScannerPage();
        } else if (requestCode == FILE_CHOOSER_REQUEST && fileChooserCallback != null) {
            Uri[] result = null;
            try { result = WebChromeClient.FileChooserParams.parseResult(resultCode, data); }
            catch (RuntimeException ignored) {}
            WebView chooserView = fileChooserView;
            String current = chooserView == null ? null : chooserView.getUrl();
            if (chooserView == null || chooserView != webView || activityDestroyed ||
                    !fileChooserDocumentUrl.equals(navigationDocumentUrl(current))) result = null;
            finishFileChooser(result);
        } else if (requestCode == BACKUP_EXPORT_REQUEST && resultCode == RESULT_OK && data != null) {
            writeBackup(data.getData());
        } else if (requestCode == BACKUP_IMPORT_REQUEST && resultCode == RESULT_OK && data != null) {
            readBackup(data.getData());
        } else if (requestCode == FULL_BACKUP_EXPORT_REQUEST && resultCode == RESULT_OK && data != null) {
            final Uri uri = data.getData();
            withVaultUnlock(new Runnable() { @Override public void run() { showFullBackupPassword(uri, true); } });
        } else if (requestCode == FULL_BACKUP_IMPORT_REQUEST && resultCode == RESULT_OK && data != null) {
            final Uri uri = data.getData();
            withVaultUnlock(new Runnable() { @Override public void run() { showFullBackupPassword(uri, false); } });
        } else if (requestCode == HOME_WALLPAPER_REQUEST) {
            homeCustomization().onImagePickerResult(HomeImageStore.Kind.WALLPAPER, resultCode, data);
        } else if (requestCode == HOME_LOGO_REQUEST) {
            homeCustomization().onImagePickerResult(HomeImageStore.Kind.LOGO, resultCode, data);
        } else if (requestCode == VAULT_UNLOCK_REQUEST) {
            Runnable action = pendingVaultAction;
            Runnable cancelAction = pendingVaultCancelAction;
            pendingVaultAction = null;
            pendingVaultCancelAction = null;
            if (resultCode == RESULT_OK) {
                uiHandler.removeCallbacks(vaultLock);
                vaultUnlockedUntil = SystemClock.elapsedRealtime() + VAULT_UNLOCK_WINDOW_MS;
                uiHandler.postDelayed(vaultLock, VAULT_UNLOCK_WINDOW_MS);
                if (action != null) action.run();
            } else {
                toast("密码库保持锁定");
                continueSettingsPanel(cancelAction);
            }
        }
    }

    @Override
    public void onBackPressed() {
        handleBrowserBack();
    }

    @Override
    protected void onStop() {
        persistSession();
        if (dataStore != null) dataStore.flush();
        if (siteSettingsStore != null) siteSettingsStore.flush();
        if (scriptStore != null) scriptStore.flush();
        if (deferredStartupPending) {
            uiHandler.removeCallbacks(deferredStartup);
            deferredStartupPending = false;
        }
        uiHandler.removeCallbacks(vaultLock);
        vaultLock.run();
        // Preserve hot-tab resume behavior. Android's memory-pressure callbacks below own
        // renderer freezing; merely opening another Activity must not turn a hot tab cold.
        if (services != null) services.trimMemory();
        maybeTrimTransientCache();
        super.onStop();
    }

    @Override
    protected void onPause() {
        immersiveGestureActive = false;
        updatePageMargins();
        if (nativeQrScanner != null) nativeQrScanner.stop();
        boolean pictureInPicture = isInPictureInPictureMode();
        activityResumed = pictureInPicture;
        startupReadiness.set(StartupReadiness.RESUMED, pictureInPicture);
        if (webView != null && !pictureInPicture) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        if (webView != null) {
            webView.onResume();
            resumeQrScannerIfNeeded();
        }
        startupReadiness.set(StartupReadiness.RESUMED, true);
        maybeStartFastStartup();
        maybeCompleteStartup();
        if (pageFinished && isNetworkPage(currentPageUrl)) scheduleDeferredStartupWork();
    }

    @Override
    protected void onUserLeaveHint() {
        if (autoPictureInPicture && webView != null && isNetworkPage(currentPageUrl) &&
                !isInPictureInPictureMode()) enterPagePictureInPicture();
        super.onUserLeaveHint();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPictureInPictureMode, android.content.res.Configuration newConfig) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig);
        updatePageMargins();
        if (rootFrame != null) rootFrame.requestApplyInsets();
        if (inPictureInPictureMode) {
            if (topBar != null) topBar.setVisibility(View.INVISIBLE);
            if (bottomBar != null) bottomBar.setVisibility(View.INVISIBLE);
            if (progressBar != null) progressBar.setVisibility(View.GONE);
        } else if (chromeHiddenByScroll) {
            if (topBar != null) topBar.setVisibility(View.INVISIBLE);
            if (bottomBar != null) bottomBar.setVisibility(View.INVISIBLE);
            setImmersiveSystemBars(true);
        } else {
            showBrowserChrome(false);
        }
        activityResumed = inPictureInPictureMode || hasWindowFocus();
        if (webView != null) {
            if (inPictureInPictureMode) webView.onResume();
            else requestChromeUpdate();
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        boolean runningPressure = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
                level <= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL;
        if (runningPressure || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            boolean severe = level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE;
            trimRuntimeCaches(severe);
        }

        boolean releaseTabs;
        if (MODE_POWER_SAVE.equals(performanceMode)) {
            releaseTabs = runningPressure || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN;
        } else if (MODE_PERFORMANCE.equals(performanceMode)) {
            releaseTabs = level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE;
        } else {
            releaseTabs = level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE;
        }
        if (releaseTabs) {
            tabs().releaseInactiveTabStates();
            if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) tabs().clearColdTabBundles();
        }
    }

    @Override
    public void onLowMemory() {
        trimRuntimeCaches(true);
        tabs().releaseInactiveTabStates();
        tabs().clearColdTabBundles();
        super.onLowMemory();
    }

    @Override
    protected void onDestroy() {
        activityResumed = false;
        activityDestroyed = true;
        if (adBlockRuleLoader != null) adBlockRuleLoader.close();
        if (startupDataLoader != null) startupDataLoader.close();
        if (connectionHints != null) connectionHints.close();
        if (userScriptNetwork != null) userScriptNetwork.close();
        if (homeCustomizationController != null) homeCustomizationController.close();
        pendingVaultAction = null;
        pendingVaultCancelAction = null;
        uiHandler.removeCallbacks(vaultLock);
        vaultLock.run();
        unregisterPredictiveBack();
        if (!(clearDataOnExit && exitDataCleared)) persistSession();
        clearPendingWebPermission(true);
        if (pendingGeolocationCallback != null) pendingGeolocationCallback.invoke(pendingGeolocationOrigin, false, false);
        pendingGeolocationCallback = null;
        pendingGeolocationOrigin = null;
        pendingGeolocationView = null;
        finishFileChooser(null);
        dismissOverlay();
        uiHandler.removeCallbacksAndMessages(null);
        if (startupExecutor != null) startupExecutor.shutdownNow();
        // Provider startup is process-wide. Do not interrupt its queued work on Activity teardown;
        // its terminal callback retires this executor even if this Activity has been destroyed.
        if (navigationExecutor != null) navigationExecutor.shutdownNow();
        if (scriptExecutor != null) scriptExecutor.shutdownNow();
        if (scriptNetworkExecutor != null) scriptNetworkExecutor.shutdownNow();
        faviconFetchQueued.clear();
        scriptTabValues.clear();
        if (services != null) services.close();
        if (dataStore != null) dataStore.close();
        if (siteSettingsStore != null) siteSettingsStore.close();
        if (scriptStore != null) scriptStore.close();
        if (customView != null) exitFullscreen();
        ArrayList<WebView> views = new ArrayList<WebView>();
        for (BrowserTab tab : tabs().list) if (tab.liveView != null && !views.contains(tab.liveView)) views.add(tab.liveView);
        for (WebView view : views) destroyWebView(view);
        for (BrowserTab tab : tabs().list) tab.liveView = null;
        webView = null;
        super.onDestroy();
    }
}
