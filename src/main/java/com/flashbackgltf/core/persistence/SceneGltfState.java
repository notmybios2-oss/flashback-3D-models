package com.flashbackgltf.core.persistence;

import java.util.ArrayList;
import java.util.List;

/**
 * World Preset stored at {@code <flashbackDataDir>/gltf_scenes/<sceneName>.json}, linkable into any
 * number of replays (folder and class name predate the "World Preset" wording). Mutable POJO
 * (de)serialized by {@link GltfJson}; written as schema {@link GltfJson#PRESET_SCHEMA_VERSION}.
 */
public final class SceneGltfState {
    public int schemaVersion = GltfJson.PRESET_SCHEMA_VERSION;
    public String sceneName;
    public List<PropDefinition> props = new ArrayList<>();

    public SceneGltfState() {
    }

    public SceneGltfState(String sceneName) {
        this.sceneName = sceneName;
    }
}
