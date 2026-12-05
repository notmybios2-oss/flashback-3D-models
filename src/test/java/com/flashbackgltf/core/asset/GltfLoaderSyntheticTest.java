package com.flashbackgltf.core.asset;

import static com.flashbackgltf.core.asset.GlbBuilder.FLOAT;
import static com.flashbackgltf.core.asset.GlbBuilder.floatArray;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class GltfLoaderSyntheticTest {

    private static final float EPS = 1e-5f;

    private static final float[] QUAD = {0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0};

    private static Map<String, Integer> attrs(Object... kv) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], (Integer) kv[i + 1]);
        return m;
    }

    private static GltfAsset load(GlbBuilder b) throws GltfLoadException {
        return GltfLoader.loadGlb(b.build(), "synthetic.glb", null);
    }

    private static GltfPrimitive onlyPrimitive(GltfAsset a) {
        assertEquals(1, a.meshes().size());
        assertEquals(1, a.meshes().get(0).primitives().size());
        return a.meshes().get(0).primitives().get(0);
    }

    @Test
    void minimalTriangleWithDefaults() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        b.addMesh(null, attrs("POSITION", pos), -1, -1, -1);
        int n = b.addNode(null, 0, -1);
        b.setScene(n);
        GltfAsset a = load(b);
        GltfPrimitive p = onlyPrimitive(a);
        assertArrayEquals(new int[] {0, 1, 2}, p.indices(), "missing indices -> sequential");
        assertEquals(-1, p.materialIndex(), "no material -> -1, callers use defaultMaterial()");
        assertArrayEquals(new float[] {0, 0, 1, 0, 0, 1, 0, 0, 1}, p.normals(), EPS);
        assertArrayEquals(new float[6], p.texCoords0());
        assertArrayEquals(new float[] {1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1}, p.colors0());
        assertNull(p.tangents());
        assertFalse(p.isSkinned());
        assertEquals("mesh_0", a.meshes().get(0).name());
        assertEquals("node_0", a.nodes().get(0).name());
        assertArrayEquals(new int[] {0}, a.sceneRoots());
        assertEquals(1f, p.localBounds().maxX());
    }

    @Test
    void interleavedByteStride() throws Exception {
        // vertex = position(3f) + uv(2f) + 4 padding bytes = 24 bytes
        ByteBuffer bb = ByteBuffer.allocate(3 * 24).order(ByteOrder.LITTLE_ENDIAN);
        float[][] p = {{0, 0, 0}, {2, 0, 0}, {0, 3, 0}};
        float[][] uv = {{0.1f, 0.2f}, {0.3f, 0.4f}, {0.5f, 0.6f}};
        for (int i = 0; i < 3; i++) {
            bb.putFloat(p[i][0]).putFloat(p[i][1]).putFloat(p[i][2]).putFloat(uv[i][0]).putFloat(uv[i][1]).putInt(-1);
        }
        GlbBuilder b = new GlbBuilder();
        int bv = b.addBufferView(bb.array(), 24);
        int pos = b.addAccessor(bv, 0, FLOAT, 3, "VEC3", false);
        int tex = b.addAccessor(bv, 12, FLOAT, 3, "VEC2", false);
        b.addMesh("m", attrs("POSITION", pos, "TEXCOORD_0", tex), -1, -1, -1);
        GltfPrimitive prim = onlyPrimitive(load(b));
        assertArrayEquals(new float[] {0, 0, 0, 2, 0, 0, 0, 3, 0}, prim.positions());
        assertArrayEquals(new float[] {0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f}, prim.texCoords0());
    }

    @Test
    void normalizedIntegerComponentTypes() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", QUAD);
        // TEXCOORD_0 as normalized ubyte
        int uv = b.addIntAccessor(GlbBuilder.UNSIGNED_BYTE, "VEC2", true, 0, 255, 51, 102, 255, 0, 0, 0);
        // COLOR_0 as normalized ushort VEC3 (alpha defaults to 1)
        int col = b.addIntAccessor(GlbBuilder.UNSIGNED_SHORT, "VEC3", true,
                65535, 0, 32768, 0, 65535, 0, 0, 0, 65535, 65535, 65535, 65535);
        // NORMAL as normalized signed byte (-128 clamps to -1)
        int nrm = b.addIntAccessor(GlbBuilder.BYTE, "VEC3", true, 0, 0, 127, 0, 0, -128, 0, 127, 0, 127, 0, 0);
        // TANGENT as normalized signed short
        int tan = b.addIntAccessor(GlbBuilder.SHORT, "VEC4", true,
                32767, 0, 0, 32767, -32768, 0, 0, -32767, 0, 32767, 0, 32767, 0, 0, 32767, 32767);
        int idx = b.addIndices(0, 1, 2, 0, 2, 3);
        b.addMesh("q", attrs("POSITION", pos, "TEXCOORD_0", uv, "COLOR_0", col, "NORMAL", nrm, "TANGENT", tan),
                idx, -1, -1);
        GltfPrimitive p = onlyPrimitive(load(b));
        assertArrayEquals(new float[] {0, 1, 0.2f, 0.4f, 1, 0, 0, 0}, p.texCoords0(), EPS);
        assertEquals(1f, p.colors0()[0], EPS);
        assertEquals(32768f / 65535f, p.colors0()[2], EPS);
        assertEquals(1f, p.colors0()[3], EPS);
        assertEquals(1f, p.colors0()[15], EPS);
        assertArrayEquals(new float[] {0, 0, 1, 0, 0, -1, 0, 1, 0, 1, 0, 0}, p.normals(), EPS);
        assertArrayEquals(new float[] {1, 0, 0, 1, -1, 0, 0, -1, 0, 1, 0, 1, 0, 0, 1, 1}, p.tangents(), EPS);
    }

    @Test
    void normalizationFormulasPerSpec() {
        assertEquals(-1f, AccessorReader.normalize(-128, AccessorReader.BYTE));
        assertEquals(-1f, AccessorReader.normalize(-127, AccessorReader.BYTE));
        assertEquals(1f, AccessorReader.normalize(127, AccessorReader.BYTE));
        assertEquals(-1f, AccessorReader.normalize(-32768, AccessorReader.SHORT));
        assertEquals(1f, AccessorReader.normalize(255, AccessorReader.UNSIGNED_BYTE));
        assertEquals(1f, AccessorReader.normalize(65535, AccessorReader.UNSIGNED_SHORT));
    }

    @Test
    void sparseAccessorOverridesValues() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int base = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0);
        JsonObject a = b.accessor(base);
        int ib = b.addBufferView(GlbBuilder.ushorts(1, 3), 0);
        int vb = b.addBufferView(GlbBuilder.floats(5, 5, 5, 7, 7, 7), 0);
        JsonObject sparse = new JsonObject();
        sparse.addProperty("count", 2);
        JsonObject si = new JsonObject();
        si.addProperty("bufferView", ib);
        si.addProperty("componentType", GlbBuilder.UNSIGNED_SHORT);
        JsonObject sv = new JsonObject();
        sv.addProperty("bufferView", vb);
        sparse.add("indices", si);
        sparse.add("values", sv);
        a.add("sparse", sparse);
        // A second, bufferView-less sparse accessor: zeros + overrides.
        int zeroBased = b.addAccessor(-1, 0, FLOAT, 4, "VEC3", false);
        b.accessor(zeroBased).add("sparse", sparse.deepCopy());
        b.addMesh("s", attrs("POSITION", base, "NORMAL", zeroBased), b.addIndices(0, 1, 2, 2, 1, 3), -1, -1);
        GltfPrimitive p = onlyPrimitive(load(b));
        assertArrayEquals(new float[] {0, 0, 0, 5, 5, 5, 0, 1, 0, 7, 7, 7}, p.positions());
        // normals 0 and 2 were zero -> regenerated; 1 and 3 were (k,k,k) -> normalized
        float s = (float) (1 / Math.sqrt(3));
        assertEquals(s, p.normals()[3], 1e-5f);
        assertEquals(s, p.normals()[10], 1e-5f);
    }

    @Test
    void accessorWithoutBufferViewIsZeros() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        int uv = b.addAccessor(-1, 0, FLOAT, 3, "VEC2", false);
        b.addMesh("z", attrs("POSITION", pos, "TEXCOORD_0", uv), -1, -1, -1);
        assertArrayEquals(new float[6], onlyPrimitive(load(b)).texCoords0());
    }

    @Test
    void triangleStripWindingAlternates() {
        int[] tris = MeshUtil.toTriangleList(5, new int[] {0, 1, 2, 3, 4});
        assertArrayEquals(new int[] {0, 1, 2, 1, 3, 2, 2, 3, 4}, tris);
    }

    @Test
    void triangleFanConversion() {
        int[] tris = MeshUtil.toTriangleList(6, new int[] {0, 1, 2, 3, 4});
        assertArrayEquals(new int[] {1, 2, 0, 2, 3, 0, 3, 4, 0}, tris);
    }

    @Test
    void stripAndFanThroughLoaderKeepFrontFacing() throws Exception {
        for (int mode : new int[] {5, 6}) {
            GlbBuilder b = new GlbBuilder();
            // strip order: 0,1,3,2 covers the quad; fan order: 0,1,2,3
            int pos = b.addFloatAccessor("VEC3", QUAD);
            int idx = mode == 5 ? b.addIndices(0, 1, 3, 2) : b.addIndices(0, 1, 2, 3);
            b.addMesh("m", attrs("POSITION", pos), idx, -1, mode);
            GltfPrimitive p = onlyPrimitive(load(b));
            assertEquals(2, p.triangleCount(), "mode " + mode);
            for (int v = 0; v < 4; v++) {
                assertEquals(1f, p.normals()[v * 3 + 2], EPS, "CCW winding -> +Z normal, mode " + mode);
            }
        }
    }

    @Test
    void pointsAndLinesAreSkipped() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", QUAD);
        b.addMesh("pts", attrs("POSITION", pos), -1, -1, 0);
        b.addMesh("lines", attrs("POSITION", pos), -1, -1, 1);
        GltfAsset a = load(b);
        assertEquals(2, a.meshes().size());
        assertTrue(a.meshes().get(0).primitives().isEmpty());
        assertTrue(a.meshes().get(1).primitives().isEmpty());
        assertEquals(0, a.totalTriangleCount());
    }

    @Test
    void outOfRangeIndexThrows() {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        b.addMesh("bad", attrs("POSITION", pos), b.addIndices(0, 1, 7), -1, -1);
        GltfLoadException e = assertThrows(GltfLoadException.class, () -> load(b));
        assertTrue(e.getMessage().contains("out of range"), e.getMessage());
    }

    @Test
    void missingNormalsGenerateUnitSmoothNormalsAndIsolatedFallback() throws Exception {
        GlbBuilder b = new GlbBuilder();
        // Two triangles of a "roof" sharing edge 1-2, plus isolated vertex 4.
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 0, -1, 0, 1, 0, 9, 9, 9);
        b.addMesh("roof", attrs("POSITION", pos), b.addIndices(0, 1, 2, 0, 2, 3), -1, -1);
        GltfPrimitive p = onlyPrimitive(load(b));
        float[] n = p.normals();
        for (int v = 0; v < 5; v++) {
            double len = Math.sqrt(n[v * 3] * n[v * 3] + n[v * 3 + 1] * n[v * 3 + 1] + n[v * 3 + 2] * n[v * 3 + 2]);
            assertEquals(1.0, len, 1e-5);
        }
        assertArrayEquals(new float[] {0, 1, 0}, Arrays.copyOfRange(n, 3, 6), EPS); // only in tri 0 (+Y)
        assertArrayEquals(new float[] {0, 1, 0}, Arrays.copyOfRange(n, 12, 15), EPS); // isolated fallback
        // vertex 0 is shared by tri (0,1,2) -> +Y and tri (0,2,3) -> +X with equal areas -> diagonal
        assertEquals(Math.sqrt(0.5), n[0], 1e-5);
        assertEquals(Math.sqrt(0.5), n[1], 1e-5);
    }

    @Test
    void zeroAndNanAuthoredNormalsAreRepaired() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        int nrm = b.addFloatAccessor("VEC3", 0, 0, 0, Float.NaN, 0, 0, 0, 0, 2);
        b.addMesh("n", attrs("POSITION", pos, "NORMAL", nrm), -1, -1, -1);
        assertArrayEquals(new float[] {0, 0, 1, 0, 0, 1, 0, 0, 1}, onlyPrimitive(load(b)).normals(), EPS);
    }

    @Test
    void weightsRenormalizedAndJointsDecoded() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        int joints = b.addIntAccessor(GlbBuilder.UNSIGNED_BYTE, "VEC4", false, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0);
        // ubyte normalized weights: 100+100 -> 0.5/0.5 ; 255 -> 1 ; all zero stays zero
        int weights = b.addIntAccessor(GlbBuilder.UNSIGNED_BYTE, "VEC4", true, 100, 100, 0, 0, 255, 0, 0, 0,
                0, 0, 0, 0);
        int mesh = b.addMesh("sk", attrs("POSITION", pos, "JOINTS_0", joints, "WEIGHTS_0", weights), -1, -1, -1);
        int j0 = b.addNode("j0", -1, -1);
        int j1 = b.addNode("j1", -1, -1);
        int skin = b.addSkin("skin", new int[] {j0, j1}, -1, -1);
        b.addNode("body", mesh, skin);
        GltfAsset a = load(b);
        GltfPrimitive p = a.meshes().get(0).primitives().get(0);
        assertTrue(p.isSkinned());
        assertArrayEquals(new int[] {0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0}, p.joints0());
        assertArrayEquals(new float[] {0.5f, 0.5f, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0}, p.weights0(), EPS);
        GltfSkin s = a.skins().get(0);
        assertArrayEquals(new int[] {0, 1}, s.joints());
        assertEquals(-1, s.skeleton());
        assertEquals(new Matrix4f(), s.inverseBindMatrices()[1]);
    }

    @Test
    void floatWeightsRenormalizedAndIbmRead() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        int joints = b.addIntAccessor(GlbBuilder.UNSIGNED_SHORT, "VEC4", false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        int weights = b.addFloatAccessor("VEC4", 0.2f, 0.2f, 0, 0, 2f, 0, 0, 0, 0.25f, 0.25f, 0.25f, 0.25f);
        int mesh = b.addMesh("sk", attrs("POSITION", pos, "JOINTS_0", joints, "WEIGHTS_0", weights), -1, -1, -1);
        float[] ibm = new float[16];
        new Matrix4f().translation(1, 2, 3).get(ibm);
        int ibmAcc = b.addFloatAccessor("MAT4", ibm);
        int j0 = b.addNode("j0", -1, -1);
        int skin = b.addSkin(null, new int[] {j0}, ibmAcc, j0);
        b.addNode("body", mesh, skin);
        GltfAsset a = load(b);
        float[] w = a.meshes().get(0).primitives().get(0).weights0();
        assertArrayEquals(new float[] {0.5f, 0.5f, 0, 0, 1, 0, 0, 0, 0.25f, 0.25f, 0.25f, 0.25f}, w, EPS);
        assertEquals(new Matrix4f().translation(1, 2, 3), a.skins().get(0).inverseBindMatrices()[0]);
        assertEquals(0, a.skins().get(0).skeleton());
        assertEquals("skin_0", a.skins().get(0).name());
    }

    @Test
    void dataUriBufferInGltfJson() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        b.addMesh("d", attrs("POSITION", pos), b.addIndices(0, 1, 2), -1, -1);
        GltfAsset a = GltfLoader.loadGltfJson(b.buildGltfJsonWithDataUri(), "d.gltf", null);
        assertArrayEquals(new float[] {0, 0, 0, 1, 0, 0, 0, 1, 0}, onlyPrimitive(a).positions());
    }

    @Test
    void externalUriWithoutResolverFails() {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        b.addMesh("d", attrs("POSITION", pos), -1, -1, -1);
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGltfJson(b.buildGltfJson("x.bin"), "x", null));
    }

    @Test
    void dataUriImageAndBufferViewImageMimeInference() throws Exception {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
        byte[] jpg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0};
        GlbBuilder b = new GlbBuilder();
        JsonObject img0 = new JsonObject();
        img0.addProperty("uri", "data:;base64," + Base64.getEncoder().encodeToString(png));
        JsonObject img1 = new JsonObject();
        img1.addProperty("bufferView", b.addBufferView(jpg, 0)); // no mimeType on purpose
        b.array("images").add(img0);
        b.array("images").add(img1);
        JsonObject sampler = new JsonObject();
        sampler.addProperty("magFilter", 9728);
        sampler.addProperty("wrapS", 33071);
        b.array("samplers").add(sampler);
        JsonObject tex0 = new JsonObject();
        tex0.addProperty("source", 1);
        tex0.addProperty("sampler", 0);
        b.array("textures").add(tex0);
        GltfAsset a = load(b);
        assertEquals("image/png", a.images().get(0).mimeType());
        assertTrue(a.images().get(0).isPng());
        assertEquals("image_0", a.images().get(0).name());
        assertEquals(SamplerHints.DEFAULT, a.images().get(0).sampler());
        assertEquals("image/jpeg", a.images().get(1).mimeType());
        assertArrayEquals(jpg, a.images().get(1).bytes());
        assertEquals(new SamplerHints(9728, 0, 33071, SamplerHints.REPEAT), a.images().get(1).sampler());
    }

    @Test
    void matrixNodeKeepsExactMatrixAndDecomposes() throws Exception {
        Matrix4f m = new Matrix4f().translationRotateScale(new Vector3f(1, 2, 3),
                new Quaternionf().rotateX((float) Math.toRadians(-90)), new Vector3f(0.025f, 0.025f, 0.025f));
        float[] cm = new float[16];
        m.get(cm);
        cm[5] = 4.4896593e-11f; // keep an odd near-zero value to prove the matrix is not recomposed
        GlbBuilder b = new GlbBuilder();
        JsonObject node = new JsonObject();
        node.add("matrix", floatArray(cm));
        int n0 = b.addNode(node);
        int n1 = b.addNode("child", -1, -1);
        b.node(n0).add("children", GlbBuilder.intArray(n1));
        b.node(n1).add("translation", floatArray(0, 1, 0));
        b.node(n1).add("rotation", floatArray(0, 0, 0, -1));
        GltfAsset a = load(b);
        GltfNode g = a.nodes().get(0);
        assertTrue(g.hasMatrix());
        float[] got = new float[16];
        g.restMatrix().get(got);
        assertArrayEquals(cm, got, 0f, "rest matrix must be the exact authored matrix");
        assertEquals(new Vector3f(1, 2, 3), g.translation());
        assertEquals(0.025f, g.scale().x, 1e-6f);
        assertEquals(0.025f, g.scale().y, 1e-6f);
        assertEquals(0.025f, g.scale().z, 1e-6f);
        Quaternionf expected = new Quaternionf().rotateX((float) Math.toRadians(-90));
        assertEquals(1f, Math.abs(expected.dot(g.rotation())), 1e-5f);
        GltfNode c = a.nodes().get(1);
        assertFalse(c.hasMatrix());
        assertEquals(0, c.parent());
        assertEquals(-1, g.parent());
        assertEquals(1f, c.rotation().lengthSquared(), 1e-6f);
        assertArrayEquals(new int[] {0}, a.sceneRoots(), "no scenes -> parentless nodes");
    }

    @Test
    void nodeCycleAndDoubleParentRejected() {
        GlbBuilder b = new GlbBuilder();
        b.addNode("a", -1, -1, 1);
        b.addNode("b", -1, -1, 0);
        assertThrows(GltfLoadException.class, () -> load(b));
        GlbBuilder c = new GlbBuilder();
        c.addNode("a", -1, -1, 2);
        c.addNode("b", -1, -1, 2);
        c.addNode("c", -1, -1);
        assertThrows(GltfLoadException.class, () -> load(c));
    }

    @Test
    void badMagicTruncationAndVersionRejected() {
        GlbBuilder b = new GlbBuilder();
        b.addMesh("m", attrs("POSITION", b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0)), -1, -1, -1);
        byte[] good = b.build();
        byte[] badMagic = good.clone();
        badMagic[0] = 'x';
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGlb(badMagic, "m", null));
        byte[] badVersion = good.clone();
        badVersion[4] = 1;
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGlb(badVersion, "v", null));
        // Truncated file (header length now larger than data)
        byte[] cut = Arrays.copyOf(good, good.length - 8);
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGlb(cut, "t", null));
        // Consistent header length but a chunk claiming more bytes than exist
        byte[] badChunk = good.clone();
        ByteBuffer.wrap(badChunk).order(ByteOrder.LITTLE_ENDIAN).putInt(12, good.length);
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGlb(badChunk, "c", null));
        // BIN chunk shorter than buffer.byteLength
        int jsonLen = ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN).getInt(12);
        int binHeader = 20 + jsonLen;
        byte[] shortBin = Arrays.copyOf(good, binHeader + 8 + 4);
        ByteBuffer.wrap(shortBin).order(ByteOrder.LITTLE_ENDIAN).putInt(8, shortBin.length).putInt(binHeader, 4);
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGlb(shortBin, "s", null));
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGlb(new byte[5], "tiny", null));
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGltfJson(
                "{not json".getBytes(StandardCharsets.UTF_8), "j", null));
        assertThrows(GltfLoadException.class, () -> GltfLoader.loadGltfJson(
                "{\"asset\":{\"version\":\"1.0\"}}".getBytes(StandardCharsets.UTF_8), "v1", null));
    }

    @Test
    void accessorOutOfBoundsIsLoadExceptionNotIndexError() {
        GlbBuilder b = new GlbBuilder();
        int pos = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        b.accessor(pos).addProperty("count", 4);
        b.addMesh("m", attrs("POSITION", pos), -1, -1, -1);
        assertThrows(GltfLoadException.class, () -> load(b));
        GlbBuilder c = new GlbBuilder();
        int p2 = c.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        c.array("bufferViews").get(0).getAsJsonObject().addProperty("byteLength", 9999);
        c.addMesh("m", attrs("POSITION", p2), -1, -1, -1);
        assertThrows(GltfLoadException.class, () -> load(c));
        GlbBuilder d = new GlbBuilder();
        int p3 = d.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 0, 1, 0);
        d.addMesh("m", attrs("POSITION", p3), -1, 5, -1);
        assertThrows(GltfLoadException.class, () -> load(d), "material index out of range");
    }

    @Test
    void mat3UbyteColumnPaddingIsReadSafe() throws Exception {
        // MAT3 of normalized ubyte: each 3-byte column padded to 4 bytes -> 12 bytes per element.
        byte[] data = GlbBuilder.bytes(1, 2, 3, 0, 4, 5, 6, 0, 7, 8, 9, 0);
        GlbBuilder b = new GlbBuilder();
        int acc = b.addAccessor(b.addBufferView(data, 0), 0, GlbBuilder.UNSIGNED_BYTE, 1, "MAT3", false);
        // Reuse the loader internals directly via a tiny document.
        b.build();
        AccessorReader r = new AccessorReader(b.array("accessors"), b.array("bufferViews"),
                java.util.List.of(ByteSlice.of(b.binary())));
        assertArrayEquals(new double[] {1, 2, 3, 4, 5, 6, 7, 8, 9}, r.readRaw(acc));
    }

    @Test
    void animationSamplersParsedAndWeightsIgnored() throws Exception {
        GlbBuilder b = new GlbBuilder();
        int node = b.addNode("target", -1, -1);
        int anim = b.addAnimation(null);
        int t = b.addFloatAccessor("SCALAR", 0f, 0.5f, 2f);
        int trans = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 2, 0, 0);
        int s0 = b.addAnimationSampler(anim, t, trans, "STEP");
        b.addAnimationChannel(anim, s0, node, "translation");
        // rotation as normalized short (int-encoded quaternions)
        int rot = b.addIntAccessor(GlbBuilder.SHORT, "VEC4", true, 0, 0, 0, 32767, 0, 32767, 0, 0, 0, 0, 32767, 0);
        int s1 = b.addAnimationSampler(anim, t, rot, null); // default LINEAR
        b.addAnimationChannel(anim, s1, node, "rotation");
        int t2 = b.addFloatAccessor("SCALAR", 0f, 3f);
        int sc = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 1, 1, 0, 0, 0, 0, 0, 0, 2, 2, 2, 0, 0, 0);
        int s2 = b.addAnimationSampler(anim, t2, sc, "CUBICSPLINE");
        b.addAnimationChannel(anim, s2, node, "scale");
        int t3 = b.addFloatAccessor("SCALAR", 0f, 10f);
        int w = b.addFloatAccessor("SCALAR", 0f, 1f);
        int s3 = b.addAnimationSampler(anim, t3, w, "LINEAR");
        b.addAnimationChannel(anim, s3, node, "weights");
        GltfAsset a = load(b);
        GltfAnimation clip = a.animations().get(0);
        assertEquals("animation_0", clip.name());
        assertEquals(3, clip.channels().size(), "weights channel must be ignored");
        assertEquals(3f, clip.durationSeconds(), EPS, "duration from kept channels");
        GltfAnimation.Channel c0 = clip.channels().get(0);
        assertEquals(GltfAnimation.Path.TRANSLATION, c0.path());
        assertEquals(GltfAnimation.Interpolation.STEP, c0.sampler().interpolation());
        assertEquals(3, c0.sampler().components());
        assertArrayEquals(new float[] {0f, 0.5f, 2f}, c0.sampler().input());
        GltfAnimation.Channel c1 = clip.channels().get(1);
        assertEquals(GltfAnimation.Interpolation.LINEAR, c1.sampler().interpolation());
        assertEquals(4, c1.sampler().components());
        assertArrayEquals(new float[] {0, 0, 0, 1, 0, 1, 0, 0, 0, 0, 1, 0}, c1.sampler().output(), EPS);
        GltfAnimation.Channel c2 = clip.channels().get(2);
        assertEquals(GltfAnimation.Interpolation.CUBICSPLINE, c2.sampler().interpolation());
        assertEquals(18, c2.sampler().output().length);
        assertEquals(node, c2.node());
        assertNotNull(a.findAnimation("animation_0"));
    }

    @Test
    void animationOutputCountMismatchRejected() {
        GlbBuilder b = new GlbBuilder();
        int node = b.addNode("n", -1, -1);
        int anim = b.addAnimation("bad");
        int t = b.addFloatAccessor("SCALAR", 0f, 1f);
        int out = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 1, 1);
        b.addAnimationChannel(anim, b.addAnimationSampler(anim, t, out, "CUBICSPLINE"), node, "translation");
        assertThrows(GltfLoadException.class, () -> load(b));
    }

    @Test
    void materialsParsedWithSpecDefaultsAndSpecGlossFallback() throws Exception {
        GlbBuilder b = new GlbBuilder();
        b.array("images").add(imageWithUri("data:image/png;base64,iVBORw0KGgo="));
        JsonObject tex = new JsonObject();
        tex.addProperty("source", 0);
        b.array("textures").add(tex);
        JsonObject basisOnly = new JsonObject();
        basisOnly.add("extensions", new JsonObject());
        b.array("textures").add(basisOnly);

        b.addMaterial(new JsonObject()); // all defaults
        JsonObject full = new com.google.gson.Gson().fromJson("""
                {"name":"full","alphaMode":"MASK","alphaCutoff":0.3,"doubleSided":true,
                 "emissiveFactor":[1,0.5,0],
                 "normalTexture":{"index":0,"scale":0.5,"texCoord":1},
                 "occlusionTexture":{"index":0,"strength":0.25},
                 "emissiveTexture":{"index":1},
                 "pbrMetallicRoughness":{"baseColorFactor":[0.5,0.5,0.5,1],"baseColorTexture":{"index":0},
                   "metallicFactor":0.2,"roughnessFactor":0.7,"metallicRoughnessTexture":{"index":0}}}""",
                JsonObject.class);
        b.addMaterial(full);
        JsonObject sg = new com.google.gson.Gson().fromJson("""
                {"name":"sg","extensions":{"KHR_materials_pbrSpecularGlossiness":{
                   "diffuseFactor":[1,0,0,1],"diffuseTexture":{"index":0},"glossinessFactor":0.25}}}""",
                JsonObject.class);
        b.addMaterial(sg);
        JsonObject sgDefaults = new com.google.gson.Gson().fromJson("""
                {"extensions":{"KHR_materials_pbrSpecularGlossiness":{}}}""", JsonObject.class);
        b.addMaterial(sgDefaults);
        JsonObject sgIgnored = new com.google.gson.Gson().fromJson("""
                {"pbrMetallicRoughness":{"baseColorTexture":{"index":0},"roughnessFactor":0.4},
                 "extensions":{"KHR_materials_pbrSpecularGlossiness":{"glossinessFactor":0.9}}}""",
                JsonObject.class);
        b.addMaterial(sgIgnored);
        GltfAsset a = load(b);

        GltfMaterial d = a.materials().get(0);
        assertEquals("material_0", d.name());
        assertArrayEquals(new float[] {1, 1, 1, 1}, d.baseColorFactor());
        assertEquals(1f, d.metallicFactor());
        assertEquals(1f, d.roughnessFactor());
        assertEquals(AlphaMode.OPAQUE, d.alphaMode());
        assertEquals(0.5f, d.alphaCutoff());
        assertFalse(d.doubleSided());
        assertArrayEquals(new float[] {0, 0, 0}, d.emissiveFactor());
        assertNull(d.baseColorTexture());

        GltfMaterial f = a.materials().get(1);
        assertEquals(AlphaMode.MASK, f.alphaMode());
        assertEquals(0.3f, f.alphaCutoff(), EPS);
        assertTrue(f.doubleSided());
        assertEquals(0.2f, f.metallicFactor(), EPS);
        assertEquals(0.7f, f.roughnessFactor(), EPS);
        assertEquals(new TextureRef(0, 0, 1, 0.5f, SamplerHints.DEFAULT), f.normalTexture());
        assertEquals(0.25f, f.occlusionTexture().scale(), EPS);
        assertNull(f.emissiveTexture(), "texture without core source -> null ref");
        assertEquals(1f, f.baseColorTexture().scale());
        assertNotNull(f.metallicRoughnessTexture());
        assertFalse(f.specularGlossinessFallback());

        GltfMaterial s = a.materials().get(2);
        assertTrue(s.specularGlossinessFallback());
        assertArrayEquals(new float[] {1, 0, 0, 1}, s.baseColorFactor());
        assertEquals(0, s.baseColorTexture().imageIndex());
        assertEquals(0.75f, s.roughnessFactor(), EPS);
        assertEquals(0f, s.metallicFactor());

        GltfMaterial s2 = a.materials().get(3);
        assertTrue(s2.specularGlossinessFallback());
        assertEquals(0f, s2.roughnessFactor(), EPS, "default glossiness 1 -> roughness 0");

        GltfMaterial s3 = a.materials().get(4);
        assertFalse(s3.specularGlossinessFallback(), "explicit baseColorTexture wins over spec-gloss");
        assertEquals(0.4f, s3.roughnessFactor(), EPS);
    }

    private static JsonObject imageWithUri(String uri) {
        JsonObject o = new JsonObject();
        o.addProperty("uri", uri);
        return o;
    }
}
