package com.flashbackgltf.client.tick;

/**
 * Snapshot-style view of the Flashback playback / export state needed to pick the deterministic
 * replay tick. Pure interface (no Flashback types) so {@link FlashbackTickProvider#selectTick} is
 * unit-testable; the live implementation is {@link LiveFlashbackStateView}.
 */
public interface FlashbackStateView {

    /** A replay is open (replay server present). */
    boolean inReplay();

    /** A video export job is running. */
    boolean exporting();

    /** Export start tick (absolute replay tick); only meaningful while exporting. */
    int exportStartTick();

    /** Export-relative tick (current frame tick since the start tick); only meaningful while exporting. */
    double exportRelativeTickDouble();

    /** Replay playback is paused (or scrubbing). */
    boolean paused();

    /** Pending jump target tick of the replay server, or a negative value when no jump is pending. */
    int jumpToTick();

    /** Integer timeline cursor tick; used while paused when no jump is pending. */
    int cursorTick();

    /** Fractional replay tick while playing. */
    double partialReplayTick();
}
