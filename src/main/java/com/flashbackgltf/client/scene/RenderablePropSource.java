package com.flashbackgltf.client.scene;

import java.util.List;

/** Supplies the props to render. Implemented by {@link ClientSceneController}. Render thread only. */
public interface RenderablePropSource {

    /**
     * Evaluates every resolved prop at the current deterministic replay tick (re-evaluation is skipped
     * when the tick did not change since the last call, so the Iris shadow pass and the main pass of one
     * frame share one evaluation) and returns the visible ones. Empty when not in a replay. Never null.
     * The returned list is owned by the source and valid until the next call.
     */
    List<RenderableProp> evaluateVisibleProps();
}
