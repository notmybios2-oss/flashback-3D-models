package com.flashbackgltf.core.persistence;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Resolves the props visible in one Flashback scene of a replay.
 *
 * <p>Deterministic order: (1) linked World Presets preset by preset (in {@code linkedScenes} order,
 * each in file order), (2) "All Scenes (This Replay)" ({@code replayWideProps}), (3) "This Scene"
 * (the scene's {@link SceneBucket}, found by {@link SceneBuckets#resolveBucket}), then any not yet
 * migrated schema 1 {@code props} (also This Scene). Rules:
 * <ul>
 *   <li>World Preset props whose id is hidden (replay-wide {@code hiddenSharedPropIds} union the
 *       bucket's) or whose {@code visible} flag is false are excluded;</li>
 *   <li>replay props (All Scenes / This Scene) are always included (time-window visibility is the
 *       evaluator's job) and replace any World Preset prop with the same id;</li>
 *   <li>between presets the first linked preset claims an id (even if that copy is excluded);
 *       between replay lists the first occurrence wins (warning);</li>
 *   <li>missing / unreadable / invalidly named presets are skipped with a warning.</li>
 * </ul>
 * Props with a null id never collide. Returned {@link PropDefinition}s are not copied. Never mutates
 * the state.
 */
public final class SceneMerger {

    private SceneMerger() {
    }

    /** Disk-backed loader: returns null for missing presets, rethrows IO errors unchecked. */
    public static Function<String, SceneGltfState> loaderFor(SidecarStore store) {
        Objects.requireNonNull(store, "store");
        return name -> {
            try {
                return store.findScene(name).orElse(null);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    /**
     * @param activeSceneIndex Flashback's {@code EditorState.sceneIndex}
     * @param activeSceneName  name of that Flashback scene (bucket verification / fallback match)
     * @param sceneLoader      returns the World Preset for a name, or null if it does not exist
     * @param warnings         receives human-readable warnings (skipped presets, duplicate ids, fuzzy bucket match)
     * @return immutable list of resolved props
     */
    public static List<ResolvedProp> resolve(ReplayGltfState replay, int activeSceneIndex, String activeSceneName,
            Function<String, SceneGltfState> sceneLoader, Consumer<String> warnings) {
        Objects.requireNonNull(replay, "replay");
        Objects.requireNonNull(sceneLoader, "sceneLoader");
        Consumer<String> warn = warnings == null ? w -> { } : warnings;

        SceneBucket bucket = SceneBuckets.resolveBucket(replay, activeSceneIndex, activeSceneName, warn);
        List<PropDefinition> wide = replay.replayWideProps == null ? List.of() : replay.replayWideProps;
        List<PropDefinition> local = bucket.props == null ? List.of() : bucket.props;
        List<PropDefinition> legacy = replay.props == null ? List.of() : replay.props;

        Set<String> replayIds = new HashSet<>();
        for (List<PropDefinition> list : List.of(wide, local, legacy)) {
            for (PropDefinition p : list) {
                if (p != null && p.id != null) {
                    replayIds.add(p.id);
                }
            }
        }
        Set<String> hidden = new HashSet<>();
        if (replay.hiddenSharedPropIds != null) {
            hidden.addAll(replay.hiddenSharedPropIds);
        }
        if (bucket.hiddenSharedPropIds != null) {
            hidden.addAll(bucket.hiddenSharedPropIds);
        }

        List<ResolvedProp> out = new ArrayList<>();
        Set<String> claimedShared = new HashSet<>();
        Set<String> seenScenes = new HashSet<>();
        List<String> linked = replay.linkedScenes == null ? List.of() : replay.linkedScenes;
        for (String sceneName : linked) {
            if (sceneName == null) {
                continue;
            }
            if (!seenScenes.add(sceneName)) {
                warn.accept("World Preset '" + sceneName + "' is linked more than once; ignoring duplicate link");
                continue;
            }
            if (!SidecarStore.isValidSceneName(sceneName)) {
                warn.accept("Skipping linked World Preset with invalid name '" + sceneName + "'");
                continue;
            }
            SceneGltfState scene;
            try {
                scene = sceneLoader.apply(sceneName);
            } catch (RuntimeException e) {
                warn.accept("Skipping linked World Preset '" + sceneName + "': " + e.getMessage());
                continue;
            }
            if (scene == null) {
                warn.accept("Skipping missing linked World Preset '" + sceneName + "'");
                continue;
            }
            if (scene.props == null) {
                continue;
            }
            for (PropDefinition p : scene.props) {
                if (p == null) {
                    continue;
                }
                if (p.id != null) {
                    if (!claimedShared.add(p.id)) {
                        warn.accept("World Preset prop id '" + p.id + "' in preset '" + sceneName
                                + "' is shadowed by an earlier linked preset");
                        continue;
                    }
                    if (replayIds.contains(p.id) || hidden.contains(p.id)) {
                        continue;
                    }
                }
                if (!p.visible) {
                    continue;
                }
                out.add(new ResolvedProp(p, PropScope.WORLD_PRESET, sceneName));
            }
        }

        Set<String> seenReplay = new HashSet<>();
        addReplayProps(out, wide, PropScope.ALL_SCENES, seenReplay, warn);
        addReplayProps(out, local, PropScope.THIS_SCENE, seenReplay, warn);
        addReplayProps(out, legacy, PropScope.THIS_SCENE, seenReplay, warn);
        return List.copyOf(out);
    }

    private static void addReplayProps(List<ResolvedProp> out, List<PropDefinition> props, PropScope scope,
            Set<String> seen, Consumer<String> warn) {
        for (PropDefinition p : props) {
            if (p == null) {
                continue;
            }
            if (p.id != null && !seen.add(p.id)) {
                warn.accept("Duplicate replay prop id '" + p.id + "'; keeping the first");
                continue;
            }
            out.add(new ResolvedProp(p, scope, null));
        }
    }

    /** {@link #resolve(ReplayGltfState, int, String, Function, Consumer)} for the default scene ("Scene 1"). */
    public static List<ResolvedProp> resolve(ReplayGltfState replay, Function<String, SceneGltfState> sceneLoader,
            Consumer<String> warnings) {
        return resolve(replay, 0, SceneBuckets.DEFAULT_SCENE_NAME, sceneLoader, warnings);
    }

    /** Convenience overload collecting warnings into the given list (default scene). */
    public static List<ResolvedProp> resolve(ReplayGltfState replay, Function<String, SceneGltfState> sceneLoader,
            List<String> warningsOut) {
        return resolve(replay, sceneLoader, (Consumer<String>) warningsOut::add);
    }

    /** Convenience overload collecting warnings into the given list. */
    public static List<ResolvedProp> resolve(ReplayGltfState replay, int activeSceneIndex, String activeSceneName,
            Function<String, SceneGltfState> sceneLoader, List<String> warningsOut) {
        return resolve(replay, activeSceneIndex, activeSceneName, sceneLoader, (Consumer<String>) warningsOut::add);
    }
}
