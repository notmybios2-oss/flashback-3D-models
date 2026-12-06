package com.flashbackgltf.core.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SceneMergerTest {

    static final String UUID_A = "123e4567-e89b-12d3-a456-426614174000";

    static PropDefinition prop(String id, boolean visible) {
        PropDefinition p = new PropDefinition();
        p.id = id;
        p.name = id;
        p.visible = visible;
        return p;
    }

    static SceneGltfState scene(String name, PropDefinition... props) {
        SceneGltfState s = new SceneGltfState(name);
        s.props.addAll(List.of(props));
        return s;
    }

    private static List<String> describe(List<ResolvedProp> r) {
        return r.stream().map(p -> p.scope() + ":" + (p.sceneName() == null ? "-" : p.sceneName()) + ":" + p.prop().id)
                .toList();
    }

    @Test
    void mergeOrderVisibilityHiddenAndOverrides() {
        Map<String, SceneGltfState> scenes = new HashMap<>();
        PropDefinition a1 = prop("a1", true);
        scenes.put("A", scene("A", a1, prop("a2-invisible", false), prop("dup", true), prop("over", true),
                prop("hidden", true)));
        scenes.put("B", scene("B", prop("dup", true), prop("b1", true)));

        ReplayGltfState r = new ReplayGltfState(UUID_A);
        r.linkedScenes.addAll(List.of("A", "missing", "B"));
        r.hiddenSharedPropIds.add("hidden");
        PropDefinition over = prop("over", false);
        r.props.add(prop("r1", false)); // per-replay props ignore the visible flag
        r.props.add(over);

        List<String> warnings = new ArrayList<>();
        List<ResolvedProp> out = SceneMerger.resolve(r, scenes::get, warnings);

        assertEquals(List.of("WORLD_PRESET:A:a1", "WORLD_PRESET:A:dup", "WORLD_PRESET:B:b1", "THIS_SCENE:-:r1", "THIS_SCENE:-:over"),
                describe(out));
        assertSame(a1, out.get(0).prop());
        assertSame(over, out.get(4).prop());
        assertNull(out.get(3).sceneName());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("missing")), warnings.toString());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("'dup'")), warnings.toString());
        assertThrows(UnsupportedOperationException.class, () -> out.add(out.get(0)));
    }

    @Test
    void firstSceneClaimsIdEvenWhenInvisible() {
        Map<String, SceneGltfState> scenes = Map.of(
                "A", scene("A", prop("x", false)),
                "B", scene("B", prop("x", true)));
        ReplayGltfState r = new ReplayGltfState(UUID_A);
        r.linkedScenes.addAll(List.of("A", "B"));
        assertTrue(SceneMerger.resolve(r, scenes::get, new ArrayList<String>()).isEmpty());
    }

    @Test
    void loaderFailuresAndBadNamesAreWarnings() {
        Function<String, SceneGltfState> loader = name -> {
            throw new IllegalStateException("boom " + name);
        };
        ReplayGltfState r = new ReplayGltfState(UUID_A);
        r.linkedScenes.addAll(List.of("A", "../evil", "A"));
        r.props.add(prop("r", true));
        r.props.add(prop("r", true));
        List<String> warnings = new ArrayList<>();
        List<ResolvedProp> out = SceneMerger.resolve(r, loader, warnings::add);
        assertEquals(List.of("THIS_SCENE:-:r"), describe(out));
        assertEquals(4, warnings.size(), warnings.toString());
    }

    @Test
    void resolvedPropValidatesScope() {
        PropDefinition p = prop("p", true);
        assertThrows(IllegalArgumentException.class, () -> new ResolvedProp(p, com.flashbackgltf.core.persistence.PropScope.WORLD_PRESET, null));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedProp(p, com.flashbackgltf.core.persistence.PropScope.THIS_SCENE, "A"));
    }

    @Test
    void diskBackedLoader(@TempDir Path dir) throws IOException {
        SidecarStore store = new SidecarStore(dir);
        store.saveScene(scene("Monde_1", prop("s", true)));
        ReplayGltfState r = new ReplayGltfState(UUID_A);
        r.linkedScenes.addAll(List.of("Monde_1", "gone"));
        store.saveReplay(r);
        List<String> warnings = new ArrayList<>();
        List<ResolvedProp> out = SceneMerger.resolve(store.loadReplay(UUID_A), SceneMerger.loaderFor(store), warnings);
        assertEquals(List.of("WORLD_PRESET:Monde_1:s"), describe(out));
        assertEquals(1, warnings.size());
    }
}
