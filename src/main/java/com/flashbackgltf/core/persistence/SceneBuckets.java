package com.flashbackgltf.core.persistence;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Pure helpers for the per-Flashback-scene buckets of {@link ReplayGltfState} (schema 2): lossless
 * schema 1 migration, read-only bucket resolution (used on load and while exporting, where Flashback's
 * {@code EditorState.copy()} hands out fresh scene objects) and the deleted-scene trash.
 */
public final class SceneBuckets {

    /** Flashback's default name of the first scene ({@code new EditorScene("Scene 1")}). */
    public static final String DEFAULT_SCENE_NAME = "Scene 1";
    /** At most this many deleted-scene entries are kept (oldest dropped first). */
    public static final int MAX_TRASHED = 20;

    private SceneBuckets() {
    }

    /** Flashback's default name for the scene at {@code index} ("Scene 1" for 0). */
    public static String defaultName(int index) {
        return "Scene " + (Math.max(0, index) + 1);
    }

    private static String nameOr(String name, int index) {
        return name == null || name.isBlank() ? defaultName(index) : name;
    }

    // ------------------------------------------------------------------ migration

    /** True when the state still carries schema 1 data (flat props / replay-wide hidden ids or version 1). */
    public static boolean needsMigration(ReplayGltfState state) {
        Objects.requireNonNull(state, "state");
        return state.loadedSchemaVersion < 2
                || (state.props != null && !state.props.isEmpty())
                || (state.sceneBuckets.isEmpty() && state.hiddenSharedPropIds != null
                        && !state.hiddenSharedPropIds.isEmpty());
    }

    /**
     * Lossless schema 1 -&gt; 2 migration in memory (never writes): moves the flat {@code props} and the
     * replay-wide {@code hiddenSharedPropIds} into the bucket of the initial scene, creating empty
     * buckets {@code 0..initialSceneIndex-1} when needed, and clears the legacy lists. Sets
     * {@link ReplayGltfState#migratedFromV1} when the document was schema 1. Idempotent.
     *
     * @return true when something was migrated
     */
    public static boolean migrateIfNeeded(ReplayGltfState state, int initialSceneIndex, String initialSceneName) {
        Objects.requireNonNull(state, "state");
        normalizeLists(state);
        if (!needsMigration(state)) {
            return false;
        }
        int index = Math.max(0, initialSceneIndex);
        String name = nameOr(initialSceneName, index);
        SceneBucket target = ensureBucket(state, index, name);
        Set<String> ids = new HashSet<>();
        for (PropDefinition p : target.props) {
            if (p != null && p.id != null) {
                ids.add(p.id);
            }
        }
        for (PropDefinition p : state.props) {
            if (p != null && (p.id == null || ids.add(p.id))) {
                target.props.add(p);
            }
        }
        state.props.clear();
        for (String id : state.hiddenSharedPropIds) {
            if (id != null && !target.hiddenSharedPropIds.contains(id)) {
                target.hiddenSharedPropIds.add(id);
            }
        }
        state.hiddenSharedPropIds.clear();
        if (state.loadedSchemaVersion < 2) {
            state.migratedFromV1 = true;
        }
        state.loadedSchemaVersion = GltfJson.CURRENT_SCHEMA_VERSION;
        state.schemaVersion = GltfJson.CURRENT_SCHEMA_VERSION;
        return true;
    }

    /**
     * Returns the bucket with {@code index}, creating it (named {@code name}) and any missing lower
     * index (default names) first. Buckets stay sorted by index.
     */
    public static SceneBucket ensureBucket(ReplayGltfState state, int index, String name) {
        normalizeLists(state);
        SceneBucket found = findByIndex(state, index);
        if (found != null) {
            return found;
        }
        for (int i = 0; i <= index; i++) {
            if (findByIndex(state, i) == null) {
                state.sceneBuckets.add(new SceneBucket(i, i == index ? nameOr(name, i) : defaultName(i)));
            }
        }
        state.sceneBuckets.sort((a, b) -> Integer.compare(a.index, b.index));
        return findByIndex(state, index);
    }

    /** First bucket whose {@code index} matches, or null. */
    public static SceneBucket findByIndex(ReplayGltfState state, int index) {
        if (state.sceneBuckets == null) {
            return null;
        }
        for (SceneBucket b : state.sceneBuckets) {
            if (b != null && b.index == index) {
                return b;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ resolution

    /**
     * Read-only bucket lookup for a Flashback scene (initial load, and every frame while exporting).
     * Priority: exact {@code (index, nameHint)}; the only bucket named {@code activeNameHint}; the bucket
     * at {@code activeIndex}; otherwise a fresh, detached, empty bucket. Never throws, never mutates the
     * state; a detached result must not be edited.
     */
    public static SceneBucket resolveBucket(ReplayGltfState state, int activeIndex, String activeNameHint,
            Consumer<String> warningSink) {
        Consumer<String> warn = warningSink == null ? w -> { } : warningSink;
        String name = activeNameHint == null ? "" : activeNameHint;
        List<SceneBucket> buckets = state == null || state.sceneBuckets == null ? List.of() : state.sceneBuckets;
        for (SceneBucket b : buckets) {
            if (b != null && b.index == activeIndex && name.equals(b.nameHint)) {
                return b;
            }
        }
        if (!name.isEmpty()) {
            SceneBucket unique = null;
            int matches = 0;
            for (SceneBucket b : buckets) {
                if (b != null && name.equals(b.nameHint)) {
                    unique = b;
                    matches++;
                }
            }
            if (matches == 1) {
                warn.accept("Scene '" + name + "' matched by name (stored index " + unique.index
                        + ", Flashback index " + activeIndex + ")");
                return unique;
            }
        }
        for (SceneBucket b : buckets) {
            if (b != null && b.index == activeIndex) {
                warn.accept("Scene " + (activeIndex + 1) + " matched by index (stored name '" + b.nameHint
                        + "', Flashback name '" + name + "')");
                return b;
            }
        }
        return new SceneBucket(activeIndex, name);
    }

    /** True when {@code bucket} is one of the state's own buckets (identity). */
    public static boolean isAttached(ReplayGltfState state, SceneBucket bucket) {
        if (state == null || state.sceneBuckets == null || bucket == null) {
            return false;
        }
        for (SceneBucket b : state.sceneBuckets) {
            if (b == bucket) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ deleted scenes

    /**
     * Moves the props / per-scene hides of a deleted scene's bucket into the trash (capped at
     * {@link #MAX_TRASHED}, oldest dropped). Empty buckets are not trashed. The bucket itself is NOT
     * removed from {@code sceneBuckets} (the caller re-indexes).
     *
     * @param deletedAtEpochMs supplied by the caller (core has no wall clock)
     * @return the trash entry, or null when the bucket was empty
     */
    public static TrashedSceneBucket trash(ReplayGltfState state, SceneBucket bucket, long deletedAtEpochMs) {
        Objects.requireNonNull(state, "state");
        if (bucket == null || bucket.isEmpty()) {
            return null;
        }
        normalizeLists(state);
        TrashedSceneBucket t = new TrashedSceneBucket(bucket.nameHint, deletedAtEpochMs, bucket.props,
                bucket.hiddenSharedPropIds);
        state.trashedSceneBuckets.add(t);
        while (state.trashedSceneBuckets.size() > MAX_TRASHED) {
            state.trashedSceneBuckets.remove(0);
        }
        return t;
    }

    /** Sets every bucket's {@code index} to its list position. */
    public static void reindex(List<SceneBucket> buckets) {
        for (int i = 0; i < buckets.size(); i++) {
            buckets.get(i).index = i;
        }
    }

    /** Every prop id stored anywhere in the replay sidecar (all buckets, replay-wide, legacy, trash). */
    public static Set<String> allPropIds(ReplayGltfState state) {
        Set<String> ids = new HashSet<>();
        if (state == null) {
            return ids;
        }
        addIds(ids, state.props);
        addIds(ids, state.replayWideProps);
        if (state.sceneBuckets != null) {
            for (SceneBucket b : state.sceneBuckets) {
                if (b != null) {
                    addIds(ids, b.props);
                }
            }
        }
        if (state.trashedSceneBuckets != null) {
            for (TrashedSceneBucket t : state.trashedSceneBuckets) {
                if (t != null) {
                    addIds(ids, t.props);
                }
            }
        }
        return ids;
    }

    private static void addIds(Set<String> ids, List<PropDefinition> props) {
        if (props == null) {
            return;
        }
        for (PropDefinition p : props) {
            if (p != null && p.id != null) {
                ids.add(p.id);
            }
        }
    }

    /** Replaces null collections with empty mutable ones (POJOs built by hand or by Gson). */
    public static void normalizeLists(ReplayGltfState s) {
        if (s.props == null) {
            s.props = new ArrayList<>();
        }
        if (s.hiddenSharedPropIds == null) {
            s.hiddenSharedPropIds = new ArrayList<>();
        }
        if (s.sceneBuckets == null) {
            s.sceneBuckets = new ArrayList<>();
        }
        s.sceneBuckets.removeIf(Objects::isNull);
        for (SceneBucket b : s.sceneBuckets) {
            if (b.nameHint == null) {
                b.nameHint = "";
            }
            if (b.props == null) {
                b.props = new ArrayList<>();
            }
            if (b.hiddenSharedPropIds == null) {
                b.hiddenSharedPropIds = new ArrayList<>();
            }
        }
        if (s.replayWideProps == null) {
            s.replayWideProps = new ArrayList<>();
        }
        if (s.trashedSceneBuckets == null) {
            s.trashedSceneBuckets = new ArrayList<>();
        }
        s.trashedSceneBuckets.removeIf(Objects::isNull);
        for (TrashedSceneBucket t : s.trashedSceneBuckets) {
            if (t.nameHint == null) {
                t.nameHint = "";
            }
            if (t.props == null) {
                t.props = new ArrayList<>();
            }
            if (t.hiddenSharedPropIds == null) {
                t.hiddenSharedPropIds = new ArrayList<>();
            }
        }
    }
}
