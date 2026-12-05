package com.flashbackgltf.core.asset;

import java.util.Arrays;

/** Parsed GLB container: JSON chunk bytes and the optional BIN chunk. */
record GlbContainer(byte[] json, ByteSlice bin) {

    static final int MAGIC = 0x46546C67;
    static final int CHUNK_JSON = 0x4E4F534A;
    static final int CHUNK_BIN = 0x004E4942;

    static boolean looksLikeGlb(byte[] d) {
        return d != null && d.length >= 4 && readInt(d, 0) == MAGIC;
    }

    static int readInt(byte[] d, int off) {
        return (d[off] & 0xFF) | (d[off + 1] & 0xFF) << 8 | (d[off + 2] & 0xFF) << 16 | (d[off + 3] & 0xFF) << 24;
    }

    static GlbContainer parse(byte[] d, String sourceName) throws GltfLoadException {
        if (d == null || d.length < 12) {
            throw new GltfLoadException(sourceName + ": truncated GLB header");
        }
        if (readInt(d, 0) != MAGIC) {
            throw new GltfLoadException(sourceName + ": bad GLB magic 0x" + Integer.toHexString(readInt(d, 0)));
        }
        int version = readInt(d, 4);
        if (version != 2) {
            throw new GltfLoadException(sourceName + ": unsupported GLB container version " + version);
        }
        long total = readInt(d, 8) & 0xFFFFFFFFL;
        if (total < 20) {
            throw new GltfLoadException(sourceName + ": GLB length " + total + " too small");
        }
        if (total > d.length) {
            throw new GltfLoadException(sourceName + ": truncated GLB (header says " + total + " bytes, got "
                    + d.length + ")");
        }
        long off = 12;
        byte[] json = null;
        ByteSlice bin = null;
        boolean first = true;
        while (off + 8 <= total) {
            long len = readInt(d, (int) off) & 0xFFFFFFFFL;
            int type = readInt(d, (int) off + 4);
            long start = off + 8;
            if (start + len > total) {
                throw new GltfLoadException(sourceName + ": truncated GLB chunk 0x" + Integer.toHexString(type)
                        + " (needs " + len + " bytes at " + start + ", container has " + total + ")");
            }
            if (first) {
                if (type != CHUNK_JSON) {
                    throw new GltfLoadException(sourceName + ": first GLB chunk is not JSON");
                }
                json = Arrays.copyOfRange(d, (int) start, (int) (start + len));
                first = false;
            } else if (type == CHUNK_BIN && bin == null) {
                bin = new ByteSlice(d, (int) start, (int) len);
            }
            off = start + ((len + 3) & ~3L);
        }
        if (json == null) {
            throw new GltfLoadException(sourceName + ": GLB has no JSON chunk");
        }
        if (off < total) {
            throw new GltfLoadException(sourceName + ": truncated GLB chunk header at " + off);
        }
        return new GlbContainer(json, bin);
    }
}
