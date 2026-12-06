package com.flashbackgltf.client.scene;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure-Java stand-in for Flashback's replay + {@code EditorState} scenes, used by the in-game self-test
 * ({@code SelfTestSuite}) and the unit tests. Mirrors Flashback 0.43.3 semantics: scenes are an ordered
 * list of objects without ids ("Scene 1" by default), create appends and selects, rename mutates the
 * current scene, delete removes the current scene and clamps the index, and an export job renders a deep
 * copy ({@code EditorState.copy()}: fresh scene objects, same names, its own scene index).
 */
public final class SimulatedReplayEnvironment implements ReplayEnvironment {

    /** One simulated {@code EditorScene} (identity is the object itself). */
    public static final class Scene {
        public String name;

        Scene(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return "Scene[" + name + "]@" + Integer.toHexString(System.identityHashCode(this));
        }
    }

    private final Path dataDir;
    public String replayUuid;
    public double tick;
    private final List<Scene> scenes = new ArrayList<>(List.of(new Scene("Scene 1")));
    private int sceneIndex;
    private List<Scene> exportScenes;
    private int exportIndex;

    public SimulatedReplayEnvironment(Path dataDir, String replayUuid) {
        this.dataDir = Objects.requireNonNull(dataDir, "dataDir");
        this.replayUuid = replayUuid;
    }

    @Override
    public Path dataDirectory() {
        return dataDir;
    }

    @Override
    public String activeReplayUuid() {
        return replayUuid;
    }

    @Override
    public boolean exporting() {
        return exportScenes != null;
    }

    @Override
    public double currentTick() {
        return replayUuid == null ? Double.NaN : tick;
    }

    @Override
    public SceneSnapshot sceneSnapshot() {
        List<Scene> list = exportScenes != null ? exportScenes : scenes;
        List<SceneEntry> entries = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            entries.add(new SceneEntry(i, list.get(i).name, list.get(i)));
        }
        return new SceneSnapshot(exportScenes != null ? exportIndex : sceneIndex, entries, exportScenes != null);
    }

    // ------------------------------------------------------------------ Flashback "##SceneSwitcher" operations

    /** "New Scene": appends and selects it (TimelineWindow @2416-2446). */
    public Scene createScene(String name) {
        Scene s = new Scene(name);
        scenes.add(s);
        sceneIndex = scenes.size() - 1;
        return s;
    }

    /** Selecting a scene in the combo. */
    public void switchTo(int index) {
        if (index < 0 || index >= scenes.size()) {
            throw new IndexOutOfBoundsException(index);
        }
        sceneIndex = index;
    }

    /** "Rename": renames the CURRENT scene (PUTFIELD EditorScene.name). */
    public void renameCurrent(String name) {
        scenes.get(sceneIndex).name = name;
    }

    /** "Delete forever": removes the CURRENT scene, later scenes shift down, index clamped. */
    public void deleteCurrent() {
        if (scenes.size() <= 1) {
            throw new IllegalStateException("Flashback keeps at least one scene");
        }
        scenes.remove(sceneIndex);
        if (sceneIndex >= scenes.size()) {
            sceneIndex = scenes.size() - 1;
        }
    }

    public int sceneIndex() {
        return sceneIndex;
    }

    public List<Scene> scenes() {
        return List.copyOf(scenes);
    }

    // ------------------------------------------------------------------ export

    /**
     * Starts rendering a queued export job made while scene {@code index} was selected: the job holds a
     * deep copy of the editor state (fresh scene objects with the same names).
     */
    public void startExport(int index) {
        List<Scene> copy = new ArrayList<>();
        for (Scene s : scenes) {
            copy.add(new Scene(s.name));
        }
        exportScenes = copy;
        exportIndex = Math.max(0, Math.min(copy.size() - 1, index));
    }

    public void endExport() {
        exportScenes = null;
    }
}
