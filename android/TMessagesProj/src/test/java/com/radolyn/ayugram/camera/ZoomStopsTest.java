package com.radolyn.ayugram.camera;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ZoomStopsTest {
    private static float[] back(float min, float max, float... optical) {
        return ZoomStops.buildToggleStops(false, min, max, optical);
    }

    private static void same(float[] got, float... want) {
        assertArrayEquals(want, got, 0.0001f);
    }

    @Test
    public void wideAndMain() {
        same(back(0.6f, 10f, 0.6f, 1f), 0.6f, 1f, 2f, 5f);
        same(back(1f, 8f), 1f, 2f, 5f);
        same(ZoomStops.buildToggleStops(true, 1f, 4f, new float[0]), 1f, 2f);
    }

    @Test
    public void telephotoKeepsItsPlace() {
        same(back(0.6f, 30f, 0.6f, 1f, 3f), 0.6f, 1f, 3f, 6f);
        same(back(0.5f, 20f, 0.5f, 1f, 2.9f), 0.5f, 1f, 2.9f, 6f);
    }

    @Test
    public void mainLensIsNeverDropped() {
        float[] many = back(0.9f, 100f, 0.9f, 1f, 3f, 10f, 30f);
        assertTrue(many.length <= 4);
        boolean main = false;
        for (float stop : many) main |= stop == 1f;
        assertTrue(main);
    }

    /** The attachment and story cameras take the numbers from the lenses of the phone. */
    @Test
    public void lensesOfThePhone() {
        Lenses.Camera camera = new Lenses.Camera("0", 6f, 6f, 0.6f, 10f, true, true);
        camera.physical.add(new Lenses.Camera("1", 6f, 6f, 1f, 8f, true, true));
        camera.physical.add(new Lenses.Camera("2", 3.6f, 6f, 1f, 8f, true, false));
        camera.physical.add(new Lenses.Camera("3", 18f, 6f, 1f, 8f, true, false));
        Lenses lenses = Lenses.from(false, camera);
        same(ZoomStops.of(lenses, false, lenses.min, lenses.max), 0.6f, 1f, 3f, 6f);
        same(ZoomStops.of(null, true, 1f, 4f), 1f, 2f);
    }

    @Test
    public void noZoomLeavesNothingToChoose() {
        assertTrue(back(1f, 1.5f).length < 2);
    }

    @Test
    public void rulerHasBothEnds() {
        float[] ruler = ZoomStops.buildRulerStops(0.6f, 10f, new float[]{0.6f, 1f, 2f, 5f});
        same(new float[]{ruler[0], ruler[ruler.length - 1]}, 0.6f, 10f);
    }
}
