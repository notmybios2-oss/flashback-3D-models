package com.flashbackgltf.client.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.client.ui.EditorUiController;
import com.flashbackgltf.client.ui.FlashbackUndoTracker;
import com.flashbackgltf.client.ui.FlashbackUndoTracker.Side;
import com.flashbackgltf.client.ui.HistorySeq;
import com.flashbackgltf.client.ui.SelfTestAssets;
import com.flashbackgltf.core.persistence.GltfJson;
import com.flashbackgltf.core.persistence.PropScope;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.SceneBucket;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.persistence.TrashedSceneBucket;
import com.flashbackgltf.core.timeline.InterpolationMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M9: native Flashback scenes (This Scene / All Scenes / World Preset) through the real controllers. */
class FlashbackScenesTest {

    static final String UUID_A = "5c0e5e5e-1111-4b6e-9d7a-0000000000a9";
    static final String BOX = "box.glb";

    @TempDir
    Path dir;
    SimulatedReplayEnvironment env;
    ClientSceneController scene;
    EditorUiController ui;
    SidecarStore store;

    @BeforeEach
    void setUp() throws Exception {
        Path models = Files.createDirectories(dir.resolve(ClientSceneController.MODELS_DIR));
        Files.write(models.resolve(BOX), SelfTestAssets.offOriginBoxGlb());
        env = new SimulatedReplayEnvironment(dir, null);
        scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
        scene.setClock(() -> 1234L);
        ui = new EditorUiController(() -> scene);
        store = new SidecarStore(dir);
        open();
    }

    void open() {
        env.replayUuid = UUID_A;
        scene.clientTick();
        assertEquals(UUID_A, scene.getActiveReplayUuid());
        ui.scene(); // registers the per-scene history listener
    }

    void tick() {
        scene.clientTick();
    }

    Set<String> visible() {
        return scene.getResolvedProps().stream().map(r -> r.prop().id).collect(Collectors.toSet());
    }

    String add(String name) {
        return ui.addProp(BOX, null, new Vector3d(1, 64, 1), name);
    }

    ReplayGltfState disk() throws Exception {
        return store.loadReplay(UUID_A);
    }

    @Test
    void defaultAddTargetsThisSceneAndIsSavedAsSchema2Bucket() throws Exception {
        String id = add("lamp");
        assertEquals(PropScope.THIS_SCENE, scene.findProp(id).scope());
        assertEquals("Scene 1", scene.activeSceneName());
        assertEquals("[Scene: Scene 1]", ui.badgeOf(scene.findProp(id)));
        ReplayGltfState d = disk();
        assertEquals(2, d.loadedSchemaVersion);
        assertEquals("Scene 1", d.sceneBuckets.get(0).nameHint);
        assertEquals(id, d.sceneBuckets.get(0).props.get(0).id);
        assertTrue(d.props.isEmpty() && d.replayWideProps.isEmpty());
        assertTrue(Files.readString(store.replayPath(UUID_A)).contains("\"sceneBuckets\""));
    }

    @Test
    void scenesIsolateThisScenePropsWhileAllScenesPropsStayVisible() {
        String a = add("A");
        String wide = ui.addProp(BOX, PropScope.ALL_SCENES, null, new Vector3d(), "set");
        env.createScene("Scene 2");
        tick();
        assertEquals("Scene 2", scene.activeSceneName());
        assertEquals(Set.of(wide), visible(), "Scene 1 prop hidden in Scene 2");
        assertNull(scene.findProp(a));
        String b = add("B");
        assertEquals(Set.of(wide, b), visible());
        env.switchTo(0);
        tick();
        assertEquals(Set.of(wide, a), visible(), "Scene 2 prop hidden in Scene 1");
        assertNull(scene.findProp(b));
        assertEquals(2, scene.evaluateVisibleProps().size(), "render list follows the active scene");
        env.switchTo(1);
        scene.evaluateVisibleProps(); // render frame alone picks up the switch
        assertEquals(Set.of(wide, b), visible());
    }

    @Test
    void renameUpdatesNameHintAndKeepsProps() throws Exception {
        add("A");
        env.createScene("Scene 2");
        tick();
        String b = add("B");
        env.renameCurrent("Ending Cut");
        tick();
        assertEquals("Ending Cut", scene.activeSceneName());
        assertEquals(Set.of(b), visible());
        assertEquals("Ending Cut", disk().sceneBuckets.get(1).nameHint, "rename saved");
        assertEquals(b, disk().sceneBuckets.get(1).props.get(0).id);
    }

    @Test
    void deleteForeverTrashesPropsAndRestoreRecoversThemUndoably() throws Exception {
        String a = add("A");
        env.createScene("Ending Cut");
        tick();
        String b = add("B");
        ui.setTransformKeyframe(b, 0, InterpolationMode.LINEAR);
        ui.setTransformKeyframe(b, 20, InterpolationMode.SMOOTH);
        env.deleteCurrent(); // Flashback: allowed because the scene has no Flashback keyframe tracks
        tick();
        assertEquals("Scene 1", scene.activeSceneName());
        assertEquals(1, scene.getSceneBuckets().size());
        List<TrashedSceneBucket> trash = scene.getTrashedSceneBuckets();
        assertEquals(1, trash.size());
        assertEquals("Ending Cut", trash.get(0).nameHint);
        assertEquals(1234L, trash.get(0).deletedAtEpochMs);
        assertEquals(List.of("Scene 'Ending Cut' deleted - 1 3D object(s) saved in glTF -> Restore Deleted Scene Props"),
                scene.pollSceneNotices());
        assertEquals(1, disk().trashedSceneBuckets.size(), "trash saved");
        assertEquals(Set.of(a), visible());

        List<String> restored = ui.restoreDeletedScene(trash.get(0));
        assertEquals(List.of(b), restored, "no collision: id kept");
        assertEquals(Set.of(a, b), visible());
        assertEquals(2, scene.findProp(b).prop().transformKeyframes.size(), "keyframes restored");
        assertTrue(scene.getTrashedSceneBuckets().isEmpty());
        assertEquals("Restore Deleted Scene Props", ui.undoLabel());
        assertTrue(ui.undo());
        assertNull(scene.findProp(b));
        assertEquals(1, scene.getTrashedSceneBuckets().size(), "trash entry back after undo");
        assertTrue(ui.redo());
        assertNotNull(scene.findProp(b));
        assertTrue(scene.getTrashedSceneBuckets().isEmpty());
        assertTrue(disk().trashedSceneBuckets.isEmpty());
    }

    @Test
    void deletingAnEarlierSceneReindexesAndKeepsTheActiveScene() throws Exception {
        add("A");
        env.createScene("Scene 2");
        tick();
        env.createScene("Scene 3");
        tick();
        String c = add("C");
        env.switchTo(1);
        tick();
        env.deleteCurrent(); // empty Scene 2: nothing trashed, Scene 3 shifts to index 1
        tick();
        assertTrue(scene.getTrashedSceneBuckets().isEmpty());
        assertEquals("Scene 3", scene.activeSceneName());
        assertEquals(Set.of(c), visible());
        assertEquals(List.of(0, 1), scene.getSceneBuckets().stream().map(bk -> bk.index).toList());
        assertEquals(List.of("Scene 1", "Scene 3"), disk().sceneBuckets.stream().map(bk -> bk.nameHint).toList());
    }

    @Test
    void copyFromSceneDeepCopiesWithNewIdsInOneUndoStep() {
        String a = add("A");
        ui.setTransformKeyframe(a, 0, InterpolationMode.LINEAR);
        ui.setTransformKeyframe(a, 40, InterpolationMode.SMOOTH);
        String a2 = add("A2");
        env.createScene("Scene 2");
        tick();
        assertEquals(1, ui.copySources().size());
        assertEquals(0, ui.thisSceneCount());
        List<String> ids = ui.copyPropsFromScene(0);
        assertEquals(2, ids.size());
        assertFalse(ids.contains(a) || ids.contains(a2), "brand-new UUIDs");
        assertEquals(Set.copyOf(ids), visible());
        assertEquals(2, scene.findProp(ids.get(0)).prop().transformKeyframes.size(), "full keyframe tracks");
        assertEquals(GltfJson.gson().toJson(GltfJson.copyProp(scene.getSceneBuckets().get(0).props.get(0)).transformKeyframes),
                GltfJson.gson().toJson(scene.findProp(ids.get(0)).prop().transformKeyframes));
        assertTrue(ui.undo());
        assertTrue(visible().isEmpty(), "one Ctrl+Z removes every copy");
        env.switchTo(0);
        tick();
        assertEquals(Set.of(a, a2), visible(), "source untouched");
    }

    @Test
    void scopeMovesBetweenThisSceneAllScenesAndPresetAreUndoable() {
        String a = add("A");
        assertTrue(ui.moveToAllScenes(a));
        assertEquals(PropScope.ALL_SCENES, scene.findProp(a).scope());
        env.createScene("Scene 2");
        tick();
        assertNotNull(scene.findProp(a), "All Scenes prop visible in Scene 2");
        assertTrue(ui.moveToThisScene(a));
        assertEquals(PropScope.THIS_SCENE, scene.findProp(a).scope());
        assertTrue(ui.undo());
        assertEquals(PropScope.ALL_SCENES, scene.findProp(a).scope());
        assertTrue(ui.moveToScene(a, "street"));
        assertEquals("[Preset: street]", ui.badgeOf(scene.findProp(a)));
        assertTrue(ui.setHiddenInReplay(a, true));
        assertTrue(scene.isSharedPropHidden(a));
        env.switchTo(0);
        tick();
        assertFalse(scene.isSharedPropHidden(a), "preset hides are per scene");
        assertTrue(visible().contains(a));
    }

    @Test
    void undoHistoryIsPerSceneAndInterleavesWithFlashbackPerScene() {
        Object scene1 = env.scenes().get(0);
        String a = add("A");
        assertTrue(ui.rename(a, "A renamed"));
        env.createScene("Scene 2");
        tick();
        Object scene2 = env.scenes().get(1);
        assertSame(scene2, scene.activeSceneKey());
        assertFalse(ui.canUndo(), "Scene 2 starts with an empty glTF history");
        String b = add("B");
        assertEquals("Add Prop", ui.undoLabel());
        env.switchTo(0);
        tick();
        assertEquals("Rename Prop", ui.undoLabel(), "Scene 1 history is back");
        assertTrue(ui.undo());
        assertEquals("A", scene.findProp(a).prop().name);
        env.switchTo(1);
        tick();
        assertNotNull(scene.findProp(b), "Ctrl+Z in Scene 1 never undid Scene 2's add");

        // Flashback camera edit in Scene 1, prop move in Scene 2, back to Scene 1: Ctrl+Z -> Flashback side
        env.switchTo(0);
        tick();
        long cameraEdit = HistorySeq.next();
        FlashbackUndoTracker.recordFlashbackEdit(scene1, new Object(), cameraEdit);
        env.switchTo(1);
        tick();
        assertTrue(ui.edit(b, p -> { }));
        ui.recordUndo(b, "Move Prop");
        ui.edit(b, p -> p.position.x += 2);
        ui.settleHistory();
        env.switchTo(0);
        tick();
        assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseUndo(ui.canUndo(), ui.peekUndoSeq(), true, cameraEdit));

        // per-scene redo staleness: a Flashback edit in Scene 2 leaves Scene 1's glTF redo alone
        assertFalse(ui.canRedo(), "the newer Scene 1 camera edit made Scene 1's glTF redo stale");
        assertTrue(ui.rename(a, "A again")); // fresh forward glTF edit in Scene 1
        assertTrue(ui.undo());
        assertTrue(ui.canRedo());
        FlashbackUndoTracker.recordFlashbackEdit(scene2, new Object(), HistorySeq.next());
        assertTrue(ui.canRedo(), "Scene 2's native edit does not invalidate Scene 1's redo");
        FlashbackUndoTracker.recordFlashbackEdit(scene1, new Object(), HistorySeq.next());
        assertFalse(ui.canRedo(), "Scene 1's native edit does");
    }

    @Test
    void queuedBatchExportRendersEachJobsSceneWithoutMutatingLiveBuckets() throws Exception {
        String wide = ui.addProp(BOX, PropScope.ALL_SCENES, null, new Vector3d(), "set");
        String a = add("A");
        env.createScene("Scene 2");
        tick();
        String b = add("B");
        String before = Files.readString(store.replayPath(UUID_A));
        int writes = scene.diskWrites();
        List<SceneBucket> buckets = scene.getSceneBuckets();

        env.startExport(0); // job queued while Scene 1 was selected: fresh scene objects
        assertEquals(2, scene.evaluateVisibleProps().size());
        assertEquals(Set.of(wide, a), visible());
        assertTrue(scene.isExportView());
        tick();
        env.startExport(1);
        scene.evaluateVisibleProps();
        assertEquals(Set.of(wide, b), visible());
        tick();
        assertEquals(buckets, scene.getSceneBuckets(), "same bucket objects, nothing rebound");
        assertTrue(scene.getTrashedSceneBuckets().isEmpty(), "fresh export scene objects never trash live buckets");
        assertEquals(writes, scene.diskWrites());
        assertEquals(before, Files.readString(store.replayPath(UUID_A)));

        env.endExport();
        tick();
        assertFalse(scene.isExportView());
        assertEquals(Set.of(wide, b), visible(), "back to the live scene");
        assertTrue(scene.getTrashedSceneBuckets().isEmpty());
    }

    @Test
    void v1SidecarMigratesIntoTheActiveSceneOnOpenAndBacksUpOnFirstSave() throws Exception {
        scene.close();
        String v1 = "{\"schemaVersion\": 1, \"replayUuid\": \"" + UUID_A + "\", \"props\": [{\"id\": \"old\", "
                + "\"assetPath\": \"" + BOX + "\"}], \"hiddenSharedPropIds\": [\"x\"]}";
        Files.createDirectories(store.statesDir());
        Files.writeString(store.replayPath(UUID_A), v1);
        env = new SimulatedReplayEnvironment(dir, UUID_A);
        env.createScene("Intro");
        env.switchTo(1);
        scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
        ui = new EditorUiController(() -> scene);
        open();
        assertEquals(Set.of("old"), visible());
        assertEquals(PropScope.THIS_SCENE, scene.findProp("old").scope());
        assertEquals(List.of("Scene 1", "Intro"), scene.getSceneBuckets().stream().map(bk -> bk.nameHint).toList());
        assertTrue(scene.getSceneBuckets().get(0).props.isEmpty());
        assertEquals(v1, Files.readString(store.replayPath(UUID_A)), "load alone never writes");
        assertTrue(Files.notExists(store.replayBackupPath(UUID_A)));
        env.switchTo(0);
        tick();
        assertTrue(visible().isEmpty(), "migrated props belong to the scene that was active");

        add("new");
        assertEquals(v1, Files.readString(store.replayBackupPath(UUID_A)), "v1 backup kept");
        ReplayGltfState d = disk();
        assertEquals(2, d.loadedSchemaVersion);
        assertEquals("old", d.sceneBuckets.get(1).props.get(0).id);
        assertEquals(List.of("x"), d.sceneBuckets.get(1).hiddenSharedPropIds);
    }

    @Test
    void bucketsWithoutAMatchingFlashbackSceneAreKeptOnLoad() throws Exception {
        add("A");
        env.createScene("Scene 2");
        tick();
        String b = add("B");
        scene.close();
        env = new SimulatedReplayEnvironment(dir, UUID_A); // Flashback state lost: one scene only
        scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
        ui = new EditorUiController(() -> scene);
        open();
        assertEquals(2, scene.getSceneBuckets().size(), "orphan bucket kept, not deleted");
        assertEquals(1, ui.copySources().size(), "and offered as a copy source");
        assertTrue(scene.getTrashedSceneBuckets().isEmpty());
        List<String> ids = ui.copyPropsFromScene(1);
        assertEquals(1, ids.size());
        assertNotEquals(b, ids.get(0));
    }
}
