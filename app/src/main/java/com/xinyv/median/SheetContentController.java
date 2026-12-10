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
 * Renders sheet content that is laid out as tiles rather than list rows: the dashboard grid used
 * by the main menu and the settings grid, plus the tab switcher cards. Moved verbatim out of
 * BrowserCore; layout numbers and message text are unchanged.
 *
 * Allowed BrowserCore members (add to this list before reaching for anything new):
 *   state   nightMode, rootFrame, tabs, currentTabIndex, systemInsetTop, systemInsetBottom,
 *           overlayScrimReused, activeOverlayPanel, activeOverlaySheet,
 *           activeOverlayBackAction, activeOverlayDismissAction
 *   actions dp, iconButton, installSheetDrag, themeSheetTree, sheetHandleDrawable, roundRect,
 *           obtainOverlay, dismissOverlay, navigateOverlayBack, dismissOverlayForNavigation,
 *           switchTab, newTab, closeTabAt, persistSession, saveCurrentTab, hostOf, safeTitle,
 *           requireStartupReady, reduceMotion, toast
 */
final class SheetContentController {
    private final BrowserCore core;

    SheetContentController(BrowserCore core) {
        this.core = core;
    }

    protected void showDashboardSheet(String title, String subtitle, String[] items, int[] icons,
                                   int[] rowKinds, int columns, int[] sectionStarts,
                                   String[] sectionTitles, final Runnable backAction,
                                   final Runnable footerAction, String footerText, int footerIcon,
                                   final BrowserCore.SheetHandler handler) {
        core.chrome().dismissOverlayForNavigation();
        final int sheetSurface = core.nightMode ? core.DARK_SHEET : core.WHITE;
        final int sheetText = core.nightMode ? core.DARK_TEXT : core.TEXT;
        final int sheetMuted = core.nightMode ? core.DARK_MUTED : core.MUTED;
        final int tileSurface = core.nightMode ? core.DARK_CARD : core.SURFACE;
        final FrameLayout overlay = core.chrome().obtainOverlay(Color.argb(104, 0, 0, 0));
        overlay.setClickable(true);
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { core.chrome().dismissOverlay(); }
        });

        LinearLayout panel = new LinearLayout(core);
        panel.setTag(core.SHEET_TAG_SURFACE);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(core.roundRect(sheetSurface, 20));
        panel.setPadding(core.dp(10), core.dp(7), core.dp(10), core.dp(10));
        panel.setClickable(true);
        panel.setElevation(core.dp(12));

        View handle = new View(core);
        handle.setTag(core.SHEET_TAG_HANDLE);
        handle.setBackground(core.sheetHandleDrawable());
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(core.dp(48), core.dp(30));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(handle, handleParams);
        handle.setContentDescription("下拉关闭");
        core.chrome().installSheetDrag(handle, panel);

        SheetHeader header = new SheetHeader.Builder(core)
                .title(title, 18f, sheetText)
                .subtitle(subtitle, 12f, sheetMuted)
                .back(backAction != null, "返回上一级")
                .close(true, "关闭")
                .iconSize(44, sheetText)
                .build(
                        new View.OnClickListener() {
                            @Override public void onClick(View view) { core.chrome().navigateOverlayBack(); }
                        },
                        null,
                        new View.OnClickListener() {
                            @Override public void onClick(View view) { core.chrome().dismissOverlay(); }
                        });
        panel.addView(header.view(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        core.chrome().installSheetDrag(header.view(), panel);

        ScrollView scroll = new ScrollView(core);
        scroll.setTag(core.SHEET_TAG_PLAIN_SURFACE);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(false);
        scroll.setBackgroundColor(sheetSurface);
        LinearLayout content = new LinearLayout(core);
        content.setTag(core.SHEET_TAG_PLAIN_SURFACE);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(core.dp(1), core.dp(5), core.dp(1), core.dp(2));
        content.setBackgroundColor(sheetSurface);
        scroll.addView(content);

        final float extraFontScale = Math.max(0f, core.getResources().getConfiguration().fontScale - 1f);
        final int tileHeightDp = Math.round((columns == 2 ? 82 : 98) + extraFontScale * 44);
        final int sectionHeightDp = Math.round(27 + extraFontScale * 16);
        int contentHeightDp = 0;
        LinearLayout row = null;
        int itemsInRow = 0;
        int sectionIndex = 0;
        for (int i = 0; i < items.length; i++) {
            boolean startsSection = sectionStarts != null && sectionIndex < sectionStarts.length &&
                    i == sectionStarts[sectionIndex];
            if (startsSection) {
                if (row != null && itemsInRow > 0) {
                    while (itemsInRow < columns) {
                        row.addView(new View(core), new LinearLayout.LayoutParams(0, core.dp(tileHeightDp), 1f));
                        itemsInRow++;
                    }
                    content.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            core.dp(tileHeightDp)));
                    contentHeightDp += tileHeightDp;
                    row = null;
                    itemsInRow = 0;
                }
                String section = sectionTitles != null && sectionIndex < sectionTitles.length
                        ? sectionTitles[sectionIndex] : "";
                sectionIndex++;
                TextView label = new TextView(core);
                label.setTag(core.SHEET_TAG_ACCENT);
                label.setText(section);
                label.setTextColor(core.nightMode ? core.DARK_ACCENT : core.BLUE);
                label.setTextSize(12f);
                label.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                label.setGravity(Gravity.CENTER_VERTICAL);
                label.setPadding(core.dp(5), core.dp(5), core.dp(5), core.dp(2));
                content.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, core.dp(sectionHeightDp)));
                contentHeightDp += sectionHeightDp;
            }

            if (row == null) {
                row = new LinearLayout(core);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
            }
            final int index = i;
            String item = items[i] == null ? "" : items[i];
            int detailBreak = item.indexOf('\n');
            String primary = detailBreak < 0 ? item : item.substring(0, detailBreak);
            String detail = detailBreak < 0 ? "" : item.substring(detailBreak + 1).trim();
            int kind = rowKinds != null && i < rowKinds.length ? rowKinds[i] : core.SHEET_ROW_NAVIGATE;
            boolean toggle = kind == core.SHEET_ROW_TOGGLE_ON || kind == core.SHEET_ROW_TOGGLE_OFF;
            boolean checked = kind == core.SHEET_ROW_TOGGLE_ON;

            LinearLayout tile = new LinearLayout(core);
            tile.setOrientation(columns == 2 ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            tile.setGravity(columns == 2 ? Gravity.CENTER_VERTICAL : Gravity.CENTER);
            tile.setPadding(columns == 2 ? core.dp(10) : core.dp(5), core.dp(7), columns == 2 ? core.dp(8) : core.dp(5), core.dp(7));
            int tileColor = toggle && checked ? (core.nightMode ? 0xff203654 : 0xffe8f0fe) : tileSurface;
            tile.setBackground(core.roundRect(tileColor, 15));
            tile.setForeground(new android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(core.nightMode ? 0x356b9bea : 0x2e1a73e8),
                    null, core.roundRect(Color.WHITE, 15)));
            tile.setClickable(true);
            tile.setFocusable(true);
            tile.setMinimumWidth(core.dp(48));
            tile.setMinimumHeight(core.dp(48));
            boolean detailShowsState = detail.contains("已开启") || detail.contains("已关闭");
            tile.setContentDescription(primary + (detail.length() == 0 ? "" : "，" + detail) +
                    (toggle && !detailShowsState ? (checked ? "，已开启" : "，已关闭") : ""));

            BrowserIconView icon = core.chrome().iconButton(icons != null && i < icons.length
                    ? icons[i] : BrowserIconView.MENU, primary);
            icon.setClickable(false);
            icon.setFocusable(false);
            if (toggle && checked) icon.setTag(core.SHEET_TAG_ACCENT);
            icon.setTintColor(toggle && checked ? (core.nightMode ? core.DARK_ACCENT : core.BLUE) : sheetText);
            LinearLayout.LayoutParams iconParams = columns == 2
                    ? new LinearLayout.LayoutParams(core.dp(32), core.dp(32))
                    : new LinearLayout.LayoutParams(core.dp(29), core.dp(29));
            if (columns == 3) iconParams.gravity = Gravity.CENTER_HORIZONTAL;
            if (columns != 2 || !toggle) tile.addView(icon, iconParams);

            LinearLayout labels = new LinearLayout(core);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setGravity(columns == 2 ? Gravity.CENTER_VERTICAL : Gravity.CENTER_HORIZONTAL);
            labels.setPadding(columns == 2 && !toggle ? core.dp(9) : 0, 0, 0, 0);
            LinearLayout.LayoutParams labelsParams = columns == 2
                    ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            if (columns == 3) labelsParams.topMargin = core.dp(5);

            TextView label = new TextView(core);
            label.setTag(core.SHEET_TAG_PRIMARY);
            label.setText(primary);
            label.setTextColor(sheetText);
            label.setTextSize(columns == 2 ? 13.5f : 12.5f);
            label.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
            label.setGravity(columns == 2 ? Gravity.START : Gravity.CENTER);
            label.setMaxLines(2);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            labels.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            if (detail.length() > 0) {
                TextView detailLabel = new TextView(core);
                detailLabel.setTag(core.SHEET_TAG_MUTED);
                detailLabel.setText(detail);
                detailLabel.setTextColor(sheetMuted);
                detailLabel.setTextSize(columns == 2 ? 11.5f : 10.5f);
                detailLabel.setGravity(columns == 2 ? Gravity.START : Gravity.CENTER);
                detailLabel.setSingleLine(true);
                detailLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
                detailLabel.setPadding(0, core.dp(2), 0, 0);
                labels.addView(detailLabel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if (toggle) {
                TextView state = new TextView(core);
                state.setTag(core.SHEET_TAG_MUTED);
                state.setText(checked ? "已开启" : "已关闭");
                state.setTextColor(sheetMuted);
                state.setTextSize(10.5f);
                state.setGravity(columns == 2 ? Gravity.START : Gravity.CENTER);
                state.setPadding(0, core.dp(2), 0, 0);
                labels.addView(state, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            tile.addView(labels, labelsParams);
            if (toggle && columns == 2) {
                Switch stateSwitch = new Switch(core);
                stateSwitch.setChecked(checked);
                stateSwitch.setShowText(false);
                stateSwitch.setClickable(false);
                stateSwitch.setFocusable(false);
                stateSwitch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                stateSwitch.setMinimumWidth(0);
                int[][] states = new int[][] {
                        new int[] { android.R.attr.state_checked }, new int[] {}
                };
                stateSwitch.setThumbTintList(new ColorStateList(states, new int[] {
                        core.nightMode ? core.DARK_ACCENT : core.BLUE,
                        core.nightMode ? 0xffbdc1c6 : 0xff757575
                }));
                stateSwitch.setTrackTintList(new ColorStateList(states, new int[] {
                        core.nightMode ? 0x796b9bea : 0x761a73e8,
                        core.nightMode ? 0xff505459 : 0xffbdc1c6
                }));
                tile.addView(stateSwitch, new LinearLayout.LayoutParams(core.dp(54), core.dp(48)));
            }
            tile.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    core.chrome().dismissOverlayForNavigation();
                    handler.onItem(index);
                }
            });

            LinearLayout.LayoutParams tileParams = new LinearLayout.LayoutParams(0, core.dp(tileHeightDp - 6), 1f);
            int horizontalGap = core.dp(columns == 2 ? 5 : 4);
            tileParams.setMargins(horizontalGap, core.dp(3), horizontalGap, core.dp(3));
            row.addView(tile, tileParams);
            itemsInRow++;
            if (itemsInRow == columns || i == items.length - 1) {
                while (itemsInRow < columns) {
                    row.addView(new View(core), new LinearLayout.LayoutParams(0, core.dp(tileHeightDp), 1f));
                    itemsInRow++;
                }
                content.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        core.dp(tileHeightDp)));
                contentHeightDp += tileHeightDp;
                row = null;
                itemsInRow = 0;
            }
        }
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (footerAction != null) {
            LinearLayout footer = new LinearLayout(core);
            footer.setOrientation(LinearLayout.HORIZONTAL);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.setPadding(core.dp(12), 0, core.dp(12), 0);
            footer.setBackground(core.roundRect(core.nightMode ? 0xff203654 : 0xffe8f0fe, 14));
            footer.setForeground(new android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(core.nightMode ? 0x356b9bea : 0x2e1a73e8),
                    null, core.roundRect(Color.WHITE, 14)));
            footer.setClickable(true);
            footer.setFocusable(true);
            footer.setMinimumHeight(core.dp(50));
            footer.setContentDescription(footerText);
            BrowserIconView footerImage = core.chrome().iconButton(footerIcon, footerText);
            footerImage.setTag(core.SHEET_TAG_ACCENT);
            footerImage.setClickable(false);
            footerImage.setFocusable(false);
            footerImage.setTintColor(core.nightMode ? core.DARK_ACCENT : core.BLUE);
            footer.addView(footerImage, new LinearLayout.LayoutParams(core.dp(30), core.dp(30)));
            TextView footerLabel = new TextView(core);
            footerLabel.setTag(core.SHEET_TAG_PRIMARY);
            footerLabel.setText(footerText);
            footerLabel.setTextColor(sheetText);
            footerLabel.setTextSize(14f);
            footerLabel.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
            footerLabel.setPadding(core.dp(10), 0, 0, 0);
            footer.addView(footerLabel, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView chevron = new TextView(core);
            chevron.setTag(core.SHEET_TAG_MUTED);
            chevron.setText("›");
            chevron.setTextColor(sheetMuted);
            chevron.setTextSize(27f);
            footer.addView(chevron);
            LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, core.dp(50));
            footerParams.setMargins(core.dp(4), core.dp(7), core.dp(4), 0);
            panel.addView(footer, footerParams);
            footer.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    core.chrome().dismissOverlayForNavigation();
                    footerAction.run();
                }
            });
        }

        int safeTop = Math.max(0, core.systemInsetTop - core.rootFrame.getPaddingTop());
        int safeBottom = Math.max(0, core.systemInsetBottom - core.rootFrame.getPaddingBottom());
        int maxHeight = Math.round(core.getResources().getDisplayMetrics().heightPixels * .90f) - safeTop - safeBottom;
        int desiredHeight = core.dp(120 + contentHeightDp + (footerAction == null ? 0 : 57));
        int panelHeight = Math.min(maxHeight, desiredHeight);
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, panelHeight, Gravity.BOTTOM);
        panelParams.setMargins(core.dp(6), safeTop, core.dp(6), core.dp(6) + safeBottom);
        overlay.addView(panel, panelParams);
        core.activeOverlayPanel = panel;
        core.activeOverlaySheet = true;
        core.activeOverlayBackAction = backAction;
        core.activeOverlayDismissAction = null;
        core.appearance().themeSheetTree(panel);
        Motion.showSheet(overlay, panel, core.reduceMotion(), !core.overlayScrimReused);
    }

    protected void showTabs() {
        if (!core.requireStartupReady()) return;
        core.tabs().saveCurrentTab();
        core.chrome().dismissOverlayForNavigation();
        final int pageBackground = core.nightMode ? core.DARK_BACKGROUND : core.WHITE;
        final int cardBackground = core.nightMode ? core.DARK_CARD : core.WHITE;
        final int activeCard = core.nightMode ? 0xff203652 : 0xffe8f0fe;
        final int pageText = core.nightMode ? core.DARK_TEXT : core.TEXT;
        final int pageMuted = core.nightMode ? core.DARK_MUTED : core.MUTED;
        final FrameLayout overlay = core.chrome().obtainOverlay(pageBackground);
        overlay.setClickable(true);
        overlay.setFocusableInTouchMode(true);

        LinearLayout page = new LinearLayout(core);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClickable(true);
        int tabsSafeTop = Math.max(0, core.systemInsetTop - core.rootFrame.getPaddingTop());
        if (tabsSafeTop < core.dp(24)) tabsSafeTop = core.dp(24);
        page.setPadding(core.dp(14), tabsSafeTop + core.dp(8), core.dp(14), core.dp(12));
        overlay.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        SheetHeader header = new SheetHeader.Builder(core)
                .title("标签页  " + core.tabs().list.size(), 22f, pageText)
                .action(BrowserIconView.PLUS, "新建标签页")
                .close(true, "返回网页")
                .iconSize(48, pageText)
                .padding(4, 0, 0, 8)
                .build(
                        null,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) { core.chrome().dismissOverlay(); core.tabs().newTab(); }
                        },
                        new View.OnClickListener() {
                            @Override public void onClick(View v) { core.chrome().dismissOverlay(); }
                        });
        page.addView(header.view(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, core.dp(58)));

        final BaseAdapter[] tabAdapterHolder = new BaseAdapter[1];
        final class TabRow {
            final LinearLayout root;
            final TextView title;
            final TextView url;
            final BrowserIconView close;

            TabRow() {
                root = new LinearLayout(core);
                root.setOrientation(LinearLayout.HORIZONTAL);
                root.setGravity(Gravity.CENTER_VERTICAL);
                root.setPadding(core.dp(16), core.dp(8), core.dp(7), core.dp(8));
                root.setElevation(core.dp(1));
                // Bind touch directly to the card instead of relying on ListView row dispatch.
                // Some OEM ListView implementations stop delivering item clicks when a row
                // contains an independently clickable child such as the close button.
                root.setClickable(true);
                root.setLongClickable(true);
                root.setFocusable(false);
                LinearLayout text = new LinearLayout(core);
                text.setOrientation(LinearLayout.VERTICAL);
                text.setGravity(Gravity.CENTER_VERTICAL);
                title = new TextView(core);
                title.setTextColor(pageText);
                title.setTextSize(15.5f);
                title.setSingleLine(true);
                title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                url = new TextView(core);
                url.setTextColor(pageMuted);
                url.setTextSize(12.5f);
                url.setSingleLine(true);
                url.setEllipsize(android.text.TextUtils.TruncateAt.END);
                text.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, core.dp(27)));
                text.addView(url, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, core.dp(23)));
                root.addView(text, new LinearLayout.LayoutParams(0, core.dp(58), 1f));
                close = core.chrome().iconButton(BrowserIconView.CLOSE, "关闭标签页");
                close.setTintColor(pageText);
                // Keep the close affordance touchable without allowing it to steal row focus.
                close.setFocusable(false);
                close.setFocusableInTouchMode(false);
                root.addView(close, new LinearLayout.LayoutParams(core.dp(46), core.dp(46)));
            }

            void bind(final int position) {
                final BrowserCore.BrowserTab boundTab = core.tabs().list.get(position);
                title.setText((boundTab.pinned ? "固定 · " : "") + core.safeTitle(boundTab.title, boundTab.url));
                String host = core.hostOf(boundTab.url);
                url.setText(host.length() == 0 ? "主页" : host);
                root.setBackground(core.roundRect(position == core.tabs().activeIndex ? activeCard : cardBackground, 18));
                root.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View view) {
                        int currentPosition = core.tabs().list.indexOf(boundTab);
                        if (currentPosition < 0) return;
                        core.chrome().dismissOverlay();
                        core.tabs().switchTab(currentPosition);
                    }
                });
                root.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View view) {
                        int currentPosition = core.tabs().list.indexOf(boundTab);
                        if (currentPosition < 0) return false;
                        BrowserCore.BrowserTab tab = core.tabs().list.get(currentPosition);
                        tab.pinned = !tab.pinned;
                        core.persistSession();
                        if (tabAdapterHolder[0] != null) tabAdapterHolder[0].notifyDataSetChanged();
                        core.toast(tab.pinned ? "标签已固定" : "已取消固定");
                        return true;
                    }
                });
                close.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View view) {
                        int currentPosition = core.tabs().list.indexOf(boundTab);
                        if (currentPosition >= 0) core.tabs().closeTabAt(currentPosition);
                    }
                });
            }
        }

        final BaseAdapter tabAdapter = new BaseAdapter() {
            @Override public int getCount() { return core.tabs().list.size(); }
            @Override public BrowserCore.BrowserTab getItem(int position) { return core.tabs().list.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TabRow row;
                if (convertView == null) {
                    row = new TabRow();
                    row.root.setTag(row);
                    convertView = row.root;
                } else row = (TabRow) convertView.getTag();
                row.bind(position);
                return convertView;
            }
        };
        tabAdapterHolder[0] = tabAdapter;
        ListView list = new ListView(core);
        list.setAdapter(tabAdapter);
        list.setBackgroundColor(Color.TRANSPARENT);
        list.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(core.dp(10));
        list.setPadding(0, core.dp(4), 0, core.dp(20));
        list.setClipToPadding(false);
        list.setVerticalScrollBarEnabled(false);
        list.setItemsCanFocus(false);
        page.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        core.activeOverlayPanel = page;
        core.activeOverlaySheet = false;
        core.activeOverlayBackAction = null;
        core.activeOverlayDismissAction = null;
        Motion.showPage(overlay, page, core.reduceMotion(), !core.overlayScrimReused);
    }}
