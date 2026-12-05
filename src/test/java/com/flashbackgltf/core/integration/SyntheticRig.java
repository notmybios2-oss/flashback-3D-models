package com.flashbackgltf.core.integration;

import com.flashbackgltf.core.asset.GlbBuilder;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/**
 * In-memory binary GLB with a 2-bone skin and a 3-channel clip, built with {@link GlbBuilder}.
 * <pre>
 * 0 "Root"          scene root, children [1, 3, 4, 5]
 * 1 "Bone0"         joint 0, rest at origin, child 2       (clip: STEP translation)
 * 2 "Bone1"         joint 1, rest translation (0,1,0)      (clip: LINEAR rotation about Z)
 * 3 "SkinnedFloat"  mesh 0, skin 0, translation (5,5,5) - ignored by skinning; FLOAT weights,
 *                   UNSIGNED_BYTE joints, normals +Z
 * 4 "SkinnedUByte"  mesh 1, skin 0, translation (-3,0,2) - ignored; normalized UNSIGNED_BYTE weights
 *                   (128/127 split), UNSIGNED_SHORT joints, normals +X
 * 5 "Spinner"       rigid mesh 2 (one triangle), translation (2,0,0)  (clip: CUBICSPLINE scale)
 * Both skinned meshes: vertices y=0 -> 100% Bone0, y=1 -> 50/50, y=2 -> 100% Bone1.
 * IBMs: identity, translation(0,-1,0).
 * </pre>
 */
final class SyntheticRig {

    static final String CLIP = "Clip";
    static final float DURATION = 2.0f;
    static final int ROOT = 0, BONE0 = 1, BONE1 = 2, SKINNED_FLOAT = 3, SKINNED_UBYTE = 4, SPINNER = 5;

    // STEP translation on Bone0 (key times are exact binary fractions -> exact replay ticks).
    static final float[] STEP_IN = {0f, 0.5f, 1.25f, 2.0f};
    static final float[] STEP_OUT = {
        0f, 0.25f, 0f,
        0.5f, 0f, 0f,
        0f, 0f, -0.75f,
        0.125f, 0.5f, 0.25f,
    };

    // LINEAR rotation on Bone1: about Z, 0 / 90 / 30 degrees.
    static final float[] LIN_IN = {0f, 1f, 2f};
    static final float[] LIN_DEG = {0f, 90f, 30f};
    static final float[] LIN_OUT = quatZ(LIN_DEG);

    // CUBICSPLINE scale on Spinner: per key [inTangent, value, outTangent].
    static final float[] CUBIC_IN = {0f, 0.75f, 2.0f};
    static final float[] CUBIC_OUT = {
        0f, 0f, 0f,        1f, 1f, 1f,         2f, -1f, 0.5f,
        -1f, 0.5f, 3f,     2f, 0.5f, 1.5f,     0.25f, 0.25f, -2f,
        1f, 1f, 1f,        0.5f, 1f, 2f,       0f, 0f, 0f,
    };

    static final float[] SKIN_POS = {
        0, 0, 0, 1, 0, 0,
        0, 1, 0, 1, 1, 0,
        0, 2, 0, 1, 2, 0,
    };
    static final int[] SKIN_IDX = {0, 1, 3, 0, 3, 2, 2, 3, 5, 2, 5, 4};

    private SyntheticRig() {
    }

    static float[] quatZ(float[] degrees) {
        float[] out = new float[degrees.length * 4];
        Quaternionf q = new Quaternionf();
        for (int i = 0; i < degrees.length; i++) {
            q.rotationZ((float) Math.toRadians(degrees[i]));
            out[i * 4] = q.x;
            out[i * 4 + 1] = q.y;
            out[i * 4 + 2] = q.z;
            out[i * 4 + 3] = q.w;
        }
        return out;
    }

    static byte[] buildGlb() {
        GlbBuilder b = new GlbBuilder();

        // mesh 0: FLOAT weights
        int pos0 = b.addFloatAccessor("VEC3", SKIN_POS);
        int nrm0 = b.addFloatAccessor("VEC3", repeat(new float[] {0, 0, 1}, 6));
        int jnt0 = b.addIntAccessor(GlbBuilder.UNSIGNED_BYTE, "VEC4", false,
                0, 0, 0, 0, 0, 0, 0, 0,
                0, 1, 0, 0, 0, 1, 0, 0,
                1, 0, 0, 0, 1, 0, 0, 0);
        int wgt0 = b.addFloatAccessor("VEC4",
                1, 0, 0, 0, 1, 0, 0, 0,
                0.5f, 0.5f, 0, 0, 0.5f, 0.5f, 0, 0,
                1, 0, 0, 0, 1, 0, 0, 0);
        int idx0 = b.addIndices(SKIN_IDX);
        b.addMesh("SkinFloat", attrs(pos0, nrm0, jnt0, wgt0), idx0, -1, -1);

        // mesh 1: normalized UNSIGNED_BYTE weights, UNSIGNED_SHORT joints
        int pos1 = b.addFloatAccessor("VEC3", SKIN_POS);
        int nrm1 = b.addFloatAccessor("VEC3", repeat(new float[] {1, 0, 0}, 6));
        int jnt1 = b.addIntAccessor(GlbBuilder.UNSIGNED_SHORT, "VEC4", false,
                0, 1, 0, 0, 0, 1, 0, 0,
                0, 1, 0, 0, 0, 1, 0, 0,
                1, 0, 0, 0, 1, 0, 0, 0);
        int wgt1 = b.addIntAccessor(GlbBuilder.UNSIGNED_BYTE, "VEC4", true,
                255, 0, 0, 0, 255, 0, 0, 0,
                128, 127, 0, 0, 128, 127, 0, 0,
                255, 0, 0, 0, 255, 0, 0, 0);
        int idx1 = b.addIndices(SKIN_IDX);
        b.addMesh("SkinUByte", attrs(pos1, nrm1, jnt1, wgt1), idx1, -1, -1);

        // mesh 2: rigid triangle
        int pos2 = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        int nrm2 = b.addFloatAccessor("VEC3", 0, 0, 1, 0, 0, 1, 0, 0, 1);
        Map<String, Integer> a2 = new LinkedHashMap<>();
        a2.put("POSITION", pos2);
        a2.put("NORMAL", nrm2);
        b.addMesh("Tri", a2, b.addIndices(0, 1, 2), -1, -1);

        // nodes
        b.addNode("Root", -1, -1, BONE0, SKINNED_FLOAT, SKINNED_UBYTE, SPINNER);
        b.addNode("Bone0", -1, -1, BONE1);
        int bone1 = b.addNode("Bone1", -1, -1);
        b.node(bone1).add("translation", GlbBuilder.floatArray(0, 1, 0));
        int sf = b.addNode("SkinnedFloat", 0, 0);
        b.node(sf).add("translation", GlbBuilder.floatArray(5, 5, 5));
        int su = b.addNode("SkinnedUByte", 1, 0);
        b.node(su).add("translation", GlbBuilder.floatArray(-3, 0, 2));
        int sp = b.addNode("Spinner", 2, -1);
        b.node(sp).add("translation", GlbBuilder.floatArray(2, 0, 0));

        float[] ibm = new float[32];
        new Matrix4f().get(ibm, 0);
        new Matrix4f().translation(0, -1, 0).get(ibm, 16);
        b.addSkin("Skin", new int[] {BONE0, BONE1}, b.addFloatAccessor("MAT4", ibm), BONE0);

        // animation
        int anim = b.addAnimation(CLIP);
        int sStep = b.addAnimationSampler(anim, b.addFloatAccessor("SCALAR", STEP_IN),
                b.addFloatAccessor("VEC3", STEP_OUT), "STEP");
        int sLin = b.addAnimationSampler(anim, b.addFloatAccessor("SCALAR", LIN_IN),
                b.addFloatAccessor("VEC4", LIN_OUT), "LINEAR");
        int sCub = b.addAnimationSampler(anim, b.addFloatAccessor("SCALAR", CUBIC_IN),
                b.addFloatAccessor("VEC3", CUBIC_OUT), "CUBICSPLINE");
        b.addAnimationChannel(anim, sStep, BONE0, "translation");
        b.addAnimationChannel(anim, sLin, BONE1, "rotation");
        b.addAnimationChannel(anim, sCub, SPINNER, "scale");

        b.setScene(ROOT);
        JsonObject asset = b.json().getAsJsonObject("asset");
        asset.addProperty("generator", "flashback-gltf integration SyntheticRig");
        return b.build();
    }

    private static Map<String, Integer> attrs(int pos, int nrm, int joints, int weights) {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("POSITION", pos);
        m.put("NORMAL", nrm);
        m.put("JOINTS_0", joints);
        m.put("WEIGHTS_0", weights);
        return m;
    }

    private static float[] repeat(float[] v, int times) {
        float[] out = new float[v.length * times];
        for (int i = 0; i < times; i++) System.arraycopy(v, 0, out, i * v.length, v.length);
        return out;
    }

    /** Analytic CUBICSPLINE value (glTF Appendix C), independent of production code. */
    static double hermite(double v0, double outTan0, double v1, double inTan1, double dt, double u) {
        double u2 = u * u, u3 = u2 * u;
        return (2 * u3 - 3 * u2 + 1) * v0 + (u3 - 2 * u2 + u) * dt * outTan0
                + (-2 * u3 + 3 * u2) * v1 + (u3 - u2) * dt * inTan1;
    }

    /** Analytic scale at clip time t (seconds) for component c. */
    static double cubicScale(double t, int c) {
        int i = t < CUBIC_IN[1] ? 0 : 1;
        if (t >= CUBIC_IN[2]) return CUBIC_OUT[2 * 9 + 3 + c];
        if (t <= CUBIC_IN[0]) return CUBIC_OUT[3 + c];
        double dt = (double) CUBIC_IN[i + 1] - CUBIC_IN[i];
        double u = (t - CUBIC_IN[i]) / dt;
        double v0 = CUBIC_OUT[i * 9 + 3 + c];
        double out0 = CUBIC_OUT[i * 9 + 6 + c];
        double in1 = CUBIC_OUT[(i + 1) * 9 + c];
        double v1 = CUBIC_OUT[(i + 1) * 9 + 3 + c];
        return hermite(v0, out0, v1, in1, dt, u);
    }
}
