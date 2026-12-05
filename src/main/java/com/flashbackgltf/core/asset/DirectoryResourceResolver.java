package com.flashbackgltf.core.asset;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * Resolves glTF URIs against a directory on disk. URIs are percent-decoded, normalized and must stay
 * inside {@code root}: "..", absolute paths, drive letters, schemes and symlinks escaping the root are
 * rejected with {@link GltfLoadException}.
 */
public final class DirectoryResourceResolver implements AssetResourceResolver {

    /** Hard cap for a single external resource (buffers / images). */
    static final long MAX_RESOURCE_BYTES = 1L << 30;

    private final Path root;

    public DirectoryResourceResolver(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    @Override
    public String describe() {
        return root.toString();
    }

    /** Resolves and validates {@code relativeUri} without reading it. */
    public Path resolve(String relativeUri) throws GltfLoadException {
        String rel = UriUtil.resolveRelative("", relativeUri);
        Path p;
        try {
            p = root.resolve(rel).normalize();
        } catch (InvalidPathException e) {
            throw new GltfLoadException("invalid path in URI '" + relativeUri + "'", e);
        }
        if (!p.startsWith(root) || p.equals(root)) {
            throw new GltfLoadException("URI escapes asset root " + root + ": '" + relativeUri + "'");
        }
        return p;
    }

    @Override
    public byte[] read(String relativeUri) throws GltfLoadException {
        Path p = resolve(relativeUri);
        if (!Files.isRegularFile(p)) {
            throw new GltfLoadException("resource not found: " + p + " (uri '" + relativeUri + "')");
        }
        try {
            Path realRoot = root.toRealPath();
            Path real = p.toRealPath();
            if (!real.startsWith(realRoot)) {
                throw new GltfLoadException("URI escapes asset root via link: '" + relativeUri + "' -> " + real);
            }
            long size = Files.size(real);
            if (size > MAX_RESOURCE_BYTES) {
                throw new GltfLoadException("resource too large (" + size + " bytes): " + real);
            }
            return Files.readAllBytes(real);
        } catch (IOException e) {
            throw new GltfLoadException("cannot read " + p + ": " + e.getMessage(), e);
        }
    }
}
