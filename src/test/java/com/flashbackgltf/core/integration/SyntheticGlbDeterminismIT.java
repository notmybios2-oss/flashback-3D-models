package com.flashbackgltf.core.integration;

import static com.flashbackgltf.core.integration.IntegrationSupport.assertFiniteUnitNormals;
import static com.flashbackgltf.core.integration.IntegrationSupport.snapshot;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.GltfAnimation;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfLoader;
import com.flashbackgltf.core.asset.GltfPrimitive;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.AnimationSampler;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.PlayMode;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.joml.Matrix4d;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Loader -> runtime end to end on an in-memory GLB ({@link SyntheticRig}): sampler semantics,
 * analytic skinning, bit-exact f(replayTick) determinism, play modes and SMOOTH prop tracks.
 */
class SyntheticGlbDeterminismIT {

    private static GltfAsset asset;
    private static PoseEvaluator evaluator;

    @BeforeAll
    static void load() throws Exception {
        asset = GltfLoader.loadGlb(SyntheticRig.buildGlb(), "synthetic.glb", null);
        evaluator = new PoseEvaluator(asset);
    }

    private static GltfAnimation.Sampler sampler(GltfAnimation.Path path) {
        for (GltfAnimation.Channel ch : asset.findAnimation(SyntheticRig.CLIP).channels()) {
            if (ch.path() == path) return ch.sampler();
        }
        throw new AssertionError(path.toString());
    }

    private static PropDefinition clipProp(PlayMode mode, double start, double speed) {
        PropDefinition d = new PropDefinition();
        d.clipName = SyntheticRig.CLIP;
        d.playMode = mode;
        d.clipStartTick = start;
        d.clipSpeed = speed;
        return d;
    }

    private static long[] snap(PropDefinition d, double tick) {
        PosedInstance p = evaluator.newInstance();
        evaluator.evaluate(d, tick, p);
        return snapshot(p);
    }

    // ------------------------------------------------------------------ loader -> samplers

    @Test
    void loaderProducesExpectedStructure() {
        assertEquals(6, asset.nodes().size());
        assertEquals(1, asset.skins().size());
        assertEquals(1, asset.animations().size());
        GltfAnimation clip = asset.findAnimation(SyntheticRig.CLIP);
        assertEquals(2.0f, clip.durationSeconds());
        assertEquals(3, clip.channels().size());

        GltfAnimation.Sampler step = sampler(GltfAnimation.Path.TRANSLATION);
        GltfAnimation.Sampler lin = sampler(GltfAnimation.Path.ROTATION);
        GltfAnimation.Sampler cub = sampler(GltfAnimation.Path.SCALE);
        assertEquals(GltfAnimation.Interpolation.STEP, step.interpolation());
        assertEquals(GltfAnimation.Interpolation.LINEAR, lin.interpolation());
        assertEquals(GltfAnimation.Interpolation.CUBICSPLINE, cub.interpolation());
        assertEquals(4, AnimationSampler.keyCount(step));
        assertEquals(3, AnimationSampler.keyCount(lin));
        assertEquals(3, AnimationSampler.keyCount(cub));
        assertEquals(27, cub.output().length, "CUBICSPLINE stores in/value/out per key");
        assertArrayEquals(SyntheticRig.STEP_OUT, step.output());
        assertArrayEquals(SyntheticRig.LIN_OUT, lin.output());
        assertArrayEquals(SyntheticRig.CUBIC_OUT, cub.output());

        // Normalized UNSIGNED_BYTE weights decode to k/255 (renormalized to sum 1).
        PosedInstance p = evaluator.newInstance();
        evaluator.evaluate(new PropDefinition(), 0, p);
        GltfPrimitive ub = p.posedPrimitives()[1].source();
        assertEquals(SyntheticRig.SKINNED_UBYTE, p.posedPrimitives()[1].nodeIndex());
        assertEquals(128.0 / 255.0, ub.weights0()[8], 1e-6);
        assertEquals(127.0 / 255.0, ub.weights0()[9], 1e-6);
        assertEquals(1.0, ub.weights0()[8] + ub.weights0()[9], 1e-6);
    }

    @Test
    void samplerValuesMatchAuthoredAndAnalytic() {
        GltfAnimation.Sampler step = sampler(GltfAnimation.Path.TRANSLATION);
        GltfAnimation.Sampler lin = sampler(GltfAnimation.Path.ROTATION);
        GltfAnimation.Sampler cub = sampler(GltfAnimation.Path.SCALE);
        Vector3f v = new Vector3f();
        Quaternionf q = new Quaternionf();

        // STEP: exact key values, held until the next key.
        for (int k = 0; k < 4; k++) {
            AnimationSampler.sampleVec3(step, SyntheticRig.STEP_IN[k], v);
            assertVec(SyntheticRig.STEP_OUT, k * 3, v, 0.0, "STEP key " + k);
            if (k < 3) {
                double justBefore = Math.nextDown((double) SyntheticRig.STEP_IN[k + 1]);
                AnimationSampler.sampleVec3(step, justBefore, v);
                assertVec(SyntheticRig.STEP_OUT, k * 3, v, 0.0, "STEP hold before key " + (k + 1));
                AnimationSampler.sampleVec3(step, (SyntheticRig.STEP_IN[k] + SyntheticRig.STEP_IN[k + 1]) / 2.0, v);
                assertVec(SyntheticRig.STEP_OUT, k * 3, v, 0.0, "STEP hold mid " + k);
            }
        }
        AnimationSampler.sampleVec3(step, 99.0, v);
        assertVec(SyntheticRig.STEP_OUT, 9, v, 0.0, "STEP after end");

        // LINEAR rotation: keys exact, midpoints = analytic slerp (angle lerp about Z).
        for (int k = 0; k < 3; k++) {
            AnimationSampler.sampleRotation(lin, SyntheticRig.LIN_IN[k], q);
            assertQuat(SyntheticRig.LIN_OUT, k * 4, q, 1e-7, "LINEAR key " + k);
        }
        double[][] linMid = {{0.5, 45.0}, {0.25, 22.5}, {1.5, 60.0}, {1.75, 45.0}};
        for (double[] tm : linMid) {
            AnimationSampler.sampleRotation(lin, tm[0], q);
            Quaternionf e = new Quaternionf().rotationZ((float) Math.toRadians(tm[1]));
            assertTrue(Math.abs(q.dot(e)) > 1 - 1e-7, "LINEAR slerp at " + tm[0] + ": " + q + " vs " + e);
        }

        // CUBICSPLINE: keys exact, interior = analytic Hermite with tangents scaled by key delta.
        for (int k = 0; k < 3; k++) {
            AnimationSampler.sampleVec3(cub, SyntheticRig.CUBIC_IN[k], v);
            assertVec(SyntheticRig.CUBIC_OUT, k * 9 + 3, v, 0.0, "CUBIC key " + k);
        }
        for (double t : new double[] {0.375, 1.375, 0.1, 1.9}) {
            AnimationSampler.sampleVec3(cub, t, v);
            for (int c = 0; c < 3; c++) {
                assertEquals(SyntheticRig.cubicScale(t, c), v.get(c), 1e-6, "CUBIC at " + t + " comp " + c);
            }
        }
        // Midpoint of segment 0 explicitly: 0.5 v0 + 0.125 h out0 + 0.5 v1 - 0.125 h in1 (h = 0.75).
        AnimationSampler.sampleVec3(cub, 0.375, v);
        assertEquals(0.5 * 1 + 0.125 * 0.75 * 2 + 0.5 * 2 - 0.125 * 0.75 * -1, v.x, 1e-6);
        assertEquals(0.5 * 1 + 0.125 * 0.75 * -1 + 0.5 * 0.5 - 0.125 * 0.75 * 0.5, v.y, 1e-6);
        assertEquals(0.5 * 1 + 0.125 * 0.75 * 0.5 + 0.5 * 1.5 - 0.125 * 0.75 * 3, v.z, 1e-6);
    }

    // ------------------------------------------------------------------ pose-level analytic check

    @Test
    void posedSkinMatchesAnalyticAtClipTimes() {
        PropDefinition d = clipProp(PlayMode.HOLD_LAST, 0, 1);
        PosedInstance p = evaluator.newInstance();
        double[] times = {0, 0.25, 0.375, 0.5, 0.75, 1.0, 1.25, 1.375, 1.5, 2.0};
        for (double t : times) {
            evaluator.evaluate(d, t * 20.0, p);
            assertEquals(t, p.clipSeconds(), 1e-12);
            assertFiniteUnitNormals(p, 1e-5, "t=" + t);

            int sk = t < 0.5 ? 0 : t < 1.25 ? 1 : t < 2.0 ? 2 : 3;
            Vector3d b0 = new Vector3d(SyntheticRig.STEP_OUT[sk * 3], SyntheticRig.STEP_OUT[sk * 3 + 1],
                    SyntheticRig.STEP_OUT[sk * 3 + 2]);
            double deg = t <= 1 ? 90.0 * t : 90.0 + (30.0 - 90.0) * (t - 1.0);
            double th = Math.toRadians(deg);

            // Node globals: Bone0 translation (STEP), Spinner scale (CUBIC).
            Vector3f g0 = p.nodeGlobalMatrices()[SyntheticRig.BONE0].getTranslation(new Vector3f());
            assertEquals(b0.x, g0.x, 0.0);
            assertEquals(b0.y, g0.y, 0.0);
            assertEquals(b0.z, g0.z, 0.0);
            Vector3f s = p.nodeGlobalMatrices()[SyntheticRig.SPINNER].getScale(new Vector3f());
            for (int c = 0; c < 3; c++) assertEquals(Math.abs(SyntheticRig.cubicScale(t, c)), s.get(c), 1e-5);

            for (int prim = 0; prim < 2; prim++) {
                PosedPrimitive pp = p.posedPrimitives()[prim];
                assertTrue(pp.skinned());
                GltfPrimitive src = pp.source();
                for (int v = 0; v < 6; v++) {
                    double w0 = 0, w1 = 0;
                    for (int k = 0; k < 4; k++) {
                        if (src.joints0()[v * 4 + k] == 0) w0 += src.weights0()[v * 4 + k];
                        else w1 += src.weights0()[v * 4 + k];
                    }
                    double px = SyntheticRig.SKIN_POS[v * 3], py = SyntheticRig.SKIN_POS[v * 3 + 1];
                    // bone0: p + b0; bone1: b0 + (0,1,0) + Rz(th) (p - (0,1,0))
                    double ry = py - 1;
                    double bx = b0.x + Math.cos(th) * px - Math.sin(th) * ry;
                    double by = b0.y + 1 + Math.sin(th) * px + Math.cos(th) * ry;
                    double ex = w0 * (px + b0.x) + w1 * bx;
                    double ey = w0 * (py + b0.y) + w1 * by;
                    double ez = b0.z;
                    float[] out = pp.posedPositions();
                    assertEquals(ex, out[v * 3], 1e-5, "prim " + prim + " v" + v + " x at t=" + t);
                    assertEquals(ey, out[v * 3 + 1], 1e-5, "prim " + prim + " v" + v + " y at t=" + t);
                    assertEquals(ez, out[v * 3 + 2], 1e-5, "prim " + prim + " v" + v + " z at t=" + t);
                }
            }
            // Pure-Bone1 vertex normals of the +X mesh rotate with Rz(th).
            float[] n = p.posedPrimitives()[1].posedNormals();
            assertEquals(Math.cos(th), n[4 * 3], 1e-5);
            assertEquals(Math.sin(th), n[4 * 3 + 1], 1e-5);
        }
    }

    // ------------------------------------------------------------------ determinism

    /** Exercises every evaluator path at once: LOOP clip at 1.5x, SMOOTH transform + node track, visibility window. */
    static PropDefinition kitchenSinkProp() {
        PropDefinition d = clipProp(PlayMode.LOOP, 7.0, 1.5);
        d.transformKeyframes = smoothTransformKeys();
        d.nodeRotationTracks.put("Bone0", smoothBoneTrack());
        d.nodeRotationTracks.put("Spinner", new KeyframeTrack<>(List.of(
                new Keyframe<>(0.0, new Vector3f(0, 0, 0), InterpolationMode.STEP),
                new Keyframe<>(100.0, new Vector3f(0, 90, 0), InterpolationMode.LINEAR),
                new Keyframe<>(300.0, new Vector3f(45, 0, 10), InterpolationMode.LINEAR))));
        d.visibleStartTick = 3.0;
        d.visibleEndTick = 390.0;
        return d;
    }

    static List<TransformKeyframe> smoothTransformKeys() {
        InterpolationMode s = InterpolationMode.SMOOTH;
        List<TransformKeyframe> keys = new ArrayList<>();
        keys.add(new TransformKeyframe(0.0, new Vector3d(0, 64, 0), new Quaternionf(), new Vector3f(1, 1, 1), s));
        keys.add(new TransformKeyframe(7.0, new Vector3d(3.5, 65, -2),
                new Quaternionf().rotationY((float) Math.toRadians(40)), new Vector3f(1.5f, 1.5f, 1.5f), s));
        keys.add(new TransformKeyframe(19.5, new Vector3d(10, 70.25, 4),
                new Quaternionf().rotationXYZ(0.17f, 1.4f, -0.09f), new Vector3f(0.5f, 2f, 1f), s));
        keys.add(new TransformKeyframe(50.0, new Vector3d(-6, 64, 12.5),
                new Quaternionf().rotationY((float) Math.toRadians(170)), new Vector3f(1, 1, 1), s));
        keys.add(new TransformKeyframe(53.0, new Vector3d(-6.5, 63, 13),
                new Quaternionf().rotationY((float) Math.toRadians(-170)), new Vector3f(1.25f, 1.25f, 1.25f), s));
        return keys;
    }

    static KeyframeTrack<Vector3f> smoothBoneTrack() {
        InterpolationMode s = InterpolationMode.SMOOTH;
        return new KeyframeTrack<>(List.of(
                new Keyframe<>(0.0, new Vector3f(0, 0, 0), s),
                new Keyframe<>(4.0, new Vector3f(0, 0, 30), s),
                new Keyframe<>(15.0, new Vector3f(10, 0, 75), s),
                new Keyframe<>(16.0, new Vector3f(0, 0, -20), s),
                new Keyframe<>(40.0, new Vector3f(0, 0, 0), s)));
    }

    @Test
    void poseIsAPureFunctionOfReplayTick() {
        PropDefinition d = kitchenSinkProp();
        List<Double> ticks = new ArrayList<>();
        for (int i = 0; i <= 3200; i++) ticks.add(i * 0.125);
        ticks.add(14.625 + 0.0); // already on the grid; kept explicitly
        ticks.add(0.001);
        ticks.add(39.999);
        Collections.sort(ticks);
        int n = ticks.size();

        PosedInstance a = evaluator.newInstance();
        long[][] asc = new long[n][];
        for (int i = 0; i < n; i++) {
            evaluator.evaluate(d, ticks.get(i), a);
            asc[i] = snapshot(a);
        }
        assertFiniteUnitNormals(a, 1e-5, "last ascending");

        // Shuffled (fixed seed) on the SAME reused instance.
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) order.add(i);
        Collections.shuffle(order, new Random(0x5EEDL));
        for (int i : order) {
            evaluator.evaluate(d, ticks.get(i), a);
            assertArrayEquals(asc[i], snapshot(a), "shuffled tick " + ticks.get(i));
        }

        // Descending on a fresh instance.
        PosedInstance b = evaluator.newInstance();
        for (int i = n - 1; i >= 0; i--) {
            evaluator.evaluate(d, ticks.get(i), b);
            assertArrayEquals(asc[i], snapshot(b), "descending tick " + ticks.get(i));
        }

        // Fresh evaluator over a freshly loaded asset gives the same bits (no hidden static state).
        GltfAsset again = loadAgain();
        PoseEvaluator ev2 = new PoseEvaluator(again);
        PosedInstance c = ev2.newInstance();
        for (int i : new int[] {0, 1, n / 3, n / 2, n - 1}) {
            ev2.evaluate(d, ticks.get(i), c);
            assertArrayEquals(asc[i], snapshot(c), "second load tick " + ticks.get(i));
        }

        // Sanity: the sequence is not trivially constant.
        assertFalse(Arrays.equals(asc[0], asc[n / 2]));
        assertFalse(Arrays.equals(asc[100], asc[101]), "neighbouring sub-ticks differ");
    }

    private static GltfAsset loadAgain() {
        try {
            return GltfLoader.loadGlb(SyntheticRig.buildGlb(), "synthetic-again.glb", null);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    // ------------------------------------------------------------------ play modes

    @Test
    void loopRepeatsEveryPeriod() {
        double[] speeds = {1.0, -1.0, 2.0, 1.5};
        for (double speed : speeds) {
            PropDefinition d = clipProp(PlayMode.LOOP, 13.0, speed);
            double period = SyntheticRig.DURATION * 20.0 / Math.abs(speed);
            for (double t = -30; t <= 90; t += 0.875) {
                PosedInstance p1 = evaluator.newInstance();
                PosedInstance p2 = evaluator.newInstance();
                evaluator.evaluate(d, t, p1);
                evaluator.evaluate(d, t + period, p2);
                assertTrue(p1.activeClipIndex() == 0 && p2.activeClipIndex() == 0);
                if (p1.clipSeconds() == p2.clipSeconds()) {
                    assertArrayEquals(snapshot(p1), snapshot(p2), "LOOP speed " + speed + " tick " + t);
                } else {
                    // Periods such as 80/3 ticks are not representable: clip seconds may differ by ulps,
                    // so compare the pose numerically.
                    double dt = Math.abs(p1.clipSeconds() - p2.clipSeconds());
                    assertTrue(dt < 1e-9, "LOOP clip seconds " + p1.clipSeconds() + " vs " + p2.clipSeconds());
                    assertPoseNear(p1, p2, 1e-4, "LOOP speed " + speed + " tick " + t);
                }
            }
        }
        // Speeds with exactly representable periods: the clip time is recomputed as
        // ((t + period - start) / 20) - duration, which can differ from (t - start) / 20 by a few ulps
        // (ClipTime wraps in seconds, not ticks). The pose itself must still be bit-identical.
        int ulpDiffs = 0;
        for (double speed : new double[] {1.0, -1.0, 2.0}) {
            PropDefinition d = clipProp(PlayMode.LOOP, 13.0, speed);
            double period = SyntheticRig.DURATION * 20.0 / Math.abs(speed);
            for (double t = 13; t <= 13 + period; t += 0.125) {
                long[] a = snap(d, t);
                long[] b = snap(d, t + period);
                if (a[2] != b[2]) {
                    ulpDiffs++;
                    assertEquals(Double.longBitsToDouble(a[2]), Double.longBitsToDouble(b[2]), 1e-14);
                }
                a[2] = 0;
                b[2] = 0;
                assertArrayEquals(a, b, "LOOP speed " + speed + " pose bit-exact at tick " + t);
            }
        }
        System.out.println("[LOOP] ticks whose clipSeconds differ by ulps across one period: " + ulpDiffs);
    }

    @Test
    void onceShowsRestOutsideTheClip() {
        long[] rest = snap(new PropDefinition(), 0);
        long[] restAt = snap(new PropDefinition(), 0);
        assertArrayEquals(rest, restAt);
        for (double speed : new double[] {1.5, -1.0}) {
            PropDefinition d = clipProp(PlayMode.ONCE, 13.0, speed);
            double end = 13.0 + SyntheticRig.DURATION * 20.0 / Math.abs(speed);
            for (double t : new double[] {-100, 0, 12.875, Math.nextDown(13.0)}) {
                assertArrayEquals(rest, snap(d, t), "ONCE speed " + speed + " before start " + t);
            }
            for (double t : new double[] {end + 0.125, end + 1, 1e6}) {
                assertArrayEquals(rest, snap(d, t), "ONCE speed " + speed + " after end " + t);
            }
            PosedInstance mid = evaluator.newInstance();
            evaluator.evaluate(d, 20.0, mid);
            assertEquals(0, mid.activeClipIndex());
            assertFalse(Arrays.equals(rest, snapshot(mid)), "ONCE speed " + speed + " active inside");
        }
        // Reverse ONCE starts at the last frame and ends on frame 0.
        PropDefinition rev = clipProp(PlayMode.ONCE, 13.0, -1.0);
        assertArrayEquals(frameAt(2.0), snap(rev, 13.0));
        assertArrayEquals(frameAt(0.0), snap(rev, 53.0));
    }

    /** Pose at an exact clip time, produced via ONCE speed 1 from tick 0. */
    private static long[] frameAt(double seconds) {
        PosedInstance p = evaluator.newInstance();
        evaluator.evaluate(clipProp(PlayMode.ONCE, 0.0, 1.0), seconds * 20.0, p);
        assertEquals(seconds, p.clipSeconds(), 0.0);
        return snapshot(p);
    }

    @Test
    void holdLastClampsToEndFrames() {
        long[] first = frameAt(0.0);
        long[] last = frameAt(2.0);
        assertFalse(Arrays.equals(first, last));
        assertFalse(Arrays.equals(first, snap(new PropDefinition(), 0)), "frame 0 differs from rest");

        PropDefinition fwd = clipProp(PlayMode.HOLD_LAST, 13.0, 1.5);
        for (double t : new double[] {-50, 0, 12.5, Math.nextDown(13.0)}) {
            assertArrayEquals(first, snap(fwd, t), "HOLD_LAST before start -> frame 0, tick " + t);
        }
        for (double t : new double[] {39.75, 40, 100, 1e7}) {
            assertArrayEquals(last, snap(fwd, t), "HOLD_LAST after end -> last frame, tick " + t);
        }
        // Reverse: playback starts at the clip end; before start holds the end, after finishing holds frame 0.
        PropDefinition rev = clipProp(PlayMode.HOLD_LAST, 13.0, -1.0);
        assertArrayEquals(last, snap(rev, 0));
        assertArrayEquals(last, snap(rev, 13.0));
        assertArrayEquals(first, snap(rev, 53.0));
        assertArrayEquals(first, snap(rev, 500.0));
        // Inside the clip, reverse at tick 13 + k == forward at clip time 2 - k/20.
        assertArrayEquals(frameAt(1.5), snap(rev, 23.0));
    }

    // ------------------------------------------------------------------ SMOOTH prop + node tracks

    @Test
    void smoothTransformKeysInterpolateThroughKeysContinuously() {
        PropDefinition d = new PropDefinition();
        d.transformKeyframes = smoothTransformKeys();
        PosedInstance p = evaluator.newInstance();
        for (TransformKeyframe k : d.transformKeyframes) {
            evaluator.evaluate(d, k.tick(), p);
            assertEquals(k.position().x, p.worldPosition().x, 0.0, "key " + k.tick());
            assertEquals(k.position().y, p.worldPosition().y, 0.0, "key " + k.tick());
            assertEquals(k.position().z, p.worldPosition().z, 0.0, "key " + k.tick());
            assertEquals(k.scale().x, p.worldScale().x, 0f);
            assertEquals(k.scale().y, p.worldScale().y, 0f);
            assertTrue(Math.abs(p.worldRotation().dot(k.rotation())) > 1 - 1e-6, "rotation key " + k.tick());
        }
        // C0 and C1 (position) continuity at interior keys.
        double eps = 1e-6, h = 1e-3;
        for (int i = 1; i < d.transformKeyframes.size() - 1; i++) {
            double tk = d.transformKeyframes.get(i).tick();
            Vector3d at = pos(d, tk), lo = pos(d, tk - eps), hi = pos(d, tk + eps);
            assertTrue(at.distance(lo) < 1e-4 && at.distance(hi) < 1e-4, "C0 at key " + tk);
            Vector3d left = new Vector3d(at).sub(pos(d, tk - h)).div(h);
            Vector3d right = pos(d, tk + h).sub(at).div(h);
            assertTrue(left.distance(right) < 1e-2 * (1 + left.length()),
                    "C1 at key " + tk + ": left " + left + " right " + right);
            Quaternionf qa = rot(d, tk), ql = rot(d, tk - eps), qh = rot(d, tk + eps);
            assertTrue(Math.abs(qa.dot(ql)) > 1 - 1e-6 && Math.abs(qa.dot(qh)) > 1 - 1e-6,
                    "rot C0 at " + tk + ": " + qa + " / " + ql + " / " + qh);
        }
        // Shuffled scrubbing of the world transform is bit-identical.
        List<Double> ticks = new ArrayList<>();
        for (double t = -5; t <= 60; t += 0.375) ticks.add(t);
        long[][] ref = new long[ticks.size()][];
        Matrix4d m = new Matrix4d();
        for (int i = 0; i < ticks.size(); i++) {
            evaluator.evaluate(d, ticks.get(i), p);
            ref[i] = worldBits(p, m);
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < ticks.size(); i++) order.add(i);
        Collections.shuffle(order, new Random(42));
        for (int i : order) {
            evaluator.evaluate(d, ticks.get(i), p);
            assertArrayEquals(ref[i], worldBits(p, m));
        }
    }

    private static long[] worldBits(PosedInstance p, Matrix4d m) {
        p.worldMatrix(m);
        double[] a = m.get(new double[16]);
        long[] r = new long[16];
        for (int i = 0; i < 16; i++) r[i] = Double.doubleToRawLongBits(a[i]);
        return r;
    }

    private static Vector3d pos(PropDefinition d, double tick) {
        PosedInstance p = evaluator.newInstance();
        evaluator.evaluate(d, tick, p);
        return new Vector3d(p.worldPosition());
    }

    private static Quaternionf rot(PropDefinition d, double tick) {
        PosedInstance p = evaluator.newInstance();
        evaluator.evaluate(d, tick, p);
        return new Quaternionf(p.worldRotation());
    }

    @Test
    void smoothNodeRotationTrack() {
        PropDefinition d = new PropDefinition();
        KeyframeTrack<Vector3f> track = smoothBoneTrack();
        d.nodeRotationTracks.put("Bone1", track);
        PosedInstance p = evaluator.newInstance();
        for (Keyframe<Vector3f> k : track.keyframes()) {
            evaluator.evaluate(d, k.tick(), p);
            Vector3f e = k.value();
            Quaternionf expected = new Quaternionf().rotationXYZ((float) Math.toRadians(e.x),
                    (float) Math.toRadians(e.y), (float) Math.toRadians(e.z));
            Quaternionf actual = p.nodeGlobalMatrices()[SyntheticRig.BONE1].getNormalizedRotation(new Quaternionf());
            assertTrue(Math.abs(actual.dot(expected)) > 1 - 1e-6, "Bone1 rotation at key " + k.tick());
            assertFiniteUnitNormals(p, 1e-5, "node track key " + k.tick());
        }
        // C0 of skinned output across every key.
        for (Keyframe<Vector3f> k : track.keyframes()) {
            float[] at = posedTip(d, k.tick());
            float[] lo = posedTip(d, k.tick() - 1e-6);
            float[] hi = posedTip(d, k.tick() + 1e-6);
            for (int c = 0; c < 3; c++) {
                assertEquals(at[c], lo[c], 1e-4, "C0 below key " + k.tick());
                assertEquals(at[c], hi[c], 1e-4, "C0 above key " + k.tick());
            }
        }
        // Between keys the value is a genuine blend (not a STEP).
        float[] mid = posedTip(d, 9.5);
        float[] k4 = posedTip(d, 4.0);
        float[] k15 = posedTip(d, 15.0);
        assertFalse(Arrays.equals(mid, k4) || Arrays.equals(mid, k15));
    }

    /** Posed position of the pure-Bone1 tip vertex (prim 0, vertex 5). */
    private static float[] posedTip(PropDefinition d, double tick) {
        PosedInstance p = evaluator.newInstance();
        evaluator.evaluate(d, tick, p);
        float[] pos = p.posedPrimitives()[0].posedPositions();
        return new float[] {pos[15], pos[16], pos[17]};
    }

    // ------------------------------------------------------------------ helpers

    private static void assertVec(float[] arr, int off, Vector3f v, double tol, String msg) {
        assertEquals(arr[off], v.x, tol, msg);
        assertEquals(arr[off + 1], v.y, tol, msg);
        assertEquals(arr[off + 2], v.z, tol, msg);
    }

    private static void assertQuat(float[] arr, int off, Quaternionf q, double tol, String msg) {
        assertEquals(arr[off], q.x, tol, msg);
        assertEquals(arr[off + 1], q.y, tol, msg);
        assertEquals(arr[off + 2], q.z, tol, msg);
        assertEquals(arr[off + 3], q.w, tol, msg);
    }

    private static void assertPoseNear(PosedInstance a, PosedInstance b, double tol, String msg) {
        for (int k = 0; k < a.posedPrimitives().length; k++) {
            float[] pa = a.posedPrimitives()[k].posedPositions();
            float[] pb = b.posedPrimitives()[k].posedPositions();
            for (int i = 0; i < pa.length; i++) assertEquals(pa[i], pb[i], tol, msg + " prim " + k + " idx " + i);
        }
    }
}
