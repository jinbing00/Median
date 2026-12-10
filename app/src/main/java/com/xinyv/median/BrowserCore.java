// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import static com.xinyv.median.ByteFormat.humanBytes;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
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
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import android.webkit.GeolocationPermissions;
import android.webkit.HttpAuthHandler;
import android.webkit.JsPromptResult;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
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

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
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
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.Iterator;

public class BrowserCore extends Activity implements Runnable {
    protected static final int FILE_CHOOSER_REQUEST = 401;
    protected static final int BACKUP_EXPORT_REQUEST = 402;
    protected static final int BACKUP_IMPORT_REQUEST = 403;
    static final int WEB_PERMISSION_REQUEST = 404;
    static final int GEOLOCATION_PERMISSION_REQUEST = 405;
    protected static final int VAULT_UNLOCK_REQUEST = 406;
    protected static final long VAULT_UNLOCK_WINDOW_MS = 105_000L;
    protected static final int FULL_BACKUP_EXPORT_REQUEST = 407;
    protected static final int FULL_BACKUP_IMPORT_REQUEST = 408;
    protected static final int HOME_WALLPAPER_REQUEST = HomeCustomizationController.REQUEST_WALLPAPER;
    protected static final int HOME_LOGO_REQUEST = HomeCustomizationController.REQUEST_LOGO;
    protected static final int QR_SCAN_REQUEST = 411;
    protected static final int QR_SCANNER_ACTIVITY_REQUEST = 413;
    protected static final int DOWNLOAD_DIRECTORY_REQUEST = 412;
    protected static final String PREFS = "median_browser_v2";
    static final String HOME_URL = "https://median.invalid/";
    static final String QR_URL = "https://median.invalid/scan";
    protected static final String STATE_WEBVIEW = "median.webview.state";
    protected static final String STATE_TABS = "median.tabs.state";
    static final String PREF_STARTUP_DIAGNOSTIC = "startup_diagnostic_v1";
    static final int MAX_TABS = 64;
    // Via retains the current page plus three before and two after it, and drops a retained
    // page once it has been idle for five minutes. Apply the same rule to the tab list so a
    // recently visited neighbour never pays a destroy/restore cycle when switching back.
    // Automatic subscription refresh is useful after startup, but its network traffic should not
    // compete with the first page's remaining resources.
    static final long FILTER_SUBSCRIPTION_IDLE_DELAY_MS = 3200L;
    // A cold Chromium provider can take longer than one frame to dispatch its first callback.
    // Retrying at 450 ms often opens a second socket before the original request is accepted;
    // wait long enough for the normal acknowledgement path and keep the retry one-shot.
    static final long INITIAL_NAVIGATION_ACK_MS = 1400L;
    static final int MAX_WEBVIEW_STATE_BYTES = 262144;
    static final int MAX_TAB_METADATA_BYTES = 262144;
    static final int MAX_SAVED_TAB_URL_CHARS = 16384;
    static final int MAX_SAVED_TAB_TITLE_CHARS = 256;
    // The bridge is transported through window.prompt. Reject oversized messages before
    // JSONObject allocates a tree on the UI thread.
    static final byte[] EMPTY_RESPONSE = new byte[0];
    protected static final String MODE_PERFORMANCE = "performance";
    protected static final String MODE_STANDARD = "standard";
    protected static final String MODE_POWER_SAVE = "power_save";

    // Track user navigation to prevent unwanted home page redirects
    boolean userHasNavigated = false;
    static final int SHEET_ROW_NAVIGATE = 0;
    static final int SHEET_ROW_ACTION = 1;
    protected static final int SHEET_ROW_TOGGLE_OFF = 2;
    protected static final int SHEET_ROW_TOGGLE_ON = 3;
    protected static final int SHEET_TAG_SURFACE = 1;
    protected static final int SHEET_TAG_HANDLE = 2;
    static final int SHEET_TAG_PRIMARY = 3;
    static final int SHEET_TAG_MUTED = 4;
    static final int SHEET_TAG_ACCENT = 5;
    static final int SHEET_TAG_ROW = 6;
    protected static final int SHEET_TAG_PLAIN_SURFACE = 7;
    static final String PREF_COMMUNITY_NOTICE_SHOWN = "community_notice_shown_v1";
    private static final String GITHUB_URL = "https://github.com/bi-box/Median";
    private static final String TELEGRAM_URL = "https://telegram.me/MedianBeta";
    static final String COMMUNITY_INFO =
            "项目更新、版本发布与问题反馈：\n" + GITHUB_URL +
            "\n\n官方测试频道与公告：\n" + TELEGRAM_URL;

    // Modern color palette with refined tonal progression
    protected static final int WHITE = 0xFFFCFCFD;
    protected static final int TEXT = 0xFF0A0D12;
    protected static final int MUTED = 0xFF6B7280;
    protected static final int SURFACE = 0xFFF4F6F8;
    protected static final int BLUE = 0xFF3B82F6;
    static final int DARK_WEB = 0xFF05070C;
    static final int DARK_SHEET = 0xFF0F131C;
    private static final int DARK_OVERLAY = 0xCC000000;
    private static final int LIGHT_OVERLAY = 0x4D000000;
    static final int DARK_BACKGROUND = 0xFF0A0D12;
    static final int DARK_CARD = 0xFF161D2B;
    static final int DARK_SURFACE = 0xFF1E2636;
    static final int DARK_TEXT = 0xFFF0F1F3;
    static final int DARK_MUTED = 0xFF9CA3AF;
    static final int DARK_ACCENT = 0xFF60A5FA;

    protected FrameLayout rootFrame;
    FrameLayout browserChrome;
    protected LinearLayout topBar;
    protected LinearLayout bottomBar;
    View statusBarBackground;
    View navigationBarBackground;
    FrameLayout webContainer;
    protected WebView webView;
    EditText addressBar;
    HomeSearchOverlayController homeSearchController;
    private DownloadToolkit downloadToolkit;
    ExternalNavigationController externalNavigation;
    LibrarySheetController librarySheet;
    MenuSheetController menuSheet;
    ProtectionController protection;
    private InputCoordinator inputCoordinator;
    protected NavigationCoordinator navigationCoordinator;
    LinearLayout addressPill;
    protected ProgressBar progressBar;
    BrowserIconView backButton;
    BrowserIconView forwardButton;
    BrowserIconView tabButton;
    BrowserIconView shieldButton;
    BrowserIconView refreshButton;
    BrowserIconView goButton;
    View startupSurface;
    TextView startupStatus;
    protected ValueCallback<Uri[]> fileChooserCallback;
    protected WebView fileChooserView;
    protected String fileChooserDocumentUrl = "";
    String homeToken;
    String adPickToken;
    String qrToken;
    protected final Handler uiHandler = new Handler(Looper.getMainLooper());
    protected ExecutorService startupExecutor;
    protected StartupDataLoader startupDataLoader;
    private ExecutorService webViewStartupExecutor;
    String webViewStartupDiagnostic = "兼容初始化";
    protected ThreadPoolExecutor navigationExecutor;
    protected ExecutorService scriptExecutor;
    protected ExecutorService scriptNetworkExecutor;
    protected UserScriptNetwork userScriptNetwork;
    protected boolean activityResumed;
    protected volatile boolean activityDestroyed;
    protected boolean startupReady;
    final long startupStartedAt = SystemClock.elapsedRealtime();
    long startupReadyAt;
    long startupNavigationAt;
    protected final StartupReadiness startupReadiness = new StartupReadiness(
            StartupReadiness.VIEW | StartupReadiness.DATA | StartupReadiness.FILTERS | StartupReadiness.RESUMED);
    protected Bundle startupSavedState;
    protected String startupExternalUrl = "";
    protected String startupScriptToken = "";
    protected List<UserScriptStore.DocumentStartPayload> startupScriptPayloads = Collections.emptyList();
    protected boolean startupScriptPayloadsApplied;
    protected String pendingStartupInput;
    // The first navigation must not wait for the large local stores. Their decoded snapshots
    // are attached later on the UI thread and only refresh data that is actually visible.
    boolean startupFastPosted;
    boolean startupFastStarted;
    protected boolean startupDataReady;
    protected boolean startupCustomRulesReady;
    protected boolean startupSessionPending;
    private long lastExecutorBusyToastAt;
    protected boolean deferredStartupPending;
    boolean deferredStartupComplete;
    protected final Runnable deferredStartup = new Runnable() {
        @Override public void run() {
            deferredStartupPending = false;
            if (deferredStartupComplete || isFinishing() || !activityResumed) return;
            // Local rules start alongside provider initialization. Only subscription network
            // refresh waits for the completed page's idle window.
            if (!pageFinished || !isNetworkPage(currentPageUrl)) return;
            deferredStartupComplete = true;
            updateFilterSubscriptions(true);
        }
    };
    protected View customView;
    View activeOverlay;
    protected View activeOverlayPanel ;
    protected boolean activeOverlaySheet ;
    boolean overlayDismissInProgress;
    boolean overlayReplacementPending;
    protected boolean overlayScrimReused ;
    View dismissingOverlay;
    protected Runnable activeOverlayBackAction ;
    protected Runnable activeOverlayDismissAction ;
    final Runnable pendingOverlayFallbackDismiss = new Runnable() {
        @Override public void run() {
            if (!overlayReplacementPending) return;
            overlayReplacementPending = false;
            chrome().dismissOverlay();
        }
    };
    Object predictiveBackCallback;
    protected HomeCustomizationController homeCustomizationController;
    Runnable bookmarkFolderRootBackAction;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private int previousOrientation;
    private int previousSystemUi;

    protected final AdBlockEngine adBlock = new AdBlockEngine();
    protected AdBlockRuleLoader adBlockRuleLoader;
    protected NavigationConnectionHints connectionHints;
    protected UserScriptStore scriptStore;
    final MediaResourceSniffer mediaSniffer = new MediaResourceSniffer();
    protected BrowserServices services;
    protected BrowserDataStore dataStore;
    protected BookmarkFolderStore bookmarkFolders;
    protected HomeImageStore homeImages;
    protected FaviconStore favicons;
    protected SearchEngineStore searchEngines;
    protected SiteSettingsStore siteSettingsStore;
    protected DeviceProfile deviceProfile;
    protected SharedPreferences prefs;
    protected volatile boolean adBlockEnabled;
    protected boolean desktopMode;
    protected boolean nightMode;
    protected boolean edgeNavigationEnabled;
    protected boolean httpsOnly;
    protected boolean restoreTabs;
    protected boolean acceptThirdPartyCookies;
    protected String searchEngine;
    protected volatile String performanceMode;
    protected volatile Set<String> siteExceptions;
    int blockedAtPageStart;
    protected volatile boolean scriptDownloadInProgress;
    protected final ConcurrentHashMap<WebView, String> scriptBridgeTokens = new ConcurrentHashMap<WebView, String>();
    protected final ConcurrentHashMap<WebView, Long> scriptDocumentGenerations = new ConcurrentHashMap<WebView, Long>();
    protected final ConcurrentHashMap<WebView, List<ScriptHandler>> scriptHandlers =
            new ConcurrentHashMap<WebView, List<ScriptHandler>>();
    protected final ConcurrentHashMap<WebView, String> scriptTabIds = new ConcurrentHashMap<WebView, String>();
    protected final ScriptTabStateStore scriptTabValues = new ScriptTabStateStore();
    protected long scriptTabSequence;
    protected final Set<WebView> documentStartScriptViews = ConcurrentHashMap.newKeySet();
    volatile boolean filterUpdateInProgress;
    protected boolean autoPictureInPicture;
    protected boolean immersiveScrollChrome;
    protected boolean clearDataOnExit;
    protected boolean exitDataCleared;
    protected boolean chromeHiddenByScroll;
    boolean immersivePageLayout;
    protected boolean immersiveGestureActive;
    boolean immersiveGestureDirectionLocked;
    boolean immersiveGestureVertical;
    float immersiveGestureDownX;
    float immersiveGestureDownY;
    float immersiveGestureY;
    float immersiveGestureOffset;
    boolean immersiveGestureStartHidden;
    boolean keyboardVisible;
    int legacyKeyboardOverlap;
    int systemKeyboardBottom;
    int systemKeyboardMaxBottom;
    int appliedKeyboardInset;
    boolean pageMarginKeyboardActive;
    boolean navigationMarginFrozen;
    Runnable pendingSubmittedLoad;
    boolean systemKeyboardVisible;
    int systemInsetLeft;
    protected int systemInsetTop ;
    int systemInsetRight;
    protected int systemInsetBottom ;
    protected boolean cleanTrackingParameters;
    protected boolean passwordAutofillEnabled;
    protected boolean passwordSavePromptsEnabled;
    private final CookieFlushScheduler cookieFlushScheduler = new CookieFlushScheduler();
    boolean compatibilityDialogShowing;
    String lastCompatibilityOfferHost = "";
    long lastCompatibilityOfferAt;
    boolean rendererRecoveryPending;
    // WebView request callbacks run off the UI thread. Never call WebView methods there.
    protected volatile String currentPageUrl = HOME_URL;
    volatile String currentPageHost = "";
    boolean homeThemeRepairPending;
    final ConcurrentHashMap<WebView, String> pageHosts = new ConcurrentHashMap<WebView, String>();
    final ConcurrentHashMap<WebView, String> startedPageUrls = new ConcurrentHashMap<WebView, String>();
    final ConcurrentHashMap<WebView, Boolean> adBlockActiveByView = new ConcurrentHashMap<WebView, Boolean>();
    final ConcurrentHashMap<WebView, String> mobileUserAgents = new ConcurrentHashMap<WebView, String>();
    protected final ConcurrentHashMap<WebView, String> appliedSiteSettings = new ConcurrentHashMap<WebView, String>();
    final ConcurrentHashMap<WebView, InitialNavigationGuard> initialNavigationGuards =
            new ConcurrentHashMap<WebView, InitialNavigationGuard>();
    final ConcurrentHashMap<WebView, NavigationGestureGuard> navigationGestureGuards =
            new ConcurrentHashMap<WebView, NavigationGestureGuard>();
    final ConcurrentHashMap<WebView, String> navigationSourceDocuments = new ConcurrentHashMap<WebView, String>();
    final ConcurrentHashMap<WebView, MainFrameNavigationContext> mainFrameNavigationContexts =
            new ConcurrentHashMap<WebView, MainFrameNavigationContext>();
    final ConcurrentHashMap<WebView, String> popupSourceDocuments = new ConcurrentHashMap<WebView, String>();
    final ConcurrentHashMap<WebView, Object> cosmeticInjected = new ConcurrentHashMap<WebView, Object>();
    final Set<WebView> unresponsiveWebViews = ConcurrentHashMap.newKeySet();
    final Set<WebView> trustedHomeViews = ConcurrentHashMap.newKeySet();
    final Set<WebView> customHomeViews = ConcurrentHashMap.newKeySet();
    final Set<WebView> adPickerViews = ConcurrentHashMap.newKeySet();
    static final class AdPickerSession {
        final String documentUrl;
        AdPickerSession(String url) { documentUrl = navigationDocumentUrl(url); }
    }
    final ConcurrentHashMap<WebView, AdPickerSession> adPickerSessions = new ConcurrentHashMap<WebView, AdPickerSession>();
    final Set<WebView> qrScannerViews = ConcurrentHashMap.newKeySet();
    protected NativeQrScanner nativeQrScanner;
    protected final Set<String> faviconFetchQueued = ConcurrentHashMap.newKeySet();
    final ConcurrentHashMap<WebView, String> renderedHomeKeys = new ConcurrentHashMap<WebView, String>();
    String cachedHomeKey = "";
    String cachedHomeHtml = "";

    protected volatile long navigationSequence;
    boolean pageCommitted;
    protected boolean pageFinished;
    PreparedInjection preparedInjection;
    long injectedStartSequence = -1;
    long injectedEndSequence = -1;
    private boolean chromeUpdatePending;
    private boolean progressUpdatePending;
    private int pendingProgress = 100;
    int renderedProgress = -1;
    String renderedAddress;
    Boolean renderedBackEnabled;
    Boolean renderedForwardEnabled;
    Integer renderedTabCount;
    Boolean renderedShieldActive;
    PermissionRequest pendingPermissionRequest;
    String[] pendingWebPermissionResources;
    WebView pendingPermissionView;
    String pendingPermissionOrigin;
    protected GeolocationPermissions.Callback pendingGeolocationCallback;
    protected String pendingGeolocationOrigin;
    protected WebView pendingGeolocationView;
    protected Runnable pendingVaultAction;
    protected Runnable pendingVaultCancelAction;
    protected long vaultUnlockedUntil;
    PasswordVault.Credential stagedCredential;
    long stagedCredentialAt;
    private String lastCredentialOfferKey = "";
    private long lastCredentialOfferAt;
    protected final Runnable vaultLock = new Runnable() {
        @Override public void run() {
            vaultUnlockedUntil = 0L;
            if (stagedCredential != null) stagedCredential.clear();
            stagedCredential = null;
            stagedCredentialAt = 0L;
            if (services != null) services.lockVault();
        }
    };

    static final class PreparedInjection {
        final long sequence;
        final String url;
        final String startScript;
        final String endScript;

        PreparedInjection(long sequence, String url, String startScript, String endScript) {
            this.sequence = sequence;
            this.url = url;
            this.startScript = startScript;
            this.endScript = endScript;
        }
    }

    protected static final class BrowserTab {
        String scriptTabId;
        String title = "新标签页";
        String url = HOME_URL;
        Bundle state;
        WebView liveView;
        long lastActiveAt;
        boolean pinned;
    }

    /**
     * Uses the provider's supported async protocol when available. The callback is always posted
     * to the main looper, so onCreate finishes building the native surface before it is delivered.
     */
    protected void beginWebViewStartup() {
        webViewStartupExecutor = BackgroundExecutor.createStartup(1, 32, "median-webview-startup");
        WebViewStartupCompat.startUpWebView(webViewStartupExecutor, new WebViewStartupCompat.Callback() {
            @Override public void onSuccess(WebViewStartupCompat.Result result) {
                finishWebViewStartupExecutor();
                if (activityDestroyed || isFinishing()) return;
                webViewStartupDiagnostic = result.usedAsyncStartup() ? "异步初始化" : "兼容初始化";
                if (result.getTotalTimeInUiThreadMillis() != null)
                    webViewStartupDiagnostic += " · UI " + result.getTotalTimeInUiThreadMillis() + " ms";
                if (result.getMaxTimePerTaskInUiThreadMillis() != null)
                    webViewStartupDiagnostic += " · 最长任务 " + result.getMaxTimePerTaskInUiThreadMillis() + " ms";
                postAfterUiTransition(new Runnable() {
                    @Override public void run() { startup().initializeInitialWebView(); }
                });
            }

            @Override public void onFailure(Throwable error) {
                finishWebViewStartupExecutor();
                if (activityDestroyed || isFinishing()) return;
                // A real provider startup failure makes further WebView API calls unsafe.
                // Keep the native surface visible rather than retrying new WebView here.
                if (startupStatus != null) startupStatus.setText("网页引擎启动失败，请关闭后重新打开 Median");
            }
        });
    }

    private void finishWebViewStartupExecutor() {
        if (webViewStartupExecutor != null) webViewStartupExecutor.shutdown();
        webViewStartupExecutor = null;
    }









    protected boolean executeTask(ExecutorService executor, Runnable task) {
        if (executor == null || executor.isShutdown() || task == null) return false;
        try {
            executor.execute(task);
            return true;
        } catch (RejectedExecutionException ignored) {
            long now = SystemClock.uptimeMillis();
            if (!activityDestroyed && now - lastExecutorBusyToastAt > 2500L) {
                lastExecutorBusyToastAt = now;
                uiHandler.post(new Runnable() {
                    @Override public void run() { if (!activityDestroyed) toast("后台任务繁忙，请稍后重试"); }
                });
            }
            return false;
        }
    }

    protected boolean requireStartupReady() {
        if (startupReady) return true;
        long now = SystemClock.uptimeMillis();
        if (now - lastExecutorBusyToastAt > 1200L) {
            lastExecutorBusyToastAt = now;
            toast("正在恢复本地浏览数据…");
        }
        return false;
    }

    String homeToken() {
        if (homeToken == null) homeToken = UrlCleaner.randomToken();
        return homeToken;
    }

    String adPickToken() {
        if (adPickToken == null) adPickToken = UrlCleaner.randomToken();
        return adPickToken;
    }

    String qrToken() {
        if (qrToken == null) qrToken = UrlCleaner.randomToken();
        return qrToken;
    }































    interface SheetHandler {
        void onItem(int index);
    }

    private final class HomeOpenDialogReturn implements DialogInterface.OnClickListener, DialogInterface.OnCancelListener {
        private final boolean customization;
        HomeOpenDialogReturn(boolean customization) { this.customization = customization; }
        @Override public void onClick(DialogInterface dialog, int which) { continueHomeOpenSettings(customization); }
        @Override public void onCancel(DialogInterface dialog) { continueHomeOpenSettings(customization); }
    }


    /** Shared denial path for auth, Web permission and geolocation dialogs. */
    static final class DenyDialog implements DialogInterface.OnClickListener, DialogInterface.OnCancelListener {
        private final Object request;
        private final String origin;
        DenyDialog(Object request, String origin) { this.request = request; this.origin = origin; }
        @Override public void onClick(DialogInterface dialog, int which) { deny(); }
        @Override public void onCancel(DialogInterface dialog) { deny(); }
        private void deny() {
            if (request instanceof HttpAuthHandler) ((HttpAuthHandler) request).cancel();
            else if (request instanceof PermissionRequest) ((PermissionRequest) request).deny();
            else ((GeolocationPermissions.Callback) request).invoke(origin, false, false);
        }
    }













    /** Allocate privileged networking only when a userscript actually uses it. */

    protected void scheduleCookieFlush() {
        cookieFlushScheduler.schedule();
    }

    protected static Map<String, String> jsonStringMap(JSONObject object) {
        HashMap<String, String> result = new HashMap<String, String>();
        if (object == null) return result;
        Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            result.put(key, object.optString(key, ""));
        }
        return result;
    }

    protected static String bridgeOk(boolean ok) {
        try { return new JSONObject().put("ok", ok).toString(); }
        catch (Exception ignored) { return ok ? "{\"ok\":true}" : "{\"ok\":false}"; }
    }

    protected static String bridgeError(String error) {
        try { return new JSONObject().put("ok", false).put("error", error).toString(); }
        catch (Exception ignored) { return "{\"ok\":false}"; }
    }

    protected static boolean isHttpUrl(String value) {
        try {
            URL parsed = NetworkSecurity.parseHttpUrl(value);
            return !"median.invalid".equalsIgnoreCase(parsed.getHost());
        } catch (Exception ignored) { return false; }
    }





















































    // ---- download toolkit ----
    // Bookmark folder tree and history panels live in LibrarySheetController; shared
    // browser state and UI primitives are read directly from this Activity.
    protected LibrarySheetController librarySheet() {
        if (librarySheet == null) {
            librarySheet = new LibrarySheetController(this);
        }
        return librarySheet;
    }

    // The browser menu dashboard and settings root panels live in MenuSheetController;
    // shared browser state and UI primitives are read directly from this Activity.
    MenuSheetController menuSheet() {
        if (menuSheet == null) {
            menuSheet = new MenuSheetController(this);
        }
        return menuSheet;
    }

    // Rule-panel UI lives in ProtectionController. Rule compilation and startup methods stay
    // here because JS harnesses extract their production bodies verbatim.
    private SheetContentController sheetContentController;

    SheetContentController sheetContent() {
        if (sheetContentController == null) sheetContentController = new SheetContentController(this);
        return sheetContentController;
    }

    private TabController tabController;

    TabController tabs() {
        if (tabController == null) tabController = new TabController(this);
        return tabController;
    }

    private WebViewSetupController webViewSetupController;

    WebViewSetupController webViewSetup() {
        if (webViewSetupController == null) webViewSetupController = new WebViewSetupController(this);
        return webViewSetupController;
    }

    private SearchController searchController;

    SearchController search() {
        if (searchController == null) searchController = new SearchController(this);
        return searchController;
    }

    private MediaSnifferController mediaController;

    MediaSnifferController media() {
        if (mediaController == null) mediaController = new MediaSnifferController(this);
        return mediaController;
    }

    private DownloadController downloadController;

    DownloadController downloads() {
        if (downloadController == null) downloadController = new DownloadController(this);
        return downloadController;
    }

    private CredentialController credentialController;

    CredentialController credentials() {
        if (credentialController == null) credentialController = new CredentialController(this);
        return credentialController;
    }

    private BackupController backupController;

    BackupController backup() {
        if (backupController == null) backupController = new BackupController(this);
        return backupController;
    }

    /** Kept for MainActivity's activity-result routing. */
    protected void writeBackup(final Uri uri) {
        backup().writeBackup(uri);
    }

    /** Kept for MainActivity's activity-result routing. */
    protected void readBackup(final Uri uri) {
        backup().readBackup(uri);
    }

    /** Kept for MainActivity's activity-result routing. */
    protected void showFullBackupPassword(final Uri uri, final boolean exporting) {
        backup().showFullBackupPassword(uri, exporting);
    }

    private UserScriptController userScriptController;

    UserScriptController script() {
        if (userScriptController == null) userScriptController = new UserScriptController(this);
        return userScriptController;
    }

    /** Kept for MenuSheetController/ProtectionController host contracts. */
    protected void showScriptCenter(Runnable backAction) {
        script().showScriptCenter(backAction);
    }

    /** Kept for the ProtectionController host contract. */
    protected int enabledScriptCount() {
        return script().enabledScriptCount();
    }

    ProtectionController protection() {
        if (protection == null) {
            protection = new ProtectionController(this);
        }
        return protection;
    }

    // Address-bar submit gating lives in InputCoordinator. The viewport state it
    // toggles is read by chrome().applyPageInsets()/chrome().updatePageMargins() in this class, so the
    // host exposes narrow accessors for those fields instead of moving them.
    InputCoordinator inputCoordinator() {
        if (inputCoordinator == null) {
            inputCoordinator = new InputCoordinator(this);
        }
        return inputCoordinator;
    }

    // Per-WebView navigation bookkeeping lives in NavigationCoordinator. The guard
    // and load methods stay here because behavior tests extract their bodies verbatim;
    // this controller owns only the helper cluster those methods call into.
    protected NavigationCoordinator navigationCoordinator() {
        if (navigationCoordinator == null) {
            navigationCoordinator = new NavigationCoordinator(this);
        }
        return navigationCoordinator;
    }

    // External-app policy and intent hygiene live in ExternalNavigationController;
    // the Android/state primitives it needs are read directly from this Activity.
    ExternalNavigationController externalNavigation() {
        if (externalNavigation == null) {
            externalNavigation = new ExternalNavigationController(this);
        }
        return externalNavigation;
    }

    // Request-header, filename and status formatting live in DownloadToolkit;
    // the three pieces of host state it needs are read directly from this Activity.
    DownloadToolkit downloadToolkit() {
        if (downloadToolkit == null) {
            downloadToolkit = new DownloadToolkit(this);
        }
        return downloadToolkit;
    }

    // ---- native home search overlay ----
    // The card itself lives in HomeSearchOverlayController; the browser state it
    // needs (eligibility, submission, theme) is read directly from this Activity.
    HomeSearchOverlayController homeSearch() {
        if (homeSearchController == null) {
            homeSearchController = new HomeSearchOverlayController(this);
        }
        return homeSearchController;
    }




























    protected void rebuildAdBlockRulesAsync(final boolean notifyUser) {
        if (!activityDestroyed) adBlockRuleLoader.request(!startupReady, notifyUser);
    }

    /** Rule loader dispatches only current-generation results on the UI thread. */
    protected void onAdBlockRulesLoaded(final boolean notifyUser) {
        if (!startupCustomRulesReady) {
            startupCustomRulesReady = true;
            startupReadiness.set(StartupReadiness.FILTERS, true);
            startup().maybeStartFastStartup();
            startup().maybeCompleteStartup();
        }
        nav().refreshCosmeticFilters();
        if (notifyUser) {
            AdBlockEngine.Stats stats = adBlock.getStats();
            toast("过滤器已编译：" + stats.networkRules + " 条网络规则、" + stats.cosmeticRules + " 条外观规则");
            if (webView != null) nav().reloadWebView(webView);
        }
    }

    protected void onAdBlockRulesLoadFailed() {
        // Keep the last published rules and release the startup gate on an explicit failure.
        startupCustomRulesReady = true;
        startupReadiness.set(StartupReadiness.FILTERS, true);
        toast("本地过滤规则未能加载，已保留现有保护，请稍后重试");
        startup().maybeStartFastStartup();
        startup().maybeCompleteStartup();
    }

    /** A compact icon dashboard for the browser menu and settings root. */


















    static boolean compatibilityRelevantError(int errorCode) {
        return errorCode == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE ||
                errorCode == WebViewClient.ERROR_REDIRECT_LOOP ||
                errorCode == WebViewClient.ERROR_UNSUPPORTED_SCHEME ||
                errorCode == WebViewClient.ERROR_UNKNOWN;
    }
























    @Override public void run() { menuSheet().showBrowserSettings(); }

    void showBrowsingSettings() {
        menuSheet().showBrowsingSettings();
    }

    void showExtensionSettings() {
        menuSheet().showExtensionSettings();
    }

    void showPrivacyDataSettings() {
        menuSheet().showPrivacyDataSettings();
    }

    private void showHomeCustomization() {
        homeCustomization().show(new Runnable() {
            @Override public void run() { menuSheet().showMainMenu(); }
        });
    }

    /** Appearance editing is lazy and does not participate in first-page startup. */
    protected HomeCustomizationController homeCustomization() {
        if (homeCustomizationController == null) {
            homeCustomizationController = new HomeCustomizationController(this);
        }
        return homeCustomizationController;
    }

    void showHomeOpenBehaviorChoice() { showHomeOpenBehaviorChoice(false); }

    void showHomeOpenBehaviorChoice(final boolean returnToCustomization) {
        HomeOpenDialogReturn back = new HomeOpenDialogReturn(returnToCustomization);
        final String[] modes = new String[] { HomeOpenPolicy.OPEN_HOME, HomeOpenPolicy.OPEN_CUSTOM_URL,
                HomeOpenPolicy.KEEP_LAST };
        String[] labels = new String[] {
                "打开主页",
                "打开自定义网页",
                "恢复上次标签"
        };
        int checked = 0;
        String current = nav().homeOpenMode();
        for (int i = 0; i < modes.length; i++) if (modes[i].equals(current)) checked = i;
        new AlertDialog.Builder(this).setTitle("每次打开").setSingleChoiceItems(labels, checked,
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        if (HomeOpenPolicy.OPEN_CUSTOM_URL.equals(modes[which])) {
                            showCustomHomeUrlEditor(returnToCustomization);
                            return;
                        }
                        restoreTabs = HomeOpenPolicy.KEEP_LAST.equals(modes[which]);
                        prefs.edit().putString("home_open_mode", modes[which])
                                .putBoolean("restore_tabs", restoreTabs).apply();
                        toast(restoreTabs ? "下次启动将恢复上次内容" : "已设为打开主页");
                        continueHomeOpenSettings(returnToCustomization);
                    }
                }).setNegativeButton("取消", back).setOnCancelListener(back).show();
    }

    private void showCustomHomeUrlEditor(final boolean returnToCustomization) {
        final EditText input = new EditText(this);
        final HomeOpenDialogReturn back = new HomeOpenDialogReturn(returnToCustomization);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("例如：www.example.com");
        input.setText(prefs.getString("home_custom_url", ""));
        input.setSelectAllOnFocus(true);
        input.setPadding(dp(16), dp(8), dp(16), dp(8));
        final AlertDialog dialog = new AlertDialog.Builder(this).setTitle("自定义页面")
                .setMessage("用于主页键、冷启动和新标签；未写协议时使用 HTTPS。")
                .setView(input).setPositiveButton("保存并使用", null)
                .setNegativeButton("取消", back).create();
        dialog.setOnCancelListener(back);
        Dialogs.onPositiveClick(dialog, new View.OnClickListener() {
            @Override public void onClick(View view) {
                String normalized = nav().normalizeConfiguredHomeUrl(input.getText().toString());
                if (normalized.length() == 0) { toast("请输入有效的 HTTP 或 HTTPS 网页地址"); return; }
                boolean saved = prefs.edit().putString("home_open_mode", HomeOpenPolicy.OPEN_CUSTOM_URL)
                        .putString("home_custom_url", normalized).putBoolean("restore_tabs", false).commit();
                if (!saved) { toast("主页设置保存失败"); return; }
                restoreTabs = false;
                dialog.dismiss();
                toast("自定义页面已设为主页");
                continueHomeOpenSettings(returnToCustomization);
            }
        });
        dialog.show();
    }

    private void continueHomeOpenSettings(boolean returnToCustomization) {
        if (returnToCustomization) homeCustomization().continueCustomization();
        else continueSettingsPanel(this);
    }

    protected void continueSettingsPanel(final Runnable action) {
        if (action == null) return;
        postAfterUiTransition(new Runnable() {
            @Override public void run() {
                if (isFinishing() || isDestroyed()) return;
                action.run();
            }
        });
    }

    void postAfterUiTransition(Runnable action) {
        if (action == null) return;
        final View target = rootFrame;
        if (target == null) {
            uiHandler.post(action);
        } else if (target.isAttachedToWindow()) {
            target.postOnAnimation(action);
        } else {
            // onResume is invoked before WindowManager necessarily attaches the decor view. A
            // plain Handler.post here can still run before the first traversal and lets vendor
            // WebView providers drop the initial load. Cross the attach boundary and one frame.
            final Runnable pending = action;
            target.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                    view.removeOnAttachStateChangeListener(this);
                    view.postOnAnimation(pending);
                }
                @Override public void onViewDetachedFromWindow(View view) {}
            });
        }
    }

    void copyText(String label, String text, String confirmation) {
        android.content.ClipboardManager manager = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (manager == null) { toast("剪贴板不可用"); return; }
        manager.setPrimaryClip(android.content.ClipData.newPlainText(label == null ? "Median" : label, text == null ? "" : text));
        toast(confirmation == null || confirmation.length() == 0 ? "已复制" : confirmation);
    }

    void copyPageUrl() {
        String url = webView == null ? null : webView.getUrl();
        if (!isNetworkPage(url)) return;
        copyText("页面地址", url, "页面地址已复制");
    }

    void translatePage() {
        String url = webView == null ? null : webView.getUrl();
        if (!isNetworkPage(url)) return;
        try { startup().loadInput("https://translate.google.com/translate?sl=auto&tl=zh-CN&u=" + URLEncoder.encode(url, "UTF-8")); }
        catch (Exception e) { toast("无法创建翻译地址"); }
    }

    void printPage() {
        if (webView == null || !isNetworkPage(webView.getUrl())) return;
        try {
            PrintManager manager = (PrintManager) getSystemService(PRINT_SERVICE);
            if (manager != null) manager.print(safeTitle(webView.getTitle(), webView.getUrl()),
                    webView.createPrintDocumentAdapter("Median page"), new android.print.PrintAttributes.Builder().build());
        } catch (Exception e) { toast("系统打印服务不可用"); }
    }

    protected void enterPagePictureInPicture() {
        if (webView == null || !isNetworkPage(currentPageUrl)) { toast("当前页面不能进入画中画"); return; }
        try {
            PictureInPictureParams params = new PictureInPictureParams.Builder().setAspectRatio(new Rational(16, 9)).build();
            if (!enterPictureInPictureMode(params)) toast("系统未允许进入画中画");
        } catch (Exception e) { toast("画中画不可用：" + safeMessage(e)); }
    }

    String triStateLabel(int value, String inherit) {
        return value == SiteSettingsStore.ALLOW ? "允许" : (value == SiteSettingsStore.BLOCK ? "阻止" : inherit);
    }

    int nextTriState(int value) {
        if (value == SiteSettingsStore.INHERIT) return SiteSettingsStore.ALLOW;
        if (value == SiteSettingsStore.ALLOW) return SiteSettingsStore.BLOCK;
        return SiteSettingsStore.INHERIT;
    }





    protected boolean reduceMotion() {
        return MODE_POWER_SAVE.equals(performanceMode);
    }


    protected String clipboardText() {
        ClipboardManager manager = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (manager == null || !manager.hasPrimaryClip() || manager.getPrimaryClip() == null ||
                manager.getPrimaryClip().getItemCount() == 0) return "";
        CharSequence text = manager.getPrimaryClip().getItemAt(0).coerceToText(this);
        return text == null ? "" : text.toString().trim();
    }

    protected String resolveHttpsUrl(String baseUrl, String candidate, String label) throws Exception {
        String resolved = baseUrl == null || baseUrl.length() == 0
                ? NetworkSecurity.parseHttpsUrl(candidate).toString()
                : new URL(new URL(baseUrl), candidate).toString();
        if (!resolved.startsWith("https://")) throw new IllegalArgumentException(label + " 只允许 HTTPS：" + resolved);
        return resolved;
    }

    protected String guessResourceMime(String url) {
        String lower = url.toLowerCase(Locale.US);
        if (lower.matches(".*\\.(css)(?:[?#].*)?$")) return "text/css";
        if (lower.matches(".*\\.(js|mjs)(?:[?#].*)?$")) return "text/javascript";
        if (lower.matches(".*\\.(json)(?:[?#].*)?$")) return "application/json";
        if (lower.matches(".*\\.(png)(?:[?#].*)?$")) return "image/png";
        if (lower.matches(".*\\.(jpe?g)(?:[?#].*)?$")) return "image/jpeg";
        if (lower.matches(".*\\.(svg)(?:[?#].*)?$")) return "image/svg+xml";
        if (lower.matches(".*\\.(webp)(?:[?#].*)?$")) return "image/webp";
        if (lower.matches(".*\\.(txt|md|html?)(?:[?#].*)?$")) return "text/plain;charset=utf-8";
        return "application/octet-stream";
    }

    protected String preferredUpdateUrl(UserScriptStore.Script script) {
        if (script == null) return "";
        if ("none".equalsIgnoreCase(script.updateUrl) || "none".equalsIgnoreCase(script.downloadUrl)) return "";
        if (script.downloadUrl.length() > 0) return script.downloadUrl;
        if (script.sourceUrl.length() > 0) return script.sourceUrl;
        if (script.updateUrl.length() > 0) return script.updateUrl;
        return script.sourceUrl;
    }

    protected int compareVersions(String left, String right) {
        String l = left == null ? "" : left.trim();
        String r = right == null ? "" : right.trim();
        int plus = l.indexOf('+'); if (plus >= 0) l = l.substring(0, plus);
        plus = r.indexOf('+'); if (plus >= 0) r = r.substring(0, plus);
        String[] lp = l.split("-", 2);
        String[] rp = r.split("-", 2);
        String[] a = lp[0].split("[._]");
        String[] b = rp[0].split("[._]");
        int count = Math.max(a.length, b.length);
        for (int i = 0; i < count; i++) {
            String av = i < a.length ? a[i] : "0";
            String bv = i < b.length ? b[i] : "0";
            int comparison = compareVersionPart(av, bv, false);
            if (comparison != 0) return comparison;
        }
        boolean aPre = lp.length > 1 && lp[1].length() > 0;
        boolean bPre = rp.length > 1 && rp[1].length() > 0;
        if (aPre != bPre) return aPre ? -1 : 1;
        if (!aPre) return 0;
        a = lp[1].split("[._-]");
        b = rp[1].split("[._-]");
        count = Math.max(a.length, b.length);
        for (int i = 0; i < count; i++) {
            if (i >= a.length) return -1;
            if (i >= b.length) return 1;
            int comparison = compareVersionPart(a[i], b[i], true);
            if (comparison != 0) return comparison;
        }
        return 0;
    }

    private int compareVersionPart(String left, String right, boolean numericBeforeText) {
        boolean leftNumber = left.matches("[0-9]+");
        boolean rightNumber = right.matches("[0-9]+");
        if (leftNumber && rightNumber) {
            try { return Long.compare(Long.parseLong(left), Long.parseLong(right)); }
            catch (NumberFormatException ignored) {
                if (left.length() != right.length()) return left.length() < right.length() ? -1 : 1;
                return left.compareTo(right);
            }
        }
        if (numericBeforeText && leftNumber != rightNumber) return leftNumber ? -1 : 1;
        return left.compareToIgnoreCase(right);
    }

    protected String resourceSignature(UserScriptStore.Script script) {
        StringBuilder value = new StringBuilder();
        for (UserScriptStore.Script.Resource resource : script.resources) {
            value.append(resource.name).append(':').append(resource.url).append(':').append(UrlCleaner.stableId(resource.base64)).append(';');
        }
        return value.toString();
    }

    static void centerDialogTitle(final AlertDialog dialog, final String titleText) {
        if (dialog == null || dialog.getWindow() == null) return;
        final View decor = dialog.getWindow().getDecorView();
        applyCenteredTitle(decor, titleText);
        // Re-apply after the first layout pass in case the platform resets gravity/width.
        decor.post(new Runnable() {
            @Override public void run() { applyCenteredTitle(decor, titleText); }
        });
    }

    private static void applyCenteredTitle(View decor, String titleText) {
        if (decor == null) return;
        // Platform/Material AlertDialog uses android:id/alertTitle, not android.R.id.title.
        int alertTitleId = Resources.getSystem().getIdentifier("alertTitle", "id", "android");
        View found = alertTitleId != 0 ? decor.findViewById(alertTitleId) : null;
        if (!(found instanceof TextView)) found = decor.findViewById(android.R.id.title);
        if (!(found instanceof TextView) && titleText != null) {
            found = findTextViewByText(decor, titleText);
        }
        if (!(found instanceof TextView)) return;
        TextView title = (TextView) found;
        ViewGroup.LayoutParams lp = title.getLayoutParams();
        if (lp != null && lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            title.setLayoutParams(lp);
        }
        title.setGravity(Gravity.CENTER_HORIZONTAL
                | (title.getGravity() & Gravity.VERTICAL_GRAVITY_MASK));
        title.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
    }

    private static TextView findTextViewByText(View view, String text) {
        if (view instanceof TextView && text.equals(((TextView) view).getText().toString())) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView hit = findTextViewByText(group.getChildAt(i), text);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    /** Prevents oversized WebView history bundles from exhausting RAM or Binder saved state. */
    protected static Bundle captureWebViewState(WebView view) {
        if (view == null) return null;
        Bundle state = new Bundle();
        Parcel parcel = null;
        try {
            if (view.saveState(state) == null) return null;
            parcel = Parcel.obtain();
            state.writeToParcel(parcel, 0);
            return parcel.dataSize() <= MAX_WEBVIEW_STATE_BYTES ? state : null;
        } catch (RuntimeException ignored) {
            return null;
        } finally {
            if (parcel != null) parcel.recycle();
        }
    }

    static boolean restoreWebViewState(WebView view, Bundle state) {
        if (view == null || state == null) return false;
        try { return view.restoreState(state) != null; }
        catch (RuntimeException ignored) { return false; }
    }

    void recoverFromRendererLoss() {
        if (activityDestroyed || isFinishing() || webContainer == null) {
            rendererRecoveryPending = false;
            return;
        }
        // Renderer loss invalidates every pending page enhancement. Advance the generation
        // before replacing views so work queued for the dead renderer cannot target its replacement.
        startup().advanceNavigationSequence();
        preparedInjection = null;
        String reloadUrl = currentPageUrl;
        if (reloadUrl == null || reloadUrl.length() == 0) reloadUrl = HOME_URL;
        if (customView != null) exitFullscreen();
        ArrayList<WebView> affected = new ArrayList<WebView>();
        for (BrowserTab tab : tabs().list) {
            if (tab.liveView != null && !affected.contains(tab.liveView)) {
                chrome().updateTabForView(tab.liveView, tab.liveView.getUrl(), tab.liveView.getTitle());
                affected.add(tab.liveView);
            }
            tab.liveView = null;
            tab.state = null;
        }
        for (WebView view : affected) destroyWebView(view);

        BrowserTab active = tabs().activeIndex >= 0 && tabs().activeIndex < tabs().list.size() ? tabs().list.get(tabs().activeIndex) : null;
        webView = chrome().createConfiguredWebView();
        applyPerformanceMode(webView);
        if (active != null) {
            chrome().bindWebViewToTab(active, webView);
            active.lastActiveAt = SystemClock.uptimeMillis();
        }
        webContainer.removeAllViews();
        webContainer.addView(webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (activityResumed) webView.onResume();
        currentPageUrl = reloadUrl;
        currentPageHost = hostOf(reloadUrl);
        pageHosts.put(webView, currentPageHost);
        adBlockActiveByView.put(webView, Boolean.valueOf(adPicker().isAdBlockActiveForHost(currentPageHost)));
        rendererRecoveryPending = false;
        if (isHomeUrl(reloadUrl)) startup().showHome();
        else if (isQrScannerUrl(reloadUrl)) qr().showQrScannerPage();
        else nav().loadNetworkUrl(webView, reloadUrl);
        requestChromeUpdate();
        toast("网页渲染进程已恢复");
    }

    protected void destroyWebView(WebView view) {
        if (view == null) return;
        initialNavigationGuards.remove(view);
        navigationGestureGuards.remove(view);
        navigationSourceDocuments.remove(view);
        mainFrameNavigationContexts.remove(view);
        popupSourceDocuments.remove(view);
        startedPageUrls.remove(view);
        unresponsiveWebViews.remove(view);
        scriptTabIds.remove(view);
        scriptDocumentGenerations.remove(view);
        script().removeDocumentStartUserScripts(view);
        connectionHints.removeConnectionHintScript(view);
        pageHosts.remove(view);
        adBlockActiveByView.remove(view);
        mobileUserAgents.remove(view);
        appliedSiteSettings.remove(view);
        cosmeticInjected.remove(view);
        trustedHomeViews.remove(view);
        customHomeViews.remove(view);
        adPickerViews.remove(view);
        adPickerSessions.remove(view);
        qrScannerViews.remove(view);
        renderedHomeKeys.remove(view);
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

    protected String safeTitle(String title, String url) {
        String value = title == null || title.trim().length() == 0 ? url : title.trim();
        if (isHomeUrl(url)) value = "主页";
        else if (isQrScannerUrl(url)) value = "扫描二维码";
        return UiText.ellipsize(value, 34);
    }

    void enterFullscreen(View view, WebChromeClient.CustomViewCallback callback) {
        if (customView != null) {
            callback.onCustomViewHidden();
            return;
        }
        customView = view;
        customViewCallback = callback;
        // 全部固定竖屏：不再记录/恢复进入全屏前的方向
        // previousOrientation = getRequestedOrientation();
        previousSystemUi = getWindow().getDecorView().getSystemUiVisibility();
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        browserChrome.setVisibility(View.GONE);
        rootFrame.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        view.requestFocus(View.FOCUS_DOWN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        chrome().setImmersiveSystemBars(true);
        rootFrame.requestApplyInsets();
        // 全部固定竖屏：全屏视频也保持竖屏，不再强制横屏
        // setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }

    protected void exitFullscreen() {
        if (customView == null) return;
        rootFrame.removeView(customView);
        customView = null;
        browserChrome.setVisibility(View.VISIBLE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(previousSystemUi);
        chrome().setImmersiveSystemBars(chromeHiddenByScroll);
        rootFrame.requestApplyInsets();
        // 全部固定竖屏：退出全屏无需恢复方向，继续保持竖屏
        // setRequestedOrientation(previousOrientation);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        if (customViewCallback != null) customViewCallback.onCustomViewHidden();
        customViewCallback = null;
        chrome().resetWebViewTransform(webView);
        if (webView != null) webView.requestFocus(View.FOCUS_DOWN);
    }

    static boolean sameCredentialDocument(String expected, String actual) {
        return expected != null && actual != null && UrlCleaner.sameOrigin(expected, actual) &&
                navigationDocumentUrl(expected).equals(navigationDocumentUrl(actual));
    }



    protected void secureDialog(final AlertDialog dialog) {
        if (dialog != null && dialog.getWindow() != null)
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

















    protected void applyPerformanceMode() {
        for (BrowserTab tab : tabs().list) if (tab.liveView != null) applyPerformanceMode(tab.liveView);
        tabs().enforceHotWebViewLimit();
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
            boolean active = target == webView;
            target.setRendererPriorityPolicy(active ? WebView.RENDERER_PRIORITY_IMPORTANT : WebView.RENDERER_PRIORITY_BOUND, !active);
        } catch (RuntimeException ignored) {
        }
    }

    void applyDesktopMode() {
        for (BrowserTab tab : tabs().list) if (tab.liveView != null) applyDesktopMode(tab.liveView);
    }

    void applyDesktopMode(WebView target) {
        if (target == null) return;
        WebSettings settings = target.getSettings();
        applyDesktopMode(target, settings, settings.getUserAgentString());
    }

    void applyDesktopMode(WebView target, WebSettings settings) {
        applyDesktopMode(target, settings, settings.getUserAgentString());
    }

    void applyDesktopMode(WebView target, WebSettings settings, String currentUserAgent) {
        SiteSettingsStore.SiteSettings site = siteSettingsStore == null ? new SiteSettingsStore.SiteSettings() : siteSettingsStore.forHost(chrome().pageHostFor(target));
        int desktop = site.get(SiteSettingsStore.DESKTOP);
        boolean enabled = desktop == SiteSettingsStore.ALLOW || (desktop == SiteSettingsStore.INHERIT && desktopMode);
        String mobile = mobileUserAgents.get(target);
        if (mobile == null || mobile.length() == 0) {
            mobile = WebViewPolicy.mobileUserAgent(currentUserAgent);
            mobileUserAgents.put(target, mobile);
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

    private String desktopUserAgent(String mobile) {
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
        pageHosts.put(target, normalized);
        if (target == webView) currentPageHost = normalized;
        adBlockActiveByView.put(target, Boolean.valueOf(adPicker().isAdBlockActiveForHost(normalized)));
        SiteSettingsStore.SiteSettings site = siteSettingsStore == null ? new SiteSettingsStore.SiteSettings() : siteSettingsStore.forHost(normalized);
        String configKey = normalized + '|' + site.packedStates() +
                '|' + desktopMode + '|' + nightMode + '|' + acceptThirdPartyCookies;
        if (configKey.equals(appliedSiteSettings.get(target))) return;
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
                (thirdPartyCookies == SiteSettingsStore.INHERIT && acceptThirdPartyCookies);
        CookieManager.getInstance().setAcceptThirdPartyCookies(target, allowThirdParty);
        applyDesktopMode(target, settings);
        applyDarkMode(target, settings);
        appliedSiteSettings.put(target, configKey);
    }

    boolean shouldCleanTracking(String host) {
        SiteSettingsStore.SiteSettings site = siteSettingsStore == null ? null : siteSettingsStore.forHost(host);
        if (site != null && site.compatibilityMode()) return false;
        int tracking = site == null ? SiteSettingsStore.INHERIT : site.get(SiteSettingsStore.TRACKING_PROTECTION);
        return tracking == SiteSettingsStore.ALLOW ||
                (tracking == SiteSettingsStore.INHERIT && cleanTrackingParameters);
    }

    void applyCookiePolicyToAll() {
        for (BrowserTab tab : tabs().list) {
            if (tab.liveView == null) continue;
            appliedSiteSettings.remove(tab.liveView);
            applySiteSettings(tab.liveView, chrome().pageHostFor(tab.liveView));
        }
        scheduleCookieFlush();
    }








    protected void applyDarkMode(WebView target) {
        if (target == null) return;
        applyDarkMode(target, target.getSettings());
    }

    protected void applyDarkMode(WebView target, WebSettings settings) {
        boolean enabled = darkModeEnabled(target);
        target.setBackgroundColor(enabled ? DARK_WEB : WHITE);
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

    private boolean darkModeEnabled(WebView target) {
        String host = chrome().pageHostFor(target);
        SiteSettingsStore.SiteSettings site = siteSettingsStore == null
                ? new SiteSettingsStore.SiteSettings() : siteSettingsStore.forHost(host);
        int dark = site.get(SiteSettingsStore.DARK);
        boolean enabled = dark == SiteSettingsStore.ALLOW || (dark == SiteSettingsStore.INHERIT && nightMode);
        return enabled && !isInternalBrowserUrl(target == null ? null : target.getUrl());
    }

    boolean isMediaCompatibilityHost(String host) {
        if (host == null) return false;
        String value = host.toLowerCase(Locale.US);
        return value.equals("youtube.com") || value.endsWith(".youtube.com") || value.equals("youtu.be") ||
                value.equals("youtube-nocookie.com") || value.endsWith(".youtube-nocookie.com");
    }

    protected boolean isNetworkPage(String url) {
        return url != null && !isReservedInternalHost(url) &&
                (url.regionMatches(true, 0, "https://", 0, 8) ||
                        url.regionMatches(true, 0, "http://", 0, 7));
    }

    static boolean sameSecureOrigin(String origin, String pageUrl) {
        try {
            URL expected = NetworkSecurity.parseHttpsUrl(origin);
            URL current = NetworkSecurity.parseHttpsUrl(pageUrl);
            return NetworkSecurity.sameOrigin(expected, current);
        } catch (Exception ignored) { return false; }
    }

    boolean shouldUpgradeHttp(String url) {
        if (!httpsOnly || url == null || !url.regionMatches(true, 0, "http://", 0, 7)) return false;
        String host = hostOf(url);
        SiteSettingsStore.SiteSettings site = siteSettingsStore == null ? null : siteSettingsStore.forHost(host);
        if (site != null && site.compatibilityMode()) return false;
        return host.length() > 0 && !host.endsWith(".onion") && !NetworkSecurity.isObviouslyLocalHost(host);
    }

    String externalAppMode() {
        return externalNavigation().externalAppMode();
    }







    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (nativeQrScanner != null) nativeQrScanner.onPermissionResult(requestCode, grantResults);
        boolean granted = grantResults.length > 0;
        for (int result : grantResults) if (result != PackageManager.PERMISSION_GRANTED) granted = false;
        if (requestCode == WEB_PERMISSION_REQUEST && pendingPermissionRequest != null) {
            if (granted && pendingWebPermissionResources != null && pendingPermissionView == webView &&
                    pendingPermissionOrigin != null && sameSecureOrigin(pendingPermissionOrigin, webView.getUrl()))
                pendingPermissionRequest.grant(pendingWebPermissionResources);
            else pendingPermissionRequest.deny();
            permissions().clearPendingWebPermission(false);
        } else if (requestCode == GEOLOCATION_PERMISSION_REQUEST && pendingGeolocationCallback != null) {
            boolean locationGranted = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            pendingGeolocationCallback.invoke(pendingGeolocationOrigin,
                    locationGranted && pendingGeolocationView == webView &&
                            sameSecureOrigin(pendingGeolocationOrigin, webView.getUrl()), false);
            pendingGeolocationCallback = null;
            pendingGeolocationOrigin = null;
            pendingGeolocationView = null;
        }
    }

    void updateChrome() {
        requestChromeUpdate();
    }

    protected void requestChromeUpdate() {
        if (chromeUpdatePending || webView == null) return;
        chromeUpdatePending = true;
        Runnable update = new Runnable() {
            @Override public void run() {
                chromeUpdatePending = false;
                performChromeUpdate();
            }
        };
        rootFrame.postOnAnimation(update);
    }

    private void performChromeUpdate() {
        if (webView == null) return;
        chrome().updateImmersivePageLayout();
        updateAddressBar();
        homeSearch().sync();
        boolean canBack = webView.canGoBack();
        boolean canForward = webView.canGoForward();
        EdgeNavigationController.updateSystemGestureExclusion(webView, edgeNavigationEnabled,
                canBack, canForward);
        if (renderedBackEnabled == null || renderedBackEnabled.booleanValue() != canBack) {
            renderedBackEnabled = Boolean.valueOf(canBack);
            backButton.setEnabled(canBack);
            backButton.setAlpha(canBack ? 1f : .32f);
        }
        if (renderedForwardEnabled == null || renderedForwardEnabled.booleanValue() != canForward) {
            renderedForwardEnabled = Boolean.valueOf(canForward);
            forwardButton.setEnabled(canForward);
            forwardButton.setAlpha(canForward ? 1f : .32f);
        }
        int tabCount = tabs().list.size();
        if (renderedTabCount == null || renderedTabCount.intValue() != tabCount) {
            renderedTabCount = Integer.valueOf(tabCount);
            tabButton.setCount(tabCount);
        }
        boolean shieldActive = adPicker().isAdBlockActiveForHost(currentPageHost);
        if (renderedShieldActive == null || renderedShieldActive.booleanValue() != shieldActive) {
            renderedShieldActive = Boolean.valueOf(shieldActive);
            shieldButton.setActive(shieldActive);
        }
    }

    void updateAddressBar() {
        updateAddressBar(false);
    }

    /** Tab switches must reset the visible host even if the address field still holds focus. */
    void updateAddressBar(boolean force) {
        if (addressBar == null || (!force && addressBar.hasFocus())) return;
        String url = currentPageUrl;
        String display = "";
        if (isQrScannerUrl(url)) {
            display = "扫描二维码";
        } else if (url != null && !isHomeUrl(url) && !"about:blank".equals(url)) {
            String host = currentPageHost;
            if (host != null && host.length() > 0) {
                Uri uri = currentUri();
                String scheme = uri == null ? "" : uri.getScheme();
                display = (scheme == null || scheme.length() == 0 ? "" : scheme.toLowerCase(Locale.US) + "://") + host;
            } else {
                display = url;
            }
        }
        if (!display.equals(renderedAddress) || !display.contentEquals(addressBar.getText())) {
            renderedAddress = display;
            addressBar.setText(display);
        }
    }

    void scheduleProgressUpdate(int progress) {
        pendingProgress = progress;
        if (progressUpdatePending || webView == null) return;
        progressUpdatePending = true;
        Runnable update = new Runnable() {
            @Override public void run() {
                progressUpdatePending = false;
                int value = pendingProgress;
                if (value >= 100) {
                    // A navigation can begin while the previous 100% fade is still running.
                    // Cancel that end action before starting the new terminal fade.
                    chrome().cancelViewAnimationIfRunning(progressBar);
                    if (renderedProgress != 100) Motion.animateProgress(progressBar, renderedProgress, 100, reduceMotion());
                    renderedProgress = 100;
                    if (progressBar.getVisibility() != View.GONE) {
                        chrome().cancelViewAnimationIfRunning(progressBar);
                        progressBar.animate().alpha(0f).setDuration(reduceMotion() ? 70L : 130L).withEndAction(new Runnable() {
                            @Override public void run() { progressBar.setVisibility(View.GONE); progressBar.setAlpha(1f); }
                        }).start();
                    }
                    return;
                }
                if (renderedProgress >= 0 && renderedProgress < 100 && Math.abs(value - renderedProgress) < settingsPanels().progressStep()) return;
                int previous = renderedProgress;
                renderedProgress = value;
                if (immersiveGestureActive) {
                    chrome().cancelViewAnimationIfRunning(progressBar);
                    chrome().syncChromeProgress(immersiveGestureOffset);
                    Motion.animateProgress(progressBar, previous, value, reduceMotion());
                    return;
                }
                if (chromeHiddenByScroll || isInPictureInPictureMode()) {
                    chrome().cancelViewAnimationIfRunning(progressBar);
                    progressBar.setVisibility(View.GONE);
                    return;
                }
                // Retire the old completion callback before exposing progress for a new load.
                if (previous == 100) chrome().cancelViewAnimationIfRunning(progressBar);
                progressBar.setAlpha(1f);
                if (progressBar.getVisibility() != View.VISIBLE) {
                    progressBar.setAlpha(0f);
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.animate().alpha(1f).setDuration(100L).start();
                }
                Motion.animateProgress(progressBar, previous, value, reduceMotion());
            }
        };
        rootFrame.postOnAnimation(update);
    }

    Uri currentUri() {
        try {
            String url = currentPageUrl;
            return url == null ? null : Uri.parse(url);
        } catch (RuntimeException e) {
            return null;
        }
    }

    protected String currentHost() {
        return currentPageHost == null ? "" : currentPageHost;
    }

    protected boolean isCurrentPageCallback(WebView source, long sequence) {
        return !activityDestroyed && source != null && source == webView && sequence == navigationSequence;
    }

    protected String hostOf(String url) { return navigationCoordinator().hostOf(url); }

    protected boolean isHomeUrl(String url) {
        return UrlCleaner.isInternalPage(url, "median.invalid");
    }

    boolean isInternalBrowserUrl(String url) {
        if (!isReservedInternalHost(url)) return false;
        try { return "https".equalsIgnoreCase(Uri.parse(url).getScheme()); }
        catch (RuntimeException ignored) { return false; }
    }

    boolean isReservedInternalHost(String url) { return navigationCoordinator().isReservedInternalHost(url); }

    protected static String navigationDocumentUrl(String url) {
        if (url == null) return "";
        int fragment = url.indexOf('#');
        return fragment < 0 ? url : url.substring(0, fragment);
    }

    protected boolean isQrScannerUrl(String url) { return navigationCoordinator().isQrScannerUrl(url); }

    protected GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    protected android.graphics.drawable.Drawable sheetHandleDrawable() {
        return new android.graphics.drawable.InsetDrawable(
                roundRect(nightMode ? 0x505f6368 : 0x365f6368, 2), 0, dp(14), 0, dp(14));
    }

    protected void finishFileChooser(Uri[] result) {
        ValueCallback<Uri[]> callback = fileChooserCallback;
        fileChooserCallback = null;
        fileChooserView = null;
        fileChooserDocumentUrl = "";
        if (callback != null) try { callback.onReceiveValue(result); } catch (RuntimeException ignored) {}
    }

    protected int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    protected void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    protected String safeMessage(Exception e) {
        return ErrorText.message(e, 180);
    }

    protected void updateFilterSubscriptions(boolean automatic) {
        protection().updateFilterSubscriptions(automatic);
    }

    protected void persistSession() {
        if (dataStore == null) return;
        tabs().saveCurrentTab();
        ArrayList<BrowserDataStore.SessionTab> snapshot = new ArrayList<BrowserDataStore.SessionTab>();
        for (BrowserTab tab : tabs().list) snapshot.add(new BrowserDataStore.SessionTab(tab.title, tab.url, tab.pinned));
        dataStore.saveSession(snapshot, tabs().activeIndex);
    }

    protected static boolean isExternalHttpIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null) return false;
        try {
            NetworkSecurity.parseHttpUrl(intent.getData().toString());
            return true;
        } catch (Exception ignored) { return false; }
    }

    protected void handleBrowserBack() {
        if (nativeQrScanner != null) {
            qr().dismissNativeScannerOverlay();
            qr().returnFromQrScanner();
        } else if (overlayDismissInProgress) {
            return;
        } else if (activeOverlay != null) {
            chrome().navigateOverlayBack();
        } else if (customView != null) {
            exitFullscreen();
        } else if (webView != null && adPickerSessions.containsKey(webView)) {
            adPicker().finishAdPickerSession(webView, adPickerSessions.get(webView));
        } else if (webView != null && webView.canGoBack()) {
            nav().goBackWebView(webView);
            startup().scheduleRestoredHomeRepair(webView);
        } else if (tabs().list.size() > 1) {
            tabs().closeCurrentTab();
        } else {
            if (clearDataOnExit) settingsPanels().clearDataForExit();
            finishAfterTransition();
        }
    }

    protected void trimRuntimeCaches(boolean severe) {
        preparedInjection = null;
        adBlock.trimMemory();
        if (scriptStore != null) scriptStore.trimMemory();
        if (services != null) services.trimMemory();
        // The active WebView owns the rendered document; these Java strings are rebuildable.
        cachedHomeKey = "";
        cachedHomeHtml = "";
        if (severe) scriptTabValues.trimMemory();
    }

    // ---- B6: package-private bridges formerly supplied by anonymous Host adapters ----
    // from LibrarySheetController.setOverlayState
    void setOverlayState(View panel, boolean sheet, Runnable backAction, Runnable dismissAction) {
        activeOverlayPanel = panel;
                            activeOverlaySheet = sheet;
                            activeOverlayBackAction = backAction;
                            activeOverlayDismissAction = dismissAction;
    }
    // from LibrarySheetController.offlinePageCount
    int offlinePageCount() {
        return services == null || services.offlinePages() == null ? 0 : services.offlinePages().getAll().size();
    }
    // from MenuSheetController.toggleDesktopMode
    void toggleDesktopMode() {
        desktopMode = !desktopMode;
                            prefs.edit().putBoolean("desktop", desktopMode).apply();
                            applyDesktopMode();
                            nav().reloadWebView(webView);
    }
    // from MenuSheetController.toggleAdBlock
    void toggleAdBlock() {
        adBlockEnabled = !adBlockEnabled;
                            prefs.edit().putBoolean("adblock", adBlockEnabled).apply();
                            adBlockActiveByView.clear();
                            if (webView != null && isNetworkPage(currentPageUrl)) nav().reloadWebView(webView);
    }
    // from MenuSheetController.toggleEdgeNavigation
    void toggleEdgeNavigation() {
        edgeNavigationEnabled = !edgeNavigationEnabled;
                            prefs.edit().putBoolean("edge_navigation", edgeNavigationEnabled).apply();
    }
    // from MenuSheetController.toggleHttpsOnly
    void toggleHttpsOnly() {
        httpsOnly = !httpsOnly;
                            prefs.edit().putBoolean("https_only", httpsOnly).apply();
    }
    // from MenuSheetController.toggleCleanTrackingParameters
    void toggleCleanTrackingParameters() {
        cleanTrackingParameters = !cleanTrackingParameters;
                            prefs.edit().putBoolean("clean_tracking_parameters", cleanTrackingParameters).apply();
    }
    // from MenuSheetController.toggleAcceptThirdPartyCookies
    void toggleAcceptThirdPartyCookies() {
        acceptThirdPartyCookies = !acceptThirdPartyCookies;
                            prefs.edit().putBoolean("accept_third_party_cookies", acceptThirdPartyCookies).apply();
                            applyCookiePolicyToAll();
    }
    // from MenuSheetController.toggleImmersiveScrollChrome
    void toggleImmersiveScrollChrome() {
        immersiveScrollChrome = !immersiveScrollChrome;
                            prefs.edit().putBoolean("immersive_scroll_chrome", immersiveScrollChrome).apply();
                            chrome().updateImmersivePageLayout();
                            if (!immersiveScrollChrome) chrome().showBrowserChrome(false);
    }
    // from MenuSheetController.toggleClearDataOnExit
    void toggleClearDataOnExit() {
        clearDataOnExit = !clearDataOnExit;
                            prefs.edit().putBoolean("clear_data_on_exit", clearDataOnExit).apply();
    }
    // from ProtectionController.pageBlockedCount
    int pageBlockedCount() {
        return Math.max(0, adBlock.getBlockedCount() - blockedAtPageStart);
    }
    // from ProtectionController.filters
    FilterSubscriptionStore filters() {
        return services.filters();
    }
    // from ProtectionController.adBlockStats
    AdBlockEngine.Stats adBlockStats() {
        return adBlock.getStats();
    }
    // from ProtectionController.updateEnabledSubscriptions
    void updateEnabledSubscriptions(boolean automatic, FilterSubscriptionStore.Callback callback) {
        services.filters().updateEnabled(automatic, callback);
    }
    // from ProtectionController.toggleAdBlockFromProtection
    void toggleAdBlockFromProtection() {
        adBlockEnabled = !adBlockEnabled;
                            prefs.edit().putBoolean("adblock", adBlockEnabled).apply();
                            adBlockActiveByView.clear();
                            chrome().dismissOverlayForNavigation();
                            if (webView != null && isNetworkPage(currentPageUrl)) nav().reloadWebView(webView);
    }
    // from ProtectionController.toggleSiteExceptionForHost
    void toggleSiteExceptionForHost(String host, String matchedException) {
        HashSet<String> updated = new HashSet<String>(siteExceptions);
                            if (matchedException != null) updated.remove(matchedException); else updated.add(host);
                            siteExceptions = updated;
                            prefs.edit().putStringSet("site_exceptions", new HashSet<String>(updated)).apply();
                            adBlockActiveByView.clear();
                            chrome().dismissOverlayForNavigation();
                            if (webView != null && isNetworkPage(currentPageUrl)) nav().reloadWebView(webView);
    }
    // from ProtectionController.loadNetworkUrlOnActive
    void loadNetworkUrlOnActive(String url) {
        nav().loadNetworkUrl(webView, url);
    }
    // from DownloadToolkit.downloadManager
    DownloadManager downloadManager() {
        return (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
    }
    // from HomeSearchOverlayController.isEligible
    boolean isEligible() {
        return startupReady && webView != null && isHomeUrl(webView.getUrl()) &&
                                    trustedHomeViews.contains(webView) && !customHomeViews.contains(webView) &&
                                    activeOverlay == null && customView == null && !isInPictureInPictureMode() &&
                                    startup().homePageConfig().showSearch;
    }
    // from HomeSearchOverlayController.submitSearch
    void submitSearch(String value) {
        inputCoordinator().hideKeyboard();
                            inputCoordinator().prepareSubmittedNavigation(new Runnable() {
                                @Override public void run() {
                                    startup().loadInput(value);
                                    updateAddressBar();
                                }
                            });
    }

    // Shared Activity state read directly by controllers (Host cleanup, B6/B7).
    boolean imageTaskExecutorAvailable() {
        return scriptExecutor != null && !scriptExecutor.isShutdown();
    }

    void refreshHomeIfVisible() {
        if (isHomeUrl(currentPageUrl)) startup().showHome();
    }

    boolean isLiveCurrentPageCallback(WebView source, long sequence) {
        return !exitDataCleared && isCurrentPageCallback(source, sequence);
    }

    boolean canConnectUserScript(String scriptId, String url, String pageUrl) {
        return scriptStore.canConnect(scriptId, url, pageUrl);
    }

    boolean executeScriptNetworkTask(Runnable task) {
        if (scriptNetworkExecutor == null || scriptNetworkExecutor.isShutdown())
            throw new RejectedExecutionException("脚本网络服务不可用");
        return executeTask(scriptNetworkExecutor, task);
    }

    boolean isCurrentScriptRequestDocument(WebView source, String token, String scriptId,
                                           long documentGeneration) {
        if (activityDestroyed || source == null) return false;
        String expected = scriptBridgeTokens.get(source);
        String current = source.getUrl();
        Long generation = scriptDocumentGenerations.get(source);
        return expected != null && token.equals(expected) &&
                documentGeneration == (generation == null ? 0L : generation.longValue()) &&
                scriptStore.matchesUrl(scriptId, current);
    }

    private BrowserChromeController browserChromeController;

    protected BrowserChromeController chrome() {
        if (browserChromeController == null) browserChromeController = new BrowserChromeController(this);
        return browserChromeController;
    }

    private NavigationRequestController navigationRequestController;

    protected NavigationRequestController nav() {
        if (navigationRequestController == null) navigationRequestController = new NavigationRequestController(this);
        return navigationRequestController;
    }

    private AdPickerController adPickerController;

    protected AdPickerController adPicker() {
        if (adPickerController == null) adPickerController = new AdPickerController(this);
        return adPickerController;
    }


    private SiteSettingsController siteSettingsController;

    protected SiteSettingsController siteSettings() {
        if (siteSettingsController == null) siteSettingsController = new SiteSettingsController(this);
        return siteSettingsController;
    }


    private QrScannerController qrController;

    protected QrScannerController qr() {
        if (qrController == null) qrController = new QrScannerController(this);
        return qrController;
    }


    private PageToolsController pageToolsController;

    protected PageToolsController pageTools() {
        if (pageToolsController == null) pageToolsController = new PageToolsController(this);
        return pageToolsController;
    }

    private StartupController startupController;

    protected StartupController startup() {
        if (startupController == null) startupController = new StartupController(this);
        return startupController;
    }

    private AppearanceController appearanceController;

    protected AppearanceController appearance() {
        if (appearanceController == null) appearanceController = new AppearanceController(this);
        return appearanceController;
    }


    private SettingsPanelController settingsPanelController;

    protected SettingsPanelController settingsPanels() {
        if (settingsPanelController == null) settingsPanelController = new SettingsPanelController(this);
        return settingsPanelController;
    }


    private PermissionController permissionController;

    protected PermissionController permissions() {
        if (permissionController == null) permissionController = new PermissionController(this);
        return permissionController;
    }
}
