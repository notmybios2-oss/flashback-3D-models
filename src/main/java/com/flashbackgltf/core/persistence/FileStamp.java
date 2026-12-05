package com.flashbackgltf.core.persistence;

/** Cheap file identity snapshot used for hot-reload polling. */
public record FileStamp(long lastModifiedMillis, long size, boolean exists) {
    public static final FileStamp MISSING = new FileStamp(0L, -1L, false);
}
