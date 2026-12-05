package com.flashbackgltf.core.asset;

/** Thrown for any malformed, unsupported or unsafe glTF input. */
public class GltfLoadException extends Exception {
    private static final long serialVersionUID = 1L;

    public GltfLoadException(String message) { super(message); }
    public GltfLoadException(String message, Throwable cause) { super(message, cause); }
}
