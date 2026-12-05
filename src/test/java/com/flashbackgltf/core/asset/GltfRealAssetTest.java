package com.flashbackgltf.core.asset;

import static com.flashbackgltf.core.asset.AssetTestSupport.assertSaneGeometry;
import static com.flashbackgltf.core.asset.AssetTestSupport.extractAll;
import static com.flashbackgltf.core.asset.AssetTestSupport.imageSize;
import static com.flashbackgltf.core.asset.AssetTestSupport.isPowerOfTwo;
import static com.flashbackgltf.core.asset.AssetTestSupport.sceneRestBounds;
import static com.flashbackgltf.core.asset.AssetTestSupport.testModel;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.math.Bounds3f;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Integration tests against the archives in test_models/ (facts recorded in .claude/scratch/m2-asset-facts.md). */
class GltfRealAssetTest {

    static final String CCTV_GLB_ZIP = "weathered-cctv-security-camera-rigged.zip";
    static final String CCTV_GLTF_ZIP = "weathered_cctv_security_camera_rigged.zip";
    static final String SONY_ZIP = "sony-camera-psx-lowpoly.zip";

    @TempDir
    Path tmp;

    private static float[] sortedExtents(Bounds3f b) {
        float[] e = {b.sizeX(), b.sizeY(), b.sizeZ()};
        Arrays.sort(e);
        return e;
    }

    private static void assertCctvGlb(GltfAsset a) {
        assertEquals(1, a.meshes().size());
        assertEquals(5, a.meshes().get(0).primitives().size());
        assertEquals(967, a.totalVertexCount());
        assertEquals(1022, a.totalTriangleCount());
        assertEquals(5, a.materials().size());
        long opaque = a.materials().stream().filter(m -> m.alphaMode() == AlphaMode.OPAQUE).count();
        List<GltfMaterial> blend = a.materials().stream().filter(m -> m.alphaMode() == AlphaMode.BLEND).toList();
        assertEquals(4, opaque);
        assertEquals(1, blend.size());
        // Real name is "M_Glass" (user expectation said "Glass").
        assertEquals("M_Glass", blend.get(0).name());
        assertTrue(blend.get(0).doubleSided());
        assertEquals(13, a.images().size());
        for (GltfImageData img : a.images()) {
            assertTrue(img.isPng(), img.name() + " must carry the PNG signature 89 50 4E 47");
            assertEquals("image/png", img.mimeType());
            assertEquals(new SamplerHints(9729, 9987, SamplerHints.REPEAT, SamplerHints.REPEAT), img.sampler());
        }
        assertEquals(1, a.skins().size());
        GltfSkin skin = a.skins().get(0);
        assertEquals(3, skin.joints().length);
        List<String> jointNames = Arrays.stream(skin.joints()).mapToObj(j -> a.nodes().get(j).name()).toList();
        assertEquals(List.of("b_root", "b_pitch", "b_yaw"), jointNames);
        for (GltfMesh m : a.meshes()) {
            for (GltfPrimitive p : m.primitives()) {
                assertTrue(p.isSkinned());
                for (int v = 0; v < p.vertexCount(); v++) {
                    float s = 0;
                    for (int k = 0; k < 4; k++) s += p.weights0()[v * 4 + k];
                    assertEquals(1f, s, 1e-4f);
                }
            }
        }
        assertEquals(0.1f, a.materials().get(2).normalTexture().scale(), 1e-6f);
        assertSaneGeometry(a);
        float[] ext = sortedExtents(sceneRestBounds(a));
        System.out.println("FACT cctv-glb rest bounds " + sceneRestBounds(a) + " sorted " + Arrays.toString(ext));
        float[] expected = {0.16f, 0.32f, 0.48f};
        for (int i = 0; i < 3; i++) {
            assertEquals(expected[i], ext[i], expected[i] * 0.15f, "sorted extent " + i + " " + Arrays.toString(ext));
        }
    }

    @Test
    void cctvGlbFromZip() throws Exception {
        GltfAsset a = GltfLoader.loadFromZip(testModel(CCTV_GLB_ZIP), null);
        assertTrue(a.sourceName().endsWith("source/security_cam.glb"), a.sourceName());
        assertCctvGlb(a);
    }

    @Test
    void cctvGlbExtractedToDisk() throws Exception {
        Path glb = extractAll(testModel(CCTV_GLB_ZIP), tmp).resolve("source/security_cam.glb");
        assertCctvGlb(GltfLoader.load(glb));
    }

    private static void assertCctvGltf(GltfAsset a) {
        assertEquals(5, a.meshes().size());
        assertEquals(967, a.totalVertexCount());
        assertEquals(1022, a.totalTriangleCount());
        assertEquals(15, a.images().size());
        for (GltfImageData img : a.images()) {
            assertTrue(img.isPng(), img.name());
            assertEquals("image/png", img.mimeType());
        }
        assertEquals("M_BaseMat_baseColor.png", a.images().get(0).name());
        assertEquals(1, a.skins().size());
        GltfSkin skin = a.skins().get(0);
        assertEquals(4, skin.joints().length);
        assertEquals(5, skin.skeleton());
        assertEquals(List.of("GLTF_created_0_rootJoint", "b_root_2", "b_pitch_1", "b_yaw_0"),
                Arrays.stream(skin.joints()).mapToObj(j -> a.nodes().get(j).name()).toList());
        assertEquals(15, a.nodes().size());
        assertTrue(a.nodes().get(0).hasMatrix());
        assertArrayEquals(new int[] {0}, a.sceneRoots());
        long tangentPrims = a.meshes().stream().flatMap(m -> m.primitives().stream())
                .filter(p -> p.tangents() != null).count();
        assertEquals(4, tangentPrims);
        assertSaneGeometry(a);
        float[] ext = sortedExtents(sceneRestBounds(a));
        System.out.println("FACT cctv-gltf rest bounds sorted " + Arrays.toString(ext));
        for (float e : ext) assertTrue(e > 0.01f && e < 5f, Arrays.toString(ext));
    }

    @Test
    void cctvGltfExternalUrisFromZip() throws Exception {
        assertCctvGltf(GltfLoader.loadFromZip(testModel(CCTV_GLTF_ZIP), null));
    }

    @Test
    void cctvGltfExternalUrisFromDirectory() throws Exception {
        Path dir = extractAll(testModel(CCTV_GLTF_ZIP), tmp.resolve("x"));
        GltfAsset a = GltfLoader.load(dir.resolve("scene.gltf"));
        assertCctvGltf(a);
    }

    @Test
    void cctvGltfTraversalVariantsRejected() throws Exception {
        Path dir = extractAll(testModel(CCTV_GLTF_ZIP), tmp.resolve("root"));
        Files.copy(dir.resolve("scene.bin"), tmp.resolve("outside.bin"));
        String json = Files.readString(dir.resolve("scene.gltf"), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("evil.gltf"), json.replace("\"scene.bin\"", "\"../outside.bin\""),
                StandardCharsets.UTF_8);
        assertThrows(GltfLoadException.class, () -> GltfLoader.load(dir.resolve("evil.gltf")));
        try (ZipFile zf = new ZipFile(testModel(CCTV_GLTF_ZIP).toFile());
                ZipResourceResolver r = new ZipResourceResolver(zf, "")) {
            assertThrows(GltfLoadException.class, () -> r.read("../x"));
            assertThrows(GltfLoadException.class, () -> r.read("/scene.bin"));
            assertThrows(GltfLoadException.class, () -> r.read("C:/scene.bin"));
            assertEquals(79008, r.read("scene.bin").length);
        }
    }

    @Test
    void sonyGlbSpecGlossNodesAndImages() throws Exception {
        GltfAsset a = GltfLoader.loadFromZip(testModel(SONY_ZIP), null);
        assertEquals(12, a.meshes().size());
        assertEquals(128, a.totalVertexCount());
        assertEquals(68, a.totalTriangleCount());
        assertEquals(14, a.nodes().size());
        assertTrue(a.nodes().get(0).hasMatrix(), "root carries the -90 deg X matrix");
        assertEquals(0.0254f, a.nodes().get(2).scale().x, 1e-6f);
        assertEquals(-1, a.meshes().get(0).primitives().get(0).materialIndex(), "mesh 0 has no material");
        assertSaneGeometry(a);
        Bounds3f b = sceneRestBounds(a);
        float[] ext = sortedExtents(b);
        System.out.println("FACT sony rest bounds " + b + " sorted " + Arrays.toString(ext));
        for (float e : ext) assertTrue(Float.isFinite(e) && e > 0.01f && e < 5f, Arrays.toString(ext));

        assertEquals(11, a.materials().size());
        for (GltfMaterial m : a.materials()) {
            assertNotNull(m.baseColorTexture(), m.name());
            assertTrue(m.roughnessFactor() < 1f, m.name());
            assertEquals(AlphaMode.MASK, m.alphaMode());
            // The SimLab export ALSO authors pbrMetallicRoughness.baseColorTexture (mirroring the
            // diffuse texture), so per the fallback rule the core material is used as-is.
            assertFalse(m.specularGlossinessFallback(), m.name());
            assertEquals(0.5f, m.roughnessFactor(), 1e-6f);
            assertEquals(0.5f, m.metallicFactor(), 1e-6f);
        }

        assertEquals(11, a.images().size());
        int png = 0;
        int jpeg = 0;
        int nonPot = 0;
        for (GltfImageData img : a.images()) {
            if (img.isPng()) png++;
            if (img.isJpeg()) jpeg++;
            int[] wh = imageSize(img.bytes());
            assertNotNull(wh, img.name());
            if (!isPowerOfTwo(wh[0]) || !isPowerOfTwo(wh[1])) nonPot++;
        }
        assertEquals(10, png);
        assertEquals(1, jpeg);
        assertEquals("image/jpeg", a.images().get(1).mimeType());
        assertArrayEquals(new int[] {754, 1703}, imageSize(a.images().get(1).bytes()));
        assertArrayEquals(new int[] {1690, 1326}, imageSize(a.images().get(0).bytes()));
        assertEquals(11, nonPot, "every Sony texture is non-power-of-two");
    }

    @Test
    void sonyGlbExtractedToDiskWithSpaceInName() throws Exception {
        Path glb = extractAll(testModel(SONY_ZIP), tmp).resolve("source/sony camera psx.glb");
        GltfAsset a = GltfLoader.load(glb);
        assertEquals(12, a.meshes().size());
        assertSaneGeometry(a);
    }
}
