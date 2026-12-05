package com.flashbackgltf.core.persistence;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Per-replay sidecar state stored at {@code <flashbackDataDir>/gltf_states/<replayUuid>.json}.
 * Mutable POJO (de)serialized by {@link GltfJson}; all collections default to non-null.
 */
public final class ReplayGltfState {
    public int schemaVersion = GltfJson.CURRENT_SCHEMA_VERSION;
    public String replayUuid;
    /** Names of reusable scenes ({@code gltf_scenes/<name>.json}) linked into this replay, in priority order. */
    public List<String> linkedScenes = new ArrayList<>();
    /** Props that belong to this replay only. */
    public List<PropDefinition> props = new ArrayList<>();
    /** Ids of shared (scene) props hidden in this replay. */
    public List<String> hiddenSharedPropIds = new ArrayList<>();

    // ---- per-replay editor UI state (optional; never affects rendering, never written to shared scenes)

    /**
     * Ids of props whose timeline row is expanded in this replay (rows default to collapsed). Kept per
     * replay so expanding a shared prop never rewrites {@code gltf_scenes/<scene>.json}.
     */
    public Set<String> expandedPropIds = new LinkedHashSet<>();
    /** Per-replay timeline row colour (0xRRGGBB) by prop id; wins over {@link PropDefinition#trackColour}. */
    public Map<String, Integer> trackColourOverrides = new LinkedHashMap<>();

    /**
     * Read-side marker (not serialized): the file predates per-replay UI state, so the legacy
     * {@link PropDefinition#collapsed} flags should be migrated into {@link #expandedPropIds} once.
     */
    public transient boolean legacyUiState;

    public ReplayGltfState() {
    }

    public ReplayGltfState(String replayUuid) {
        this.replayUuid = replayUuid;
    }
}
