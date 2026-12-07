// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/** Standalone QR scanner Activity. Immersive fullscreen; Via-style scanner UI, no title bar. */
public final class QrScannerActivity extends Activity {

    public static final String EXTRA_DARK = "dark";
    public static final String EXTRA_RESULT = "qr_value";

    private NativeQrScanner scanner;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        boolean dark = getIntent().getBooleanExtra(EXTRA_DARK, true);
        setTheme(dark ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(savedInstanceState);
        applyImmersive();
        scanner = new NativeQrScanner(this, new NativeQrScanner.Callback() {
            @Override public void onResult(String value) {
                Intent result = new Intent();
                result.putExtra(EXTRA_RESULT, value);
                setResult(RESULT_OK, result);
                finish();
            }

            @Override public void onCancel() {
                setResult(RESULT_CANCELED);
                finish();
            }

            @Override public void onUseSystemScanner() {
                setResult(RESULT_CANCELED);
                finish();
            }
        }, dark, 0);
        setContentView(scanner);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersive();
        if (scanner != null) scanner.start();
    }

    @Override
    protected void onPause() {
        if (scanner != null) scanner.stop();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (scanner != null) scanner.destroy();
        scanner = null;
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (scanner != null) scanner.onPermissionResult(requestCode, grantResults);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (scanner != null) scanner.handleGalleryResult(requestCode, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        setResult(RESULT_CANCELED);
        finish();
    }

    private void applyImmersive() {
        Window window = getWindow();
        if (window == null) return;
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.setStatusBarColor(0xFF000000);
            window.setNavigationBarColor(0xFF000000);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams params = window.getAttributes();
            params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(params);
        }
        View decor = window.getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }
}
