package org.telegram.messenger.camera;

/** Decisions shared by the capture screens, independent of the Android camera service. */
final class Camera2Policy {
    private Camera2Policy() {}

    static boolean canProbe(boolean enabled, boolean dual, boolean barcode, String build, String failures) {
        return enabled && !dual && !barcode && !(build + " 2").equals(failures);
    }

    // One failure may be a coincidence. After two the old camera stays until the system is updated
    // or the setting is switched off and on.
    static String afterFailure(String build, String failures) {
        return failures != null && failures.startsWith(build + " ") ? build + " 2" : build + " 1";
    }

    static boolean usable(int stops, float min, float max) {
        return stops >= 2 && min > 0 && min <= 1 && max >= 1 && max > min && max < Float.POSITIVE_INFINITY;
    }

    // Equal distances in the old 0..1 gesture range give equal changes in magnification.
    static float zoom(float min, float max, float position) {
        if (position <= 0) return min;
        if (position >= 1) return max;
        return (float) (min * Math.pow(max / min, position));
    }

    static float position(float min, float max, float zoom) {
        return (float) (Math.log(zoom / min) / Math.log(max / min));
    }

    static int jpegRotation(int sensor, int orientation, boolean front) {
        return (sensor + (front ? -orientation : orientation) + 360) % 360;
    }

    static int displayRotation(int sensor, int display, boolean front) {
        return ((front ? -sensor : sensor) - display + 720) % 360;
    }

    static Size preview(Size[] choices, Size preferred) {
        if (choices == null) return null;
        Size best = null;
        double bestScore = Double.MAX_VALUE;
        for (Size size : choices) {
            if (size.mWidth > 1920 || size.mHeight > 1080) continue;
            if (size.equals(preferred)) return size;
            double aspect = (double) size.mWidth * preferred.mHeight / (size.mHeight * preferred.mWidth);
            double scale = (double) size.mWidth / preferred.mWidth;
            double score = 10 * Math.abs(Math.log(aspect)) + Math.abs(Math.log(scale));
            if (score < bestScore) {
                bestScore = score;
                best = size;
            }
        }
        return best;
    }

    // The photo must show what the preview showed, so its shape matters more than the number of pixels.
    static Size photo(Size[] choices, Size preview) {
        Size result = null;
        if (choices == null || preview == null) return null;
        for (int pass = 0; pass < 2 && result == null; pass++) {
            for (Size size : choices) {
                double aspect = (double) size.mWidth * preview.mHeight / ((double) size.mHeight * preview.mWidth);
                if (pass == 0 && Math.abs(aspect - 1) > .02) continue;
                if (result == null || (long) size.mWidth * size.mHeight > (long) result.mWidth * result.mHeight) {
                    result = size;
                }
            }
        }
        return result;
    }

    // The encoder surface has a fixed size even when a new lens only offers another aspect.
    static void videoViewport(int width, int height, int videoWidth, int videoHeight, int[] viewport) {
        float scale = Math.max((float) videoWidth / width, (float) videoHeight / height);
        viewport[2] = Math.round(width * scale);
        viewport[3] = Math.round(height * scale);
        viewport[0] = (videoWidth - viewport[2]) / 2;
        viewport[1] = (videoHeight - viewport[3]) / 2;
    }

    // CameraView supplies sensor-relative coordinates in [-1000, 1000]. Camera2 meters
    // the field of view after CONTROL_ZOOM_RATIO, but before SCALER_CROP_REGION.
    static int[] metering(int width, int height, Size preview, float cropZoom,
                          int left, int top, int right, int bottom) {
        float scale = Math.min((float) width / preview.mWidth, (float) height / preview.mHeight) / cropZoom;
        float dx = scale * preview.mWidth / 2000, dy = scale * preview.mHeight / 2000;
        int x = Math.max(0, Math.min(width - 1, Math.round(width * .5f + dx * left)));
        int y = Math.max(0, Math.min(height - 1, Math.round(height * .5f + dy * top)));
        return new int[]{x, y,
                Math.max(x + 1, Math.min(width, Math.round(width * .5f + dx * right))),
                Math.max(y + 1, Math.min(height, Math.round(height * .5f + dy * bottom)))};
    }

    /**
     * Video time on the clock of the audio track. Every camera device may count from its own origin, so its first frame
     * is tied to the current moment. The next ones keep the intervals of the sensor, free from the jitter of drawing.
     */
    static final class FrameClock {
        private static final long JUMP_NS = 200_000_000L;
        private boolean started;
        private long offset, last;

        long time(long sensor, long now) {
            long time = now;
            if (sensor != 0) {
                if (!started || Math.abs(now - offset - sensor) > JUMP_NS) offset = now - sensor;
                time = sensor + offset;
            }
            if (started) time = Math.max(time, last + 1_000_000L);
            started = true;
            return last = time;
        }
    }

    static final class FrameTimer {
        static final long TIMEOUT_MS = 3000;
        private long deadline = -1;

        synchronized void start(long now) {
            deadline = now + TIMEOUT_MS;
        }

        synchronized void frame(long now) {
            if (deadline >= 0) start(now);
        }

        synchronized void pause() {
            deadline = -1;
        }

        synchronized long remaining(long now) {
            return deadline < 0 ? -1 : Math.max(0, deadline - now);
        }
    }
}
