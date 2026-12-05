package com.flashbackgltf.core.persistence;

/** Thrown when a sidecar JSON document cannot be written or read (malformed, future schema, non-finite values). */
public class GltfJsonException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public GltfJsonException(String message) {
        super(message);
    }

    public GltfJsonException(String message, Throwable cause) {
        super(message, cause);
    }
}
