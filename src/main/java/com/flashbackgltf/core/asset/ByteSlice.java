package com.flashbackgltf.core.asset;

import java.util.Arrays;

/** A read-only window into a byte array (avoids copying the GLB BIN chunk). */
record ByteSlice(byte[] array, int offset, int length) {

    static ByteSlice of(byte[] bytes) {
        return new ByteSlice(bytes, 0, bytes.length);
    }

    byte[] copy(int relOffset, int len) {
        return Arrays.copyOfRange(array, offset + relOffset, offset + relOffset + len);
    }
}
