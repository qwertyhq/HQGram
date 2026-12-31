package org.telegram.messenger.camera;

import androidx.annotation.Nullable;

import java.util.concurrent.CountDownLatch;

public class CameraSessionWrapper {
    public CameraSession camera1Session;
    Camera2Session camera2Session;

    public boolean isInitiated() {
        if (camera2Session != null) return camera2Session.isInitiated();
        return camera1Session != null && camera1Session.isInitied();
    }

    public int getWorldAngle() {
        if (camera2Session != null) return camera2Session.getWorldAngle();
        return camera1Session != null ? camera1Session.getWorldAngle() : 0;
    }

    public int getCurrentOrientation() {
        if (camera2Session != null) return camera2Session.getDisplayOrientation();
        return camera1Session != null ? camera1Session.getCurrentOrientation() : 0;
    }

    public int getDisplayOrientation() {
        if (camera2Session != null) return camera2Session.getDisplayOrientation();
        return camera1Session != null ? camera1Session.getDisplayOrientation() : 0;
    }

    boolean swapPreviewDimensions() {
        return camera2Session != null ? getDisplayOrientation() % 180 == 90 : getWorldAngle() % 180 == 0;
    }

    @Deprecated
    public int getCameraId() {
        // GL only needs a non-negative stream token. Camera2 IDs may be non-numeric.
        if (camera2Session != null) return Integer.MAX_VALUE - camera2Session.streamId;
        return camera1Session != null ? camera1Session.cameraInfo.cameraId : 0;
    }

    public void stopVideoRecording() {
        if (camera2Session != null) {
            camera2Session.setRecordingVideo(false);
        } else if (camera1Session != null) {
            CameraController.getInstance().threadPool.execute(camera1Session::stopVideoRecording);
        }
    }

    public void setOptimizeForBarcode(boolean optimize) {
        if (camera1Session != null) {
            camera1Session.setOptimizeForBarcode(optimize);
        }
    }

    public void setCurrentFlashMode(String flashMode) {
        if (camera2Session != null) {
            camera2Session.setCurrentFlashMode(flashMode);
        } else if (camera1Session != null) {
            camera1Session.setCurrentFlashMode(flashMode);
        }
    }

    public String getCurrentFlashMode() {
        if (camera2Session != null) return camera2Session.getCurrentFlashMode();
        return camera1Session != null ? camera1Session.getCurrentFlashMode() : null;
    }

    public String getNextFlashMode() {
        if (camera2Session != null) return camera2Session.getNextFlashMode();
        return camera1Session != null ? camera1Session.getNextFlashMode() : null;
    }

    public boolean hasFlashModes() {
        if (camera2Session != null) return camera2Session.hasFlashModes();
        return camera1Session != null && !camera1Session.availableFlashModes.isEmpty();
    }

    public void setFlipFront(boolean flip) {
        if (camera2Session != null) {
            camera2Session.setFlipFront(flip);
        } else if (camera1Session != null) {
            camera1Session.setFlipFront(flip);
        }
    }

    public boolean isSameTakePictureOrientation() {
        if (camera2Session != null) return camera2Session.isSameTakePictureOrientation();
        return camera1Session == null || camera1Session.isSameTakePictureOrientation();
    }

    public void updateRotation() {
        if (camera2Session != null) {
            camera2Session.updateRotation();
        } else if (camera1Session != null) {
            camera1Session.updateRotation();
        }
    }

    public void setZoom(float zoom) {
        if (camera2Session != null) {
            camera2Session.setZoomRatio(Camera2Policy.zoom(camera2Session.lenses.min, camera2Session.lenses.max, zoom));
        } else if (camera1Session != null) {
            camera1Session.setZoom(zoom);
        }
    }

    public void focusToRect(android.graphics.Rect focusRect, android.graphics.Rect meteringRect) {
        if (camera2Session != null) {
            camera2Session.focusToRect(focusRect, meteringRect);
        } else if (camera1Session != null) {
            camera1Session.focusToRect(focusRect, meteringRect);
        }
    }

    public void destroy(boolean async, Runnable before, Runnable after) {
        if (camera2Session != null) {
            camera2Session.destroy(async, before, after);
        } else if (camera1Session != null) {
            CameraController.getInstance().close(camera1Session, !async ? new CountDownLatch(1) : null, before, after);
        }
    }

    public Object getObject() {
        return camera2Session != null ? camera2Session : camera1Session;
    }

    public static CameraSessionWrapper of(CameraSession session) {
        CameraSessionWrapper wrapper = new CameraSessionWrapper();
        wrapper.camera1Session = session;
        return wrapper;
    }

    static CameraSessionWrapper of(Camera2Session session) {
        CameraSessionWrapper wrapper = new CameraSessionWrapper();
        wrapper.camera2Session = session;
        return wrapper;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (obj instanceof CameraSession || obj instanceof Camera2Session) {
            return obj == getObject();
        } else if (obj instanceof CameraSessionWrapper) {
            CameraSessionWrapper wrapper = (CameraSessionWrapper) obj;
            return wrapper == this || wrapper.getObject() == getObject();
        }
        return false;
    }
}
