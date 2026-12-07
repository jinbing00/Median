// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Native search card drawn over the trusted built-in home page's HTML search box.
 *
 * <p>The home page keeps its full HTML appearance, but typing happens in a native
 * EditText. That keeps the IME attached to a native view: dismissing and measuring
 * the keyboard is deterministic, and submission never waits on a JS prompt bridge.</p>
 *
 * <p>All access to browser state goes through {@link Host} so this class owns only
 * the overlay's own state. The host keeps the eligibility and submit decisions,
 * which are shared with the address bar and must not be duplicated here.</p>
 */
final class HomeSearchOverlayController {
    interface Host {
        Context context();
        WebView webView();
        ViewGroup webContainer();
        EditText addressBar();
        boolean isNightMode();
        boolean hasWallpaper();
        boolean isDestroyed();
        boolean isEligible();
        int dp(int value);
        void hideKeyboard();
        void submitSearch(String value);
    }

    private static final String MEASURE_JS =
            "(function(){var b=document.querySelector('.search'),q=document.getElementById('q')," +
            "g=document.querySelector('.go'),m=document.querySelector('.mag');if(!b||!q||!g||!m)return '';" +
            "function r(e){var v=e.getBoundingClientRect();return [v.left,v.top,v.width,v.height];}" +
            "return JSON.stringify({b:r(b),i:r(q),g:r(g),m:r(m)});})()";

    private static final String CSS_ID = "median-native-search-style";

    private final Host host;
    private FrameLayout overlay;
    private EditText field;
    private BrowserIconView icon;
    private BrowserIconView go;
    private String lastRect = "";
    private boolean ready;
    private boolean visible;
    private boolean inputFocused;

    HomeSearchOverlayController(Host host) { this.host = host; }

    boolean isVisible() { return visible; }

    void build() {
        if (overlay != null || host.webContainer() == null) return;
        Context context = host.context();
        overlay = new FrameLayout(context);
        overlay.setVisibility(View.GONE);
        overlay.setElevation(host.dp(2));

        field = new EditText(context);
        field.setBackground(null);
        field.setSingleLine(true);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setImeOptions(EditorInfo.IME_ACTION_GO);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        field.setTextColor(0xFF202124);
        field.setHintTextColor(0xFF5F6368);
        field.setHint("搜索或输入网址");
        field.setPadding(0, 0, 0, 0);
        field.setContentDescription("搜索或输入网址");
        field.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH ||
                        (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    submitField();
                    return true;
                }
                return false;
            }
        });
        field.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                inputFocused = hasFocus;
                // Tapping outside the native field must dismiss the IME. Without this,
                // WebView can reattach its own (English, taller) keyboard after the
                // native field loses focus.
                if (!hasFocus && visible) host.hideKeyboard();
            }
        });
        overlay.addView(field, new FrameLayout.LayoutParams(0, 0));

        icon = new BrowserIconView(context, BrowserIconView.SEARCH);
        icon.setTintColor(0xFF5F6368);
        icon.setMinimumWidth(0);
        icon.setMinimumHeight(0);
        icon.setClickable(false);
        icon.setFocusable(false);
        overlay.addView(icon, new FrameLayout.LayoutParams(0, 0));

        go = new BrowserIconView(context, BrowserIconView.GO);
        go.setTintColor(0xFF5F6368);
        go.setMinimumWidth(0);
        go.setMinimumHeight(0);
        go.setContentDescription("搜索");
        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { submitField(); }
        });
        overlay.addView(go, new FrameLayout.LayoutParams(0, 0));

        applyCardStyle();
        host.webContainer().addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ready = true;
    }

    /** Match the built-in page's rounded search card so the native field is fully opaque. */
    private void applyCardStyle() {
        if (overlay == null) return;
        GradientDrawable card = new GradientDrawable();
        card.setShape(GradientDrawable.RECTANGLE);
        card.setColor(host.isNightMode() ? Color.parseColor("#202327") : Color.WHITE);
        card.setCornerRadius(host.dp(28));
        card.setStroke(1, host.isNightMode() ? Color.parseColor("#34383D") : Color.parseColor("#DFE1E5"));
        overlay.setBackground(card);
        int muted = host.isNightMode() ? 0xFFAEB4BA : 0xFF5F6368;
        if (icon != null) icon.setTintColor(muted);
        if (go != null) go.setTintColor(muted);
    }

    /** Show the native field only over the trusted built-in home page's search box. */
    void sync() {
        applyCardStyle();
        WebView webView = host.webView();
        if (!ready || webView == null || host.isDestroyed()) {
            hide();
            return;
        }
        if (!host.isEligible()) {
            hide();
            return;
        }
        webView.evaluateJavascript(MEASURE_JS, new ValueCallback<String>() {
            @Override public void onReceiveValue(String value) {
                WebView view = host.webView();
                if (host.isDestroyed() || view == null || value == null || value.length() < 3 ||
                        "null".equals(value)) return;
                String raw = value;
                if (raw.charAt(0) == '"') raw = raw.substring(1, raw.length() - 1).replace("\\\"", "\"");
                if (raw.length() == 0 || "null".equals(raw)) return;
                try {
                    JSONObject o = new JSONObject(raw);
                    JSONArray b = o.getJSONArray("b");
                    JSONArray i = o.getJSONArray("i");
                    JSONArray g = o.getJSONArray("g");
                    JSONArray m = o.getJSONArray("m");
                    float density = host.context().getResources().getDisplayMetrics().density;
                    int bx = (int) Math.round(b.getDouble(0) * density);
                    int by = (int) Math.round(b.getDouble(1) * density);
                    int bw = (int) Math.round(b.getDouble(2) * density);
                    int bh = (int) Math.round(b.getDouble(3) * density);
                    int ix = (int) Math.round(i.getDouble(0) * density);
                    int iy = (int) Math.round(i.getDouble(1) * density);
                    int iw = (int) Math.round(i.getDouble(2) * density);
                    int ih = (int) Math.round(i.getDouble(3) * density);
                    int gx = (int) Math.round(g.getDouble(0) * density);
                    int gy = (int) Math.round(g.getDouble(1) * density);
                    int gw = (int) Math.round(g.getDouble(2) * density);
                    int gh = (int) Math.round(g.getDouble(3) * density);
                    int mx = (int) Math.round(m.getDouble(0) * density);
                    int my = (int) Math.round(m.getDouble(1) * density);
                    int mw = (int) Math.round(m.getDouble(2) * density);
                    int mh = (int) Math.round(m.getDouble(3) * density);
                    if (bw <= 0 || bh <= 0 || iw <= 0) return;
                    String rect = bx + ":" + by + ":" + bw + ":" + bh + ":" +
                            ix + ":" + iy + ":" + iw + ":" + ih + ":" + gx + ":" + gy + ":" + gw + ":" + gh +
                            ":" + mx + ":" + my + ":" + mw + ":" + mh;
                    if (!rect.equals(lastRect)) {
                        lastRect = rect;
                        FrameLayout.LayoutParams box = (FrameLayout.LayoutParams) overlay.getLayoutParams();
                        box.leftMargin = bx;
                        box.topMargin = by;
                        box.width = bw;
                        box.height = bh;
                        box.gravity = Gravity.TOP | Gravity.START;
                        overlay.setLayoutParams(box);

                        FrameLayout.LayoutParams f = (FrameLayout.LayoutParams) field.getLayoutParams();
                        f.leftMargin = ix - bx;
                        f.topMargin = iy - by;
                        f.width = iw;
                        f.height = ih;
                        f.gravity = Gravity.TOP | Gravity.START;
                        field.setLayoutParams(f);
                        field.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 17f);
                        boolean wallpaper = host.hasWallpaper();
                        int textColor = wallpaper ? Color.parseColor("#202124")
                                : (host.isNightMode() ? 0xFFEDF0F2 : 0xFF202124);
                        int mutedColor = wallpaper ? Color.parseColor("#5F6368")
                                : (host.isNightMode() ? 0xFFAEB4BA : 0xFF5F6368);
                        field.setTextColor(textColor);
                        field.setHintTextColor(mutedColor);

                        if (icon != null) {
                            int iwIcon = Math.round(mw * 1.5f);
                            int ihIcon = Math.round(mh * 1.5f);
                            FrameLayout.LayoutParams mag = (FrameLayout.LayoutParams) icon.getLayoutParams();
                            mag.leftMargin = mx - bx - (iwIcon - mw) / 2;
                            mag.topMargin = my - by - (ihIcon - mh) / 2;
                            mag.width = iwIcon;
                            mag.height = ihIcon;
                            mag.gravity = Gravity.TOP | Gravity.START;
                            icon.setLayoutParams(mag);
                        }
                        if (go != null) {
                            int gwIcon = Math.round(gw * 0.62f);
                            int ghIcon = Math.round(gh * 0.62f);
                            FrameLayout.LayoutParams goParams = (FrameLayout.LayoutParams) go.getLayoutParams();
                            goParams.leftMargin = gx - bx + (gw - gwIcon) / 2;
                            goParams.topMargin = gy - by + (gh - ghIcon) / 2;
                            goParams.width = gwIcon;
                            goParams.height = ghIcon;
                            goParams.gravity = Gravity.TOP | Gravity.START;
                            go.setLayoutParams(goParams);
                        }
                    }
                    setVisible(true);
                    overlay.bringToFront();
                    setTextHidden(true);
                } catch (Exception ignored) {}
            }
        });
    }

    /** Hide the HTML input's glyphs so the native field is the only visible text. */
    private void setTextHidden(boolean hidden) {
        WebView webView = host.webView();
        if (webView == null) return;
        String script = hidden
                ? "(function(){var id='" + CSS_ID + "',q=document.getElementById('q');" +
                "if(q){q.disabled=true;try{q.blur()}catch(e){}}" +
                "if(document.getElementById(id))return;" +
                "var s=document.createElement('style');s.id=id;s.textContent='.search{visibility:hidden}.search:focus-within{transform:none}';document.head.appendChild(s);})()"
                : "(function(){var s=document.getElementById('" + CSS_ID + "');if(s&&s.parentNode)s.parentNode.removeChild(s);" +
                "var q=document.getElementById('q');if(q)q.disabled=false;})()";
        try { webView.evaluateJavascript(script, null); } catch (RuntimeException ignored) {}
    }

    /** A touch on the page dismisses whichever native input currently owns the IME. */
    void dismissKeyboardOnOutsideTouch() {
        if (visible && inputFocused && field != null) {
            field.clearFocus();
            host.hideKeyboard();
            return;
        }
        // The home page WebView is unfocusable in native-search mode, so tapping the
        // page cannot clear the address bar's focus by itself. Do it explicitly.
        EditText addressBar = host.addressBar();
        if (addressBar != null && addressBar.isFocused()) {
            addressBar.clearFocus();
            host.hideKeyboard();
        }
    }

    void hide() {
        if (!ready) return;
        if (visible) setTextHidden(false);
        setVisible(false);
    }

    private void setVisible(boolean next) {
        if (overlay == null) return;
        if (visible == next && overlay.getVisibility() == (next ? View.VISIBLE : View.GONE)) return;
        visible = next;
        overlay.setVisibility(next ? View.VISIBLE : View.GONE);
        // While the native field owns the home page, keep the WebView out of the IME
        // focus chain. Otherwise tapping outside the field lets the WebView attach an
        // empty input connection (inputType=0), which flips Gboard from Chinese pinyin
        // to its English PasswordIme and grows the keyboard by ~90px.
        WebView webView = host.webView();
        if (webView != null) {
            webView.setFocusable(!next);
            webView.setFocusableInTouchMode(!next);
            if (next) webView.clearFocus();
        }
        if (!next) {
            lastRect = "";
            inputFocused = false;
            if (field != null) {
                field.clearFocus();
                field.setText("");
            }
        }
    }

    private void submitField() {
        if (field == null) return;
        final String value = field.getText().toString();
        field.setText("");
        host.submitSearch(value);
    }
}
