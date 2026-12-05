package com.flashbackgltf.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.timeline.PlayMode;
import org.junit.jupiter.api.Test;

class ClipTimeTest {

    private static final double EPS = 1e-12;

    @Test
    void noneIsAlwaysInactive() {
        assertFalse(ClipTime.isActive(ClipTime.clipSeconds(100, PlayMode.NONE, 0, 1, 2)));
        assertFalse(ClipTime.isActive(ClipTime.clipSeconds(100, null, 0, 1, 2)));
    }

    @Test
    void loopWrapsForwardBeforeStartAndFractional() {
        // duration 2 s = 40 ticks, start 10
        assertEquals(0.0, ClipTime.clipSeconds(10, PlayMode.LOOP, 10, 1, 2), EPS);
        assertEquals(1.0, ClipTime.clipSeconds(30, PlayMode.LOOP, 10, 1, 2), EPS);
        assertEquals(0.0, ClipTime.clipSeconds(50, PlayMode.LOOP, 10, 1, 2), EPS);
        assertEquals(0.5, ClipTime.clipSeconds(60, PlayMode.LOOP, 10, 1, 2), EPS);
        // before start: tick 0 is -0.5 s -> 1.5 s
        assertEquals(1.5, ClipTime.clipSeconds(0, PlayMode.LOOP, 10, 1, 2), EPS);
        assertEquals(1.5, ClipTime.clipSeconds(-80, PlayMode.LOOP, 10, 1, 2), EPS);
        // fractional sub-tick 14.625 -> 0.23125 s
        assertEquals(0.23125, ClipTime.clipSeconds(14.625, PlayMode.LOOP, 10, 1, 2), EPS);
        // speed 2
        assertEquals(0.4625, ClipTime.clipSeconds(14.625, PlayMode.LOOP, 10, 2, 2), EPS);
        for (double t = -500; t < 500; t += 0.37) {
            double s = ClipTime.clipSeconds(t, PlayMode.LOOP, 10, 1.3, 2);
            assertTrue(s >= 0 && s < 2, "t=" + t + " s=" + s);
        }
    }

    @Test
    void loopNegativeSpeedPlaysBackwardFromEnd() {
        assertEquals(0.0, ClipTime.clipSeconds(10, PlayMode.LOOP, 10, -1, 2), EPS); // t = 2 wraps to 0
        assertEquals(1.5, ClipTime.clipSeconds(20, PlayMode.LOOP, 10, -1, 2), EPS);
        assertEquals(0.5, ClipTime.clipSeconds(0, PlayMode.LOOP, 10, -1, 2), EPS);
        assertEquals(1.26875, ClipTime.clipSeconds(24.625, PlayMode.LOOP, 10, -1, 2), EPS);
    }

    @Test
    void oncePlaysOnlyWithinWindow() {
        assertFalse(ClipTime.isActive(ClipTime.clipSeconds(9.99, PlayMode.ONCE, 10, 1, 2)));
        assertEquals(0.0, ClipTime.clipSeconds(10, PlayMode.ONCE, 10, 1, 2), EPS);
        assertEquals(0.23125, ClipTime.clipSeconds(14.625, PlayMode.ONCE, 10, 1, 2), EPS);
        assertEquals(2.0, ClipTime.clipSeconds(50, PlayMode.ONCE, 10, 1, 2), EPS);
        assertFalse(ClipTime.isActive(ClipTime.clipSeconds(50.001, PlayMode.ONCE, 10, 1, 2)));
        // reverse: starts at the end, ends at 0
        assertEquals(2.0, ClipTime.clipSeconds(10, PlayMode.ONCE, 10, -1, 2), EPS);
        assertEquals(1.0, ClipTime.clipSeconds(30, PlayMode.ONCE, 10, -1, 2), EPS);
        assertFalse(ClipTime.isActive(ClipTime.clipSeconds(9, PlayMode.ONCE, 10, -1, 2)));
        assertFalse(ClipTime.isActive(ClipTime.clipSeconds(51, PlayMode.ONCE, 10, -1, 2)));
    }

    @Test
    void holdLastClamps() {
        assertEquals(0.0, ClipTime.clipSeconds(-100, PlayMode.HOLD_LAST, 10, 1, 2), EPS);
        assertEquals(0.23125, ClipTime.clipSeconds(14.625, PlayMode.HOLD_LAST, 10, 1, 2), EPS);
        assertEquals(2.0, ClipTime.clipSeconds(1000, PlayMode.HOLD_LAST, 10, 1, 2), EPS);
        // reverse: holds the end frame before start and frame 0 after
        assertEquals(2.0, ClipTime.clipSeconds(0, PlayMode.HOLD_LAST, 10, -1, 2), EPS);
        assertEquals(0.0, ClipTime.clipSeconds(1000, PlayMode.HOLD_LAST, 10, -1, 2), EPS);
    }

    @Test
    void zeroDurationIsSafe() {
        assertEquals(0.0, ClipTime.clipSeconds(123.4, PlayMode.LOOP, 10, 1, 0), 0);
        assertEquals(0.0, ClipTime.clipSeconds(-123.4, PlayMode.LOOP, 10, -1, 0), 0);
        assertEquals(0.0, ClipTime.clipSeconds(123.4, PlayMode.HOLD_LAST, 10, 1, 0), 0);
        assertEquals(0.0, ClipTime.clipSeconds(10, PlayMode.ONCE, 10, 1, 0), 0);
        assertFalse(ClipTime.isActive(ClipTime.clipSeconds(11, PlayMode.ONCE, 10, 1, 0)));
        assertEquals(0.0, ClipTime.clipSeconds(5, PlayMode.LOOP, 10, 1, Double.NaN), 0);
        assertFalse(ClipTime.isActive(ClipTime.clipSeconds(Double.NaN, PlayMode.LOOP, 10, 1, 2)));
    }

    @Test
    void reverseScrubMatchesForward() {
        double[] forward = new double[400];
        for (int i = 0; i < forward.length; i++) {
            forward[i] = ClipTime.clipSeconds(i * 0.125 - 10, PlayMode.LOOP, 3.5, 0.7, 1.25);
        }
        for (int i = forward.length - 1; i >= 0; i--) {
            double s = ClipTime.clipSeconds(i * 0.125 - 10, PlayMode.LOOP, 3.5, 0.7, 1.25);
            assertEquals(Double.doubleToRawLongBits(forward[i]), Double.doubleToRawLongBits(s));
        }
    }
}
