package org.telegram.utils.recorder.round;

import org.junit.Test;
import org.telegram.utils.recorder.round.RoundVideoGlProcessor.DualFrames;

import static org.junit.Assert.*;

public class RoundVideoDualFramesTest {
    @Test public void hidingEitherPipStopsPackingWhileBothCamerasStillStream() {
        DualFrames frames = new DualFrames();
        frames.received(false, 10);
        frames.received(true, 20);
        int dual = RoundVideoDisplayState.DUAL;
        int swapped = RoundVideoDisplayState.SWAPPED;
        assertTrue(frames.shouldPack(dual, 30));
        assertFalse(frames.shouldPack(0, 31));
        assertTrue(frames.shouldPack(dual | swapped, 32));
        assertFalse(frames.shouldPack(swapped, 33));
    }

    @Test public void bothInputsMustDeliverAfterReopen() {
        DualFrames frames = new DualFrames();
        frames.received(false, 10);
        frames.received(true, 20);
        assertTrue(frames.ready(30));
        frames.reset();
        frames.received(true, 40);
        assertFalse(frames.ready(50));
        assertFalse(frames.fresh(false, 50));
        frames.received(false, 60);
        assertTrue(frames.ready(70));
    }

    @Test public void stalledInputCannotKeepDualStreamingAfterFlip() {
        DualFrames frames = new DualFrames();
        frames.received(false, 1);
        frames.received(true, 600_000_000L);
        assertFalse(frames.ready(600_000_001L));
        assertTrue(frames.fresh(true, 600_000_001L));
        assertFalse(frames.fresh(false, 600_000_001L));
    }
}
