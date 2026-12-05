package com.flashbackgltf.client.tick;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FlashbackTickProviderTest {

    /** Mutable fake Flashback state. */
    static final class FakeView implements FlashbackStateView {
        boolean inReplay = true;
        boolean exporting;
        int exportStart;
        double exportRelative;
        boolean paused;
        int jumpTo = -1;
        int cursor;
        double partial;

        @Override public boolean inReplay() { return inReplay; }
        @Override public boolean exporting() { return exporting; }
        @Override public int exportStartTick() { return exportStart; }
        @Override public double exportRelativeTickDouble() { return exportRelative; }
        @Override public boolean paused() { return paused; }
        @Override public int jumpToTick() { return jumpTo; }
        @Override public int cursorTick() { return cursor; }
        @Override public double partialReplayTick() { return partial; }
    }

    @Test
    void notInReplayIsNaNEvenWhileExporting() {
        FakeView v = new FakeView();
        v.inReplay = false;
        v.exporting = true;
        v.exportStart = 100;
        v.partial = 5.5;
        assertTrue(Double.isNaN(FlashbackTickProvider.selectTick(v)));
    }

    @Test
    void exportIsAbsoluteStartPlusRelativeAndWinsOverPausedAndPlaying() {
        FakeView v = new FakeView();
        v.exporting = true;
        v.exportStart = 1200;
        v.exportRelative = 37.25;
        v.paused = true;
        v.jumpTo = 5;
        v.cursor = 9;
        v.partial = 3.75;
        assertEquals(1237.25, FlashbackTickProvider.selectTick(v), 0.0);
        v.paused = false;
        assertEquals(1237.25, FlashbackTickProvider.selectTick(v), 0.0);
        v.exportRelative = 0.0;
        assertEquals(1200.0, FlashbackTickProvider.selectTick(v), 0.0, "first export frame = start tick");
    }

    @Test
    void exportSubFrameTicksAreMonotonicAndExact() {
        FakeView v = new FakeView();
        v.exporting = true;
        v.exportStart = 40;
        double prev = Double.NEGATIVE_INFINITY;
        for (int frame = 0; frame < 120; frame++) {
            v.exportRelative = frame * (20.0 / 60.0); // 60 fps export
            double t = FlashbackTickProvider.selectTick(v);
            assertEquals(40.0 + frame * (20.0 / 60.0), t, 0.0);
            assertTrue(t > prev);
            prev = t;
        }
    }

    @Test
    void pausedUsesPendingJumpTarget() {
        FakeView v = new FakeView();
        v.paused = true;
        v.jumpTo = 640;
        v.cursor = 12;
        v.partial = 12.9;
        assertEquals(640.0, FlashbackTickProvider.selectTick(v), 0.0);
        v.jumpTo = 0;
        assertEquals(0.0, FlashbackTickProvider.selectTick(v), 0.0, "jumpToTick 0 is a valid target");
    }

    @Test
    void pausedWithoutJumpUsesIntegerCursorTick() {
        FakeView v = new FakeView();
        v.paused = true;
        v.jumpTo = -1;
        v.cursor = 321;
        v.partial = 320.6;
        assertEquals(321.0, FlashbackTickProvider.selectTick(v), 0.0);
    }

    @Test
    void playingUsesPartialReplayTick() {
        FakeView v = new FakeView();
        v.partial = 1234.375;
        v.cursor = 5;
        v.jumpTo = 77;
        assertEquals(1234.375, FlashbackTickProvider.selectTick(v), 0.0);
    }
}
