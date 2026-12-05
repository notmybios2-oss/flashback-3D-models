package com.flashbackgltf.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.GltfAnimation;
import com.flashbackgltf.core.asset.GltfAnimation.Interpolation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class AnimationSamplerTest {

    private static GltfAnimation.Sampler s(Interpolation i, float[] in, float[] out, int c) {
        return TestAssets.sampler(i, in, out, c);
    }

    @Test
    void stepHoldsLeftValue() {
        GltfAnimation.Sampler sm = s(Interpolation.STEP, new float[] {0, 1, 2}, new float[] {0, 0, 0, 5, 5, 5, 9, 9, 9}, 3);
        Vector3f v = new Vector3f();
        AnimationSampler.sampleVec3(sm, 0.999, v);
        assertEquals(0f, v.x);
        AnimationSampler.sampleVec3(sm, 1.0, v);
        assertEquals(5f, v.x);
        AnimationSampler.sampleVec3(sm, 1.7, v);
        assertEquals(5f, v.x);
        AnimationSampler.sampleVec3(sm, 3, v);
        assertEquals(9f, v.x);
        AnimationSampler.sampleVec3(sm, -1, v);
        assertEquals(0f, v.x);
    }

    @Test
    void linearVec3AndSlerp() {
        GltfAnimation.Sampler sm = s(Interpolation.LINEAR, new float[] {1, 3}, new float[] {0, 2, 4, 10, 12, 14}, 3);
        Vector3f v = new Vector3f();
        AnimationSampler.sampleVec3(sm, 2, v);
        assertEquals(new Vector3f(5, 7, 9), v);
        AnimationSampler.sampleVec3(sm, 2.5, v);
        assertEquals(7.5f, v.x, 1e-6f);

        GltfAnimation.Sampler rot = s(Interpolation.LINEAR, new float[] {0, 1}, TestAssets.quatZDeg(0, 90), 4);
        Quaternionf q = new Quaternionf();
        AnimationSampler.sampleRotation(rot, 0.5, q);
        assertQuat(new Quaternionf().rotationZ((float) Math.toRadians(45)), q);
        AnimationSampler.sampleRotation(rot, 0.25, q);
        assertQuat(new Quaternionf().rotationZ((float) Math.toRadians(22.5)), q);

        // opposite-hemisphere second key -> shortest path still 45 deg at midpoint
        float[] out = TestAssets.quatZDeg(0, 90);
        for (int i = 4; i < 8; i++) out[i] = -out[i];
        AnimationSampler.sampleRotation(s(Interpolation.LINEAR, new float[] {0, 1}, out, 4), 0.5, q);
        assertQuat(new Quaternionf().rotationZ((float) Math.toRadians(45)), q);
    }

    @Test
    void cubicSplineZeroTangentsIsSmoothstep() {
        // layout per key: inTangent, value, outTangent
        float[] out = {0, 0, 0, 0, 0, 0, 0, 0, 0, /* key1 */ 0, 0, 0, 10, 20, 30, 0, 0, 0};
        GltfAnimation.Sampler sm = s(Interpolation.CUBICSPLINE, new float[] {2, 4}, out, 3);
        Vector3f v = new Vector3f();
        for (double u = 0; u <= 1.0001; u += 0.125) {
            AnimationSampler.sampleVec3(sm, 2 + 2 * u, v);
            double ss = u * u * (3 - 2 * u);
            assertEquals(10 * ss, v.x, 1e-5);
            assertEquals(30 * ss, v.z, 1e-5);
        }
        AnimationSampler.sampleVec3(sm, 10, v);
        assertEquals(10f, v.x);
    }

    @Test
    void cubicSplineLinearTangentsIsLinear() {
        // slope 5 units/s, keys at t=0 (0) and t=2 (10): tangents are derivatives per second
        float[] out = {5, 5, 5, 0, 0, 0, 5, 5, 5, /* key1 */ 5, 5, 5, 10, 10, 10, 5, 5, 5};
        GltfAnimation.Sampler sm = s(Interpolation.CUBICSPLINE, new float[] {0, 2}, out, 3);
        Vector3f v = new Vector3f();
        for (double t = 0; t <= 2.0; t += 0.1) {
            AnimationSampler.sampleVec3(sm, t, v);
            assertEquals(5 * t, v.x, 1e-5);
        }
    }

    @Test
    void cubicSplineRotationNormalized() {
        float[] q = TestAssets.quatZDeg(0, 90);
        float[] out = new float[24];
        System.arraycopy(q, 0, out, 4, 4);
        System.arraycopy(q, 4, out, 16, 4);
        GltfAnimation.Sampler sm = s(Interpolation.CUBICSPLINE, new float[] {0, 1}, out, 4);
        Quaternionf r = new Quaternionf();
        for (double t = 0; t <= 1; t += 0.05) {
            assertTrue(AnimationSampler.sampleRotation(sm, t, r));
            assertEquals(1f, r.lengthSquared(), 1e-5f);
        }
        AnimationSampler.sampleRotation(sm, 0.5, r);
        assertQuat(new Quaternionf().rotationZ((float) Math.toRadians(45)), r);
    }

    @Test
    void emptySamplerReturnsFalse() {
        assertFalse(AnimationSampler.sampleVec3(s(Interpolation.LINEAR, new float[0], new float[0], 3), 0,
                new Vector3f()));
        assertEquals(-1, AnimationSampler.findKey(new float[] {1, 2}, 2, 0.5));
        assertEquals(1, AnimationSampler.findKey(new float[] {1, 2}, 2, 2));
    }

    static void assertQuat(Quaternionf e, Quaternionf a) {
        float dot = e.x * a.x + e.y * a.y + e.z * a.z + e.w * a.w;
        assertEquals(1f, Math.abs(dot), 1e-5f, "expected " + e + " got " + a);
    }
}
