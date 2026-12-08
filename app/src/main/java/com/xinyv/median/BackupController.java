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
 * Owns backup and restore: the plain bookmark JSON import/export, the encrypted full-state
 * backup (AES-GCM via PortableBackupCodec), and the settings snapshot codec that turns the
 * browser preference fields into JSON and back. Moved verbatim out of BrowserCore; behavior
 * and message text are unchanged.
 *
 * Allowed BrowserCore members (add to this list before reaching for anything new):
 *   state   prefs, dataStore, bookmarkFolders, scriptStore, siteSettingsStore, searchEngines,
 *           services, scriptExecutor, uiHandler, appliedSiteSettings, siteExceptions,
 *           adBlockEnabled, desktopMode, nightMode, httpsOnly, restoreTabs, searchEngine,
 *           performanceMode, acceptThirdPartyCookies, autoPictureInPicture,
 *           cleanTrackingParameters, passwordAutofillEnabled, passwordSavePromptsEnabled,
 *           MODE_PERFORMANCE, MODE_POWER_SAVE
 *   actions dp, toast, safeMessage, executeTask, secureDialog, librarySheet, script,
 *           homeOpenMode, homePageConfig, normalizeConfiguredHomeUrl, validSearchTemplate,
 *           refreshHomeAfterLibraryChange, rebuildAdBlockRulesAsync, updateFilterSubscriptions,
 *           applyDarkMode, applyPerformanceMode, applyRestoredTabs
 */
final class BackupController {
    private final BrowserCore core;

    BackupController(BrowserCore core) {
        this.core = core;
    }

    protected void writeBackup(final Uri uri) {
        if (uri == null || core.scriptExecutor == null || core.scriptExecutor.isShutdown()) return;
        String prepared;
        try {
            JSONObject root = new JSONObject(core.dataStore.exportJson());
            root.put("bookmarkFolders", new JSONObject(core.bookmarkFolders.exportJson()));
            prepared = root.toString();
        } catch (Exception error) { core.toast("无法整理书签备份"); return; }
        final String json = prepared;
        core.executeTask(core.scriptExecutor, new Runnable() {
            @Override public void run() {
                OutputStream output = null;
                Exception failure = null;
                try {
                    output = core.getContentResolver().openOutputStream(uri, "w");
                    if (output == null) throw new IllegalStateException("无法打开目标文件");
                    output.write(json.getBytes("UTF-8"));
                    output.flush();
                } catch (Exception e) { failure = e; }
                finally { NetworkSecurity.closeQuietly(output); }
                final Exception error = failure;
                core.uiHandler.post(new Runnable() { @Override public void run() { core.toast(error == null ? "书签备份已导出" : "导出失败：" + core.safeMessage(error)); } });
            }
        });
    }

    protected void readBackup(final Uri uri) {
        if (uri == null || core.scriptExecutor == null || core.scriptExecutor.isShutdown()) return;
        core.toast("正在检查备份…");
        core.executeTask(core.scriptExecutor, new Runnable() {
            @Override public void run() {
                InputStream input = null;
                int imported = 0;
                Exception failure = null;
                try {
                    input = core.getContentResolver().openInputStream(uri);
                    if (input == null) throw new IllegalStateException("无法打开备份文件");
                    ByteArrayOutputStream output = new ByteArrayOutputStream(32 * 1024);
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (output.size() + read > 4 * 1024 * 1024) throw new IllegalArgumentException("备份超过 4 MB");
                        output.write(buffer, 0, read);
                    }
                    String raw = output.toString("UTF-8");
                    String trimmed = raw.trim();
                    if (trimmed.startsWith("<")) {
                        imported = importBookmarkHtml(raw);
                    } else {
                        imported = core.dataStore.importJson(raw);
                        JSONObject root = new JSONObject(raw);
                        JSONObject folders = root.optJSONObject("bookmarkFolders");
                        if (folders != null) core.bookmarkFolders.mergeJson(folders.toString());
                    }
                } catch (Exception e) { failure = e; }
                finally { NetworkSecurity.closeQuietly(input); }
                final int count = imported;
                final Exception error = failure;
                core.uiHandler.post(new Runnable() { @Override public void run() {
                    if (error == null) core.refreshHomeAfterLibraryChange();
                    core.toast(error == null ? "已导入 " + count + " 个新书签" : "导入失败：" + core.safeMessage(error));
                } });
            }
        });
    }

    protected int importBookmarkHtml(String raw) {
        return core.librarySheet().importBookmarkHtml(raw);
    }

    protected void showFullBackupPassword(final Uri uri, final boolean exporting) {
        if (uri == null) return;
        final EditText password = new EditText(core);
        password.setHint(exporting ? "设置备份口令（至少 10 个字符）" : "输入备份口令");
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText confirmation = new EditText(core);
        confirmation.setHint("再次输入备份口令");
        confirmation.setSingleLine(true);
        confirmation.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout fields = new LinearLayout(core);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(core.dp(18), 0, core.dp(18), 0);
        fields.addView(password);
        if (exporting) fields.addView(confirmation);
        final AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle(exporting ? "加密完整备份" : "解密完整备份")
                .setMessage(exporting ? "包含书签、历史、标签、设置、脚本、过滤订阅和密码。离线页面及下载文件不包含在内。忘记口令将无法恢复。" :
                        "恢复会替换当前浏览数据、脚本、设置和密码。AES-GCM 校验失败时不会应用备份。")
                .setView(fields)
                .setPositiveButton(exporting ? "加密导出" : "解密恢复", null)
                .setNegativeButton("取消", null).create();
        core.secureDialog(dialog);
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        String first = password.getText().toString();
                        if (first.length() < 10 || first.length() > 256) {
                            password.setError("备份口令需为 10–256 个字符");
                            return;
                        }
                        if (exporting && !first.equals(confirmation.getText().toString())) {
                            confirmation.setError("两次输入的口令不一致");
                            return;
                        }
                        dialog.dismiss();
                        if (exporting) createFullBackup(uri, first.toCharArray());
                        else restoreFullBackup(uri, first.toCharArray());
                    }
                });
            }
        });
        dialog.show();
    }

    protected void createFullBackup(final Uri uri, final char[] password) {
        core.toast("正在加密完整备份…");
        core.services.passwords().exportJson(new PasswordVault.Callback<String>() {
            @Override public void onComplete(final String vaultJson, Exception error) {
                if (error != null) {
                    java.util.Arrays.fill(password, '\0');
                    core.toast("读取密码库失败：" + core.safeMessage(error));
                    return;
                }
                core.executeTask(core.scriptExecutor, new Runnable() {
                    @Override public void run() {
                        OutputStream output = null;
                        Exception failure = null;
                        try {
                            JSONObject root = new JSONObject();
                            root.put("format", "median-portable-state");
                            root.put("version", 1);
                            root.put("createdAt", System.currentTimeMillis());
                            root.put("browser", core.dataStore.exportPortable());
                            root.put("bookmarkFolders", new JSONObject(core.bookmarkFolders.exportJson()));
                            root.put("sites", new JSONObject(core.siteSettingsStore.exportJson()));
                            root.put("scripts", new JSONArray(core.scriptStore.exportJson()));
                            root.put("filters", new JSONArray(core.services.filters().exportJson()));
                            root.put("customFilters", core.prefs.getString("custom_filter_rules", ""));
                            root.put("settings", settingsSnapshot());
                            root.put("passwords", new JSONArray(vaultJson == null ? "[]" : vaultJson));
                            byte[] encoded = PortableBackupCodec.encrypt(root, password);
                            output = core.getContentResolver().openOutputStream(uri, "w");
                            if (output == null) throw new IllegalStateException("无法打开目标文件");
                            output.write(encoded);
                            output.flush();
                        } catch (Exception e) { failure = e; }
                        finally {
                            java.util.Arrays.fill(password, '\0');
                            if (output != null) try { output.close(); } catch (Exception ignored) {}
                        }
                        final Exception result = failure;
                        core.uiHandler.post(new Runnable() {
                            @Override public void run() { core.toast(result == null ? "加密完整备份已导出" : "完整备份失败：" + core.safeMessage(result)); }
                        });
                    }
                });
            }
        });
    }

    protected JSONObject settingsSnapshot() throws Exception {
        JSONObject value = new JSONObject();
        value.put("adBlock", core.adBlockEnabled);
        value.put("desktop", core.desktopMode);
        value.put("night", core.nightMode);
        value.put("httpsOnly", core.httpsOnly);
        value.put("restoreTabs", core.restoreTabs);
        value.put("homeOpenMode", core.homeOpenMode());
        value.put("homeCustomUrl", core.normalizeConfiguredHomeUrl(core.prefs.getString("home_custom_url", "")));
        value.put("thirdPartyCookies", core.acceptThirdPartyCookies);
        value.put("searchEngine", core.searchEngine);
        List<SearchEngineStore.Engine> customEngines = core.searchEngines.customEngines();
        value.put("customSearch", customEngines.size() == 0 ? "" : customEngines.get(0).template);
        value.put("customSearchEngines", core.searchEngines.exportJson());
        value.put("performanceMode", core.performanceMode);
        // Retain the legacy field for older backup readers; the unsafe direct-network mode was
        // removed and is never restored.
        value.put("networkDirect", false);
        value.put("autoPip", core.autoPictureInPicture);
        value.put("cleanTracking", core.cleanTrackingParameters);
        value.put("passwordAutofill", core.passwordAutofillEnabled);
        value.put("passwordSavePrompts", core.passwordSavePromptsEnabled);
        value.put("siteExceptions", new JSONArray(core.siteExceptions));
        HomePageConfig home = core.homePageConfig();
        value.put("homeTitle", home.title);
        value.put("homeSubtitle", home.subtitle);
        value.put("homeLogoStyle", home.logoStyle);
        value.put("homeLogoCode", home.logoCode);
        value.put("homeLogoMode", home.logoMode);
        value.put("homeLogoLetterSpacing", home.logoLetterSpacing);
        value.put("homeLogoGradientAngle", home.logoGradientAngle);
        value.put("homeLogoFontSize", home.logoFontSize);
        value.put("homeLogoFontWeight", home.logoFontWeight);
        value.put("homeLogoImageWidth", home.logoImageWidth);
        value.put("homeLogoImageHeight", home.logoImageHeight);
        value.put("homeLogoImageRadius", home.logoImageRadius);
        value.put("homeAccent", home.accent);
        value.put("homeWallpaperDim", home.wallpaperDim);
        value.put("homeWallpaperBlur", home.wallpaperBlur);
        value.put("homeWallpaperFit", home.wallpaperFit);
        value.put("homeSearchStyle", home.searchStyle);
        value.put("homeLayout", home.layout);
        value.put("homeTileShape", home.tileShape);
        value.put("homeShortcutColumns", home.shortcutColumns);
        value.put("homeShowSearch", home.showSearch);
        value.put("homeShowEngines", home.showEngines);
        value.put("homeShowShortcuts", home.showShortcuts);
        value.put("homeShowCorner", home.showCornerBrand);
        value.put("homeShowClock", home.showClock);
        value.put("homeCustomCss", home.customCss);
        value.put("homeCustomHtmlEnabled", home.customHtmlEnabled);
        value.put("homeCustomHtml", CustomHomeHtml.clean(core.prefs.getString("home_custom_html", "")));
        value.put("homeCustomHtmlVersion", home.customHtmlVersion);
        return value;
    }

    protected void restoreFullBackup(final Uri uri, final char[] password) {
        if (core.scriptExecutor == null || core.scriptExecutor.isShutdown()) return;
        core.toast("正在验证并恢复完整备份…");
        core.executeTask(core.scriptExecutor, new Runnable() {
            @Override public void run() {
                InputStream input = null;
                Exception failure = null;
                String passwords = null;
                int bookmarks = 0;
                try {
                    input = core.getContentResolver().openInputStream(uri);
                    if (input == null) throw new IllegalStateException("无法打开备份文件");
                    byte[] encoded = NetworkSecurity.readBounded(input, 20 * 1024 * 1024, "备份超过 20 MB");
                    input = null;
                    JSONObject root = PortableBackupCodec.decrypt(encoded, password);
                    if (!"median-portable-state".equals(root.optString("format")) || root.optInt("version", 0) != 1)
                        throw new IllegalArgumentException("备份内容版本不受支持");
                    JSONObject browser = root.getJSONObject("browser");
                    JSONObject sites = root.getJSONObject("sites");
                    JSONArray scripts = root.getJSONArray("scripts");
                    JSONArray filters = root.getJSONArray("filters");
                    JSONArray vault = root.getJSONArray("passwords");
                    JSONObject settings = root.getJSONObject("settings");
                    if (scripts.length() > 128 || filters.length() > 32 || vault.length() > 500)
                        throw new IllegalArgumentException("备份条目超过安全限制");
                    bookmarks = core.dataStore.importPortable(browser);
                    JSONObject folderState = root.optJSONObject("bookmarkFolders");
                    if (folderState != null) core.bookmarkFolders.importJson(folderState.toString());
                    core.siteSettingsStore.importJson(sites.toString());
                    core.scriptStore.importJson(scripts.toString());
                    core.services.filters().importJson(filters.toString());
                    String custom = root.optString("customFilters", "");
                    if (custom.length() > 256 * 1024) throw new IllegalArgumentException("自定义规则超过限制");
                    core.prefs.edit().putString("custom_filter_rules", custom).commit();
                    applySettingsSnapshot(settings);
                    passwords = vault.toString();
                } catch (Exception e) { failure = e; }
                finally {
                    java.util.Arrays.fill(password, '\0');
                    if (input != null) try { input.close(); } catch (Exception ignored) {}
                }
                final Exception error = failure;
                final String vaultJson = passwords;
                final int bookmarkCount = bookmarks;
                core.uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (error != null) { core.toast("恢复失败：" + core.safeMessage(error)); return; }
                        core.services.passwords().importJson(vaultJson, new PasswordVault.Callback<Integer>() {
                            @Override public void onComplete(Integer count, Exception vaultError) {
                                if (vaultError != null) { core.toast("其他数据已恢复，但密码恢复失败：" + core.safeMessage(vaultError)); return; }
                                finishFullRestore(bookmarkCount, count == null ? 0 : count.intValue());
                            }
                        });
                    }
                });
            }
        });
    }

    protected void applySettingsSnapshot(JSONObject value) throws Exception {
        String restoredMode = value.optString("performanceMode", core.MODE_STANDARD);
        if (!core.MODE_PERFORMANCE.equals(restoredMode) && !core.MODE_POWER_SAVE.equals(restoredMode)) restoredMode = core.MODE_STANDARD;
        String restoredSearch = value.optString("searchEngine", "google");
        String restoredCustomSearch = value.optString("customSearch", "").trim();
        if (!core.validSearchTemplate(restoredCustomSearch)) restoredCustomSearch = "";
        JSONArray restoredCustomEngines = value.optJSONArray("customSearchEngines");
        boolean legacyRestoreTabs = value.optBoolean("restoreTabs", false);
        String restoredOpenMode = HomeOpenPolicy.normalize(value.optString("homeOpenMode", ""), legacyRestoreTabs);
        String restoredHomeUrl = core.normalizeConfiguredHomeUrl(value.optString("homeCustomUrl", ""));
        if (HomeOpenPolicy.OPEN_CUSTOM_URL.equals(restoredOpenMode) && restoredHomeUrl.length() == 0)
            restoredOpenMode = HomeOpenPolicy.OPEN_HOME;
        String restoredCustomHtml = CustomHomeHtml.clean(value.optString("homeCustomHtml", ""));
        boolean restoredCustomHtmlEnabled = value.optBoolean("homeCustomHtmlEnabled", false) &&
                CustomHomeHtml.valid(restoredCustomHtml);
        long restoredCustomHtmlVersion = Math.max(0L, value.optLong("homeCustomHtmlVersion", 0L));
        String restoredCustomCss = CustomHomeCss.clean(value.optString("homeCustomCss", ""));
        if (!CustomHomeCss.valid(restoredCustomCss)) restoredCustomCss = "";
        String restoredLogoMode = value.optString("homeLogoMode", "text");
        if (!"text".equals(restoredLogoMode) && !"image".equals(restoredLogoMode) && !"none".equals(restoredLogoMode))
            restoredLogoMode = "text";
        boolean restoredKeepLast = HomeOpenPolicy.KEEP_LAST.equals(restoredOpenMode);
        HashSet<String> exceptions = new HashSet<String>();
        JSONArray array = value.optJSONArray("siteExceptions");
        if (array != null) for (int i = 0; i < array.length() && exceptions.size() < 500; i++) {
            String host = array.optString(i, "").trim().toLowerCase(Locale.US);
            if (host.matches("[a-z0-9._-]{1,253}")) exceptions.add(host);
        }
        HomePageConfig restoredHome = HomePageConfig.createPersonalized(
                value.optString("homeTitle", HomePageConfig.DEFAULT_TITLE),
                value.optString("homeSubtitle", ""), value.optString("homeLogoStyle", "median"),
                value.optString("homeLogoCode", ""), value.optInt("homeLogoLetterSpacing", 0),
                value.optInt("homeLogoGradientAngle", 90), value.optString("homeAccent", "blue"),
                value.optInt("homeWallpaperDim", 28), value.optInt("homeWallpaperBlur", 0),
                value.optString("homeWallpaperFit", "cover"), value.optString("homeSearchStyle", "solid"),
                value.optString("homeLayout", "center"), value.optString("homeTileShape", "rounded"),
                value.optInt("homeShortcutColumns", 4), value.optBoolean("homeShowSearch", true),
                value.optBoolean("homeShowEngines", true), value.optBoolean("homeShowShortcuts", true),
                value.optBoolean("homeShowCorner", true), value.optBoolean("homeShowClock", false),
                restoredCustomHtmlEnabled, false, false, restoredCustomHtmlVersion, 0L, 0L,
                restoredLogoMode, value.optInt("homeLogoFontSize", 47),
                value.optInt("homeLogoFontWeight", 720), value.optInt("homeLogoImageWidth", 132),
                value.optInt("homeLogoImageHeight", 96), value.optInt("homeLogoImageRadius", 0),
                restoredCustomCss);
        SharedPreferences.Editor editor = core.prefs.edit()
                .putBoolean("adblock", value.optBoolean("adBlock", true))
                .putBoolean("desktop", value.optBoolean("desktop", false))
                .putBoolean("night_mode", value.optBoolean("night", false))
                .putBoolean("https_only", value.optBoolean("httpsOnly", true))
                .putBoolean("restore_tabs", restoredKeepLast)
                .putString("home_open_mode", restoredOpenMode)
                .putString("home_custom_url", restoredHomeUrl)
                .putBoolean("accept_third_party_cookies", value.optBoolean("thirdPartyCookies", false))
                .putString("search_engine", restoredSearch)
                .putString("custom_search_template", restoredCustomSearch)
                .putString("performance_mode", restoredMode)
                .putBoolean("auto_picture_in_picture", value.optBoolean("autoPip", false))
                .putBoolean("clean_tracking_parameters", value.optBoolean("cleanTracking", true))
                .putBoolean("password_autofill", value.optBoolean("passwordAutofill", true))
                .putBoolean("password_save_prompts", value.optBoolean("passwordSavePrompts", true))
                .putStringSet("site_exceptions", exceptions)
                .putString("home_title", restoredHome.title)
                .putString("home_subtitle", restoredHome.subtitle)
                .putString("home_logo_style", restoredHome.logoStyle)
                .putString("home_logo_code", restoredHome.logoCode)
                .putString("home_logo_mode", restoredHome.logoMode)
                .putInt("home_logo_letter_spacing", restoredHome.logoLetterSpacing)
                .putInt("home_logo_gradient_angle", restoredHome.logoGradientAngle)
                .putInt("home_logo_font_size", restoredHome.logoFontSize)
                .putInt("home_logo_font_weight", restoredHome.logoFontWeight)
                .putInt("home_logo_image_width", restoredHome.logoImageWidth)
                .putInt("home_logo_image_height", restoredHome.logoImageHeight)
                .putInt("home_logo_image_radius", restoredHome.logoImageRadius)
                .putString("home_accent", restoredHome.accent)
                .putInt("home_wallpaper_dim", restoredHome.wallpaperDim)
                .putInt("home_wallpaper_blur", restoredHome.wallpaperBlur)
                .putString("home_wallpaper_fit", restoredHome.wallpaperFit)
                .putString("home_search_style", restoredHome.searchStyle)
                .putString("home_layout", restoredHome.layout)
                .putString("home_tile_shape", restoredHome.tileShape)
                .putInt("home_shortcut_columns", restoredHome.shortcutColumns)
                .putBoolean("home_show_search", restoredHome.showSearch)
                .putBoolean("home_show_engines", restoredHome.showEngines)
                .putBoolean("home_show_shortcuts", restoredHome.showShortcuts)
                .putBoolean("home_show_corner", restoredHome.showCornerBrand)
                .putBoolean("home_show_clock", restoredHome.showClock)
                .putString("home_custom_css", restoredHome.customCss)
                .putString("home_custom_html", restoredCustomHtml)
                .putBoolean("home_custom_html_enabled", restoredCustomHtmlEnabled)
                .putLong("home_custom_html_version", restoredCustomHtmlVersion);
        if (!editor.commit()) throw new IllegalStateException("无法保存恢复设置");
        core.searchEngines.replaceFromJson(restoredCustomEngines, restoredCustomSearch);
        if ("custom".equals(restoredSearch)) {
            List<SearchEngineStore.Engine> migrated = core.searchEngines.customEngines();
            restoredSearch = migrated.size() == 0 ? "google" : migrated.get(0).id;
        }
        if (!core.searchEngines.contains(restoredSearch)) restoredSearch = "google";
        core.prefs.edit().putString("search_engine", restoredSearch).apply();
        core.adBlockEnabled = value.optBoolean("adBlock", true);
        core.desktopMode = value.optBoolean("desktop", false);
        core.nightMode = value.optBoolean("night", false);
        core.httpsOnly = value.optBoolean("httpsOnly", true);
        core.restoreTabs = restoredKeepLast;
        core.acceptThirdPartyCookies = value.optBoolean("thirdPartyCookies", false);
        core.searchEngine = restoredSearch;
        core.performanceMode = restoredMode;
        core.autoPictureInPicture = value.optBoolean("autoPip", false);
        core.cleanTrackingParameters = value.optBoolean("cleanTracking", true);
        core.passwordAutofillEnabled = value.optBoolean("passwordAutofill", true);
        core.passwordSavePromptsEnabled = value.optBoolean("passwordSavePrompts", true);
        core.siteExceptions = exceptions;
    }

    protected void finishFullRestore(int bookmarks, int passwords) {
        core.appliedSiteSettings.clear();
        core.script().refreshUserScriptRegistrations(false);
        core.rebuildAdBlockRulesAsync(false);
        core.applyDarkMode();
        core.applyPerformanceMode();
        core.applyRestoredTabs();
        core.updateFilterSubscriptions(false);
        core.toast("完整备份已恢复：" + bookmarks + " 个书签、" + passwords + " 个密码条目");
    }}
