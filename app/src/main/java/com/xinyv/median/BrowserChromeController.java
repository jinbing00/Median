// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.graphics.Color;
import android.content.res.ColorStateList;
import android.os.Build;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.Window;
import android.widget.ProgressBar;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.view.Gravity;
import android.view.ViewPropertyAnimator;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.webkit.WebView;

/** Owns system-bar insets, immersive chrome, WebView binding helpers and bottom sheets. */
final class BrowserChromeController {
    private final BrowserCore core;

    BrowserChromeController(BrowserCore core) {
        this.core = core;
    }

    void installSystemBarInsets(final View target) {
        if (target == null) return;
        target.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public android.view.WindowInsets onApplyWindowInsets(View view, android.view.WindowInsets insets) {
                int imeBottom;
                boolean imeVisible;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets bars = insets.getInsetsIgnoringVisibility(
                            android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                    core.systemInsetLeft = bars.left;
                    core.systemInsetTop = bars.top;
                    core.systemInsetRight = bars.right;
                    core.systemInsetBottom = bars.bottom;
                    imeBottom = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
                    imeVisible = insets.isVisible(android.view.WindowInsets.Type.ime());
                } else {
                    core.systemInsetLeft = insets.getStableInsetLeft();
                    core.systemInsetTop = insets.getStableInsetTop();
                    core.systemInsetRight = insets.getStableInsetRight();
                    core.systemInsetBottom = insets.getStableInsetBottom();
                    if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                        android.view.DisplayCutout cutout = insets.getDisplayCutout();
                        core.systemInsetLeft = Math.max(core.systemInsetLeft, cutout.getSafeInsetLeft());
                        core.systemInsetTop = Math.max(core.systemInsetTop, cutout.getSafeInsetTop());
                        core.systemInsetRight = Math.max(core.systemInsetRight, cutout.getSafeInsetRight());
                        core.systemInsetBottom = Math.max(core.systemInsetBottom, cutout.getSafeInsetBottom());
                    }
                    // On these releases adjustResize already removes the keyboard area from
                    // the window. Do not subtract its height a second time as root padding.
                    imeVisible = insets.getSystemWindowInsetBottom() > core.systemInsetBottom + core.dp(100);
                    imeBottom = 0;
                }
                core.systemKeyboardBottom = imeBottom;
                // The stable IME height keeps the page viewport from being resized on
                // every frame of the keyboard animation.
                core.systemKeyboardMaxBottom = Build.VERSION.SDK_INT >= 30 ?
                        insets.getInsetsIgnoringVisibility(
                                android.view.WindowInsets.Type.ime()).bottom : 0;
                core.systemKeyboardVisible = imeVisible;
                applyPageInsets();
                return Build.VERSION.SDK_INT >= 30 ? insets : insets.consumeSystemWindowInsets();
            }
        });
        if (Build.VERSION.SDK_INT < 30) {
            target.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                private final android.graphics.Rect visibleFrame = new android.graphics.Rect();
                private final int[] location = new int[2];
                @Override public void onGlobalLayout() {
                    if (core.activityDestroyed) return;
                    target.getWindowVisibleDisplayFrame(visibleFrame);
                    target.getLocationOnScreen(location);
                    int overlap = Math.max(0, location[1] + target.getHeight() - visibleFrame.bottom);
                    // FULLSCREEN makes adjustResize ineffective on Android 8-10. Subtract
                    // only the keyboard portion still covering this window, not one already
                    // removed by the system. Status/nav changes never cross this threshold.
                    int next = overlap > core.dp(100) ? overlap : 0;
                    if (next == core.legacyKeyboardOverlap) return;
                    core.legacyKeyboardOverlap = next;
                    applyPageInsets();
                }
            });
        }
        target.requestApplyInsets();
    }

    void applyPageInsets() {
        if (core.rootFrame == null) return;
        boolean fullSurface = core.immersivePageLayout || core.customView != null || core.isInPictureInPictureMode();
        boolean wasKeyboardVisible = core.keyboardVisible;
        core.keyboardVisible = core.systemKeyboardVisible || core.legacyKeyboardOverlap > 0;
        int imeBottom = Math.max(core.systemKeyboardBottom, core.legacyKeyboardOverlap);
        if (!core.keyboardVisible) core.appliedKeyboardInset = 0;
        // Use the keyboard's actual visible height, not its theoretical maximum.
        // getInsetsIgnoringVisibility() can include an expanded toolbar/suggestion
        // strip that is not on screen, which leaves a dead white band between the
        // page and the IME and clips the bottom of the home page.
        else if (!wasKeyboardVisible) core.appliedKeyboardInset = imeBottom;
        else if (imeBottom > core.appliedKeyboardInset + core.dp(8)) core.appliedKeyboardInset = imeBottom;
        // Native chrome deliberately stays put while the IME is up: only the web
        // content area is lifted. Keeping root padding free of the IME height is
        // what stops the address bar and bottom toolbar from jumping.
        int top = fullSurface ? 0 : core.systemInsetTop;
        int bottom = fullSurface ? 0 : core.systemInsetBottom;
        if (core.rootFrame.getPaddingLeft() != core.systemInsetLeft || core.rootFrame.getPaddingTop() != top ||
                core.rootFrame.getPaddingRight() != core.systemInsetRight || core.rootFrame.getPaddingBottom() != bottom) {
            core.rootFrame.setPadding(core.systemInsetLeft, top, core.systemInsetRight, bottom);
        }
        updateChromeInsets();
        // Event-gated submit: the IME has just reported itself gone, so the viewport
        // above has settled to its final no-keyboard size. It is now safe to issue the
        // pending navigation — no late inset callback can resize WebView mid-first-frame.
        if (wasKeyboardVisible && !core.keyboardVisible && core.pendingSubmittedLoad != null) {
            core.inputCoordinator().runPendingSubmittedNavigation();
        }
    }

    void updateChromeInsets() {
        if (core.topBar == null || core.bottomBar == null) return;
        int top = (core.immersivePageLayout ? core.systemInsetTop : 0) + core.dp(32);
        int bottom = core.immersivePageLayout ? core.systemInsetBottom : 0;
        FrameLayout.LayoutParams topParams = (FrameLayout.LayoutParams) core.topBar.getLayoutParams();
        FrameLayout.LayoutParams bottomParams = (FrameLayout.LayoutParams) core.bottomBar.getLayoutParams();
        FrameLayout.LayoutParams progressParams = (FrameLayout.LayoutParams) core.progressBar.getLayoutParams();
        if (topParams.topMargin != top) {
            topParams.topMargin = top;
            core.topBar.setLayoutParams(topParams);
        }
        if (bottomParams.bottomMargin != bottom) {
            bottomParams.bottomMargin = bottom;
            core.bottomBar.setLayoutParams(bottomParams);
        }
        if (progressParams.topMargin != top + core.dp(62)) {
            progressParams.topMargin = top + core.dp(62);
            core.progressBar.setLayoutParams(progressParams);
        }
        updateSystemBarBackgrounds();
        updatePageMargins();
        if (core.homeSearchController != null && core.homeSearchController.isVisible()) core.homeSearch().sync();
    }

    void updateSystemBarBackgrounds() {
        if (core.statusBarBackground == null || core.navigationBarBackground == null) return;
        FrameLayout.LayoutParams status = (FrameLayout.LayoutParams) core.statusBarBackground.getLayoutParams();
        FrameLayout.LayoutParams navigation = (FrameLayout.LayoutParams) core.navigationBarBackground.getLayoutParams();
        if (status.height != core.systemInsetTop) {
            status.height = core.systemInsetTop;
            core.statusBarBackground.setLayoutParams(status);
        }
        int bottom = core.systemInsetBottom;
        if (navigation.height != bottom) {
            navigation.height = bottom;
            core.navigationBarBackground.setLayoutParams(navigation);
        }
        int visible = core.immersivePageLayout && !core.chromeHiddenByScroll && !core.isInPictureInPictureMode() ?
                View.VISIBLE : View.INVISIBLE;
        core.statusBarBackground.setVisibility(visible);
        core.navigationBarBackground.setVisibility(visible);
    }

    protected void updatePageMargins() {
        if (core.webContainer == null) return;
        // While a submitted navigation is loading, keep the viewport size fixed. A late
        // keyboard inset callback would otherwise resize the WebView right after loadUrl
        // and leave Chromium rendering a blank first frame until a manual reload.
        if (core.navigationMarginFrozen) return;
        // Changing the viewport while WebView is tracking a finger changes its scroll
        // geometry mid-gesture. Commit the new space after UP/CANCEL instead. A margin
        // previously enlarged for the keyboard must still be restored immediately.
        if (core.immersiveGestureActive && core.immersivePageLayout && !core.keyboardVisible &&
                core.customView == null && !core.isInPictureInPictureMode() && !core.pageMarginKeyboardActive) return;
        core.pageMarginKeyboardActive = core.appliedKeyboardInset > 0;
        boolean fullscreen = core.isInPictureInPictureMode() || (core.immersivePageLayout && core.chromeHiddenByScroll);
        int top = fullscreen ? 0 : core.dp(94) + (core.immersivePageLayout ? core.systemInsetTop : 0);
        // Lift only the page viewport above the IME; the native top/bottom chrome
        // keeps its fixed position and never follows the keyboard.
        // The bottom toolbar is covered by the IME, so its slot must not be
        // reserved again while typing; otherwise the page stops short of the
        // keyboard and its last row is cut in half.
        int chromeBottom = fullscreen || core.keyboardVisible ? 0 : core.dp(62) +
                (core.immersivePageLayout ? core.systemInsetBottom : 0);
        int bottom = chromeBottom + core.appliedKeyboardInset;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) core.webContainer.getLayoutParams();
        if (params.topMargin == top && params.bottomMargin == bottom) return;
        // Native space is required here: an overlay makes a page's first and last
        // controls unreachable at its scroll limits. Resize once per chrome state,
        // never on scroll callbacks or on every toolbar animation frame.
        params.topMargin = top;
        params.bottomMargin = bottom;
        core.webContainer.setLayoutParams(params);
    }

    void updateImmersivePageLayout() {
        if (core.webContainer == null || core.rootFrame == null) return;
        boolean next = core.immersiveScrollChrome && core.isNetworkPage(core.currentPageUrl);
        if (next == core.immersivePageLayout) return;
        core.immersivePageLayout = next;
        core.immersiveGestureActive = false;
        updatePageMargins();
        updateChromeInsets();
        applyPageInsets();
        if (!next) showBrowserChrome(false);
        else setImmersiveSystemBars(core.chromeHiddenByScroll);
        core.rootFrame.requestApplyInsets();
    }

    protected void setImmersiveSystemBars(boolean hidden) {
        hidden = hidden || core.customView != null || core.isInPictureInPictureMode();
        Window window = core.getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            android.view.WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int bars = android.view.WindowInsets.Type.statusBars() |
                        android.view.WindowInsets.Type.navigationBars();
                controller.setSystemBarsBehavior(
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if (hidden) controller.hide(bars); else controller.show(bars);
            }
            return;
        }

        View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility();
        int immersiveFlags = View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        flags &= ~immersiveFlags;
        // Root padding owns safe areas on every page. Keep these flags in ordinary mode
        // too, otherwise the system and root would both subtract the bar insets.
        flags |= View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        if (hidden) flags |= immersiveFlags;
        else {
            if (core.nightMode) {
                flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        decor.setSystemUiVisibility(flags);
    }

    protected BrowserIconView iconButton(int icon, String description) {
        BrowserIconView button = new BrowserIconView(core, icon);
        button.setContentDescription(description);
        // Platform selectable drawables retain the Activity's original theme. Drawing the
        // bounded pressed halo in BrowserIconView keeps theme switches deterministic and avoids
        // a drawable allocation for every toolbar icon.
        button.setBackground(null);
        return button;
    }

    WebView createConfiguredWebView() {
        WebView view = new WebView(core);
        // The window already uses hardware acceleration. A permanent View layer adds
        // a full-viewport texture on top of Chromium's own compositor, including hot tabs.
        styleWebView(view);
        core.webViewSetup().apply(view);
        core.pageHosts.put(view, "");
        return view;
    }

    void observeImmersiveTouch(WebView source, MotionEvent event) {
        if (source != core.webView || core.activityDestroyed || event == null) return;
        int action = event.getActionMasked();
        // A sheet, custom video view, or window transition may appear between DOWN and CANCEL.
        // Consume the terminal event for our bookkeeping before checking those transient modes.
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            boolean wasActive = core.immersiveGestureActive;
            boolean startHidden = core.immersiveGestureStartHidden;
            float offset = core.immersiveGestureOffset;
            core.immersiveGestureActive = false;
            if (wasActive) {
                boolean eligible = core.immersivePageLayout && core.activeOverlay == null && core.customView == null &&
                        !core.isInPictureInPictureMode();
                if (action == MotionEvent.ACTION_UP && eligible) settleImmersiveChrome(offset >= .5f, true);
                else resetImmersiveChromeVisual(startHidden);
            }
            if (!core.immersivePageLayout || core.activeOverlay != null || core.customView != null ||
                    core.isInPictureInPictureMode()) return;
        }
        if (!core.immersivePageLayout || core.activeOverlay != null || core.customView != null ||
                core.isInPictureInPictureMode()) return;
        if (action == MotionEvent.ACTION_DOWN) {
            core.immersiveGestureActive = true;
            core.immersiveGestureDirectionLocked = false;
            core.immersiveGestureVertical = false;
            core.immersiveGestureDownX = event.getRawX();
            core.immersiveGestureDownY = event.getRawY();
            core.immersiveGestureY = event.getRawY();
            core.immersiveGestureStartHidden = core.chromeHiddenByScroll;
            core.immersiveGestureOffset = chromeOffsetFromViews(core.chromeHiddenByScroll);
            cancelChromeAnimationsForGesture();
            applyChromeGestureOffset(core.immersiveGestureOffset);
        } else if (event.getPointerCount() > 1 && core.immersiveGestureActive) {
            core.immersiveGestureActive = false;
            resetImmersiveChromeVisual(core.immersiveGestureStartHidden);
            updatePageMargins();
        } else if (action == MotionEvent.ACTION_MOVE && core.immersiveGestureActive) {
            float rawX = event.getRawX();
            float rawY = event.getRawY();
            float dx = rawX - core.immersiveGestureDownX;
            float dy = rawY - core.immersiveGestureDownY;
            float deltaY = rawY - core.immersiveGestureY;
            core.immersiveGestureY = rawY;
            if (!core.immersiveGestureDirectionLocked) {
                float slop = Math.max(core.dp(8), ViewConfiguration.get(source.getContext()).getScaledTouchSlop());
                if (Math.hypot(dx, dy) <= slop) return;
                core.immersiveGestureDirectionLocked = true;
                core.immersiveGestureVertical = Math.abs(dy) > Math.abs(dx) * 1.2f;
                if (!core.immersiveGestureVertical) {
                    core.immersiveGestureActive = false;
                    resetImmersiveChromeVisual(core.immersiveGestureStartHidden);
                    return;
                }
                // Consume only movement beyond slop when the direction first locks.
                deltaY = Math.signum(dy) * (Math.abs(dy) - slop);
            }
            if (core.immersiveGestureVertical) {
                float travel = Math.max(core.dp(62), Math.max(core.topBar.getHeight(), core.bottomBar.getHeight()));
                // Clamp each increment: overscroll must not create a dead zone on reversal.
                core.immersiveGestureOffset = clamp01(core.immersiveGestureOffset - deltaY / travel);
                applyChromeGestureOffset(core.immersiveGestureOffset);
            }
        }
    }

    protected void showBrowserChrome(boolean animate) {
        if (core.topBar == null || core.bottomBar == null || core.isInPictureInPictureMode()) return;
        if (animate && core.immersivePageLayout) {
            settleImmersiveChrome(false, true);
            return;
        }
        core.immersiveGestureActive = false;
        resetImmersiveChromeVisual(false);
        setImmersiveSystemBars(false);
    }

    void settleImmersiveChrome(boolean hidden, boolean force) {
        if (!core.immersivePageLayout || core.topBar == null || core.bottomBar == null ||
                core.isInPictureInPictureMode() || (!force && hidden == core.chromeHiddenByScroll)) return;
        float offset = chromeOffsetFromViews(core.chromeHiddenByScroll);
        core.chromeHiddenByScroll = hidden;
        updatePageMargins();
        updateSystemBarBackgrounds();
        setImmersiveSystemBars(hidden);
        long duration = Math.max(60L, Math.round((core.reduceMotion() ? 80L : 180L) *
                Math.abs((hidden ? 1f : 0f) - offset)));
        cancelViewAnimationIfRunning(core.topBar);
        cancelViewAnimationIfRunning(core.bottomBar);
        cancelViewAnimationIfRunning(core.progressBar);
        applyChromeGestureOffset(offset);
        core.topBar.animate().translationY(hidden ? -core.topBar.getHeight() : 0f).alpha(hidden ? 0f : 1f).setDuration(duration)
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        if (core.chromeHiddenByScroll) {
                            core.topBar.setVisibility(View.INVISIBLE);
                            core.topBar.setTranslationY(0f);
                            core.topBar.setAlpha(1f);
                        }
                    }
                }).start();
        core.bottomBar.animate().translationY(hidden ? core.bottomBar.getHeight() : 0f).alpha(hidden ? 0f : 1f).setDuration(duration)
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        if (core.chromeHiddenByScroll) {
                            core.bottomBar.setVisibility(View.INVISIBLE);
                            core.bottomBar.setTranslationY(0f);
                            core.bottomBar.setAlpha(1f);
                        }
                    }
                }).start();
        if (core.progressBar != null) {
            syncChromeProgress(offset);
            if (!hidden && core.renderedProgress >= 0 && core.renderedProgress < 100) {
                core.progressBar.setProgress(core.renderedProgress);
                core.progressBar.setVisibility(View.VISIBLE);
                core.progressBar.animate().translationY(0f).alpha(1f).setDuration(duration).start();
            } else {
                core.progressBar.setVisibility(View.GONE);
            }
        }
    }

    float chromeOffsetFromViews(boolean hidden) {
        if (core.topBar == null || core.bottomBar == null) return 0f;
        if (core.topBar.getVisibility() != View.VISIBLE && core.bottomBar.getVisibility() != View.VISIBLE)
            return hidden ? 1f : 0f;
        float topHeight = Math.max(1f, core.topBar.getHeight());
        float bottomHeight = Math.max(1f, core.bottomBar.getHeight());
        float topOffset = -core.topBar.getTranslationY() / topHeight;
        float bottomOffset = core.bottomBar.getTranslationY() / bottomHeight;
        return clamp01((topOffset + bottomOffset) * .5f);
    }

    void cancelChromeAnimationsForGesture() {
        cancelViewAnimationIfRunning(core.topBar);
        cancelViewAnimationIfRunning(core.bottomBar);
        cancelViewAnimationIfRunning(core.progressBar);
        core.topBar.setVisibility(View.VISIBLE);
        core.bottomBar.setVisibility(View.VISIBLE);
    }

    static void cancelViewAnimationIfRunning(View view) {
        if (view == null) return;
        ViewPropertyAnimator animator = view.animate();
        // ViewPropertyAnimator has no isRunning() API. Clearing callbacks before
        // cancel() makes this safe for both an active and an already-idle animator.
        animator.setListener(null).setUpdateListener(null).withEndAction(null).cancel();
    }

    void applyChromeGestureOffset(float offset) {
        if (core.topBar == null || core.bottomBar == null) return;
        offset = clamp01(offset);
        core.topBar.setVisibility(View.VISIBLE);
        core.bottomBar.setVisibility(View.VISIBLE);
        core.topBar.setTranslationY(-core.topBar.getHeight() * offset);
        core.bottomBar.setTranslationY(core.bottomBar.getHeight() * offset);
        core.topBar.setAlpha(1f - offset);
        core.bottomBar.setAlpha(1f - offset);
        syncChromeProgress(offset);
    }

    void syncChromeProgress(float offset) {
        if (core.progressBar == null) return;
        core.progressBar.setTranslationY(-core.topBar.getHeight() * offset);
        core.progressBar.setAlpha(1f - offset);
        boolean loading = core.renderedProgress >= 0 && core.renderedProgress < 100 &&
                !core.isInPictureInPictureMode() && core.customView == null;
        core.progressBar.setVisibility(loading && offset < 1f ? View.VISIBLE : View.GONE);
    }

    void resetImmersiveChromeVisual(boolean hidden) {
        hidden = hidden && core.immersivePageLayout;
        core.chromeHiddenByScroll = hidden;
        cancelChromeAnimationsForGesture();
        applyChromeGestureOffset(hidden ? 1f : 0f);
        if (hidden || core.isInPictureInPictureMode() || core.customView != null) {
            core.topBar.setVisibility(View.INVISIBLE);
            core.bottomBar.setVisibility(View.INVISIBLE);
            core.topBar.setTranslationY(0f);
            core.bottomBar.setTranslationY(0f);
            core.topBar.setAlpha(1f);
            core.bottomBar.setAlpha(1f);
        }
        updatePageMargins();
        updateSystemBarBackgrounds();
    }

    float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    protected void bindWebViewToTab(BrowserCore.BrowserTab tab, WebView view) {
        if (tab == null || view == null) return;
        tab.liveView = view;
        core.scriptTabIds.put(view, scriptTabId(tab));
    }

    protected String scriptTabId(BrowserCore.BrowserTab tab) {
        if (tab.scriptTabId == null) tab.scriptTabId = "t" + Long.toString(++core.scriptTabSequence, 36);
        return tab.scriptTabId;
    }

    void styleWebView(WebView view) {
        view.setBackgroundColor(core.nightMode ? BrowserCore.DARK_WEB : BrowserCore.WHITE);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setClickable(true);
        view.setVerticalScrollBarEnabled(false);
        view.setHorizontalScrollBarEnabled(false);
        view.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        view.setDrawingCacheEnabled(false);
        resetWebViewTransform(view);
    }

    void resetWebViewTransform(WebView view) {
        if (view == null) return;
        cancelViewAnimationIfRunning(view);
        view.setAlpha(1f);
        view.setTranslationX(0f);
        view.setTranslationY(0f);
        view.setScaleX(1f);
        view.setScaleY(1f);
    }

    WebView acquireWebView() {
        return createConfiguredWebView();
    }

    protected BrowserCore.BrowserTab tabForView(WebView view) {
        if (view == null) return null;
        for (BrowserCore.BrowserTab tab : core.tabs().list) if (tab.liveView == view) return tab;
        return null;
    }

    String pageHostFor(WebView view) {
        if (view == core.webView) return core.currentPageHost;
        String value = core.pageHosts.get(view);
        return value == null ? "" : value;
    }

    void updateTabForView(WebView view, String url, String title) {
        BrowserCore.BrowserTab tab = tabForView(view);
        if (tab == null) return;
        if (url != null) tab.url = url;
        if (title != null && title.length() > 0) tab.title = title;
    }

    protected void installSheetDrag(final View target, final View panel) {
        if (target == null || panel == null) return;
        final float touchSlop = Math.max(core.dp(8), ViewConfiguration.get(target.getContext()).getScaledTouchSlop());
        target.setOnTouchListener(new View.OnTouchListener() {
            // The target is a child of panel. Use raw coordinates so panel translation does not
            // feed back into the next event's local coordinates while the finger is down.
            float downRawX;
            float downRawY;
            float downPanelTranslation;
            long downAt;
            boolean dragging;
            boolean cancelled;

            @Override public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    cancelViewAnimationIfRunning(panel);
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    downPanelTranslation = panel.getTranslationY();
                    downAt = event.getEventTime();
                    dragging = false;
                    cancelled = false;
                    return true;
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    if (!dragging && !cancelled && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                        // Lock after slop. Only a clearly downward gesture owns the panel; this
                        // keeps a title tap, horizontal control swipe, or upward scroll intact.
                        dragging = dy > touchSlop && dy > Math.abs(dx) * 1.12f;
                        if (!dragging) cancelled = true;
                    }
                    if (dragging) {
                        // Keep the surface under the finger. The measured height works for short
                        // landscape panels and avoids a second hidden threshold.
                        float maximum = panel.getHeight() > 0 ? panel.getHeight() : core.dp(480);
                        panel.setTranslationY(Math.max(0f, Math.min(maximum,
                                downPanelTranslation + dy)));
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_UP) {
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    long elapsed = Math.max(1L, event.getEventTime() - downAt);
                    float dismissDistance = Math.max(core.dp(64), panel.getHeight() > 0 ? panel.getHeight() * .25f : core.dp(120));
                    boolean quickDismiss = dy >= core.dp(24) && dy * 1000f / elapsed >= core.dp(820);
                    boolean close = dragging && (dy >= dismissDistance || quickDismiss) &&
                            dy > Math.abs(dx) * 1.05f;
                    if (close && panel == core.activeOverlayPanel) dismissOverlay();
                    else if (dragging)
                        panel.animate().translationY(0f).setDuration(core.reduceMotion() ? 80L : 150L).start();
                    dragging = false;
                    cancelled = false;
                    return true;
                }
                if (action == MotionEvent.ACTION_CANCEL) {
                    if (dragging)
                        panel.animate().translationY(0f).setDuration(core.reduceMotion() ? 80L : 120L).start();
                    dragging = false;
                    cancelled = false;
                    return true;
                }
                return true;
            }
        });
    }


    protected void showActionSheet(String title, String subtitle, String[] items, int[] icons,
                                 int[] rowKinds, String[] sectionHeaders, final Runnable backAction,
                                 final BrowserCore.SheetHandler handler) {
        showActionSheet(title, subtitle, items, icons, rowKinds, sectionHeaders, backAction, null, handler);
    }

    private TextView newSheetText(int tag, String text, int color, float size) {
        TextView view = new TextView(core);
        view.setTag(tag);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(size);
        return view;
    }

    protected void showActionSheet(String title, String subtitle, String[] items, int[] icons,
                                 int[] rowKinds, String[] sectionHeaders, final Runnable backAction,
                                 final Runnable dismissAction, final BrowserCore.SheetHandler handler) {
        dismissOverlayForNavigation();
        final int sheetSurface = core.nightMode ? BrowserCore.DARK_SHEET : BrowserCore.WHITE;
        final int sheetText = core.nightMode ? BrowserCore.DARK_TEXT : BrowserCore.TEXT;
        final int sheetMuted = core.nightMode ? BrowserCore.DARK_MUTED : BrowserCore.MUTED;
        final FrameLayout overlay = obtainOverlay(Color.argb(104, 0, 0, 0));
        overlay.setClickable(true);
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismissOverlay(); }
        });

        LinearLayout panel = new LinearLayout(core);
        panel.setTag(BrowserCore.SHEET_TAG_SURFACE);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(core.roundRect(sheetSurface, 20));
        panel.setPadding(core.dp(8), core.dp(7), core.dp(8), core.dp(8));
        panel.setClickable(true);
        panel.setElevation(core.dp(12));

        View handle = new View(core);
        handle.setTag(BrowserCore.SHEET_TAG_HANDLE);
        handle.setBackground(core.sheetHandleDrawable());
        LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(core.dp(48), core.dp(32));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.setMargins(0, 0, 0, 0);
        panel.addView(handle, handleParams);
        handle.setContentDescription("下拉关闭");
        installSheetDrag(handle, panel);

        SheetHeader header = new SheetHeader.Builder(core)
                .title(title, 18f, sheetText)
                .subtitle(subtitle, 12f, sheetMuted)
                .back(backAction != null, "返回上一级")
                .close(true, "关闭")
                .iconSize(42, sheetText)
                .padding(backAction == null ? 10 : 0, 0, 2, 2)
                .build(
                        new View.OnClickListener() {
                            @Override public void onClick(View v) { navigateOverlayBack(); }
                        },
                        null,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) { dismissOverlay(); }
                        });
        panel.addView(header.view(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // The title strip is a generous drag target. Child buttons still receive their own taps,
        // while a swipe that starts beside them behaves like the native bottom-sheet gesture.
        installSheetDrag(header.view(), panel);

        ScrollView scroll = new ScrollView(core);
        scroll.setTag(BrowserCore.SHEET_TAG_PLAIN_SURFACE);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackgroundColor(sheetSurface);
        LinearLayout list = new LinearLayout(core);
        list.setTag(BrowserCore.SHEET_TAG_PLAIN_SURFACE);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, core.dp(2), 0, core.dp(2));
        list.setBackgroundColor(sheetSurface);
        scroll.addView(list);
        int rowsHeight = 0;
        for (int i = 0; i < items.length; i++) {
            final int index = i;
            String section = sectionHeaders != null && i < sectionHeaders.length ? sectionHeaders[i] : null;
            if (section != null && section.trim().length() > 0) {
                TextView sectionLabel = newSheetText(BrowserCore.SHEET_TAG_ACCENT, section.trim(),
                        core.nightMode ? BrowserCore.DARK_ACCENT : BrowserCore.BLUE, 11.5f);
                sectionLabel.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                sectionLabel.setGravity(Gravity.BOTTOM | Gravity.START);
                sectionLabel.setPadding(core.dp(12), core.dp(5), core.dp(8), core.dp(3));
                sectionLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                list.addView(sectionLabel, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, core.dp(24)));
                rowsHeight += 24;
            }
            String item = items[i] == null ? "" : items[i];
            int detailBreak = item.indexOf('\n');
            String primaryText = detailBreak < 0 ? item : item.substring(0, detailBreak);
            String detailText = detailBreak < 0 ? "" : item.substring(detailBreak + 1).trim();
            final int rowKind = rowKinds != null && i < rowKinds.length ? rowKinds[i] : BrowserCore.SHEET_ROW_NAVIGATE;
            final boolean toggleRow = rowKind == BrowserCore.SHEET_ROW_TOGGLE_OFF || rowKind == BrowserCore.SHEET_ROW_TOGGLE_ON;
            int rowHeight = detailText.length() == 0 ? 48 : 60;
            rowsHeight += rowHeight;
            LinearLayout row = new LinearLayout(core);
            row.setTag(BrowserCore.SHEET_TAG_ROW);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(core.dp(6), 0, core.dp(6), 0);
            // Never inherit a selectable drawable from the Activity's original theme. Explicitly
            // painting the row surface prevents stale dark rounded blocks after a live theme
            // switch; BrowserIconView supplies the small pressed affordance independently.
            row.setBackgroundColor(sheetSurface);
            row.setForeground(null);
            row.setStateListAnimator(null);
            row.setBackgroundTintList(null);
            row.setClickable(true);
            BrowserIconView icon = iconButton(icons != null && i < icons.length ? icons[i] : BrowserIconView.MENU, primaryText);
            icon.setClickable(false);
            icon.setTintColor(sheetText);
            row.addView(icon, new LinearLayout.LayoutParams(core.dp(42), core.dp(rowHeight)));
            TextView label = newSheetText(BrowserCore.SHEET_TAG_PRIMARY, primaryText, sheetText, 14.5f);
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (detailText.length() > 0) {
                LinearLayout labels = new LinearLayout(core);
                labels.setOrientation(LinearLayout.VERTICAL);
                labels.setGravity(Gravity.CENTER_VERTICAL);
                labels.setPadding(core.dp(5), 0, core.dp(3), 0);
                labels.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView detail = newSheetText(BrowserCore.SHEET_TAG_MUTED, detailText, sheetMuted, 12f);
                detail.setSingleLine(true);
                detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
                detail.setPadding(0, core.dp(2), 0, 0);
                labels.addView(detail, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                row.addView(labels, new LinearLayout.LayoutParams(0, core.dp(rowHeight), 1f));
            } else {
                label.setGravity(Gravity.CENTER_VERTICAL);
                label.setPadding(core.dp(5), 0, core.dp(3), 0);
                row.addView(label, new LinearLayout.LayoutParams(0, core.dp(rowHeight), 1f));
            }
            if (toggleRow) {
                final Switch toggle = new Switch(core);
                toggle.setChecked(rowKind == BrowserCore.SHEET_ROW_TOGGLE_ON);
                toggle.setShowText(false);
                toggle.setClickable(false);
                toggle.setFocusable(false);
                toggle.setMinimumWidth(0);
                int[][] states = new int[][] {
                        new int[] { android.R.attr.state_checked }, new int[] {}
                };
                toggle.setThumbTintList(new ColorStateList(states, new int[] {
                        BrowserCore.BLUE, core.nightMode ? 0xffbdc1c6 : 0xff757575
                }));
                toggle.setTrackTintList(new ColorStateList(states, new int[] {
                        0x761a73e8, core.nightMode ? 0xff505459 : 0xffbdc1c6
                }));
                row.addView(toggle, new LinearLayout.LayoutParams(core.dp(54), core.dp(rowHeight)));
                row.setContentDescription(primaryText + (toggle.isChecked() ? "，已开启" : "，已关闭"));
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        boolean next = !toggle.isChecked();
                        toggle.setChecked(next);
                        v.setContentDescription(primaryText + (next ? "，已开启" : "，已关闭"));
                        handler.onItem(index);
                    }
                });
            } else {
                if (rowKind != core.SHEET_ROW_ACTION) {
                    TextView chevron = newSheetText(BrowserCore.SHEET_TAG_MUTED, "›", sheetMuted, 27f);
                    chevron.setGravity(Gravity.CENTER);
                    chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    row.addView(chevron, new LinearLayout.LayoutParams(core.dp(28), core.dp(rowHeight)));
                } else {
                row.setPadding(core.dp(6), 0, core.dp(14), 0);
                }
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        dismissOverlayForNavigation();
                        handler.onItem(index);
                    }
                });
            }
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, core.dp(rowHeight));
            list.addView(row, rowParams);
        }
        panel.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int safeTop = Math.max(0, core.systemInsetTop - core.rootFrame.getPaddingTop());
        int safeBottom = Math.max(0, core.systemInsetBottom - core.rootFrame.getPaddingBottom());
        int maxHeight = Math.round(core.getResources().getDisplayMetrics().heightPixels * .90f) - safeTop - safeBottom;
        int desiredHeight = core.dp(100 + rowsHeight);
        int panelHeight = Math.min(maxHeight, desiredHeight);
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeight, Gravity.BOTTOM);
        panelParams.setMargins(core.dp(6), safeTop, core.dp(6), core.dp(6) + safeBottom);
        overlay.addView(panel, panelParams);
        core.activeOverlayPanel = panel;
        core.activeOverlaySheet = true;
        core.activeOverlayBackAction = backAction;
        core.activeOverlayDismissAction = dismissAction;
        // Repaint the fully-built hierarchy so no platform drawable from a previous theme
        // survives a live night-mode switch.
        core.appearance().themeSheetTree(panel);
        Motion.showSheet(overlay, panel, core.reduceMotion(), !core.overlayScrimReused);
    }

    protected void dismissOverlay() {
        if (core.activeOverlay == null) return;
        core.overlayReplacementPending = false;
        core.rootFrame.removeCallbacks(core.pendingOverlayFallbackDismiss);
        final View removing = core.activeOverlay;
        final View panel = core.activeOverlayPanel;
        final boolean sheet = core.activeOverlaySheet;
        final Runnable dismissAction = core.activeOverlayDismissAction;
        core.activeOverlay = null;
        core.activeOverlayPanel = null;
        core.activeOverlayBackAction = null;
        core.activeOverlayDismissAction = null;
        core.activeOverlaySheet = false;
        core.overlayDismissInProgress = true;
        core.dismissingOverlay = removing;
        Motion.hideOverlay(removing, panel, sheet, core.reduceMotion(), new Runnable() {
            @Override public void run() {
                if (removing.getParent() instanceof ViewGroup) ((ViewGroup) removing.getParent()).removeView(removing);
                if (core.dismissingOverlay == removing) core.dismissingOverlay = null;
                core.overlayDismissInProgress = false;
                if (!core.activityDestroyed && dismissAction != null) dismissAction.run();
            }
        });
    }

    protected void dismissOverlayForNavigation() {
        if (core.activeOverlay == null) return;
        View removing = core.activeOverlay;
        cancelViewAnimationIfRunning(removing);
        if (core.activeOverlayPanel != null) cancelViewAnimationIfRunning(core.activeOverlayPanel);
        if (removing instanceof ViewGroup) ((ViewGroup) removing).removeAllViews();
        core.activeOverlayPanel = null;
        core.activeOverlayBackAction = null;
        core.activeOverlayDismissAction = null;
        core.activeOverlaySheet = false;
        core.overlayDismissInProgress = false;
        core.overlayReplacementPending = true;
        core.rootFrame.removeCallbacks(core.pendingOverlayFallbackDismiss);
        core.rootFrame.post(core.pendingOverlayFallbackDismiss);
    }

    protected FrameLayout obtainOverlay(int backgroundColor) {
        // A close animation may still own the previous scrim. Detach it now so a quick
        // reopen cannot stack two scrims and briefly double-dim the page.
        if (core.overlayDismissInProgress && core.dismissingOverlay != null) {
            if (core.dismissingOverlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) core.dismissingOverlay.getParent()).removeView(core.dismissingOverlay);
            }
            core.dismissingOverlay = null;
            core.overlayDismissInProgress = false;
        }
        FrameLayout overlay;
        if (core.activeOverlay instanceof FrameLayout && !core.overlayDismissInProgress) {
            overlay = (FrameLayout) core.activeOverlay;
            core.overlayReplacementPending = false;
            core.rootFrame.removeCallbacks(core.pendingOverlayFallbackDismiss);
            cancelViewAnimationIfRunning(overlay);
            overlay.removeAllViews();
            overlay.setBackgroundColor(backgroundColor);
            overlay.setOnClickListener(null);
            overlay.setAlpha(1f);
            core.overlayScrimReused = true;
        } else {
            overlay = new FrameLayout(core);
            overlay.setBackgroundColor(backgroundColor);
            overlay.setAlpha(0f);
            core.rootFrame.addView(overlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            core.overlayScrimReused = false;
        }
        core.activeOverlay = overlay;
        core.activeOverlayPanel = null;
        core.activeOverlaySheet = false;
        core.activeOverlayBackAction = null;
        core.activeOverlayDismissAction = null;
        core.overlayDismissInProgress = false;
        return overlay;
    }

    protected void navigateOverlayBack() {
        if (core.activeOverlay == null) return;
        Runnable action = core.activeOverlayBackAction;
        if (action == null) {
            dismissOverlay();
            return;
        }
        dismissOverlayForNavigation();
        action.run();
    }

    protected void registerPredictiveBack() {
        if (Build.VERSION.SDK_INT < 33 || core.predictiveBackCallback != null) return;
        registerPredictiveBackApi33();
    }

    @android.annotation.TargetApi(33)
    void registerPredictiveBackApi33() {
        final android.window.OnBackInvokedCallback callback = new android.window.OnBackInvokedCallback() {
            @Override public void onBackInvoked() { core.handleBrowserBack(); }
        };
        core.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
        core.predictiveBackCallback = callback;
    }

    protected void unregisterPredictiveBack() {
        if (Build.VERSION.SDK_INT < 33 || core.predictiveBackCallback == null) return;
        unregisterPredictiveBackApi33();
    }

    @android.annotation.TargetApi(33)
    void unregisterPredictiveBackApi33() {
        try {
            core.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                    (android.window.OnBackInvokedCallback) core.predictiveBackCallback);
        } catch (RuntimeException ignored) {
        }
        core.predictiveBackCallback = null;
    }

    boolean handleWebViewLongPress(final WebView source) {
        WebView.HitTestResult hit = source == null ? null : source.getHitTestResult();
        if (hit == null) return false;
        int type = hit.getType();
        final boolean image = type == WebView.HitTestResult.IMAGE_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        boolean link = type == WebView.HitTestResult.SRC_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        final String url = hit.getExtra();
        if ((!image && !link) || !core.isNetworkPage(url)) return false;
        if (!image && core.script().looksLikeUserScript(url)) {
            showActionSheet("用户脚本链接", core.hostOf(url),
                    new String[] { "安装并检查脚本", "复制脚本地址", "在新标签页打开" },
                    new int[] { BrowserIconView.SCRIPT, BrowserIconView.PLUS, BrowserIconView.TABS }, null, null, null,
                    new BrowserCore.SheetHandler() {
                        @Override public void onItem(int which) {
                            if (which == 0) core.script().installScriptFromUrl(url);
                            else if (which == 1) {
                                ClipboardManager manager = (ClipboardManager) core.getSystemService(core.CLIPBOARD_SERVICE);
                                if (manager != null) manager.setPrimaryClip(ClipData.newPlainText("UserScript", url));
                                core.toast("脚本地址已复制");
                            } else core.tabs().openUrlInNewTab(url, true);
                        }
                    });
            return true;
        }
        String[] items = new String[] { "在新标签页打开", "在后台标签页打开", "复制地址", "分享地址",
                image ? "下载图片" : "下载链接", "发送到外部下载器" };
        int[] icons = new int[] { BrowserIconView.PLUS, BrowserIconView.TABS, BrowserIconView.PLUS,
                BrowserIconView.SHARE, BrowserIconView.STORAGE, BrowserIconView.STORAGE };
        showActionSheet(image ? "图片与链接" : "链接操作", core.hostOf(url), items, icons, null, null, null, new BrowserCore.SheetHandler() {
            @Override public void onItem(int which) {
                if (which == 0) core.tabs().openUrlInNewTab(url, true);
                else if (which == 1) core.tabs().openUrlInNewTab(url, false);
                else if (which == 2) {
                    android.content.ClipboardManager manager = (android.content.ClipboardManager) core.getSystemService(core.CLIPBOARD_SERVICE);
                    if (manager != null) manager.setPrimaryClip(android.content.ClipData.newPlainText("链接", url));
                    core.toast("地址已复制");
                } else if (which == 3) {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("text/plain");
                    share.putExtra(Intent.EXTRA_TEXT, url);
                    try { core.startActivity(Intent.createChooser(share, "分享链接")); } catch (Exception e) { core.toast("没有可用的分享应用"); }
                } else if (which == 4) {
                    String ua = source.getSettings().getUserAgentString();
                    core.downloads().enqueueDownload(source, url, ua, null, image ? "image/*" : "application/octet-stream");
                } else core.downloads().sendToExternalDownloader(url);
            }
        });
        return true;
    }

}
