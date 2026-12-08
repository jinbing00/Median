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
 * 密码库面板：手动保存当前站点账号、手动填充、账号管理与删除确认。
 *
 * <p>自动填充与自动保存按产品设计停用，唯一入口是 BrowserCore 的密码菜单；页面是否仍为
 * 同一篇文档、是否仍是同一个 HTTPS 主机，在每个异步回调里都要重新校验，因此这里保留
 * 了与 BrowserCore 相同的顺序校验，不依赖对话框存活状态。
 *
 * <p>Kept out of BrowserCore only for size: the unlock gate ({@code withVaultUnlock}),
 * the FLAG_SECURE dialog helper and the staged-credential bookkeeping stay in Core,
 * because the activity-result route, the WebView client and the vault lock task all
 * touch them directly.
 */
final class CredentialController {
    private final BrowserCore core;
    /** 密码菜单的上一级返回动作，重开菜单时复用。 */
    private Runnable passwordMenuBackAction;

    CredentialController(BrowserCore core) { this.core = core; }

    /** 「host[:port]」展示形式：443 省略端口，其余追加。 */
    private static String originLabel(String host, int port) {
        return host + (port == 443 ? "" : ":" + port);
    }

    /** 对话框返回/取消后回到密码菜单。 */
    private Runnable menuReturn() {
        return new Runnable() {
            @Override public void run() { showPasswordMenu(); }
        };
    }

    /** 对话框返回/取消后回到已保存账号列表。 */
    private Runnable listReturn() {
        return new Runnable() {
            @Override public void run() { manageCredentials(); }
        };
    }

    /** 读取失败、页面变化或列表为空时清空明文并回到密码菜单。 */
    private void clearAndReturn(List<PasswordVault.Credential> list, String message) {
        PasswordVault.clearCredentials(list);
        core.toast(message);
        showPasswordMenu();
    }

    /** 账号选择面板：返回回到密码菜单，关闭时清空列表持有的明文。 */
    private void showCredentialPicker(String title, String[] names,
                                      DialogInterface.OnClickListener onPick,
                                      final List<PasswordVault.Credential> backing) {
        CredentialDialogReturn back = new CredentialDialogReturn(menuReturn());
        AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle(title)
                .setItems(names, onPick)
                .setNegativeButton("返回", back)
                .setOnCancelListener(back)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface ignored) {
                PasswordVault.clearCredentials(backing);
            }
        });
        core.secureDialog(dialog);
        dialog.show();
    }

    boolean isSecureCredentialUrl(String url) {
        try {
            URL parsed = NetworkSecurity.parseHttpUrl(url);
            return "https".equalsIgnoreCase(parsed.getProtocol()) &&
                    parsed.getUserInfo() == null && !"median.invalid".equalsIgnoreCase(parsed.getHost());
        } catch (Exception ignored) { return false; }
    }

    int secureCredentialPort(String url) {
        try {
            URL parsed = NetworkSecurity.parseHttpsUrl(url);
            return NetworkSecurity.effectivePort(parsed);
        } catch (Exception ignored) { return -1; }
    }

    void showPasswordMenu() {
        showPasswordMenu(passwordMenuBackAction);
    }

    void showPasswordMenu(final Runnable backAction) {
        passwordMenuBackAction = backAction;
        String[] items = new String[] {
                "网页自动填充：已停用（请手动选择账号）",
                "网页自动保存：已停用（请手动保存）",
                "手动保存当前站点账号", "手动填充当前页面", "管理已保存密码", "密码安全说明"
        };
        CredentialDialogReturn back = new CredentialDialogReturn(backAction);
        AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle("密码管理器")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            core.toast("网页自动填充已停用，请使用“手动填充当前页面”");
                            core.postAfterUiTransition(new Runnable() {
                                @Override public void run() { showPasswordMenu(); }
                            });
                            return;
                        }
                        if (which == 1) {
                            core.toast("网页自动保存已停用，请使用“手动保存当前站点账号”");
                            core.postAfterUiTransition(new Runnable() {
                                @Override public void run() { showPasswordMenu(); }
                            });
                            return;
                        }
                        if (which == 5) {
                            showVaultInfo(new Runnable() {
                                @Override public void run() { showPasswordMenu(); }
                            });
                            return;
                        }
                        final int action = which;
                        if ((action == 2 || action == 3) && !requireSecurePage()) {
                            showPasswordMenu();
                            return;
                        }
                        core.withVaultUnlock(new Runnable() {
                            @Override public void run() {
                                if (action == 2) saveCredentialDialog();
                                else if (action == 3) chooseCredentialToFill();
                                else manageCredentials();
                            }
                        }, new Runnable() {
                            @Override public void run() { showPasswordMenu(); }
                        });
                    }
                })
                .setNegativeButton(backAction == null ? "关闭" : "返回", back)
                .setOnCancelListener(back)
                .create();
        core.secureDialog(dialog);
        dialog.show();
    }

    boolean requireSecurePage() {
        Uri uri = core.currentUri();
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null ||
                core.isInternalBrowserUrl(uri.toString())) {
            core.toast("仅允许在 HTTPS 网站保存或填充密码");
            return false;
        }
        return core.currentHost().length() > 0 && secureCredentialPort(core.currentPageUrl) > 0;
    }

    void saveCredentialDialog() {
        if (!requireSecurePage()) return;
        final WebView source = core.webView;
        final String expectedUrl = core.currentPageUrl;
        final String expectedHost = core.currentHost();
        final int expectedPort = secureCredentialPort(expectedUrl);
        final EditText username = new EditText(core);
        username.setHint("用户名或邮箱");
        username.setSingleLine(true);
        final EditText password = new EditText(core);
        password.setHint("密码");
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        LinearLayout content = new LinearLayout(core);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(core.dp(18), 0, core.dp(18), 0);
        TextView host = new TextView(core);
        host.setText("站点：" + originLabel(expectedHost, expectedPort));
        host.setPadding(0, core.dp(8), 0, core.dp(8));
        content.addView(host);
        content.addView(username);
        content.addView(password);

        final CredentialDialogReturn cancel = new CredentialDialogReturn(menuReturn());
        final AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle("保存账号")
                .setView(content)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", cancel)
                .create();
        dialog.setOnCancelListener(cancel);
        core.secureDialog(dialog);
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface ignored) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View ignored) {
                        final String user = username.getText().toString().trim();
                        final String pass = password.getText().toString();
                        if (source != core.webView || !BrowserCore.sameCredentialDocument(expectedUrl, core.currentPageUrl) ||
                                !expectedHost.equalsIgnoreCase(core.currentHost()) ||
                                expectedPort != secureCredentialPort(core.currentPageUrl) ||
                                !requireSecurePage()) {
                            core.toast("页面来源已经变化，已拒绝保存");
                            dialog.dismiss();
                            return;
                        }
                        if (user.length() == 0 || pass.length() == 0) {
                            if (user.length() == 0) username.setError("用户名不能为空");
                            if (pass.length() == 0) password.setError("密码不能为空");
                            return;
                        }
                        if (user.length() > 512 || pass.length() > 8192) {
                            core.toast("账号或密码长度超过安全限制");
                            return;
                        }
                        final Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                        save.setEnabled(false);
                        core.services.passwords().saveCredential(expectedHost, expectedPort, user, pass, new PasswordVault.Callback<Void>() {
                            @Override public void onComplete(Void value, Exception error) {
                                if (core.activityDestroyed) return;
                                if (error == null) {
                                    dialog.dismiss();
                                    core.toast("已加密保存");
                                } else {
                                    save.setEnabled(true);
                                    core.toast("保存失败：" + core.safeMessage(error));
                                }
                            }
                        });
                    }
                });
            }
        });
        dialog.show();
        core.webView.evaluateJavascript(CredentialAutofill.captureFieldsScript(), new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                if (core.activityDestroyed || !dialog.isShowing() || source != core.webView ||
                        !BrowserCore.sameCredentialDocument(expectedUrl, core.currentPageUrl)) return;
                try {
                    Object decoded = new JSONTokener(value).nextValue();
                    JSONArray fields = new JSONArray(decoded instanceof String ? (String) decoded : String.valueOf(decoded));
                    if (username.getText().length() == 0) username.setText(fields.optString(0, ""));
                    if (password.getText().length() == 0) password.setText(fields.optString(1, ""));
                } catch (Exception ignored) {}
            }
        });
    }

    void chooseCredentialToFill() {
        if (!requireSecurePage()) return;
        final String requestedHost = core.currentHost();
        final int requestedPort = secureCredentialPort(core.currentPageUrl);
        final String expectedUrl = core.currentPageUrl;
        final long expectedSequence = core.navigationSequence;
        core.services.passwords().forOrigin(requestedHost, requestedPort, new PasswordVault.Callback<List<PasswordVault.Credential>>() {
            @Override public void onComplete(final List<PasswordVault.Credential> credentials, Exception error) {
                if (core.activityDestroyed) {
                    PasswordVault.clearCredentials(credentials);
                    return;
                }
                if (error != null) {
                    clearAndReturn(credentials, "读取密码库失败：" + core.safeMessage(error));
                    return;
                }
                if (!requestedHost.equalsIgnoreCase(core.currentHost()) || expectedSequence != core.navigationSequence ||
                        requestedPort != secureCredentialPort(core.currentPageUrl) ||
                        !BrowserCore.sameCredentialDocument(expectedUrl, core.currentPageUrl)) {
                    clearAndReturn(credentials, "页面已经变化，请重新选择账号");
                    return;
                }
                if (credentials == null || credentials.size() == 0) {
                    clearAndReturn(credentials, "当前站点没有已保存账号");
                    return;
                }
                String[] names = new String[credentials.size()];
                for (int i = 0; i < credentials.size(); i++) names[i] = credentials.get(i).username;
                // The picker clears the backing list on dismiss. Pass an independent copy so the
                // async WebView callback can still validate the credential after the list is wiped.
                showCredentialPicker("选择账号", names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        fillCredentialOnPage(core.webView, expectedUrl, credentials.get(which).copy(), false, expectedSequence);
                    }
                }, credentials);
            }
        });
    }

    void fillCredential(PasswordVault.Credential credential) {
        if (!requireSecurePage()) return;
        fillCredentialOnPage(core.webView, core.currentPageUrl, credential, false, core.navigationSequence);
    }

    void fillCredentialOnPage(final WebView target, final String expectedUrl,
                                      PasswordVault.Credential credential, final boolean automatic) {
        fillCredentialOnPage(target, expectedUrl, credential, automatic, core.navigationSequence);
    }

    void fillCredentialOnPage(final WebView target, final String expectedUrl,
                                      PasswordVault.Credential credential, final boolean automatic,
                                      final long expectedSequence) {
        if (target == null || target != core.webView || credential == null ||
                expectedSequence != core.navigationSequence ||
                !isSecureCredentialUrl(target.getUrl()) ||
                !credential.host.equalsIgnoreCase(core.currentHost()) ||
                credential.port != secureCredentialPort(core.currentPageUrl) ||
                credential.port != secureCredentialPort(target.getUrl()) ||
                !credential.host.equalsIgnoreCase(core.hostOf(target.getUrl())) ||
                !BrowserCore.sameCredentialDocument(expectedUrl, target.getUrl())) {
            if (!automatic) core.toast("站点或页面已经变化，已拒绝填充");
            return;
        }
        try {
            target.evaluateJavascript(CredentialAutofill.fillScript(
                            credential.username, credential.password, !automatic),
                    new ValueCallback<String>() {
                @Override public void onReceiveValue(String value) {
                    if (target != core.webView || expectedSequence != core.navigationSequence ||
                            !isSecureCredentialUrl(core.currentPageUrl) ||
                            !credential.host.equalsIgnoreCase(core.currentHost()) ||
                            credential.port != secureCredentialPort(core.currentPageUrl) ||
                            credential.port != secureCredentialPort(target.getUrl()) ||
                            !credential.host.equalsIgnoreCase(core.hostOf(target.getUrl())) ||
                            !isSecureCredentialUrl(target.getUrl()) ||
                            !BrowserCore.sameCredentialDocument(expectedUrl, core.currentPageUrl) ||
                            !BrowserCore.sameCredentialDocument(expectedUrl, target.getUrl())) return;
                    boolean filled = false;
                    try {
                        Object decoded = new JSONTokener(value == null ? "{}" : value).nextValue();
                        JSONObject state = new JSONObject(decoded instanceof String ? (String) decoded : String.valueOf(decoded));
                        filled = state.optBoolean("filled", false);
                    } catch (Exception ignored) {}
                    if (filled) core.toast(automatic ? "已自动填充，请确认后登录" : "已填充，请确认后登录");
                    else if (!automatic) core.toast("当前页面没有可安全填充的登录密码框");
                }
            });
        } catch (RuntimeException ignored) {
            if (!automatic) core.toast("当前页面暂时无法填充");
        }
    }

    void manageCredentials() {
        core.services.passwords().getAll(new PasswordVault.Callback<List<PasswordVault.Credential>>() {
            @Override public void onComplete(final List<PasswordVault.Credential> all, Exception error) {
                if (core.activityDestroyed) {
                    PasswordVault.clearCredentials(all);
                    return;
                }
                if (error != null) {
                    clearAndReturn(all, "读取密码库失败：" + core.safeMessage(error));
                    return;
                }
                if (all == null || all.size() == 0) {
                    clearAndReturn(all, "密码库为空");
                    return;
                }
                String[] names = new String[all.size()];
                for (int i = 0; i < all.size(); i++) names[i] = all.get(i).host + "\n" + all.get(i).username;
                showCredentialPicker("已保存账号", names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        showCredentialActions(all.get(which).copy());
                    }
                }, all);
            }
        });
    }

    void showCredentialActions(final PasswordVault.Credential credential) {
        if (credential == null) {
            manageCredentials();
            return;
        }
        final boolean canFill = isSecureCredentialUrl(core.currentPageUrl) &&
                credential.port == secureCredentialPort(core.currentPageUrl) &&
                credential.host.equalsIgnoreCase(core.currentHost());
        String[] actions = new String[] {
                canFill ? "填充当前页面" : "打开此网站",
                "复制用户名",
                "删除账号"
        };
        CredentialDialogReturn back = new CredentialDialogReturn(listReturn());
        AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle("账号操作")
                .setMessage(originLabel(credential.host, credential.port) + "\n" + credential.username)
                .setItems(actions, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface ignored, int which) {
                        if (which == 0) {
                            if (canFill) fillCredential(credential);
                            else core.loadInput("https://" + originLabel(credential.host, credential.port));
                        } else if (which == 1) {
                            ClipboardManager clipboard = (ClipboardManager) core.getSystemService(BrowserCore.CLIPBOARD_SERVICE);
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(ClipData.newPlainText("Median 用户名", credential.username));
                                core.toast("用户名已复制");
                            }
                            core.postAfterUiTransition(listReturn());
                        } else {
                            confirmDeleteCredential(credential.copy());
                        }
                    }
                })
                .setNegativeButton("返回", back)
                .setOnCancelListener(back)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface ignored) { credential.clear(); }
        });
        core.secureDialog(dialog);
        dialog.show();
    }

    void confirmDeleteCredential(final PasswordVault.Credential credential) {
        CredentialDialogReturn back = new CredentialDialogReturn(listReturn());
        AlertDialog dialog = new AlertDialog.Builder(core)
                .setTitle("删除账号？")
                .setMessage(originLabel(credential.host, credential.port) + "\n" + credential.username)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        core.services.passwords().delete(credential.id, new PasswordVault.Callback<Void>() {
                            @Override public void onComplete(Void value, Exception error) {
                                if (core.activityDestroyed) return;
                                if (error == null) core.toast("已删除");
                                else core.toast("删除失败：" + core.safeMessage(error));
                                manageCredentials();
                            }
                        });
                    }
                })
                .setNegativeButton("取消", back)
                .setOnCancelListener(back)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface ignored) {
                if (credential != null) credential.clear();
            }
        });
        core.secureDialog(dialog);
        dialog.show();
    }

    void showVaultInfo(final Runnable returnAction) {
        CredentialDialogReturn back = new CredentialDialogReturn(returnAction);
        new AlertDialog.Builder(core)
                .setTitle("密码安全说明")
                .setMessage("密码使用 AES-GCM 加密，密钥由 Android Keystore 保护，解锁需系统身份验证；应用禁止系统备份。\n\n填充必须由浏览器密码菜单手动发起，仅匹配 HTTPS 主机，不填新密码、确认密码或验证码，也不会自动提交。\n\n密码库尚未经独立安全审计，请勿保存金融账户或主要邮箱密码。")
                .setPositiveButton("知道了", back)
                .setOnCancelListener(back)
                .show();
    }
    /** 对话框关闭后回到密码菜单，与 SettingsDialogReturn 同构。 */
    private final class CredentialDialogReturn implements DialogInterface.OnClickListener, DialogInterface.OnCancelListener {
        private final Runnable action;
        CredentialDialogReturn(Runnable action) { this.action = action; }
        @Override public void onClick(DialogInterface dialog, int which) { core.continueSettingsPanel(action); }
        @Override public void onCancel(DialogInterface dialog) { core.continueSettingsPanel(action); }
    }
}
