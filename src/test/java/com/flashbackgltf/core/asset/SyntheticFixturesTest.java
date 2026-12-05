package com.flashbackgltf.core.asset;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.TestAssets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Self-contained coverage of the synthetic binary fixtures (no test_models/ needed). */
class SyntheticFixturesTest {

    @TempDir
    Path tmp;

    @Test
    void riggedGlbLoadsSkinsAndAnimatesDeterministically() throws Exception {
        GltfAsset a = GltfLoader.loadGlb(TestAssets.riggedGlb(), "rig.glb", null);
        assertEquals(TestAssets.RIGGED_TRIANGLES, a.totalTriangleCount());
        assertEquals(1, a.skins().size());
        assertEquals(List.of(TestAssets.RIG_BONE_YAW, TestAssets.RIG_BONE_PITCH),
                List.of(a.nodes().get(a.skins().get(0).joints()[0]).name(),
                        a.nodes().get(a.skins().get(0).joints()[1]).name()));
        assertEquals(1, a.animations().size());
        assertEquals(TestAssets.RIG_CLIP, a.animations().get(0).name());
        assertEquals(1f, a.animations().get(0).durationSeconds(), 1e-6f);

        PoseEvaluator ev = new PoseEvaluator(a);
        PropDefinition rest = new PropDefinition();
        PosedInstance p0 = ev.newInstance();
        ev.evaluate(rest, 0, p0);
        float[] restPos = p0.posedPrimitives()[0].posedPositions().clone();
        // top vertex (index 4: (0,2,0)) follows b_pitch: an Euler override of 90 deg about Z moves it
        PropDefinition bent = new PropDefinition();
        bent.nodeRotationTracks.put(TestAssets.RIG_BONE_PITCH, new com.flashbackgltf.core.timeline.KeyframeTrack<>(
                List.of(new com.flashbackgltf.core.timeline.Keyframe<>(0.0, new org.joml.Vector3f(0, 0, 90),
                        com.flashbackgltf.core.timeline.InterpolationMode.LINEAR))));
        PosedInstance p1 = ev.newInstance();
        ev.evaluate(bent, 0, p1);
        float[] bentPos = p1.posedPrimitives()[0].posedPositions();
        assertEquals(restPos[0], bentPos[0], 1e-6f, "root vertex (100% b_yaw) unchanged");
        assertEquals(-1f, bentPos[12], 1e-4f, "top vertex rotated about the b_pitch joint (0,1,0)");
        assertEquals(1f, bentPos[13], 1e-4f);

        PosedInstance again = ev.newInstance();
        ev.evaluate(bent, 0, again);
        assertArrayEquals(bentPos, again.posedPrimitives()[0].posedPositions(), "bit-identical re-evaluation");
    }

    @Test
    void embeddedPngAndJpegTexturesAreLoadedFromBufferViews() throws Exception {
        for (boolean jpeg : new boolean[] {false, true}) {
            GltfAsset a = GltfLoader.loadGlb(TestAssets.texturedGlb(jpeg), "tex.glb", null);
            assertEquals(TestAssets.TEXTURED_TRIANGLES, a.totalTriangleCount());
            assertEquals(1, a.images().size());
            GltfImageData img = a.images().get(0);
            assertEquals(jpeg ? "image/jpeg" : "image/png", img.mimeType());
            assertEquals(!jpeg, img.isPng());
            int[] size = AssetTestSupport.imageSize(img.bytes());
            assertNotNull(size, "decodable header");
            assertArrayEquals(new int[] {4, 2}, size);
            GltfMaterial m = a.materials().get(0);
            assertNotNull(m.baseColorTexture());
            assertEquals(0, m.baseColorTexture().imageIndex());
            assertEquals(8, a.meshes().get(0).primitives().get(0).texCoords0().length, "4 UVs");
        }
    }

    @Test
    void multiModelZipListsEveryEntryAndLoadsBySubPath() throws Exception {
        Path zip = TestAssets.multiModelZip(tmp.resolve("pack.zip"));
        List<String> entries = GltfLoader.listModelEntries(zip);
        assertEquals(List.of("a.glb", "sub/b.glb"), entries);
        assertFalse(GltfLoader.isUnambiguous(entries));
        GltfLoadException ex = assertThrows(GltfLoadException.class, () -> GltfLoader.loadFromZip(zip, null));
        assertTrue(ex.getMessage().contains("ambiguous"), ex.getMessage());
        assertEquals(TestAssets.RIGGED_TRIANGLES, GltfLoader.loadFromZip(zip, "a.glb").totalTriangleCount());
        assertEquals(TestAssets.TEXTURED_TRIANGLES, GltfLoader.loadFromZip(zip, "sub/b.glb").totalTriangleCount());

        Path single = TestAssets.writeZip(tmp.resolve("one.zip"),
                Map.of("models/only.glb", TestAssets.texturedGlb(true), "__MACOSX/models/._only.glb", new byte[] {1}));
        List<String> one = GltfLoader.listModelEntries(single);
        assertEquals(List.of("models/only.glb"), one, "resource forks ignored");
        assertTrue(GltfLoader.isUnambiguous(one));
        assertEquals(TestAssets.TEXTURED_TRIANGLES, GltfLoader.loadFromZip(single, null).totalTriangleCount());
    }
}
