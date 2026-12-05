package com.flashbackgltf.client.tick;

/**
 * Chooses the deterministic replay tick used to evaluate props. Pure logic, no Flashback classes.
 *
 * <ul>
 *   <li>not in a replay: {@code NaN}</li>
 *   <li>exporting: {@code startTick + relativeTick} (wins over paused)</li>
 *   <li>paused: the pending jump target ({@code jumpToTick >= 0}) else the integer timeline cursor tick</li>
 *   <li>playing: the partial replay tick</li>
 * </ul>
 */
public final class FlashbackTickProvider {

    private FlashbackTickProvider() {
    }

    public static double selectTick(FlashbackStateView view) {
        if (!view.inReplay()) {
            return Double.NaN;
        }
        if (view.exporting()) {
            return view.exportStartTick() + view.exportRelativeTickDouble();
        }
        if (view.paused()) {
            int jump = view.jumpToTick();
            return jump >= 0 ? jump : view.cursorTick();
        }
        return view.partialReplayTick();
    }

    /** Tick from the live Flashback state. */
    public static double currentTick() {
        return selectTick(LiveFlashbackStateView.INSTANCE);
    }
}
