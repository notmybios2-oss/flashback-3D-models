package com.flashbackgltf.core.asset;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * Bounds-checked accessor decoding (bufferViews, interleaving, normalization, sparse substitution).
 * Every out-of-range read is reported as {@link GltfLoadException}.
 */
final class AccessorReader {

    static final int BYTE = 5120;
    static final int UNSIGNED_BYTE = 5121;
    static final int SHORT = 5122;
    static final int UNSIGNED_SHORT = 5123;
    static final int UNSIGNED_INT = 5125;
    static final int FLOAT = 5126;

    /** Upper bound on decoded scalar components per accessor (guards absurd counts). */
    static final long MAX_COMPONENTS = 1L << 28;

    /** Resolved accessor header. */
    record Info(int index, String type, int componentType, int count, boolean normalized, int cols, int rows) {
        int components() {
            return cols * rows;
        }
    }

    private record View(ByteSlice data, int byteStride) {
    }

    private final JsonArray accessors;
    private final JsonArray bufferViews;
    private final List<ByteSlice> buffers;

    AccessorReader(JsonArray accessors, JsonArray bufferViews, List<ByteSlice> buffers) {
        this.accessors = accessors;
        this.bufferViews = bufferViews;
        this.buffers = buffers;
    }

    static int componentSize(int ct) throws GltfLoadException {
        return switch (ct) {
            case BYTE, UNSIGNED_BYTE -> 1;
            case SHORT, UNSIGNED_SHORT -> 2;
            case UNSIGNED_INT, FLOAT -> 4;
            default -> throw new GltfLoadException("unsupported componentType " + ct);
        };
    }

    Info info(int index) throws GltfLoadException {
        JsonObject a = JsonUtil.objectAt(accessors, index, "accessor");
        int ct = JsonUtil.reqInt(a, "componentType");
        componentSize(ct);
        String type = JsonUtil.optString(a, "type", null);
        if (type == null) {
            throw new GltfLoadException("accessor " + index + " has no type");
        }
        int cols;
        int rows;
        switch (type) {
            case "SCALAR" -> { cols = 1; rows = 1; }
            case "VEC2" -> { cols = 1; rows = 2; }
            case "VEC3" -> { cols = 1; rows = 3; }
            case "VEC4" -> { cols = 1; rows = 4; }
            case "MAT2" -> { cols = 2; rows = 2; }
            case "MAT3" -> { cols = 3; rows = 3; }
            case "MAT4" -> { cols = 4; rows = 4; }
            default -> throw new GltfLoadException("accessor " + index + " has unsupported type " + type);
        }
        int count = JsonUtil.reqInt(a, "count");
        if (count < 0 || (long) count * cols * rows > MAX_COMPONENTS) {
            throw new GltfLoadException("accessor " + index + " has invalid count " + count);
        }
        boolean normalized = JsonUtil.optBool(a, "normalized", false);
        return new Info(index, type, ct, count, normalized, cols, rows);
    }

    private View view(int bvIndex) throws GltfLoadException {
        JsonObject bv = JsonUtil.objectAt(bufferViews, bvIndex, "bufferView");
        int bufIndex = JsonUtil.reqInt(bv, "buffer");
        if (bufIndex < 0 || bufIndex >= buffers.size()) {
            throw new GltfLoadException("bufferView " + bvIndex + " references missing buffer " + bufIndex);
        }
        ByteSlice buf = buffers.get(bufIndex);
        int off = JsonUtil.optInt(bv, "byteOffset", 0);
        int len = JsonUtil.reqInt(bv, "byteLength");
        if (off < 0 || len < 0 || (long) off + len > buf.length()) {
            throw new GltfLoadException("bufferView " + bvIndex + " [" + off + ", +" + len + ") exceeds buffer "
                    + bufIndex + " length " + buf.length());
        }
        int stride = JsonUtil.optInt(bv, "byteStride", 0);
        if (stride != 0 && (stride < 4 || stride > 252)) {
            throw new GltfLoadException("bufferView " + bvIndex + " has invalid byteStride " + stride);
        }
        return new View(new ByteSlice(buf.array(), buf.offset() + off, len), stride);
    }

    /** Raw bytes of a bufferView (copy), used for embedded images. */
    byte[] bufferViewBytes(int bvIndex) throws GltfLoadException {
        View v = view(bvIndex);
        return v.data().copy(0, v.data().length());
    }

    private static double readComponent(ByteBuffer bb, int pos, int ct) {
        return switch (ct) {
            case BYTE -> bb.get(pos);
            case UNSIGNED_BYTE -> bb.get(pos) & 0xFF;
            case SHORT -> bb.getShort(pos);
            case UNSIGNED_SHORT -> bb.getShort(pos) & 0xFFFF;
            case UNSIGNED_INT -> bb.getInt(pos) & 0xFFFFFFFFL;
            default -> bb.getFloat(pos);
        };
    }

    static float normalize(double raw, int ct) {
        return switch (ct) {
            case BYTE -> (float) Math.max(raw / 127.0, -1.0);
            case UNSIGNED_BYTE -> (float) (raw / 255.0);
            case SHORT -> (float) Math.max(raw / 32767.0, -1.0);
            case UNSIGNED_SHORT -> (float) (raw / 65535.0);
            case UNSIGNED_INT -> (float) (raw / 4294967295.0);
            default -> (float) raw;
        };
    }

    private static int columnStride(Info info, int compSize) {
        int raw = info.rows() * compSize;
        return info.cols() > 1 ? (raw + 3) & ~3 : raw;
    }

    /** Decodes all components as raw numbers (no normalization), sparse applied. Length count * components. */
    double[] readRaw(int index) throws GltfLoadException {
        Info info = info(index);
        JsonObject a = JsonUtil.objectAt(accessors, index, "accessor");
        int n = info.components();
        int count = info.count();
        int compSize = componentSize(info.componentType());
        int colStride = columnStride(info, compSize);
        int elemSize = info.cols() * colStride;
        double[] out = new double[count * n];

        if (JsonUtil.has(a, "bufferView")) {
            View v = view(JsonUtil.reqInt(a, "bufferView"));
            int byteOffset = JsonUtil.optInt(a, "byteOffset", 0);
            if (byteOffset < 0) {
                throw new GltfLoadException("accessor " + index + " has negative byteOffset");
            }
            int stride = v.byteStride() != 0 ? v.byteStride() : elemSize;
            if (v.byteStride() != 0 && v.byteStride() < elemSize && count > 1) {
                throw new GltfLoadException("accessor " + index + " element size " + elemSize
                        + " exceeds byteStride " + v.byteStride());
            }
            if (count > 0) {
                long end = byteOffset + (long) stride * (count - 1) + elemSize;
                if (end > v.data().length()) {
                    throw new GltfLoadException("accessor " + index + " reads " + end + " bytes but bufferView has "
                            + v.data().length());
                }
            }
            readElements(v.data(), byteOffset, stride, count, info, compSize, colStride, out, null);
        }

        JsonObject sparse = JsonUtil.optObject(a, "sparse");
        if (sparse != null) {
            applySparse(index, sparse, info, compSize, colStride, elemSize, out);
        }
        return out;
    }

    private static void readElements(ByteSlice data, int byteOffset, int stride, int count, Info info, int compSize,
            int colStride, double[] out, int[] targetElements) {
        ByteBuffer bb = ByteBuffer.wrap(data.array()).order(ByteOrder.LITTLE_ENDIAN);
        int n = info.components();
        int rows = info.rows();
        int ct = info.componentType();
        for (int i = 0; i < count; i++) {
            int base = data.offset() + byteOffset + i * stride;
            int dst = (targetElements == null ? i : targetElements[i]) * n;
            for (int c = 0; c < info.cols(); c++) {
                for (int r = 0; r < rows; r++) {
                    out[dst + c * rows + r] = readComponent(bb, base + c * colStride + r * compSize, ct);
                }
            }
        }
    }

    private void applySparse(int index, JsonObject sparse, Info info, int compSize, int colStride, int elemSize,
            double[] out) throws GltfLoadException {
        int sc = JsonUtil.reqInt(sparse, "count");
        if (sc < 0 || sc > info.count()) {
            throw new GltfLoadException("accessor " + index + " sparse count " + sc + " out of range");
        }
        JsonObject idx = JsonUtil.optObject(sparse, "indices");
        JsonObject val = JsonUtil.optObject(sparse, "values");
        if (idx == null || val == null) {
            throw new GltfLoadException("accessor " + index + " sparse block lacks indices/values");
        }
        int ict = JsonUtil.reqInt(idx, "componentType");
        if (ict != UNSIGNED_BYTE && ict != UNSIGNED_SHORT && ict != UNSIGNED_INT) {
            throw new GltfLoadException("accessor " + index + " sparse indices componentType " + ict);
        }
        int isz = componentSize(ict);
        View iv = view(JsonUtil.reqInt(idx, "bufferView"));
        int ioff = JsonUtil.optInt(idx, "byteOffset", 0);
        if (ioff < 0 || ioff + (long) sc * isz > iv.data().length()) {
            throw new GltfLoadException("accessor " + index + " sparse indices exceed their bufferView");
        }
        View vv = view(JsonUtil.reqInt(val, "bufferView"));
        int voff = JsonUtil.optInt(val, "byteOffset", 0);
        if (voff < 0 || voff + (long) sc * elemSize > vv.data().length()) {
            throw new GltfLoadException("accessor " + index + " sparse values exceed their bufferView");
        }
        ByteBuffer bb = ByteBuffer.wrap(iv.data().array()).order(ByteOrder.LITTLE_ENDIAN);
        int[] targets = new int[sc];
        for (int k = 0; k < sc; k++) {
            long t = (long) readComponent(bb, iv.data().offset() + ioff + k * isz, ict);
            if (t >= info.count()) {
                throw new GltfLoadException("accessor " + index + " sparse index " + t + " >= count " + info.count());
            }
            targets[k] = (int) t;
        }
        readElements(vv.data(), voff, elemSize, sc, info, compSize, colStride, out, targets);
    }

    /**
     * Reads floats. Integer components are normalized when the accessor says so or when
     * {@code forceNormalize} (attributes whose spec mandates normalization: colors, weights, rotations).
     */
    float[] readFloats(int index, boolean forceNormalize) throws GltfLoadException {
        Info info = info(index);
        double[] raw = readRaw(index);
        boolean norm = info.componentType() != FLOAT && (info.normalized() || forceNormalize);
        float[] out = new float[raw.length];
        for (int i = 0; i < raw.length; i++) {
            out[i] = norm ? normalize(raw[i], info.componentType()) : (float) raw[i];
        }
        return out;
    }

    /** Reads integer data (indices, joints). Float component types are rejected. */
    int[] readInts(int index) throws GltfLoadException {
        Info info = info(index);
        if (info.componentType() == FLOAT) {
            throw new GltfLoadException("accessor " + index + " must use an integer component type");
        }
        double[] raw = readRaw(index);
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            double d = raw[i];
            if (d < 0 || d > Integer.MAX_VALUE) {
                throw new GltfLoadException("accessor " + index + " integer value " + (long) d + " out of range");
            }
            out[i] = (int) d;
        }
        return out;
    }
}
