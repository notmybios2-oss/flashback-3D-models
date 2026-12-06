package com.flashbackgltf.core.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M9: schema 2 scene buckets, v1 migration + backup, read-only resolution, trash, three-scope merge. */
class SceneBucketsTest {

    static final String UUID_A = "123e4567-e89b-12d3-a456-426614174000";

    @TempDir
    Path dir;

    static PropDefinition prop(String id) {
        PropDefinition p = new PropDefinition();
        p.id = id;
        p.name = id;
        p.assetPath = "m.glb";
        return p;
    }

    static ReplayGltfState v1(String... ids) {
        String props = String.join(",", java.util.Arrays.stream(ids)
                .map(id -> "{\"id\":\"" + id + "\",\"assetPath\":\"m.glb\"}").toList());
        return GltfJson.readReplay("{\"schemaVersion\":1,\"replayUuid\":\"" + UUID_A + "\",\"props\":[" + props
                + "],\"hiddenSharedPropIds\":[\"hidden-preset-prop\"],\"linkedScenes\":[\"street\"]}");
    }

    private static List<String> ids(List<PropDefinition> props) {
        return props.stream().map(p -> p.id).toList();
    }

    // ------------------------------------------------------------------ migration

    @Test
    void v1MigrationMovesFlatPropsAndHiddenIdsIntoTheInitialSceneBucket() {
        ReplayGltfState s = v1("a", "b");
        assertEquals(1, s.loadedSchemaVersion);
        assertTrue(SceneBuckets.needsMigration(s));
        assertTrue(SceneBuckets.migrateIfNeeded(s, 0, "Scene 1"));
        assertEquals(1, s.sceneBuckets.size());
        SceneBucket b = s.sceneBuckets.get(0);
        assertEquals(0, b.index);
        assertEquals("Scene 1", b.nameHint);
        assertEquals(List.of("a", "b"), ids(b.props));
        assertEquals(List.of("hidden-preset-prop"), b.hiddenSharedPropIds);
        assertTrue(s.props.isEmpty(), "legacy props cleared");
        assertTrue(s.hiddenSharedPropIds.isEmpty(), "legacy hidden ids moved");
        assertTrue(s.wasMigratedFromV1());
        assertEquals(List.of("street"), s.linkedScenes, "World Preset links stay replay-wide");
        assertFalse(SceneBuckets.migrateIfNeeded(s, 0, "Scene 1"), "idempotent");

        String json = GltfJson.toJson(s);
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        assertEquals(2, root.get("schemaVersion").getAsInt());
        assertFalse(root.has("props"), "schema 2 never duplicates props at the top level: " + json);
        assertEquals(2, root.getAsJsonArray("sceneBuckets").get(0).getAsJsonObject().getAsJsonArray("props").size());
        ReplayGltfState back = GltfJson.readReplay(json);
        assertEquals(2, back.loadedSchemaVersion);
        assertFalse(SceneBuckets.needsMigration(back));
        assertEquals(List.of("a", "b"), ids(back.sceneBuckets.get(0).props));
    }

    @Test
    void migrationTargetsTheActiveSceneAndCreatesPrecedingEmptyBuckets() {
        ReplayGltfState s = v1("a");
        assertTrue(SceneBuckets.migrateIfNeeded(s, 2, "Ending"));
        assertEquals(List.of("Scene 1", "Scene 2", "Ending"), s.sceneBuckets.stream().map(b -> b.nameHint).toList());
        assertEquals(List.of(0, 1, 2), s.sceneBuckets.stream().map(b -> b.index).toList());
        assertTrue(s.sceneBuckets.get(0).props.isEmpty());
        assertEquals(List.of("a"), ids(s.sceneBuckets.get(2).props));
        ReplayGltfState t = v1("x");
        SceneBuckets.migrateIfNeeded(t, -4, null);
        assertEquals("Scene 1", t.sceneBuckets.get(0).nameHint, "fallback index 0 / 'Scene 1'");
    }

    @Test
    void missingSchemaVersionMeansOneAndEmptyV2NeedsNoMigration() {
        ReplayGltfState legacy = GltfJson.readReplay("{\"props\":[{\"id\":\"p\"}]}");
        assertEquals(1, legacy.loadedSchemaVersion);
        assertTrue(SceneBuckets.needsMigration(legacy));
        ReplayGltfState fresh = new ReplayGltfState(UUID_A);
        assertFalse(SceneBuckets.needsMigration(fresh));
        assertFalse(SceneBuckets.migrateIfNeeded(fresh, 0, "Scene 1"));
        assertTrue(fresh.sceneBuckets.isEmpty());
    }

    // ------------------------------------------------------------------ disk backup + path guard

    @Test
    void firstSaveOfAV1FileKeepsAV1BackupOnceAndNeverTouchesEditorStates() throws IOException {
        SidecarStore store = new SidecarStore(dir);
        Path file = store.replayPath(UUID_A);
        Files.createDirectories(file.getParent());
        String original = "{\"schemaVersion\": 1, \"props\": [{\"id\": \"a\", \"assetPath\": \"m.glb\"}]}";
        Files.writeString(file, original);
        Path editorStates = Files.createDirectories(dir.resolve("editor_states"));
        Path flashback = editorStates.resolve(UUID_A + ".json");
        Files.writeString(flashback, "{\"flashback\":true}");

        ReplayGltfState s = store.loadReplay(UUID_A);
        assertTrue(Files.notExists(store.replayBackupPath(UUID_A)), "load alone never writes");
        SceneBuckets.migrateIfNeeded(s, 0, "Scene 1");
        store.saveReplay(s);
        Path bak = store.replayBackupPath(UUID_A);
        assertEquals(dir.toAbsolutePath().normalize().resolve("gltf_states").resolve(UUID_A + ".json.v1.bak"), bak);
        assertEquals(original, Files.readString(bak), "v1 bytes preserved");
        assertEquals(2, store.loadReplay(UUID_A).loadedSchemaVersion);

        s.sceneBuckets.get(0).props.get(0).name = "renamed";
        store.saveReplay(s);
        assertEquals(original, Files.readString(bak), "backup written once");
        assertEquals("{\"flashback\":true}", Files.readString(flashback), "editor_states untouched");

        // a fresh store (next session) sees an on-disk v2 file: no new backup work
        Files.delete(bak);
        new SidecarStore(dir).saveReplay(store.loadReplay(UUID_A));
        assertTrue(Files.notExists(bak), "v2 on disk: nothing to back up");

        // an unmigrated v1 file overwritten by a fresh store is still backed up (on-disk version check)
        Files.writeString(file, original);
        new SidecarStore(dir).saveReplay(new ReplayGltfState(UUID_A));
        assertEquals(original, Files.readString(bak));
    }

    @Test
    void writeGuardAcceptsOnlyTheV1BackupNameInsideGltfStates() {
        SidecarStore store = new SidecarStore(dir);
        Path states = store.statesDir();
        store.checkWritable(states.resolve(UUID_A + ".json.v1.bak"));
        assertThrows(IllegalStateException.class, () -> store.checkWritable(states.resolve("evil.json.v1.bak")));
        assertThrows(IllegalStateException.class, () -> store.checkWritable(states.resolve(UUID_A + ".bak")));
        assertThrows(IllegalStateException.class,
                () -> store.checkWritable(store.scenesDir().resolve(UUID_A + ".json.v1.bak")));
        assertThrows(IllegalStateException.class,
                () -> store.checkWritable(dir.resolve("editor_states").resolve(UUID_A + ".json")));
        assertThrows(IllegalStateException.class,
                () -> store.checkWritable(dir.resolve("editor_states").resolve(UUID_A + ".json.v1.bak")));
    }

    // ------------------------------------------------------------------ resolution

    static ReplayGltfState buckets(String... names) {
        ReplayGltfState s = new ReplayGltfState(UUID_A);
        for (int i = 0; i < names.length; i++) {
            SceneBucket b = new SceneBucket(i, names[i]);
            b.props.add(prop("p" + i));
            s.sceneBuckets.add(b);
        }
        return s;
    }

    @Test
    void resolveBucketPriorityExactThenUniqueNameThenIndexThenEmpty() {
        ReplayGltfState s = buckets("Scene 1", "Intro", "Ending");
        List<String> warnings = new ArrayList<>();
        assertSame(s.sceneBuckets.get(1), SceneBuckets.resolveBucket(s, 1, "Intro", warnings::add));
        assertTrue(warnings.isEmpty(), "exact match is silent");

        assertSame(s.sceneBuckets.get(2), SceneBuckets.resolveBucket(s, 0, "Ending", warnings::add), "unique name");
        assertEquals(1, warnings.size());

        assertSame(s.sceneBuckets.get(1), SceneBuckets.resolveBucket(s, 1, "Renamed", warnings::add), "index");
        assertEquals(2, warnings.size());

        SceneBucket empty = SceneBuckets.resolveBucket(s, 7, "Nope", warnings::add);
        assertTrue(empty.props.isEmpty());
        assertFalse(SceneBuckets.isAttached(s, empty), "fallback is detached");
        assertEquals(3, s.sceneBuckets.size(), "read-only: nothing added");

        ReplayGltfState dup = buckets("Take", "Take", "Other");
        assertSame(dup.sceneBuckets.get(2), SceneBuckets.resolveBucket(dup, 2, "Take", null),
                "ambiguous name falls through to the index");
        assertNotNull(SceneBuckets.resolveBucket(null, 0, null, null), "never throws");
    }

    @Test
    void trashKeepsPropsCapsAtTwentyAndSkipsEmptyBuckets() {
        ReplayGltfState s = buckets("Scene 1");
        assertNull(SceneBuckets.trash(s, new SceneBucket(3, "empty"), 1L));
        for (int i = 0; i < SceneBuckets.MAX_TRASHED + 5; i++) {
            SceneBucket b = new SceneBucket(1, "Deleted " + i);
            b.props.add(prop("d" + i));
            TrashedSceneBucket t = SceneBuckets.trash(s, b, 1000L + i);
            assertEquals(1000L + i, t.deletedAtEpochMs);
        }
        assertEquals(SceneBuckets.MAX_TRASHED, s.trashedSceneBuckets.size());
        assertEquals("Deleted 5", s.trashedSceneBuckets.get(0).nameHint, "oldest dropped first");
        assertTrue(SceneBuckets.allPropIds(s).containsAll(List.of("p0", "d24")));
        ReplayGltfState back = GltfJson.readReplay(GltfJson.toJson(s));
        assertEquals(SceneBuckets.MAX_TRASHED, back.trashedSceneBuckets.size());
        assertEquals("d24", back.trashedSceneBuckets.get(19).props.get(0).id);
    }

    // ------------------------------------------------------------------ three-scope merge

    @Test
    void mergeOrderIsPresetThenAllScenesThenThisSceneWithPerSceneHiddenIds() {
        SceneGltfState preset = new SceneGltfState("street");
        preset.props.addAll(List.of(prop("lamp"), prop("bench"), prop("tree")));
        ReplayGltfState s = new ReplayGltfState(UUID_A);
        s.linkedScenes.add("street");
        s.replayWideProps.add(prop("set"));
        SceneBucket one = new SceneBucket(0, "Scene 1");
        one.props.add(prop("cam1"));
        one.hiddenSharedPropIds.add("bench");
        SceneBucket two = new SceneBucket(1, "Scene 2");
        two.props.add(prop("cam2"));
        s.sceneBuckets.addAll(List.of(one, two));
        s.hiddenSharedPropIds.add("tree"); // legacy replay-wide hide still applies everywhere

        Map<String, SceneGltfState> presets = Map.of("street", preset);
        List<ResolvedProp> s1 = SceneMerger.resolve(s, 0, "Scene 1", presets::get, new ArrayList<>());
        assertEquals(List.of("WORLD_PRESET:lamp", "ALL_SCENES:set", "THIS_SCENE:cam1"),
                s1.stream().map(r -> r.scope() + ":" + r.prop().id).toList());
        assertEquals("street", s1.get(0).sceneName());
        List<ResolvedProp> s2 = SceneMerger.resolve(s, 1, "Scene 2", presets::get, new ArrayList<>());
        assertEquals(List.of("WORLD_PRESET:lamp", "WORLD_PRESET:bench", "ALL_SCENES:set", "THIS_SCENE:cam2"),
                s2.stream().map(r -> r.scope() + ":" + r.prop().id).toList());
        // deterministic: same input, same output
        assertEquals(s2, SceneMerger.resolve(s, 1, "Scene 2", presets::get, new ArrayList<>()));
        // a replay prop with a preset id shadows the preset copy
        two.props.add(prop("lamp"));
        assertEquals(List.of("WORLD_PRESET:bench", "ALL_SCENES:set", "THIS_SCENE:cam2", "THIS_SCENE:lamp"),
                SceneMerger.resolve(s, 1, "Scene 2", presets::get, new ArrayList<>()).stream()
                        .map(r -> r.scope() + ":" + r.prop().id).toList());
    }

    @Test
    void resolvedPropScopeContract() {
        PropDefinition p = prop("p");
        assertThrows(IllegalArgumentException.class, () -> new ResolvedProp(p, PropScope.WORLD_PRESET, null));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedProp(p, PropScope.ALL_SCENES, "x"));
        assertThrows(IllegalArgumentException.class, () -> new ResolvedProp(p, PropScope.THIS_SCENE, "x"));
        assertEquals("World Preset (Cross-Replay)", PropScope.WORLD_PRESET.label());
        assertEquals("All Scenes (This Replay)", PropScope.ALL_SCENES.label());
    }
}
