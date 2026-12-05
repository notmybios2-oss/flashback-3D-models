package com.flashbackgltf.core.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M6: Flashback-native interpolation names, per-replay UI state and Windows-safe atomic saves. */
class SidecarCompatAndRetryTest {

    static final String UUID = "0f8e2c1a-1111-4b6e-9d7a-00000000000a";

    @TempDir
    Path dir;

    // ------------------------------------------------------------------ interpolation compat

    @Test
    void holdAndEaseModesRoundTripWhileStepStaysBackwardCompatible() {
        String legacy = """
                {"schemaVersion":1,"replayUuid":"%s","props":[{"id":"p",
                 "transformKeyframes":[
                   {"tick":0,"interpolation":"STEP"},
                   {"tick":5,"interpolation":"HOLD"},
                   {"tick":10,"interpolation":"ease_in"},
                   {"tick":15,"interpolation":"EASE_OUT"},
                   {"tick":20,"interpolation":"EASE_IN_OUT"},
                   {"tick":25,"interpolation":"HERMITE"}],
                 "nodeRotationTracks":{"b":{"keyframes":[{"tick":1,"value":[0,0,0],"interpolation":"Hold"}]}}}]}
                """.formatted(UUID);
        ReplayGltfState s = GltfJson.readReplay(legacy);
        List<InterpolationMode> modes = s.props.get(0).transformKeyframes.stream()
                .map(TransformKeyframe::interpolation).toList();
        assertEquals(List.of(InterpolationMode.STEP, InterpolationMode.STEP, InterpolationMode.EASE_IN,
                InterpolationMode.EASE_OUT, InterpolationMode.EASE_IN_OUT, InterpolationMode.LINEAR), modes,
                "HOLD = STEP, unknown (HERMITE) -> LINEAR");
        assertEquals(InterpolationMode.STEP,
                s.props.get(0).nodeRotationTracks.get("b").keyframes().get(0).interpolation());

        String json = GltfJson.toJson(s);
        assertTrue(json.contains("\"STEP\""), "STEP keeps its legacy name (older builds can read it)");
        assertFalse(json.contains("\"HOLD\""));
        ReplayGltfState back = GltfJson.readReplay(json);
        assertEquals(modes, back.props.get(0).transformKeyframes.stream().map(TransformKeyframe::interpolation).toList());
    }

    // ------------------------------------------------------------------ per-replay UI state

    @Test
    void uiStateIsPerReplayOptionalAndCollapsedIsNeverWritten() {
        ReplayGltfState legacy = GltfJson.readReplay("""
                {"replayUuid":"%s","props":[{"id":"a","collapsed":false,"trackColour":255}]}
                """.formatted(UUID));
        assertTrue(legacy.legacyUiState, "file without expandedPropIds is flagged for migration");
        assertTrue(legacy.expandedPropIds.isEmpty());
        assertTrue(legacy.trackColourOverrides.isEmpty());
        assertFalse(legacy.props.get(0).collapsed, "legacy flag still readable for the migration");

        legacy.expandedPropIds.add("a");
        legacy.trackColourOverrides.put("shared-1", 0x7F123456);
        String json = GltfJson.toJson(legacy);
        assertFalse(json.contains("\"collapsed\""), json);
        assertFalse(json.contains("legacyUiState"), "transient marker never serialized");
        ReplayGltfState back = GltfJson.readReplay(json);
        assertFalse(back.legacyUiState);
        assertEquals(List.of("a"), new ArrayList<>(back.expandedPropIds));
        assertEquals(0x123456, back.trackColourOverrides.get("shared-1"), "masked to 0xRRGGBB");

        SceneGltfState scene = new SceneGltfState("street");
        PropDefinition p = new PropDefinition();
        p.id = "s";
        p.collapsed = false;
        scene.props.add(p);
        assertFalse(GltfJson.toJson(scene).contains("collapsed"), "scene files never carry row UI state");
        assertTrue(GltfJson.copyProp(p).collapsed, "copies start collapsed; the controller re-syncs them");
    }

    // ------------------------------------------------------------------ atomic move retries (B10)

    private static final class FlakyMover implements SidecarStore.Mover {
        final List<String> calls = new ArrayList<>();
        int accessDenied;
        boolean noAtomic;

        @Override
        public void move(Path source, Path target, CopyOption... options) throws java.io.IOException {
            boolean atomic = List.of(options).contains(StandardCopyOption.ATOMIC_MOVE);
            calls.add(atomic ? "atomic" : "plain");
            if (atomic && noAtomic) {
                throw new AtomicMoveNotSupportedException(source.toString(), target.toString(), "no atomic");
            }
            if (accessDenied > 0) {
                accessDenied--;
                throw new AccessDeniedException(target.toString());
            }
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static ReplayGltfState state() {
        ReplayGltfState s = new ReplayGltfState(UUID);
        PropDefinition p = new PropDefinition();
        p.id = "p";
        p.transformKeyframes.add(new TransformKeyframe(0, new Vector3d(1, 2, 3), new Quaternionf(), new Vector3f(1),
                InterpolationMode.EASE_IN));
        p.nodeRotationTracks.put("b", new KeyframeTrack<>(List.of(new Keyframe<>(0.0, new Vector3f(), InterpolationMode.SMOOTH))));
        s.props.add(p);
        return s;
    }

    @Test
    void transientAccessDeniedIsRetriedWithBackoff() throws Exception {
        FlakyMover mover = new FlakyMover();
        mover.accessDenied = 2;
        List<Long> sleeps = new ArrayList<>();
        SidecarStore store = new SidecarStore(dir, mover, sleeps::add);
        store.saveReplay(state());
        assertEquals(List.of("atomic", "atomic", "atomic"), mover.calls);
        assertEquals(List.of(15L, 50L), sleeps);
        assertEquals(1, store.loadReplay(UUID).props.size());
        try (var s = Files.list(store.statesDir())) {
            assertEquals(1, s.count(), "no stray temp file");
        }
    }

    @Test
    void persistentAccessDeniedFailsAfterThreeRetriesAndCleansTheTempFile() throws Exception {
        FlakyMover mover = new FlakyMover();
        mover.accessDenied = 100;
        List<Long> sleeps = new ArrayList<>();
        SidecarStore store = new SidecarStore(dir, mover, sleeps::add);
        assertThrows(AccessDeniedException.class, () -> store.saveReplay(state()));
        assertEquals(4, mover.calls.size(), "1 attempt + 3 retries");
        assertEquals(List.of(15L, 50L, 120L), sleeps);
        try (var s = Files.list(store.statesDir())) {
            assertEquals(0, s.count(), "temp file removed after the failure");
        }
        assertFalse(Files.exists(store.replayPath(UUID)));
    }

    @Test
    void atomicMoveNotSupportedFallsBackToPlainReplace() throws Exception {
        FlakyMover mover = new FlakyMover();
        mover.noAtomic = true;
        mover.accessDenied = 1;
        List<Long> sleeps = new ArrayList<>();
        SidecarStore store = new SidecarStore(dir, mover, sleeps::add);
        store.saveReplay(state());
        assertEquals(List.of("atomic", "plain", "plain"), mover.calls);
        assertEquals(List.of(15L), sleeps);
        assertEquals(InterpolationMode.EASE_IN, store.loadReplay(UUID).props.get(0).transformKeyframes.get(0).interpolation());
    }

    @Test
    void genericFileSystemExceptionIsRetriedToo() throws Exception {
        SidecarStore.Mover sharingViolation = new SidecarStore.Mover() {
            int n;

            @Override
            public void move(Path s, Path t, CopyOption... o) throws java.io.IOException {
                if (n++ == 0) {
                    throw new FileSystemException(t.toString(), null, "The process cannot access the file");
                }
                Files.move(s, t, StandardCopyOption.REPLACE_EXISTING);
            }
        };
        List<Long> sleeps = new ArrayList<>();
        new SidecarStore(dir, sharingViolation, sleeps::add).saveReplay(state());
        assertEquals(List.of(15L), sleeps);
    }
}
