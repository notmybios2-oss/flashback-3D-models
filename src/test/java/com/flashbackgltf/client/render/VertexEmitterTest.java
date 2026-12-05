package com.flashbackgltf.client.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.AlphaMode;
import com.flashbackgltf.core.asset.AssetTestSupport;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfImageData;
import com.flashbackgltf.core.asset.GltfLoader;
import com.flashbackgltf.core.asset.GltfMaterial;
import com.flashbackgltf.core.asset.GltfMesh;
import com.flashbackgltf.core.asset.GltfNode;
import com.flashbackgltf.core.asset.GltfPrimitive;
import com.flashbackgltf.core.asset.SamplerHints;
import com.flashbackgltf.core.persistence.LightingMode;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.TextureFilter;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.flashbackgltf.core.runtime.TestAssets;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * VertexEmitter / GltfDraw / material + light policy against the real test assets, with a recording
 * VertexConsumer (no GPU). security_cam.glb: 5 primitives, 1022 triangles, M_Glass = BLEND.
 * sony camera psx.glb: mesh 0 has no material, 11 MASK materials (cutoff 0.5), image 1 is a JPEG.
 */
class VertexEmitterTest {

    private static final String CAM_ZIP = "weathered-cctv-security-camera-rigged.zip";
    private static final String CAM_ENTRY = "source/security_cam.glb";
    private static final String PSX_ZIP = "sony-camera-psx-lowpoly.zip";
    private static final int OVERLAY = (10 << 16); // OverlayTexture.NO_OVERLAY = pack(0, 10)
    private static final List<String> ENTITY_ORDER =
            List.of("addVertex", "setColor", "setUv", "setOverlay", "setLight", "setNormal");

    private static GltfAsset cam;
    private static GltfAsset psx;

    @BeforeAll
    static void load() throws Exception {
        // optional real archives (test_models/ is local-only): tests needing them are skipped when absent
        cam = AssetTestSupport.hasTestModel(CAM_ZIP)
                ? GltfLoader.loadFromZip(AssetTestSupport.testModel(CAM_ZIP), CAM_ENTRY) : null;
        psx = AssetTestSupport.hasTestModel(PSX_ZIP)
                ? GltfLoader.loadFromZip(AssetTestSupport.testModel(PSX_ZIP), null) : null;
    }

    private static void assumeRealAssets() {
        org.junit.jupiter.api.Assumptions.assumeTrue(cam != null && psx != null,
                "optional test_models/ archives absent");
    }

    // ------------------------------------------------------------------ helpers

    private static PosedInstance pose(GltfAsset asset, PropDefinition prop) {
        PoseEvaluator ev = new PoseEvaluator(asset);
        PosedInstance pi = ev.newInstance();
        ev.evaluate(prop, 0.0, pi);
        return pi;
    }

    private static KeyframeTrack<Vector3f> euler(float x, float y, float z) {
        return new KeyframeTrack<>(List.of(new Keyframe<>(0.0, new Vector3f(x, y, z), InterpolationMode.LINEAR)));
    }

    /** Emits every primitive through GltfDraw.render with an identity camera pose, like the feature renderer. */
    private static RecordingVertexConsumer emitAll(GltfAsset asset, PosedInstance pi, double camX, double camY,
            double camZ, int light) {
        VertexEmitter emitter = new VertexEmitter();
        Matrix4f propMatrix = pi.worldMatrixRelativeTo(camX, camY, camZ, new Matrix4f());
        RecordingVertexConsumer rec = new RecordingVertexConsumer();
        PoseStack.Pose pose = new PoseStack().last();
        for (PosedPrimitive pp : pi.posedPrimitives()) {
            GltfMaterial m = MaterialClassifier.materialOf(asset, pp.materialIndex());
            float[] f = m.baseColorFactor();
            boolean flip = VertexEmitter.flipWinding(pi.worldScale(),
                    pp.skinned() ? null : pi.nodeGlobalMatrices()[pp.nodeIndex()]);
            new GltfDraw(emitter).set(pp, null, propMatrix, flip, f[0], f[1], f[2], f[3], true, OVERLAY, light)
                    .render(pose, rec);
        }
        return rec;
    }

    private static void assertEntityVertices(RecordingVertexConsumer rec, int light) {
        assertTrue(rec.unexpected.isEmpty(), "unexpected calls: " + rec.unexpected);
        for (int i = 0; i < rec.vertices.size(); i++) {
            RecordingVertexConsumer.Vertex v = rec.vertices.get(i);
            assertEquals(ENTITY_ORDER, v.calls, "attribute order of vertex " + i);
            assertTrue(Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z), "position " + i);
            assertTrue(v.r >= 0 && v.r <= 255 && v.a >= 0 && v.a <= 255, "color " + i);
            assertTrue(Float.isFinite(v.u) && Float.isFinite(v.v), "uv " + i);
            assertEquals(OVERLAY & 0xFFFF, v.overlayU);
            assertEquals(OVERLAY >>> 16, v.overlayV);
            assertEquals(light & 0xFFFF, v.lightU);
            assertEquals(light >>> 16, v.lightV);
            double len = Math.sqrt(v.nx * v.nx + v.ny * v.ny + v.nz * v.nz);
            assertEquals(1.0, len, 1e-4, "unit normal " + i);
        }
    }

    private static int primitiveIndexOfMaterial(PosedInstance pi, GltfAsset asset, String name) {
        PosedPrimitive[] prims = pi.posedPrimitives();
        for (int i = 0; i < prims.length; i++) {
            if (name.equals(MaterialClassifier.materialOf(asset, prims[i].materialIndex()).name())) {
                return i;
            }
        }
        throw new AssertionError("no primitive with material " + name);
    }

    // ------------------------------------------------------------------ security_cam.glb

    @Test
    void securityCamEmitsEveryTriangleWithAllSixEntityAttributesInOrder() {
        assumeRealAssets();
        PropDefinition prop = new PropDefinition();
        prop.nodeRotationTracks.put("b_yaw", euler(0f, 0f, 35f));
        prop.nodeRotationTracks.put("b_pitch", euler(-20f, 0f, 0f));
        PosedInstance pi = pose(cam, prop);
        int light = LightCoordsUtil.pack(7, 13);
        RecordingVertexConsumer rec = emitAll(cam, pi, 0, 0, 0, light);
        assertEquals(1022 * 3, rec.vertices.size());
        assertEquals(cam.totalTriangleCount() * 3, rec.vertices.size());
        assertEntityVertices(rec, light);
    }

    @Test
    void securityCamYawPitchOverridesMoveHousingAndGlassButNotWallMount() {
        assumeRealAssets();
        PosedInstance rest = pose(cam, new PropDefinition());
        PropDefinition prop = new PropDefinition();
        prop.nodeRotationTracks.put("b_yaw", euler(0f, 0f, 35f));
        prop.nodeRotationTracks.put("b_pitch", euler(-20f, 0f, 0f));
        PosedInstance rotated = pose(cam, prop);
        RecordingVertexConsumer a = emitAll(cam, rest, 0, 0, 0, LightCoordsUtil.FULL_BRIGHT);
        RecordingVertexConsumer b = emitAll(cam, rotated, 0, 0, 0, LightCoordsUtil.FULL_BRIGHT);
        assertEquals(a.vertices.size(), b.vertices.size());

        int glass = primitiveIndexOfMaterial(rest, cam, "M_Glass");
        int glassStart = 0;
        for (int i = 0; i < glass; i++) {
            glassStart += rest.posedPrimitives()[i].source().triangleCount() * 3;
        }
        int glassVerts = rest.posedPrimitives()[glass].source().triangleCount() * 3;
        double maxGlassMove = 0;
        for (int i = glassStart; i < glassStart + glassVerts; i++) {
            maxGlassMove = Math.max(maxGlassMove, dist(a.vertices.get(i), b.vertices.get(i)));
        }
        assertTrue(maxGlassMove > 0.01, "glass (on b_yaw) must follow yaw/pitch: " + maxGlassMove);

        int unmoved = 0;
        for (int i = 0; i < a.vertices.size(); i++) {
            if (dist(a.vertices.get(i), b.vertices.get(i)) < 1e-6) {
                unmoved++;
            }
        }
        assertTrue(unmoved > 0, "b_root wall mount vertices must stay fixed");
    }

    private static double dist(RecordingVertexConsumer.Vertex p, RecordingVertexConsumer.Vertex q) {
        double dx = p.x - q.x, dy = p.y - q.y, dz = p.z - q.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    @Test
    void securityCamMaterialsMapToTrianglePipelines() {
        assumeRealAssets();
        PosedInstance pi = pose(cam, new PropDefinition());
        int blend = 0;
        int opaque = 0;
        for (PosedPrimitive pp : pi.posedPrimitives()) {
            GltfMaterial m = MaterialClassifier.materialOf(cam, pp.materialIndex());
            PipelineKind kind = MaterialClassifier.baseKind(m);
            if (m.name().equals("M_Glass")) {
                assertEquals(AlphaMode.BLEND, m.alphaMode());
                assertEquals(PipelineKind.TRANSLUCENT, kind, "double-sided BLEND");
                assertTrue(kind.blended());
                blend++;
            } else {
                assertEquals(PipelineKind.SOLID_DOUBLE_SIDED, kind, m.name());
                assertFalse(kind.blended());
                opaque++;
            }
            assertTrue(Float.isNaN(MaterialClassifier.bakedCutoff(m)), "no cutoff bake for " + m.name());
            assertFalse(MaterialClassifier.isEmissive(m, 1f), m.name() + " has emissiveFactor 0");
            assertTrue(MaterialClassifier.imageIndex(cam, m.baseColorTexture()) >= 0);
            SamplerChoice s = SamplerChoice.of(m.baseColorTexture().sampler(), TextureFilter.LINEAR);
            assertEquals(new SamplerChoice(false, false, false), s, "LINEAR + REPEAT");
        }
        assertEquals(1, blend);
        assertEquals(4, opaque);
    }

    @Test
    void emissiveCompanionPassUsesEmissiveFactorFullBrightAndIgnoresVertexColors() {
        assumeRealAssets();
        GltfMaterial base = cam.materials().get(0);
        GltfMaterial emissive = new GltfMaterial(base.name() + "_E", base.baseColorFactor(), base.baseColorTexture(),
                base.metallicFactor(), base.roughnessFactor(), null, null, null, new float[] {1f, 0.5f, 0f},
                null, AlphaMode.OPAQUE, 0.5f, true, false);
        assertTrue(MaterialClassifier.isEmissive(emissive, 1f));
        assertFalse(MaterialClassifier.isEmissive(emissive, 0f), "emissiveStrength 0 disables the pass");
        assertFalse(MaterialClassifier.isEmissive(emissive, Float.NaN));
        assertTrue(PipelineKind.EMISSIVE.blended(), "emissive pass is sorted with blended draws");

        PosedInstance pi = pose(cam, new PropDefinition());
        PosedPrimitive pp = pi.posedPrimitives()[0];
        RecordingVertexConsumer rec = new RecordingVertexConsumer();
        Matrix4f propMatrix = pi.worldMatrixRelativeTo(0, 0, 0, new Matrix4f());
        float strength = 1f;
        new GltfDraw(new VertexEmitter()).set(pp, null, propMatrix, false, 1f * strength, 0.5f * strength, 0f, 1f,
                false, OVERLAY, LightCoordsUtil.FULL_BRIGHT).render(new PoseStack().last(), rec);
        assertEquals(pp.source().triangleCount() * 3, rec.vertices.size());
        assertEntityVertices(rec, LightCoordsUtil.FULL_BRIGHT);
        for (RecordingVertexConsumer.Vertex v : rec.vertices) {
            assertArrayEquals(new int[] {255, 128, 0, 255}, new int[] {v.r, v.g, v.b, v.a});
        }
    }

    // ------------------------------------------------------------------ sony camera psx.glb

    @Test
    void sonyPsxDefaultMaterialMaskCutoffAndFullEmission() {
        assumeRealAssets();
        PosedInstance pi = pose(psx, new PropDefinition());
        PosedPrimitive noMat = null;
        for (PosedPrimitive pp : pi.posedPrimitives()) {
            if (pp.materialIndex() < 0) {
                noMat = pp;
            }
        }
        assertNotNull(noMat, "mesh 0 has no material");
        GltfMaterial def = MaterialClassifier.materialOf(psx, noMat.materialIndex());
        assertEquals("default", def.name());
        assertEquals(PipelineKind.SOLID, MaterialClassifier.baseKind(def), "spec default: OPAQUE single-sided");
        assertEquals(-1, MaterialClassifier.imageIndex(psx, def.baseColorTexture()), "white fallback texture");
        assertSame(MaterialClassifier.materialOf(psx, -1), MaterialClassifier.materialOf(psx, 999));

        for (GltfMaterial m : psx.materials()) {
            assertEquals(PipelineKind.CUTOUT, MaterialClassifier.baseKind(m));
            assertEquals(0.5f, MaterialClassifier.bakedCutoff(m), 0f, "cutoff 0.5 != pipeline 0.1 -> baked variant");
            assertEquals(new SamplerChoice(false, false, false),
                    SamplerChoice.of(m.baseColorTexture().sampler(), TextureFilter.LINEAR));
            assertEquals(new SamplerChoice(true, false, false),
                    SamplerChoice.of(m.baseColorTexture().sampler(), TextureFilter.NEAREST));
        }

        int light = LightCoordsUtil.pack(15, 15);
        RecordingVertexConsumer rec = emitAll(psx, pi, 0, 0, 0, light);
        assertEquals(68 * 3, rec.vertices.size());
        assertEntityVertices(rec, light);
        int noMatStart = 0;
        for (PosedPrimitive pp : pi.posedPrimitives()) {
            if (pp == noMat) {
                break;
            }
            noMatStart += pp.source().triangleCount() * 3;
        }
        RecordingVertexConsumer.Vertex v = rec.vertices.get(noMatStart);
        assertArrayEquals(new int[] {255, 255, 255, 255}, new int[] {v.r, v.g, v.b, v.a}, "default white factor");
    }

    @Test
    void sonyPsxJpegDecodesThroughImageIoFallback() throws Exception {
        assumeRealAssets();
        GltfImageData jpeg = psx.images().get(1);
        assertTrue(jpeg.isJpeg());
        ImageDecoding.Decoded d = ImageDecoding.decodeWithImageIo(jpeg.bytes());
        assertEquals(754, d.width());
        assertEquals(1703, d.height());
        assertEquals(754 * 1703, d.abgr().length);
        for (int px : d.abgr()) {
            if ((px >>> 24) != 0xFF) {
                throw new AssertionError("JPEG pixels must be opaque: " + Integer.toHexString(px));
            }
        }
        for (int i = 0; i < psx.images().size(); i++) {
            ImageDecoding.Decoded di = ImageDecoding.decodeWithImageIo(psx.images().get(i).bytes());
            assertTrue(di.width() > 0 && di.height() > 0, "image " + i);
        }
    }

    @Test
    void imageHelpersSwapChannelsAndBakeCutoff() {
        assertEquals(0x80332211, ImageDecoding.argbToAbgr(0x80112233));
        assertEquals(0x00445566, ImageDecoding.bakeCutoff(0x7F445566, 0.5f), "127 < 127.5 -> 0");
        assertEquals(0xFF445566, ImageDecoding.bakeCutoff(0x80445566, 0.5f), "128 >= 127.5 -> 255");
        assertEquals(0xFF445566, ImageDecoding.bakeCutoff(0x01445566, 0f));
    }

    // ------------------------------------------------------------------ winding / scale / order / precision

    /** One CCW triangle in the XY plane with +Z normals, on a node with the given scale. */
    private static GltfAsset triangleAsset(Vector3f nodeScale) {
        float[] pos = {0, 0, 0, 1, 0, 0, 0, 1, 0};
        float[] nrm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        GltfPrimitive prim = TestAssets.primitive(-1, pos, nrm, null, null, new int[] {0, 1, 2});
        GltfNode node = TestAssets.trsNode(0, "Tri", -1, new int[0], 0, -1, new Vector3f(), new Quaternionf(),
                nodeScale);
        return new GltfAsset("tri", List.of(new GltfMesh("Tri", List.of(prim))), List.of(), List.of(),
                List.of(node), List.of(), List.of(), new int[] {0});
    }

    /** Sign of (geometric face normal . emitted vertex normal) of the single emitted triangle. */
    private static double facing(Vector3f propScale, Vector3f nodeScale) {
        GltfAsset tri = triangleAsset(nodeScale);
        PropDefinition prop = new PropDefinition();
        prop.scale = new Vector3f(propScale);
        RecordingVertexConsumer rec = emitAll(tri, pose(tri, prop), 0, 0, 0, 0);
        assertEquals(3, rec.vertices.size());
        RecordingVertexConsumer.Vertex a = rec.vertices.get(0), b = rec.vertices.get(1), c = rec.vertices.get(2);
        Vector3f e1 = new Vector3f(b.x - a.x, b.y - a.y, b.z - a.z);
        Vector3f e2 = new Vector3f(c.x - a.x, c.y - a.y, c.z - a.z);
        Vector3f face = e1.cross(e2);
        return face.dot(a.nx, a.ny, a.nz);
    }

    @Test
    void negativeScaleFlipsWindingSoFacesStayFrontFacing() {
        assertTrue(facing(new Vector3f(1, 1, 1), new Vector3f(1, 1, 1)) > 0, "reference CCW");
        assertTrue(facing(new Vector3f(-1, 1, 1), new Vector3f(1, 1, 1)) > 0, "prop mirror X");
        assertTrue(facing(new Vector3f(-2, -3, -0.5f), new Vector3f(1, 1, 1)) > 0, "prop odd negative axes");
        assertTrue(facing(new Vector3f(-1, -1, 1), new Vector3f(1, 1, 1)) > 0, "two negative axes = rotation");
        assertTrue(facing(new Vector3f(1, 1, 1), new Vector3f(1, -1, 1)) > 0, "mirrored node global");
        assertTrue(facing(new Vector3f(-1, 1, 1), new Vector3f(1, -1, 1)) > 0, "prop + node mirror cancel");

        assertTrue(VertexEmitter.flipWinding(new Vector3f(-1, 1, 1), null));
        assertFalse(VertexEmitter.flipWinding(new Vector3f(-1, -1, 1), null));
        assertFalse(VertexEmitter.flipWinding(new Vector3f(-1, 1, 1), new Matrix4f().scale(1, 1, -1)));

        GltfAsset tri = triangleAsset(new Vector3f(1, 1, 1));
        PropDefinition prop = new PropDefinition();
        prop.scale = new Vector3f(-1, 1, 1);
        RecordingVertexConsumer rec = emitAll(tri, pose(tri, prop), 0, 0, 0, 0);
        assertEquals(0f, rec.vertices.get(0).x, 1e-6f, "i0 first");
        assertEquals(1f, rec.vertices.get(1).y, 1e-6f, "then i2 (0,1,0)");
        assertEquals(-1f, rec.vertices.get(2).x, 1e-6f, "then i1 (-1,0,0)");
    }

    @Test
    void degenerateScaleGuard() {
        assertTrue(VertexEmitter.degenerateScale(new Vector3f(1, 5e-7f, 1)));
        assertTrue(VertexEmitter.degenerateScale(new Vector3f(0, 1, 1)));
        assertTrue(VertexEmitter.degenerateScale(new Vector3f(1, 1, -9e-7f)));
        assertTrue(VertexEmitter.degenerateScale(new Vector3f(Float.NaN, 1, 1)));
        assertTrue(VertexEmitter.degenerateScale(new Vector3f(1, Float.POSITIVE_INFINITY, 1)));
        assertFalse(VertexEmitter.degenerateScale(new Vector3f(1e-6f, 1, 1)));
        assertFalse(VertexEmitter.degenerateScale(new Vector3f(-2, 1, 1)));
    }

    @Test
    void blendedDrawsSortBackToFront() {
        assumeRealAssets();
        PosedInstance pi = pose(cam, new PropDefinition());
        PosedPrimitive glass = pi.posedPrimitives()[primitiveIndexOfMaterial(pi, cam, "M_Glass")];
        VertexEmitter emitter = new VertexEmitter();
        List<GltfDraw> draws = new ArrayList<>();
        double[] offsets = {5, 40, 0.5, 12};
        for (double z : offsets) {
            Matrix4f m = new Matrix4f().translation(0, 0, (float) -z);
            GltfDraw d = new GltfDraw(emitter).set(glass, null, m, false, 1, 1, 1, 1, true, OVERLAY, 0);
            d.distanceSq = VertexEmitter.distanceSq(glass, m);
            draws.add(d);
        }
        GltfDraw.sortFarToNear(draws);
        for (int i = 1; i < draws.size(); i++) {
            assertTrue(draws.get(i - 1).distanceSq >= draws.get(i).distanceSq, "rank " + i);
        }
        assertEquals(-40f, draws.get(0).propMatrix.m32(), 0f, "farthest first (rank 1)");
        assertEquals(-0.5f, draws.get(3).propMatrix.m32(), 0f, "nearest last");
    }

    @Test
    void cameraRelativeTranslationKeepsPrecisionFarFromOrigin() {
        double camX = 125_000.5, camY = 64.0, camZ = -98_000.25;
        GltfAsset tri = triangleAsset(new Vector3f(1, 1, 1));
        PropDefinition prop = new PropDefinition();
        prop.position = new Vector3d(125_003.123456789, 70.5, -98_010.987654321);
        RecordingVertexConsumer rec = emitAll(tri, pose(tri, prop), camX, camY, camZ, 0);
        float[] model = {0, 0, 0, 1, 0, 0, 0, 1, 0};
        double worstNaive = 0;
        for (int i = 0; i < 3; i++) {
            RecordingVertexConsumer.Vertex v = rec.vertices.get(i);
            int src = i; // no flip: emitted order == index order
            double rx = prop.position.x - camX + model[src * 3];
            double ry = prop.position.y - camY + model[src * 3 + 1];
            double rz = prop.position.z - camZ + model[src * 3 + 2];
            assertEquals(rx, v.x, 2e-6, "x " + i);
            assertEquals(ry, v.y, 2e-6, "y " + i);
            assertEquals(rz, v.z, 2e-6, "z " + i);
            float naiveX = ((float) prop.position.x - (float) camX) + model[src * 3];
            float naiveZ = ((float) prop.position.z - (float) camZ) + model[src * 3 + 2];
            worstNaive = Math.max(worstNaive, Math.max(Math.abs(naiveX - rx), Math.abs(naiveZ - rz)));
        }
        assertTrue(worstNaive > 1e-3, "float-first subtraction would lose precision here: " + worstNaive);
    }

    @Test
    void emitIsAllocationFreeInSteadyState() {
        assumeRealAssets();
        PosedInstance pi = pose(cam, new PropDefinition());
        VertexEmitter emitter = new VertexEmitter();
        Matrix4f pose = new Matrix4f();
        Matrix3f normal = new Matrix3f();
        Matrix4f prop = pi.worldMatrixRelativeTo(1, 2, 3, new Matrix4f());
        VertexConsumer sink = new RecordingVertexConsumer() {
            @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
            @Override public VertexConsumer setUv(float u, float v) { return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        };
        int total = 0;
        for (int w = 0; w < 20; w++) {
            for (PosedPrimitive pp : pi.posedPrimitives()) {
                total += emitter.emit(pose, normal, prop, pp, false, 1, 1, 1, 1, true, OVERLAY, 0, sink);
            }
        }
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().threadId();
        long before = mx.getThreadAllocatedBytes(tid);
        int emitted = 0;
        for (int it = 0; it < 50; it++) {
            for (PosedPrimitive pp : pi.posedPrimitives()) {
                emitted += emitter.emit(pose, normal, prop, pp, (it & 1) == 1, 1, 1, 1, 1, true, OVERLAY, 0, sink);
            }
        }
        long allocated = mx.getThreadAllocatedBytes(tid) - before;
        assertEquals(50 * 1022 * 3, emitted);
        assertTrue(total > 0);
        assertTrue(allocated < 64 * 1024, "emit allocated " + allocated + " bytes for " + emitted + " vertices");
    }

    // ------------------------------------------------------------------ light

    @Test
    void lightCoordsPackingAndPropLightingModes() {
        int packed = PropLighting.packOverride(3, 12);
        assertEquals(3, LightCoordsUtil.block(packed));
        assertEquals(12, LightCoordsUtil.sky(packed));
        assertEquals((3 << 4) | (12 << 20), packed);
        int clamped = PropLighting.packOverride(20, -4);
        assertEquals(15, LightCoordsUtil.block(clamped));
        assertEquals(0, LightCoordsUtil.sky(clamped));
        assertEquals(LightCoordsUtil.FULL_BRIGHT, PropLighting.packOverride(15, 15));

        PropDefinition p = new PropDefinition();
        p.position = new Vector3d(10.5, 64.2, -3.5);
        double[] seen = new double[3];
        PropLighting.WorldLightSampler sampler = (x, y, z) -> {
            seen[0] = x;
            seen[1] = y;
            seen[2] = z;
            return LightCoordsUtil.pack(4, 9);
        };
        p.lightingMode = LightingMode.WORLD;
        assertEquals(LightCoordsUtil.pack(4, 9), PropLighting.lightFor(p, 10.5, 64.2, -3.5, sampler));
        assertArrayEquals(new double[] {10.5, 64.2, -3.5}, seen, 0.0);

        p.lightingMode = LightingMode.OFFSET;
        p.lightOffset = new float[] {0f, 2f, -1f};
        PropLighting.lightFor(p, 10.5, 64.2, -3.5, sampler);
        assertArrayEquals(new double[] {10.5, 66.2, -4.5}, seen, 1e-9);

        p.lightingMode = LightingMode.OVERRIDE;
        p.blockLightOverride = 6;
        p.skyLightOverride = 2;
        int o = PropLighting.lightFor(p, 0, 0, 0, sampler);
        assertEquals(6, LightCoordsUtil.block(o));
        assertEquals(2, LightCoordsUtil.sky(o));

        p.lightingMode = LightingMode.WORLD;
        assertEquals(LightCoordsUtil.FULL_BRIGHT, PropLighting.lightFor(p, 0, 0, 0, null), "no level -> full bright");
    }

    @Test
    void samplerPolicyHonoursPropFilterAndGltfHints() {
        assertEquals(new SamplerChoice(false, false, false), SamplerChoice.of(null, TextureFilter.LINEAR));
        assertEquals(new SamplerChoice(true, false, false), SamplerChoice.of(null, TextureFilter.NEAREST));
        SamplerHints pixelArt = new SamplerHints(SamplerHints.NEAREST, SamplerHints.NEAREST,
                SamplerHints.CLAMP_TO_EDGE, SamplerHints.MIRRORED_REPEAT);
        SamplerChoice c = SamplerChoice.of(pixelArt, TextureFilter.LINEAR);
        assertEquals(new SamplerChoice(true, true, false), c);
        assertEquals(3, c.bits());
    }
}
