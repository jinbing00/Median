// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.SystemClock;

/**
 * Owns the "open link in an external app" policy: resolve the user's mode, confirm
 * when asked, and launch a sanitized intent. The host supplies only Android/state
 * primitives; the policy decision and intent hygiene stay here.
 */
final class ExternalNavigationController {
    interface Host {
        Context context();
        SharedPreferences prefs();
        void toast(String message);
        void startActivity(Intent intent);
    }

    private final Host host;
    private long lastBlockToastAt;

    ExternalNavigationController(Host host) { this.host = host; }

    String externalAppMode() {
        SharedPreferences prefs = host.prefs();
        if (prefs == null) return ExternalAppPolicy.DEFAULT;
        return ExternalAppPolicy.normalize(prefs.getString(ExternalAppPolicy.KEY, ExternalAppPolicy.DEFAULT));
    }

    void handleExternalNavigation(String url) {
        String mode = externalAppMode();
        if (ExternalAppPolicy.ALLOW.equals(mode)) startExternalNavigation(url);
        else if (ExternalAppPolicy.BLOCK.equals(mode)) {
            // A hostile/looping page can fire the same scheme several times per second.
            // Keep the silent block, but do not stack identical toasts over each other.
            long now = SystemClock.uptimeMillis();
            if (now - lastBlockToastAt > 4000L) {
                lastBlockToastAt = now;
                host.toast("已阻止打开外部应用");
            }
        } else confirmExternalNavigation(url);
    }

    void confirmExternalNavigation(final String url) {
        String scheme;
        try { scheme = Uri.parse(url).getScheme(); } catch (Exception e) { scheme = "外部应用"; }
        new AlertDialog.Builder(host.context()).setTitle("打开外部应用？")
                .setMessage("网页请求打开 “" + (scheme == null ? "未知" : scheme) + "” 链接。仅在你信任当前网站时继续。")
                .setPositiveButton("继续", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { startExternalNavigation(url); }
                }).setNegativeButton("取消", null).show();
    }

    void startExternalNavigation(String url) {
        try {
            Intent external;
            if (url.regionMatches(true, 0, "intent:", 0, 7)) {
                Intent parsed = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                if (parsed.getData() == null) throw new IllegalArgumentException("外部地址无效");
                external = new Intent(Intent.ACTION_VIEW, parsed.getData());
            } else external = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            external.addCategory(Intent.CATEGORY_BROWSABLE);
            external.setComponent(null);
            external.setPackage(null);
            external.setSelector(null);
            int unsafeGrants = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
            external.setFlags(external.getFlags() & ~unsafeGrants);
            external.setClipData(null);
            host.startActivity(external);
        } catch (Exception e) { host.toast("无法打开此链接"); }
    }
}
