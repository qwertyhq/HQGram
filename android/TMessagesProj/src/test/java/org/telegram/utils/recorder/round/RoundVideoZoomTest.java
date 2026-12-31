package org.telegram.utils.recorder.round;

import com.radolyn.ayugram.camera.LensesTest;

import org.junit.Test;
import org.telegram.utils.recorder.round.RoundVideoCameraController.Zoom;

import static org.junit.Assert.*;
import static org.telegram.utils.recorder.round.RoundVideoCameraController.ZoomAction.*;

public class RoundVideoZoomTest {
    private static final float DELTA = .00001f;

    @Test public void disabledSettingRestoresOriginalOneToFourZoomAndCameraSelection() {
        Zoom zoom = new Zoom(LensesTest.disabled(), 12);
        assertNull(zoom.lenses);
        assertNull(zoom.cameraFor(1));
        assertEquals(1, zoom.ratio(0), DELTA);
        assertEquals(2.5f, zoom.ratio(.5f), DELTA);
        assertEquals(4, zoom.ratio(1), DELTA);
        assertEquals(0, zoom.progress(1), DELTA);
        assertEquals(SUBMIT, zoom.action("7", 1f, true, false));
        assertEquals(CLOSE_STANDBY, zoom.action("7", 1.1f, true, false));
        assertEquals(SUBMIT, zoom.action("7", 2f, false, false));
    }

    @Test public void normalizedZeroIsWideButResetIsExactlyOne() {
        Zoom zoom = new Zoom(LensesTest.separateCameras(), 4);
        assertEquals(.6f, zoom.ratio(0), DELTA);
        assertEquals(12, zoom.ratio(1), DELTA);
        assertEquals(1, zoom.ratio(zoom.progress(1)), 0);
        assertEquals(3, zoom.ratio(zoom.progress(3)), 0);
        assertEquals("0", zoom.cameraFor(zoom.ratio(zoom.progress(1))));
        assertEquals("3", zoom.cameraFor(zoom.ratio(zoom.progress(3))));
    }

    @Test public void normalizedDragDoesNotOpenTheNextCameraBeforeItsBoundary() {
        Zoom zoom = new Zoom(LensesTest.separateCameras(), 4);
        assertEquals("2", zoom.cameraFor(zoom.ratio(zoom.progress(.999995f))));
        assertEquals("0", zoom.cameraFor(zoom.ratio(zoom.progress(2.999995f))));
    }

    @Test public void oneTimesTapAndZoomOutWaitForTheStandbyToActuallyClose() {
        Zoom zoom = new Zoom(LensesTest.separateCameras(), 4);
        assertEquals(CLOSE_STANDBY, zoom.action("0", 1, true, false));
        assertEquals(CLOSE_STANDBY, zoom.action("0", .6f, true, false));
        assertEquals(WAIT, zoom.action("0", .6f, false, true));
        assertEquals(WAIT, zoom.action("0", 3, false, true));
        assertEquals(REOPEN, zoom.action("0", .6f, false, false));
        assertEquals(SUBMIT, zoom.action("2", .7f, false, false));
        assertEquals(REOPEN, zoom.action("2", 1, false, false));
    }

    @Test public void frontWideModeWorksWhenTheMaximumIsOne() {
        Zoom zoom = new Zoom(LensesTest.frontWideMode(), 1);
        assertEquals(1, zoom.progress(1), DELTA);
        assertEquals(.8f, zoom.ratio(0), DELTA);
        assertEquals(.9f, zoom.ratio(.5f), DELTA);
        assertEquals(SUBMIT, zoom.action("1", .8f, false, false));
    }
}
