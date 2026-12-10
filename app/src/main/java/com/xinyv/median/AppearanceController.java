// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebView;
import android.widget.Switch;
import android.widget.TextView;

/** Owns the live dark/night theme: chrome repaint, overlay tree theming and WebView background policy wiring. */
final class AppearanceController {
    private final BrowserCore core;

    AppearanceController(BrowserCore core) {
        this.core = core;
    }

    void toggleNightMode() {
        core.nightMode = !core.nightMode;
        core.prefs.edit().putBoolean("night_mode", core.nightMode).apply();

        // Immediately update all backgrounds before re-rendering content
        applyDarkMode();

        // Update WebView background color immediately to prevent flash
        if (core.webView != null) {
            core.webView.setBackgroundColor(core.nightMode ? BrowserCore.DARK_WEB : BrowserCore.WHITE);
        }

        // Update all tab backgrounds
        for (BrowserCore.BrowserTab tab : core.tabs().list) {
            if (tab.liveView != null) {
                tab.liveView.setBackgroundColor(core.nightMode ? BrowserCore.DARK_WEB : BrowserCore.WHITE);
            }
        }

        // Invalidate only the cached HTML. The document identity is theme-independent, so
        // keeping renderedHomeKeys avoids pushing a new home entry onto the back stack.
        core.cachedHomeKey = "";

        // Re-render content after backgrounds are updated
        String activeUrl = core.webView == null ? core.currentPageUrl : core.webView.getUrl();
        if (activeUrl == null || activeUrl.length() == 0) activeUrl = core.currentPageUrl;
        if (core.isHomeUrl(activeUrl)) {
            // Both palettes live in the home document; pick one in place. The theme is a
            // runtime paint state, so a back/forward restoration cannot resurrect an old
            // light document behind dark chrome.
            core.startup().applyHomeNightMode(core.webView);
        } else if (core.isQrScannerUrl(activeUrl)) {
            core.qr().showQrScannerPage();
        } else if (core.webView != null && core.isInternalBrowserUrl(activeUrl)) {
            // Reload internal pages (settings, etc.) to apply new theme
            core.nav().reloadWebView(core.webView);
        } else if (core.webView != null && core.isNetworkPage(activeUrl)) {
            // Re-apply the complete site policy so WebView providers that cache the darkening
            // flag do not leave a light surface behind after a live theme switch.
            core.appliedSiteSettings.remove(core.webView);
            core.webViewSetup().applySiteSettings(core.webView, core.hostOf(activeUrl));
            core.webView.postInvalidateOnAnimation();
        }
    }

    protected void applyDarkMode() {
        applyThemeSignal();
        for (BrowserCore.BrowserTab tab : core.tabs().list) if (tab.liveView != null) core.webViewSetup().applyDarkMode(tab.liveView);
        applyChromeTheme();
        refreshActiveSheetTheme();
    }

    void applyThemeSignal() {
        try { core.getTheme().applyStyle(core.nightMode ? R.style.AppThemeSignalDark : R.style.AppThemeSignalLight, true); }
        catch (RuntimeException ignored) {}
    }

    void applyChromeTheme() {
        if (core.browserChrome == null || core.topBar == null || core.bottomBar == null || core.addressPill == null || core.addressBar == null) return;
        int background = core.nightMode ? BrowserCore.DARK_BACKGROUND : BrowserCore.WHITE;
        int surface = core.nightMode ? BrowserCore.DARK_SURFACE : BrowserCore.SURFACE;
        int foreground = core.nightMode ? BrowserCore.DARK_TEXT : BrowserCore.TEXT;
        int hint = core.nightMode ? BrowserCore.DARK_MUTED : 0xff80868b;
        if (core.rootFrame != null) core.rootFrame.setBackgroundColor(background);
        core.browserChrome.setBackgroundColor(background);
        core.topBar.setBackgroundColor(background);
        core.bottomBar.setBackgroundColor(background);
        if (core.statusBarBackground != null) core.statusBarBackground.setBackgroundColor(background);
        if (core.navigationBarBackground != null) core.navigationBarBackground.setBackgroundColor(background);
        if (core.webContainer != null) {
            int webBackground = core.nightMode ? BrowserCore.DARK_WEB : BrowserCore.WHITE;
            core.webContainer.setBackgroundColor(webBackground);
            // During the short WebView construction window the container still owns the
            // startup surface. Repaint that child as well so a live toggle cannot leave a
            // bright rectangle behind the dark chrome.
            for (int i = 0; i < core.webContainer.getChildCount(); i++) {
                View child = core.webContainer.getChildAt(i);
                if (child != null && child != core.webView) child.setBackgroundColor(webBackground);
            }
        }
        core.addressPill.setBackground(core.roundRect(surface, 999));
        core.addressBar.setTextColor(foreground);
        core.addressBar.setHintTextColor(hint);
        tintIconTree(core.topBar, foreground);
        tintIconTree(core.bottomBar, foreground);
        Window window = core.getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            android.view.WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int appearance = core.nightMode ? 0 : (android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                controller.setSystemBarsAppearance(appearance,
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        } else {
            window.setStatusBarColor(background);
            window.setNavigationBarColor(background);
        }
        if (Build.VERSION.SDK_INT < 30) {
            int flags = 0;
            if (!core.nightMode) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            window.getDecorView().setSystemUiVisibility(flags);
        }
        core.chrome().setImmersiveSystemBars(core.chromeHiddenByScroll);
    }

    void refreshActiveSheetTheme() {
        if (core.activeOverlayPanel != null && core.activeOverlaySheet) themeSheetTree(core.activeOverlayPanel);
    }

    protected void themeSheetTree(View view) {
        if (view == null) return;
        int surface = core.nightMode ? BrowserCore.DARK_SHEET : BrowserCore.WHITE;
        int primary = core.nightMode ? BrowserCore.DARK_TEXT : BrowserCore.TEXT;
        int muted = core.nightMode ? BrowserCore.DARK_MUTED : BrowserCore.MUTED;
        int accent = core.nightMode ? BrowserCore.DARK_ACCENT : BrowserCore.BLUE;
        Object marker = view.getTag();
        int tag = marker instanceof Integer ? (Integer) marker : 0;
        if (tag == BrowserCore.SHEET_TAG_SURFACE) view.setBackground(core.roundRect(surface, 20));
        else if (tag == BrowserCore.SHEET_TAG_HANDLE)
            view.setBackground(core.sheetHandleDrawable());
        else if (tag == BrowserCore.SHEET_TAG_PLAIN_SURFACE || tag == BrowserCore.SHEET_TAG_ROW) {
            // Scroll/list surfaces and rows must be repainted as well as their labels: a
            // platform foreground or animator can otherwise keep the light-theme drawable
            // alive in the gaps after an in-place dark-mode switch.
            view.setBackgroundColor(surface);
            view.setForeground(null);
            view.setStateListAnimator(null);
            view.setBackgroundTintList(null);
        }
        if (view instanceof BrowserIconView) ((BrowserIconView) view).setTintColor(tag == BrowserCore.SHEET_TAG_ACCENT ? accent : primary);
        if (view instanceof TextView) {
            if (tag == BrowserCore.SHEET_TAG_PRIMARY) ((TextView) view).setTextColor(primary);
            else if (tag == BrowserCore.SHEET_TAG_MUTED) ((TextView) view).setTextColor(muted);
            else if (tag == BrowserCore.SHEET_TAG_ACCENT) ((TextView) view).setTextColor(accent);
        }
        if (view instanceof Switch) {
            Switch toggle = (Switch) view;
            int[][] states = new int[][] { new int[] { android.R.attr.state_checked }, new int[] {} };
            toggle.setThumbTintList(new ColorStateList(states, new int[] {
                    accent, core.nightMode ? 0xffbdc1c6 : 0xff757575
            }));
            toggle.setTrackTintList(new ColorStateList(states, new int[] {
                    0x761a73e8, core.nightMode ? 0xff505459 : 0xffbdc1c6
            }));
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) themeSheetTree(group.getChildAt(i));
        }
    }

    void tintIconTree(View view, int color) {
        if (view instanceof BrowserIconView) ((BrowserIconView) view).setTintColor(color);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) tintIconTree(group.getChildAt(i), color);
        }
    }

}
