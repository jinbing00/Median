// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.ImageReader.OnImageAvailableListener;
import android.os.Build;
import android.util.Size;
import android.view.WindowManager;

/**
 * Native QR scanner overlay: Camera2 preview + ZXing decoding, no WebView/JS involvement.
 * Hosts an in-app gallery picker so scanning from a saved image works offline.
 */
final class NativeQrScanner extends FrameLayout implements TextureView.SurfaceTextureListener {

    interface Callback {
        void onResult(String value);
        void onCancel();
        void onUseSystemScanner();
    }

    private static final String TAG = "NativeQrScanner";
    private static final int GALLERY_REQUEST = 9137;
    private static final int CAMERA_PERMISSION_REQUEST = 9138;

    private final Activity activity;
    private final Callback callback;
    private final android.os.Handler mainHandler = new android.os.Handler(Looper.getMainLooper());
    private final AtomicBoolean destroyed = new AtomicBoolean(false);
    private final AtomicBoolean decoded = new AtomicBoolean(false);

    private TextureView preview;
    private ViewfinderView viewfinder;
    private TextView statusText;
    private boolean flashOn;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private Surface previewSurface;
    private ImageReader imageReader;
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private String cameraId;
    private int lifecycleGeneration;
    private int sessionRequestId;
    private boolean cameraOpening;
    private boolean sessionCreating;
    private boolean waitingForSurface;
    private boolean torchAvailable;
    private Size previewSize;
    private boolean dark;
    private int topInset;
    private boolean frontCamera;
    private View flashButton;

    private final QRCodeReader reader = new QRCodeReader();
    private java.util.Map<DecodeHintType, Object> readerHints;

    NativeQrScanner(Activity activity, Callback callback, boolean dark, int topInset) {
        super(activity);
        this.activity = activity;
        this.callback = callback;
        this.dark = dark;
        this.topInset = topInset;
        init();
    }

    NativeQrScanner(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.activity = context instanceof Activity ? (Activity) context : null;
        this.callback = null;
        this.topInset = 0;
        init();
    }

    private void init() {
        readerHints = new java.util.HashMap<>();
        readerHints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        setBackgroundColor(dark ? 0xFF0A0D12 : 0xFFF7F8FA);
        buildUi();
    }

    private void buildUi() {
        preview = new TextureView(getContext());
        preview.setSurfaceTextureListener(this);
        addView(preview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        viewfinder = new ViewfinderView(getContext());
        addView(viewfinder, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        viewfinder.setOnTouchListener((v, event) -> true);

        // Title bar removed: the standalone Activity handles back via the system key.
        LinearLayout actions = new LinearLayout(getContext());
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setWeightSum(3f);
        // Match the viewfinder width (95% of screen width), centered horizontally.
        int actionsWidth = Math.round(getResources().getDisplayMetrics().widthPixels * 0.95f);
        FrameLayout.LayoutParams actionsParams = new FrameLayout.LayoutParams(
                actionsWidth, dp(88), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        actionsParams.bottomMargin = dp(20);
        addView(actions, actionsParams);

        View galleryButton = circleIconButton(BrowserIconView.IMAGE, "从相册识别", this::openGallery);
        actions.addView(evenButtonSlot(galleryButton));

        View switchButton = circleIconButton(BrowserIconView.SWITCH_CAMERA, "切换摄像头", this::switchCamera);
        actions.addView(evenButtonSlot(switchButton));

        flashButton = circleIconButton(BrowserIconView.FLASHLIGHT, "闪光灯", this::toggleFlash);
        actions.addView(evenButtonSlot(flashButton));
    }

    private View evenButtonSlot(View button) {
        FrameLayout slot = new FrameLayout(getContext());
        slot.setLayoutParams(new LinearLayout.LayoutParams(0, dp(56), 1f));
        button.setLayoutParams(new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER));
        slot.addView(button);
        return slot;
    }

    private View circleIconButton(int icon, String description, Runnable onClick) {
        FrameLayout circle = new FrameLayout(getContext());
        circle.setBackground(roundBg(0x33FFFFFF, dp(28)));
        circle.setContentDescription(description);
        circle.setOnClickListener(v -> onClick.run());
        BrowserIconView image = new BrowserIconView(getContext(), icon);
        image.setMinimumWidth(0);
        image.setMinimumHeight(0);
        image.setTintColor(0xFFFFFFFF);
        image.setContentDescription(description);
        image.setOnClickListener(v -> onClick.run());
        circle.addView(image, new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
        circle.setLayoutParams(new FrameLayout.LayoutParams(dp(56), dp(56)));
        return circle;
    }

    private android.graphics.drawable.Drawable roundBg(int color, float radius) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    void setDark(boolean dark) {
        this.dark = dark;
    }

    // ---- lifecycle ----

    void start() {
        if (destroyed.get()) return;
        Log.d(TAG, "start gen=" + lifecycleGeneration + " opening=" + cameraOpening);
        decoded.set(false);
        viewfinder.startAnimation();
        if (activity == null) {
            setStatus("无法启动扫码");
            return;
        }
        if (activity.checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[] { Manifest.permission.CAMERA }, CAMERA_PERMISSION_REQUEST);
            setStatus("请授予摄像头权限");
            return;
        }
        openCamera();
    }

    void stop() {
        viewfinder.stopAnimation();
        closeCamera();
    }

    void destroy() {
        destroyed.set(true);
        stop();
    }

    boolean isActive() {
        return !destroyed.get();
    }

    void onPermissionResult(int requestCode, int[] grantResults) {
        if (requestCode != CAMERA_PERMISSION_REQUEST || destroyed.get()) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            openCamera();
        } else {
            setStatus("未授予摄像头权限，可使用相册识别");
        }
    }

    void onGalleryResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != GALLERY_REQUEST || resultCode != Activity.RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        Bitmap bitmap = null;
        try {
            bitmap = MediaStore.Images.Media.getBitmap(activity.getContentResolver(), uri);
        } catch (Exception e) {
            try {
                bitmap = android.provider.MediaStore.Images.Media.getBitmap(activity.getContentResolver(), uri);
            } catch (Exception ignored) {}
        }
        if (bitmap == null) {
            setStatus("无法读取该图片");
            return;
        }
        String value = decodeBitmap(bitmap);
        bitmap.recycle();
        if (value != null) {
            deliver(value);
        } else {
            setStatus("图片中未识别到二维码");
        }
    }

    boolean handleGalleryResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != GALLERY_REQUEST) return false;
        onGalleryResult(requestCode, resultCode, data);
        return true;
    }

    private void openGallery() {
        Intent intent = new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
        intent.setType("image/*");
        try {
            activity.startActivityForResult(intent, GALLERY_REQUEST);
        } catch (Exception e) {
            setStatus("没有可用的图库应用");
        }
    }

    private void setStatus(String text) {
        if (statusText != null) statusText.setText(text);
    }

    private void deliver(String value) {
        if (!decoded.compareAndSet(false, true)) return;
        if (callback != null) callback.onResult(value);
    }

    // ---- Camera2 ----

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        if (destroyed.get()) return;
        // Camera may already be open while TextureView is still being laid out. In that case the
        // first createSession() saw a null Surface and deferred; retry as soon as it exists.
        if (cameraDevice != null && captureSession == null && !sessionCreating) {
            createSession();
            return;
        }
        if (getContext().checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) openCamera();
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) { return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}

    private void openCamera() {
        if (destroyed.get() || activity == null || cameraDevice != null || cameraOpening) return;
        cameraOpening = true;
        final int generation = lifecycleGeneration;
        Log.d(TAG, "openCamera id=requested gen=" + generation);
        CameraManager manager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) {
            cameraOpening = false;
            setStatus("无法访问摄像头");
            return;
        }
        try {
            String[] ids = manager.getCameraIdList();
            String chosen = null;
            int wanted = frontCamera ? CameraCharacteristics.LENS_FACING_FRONT
                    : CameraCharacteristics.LENS_FACING_BACK;
            for (String id : ids) {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == wanted) { chosen = id; break; }
            }
            if (chosen == null && !frontCamera && ids.length > 0) chosen = ids[0];
            if (chosen == null) {
                cameraOpening = false;
                setStatus("设备没有摄像头");
                return;
            }
            cameraId = chosen;
            Log.d(TAG, "openCamera id=" + chosen + " gen=" + generation);
            CameraCharacteristics characteristics = manager.getCameraCharacteristics(chosen);
            torchAvailable = Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
            StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) {
                cameraOpening = false;
                setStatus("摄像头配置不可用");
                return;
            }
            Size[] sizes = map.getOutputSizes(ImageReader.class);
            Size analysisSize = pickSize(sizes, 1280);
            previewSize = pickSize(map.getOutputSizes(SurfaceTexture.class), 1280);

            cameraThread = new HandlerThread("median-qr-camera");
            cameraThread.start();
            cameraHandler = new Handler(cameraThread.getLooper());

            imageReader = ImageReader.newInstance(analysisSize.getWidth(), analysisSize.getHeight(),
                    android.graphics.ImageFormat.YUV_420_888, 2);
            imageReader.setOnImageAvailableListener(imageListener, cameraHandler);

            CameraDevice.StateCallback callback = new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    if (generation != lifecycleGeneration || destroyed.get()) {
                        camera.close();
                        cameraOpening = false;
                        Log.d(TAG, "stale camera opened gen=" + generation + " current=" + lifecycleGeneration);
                        return;
                    }
                    cameraDevice = camera;
                    cameraOpening = false;
                    Log.d(TAG, "camera opened gen=" + generation);
                    createSession();
                }
                @Override public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    if (cameraDevice == camera) cameraDevice = null;
                    cameraOpening = false;
                }
                @Override public void onError(CameraDevice camera, int error) {
                    camera.close();
                    if (cameraDevice == camera) cameraDevice = null;
                    cameraOpening = false;
                    if (generation == lifecycleGeneration && !destroyed.get()) setStatus("摄像头打开失败");
                }
            };
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                manager.openCamera(chosen, callback, mainHandler);
            } else {
                cameraOpening = false;
                setStatus("系统版本不支持摄像头");
            }
            setStatus("正在对焦…");
        } catch (CameraAccessException | SecurityException e) {
            cameraOpening = false;
            setStatus("无法打开摄像头");
        }
    }

    private static Size pickSize(Size[] sizes, int target) {
        if (sizes == null || sizes.length == 0) return new Size(640, 480);
        Size best = sizes[0];
        long bestDelta = Long.MAX_VALUE;
        for (Size s : sizes) {
            long delta = Math.abs((long) s.getWidth() - target);
            if (delta < bestDelta) { bestDelta = delta; best = s; }
        }
        return best;
    }

    private void createSession() {
        if (cameraDevice == null || imageReader == null || preview == null ||
                captureSession != null || sessionCreating) return;
        final CameraDevice owner = cameraDevice;
        final int generation = lifecycleGeneration;
        final int requestId = ++sessionRequestId;
        Log.d(TAG, "createSession request=" + requestId + " gen=" + generation);
        try {
            SurfaceTexture texture = preview.getSurfaceTexture();
            if (texture == null) {
                // onResume() can open the camera before TextureView has produced a Surface.
                // Defer session creation until onSurfaceTextureAvailable() fires.
                waitingForSurface = true;
                setStatus("正在准备预览…");
                return;
            }
            waitingForSurface = false;
            sessionCreating = true;
            texture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            previewSurface = new Surface(texture);
            final List<android.view.Surface> targets = new ArrayList<>();
            targets.add(previewSurface);
            targets.add(imageReader.getSurface());
            owner.createCaptureSession(targets, new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession session) {
                    sessionCreating = false;
                    Log.d(TAG, "session configured request=" + requestId + " gen=" + generation
                            + " current=" + lifecycleGeneration);
                    if (generation != lifecycleGeneration || destroyed.get() || cameraDevice != owner ||
                            requestId != sessionRequestId) {
                        session.close();
                        return;
                    }
                    captureSession = session;
                    startPreview(session);
                }
                @Override public void onConfigureFailed(CameraCaptureSession session) {
                    sessionCreating = false;
                    if (generation == lifecycleGeneration && !destroyed.get()) setStatus("摄像头预览配置失败");
                    session.close();
                }
            }, mainHandler);
        } catch (CameraAccessException e) {
            sessionCreating = false;
            setStatus("摄像头预览启动失败");
        }
    }

    private void startPreview(CameraCaptureSession session) {
        if (destroyed.get() || cameraDevice == null || imageReader == null || previewSurface == null ||
                session == null || session != captureSession) return;
        try {
            CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            builder.addTarget(previewSurface);
            builder.addTarget(imageReader.getSurface());
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            if (flashOn && torchAvailable) builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH);
            session.setRepeatingRequest(builder.build(), null, mainHandler);
            setStatus("将二维码放入取景框");
        } catch (CameraAccessException | IllegalStateException e) {
            Log.d(TAG, "startPreview failed: " + e.getMessage());
            setStatus("摄像头预览失败");
        }
    }

    private final OnImageAvailableListener imageListener = reader -> {
        if (destroyed.get() || decoded.get()) return;
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;
            String value = decodeYuv(image);
            if (value != null) {
                final String result = value;
                mainHandler.post(() -> deliver(result));
            }
        } catch (Exception ignored) {
        } finally {
            if (image != null) image.close();
        }
    };

    private String decodeYuv(Image image) {
        if (image.getFormat() != android.graphics.ImageFormat.YUV_420_888 || image.getPlanes().length < 3) return null;
        Image.Plane y = image.getPlanes()[0];
        int width = image.getWidth();
        int height = image.getHeight();
        int rowStride = y.getRowStride();
        int pixelStride = y.getPixelStride();
        ByteBuffer buffer = y.getBuffer();
        byte[] data;
        if (pixelStride == 1 && rowStride == width) {
            data = new byte[buffer.remaining()];
            buffer.get(data);
        } else {
            data = new byte[width * height];
            for (int row = 0; row < height; row++) {
                buffer.position(row * rowStride);
                for (int col = 0; col < width; col++) {
                    data[row * width + col] = buffer.get(row * rowStride + col * pixelStride);
                }
            }
        }
        LuminanceSource source =
                new PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false);
        return read(source);
    }

    private String decodeBitmap(Bitmap bitmap) {
        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        int[] pixels = new int[w * h];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
        return read(new RGBLuminanceSource(w, h, pixels));
    }

    private String read(LuminanceSource source) {
        try {
            Result result = reader.decode(new BinaryBitmap(new HybridBinarizer(source)), readerHints);
            return result != null ? result.getText() : null;
        } catch (Exception e) {
            return null;
        } finally {
            reader.reset();
        }
    }

    private void toggleFlash() {
        if (frontCamera) {
            Toast.makeText(getContext(), "前置摄像头不支持闪光灯", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!torchAvailable) {
            Toast.makeText(getContext(), "此设备不支持闪光灯", Toast.LENGTH_SHORT).show();
            return;
        }
        flashOn = !flashOn;
        if (captureSession != null) startPreview(captureSession);
        Toast.makeText(getContext(), flashOn ? "闪光灯已开" : "闪光灯已关", Toast.LENGTH_SHORT).show();
    }

    private void switchCamera() {
        if (destroyed.get()) return;
        boolean nextFront = !frontCamera;
        if (nextFront) {
            CameraManager manager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
            boolean found = false;
            if (manager != null) {
                try {
                    for (String id : manager.getCameraIdList()) {
                        Integer facing = manager.getCameraCharacteristics(id)
                                .get(CameraCharacteristics.LENS_FACING);
                        if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                            found = true;
                            break;
                        }
                    }
                } catch (CameraAccessException ignored) {}
            }
            if (!found) {
                Toast.makeText(getContext(), "设备没有前置摄像头", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        frontCamera = nextFront;
        flashOn = false;
        if (flashButton != null) flashButton.setAlpha(frontCamera ? 0.45f : 1f);
        preview.setScaleX(frontCamera ? -1f : 1f);
        closeCamera();
        decoded.set(false);
        if (activity != null && activity.checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) openCamera();
        Toast.makeText(getContext(), frontCamera ? "已切换到前置摄像头" : "已切换到后置摄像头",
                Toast.LENGTH_SHORT).show();
    }

    private void closeCamera() {
        lifecycleGeneration++;
        sessionRequestId++;
        cameraOpening = false;
        sessionCreating = false;
        waitingForSurface = false;
        Log.d(TAG, "closeCamera gen=" + lifecycleGeneration);
        try {
            if (captureSession != null) { captureSession.close(); captureSession = null; }
            if (cameraDevice != null) { cameraDevice.close(); cameraDevice = null; }
            if (previewSurface != null) { previewSurface.release(); previewSurface = null; }
            if (imageReader != null) { imageReader.setOnImageAvailableListener(null, null); imageReader.close(); imageReader = null; }
            if (cameraThread != null) { cameraThread.quitSafely(); cameraThread = null; }
            cameraHandler = null;
        } catch (Exception ignored) {}
    }

    // ---- viewfinder with scan line ----

    private static final class ViewfinderView extends View {
        private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private long animStart;

        ViewfinderView(Context context) {
            super(context);
            // Via dims the area outside the viewfinder by roughly 40%, not 60%.
            dim.setColor(0x66000000);
            line.setColor(0xFFFFFFFF);
            line.setStyle(Paint.Style.FILL);
        }

        void startAnimation() {
            animStart = android.os.SystemClock.uptimeMillis();
            invalidate();
        }

        void stopAnimation() {
            animStart = 0;
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            // Box is 95% of screen width and shifted upward from center.
            float size = w * 0.95f;
            float centerY = h * 0.46f;
            box.set((w - size) / 2f, centerY - size / 2f,
                    (w + size) / 2f, centerY + size / 2f);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (box.width() <= 0) return;
            // Dim only the area outside the viewfinder so the box keeps the raw
            // camera brightness, matching Via's light/dark contrast.
            canvas.drawRect(0, 0, getWidth(), box.top, dim);
            canvas.drawRect(0, box.bottom, getWidth(), getHeight(), dim);
            canvas.drawRect(0, box.top, box.left, box.bottom, dim);
            canvas.drawRect(box.right, box.top, getWidth(), box.bottom, dim);
            if (animStart > 0) {
                float t = ((android.os.SystemClock.uptimeMillis() - animStart) % 2000L) / 2000f;
                float y = box.top + t * box.height();
                // Breathing alpha so the scan line pulses like Via's laser.
                int alpha = (int) (60 + 90 * (0.5f + 0.5f * Math.sin(t * 2 * Math.PI)));
                line.setAlpha(alpha);
                canvas.drawRect(box.left + 3, y - 1, box.right - 3, y + 1, line);
                postInvalidateOnAnimation();
            }
        }
    }
}
