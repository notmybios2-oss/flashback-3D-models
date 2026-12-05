package com.flashbackgltf.core.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.TrackEvaluator;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.util.ArrayList;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class VisibilityKeyframesAndCopyTest {

    @Test
    void stepBooleanTrackHoldsFirstKeyThenLastKeyAtOrBeforeTick() {
        List<Keyframe<Boolean>> keys = List.of(
                new Keyframe<>(10, false, InterpolationMode.STEP),
                new Keyframe<>(30, true, InterpolationMode.LINEAR));
        assertTrue(TrackEvaluator.evaluateStepBoolean(null, 0, true));
        assertFalse(TrackEvaluator.evaluateStepBoolean(List.of(), 0, false));
        assertFalse(TrackEvaluator.evaluateStepBoolean(keys, 0, true), "first key holds before it");
        assertFalse(TrackEvaluator.evaluateStepBoolean(keys, 29.999, true));
        assertTrue(TrackEvaluator.evaluateStepBoolean(keys, 30, false), "key at the tick decides");
        assertTrue(TrackEvaluator.evaluateStepBoolean(keys, 1e9, false));
    }

    @Test
    void visibilityKeysPersistSortedAndCopyIsDeep() {
        PropDefinition p = new PropDefinition();
        p.id = "a";
        p.position = new Vector3d(125_000.5, 64, -98_000.25);
        p.visibilityKeyframes = new ArrayList<>(List.of(
                new Keyframe<>(30, true, InterpolationMode.STEP),
                new Keyframe<>(10, false, InterpolationMode.STEP)));
        p.transformKeyframes.add(new TransformKeyframe(5, new Vector3d(1, 2, 3), new Quaternionf(), new Vector3f(1),
                InterpolationMode.SMOOTH));
        p.nodeRotationTracks.put("b_pitch", new KeyframeTrack<>(new ArrayList<>(List.of(
                new Keyframe<>(0, new Vector3f(-30, 0, 0), InterpolationMode.LINEAR)))));
        ReplayGltfState s = new ReplayGltfState("0f8e2c1a-1111-4b6e-9d7a-00000000000a");
        s.props.add(p);
        ReplayGltfState back = GltfJson.readReplay(GltfJson.toJson(s));
        List<Keyframe<Boolean>> vis = back.props.get(0).visibilityKeyframes;
        assertEquals(2, vis.size());
        assertEquals(10.0, vis.get(0).tick(), 0.0);
        assertEquals(Boolean.FALSE, vis.get(0).value());

        PropDefinition copy = GltfJson.copyProp(p);
        assertNotSame(p.position, copy.position);
        assertEquals(p.position, copy.position);
        assertEquals(125_000.5, copy.position.x, 0.0);
        assertNotSame(p.nodeRotationTracks.get("b_pitch").keyframes().get(0).value(),
                copy.nodeRotationTracks.get("b_pitch").keyframes().get(0).value());
        copy.position.x = 0;
        assertEquals(125_000.5, p.position.x, 0.0, "original untouched");
        assertEquals(10.0, copy.visibilityKeyframes.get(0).tick(), 0.0, "copy normalized (sorted)");

        p.position.x = Double.NaN;
        assertThrows(GltfJsonException.class, () -> GltfJson.copyProp(p));
    }
}
