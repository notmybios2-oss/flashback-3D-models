package com.flashbackgltf.core.integration;

import static com.flashbackgltf.core.integration.IntegrationSupport.snapshot;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfLoader;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.ResolvedProp;
import com.flashbackgltf.core.persistence.SceneGltfState;
import com.flashbackgltf.core.persistence.SceneMerger;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.PlayMode;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Sidecar JSON (replay + linked scene) -> SidecarStore save/reload -> SceneMerger -> loader -> pose
 * evaluator. The reloaded definitions must produce bit-identical poses to the in-memory originals.
 */
class PersistenceToRuntimeIT {

    private static final String UUID = "123e4567-e89b-12d3-a456-426614174000";
    private static final String SCENE = "studio_set";

    @TempDir
    Path tmp;

    @Test
    void reloadedDefinitionsPoseBitIdentically() throws Exception {
        Path model = tmp.resolve("models").resolve("synthetic rig.glb");
        Files.createDirectories(model.getParent());
        Files.write(model, SyntheticRig.buildGlb());

        // Replay-scoped prop: everything at once, with awkward doubles/floats.
        PropDefinition replayProp = SyntheticGlbDeterminismIT.kitchenSinkProp();
        replayProp.id = "replay-prop";
        replayProp.name = "Kitchen sink";
        replayProp.assetPath = model.toAbsolutePath().toString();
        replayProp.position = new Vector3d(1234.567890123456789, -63.1, 0.1 + 0.2);
        replayProp.clipStartTick = 7.000000000000001;
        replayProp.transformKeyframes.add(new TransformKeyframe(77.3, new Vector3d(Math.PI, 1e-9, -1e7 / 3),
                new Quaternionf().rotationXYZ(0.1f, 0.2f, 0.3f), new Vector3f(0.1f, 0.7f, 1f / 3f),
                InterpolationMode.LINEAR));

        // Scene-scoped (shared) prop: reverse HOLD_LAST, STEP node track, visibility window.
        PropDefinition sceneProp = new PropDefinition();
        sceneProp.id = "scene-prop";
        sceneProp.assetPath = model.toAbsolutePath().toString();
        sceneProp.clipName = SyntheticRig.CLIP;
        sceneProp.playMode = PlayMode.HOLD_LAST;
        sceneProp.clipStartTick = 21.5;
        sceneProp.clipSpeed = -1.0;
        sceneProp.position = new Vector3d(-10.25, 70, 33.3333333333);
        sceneProp.rotation = new Quaternionf().rotationY(1.234f);
        sceneProp.scale = new Vector3f(0.3f, 0.3f, 0.3f);
        sceneProp.visibleStartTick = 10.0;
        sceneProp.nodeRotationTracks.put("Bone1", new KeyframeTrack<>(List.of(
                new Keyframe<>(0.0, new Vector3f(0, 0, 12.5f), InterpolationMode.STEP),
                new Keyframe<>(30.0, new Vector3f(0.1f, 0, -33.3f), InterpolationMode.SMOOTH),
                new Keyframe<>(45.5, new Vector3f(5, 6, 7), InterpolationMode.LINEAR))));

        ReplayGltfState replay = new ReplayGltfState(UUID);
        replay.linkedScenes.add(SCENE);
        replay.props.add(replayProp);
        SceneGltfState scene = new SceneGltfState(SCENE);
        scene.props.add(sceneProp);

        Path dataDir = tmp.resolve("flashback");
        SidecarStore store = new SidecarStore(dataDir);
        store.saveScene(scene);
        store.saveReplay(replay);
        assertTrue(Files.isRegularFile(store.replayPath(UUID)));
        assertTrue(Files.isRegularFile(store.scenePath(SCENE)));

        // Reload through a brand-new store and resolve.
        SidecarStore reopened = new SidecarStore(dataDir);
        ReplayGltfState loaded = reopened.loadReplay(UUID);
        List<String> warnings = new ArrayList<>();
        List<ResolvedProp> resolved = SceneMerger.resolve(loaded, SceneMerger.loaderFor(reopened), warnings);
        assertTrue(warnings.isEmpty(), "warnings: " + warnings);
        assertEquals(2, resolved.size());

        Map<String, PropDefinition> originals = new HashMap<>();
        originals.put(replayProp.id, replayProp);
        originals.put(sceneProp.id, sceneProp);

        // Reference poses from the in-memory originals, on an independently loaded asset.
        GltfAsset refAsset = GltfLoader.loadGlb(SyntheticRig.buildGlb(), "in-memory.glb", null);
        PoseEvaluator refEval = new PoseEvaluator(refAsset);

        double[] ticks = {-3, 0, 0.001, 5.5, 9.999, 10, 14.625, 21.5, 30, 39.999, 45.5, 61.25, 77.3, 120, 400};
        for (ResolvedProp rp : resolved) {
            PropDefinition reloaded = rp.prop();
            PropDefinition original = originals.get(reloaded.id);
            assertNotNull(original, "unexpected prop " + reloaded.id);
            assertNotSame(original, reloaded);
            assertEquals(original.id.equals("scene-prop") ? com.flashbackgltf.core.persistence.PropScope.WORLD_PRESET : com.flashbackgltf.core.persistence.PropScope.THIS_SCENE,
                    rp.scope());

            GltfAsset diskAsset = GltfLoader.load(Path.of(reloaded.assetPath));
            PoseEvaluator diskEval = new PoseEvaluator(diskAsset);
            PosedInstance a = refEval.newInstance();
            PosedInstance b = diskEval.newInstance();
            for (double t : ticks) {
                refEval.evaluate(original, t, a);
                diskEval.evaluate(reloaded, t, b);
                assertArrayEquals(snapshot(a), snapshot(b), reloaded.id + " tick " + t);
            }
        }
    }
}
