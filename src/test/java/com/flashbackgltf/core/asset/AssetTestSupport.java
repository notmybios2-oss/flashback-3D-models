package com.flashbackgltf.core.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.math.Bounds3f;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;

/** Shared helpers for asset tests (repo root, zip extraction, global rest bounds, image headers). */
public final class AssetTestSupport {

    private AssetTestSupport() {
    }

    public static Path repoRoot() {
        String root = System.getProperty("flashbackgltf.repoRoot");
        if (root == null || root.isBlank()) {
            root = System.getProperty("user.dir");
        }
        return Path.of(root).toAbsolutePath().normalize();
    }

    /**
     * True when the optional third-party archives in {@code test_models/} (gitignored, not shipped)
     * are present and not disabled with {@code -Dflashbackgltf.syntheticOnly=true}.
     */
    public static boolean hasTestModel(String name) {
        return !Boolean.getBoolean("flashbackgltf.syntheticOnly")
                && Files.isRegularFile(repoRoot().resolve("test_models").resolve(name));
    }

    /**
     * Path of an optional real archive; the calling test is SKIPPED (JUnit assumption) when the
     * archive is absent, e.g. in a contributor clone or CI. Synthetic fixtures cover the same features.
     */
    public static Path testModel(String name) {
        Path p = repoRoot().resolve("test_models").resolve(name);
        Assumptions.assumeTrue(hasTestModel(name),
                "optional test model not available (test_models/ is local-only): " + p);
        return p;
    }

    /** Extracts every file entry of {@code zip} into {@code dir} (rejecting traversal), returns dir. */
    public static Path extractAll(Path zip, Path dir) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            var en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                Path out = dir.resolve(e.getName()).normalize();
                assertTrue(out.startsWith(dir), "zip entry escapes: " + e.getName());
                Files.createDirectories(out.getParent());
                try (InputStream in = zf.getInputStream(e)) {
                    Files.copy(in, out);
                }
            }
        }
        return dir;
    }

    /** Global rest matrix of a node (parent chain of rest matrices). */
    public static Matrix4f globalRest(GltfAsset a, int node) {
        GltfNode n = a.nodes().get(node);
        Matrix4f m = new Matrix4f(n.restMatrix());
        for (int p = n.parent(); p >= 0; p = a.nodes().get(p).parent()) {
            m = new Matrix4f(a.nodes().get(p).restMatrix()).mul(m);
        }
        return m;
    }

    /** Bounds of all mesh instances transformed by their node global rest matrix. */
    public static Bounds3f sceneRestBounds(GltfAsset a) {
        Bounds3f b = Bounds3f.EMPTY;
        Vector3f v = new Vector3f();
        for (GltfNode n : a.nodes()) {
            if (n.mesh() < 0) continue;
            Matrix4f g = globalRest(a, n.index());
            for (GltfPrimitive p : a.meshes().get(n.mesh()).primitives()) {
                float[] pos = p.positions();
                float[] t = new float[pos.length];
                for (int i = 0; i < pos.length; i += 3) {
                    g.transformPosition(pos[i], pos[i + 1], pos[i + 2], v);
                    t[i] = v.x;
                    t[i + 1] = v.y;
                    t[i + 2] = v.z;
                }
                b = b.union(Bounds3f.ofPositions(t));
            }
        }
        return b;
    }

    /** Asserts finite positions / normals and unit-length normals for every primitive. */
    public static void assertSaneGeometry(GltfAsset a) {
        for (GltfMesh m : a.meshes()) {
            for (GltfPrimitive p : m.primitives()) {
                for (float f : p.positions()) assertTrue(Float.isFinite(f), "non-finite position in " + m.name());
                assertEquals(p.positions().length, p.normals().length);
                float[] n = p.normals();
                for (int i = 0; i < n.length; i += 3) {
                    double len = Math.sqrt(n[i] * n[i] + n[i + 1] * n[i + 1] + n[i + 2] * n[i + 2]);
                    assertTrue(Double.isFinite(len) && Math.abs(len - 1.0) < 1e-3,
                            "normal " + i / 3 + " of " + m.name() + " has length " + len);
                }
                assertEquals(p.vertexCount() * 2, p.texCoords0().length);
                assertEquals(p.vertexCount() * 4, p.colors0().length);
                for (int idx : p.indices()) assertTrue(idx >= 0 && idx < p.vertexCount());
            }
        }
    }

    /** {width, height} from a PNG IHDR or JPEG SOFn marker, or null. */
    public static int[] imageSize(byte[] b) {
        if (b.length >= 24 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[12] == 'I' && b[13] == 'H') {
            return new int[] {be32(b, 16), be32(b, 20)};
        }
        if (b.length >= 4 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            int i = 2;
            while (i + 9 < b.length) {
                if ((b[i] & 0xFF) != 0xFF) return null;
                int marker = b[i + 1] & 0xFF;
                int len = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
                if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                    int h = ((b[i + 5] & 0xFF) << 8) | (b[i + 6] & 0xFF);
                    int w = ((b[i + 7] & 0xFF) << 8) | (b[i + 8] & 0xFF);
                    return new int[] {w, h};
                }
                i += 2 + len;
            }
        }
        return null;
    }

    private static int be32(byte[] b, int o) {
        return (b[o] & 0xFF) << 24 | (b[o + 1] & 0xFF) << 16 | (b[o + 2] & 0xFF) << 8 | (b[o + 3] & 0xFF);
    }

    public static boolean isPowerOfTwo(int v) {
        return v > 0 && (v & (v - 1)) == 0;
    }
}
