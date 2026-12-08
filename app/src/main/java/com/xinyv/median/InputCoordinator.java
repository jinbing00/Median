// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.content.Context;
import android.os.Handler;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebView;
import android.widget.EditText;

/**
 * Owns the address-bar submit gate. A submitted navigation must not run while the
 * IME is still resizing the viewport, otherwise WebView paints its first frame at
 * the wrong height and shows a blank page. The gate is event-driven: it releases
 * the pending load only after the IME reports itself gone. All mutable viewport
 * state stays in the host because applyPageInsets()/updatePageMargins() read the
 * same fields; the host exposes narrow accessors for them.
 */
final class InputCoordinator {
    interface Host {
        Context context();
        WebView webView();
        EditText addressBar();
        Handler uiHandler();
        View currentFocus();
        boolean keyboardVisible();
        boolean navigationMarginFrozen();
        void setNavigationMarginFrozen(boolean frozen);
        Runnable pendingSubmittedLoad();
        void setPendingSubmittedLoad(Runnable load);
        void setAppliedKeyboardInset(int inset);
        void hideHomeSearchOverlay();
        void loadInput(String input);
        void updateAddressBar();
        void updatePageMargins();
    }

    private final Host host;

    InputCoordinator(Host host) { this.host = host; }

    /** Shared submit path for the address bar: IME action and the on-screen arrow button. */
    void submitAddressBar() {
        EditText addressBar = host.addressBar();
        if (addressBar == null) return;
        final String input = addressBar.getText().toString();
        hideKeyboard();
        addressBar.clearFocus();
        prepareSubmittedNavigation(new Runnable() {
            @Override public void run() {
                host.loadInput(input);
                host.updateAddressBar();
            }
        });
    }

    /**
     * Settle the viewport to its final (no-keyboard) size, then freeze it until the
     * submitted document paints. A late IME inset callback must not resize WebView
     * between loadUrl and the first frame, which otherwise leaves a blank page.
     * Shared by the native address bar and the home page's in-Web search field.
     */
    void prepareSubmittedNavigation(Runnable load) {
        host.hideHomeSearchOverlay();
        // Dismiss the IME no matter which field raised it. The address bar is a native
        // EditText, but the home page search field is an input inside WebView; its IME
        // can stay up while loadUrl paints the first frame, which blanks the page on the
        // first attempt and only works on a second search once the IME is already gone.
        dismissNavigationKeyboard();
        host.setNavigationMarginFrozen(true);
        if (host.keyboardVisible()) {
            // Event-gated submit: hold the navigation until the IME actually reports
            // itself gone. applyPageInsets() will call runPendingSubmittedNavigation()
            // on that transition, once the viewport has settled to its final size.
            host.setPendingSubmittedLoad(load);
            // Safety net for devices that never deliver the IME-hidden inset callback.
            host.uiHandler().postDelayed(new Runnable() {
                @Override public void run() { runPendingSubmittedNavigation(); }
            }, 400L);
        } else {
            host.setAppliedKeyboardInset(0);
            host.updatePageMargins();
            host.uiHandler().post(load);
        }
        // Never stay frozen if a provider never reports a commit.
        host.uiHandler().postDelayed(new Runnable() {
            @Override public void run() { unfreezeNavigationMargins(); }
        }, 1200L);
    }

    /** Issues a held submit after the keyboard viewport has actually settled. */
    void runPendingSubmittedNavigation() {
        Runnable load = host.pendingSubmittedLoad();
        if (load == null) return;
        host.setPendingSubmittedLoad(null);
        // updatePageMargins() is guarded while frozen; briefly lift the guard so the
        // viewport is committed to its final no-keyboard size, then re-freeze so no
        // late callback can resize WebView between loadUrl and the first painted frame.
        host.setNavigationMarginFrozen(false);
        host.setAppliedKeyboardInset(0);
        host.updatePageMargins();
        host.setNavigationMarginFrozen(true);
        host.uiHandler().post(load);
    }

    void dismissNavigationKeyboard() {
        InputMethodManager manager = (InputMethodManager) host.context()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager == null) return;
        View focus = host.currentFocus();
        android.os.IBinder token = focus != null ? focus.getWindowToken() : null;
        WebView webView = host.webView();
        if (token == null && webView != null) token = webView.getWindowToken();
        if (token != null) manager.hideSoftInputFromWindow(token, 0);
        if (webView != null) webView.clearFocus();
    }

    void unfreezeNavigationMargins() {
        if (!host.navigationMarginFrozen()) return;
        host.setNavigationMarginFrozen(false);
        host.updatePageMargins();
    }

    void hideKeyboard() {
        EditText addressBar = host.addressBar();
        if (addressBar == null) return;
        InputMethodManager manager = (InputMethodManager) host.context()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) manager.hideSoftInputFromWindow(addressBar.getWindowToken(), 0);
    }
}
