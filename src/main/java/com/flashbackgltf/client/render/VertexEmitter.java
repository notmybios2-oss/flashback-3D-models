package com.flashbackgltf.client.render;

import com.flashbackgltf.core.asset.GltfPrimitive;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Matrix3f;
import org.joml.Matrix3fc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

/**
 * Emits one posed primitive as a {@code Mode.TRIANGLES} triangle list in {@code DefaultVertexFormat.ENTITY}
 * order ({@code addVertex, setColor, setUv, setOverlay, setLight, setNormal}).
 *
 * <p>Steady-state allocation free: the composed matrices live in per-emitter scratch fields, every
 * vertex is transformed with primitive float math straight from the {@link PosedPrimitive} arrays.
 * One emitter per thread (render thread only in production).
 */
public final class VertexEmitter {

    /** Props with any |scale| axis below this (or non-finite) are skipped. */
    public static final float MIN_SCALE = 1e-6f;

    private final Matrix4f model = new Matrix4f();
    private final Matrix3f normal = new Matrix3f();
    private final Matrix3f propNormal = new Matrix3f();

    /** True if any scale axis is below {@link #MIN_SCALE} in magnitude or not finite. */
    public static boolean degenerateScale(Vector3fc s) {
        return !(Math.abs(s.x()) >= MIN_SCALE) || !(Math.abs(s.y()) >= MIN_SCALE) || !(Math.abs(s.z()) >= MIN_SCALE)
                || !Float.isFinite(s.x()) || !Float.isFinite(s.y()) || !Float.isFinite(s.z());
    }

    /**
     * Winding flip rule: the prop scale mirrors ({@code sx * sy * sz < 0}) XOR the rigid node global
     * transform mirrors (glTF: a negative determinant reverses winding). Skinned primitives pass null.
     */
    public static boolean flipWinding(Vector3fc propScale, Matrix4fc rigidNodeGlobal) {
        boolean propMirror = (double) propScale.x() * propScale.y() * propScale.z() < 0.0;
        boolean nodeMirror = rigidNodeGlobal != null && rigidNodeGlobal.determinant3x3() < 0f;
        return propMirror != nodeMirror;
    }

    /**
     * Squared distance from the camera (origin of the camera-relative {@code propMatrix}) to the
     * centre of the primitive's posed bounds. Used for back-to-front ordering of blended draws.
     */
    public static double distanceSq(PosedPrimitive pp, Matrix4fc propMatrix) {
        float[] p = pp.posedPositions();
        if (p.length < 3) {
            return 0.0;
        }
        float x0 = Float.POSITIVE_INFINITY, y0 = x0, z0 = x0;
        float x1 = Float.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
        for (int i = 0; i + 2 < p.length; i += 3) {
            float x = p[i], y = p[i + 1], z = p[i + 2];
            if (x < x0) x0 = x;
            if (x > x1) x1 = x;
            if (y < y0) y0 = y;
            if (y > y1) y1 = y;
            if (z < z0) z0 = z;
            if (z > z1) z1 = z;
        }
        double cx = 0.5 * ((double) x0 + x1), cy = 0.5 * ((double) y0 + y1), cz = 0.5 * ((double) z0 + z1);
        double wx = propMatrix.m00() * cx + propMatrix.m10() * cy + propMatrix.m20() * cz + propMatrix.m30();
        double wy = propMatrix.m01() * cx + propMatrix.m11() * cy + propMatrix.m21() * cz + propMatrix.m31();
        double wz = propMatrix.m02() * cx + propMatrix.m12() * cy + propMatrix.m22() * cz + propMatrix.m32();
        return wx * wx + wy * wy + wz * wz;
    }

    /**
     * Emits every triangle of {@code pp}.
     *
     * @param pose           pose matrix of the submitting PoseStack (camera space, origin = camera)
     * @param poseNormal     normal matrix of the same pose
     * @param propMatrix     camera-relative prop matrix T(propPos - camPos) * R * S
     * @param flip           emit (i0, i2, i1) instead of (i0, i1, i2)
     * @param r              color factor (multiplied with COLOR_0 when {@code vertexColors})
     * @param vertexColors   multiply COLOR_0 into the color
     * @return number of vertices emitted
     */
    public int emit(Matrix4fc pose, Matrix3fc poseNormal, Matrix4fc propMatrix, PosedPrimitive pp, boolean flip,
            float r, float g, float b, float a, boolean vertexColors, int overlay, int light, VertexConsumer vc) {
        pose.mul(propMatrix, model);
        propMatrix.normal(propNormal);
        poseNormal.mul(propNormal, normal);

        final float m00 = model.m00(), m01 = model.m01(), m02 = model.m02();
        final float m10 = model.m10(), m11 = model.m11(), m12 = model.m12();
        final float m20 = model.m20(), m21 = model.m21(), m22 = model.m22();
        final float m30 = model.m30(), m31 = model.m31(), m32 = model.m32();
        final float n00 = normal.m00(), n01 = normal.m01(), n02 = normal.m02();
        final float n10 = normal.m10(), n11 = normal.m11(), n12 = normal.m12();
        final float n20 = normal.m20(), n21 = normal.m21(), n22 = normal.m22();

        GltfPrimitive src = pp.source();
        float[] pos = pp.posedPositions();
        float[] nrm = pp.posedNormals();
        float[] uv = src.texCoords0();
        float[] col = vertexColors ? src.colors0() : null;
        int[] idx = src.indices();
        int vertexCount = pos.length / 3;
        boolean hasUv = uv != null && uv.length >= vertexCount * 2;
        boolean hasCol = col != null && col.length >= vertexCount * 4;
        int fr = toByte(r), fg = toByte(g), fb = toByte(b), fa = toByte(a);

        int emitted = 0;
        int triEnd = idx.length - idx.length % 3;
        for (int t = 0; t < triEnd; t += 3) {
            for (int k = 0; k < 3; k++) {
                int corner = flip && k != 0 ? 3 - k : k;
                int v = idx[t + corner];
                if (v < 0 || v >= vertexCount) {
                    v = 0;
                }
                int p3 = v * 3;
                float px = pos[p3], py = pos[p3 + 1], pz = pos[p3 + 2];
                float x = m00 * px + m10 * py + m20 * pz + m30;
                float y = m01 * px + m11 * py + m21 * pz + m31;
                float z = m02 * px + m12 * py + m22 * pz + m32;

                int cr = fr, cg = fg, cb = fb, ca = fa;
                if (hasCol) {
                    int c4 = v * 4;
                    cr = toByte(r * col[c4]);
                    cg = toByte(g * col[c4 + 1]);
                    cb = toByte(b * col[c4 + 2]);
                    ca = toByte(a * col[c4 + 3]);
                }
                float u = 0f, w = 0f;
                if (hasUv) {
                    u = uv[v * 2];
                    w = uv[v * 2 + 1];
                }
                float ox = nrm[p3], oy = nrm[p3 + 1], oz = nrm[p3 + 2];
                float nx = n00 * ox + n10 * oy + n20 * oz;
                float ny = n01 * ox + n11 * oy + n21 * oz;
                float nz = n02 * ox + n12 * oy + n22 * oz;
                float len2 = nx * nx + ny * ny + nz * nz;
                if (len2 > 1e-20f && Float.isFinite(len2)) {
                    float inv = (float) (1.0 / Math.sqrt(len2));
                    nx *= inv;
                    ny *= inv;
                    nz *= inv;
                } else {
                    nx = 0f;
                    ny = 1f;
                    nz = 0f;
                }
                vc.addVertex(x, y, z)
                        .setColor(cr, cg, cb, ca)
                        .setUv(u, w)
                        .setOverlay(overlay)
                        .setLight(light)
                        .setNormal(nx, ny, nz);
                emitted++;
            }
        }
        return emitted;
    }

    static int toByte(float f) {
        if (!(f > 0f)) {
            return 0;
        }
        if (f >= 1f) {
            return 255;
        }
        return (int) (f * 255f + 0.5f);
    }
}
