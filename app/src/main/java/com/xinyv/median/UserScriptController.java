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

/**
 * Owns the user-script subsystem: the GM_* bridge, document-start registration, the
 * install/import flows and the script center panels. Moved verbatim out of BrowserCore;
 * behavior and message text are unchanged.
 *
 * Allowed BrowserCore members (add to this list before reaching for anything new):
 *   state   webView, tabs, scriptStore, userScriptNetwork, scriptExecutor, scriptNetworkExecutor,
 *           scriptBridgeTokens, scriptHandlers, scriptTabIds, scriptTabValues,
 *           documentStartScriptViews, scriptDocumentGenerations, startupScriptToken,
 *           startupScriptPayloads, startupScriptPayloadsApplied, scriptDownloadInProgress,
 *           startupReady, startupDataReady, activityResumed, activityDestroyed, services, uiHandler
 *   actions dp, toast, showActionSheet, safeMessage, executeTask, isNetworkPage, isHttpUrl,
 *           isHomeUrl, resolveHttpsUrl, currentHost, hostOf, openUrlInNewTab, reloadWebView,
 *           loadNetworkUrl, configureWebView, bridgeOk, bridgeError, clipboardText
 */
final class UserScriptController {
    private static final int SCRIPT_ASSET_MAX_BYTES = 8 * 1024 * 1024;
    private static final int SCRIPT_BRIDGE_MAX_MESSAGE_CHARS = 256 * 1024;
    private static final long SCRIPT_ASSET_TOTAL_MAX_BYTES = 32L * 1024L * 1024L;

    private static final class FetchedScriptBytes {
        final byte[] data;
        final String finalUrl;
        FetchedScriptBytes(byte[] data, String finalUrl) {
            this.data = data;
            this.finalUrl = finalUrl;
        }
    }

    private final BrowserCore core;
    /** Bumped on every registration refresh so stale background payloads are dropped. */
    private volatile long scriptRegistrationGeneration;
    private Runnable scriptCenterBackAction;

    UserScriptController(BrowserCore core) {
        this.core = core;
    }

    protected void advanceScriptDocumentGeneration(WebView target) {
        if (target == null) return;
        long previous = scriptDocumentGeneration(target);
        core.scriptDocumentGenerations.put(target, previous == Long.MAX_VALUE ? 1L : previous + 1L);
    }
    protected FetchedScriptBytes awaitScriptAsset(Future<FetchedScriptBytes> future) throws Exception {
        try {
            return future.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("脚本读取已取消", interrupted);
        } catch (ExecutionException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw new IOException("脚本依赖读取失败", cause);
        }
    }
    protected void cancelScriptRequests(WebView target) {
        String token = core.scriptBridgeTokens.get(target);
        if (core.userScriptNetwork != null) core.userScriptNetwork.cancel(token);
    }
    /** 对话框关闭后回到脚本中心的返回栈，与 ScriptDialogReturn 同构。 */
    private final class ScriptDialogReturn implements DialogInterface.OnClickListener, DialogInterface.OnCancelListener {
        private final Runnable action;
        ScriptDialogReturn(Runnable action) { this.action = action; }
        @Override public void onClick(DialogInterface dialog, int which) { core.continueSettingsPanel(action); }
        @Override public void onCancel(DialogInterface dialog) { core.continueSettingsPanel(action); }
    }

    protected void confirmDeleteScript(final UserScriptStore.Script script) {
        ScriptDialogReturn back = new ScriptDialogReturn(new Runnable() {
            @Override public void run() { showScriptDetails(script); }
        });
        new AlertDialog.Builder(core).setTitle("删除脚本？").setMessage(script.name)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        core.scriptStore.delete(script.id);
                        refreshUserScriptRegistrations(true);
                        core.toast("脚本已删除");
                        showScriptCenter();
                    }
                }).setNegativeButton("取消", back).setOnCancelListener(back).show();
    }
    protected UserScriptStore.Script downloadAndPrepareUserScript(String sourceUrl, String userAgent) throws Exception {
        FetchedScriptBytes fetched = fetchUserScriptBytes(sourceUrl, userAgent, 16 * 1024 * 1024, "脚本");
        return prepareUserScriptSource(new String(fetched.data, StandardCharsets.UTF_8), fetched.finalUrl, userAgent);
    }
    protected int enabledScriptCount() {
        int count = 0;
        for (UserScriptStore.Script script : core.scriptStore.getAll()) if (script.enabled) count++;
        return count;
    }
    protected void executeUserScriptPayload(String payload) {
        final WebView active = core.webView;
        if (active == null || payload == null || payload.length() == 0) return;
        try {
            active.evaluateJavascript(payload, null);
        } catch (RuntimeException ignored) {
        }
    }
    protected FetchedScriptBytes fetchUserScriptBytes(String sourceUrl, String userAgent, int maxBytes,
                                                     String label) throws Exception {
        URL parsed = NetworkSecurity.parseHttpsUrl(sourceUrl);
        Exception lastFailure = null;
        for (int attempt = 0; attempt < UserScriptInstallPolicy.MAX_FETCH_ATTEMPTS; attempt++) {
            HttpURLConnection connection = null;
            try {
                HashMap<String, String> headers = new HashMap<String, String>();
                headers.put("User-Agent", userAgent == null ? "MedianBrowser/2.0" : userAgent);
                headers.put("Accept", "text/javascript, application/javascript, text/plain, */*");
                headers.put("Cache-Control", "no-cache");
                connection = NetworkSecurity.openPublicHttpsGetFollowingRedirects(parsed,
                        UserScriptInstallPolicy.connectTimeoutMs(attempt),
                        UserScriptInstallPolicy.readTimeoutMs(attempt), headers);
                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) {
                    if (!UserScriptInstallPolicy.retryableHttpStatus(status) ||
                            attempt + 1 >= UserScriptInstallPolicy.MAX_FETCH_ATTEMPTS)
                        throw new IllegalArgumentException(label + "下载失败：HTTP " + status);
                    lastFailure = new IOException("HTTP " + status);
                } else {
                    int declared = connection.getContentLength();
                    if (declared > maxBytes) throw new IllegalArgumentException(label + "内容异常过大");
                    byte[] data = NetworkSecurity.readBounded(connection.getInputStream(), maxBytes, label + "内容异常过大");
                    return new FetchedScriptBytes(data, connection.getURL().toString());
                }
            } catch (Exception failure) {
                lastFailure = failure;
                if (!UserScriptInstallPolicy.retryableFailure(failure) ||
                        attempt + 1 >= UserScriptInstallPolicy.MAX_FETCH_ATTEMPTS) {
                    if (UserScriptInstallPolicy.retryableFailure(failure))
                        throw new IOException(label + "下载超时或网络中断（已自动重试）", failure);
                    throw failure;
                }
            } finally {
                if (connection != null) connection.disconnect();
            }
            try { Thread.sleep(UserScriptInstallPolicy.retryDelayMs(attempt)); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("脚本读取已取消", interrupted);
            }
        }
        throw new IOException(label + "下载失败", lastFailure);
    }
    protected boolean handleScriptBridgePrompt(final WebView source, String pageUrl, String message, JsPromptResult result) {
        final String prefix = "__MEDIAN_BRIDGE__";
        if (message == null || !message.startsWith(prefix)) return false;
        if (message.length() > SCRIPT_BRIDGE_MAX_MESSAGE_CHARS) {
            result.confirm(core.bridgeError("request too large"));
            return true;
        }
        String response;
        try {
            JSONObject request = new JSONObject(message.substring(prefix.length()));
            String token = request.optString("t", "");
            final String scriptId = request.optString("s", "");
            String action = request.optString("a", "");
            JSONObject args = request.optJSONObject("p");
            if (args == null) args = new JSONObject();
            String currentUrl = source == null ? "" : source.getUrl();
            String expectedToken = source == null ? null : core.scriptBridgeTokens.get(source);
            if (source == null || expectedToken == null || token.length() < 32 || !token.equals(expectedToken) ||
                    currentUrl == null || !core.scriptStore.isRunnable(scriptId) || !core.scriptStore.matchesUrl(scriptId, currentUrl)) {
                response = core.bridgeError("unauthorized");
            } else if (!core.scriptStore.allowsApi(scriptId, action)) {
                response = core.bridgeError("grant denied");
            } else if ("getValue".equals(action)) {
                String key = args.optString("k", "");
                boolean exists = core.services.scriptValues().contains(scriptId, key);
                String value = core.services.scriptValues().getJson(scriptId, key, args.optString("d", "null"));
                response = new JSONObject().put("ok", true).put("exists", exists).put("v", value).toString();
            } else if ("setValue".equals(action)) {
                response = core.bridgeOk(core.services.scriptValues().setJson(scriptId, args.optString("k", ""), args.optString("v", "null")));
            } else if ("deleteValue".equals(action)) {
                response = core.bridgeOk(core.services.scriptValues().delete(scriptId, args.optString("k", "")));
            } else if ("listValues".equals(action)) {
                response = new JSONObject().put("ok", true).put("v", new JSONArray(core.services.scriptValues().listJson(scriptId))).toString();
            } else if ("getTab".equals(action)) {
                String tabId = core.scriptTabIds.get(source);
                String raw = tabId == null ? "{}" : core.scriptTabValues.get(scriptId + "|" + tabId);
                Object value = new JSONTokener(raw == null ? "{}" : raw).nextValue();
                if (!(value instanceof JSONObject)) value = new JSONObject();
                response = new JSONObject().put("ok", true).put("v", value).toString();
            } else if ("saveTab".equals(action)) {
                String tabId = core.scriptTabIds.get(source);
                String raw = args.optString("v", "{}");
                Object value = raw.length() <= 1024 * 1024 ? new JSONTokener(raw).nextValue() : null;
                boolean allowed = tabId != null && value instanceof JSONObject;
                if (allowed) allowed = core.scriptTabValues.put(scriptId + "|" + tabId, raw);
                response = core.bridgeOk(allowed);
            } else if ("getTabs".equals(action)) {
                JSONObject values = new JSONObject();
                String tabKeyPrefix = scriptId + "|";
                for (Map.Entry<String, String> entry : core.scriptTabValues.entries()) {
                    if (!entry.getKey().startsWith(tabKeyPrefix)) continue;
                    try {
                        Object value = new JSONTokener(entry.getValue()).nextValue();
                        if (value instanceof JSONObject)
                            values.put(entry.getKey().substring(tabKeyPrefix.length()), value);
                    } catch (Exception ignored) {}
                }
                String currentTab = core.scriptTabIds.get(source);
                if (currentTab != null && !values.has(currentTab)) values.put(currentTab, new JSONObject());
                response = new JSONObject().put("ok", true).put("v", values).toString();
            } else if ("openTab".equals(action)) {
                String url = args.optString("u", "");
                boolean allowed = core.isHttpUrl(url);
                if (allowed) core.openUrlInNewTab(url, args.optBoolean("active", true));
                response = core.bridgeOk(allowed);
            } else if ("clipboard".equals(action)) {
                android.content.ClipboardManager manager = (android.content.ClipboardManager) core.getSystemService(Context.CLIPBOARD_SERVICE);
                String value = args.optString("v", "");
                boolean allowed = source == core.webView && core.activityResumed && manager != null;
                if (allowed) manager.setPrimaryClip(android.content.ClipData.newPlainText("UserScript", value));
                response = core.bridgeOk(allowed);
            } else if ("notification".equals(action)) {
                String text = args.optString("text", "");
                String notice = args.optString("title", "Median") + (text.length() == 0 ? "" : "：" + text);
                core.toast(UiText.ellipsize(notice, 240));
                response = core.bridgeOk(true);
            } else if ("cookie".equals(action)) {
                response = userScriptNetwork().handleCookie(currentUrl, args);
            } else if ("download".equals(action)) {
                String url = args.optString("u", "");
                boolean allowed = core.isHttpUrl(url) && core.scriptStore.canConnect(scriptId, url, currentUrl);
                Map<String, String> headers = core.jsonStringMap(args.optJSONObject("h"));
                boolean pageIsLocal = false;
                try { pageIsLocal = NetworkSecurity.isObviouslyLocalHost(NetworkSecurity.normalizedHost(NetworkSecurity.parseHttpUrl(currentUrl))); }
                catch (Exception ignored) {}
                response = core.bridgeOk(allowed && core.enqueueDownloadAdvanced(url, source.getSettings().getUserAgentString(), null,
                        "application/octet-stream", args.optString("n", ""), headers, !pageIsLocal));
            } else if ("xhr".equals(action)) {
                response = userScriptNetwork().request(source, token, scriptId, args, currentUrl,
                        scriptDocumentGeneration(source));
            } else if ("xhrAbort".equals(action)) {
                userScriptNetwork().abort(token, args.optString("i", ""));
                response = core.bridgeOk(true);
            } else response = core.bridgeError("unknown action");
        } catch (Exception e) {
            response = core.bridgeError("bad request");
        }
        result.confirm(response);
        return true;
    }
    protected void installDocumentStartUserScripts(WebView target) {
        // core.configureWebView() runs before the first WebView is assigned to the Activity. Reuse
        // its background-prepared payload instead of copying and registering it a second time
        // on the UI thread; subsequent core.tabs keep the normal per-view token/registration path.
        if (!core.startupReady && core.webView == null) {
            installPreparedDocumentStartUserScripts(target);
            return;
        }
        if (target == null || core.scriptStore == null || !core.scriptStore.hasEnabledScripts()) {
            removeDocumentStartUserScripts(target);
            return;
        }
        String token = UrlCleaner.randomToken();
        List<UserScriptStore.DocumentStartPayload> payloads = core.scriptStore.buildDocumentStartPayloads(token);
        installDocumentStartUserScripts(target, token, payloads);
    }
    protected void installDocumentStartUserScripts(WebView target, String token,
                                                 List<UserScriptStore.DocumentStartPayload> payloads) {
        removeDocumentStartUserScripts(target);
        if (target == null || token == null || token.length() < 32 || payloads == null || payloads.isEmpty() ||
                !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return;
        ArrayList<ScriptHandler> handlers = new ArrayList<ScriptHandler>(payloads.size());
        try {
            for (UserScriptStore.DocumentStartPayload payload : payloads) {
                if (payload == null || payload.source.length() == 0 || payload.allowedOriginRules.isEmpty()) continue;
                handlers.add(WebViewCompat.addDocumentStartJavaScript(target, payload.source,
                        payload.allowedOriginRules));
            }
            if (handlers.isEmpty()) return;
            core.scriptBridgeTokens.put(target, token);
            core.scriptHandlers.put(target, Collections.unmodifiableList(handlers));
            core.documentStartScriptViews.add(target);
        } catch (RuntimeException error) {
            for (ScriptHandler handler : handlers) {
                try { handler.remove(); } catch (RuntimeException ignored) {}
            }
            core.scriptBridgeTokens.remove(target);
            core.scriptHandlers.remove(target);
            core.documentStartScriptViews.remove(target);
        }
    }
    protected void installPreparedDocumentStartUserScripts(WebView target) {
        // Store readiness and view readiness can arrive in either order. Keep the prepared
        // payload until both exist, then consume it once: a later startup callback must not
        // remove a registration just because the token/payload fields were already cleared.
        if (target == null || !core.startupDataReady || core.startupScriptPayloadsApplied) return;
        core.startupScriptPayloadsApplied = true;
        String token = core.startupScriptToken;
        List<UserScriptStore.DocumentStartPayload> payloads = core.startupScriptPayloads;
        core.startupScriptToken = "";
        core.startupScriptPayloads = Collections.emptyList();
        installDocumentStartUserScripts(target, token, payloads);
    }
    protected void installScriptFromSource(final String source) {
        if (!UserScriptInstallPolicy.isSourceText(source)) {
            core.toast("不是有效的 UserScript 代码");
            return;
        }
        if (core.scriptDownloadInProgress) {
            core.toast("已有脚本正在读取，请稍候");
            return;
        }
        core.scriptDownloadInProgress = true;
        core.toast("正在检查脚本与依赖…");
        final String userAgent = core.webView == null ? "MedianBrowser" : core.webView.getSettings().getUserAgentString();
        if (core.scriptNetworkExecutor == null || core.scriptNetworkExecutor.isShutdown()) {
            core.scriptDownloadInProgress = false;
            core.toast("脚本后台服务不可用");
            return;
        }
        if (!core.executeTask(core.scriptNetworkExecutor, new Runnable() {
            @Override public void run() {
                try { Process.setThreadPriority(scriptThreadPriority()); } catch (RuntimeException ignored) {}
                try {
                    final UserScriptStore.Script script = prepareUserScriptSource(source, "", userAgent);
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (core.activityDestroyed) return;
                            showScriptInstallConfirmation(script);
                        }
                    });
                } catch (final Exception error) {
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!core.activityDestroyed) core.toast("脚本安装失败：" + core.safeMessage(error));
                        }
                    });
                } finally {
                    core.scriptDownloadInProgress = false;
                }
            }
        })) core.scriptDownloadInProgress = false;
    }
    protected void installScriptFromUrl(final String sourceUrl) {
        final String normalizedSourceUrl;
        try { normalizedSourceUrl = NetworkSecurity.parseHttpsUrl(sourceUrl).toString(); }
        catch (Exception invalidUrl) {
            core.toast("只允许从有效的 HTTPS 地址安装脚本");
            return;
        }
        if (core.scriptDownloadInProgress) {
            core.toast("已有脚本正在读取，请稍候");
            return;
        }
        core.scriptDownloadInProgress = true;
        core.toast("正在读取脚本；网络抖动会自动重试…");
        final String userAgent = core.webView.getSettings().getUserAgentString();
        if (core.scriptNetworkExecutor == null || core.scriptNetworkExecutor.isShutdown()) {
            core.scriptDownloadInProgress = false;
            core.toast("脚本后台服务不可用");
            return;
        }
        if (!core.executeTask(core.scriptNetworkExecutor, new Runnable() {
            @Override public void run() {
                try { Process.setThreadPriority(scriptThreadPriority()); } catch (RuntimeException ignored) {}
                try {
                    final UserScriptStore.Script script = downloadAndPrepareUserScript(normalizedSourceUrl, userAgent);
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            // A network task may finish after Android has torn down this
                            // Activity. Do not attach a dialog to the dead window.
                            if (core.activityDestroyed) return;
                            showScriptInstallConfirmation(script);
                        }
                    });
                } catch (final Exception e) {
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!core.activityDestroyed) core.toast("脚本安装失败：" + core.safeMessage(e));
                        }
                    });
                } finally {
                    core.scriptDownloadInProgress = false;
                }
            }
        })) core.scriptDownloadInProgress = false;
    }
    protected boolean looksLikeUserScript(String url) { return core.navigationCoordinator().isUserScriptInstallUrl(url); }
    protected static int parseJavascriptInt(String raw) {
        if (raw == null) return -1;
        try { return Integer.parseInt(raw.trim()); }
        catch (NumberFormatException ignored) { return -1; }
    }
    protected UserScriptStore.Script prepareUserScriptSource(String source, String baseUrl, String userAgent) throws Exception {
        final UserScriptStore.Script parsed = core.scriptStore.parseUserScript(source, baseUrl);
        if (parsed.requires.size() > UserScriptStore.MAX_DEPENDENCIES || parsed.resources.size() > UserScriptStore.MAX_RESOURCES)
            throw new IllegalArgumentException("用户脚本依赖数量超过限制");
        if (parsed.updateUrl.length() > 0 && !"none".equalsIgnoreCase(parsed.updateUrl))
            parsed.updateUrl = core.resolveHttpsUrl(baseUrl, parsed.updateUrl, "@updateURL");
        if (parsed.downloadUrl.length() > 0 && !"none".equalsIgnoreCase(parsed.downloadUrl))
            parsed.downloadUrl = core.resolveHttpsUrl(baseUrl, parsed.downloadUrl, "@downloadURL");

        final ArrayList<String> requireUrls = new ArrayList<String>();
        final ArrayList<Future<FetchedScriptBytes>> downloads = new ArrayList<Future<FetchedScriptBytes>>();
        try {
            for (String requireUrl : parsed.requires) {
                final String resolved = core.resolveHttpsUrl(baseUrl, requireUrl, "@require");
                requireUrls.add(resolved);
                downloads.add(submitScriptAsset(resolved, userAgent, "@require"));
            }
            final int resourceOffset = downloads.size();
            for (UserScriptStore.Script.Resource resource : parsed.resources) {
                final String resolved = core.resolveHttpsUrl(baseUrl, resource.url, "@resource");
                resource.url = resolved;
                downloads.add(submitScriptAsset(resolved, userAgent, "@resource"));
            }

            StringBuilder dependencies = new StringBuilder();
            long assetBytes = 0L;
            for (int i = 0; i < requireUrls.size(); i++) {
                FetchedScriptBytes dependency = awaitScriptAsset(downloads.get(i));
                downloads.set(i, null);
                assetBytes += dependency.data.length;
                if (assetBytes > SCRIPT_ASSET_TOTAL_MAX_BYTES) throw new IllegalArgumentException("用户脚本依赖总大小超过限制");
                String resolved = requireUrls.get(i);
                dependencies.append("\n/* @require ").append(resolved.replace("*/", "* /")).append(" */\n")
                        .append(new String(dependency.data, StandardCharsets.UTF_8)).append('\n');
            }
            parsed.requireCode = dependencies.toString();
            for (int i = 0; i < parsed.resources.size(); i++) {
                UserScriptStore.Script.Resource resource = parsed.resources.get(i);
                int index = resourceOffset + i;
                FetchedScriptBytes data = awaitScriptAsset(downloads.get(index));
                downloads.set(index, null);
                assetBytes += data.data.length;
                if (assetBytes > SCRIPT_ASSET_TOTAL_MAX_BYTES) throw new IllegalArgumentException("用户脚本资源总大小超过限制");
                resource.mime = core.guessResourceMime(resource.url);
                resource.base64 = android.util.Base64.encodeToString(data.data, android.util.Base64.NO_WRAP);
            }
        } catch (Exception failure) {
            for (Future<FetchedScriptBytes> download : downloads) if (download != null) download.cancel(true);
            throw failure;
        }
        return parsed;
    }
    protected void refreshUserScriptRegistrations(boolean reloadActive) {
        final ArrayList<WebView> live = new ArrayList<WebView>();
        for (BrowserCore.BrowserTab tab : core.tabs) if (tab.liveView != null && !live.contains(tab.liveView)) live.add(tab.liveView);
        final boolean reload = reloadActive;
        final long generation = ++scriptRegistrationGeneration;
        final UserScriptStore store = core.scriptStore;
        Runnable prepare = new Runnable() {
            @Override public void run() {
                final String[] tokens = new String[live.size()];
                final ArrayList<List<UserScriptStore.DocumentStartPayload>> payloads =
                        new ArrayList<List<UserScriptStore.DocumentStartPayload>>(live.size());
                for (int i = 0; i < live.size(); i++) payloads.add(Collections.<UserScriptStore.DocumentStartPayload>emptyList());
                if (store != null && store.hasEnabledScripts()) for (int i = 0; i < live.size(); i++) {
                    tokens[i] = UrlCleaner.randomToken();
                    payloads.set(i, store.buildDocumentStartPayloads(tokens[i]));
                }
                core.uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (core.activityDestroyed || generation != scriptRegistrationGeneration) return;
                        for (int i = 0; i < live.size(); i++)
                            installDocumentStartUserScripts(live.get(i), tokens[i], payloads.get(i));
                        if (reload && core.webView != null && core.isNetworkPage(core.webView.getUrl())) {
                            core.reloadWebView(core.webView);
                            core.toast("用户脚本权限已更新，当前页面正在重新加载");
                        }
                    }
                });
            }
        };
        if (!core.executeTask(core.scriptExecutor, prepare)) {
            for (WebView view : live) installDocumentStartUserScripts(view);
            if (reload && core.webView != null && core.isNetworkPage(core.webView.getUrl())) core.reloadWebView(core.webView);
        }
    }
    protected void removeDocumentStartUserScripts(WebView target) {
        if (target == null) return;
        List<ScriptHandler> handlers = core.scriptHandlers.remove(target);
        if (handlers != null) for (ScriptHandler handler : handlers)
            if (handler != null) try { handler.remove(); } catch (RuntimeException ignored) {}
        cancelScriptRequests(target);
        core.scriptBridgeTokens.remove(target);
        core.documentStartScriptViews.remove(target);
    }
    protected long scriptDocumentGeneration(WebView target) {
        Long generation = target == null ? null : core.scriptDocumentGenerations.get(target);
        return generation == null ? 0L : generation;
    }
    protected int scriptThreadPriority() {
        // Parsing subscriptions and preparing userscripts must never compete with WebView's
        // renderer or Android's UI thread, including in the performance preset.
        return Process.THREAD_PRIORITY_BACKGROUND;
    }
    protected void showPageScriptCommands() {
        if (core.webView == null || !core.isNetworkPage(core.currentPageUrl)) { core.toast("当前页面没有脚本命令"); return; }
        final WebView source = core.webView;
        final long sequence = core.navigationSequence;
        final String sourceUrl = core.currentPageUrl;
        final String token = core.scriptBridgeTokens.get(source);
        if (token == null || token.length() < 32) { core.toast("当前 WebView 不支持安全脚本命令"); return; }
        StringBuilder query = new StringBuilder("(function(){var a=[];");
        for (UserScriptStore.Script script : core.scriptStore.getAll()) {
            if (!script.enabled || !core.scriptStore.matchesUrl(script.id, sourceUrl)) continue;
            String objectName = UserScriptStore.dispatchObjectName(token, script.id);
            query.append("try{var d=window[").append(JSONObject.quote(objectName)).append("];if(d&&typeof d.menus==='function'){var m=d.menus(")
                    .append(JSONObject.quote(token)).append(");if(Array.isArray(m))m.forEach(function(x){x.scriptId=")
                    .append(JSONObject.quote(script.id)).append(";a.push(x);});}}catch(_){}");
        }
        query.append("return JSON.stringify(a);})();");
        try {
            source.evaluateJavascript(query.toString(), new ValueCallback<String>() {
                @Override public void onReceiveValue(String value) {
                    if (!core.isCurrentPageCallback(source, sequence) || !token.equals(core.scriptBridgeTokens.get(source))) return;
                    try {
                        Object decoded = new JSONTokener(value == null ? "[]" : value).nextValue();
                        String raw = decoded instanceof String ? (String) decoded : String.valueOf(decoded);
                        final JSONArray commands = new JSONArray(raw);
                        if (commands.length() == 0) { core.toast("当前页面的脚本没有注册命令"); return; }
                        String[] items = new String[commands.length()];
                        int[] icons = new int[commands.length()];
                        for (int i = 0; i < commands.length(); i++) {
                            JSONObject command = commands.optJSONObject(i);
                            items[i] = (command == null ? "脚本命令" : command.optString("caption", "脚本命令")) +
                                    (command == null || command.optString("script", "").length() == 0 ? "" : " · " + command.optString("script", ""));
                            icons[i] = BrowserIconView.SCRIPT;
                        }
                        core.showActionSheet("脚本命令", core.hostOf(sourceUrl), items, icons, new BrowserCore.SheetHandler() {
                            @Override public void onItem(int which) {
                                JSONObject command = commands.optJSONObject(which);
                                if (command == null || !core.isCurrentPageCallback(source, sequence) ||
                                        !token.equals(core.scriptBridgeTokens.get(source))) return;
                                String scriptId = command.optString("scriptId", "");
                                String id = command.optString("id", "");
                                if (!core.scriptStore.matchesUrl(scriptId, source.getUrl())) return;
                                String objectName = UserScriptStore.dispatchObjectName(token, scriptId);
                                String run = "(function(){var d=window[" + JSONObject.quote(objectName) + "];if(d&&typeof d.runMenu==='function')d.runMenu(" +
                                        JSONObject.quote(token) + "," + JSONObject.quote(id) + ");})();";
                                try { source.evaluateJavascript(run, null); } catch (RuntimeException ignored) {}
                            }
                        });
                    } catch (Exception e) { core.toast("无法读取当前页脚本命令"); }
                }
            });
        } catch (RuntimeException e) { core.toast("当前页面不支持脚本命令"); }
    }
    protected void showScriptCenter() {
        showScriptCenter(scriptCenterBackAction);
    }
    protected void showScriptCenter(final Runnable backAction) {
        scriptCenterBackAction = backAction;
        final List<UserScriptStore.Script> scripts = core.scriptStore.getAll();
        final int actions = 4;
        String[] items = new String[actions + scripts.size()];
        int[] icons = new int[items.length];
        int[] kinds = new int[items.length];
        String[] sections = new String[items.length];
        items[0] = "浏览 Greasy Fork\n查找公开用户脚本";
        items[1] = "查找当前网站脚本\n按当前域名筛选 Greasy Fork";
        items[2] = "粘贴链接或脚本代码安装";
        items[3] = "检查并更新全部脚本";
        icons[0] = BrowserIconView.SEARCH;
        icons[1] = BrowserIconView.SEARCH;
        icons[2] = BrowserIconView.PLUS;
        icons[3] = BrowserIconView.RELOAD;
        for (int i = 0; i < actions; i++) kinds[i] = BrowserCore.SHEET_ROW_ACTION;
        sections[0] = "获取与管理";
        for (int i = 0; i < scripts.size(); i++) {
            UserScriptStore.Script script = scripts.get(i);
            String version = script.version.length() == 0 ? "" : " · v" + script.version;
            items[i + actions] = script.name + version + "\n" +
                    (script.enabled ? "已启用" : "已停用") + " · " + script.matches.size() +
                    " 个匹配范围 · " + script.runAt;
            icons[i + actions] = BrowserIconView.SCRIPT;
            kinds[i + actions] = BrowserCore.SHEET_ROW_NAVIGATE;
        }
        if (scripts.size() > 0) sections[actions] = "已安装 · " + scripts.size();
        String subtitle = scripts.size() == 0 ? "尚未安装脚本 · 仅安装你信任的来源" :
                "已启用 " + enabledScriptCount() + " 个 · 无风险评分或自动隔离";
        core.showActionSheet("用户脚本", subtitle, items, icons, kinds, sections, backAction,
                new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.loadNetworkUrl(core.webView, "https://greasyfork.org/zh-CN/scripts");
                else if (which == 1) {
                    String host = core.currentHost();
                    core.loadNetworkUrl(core.webView, host.length() == 0 || core.isHomeUrl(core.webView.getUrl()) ?
                            "https://greasyfork.org/zh-CN/scripts" :
                            "https://greasyfork.org/zh-CN/scripts/by-site/" + host);
                } else if (which == 2) showScriptImportDialog();
                else if (which == 3) updateAllUserScripts();
                else showScriptDetails(scripts.get(which - actions));
            }
        });
    }
    protected void showScriptDetails(final UserScriptStore.Script script) {
        boolean canUpdate = core.preferredUpdateUrl(script).length() > 0;
        String[] items = canUpdate
                ? new String[] { script.enabled ? "停用脚本" : "启用脚本", "检查更新",
                        "权限、来源与匹配范围", "删除脚本" }
                : new String[] { script.enabled ? "停用脚本" : "启用脚本",
                        "权限、来源与匹配范围", "删除脚本" };
        int[] icons = canUpdate
                ? new int[] { BrowserIconView.SCRIPT, BrowserIconView.RELOAD,
                        BrowserIconView.INFO, BrowserIconView.DELETE }
                : new int[] { BrowserIconView.SCRIPT, BrowserIconView.INFO, BrowserIconView.DELETE };
        int[] kinds = new int[items.length];
        for (int i = 0; i < kinds.length; i++) kinds[i] = BrowserCore.SHEET_ROW_ACTION;
        String subtitle = (script.enabled ? "已启用" : "已停用") +
                (script.version.length() == 0 ? "" : " · v" + script.version) + " · " + script.runAt;
        core.showActionSheet(script.name, subtitle, items, icons, kinds, null,
                new Runnable() { @Override public void run() { showScriptCenter(); } },
                new BrowserCore.SheetHandler() {
                    @Override public void onItem(int which) {
                        boolean hasUpdate = core.preferredUpdateUrl(script).length() > 0;
                        if (which == 0) {
                            core.scriptStore.setEnabled(script.id, !script.enabled);
                            refreshUserScriptRegistrations(true);
                            core.toast(script.enabled ? "脚本已启用" : "脚本已停用");
                            showScriptDetails(script);
                        } else if (hasUpdate && which == 1) updateOneUserScript(script);
                        else if (which == (hasUpdate ? 2 : 1)) showScriptMetadata(script);
                        else confirmDeleteScript(script);
                    }
                });
    }
    protected void showScriptImportDialog() {
        final EditText input = new EditText(core);
        input.setHint("粘贴 HTTPS 脚本链接，或完整的 ==UserScript== 代码");
        input.setSingleLine(false);
        input.setMinLines(3);
        input.setMaxLines(8);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setPadding(core.dp(16), core.dp(8), core.dp(16), core.dp(8));
        String clipboard = core.clipboardText();
        if (UserScriptInstallPolicy.looksLikeInstallUrl(clipboard) ||
                UserScriptInstallPolicy.isSourceText(clipboard)) input.setText(clipboard);
        final ScriptDialogReturn back = new ScriptDialogReturn(new Runnable() {
            @Override public void run() { showScriptCenter(); }
        });
        final AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle("安装用户脚本")
                .setMessage("复制脚本链接后打开这里会自动填入；也可以直接粘贴完整代码。网页中的 .user.js 安装按钮会由 Median 直接接管。")
                .setView(input)
                .setPositiveButton("读取并检查", null)
                .setNegativeButton("取消", back)
                .create();
        dialog.setOnCancelListener(back);
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        String value = input.getText().toString().trim();
                        if (UserScriptInstallPolicy.isSourceText(value)) {
                            dialog.dismiss();
                            installScriptFromSource(value);
                            return;
                        }
                        try {
                            NetworkSecurity.parseHttpsUrl(value);
                            dialog.dismiss();
                            installScriptFromUrl(value);
                        } catch (Exception invalid) {
                            input.setError("请粘贴有效的 HTTPS 链接或完整 UserScript 代码");
                        }
                    }
                });
            }
        });
        dialog.show();
    }
    protected void showScriptInstallConfirmation(final UserScriptStore.Script script) {
        StringBuilder scope = new StringBuilder();
        int count = Math.min(6, script.matches.size());
        for (int i = 0; i < count; i++) scope.append("\n• ").append(script.matches.get(i));
        if (script.matches.size() > count) scope.append("\n• 以及其他 ").append(script.matches.size() - count).append(" 项");
        StringBuilder grants = new StringBuilder();
        int grantCount = Math.min(6, script.grants.size());
        for (int i = 0; i < grantCount; i++) grants.append(i == 0 ? "" : "、").append(script.grants.get(i));
        if (script.grants.size() > grantCount) grants.append(" 等 ").append(script.grants.size()).append(" 项");
        String message = "版本：" + (script.version.length() == 0 ? "未知" : script.version) +
                "\n来源：" + (script.sourceUrl.length() == 0 ? "本地粘贴" : script.sourceUrl) +
                "\n运行时机：" + script.runAt + (script.noFrames ? " · 仅顶层页面" : "") +
                "\n授权声明：" + (grants.length() == 0 ? "未声明" : grants.toString()) +
                "\nHTTPS 依赖：" + script.requires.size() + " 项" +
                "\nHTTPS 资源：" + script.resources.size() + " 项" +
                "\n网络范围：" + (script.connects.size() == 0 ? "未声明" : script.connects.toString()) +
                "\n\n可运行的网站：" + scope.toString() +
                "\n\n请仅安装可信脚本。原生网络严格遵守 @connect，并拒绝本机与私网地址。";
        new AlertDialog.Builder(core)
                .setTitle("安装“" + script.name + "”？")
                .setMessage(message)
                .setPositiveButton("安装并启用", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        script.enabled = true;
                        core.scriptStore.save(script);
                        refreshUserScriptRegistrations(true);
                        core.toast("脚本已安装并启用");
                    }
                })
                .setNeutralButton("安装但禁用", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        script.enabled = false;
                        core.scriptStore.save(script);
                        refreshUserScriptRegistrations(false);
                        core.toast("脚本已安装，当前未启用");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
    protected void showScriptMetadata(final UserScriptStore.Script script) {
        StringBuilder matches = new StringBuilder();
        for (String item : script.matches) matches.append("\n• ").append(item);
        String message = "状态：" + (script.enabled ? "已启用" : "已禁用") +
                "\n版本：" + (script.version.length() == 0 ? "未知" : script.version) +
                "\n运行时机：" + script.runAt + (script.noFrames ? " · 仅顶层页面" : "") +
                "\n声明授权：" + (script.grants.size() == 0 ? "未声明" : script.grants.toString()) +
                "\nHTTPS 依赖：" + script.requires.size() + " 项" +
                "\nHTTPS 资源：" + script.resources.size() + " 项" +
                "\n网络范围：" + (script.connects.size() == 0 ? "未声明" : script.connects.toString()) +
                "\n来源：" + (script.sourceUrl.length() == 0 ? "本地" : script.sourceUrl) +
                "\n匹配范围：" + matches.toString();
        ScriptDialogReturn back = new ScriptDialogReturn(new Runnable() {
            @Override public void run() { showScriptDetails(script); }
        });
        new AlertDialog.Builder(core)
                .setTitle(script.name)
                .setMessage(message)
                .setPositiveButton("确定", back)
                .setNegativeButton("返回", back)
                .setOnCancelListener(back).show();
    }
    protected Future<FetchedScriptBytes> submitScriptAsset(final String url, final String userAgent,
                                                          final String label) {
        if (core.scriptNetworkExecutor == null || core.scriptNetworkExecutor.isShutdown())
            throw new RejectedExecutionException("脚本后台服务不可用");
        return core.scriptNetworkExecutor.submit(new Callable<FetchedScriptBytes>() {
            @Override public FetchedScriptBytes call() throws Exception {
                try { Process.setThreadPriority(scriptThreadPriority()); } catch (RuntimeException ignored) {}
                return fetchUserScriptBytes(url, userAgent, SCRIPT_ASSET_MAX_BYTES, label);
            }
        });
    }
    protected void updateAllUserScripts() {
        updateUserScripts(core.scriptStore.getAll());
    }
    protected void updateOneUserScript(UserScriptStore.Script script) {
        ArrayList<UserScriptStore.Script> scripts = new ArrayList<UserScriptStore.Script>();
        scripts.add(script);
        updateUserScripts(scripts);
    }
    protected void updateUserScripts(final List<UserScriptStore.Script> scripts) {
        if (core.scriptDownloadInProgress) { core.toast("已有脚本任务正在运行"); return; }
        if (scripts == null || scripts.size() == 0) { core.toast("没有可检查的脚本"); return; }
        core.scriptDownloadInProgress = true;
        core.toast("正在检查脚本更新…");
        final String userAgent = core.webView == null ? "MedianBrowser" : core.webView.getSettings().getUserAgentString();
        if (core.scriptNetworkExecutor == null || core.scriptNetworkExecutor.isShutdown()) {
            core.scriptDownloadInProgress = false;
            core.toast("脚本后台服务不可用");
            return;
        }
        if (!core.executeTask(core.scriptNetworkExecutor, new Runnable() {
            @Override public void run() {
                try { Process.setThreadPriority(scriptThreadPriority()); } catch (RuntimeException ignored) {}
                try {
                int checked = 0;
                int updated = 0;
                int failed = 0;
                int skipped = 0;
                ArrayList<UserScriptStore.Script> pendingSaves = new ArrayList<UserScriptStore.Script>();
                for (UserScriptStore.Script existing : scripts) {
                    String source = core.preferredUpdateUrl(existing);
                    if (!source.startsWith("https://")) { skipped++; continue; }
                    try {
                        UserScriptStore.Script candidate = downloadAndPrepareUserScript(source, userAgent);
                        checked++;
                        long now = System.currentTimeMillis();
                        int versionOrder = core.compareVersions(candidate.version, existing.version);
                        boolean changed = !candidate.code.equals(existing.code) || !candidate.requireCode.equals(existing.requireCode) ||
                                !core.resourceSignature(candidate).equals(core.resourceSignature(existing));
                        boolean shouldUpdate = versionOrder > 0 || (versionOrder == 0 && changed);
                        if (shouldUpdate) {
                            candidate.id = existing.id;
                            candidate.installedAt = existing.installedAt == 0L ? now : existing.installedAt;
                            candidate.updatedAt = now;
                            candidate.lastUpdateCheck = now;
                            candidate.enabled = existing.enabled;
                            pendingSaves.add(candidate);
                            updated++;
                        } else {
                            existing.lastUpdateCheck = now;
                            pendingSaves.add(existing);
                        }
                    } catch (Exception ignored) {
                        failed++;
                    }
                }
                // onDestroy() closes the store while an in-flight fetch is winding down.
                // Avoid writing through that closed instance and avoid posting a dialog to a
                // destroyed Activity.
                if (core.activityDestroyed || core.scriptStore == null) return;
                core.scriptStore.saveBatch(pendingSaves);
                final int finalChecked = checked;
                final int finalUpdated = updated;
                final int finalFailed = failed;
                final int finalSkipped = skipped;
                core.scriptDownloadInProgress = false;
                core.uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (core.activityDestroyed) return;
                        String result = "脚本更新完成：检查 " + finalChecked + " 个，更新 " + finalUpdated + " 个";
                        if (finalSkipped > 0) result += "，跳过 " + finalSkipped + " 个无更新地址脚本";
                        if (finalFailed > 0) result += "，失败 " + finalFailed + " 个";
                        core.toast(result);
                        if (finalUpdated > 0) refreshUserScriptRegistrations(true);
                    }
                });
                } catch (RuntimeException ignored) {
                    // The store can be closed while an update is winding down during Activity
                    // destruction. The finally block below releases the in-progress gate.
                } finally {
                    core.scriptDownloadInProgress = false;
                }
            }
        })) core.scriptDownloadInProgress = false;
    }
    protected UserScriptNetwork userScriptNetwork() {
        if (core.userScriptNetwork == null) {
            core.userScriptNetwork = new UserScriptNetwork(core.uiHandler, new UserScriptNetwork.Host() {
                @Override public boolean executeNetworkTask(Runnable task) {
                    if (core.scriptNetworkExecutor == null || core.scriptNetworkExecutor.isShutdown())
                        throw new RejectedExecutionException("脚本网络服务不可用");
                    return core.executeTask(core.scriptNetworkExecutor, task);
                }
                @Override public boolean canConnect(String scriptId, String url, String pageUrl) {
                    return core.scriptStore.canConnect(scriptId, url, pageUrl);
                }
                @Override public boolean isCurrentRequestDocument(WebView source, String token,
                        String scriptId, long documentGeneration) {
                    if (core.activityDestroyed || source == null) return false;
                    String expected = core.scriptBridgeTokens.get(source);
                    String current = source.getUrl();
                    return expected != null && token.equals(expected) &&
                            documentGeneration == scriptDocumentGeneration(source) &&
                            core.scriptStore.matchesUrl(scriptId, current);
                }
                @Override public void scheduleCookieFlush() { core.scheduleCookieFlush(); }
            });
        }
        return core.userScriptNetwork;
    }}
