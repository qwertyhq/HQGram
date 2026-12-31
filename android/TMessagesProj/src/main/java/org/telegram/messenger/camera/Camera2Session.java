/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

// Adapted for HQGram. See EXTERAGRAM-ADDITIONAL_TERMS.md.
package org.telegram.messenger.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Range;
import android.view.OrientationEventListener;
import android.view.Surface;
import android.view.WindowManager;

import com.radolyn.ayugram.camera.Lenses;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.Utilities;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** One side of CameraView. Switching devices keeps its GL input, recorder and audio track. */
final class Camera2Session {
    interface Listener {
        void onSwitching();
        void onPreview(Size size);
        void onRotationChanged();
        /** @param broken false when the camera was only taken away or is not available now */
        void onFailure(boolean broken);
    }

    // Late onOpened callbacks must still be able to close a device after the view is gone.
    private static final Handler camera = createHandler();

    private static Handler createHandler() {
        HandlerThread thread = new HandlerThread("Camera2Capture");
        thread.start();
        return new Handler(thread.getLooper());
    }

    static void findLenses(boolean front, Utilities.Callback<Lenses> callback) {
        camera.post(() -> {
            Lenses lenses = Lenses.of(ApplicationLoader.applicationContext, front);
            AndroidUtilities.runOnUIThread(() -> callback.run(lenses));
        });
    }

    final Lenses lenses;
    final boolean front;
    final int streamId;
    private final SurfaceTexture texture;
    private final Size preferred;
    private final Listener listener;
    private final OrientationEventListener orientationListener;
    private final Runnable refresh = this::update;
    private final Camera2Policy.FrameTimer timer = new Camera2Policy.FrameTimer();
    private final Runnable checkFrame = this::checkFrame;
    private volatile Device active;
    private volatile boolean closed, failed;
    private volatile float zoom = 1f;
    private volatile int sensorOrientation, displayDegrees, deviceDegrees;
    private volatile String flash = Camera.Parameters.FLASH_MODE_OFF;
    private boolean flipFront = true;
    private boolean recording, paused, flashRequired;

    Camera2Session(boolean front, Lenses lenses, int streamId, SurfaceTexture texture, Size preferred, Listener listener) {
        this.front = front;
        this.lenses = lenses;
        this.streamId = streamId;
        this.texture = texture;
        this.preferred = preferred;
        this.listener = listener;
        displayDegrees = displayDegrees();
        deviceDegrees = (360 - displayDegrees) % 360;
        orientationListener = new OrientationEventListener(ApplicationLoader.applicationContext) {
            @Override public void onOrientationChanged(int orientation) {
                if (closed || orientation == ORIENTATION_UNKNOWN) return;
                int distance = Math.abs(orientation - deviceDegrees);
                if (Math.min(distance, 360 - distance) >= 45 + CameraSession.ORIENTATION_HYSTERESIS) {
                    deviceDegrees = ((orientation + 45) / 90 * 90) % 360;
                }
                if (displayDegrees != displayDegrees()) {
                    updateRotation();
                    listener.onRotationChanged();
                }
            }
        };
    }

    void open(boolean recording) {
        if (orientationListener.canDetectOrientation()) orientationListener.enable();
        camera.post(() -> {
            if (closed) return;
            this.recording = recording;
            watchFrames(true);
            update();
        });
    }

    private static int displayDegrees() {
        WindowManager manager = (WindowManager) ApplicationLoader.applicationContext.getSystemService(Context.WINDOW_SERVICE);
        return manager.getDefaultDisplay().getRotation() * 90;
    }

    void updateRotation() {
        displayDegrees = displayDegrees();
    }

    // SurfaceTexture already carries the sensor transform and the front preview mirror.
    int getWorldAngle() {
        return displayDegrees;
    }

    int getDisplayOrientation() {
        return Camera2Policy.displayRotation(sensorOrientation, displayDegrees, front);
    }

    private int jpegRotation() {
        return Camera2Policy.jpegRotation(sensorOrientation, deviceDegrees, front);
    }

    boolean isSameTakePictureOrientation() {
        int display = getDisplayOrientation();
        return (front ? (360 - display) % 360 : display) == jpegRotation();
    }

    void setFlipFront(boolean flip) {
        flipFront = flip;
    }

    boolean shouldMirrorPhoto() {
        return front && flipFront;
    }

    boolean isInitiated() {
        Device device = active;
        return !closed && !failed && device != null && device.ready && !device.closing;
    }

    float getZoomRatio() {
        return zoom;
    }

    void setZoomRatio(float ratio) {
        if (closed || failed || Float.isNaN(ratio)) return;
        float next = Math.max(lenses.min, Math.min(lenses.max, ratio));
        if (zoom == next) return;
        zoom = next;
        camera.removeCallbacks(refresh);
        camera.post(refresh);
    }

    void setRecordingVideo(boolean recording) {
        camera.post(() -> {
            this.recording = recording;
            update();
        });
    }

    void setPreview(boolean enabled) {
        camera.post(() -> {
            if (closed || failed || paused == !enabled) return;
            paused = !enabled;
            watchFrames(enabled);
            update();
        });
    }

    // Closing one ID and opening another share the same three-second frame deadline.
    private void watchFrames(boolean enabled) {
        camera.removeCallbacks(checkFrame);
        if (enabled) {
            timer.start(SystemClock.uptimeMillis());
            camera.postDelayed(checkFrame, Camera2Policy.FrameTimer.TIMEOUT_MS);
        } else {
            timer.pause();
        }
    }

    private void checkFrame() {
        if (closed || failed) return;
        long wait = timer.remaining(SystemClock.uptimeMillis());
        if (wait == 0) fail(true);
        else if (wait > 0) camera.postDelayed(checkFrame, wait);
    }

    boolean hasFlashModes() {
        Device device = active;
        return device != null && device.hasFlash;
    }

    String getCurrentFlashMode() {
        Device device = active;
        if (device == null || !device.hasFlash || !device.autoFlash && Camera.Parameters.FLASH_MODE_AUTO.equals(flash)) {
            return Camera.Parameters.FLASH_MODE_OFF;
        }
        return flash;
    }

    String getNextFlashMode() {
        Device device = active;
        if (device == null || !device.hasFlash) return Camera.Parameters.FLASH_MODE_OFF;
        if (Camera.Parameters.FLASH_MODE_OFF.equals(getCurrentFlashMode())) return Camera.Parameters.FLASH_MODE_ON;
        if (Camera.Parameters.FLASH_MODE_ON.equals(flash) && device.autoFlash) return Camera.Parameters.FLASH_MODE_AUTO;
        return Camera.Parameters.FLASH_MODE_OFF;
    }

    void setCurrentFlashMode(String mode) {
        flash = mode;
        camera.post(refresh);
    }

    void focusToRect(Rect focus, Rect exposure) {
        camera.post(() -> {
            if (!isInitiated() || paused || active.picture != null) return;
            active.focus(focus, exposure);
        });
    }

    boolean takePicture(Utilities.Callback<byte[]> callback) {
        if (!isInitiated()) return false;
        int orientation = jpegRotation();
        float shutterZoom = zoom;
        String shutterFlash = getCurrentFlashMode();
        Device device = active;
        camera.post(() -> {
            if (device == null || device != active || !isInitiated() || paused || recording || device.picture != null
                    || !device.id.equals(lenses.cameraFor(shutterZoom))) {
                callback.run(null);
                return;
            }
            device.takePicture(orientation, shutterZoom, shutterFlash, callback);
        });
        return true;
    }

    // Called only for an actual image latched by the GL thread, never for a redraw.
    void onFrame(SurfaceTexture source) {
        Device device = active;
        if (source != texture || device == null || !device.streaming || device.closing || closed || failed) return;
        timer.frame(SystemClock.uptimeMillis());
        if (!device.ready) {
            device.ready = true;
            AndroidUtilities.runOnUIThread(() -> {
                if (device == active && isInitiated()) listener.onPreview(device.previewSize);
            });
        }
    }

    void destroy(boolean async, Runnable before, Runnable after) {
        if (closed) return;
        closed = true;
        orientationListener.disable();
        camera.removeCallbacks(refresh);
        CountDownLatch done = new CountDownLatch(1);
        camera.post(() -> {
            try {
                if (before != null) before.run();
            } finally {
                watchFrames(false);
                Device device = active;
                active = null;
                if (device != null) device.close();
                done.countDown();
                if (after != null) {
                    if (device != null && device.awaitingClose && !failed) {
                        device.afterClose = after;
                        // Some HALs omit onClosed. Never block a switch or dual mode indefinitely.
                        camera.postDelayed(device.finishClose, 750);
                    } else {
                        AndroidUtilities.runOnUIThread(after);
                    }
                }
            }
        });
        if (!async && after == null) {
            try {
                done.await(1, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void update() {
        if (closed || failed) return;
        try {
            String id = lenses.cameraFor(zoom);
            Device device = active;
            if (device == null) {
                active = new Device(id);
                active.open();
            } else if (!device.closing && device.picture == null && device.cameraDevice != null) {
                if (!device.id.equals(id)) {
                    if (device.ready) AndroidUtilities.runOnUIThread(() -> {
                        if (!closed && !failed) listener.onSwitching();
                    });
                    device.close();
                    // onClosed will open the latest target, even if a drag crossed several stops.
                } else if (device.session != null) {
                    device.repeat();
                }
            }
        } catch (Exception e) {
            fail(e);
        }
    }

    private void fail(Exception error) {
        boolean lost = error instanceof SecurityException || error instanceof IllegalStateException
                || error instanceof CameraAccessException && ((CameraAccessException) error).getReason() != CameraAccessException.CAMERA_ERROR;
        fail(!lost);
    }

    private void fail(boolean broken) {
        if (closed || failed) return;
        failed = true;
        watchFrames(false);
        Device device = active;
        active = null;
        if (device != null) device.close();
        AndroidUtilities.runOnUIThread(() -> {
            if (!closed) listener.onFailure(broken);
        });
    }

    private static boolean supports(int[] modes, int target) {
        if (modes != null) {
            for (int mode : modes) if (mode == target) return true;
        }
        return false;
    }

    private static void closeSafely(AutoCloseable resource) {
        try {
            if (resource != null) resource.close();
        } catch (Exception ignored) {}
    }

    private static Size[] sizes(android.util.Size[] sizes) {
        if (sizes == null) return null;
        Size[] result = new Size[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            result[i] = new Size(sizes[i].getWidth(), sizes[i].getHeight());
        }
        return result;
    }

    private final class Device extends CameraDevice.StateCallback {
        final String id;
        final Runnable clearFocus = this::clearFocus;
        final Runnable captureStill = this::captureStill;
        final Runnable finishClose = this::finishClose;
        final Runnable photoTimeout = () -> {
            if (current() && this.picture != null) fail(true);
        };

        CameraCharacteristics characteristics;
        CameraDevice cameraDevice;
        CameraCaptureSession session;
        Surface surface;
        ImageReader reader;
        Size previewSize;
        Rect sensor;
        Range<Float> ratioRange;
        float maxCrop = 1;
        Rect focusArea, exposureArea;
        volatile boolean hasFlash, autoFlash;
        volatile boolean closing, streaming, ready;
        boolean awaitingClose;
        Runnable afterClose;
        boolean waitingForAe;
        CaptureRequest precapture, still;
        int orientation;
        float shutterZoom;
        String shutterFlash;
        Utilities.Callback<byte[]> picture;

        Device(String id) {
            this.id = id;
        }

        boolean current() {
            return active == this && !closing && !closed && !failed;
        }

        @SuppressLint("MissingPermission")
        void open() throws CameraAccessException {
            CameraManager manager = (CameraManager) ApplicationLoader.applicationContext.getSystemService(Context.CAMERA_SERVICE);
            characteristics = manager.getCameraCharacteristics(id);
            sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensor = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ratioRange = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            }
            Float max = characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            if (max != null && max > 1) maxCrop = max;
            hasFlash = Boolean.TRUE.equals(characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
            autoFlash = hasFlash && supports(characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES),
                    CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH);
            StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            previewSize = Camera2Policy.preview(sizes(map.getOutputSizes(SurfaceTexture.class)), preferred);
            // The largest regular JPEG stream with the framing of the preview.
            Size jpeg = Camera2Policy.photo(sizes(map.getOutputSizes(ImageFormat.JPEG)), previewSize);
            if (previewSize == null || jpeg == null || sensor == null) {
                fail(true);
                return;
            }
            texture.setDefaultBufferSize(previewSize.mWidth, previewSize.mHeight);
            surface = new Surface(texture);
            reader = ImageReader.newInstance(jpeg.mWidth, jpeg.mHeight, ImageFormat.JPEG, 1);
            reader.setOnImageAvailableListener(this::onImage, camera);
            manager.openCamera(id, this, camera);
            awaitingClose = true;
        }

        @Override public void onOpened(CameraDevice device) {
            if (!current()) {
                closeSafely(device);
                return;
            }
            cameraDevice = device;
            try {
                if (!id.equals(lenses.cameraFor(zoom))) {
                    update();
                    return;
                }
                device.createCaptureSession(Arrays.asList(surface, reader.getSurface()), new CameraCaptureSession.StateCallback() {
                    @Override public void onConfigured(CameraCaptureSession configured) {
                        if (!current()) {
                            closeSafely(configured);
                            return;
                        }
                        session = configured;
                        update();
                    }

                    @Override public void onConfigureFailed(CameraCaptureSession configured) {
                        closeSafely(configured);
                        if (current()) fail(true);
                    }
                }, camera);
            } catch (Exception e) {
                fail(e);
            }
        }

        @Override public void onDisconnected(CameraDevice device) {
            lose(device, false);
        }

        @Override public void onError(CameraDevice device, int error) {
            lose(device, error == ERROR_CAMERA_DEVICE || error == ERROR_CAMERA_SERVICE);
        }

        private void lose(CameraDevice device, boolean broken) {
            if (current()) {
                cameraDevice = device;
                fail(broken);
            } else {
                closeSafely(device);
            }
        }

        @Override public void onClosed(CameraDevice device) {
            awaitingClose = false;
            finishClose();
            if (active != this || closed || failed) return;
            if (!closing) {
                fail(false);
                return;
            }
            active = null;
            update();
        }

        void finishClose() {
            camera.removeCallbacks(finishClose);
            if (afterClose != null) {
                AndroidUtilities.runOnUIThread(afterClose);
                afterClose = null;
            }
        }

        void close() {
            if (closing) return;
            closing = true;
            streaming = false;
            camera.removeCallbacks(clearFocus);
            camera.removeCallbacks(captureStill);
            camera.removeCallbacks(photoTimeout);
            closeSafely(session);
            closeSafely(cameraDevice);
            closeSafely(reader);
            if (surface != null) surface.release();
            finishPicture(null);
        }

        private final CameraCaptureSession.CaptureCallback captureCallback = new CameraCaptureSession.CaptureCallback() {
            @Override public void onCaptureStarted(CameraCaptureSession source, CaptureRequest request, long timestamp, long frameNumber) {
                if (current() && !paused) streaming = true;
            }

            @Override public void onCaptureCompleted(CameraCaptureSession source, CaptureRequest request, TotalCaptureResult result) {
                if (!current()) return;
                Integer state = result.get(CaptureResult.CONTROL_AE_STATE);
                if (!recording && state != null) {
                    flashRequired = state == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED;
                }
                if (waitingForAe && (state == null || state == CaptureResult.CONTROL_AE_STATE_CONVERGED
                        || state == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || state == CaptureResult.CONTROL_AE_STATE_LOCKED)) {
                    captureStill();
                }
            }

            @Override public void onCaptureFailed(CameraCaptureSession source, CaptureRequest request, CaptureFailure failure) {
                // A lost preview frame is normal during a lens change, the watchdog notices a stopped stream.
                if (current() && request == still) {
                    finishPicture(null);
                    update();
                }
            }
        };

        void repeat() throws CameraAccessException {
            if (paused) {
                streaming = false;
                session.stopRepeating();
                return;
            }
            CaptureRequest.Builder request = request(false);
            session.setRepeatingRequest(request.build(), captureCallback, camera);
        }

        private CaptureRequest.Builder request(boolean still) throws CameraAccessException {
            int template = still ? CameraDevice.TEMPLATE_STILL_CAPTURE
                    : recording ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW;
            CaptureRequest.Builder request = cameraDevice.createCaptureRequest(template);
            request.addTarget(still ? reader.getSurface() : surface);
            float ratio = lenses.ratioFor(id, picture == null ? zoom : shutterZoom);
            float cropZoom = 1f;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ratioRange != null) {
                request.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratioRange.clamp(ratio));
            } else {
                cropZoom = Math.min(maxCrop, Math.max(1, ratio));
                int x = Math.round(sensor.width() * (1 - 1 / cropZoom) * .5f);
                int y = Math.round(sensor.height() * (1 - 1 / cropZoom) * .5f);
                request.set(CaptureRequest.SCALER_CROP_REGION, new Rect(x, y, sensor.width() - x, sensor.height() - y));
            }

            int[] focusModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            int continuous = recording ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    : CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE;
            if (focusArea != null && supports(focusModes, CaptureRequest.CONTROL_AF_MODE_AUTO)) {
                request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            } else if (supports(focusModes, continuous)) {
                request.set(CaptureRequest.CONTROL_AF_MODE, continuous);
            }
            if (focusArea != null && hasRegions(CameraCharacteristics.CONTROL_MAX_REGIONS_AF)) {
                request.set(CaptureRequest.CONTROL_AF_REGIONS, regions(focusArea, cropZoom));
            }
            if (exposureArea != null && hasRegions(CameraCharacteristics.CONTROL_MAX_REGIONS_AE)) {
                request.set(CaptureRequest.CONTROL_AE_REGIONS, regions(exposureArea, cropZoom));
            }
            applyFlash(request, still);
            if (recording) {
                if (supports(characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION),
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
                    request.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
                    request.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
                } else if (supports(characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES),
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
                    request.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON);
                }
            }
            return request;
        }

        private void applyFlash(CaptureRequest.Builder request, boolean still) {
            if (!hasFlash) return;
            String flash = picture == null ? Camera2Session.this.flash : shutterFlash;
            boolean on = Camera.Parameters.FLASH_MODE_ON.equals(flash);
            boolean auto = autoFlash && Camera.Parameters.FLASH_MODE_AUTO.equals(flash);
            int ae = CaptureRequest.CONTROL_AE_MODE_ON;
            int mode = CaptureRequest.FLASH_MODE_OFF;
            if (recording) {
                if (on || (auto && flashRequired)) mode = CaptureRequest.FLASH_MODE_TORCH;
            } else if (auto) {
                ae = CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH;
            } else if (on) {
                if (supports(characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES),
                        CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)) {
                    ae = CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH;
                } else if (still) {
                    mode = CaptureRequest.FLASH_MODE_SINGLE;
                }
            }
            request.set(CaptureRequest.CONTROL_AE_MODE, ae);
            request.set(CaptureRequest.FLASH_MODE, mode);
        }

        private boolean hasRegions(CameraCharacteristics.Key<Integer> key) {
            Integer count = characteristics.get(key);
            return count != null && count > 0;
        }

        private MeteringRectangle[] regions(Rect area, float cropZoom) {
            int[] r = Camera2Policy.metering(sensor.width(), sensor.height(), previewSize, cropZoom,
                    area.left, area.top, area.right, area.bottom);
            return new MeteringRectangle[]{new MeteringRectangle(r[0], r[1], r[2] - r[0], r[3] - r[1],
                    MeteringRectangle.METERING_WEIGHT_MAX)};
        }

        void focus(Rect focus, Rect exposure) {
            camera.removeCallbacks(clearFocus);
            try {
                boolean trigger = supports(characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES),
                        CaptureRequest.CONTROL_AF_MODE_AUTO);
                if (trigger) {
                    CaptureRequest.Builder cancel = request(false);
                    cancel.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                    session.capture(cancel.build(), captureCallback, camera);
                }
                focusArea = focus;
                exposureArea = exposure;
                repeat();
                if (trigger) {
                    CaptureRequest.Builder start = request(false);
                    start.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                    session.capture(start.build(), captureCallback, camera);
                }
                camera.postDelayed(clearFocus, 3000);
            } catch (Exception e) {
                fail(e);
            }
        }

        void clearFocus() {
            focusArea = exposureArea = null;
            if (current()) update();
        }

        void takePicture(int orientation, float zoom, String flash, Utilities.Callback<byte[]> callback) {
            this.orientation = orientation;
            shutterZoom = zoom;
            shutterFlash = flash;
            picture = callback;
            camera.postDelayed(photoTimeout, 5000);
            if (!hasFlash || Camera.Parameters.FLASH_MODE_OFF.equals(flash)) {
                captureStill();
                return;
            }
            try {
                CaptureRequest.Builder trigger = request(false);
                trigger.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
                precapture = trigger.build();
                session.capture(precapture, new CameraCaptureSession.CaptureCallback() {
                    @Override public void onCaptureCompleted(CameraCaptureSession source, CaptureRequest request, TotalCaptureResult result) {
                        if (current() && request == precapture) waitingForAe = true;
                    }

                    @Override public void onCaptureFailed(CameraCaptureSession source, CaptureRequest request, CaptureFailure failure) {
                        if (current() && request == precapture) captureStill();
                    }
                }, camera);
                // Some HALs never leave PRECAPTURE. Don't lose the shot in that case.
                camera.postDelayed(captureStill, 1200);
            } catch (Exception e) {
                fail(e);
            }
        }

        void captureStill() {
            camera.removeCallbacks(captureStill);
            precapture = null;
            waitingForAe = false;
            if (!current() || picture == null) return;
            try {
                CaptureRequest.Builder photo = request(true);
                photo.set(CaptureRequest.JPEG_ORIENTATION, orientation);
                photo.set(CaptureRequest.JPEG_QUALITY, (byte) 100);
                photo.set(CaptureRequest.JPEG_THUMBNAIL_QUALITY, (byte) 100);
                still = photo.build();
                session.capture(still, captureCallback, camera);
            } catch (Exception e) {
                fail(e);
            }
        }

        void onImage(ImageReader source) {
            if (!current()) return;
            byte[] data;
            try (Image image = source.acquireNextImage()) {
                if (image == null || picture == null) return;
                ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                data = new byte[buffer.remaining()];
                buffer.get(data);
            } catch (RuntimeException | OutOfMemoryError error) {
                data = null;
            }
            if (data != null && data.length == 0) data = null;
            finishPicture(data);
            update();
        }

        void finishPicture(byte[] data) {
            camera.removeCallbacks(photoTimeout);
            camera.removeCallbacks(captureStill);
            precapture = still = null;
            waitingForAe = false;
            Utilities.Callback<byte[]> callback = picture;
            picture = null;
            if (callback != null) callback.run(data);
        }
    }
}
