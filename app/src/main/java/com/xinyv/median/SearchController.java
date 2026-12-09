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
 * 搜索引擎：默认引擎切换、自定义引擎的新增/编辑/删除与地址模板校验。
 *
 * <p>搜索引擎的持久化在 {@link SearchEngineStore}，主页的搜索框浮层在
 * {@link HomeSearchOverlayController}；这里只管设置面板与模板校验，两者都通过
 * Core 的既有入口转发。
 *
 * <p>Kept out of BrowserCore only for size. {@code showTabSearch} stays in Core:
 * it belongs to the tab subsystem, not to engine settings.
 */
final class SearchController {
    private final BrowserCore core;

    SearchController(BrowserCore core) { this.core = core; }

    void loadSearch(String query, String engine) {
        if (query == null || query.trim().length() == 0) return;
        try {
            String q = URLEncoder.encode(query.trim(), "UTF-8");
            String url = core.searchEngines.template(engine).replace("%s", q);
            core.nav().loadNetworkUrl(core.webView, url);
        } catch (Exception e) {
            core.toast("无法创建搜索地址");
        }
    }

    void showSearchEngineDialog() {
        showSearchEngineDialog(core);
    }

    void showSearchEngineDialog(final Runnable returnAction) {
        DialogReturn back = new DialogReturn(core, returnAction);
        final List<SearchEngineStore.Engine> custom = core.searchEngines.customEngines();
        final String[] values = new String[custom.size() + 5];
        final String[] labels = new String[values.length];
        values[0] = "google"; labels[0] = "Google";
        values[1] = "baidu"; labels[1] = "百度";
        values[2] = "bing"; labels[2] = "Bing";
        values[3] = "metaso"; labels[3] = "秘塔AI";
        for (int i = 0; i < custom.size(); i++) {
            values[i + 4] = custom.get(i).id;
            labels[i + 4] = custom.get(i).name;
        }
        values[values.length - 1] = "";
        labels[labels.length - 1] = "＋ 添加自定义搜索引擎";
        int checked = -1;
        for (int i = 0; i < values.length - 1; i++) if (values[i].equals(core.searchEngine)) checked = i;
        new AlertDialog.Builder(core).setTitle("默认搜索引擎").setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) {
                if (which == values.length - 1) {
                    dialog.dismiss();
                    showCustomSearchEditor(null, returnAction);
                    return;
                }
                setSearchEngine(values[which]);
                dialog.dismiss();
                if (core.isHomeUrl(core.currentPageUrl)) core.startup().showHome();
                core.continueSettingsPanel(returnAction);
            }
        }).setNegativeButton("取消", back).setOnCancelListener(back).show();
    }

    void showCustomSearchList(final Runnable returnAction) {
        final List<SearchEngineStore.Engine> engines = core.searchEngines.customEngines();
        String[] labels = new String[engines.size() + 1];
        for (int i = 0; i < engines.size(); i++) {
            SearchEngineStore.Engine item = engines.get(i);
            labels[i] = item.name + (item.id.equals(core.searchEngine) ? " · 默认" : "") + "\n" + item.template;
        }
        labels[labels.length - 1] = "＋ 添加搜索引擎";
        new AlertDialog.Builder(core).setTitle("自定义搜索引擎").setItems(labels, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) {
                if (which == engines.size()) showCustomSearchEditor(null, returnAction);
                else showCustomSearchActions(engines.get(which), returnAction);
            }
        }).setNegativeButton("返回", new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) { core.continueSettingsPanel(returnAction); }
        }).setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface dialog) { core.continueSettingsPanel(returnAction); }
        }).show();
    }

    void showCustomSearchActions(final SearchEngineStore.Engine engine, final Runnable returnAction) {
        String[] actions = new String[] { "设为默认", "重命名或修改地址", "删除" };
        new AlertDialog.Builder(core).setTitle(engine.name).setItems(actions, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) {
                if (which == 0) {
                    setSearchEngine(engine.id);
                    if (core.isHomeUrl(core.currentPageUrl)) core.startup().showHome();
                    showCustomSearchList(returnAction);
                } else if (which == 1) {
                    showCustomSearchEditor(engine, returnAction);
                } else {
                    confirmDeleteSearchEngine(engine, returnAction);
                }
            }
        }).setNegativeButton("返回", new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) { showCustomSearchList(returnAction); }
        }).setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface dialog) { showCustomSearchList(returnAction); }
        }).show();
    }

    void confirmDeleteSearchEngine(final SearchEngineStore.Engine engine, final Runnable returnAction) {
        new AlertDialog.Builder(core).setTitle("删除搜索引擎？").setMessage(engine.name)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        core.searchEngines.delete(engine.id);
                        if (engine.id.equals(core.searchEngine)) setSearchEngine("google");
                        core.cachedHomeKey = "";
                        if (core.isHomeUrl(core.currentPageUrl)) core.startup().showHome();
                        showCustomSearchList(returnAction);
                    }
                }).setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        showCustomSearchActions(engine, returnAction);
                    }
                }).setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface dialog) {
                        showCustomSearchActions(engine, returnAction);
                    }
                }).show();
    }

    void showCustomSearchEditor(final SearchEngineStore.Engine existing, final Runnable returnAction) {
        final EditText name = new EditText(core);
        name.setHint("名称，例如 DuckDuckGo");
        name.setSingleLine(true);
        name.setText(existing == null ? "" : existing.name);
        final EditText address = new EditText(core);
        address.setHint("https://example.com/search?q=%s");
        address.setText(existing == null ? "" : existing.template);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout fields = new LinearLayout(core);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(core.dp(18), 0, core.dp(18), 0);
        fields.addView(name);
        fields.addView(address);
        final AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle(existing == null ? "添加搜索引擎" : "编辑搜索引擎")
                .setMessage("使用 %s 代表经过编码的搜索词，只允许 HTTPS 地址。")
                .setView(fields).setPositiveButton(existing == null ? "保存并使用" : "保存", null)
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface ignored, int which) { showCustomSearchList(returnAction); }
                }).create();
        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface ignored) { showCustomSearchList(returnAction); }
        });
        Dialogs.onPositiveClick(dialog, new View.OnClickListener() {
            @Override public void onClick(View view) {
                String label = name.getText().toString().trim();
                String template = address.getText().toString().trim();
                if (label.length() == 0) { core.toast("请输入搜索引擎名称"); return; }
                if (!SearchEngineStore.validTemplate(template)) { core.toast("地址必须以 https:// 开头并包含 %s"); return; }
                SearchEngineStore.Engine saved = existing == null
                        ? core.searchEngines.add(label, template)
                        : core.searchEngines.update(existing.id, label, template);
                if (saved == null) { core.toast("无法保存搜索引擎"); return; }
                if (existing == null) setSearchEngine(saved.id);
                core.cachedHomeKey = "";
                if (core.isHomeUrl(core.currentPageUrl)) core.startup().showHome();
                dialog.dismiss();
                showCustomSearchList(returnAction);
            }
        });
        dialog.show();
    }

    String searchEngineLabel() {
        return core.searchEngines == null ? "Google" : core.searchEngines.label(core.searchEngine);
    }

    void setSearchEngine(String engine) {
        if (core.searchEngines == null || !core.searchEngines.contains(engine)) engine = "google";
        core.searchEngine = engine;
        core.prefs.edit().putString("search_engine", core.searchEngine).apply();
        core.cachedHomeKey = "";
    }

    protected boolean validSearchTemplate(String value) {
        return SearchEngineStore.validTemplate(value);
    }
}
