package com.flashbackgltf.client.scene;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.client.scene.ClientSceneControllerTest.FakeEnv;
import com.flashbackgltf.client.scene.ClientSceneControllerTest.RecordingListener;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.SceneTestSupport;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.ResolvedProp;
import com.flashbackgltf.core.persistence.SceneGltfState;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.TestAssets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M6 fixes on synthetic models only: B1 reload thrash, P1 per-replay UI state, zips, export, save errors. */
class ClientSceneControllerM6Test {

    static final String UUID_A = ClientSceneControllerTest.UUID_A;
    static final String UUID_B = ClientSceneControllerTest.UUID_B;
    static final String RIG = "rig.glb";
    static final String QUAD = "quad.glb";

    @TempDir
    Path dir;
    FakeEnv env;
    RecordingListener listener;
    ClientSceneController ctl;
    SidecarStore store;
    Path models;

    @BeforeEach
    void setUp() throws Exception {
        models = Files.createDirectories(dir.resolve(ClientSceneController.MODELS_DIR));
        Files.write(models.resolve(RIG), TestAssets.riggedGlb());
        Files.write(models.resolve(QUAD), TestAssets.texturedGlb(false));
        env = new FakeEnv(dir);
        listener = new RecordingListener();
        ctl = new ClientSceneController(env, listener);
        store = new SidecarStore(dir);
    }

    static PropDefinition prop(String id, String asset, double x) {
        return ClientSceneControllerTest.prop(id, asset, x);
    }

    void open(String uuid) {
        env.uuid = uuid;
        ctl.clientTick();
        assertEquals(uuid, ctl.getActiveReplayUuid());
    }

    /** Shared scene "street" with prop "s" (RIG) hidden in replay A; replay prop "a" (QUAD). */
    void hiddenSharedSetup() throws Exception {
        SceneGltfState scene = new SceneGltfState("street");
        scene.props.add(prop("s", RIG, 5));
        PropDefinition off = prop("off", RIG, 6);
        off.visible = false;
        scene.props.add(off);
        store.saveScene(scene);
        ReplayGltfState r = new ReplayGltfState(UUID_A);
        r.linkedScenes.add("street");
        r.hiddenSharedPropIds.add("s");
        r.props.add(prop("a", QUAD, 0));
        store.saveReplay(r);
        open(UUID_A);
    }

    // ------------------------------------------------------------------ B1

    @Test
    void hiddenOrInvisibleSharedPropsAreNeverEvictedAndReloadedOnEdits() throws Exception {
        hiddenSharedSetup();
        assertEquals(List.of("a"), ctl.getResolvedProps().stream().map(rp -> rp.prop().id).toList(),
                "hidden + invisible shared props get no render slot");
        assertNotNull(ctl.loadAssetForInspection(RIG), "UI inspection of the expanded hidden row");
        long loads = ctl.modelLoadCount();
        for (int i = 0; i < 25; i++) { // e.g. a gizmo drag: one updateProp per frame
            PropDefinition a = ctl.findProp("a").prop();
            a.position = new Vector3d(i, 64, 0);
            assertTrue(ctl.updateProp(a));
            assertNotNull(ctl.loadAssetForInspection(RIG));
        }
        assertEquals(loads, ctl.modelLoadCount(), "no model re-parse during edits");
        assertTrue(listener.unloaded.isEmpty(), "no texture release / RenderType churn");
        assertTrue(ctl.isAssetCached(RIG));

        // unhiding binds the cached asset without another parse
        assertTrue(ctl.setSharedPropHidden("s", false));
        assertEquals(loads, ctl.modelLoadCount());
        assertNotNull(ctl.getPosedProp("s"));

        // explicit reload / close still release everything
        ctl.reloadAssetsOnly();
        assertTrue(ctl.modelLoadCount() > loads);
        env.uuid = null;
        ctl.clientTick();
        assertFalse(ctl.isAssetCached(RIG));
    }

    @Test
    void failedModelLoadsAreMemoizedUntilTheFileChanges() throws Exception {
        Files.writeString(models.resolve("broken.glb"), "not a glb");
        open(UUID_A);
        String id = ctl.addProp(prop(null, "broken.glb", 0));
        String missing = ctl.addProp(prop(null, "nope/missing.glb", 1));
        assertNotNull(ctl.getPropLoadError(id));
        assertNotNull(ctl.getPropLoadError(missing));
        long loads = ctl.modelLoadCount();
        for (int i = 0; i < 30; i++) { // per-frame UI calls + edits
            assertNull(ctl.loadAssetForInspection("broken.glb"));
            assertNull(ctl.loadAssetForInspection("nope/missing.glb"));
            PropDefinition p = ctl.findProp(id).prop();
            p.name = "n" + i;
            ctl.updateProp(p);
        }
        assertEquals(loads, ctl.modelLoadCount(), "broken files are not re-parsed every frame");
        assertNotNull(ctl.getAssetLoadError("broken.glb"));

        Path broken = models.resolve("broken.glb");
        FileTime before = Files.getLastModifiedTime(broken);
        Files.write(broken, TestAssets.riggedGlb());
        Files.setLastModifiedTime(broken, FileTime.fromMillis(before.toMillis() + 5_000));
        for (int i = 0; i < ClientSceneController.HOT_RELOAD_INTERVAL_TICKS; i++) {
            ctl.clientTick();
        }
        assertNull(ctl.getPropLoadError(id), "fixed file is picked up by hot-reload");
        assertNotNull(ctl.getPosedProp(id));
    }

    // ------------------------------------------------------------------ P1

    @Test
    void expandingASharedRowWritesOnlyThePerReplaySidecarWithoutARebuild() throws Exception {
        SceneGltfState scene = new SceneGltfState("street");
        scene.props.add(prop("s", RIG, 5));
        store.saveScene(scene);
        ReplayGltfState r = new ReplayGltfState(UUID_A);
        r.linkedScenes.add("street");
        store.saveReplay(r);
        open(UUID_A);
        byte[] sceneBytes = Files.readAllBytes(store.scenePath("street"));
        FileTime sceneTime = Files.getLastModifiedTime(store.scenePath("street"));
        List<ResolvedProp> resolved = ctl.getResolvedProps();
        PosedInstance posed = ctl.getPosedProp("s");
        int writes = ctl.diskWrites();

        assertTrue(ctl.setPropExpanded("s", true));
        assertTrue(ctl.isPropExpanded("s"));
        assertFalse(ctl.findProp("s").prop().collapsed, "runtime mirror updated");
        assertSame(resolved, ctl.getResolvedProps(), "no SceneMerger re-merge / rebuild");
        assertSame(posed, ctl.getPosedProp("s"));
        assertEquals(writes + 1, ctl.diskWrites(), "only the replay sidecar is written");
        assertArrayEquals(sceneBytes, Files.readAllBytes(store.scenePath("street")), "shared scene untouched");
        assertEquals(sceneTime, Files.getLastModifiedTime(store.scenePath("street")));
        assertTrue(store.loadReplay(UUID_A).expandedPropIds.contains("s"));
        assertFalse(ctl.setPropExpanded("s", true), "no-op");

        // per-replay colour override for the shared prop
        assertTrue(ctl.setTrackColourOverride("s", 0xFF00AA));
        assertEquals(0xFF00AA, ctl.trackColourOf(ctl.findProp("s").prop()));
        assertArrayEquals(sceneBytes, Files.readAllBytes(store.scenePath("street")));

        // replay B linking the same scene keeps its own UI state
        ReplayGltfState rb = new ReplayGltfState(UUID_B);
        rb.linkedScenes.add("street");
        store.saveReplay(rb);
        open(UUID_B);
        assertFalse(ctl.isPropExpanded("s"));
        assertTrue(ctl.findProp("s").prop().collapsed);
        assertNull(ctl.trackColourOf(ctl.findProp("s").prop()));
        open(UUID_A);
        assertTrue(ctl.isPropExpanded("s"), "restored from gltf_states/<A>.json");
        assertFalse(ctl.findProp("s").prop().collapsed);
    }

    @Test
    void legacyCollapsedFlagsMigrateIntoPerReplayState() throws Exception {
        Files.createDirectories(dir.resolve(SidecarStore.STATES_DIR));
        Files.writeString(store.replayPath(UUID_A), "{\"schemaVersion\":1,\"replayUuid\":\"" + UUID_A
                + "\",\"props\":[{\"id\":\"old\",\"assetPath\":\"rig.glb\",\"collapsed\":false},"
                + "{\"id\":\"closed\",\"assetPath\":\"rig.glb\"}]}");
        open(UUID_A);
        assertTrue(ctl.isPropExpanded("old"));
        assertFalse(ctl.findProp("old").prop().collapsed);
        assertFalse(ctl.isPropExpanded("closed"));
        assertTrue(ctl.setPropExpanded("old", false));
        ReplayGltfState saved = store.loadReplay(UUID_A);
        assertTrue(saved.expandedPropIds.isEmpty());
        assertFalse(saved.legacyUiState, "new format written");
    }

    // ------------------------------------------------------------------ UX #12 multi-model zips

    @Test
    void multiModelZipsAreListedPerEntryAndLoadableBySubPath() throws Exception {
        TestAssets.multiModelZip(models.resolve("pack.zip"));
        TestAssets.writeZip(models.resolve("single.zip"),
                java.util.Map.of("inner/only.glb", TestAssets.texturedGlb(true)));
        open(UUID_A);
        assertEquals(List.of("pack.zip!/a.glb", "pack.zip!/sub/b.glb", QUAD, RIG, "single.zip"),
                ctl.getAvailableModelFiles());
        String a = ctl.addProp(prop(null, "pack.zip!/a.glb", 0));
        String b = ctl.addProp(prop(null, "pack.zip!/sub/b.glb", 1));
        String s1 = ctl.addProp(prop(null, "single.zip", 2));
        String s2 = ctl.addProp(prop(null, "single.zip!/inner/only.glb", 3));
        env.tick = 0;
        List<RenderableProp> vis = ctl.evaluateVisibleProps();
        assertEquals(4, vis.size());
        assertEquals(TestAssets.RIGGED_TRIANGLES, ctl.getPosedProp(a) == null ? -1
                : vis.stream().filter(v -> v.id().equals(a)).findFirst().orElseThrow().asset().totalTriangleCount());
        assertNull(ctl.getPropLoadError(b));
        assertNull(ctl.getPropLoadError(s1));
        assertNull(ctl.getPropLoadError(s2));
        String ambiguous = ctl.addProp(prop(null, "pack.zip", 4));
        assertTrue(ctl.getPropLoadError(ambiguous).contains("ambiguous"));
    }

    // ------------------------------------------------------------------ export pre-flight

    @Test
    void firstExportFrameSyncsAReplaySwitchBeforeTheClientTick() throws Exception {
        ReplayGltfState ra = new ReplayGltfState(UUID_A);
        ra.props.add(prop("a", QUAD, 0));
        store.saveReplay(ra);
        ReplayGltfState rb = new ReplayGltfState(UUID_B);
        rb.props.add(prop("b", RIG, 0));
        store.saveReplay(rb);
        open(UUID_A);
        env.uuid = UUID_B; // export queue opened the next replay, render happens before END_CLIENT_TICK
        env.exporting = true;
        List<RenderableProp> vis = ctl.evaluateVisibleProps();
        assertEquals(UUID_B, ctl.getActiveReplayUuid());
        assertEquals(List.of("b"), vis.stream().map(RenderableProp::id).toList());

        env.exporting = false;
        env.uuid = UUID_A;
        ctl.evaluateVisibleProps();
        assertEquals(UUID_B, ctl.getActiveReplayUuid(), "outside export the switch waits for the client tick");
    }

    // ------------------------------------------------------------------ B10 save error surfacing

    @Test
    void saveFailuresAreSurfacedAndClearedOnTheNextSuccessfulSave() throws Exception {
        open(UUID_A);
        Path replayFile = store.replayPath(UUID_A);
        Files.createDirectories(replayFile.resolve("blocker")); // a non-empty directory cannot be replaced
        ctl.addProp(prop("a", QUAD, 0));
        assertNotNull(ctl.lastSaveError(), "error exposed instead of 'Saving...' forever");
        assertTrue(ctl.lastSaveError().startsWith("replay state: "), ctl.lastSaveError());
        assertTrue(ctl.isDirty(), "edit kept in memory for the retry");

        Files.delete(replayFile.resolve("blocker"));
        Files.delete(replayFile);
        assertEquals(1, ctl.saveAllDirty());
        assertNull(ctl.lastSaveError());
        assertFalse(ctl.isDirty());
        assertEquals(1, SceneTestSupport.thisScene(store.loadReplay(UUID_A)).size());
    }
}
