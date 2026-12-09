// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.view.ViewGroup;
import android.webkit.JsPromptResult;
import android.webkit.WebView;
import android.widget.FrameLayout;
import org.json.JSONObject;

/** Owns the QR scanner destination, native overlay and scan-result actions. */
final class QrScannerController {
    private final BrowserCore core;

    QrScannerController(BrowserCore core) {
        this.core = core;
    }

    void startQrScan() {
        if (!core.requireStartupReady()) return;
        core.chrome().dismissOverlayForNavigation();
        Intent intent = new Intent(core, QrScannerActivity.class);
        intent.putExtra(QrScannerActivity.EXTRA_DARK, core.nightMode);
        core.startActivityForResult(intent, BrowserCore.QR_SCANNER_ACTIVITY_REQUEST);
    }

    void showQrScannerPage() {
        if (core.webView == null) return;
        WebView source = core.webView;
        core.nav().prepareHomeDestination(source);
        core.currentPageUrl = BrowserCore.QR_URL;
        core.currentPageHost = "";
        core.pageHosts.put(source, "");
        core.qrScannerViews.add(source);
        core.trustedHomeViews.remove(source);
        core.customHomeViews.remove(source);
        core.renderedHomeKeys.remove(source);
        // Keep the WebView on a trivial local QR document so the existing tab/back state machine
        // stays intact; the native Camera2 + ZXing overlay does the actual scanning.
        source.loadDataWithBaseURL(BrowserCore.QR_URL, "<!doctype html><html><body></body></html>",
                "text/html", "UTF-8", BrowserCore.QR_URL);
        core.tabs().updateCurrentTab(BrowserCore.QR_URL, "扫描二维码");
        core.requestChromeUpdate();
        showNativeScannerOverlay();
    }

    void showNativeScannerOverlay() {
        // WebView callbacks can re-enter the QR destination while the native layer is already
        // visible. Rebuilding it here races Camera2 configure/close callbacks, so keep the live one.
        if (core.nativeQrScanner != null && core.nativeQrScanner.isActive()
                && core.nativeQrScanner.getParent() == core.rootFrame) return;
        dismissNativeScannerOverlay();
        if (core.rootFrame == null) return;
        core.nativeQrScanner = new NativeQrScanner(core, new NativeQrScanner.Callback() {
            @Override public void onResult(String value) {
                dismissNativeScannerOverlay();
                showQrResult(value);
            }
            @Override public void onCancel() {
                dismissNativeScannerOverlay();
                returnFromQrScanner();
            }
            @Override public void onUseSystemScanner() {
                dismissNativeScannerOverlay();
                fallbackToBuiltInScanner();
            }
        }, core.nightMode, core.dp(24));
        core.rootFrame.addView(core.nativeQrScanner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        core.nativeQrScanner.start();
    }

    void dismissNativeScannerOverlay() {
        if (core.nativeQrScanner == null) return;
        core.nativeQrScanner.destroy();
        if (core.nativeQrScanner.getParent() != null && core.rootFrame != null)
            core.rootFrame.removeView(core.nativeQrScanner);
        core.nativeQrScanner = null;
    }

    boolean handleQrScannerPrompt(final WebView source, String message, String value,
                                          JsPromptResult result) {
        if (!core.qrToken().equals(message)) return false;
        boolean accepted = result != null && source != null && source == core.webView &&
                core.isQrScannerUrl(source.getUrl()) && core.qrScannerViews.contains(source);
        if (result != null) result.confirm("");
        if (!accepted) return true;
        try {
            JSONObject payload = new JSONObject(value == null ? "{}" : value);
            if (payload.optBoolean("cancel", false)) {
                core.qrScannerViews.remove(source);
                source.post(new Runnable() {
                    @Override public void run() { returnFromQrScanner(); }
                });
            } else if (payload.optBoolean("external", false)) {
                core.qrScannerViews.remove(source);
                source.post(new Runnable() {
                    @Override public void run() {
                        fallbackToBuiltInScanner();
                    }
                });
            } else {
                final String scanned = payload.optString("value", "").trim();
                if (scanned.length() == 0 || scanned.length() > 16 * 1024) {
                    core.toast("二维码内容为空或异常过长");
                    source.post(new Runnable() {
                        @Override public void run() { if (source == core.webView) showQrScannerPage(); }
                    });
                } else {
                    core.qrScannerViews.remove(source);
                    source.post(new Runnable() {
                        @Override public void run() { showQrResult(scanned); }
                    });
                }
            }
        } catch (Exception error) {
            core.toast("无法读取扫码结果");
            if (source != null) source.post(new Runnable() {
                @Override public void run() { if (source == core.webView) showQrScannerPage(); }
            });
        }
        return true;
    }

    /** No system scanner app could return a result: go back to the built-in scanner page. */
    private void fallbackToBuiltInScanner() {
        if (launchExternalQrScanner()) return;
        core.toast("没有可返回扫码结果的系统应用，已切回内置扫码");
        showQrScannerPage();
    }

    boolean launchExternalQrScanner() {
        String[] actions = new String[] {
                "com.google.zxing.client.android.SCAN",
                "com.srowen.bs.android.SCAN"
        };
        for (String action : actions) {
            Intent scan = new Intent(action);
            scan.putExtra("SCAN_MODE", "QR_CODE_MODE");
            scan.putExtra("PROMPT_MESSAGE", "扫描二维码");
            try {
                core.startActivityForResult(scan, BrowserCore.QR_SCAN_REQUEST);
                return true;
            } catch (Exception ignored) {}
        }
        return false;
    }

    void showQrResult(final String value) {
        String preview = value.replace('\n', ' ').replace('\r', ' ');
        preview = UiText.ellipsize(preview, 180);
        final boolean link = core.isHttpUrl(value);
        String[] items = link
                ? new String[] { "打开链接", "在新标签页打开", "复制内容", "使用搜索引擎搜索" }
                : new String[] { "使用搜索引擎搜索", "复制内容", "重新扫描" };
        int[] icons = link
                ? new int[] { BrowserIconView.SEARCH, BrowserIconView.PLUS,
                        BrowserIconView.SHARE, BrowserIconView.SEARCH }
                : new int[] { BrowserIconView.SEARCH, BrowserIconView.SHARE, BrowserIconView.QR };
        final Runnable rescan = new Runnable() {
            @Override public void run() { startQrScan(); }
        };
        core.chrome().showActionSheet("二维码内容", preview, items, icons, null, null, rescan, rescan, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (link && which == 0) core.startup().loadInput(value);
                else if (link && which == 1) core.tabs().openUrlInNewTab(value, true);
                else if ((link && which == 2) || (!link && which == 1)) {
                    ClipboardManager manager = (ClipboardManager) core.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (manager != null) manager.setPrimaryClip(ClipData.newPlainText("二维码内容", value));
                    core.toast("二维码内容已复制");
                    returnFromQrScanner();
                } else if (!link && which == 2) {
                    startQrScan();
                } else {
                    core.startup().loadInput(value);
                }
            }
        });
    }

    void returnFromQrScanner() {
        if (core.webView == null) return;
        core.qrScannerViews.remove(core.webView);
        if (core.isQrScannerUrl(core.webView.getUrl()) && core.webView.canGoBack()) core.nav().goBackWebView(core.webView);
        else if (core.isQrScannerUrl(core.webView.getUrl())) core.startup().showHome();
    }

    void resumeQrScannerIfNeeded() {
        if (core.nativeQrScanner != null) {
            core.nativeQrScanner.start();
            return;
        }
        if (core.webView == null || !core.isQrScannerUrl(core.webView.getUrl()) || !core.qrScannerViews.contains(core.webView)) return;
        try { core.webView.evaluateJavascript("window.__medianRestartScanner&&window.__medianRestartScanner();", null); }
        catch (RuntimeException ignored) {}
    }

}
