package com.flashbackgltf.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.client.scene.AssetLifecycleListener;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.ClientSceneController.PropLocation;
import com.flashbackgltf.client.scene.ReplayEnvironment;
import com.flashbackgltf.core.asset.AssetTestSupport;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.SceneTestSupport;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.SceneGltfState;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorUiControllerTest {

    static final String UUID_A = "0f8e2c1a-1111-4b6e-9d7a-00000000000a";
    static final String UUID_B = "0f8e2c1a-2222-4b6e-9d7a-00000000000b";
    static final String CAM = "security_cam.glb";

    static final class FakeEnv implements ReplayEnvironment {
        final Path dir;
        String uuid;
        double tick;

        FakeEnv(Path dir) {
            this.dir = dir;
        }

        @Override public Path dataDirectory() { return dir; }
        @Override public String activeReplayUuid() { return uuid; }
        @Override public boolean exporting() { return false; }
        @Override public double currentTick() { return uuid == null ? Double.NaN : tick; }
    }

    @TempDir
    Path dir;
    FakeEnv env;
    ClientSceneController scene;
    EditorUiController ui;
    SidecarStore store;

    @BeforeEach
    void setUp() throws Exception {
        Path models = Files.createDirectories(dir.resolve(ClientSceneController.MODELS_DIR));
        String realZip = "weathered-cctv-security-camera-rigged.zip";
        if (AssetTestSupport.hasTestModel(realZip)) {
            try (ZipFile zf = new ZipFile(AssetTestSupport.testModel(realZip).toFile());
                    InputStream in = zf.getInputStream(zf.getEntry("source/security_cam.glb"))) {
                Files.copy(in, models.resolve(CAM));
            }
        } else {
            // optional test_models/ absent: synthetic rig with the same joint names (b_yaw / b_pitch)
            Files.write(models.resolve(CAM), com.flashbackgltf.core.runtime.TestAssets.riggedGlb());
        }
        env = new FakeEnv(dir);
        scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
        ui = new EditorUiController(() -> scene);
        store = new SidecarStore(dir);
        env.uuid = UUID_A;
        scene.clientTick();
        assertEquals(UUID_A, scene.getActiveReplayUuid());
    }

    PropDefinition prop(String id) {
        PropLocation loc = scene.findProp(id);
        assertNotNull(loc, id);
        return loc.prop();
    }

    @Test
    void noReplayMeansNoEditorState() {
        EditorUiController idle = new EditorUiController(() -> null);
        assertNull(idle.scene());
        assertNull(idle.selectedId());
        assertTrue(idle.entries().isEmpty());
        assertThrows(IllegalStateException.class, () -> idle.addProp(CAM, null, new Vector3d()));
        assertEquals(0, idle.save());
    }

    @Test
    void addPropToReplayVersusSharedSceneAndModelListing() throws Exception {
        assertEquals(List.of(CAM), scene.getAvailableModelFiles());
        String local = ui.addProp(CAM, null, new Vector3d(1, 64, 2));
        assertEquals(local, ui.selectedId(), "new prop is selected");
        assertEquals("security_cam", prop(local).name);
        assertNull(scene.findProp(local).sceneName());

        String shared = ui.addProp(CAM, "monde", new Vector3d(5, 64, 5));
        assertEquals("monde", scene.findProp(shared).sceneName());
        assertTrue(scene.getReplayState().linkedScenes.contains("monde"), "scene auto-linked");
        assertEquals(List.of("[Preset: monde]", "[This Scene]"),
                ui.entries().stream().map(EditorUiController::scopeBadge).toList());
        assertEquals(List.of("[Preset: monde]", "[Scene: Scene 1]"), ui.entries().stream().map(ui::badgeOf).toList());
        assertThrows(IllegalArgumentException.class, () -> ui.addProp(CAM, "../bad", new Vector3d()));

        assertFalse(ui.isDirty(), "auto-saved immediately");
        assertEquals(0, ui.save(), "nothing left to write");
        assertEquals(1, SceneTestSupport.thisScene(store.loadReplay(UUID_A)).size());
        assertEquals(1, store.loadScene("monde").props.size());
        assertEquals(List.of("monde"), scene.getAvailableSceneNames());
    }

    @Test
    void clickToPlaceArmsCompletesAndSelects() {
        assertNull(ui.completePlacement(new Vector3d()), "nothing armed");
        ui.armPlacement(CAM, null);
        assertNotNull(ui.placement());
        String id = ui.completePlacement(new Vector3d(10.5, 70, -3.25));
        assertNotNull(id);
        assertNull(ui.placement(), "placement is one-shot");
        assertEquals(id, ui.selectedId());
        // M7: the bottom-center of the model's rest bounds lands on the hit point
        com.flashbackgltf.core.math.Bounds3f b = ui.restModelBounds(CAM);
        assertFalse(b.isEmpty());
        Vector3d expected = new Vector3d(10.5 - (b.minX() + b.maxX()) * 0.5f, 70 - b.minY(), -3.25 - (b.minZ() + b.maxZ()) * 0.5f);
        assertTrue(expected.distance(prop(id).position) < 1e-5, () -> expected + " vs " + prop(id).position);
        ui.armPlacement(CAM, "monde");
        ui.cancelPlacement();
        assertNull(ui.placement());
    }

    @Test
    void moveBetweenReplayAndSharedSceneHideAndDelete() throws Exception {
        String id = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        assertTrue(ui.moveToScene(id, "monde"));
        assertEquals("monde", scene.findProp(id).sceneName());
        assertTrue(SceneTestSupport.thisScene(scene.getReplayState()).isEmpty());
        assertEquals(1, scene.getResolvedProps().size());

        assertTrue(ui.setHiddenInReplay(id, true));
        assertTrue(scene.isSharedPropHidden(id));
        assertTrue(scene.getResolvedProps().isEmpty(), "hidden in this replay only");
        assertEquals(1, ui.entries().size(), "still listed so it can be un-hidden");

        assertTrue(ui.moveToReplay(id));
        assertNull(scene.findProp(id).sceneName());
        assertFalse(scene.isSharedPropHidden(id), "moving back clears the hidden flag");
        assertEquals(1, scene.getResolvedProps().size());
        assertFalse(ui.moveToReplay(id), "already in the replay");

        assertTrue(ui.moveToScene(id, "monde"));
        ui.save();
        assertEquals(1, store.loadScene("monde").props.size());
        assertTrue(ui.delete(id), "delete from shared scene");
        assertNull(ui.selectedId());
        ui.save();
        assertTrue(store.loadScene("monde").props.isEmpty());
    }

    @Test
    void duplicateCopiesDeepIntoSameScope() {
        String id = ui.addProp(CAM, "monde", new Vector3d(0, 64, 0));
        ui.setTransformKeyframe(id, 20, InterpolationMode.SMOOTH);
        String copy = ui.duplicate(id);
        assertNotEquals(id, copy);
        assertEquals("monde", scene.findProp(copy).sceneName());
        assertEquals("security_cam copy", prop(copy).name);
        assertEquals(1.0, prop(copy).position.x, 0.0);
        assertEquals(1.0, prop(copy).transformKeyframes.get(0).position().x, 0.0);
        assertEquals(0.0, prop(id).transformKeyframes.get(0).position().x, 0.0, "original untouched");
    }

    @Test
    void gizmoDragSnapshotEndUndoAndCancel() {
        String id = ui.addProp(CAM, null, new Vector3d(125_000.5, 64, -98_000.25));
        ui.select(id);
        ui.beginDrag();
        assertTrue(ui.isDragging());
        ui.applyTransform(id, new Vector3d(125_001.5, 64, -98_000.25), new Quaternionf(), new Vector3f(1), 0);
        ui.applyTransform(id, new Vector3d(125_002.0, 65, -98_000.25), new Quaternionf(), new Vector3f(2), 0);
        ui.endDrag();
        assertFalse(ui.isDragging());
        assertEquals(2, ui.undoDepth(), "Add Prop + the whole drag as one undo step");
        assertEquals("Move Prop", ui.undoLabel());
        assertEquals(125_002.0, prop(id).position.x, 0.0);
        assertTrue(ui.undo());
        assertEquals(125_000.5, prop(id).position.x, 0.0, "undo restores the pre-drag snapshot");
        assertEquals(1f, prop(id).scale.x, 0f);

        // Cancel (Escape) restores immediately and ignores further gizmo output until release.
        ui.beginDrag();
        ui.applyTransform(id, new Vector3d(0, 0, 0), new Quaternionf(), new Vector3f(1), 0);
        assertEquals(0.0, prop(id).position.x, 0.0);
        assertTrue(ui.cancelDrag());
        assertEquals(125_000.5, prop(id).position.x, 0.0);
        assertTrue(ui.isDragCancelled());
        assertFalse(ui.applyTransform(id, new Vector3d(7, 7, 7), new Quaternionf(), new Vector3f(1), 0));
        assertEquals(125_000.5, prop(id).position.x, 0.0);
        ui.endDrag();
        assertFalse(ui.isDragCancelled());
        assertEquals(1, ui.undoDepth(), "cancelled drags leave no undo step (only Add Prop remains)");
        assertEquals("Add Prop", ui.undoLabel());
        assertFalse(ui.cancelDrag(), "nothing to cancel");
    }

    @Test
    void eulerCacheAvoidsGimbalJumps() {
        String id = ui.addProp(CAM, null, new Vector3d());
        float[] typed = {170f, 95f, -20f}; // y > 90: decomposition would yield different angles
        Quaternionf q = ui.setEulerDegrees(id, typed);
        assertTrue(java.util.Arrays.equals(typed, ui.eulerDegrees(id, q)), "typed values kept");
        float[] fresh = ui.eulerDegrees("other", q);
        assertFalse(java.util.Arrays.equals(typed, fresh), "fresh decomposition differs (gimbal)");
        Quaternionf q2 = GizmoMath.eulerDegreesToQuat(new Vector3f(fresh[0], fresh[1], fresh[2]), new Quaternionf());
        assertTrue(GizmoMath.sameRotation(q, q2, 1e-5f), "but represents the same rotation");
        float[] after = ui.eulerDegrees(id, new Quaternionf().rotateY(0.5f));
        assertEquals(28.6479f, after[1], 1e-3f, "external change re-decomposes");
    }

    @Test
    void transformAndVisibilityKeyframesAtCursorTick() {
        String id = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        assertTrue(ui.setTransformKeyframe(id, 0, InterpolationMode.LINEAR));
        ui.applyTransform(id, new Vector3d(10, 64, 0), new Quaternionf(), new Vector3f(1), 40);
        List<TransformKeyframe> keys = prop(id).transformKeyframes;
        assertEquals(2, keys.size(), "auto-key at the cursor tick when keyed");
        assertEquals(40.0, keys.get(1).tick(), 0.0);
        assertEquals(10.0, keys.get(1).position().x, 0.0);

        assertTrue(ui.setTransformKeyframe(id, 40, InterpolationMode.STEP), "update existing");
        assertEquals(2, prop(id).transformKeyframes.size());
        assertEquals(InterpolationMode.STEP, prop(id).transformKeyframes.get(1).interpolation());

        env.tick = 20;
        PosedInstance posed = evaluate(id);
        assertEquals(5.0, posed.worldPosition().x, 1e-9, "LINEAR from tick 0 to 40");

        assertTrue(ui.deleteTransformKeyframe(id, 40));
        assertFalse(ui.deleteTransformKeyframe(id, 40));
        assertEquals(1, prop(id).transformKeyframes.size());

        assertTrue(ui.setVisibilityKeyframe(id, 10, false));
        assertTrue(ui.setVisibilityKeyframe(id, 30, true));
        assertTrue(ui.setVisibilityKeyframe(id, 30, true), "update");
        assertEquals(2, prop(id).visibilityKeyframes.size());
        env.tick = 5;
        assertFalse(evaluate(id).visible(), "before the first key its value (hidden) holds");
        env.tick = 15;
        assertFalse(evaluate(id).visible());
        env.tick = 31;
        assertTrue(evaluate(id).visible());
        assertTrue(ui.deleteVisibilityKeyframe(id, 10));
        assertEquals(List.of(0, 30), ui.keyframeTicks(id));
    }

    private PosedInstance evaluate(String id) {
        scene.evaluateVisibleProps();
        return scene.getPosedProp(id);
    }

    @Test
    void boneKeyframesUseSkeletonJointNames() {
        String id = ui.addProp(CAM, null, new Vector3d());
        List<String> bones = EditorUiController.boneNames(ui.assetOf(id));
        assertTrue(bones.containsAll(List.of("b_pitch", "b_yaw")), bones.toString());
        assertNotNull(EditorUiController.clipNames(ui.assetOf(id)));

        assertTrue(ui.setBoneKeyframe(id, "b_pitch", 0, new Vector3f(0, 0, 0), InterpolationMode.LINEAR));
        assertTrue(ui.setBoneKeyframe(id, "b_pitch", 20, new Vector3f(-40, 0, 0), InterpolationMode.LINEAR));
        assertTrue(ui.setBoneKeyframe(id, "b_yaw", 20, new Vector3f(0, 0, 90), InterpolationMode.SMOOTH));
        assertEquals(-20f, ui.boneEulerAt(id, "b_pitch", 10).x, 1e-4f);
        assertTrue(ui.setBoneKeyframe(id, "b_pitch", 20, new Vector3f(-30, 0, 0), null), "update");
        assertEquals(2, prop(id).nodeRotationTracks.get("b_pitch").keyframes().size());
        assertEquals(-30f, ui.boneEulerAt(id, "b_pitch", 20).x, 0f);

        // Euler degrees -> quaternion reaches the posed skeleton.
        env.tick = 20;
        PosedInstance withKey = evaluate(id);
        assertNotNull(withKey);
        assertTrue(ui.deleteBoneKeyframe(id, "b_yaw", 20));
        assertFalse(prop(id).nodeRotationTracks.containsKey("b_yaw"), "empty track removed");
        assertFalse(ui.deleteBoneKeyframe(id, "b_yaw", 20));
        assertEquals(List.of(0, 20), ui.keyframeTicks(id));

        int depth = ui.undoDepth();
        assertTrue(ui.undo());
        assertEquals(depth - 1, ui.undoDepth());
        assertTrue(prop(id).nodeRotationTracks.containsKey("b_yaw"), "undo restores the deleted bone key");

        ui.save();
        ReplayGltfState saved = loadReplay();
        Keyframe<Vector3f> k = SceneTestSupport.thisScene(saved).get(0).nodeRotationTracks.get("b_pitch").keyframes().get(1);
        assertEquals(-30f, k.value().x, 0f, "bone keys persist as Euler degrees");
    }

    private ReplayGltfState loadReplay() {
        try {
            return store.loadReplay(UUID_A);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void inspectorEditsUndoAndHotReloadTrigger() throws Exception {
        String id = ui.addProp(CAM, null, new Vector3d());
        ui.recordUndo(id);
        assertTrue(ui.edit(id, p -> p.emissiveStrength = 3f));
        assertEquals(3f, prop(id).emissiveStrength, 0f);
        assertTrue(ui.undo());
        assertEquals(1f, prop(id).emissiveStrength, 0f);
        assertEquals("Add Prop", ui.undoLabel(), "only the creation step is left");
        assertTrue(ui.canRedo());

        ui.save();
        // Out-of-band edit on disk; "Reload glTF Models" re-parses models only and keeps in-memory state.
        ReplayGltfState onDisk = loadReplay();
        SceneTestSupport.thisScene(onDisk).get(0).name = "renamed on disk";
        store.saveReplay(onDisk);
        ui.select(id);
        ui.reloadModels();
        assertEquals(1, ui.reloadRequests());
        assertEquals("security_cam", prop(id).name, "sidecars are not re-read by Reload glTF Models");
        assertEquals(id, ui.selectedId(), "selection survives reload");
    }

    @Test
    void replaySwitchSavesDirtyStateAndResetsSelection() throws Exception {
        String id = ui.addProp(CAM, null, new Vector3d());
        ui.beginDrag();
        ui.applyTransform(id, new Vector3d(3, 64, 0), new Quaternionf(), new Vector3f(1), 0);
        assertTrue(ui.isDirty(), "mid-drag edits stay in memory");
        env.uuid = UUID_B;
        scene.clientTick(); // closeReplay -> saveAllDirty before clearing
        assertNull(ui.selectedId(), "selection cleared on replay switch");
        assertFalse(ui.isDragging());
        assertEquals(1, SceneTestSupport.thisScene(loadReplay()).size(), "auto-saved on switch");
        assertEquals(3.0, SceneTestSupport.thisScene(loadReplay()).get(0).position.x, 0.0, "mid-drag state flushed on switch");
        assertNull(scene.findProp(id));
        SceneGltfState none = scene.getSceneState("monde");
        assertSame(none, scene.getSceneState("monde"));
    }

    // ------------------------------------------------------------------ M5: Option A timeline rows

    private static TimelineTrackModel.Row row(TimelineTrackModel.RowKind kind, String id, String bone) {
        return new TimelineTrackModel.Row(kind, id, bone);
    }

    private static List<String> kinds(List<TimelineTrackModel.Row> rows) {
        return rows.stream().map(r -> r.kind() + (r.bone() == null ? "" : ":" + r.bone())).toList();
    }

    private static TimelineTrackModel.KeyRef ref(String id, TimelineTrackModel.Channel ch, String bone, int tick) {
        return new TimelineTrackModel.KeyRef(id, ch, bone, tick);
    }

    @Test
    void timelineRowsExpandIntoSecurityCamSubTracksAndPersistTheCollapsedFlag() throws Exception {
        String id = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        assertEquals(List.of("PROP"), kinds(ui.timelineRows()), "new rows start collapsed");
        List<String> bones = EditorUiController.boneNames(ui.assetOf(id));
        assertTrue(bones.size() <= TimelineTrackModel.MAX_AUTO_BONES, "security_cam is a small rig: " + bones);

        assertTrue(ui.toggleCollapsed(id));
        List<String> k = kinds(ui.timelineRows());
        assertEquals(List.of("PROP", "TRANSFORM", "VISIBILITY"), k.subList(0, 3));
        assertTrue(k.contains("BONE:b_pitch") && k.contains("BONE:b_yaw"), k.toString());
        assertFalse(k.contains("ADD_BONE"));
        assertTrue(loadReplay().expandedPropIds.contains(id), "expanded state auto-saved per replay");
        assertFalse(Files.exists(dir.resolve("editor_states")), "Flashback's editor_states is never touched");

        assertTrue(ui.setTrackColour(id, 0x12345678));
        assertEquals(0x345678, prop(id).trackColour, "masked to 0xRRGGBB");
        assertTrue(ui.rename(id, "  Lobby cam "));
        assertEquals("Lobby cam", SceneTestSupport.thisScene(loadReplay()).get(0).name);
    }

    @Test
    void collapsedRowAddsTransformKeysWhileSubRowsKeyTheirOwnChannel() throws Exception {
        String id = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        assertTrue(ui.addKeyAtRow(row(TimelineTrackModel.RowKind.PROP, id, null), 20));
        assertEquals(1, prop(id).transformKeyframes.size(), "+ on the collapsed row = Transform key");
        assertTrue(prop(id).visibilityKeyframes.isEmpty());
        assertTrue(ui.addKeyAtRow(row(TimelineTrackModel.RowKind.PROP, id, null), 20), "update keeps one key");
        assertEquals(1, prop(id).transformKeyframes.size());

        assertTrue(ui.addKeyAtRow(row(TimelineTrackModel.RowKind.VISIBILITY, id, null), 30));
        assertEquals(Boolean.TRUE, ui.visibilityKeyAt(id, 30), "visibility key holds the current state");
        assertTrue(ui.addKeyAtRow(row(TimelineTrackModel.RowKind.BONE, id, "b_yaw"), 40));
        assertEquals(1, prop(id).nodeRotationTracks.get("b_yaw").keyframes().size());
        assertFalse(ui.addKeyAtRow(row(TimelineTrackModel.RowKind.ADD_BONE, id, null), 50));

        List<TimelineTrackModel.RowKey> merged = TimelineTrackModel.keysOf(row(TimelineTrackModel.RowKind.PROP, id, null), prop(id));
        assertEquals(List.of(20, 30, 40), merged.stream().map(TimelineTrackModel.RowKey::tick).toList());
        ReplayGltfState saved = loadReplay();
        assertEquals(1, SceneTestSupport.thisScene(saved).get(0).transformKeyframes.size(), "every key add is auto-saved");
        assertEquals(1, SceneTestSupport.thisScene(saved).get(0).visibilityKeyframes.size());
        assertEquals(1, SceneTestSupport.thisScene(saved).get(0).nodeRotationTracks.get("b_yaw").keyframes().size());
    }

    @Test
    void keyframeTickDragWritesOnceOnReleaseAndEscapeRestores() throws Exception {
        String id = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        ui.setTransformKeyframe(id, 10, InterpolationMode.LINEAR);
        ui.setBoneKeyframe(id, "b_yaw", 10, new Vector3f(0, 0, 30), InterpolationMode.LINEAR);
        ui.setTransformKeyframe(id, 50, InterpolationMode.STEP);

        // collapsed parent key at tick 10 = transform + bone key
        TimelineTrackModel.RowKey parentKey = TimelineTrackModel.keysOf(row(TimelineTrackModel.RowKind.PROP, id, null),
                prop(id)).get(0);
        ui.clickKeys(parentKey.refs(), false);
        assertEquals(2, ui.selectedKeys().size());
        int w0 = scene.diskWrites();
        assertTrue(ui.beginKeyDrag());
        for (int d : new int[] {3, 9, 15, 20}) {
            ui.updateKeyDrag(d, 1000);
        }
        assertEquals(w0, scene.diskWrites(), "no disk I/O mid-drag");
        assertEquals(List.of(30.0, 50.0), prop(id).transformKeyframes.stream().map(TransformKeyframe::tick).toList());
        assertEquals(30.0, prop(id).nodeRotationTracks.get("b_yaw").keyframes().get(0).tick(), 0.0, "moved together");
        assertEquals(10.0, SceneTestSupport.thisScene(loadReplay()).get(0).transformKeyframes.get(0).tick(), 0.0, "disk unchanged mid-drag");
        ui.endKeyDrag();
        assertEquals(w0 + 1, scene.diskWrites(), "single flush on release");
        assertEquals(30.0, SceneTestSupport.thisScene(loadReplay()).get(0).transformKeyframes.get(0).tick(), 0.0);
        assertTrue(ui.selectedKeys().contains(ref(id, TimelineTrackModel.Channel.TRANSFORM, null, 30)), "selection follows");
        assertTrue(ui.undo());
        assertEquals(10.0, prop(id).transformKeyframes.get(0).tick(), 0.0, "a whole drag is one undo step");

        // drop onto an existing key replaces it; clamped to [0, totalTicks]
        ui.clickKeys(List.of(ref(id, TimelineTrackModel.Channel.TRANSFORM, null, 10)), false);
        ui.beginKeyDrag();
        ui.updateKeyDrag(40, 1000);
        ui.endKeyDrag();
        assertEquals(List.of(50.0), prop(id).transformKeyframes.stream().map(TransformKeyframe::tick).toList());
        assertEquals(InterpolationMode.LINEAR, prop(id).transformKeyframes.get(0).interpolation(), "dragged key wins");
        ui.beginKeyDrag();
        ui.updateKeyDrag(-500, 1000);
        ui.endKeyDrag();
        assertEquals(0.0, prop(id).transformKeyframes.get(0).tick(), 0.0, "clamped at tick 0");

        // Escape restores the pre-drag keys + selection and saves
        ui.beginKeyDrag();
        ui.updateKeyDrag(7, 1000);
        assertEquals(7.0, prop(id).transformKeyframes.get(0).tick(), 0.0);
        int w1 = scene.diskWrites();
        ui.cancelKeyDrag();
        assertFalse(ui.isKeyDragging());
        assertEquals(0.0, prop(id).transformKeyframes.get(0).tick(), 0.0);
        assertEquals(0.0, SceneTestSupport.thisScene(loadReplay()).get(0).transformKeyframes.get(0).tick(), 0.0);
        assertTrue(ui.selectedKeys().contains(ref(id, TimelineTrackModel.Channel.TRANSFORM, null, 0)));
        assertTrue(scene.diskWrites() <= w1 + 1, "at most one write for the cancel");
    }

    @Test
    void boxSelectEditInterpolationAndDeleteSelectedKeys() throws Exception {
        String id = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        ui.toggleCollapsed(id);
        ui.setTransformKeyframe(id, 0, InterpolationMode.LINEAR);
        ui.setTransformKeyframe(id, 20, InterpolationMode.LINEAR);
        ui.setVisibilityKeyframe(id, 20, false);
        ui.setBoneKeyframe(id, "b_pitch", 20, new Vector3f(-10, 0, 0), InterpolationMode.LINEAR);
        ui.setTransformKeyframe(id, 60, InterpolationMode.LINEAR);

        List<TimelineTrackModel.Row> rows = ui.timelineRows();
        int transformRow = kinds(rows).indexOf("TRANSFORM");
        int pitchRow = kinds(rows).indexOf("BONE:b_pitch");
        List<TimelineTrackModel.KeyRef> boxed = TimelineTrackModel.keysInBox(rows, ui::prop, transformRow, pitchRow, 10, 30);
        assertEquals(3, boxed.size(), "transform, visibility and bone keys at tick 20: " + boxed);
        ui.clearKeySelection();
        ui.boxSelect(boxed);
        assertEquals(3, ui.selectedKeys().size());

        assertTrue(ui.setKeysInterpolation(ui.selectedKeys(), InterpolationMode.SMOOTH));
        assertEquals(InterpolationMode.SMOOTH, ui.transformKeyAt(id, 20).interpolation());
        assertEquals(InterpolationMode.LINEAR, ui.transformKeyAt(id, 0).interpolation(), "unselected untouched");
        assertEquals(InterpolationMode.SMOOTH, prop(id).nodeRotationTracks.get("b_pitch").keyframes().get(0).interpolation());
        assertEquals(InterpolationMode.SMOOTH, SceneTestSupport.thisScene(loadReplay()).get(0).transformKeyframes.get(1).interpolation(), "saved");

        // popup "Tick" field moves the keys
        assertTrue(ui.setKeysTick(List.of(ref(id, TimelineTrackModel.Channel.TRANSFORM, null, 60)), 70, 1000));
        assertTrue(ui.transformKeyAt(id, 70) != null && ui.transformKeyAt(id, 60) == null);

        // popup value editors
        assertTrue(ui.setTransformKeyValue(id, 70, new Vector3d(5, 65, 6), new Quaternionf(), new Vector3f(2)));
        assertEquals(5.0, ui.transformKeyAt(id, 70).position().x, 0.0);
        assertEquals(InterpolationMode.LINEAR, ui.transformKeyAt(id, 70).interpolation(), "value edit keeps interpolation");

        int depth = ui.undoDepth();
        assertTrue(ui.deleteSelectedKeys());
        assertTrue(ui.selectedKeys().isEmpty());
        assertEquals(List.of(0.0, 70.0), prop(id).transformKeyframes.stream().map(TransformKeyframe::tick).toList());
        assertTrue(prop(id).visibilityKeyframes.isEmpty());
        assertFalse(prop(id).nodeRotationTracks.containsKey("b_pitch"), "emptied bone track removed");
        assertEquals(depth + 1, ui.undoDepth(), "one undo step per prop");
        assertTrue(SceneTestSupport.thisScene(loadReplay()).get(0).visibilityKeyframes.isEmpty(), "delete auto-saved");
        assertTrue(ui.undo());
        assertEquals(1, prop(id).visibilityKeyframes.size(), "undo restores deleted keys");

        assertTrue(ui.clearKeyframes(id));
        assertEquals(List.of(), TimelineTrackModel.allKeys(prop(id)));
    }

    @Test
    void ctrlClickTogglesKeySelectionAndSelectsTheProp() {
        String a = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        String b = ui.addProp(CAM, null, new Vector3d(2, 64, 0));
        var ka = List.of(ref(a, TimelineTrackModel.Channel.TRANSFORM, null, 5));
        var kb = List.of(ref(b, TimelineTrackModel.Channel.TRANSFORM, null, 9));
        ui.clickKeys(ka, false);
        assertEquals(a, ui.selectedId());
        ui.clickKeys(kb, true);
        assertEquals(2, ui.selectedKeys().size(), "Ctrl adds");
        assertEquals(b, ui.selectedId());
        ui.clickKeys(ka, true);
        assertEquals(1, ui.selectedKeys().size(), "Ctrl toggles off");
        ui.clickKeys(ka, false);
        assertEquals(List.copyOf(ka), List.copyOf(ui.selectedKeys()), "plain click replaces");
        assertTrue(ui.delete(a));
        assertTrue(ui.selectedKeys().isEmpty(), "deleting a prop drops its key selection");
    }

    @Test
    void gizmoAndFieldDragsDeferAutoSaveUntilRelease() throws Exception {
        String id = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        int w0 = scene.diskWrites();
        ui.beginDrag();
        for (int i = 1; i <= 10; i++) {
            ui.applyTransform(id, new Vector3d(i, 64, 0), new Quaternionf(), new Vector3f(1), 0);
        }
        assertEquals(w0, scene.diskWrites(), "gizmo drag: no writes");
        ui.endDrag();
        assertEquals(w0 + 1, scene.diskWrites(), "gizmo drag: one write at release");
        assertEquals(10.0, SceneTestSupport.thisScene(loadReplay()).get(0).position.x, 0.0);

        ui.beginDrag();
        ui.applyTransform(id, new Vector3d(-50, 64, 0), new Quaternionf(), new Vector3f(1), 0);
        assertTrue(ui.cancelDrag(), "Esc");
        assertEquals(10.0, SceneTestSupport.thisScene(loadReplay()).get(0).position.x, 0.0, "restored state saved");
        ui.endDrag();
        assertFalse(scene.isSaveDeferred());

        int depth = ui.undoDepth();
        int w1 = scene.diskWrites();
        ui.beginFieldEdit();
        ui.recordUndo(id);
        for (int i = 0; i < 5; i++) {
            ui.recordUndo(id);
            ui.edit(id, p -> p.emissiveStrength += 0.5f);
        }
        ui.endFieldEditIfIdle(true);
        assertTrue(ui.isFieldEditing(), "still dragging the field");
        assertEquals(w1, scene.diskWrites());
        ui.endFieldEditIfIdle(false);
        assertFalse(ui.isFieldEditing());
        assertEquals(w1 + 1, scene.diskWrites(), "field drag: one write when released");
        assertEquals(3.5f, SceneTestSupport.thisScene(loadReplay()).get(0).emissiveStrength, 0f);
        assertEquals(depth + 1, ui.undoDepth(), "one undo step per field drag");
    }

    @Test
    void reloadModelsKeepsNewPropsKeyframesSelectionAndUndo() throws Exception {
        String id = ui.addProp(CAM, "monde", new Vector3d(0, 64, 0));
        ui.setTransformKeyframe(id, 10, InterpolationMode.SMOOTH);
        ui.toggleCollapsed(id);
        ui.clickKeys(List.of(ref(id, TimelineTrackModel.Channel.TRANSFORM, null, 10)), false);
        int depth = ui.undoDepth();
        PosedInstance before = evaluate(id);

        ui.reloadModels();

        assertEquals(id, ui.selectedId(), "selection kept");
        assertEquals(1, ui.selectedKeys().size(), "key selection kept");
        assertEquals(depth, ui.undoDepth(), "undo history kept");
        assertEquals("monde", scene.findProp(id).sceneName());
        assertEquals(InterpolationMode.SMOOTH, prop(id).transformKeyframes.get(0).interpolation());
        assertFalse(prop(id).collapsed);
        assertNotNull(evaluate(id), "model re-parsed and bound");
        assertNotSame(before, scene.getPosedProp(id));
        assertEquals(1, store.loadScene("monde").props.size());
    }
}
