package com.flashbackgltf.client.scene;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Abstraction over Flashback runtime state so {@link ClientSceneController} is unit-testable
 * without Minecraft or Flashback running. Live implementation: {@code FlashbackReplayEnvironment}.
 */
public interface ReplayEnvironment {

    /** Identity token of the single implicit scene reported by {@link #sceneSnapshot()}'s default. */
    enum DefaultSceneToken { INSTANCE }

    /**
     * One Flashback scene ({@code EditorState.scenes[index]}).
     *
     * @param identityToken the live {@code EditorScene} object (compared by identity, never dereferenced)
     */
    record SceneEntry(int index, String name, Object identityToken) {
        public SceneEntry {
            Objects.requireNonNull(identityToken, "identityToken");
            name = name == null ? "" : name;
        }
    }

    /**
     * Lock-free view of Flashback's scenes.
     *
     * @param activeIndex {@code EditorState.sceneIndex}, clamped to {@code [0, scenes.size() - 1]}
     * @param exporting   true while the snapshot describes an export job's {@code EditorState.copy()}
     */
    record SceneSnapshot(int activeIndex, List<SceneEntry> scenes, boolean exporting) {
        public SceneSnapshot {
            scenes = List.copyOf(scenes);
            if (scenes.isEmpty()) {
                throw new IllegalArgumentException("a snapshot holds at least one scene");
            }
            activeIndex = Math.max(0, Math.min(scenes.size() - 1, activeIndex));
        }

        public SceneEntry active() {
            return scenes.get(activeIndex);
        }

        /** The default single-scene snapshot ("Scene 1"). */
        public static SceneSnapshot single(boolean exporting) {
            return new SceneSnapshot(0, List.of(new SceneEntry(0, "Scene 1", DefaultSceneToken.INSTANCE)), exporting);
        }
    }

    /** Flashback data directory (parent of gltf_states / gltf_scenes / gltf_models). */
    Path dataDirectory();

    /** Canonical persistent replay identifier of the open replay, or null when not in a replay. */
    String activeReplayUuid();

    /** True while Flashback is exporting a video. */
    boolean exporting();

    /** Deterministic replay tick (FlashbackTickProvider), NaN when not in a replay. */
    double currentTick();

    /**
     * Flashback scenes of the open replay (or of the export job's copy while exporting). The default is
     * a single "Scene 1" with a constant token, so environments without scene support keep working.
     */
    default SceneSnapshot sceneSnapshot() {
        return SceneSnapshot.single(exporting());
    }
}
