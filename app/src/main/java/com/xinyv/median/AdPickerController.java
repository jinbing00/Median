// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.view.View;
import android.webkit.JsPromptResult;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.EditText;
import org.json.JSONObject;
import java.util.Locale;
import java.util.Set;

/** Owns the ad-element picker flow and custom cosmetic-rule confirmation. */
final class AdPickerController {
    private final BrowserCore core;

    AdPickerController(BrowserCore core) {
        this.core = core;
    }

    boolean isAdBlockActiveForHost(String host) {
        if (!core.adBlockEnabled) return false;
        SiteSettingsStore.SiteSettings site = core.siteSettingsStore == null ? null : core.siteSettingsStore.forHost(host);
        if (site != null && site.compatibilityMode()) return false;
        return matchingSiteException(host) == null;
    }

    String matchingSiteException(String host) {
        Set<String> exceptions = core.siteExceptions;
        if (host == null || host.length() == 0) return null;
        String candidate = host.toLowerCase(Locale.US);
        while (candidate.length() > 0) {
            if (exceptions.contains(candidate)) return candidate;
            int dot = candidate.indexOf('.');
            if (dot < 0) break;
            candidate = candidate.substring(dot + 1);
        }
        return null;
    }

    void startAdPicker() {
        if (core.webView == null || !core.isNetworkPage(core.currentPageUrl) || core.currentHost().length() == 0) {
            core.toast("请先打开要标记广告的网页");
            return;
        }
        if (!validAdPickerHost(core.currentHost())) {
            core.toast("当前地址无法创建仅限本站的广告规则");
            return;
        }
        if (!isAdBlockActiveForHost(core.currentHost())) {
            core.toast("请先开启当前网站的广告拦截");
            return;
        }
        core.chrome().dismissOverlayForNavigation();
        final WebView source = core.webView;
        final BrowserCore.AdPickerSession session = new BrowserCore.AdPickerSession(source.getUrl());
        core.adPickerSessions.put(source, session);
        core.adPickerViews.add(source);
        try {
            source.evaluateJavascript(AdPickerScript.build(core.adPickToken()), new ValueCallback<String>() {
                @Override public void onReceiveValue(String result) {
                    if (core.adPickerSessions.get(source) != session) return;
                    if (!"true".equals(result)) {
                        finishAdPickerSession(source, session);
                        if (!"false".equals(result)) core.toast("当前页面无法进入广告标记模式");
                    }
                }
            });
            source.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        } catch (RuntimeException error) {
            finishAdPickerSession(source, session);
            core.toast("当前页面无法进入广告标记模式");
        }
    }

    boolean isAdPickerSessionCurrent(WebView source, BrowserCore.AdPickerSession session) {
        return !core.activityDestroyed && source != null && source == core.webView && session != null &&
                core.adPickerSessions.get(source) == session &&
                session.documentUrl.equals(core.navigationDocumentUrl(source.getUrl()));
    }

    void finishAdPickerSession(WebView source, BrowserCore.AdPickerSession session) {
        if (source == null || session == null || !core.adPickerSessions.remove(source, session)) return;
        core.adPickerViews.remove(source);
        try { source.evaluateJavascript("if(window.__medianAdPicker)window.__medianAdPicker.cancel();delete window.__medianAdSelection;", null); }
        catch (RuntimeException ignored) {}
    }

    boolean handleAdPickerPrompt(final WebView source, String message, String value,
                                         JsPromptResult result) {
        if (!core.adPickToken().equals(message)) return false;
        final BrowserCore.AdPickerSession session = source == null ? null : core.adPickerSessions.get(source);
        boolean accepted = result != null && isAdPickerSessionCurrent(source, session) &&
                core.adPickerViews.remove(source) && core.isNetworkPage(source.getUrl());
        if (result != null) result.confirm("");
        if (!accepted) { finishAdPickerSession(source, session); return true; }
        try {
            JSONObject picked = new JSONObject(value == null ? "{}" : value);
            if (picked.optBoolean("cancel", false)) { finishAdPickerSession(source, session); return true; }
            final String selector = picked.optString("selector", "").trim();
            final String label = picked.optString("text", "").trim();
            final String host = core.hostOf(source.getUrl());
            if (!validAdPickerHost(host)) { rejectAdPicker(source, session); return true; }
            if (picked.optBoolean("manual", false)) {
                showManualAdPickerDialog(source, host, session);
                return true;
            }
            if (!validSelectorText(selector)) { rejectAdPicker(source, session); return true; }
            validateAdPickerSelector(source, host, selector, label, true, session);
        } catch (Exception error) {
            finishAdPickerSession(source, session);
            core.toast("无法读取广告标记结果");
        }
        return true;
    }

    void showManualAdPickerDialog(final WebView source, final String host, final BrowserCore.AdPickerSession session) {
        if (!isAdPickerSessionCurrent(source, session)) { finishAdPickerSession(source, session); return; }
        final boolean[] advancing = { false };
        final EditText input = new EditText(core);
        input.setSingleLine(true);
        input.setTextSize(15f);
        input.setHint("例如：.ad-banner 或 #sponsor");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setPadding(core.dp(14), core.dp(10), core.dp(14), core.dp(10));
        input.setTextColor(core.nightMode ? BrowserCore.DARK_TEXT : BrowserCore.TEXT);
        input.setHintTextColor(core.nightMode ? BrowserCore.DARK_MUTED : BrowserCore.MUTED);
        input.setBackground(core.roundRect(core.nightMode ? BrowserCore.DARK_SURFACE : BrowserCore.SURFACE, 10));
        final AlertDialog dialog = new AlertDialog.Builder(core,
                core.nightMode ? R.style.MedianAlertDialogDark : R.style.MedianAlertDialogLight)
                .setTitle("手动输入 CSS 选择器")
                .setMessage("适用于选择器无法自动生成的页面。先检查匹配数量，再保存为本站规则。")
                .setView(input)
                .setPositiveButton("检查并继续", null)
                .setNegativeButton("取消", null)
                .create();
        Dialogs.onPositiveClick(dialog, new View.OnClickListener() {
            @Override public void onClick(View ignored) {
                String selector = input.getText().toString().trim();
                if (!validSelectorText(selector)) {
                    input.setError("请输入 1-512 个字符的一行 CSS 选择器");
                    return;
                }
                advancing[0] = true;
                dialog.dismiss();
                validateAdPickerSelector(source, host, selector, "手动选择器", false, session);
            }
        });
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface ignored) {
                if (!advancing[0]) finishAdPickerSession(source, session);
            }
        });
        dialog.show();
    }

    void validateAdPickerSelector(final WebView source, final String host,
                                          final String selector, final String label,
                                          final boolean requirePickedIdentity, final BrowserCore.AdPickerSession session) {
        if (!isAdPickerSessionCurrent(source, session)) { finishAdPickerSession(source, session); return; }
        try {
            source.evaluateJavascript(AdPickerScript.validate(selector, requirePickedIdentity), new ValueCallback<String>() {
                @Override public void onReceiveValue(String rawCount) {
                    if (!isAdPickerSessionCurrent(source, session)) { finishAdPickerSession(source, session); return; }
                    int count = core.script().parseJavascriptInt(rawCount);
                    if (count < 1) {
                        finishAdPickerSession(source, session);
                        core.toast(count < 0 ? "CSS 选择器无效，请重新输入" :
                                (requirePickedIdentity ? "页面元素已经变化，请重新选择" : "没有匹配元素或匹配超过 200 个，请输入更具体的规则"));
                        return;
                    }
                    // A broad manual selector is useful, but cap it so an accidental `div` or
                    // `*` cannot turn one tap into a page-wide blank screen.
                    if (count > 200) {
                        finishAdPickerSession(source, session);
                        core.toast("选择器匹配了 " + count + " 个元素，请输入更具体的规则");
                        return;
                    }
                    confirmAdPickerRule(source, host, selector, label, count, requirePickedIdentity, session);
                }
            });
        } catch (RuntimeException error) {
            finishAdPickerSession(source, session);
            core.toast("当前页面无法检查这个选择器");
        }
    }

    /** Invalid host or selector: end the picker session with the same user-facing message. */
    private void rejectAdPicker(WebView source, BrowserCore.AdPickerSession session) {
        core.toast("无法为这个元素生成稳定规则");
        finishAdPickerSession(source, session);
    }

    private static boolean validSelectorText(String selector) {
        return selector.length() > 0 && selector.length() <= 512 &&
                selector.indexOf('\n') < 0 && selector.indexOf('\r') < 0;
    }

    boolean validAdPickerHost(String host) {
        if (host == null || host.length() == 0 || host.length() > 253 ||
                "median.invalid".equalsIgnoreCase(host)) return false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_' || c == ':')) return false;
        }
        return true;
    }

    void confirmAdPickerRule(final WebView source, final String host, final String selector,
                                     String label, int matchCount, final boolean requirePickedIdentity,
                                     final BrowserCore.AdPickerSession session) {
        String preview = label.length() == 0 ? "已选中的页面元素" : label;
        preview = UiText.ellipsize(preview, 80);
        final boolean[] saving = { false };
        AlertDialog confirmation = new AlertDialog.Builder(core,
                core.nightMode ? R.style.MedianAlertDialogDark : R.style.MedianAlertDialogLight)
                .setTitle("将此元素标记为广告？")
                .setMessage(preview + "\n\n规则：" + host + "##" + selector +
                        "\n\n当前匹配 " + matchCount + " 个元素。规则只作用于当前网站，可随时在过滤器中心编辑。")
                .setPositiveButton("标记并隐藏", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (!isAdPickerSessionCurrent(source, session)) {
                            core.toast("页面已经变化，请重新选择广告元素");
                            finishAdPickerSession(source, session);
                            return;
                        }
                        saving[0] = true;
                        try {
                            source.evaluateJavascript(AdPickerScript.hide(selector, requirePickedIdentity), new ValueCallback<String>() {
                                @Override public void onReceiveValue(String rawCount) {
                                    boolean current = isAdPickerSessionCurrent(source, session);
                                    finishAdPickerSession(source, session);
                                    if (!current) return;
                                    int hidden = core.script().parseJavascriptInt(rawCount);
                                    if (hidden < 1 || hidden > 200) {
                                        core.toast("页面元素已经变化，请重新选择广告元素");
                                        return;
                                    }
                                    if (!core.protection().appendCustomFilterRule(host + "##" + selector)) {
                                        core.toast("当前已隐藏，但规则未保存，请清理过多的自定义规则后重试");
                                        return;
                                    }
                                    core.rebuildAdBlockRulesAsync(false);
                                    core.toast("已隐藏 " + hidden + " 个元素，本站规则已保存");
                                }
                            });
                        } catch (RuntimeException error) {
                            finishAdPickerSession(source, session);
                            core.toast("当前页面无法执行隐藏，请重新选择");
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        confirmation.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface ignored) {
                if (!saving[0]) finishAdPickerSession(source, session);
            }
        });
        confirmation.show();
    }

}
