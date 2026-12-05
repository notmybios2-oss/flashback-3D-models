package com.flashbackgltf.core.timeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class TrackEvaluatorTest {

    private static final double EPS = 1e-6;

    private static TransformKeyframe key(double tick, double x, float yawDeg, float s, InterpolationMode mode) {
        return new TransformKeyframe(tick, new Vector3d(x, 2 * x, -x),
                new Quaternionf().rotationY((float) Math.toRadians(yawDeg)), new Vector3f(s, s, s), mode);
    }

    private static final class Out {
        final Vector3d p = new Vector3d();
        final Quaternionf r = new Quaternionf();
        final Vector3f s = new Vector3f();

        Out eval(List<TransformKeyframe> keys, double tick) {
            assertTrue(TrackEvaluator.evaluateTransform(keys, tick, p, r, s));
            return this;
        }
    }

    @Test
    void emptyReturnsFalseAndLeavesDestination() {
        Vector3d p = new Vector3d(7, 8, 9);
        Quaternionf r = new Quaternionf(0, 1, 0, 0);
        Vector3f s = new Vector3f(3, 3, 3);
        assertFalse(TrackEvaluator.evaluateTransform(List.of(), 5, p, r, s));
        assertFalse(TrackEvaluator.evaluateTransform(null, 5, p, r, s));
        assertEquals(new Vector3d(7, 8, 9), p);
        assertEquals(new Vector3f(3, 3, 3), s);
        Vector3f e = new Vector3f(1, 2, 3);
        assertFalse(TrackEvaluator.evaluateEuler(new KeyframeTrack<>(List.of()), 1, e));
        assertEquals(new Vector3f(1, 2, 3), e);
    }

    @Test
    void stepHoldsLeftKey() {
        List<TransformKeyframe> keys = List.of(key(0, 0, 0, 1, InterpolationMode.STEP),
                key(10, 10, 90, 3, InterpolationMode.STEP));
        Out o = new Out();
        assertEquals(0, o.eval(keys, 9.999).p.x, 0);
        assertEquals(1f, o.s.x, 0f);
        assertEquals(10, o.eval(keys, 10).p.x, 0);
        assertEquals(3f, o.s.x, 0f);
        assertEquals(0, o.eval(keys, -5).p.x, 0);
        assertEquals(10, o.eval(keys, 500).p.x, 0);
    }

    @Test
    void linearValuesAtKeysMidpointsAndOutside() {
        List<TransformKeyframe> keys = List.of(key(0, 0, 0, 1, InterpolationMode.LINEAR),
                key(10, 10, 90, 3, InterpolationMode.LINEAR), key(20, 0, 180, 1, InterpolationMode.LINEAR));
        Out o = new Out();
        o.eval(keys, 5);
        assertEquals(5, o.p.x, EPS);
        assertEquals(10, o.p.y, EPS);
        assertEquals(2f, o.s.x, 1e-6f);
        assertQuatEquals(new Quaternionf().rotationY((float) Math.toRadians(45)), o.r);
        o.eval(keys, 10);
        assertEquals(10, o.p.x, 0);
        assertQuatEquals(new Quaternionf().rotationY((float) Math.toRadians(90)), o.r);
        o.eval(keys, 15);
        assertEquals(5, o.p.x, EPS);
        assertQuatEquals(new Quaternionf().rotationY((float) Math.toRadians(135)), o.r);
        o.eval(keys, -100);
        assertEquals(0, o.p.x, 0);
        o.eval(keys, 1e9);
        assertEquals(0, o.p.x, 0);
        assertQuatEquals(new Quaternionf().rotationY((float) Math.toRadians(180)), o.r);
        // fractional sub-tick
        o.eval(keys, 14.625);
        assertEquals(10 - 4.625, o.p.x, EPS);
    }

    @Test
    void quaternionShortestPathAndUnitLength() {
        Quaternionf a = new Quaternionf().rotationY((float) Math.toRadians(10));
        Quaternionf b = new Quaternionf().rotationY((float) Math.toRadians(30));
        Quaternionf bNeg = new Quaternionf(-b.x, -b.y, -b.z, -b.w);
        for (InterpolationMode mode : InterpolationMode.values()) {
            if (mode == InterpolationMode.STEP) {
                continue;
            }
            List<TransformKeyframe> keys = List.of(
                    new TransformKeyframe(0, new Vector3d(), a, new Vector3f(1), mode),
                    new TransformKeyframe(10, new Vector3d(), bNeg, new Vector3f(1), mode));
            Out o = new Out();
            for (int i = 0; i <= 100; i++) {
                o.eval(keys, i * 0.1);
                Quaternionf r = o.r;
                assertEquals(1.0, Math.sqrt(r.x * r.x + r.y * r.y + r.z * r.z + r.w * r.w), 1e-6);
                // angle about Y must stay within [10, 30] deg -> never takes the long way
                float angle = (float) Math.toDegrees(2 * Math.atan2(Math.abs(r.y), Math.abs(r.w)));
                assertTrue(angle >= 10 - 1e-3 && angle <= 30 + 1e-3, mode + " angle " + angle);
            }
            o.eval(keys, 5);
            double e = mode == InterpolationMode.SMOOTH ? 0.5 : mode.ease(0.5);
            assertQuatEquals(new Quaternionf().rotationY((float) Math.toRadians(10 + 20 * e)), o.r);
        }
    }

    @Test
    void smoothPassesThroughKeysAndIsC1() {
        List<TransformKeyframe> keys = List.of(key(0, 0, 0, 1, InterpolationMode.SMOOTH),
                key(7, 4, 30, 2, InterpolationMode.SMOOTH), key(20, -3, 60, 1, InterpolationMode.SMOOTH),
                key(23, 8, 90, 5, InterpolationMode.SMOOTH));
        Out o = new Out();
        for (TransformKeyframe k : keys) {
            o.eval(keys, k.tick());
            assertEquals(k.position().x, o.p.x, EPS);
            assertEquals(k.position().y, o.p.y, EPS);
            assertEquals(k.scale().x, o.s.x, 1e-6f);
            assertQuatEquals(k.rotation(), o.r);
        }
        // finite-difference derivative continuity at interior keys
        double h = 1e-4;
        for (int k = 1; k < keys.size() - 1; k++) {
            double t = keys.get(k).tick();
            double left = (o.eval(keys, t).p.x - o.eval(keys, t - h).p.x) / h;
            double right = (o.eval(keys, t + h).p.x - o.eval(keys, t).p.x) / h;
            assertEquals(left, right, 1e-2, "C1 at key " + k);
        }
        // midpoint is not the linear value (it is curved) but finite
        o.eval(keys, 3.5);
        assertTrue(Double.isFinite(o.p.x));
    }

    @Test
    void segmentInterpolationComesFromLeftKey() {
        List<TransformKeyframe> keys = List.of(key(0, 0, 0, 1, InterpolationMode.STEP),
                key(10, 10, 0, 1, InterpolationMode.LINEAR), key(20, 20, 0, 1, InterpolationMode.STEP));
        Out o = new Out();
        assertEquals(0, o.eval(keys, 5).p.x, 0);
        assertEquals(15, o.eval(keys, 15).p.x, EPS);
    }

    @Test
    void eulerTrackModes() {
        List<Keyframe<Vector3f>> list = new ArrayList<>();
        list.add(new Keyframe<>(0, new Vector3f(0, 0, 0), InterpolationMode.LINEAR));
        list.add(new Keyframe<>(10, new Vector3f(90, -40, 10), InterpolationMode.SMOOTH));
        list.add(new Keyframe<>(20, new Vector3f(0, 0, 0), InterpolationMode.STEP));
        list.add(new Keyframe<>(30, new Vector3f(5, 5, 5), InterpolationMode.LINEAR));
        KeyframeTrack<Vector3f> track = new KeyframeTrack<>(list);
        Vector3f d = new Vector3f();
        assertTrue(TrackEvaluator.evaluateEuler(track, 5, d));
        assertEquals(45f, d.x, 1e-5f);
        assertEquals(-20f, d.y, 1e-5f);
        TrackEvaluator.evaluateEuler(track, 10, d);
        assertEquals(90f, d.x, 0f);
        TrackEvaluator.evaluateEuler(track, 20, d);
        assertEquals(0f, d.x, 0f);
        TrackEvaluator.evaluateEuler(track, 25, d);
        assertEquals(0f, d.x, 0f);
        TrackEvaluator.evaluateEuler(track, 99, d);
        assertEquals(5f, d.x, 0f);
        TrackEvaluator.evaluateEuler(track, -1, d);
        assertEquals(0f, d.x, 0f);
    }

    @Test
    void sortedHelpers() {
        List<TransformKeyframe> keys = List.of(key(20, 2, 0, 1, null), key(0, 0, 0, 1, null), key(10, 1, 0, 1, null));
        assertFalse(TrackEvaluator.isSortedTransforms(keys));
        List<TransformKeyframe> s = TrackEvaluator.sortedTransforms(keys);
        assertTrue(TrackEvaluator.isSortedTransforms(s));
        assertEquals(0, s.get(0).tick());
        Out o = new Out();
        assertEquals(1.5, o.eval(s, 15).p.x, EPS); // null interpolation = LINEAR
        KeyframeTrack<Vector3f> t = new KeyframeTrack<>(List.of(
                new Keyframe<>(5, new Vector3f(), InterpolationMode.LINEAR),
                new Keyframe<>(1, new Vector3f(), InterpolationMode.LINEAR)));
        assertFalse(TrackEvaluator.isSorted(t.keyframes()));
        assertTrue(TrackEvaluator.isSorted(TrackEvaluator.sorted(t).keyframes()));
    }

    @Test
    void timelineMathBasics() {
        assertEquals(20.0, TimelineMath.TICKS_PER_SECOND);
        assertEquals(0.73125, TimelineMath.ticksToSeconds(14.625), 1e-12);
        assertEquals(0.5, TimelineMath.smoothstep(0.5), 0);
        assertEquals(0.0, TimelineMath.smoothstep(-1), 0);
        assertEquals(1.0, TimelineMath.smoothstep(2), 0);
        assertEquals(3.0, TimelineMath.hermite(3, 1, 7, 1, 2, 0), 0);
        assertEquals(7.0, TimelineMath.hermite(3, 1, 7, 1, 2, 1), 1e-12);
    }

    // ------------------------------------------------------------------ M6: native easing modes + smooth rotation

    @Test
    void easingCurvesMatchFlashbackFormulas() {
        for (double u = 0; u <= 1.0001; u += 0.125) {
            assertEquals(u * u, InterpolationMode.EASE_IN.ease(u), 1e-12);
            assertEquals(1 - (1 - u) * (1 - u), InterpolationMode.EASE_OUT.ease(u), 1e-12);
            assertEquals(3 * u * u - 2 * u * u * u, InterpolationMode.EASE_IN_OUT.ease(u), 1e-12);
            assertEquals(u, InterpolationMode.LINEAR.ease(u), 0);
        }
        Out o = new Out();
        for (InterpolationMode m : new InterpolationMode[] {InterpolationMode.EASE_IN, InterpolationMode.EASE_OUT,
                InterpolationMode.EASE_IN_OUT}) {
            List<TransformKeyframe> keys = List.of(key(0, 0, 0, 1, m), key(10, 10, 90, 3, m));
            o.eval(keys, 2.5);
            double e = m.ease(0.25);
            assertEquals(10 * e, o.p.x, EPS, m.name());
            assertEquals(1 + 2 * e, o.s.x, 1e-6, m.name());
            assertQuatEquals(new Quaternionf().rotationY((float) Math.toRadians(90 * e)), o.r);
            Vector3f v = new Vector3f();
            List<Keyframe<Vector3f>> euler = List.of(new Keyframe<>(0.0, new Vector3f(0, 0, 0), m),
                    new Keyframe<>(10.0, new Vector3f(0, 40, 0), m));
            assertTrue(TrackEvaluator.evaluateVec3(euler, 5, v));
            assertEquals(40 * m.ease(0.5), v.y, 1e-4, m.name());
        }
        assertEquals(InterpolationMode.STEP, InterpolationMode.fromName("HOLD"));
        assertEquals(InterpolationMode.STEP, InterpolationMode.fromName("step"));
        assertEquals(InterpolationMode.EASE_IN_OUT, InterpolationMode.fromName("ease-in-out"));
        assertEquals("Hold", InterpolationMode.STEP.displayName());
        assertEquals(null, InterpolationMode.fromName("HERMITE"));
    }

    /** Yaw angle (deg, unwrapped near the reference) of a Y-axis rotation. */
    private static double yawDeg(Quaternionf q) {
        double a = Math.toDegrees(2 * Math.atan2(q.y, q.w));
        return a;
    }

    @Test
    void smoothRotationFlowsThroughInteriorKeysWithoutStopping() {
        // constant 30 deg / 10 ticks: a C1 spline must keep a non-zero, continuous angular velocity
        List<TransformKeyframe> keys = List.of(key(0, 0, 0, 1, InterpolationMode.SMOOTH),
                key(10, 0, 30, 1, InterpolationMode.SMOOTH), key(20, 0, 60, 1, InterpolationMode.SMOOTH),
                key(30, 0, 90, 1, InterpolationMode.SMOOTH));
        Out o = new Out();
        for (TransformKeyframe k : keys) {
            o.eval(keys, k.tick());
            assertQuatEquals(k.rotation(), o.r);
        }
        double h = 1e-2;
        for (int k = 1; k <= 2; k++) {
            double t = keys.get(k).tick();
            double left = (yawDeg(o.eval(keys, t).r) - yawDeg(o.eval(keys, t - h).r)) / h;
            double right = (yawDeg(o.eval(keys, t + h).r) - yawDeg(o.eval(keys, t).r)) / h;
            assertEquals(3.0, left, 0.05, "angular velocity entering key " + k);
            assertEquals(left, right, 0.05, "C1 angular velocity at key " + k);
        }
        // uniformly spaced equal steps -> evenly spread in the interior segment (no ease in/out)
        assertEquals(45.0, yawDeg(o.eval(keys, 15).r), 0.05);
        assertEquals(37.5, yawDeg(o.eval(keys, 12.5).r), 0.2);

        // hemisphere independence: negating any key quaternion gives the same rotation
        List<TransformKeyframe> neg = new ArrayList<>();
        for (TransformKeyframe k : keys) {
            Quaternionf q = k.rotation();
            boolean flip = k.tick() == 10 || k.tick() == 30;
            neg.add(new TransformKeyframe(k.tick(), k.position(),
                    flip ? new Quaternionf(-q.x, -q.y, -q.z, -q.w) : q, k.scale(), k.interpolation()));
        }
        Out o2 = new Out();
        for (double t = 0; t <= 30; t += 0.75) {
            o.eval(keys, t);
            o2.eval(neg, t);
            assertQuatEquals(o.r, o2.r);
            assertEquals(1.0, Math.sqrt(o2.r.x * o2.r.x + o2.r.y * o2.r.y + o2.r.z * o2.r.z + o2.r.w * o2.r.w), 1e-6);
        }
    }

    @Test
    void twoKeySmoothRotationIsSmoothstepped() {
        List<TransformKeyframe> keys = List.of(key(0, 0, 0, 1, InterpolationMode.SMOOTH),
                key(10, 0, 80, 1, InterpolationMode.SMOOTH));
        Out o = new Out();
        for (int i = 0; i <= 10; i++) {
            o.eval(keys, i);
            assertEquals(80 * TimelineMath.smoothstep(i / 10.0), yawDeg(o.r), 1e-3);
        }
    }

    static void assertQuatEquals(Quaternionf expected, Quaternionf actual) {
        float dot = expected.x * actual.x + expected.y * actual.y + expected.z * actual.z + expected.w * actual.w;
        assertEquals(1f, Math.abs(dot), 1e-5f, "expected " + expected + " got " + actual);
    }
}
