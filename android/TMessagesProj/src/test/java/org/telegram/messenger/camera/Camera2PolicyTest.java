package org.telegram.messenger.camera;

import org.junit.Test;

import static org.junit.Assert.*;

public class Camera2PolicyTest {
    @Test public void disabledSettingAlwaysKeepsCamera1() {
        assertFalse(Camera2Policy.canProbe(false, false, false, "build", null));
        assertFalse(Camera2Policy.canProbe(false, false, false, "new", "old"));
    }

    @Test public void dualAndBarcodeStayOnCamera1() {
        assertFalse(Camera2Policy.canProbe(true, true, false, "build", null));
        assertFalse(Camera2Policy.canProbe(true, false, true, "build", null));
    }

    @Test public void onlyTheSecondFailureOnTheSameSystemBuildIsRemembered() {
        assertTrue(Camera2Policy.canProbe(true, false, false, "build", null));
        String once = Camera2Policy.afterFailure("build", null);
        assertTrue(Camera2Policy.canProbe(true, false, false, "build", once));
        String twice = Camera2Policy.afterFailure("build", once);
        assertFalse(Camera2Policy.canProbe(true, false, false, "build", twice));
        assertEquals(twice, Camera2Policy.afterFailure("build", twice));
        assertTrue(Camera2Policy.canProbe(true, false, false, "new", twice));
        assertTrue(Camera2Policy.canProbe(true, false, false, "new", Camera2Policy.afterFailure("new", twice)));
    }

    @Test public void requiresMultipleStopsAndAUsableOneTimesZoom() {
        assertFalse(Camera2Policy.usable(0, 1, 1));
        assertFalse(Camera2Policy.usable(1, 1, 8));
        assertFalse(Camera2Policy.usable(2, 1, 1));
        assertFalse(Camera2Policy.usable(2, 0, 4));
        assertFalse(Camera2Policy.usable(2, Float.NaN, 4));
        assertFalse(Camera2Policy.usable(2, 1, Float.POSITIVE_INFINITY));
        assertFalse(Camera2Policy.usable(2, 2, 8));
        assertFalse(Camera2Policy.usable(2, .5f, .9f));
        assertTrue(Camera2Policy.usable(2, .6f, 1));
        assertTrue(Camera2Policy.usable(2, 1, 8));
    }

    @Test public void pinchCoversUltrawideAndStartsAtMainCamera() {
        assertEquals(.5f, Camera2Policy.zoom(.5f, 8, -1), 0);
        assertEquals(8, Camera2Policy.zoom(.5f, 8, 2), 0);
        assertEquals(.25f, Camera2Policy.position(.5f, 8, 1), .00001f);
        assertEquals(1, Camera2Policy.zoom(.5f, 8, .25f), .00001f);
        assertEquals(0, Camera2Policy.position(1, 4, 1), 0);
        for (float ratio : new float[]{.6f, 1, 1.7f, 3, 5, 10}) {
            float position = Camera2Policy.position(.6f, 10, ratio);
            assertEquals(ratio, Camera2Policy.zoom(.6f, 10, position), .00001f);
        }
    }

    @Test public void frontJpegAndMirroredPreviewHaveDifferentRotations() {
        assertEquals(90, Camera2Policy.jpegRotation(90, 0, false));
        assertEquals(270, Camera2Policy.jpegRotation(270, 0, true));
        assertEquals(90, Camera2Policy.displayRotation(270, 0, true));
        assertEquals(180, Camera2Policy.jpegRotation(270, 90, true));
        assertEquals(0, Camera2Policy.jpegRotation(90, 270, false));
        assertEquals(0, Camera2Policy.displayRotation(90, 90, false));
        assertEquals(270, Camera2Policy.displayRotation(0, 90, false));
        assertEquals(180, Camera2Policy.displayRotation(270, 270, true));
    }

    @Test public void previewAndPhotoKeepTheSameFraming() {
        Size hd = new Size(1280, 720);
        Size fullHd = new Size(1920, 1080);
        Size fullSensor = new Size(4032, 3024);
        Size[] choices = {new Size(1280, 960), new Size(3840, 2160), fullHd, fullSensor};
        assertEquals(fullHd, Camera2Policy.preview(choices, hd));
        assertEquals(hd, Camera2Policy.preview(new Size[]{fullHd, hd}, hd));
        assertEquals(new Size(3840, 2160), Camera2Policy.photo(choices, hd));
        assertEquals(new Size(4000, 2252), Camera2Policy.photo(new Size[]{fullSensor, new Size(4000, 2252), fullHd}, hd));
        assertEquals(fullSensor, Camera2Policy.photo(new Size[]{new Size(640, 480), fullSensor}, hd));
        assertNull(Camera2Policy.preview(new Size[0], hd));
        assertNull(Camera2Policy.photo(null, hd));
        assertNull(Camera2Policy.photo(choices, null));
    }

    @Test public void differentLensAspectFillsTheSameRecordingWithoutStretching() {
        int[] viewport = new int[4];
        Camera2Policy.videoViewport(1920, 1080, 1280, 720, viewport);
        assertArrayEquals(new int[]{0, 0, 1280, 720}, viewport);
        Camera2Policy.videoViewport(1440, 1080, 1280, 720, viewport);
        assertArrayEquals(new int[]{0, -120, 1280, 960}, viewport);
        Camera2Policy.videoViewport(1080, 1440, 720, 1280, viewport);
        assertArrayEquals(new int[]{-120, 0, 960, 1280}, viewport);
        Camera2Policy.videoViewport(720, 1280, 1080, 1440, viewport);
        assertArrayEquals(new int[]{0, -240, 1080, 1920}, viewport);
    }

    @Test public void focusAccountsForPreviewAspectAndDigitalCrop() {
        Size preview = new Size(1280, 720);
        assertArrayEquals(new int[]{0, 375, 4000, 2625},
                Camera2Policy.metering(4000, 3000, preview, 1, -1000, -1000, 1000, 1000));
        assertArrayEquals(new int[]{1900, 1444, 2100, 1556},
                Camera2Policy.metering(4000, 3000, preview, 2, -100, -100, 100, 100));
        assertArrayEquals(new int[]{0, 0, 1, 1},
                Camera2Policy.metering(4000, 3000, new Size(4, 3), 1, -1500, -1500, -1000, -1000));
        assertArrayEquals(new int[]{500, 0, 3500, 3000},
                Camera2Policy.metering(4000, 3000, new Size(1, 1), 1, -1000, -1000, 1000, 1000));
    }

    @Test public void frameTimeoutIsRearmedByRealFramesAndSuspendedForPhotoViewer() {
        Camera2Policy.FrameTimer timer = new Camera2Policy.FrameTimer();
        timer.start(100);
        assertEquals(1, timer.remaining(3099));
        assertEquals(0, timer.remaining(3100));
        timer.start(4000);
        timer.frame(5020);
        assertEquals(1020, timer.remaining(7000));
        timer.pause();
        timer.frame(7050);
        assertEquals(-1, timer.remaining(20000));
        timer.start(20000);
        assertEquals(0, timer.remaining(23000));
    }

    @Test public void videoTimeKeepsSensorIntervalsAndSurvivesAChangeOfClock() {
        long ms = 1_000_000, start = 5_000 * ms;
        Camera2Policy.FrameClock clock = new Camera2Policy.FrameClock();
        assertEquals(start, clock.time(100 * ms, start));
        assertEquals(start + 33 * ms, clock.time(133 * ms, start + 47 * ms));
        assertEquals(start + 66 * ms, clock.time(166 * ms, start + 61 * ms));
        // Another lens counts from its own origin: the pause of the change stays in the video.
        long opened = start + 400 * ms;
        assertEquals(opened, clock.time(90_000 * ms, opened));
        assertEquals(opened + 33 * ms, clock.time(90_033 * ms, opened + 50 * ms));
        // Time never goes back, even without a timestamp or with a repeated one.
        assertEquals(opened + 40 * ms, clock.time(0, opened + 40 * ms));
        assertEquals(opened + 41 * ms, clock.time(90_033 * ms, opened + 70 * ms));
    }
}
