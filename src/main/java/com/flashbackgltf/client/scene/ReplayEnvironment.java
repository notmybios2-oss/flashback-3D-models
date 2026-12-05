package com.flashbackgltf.client.scene;

import java.nio.file.Path;

/**
 * Abstraction over Flashback runtime state so {@link ClientSceneController} is unit-testable
 * without Minecraft or Flashback running. Live implementation: {@code FlashbackReplayEnvironment}.
 */
public interface ReplayEnvironment {

    /** Flashback data directory (parent of gltf_states / gltf_scenes / gltf_models). */
    Path dataDirectory();

    /** Canonical persistent replay identifier of the open replay, or null when not in a replay. */
    String activeReplayUuid();

    /** True while Flashback is exporting a video. */
    boolean exporting();

    /** Deterministic replay tick (FlashbackTickProvider), NaN when not in a replay. */
    double currentTick();
}
