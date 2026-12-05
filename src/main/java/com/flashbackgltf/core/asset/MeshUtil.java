package com.flashbackgltf.core.asset;

/** Pure geometry helpers: topology conversion and normal generation. */
final class MeshUtil {

    static final int MODE_TRIANGLES = 4;
    static final int MODE_TRIANGLE_STRIP = 5;
    static final int MODE_TRIANGLE_FAN = 6;

    private MeshUtil() {
    }

    static int[] sequential(int count) {
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            out[i] = i;
        }
        return out;
    }

    /**
     * Converts an index stream of the given mode to a triangle list. Strips follow the glTF winding rule
     * (p_i = v_i, v_{i+1+i%2}, v_{i+2-i%2}); fans use (v_{i+1}, v_{i+2}, v_0). Degenerate strip/fan
     * triangles (repeated index) are dropped. Trailing indices of an incomplete triangle list are ignored.
     */
    static int[] toTriangleList(int mode, int[] idx) {
        switch (mode) {
            case MODE_TRIANGLES: {
                int t = idx.length / 3;
                if (t * 3 == idx.length) {
                    return idx;
                }
                return java.util.Arrays.copyOf(idx, t * 3);
            }
            case MODE_TRIANGLE_STRIP: {
                int n = Math.max(0, idx.length - 2);
                int[] out = new int[n * 3];
                int k = 0;
                for (int i = 0; i < n; i++) {
                    int a = idx[i];
                    int b = idx[i + 1 + (i % 2)];
                    int c = idx[i + 2 - (i % 2)];
                    if (a == b || b == c || a == c) {
                        continue;
                    }
                    out[k++] = a;
                    out[k++] = b;
                    out[k++] = c;
                }
                return java.util.Arrays.copyOf(out, k);
            }
            case MODE_TRIANGLE_FAN: {
                int n = Math.max(0, idx.length - 2);
                int[] out = new int[n * 3];
                int k = 0;
                for (int i = 0; i < n; i++) {
                    int a = idx[i + 1];
                    int b = idx[i + 2];
                    int c = idx[0];
                    if (a == b || b == c || a == c) {
                        continue;
                    }
                    out[k++] = a;
                    out[k++] = b;
                    out[k++] = c;
                }
                return java.util.Arrays.copyOf(out, k);
            }
            default:
                throw new IllegalArgumentException("not a triangle mode: " + mode);
        }
    }

    /** Area-weighted (unnormalized cross product sum) smooth vertex normals; zero for isolated vertices. */
    static float[] accumulateFaceNormals(float[] pos, int[] tris) {
        float[] acc = new float[pos.length];
        for (int t = 0; t + 2 < tris.length; t += 3) {
            int a = tris[t] * 3;
            int b = tris[t + 1] * 3;
            int c = tris[t + 2] * 3;
            float e1x = pos[b] - pos[a], e1y = pos[b + 1] - pos[a + 1], e1z = pos[b + 2] - pos[a + 2];
            float e2x = pos[c] - pos[a], e2y = pos[c + 1] - pos[a + 1], e2z = pos[c + 2] - pos[a + 2];
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            if (!Float.isFinite(nx) || !Float.isFinite(ny) || !Float.isFinite(nz)) {
                continue;
            }
            for (int v : new int[] {a, b, c}) {
                acc[v] += nx;
                acc[v + 1] += ny;
                acc[v + 2] += nz;
            }
        }
        return acc;
    }

    private static boolean normalizeInto(float[] src, int i, float[] dst) {
        double x = src[i], y = src[i + 1], z = src[i + 2];
        double len = Math.sqrt(x * x + y * y + z * z);
        if (!(len > 1e-20) || !Double.isFinite(len)) {
            return false;
        }
        dst[i] = (float) (x / len);
        dst[i + 1] = (float) (y / len);
        dst[i + 2] = (float) (z / len);
        return true;
    }

    /**
     * Returns unit normals for every vertex. Valid authored normals are kept (re-normalized); missing,
     * zero-length or non-finite ones are replaced by area-weighted smooth normals, and vertices without
     * any usable face get (0, 1, 0).
     */
    static float[] finalizeNormals(float[] authored, float[] pos, int[] tris) {
        int n = pos.length / 3;
        float[] out = new float[n * 3];
        float[] smooth = null;
        for (int v = 0; v < n; v++) {
            int i = v * 3;
            if (authored != null && normalizeInto(authored, i, out)) {
                continue;
            }
            if (smooth == null) {
                smooth = accumulateFaceNormals(pos, tris);
            }
            if (!normalizeInto(smooth, i, out)) {
                out[i] = 0f;
                out[i + 1] = 1f;
                out[i + 2] = 0f;
            }
        }
        return out;
    }
}
