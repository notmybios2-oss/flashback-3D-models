package com.flashbackgltf.core.asset;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourceResolverTest {

    @TempDir
    Path tmp;

    private static GlbBuilder triangle() {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        b.addMesh("t", Map.of("POSITION", pos), -1, -1, -1);
        return b;
    }

    @Test
    void directoryResolverLoadsPercentEncodedExternalBuffer() throws Exception {
        Path root = Files.createDirectories(tmp.resolve("model"));
        GlbBuilder b = triangle();
        Files.write(root.resolve("scene name.bin"), b.binary());
        Files.write(root.resolve("scene.gltf"), b.buildGltfJson("scene%20name.bin"));
        GltfAsset a = GltfLoader.load(root.resolve("scene.gltf"));
        assertEquals(3, a.totalVertexCount());
        assertEquals("scene.gltf", a.sourceName());
    }

    @Test
    void directoryResolverRejectsTraversal() throws Exception {
        Path root = Files.createDirectories(tmp.resolve("root"));
        GlbBuilder b = triangle();
        Files.write(tmp.resolve("outside.bin"), b.binary()); // exists, but outside the root
        Files.write(root.resolve("evil.gltf"), b.buildGltfJson("../outside.bin"));
        GltfLoadException e = assertThrows(GltfLoadException.class, () -> GltfLoader.load(root.resolve("evil.gltf")));
        assertTrue(e.getMessage().contains("escapes"), e.getMessage());

        DirectoryResourceResolver r = new DirectoryResourceResolver(root);
        for (String uri : new String[] {"../outside.bin", "..%2Foutside.bin", "%2e%2e/outside.bin",
                "sub/../../outside.bin", "..\\outside.bin", "/etc/passwd", "C:/Windows/win.ini",
                "C:outside.bin", "file:///c:/x.bin", "\\\\server\\share\\x.bin", tmp.resolve("outside.bin").toString()}) {
            assertThrows(GltfLoadException.class, () -> r.read(uri), uri);
        }
        Files.write(root.resolve("ok.bin"), new byte[] {1, 2});
        assertArrayEquals(new byte[] {1, 2}, r.read("./sub/../ok.bin"));
        assertThrows(GltfLoadException.class, () -> r.read("missing.bin"));
    }

    @Test
    void directoryResolverRejectsSymlinkEscapeWhenSupported() throws Exception {
        Path root = Files.createDirectories(tmp.resolve("linkroot"));
        Path outside = Files.write(tmp.resolve("secret.bin"), new byte[] {9});
        Path link = root.resolve("link.bin");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            return; // symlinks need privileges on Windows; the lexical check is covered elsewhere
        }
        assertThrows(GltfLoadException.class, () -> new DirectoryResourceResolver(root).read("link.bin"));
    }

    private Path writeZip(String name, Map<String, byte[]> entries) throws IOException {
        Path zip = tmp.resolve(name);
        try (OutputStream os = Files.newOutputStream(zip); ZipOutputStream zos = new ZipOutputStream(os)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return zip;
    }

    @Test
    void zipResolverResolvesRelativeToEntryDirAndRejectsEscapes() throws Exception {
        Path zip = writeZip("z.zip", Map.of(
                "a/b/model.gltf", "{}".getBytes(StandardCharsets.UTF_8),
                "a/tex/t.png", new byte[] {1},
                "a/b/x y.bin", new byte[] {2},
                "top.bin", new byte[] {3}));
        try (ZipFile zf = new ZipFile(zip.toFile()); ZipResourceResolver r = new ZipResourceResolver(zf, "a/b")) {
            assertArrayEquals(new byte[] {1}, r.read("../tex/t.png"));
            assertArrayEquals(new byte[] {2}, r.read("x%20y.bin"));
            assertArrayEquals(new byte[] {3}, r.read("../../top.bin"));
            assertEquals("a/tex/t.png", r.resolve(".\\..\\tex\\t.png"));
            for (String uri : new String[] {"../../../x", "/top.bin", "C:/top.bin", "file:top.bin",
                    "%2e%2e/%2e%2e/%2e%2e/x"}) {
                assertThrows(GltfLoadException.class, () -> r.read(uri), uri);
            }
            assertThrows(GltfLoadException.class, () -> r.read("X Y.bin"), "case-sensitive lookup");
        }
        try (ZipResourceResolver root = new ZipResourceResolver(zip, "")) {
            assertThrows(GltfLoadException.class, () -> root.read("../x"));
            assertThrows(GltfLoadException.class, () -> root.read("/a/tex/t.png"));
            assertArrayEquals(new byte[] {3}, root.read("top.bin"));
        }
    }

    @Test
    void loadFromZipEntrySelection() throws Exception {
        byte[] glb = triangle().build();
        Path one = writeZip("one.zip", Map.of("__MACOSX/m/._a.glb", new byte[] {0}, "m/a.glb", glb,
                "m/a.gltf", new byte[] {0}));
        assertEquals(3, GltfLoader.loadFromZip(one, null).totalVertexCount(), "single .glb preferred");
        Path two = writeZip("two.zip", Map.of("a.glb", glb, "b.glb", glb));
        GltfLoadException e = assertThrows(GltfLoadException.class, () -> GltfLoader.loadFromZip(two, null));
        assertTrue(e.getMessage().contains("a.glb") && e.getMessage().contains("b.glb"), e.getMessage());
        assertEquals(3, GltfLoader.loadFromZip(two, "b.glb").totalVertexCount());
        Path none = writeZip("none.zip", Map.of("readme.txt", new byte[] {0}));
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadFromZip(none, null));
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadFromZip(two, "missing.glb"));
    }

    @Test
    void uriUtilPercentDecoding() throws Exception {
        assertEquals("a b/c+d", UriUtil.percentDecode("a%20b/c+d"));
        assertEquals("\u00e9", UriUtil.percentDecode("%C3%A9"));
        assertThrows(GltfLoadException.class, () -> UriUtil.percentDecode("bad%2"));
        assertThrows(GltfLoadException.class, () -> UriUtil.percentDecode("bad%zz"));
        assertEquals("tex/a.png", UriUtil.resolveRelative("", "tex/a.png?x=1#frag"));
    }
}
