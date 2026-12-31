/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.radolyn.ayugram.camera;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Build;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import org.telegram.utils.settings.SharedSettings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

import static android.hardware.camera2.CameraCharacteristics.*;

/** One zoom scale for all the public cameras on one side of the device. */
public final class Lenses {
    public static final class Stop {
        public final float zoom;
        public final String cameraId;
        public final boolean optical;
        private final Camera camera;
        private final float scale;

        private Stop(float zoom, Camera camera, float scale, boolean optical) {
            this.zoom = zoom;
            this.cameraId = camera.id;
            this.optical = optical;
            this.camera = camera;
            this.scale = scale;
        }
    }

    static final class Camera {
        final String id;
        final float equivalent, min, max;
        final boolean autoFocus, flash;
        final ArrayList<Camera> physical = new ArrayList<>();

        Camera(String id, float focal, float sensor, float min, float max, boolean autoFocus, boolean flash) {
            this.id = id;
            this.equivalent = focal > 0 && sensor > 0 ? focal / sensor : 0;
            this.min = min;
            this.max = max;
            this.autoFocus = autoFocus;
            this.flash = flash;
        }

        boolean valid() {
            return id != null && !id.isEmpty() && equivalent > 0 && equivalent < Float.POSITIVE_INFINITY
                    && min > 0 && min <= 1 && max >= 1 && max < Float.POSITIVE_INFINITY;
        }

        int priority(boolean front) {
            return (min < 1 || physical.size() > 1 ? 4 : 0)
                    + (!front && flash ? 2 : 0) + (!front && autoFocus ? 1 : 0);
        }
    }

    private static final Lenses EMPTY = new Lenses(new Stop[0], 1, 1);
    private static final Cache CACHE = new Cache();
    public final Stop[] stops;
    public final float min, max;

    private Lenses(Stop[] stops, float min, float max) {
        this.stops = stops;
        this.min = min;
        this.max = max;
    }

    interface Source {
        Lenses read() throws Exception;

        /** Folding a device or plugging in a camera changes the list of ids. */
        default Object key() throws Exception {
            return "";
        }
    }

    static final class Cache {
        private final Lenses[] sides = new Lenses[2];
        private final Object[] keys = new Object[2];

        synchronized Lenses get(boolean enabled, boolean front, Source source) {
            if (!enabled) return EMPTY;
            int side = front ? 1 : 0;
            try {
                Object key = source.key();
                if (sides[side] == null || !key.equals(keys[side])) {
                    sides[side] = source.read();
                    keys[side] = key;
                }
                return sides[side];
            } catch (Exception ignored) {
                // A temporary camera service failure should not disable lenses for the whole process.
                return EMPTY;
            }
        }
    }

    /** Call on the camera thread. Check the switch before using even a warm cache. */
    public static Lenses of(Context context, boolean front) {
        if (context == null) return EMPTY;
        try {
            return CACHE.get(SharedSettings.cameraLenses.get(), front, new Source() {
                @Override public Lenses read() throws CameraAccessException {
                    return Lenses.read(context, front);
                }

                @Override public Object key() throws CameraAccessException {
                    return Arrays.asList(((CameraManager) context.getSystemService(Context.CAMERA_SERVICE)).getCameraIdList());
                }
            });
        } catch (RuntimeException | LinkageError ignored) {
            return EMPTY;
        }
    }

    private static Lenses read(Context context, boolean front) throws CameraAccessException {
        CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        int facing = front ? LENS_FACING_FRONT : LENS_FACING_BACK;
        ArrayList<Camera> cameras = new ArrayList<>();
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            if (!Integer.valueOf(facing).equals(c.get(LENS_FACING))) continue;
            Camera camera = describe(id, c);
            if (camera == null) continue;
            StreamConfigurationMap map = c.get(SCALER_STREAM_CONFIGURATION_MAP);
            Size[] sizes = map == null ? null : map.getOutputSizes(SurfaceTexture.class);
            if (sizes == null || sizes.length == 0) continue;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && c.get(CONTROL_ZOOM_RATIO_RANGE) != null) {
                // Physical ids supply metadata only. Only public ids can ever be opened.
                for (String child : c.getPhysicalCameraIds()) {
                    Camera sensor = describe(child, manager.getCameraCharacteristics(child));
                    if (sensor != null) camera.physical.add(sensor);
                }
            }
            cameras.add(camera);
        }
        boolean foldable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE);
        return forDevice(front, foldable, cameras.toArray(new Camera[0]));
    }

    /** The cover and inner selfie cameras of a foldable look from different screens, they are not two lenses. */
    static Lenses forDevice(boolean front, boolean foldable, Camera... cameras) {
        return from(front, front && foldable && cameras.length > 1 ? new Camera[]{cameras[0]} : cameras);
    }

    private static Camera describe(String id, CameraCharacteristics c) {
        if (!isColorCamera(c.get(REQUEST_AVAILABLE_CAPABILITIES), c.get(SENSOR_INFO_COLOR_FILTER_ARRANGEMENT))) {
            return null;
        }
        float[] focals = c.get(LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        SizeF size = c.get(SENSOR_INFO_PHYSICAL_SIZE);
        if (focals == null || focals.length == 0 || size == null) return null;
        // Adapted from exteraGram CameraLensStops. Account for inactive sensor borders.
        Rect active = c.get(SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        Size pixels = c.get(SENSOR_INFO_PIXEL_ARRAY_SIZE);
        float width = size.getWidth(), height = size.getHeight();
        if (active != null && pixels != null) {
            width *= (float) active.width() / pixels.getWidth();
            height *= (float) active.height() / pixels.getHeight();
        }
        Range<Float> range = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? c.get(CONTROL_ZOOM_RATIO_RANGE) : null;
        Float digital = c.get(SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        int[] modes = c.get(CONTROL_AF_AVAILABLE_MODES);
        boolean autoFocus = false;
        if (modes != null) {
            for (int mode : modes) {
                if (mode == CONTROL_AF_MODE_AUTO || mode == CONTROL_AF_MODE_CONTINUOUS_VIDEO
                        || mode == CONTROL_AF_MODE_CONTINUOUS_PICTURE) autoFocus = true;
            }
        }
        Camera camera = new Camera(id, focals[0], Math.min(width, height),
                range == null ? 1 : range.getLower(),
                range != null ? range.getUpper() : digital == null ? 1 : digital,
                autoFocus, Boolean.TRUE.equals(c.get(FLASH_INFO_AVAILABLE)));
        return camera.valid() ? camera : null;
    }

    static boolean isColorCamera(int[] capabilities, Integer filter) {
        if (capabilities == null || filter != null && (filter == SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_MONO
                || filter == SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_NIR)) return false;
        boolean compatible = false;
        for (int capability : capabilities) {
            if (capability == REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME) return false;
            if (capability == REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) compatible = true;
        }
        // Depth-only devices lack BACKWARD_COMPATIBLE. Color cameras may also provide depth.
        return compatible;
    }

    static Lenses from(boolean front, Camera... cameras) {
        Camera main = null;
        for (Camera camera : cameras) {
            if (camera == null || !camera.valid()) continue;
            if (main == null || camera.priority(front) > main.priority(front)) main = camera;
        }
        if (main == null) return EMPTY;
        ArrayList<Stop> stops = new ArrayList<>();
        stops.add(new Stop(1, main, 1, true));

        float reference = main.equivalent;
        Camera widest = null;
        for (Camera lens : main.physical) {
            if (lens.valid() && (widest == null || lens.equivalent < widest.equivalent)) widest = lens;
        }
        // Some logical cameras report their shortest focal length at index zero, even at 1×.
        if (widest != null && main.min < 1) {
            float expected = widest.equivalent / main.min;
            float distance = .30f;
            for (Camera lens : main.physical) {
                if (lens == widest || !lens.valid()) continue;
                float difference = Math.abs(lens.equivalent / expected - 1);
                if (difference < distance) {
                    reference = lens.equivalent;
                    distance = difference;
                }
            }
        }
        // The advertised minimum includes the HAL's crop. Do not also offer the raw sensor.
        boolean usesWidest = main.min < 1 && widest != null && widest.equivalent / reference < .95f;
        if (main.min < 1) add(stops, new Stop(main.min, main, 1, usesWidest));
        for (Camera lens : main.physical) {
            if (!lens.valid()) continue;
            float zoom = lens.equivalent / reference;
            if (usesWidest && lens == widest) continue;
            if (zoom < main.min || zoom > main.max || !front && !lens.autoFocus && zoom > 1) continue;
            add(stops, new Stop(zoom, main, 1, true));
        }
        for (Camera camera : cameras) {
            if (camera == null || camera == main || !camera.valid()) continue;
            if (usesWidest && (camera.id.equals(widest.id)
                    || sameView(camera.equivalent, widest.equivalent))) continue;
            float scale = camera.equivalent / reference;
            // Camera2 has no macro flag. Keep fixed-focus ultrawides and selfie cameras.
            if (!front && !camera.autoFocus && scale > 1) continue;
            if (!(scale > 0 && scale * camera.max < Float.POSITIVE_INFINITY)) continue;
            add(stops, new Stop(scale, camera, scale, true));
        }
        Collections.sort(stops, (a, b) -> Float.compare(a.zoom, b.zoom));
        float max = main.max;
        for (Stop stop : stops) max = Math.max(max, stop.scale * stop.camera.max);
        return new Lenses(stops.toArray(new Stop[0]), stops.get(0).zoom, max);
    }

    private static boolean sameView(float first, float second) {
        return Math.abs(first / second - 1) < .06f;
    }

    private static void add(ArrayList<Stop> stops, Stop next) {
        for (Stop stop : stops) {
            if (sameView(next.zoom, stop.zoom)) return;
        }
        stops.add(next);
    }

    public String cameraFor(float zoom) {
        if (stops.length == 0) return null;
        zoom = clamp(zoom, min, max);
        Stop nearest = null;
        for (int i = stops.length - 1; i >= 0; i--) {
            Stop stop = stops[i];
            if (stop.zoom > zoom) continue;
            if (zoom <= stop.scale * stop.camera.max) return stop.cameraId;
            if (nearest == null) nearest = stop;
        }
        return nearest == null ? stops[0].cameraId : nearest.cameraId;
    }

    public float ratioFor(String cameraId, float zoom) {
        for (Stop stop : stops) {
            if (stop.cameraId.equals(cameraId)) {
                return clamp(zoom / stop.scale, stop.camera.min, stop.camera.max);
            }
        }
        return 1f;
    }

    private static float clamp(float value, float min, float max) {
        return Float.isNaN(value) ? 1 : Math.max(min, Math.min(max, value));
    }
}
