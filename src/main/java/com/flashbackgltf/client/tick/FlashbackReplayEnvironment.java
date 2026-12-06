package com.flashbackgltf.client.tick;

import com.flashbackgltf.client.scene.ReplayEnvironment;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.mixin.EditorStateAccessor;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Live Flashback-backed {@link ReplayEnvironment}.
 *
 * <p>Scene snapshots are lock-free: {@code EditorState.getSceneIndex()} (plain field read) plus the
 * {@link EditorStateAccessor} view of {@code EditorState.scenes}. {@code acquireRead / acquireWrite /
 * getScenes(long) / getCurrentScene(long)} are never called: the {@code StampedLock} behind them is not
 * reentrant and {@code TimelineWindow} may hold its write stamp while our hooks run.
 */
public final class FlashbackReplayEnvironment implements ReplayEnvironment {

    public FlashbackReplayEnvironment() {
    }

    @Override
    public Path dataDirectory() {
        return Flashback.getDataDirectory();
    }

    @Override
    public String activeReplayUuid() {
        ReplayServer server = Flashback.getReplayServer();
        if (server == null) {
            return null;
        }
        FlashbackMeta meta = server.getMetadata();
        if (meta == null) {
            return null;
        }
        UUID id = meta.replayIdentifier;
        return id == null ? null : SidecarStore.canonicalReplayUuid(id.toString());
    }

    @Override
    public boolean exporting() {
        return Flashback.EXPORT_JOB != null && Flashback.isExporting();
    }

    @Override
    public double currentTick() {
        return FlashbackTickProvider.currentTick();
    }

    @Override
    public SceneSnapshot sceneSnapshot() {
        boolean exporting = exporting();
        try {
            // while exporting this is EXPORT_JOB.getSettings().editorState() (the job's deep copy)
            EditorState state = EditorStateManager.getCurrent();
            if (state == null && !exporting && Flashback.isInReplay()) {
                ReplayServer server = Flashback.getReplayServer();
                state = server == null ? null : server.getEditorState();
            }
            if (state == null) {
                return SceneSnapshot.single(exporting);
            }
            List<EditorScene> scenes = ((EditorStateAccessor) (Object) state).flashbackGltf$getScenes();
            if (scenes == null || scenes.isEmpty()) {
                return SceneSnapshot.single(exporting);
            }
            Object[] copy = scenes.toArray();
            List<SceneEntry> entries = new ArrayList<>(copy.length);
            for (int i = 0; i < copy.length; i++) {
                Object o = copy[i];
                if (!(o instanceof EditorScene scene)) {
                    return SceneSnapshot.single(exporting);
                }
                String name = scene.name;
                entries.add(new SceneEntry(i, name == null || name.isBlank() ? "Scene " + (i + 1) : name, scene));
            }
            return new SceneSnapshot(state.getSceneIndex(), entries, exporting);
        } catch (RuntimeException | LinkageError e) {
            return SceneSnapshot.single(exporting);
        }
    }
}
