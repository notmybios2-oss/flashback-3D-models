package com.flashbackgltf.core.asset;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Resolves glTF URIs inside a zip archive, relative to {@code baseDirInZip} (the directory of the
 * .gltf/.glb entry). ".." may walk up inside the archive but never above the zip root; absolute URIs,
 * drive letters and schemes are rejected. Entry names are matched case-sensitively after normalizing
 * backslashes to '/' and stripping leading "/" or "./".
 *
 * <p>When built from a {@link Path} the resolver owns the {@link ZipFile} and {@link #close()} closes it;
 * when built from a caller-supplied {@link ZipFile}, closing the resolver is a no-op.
 */
public final class ZipResourceResolver implements AssetResourceResolver, AutoCloseable {

    private final ZipFile zip;
    private final boolean ownsZip;
    private final String baseDir;
    private final Map<String, ZipEntry> entries;

    public ZipResourceResolver(ZipFile zip, String baseDirInZip) throws GltfLoadException {
        this(zip, false, baseDirInZip);
    }

    public ZipResourceResolver(Path zipPath, String baseDirInZip) throws GltfLoadException {
        this(openZip(zipPath), true, baseDirInZip);
    }

    private ZipResourceResolver(ZipFile zip, boolean ownsZip, String baseDirInZip) throws GltfLoadException {
        this.zip = zip;
        this.ownsZip = ownsZip;
        this.entries = indexEntries(zip);
        String base = baseDirInZip == null ? "" : normalizeEntryName(baseDirInZip);
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        for (String s : base.split("/")) {
            if (s.equals("..") || s.contains(":")) {
                if (ownsZip) closeQuietly(zip);
                throw new GltfLoadException("invalid base directory in zip: '" + baseDirInZip + "'");
            }
        }
        this.baseDir = base;
    }

    static ZipFile openZip(Path zipPath) throws GltfLoadException {
        try {
            return new ZipFile(zipPath.toFile());
        } catch (ZipException e) {
            try {
                // Legacy archives without the UTF-8 flag and non-UTF-8 names.
                return new ZipFile(zipPath.toFile(), Charset.forName("IBM437"));
            } catch (IOException e2) {
                throw new GltfLoadException("cannot open zip " + zipPath + ": " + e.getMessage(), e);
            }
        } catch (IOException e) {
            throw new GltfLoadException("cannot open zip " + zipPath + ": " + e.getMessage(), e);
        }
    }

    private static void closeQuietly(ZipFile z) {
        try {
            z.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }

    /** Normalizes a zip entry name: '\' to '/', leading "/" and "./" stripped. */
    static String normalizeEntryName(String name) {
        String n = name.replace('\\', '/');
        while (n.startsWith("/") || n.startsWith("./")) {
            n = n.startsWith("/") ? n.substring(1) : n.substring(2);
        }
        return n;
    }

    /** File entries keyed by normalized name (first occurrence wins), in archive order. */
    static Map<String, ZipEntry> indexEntries(ZipFile zip) {
        Map<String, ZipEntry> map = new LinkedHashMap<>();
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.isDirectory()) {
                continue;
            }
            String n = normalizeEntryName(e.getName());
            if (n.isEmpty() || n.endsWith("/")) {
                continue;
            }
            map.putIfAbsent(n, e);
        }
        return map;
    }

    /** Normalized file entry names (unmodifiable). */
    public List<String> entryNames() {
        return Collections.unmodifiableList(new ArrayList<>(entries.keySet()));
    }

    @Override
    public String describe() {
        return zip.getName() + (baseDir.isEmpty() ? "" : "!/" + baseDir);
    }

    /** Resolves {@code relativeUri} to a normalized entry name without reading it. */
    public String resolve(String relativeUri) throws GltfLoadException {
        return UriUtil.resolveRelative(baseDir, relativeUri);
    }

    @Override
    public byte[] read(String relativeUri) throws GltfLoadException {
        return readEntry(resolve(relativeUri));
    }

    /** Reads an entry by its normalized name (no URI decoding). */
    public byte[] readEntry(String normalizedName) throws GltfLoadException {
        ZipEntry e = entries.get(normalizedName);
        if (e == null) {
            throw new GltfLoadException("entry not found in " + zip.getName() + ": '" + normalizedName + "'");
        }
        return readEntry(zip, e);
    }

    static byte[] readEntry(ZipFile zip, ZipEntry e) throws GltfLoadException {
        long max = DirectoryResourceResolver.MAX_RESOURCE_BYTES;
        if (e.getSize() > max) {
            throw new GltfLoadException("zip entry too large: " + e.getName());
        }
        try (InputStream in = zip.getInputStream(e)) {
            byte[] data = in.readNBytes((int) max + 1);
            if (data.length > max) {
                throw new GltfLoadException("zip entry too large: " + e.getName());
            }
            return data;
        } catch (IOException ex) {
            throw new GltfLoadException("cannot read zip entry " + e.getName() + ": " + ex.getMessage(), ex);
        }
    }

    @Override
    public void close() {
        if (ownsZip) {
            closeQuietly(zip);
        }
    }
}
