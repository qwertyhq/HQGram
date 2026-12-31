package com.radolyn.ayugram.camera;

import static android.hardware.camera2.CameraMetadata.*;
import static org.junit.Assert.*;

import com.radolyn.ayugram.camera.Lenses.Camera;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

public class LensesTest {
    private static final float DELTA = 0.0001f;

    private static Camera main() {
        return new Camera("0", 5, 5, 1, 8, true, true);
    }

    private static Camera wide() {
        return new Camera("2", 1.8f, 3, 1, 4, false, false);
    }

    private static Camera tele() {
        return new Camera("3", 9, 3, 1, 4, true, false);
    }

    public static Lenses separateCameras() {
        return Lenses.from(false, wide(), main(), tele());
    }

    public static Lenses frontWideMode() {
        return Lenses.from(true, new Camera("1", 3, 4, .8f, 1, false, false));
    }

    public static Lenses disabled() {
        return new Lenses.Cache().get(false, false, LensesTest::separateCameras);
    }

    private static void assertStops(Lenses lenses, float... zooms) {
        assertEquals(zooms.length, lenses.stops.length);
        for (int i = 0; i < zooms.length; i++) {
            Lenses.Stop stop = lenses.stops[i];
            assertEquals(zooms[i], stop.zoom, DELTA);
            assertEquals(stop.cameraId, lenses.cameraFor(stop.zoom));
        }
    }

    @Test public void logicalCameraKeepsItsIdAndAcceptsZoomOut() {
        Camera logical = new Camera("0", 5, 5, .6f, 10, true, true);
        logical.physical.add(tele());
        logical.physical.add(wide());
        logical.physical.add(new Camera("4", 5, 5, 1, 1, true, false));
        Lenses lenses = Lenses.from(false, logical, wide(), tele());
        assertStops(lenses, .6f, 1, 3);
        assertEquals(.6f, lenses.min, DELTA);
        assertEquals(10, lenses.max, DELTA);
        for (Lenses.Stop stop : lenses.stops) {
            assertEquals("0", stop.cameraId);
            assertTrue(stop.optical);
        }
        for (float zoom : new float[]{.6f, .9f, 1, 2.99f, 3, 5.2f, 10}) {
            assertEquals("0", lenses.cameraFor(zoom));
            assertEquals(zoom, lenses.ratioFor("0", zoom), DELTA);
        }
    }

    @Test public void logicalReportingTheWidestFocalLengthStillHasAOneTimesMainLens() {
        Camera logical = new Camera("0", 1.8f, 3, .6f, 10, true, true);
        logical.physical.add(wide());
        logical.physical.add(main());
        logical.physical.add(tele());
        assertStops(Lenses.from(false, logical), .6f, 1, 3);
    }

    @Test public void publicCopyOfLogicalWideIsNotASecondButtonEvenWithADifferentCrop() {
        Camera logical = new Camera("0", 5, 5, .6f, 10, true, true);
        Camera ultra = new Camera("2", 1.5f, 3, 1, 4, false, false);
        logical.physical.add(ultra);
        logical.physical.add(main());
        Lenses lenses = Lenses.from(false, logical, ultra);
        assertStops(lenses, .6f, 1);
        assertEquals("0", lenses.cameraFor(.6f));
    }

    @Test public void logicalCameraReportingCroppedUltrawideStillUsesMainForTeleRatios() {
        Camera logical = new Camera("0", 1.5f, 3, .6f, 10, true, true);
        logical.physical.add(new Camera("2", 1.5f, 3, 1, 4, false, false));
        logical.physical.add(main());
        logical.physical.add(tele());
        Lenses lenses = Lenses.from(false, logical);
        assertStops(lenses, .6f, 1, 3);
        assertTrue(lenses.stops[0].optical);
    }

    @Test public void differingLogicalCropAndAnAliasOfTheWideSensorDoNotAddDuplicates() {
        Camera logical = new Camera("0", 4.55f, 5, .6f, 10, true, true);
        logical.physical.add(new Camera("2", 1.5f, 3, 1, 4, false, false));
        logical.physical.add(new Camera("4", 5, 5, 1, 8, true, false));
        logical.physical.add(tele());
        Camera wideAlias = new Camera("5", 1.5f, 3, 1, 4, false, false);
        Lenses lenses = Lenses.from(false, logical, wideAlias);
        assertStops(lenses, .6f, 1, 3);
        for (Lenses.Stop stop : lenses.stops) assertEquals("0", stop.cameraId);
    }

    @Test public void logicalWideAndSeparateTeleShareOneScale() {
        Camera logical = new Camera("0", 5, 5, .6f, 10, true, true);
        logical.physical.add(wide());
        logical.physical.add(main());
        Lenses lenses = Lenses.from(false, logical, tele());
        assertStops(lenses, .6f, 1, 3);
        assertEquals("0", lenses.cameraFor(.75f));
        assertEquals(.75f, lenses.ratioFor("0", .75f), DELTA);
        assertEquals("3", lenses.cameraFor(3));
        assertEquals(2, lenses.ratioFor("3", 6), DELTA);
    }

    @Test public void publicSensorsOutsideTheLogicalRangeStillOpenDirectly() {
        Camera logical = new Camera("0", 5, 5, 1, 2, true, true);
        logical.physical.add(wide());
        logical.physical.add(main());
        logical.physical.add(tele());
        Lenses lenses = Lenses.from(false, logical, wide(), tele());
        assertStops(lenses, .6f, 1, 3);
        assertEquals("2", lenses.cameraFor(.6f));
        assertEquals("0", lenses.cameraFor(1));
        assertEquals("3", lenses.cameraFor(3));
    }

    @Test public void separateCamerasUseEquivalentFocalLengthAtBothBoundaries() {
        Lenses lenses = separateCameras();
        assertStops(lenses, .6f, 1, 3);
        assertEquals(.6f, lenses.min, DELTA);
        assertEquals(12, lenses.max, DELTA);
        assertEquals("2", lenses.cameraFor(.75f));
        assertEquals(1.25f, lenses.ratioFor("2", .75f), DELTA);
        assertEquals("0", lenses.cameraFor(1));
        assertEquals("2", lenses.cameraFor(Math.nextDown(1f)));
        assertEquals("0", lenses.cameraFor(Math.nextDown(3f)));
        assertEquals("3", lenses.cameraFor(3));
        assertEquals(2, lenses.ratioFor("3", 6), DELTA);
        assertEquals(1, lenses.ratioFor("3", .5f), DELTA);
        assertEquals(4, lenses.ratioFor("3", 100), DELTA);
        for (float boundary : new float[]{1, 3}) {
            String before = lenses.cameraFor(boundary - .001f);
            String after = lenses.cameraFor(boundary);
            assertNotEquals(before, after);
            assertEquals(boundary, lenses.ratioFor(before, boundary) * (boundary == 1 ? .6f : 1), DELTA);
            assertEquals(1, lenses.ratioFor(after, boundary), DELTA);
        }
    }

    @Test public void oneCameraWithDigitalZoomDoesNotInventButtons() {
        Lenses lenses = Lenses.from(false, main());
        assertStops(lenses, 1);
        assertEquals("0", lenses.cameraFor(6));
        assertEquals(6, lenses.ratioFor("0", 6), DELTA);
    }

    @Test public void ignoresDepthInfraredMonoFixedMacroAndDuplicates() {
        int compatible = REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE;
        int depth = REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT;
        assertFalse(Lenses.isColorCamera(null, null));
        assertFalse(Lenses.isColorCamera(new int[]{depth}, null));
        assertFalse(Lenses.isColorCamera(new int[]{compatible, REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME}, null));
        assertFalse(Lenses.isColorCamera(new int[]{compatible}, SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_NIR));
        assertFalse(Lenses.isColorCamera(new int[]{compatible}, SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_MONO));
        assertTrue(Lenses.isColorCamera(new int[]{compatible, depth}, SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB));
        Camera macro = new Camera("5", 3, 2, 1, 1, false, false);
        Camera duplicate = new Camera("6", 4.9f, 5, 1, 8, true, false);
        Lenses lenses = Lenses.from(false, main(), macro, duplicate, wide());
        assertStops(lenses, .6f, 1);
        assertEquals("0", lenses.cameraFor(1));
    }

    @Test public void frontWideModeWithoutPhysicalIdsUsesTheAdvertisedMinimum() {
        Lenses lenses = frontWideMode();
        assertStops(lenses, .8f, 1);
        assertFalse(lenses.stops[0].optical);
        assertEquals("1", lenses.cameraFor(.8f));
        assertEquals(.8f, lenses.ratioFor("1", .8f), DELTA);
    }

    @Test public void badCharacteristicsDoNotProduceInvalidRatios() {
        Lenses empty = Lenses.from(false, null,
                new Camera("bad", Float.NaN, 1, 1, 4, true, true),
                new Camera("zero", 3, 0, 1, 4, true, true),
                new Camera("inf", 3, 1, 1, Float.POSITIVE_INFINITY, true, true),
                new Camera("badRange", 3, 1, 2, 1, true, true));
        assertStops(empty);
        assertNull(empty.cameraFor(1));
        assertEquals(1, empty.ratioFor(null, Float.NaN), DELTA);
        assertEquals(1, empty.min, DELTA);
        assertEquals(1, empty.max, DELTA);
        Lenses lenses = Lenses.from(false, main(), tele());
        assertEquals("0", lenses.cameraFor(Float.NaN));
        assertEquals(1, lenses.ratioFor("0", Float.NaN), DELTA);
        assertEquals(1, lenses.ratioFor("missing", 3), DELTA);
    }

    @Test public void disabledSettingBypassesDiscoveryEvenWithWarmCache() {
        Lenses.Cache cache = new Lenses.Cache();
        AtomicInteger reads = new AtomicInteger();
        Lenses.Source read = () -> {
            reads.incrementAndGet();
            return Lenses.from(false, main(), wide(), tele());
        };
        assertStops(cache.get(false, false, read));
        assertEquals(0, reads.get());
        Lenses back = cache.get(true, false, read);
        assertStops(back, .6f, 1, 3);
        assertStops(cache.get(false, false, read));
        assertSame(back, cache.get(true, false, read));
        assertEquals(1, reads.get());
        assertStops(cache.get(true, true, () -> { throw new SecurityException(); }));
        assertStops(cache.get(true, true, () -> Lenses.from(true, main())), 1);
    }

    @Test public void selfieCamerasOfAFoldableAreNotLenses() {
        Camera inner = new Camera("1", 2.4f, 3, 1, 4, false, false);
        Camera cover = new Camera("3", 3, 3, 1, 4, false, false);
        assertStops(Lenses.forDevice(true, true, inner, cover), 1);
        assertEquals("1", Lenses.forDevice(true, true, inner, cover).cameraFor(1));
        assertEquals(2, Lenses.forDevice(true, false, inner, cover).stops.length);
        assertStops(Lenses.forDevice(false, true, wide(), main(), tele()), .6f, 1, 3);
        assertStops(Lenses.forDevice(true, true));
    }

    @Test public void aNewListOfCamerasIsReadAgain() {
        Lenses.Cache cache = new Lenses.Cache();
        Object[] key = {"0,1"};
        Lenses.Source source = new Lenses.Source() {
            @Override public Lenses read() { return separateCameras(); }
            @Override public Object key() { return key[0]; }
        };
        Lenses first = cache.get(true, false, source);
        assertSame(first, cache.get(true, false, source));
        key[0] = "0,1,3";
        assertNotSame(first, cache.get(true, false, source));
    }
}
