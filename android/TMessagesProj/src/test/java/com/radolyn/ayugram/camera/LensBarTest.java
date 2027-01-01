package com.radolyn.ayugram.camera;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Locale;

import static org.junit.Assert.*;

public class LensBarTest {
    private static final float EPSILON = 0.0001f;

    private static final class Events implements LensBarModel.Sink {
        final ArrayList<Float> values = new ArrayList<>();
        final ArrayList<Boolean> dragging = new ArrayList<>();
        int boundaries;

        @Override public void onZoom(float zoom, boolean dragging) {
            values.add(zoom);
            this.dragging.add(dragging);
        }

        @Override public void onBoundary() { boundaries++; }
    }

    private LensBarModel model(Events events) {
        LensBarModel model = new LensBarModel();
        model.bind(new float[]{0.6f, 1f, 3f}, 0.6f, 10f, events);
        model.layout(300f, 56f, 1f, 1f, false);
        return model;
    }

    @Test public void tapAnimatesRealZoomAndEndsAtExactStop() {
        Events events = new Events();
        LensBarModel model = model(events);
        float x = model.centerX(2);
        assertTrue(model.down(x, 28f));
        assertTrue(events.values.isEmpty());
        int stop = model.up(x, 28f);
        assertEquals(2, stop);
        model.transition(model.marks[stop], true);
        model.tick(0.5f);
        assertTrue(model.zoom > 1f && model.zoom < 3f);
        assertEquals(model.zoom, events.values.get(0), EPSILON);
        assertFalse(events.dragging.get(0));
        model.tick(1f);
        assertEquals(3f, model.zoom, EPSILON);
        assertFalse(model.animating);
        assertEquals(200L, LensBarModel.ANIMATION_DURATION_MS);
    }

    @Test public void tappingSelectedLensStillNotifiesCamera() {
        Events events = new Events();
        LensBarModel model = model(events);
        model.transition(1f, true);
        assertEquals(1, events.values.size());
        assertEquals(1f, events.values.get(0), EPSILON);
        assertFalse(events.dragging.get(0));
        assertEquals(0, events.boundaries);
    }

    @Test public void theScaleFollowsTheFingerAndVibratesOncePerNumber() {
        Events events = new Events();
        LensBarModel model = model(events);
        model.setZoom(0.8f);
        assertTrue(model.down(150f, 28f));
        // Back by a third of an octave plus the slop: 0.8 becomes 1 and sticks to it.
        model.move(150f - 4f - 45f * 0.32f, 28f, 4f);
        assertEquals(1f, model.zoom, 0f);
        assertEquals(1, events.boundaries);
        model.move(150f - 4f - 45f * 0.36f, 28f, 4f);
        assertEquals("Still held by the number", 1f, model.zoom, 0f);
        model.move(150f - 4f - 45f * 0.6f, 28f, 4f);
        assertEquals(0.8f * (float) Math.pow(2, 0.6), model.zoom, 0.001f);
        assertEquals("Leaving a number is silent", 1, events.boundaries);
        assertTrue(events.dragging.get(events.dragging.size() - 1));
        assertEquals(-1, model.up(119f, 28f));
        assertFalse(events.dragging.get(events.dragging.size() - 1));
    }

    @Test public void aDragTakenAwayStillEndsForTheListener() {
        Events events = new Events();
        LensBarModel model = model(events);
        assertTrue(model.down(200f, 28f));
        model.drop();
        assertTrue("A touch without a drag has nothing to end", events.values.isEmpty());
        assertTrue(model.down(200f, 28f));
        model.move(150f, 28f, 4f);
        int count = events.values.size();
        model.drop();
        assertEquals(count + 1, events.values.size());
        assertEquals(model.zoom, events.values.get(count), EPSILON);
        assertFalse(events.dragging.get(count));
        model.drop();
        assertEquals(count + 1, events.values.size());
    }

    @Test public void theFirstMoveDoesNotJumpByTheTouchSlop() {
        LensBarModel model = model(new Events());
        model.setZoom(2f);
        assertTrue(model.down(200f, 28f));
        model.move(191.9f, 28f, 8f);
        assertEquals(2f, model.zoom, 0.01f);
    }

    @Test public void dragReachesBothLimitsAndTurnsBackAtOnce() {
        LensBarModel model = model(new Events());
        assertTrue(model.down(150f, 28f));
        model.move(-2000f, 28f, 4f);
        assertEquals(10f, model.zoom, EPSILON);
        model.move(-2000f + 45f, 28f, 4f);
        assertEquals("No dead zone after the end", 5f, model.zoom, 0.01f);
        model.move(4000f, 28f, 4f);
        assertEquals(0.6f, model.zoom, EPSILON);
    }

    @Test public void everyLensStaysInReachInANarrowCircle() {
        for (float width : new float[]{150f, 214f, 300f, 900f}) {
            LensBarModel model = new LensBarModel();
            model.bind(new float[]{0.6f, 1f, 3f, 5f}, 0.6f, 100f, new Events());
            model.layout(width, 56f, 1f, 1f, false);
            for (float zoom : model.stops) {
                model.setZoom(zoom);
                for (int i = 0; i < model.stops.length; i++) {
                    String where = width + " at " + zoom + " to " + model.stops[i];
                    assertEquals(where, i, model.hit(model.centerX(i), 28f));
                    assertTrue(where, model.edgeAlpha(model.centerX(i)) > 0.6f);
                }
            }
        }
    }

    @Test public void theCurrentZoomIsAlwaysUnderTheMark() {
        LensBarModel model = model(new Events());
        for (float zoom : new float[]{0.6f, 0.83f, 1f, 2.4f, 10f}) {
            model.setZoom(zoom);
            assertEquals(150f, model.position(zoom), EPSILON);
        }
        assertTrue(model.centerX(0) < model.centerX(1) && model.centerX(1) < model.centerX(2));
    }

    @Test public void theScaleEndsWithTheLargestZoomAndHasEvenLines() {
        LensBarModel model = model(new Events());
        assertArrayEquals(new float[]{0.6f, 1f, 3f, 10f}, model.marks, 0f);
        for (int i = 1; i < model.tickCount; i++) assertTrue(model.ticks[i] > model.ticks[i - 1]);
        for (int i = 0; i < model.tickCount; i++) for (float mark : model.marks) assertNotEquals(mark, model.ticks[i], 0.01f);
        model.bind(new float[]{0.6f, 1f}, 0.6f, 1.1f, new Events());
        assertArrayEquals("An end next to a lens gets no number", new float[]{0.6f, 1f}, model.marks, 0f);
    }

    @Test public void rtlMirrorsTheScaleAndTheDrag() {
        Events events = new Events();
        LensBarModel model = model(events);
        model.layout(300f, 56f, 1f, 1f, true);
        assertTrue(model.centerX(0) > model.centerX(2));
        assertEquals(2, model.hit(model.centerX(2), 28f));
        assertTrue(model.down(150f, 28f));
        model.move(190f, 28f, 4f);
        assertTrue(model.zoom > 1f);
        assertTrue(events.dragging.get(0));
    }

    @Test public void largeFontAndLowWindowKeepTheScaleInside() {
        for (float font : new float[]{0.85f, 1f, 2f, 3f}) for (float height : new float[]{24f, 40f, 56f, 72f}) {
            LensBarModel model = model(new Events());
            model.layout(214f, height, 1f, font, false);
            assertTrue(model.textSize > 0f);
            assertTrue(font + " " + height, model.lineY - 12f * model.contentScale >= -1f);
            assertTrue(font + " " + height, model.textY + model.textSize * 0.6f <= height);
        }
    }

    @Test public void aTapGoesToTheNearestNumberOnItsSide() {
        LensBarModel model = model(new Events());
        model.setZoom(1.7f);
        assertEquals(2, model.hit(180f, 28f));
        assertEquals(1, model.hit(125f, 28f));
        assertEquals("Nothing under the mark itself", -1, model.hit(150f, 28f));
        model.setZoom(1f);
        assertEquals(1, model.hit(155f, 28f));
    }

    @Test public void tapsOutsideTheRowAndVerticalSwipesDoNotZoom() {
        Events events = new Events();
        LensBarModel model = model(events);
        assertFalse(model.down(-3f, 28f));
        assertFalse(model.down(150f, -1f));
        assertTrue(model.down(180f, 28f));
        model.move(181f, 80f, 4f);
        assertEquals(-1, model.up(181f, 80f));
        assertTrue(events.values.isEmpty());
    }

    @Test public void externalZoomAndExternalAnimationNeverNotifyListener() {
        Events events = new Events();
        LensBarModel model = model(events);
        model.setZoom(2f);
        model.transition(5f, false);
        model.tick(0.5f);
        model.tick(1f);
        assertEquals(5f, model.zoom, EPSILON);
        assertTrue(events.values.isEmpty());
        assertEquals(0, events.boundaries);
        model.setZoom(Float.NaN);
        assertEquals(5f, model.zoom, EPSILON);
    }

    @Test public void cancelAndUnbindStopGestureAndAnimation() {
        Events events = new Events();
        LensBarModel model = model(events);
        model.transition(3f, true);
        model.tick(0.5f);
        model.cancel();
        int count = events.values.size();
        model.tick(1f);
        assertEquals(count, events.values.size());
        model.bind(null, 1f, 1f, null);
        assertFalse(model.active());
        assertFalse(model.down(120f, 28f));
        assertFalse(model.animating);
        assertEquals(-1, model.selected());
    }

    @Test public void oneLensDoesNotAcceptInput() {
        LensBarModel model = new LensBarModel();
        model.bind(new float[]{1f}, 1f, 4f, new Events());
        model.layout(240f, 56f, 1f, 1f, false);
        assertFalse(model.active());
        assertFalse(model.down(120f, 28f));
    }

    @Test public void labelsUseLanguageDecimalSeparatorAndSelectedMultiplier() {
        LensBarModel model = new LensBarModel();
        assertEquals("0,6", model.label(0.6f, false, new Locale("ru")));
        assertEquals("1×", model.label(1f, true, Locale.ENGLISH));
        assertEquals("3", model.label(3f, false, Locale.ENGLISH));
        assertEquals("1,3×", model.label(1.25f, true, new Locale("ru")));
    }
}
