package org.telegram.utils.recorder.round;

import org.junit.Test;
import org.telegram.utils.recorder.round.RoundVideoRemuxer.TrimRange;

import static org.junit.Assert.*;

public class RoundVideoTrimRangeTest {
    @Test public void gapBeforeKeyframeCopiesFromKeyframe() {
        TrimRange range = new TrimRange(990_000, 2_000_000);
        assertTrue(range.scan(0, true));
        assertTrue(range.scan(967_000, false));
        assertFalse(range.scan(1_000_000, true));
        assertEquals(1_000_000, range.copyFromUs());
    }

    @Test public void frameAtStartMustBeReencodedUntilNextKeyframe() {
        TrimRange range = new TrimRange(967_000, 2_000_000);
        range.scan(0, true);
        range.scan(967_000, false);
        range.scan(1_000_000, true);
        assertEquals(Long.MAX_VALUE, range.copyFromUs());
        assertEquals(0, range.previousSyncUs);
        assertEquals(1_000_000, range.nextSyncUs);
    }

    @Test public void exactKeyframeNeedsNoTranscode() {
        TrimRange range = new TrimRange(1_000_000, 2_000_000);
        range.scan(1_000_000, true);
        range.scan(1_033_000, false);
        assertEquals(1_000_000, range.copyFromUs());
    }

    @Test public void endIsExclusiveEvenForKeyframes() {
        TrimRange range = new TrimRange(990_000, 1_000_000);
        range.scan(0, true);
        assertFalse(range.scan(1_000_000, true));
        assertEquals(Long.MAX_VALUE, range.copyFromUs());
        assertEquals(Long.MAX_VALUE, range.nextSyncUs);
    }

    @Test public void transcoderDecodesReorderedFramesButRendersOnlyTheSelectedRange() {
        assertFalse(RoundVideoTranscoder.endOfInput(1_033_000, 1_000_000, false));
        assertTrue(RoundVideoTranscoder.endOfInput(1_000_000, 1_000_000, true));
        assertTrue(RoundVideoTranscoder.endOfInput(-1, 1_000_000, false));
        assertFalse(RoundVideoTranscoder.inRange(966_999, 967_000, 1_000_000));
        assertTrue(RoundVideoTranscoder.inRange(967_000, 967_000, 1_000_000));
        assertTrue(RoundVideoTranscoder.inRange(999_999, 967_000, 1_000_000));
        assertFalse(RoundVideoTranscoder.inRange(1_000_000, 967_000, 1_000_000));
    }
}
