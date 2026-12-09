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
 * 下载子系统：入队、策略面板、任务操作与文件打开。
 *
 * <p>下载任务的真正执行在 {@link AdaptiveDownloadService}，文件系统细节在
 * {@link DownloadToolkit}，这里只负责把它们串到界面上：WebView 的 DownloadListener、
 * 链接长按菜单、媒体中心的"保存"入口都经由 {@link BrowserCore#downloads()} 进来。
 *
 * <p>Kept out of BrowserCore only for size. The activity-result route for the SAF
 * directory picker stays in Core because {@code onActivityResult} owns it.
 */
final class DownloadController {
    private final BrowserCore core;

    DownloadController(BrowserCore core) { this.core = core; }

    void enqueueDownload(WebView source, String url, String userAgent,
                                 String contentDisposition, String mimetype) {
        enqueueDownload(source, url, userAgent, contentDisposition, mimetype, 0L);
    }

    void enqueueDownload(WebView source, String url, String userAgent,
                                 String contentDisposition, String mimetype, long expectedTotalBytes) {
        enqueueDownloadAdvanced(url, userAgent, contentDisposition, mimetype, "",
                core.downloadToolkit().downloadContextHeaders(source, url), false, expectedTotalBytes);
    }

    protected boolean enqueueDownloadAdvanced(String url, String userAgent, String contentDisposition,
                                            String mimetype, String preferredName, Map<String, String> extraHeaders) {
        return enqueueDownloadAdvanced(url, userAgent, contentDisposition, mimetype, preferredName, extraHeaders, false);
    }

    protected boolean enqueueDownloadAdvanced(String url, String userAgent, String contentDisposition,
                                            String mimetype, String preferredName, Map<String, String> extraHeaders,
                                            boolean publicOnly) {
        return enqueueDownloadAdvanced(url, userAgent, contentDisposition, mimetype, preferredName,
                extraHeaders, publicOnly, 0L);
    }

    protected boolean enqueueDownloadAdvanced(String url, String userAgent, String contentDisposition,
                                            String mimetype, String preferredName, Map<String, String> extraHeaders,
                                            boolean publicOnly, long expectedTotalBytes) {
        try {
            url = NetworkSecurity.parseHttpUrl(url).toString();
        } catch (Exception invalidUrl) {
            core.toast("只允许下载有效的 HTTP(S) 资源");
            return false;
        }
        Uri directory = DownloadDirectory.selectedTree(core);
        if (directory != null && !DownloadDirectory.hasWriteGrant(core, directory)) {
            core.toast("下载文件夹授权已失效，请在下载设置中重新选择文件夹");
            return false;
        }
        DownloadStore.Item duplicate = core.services.downloads().findBlockingDuplicate(url, 15000L);
        if (duplicate != null) {
            if (DownloadStore.STATUS_FAILED.equals(duplicate.status))
                core.toast("相同地址刚刚失败，请在下载中心重试");
            else if (DownloadStore.STATUS_PAUSED.equals(duplicate.status))
                core.toast("相同任务已暂停，请在下载中心继续");
            else core.toast("相同资源已经在下载中");
            return false;
        }
        String filename = core.downloadToolkit().uniqueDownloadName(DownloadFileTypes.resolveName(
                url, contentDisposition, mimetype, "", preferredName));
        String resolvedMime = DownloadFileTypes.resolveMime(filename, mimetype, "");
        try {
            long expected = Math.max(0L, expectedTotalBytes);
            enqueueAdaptiveFallback(url, userAgent, filename, resolvedMime, extraHeaders, publicOnly, expected);
            core.toast("开始下载：" + filename + (expected > 0L ? " · " + ByteFormat.humanBytes(expected) : ""));
            return true;
        } catch (Exception failure) {
            core.toast("下载启动失败：" + core.safeMessage(failure));
        }
        return false;
    }

    void enqueueAdaptiveFallback(String url, String userAgent, String filename, String mime,
                                         Map<String, String> extraHeaders, boolean publicOnly,
                                         long expectedTotalBytes) throws Exception {
        if (Build.VERSION.SDK_INT >= 33 &&
                core.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            core.requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 409);
        boolean wifiOnly = core.prefs.getBoolean("download_wifi_only", false);
        boolean allowRoaming = core.prefs.getBoolean("download_allow_roaming", false);
        boolean chargingOnly = core.prefs.getBoolean("download_charging_only", false);
        String persistedHeaders = core.downloadToolkit().downloadHeadersJson(extraHeaders);
        long id = core.services.downloads().addAdaptive(url, filename, mime,
                userAgent == null ? "" : userAgent, persistedHeaders,
                wifiOnly, allowRoaming, chargingOnly, publicOnly, expectedTotalBytes);
        try {
            Intent service = new Intent(core, AdaptiveDownloadService.class);
            service.setAction(AdaptiveDownloadService.ACTION_DOWNLOAD);
            service.putExtra(AdaptiveDownloadService.EXTRA_ID, id);
            service.putExtra(AdaptiveDownloadService.EXTRA_URL, url);
            service.putExtra(AdaptiveDownloadService.EXTRA_NAME, filename);
            service.putExtra(AdaptiveDownloadService.EXTRA_MIME, mime);
            service.putExtra(AdaptiveDownloadService.EXTRA_USER_AGENT, userAgent == null ? "" : userAgent);
            String cookie = CookieManager.getInstance().getCookie(url);
            service.putExtra(AdaptiveDownloadService.EXTRA_COOKIE, cookie == null ? "" : cookie);
            service.putExtra(AdaptiveDownloadService.EXTRA_HEADERS, persistedHeaders);
            service.putExtra(AdaptiveDownloadService.EXTRA_WIFI_ONLY, wifiOnly);
            service.putExtra(AdaptiveDownloadService.EXTRA_ALLOW_ROAMING, allowRoaming);
            service.putExtra(AdaptiveDownloadService.EXTRA_CHARGING_ONLY, chargingOnly);
            service.putExtra(AdaptiveDownloadService.EXTRA_PUBLIC_ONLY, publicOnly);
            service.putExtra(AdaptiveDownloadService.EXTRA_TOTAL_BYTES, expectedTotalBytes);
            core.startForegroundService(service);
        } catch (Exception error) {
            core.services.downloads().remove(id);
            throw error;
        }
    }

    void showDownloadCenter() {
        try { core.startActivity(new Intent(core, DownloadCenterActivity.class)); }
        catch (RuntimeException error) { core.toast("无法打开下载中心：" + core.safeMessage(error)); }
    }

    protected void showDownloadSettings() {
        String[] items = new String[] { "修改下载文件夹\n当前：" + DownloadDirectory.label(core),
                "下载策略\n" + core.downloadToolkit().downloadPolicySummary(), "下载中心" };
        final Runnable returnHere = new Runnable() { @Override public void run() { showDownloadSettings(); } };
        core.chrome().showActionSheet("下载设置", "内置下载器与文件保存", items,
                new int[] { BrowserIconView.STORAGE, BrowserIconView.SETTINGS, BrowserIconView.STORAGE },
                null, null, core, new BrowserCore.SheetHandler() {
                    @Override public void onItem(int which) {
                        if (which == 0) DownloadDirectory.showPickerDialog(core, BrowserCore.DOWNLOAD_DIRECTORY_REQUEST, returnHere);
                        else if (which == 1) showDownloadPolicy(returnHere);
                        else showDownloadCenter();
                    }
                });
    }

    void showDownloadPolicy(final Runnable returnAction) {
        final String[] labels = new String[] { "仅在非计费网络下载", "允许数据漫游下载", "仅在充电时下载" };
        final boolean[] checked = new boolean[] {
                core.prefs.getBoolean("download_wifi_only", false),
                core.prefs.getBoolean("download_allow_roaming", false),
                core.prefs.getBoolean("download_charging_only", false)
        };
        AlertDialog dialog = new AlertDialog.Builder(core).setTitle("下载策略")
                .setMultiChoiceItems(labels, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which, boolean isChecked) { checked[which] = isChecked; }
                })
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        core.prefs.edit().putBoolean("download_wifi_only", checked[0])
                                .putBoolean("download_allow_roaming", checked[1])
                                .putBoolean("download_charging_only", checked[2]).apply();
                        core.toast("下载策略已更新");
                        core.continueSettingsPanel(returnAction);
                    }
                }).setNegativeButton("取消", new DialogReturn(core, returnAction))
                .setOnCancelListener(new DialogReturn(core, returnAction)).create();
        core.secureDialog(dialog);
        dialog.show();
    }

    void showDownloadActions(final DownloadStore.Item original) {
        final DownloadStore.Item latest = core.services.downloads().get(original.id);
        final DownloadStore.Item item = latest == null ? original : latest;
        String cancelLabel = item.isAdaptive() ? "取消下载任务" : "移除旧版系统任务";
        String[] actions = new String[] { "打开文件", "分享文件", "重新下载", "复制下载地址", "计算 SHA-256", "查看详细信息", cancelLabel, "仅忘记 Median 记录" };
        int[] icons = new int[] { BrowserIconView.PLUS, BrowserIconView.SHARE, BrowserIconView.RELOAD, BrowserIconView.PLUS,
                BrowserIconView.SHIELD, BrowserIconView.STORAGE, BrowserIconView.CLOSE, BrowserIconView.CLOSE };
        core.chrome().showActionSheet(item.filename, core.downloadToolkit().downloadStatusSummary(item.id), actions, icons, null, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) openDownloadedFile(item, false);
                else if (which == 1) openDownloadedFile(item, true);
                else if (which == 2) enqueueDownloadAdvanced(item.url,
                        core.webView == null ? null : core.webView.getSettings().getUserAgentString(), null,
                        item.mime, item.filename, core.downloadToolkit().downloadContextHeaders(core.webView, item.url));
                else if (which == 3) core.copyText("下载地址", item.url, "下载地址已复制");
                else if (which == 4) calculateDownloadSha256(item);
                else if (which == 5) showDownloadDetails(item);
                else if (which == 6) {
                    if (item.isAdaptive()) {
                        Intent cancel = new Intent(core, AdaptiveDownloadService.class);
                        cancel.setAction(AdaptiveDownloadService.ACTION_CANCEL);
                        cancel.putExtra(AdaptiveDownloadService.EXTRA_ID, item.id);
                        try { core.startService(cancel); } catch (RuntimeException ignored) {}
                        core.toast("已请求取消下载");
                    } else {
                        DownloadManager manager = (DownloadManager) core.getSystemService(android.content.Context.DOWNLOAD_SERVICE);
                        if (manager != null) manager.remove(item.id);
                        core.services.downloads().remove(item.id);
                        core.toast("下载任务与系统记录已移除");
                    }
                } else {
                    core.services.downloads().remove(item.id);
                    core.toast("Median 下载记录已移除");
                }
            }
        });
    }

    void showDownloadDetails(DownloadStore.Item source) {
        final DownloadStore.Item refreshed = core.services.downloads().get(source.id);
        final DownloadStore.Item item = refreshed == null ? source : refreshed;
        String time = item.createdAt <= 0 ? "未知" : new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(new java.util.Date(item.createdAt));
        String engine = item.isAdaptive() ? "Median 内部下载" : "旧版系统下载记录";
        String progress = item.isAdaptive() ? (item.totalBytes > 0L ?
                "\n进度：" + ByteFormat.humanBytes(item.downloadedBytes) + " / " + ByteFormat.humanBytes(item.totalBytes) :
                "\n进度：" + ByteFormat.humanBytes(item.downloadedBytes) + " / 总大小未知") : "";
        String message = "状态：" + core.downloadToolkit().downloadStatusSummary(item.id) +
                "\n引擎：" + engine + progress +
                "\n文件：" + item.filename +
                "\n类型：" + (item.mime.length() == 0 ? "未知" : item.mime) +
                "\n创建时间：" + time +
                "\n任务 ID：" + item.id +
                "\n地址：" + item.url;
        AlertDialog dialog = new AlertDialog.Builder(core).setTitle("下载详细信息").setMessage(message)
                .setPositiveButton("复制地址", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { core.copyText("下载地址", item.url, "下载地址已复制"); }
                }).setNegativeButton("关闭", null).create();
        core.secureDialog(dialog);
        dialog.show();
    }

    void calculateDownloadSha256(final DownloadStore.Item source) {
        final DownloadStore.Item refreshed = core.services.downloads().get(source.id);
        final DownloadStore.Item item = refreshed == null ? source : refreshed;
        final Uri uri = core.downloadToolkit().downloadedUri(item);
        if (uri == null) { core.toast("文件尚未下载完成"); return; }
        if (core.scriptNetworkExecutor == null || core.scriptNetworkExecutor.isShutdown()) return;
        core.toast("正在计算 SHA-256…");
        core.executeTask(core.scriptNetworkExecutor, new Runnable() {
            @Override public void run() {
                InputStream input = null;
                try {
                    MessageDigest digest = MessageDigest.getInstance("SHA-256");
                    input = core.getContentResolver().openInputStream(uri);
                    if (input == null) throw new IllegalStateException("无法读取文件");
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
                    byte[] bytes = digest.digest();
                    final String hex = HexCodec.encode(bytes, bytes.length, false, false);
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (core.activityDestroyed) return;
                            core.copyText("SHA-256", hex, "SHA-256 已计算并复制");
                            AlertDialog dialog = Dialogs.promptDialog(core, "SHA-256", item.filename + "\n\n" + hex, "确定");
                            core.secureDialog(dialog); dialog.show();
                        }
                    });
                } catch (final Exception e) {
                    core.uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!core.activityDestroyed) core.toast("校验失败：" + core.safeMessage(e));
                        }
                    });
                } finally { NetworkSecurity.closeQuietly(input); }
            }
        });
    }

    void openDownloadedFile(DownloadStore.Item source, boolean share) {
        DownloadStore.Item refreshed = core.services.downloads().get(source.id);
        DownloadStore.Item item = refreshed == null ? source : refreshed;
        try {
            Uri uri = core.downloadToolkit().downloadedUri(item);
            if (uri == null) { core.toast("文件尚未下载完成或已被移除"); return; }
            String mime = DownloadFileTypes.mimeForOpen(core.getContentResolver(), uri, item.filename, item.mime);
            if (!share && DownloadFileTypes.isApk(item.filename, mime) && Build.VERSION.SDK_INT >= 26 &&
                    !core.getPackageManager().canRequestPackageInstalls()) {
                core.toast("请允许 Median 安装下载的 APK，授权后再次点“打开”");
                core.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + core.getPackageName())));
                return;
            }
            Intent intent;
            if (share) {
                intent = new Intent(Intent.ACTION_SEND);
                intent.setType(mime);
                intent.putExtra(Intent.EXTRA_STREAM, uri);
            } else {
                intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(uri, mime);
            }
            intent.setClipData(ClipData.newRawUri(item.filename, uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            core.toast(share ? "正在打开分享面板" : "正在打开：" + item.filename);
            core.startActivity(share ? Intent.createChooser(intent, "分享下载文件") : intent);
        } catch (Exception e) { core.toast("打开失败：没有可用应用，或文件已被移动"); }
    }

    /**
     * Gives URL-only download clients (1DM, ADM, etc.) a safe hand-off. Cookies,
     * Authorization headers and the WebView profile are intentionally not shared.
     */
    void sendToExternalDownloader(String url) {
        try {
            final ArrayList<Intent> candidates = ExternalDownloadIntents.candidates(core, url);
            if (candidates.isEmpty()) { core.toast("没有可接收下载链接的外部应用"); return; }
            Dialogs.list(core, "选择外部下载器", ExternalDownloadIntents.labels(core, candidates), new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface dialog, int which) {
                            try { core.startActivity(candidates.get(which)); }
                            catch (ActivityNotFoundException error) { core.toast("此外部应用已不可用，请重新选择下载器"); }
                            catch (RuntimeException error) { core.toast("无法发送下载链接：" + core.safeMessage(error)); }
                        }
                    });
        } catch (ActivityNotFoundException e) {
            core.toast("没有可用的外部下载器");
        } catch (Exception e) {
            core.toast("无法发送下载链接：" + core.safeMessage(e));
        }
    }
}
