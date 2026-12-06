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
 *
 * <p>Schema 2 splits the replay's props into three scopes ({@link PropScope}): one
 * {@link SceneBucket} per Flashback scene ({@link #sceneBuckets}), {@link #replayWideProps} shown in
 * every scene, and linked World Presets ({@link #linkedScenes}, JSON key kept for compatibility).
 * Schema 1 files keep their flat {@link #props}; {@link SceneBuckets#migrateIfNeeded} moves them
 * into the bucket of the active scene.
 */
public final class ReplayGltfState {
    public int schemaVersion = GltfJson.CURRENT_SCHEMA_VERSION;
    public String replayUuid;
    /**
     * Names of World Presets ({@code gltf_scenes/<name>.json}) linked into this replay, in priority order.
     * JSON key and folder name predate the "World Preset" wording and are kept for compatibility.
     */
    public List<String> linkedScenes = new ArrayList<>();
    /**
     * Schema 1 flat per-replay props. Read for migration only: {@link SceneBuckets#migrateIfNeeded}
     * moves them into a {@link SceneBucket} and empties this list (an empty list is not written).
     */
    public List<PropDefinition> props = new ArrayList<>();
    /**
     * Replay-wide hidden World Preset prop ids (schema 1). Still honoured (union with the active
     * bucket's {@link SceneBucket#hiddenSharedPropIds}); migration moves them into the initial bucket.
     */
    public List<String> hiddenSharedPropIds = new ArrayList<>();
    /** Props of each Flashback scene ("This Scene"), ordered like {@code EditorState.scenes}. */
    public List<SceneBucket> sceneBuckets = new ArrayList<>();
    /** Props shown in every Flashback scene of this replay ("All Scenes (This Replay)"). */
    public List<PropDefinition> replayWideProps = new ArrayList<>();
    /** Props of deleted Flashback scenes, oldest first (capped at {@link SceneBuckets#MAX_TRASHED}). */
    public List<TrashedSceneBucket> trashedSceneBuckets = new ArrayList<>();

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

    /** Read-side marker (not serialized): {@code schemaVersion} found in the file that was read. */
    public transient int loadedSchemaVersion = GltfJson.CURRENT_SCHEMA_VERSION;

    /**
     * Not serialized: set by {@link SceneBuckets#migrateIfNeeded} when a schema 1 document was migrated
     * in memory; {@link SidecarStore#saveReplay} then keeps a {@code <uuid>.json.v1.bak} copy once.
     */
    public transient boolean migratedFromV1;

    public boolean wasMigratedFromV1() {
        return migratedFromV1;
    }

    public ReplayGltfState() {
    }

    public ReplayGltfState(String replayUuid) {
        this.replayUuid = replayUuid;
    }
}
