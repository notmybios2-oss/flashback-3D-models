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
 * Resolves the props active in a replay from its linked scenes plus its own props.
 *
 * <p>Order: shared props scene by scene (in {@code linkedScenes} order, each scene in file order),
 * then per-replay props. Rules:
 * <ul>
 *   <li>shared props whose id is in {@code hiddenSharedPropIds} or whose {@code visible} flag is
 *       false are excluded;</li>
 *   <li>per-replay props are always included (time-window visibility is the evaluator's job);</li>
 *   <li>a per-replay prop replaces any shared prop with the same id;</li>
 *   <li>between scenes the first linked scene claims an id (even if that copy is excluded);</li>
 *   <li>missing / unreadable / invalidly named scenes are skipped with a warning.</li>
 * </ul>
 * Props with a null id never collide. Returned {@link PropDefinition}s are not copied.
 */
public final class SceneMerger {

    private SceneMerger() {
    }

    /** Disk-backed loader: returns null for missing scenes, rethrows IO errors unchecked. */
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
     * @param sceneLoader returns the scene for a name, or null if it does not exist
     * @param warnings    receives human-readable warnings (skipped scenes, duplicate ids)
     * @return immutable list of resolved props
     */
    public static List<ResolvedProp> resolve(ReplayGltfState replay, Function<String, SceneGltfState> sceneLoader,
            Consumer<String> warnings) {
        Objects.requireNonNull(replay, "replay");
        Objects.requireNonNull(sceneLoader, "sceneLoader");
        Consumer<String> warn = warnings == null ? w -> { } : warnings;

        List<PropDefinition> replayProps = replay.props == null ? List.of() : replay.props;
        Set<String> replayIds = new HashSet<>();
        for (PropDefinition p : replayProps) {
            if (p != null && p.id != null) {
                replayIds.add(p.id);
            }
        }
        Set<String> hidden = replay.hiddenSharedPropIds == null
                ? Set.of() : new HashSet<>(replay.hiddenSharedPropIds);

        List<ResolvedProp> out = new ArrayList<>();
        Set<String> claimedShared = new HashSet<>();
        Set<String> seenScenes = new HashSet<>();
        List<String> linked = replay.linkedScenes == null ? List.of() : replay.linkedScenes;
        for (String sceneName : linked) {
            if (sceneName == null) {
                continue;
            }
            if (!seenScenes.add(sceneName)) {
                warn.accept("Scene '" + sceneName + "' is linked more than once; ignoring duplicate link");
                continue;
            }
            if (!SidecarStore.isValidSceneName(sceneName)) {
                warn.accept("Skipping linked scene with invalid name '" + sceneName + "'");
                continue;
            }
            SceneGltfState scene;
            try {
                scene = sceneLoader.apply(sceneName);
            } catch (RuntimeException e) {
                warn.accept("Skipping linked scene '" + sceneName + "': " + e.getMessage());
                continue;
            }
            if (scene == null) {
                warn.accept("Skipping missing linked scene '" + sceneName + "'");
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
                        warn.accept("Shared prop id '" + p.id + "' in scene '" + sceneName
                                + "' is shadowed by an earlier linked scene");
                        continue;
                    }
                    if (replayIds.contains(p.id) || hidden.contains(p.id)) {
                        continue;
                    }
                }
                if (!p.visible) {
                    continue;
                }
                out.add(new ResolvedProp(p, ResolvedProp.Scope.SHARED, sceneName));
            }
        }

        Set<String> seenReplay = new HashSet<>();
        for (PropDefinition p : replayProps) {
            if (p == null) {
                continue;
            }
            if (p.id != null && !seenReplay.add(p.id)) {
                warn.accept("Duplicate per-replay prop id '" + p.id + "'; keeping the first");
                continue;
            }
            out.add(new ResolvedProp(p, ResolvedProp.Scope.REPLAY, null));
        }
        return List.copyOf(out);
    }

    /** Convenience overload collecting warnings into the given list. */
    public static List<ResolvedProp> resolve(ReplayGltfState replay, Function<String, SceneGltfState> sceneLoader,
            List<String> warningsOut) {
        return resolve(replay, sceneLoader, (Consumer<String>) warningsOut::add);
    }
}
