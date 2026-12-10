// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.WebView;
import java.util.ArrayList;
import java.util.List;

/** Owns vault unlock, external-app mode choice, web permission and geolocation request handling. */
final class PermissionController {
    private final BrowserCore core;

    PermissionController(BrowserCore core) {
        this.core = core;
    }

    protected void withVaultUnlock(Runnable action) {
        withVaultUnlock(action, null);
    }

    protected void withVaultUnlock(Runnable action, final Runnable cancelAction) {
        if (action == null) return;
        if (SystemClock.elapsedRealtime() < core.vaultUnlockedUntil) { action.run(); return; }
        android.app.KeyguardManager manager = (android.app.KeyguardManager) core.getSystemService(android.content.Context.KEYGUARD_SERVICE);
        if (manager == null || !manager.isDeviceSecure()) {
            DialogReturn cancel = new DialogReturn(core, cancelAction);
            new AlertDialog.Builder(core).setTitle("需要安全锁屏")
                    .setMessage("Median 现在把 Keystore 密钥直接绑定到系统身份验证。请先设置 PIN、图案、密码或生物识别，密码库不会提供绕过入口。")
                    .setPositiveButton("打开安全设置", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface dialog, int which) {
                            try { core.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS)); }
                            catch (Exception e) { core.toast("无法打开系统安全设置"); }
                        }
                    }).setNegativeButton("取消", cancel).setOnCancelListener(cancel).show();
            return;
        }
        Intent unlock = manager.createConfirmDeviceCredentialIntent("解锁 Median 密码库", "确认设备身份后继续");
        if (unlock == null) {
            core.toast("系统身份验证不可用，密码库保持锁定");
            core.continueSettingsPanel(cancelAction);
            return;
        }
        core.pendingVaultAction = action;
        core.pendingVaultCancelAction = cancelAction;
        try { core.startActivityForResult(unlock, BrowserCore.VAULT_UNLOCK_REQUEST); }
        catch (Exception e) {
            core.pendingVaultAction = null;
            core.pendingVaultCancelAction = null;
            core.toast("无法调用系统身份验证");
            core.continueSettingsPanel(cancelAction);
        }
    }

    void showExternalAppModeChoice() {
        final String[] modes = ExternalAppPolicy.modes();
        String[] labels = ExternalAppPolicy.labels();
        int checked = ExternalAppPolicy.indexOf(core.externalAppMode());
        final Runnable back = new Runnable() {
            @Override public void run() { core.showPrivacyDataSettings(); }
        };
        new AlertDialog.Builder(core).setTitle("打开外部应用")
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        String mode = modes[which];
                        core.prefs.edit().putString(ExternalAppPolicy.KEY, mode).apply();
                        core.toast("打开外部应用：" + ExternalAppPolicy.label(mode));
                        core.showPrivacyDataSettings();
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { back.run(); }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface dialog) { back.run(); }
                }).show();
    }

    void handleWebPermissionRequest(final WebView source, final PermissionRequest request) {
        if (core.pendingPermissionRequest != null && core.pendingPermissionRequest != request) clearPendingWebPermission(true);
        if (request == null || source == null || source != core.webView || request.getOrigin() == null ||
                !core.sameSecureOrigin(request.getOrigin().toString(), source.getUrl())) {
            if (request != null) request.deny();
            return;
        }
        if (core.isQrScannerUrl(source.getUrl()) && core.qrScannerViews.contains(source)) {
            boolean wantsCamera = false;
            for (String resource : request.getResources()) {
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) wantsCamera = true;
            }
            if (!wantsCamera) { request.deny(); return; }
            ArrayList<String> webResources = new ArrayList<String>();
            webResources.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE);
            ArrayList<String> androidPermissions = new ArrayList<String>();
            androidPermissions.add(Manifest.permission.CAMERA);
            grantWebPermission(source, request.getOrigin().toString(), request,
                    webResources, androidPermissions);
            return;
        }
        final ArrayList<String> webResources = new ArrayList<String>();
        final ArrayList<String> androidPermissions = new ArrayList<String>();
        StringBuilder names = new StringBuilder();
        boolean autoGrant = true;
        String originHost = request.getOrigin().getHost();
        if (originHost == null || originHost.length() == 0) { request.deny(); return; }
        final SiteSettingsStore.SiteSettings site = core.siteSettingsStore == null
                ? new SiteSettingsStore.SiteSettings() : core.siteSettingsStore.forHost(originHost);
        for (String resource : request.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                int camera = site.get(SiteSettingsStore.CAMERA);
                if (camera == SiteSettingsStore.BLOCK) continue;
                if (camera != SiteSettingsStore.ALLOW) autoGrant = false;
                webResources.add(resource);
                if (!androidPermissions.contains(Manifest.permission.CAMERA)) androidPermissions.add(Manifest.permission.CAMERA);
                if (names.length() > 0) names.append("、");
                names.append("摄像头");
            } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                int microphone = site.get(SiteSettingsStore.MICROPHONE);
                if (microphone == SiteSettingsStore.BLOCK) continue;
                if (microphone != SiteSettingsStore.ALLOW) autoGrant = false;
                webResources.add(resource);
                if (!androidPermissions.contains(Manifest.permission.RECORD_AUDIO)) androidPermissions.add(Manifest.permission.RECORD_AUDIO);
                if (names.length() > 0) names.append("、");
                names.append("麦克风");
            }
        }
        if (webResources.size() == 0) { request.deny(); return; }
        final String expectedOrigin = request.getOrigin().toString();
        if (autoGrant) {
            grantWebPermission(source, expectedOrigin, request, webResources, androidPermissions);
            return;
        }
        BrowserCore.DenyDialog deny = new BrowserCore.DenyDialog(request, null);
        showPermissionPrompt("允许网站使用" + names + "？",
                (originHost == null ? "当前网站" : originHost) + "\n\n只允许你正在使用并信任的网站。此次授权会在页面关闭后失效。",
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        grantWebPermission(source, expectedOrigin, request, webResources, androidPermissions);
                    }
                }, deny);
    }

    /** Both web-permission prompts share the allow/deny/cancel dialog skeleton. */
    private void showPermissionPrompt(String title, String message,
                                      DialogInterface.OnClickListener allow,
                                      BrowserCore.DenyDialog deny) {
        new AlertDialog.Builder(core).setTitle(title).setMessage(message)
                .setPositiveButton("仅此次允许", allow)
                .setNegativeButton("阻止", deny).setOnCancelListener(deny).show();
    }

    void grantWebPermission(WebView source, String origin, PermissionRequest request,
                                    List<String> webResources, List<String> androidPermissions) {
        if (origin == null || source != core.webView || !core.sameSecureOrigin(origin, source.getUrl())) { request.deny(); return; }
        ArrayList<String> missing = new ArrayList<String>();
        for (String permission : androidPermissions) if (core.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
        if (missing.size() == 0) request.grant(webResources.toArray(new String[webResources.size()]));
        else {
            if (core.pendingPermissionRequest != null && core.pendingPermissionRequest != request) clearPendingWebPermission(true);
            core.pendingPermissionRequest = request;
            core.pendingPermissionView = source;
            core.pendingPermissionOrigin = origin;
            core.pendingWebPermissionResources = webResources.toArray(new String[webResources.size()]);
            core.requestPermissions(missing.toArray(new String[missing.size()]), BrowserCore.WEB_PERMISSION_REQUEST);
        }
    }

    protected void clearPendingWebPermission(boolean deny) {
        PermissionRequest pending = core.pendingPermissionRequest;
        core.pendingPermissionRequest = null;
        core.pendingWebPermissionResources = null;
        core.pendingPermissionView = null;
        core.pendingPermissionOrigin = null;
        if (deny && pending != null) pending.deny();
    }

    void handleGeolocationRequest(final WebView source, final String origin, final GeolocationPermissions.Callback callback) {
        if (callback == null) return;
        if (core.pendingGeolocationCallback != null && core.pendingGeolocationCallback != callback) {
            core.pendingGeolocationCallback.invoke(core.pendingGeolocationOrigin, false, false);
            core.pendingGeolocationCallback = null;
            core.pendingGeolocationOrigin = null;
            core.pendingGeolocationView = null;
        }
        final String host = core.hostOf(origin);
        if (source == null || source != core.webView || !core.sameSecureOrigin(origin, source.getUrl())) {
            callback.invoke(origin, false, false);
            return;
        }
        SiteSettingsStore.SiteSettings site = core.siteSettingsStore == null
                ? new SiteSettingsStore.SiteSettings() : core.siteSettingsStore.forHost(host);
        int location = site.get(SiteSettingsStore.LOCATION);
        if (location == SiteSettingsStore.BLOCK) { callback.invoke(origin, false, false); return; }
        if (location == SiteSettingsStore.ALLOW) {
            grantGeolocation(source, host, origin, callback);
            return;
        }
        BrowserCore.DenyDialog deny = new BrowserCore.DenyDialog(callback, origin);
        showPermissionPrompt("允许网站获取位置？",
                (host.length() == 0 ? "当前网站" : host) + "\n\nMedian 不会保留此授权；网站仍可能保存你提交的位置。",
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        grantGeolocation(source, host, origin, callback);
                    }
                }, deny);
    }

    void grantGeolocation(WebView source, String host, String origin, GeolocationPermissions.Callback callback) {
        if (source != core.webView || !core.sameSecureOrigin(origin, source.getUrl())) { callback.invoke(origin, false, false); return; }
        if (core.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                core.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            callback.invoke(origin, true, false);
        } else {
            core.pendingGeolocationCallback = callback;
            core.pendingGeolocationOrigin = origin;
            core.pendingGeolocationView = source;
            core.requestPermissions(new String[] { Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION },
                    BrowserCore.GEOLOCATION_PERMISSION_REQUEST);
        }
    }

}
