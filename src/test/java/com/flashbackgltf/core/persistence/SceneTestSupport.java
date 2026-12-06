package com.flashbackgltf.core.persistence;

import java.util.ArrayList;
import java.util.List;

/** Test helper: the "This Scene" props of Flashback scene 0 ("Scene 1"), migrating schema 1 data first. */
public final class SceneTestSupport {

    private SceneTestSupport() {
    }

    /** Live list of the bucket at index 0 (after an in-memory migration), or an empty list when absent. */
    public static List<PropDefinition> thisScene(ReplayGltfState state) {
        return thisScene(state, 0);
    }

    public static List<PropDefinition> thisScene(ReplayGltfState state, int index) {
        SceneBuckets.migrateIfNeeded(state, 0, SceneBuckets.DEFAULT_SCENE_NAME);
        SceneBucket b = SceneBuckets.findByIndex(state, index);
        return b == null ? new ArrayList<>() : b.props;
    }
}
