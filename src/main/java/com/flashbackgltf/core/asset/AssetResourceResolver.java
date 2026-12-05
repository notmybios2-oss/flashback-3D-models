package com.flashbackgltf.core.asset;

/**
 * Resolves glTF URIs (relative to the main .gltf/.glb entry) to bytes. Implementations MUST reject
 * any URI that escapes the asset root (path traversal) with {@link GltfLoadException}.
 * {@code data:} URIs are decoded by the loader and never reach a resolver.
 */
public interface AssetResourceResolver {

    /** Human readable source description, used in error messages. */
    String describe();

    /** Reads the resource at {@code relativeUri} (already percent-decoded by the caller is NOT assumed). */
    byte[] read(String relativeUri) throws GltfLoadException;
}
