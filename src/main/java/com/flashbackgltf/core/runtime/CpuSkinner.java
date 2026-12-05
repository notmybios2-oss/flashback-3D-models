package com.flashbackgltf.core.runtime;

import com.flashbackgltf.core.asset.GltfPrimitive;
import com.flashbackgltf.core.asset.GltfSkin;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Allocation-free CPU linear-blend skinning and rigid primitive transformation.
 *
 * <p>Outputs are in model root space. Per the glTF spec, the skinned mesh node's own transform is
 * ignored: {@code jointMatrix[j] = nodeGlobal[joints[j]] * inverseBindMatrix[j]}.
 */
public final class CpuSkinner {

    private static final float DEGENERATE_LEN2 = 1e-24f;

    private CpuSkinner() {
    }

    /**
     * Computes joint matrices for a skin. Missing / out-of-range joints and missing inverse bind
     * matrices fall back to identity.
     *
     * @param dest preallocated array with length >= skin.joints().length
     */
    public static void computeJointMatrices(GltfSkin skin, Matrix4f[] nodeGlobals, Matrix4f[] dest) {
        int[] joints = skin.joints();
        Matrix4f[] ibms = skin.inverseBindMatrices();
        for (int j = 0; j < joints.length; j++) {
            int node = joints[j];
            Matrix4f d = dest[j];
            if (node < 0 || node >= nodeGlobals.length) {
                d.identity();
                continue;
            }
            if (ibms != null && j < ibms.length && ibms[j] != null) {
                nodeGlobals[node].mul(ibms[j], d);
            } else {
                d.set(nodeGlobals[node]);
            }
        }
    }

    /**
     * Linear-blend skins one primitive (up to 4 influences per vertex). Positions use the blended
     * affine matrix; normals use the blended matrix's cofactor (inverse-transpose up to scale,
     * sign-corrected by the determinant), normalized, falling back to the source normal when the
     * result is degenerate. Vertices whose usable weights sum to 0 use {@code fallback}.
     */
    public static void skin(GltfPrimitive src, Matrix4f[] jointMatrices, int jointCount, Matrix4f fallback,
            float[] outPositions, float[] outNormals) {
        float[] pos = src.positions();
        float[] nrm = src.normals();
        int[] joints = src.joints0();
        float[] weights = src.weights0();
        int vertexCount = pos.length / 3;
        for (int v = 0; v < vertexCount; v++) {
            float m00 = 0f, m01 = 0f, m02 = 0f;
            float m10 = 0f, m11 = 0f, m12 = 0f;
            float m20 = 0f, m21 = 0f, m22 = 0f;
            float m30 = 0f, m31 = 0f, m32 = 0f;
            float wsum = 0f;
            int base = v * 4;
            for (int k = 0; k < 4; k++) {
                float w = weights[base + k];
                if (w == 0f) continue;
                int j = joints[base + k];
                if (j < 0 || j >= jointCount) continue;
                Matrix4f jm = jointMatrices[j];
                m00 += w * jm.m00(); m01 += w * jm.m01(); m02 += w * jm.m02();
                m10 += w * jm.m10(); m11 += w * jm.m11(); m12 += w * jm.m12();
                m20 += w * jm.m20(); m21 += w * jm.m21(); m22 += w * jm.m22();
                m30 += w * jm.m30(); m31 += w * jm.m31(); m32 += w * jm.m32();
                wsum += w;
            }
            if (!(wsum > 0f)) {
                m00 = fallback.m00(); m01 = fallback.m01(); m02 = fallback.m02();
                m10 = fallback.m10(); m11 = fallback.m11(); m12 = fallback.m12();
                m20 = fallback.m20(); m21 = fallback.m21(); m22 = fallback.m22();
                m30 = fallback.m30(); m31 = fallback.m31(); m32 = fallback.m32();
            }
            int p = v * 3;
            float x = pos[p], y = pos[p + 1], z = pos[p + 2];
            outPositions[p] = m00 * x + m10 * y + m20 * z + m30;
            outPositions[p + 1] = m01 * x + m11 * y + m21 * z + m31;
            outPositions[p + 2] = m02 * x + m12 * y + m22 * z + m32;

            // Linear part A has rows a=(m00,m10,m20), b=(m01,m11,m21), c=(m02,m12,m22).
            // cof(A) rows are b x c, c x a, a x b; (A^-1)^T = cof(A) / det(A).
            float bxcX = m11 * m22 - m21 * m12, bxcY = m21 * m02 - m01 * m22, bxcZ = m01 * m12 - m11 * m02;
            float cxaX = m12 * m20 - m22 * m10, cxaY = m22 * m00 - m02 * m20, cxaZ = m02 * m10 - m12 * m00;
            float axbX = m10 * m21 - m20 * m11, axbY = m20 * m01 - m00 * m21, axbZ = m00 * m11 - m10 * m01;
            float det = m00 * bxcX + m10 * bxcY + m20 * bxcZ;
            float nx = nrm[p], ny = nrm[p + 1], nz = nrm[p + 2];
            float ox = bxcX * nx + bxcY * ny + bxcZ * nz;
            float oy = cxaX * nx + cxaY * ny + cxaZ * nz;
            float oz = axbX * nx + axbY * ny + axbZ * nz;
            if (det < 0f) {
                ox = -ox;
                oy = -oy;
                oz = -oz;
            }
            writeNormal(ox, oy, oz, nx, ny, nz, outNormals, p);
        }
    }

    /**
     * Transforms an unskinned primitive by {@code m} (positions via {@link Matrix4f#transformPosition},
     * so results are bit-identical to JOML) and normals by {@code normalMatrix} (normalized, with
     * source-normal fallback when degenerate).
     */
    public static void transformRigid(GltfPrimitive src, Matrix4f m, Matrix3f normalMatrix, Vector3f scratch,
            float[] outPositions, float[] outNormals) {
        float[] pos = src.positions();
        float[] nrm = src.normals();
        int n = pos.length;
        for (int p = 0; p + 2 < n; p += 3) {
            m.transformPosition(pos[p], pos[p + 1], pos[p + 2], scratch);
            outPositions[p] = scratch.x;
            outPositions[p + 1] = scratch.y;
            outPositions[p + 2] = scratch.z;
            float nx = nrm[p], ny = nrm[p + 1], nz = nrm[p + 2];
            normalMatrix.transform(nx, ny, nz, scratch);
            writeNormal(scratch.x, scratch.y, scratch.z, nx, ny, nz, outNormals, p);
        }
    }

    private static void writeNormal(float ox, float oy, float oz, float nx, float ny, float nz,
            float[] out, int p) {
        float len2 = ox * ox + oy * oy + oz * oz;
        if (len2 > DEGENERATE_LEN2 && Float.isFinite(len2)) {
            float inv = (float) (1.0 / Math.sqrt(len2));
            out[p] = ox * inv;
            out[p + 1] = oy * inv;
            out[p + 2] = oz * inv;
            return;
        }
        float sl2 = nx * nx + ny * ny + nz * nz;
        if (sl2 > DEGENERATE_LEN2 && Float.isFinite(sl2)) {
            float inv = (float) (1.0 / Math.sqrt(sl2));
            out[p] = nx * inv;
            out[p + 1] = ny * inv;
            out[p + 2] = nz * inv;
        } else {
            out[p] = 0f;
            out[p + 1] = 1f;
            out[p + 2] = 0f;
        }
    }
}
