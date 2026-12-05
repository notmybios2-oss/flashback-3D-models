package com.flashbackgltf.core.runtime;

import com.flashbackgltf.core.asset.GltfAnimation;
import com.flashbackgltf.core.timeline.TimelineMath;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Allocation-free sampling of glTF animation samplers (glTF 2.0 section 3.11 / Appendix C).
 *
 * <p>Before the first input time the first value is held, after the last the last value.
 * STEP holds the left key, LINEAR lerps (slerps rotations along the shortest path), CUBICSPLINE
 * evaluates the Hermite spline with tangents scaled by the key delta time. Rotation results are
 * always normalized.
 */
public final class AnimationSampler {

    private AnimationSampler() {
    }

    /** Largest index i with input[i] <= time among the first {@code count} keys, or -1. */
    public static int findKey(float[] input, int count, double time) {
        int lo = 0;
        int hi = count - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (input[mid] <= time) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    /** Number of usable keys (limited by both input and output lengths). */
    public static int keyCount(GltfAnimation.Sampler s) {
        if (s == null || s.input() == null || s.output() == null || s.components() <= 0) {
            return 0;
        }
        int stride = stride(s);
        return Math.min(s.input().length, s.output().length / stride);
    }

    private static int stride(GltfAnimation.Sampler s) {
        return s.interpolation() == GltfAnimation.Interpolation.CUBICSPLINE ? 3 * s.components() : s.components();
    }

    /** Samples a 3-component sampler (translation / scale). Returns false if empty. */
    public static boolean sampleVec3(GltfAnimation.Sampler s, double time, Vector3f dest) {
        int n = keyCount(s);
        if (n == 0 || s.components() < 3) {
            return false;
        }
        float[] in = s.input();
        float[] out = s.output();
        int c = s.components();
        boolean cubic = s.interpolation() == GltfAnimation.Interpolation.CUBICSPLINE;
        int stride = cubic ? 3 * c : c;
        int valueOff = cubic ? c : 0;
        int i = findKey(in, n, time);
        if (i < 0 || i >= n - 1) {
            int k = i < 0 ? 0 : n - 1;
            int o = k * stride + valueOff;
            dest.set(out[o], out[o + 1], out[o + 2]);
            return true;
        }
        double t0 = in[i];
        double h = (double) in[i + 1] - t0;
        int oa = i * stride + valueOff;
        if (!(h > 0.0) || s.interpolation() == GltfAnimation.Interpolation.STEP) {
            dest.set(out[oa], out[oa + 1], out[oa + 2]);
            return true;
        }
        double u = (time - t0) / h;
        int ob = (i + 1) * stride + valueOff;
        if (!cubic) {
            dest.set((float) TimelineMath.lerp(out[oa], out[ob], u),
                    (float) TimelineMath.lerp(out[oa + 1], out[ob + 1], u),
                    (float) TimelineMath.lerp(out[oa + 2], out[ob + 2], u));
            return true;
        }
        int outTanA = oa + c;      // b_k: out-tangent of key i
        int inTanB = ob - c;       // a_k+1: in-tangent of key i+1
        dest.set((float) TimelineMath.hermite(out[oa], out[outTanA], out[ob], out[inTanB], h, u),
                (float) TimelineMath.hermite(out[oa + 1], out[outTanA + 1], out[ob + 1], out[inTanB + 1], h, u),
                (float) TimelineMath.hermite(out[oa + 2], out[outTanA + 2], out[ob + 2], out[inTanB + 2], h, u));
        return true;
    }

    /** Samples a 4-component rotation sampler (xyzw); result normalized. Returns false if empty. */
    public static boolean sampleRotation(GltfAnimation.Sampler s, double time, Quaternionf dest) {
        int n = keyCount(s);
        if (n == 0 || s.components() < 4) {
            return false;
        }
        float[] in = s.input();
        float[] out = s.output();
        int c = s.components();
        boolean cubic = s.interpolation() == GltfAnimation.Interpolation.CUBICSPLINE;
        int stride = cubic ? 3 * c : c;
        int valueOff = cubic ? c : 0;
        int i = findKey(in, n, time);
        if (i < 0 || i >= n - 1) {
            int k = i < 0 ? 0 : n - 1;
            int o = k * stride + valueOff;
            TimelineMath.setNormalized(out[o], out[o + 1], out[o + 2], out[o + 3], dest);
            return true;
        }
        double t0 = in[i];
        double h = (double) in[i + 1] - t0;
        int oa = i * stride + valueOff;
        if (!(h > 0.0) || s.interpolation() == GltfAnimation.Interpolation.STEP) {
            TimelineMath.setNormalized(out[oa], out[oa + 1], out[oa + 2], out[oa + 3], dest);
            return true;
        }
        double u = (time - t0) / h;
        int ob = (i + 1) * stride + valueOff;
        if (!cubic) {
            TimelineMath.slerpShortest(out[oa], out[oa + 1], out[oa + 2], out[oa + 3],
                    out[ob], out[ob + 1], out[ob + 2], out[ob + 3], u, dest);
            return true;
        }
        int outTanA = oa + c;
        int inTanB = ob - c;
        TimelineMath.setNormalized(
                TimelineMath.hermite(out[oa], out[outTanA], out[ob], out[inTanB], h, u),
                TimelineMath.hermite(out[oa + 1], out[outTanA + 1], out[ob + 1], out[inTanB + 1], h, u),
                TimelineMath.hermite(out[oa + 2], out[outTanA + 2], out[ob + 2], out[inTanB + 2], h, u),
                TimelineMath.hermite(out[oa + 3], out[outTanA + 3], out[ob + 3], out[inTanB + 3], h, u),
                dest);
        return true;
    }
}
