package com.flashbackgltf.core.persistence;

/**
 * Where a prop lives, from the narrowest to the widest reach. Resolution order of
 * {@link SceneMerger} is the reverse: World Presets first, then All Scenes, then This Scene.
 */
public enum PropScope {
    /** The active Flashback scene only ({@link ReplayGltfState#sceneBuckets}); the default target. */
    THIS_SCENE("This Scene"),
    /** Every Flashback scene of this replay ({@link ReplayGltfState#replayWideProps}). */
    ALL_SCENES("All Scenes (This Replay)"),
    /** A reusable {@code gltf_scenes/<name>.json} preset linked into any number of replays. */
    WORLD_PRESET("World Preset (Cross-Replay)");

    private final String label;

    PropScope(String label) {
        this.label = label;
    }

    /** User-facing label ("All Scenes (This Replay)"). */
    public String label() {
        return label;
    }
}
