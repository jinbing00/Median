// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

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
 * 媒体嗅探与媒体中心：旁路观察请求、HLS/DASH 清单解析、资源操作面板。
 *
 * <p>嗅探本身在 {@link MediaResourceSniffer}（纯逻辑，可单元测试），这里只做三件事：
 * 把 WebView 的请求/脚本回报喂给它、在页面切换时作废过期的直播捕获、以及把发现的
 * 资源渲染成面板。
 *
 * <p>Kept out of BrowserCore only for size. The sniffer instance and the page
 * generation counters stay on Core because the page-tools sheet and the request
 * interceptor read them on hot paths.
 */
final class MediaSnifferController {
    private final BrowserCore core;
    private long liveMediaCaptureSequence = -1L;

    MediaSnifferController(BrowserCore core) { this.core = core; }

    static String mediaRequestHint(Map<String, String> headers, String accept) {
        String destination = NavigationRequestController.requestHeader(headers, "Sec-Fetch-Dest");
        if ("video".equalsIgnoreCase(destination)) return "video/*";
        if ("audio".equalsIgnoreCase(destination)) return "audio/*";
        String range = NavigationRequestController.requestHeader(headers, "Range");
        if (range.regionMatches(true, 0, "bytes=", 0, 6) &&
                (accept == null || accept.length() == 0 || "*/*".equals(accept.trim())))
            return "application/x-median-range";
        return accept == null ? "" : accept;
    }

    void observeMediaIfLikely(WebView source, Uri uri, String accept, String pageHost) {
        if (source != core.webView || uri == null) return;
        if (!MediaResourceSniffer.isLikelyMediaRequest(uri.getEncodedPath(), uri.getEncodedQuery(), accept)) return;
        observeMediaCandidate(source, uri, accept, pageHost);
    }

    /** Records a candidate after its URL has already passed the cheap path/query filter. */
    void observeMediaCandidate(WebView source, Uri uri, String accept, String pageHost) {
        if (source != core.webView || uri == null) return;
        core.mediaSniffer.observe(uri.toString(), accept, pageHost, "request", 0, 0, 0d);
    }

    boolean isCurrentLiveMediaDocument(WebView target, String documentUrl, long sequence) {
        if (!core.isCurrentPageCallback(target, sequence) || !core.isNetworkPage(documentUrl)) return false;
        String current = target.getUrl();
        String started = core.startedPageUrls.get(target);
        return core.isNetworkPage(current) && documentUrl.equals(core.navigationDocumentUrl(current)) &&
                started != null && documentUrl.equals(core.navigationDocumentUrl(started));
    }

    /** Small load-state query; no resource/DOM scans or persistent observers before load. */
    static String liveMediaLoadGateScript(String documentUrl, long sequence, boolean install) {
        String key = JSONObject.quote(sequence + ":" + documentUrl);
        return "(function(){try{var k=" + key + ",u=" + JSONObject.quote(documentUrl) + ";" +
                "function current(){return String(location.href).split('#')[0]===u;}" +
                "function loaded(){if(document.readyState!=='complete')return false;var p=window.performance,n,e;" +
                "if(!p)return false;try{if(typeof p.getEntriesByType==='function')n=p.getEntriesByType('navigation');}catch(_){}" +
                // A modern entry with loadEventEnd=0 is still loading; never replace it with
                // the legacy value. Old providers without navigation entries use Timing 1.
                "if(n&&n.length)e=n[0].loadEventEnd;else e=p.timing&&p.timing.loadEventEnd;" +
                "return typeof e==='number'&&isFinite(e)&&e>0;}" +
                "if(!current()||!loaded())return 0;var g=window.__medianMediaLoadGate;" +
                "if(!g||g.k!==k||g.d!==document){" + (install ? "return 0;" :
                "g={k:k,d:document,ready:false};window.__medianMediaLoadGate=g;" +
                // Deferred JS only signals readiness. Native code rechecks the active view,
                // navigation and Activity before submitting the synchronous install payload.
                "var mark=function(){if(window.__medianMediaLoadGate===g&&g.d===document&&current()&&loaded())g.ready=true;};" +
                "if(typeof window.requestIdleCallback==='function')window.requestIdleCallback(mark,{timeout:1000});" +
                "else if(typeof window.requestAnimationFrame==='function')window.requestAnimationFrame(function(){window.requestAnimationFrame(mark);});" +
                "return 0;") + "}if(!g.ready)return 0;" +
                (install ? MediaProbeScript.install() : "") + "return 1;}catch(e){return 0;}})();";
    }

    void installLiveMediaCapture(WebView target, String documentUrl, long sequence) {
        if (!isCurrentLiveMediaDocument(target, documentUrl, sequence)) return;
        try { target.evaluateJavascript(liveMediaLoadGateScript(documentUrl, sequence, true), null); }
        catch (RuntimeException ignored) {}
    }

    /** Waits for real load completion and idle/double-rAF, with a finite polling budget. */
    void scheduleLiveMediaCapture(final WebView target, final String documentUrl,
                                          final long expectedSequence) {
        final String expectedDocument = core.navigationDocumentUrl(documentUrl);
        if (!isCurrentLiveMediaDocument(target, expectedDocument, expectedSequence) ||
                liveMediaCaptureSequence == expectedSequence) return;
        liveMediaCaptureSequence = expectedSequence;
        core.uiHandler.postDelayed(new Runnable() {
            private int checks;
            @Override public void run() {
                if (!isCurrentLiveMediaDocument(target, expectedDocument, expectedSequence)) return;
                checks++;
                final Runnable retry = this;
                try {
                    target.evaluateJavascript(liveMediaLoadGateScript(expectedDocument, expectedSequence, false),
                            new ValueCallback<String>() {
                        @Override public void onReceiveValue(String value) {
                            if (!isCurrentLiveMediaDocument(target, expectedDocument, expectedSequence)) return;
                            if ("1".equals(value)) installLiveMediaCapture(target, expectedDocument, expectedSequence);
                            else if ("0".equals(value) && checks < 24) {
                                core.uiHandler.postDelayed(retry, checks < 4 ? 500L : 2000L);
                            }
                        }
                    });
                } catch (RuntimeException ignored) {}
            }
        }, 250L);
    }

    void probeAndShowMediaCenter() {
        if (core.webView == null || !core.isNetworkPage(core.webView.getUrl())) { showMediaCenter(); return; }
        final WebView source = core.webView;
        final long sequence = core.navigationSequence;
        final String sourceHost = core.currentHost();
        String probe = MediaProbeScript.build();
        try {
            source.evaluateJavascript(probe, new ValueCallback<String>() {
                @Override public void onReceiveValue(String value) {
                    if (!core.isCurrentPageCallback(source, sequence)) return;
                    try {
                        Object decoded = new JSONTokener(value == null ? "[]" : value).nextValue();
                        String json = decoded instanceof String ? (String) decoded : String.valueOf(decoded);
                        JSONArray array = new JSONArray(json);
                        for (int i = 0; i < array.length(); i++) {
                            JSONObject object = array.optJSONObject(i);
                            if (object == null) continue;
                            int opaque = object.optInt("opaque", 0);
                            if (opaque > 0) {
                                core.mediaSniffer.noteOpaqueCount(opaque);
                                continue;
                            }
                            core.mediaSniffer.observe(object.optString("url", ""), object.optString("mime", ""),
                                    sourceHost, object.optString("source", "probe"),
                                    object.optInt("width", 0), object.optInt("height", 0),
                                    object.optDouble("duration", 0d));
                        }
                    } catch (Exception ignored) {}
                    showMediaCenter();
                }
            });
        } catch (RuntimeException e) { showMediaCenter(); }
    }

    void showMediaCenter() {
        final List<MediaResourceSniffer.Resource> resources = core.mediaSniffer.getAll();
        final int opaqueMedia = core.mediaSniffer.opaqueCount();
        String[] items = new String[resources.size() + 2];
        int[] icons = new int[items.length];
        items[0] = "立即进入画中画";
        items[1] = "离开应用自动画中画：" + (core.autoPictureInPicture ? "已开启" : "已关闭");
        icons[0] = BrowserIconView.SPEED;
        icons[1] = BrowserIconView.SPEED;
        for (int i = 0; i < resources.size(); i++) {
            MediaResourceSniffer.Resource item = resources.get(i);
            String host = core.hostOf(item.url);
            String detail = item.width > 0 && item.height > 0 ? " · " + item.width + "×" + item.height : "";
            if (item.duration > 0) detail += " · " + Math.max(1, Math.round(item.duration)) + " 秒";
            items[i + 2] = item.kind + detail + " · " + (host.length() == 0 ? item.url : host);
            icons[i + 2] = BrowserIconView.STORAGE;
        }
        String subtitle = resources.size() == 0 ?
                (opaqueMedia > 0 ? "页面正在使用 blob/MediaSource；已继续追踪其清单、分片和网络源" :
                        "暂未发现直链；DRM 与加密流不会被伪装成可下载文件") :
                "已发现 " + resources.size() + " 个候选资源" +
                        (opaqueMedia > 0 ? "，另有 " + opaqueMedia + " 个 blob/MediaSource" : "") +
                        " · 已按清单、直链和分片排序";
        core.chrome().showActionSheet("媒体中心", subtitle, items, icons, null, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.enterPagePictureInPicture();
                else if (which == 1) {
                    core.autoPictureInPicture = !core.autoPictureInPicture;
                    core.prefs.edit().putBoolean("auto_picture_in_picture", core.autoPictureInPicture).apply();
                    core.toast(core.autoPictureInPicture ? "离开应用时将尝试进入画中画" : "自动画中画已关闭");
                } else {
                    int index = which - 2;
                    if (index >= 0 && index < resources.size()) showMediaResourceActions(resources.get(index));
                }
            }
        });
    }

    void showMediaResourceActions(final MediaResourceSniffer.Resource resource) {
        showMediaResourceActions(resource, true);
    }

    void showMediaResourceActions(final MediaResourceSniffer.Resource resource, boolean allowManifestInspection) {
        String lowerUrl = resource.url.toLowerCase(Locale.US);
        final boolean manifest = allowManifestInspection && ("HLS 流".equals(resource.kind) ||
                "DASH 流".equals(resource.kind) || "Smooth 流".equals(resource.kind) ||
                "媒体清单".equals(resource.kind) || resource.mime.contains("mpegurl") ||
                resource.mime.contains("dash+xml") || resource.mime.contains("vnd.ms-sstr") ||
                lowerUrl.contains(".m3u") || lowerUrl.contains(".mpd") ||
                lowerUrl.contains(".ism/manifest") || lowerUrl.contains(".isml/manifest"));
        String[] actions = manifest ? new String[] { "解析清单、轨道与加密信息", "使用外部播放器打开", "发送到外部下载器", "下载资源", "在新标签页打开", "复制媒体地址", "分享媒体地址" }
                : new String[] { "使用外部播放器打开", "发送到外部下载器", "下载资源", "在新标签页打开", "复制媒体地址", "分享媒体地址" };
        int[] icons = manifest ? new int[] { BrowserIconView.SPEED, BrowserIconView.SPEED, BrowserIconView.STORAGE, BrowserIconView.STORAGE, BrowserIconView.PLUS, BrowserIconView.PLUS, BrowserIconView.SHARE }
                : new int[] { BrowserIconView.SPEED, BrowserIconView.STORAGE, BrowserIconView.STORAGE, BrowserIconView.PLUS, BrowserIconView.PLUS, BrowserIconView.SHARE };
        core.chrome().showActionSheet(resource.kind, core.hostOf(resource.url) + " · " + resource.mime, actions, icons, null, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (manifest && which == 0) { inspectMediaManifest(resource); return; }
                if (manifest) which--;
                if (which == 0) openMediaExternally(resource);
                else if (which == 1) core.downloads().sendToExternalDownloader(resource.url);
                else if (which == 2) core.downloads().enqueueDownload(core.webView, resource.url,
                        core.webView == null ? null : core.webView.getSettings().getUserAgentString(), null, resource.mime);
                else if (which == 3) core.tabs().openUrlInNewTab(resource.url, true);
                else if (which == 4) {
                    android.content.ClipboardManager manager = (android.content.ClipboardManager) core.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (manager != null) manager.setPrimaryClip(android.content.ClipData.newPlainText("媒体地址", resource.url));
                    core.toast("媒体地址已复制");
                } else {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("text/plain");
                    share.putExtra(Intent.EXTRA_TEXT, resource.url);
                    try { core.startActivity(Intent.createChooser(share, "分享媒体地址")); } catch (Exception e) { core.toast("没有可用的分享应用"); }
                }
            }
        });
    }

    void inspectMediaManifest(final MediaResourceSniffer.Resource resource) {
        final WebView sourceView = core.webView;
        final long sourceSequence = core.navigationSequence;
        if (sourceView == null || resource == null) return;
        final HashMap<String, String> headers = new HashMap<String, String>(core.downloadToolkit().downloadContextHeaders(sourceView, resource.url));
        headers.put("User-Agent", sourceView.getSettings().getUserAgentString());
        headers.put("Accept", "application/vnd.apple.mpegurl, application/x-mpegurl, application/dash+xml, application/vnd.ms-sstr+xml, application/xml, text/xml, text/plain, */*");
        String cookie = CookieManager.getInstance().getCookie(resource.url);
        if (cookie != null && cookie.length() > 0) headers.put("Cookie", cookie);
        core.toast("正在解析媒体清单…");
        if (!core.executeTask(core.scriptNetworkExecutor, new Runnable() {
            @Override public void run() {
                HttpURLConnection connection = null;
                try {
                    connection = NetworkSecurity.openPublicGetFollowingRedirects(
                            NetworkSecurity.parseHttpUrl(resource.url), 5000, 7000, headers);
                    int status = connection.getResponseCode();
                    if (status < 200 || status >= 300) throw new IOException("HTTP " + status);
                    if (connection.getContentLength() > 2097152) throw new IOException("清单超过 2 MB");
                    byte[] data = NetworkSecurity.readBounded(connection.getInputStream(), 2097152, "清单超过 2 MB");
                    final String base = connection.getURL().toString();
                    String responseMime = connection.getContentType();
                    if (responseMime == null || responseMime.length() == 0) responseMime = resource.mime;
                    final MediaManifestParser.Playlist parsed = MediaManifestParser.parse(base, responseMime,
                            new String(data, StandardCharsets.UTF_8));
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!core.activityDestroyed && core.isCurrentPageCallback(sourceView, sourceSequence))
                                showManifestVariants(resource, parsed);
                        }
                    });
                } catch (final Exception error) {
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!core.activityDestroyed && core.isCurrentPageCallback(sourceView, sourceSequence))
                                core.toast("清单解析失败：" + core.safeMessage(error));
                        }
                    });
                } finally {
                    if (connection != null) connection.disconnect();
                }
            }
        })) core.toast("媒体解析服务繁忙，请稍后重试");
    }

    void showManifestVariants(MediaResourceSniffer.Resource source, final MediaManifestParser.Playlist playlist) {
        String state = (playlist.live ? "直播" : "点播") + " · " + playlist.segments + " 个已列出分片" +
                (playlist.encrypted ? " · 检测到加密" : " · 未发现清单加密标签");
        if (playlist.variants.size() == 0) {
            Dialogs.prompt(core, playlist.format + " 清单信息", state +
                    (playlist.encrypted ? "\n\n加密流只交给兼容播放器处理，不会伪装成可直接合并的视频。" : ""));
            return;
        }
        final ArrayList<MediaResourceSniffer.Resource> variants = new ArrayList<MediaResourceSniffer.Resource>();
        String[] labels = new String[playlist.variants.size()];
        int[] icons = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            MediaManifestParser.Variant parsed = playlist.variants.get(i);
            MediaResourceSniffer.Resource item = new MediaResourceSniffer.Resource();
            item.url = parsed.url;
            item.mime = "HLS".equals(playlist.format) ? "application/vnd.apple.mpegurl" :
                    ("DASH".equals(playlist.format) ? "application/dash+xml" : "application/vnd.ms-sstr+xml");
            item.kind = playlist.format + " 子流";
            item.pageHost = source.pageHost;
            labels[i] = parsed.label;
            icons[i] = BrowserIconView.SPEED;
            variants.add(item);
            core.mediaSniffer.observe(item.url, item.mime, item.pageHost);
        }
        core.chrome().showActionSheet(playlist.format + " 清晰度与轨道", state, labels, icons, null, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which >= 0 && which < variants.size()) showMediaResourceActions(variants.get(which), false);
            }
        });
    }

    void openMediaExternally(MediaResourceSniffer.Resource resource) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.parse(resource.url), resource.mime.length() == 0 ? "video/*" : resource.mime);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            core.startActivity(intent);
        } catch (Exception e) { core.toast("没有兼容此外部媒体的播放器"); }
    }
}
