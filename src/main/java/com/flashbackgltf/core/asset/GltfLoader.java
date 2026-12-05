package com.flashbackgltf.core.asset;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Entry points of the glTF 2.0 / GLB loader.
 *
 * <p>Behaviour summary:
 * <ul>
 *   <li>GLB: magic/version/length and every chunk length are validated; buffer 0 without uri is the BIN chunk.</li>
 *   <li>{@code data:} URIs (buffers and images) are decoded here; all other URIs go to the
 *       {@link AssetResourceResolver}, which percent-decodes them and rejects anything escaping the asset root.</li>
 *   <li>Primitives are always indexed triangle lists: strips (glTF winding rule) and fans are converted,
 *       missing indices are generated, points/lines are skipped; out-of-range indices throw.</li>
 *   <li>Normals are always unit length: missing or zero/NaN normals are replaced by area-weighted smooth
 *       normals, isolated vertices get (0, 1, 0).</li>
 *   <li><b>Primitives without a material have {@code materialIndex == -1}; callers must then use
 *       {@link GltfMaterial#defaultMaterial()}.</b> No synthetic material is appended to
 *       {@link GltfAsset#materials()}.</li>
 *   <li>KHR_materials_pbrSpecularGlossiness is mapped to metallic-roughness only when the material has no
 *       pbrMetallicRoughness.baseColorTexture and a default (absent or 1,1,1,1) baseColorFactor.</li>
 *   <li>Node {@code matrix} is kept verbatim as the rest matrix; TRS is its JOML decomposition.</li>
 *   <li>Animations keep only translation/rotation/scale channels ("weights" is ignored).</li>
 * </ul>
 * Every malformed, truncated or unsafe input results in {@link GltfLoadException}, never in an unchecked
 * exception.
 */
public final class GltfLoader {

    private GltfLoader() {
    }

    /** Loads a binary GLB from memory; external URIs (if any) are resolved by {@code resolver} (may be null). */
    public static GltfAsset loadGlb(byte[] glb, String sourceName, AssetResourceResolver resolver)
            throws GltfLoadException {
        String name = sourceName == null ? "<memory>" : sourceName;
        GlbContainer c = GlbContainer.parse(glb, name);
        return GltfDocumentParser.parse(c.json(), c.bin(), name, resolver);
    }

    /** Loads a .gltf JSON document; buffers/images resolved through {@code resolver}. */
    public static GltfAsset loadGltfJson(byte[] json, String sourceName, AssetResourceResolver resolver)
            throws GltfLoadException {
        if (GlbContainer.looksLikeGlb(json)) {
            return loadGlb(json, sourceName, resolver);
        }
        return GltfDocumentParser.parse(json, null, sourceName, resolver);
    }

    /** Loads a .glb or .gltf file from disk using a DirectoryResourceResolver rooted at its parent. */
    public static GltfAsset load(Path file) throws GltfLoadException {
        Path abs = file.toAbsolutePath().normalize();
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(abs);
        } catch (IOException e) {
            throw new GltfLoadException("cannot read " + abs + ": " + e.getMessage(), e);
        }
        Path parent = abs.getParent() != null ? abs.getParent() : abs;
        AssetResourceResolver resolver = new DirectoryResourceResolver(parent);
        String name = abs.getFileName() != null ? abs.getFileName().toString() : abs.toString();
        return GlbContainer.looksLikeGlb(bytes) ? loadGlb(bytes, name, resolver)
                : GltfDocumentParser.parse(bytes, null, name, resolver);
    }

    /**
     * Loads a model from a .zip. {@code entryName} selects the .glb/.gltf entry; when null the single
     * .glb or .gltf entry is chosen (prefers .glb; ambiguous archives throw).
     */
    public static GltfAsset loadFromZip(Path zip, String entryName) throws GltfLoadException {
        try (ZipFile zf = ZipResourceResolver.openZip(zip)) {
            Map<String, ZipEntry> entries = ZipResourceResolver.indexEntries(zf);
            String chosen = entryName != null ? ZipResourceResolver.normalizeEntryName(entryName)
                    : chooseModelEntry(entries.keySet(), zip);
            ZipEntry entry = entries.get(chosen);
            if (entry == null) {
                throw new GltfLoadException("entry '" + chosen + "' not found in " + zip);
            }
            int slash = chosen.lastIndexOf('/');
            String baseDir = slash >= 0 ? chosen.substring(0, slash) : "";
            ZipResourceResolver resolver = new ZipResourceResolver(zf, baseDir);
            byte[] bytes = ZipResourceResolver.readEntry(zf, entry);
            String name = zip.getFileName() + "!/" + chosen;
            return GlbContainer.looksLikeGlb(bytes) ? loadGlb(bytes, name, resolver)
                    : GltfDocumentParser.parse(bytes, null, name, resolver);
        } catch (IOException e) {
            throw new GltfLoadException("cannot read zip " + zip + ": " + e.getMessage(), e);
        }
    }

    /**
     * Every selectable model entry of a zip ({@code .glb} first, then {@code .gltf}, each in archive
     * order; macOS resource-fork entries skipped). Use the names with {@link #loadFromZip(Path, String)}
     * or as {@code archive.zip!/<entry>} model paths.
     */
    public static List<String> listModelEntries(Path zip) throws GltfLoadException {
        try (ZipFile zf = ZipResourceResolver.openZip(zip)) {
            Map<String, ZipEntry> entries = ZipResourceResolver.indexEntries(zf);
            List<String> glb = new ArrayList<>();
            List<String> gltf = new ArrayList<>();
            splitModelEntries(entries.keySet(), glb, gltf);
            List<String> all = new ArrayList<>(glb);
            all.addAll(gltf);
            return all;
        } catch (IOException e) {
            throw new GltfLoadException("cannot read zip " + zip + ": " + e.getMessage(), e);
        }
    }

    /**
     * True when {@link #loadFromZip(Path, String)} with a null entry would pick a model from these
     * entries without ambiguity (exactly one .glb, or no .glb and exactly one .gltf).
     */
    public static boolean isUnambiguous(List<String> modelEntries) {
        List<String> glb = new ArrayList<>();
        List<String> gltf = new ArrayList<>();
        splitModelEntries(modelEntries, glb, gltf);
        return glb.size() == 1 || (glb.isEmpty() && gltf.size() == 1);
    }

    private static void splitModelEntries(Iterable<String> names, List<String> glb, List<String> gltf) {
        for (String n : names) {
            if (n.startsWith("__MACOSX/") || n.contains("/__MACOSX/")) {
                continue;
            }
            String file = n.substring(n.lastIndexOf('/') + 1);
            if (file.startsWith("._")) {
                continue;
            }
            String lower = file.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".glb")) {
                glb.add(n);
            } else if (lower.endsWith(".gltf")) {
                gltf.add(n);
            }
        }
    }

    /** Exactly one .glb wins; otherwise exactly one .gltf; otherwise throws listing the candidates. */
    static String chooseModelEntry(Iterable<String> names, Path zip) throws GltfLoadException {
        List<String> glb = new ArrayList<>();
        List<String> gltf = new ArrayList<>();
        splitModelEntries(names, glb, gltf);
        if (glb.size() == 1) {
            return glb.get(0);
        }
        if (glb.isEmpty() && gltf.size() == 1) {
            return gltf.get(0);
        }
        if (glb.isEmpty() && gltf.isEmpty()) {
            throw new GltfLoadException("no .glb or .gltf entry in " + zip);
        }
        List<String> all = new ArrayList<>(glb);
        all.addAll(gltf);
        throw new GltfLoadException("ambiguous model entries in " + zip + ", pass an entry name: " + all);
    }
}
