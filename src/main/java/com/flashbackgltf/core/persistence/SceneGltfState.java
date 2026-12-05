package com.flashbackgltf.core.persistence;

import java.util.ArrayList;
import java.util.List;

/**
 * Reusable scene stored at {@code <flashbackDataDir>/gltf_scenes/<sceneName>.json}, linkable into
 * any number of replays. Mutable POJO (de)serialized by {@link GltfJson}.
 */
public final class SceneGltfState {
    public int schemaVersion = GltfJson.CURRENT_SCHEMA_VERSION;
    public String sceneName;
    public List<PropDefinition> props = new ArrayList<>();

    public SceneGltfState() {
    }

    public SceneGltfState(String sceneName) {
        this.sceneName = sceneName;
    }
}
