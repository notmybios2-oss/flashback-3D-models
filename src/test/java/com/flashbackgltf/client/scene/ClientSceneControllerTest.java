package com.flashbackgltf.client.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.AssetTestSupport;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.SceneTestSupport;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.ResolvedProp;
import com.flashbackgltf.core.persistence.SceneGltfState;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.TestAssets;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientSceneControllerTest {

    static final String UUID_A = "0f8e2c1a-1111-4b6e-9d7a-00000000000a";
    static final String UUID_B = "0f8e2c1a-2222-4b6e-9d7a-00000000000b";
    static final String CAM = "cam.glb";
    static final String PSX_ZIP = "psx.zip";
    static final String REAL_CAM_ZIP = "weathered-cctv-security-camera-rigged.zip";
    static final String REAL_PSX_ZIP = "sony-camera-psx-lowpoly.zip";
    int camTris;
    int psxTris;

    static final class FakeEnv implements ReplayEnvironment {
        final Path dir;
        String uuid;
        boolean exporting;
        double tick;

        FakeEnv(Path dir) {
            this.dir = dir;
        }

        @Override public Path dataDirectory() { return dir; }
        @Override public String activeReplayUuid() { return uuid; }
        @Override public boolean exporting() { return exporting; }
        @Override public double currentTick() { return uuid == null ? Double.NaN : tick; }
    }

    static final class RecordingListener implements AssetLifecycleListener {
        final List<String> unloaded = new ArrayList<>();
        int allUnloaded;

        @Override public void onAssetUnloaded(String assetKey) { unloaded.add(assetKey); }
        @Override public void onAllAssetsUnloaded() { allUnloaded++; }
    }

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
        if (AssetTestSupport.hasTestModel(REAL_CAM_ZIP) && AssetTestSupport.hasTestModel(REAL_PSX_ZIP)) {
            try (ZipFile zf = new ZipFile(AssetTestSupport.testModel(REAL_CAM_ZIP).toFile());
                    InputStream in = zf.getInputStream(zf.getEntry("source/security_cam.glb"))) {
                Files.copy(in, models.resolve(CAM));
            }
            Files.copy(AssetTestSupport.testModel(REAL_PSX_ZIP), models.resolve(PSX_ZIP));
            camTris = 1022;
            psxTris = 68;
        } else {
            // self-contained fallback (test_models/ is optional): same layout, synthetic models
            Files.write(models.resolve(CAM), TestAssets.riggedGlb());
            TestAssets.writeZip(models.resolve(PSX_ZIP),
                    java.util.Map.of("source/sony camera psx.glb", TestAssets.texturedGlb(true)));
            camTris = TestAssets.RIGGED_TRIANGLES;
            psxTris = TestAssets.TEXTURED_TRIANGLES;
        }
        Files.createDirectories(models.resolve("sub"));
        Files.writeString(models.resolve("sub/readme.txt"), "not a model");
        env = new FakeEnv(dir);
        listener = new RecordingListener();
        ctl = new ClientSceneController(env, listener);
        store = new SidecarStore(dir);
    }

    static PropDefinition prop(String id, String asset, double x) {
        PropDefinition p = new PropDefinition();
        p.id = id;
        p.assetPath = asset;
        p.position = new Vector3d(x, 64, 0);
        return p;
    }

    void ticks(int n) {
        for (int i = 0; i < n; i++) {
            ctl.clientTick();
        }
    }

    /** Rewrites a file with new content and a strictly newer mtime so the stamp always changes. */
    static void touch(Path p, String content) throws Exception {
        FileTime before = Files.getLastModifiedTime(p);
        if (content != null) {
            Files.writeString(p, content);
        }
        Files.setLastModifiedTime(p, FileTime.fromMillis(before.toMillis() + 5_000));
    }

    void writeReplay(String uuid, String sceneLink, PropDefinition... props) throws Exception {
        ReplayGltfState s = new ReplayGltfState(uuid);
        if (sceneLink != null) {
            s.linkedScenes.add(sceneLink);
        }
        s.props.addAll(List.of(props));
        store.saveReplay(s);
    }

    // ------------------------------------------------------------------ lifecycle

    @Test
    void lifecycleOpenSwitchCloseWithGlbAndZipResolution() throws Exception {
        assertTrue(ctl.evaluateVisibleProps().isEmpty(), "no replay");
        ctl.clientTick();
        assertNull(ctl.getActiveReplayUuid());

        SceneGltfState scene = new SceneGltfState("street");
        scene.props.add(prop("shared-psx", PSX_ZIP, 5));
        scene.props.add(prop("shared-psx-entry", PSX_ZIP + "!/source/sony camera psx.glb", 9));
        store.saveScene(scene);
        writeReplay(UUID_A, "street", prop("cam-1", CAM, 0));
        writeReplay(UUID_B, null, prop("cam-b", CAM, 1));

        env.uuid = UUID_A;
        ctl.clientTick();
        assertEquals(UUID_A, ctl.getActiveReplayUuid());
        assertEquals(3, ctl.getResolvedProps().size());
        assertEquals(com.flashbackgltf.core.persistence.PropScope.WORLD_PRESET, ctl.getResolvedProps().get(0).scope());
        List<RenderableProp> vis = ctl.evaluateVisibleProps();
        assertEquals(3, vis.size());
        RenderableProp cam = vis.stream().filter(r -> r.id().equals("cam-1")).findFirst().orElseThrow();
        assertEquals(camTris, cam.asset().totalTriangleCount(), ".glb resolved from gltf_models/");
        RenderableProp psx = vis.stream().filter(r -> r.id().equals("shared-psx")).findFirst().orElseThrow();
        assertEquals(psxTris, psx.asset().totalTriangleCount(), ".zip resolved (single model entry)");
        RenderableProp psxEntry = vis.stream().filter(r -> r.id().equals("shared-psx-entry")).findFirst().orElseThrow();
        assertEquals(psxTris, psxEntry.asset().totalTriangleCount(), "zip!/entry resolved");
        assertTrue(cam.assetKey().matches("[a-z0-9_]+"), cam.assetKey());
        assertEquals(List.of(CAM, PSX_ZIP), ctl.getAvailableModelFiles());
        assertEquals(List.of("street"), ctl.getAvailableSceneNames());

        env.uuid = UUID_B;
        ctl.clientTick();
        assertEquals(1, listener.allUnloaded, "switch releases all assets");
        assertEquals(UUID_B, ctl.getActiveReplayUuid());
        assertEquals(List.of("cam-b"), ctl.getResolvedProps().stream().map(r -> r.prop().id).toList());

        env.uuid = null;
        ctl.clientTick();
        assertEquals(2, listener.allUnloaded, "close releases all assets");
        assertNull(ctl.getActiveReplayUuid());
        assertNull(ctl.getReplayState());
        assertTrue(ctl.evaluateVisibleProps().isEmpty());
        assertNull(ctl.getPosedProp("cam-b"));
    }

    @Test
    void missingSidecarOpensEmptyAndMissingModelIsSkipped() throws Exception {
        env.uuid = UUID_A;
        ctl.clientTick();
        assertNotNull(ctl.getReplayState());
        assertTrue(ctl.getResolvedProps().isEmpty());
        assertFalse(Files.exists(store.replayPath(UUID_A)), "opening never writes");

        String id = ctl.addProp(prop(null, "does/not/exist.glb", 0));
        assertNotNull(ctl.getPropLoadError(id));
        assertNull(ctl.getPosedProp(id));
        assertTrue(ctl.evaluateVisibleProps().isEmpty(), "failed models are not rendered");
    }

    // ------------------------------------------------------------------ evaluation

    @Test
    void everyPropGetsItsOwnPosedInstanceAndEvaluationIsCachedPerTick() throws Exception {
        PropDefinition late = prop("late", CAM, 20);
        late.visibleStartTick = 100.0;
        writeReplay(UUID_A, null, prop("a", CAM, 0), prop("b", CAM, 10), late);
        env.uuid = UUID_A;
        ctl.clientTick();

        env.tick = 0;
        List<RenderableProp> vis = ctl.evaluateVisibleProps();
        assertEquals(List.of("a", "b"), vis.stream().map(RenderableProp::id).toList());
        PosedInstance pa = ctl.getPosedProp("a");
        PosedInstance pb = ctl.getPosedProp("b");
        assertNotSame(pa, pb, "dedicated instance per prop");
        assertNotSame(pa.posedPrimitives()[0].posedPositions(), pb.posedPrimitives()[0].posedPositions());
        assertSame(vis.get(0).asset(), vis.get(1).asset(), "asset shared per path");
        assertEquals(0.0, pa.worldPosition().x, 0.0);
        assertEquals(10.0, pb.worldPosition().x, 0.0);

        assertSame(vis, ctl.evaluateVisibleProps(), "same tick -> cached list");
        env.tick = 150.5;
        List<RenderableProp> later = ctl.evaluateVisibleProps();
        assertEquals(List.of("a", "b", "late"), later.stream().map(RenderableProp::id).toList());
        assertEquals(150.5, ctl.getPosedProp("late").tick(), 0.0);

        env.tick = Double.NaN;
        assertTrue(ctl.evaluateVisibleProps().isEmpty(), "NaN tick renders nothing");
    }

    // ------------------------------------------------------------------ CRUD

    @Test
    void crudAssignsIdsSortsKeyframesAndPersists() throws Exception {
        env.uuid = UUID_A;
        ctl.clientTick();
        ctl.setAutoSave(false); // manual-save semantics; auto-save is covered by autoSave* tests

        PropDefinition p = prop(null, CAM, 0);
        p.transformKeyframes = List.of(
                new TransformKeyframe(40, new Vector3d(4, 64, 0), new Quaternionf(), new Vector3f(1), InterpolationMode.LINEAR),
                new TransformKeyframe(0, new Vector3d(0, 64, 0), new Quaternionf(), new Vector3f(1), InterpolationMode.LINEAR),
                new TransformKeyframe(20, new Vector3d(2, 64, 0), new Quaternionf(), new Vector3f(1), InterpolationMode.LINEAR));
        p.nodeRotationTracks.put("b_yaw", new KeyframeTrack<>(List.of(
                new Keyframe<>(30.0, new Vector3f(0, 0, 90), InterpolationMode.LINEAR),
                new Keyframe<>(10.0, new Vector3f(0, 0, 0), InterpolationMode.LINEAR))));
        String id = ctl.addProp(p);
        assertEquals(id, UUID.fromString(id).toString(), "UUID id assigned");
        assertEquals(List.of(0.0, 20.0, 40.0), p.transformKeyframes.stream().map(TransformKeyframe::tick).toList());
        assertEquals(List.of(10.0, 30.0),
                p.nodeRotationTracks.get("b_yaw").keyframes().stream().map(Keyframe::tick).toList());
        p.transformKeyframes.add(new TransformKeyframe(5, new Vector3d(), new Quaternionf(), new Vector3f(1),
                InterpolationMode.STEP));
        assertTrue(ctl.isDirty());
        assertThrows(IllegalArgumentException.class, () -> ctl.addProp(prop(id, CAM, 0)), "duplicate id");

        env.tick = 10;
        ctl.evaluateVisibleProps();
        assertEquals(1.0, ctl.getPosedProp(id).worldPosition().x, 1e-9, "interpolated between 0 and 20");

        // update: edit in place + new unsorted key
        p.transformKeyframes = new ArrayList<>(p.transformKeyframes);
        p.transformKeyframes.add(new TransformKeyframe(-10, new Vector3d(-1, 64, 0), new Quaternionf(), new Vector3f(1),
                InterpolationMode.LINEAR));
        p.transformKeyframes.removeIf(k -> k.tick() == 5 || k.tick() == 20);
        p.transformKeyframes.add(new TransformKeyframe(20, new Vector3d(6, 64, 0), new Quaternionf(), new Vector3f(1),
                InterpolationMode.LINEAR));
        PosedInstance before = ctl.getPosedProp(id);
        assertTrue(ctl.updateProp(p));
        assertEquals(List.of(-10.0, 0.0, 20.0, 40.0), p.transformKeyframes.stream().map(TransformKeyframe::tick).toList());
        assertSame(before, ctl.getPosedProp(id), "same model -> posed instance kept");
        ctl.evaluateVisibleProps();
        assertEquals(3.0, ctl.getPosedProp(id).worldPosition().x, 1e-9, "edit re-evaluates even at the same tick");

        p.assetPath = PSX_ZIP;
        assertTrue(ctl.updateProp(p));
        assertNotSame(before, ctl.getPosedProp(id), "model change -> new posed instance");
        assertEquals(1, listener.unloaded.size(), "unreferenced cam asset released");

        // scene scope
        PropDefinition shared = prop("lamp", CAM, 3);
        ctl.addProp("props_lib", shared);
        assertTrue(ctl.getReplayState().linkedScenes.contains("props_lib"));
        assertEquals(2, ctl.getResolvedProps().size());

        assertEquals(2, ctl.saveAllDirty(), "replay + scene written");
        assertFalse(ctl.isDirty());
        assertEquals(0, ctl.saveAllDirty());
        ReplayGltfState onDisk = store.loadReplay(UUID_A);
        assertEquals(List.of(id), SceneTestSupport.thisScene(onDisk).stream().map(d -> d.id).toList());
        assertEquals(List.of("props_lib"), onDisk.linkedScenes);
        assertEquals("lamp", store.loadScene("props_lib").props.get(0).id);

        // own save must not hot-reload (new slots would replace the posed instance)
        PosedInstance lamp = ctl.getPosedProp("lamp");
        ticks(ClientSceneController.HOT_RELOAD_INTERVAL_TICKS * 2);
        assertSame(lamp, ctl.getPosedProp("lamp"));

        assertTrue(ctl.deleteProp("lamp"));
        assertFalse(ctl.deleteProp("lamp"));
        assertTrue(ctl.deleteProp(id));
        assertTrue(ctl.getResolvedProps().isEmpty());
        assertFalse(ctl.updateProp(prop("ghost", CAM, 0)));

        env.uuid = null;
        ctl.clientTick(); // close saves dirty state
        assertTrue(SceneTestSupport.thisScene(store.loadReplay(UUID_A)).isEmpty());
        assertTrue(store.loadScene("props_lib").props.isEmpty());
    }

    // ------------------------------------------------------------------ hot reload

    @Test
    void hotReloadsSidecarsAndModelsEveryTenTicks() throws Exception {
        SceneGltfState scene = new SceneGltfState("street");
        scene.props.add(prop("s1", CAM, 5));
        store.saveScene(scene);
        writeReplay(UUID_A, "street", prop("a", CAM, 0));
        env.uuid = UUID_A;
        ctl.clientTick();
        assertEquals(2, ctl.getResolvedProps().size());

        // replay sidecar edited externally
        writeReplay(UUID_A, "street", prop("a", CAM, 0), prop("b", PSX_ZIP, 1));
        touch(store.replayPath(UUID_A), null);
        ticks(ClientSceneController.HOT_RELOAD_INTERVAL_TICKS - 1);
        assertEquals(2, ctl.getResolvedProps().size(), "not before the 10th tick");
        ctl.clientTick();
        assertEquals(3, ctl.getResolvedProps().size());

        // linked scene edited externally
        scene.props.add(prop("s2", CAM, 6));
        store.saveScene(scene);
        touch(store.scenePath("street"), null);
        ticks(ClientSceneController.HOT_RELOAD_INTERVAL_TICKS);
        assertEquals(4, ctl.getResolvedProps().size());

        // model replaced on disk: old textures released, new asset key, new posed instance
        String oldKey = ctl.evaluateVisibleProps().stream().filter(r -> r.id().equals("a")).findFirst()
                .orElseThrow().assetKey();
        PosedInstance oldPose = ctl.getPosedProp("a");
        touch(models.resolve(CAM), null);
        ticks(ClientSceneController.HOT_RELOAD_INTERVAL_TICKS);
        assertTrue(listener.unloaded.contains(oldKey), "textures of the old asset released");
        String newKey = ctl.evaluateVisibleProps().stream().filter(r -> r.id().equals("a")).findFirst()
                .orElseThrow().assetKey();
        assertNotEquals(oldKey, newKey);
        assertNotSame(oldPose, ctl.getPosedProp("a"));
        assertNotSame(ctl.getPosedProp("a"), ctl.getPosedProp("s1"), "both cam props still isolated");
    }

    @Test
    void hotReloadIsSuppressedWhileExporting() throws Exception {
        writeReplay(UUID_A, null, prop("a", CAM, 0));
        env.uuid = UUID_A;
        ctl.clientTick();
        env.exporting = true;
        writeReplay(UUID_A, null, prop("a", CAM, 0), prop("b", CAM, 1));
        touch(store.replayPath(UUID_A), null);
        touch(models.resolve(CAM), null);
        ticks(ClientSceneController.HOT_RELOAD_INTERVAL_TICKS * 5);
        assertEquals(1, ctl.getResolvedProps().size(), "no sidecar reload during export");
        assertTrue(listener.unloaded.isEmpty(), "no model reload during export");

        env.exporting = false;
        ticks(ClientSceneController.HOT_RELOAD_INTERVAL_TICKS);
        assertEquals(2, ctl.getResolvedProps().size(), "pending change picked up after export");
        assertEquals(1, listener.unloaded.size());
    }

    @Test
    void externalEditDoesNotClobberUnsavedLocalEdits() throws Exception {
        writeReplay(UUID_A, null, prop("a", CAM, 0));
        env.uuid = UUID_A;
        ctl.clientTick();
        ctl.setAutoSave(false); // keep the local edit unsaved
        ctl.addProp(prop("local", CAM, 2));
        writeReplay(UUID_A, null, prop("a", CAM, 0), prop("external", CAM, 1));
        touch(store.replayPath(UUID_A), null);
        ticks(ClientSceneController.HOT_RELOAD_INTERVAL_TICKS);
        assertEquals(List.of("a", "local"), ctl.getResolvedProps().stream().map(r -> r.prop().id).toList());

        ctl.reloadNow();
        assertEquals(List.of("a", "external"), ctl.getResolvedProps().stream().map(r -> r.prop().id).toList(),
                "reloadNow discards unsaved edits");
        assertFalse(ctl.isDirty());
    }

    // ------------------------------------------------------------------ M5: auto-save + asset-only reload

    @Test
    void autoSaveWritesEveryMutationImmediately() throws Exception {
        env.uuid = UUID_A;
        ctl.clientTick();
        assertTrue(ctl.isAutoSave(), "auto-save is the default");
        int w0 = ctl.diskWrites();

        String id = ctl.addProp(prop("a", CAM, 0));
        assertFalse(ctl.isDirty());
        assertEquals(1, SceneTestSupport.thisScene(store.loadReplay(UUID_A)).size(), "addProp saved");

        PropDefinition p = ctl.findProp(id).prop();
        p.name = "renamed";
        assertTrue(ctl.updateProp(p));
        assertEquals("renamed", SceneTestSupport.thisScene(store.loadReplay(UUID_A)).get(0).name, "updateProp saved");

        ctl.addProp("street", prop("s", CAM, 3));
        assertEquals(1, store.loadScene("street").props.size(), "scene prop saved");
        assertEquals(List.of("street"), store.loadReplay(UUID_A).linkedScenes, "link saved");

        assertTrue(ctl.setSharedPropHidden("s", true));
        assertEquals(List.of("s"), store.loadReplay(UUID_A).sceneBuckets.get(0).hiddenSharedPropIds, "hide saved (per scene)");

        assertTrue(ctl.moveProp(id, "street"));
        assertTrue(SceneTestSupport.thisScene(store.loadReplay(UUID_A)).isEmpty(), "move saved (replay side)");
        assertEquals(2, store.loadScene("street").props.size(), "move saved (scene side)");

        assertTrue(ctl.deleteProp(id));
        assertEquals(1, store.loadScene("street").props.size(), "delete saved");
        assertFalse(ctl.isDirty());
        assertTrue(ctl.diskWrites() - w0 >= 7, "one or more writes per mutation");

        // own saves never trigger a hot-reload of the sidecars
        PosedInstance s = ctl.getPosedProp("s");
        ticks(ClientSceneController.HOT_RELOAD_INTERVAL_TICKS * 2);
        assertSame(s, ctl.getPosedProp("s"));
    }

    @Test
    void deferredSaveWritesNothingMidDragAndFlushesOnceAtTheEnd() throws Exception {
        env.uuid = UUID_A;
        ctl.clientTick();
        String id = ctl.addProp(prop("a", CAM, 0));
        int w0 = ctl.diskWrites();

        ctl.beginDeferredSave();
        ctl.beginDeferredSave(); // nested (gizmo drag inside a field edit)
        for (int i = 1; i <= 30; i++) {
            PropDefinition p = ctl.findProp(id).prop();
            p.position = new Vector3d(i, 64, 0);
            assertTrue(ctl.updateProp(p));
        }
        assertTrue(ctl.isSaveDeferred());
        assertEquals(w0, ctl.diskWrites(), "zero disk writes mid-drag");
        assertEquals(0.0, SceneTestSupport.thisScene(store.loadReplay(UUID_A)).get(0).position.x, 0.0, "disk still has the pre-drag state");
        assertTrue(ctl.isDirty());
        assertEquals(0, ctl.endDeferredSave(), "inner end does not flush");
        assertEquals(w0, ctl.diskWrites());
        assertEquals(1, ctl.endDeferredSave(), "outermost end flushes once");
        assertEquals(w0 + 1, ctl.diskWrites());
        assertEquals(30.0, SceneTestSupport.thisScene(store.loadReplay(UUID_A)).get(0).position.x, 0.0);
        assertFalse(ctl.isDirty());
        assertEquals(0, ctl.endDeferredSave(), "unbalanced end is harmless");

        // replay switch mid-drag still saves and resets the section
        ctl.beginDeferredSave();
        PropDefinition p = ctl.findProp(id).prop();
        p.position = new Vector3d(99, 64, 0);
        ctl.updateProp(p);
        env.uuid = UUID_B;
        ctl.clientTick();
        assertEquals(99.0, SceneTestSupport.thisScene(store.loadReplay(UUID_A)).get(0).position.x, 0.0);
        assertFalse(ctl.isSaveDeferred());
    }

    @Test
    void reloadAssetsOnlyReparsesModelsAndKeepsEveryInMemoryEdit() throws Exception {
        writeReplay(UUID_A, null, prop("a", CAM, 0));
        env.uuid = UUID_A;
        ctl.clientTick();
        ctl.setAutoSave(false); // prove that unsaved in-memory state is flushed, not discarded
        String created = ctl.addProp(prop(null, PSX_ZIP, 4));
        PropDefinition a = ctl.findProp("a").prop();
        a.transformKeyframes.add(new TransformKeyframe(20, new Vector3d(1, 64, 0), new Quaternionf(), new Vector3f(1),
                InterpolationMode.SMOOTH));
        a.nodeRotationTracks.put("b_yaw", new KeyframeTrack<>(List.of(new Keyframe<>(10.0, new Vector3f(0, 0, 45),
                InterpolationMode.LINEAR))));
        a.trackColour = 0x3366FF;
        ctl.updateProp(a);
        assertTrue(ctl.setPropExpanded("a", true));
        ctl.addProp("street", prop("s", CAM, 3));
        assertTrue(ctl.isDirty());

        // an external sidecar edit must NOT be picked up by Reload glTF Models
        String oldKey = ctl.evaluateVisibleProps().stream().filter(r -> r.id().equals("a")).findFirst()
                .orElseThrow().assetKey();
        PosedInstance oldPose = ctl.getPosedProp("a");
        int allUnloadedBefore = listener.allUnloaded;

        ctl.reloadAssetsOnly();

        assertFalse(ctl.isDirty(), "dirty sidecars flushed first");
        assertEquals(allUnloadedBefore + 1, listener.allUnloaded, "every GPU texture released");
        assertEquals(List.of("s", "a", created), ctl.listEditableProps().stream().map(l -> l.prop().id).toList(),
                "props (incl. new and shared ones) kept in order");
        PropDefinition after = ctl.findProp("a").prop();
        assertSame(a, after, "the in-memory prop instance itself is kept");
        assertEquals(1, after.transformKeyframes.size());
        assertEquals(InterpolationMode.SMOOTH, after.transformKeyframes.get(0).interpolation());
        assertEquals(1, after.nodeRotationTracks.get("b_yaw").keyframes().size());
        assertEquals(0x3366FF, after.trackColour);
        assertFalse(after.collapsed);
        assertNotSame(oldPose, ctl.getPosedProp("a"), "new posed instance from the re-parsed model");
        String newKey = ctl.evaluateVisibleProps().stream().filter(r -> r.id().equals("a")).findFirst()
                .orElseThrow().assetKey();
        assertNotEquals(oldKey, newKey, "model re-parsed under a new asset key");
        assertNotNull(ctl.getPosedProp(created));

        // the flushed state is what is on disk, including the optional UI metadata
        PropDefinition saved = SceneTestSupport.thisScene(store.loadReplay(UUID_A)).stream().filter(d -> d.id.equals("a")).findFirst().orElseThrow();
        assertEquals(0x3366FF, saved.trackColour);
        assertTrue(store.loadReplay(UUID_A).expandedPropIds.contains("a"), "expanded state is per-replay UI state");
    }

    @Test
    void uiMetadataIsOptionalAndBackwardsCompatible() throws Exception {
        Files.createDirectories(dir.resolve(SidecarStore.STATES_DIR));
        Files.writeString(store.replayPath(UUID_A), "{\"schemaVersion\":1,\"replayUuid\":\"" + UUID_A
                + "\",\"props\":[{\"id\":\"old\",\"assetPath\":\"cam.glb\"}]}");
        env.uuid = UUID_A;
        ctl.clientTick();
        PropDefinition old = ctl.findProp("old").prop();
        assertTrue(old.collapsed, "rows default to collapsed");
        assertNull(old.trackColour, "default track colour");
        String json = com.flashbackgltf.core.persistence.GltfJson.toJson(ctl.getReplayState());
        assertFalse(json.contains("\"trackColour\""), "null colour is not written");
        assertFalse(json.contains("\"collapsed\""), "collapsed is per-replay UI state, never on the prop");
    }
}
