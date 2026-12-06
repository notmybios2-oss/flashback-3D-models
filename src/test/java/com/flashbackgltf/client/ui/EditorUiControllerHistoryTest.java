package com.flashbackgltf.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.client.scene.AssetLifecycleListener;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.ClientSceneController.PropLocation;
import com.flashbackgltf.client.ui.FlashbackUndoTracker.Side;
import com.flashbackgltf.client.ui.TimelineTrackModel.Channel;
import com.flashbackgltf.client.ui.TimelineTrackModel.KeyRef;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.TestAssets;
import com.flashbackgltf.core.timeline.InterpolationMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * M6-B: unified transaction undo / redo, Flashback recency arbitration inputs, Auto-Key, camera tools,
 * keyframe copy / paste and prev / next navigation. Synthetic model only (no test_models needed),
 * no OpenGL / GLFW / ImGui natives.
 */
class EditorUiControllerHistoryTest {

    static final String CAM = "rig.glb";

    @TempDir
    Path dir;
    EditorUiControllerTest.FakeEnv env;
    ClientSceneController scene;
    EditorUiController ui;

    @BeforeEach
    void setUp() throws Exception {
        Path models = Files.createDirectories(dir.resolve(ClientSceneController.MODELS_DIR));
        Files.write(models.resolve(CAM), TestAssets.riggedGlb());
        env = new EditorUiControllerTest.FakeEnv(dir);
        scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
        ui = new EditorUiController(() -> scene);
        env.uuid = EditorUiControllerTest.UUID_A;
        scene.clientTick();
    }

    @AfterEach
    void tearDown() {
        FlashbackUndoTracker.reset();
    }

    PropDefinition prop(String id) {
        PropLocation loc = scene.findProp(id);
        assertNotNull(loc, id);
        return loc.prop();
    }

    // ------------------------------------------------------------------ undo / redo

    @Test
    void addAndKeyframesUndoAndRedoWithTheSameIdAndKeys() {
        String id = ui.addProp(CAM, null, new Vector3d(1, 64, 2));
        assertEquals("Add Prop", ui.undoLabel());
        ui.setTransformKeyframe(id, 10, InterpolationMode.LINEAR);
        ui.setVisibilityKeyframe(id, 20, false);
        assertEquals(3, ui.undoDepth());
        assertEquals("Set Visibility Keyframe", ui.undoLabel());

        assertTrue(ui.undo());
        assertEquals("Set Visibility Keyframe", ui.lastHistoryLabel());
        assertTrue(ui.undo());
        assertTrue(ui.undo());
        assertNull(scene.findProp(id), "undo of Add Prop removes it");
        assertNull(ui.selectedId(), "selection reconciled");
        assertFalse(ui.canUndo());
        assertEquals("Add Prop", ui.redoLabel());

        assertTrue(ui.redo());
        assertEquals(id, ui.selectedId(), "redo re-adds with the same id and selects it");
        assertTrue(ui.redo());
        assertTrue(ui.redo());
        assertEquals(1, prop(id).transformKeyframes.size());
        assertEquals(1, prop(id).visibilityKeyframes.size());
        assertFalse(ui.canRedo());

        assertTrue(ui.undo());
        ui.rename(id, "fresh edit");
        assertFalse(ui.canRedo(), "a new forward edit clears redo");
    }

    @Test
    void deleteIsUndoableWithKeysPerReplayUiStateAndSelection() {
        String id = ui.addProp(CAM, "world", new Vector3d(0, 64, 0));
        ui.setTransformKeyframe(id, 5, InterpolationMode.SMOOTH);
        ui.toggleCollapsed(id);
        ui.setTrackColour(id, 0x3366FF);
        ui.select(id);
        assertTrue(scene.isPropExpanded(id));
        int depth = ui.undoDepth();

        assertTrue(ui.delete(id));
        assertNull(scene.findProp(id));
        assertNull(ui.selectedId());
        assertEquals(depth + 1, ui.undoDepth(), "delete is one step and never purges history");
        assertEquals("Delete Prop", ui.undoLabel());

        assertTrue(ui.undo());
        assertEquals("world", scene.findProp(id).sceneName());
        assertEquals(1, prop(id).transformKeyframes.size());
        assertTrue(scene.isPropExpanded(id), "per-replay expanded state restored");
        assertEquals(0x3366FF, scene.trackColourOf(prop(id)), "per-replay colour override restored");
        assertEquals(id, ui.selectedId(), "selection restored");

        assertTrue(ui.redo());
        assertNull(scene.findProp(id));
        assertNull(ui.selectedId());
    }

    @Test
    void scopeMoveAndHideInReplayAreSingleUndoableSteps() {
        String id = ui.addProp(CAM, null, new Vector3d());
        assertTrue(ui.moveToScene(id, "world"));
        assertEquals("Promote to World Preset", ui.undoLabel());
        assertTrue(ui.setHiddenInReplay(id, true));
        assertEquals("Hide in This Scene", ui.undoLabel());

        assertTrue(ui.undo());
        assertFalse(scene.isSharedPropHidden(id));
        assertTrue(ui.undo());
        assertNull(scene.findProp(id).sceneName(), "scope move reverted, not just field values");
        assertTrue(ui.redo());
        assertEquals("world", scene.findProp(id).sceneName());
        assertTrue(ui.redo());
        assertTrue(scene.isSharedPropHidden(id));
    }

    @Test
    void multiPropKeyframeOperationsAreOneAtomicStep() {
        String a = ui.addProp(CAM, null, new Vector3d());
        String b = ui.addProp(CAM, "world", new Vector3d(4, 64, 4));
        for (String id : List.of(a, b)) {
            ui.setTransformKeyframe(id, 5, InterpolationMode.LINEAR);
            ui.setTransformKeyframe(id, 10, InterpolationMode.LINEAR);
        }
        List<KeyRef> refs = List.of(new KeyRef(a, Channel.TRANSFORM, null, 5), new KeyRef(b, Channel.TRANSFORM, null, 5));
        int depth = ui.undoDepth();

        assertTrue(ui.moveKeys(refs, 3, 100));
        assertEquals(depth + 1, ui.undoDepth());
        assertEquals("Move 2 Keyframes", ui.undoLabel());
        assertTrue(ui.undo());
        assertEquals(5.0, prop(a).transformKeyframes.get(0).tick(), 0.0);
        assertEquals(5.0, prop(b).transformKeyframes.get(0).tick(), 0.0);

        assertTrue(ui.setKeysInterpolation(refs, InterpolationMode.EASE_IN));
        assertEquals("Change Interpolation", ui.undoLabel());
        assertTrue(ui.deleteKeys(refs));
        assertEquals("Delete Keyframes", ui.undoLabel());
        assertEquals(depth + 2, ui.undoDepth(), "interpolation + delete = 2 steps for 2 props");
        assertTrue(ui.undo());
        assertEquals(2, prop(a).transformKeyframes.size());
        assertEquals(2, prop(b).transformKeyframes.size());

        // timeline tick-drag across both props: one step on release, selection reconciled on undo
        ui.boxSelect(refs);
        assertTrue(ui.beginKeyDrag());
        ui.updateKeyDrag(4, 100);
        ui.endKeyDrag();
        assertEquals("Move 2 Keyframes", ui.undoLabel());
        assertTrue(ui.selectedKeys().contains(new KeyRef(a, Channel.TRANSFORM, null, 9)));
        assertTrue(ui.undo());
        assertTrue(ui.selectedKeys().isEmpty(), "moved refs no longer exist after undo");
        assertEquals(5.0, prop(a).transformKeyframes.get(0).tick(), 0.0);
    }

    @Test
    void fieldSessionsCommitOneStepOnRelease() {
        String id = ui.addProp(CAM, null, new Vector3d());
        int depth = ui.undoDepth();
        ui.beginFieldEdit();
        ui.recordUndo(id, "Move Prop");
        for (int i = 1; i <= 5; i++) {
            int x = i;
            ui.edit(id, p -> p.position = new Vector3d(x, 64, 0));
            ui.recordUndo(id, "Move Prop"); // repeated activation in the same session merges
            ui.endFieldEditIfIdle(true); // still dragging
        }
        assertTrue(ui.isFieldEditing());
        ui.endFieldEditIfIdle(false);
        assertEquals(depth + 1, ui.undoDepth());
        assertEquals("Move Prop", ui.undoLabel());
        assertTrue(ui.undo());
        assertEquals(0.0, prop(id).position.x, 0.0);

        // a click edit (recordUndo + edit without a field session) commits on the next idle frame
        ui.recordUndo(id, "Edit Material");
        ui.edit(id, p -> p.emissiveStrength = 2.5f);
        ui.endFieldEditIfIdle(false);
        assertEquals("Edit Material", ui.undoLabel());
        // no-op steps are dropped
        int d = ui.undoDepth();
        ui.recordUndo(id, "Nothing");
        ui.endFieldEditIfIdle(false);
        assertEquals(d, ui.undoDepth());
    }

    @Test
    void gizmoDragIsOneStepAndEscapePushesNothing() {
        String id = ui.addProp(CAM, null, new Vector3d());
        ui.select(id);
        ui.setGizmoOp(EditorUiController.GizmoOp.ROTATE);
        ui.beginDrag();
        ui.applyTransform(id, new Vector3d(), new Quaternionf().rotateY(0.3f), new Vector3f(1), 0);
        ui.applyTransform(id, new Vector3d(), new Quaternionf().rotateY(0.6f), new Vector3f(1), 0);
        ui.endDrag();
        assertEquals("Rotate Prop", ui.undoLabel());
        int depth = ui.undoDepth();
        ui.beginDrag();
        ui.applyTransform(id, new Vector3d(9, 9, 9), new Quaternionf(), new Vector3f(1), 0);
        ui.cancelDrag();
        ui.endDrag();
        assertEquals(depth, ui.undoDepth());
    }

    @Test
    void historyIsBoundedAt100Transactions() {
        String id = ui.addProp(CAM, null, new Vector3d());
        for (int i = 0; i < 120; i++) {
            ui.rename(id, "n" + i);
        }
        assertEquals(EditorUiController.MAX_UNDO, ui.undoDepth());
        assertEquals(100, EditorUiController.MAX_UNDO);
    }

    @Test
    void arbitrationInputsFollowTheSharedSequence() {
        String id = ui.addProp(CAM, null, new Vector3d());
        long flashback = HistorySeq.next(); // a native Flashback edit after our Add Prop
        assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseUndo(ui.canUndo(), ui.peekUndoSeq(), true, flashback));
        ui.rename(id, "newer than Flashback");
        assertEquals(Side.GLTF, FlashbackUndoTracker.chooseUndo(ui.canUndo(), ui.peekUndoSeq(), true, flashback));
        ui.undo();
        assertTrue(ui.canRedo());
        FlashbackUndoTracker.recordFlashbackEdit(new Object(), HistorySeq.next());
        assertFalse(ui.canRedo(), "a newer Flashback edit makes our redo stale");
        assertNull(ui.redoLabel());
    }

    // ------------------------------------------------------------------ auto-key

    @Test
    void autoKeyToggleControlsKeyCreationOnTransformEdits() {
        String id = ui.addProp(CAM, null, new Vector3d());
        assertTrue(ui.autoKey(), "Auto-Key defaults on");
        assertFalse(ui.autoKeyActiveFor(id), "no Transform keys yet");
        ui.setTransformKeyframe(id, 0, InterpolationMode.LINEAR);
        assertTrue(ui.autoKeyActiveFor(id));

        ui.setAutoKey(false);
        assertFalse(ui.autoKeyActiveFor(id));
        ui.applyTransform(id, new Vector3d(5, 64, 0), new Quaternionf(), new Vector3f(1), 20);
        assertEquals(1, prop(id).transformKeyframes.size(), "Auto-Key off: no key written");
        assertEquals(5.0, prop(id).position.x, 0.0, "base transform still follows");

        ui.setAutoKey(true);
        ui.applyTransform(id, new Vector3d(6, 64, 0), new Quaternionf(), new Vector3f(1), 20);
        assertEquals(2, prop(id).transformKeyframes.size(), "Auto-Key on: key at the playhead");
        assertEquals(6.0, ui.transformKeyAt(id, 20).position().x, 0.0);
    }

    // ------------------------------------------------------------------ camera tools

    @Test
    void cameraToolsAreUndoableAndRespectAutoKey() {
        String id = ui.addProp(CAM, null, new Vector3d(0, 64, 0));
        CameraPose cam = CameraAlignmentTest.pose(30, 10, 5);
        assertTrue(ui.snapToCamera(id, cam, 0));
        assertEquals("Snap to Camera", ui.undoLabel());
        assertEquals(0, cam.eye().distance(prop(id).position), 1e-9);
        CameraAlignmentTest.assertVec(cam.forward(), prop(id).rotation.transform(new Vector3f(0, 0, 1)));
        assertTrue(ui.undo());
        assertEquals(64.0, prop(id).position.y, 0.0);

        assertTrue(ui.placeInFrontOfCamera(id, cam, 0));
        assertEquals(CameraAlignment.FRONT_DISTANCE, cam.eye().distance(prop(id).position), 1e-6);
        assertTrue(ui.faceCameraUpright(id, cam, 0));
        assertEquals(0f, prop(id).rotation.x, 1e-5f);
        assertEquals(0f, prop(id).rotation.z, 1e-5f);
        Vector3d before = new Vector3d(prop(id).position);
        assertTrue(ui.aimAtCamera(id, cam, 0));
        assertEquals(0, before.distance(prop(id).position), 1e-9, "aim keeps the position");
        Vector3f toEye = new Vector3f((float) (cam.eye().x() - before.x), (float) (cam.eye().y() - before.y),
                (float) (cam.eye().z() - before.z)).normalize();
        CameraAlignmentTest.assertVec(toEye, prop(id).rotation.transform(new Vector3f(0, 0, 1)));

        // with keys + Auto-Key the playhead key follows
        ui.setTransformKeyframe(id, 40, InterpolationMode.LINEAR);
        assertTrue(ui.faceCamera(id, cam, 40));
        CameraAlignmentTest.assertVec(new Vector3f(cam.forward()).negate(),
                ui.transformKeyAt(id, 40).rotation().transform(new Vector3f(0, 0, 1)));

        CameraAlignment.FocusTarget f = ui.focusTarget(id, cam, 40);
        assertNotNull(f, "no render bounds in tests: falls back to the prop position, radius 1");
        assertEquals(CameraAlignment.focusDistance(1.0), f.eye().distance(prop(id).position), 1e-4);
    }

    @Test
    void transformToolsCopyPasteSnapResetAndDrop() {
        String a = ui.addProp(CAM, null, new Vector3d(1.03, 64.51, 2.2));
        String b = ui.addProp(CAM, null, new Vector3d());
        ui.edit(a, p -> {
            p.rotation = new Quaternionf().rotateY(1f);
            p.scale = new Vector3f(2f);
        });
        assertTrue(ui.copyTransform(a, 0));
        assertTrue(ui.pasteTransform(b, 0));
        assertEquals("Paste Transform", ui.undoLabel());
        assertEquals(1.03, prop(b).position.x, 1e-9);
        assertEquals(2f, prop(b).scale.y, 0f);
        assertTrue(ui.snapPosition(a, 0, GizmoMath.SNAP_SIXTEENTH));
        assertEquals(1.0, prop(a).position.x, 1e-9);
        assertEquals(64.5, prop(a).position.y, 1e-9);
        assertTrue(ui.resetRotation(a, 0));
        assertEquals(new Quaternionf(), prop(a).rotation);
        assertEquals(2f, prop(a).scale.x, 0f, "reset rotation keeps scale");
        assertTrue(ui.resetScale(a, 0));
        assertEquals(1f, prop(a).scale.x, 0f);
        assertTrue(ui.dropToGround(a, 0, 60.0));
        assertEquals(60.0, prop(a).position.y, 1e-9, "no render bounds in tests: origin rests on the ground");
        assertFalse(ui.dropToGround(a, 0, Double.NaN));
    }

    @Test
    void duplicateOffsetsAlongCameraRightAndIsUndoable() {
        String id = ui.addProp(CAM, null, new Vector3d(10, 64, 10));
        CameraPose cam = CameraAlignmentTest.pose(0, 0, 0); // camera right = -X
        String copy = ui.duplicate(id, cam);
        assertEquals("Duplicate Prop", ui.undoLabel());
        assertEquals(10 - CameraAlignment.DUPLICATE_OFFSET, prop(copy).position.x, 1e-6);
        assertEquals(10.0, prop(copy).position.z, 1e-6);
        assertTrue(ui.undo());
        assertNull(scene.findProp(copy));
        assertEquals(id, ui.selectedId(), "selection back on the original");
    }

    // ------------------------------------------------------------------ keyframe copy / paste + navigation

    @Test
    void keyframeCopyPasteIsRelativeAtomicAndSelectsThePastedKeys() {
        String a = ui.addProp(CAM, null, new Vector3d(3, 64, 0));
        String b = ui.addProp(CAM, null, new Vector3d());
        ui.setTransformKeyframe(a, 10, InterpolationMode.SMOOTH);
        ui.setVisibilityKeyframe(a, 14, false);
        List<KeyRef> refs = List.of(new KeyRef(a, Channel.TRANSFORM, null, 10), new KeyRef(a, Channel.VISIBILITY, null, 14));
        assertEquals(2, ui.copyKeys(refs));
        assertTrue(ui.isKeyClipboardActive());
        int depth = ui.undoDepth();

        ui.select(a);
        assertEquals(2, ui.pasteKeys(50, 1000, null));
        assertEquals(depth + 1, ui.undoDepth());
        assertEquals("Paste 2 Keyframes", ui.undoLabel());
        assertEquals(InterpolationMode.SMOOTH, ui.transformKeyAt(a, 50).interpolation());
        assertEquals(Boolean.FALSE, ui.visibilityKeyAt(a, 54), "relative offset kept");
        assertTrue(ui.selectedKeys().contains(new KeyRef(a, Channel.TRANSFORM, null, 50)));

        assertEquals(2, ui.pasteKeys(0, 1000, b), "single-prop clipboard pastes into the target prop");
        assertNotNull(ui.transformKeyAt(b, 0));
        assertEquals(Boolean.FALSE, ui.visibilityKeyAt(b, 4));
        assertTrue(ui.undo());
        assertNull(ui.transformKeyAt(b, 0));

        assertEquals(2, ui.pasteKeys(998, 1000, b));
        assertNotNull(ui.transformKeyAt(b, 998));
        assertEquals(Boolean.FALSE, ui.visibilityKeyAt(b, 1000), "clamped to the replay end");

        ui.markFlashbackClipboard();
        assertFalse(ui.isKeyClipboardActive(), "a Flashback copy hands Ctrl+V back to Flashback");
        assertTrue(ui.hasKeyClipboard(), "popup paste still available");
    }

    @Test
    void prevNextKeyframeTicksSpanEveryPropAndChannel() {
        String a = ui.addProp(CAM, null, new Vector3d());
        String b = ui.addProp(CAM, "world", new Vector3d());
        ui.setTransformKeyframe(a, 5, InterpolationMode.LINEAR);
        ui.setVisibilityKeyframe(b, 12, true);
        ui.setBoneKeyframe(a, "b_yaw", 20, new Vector3f(0, 10, 0), null);
        assertEquals(5, ui.nextKeyframeTick(0));
        assertEquals(12, ui.nextKeyframeTick(5));
        assertEquals(20, ui.nextKeyframeTick(12));
        assertEquals(-1, ui.nextKeyframeTick(20));
        assertEquals(12, ui.prevKeyframeTick(20));
        assertEquals(-1, ui.prevKeyframeTick(5));
        assertEquals(20, ui.nextKeyframeTick(a, 5), "per prop: skips b's key at 12");
        assertEquals(5, ui.prevKeyframeTick(a, 12));
        assertEquals(List.of(new KeyRef(a, Channel.BONE, "b_yaw", 20)), ui.keysAt(a, 20));

        assertTrue(ui.setInterpolationAt(a, 20, InterpolationMode.EASE_OUT));
        assertEquals(InterpolationMode.EASE_OUT, TimelineTrackModel.interpolationOf(prop(a), new KeyRef(a, Channel.BONE, "b_yaw", 20)));
        assertTrue(ui.toggleVisibilityKeyframe(a, 30));
        assertEquals(Boolean.FALSE, ui.visibilityKeyAt(a, 30), "toggle keys the inverse of the evaluated state");
        assertTrue(ui.deleteKeysAt(a, 20));
        assertEquals("Delete Keyframe", ui.undoLabel());
        assertTrue(ui.keysAt(a, 20).isEmpty());

        assertEquals(3, EditorUiController.closer(-1, 3, 0, true));
        assertEquals(3, EditorUiController.closer(7, 3, 0, true));
        assertEquals(-1, EditorUiController.closer(-1, 0, 0, true), "strictly after");
        assertEquals(4, EditorUiController.closer(2, 4, 9, false));
    }

    // ------------------------------------------------------------------ misc UX helpers

    @Test
    void eulerCacheIsBoundedAndModelFilterMatchesSubstrings() {
        Quaternionf q = new Quaternionf().rotateX(0.2f);
        for (int i = 0; i < 1000; i++) {
            ui.eulerDegrees("key:prop@" + i, q);
        }
        assertTrue(ui.eulerCacheSize() <= EditorUiController.EULER_CACHE_MAX, "B9: LRU-bounded");
        List<String> models = List.of("cams/Security_Cam.glb", "props/chair.gltf", "pack.zip!/inner/cam_2.glb");
        assertEquals(List.of("cams/Security_Cam.glb", "pack.zip!/inner/cam_2.glb"), EditorUiController.filterModels(models, " CAM"));
        assertEquals(models, EditorUiController.filterModels(models, ""));
        assertTrue(EditorUiController.filterModels(models, "zzz").isEmpty());
        assertEquals("Move Keyframe", EditorUiController.keyCountLabel("Move", 1));
        assertEquals("Move 4 Keyframes", EditorUiController.keyCountLabel("Move", 4));
    }
}
