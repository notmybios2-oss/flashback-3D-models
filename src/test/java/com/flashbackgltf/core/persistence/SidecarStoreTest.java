package com.flashbackgltf.core.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SidecarStoreTest {

    static final String UUID_A = "123e4567-e89b-12d3-a456-426614174000";

    @TempDir
    Path dir;

    private List<Path> allFiles() throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).map(dir::relativize).sorted().toList();
        }
    }

    @Test
    void pathsLayout() {
        SidecarStore store = new SidecarStore(dir);
        Path base = dir.toAbsolutePath().normalize();
        assertEquals(base.resolve("gltf_states").resolve(UUID_A + ".json"), store.replayPath(UUID_A));
        assertEquals(base.resolve("gltf_scenes").resolve("Monde_1.json"), store.scenePath("Monde_1"));
        assertEquals(base.resolve("gltf_states").resolve(UUID_A + ".json"),
                store.replayPath(UUID_A.toUpperCase()), "uuid canonicalized to lower case");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-a-uuid", "../123e4567-e89b-12d3-a456-426614174000",
            "1-1-1-1-1", "123e4567-e89b-12d3-a456-426614174000/..", "123e4567e89b12d3a456426614174000"})
    void invalidUuidRejected(String uuid) {
        SidecarStore store = new SidecarStore(dir);
        assertThrows(IllegalArgumentException.class, () -> store.replayPath(uuid));
        ReplayGltfState s = new ReplayGltfState(uuid);
        assertThrows(IllegalArgumentException.class, () -> store.saveReplay(s));
        assertThrows(IllegalArgumentException.class, () -> store.loadReplay(uuid));
    }

    @Test
    void nullUuidRejected() {
        SidecarStore store = new SidecarStore(dir);
        assertThrows(IllegalArgumentException.class, () -> store.saveReplay(new ReplayGltfState()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"../x", "a/b", "a\\b", "..", ".", ".hidden", "", "con:", "CON", "nul.json",
            "name with space", "trailing.",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void invalidSceneNamesRejected(String name) {
        SidecarStore store = new SidecarStore(dir);
        assertFalse(SidecarStore.isValidSceneName(name));
        assertThrows(IllegalArgumentException.class, () -> store.scenePath(name));
        assertThrows(IllegalArgumentException.class, () -> store.saveScene(new SceneGltfState(name)));
        assertThrows(IllegalArgumentException.class, () -> store.loadScene(name));
        assertThrows(IllegalArgumentException.class, () -> store.deleteScene(name));
    }

    @Test
    void validSceneNamesAccepted() {
        assertEquals(65, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".length());
        assertTrue(SidecarStore.isValidSceneName("Monde_1.v2-final"));
        assertTrue(SidecarStore.isValidSceneName("a".repeat(64)));
        assertTrue(SidecarStore.isValidSceneName("console"));
        assertFalse(SidecarStore.isValidSceneName(null));
    }

    @Test
    void missingFilesYieldFreshState() throws IOException {
        SidecarStore store = new SidecarStore(dir);
        ReplayGltfState r = store.loadReplay(UUID_A);
        assertEquals(UUID_A, r.replayUuid);
        assertTrue(r.props.isEmpty());
        SceneGltfState s = store.loadScene("Monde_1");
        assertEquals("Monde_1", s.sceneName);
        assertTrue(store.findScene("Monde_1").isEmpty());
        assertTrue(store.listScenes().isEmpty());
        assertTrue(allFiles().isEmpty(), "loading must not create files");
    }

    @Test
    void saveLoadOverwriteReplay() throws IOException {
        SidecarStore store = new SidecarStore(dir);
        ReplayGltfState r = new ReplayGltfState(UUID_A);
        r.props.add(GltfJsonTest.fullProp("p1"));
        r.linkedScenes.add("Monde_1");
        store.saveReplay(r);

        ReplayGltfState back = store.loadReplay(UUID_A);
        PropDefinition expected = GltfJsonTest.fullProp("p1");
        GltfJson.normalize(expected);
        GltfJsonTest.assertPropEquals(expected, back.props.get(0));
        assertEquals(List.of("Monde_1"), back.linkedScenes);

        back.props.clear();
        back.hiddenSharedPropIds.add("x");
        store.saveReplay(back);
        ReplayGltfState again = store.loadReplay(UUID_A);
        assertTrue(again.props.isEmpty());
        assertEquals(List.of("x"), again.hiddenSharedPropIds);

        byte[] bytes = Files.readAllBytes(store.replayPath(UUID_A));
        assertTrue(bytes.length > 0 && bytes[0] == '{', "UTF-8 without BOM");
        assertEquals(List.of(Path.of("gltf_states", UUID_A + ".json")), allFiles(), "no temp files left");
    }

    @Test
    void sceneSaveListDelete() throws IOException {
        SidecarStore store = new SidecarStore(dir);
        for (String name : List.of("zeta", "Monde_1.v2-final", "alpha")) {
            SceneGltfState s = new SceneGltfState(name);
            s.props.add(GltfJsonTest.fullProp("id-" + name));
            store.saveScene(s);
        }
        // stray files that must be ignored
        Files.writeString(store.scenesDir().resolve("notes.txt"), "x");
        Files.writeString(store.scenesDir().resolve(".hidden.json"), "{}");
        Files.writeString(store.scenesDir().resolve("alpha.json.123.tmp"), "{}");

        assertEquals(List.of("Monde_1.v2-final", "alpha", "zeta"), store.listScenes());
        SceneGltfState alpha = store.loadScene("alpha");
        assertEquals("alpha", alpha.sceneName);
        assertEquals("id-alpha", alpha.props.get(0).id);

        assertTrue(store.deleteScene("alpha"));
        assertFalse(store.deleteScene("alpha"));
        assertEquals(List.of("Monde_1.v2-final", "zeta"), store.listScenes());
        String text = Files.readString(store.scenePath("zeta"), StandardCharsets.UTF_8);
        assertTrue(text.contains("\"sceneName\": \"zeta\""));
    }

    @Test
    void neverTouchesFlashbackFiles() throws IOException {
        Path editorStates = dir.resolve("editor_states");
        Files.createDirectories(editorStates);
        Path editorFile = editorStates.resolve(UUID_A + ".json");
        Files.writeString(editorFile, "flashback-owned");
        Path replayZip = dir.resolve("replays").resolve("r.zip");
        Files.createDirectories(replayZip.getParent());
        Files.writeString(replayZip, "zip");

        SidecarStore store = new SidecarStore(dir);
        ReplayGltfState r = new ReplayGltfState(UUID_A);
        r.props.add(GltfJsonTest.fullProp("p"));
        store.saveReplay(r);
        store.saveScene(new SceneGltfState("s1"));
        store.deleteScene("s1");

        assertEquals("flashback-owned", Files.readString(editorFile));
        assertEquals("zip", Files.readString(replayZip));
        assertEquals(List.of(Path.of("editor_states", UUID_A + ".json"),
                Path.of("gltf_states", UUID_A + ".json"),
                Path.of("replays", "r.zip")), allFiles());

        // write guard refuses anything outside the two managed directories
        assertThrows(IllegalStateException.class, () -> store.checkWritable(editorFile));
        assertThrows(IllegalStateException.class, () -> store.checkWritable(replayZip));
        assertThrows(IllegalStateException.class, () -> store.checkWritable(dir.resolve("x.json")));
        assertThrows(IllegalStateException.class,
                () -> store.checkWritable(store.scenesDir().resolve("sub").resolve("x.json")));
        assertThrows(IllegalStateException.class,
                () -> store.checkWritable(store.scenesDir().resolve("..").resolve("editor_states").resolve("x.json")));
        assertThrows(IllegalStateException.class, () -> store.checkWritable(store.statesDir().resolve("x.zip")));
        store.checkWritable(store.statesDir().resolve(UUID_A + ".json"));
        store.checkWritable(store.scenesDir().resolve("a.json"));
    }

    @Test
    void freshDirNeverCreatesEditorStates() throws IOException {
        Path fresh = dir.resolve("fresh");
        SidecarStore store = new SidecarStore(fresh);
        store.saveReplay(new ReplayGltfState(UUID_A));
        store.saveScene(new SceneGltfState("a"));
        try (Stream<Path> s = Files.list(fresh)) {
            assertEquals(List.of("gltf_scenes", "gltf_states"),
                    s.map(p -> p.getFileName().toString()).sorted().toList());
        }
    }

    @Test
    void futureSchemaFileIsRejectedNotOverwritten() throws IOException {
        SidecarStore store = new SidecarStore(dir);
        Path p = store.replayPath(UUID_A);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "{\"schemaVersion\": 3}");
        assertThrows(GltfJsonException.class, () -> store.loadReplay(UUID_A));
        assertEquals("{\"schemaVersion\": 3}", Files.readString(p));
    }

    @Test
    void failedWriteLeavesNoTempAndKeepsOldFile() throws IOException {
        SidecarStore store = new SidecarStore(dir);
        SceneGltfState good = new SceneGltfState("s");
        store.saveScene(good);
        String before = Files.readString(store.scenePath("s"));
        SceneGltfState bad = new SceneGltfState("s");
        PropDefinition p = new PropDefinition();
        p.scale.x = Float.NaN;
        bad.props.add(p);
        assertThrows(GltfJsonException.class, () -> store.saveScene(bad));
        assertEquals(before, Files.readString(store.scenePath("s")));
        assertEquals(List.of(Path.of("gltf_scenes", "s.json")), allFiles());
    }

    @Test
    void fileUuidIsOverriddenByFileName() throws IOException {
        SidecarStore store = new SidecarStore(dir);
        Path p = store.replayPath(UUID_A);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "﻿{\"replayUuid\": \"00000000-0000-0000-0000-000000000000\"}");
        assertEquals(UUID_A, store.loadReplay(UUID_A).replayUuid);
    }
}
