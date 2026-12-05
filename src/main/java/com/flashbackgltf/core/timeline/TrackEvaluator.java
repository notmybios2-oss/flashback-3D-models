package com.flashbackgltf.core.timeline;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Deterministic, allocation-free evaluation of prop keyframe tracks at a fractional replay tick.
 *
 * <p>Rules shared by every track:
 * <ul>
 *   <li>Keys MUST be sorted by ascending tick (use {@link #sortedTransforms(List)} /
 *       {@link #sorted(KeyframeTrack)} when the source order is unknown). Unsorted input gives
 *       unspecified (but still deterministic) results.</li>
 *   <li>Before the first key the first key's value is held; after the last key the last value.</li>
 *   <li>The interpolation of a segment [k, k+1] is the LEFT key's {@link InterpolationMode}
 *       (null is treated as LINEAR).</li>
 *   <li>STEP (Hold) holds the left key. LINEAR lerps vectors and shortest-path slerps rotations.
 *       EASE_IN / EASE_OUT / EASE_IN_OUT apply {@link InterpolationMode#ease(double)} to the segment
 *       parameter, then lerp / slerp.
 *       SMOOTH uses a non-uniform Catmull-Rom (cubic Hermite with finite-difference tangents
 *       measured per tick, endpoints clamped to the segment's own keys) for vectors. Rotations use
 *       {@link TimelineMath#smoothRotation} (C1 quaternion spline, no stop at interior keys) when the
 *       track has &gt;= 3 keys, and a smoothstep-eased shortest-path slerp for a lone 2-key track.</li>
 *   <li>Empty / null input returns false and leaves the destination untouched.</li>
 * </ul>
 * Euler tracks interpolate the three degree values component-wise (no angle wrapping).
 */
public final class TrackEvaluator {

    private static final Vector3d ZERO_D = new Vector3d();
    private static final Vector3f ONE_F = new Vector3f(1f, 1f, 1f);
    private static final Vector3f ZERO_F = new Vector3f();
    private static final Quaternionf IDENTITY_Q = new Quaternionf();

    private TrackEvaluator() {
    }

    // ------------------------------------------------------------------ transform keys

    /**
     * Evaluates prop transform keys at {@code tick} into the destinations (no allocation).
     *
     * @return false if {@code keys} is null or empty (destinations untouched)
     */
    public static boolean evaluateTransform(List<TransformKeyframe> keys, double tick,
            Vector3d posDest, Quaternionf rotDest, Vector3f scaleDest) {
        int n = keys == null ? 0 : keys.size();
        if (n == 0) {
            return false;
        }
        int i = findTransformSegment(keys, tick);
        if (i < 0) {
            copy(keys.get(0), posDest, rotDest, scaleDest);
            return true;
        }
        if (i >= n - 1) {
            copy(keys.get(n - 1), posDest, rotDest, scaleDest);
            return true;
        }
        TransformKeyframe a = keys.get(i);
        TransformKeyframe b = keys.get(i + 1);
        double h = b.tick() - a.tick();
        InterpolationMode mode = a.interpolation() == null ? InterpolationMode.LINEAR : a.interpolation();
        if (!(h > 0.0) || mode == InterpolationMode.STEP) {
            copy(a, posDest, rotDest, scaleDest);
            return true;
        }
        double u = (tick - a.tick()) / h;
        Vector3d pa = pos(a), pb = pos(b);
        Vector3f sa = scale(a), sb = scale(b);
        Quaternionf ra = rot(a), rb = rot(b);
        if (mode != InterpolationMode.SMOOTH) {
            double e = mode.ease(u);
            posDest.set(TimelineMath.lerp(pa.x, pb.x, e), TimelineMath.lerp(pa.y, pb.y, e),
                    TimelineMath.lerp(pa.z, pb.z, e));
            scaleDest.set((float) TimelineMath.lerp(sa.x, sb.x, e), (float) TimelineMath.lerp(sa.y, sb.y, e),
                    (float) TimelineMath.lerp(sa.z, sb.z, e));
            TimelineMath.slerpShortest(ra.x, ra.y, ra.z, ra.w, rb.x, rb.y, rb.z, rb.w, e, rotDest);
            return true;
        }
        // SMOOTH
        TransformKeyframe prev = i > 0 ? keys.get(i - 1) : a;
        TransformKeyframe next = i + 2 < n ? keys.get(i + 2) : b;
        Vector3d pp = pos(prev), pn = pos(next);
        Vector3f sp = scale(prev), sn = scale(next);
        double tp = prev.tick(), ta = a.tick(), tb = b.tick(), tn = next.tick();
        posDest.set(
                smooth(pp.x, pa.x, pb.x, pn.x, tp, ta, tb, tn, h, u),
                smooth(pp.y, pa.y, pb.y, pn.y, tp, ta, tb, tn, h, u),
                smooth(pp.z, pa.z, pb.z, pn.z, tp, ta, tb, tn, h, u));
        scaleDest.set(
                (float) smooth(sp.x, sa.x, sb.x, sn.x, tp, ta, tb, tn, h, u),
                (float) smooth(sp.y, sa.y, sb.y, sn.y, tp, ta, tb, tn, h, u),
                (float) smooth(sp.z, sa.z, sb.z, sn.z, tp, ta, tb, tn, h, u));
        if (n < 3) {
            TimelineMath.slerpShortest(ra.x, ra.y, ra.z, ra.w, rb.x, rb.y, rb.z, rb.w,
                    TimelineMath.smoothstep(u), rotDest);
        } else {
            TimelineMath.smoothRotation(rot(prev), tp, ra, ta, rb, tb, rot(next), tn, u, rotDest);
        }
        return true;
    }

    /**
     * STEP evaluation of a boolean track: value of the last key at or before {@code tick}, the first
     * key's value before it, {@code fallback} for an empty / null track (null values count as true).
     */
    public static boolean evaluateStepBoolean(List<Keyframe<Boolean>> keys, double tick, boolean fallback) {
        if (keys == null || keys.isEmpty()) {
            return fallback;
        }
        int i = findKeySegment(keys, tick);
        Boolean v = keys.get(Math.max(0, i)).value();
        return v == null || v.booleanValue();
    }

    /** Largest index i with keys[i].tick <= tick, or -1 if tick precedes the first key. */
    public static int findTransformSegment(List<TransformKeyframe> keys, double tick) {
        int lo = 0;
        int hi = keys.size() - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (keys.get(mid).tick() <= tick) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    // ------------------------------------------------------------------ vec3 (Euler) tracks

    /** Evaluates an Euler-degree (XYZ) track; see {@link #evaluateVec3(List, double, Vector3f)}. */
    public static boolean evaluateEuler(KeyframeTrack<Vector3f> track, double tick, Vector3f dest) {
        return track != null && evaluateVec3(track.keyframes(), tick, dest);
    }

    /**
     * Evaluates a Vector3f key list component-wise into dest (no allocation).
     *
     * @return false if the list is null or empty (dest untouched)
     */
    public static boolean evaluateVec3(List<Keyframe<Vector3f>> keys, double tick, Vector3f dest) {
        int n = keys == null ? 0 : keys.size();
        if (n == 0) {
            return false;
        }
        int i = findKeySegment(keys, tick);
        if (i < 0) {
            dest.set(vec(keys.get(0)));
            return true;
        }
        if (i >= n - 1) {
            dest.set(vec(keys.get(n - 1)));
            return true;
        }
        Keyframe<Vector3f> a = keys.get(i);
        Keyframe<Vector3f> b = keys.get(i + 1);
        double h = b.tick() - a.tick();
        InterpolationMode mode = a.interpolation() == null ? InterpolationMode.LINEAR : a.interpolation();
        Vector3f va = vec(a);
        if (!(h > 0.0) || mode == InterpolationMode.STEP) {
            dest.set(va);
            return true;
        }
        double u = (tick - a.tick()) / h;
        Vector3f vb = vec(b);
        if (mode != InterpolationMode.SMOOTH) {
            double e = mode.ease(u);
            dest.set((float) TimelineMath.lerp(va.x, vb.x, e), (float) TimelineMath.lerp(va.y, vb.y, e),
                    (float) TimelineMath.lerp(va.z, vb.z, e));
            return true;
        }
        Keyframe<Vector3f> prev = i > 0 ? keys.get(i - 1) : a;
        Keyframe<Vector3f> next = i + 2 < n ? keys.get(i + 2) : b;
        Vector3f vp = vec(prev), vn = vec(next);
        double tp = prev.tick(), ta = a.tick(), tb = b.tick(), tn = next.tick();
        dest.set(
                (float) smooth(vp.x, va.x, vb.x, vn.x, tp, ta, tb, tn, h, u),
                (float) smooth(vp.y, va.y, vb.y, vn.y, tp, ta, tb, tn, h, u),
                (float) smooth(vp.z, va.z, vb.z, vn.z, tp, ta, tb, tn, h, u));
        return true;
    }

    /** Largest index i with keys[i].tick <= tick, or -1 if tick precedes the first key. */
    public static int findKeySegment(List<? extends Keyframe<?>> keys, double tick) {
        int lo = 0;
        int hi = keys.size() - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (keys.get(mid).tick() <= tick) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    // ------------------------------------------------------------------ sorting helpers (not hot path)

    /** Returns a new list sorted by ascending tick (stable: equal ticks keep their order). */
    public static List<TransformKeyframe> sortedTransforms(List<TransformKeyframe> keys) {
        List<TransformKeyframe> out = keys == null ? new ArrayList<>() : new ArrayList<>(keys);
        out.sort(Comparator.comparingDouble(TransformKeyframe::tick));
        return out;
    }

    /** Returns a new track whose keys are sorted by ascending tick (stable). */
    public static <T> KeyframeTrack<T> sorted(KeyframeTrack<T> track) {
        List<Keyframe<T>> out = new ArrayList<>();
        if (track != null && track.keyframes() != null) {
            out.addAll(track.keyframes());
        }
        out.sort(Comparator.comparingDouble(Keyframe::tick));
        return new KeyframeTrack<>(out);
    }

    /** True if ticks are non-decreasing. */
    public static boolean isSorted(List<? extends Keyframe<?>> keys) {
        for (int i = 1, n = keys == null ? 0 : keys.size(); i < n; i++) {
            if (keys.get(i).tick() < keys.get(i - 1).tick()) return false;
        }
        return true;
    }

    /** True if transform key ticks are non-decreasing. */
    public static boolean isSortedTransforms(List<TransformKeyframe> keys) {
        for (int i = 1, n = keys == null ? 0 : keys.size(); i < n; i++) {
            if (keys.get(i).tick() < keys.get(i - 1).tick()) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ internals

    private static double smooth(double vp, double va, double vb, double vn,
            double tp, double ta, double tb, double tn, double h, double u) {
        double m0 = TimelineMath.tangent(vp, tp, vb, tb);
        double m1 = TimelineMath.tangent(va, ta, vn, tn);
        return TimelineMath.hermite(va, m0, vb, m1, h, u);
    }

    private static void copy(TransformKeyframe k, Vector3d p, Quaternionf r, Vector3f s) {
        p.set(pos(k));
        r.set(rot(k));
        s.set(scale(k));
    }

    private static Vector3d pos(TransformKeyframe k) {
        return k.position() == null ? ZERO_D : k.position();
    }

    private static Quaternionf rot(TransformKeyframe k) {
        return k.rotation() == null ? IDENTITY_Q : k.rotation();
    }

    private static Vector3f scale(TransformKeyframe k) {
        return k.scale() == null ? ONE_F : k.scale();
    }

    private static Vector3f vec(Keyframe<Vector3f> k) {
        return k.value() == null ? ZERO_F : k.value();
    }
}
