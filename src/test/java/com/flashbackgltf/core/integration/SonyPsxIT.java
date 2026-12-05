package com.flashbackgltf.core.integration;

import static com.flashbackgltf.core.integration.IntegrationSupport.assertFiniteUnitNormals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.math.Bounds3d;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import java.util.HashSet;
import java.util.Set;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** End-to-end: unskinned SimLab PSX camera (matrix root, 12 rigid meshes at scale 0.0254). */
class SonyPsxIT {

    @Test
    void restPoseIsRigidAndSane() throws Exception {
        GltfAsset asset = IntegrationSupport.loadZip("sony-camera-psx-lowpoly.zip", "source/sony camera psx.glb");
        assertEquals(12, asset.meshes().size());
        PoseEvaluator ev = new PoseEvaluator(asset);
        PosedInstance p = ev.newInstance();
        ev.evaluate(new PropDefinition(), 0, p);
        assertTrue(p.visible());
        assertFiniteUnitNormals(p, 1e-3, "sony rest");

        assertEquals(12, p.posedPrimitives().length, "all 12 meshes posed");
        Set<Integer> meshes = new HashSet<>();
        Vector3f tmp = new Vector3f();
        for (PosedPrimitive pp : p.posedPrimitives()) {
            assertFalse(pp.skinned());
            meshes.add(pp.meshIndex());
            Matrix4f g = p.nodeGlobalMatrices()[pp.nodeIndex()];
            float[] src = pp.source().positions();
            float[] out = pp.posedPositions();
            for (int v = 0; v < src.length; v += 3) {
                g.transformPosition(src[v], src[v + 1], src[v + 2], tmp);
                assertEquals(tmp.x, out[v], 1e-5);
                assertEquals(tmp.y, out[v + 1], 1e-5);
                assertEquals(tmp.z, out[v + 2], 1e-5);
            }
        }
        assertEquals(12, meshes.size());

        Bounds3f mb = p.modelBounds();
        Bounds3d wb = p.worldBounds();
        double[] mExt = {mb.maxX() - mb.minX(), mb.maxY() - mb.minY(), mb.maxZ() - mb.minZ()};
        double[] wExt = {wb.maxX() - wb.minX(), wb.maxY() - wb.minY(), wb.maxZ() - wb.minZ()};
        for (int i = 0; i < 3; i++) {
            assertTrue(Double.isFinite(mExt[i]) && mExt[i] >= 0.01 && mExt[i] <= 5.0, "model extent " + i + " " + mb);
            assertTrue(Double.isFinite(wExt[i]) && wExt[i] >= 0.01 && wExt[i] <= 5.0, "world extent " + i + " " + wb);
            // Identity prop transform: world bounds equal model bounds.
            assertEquals(mExt[i], wExt[i], 1e-6);
        }

        // Placed prop: world bounds follow the prop transform.
        PropDefinition placed = new PropDefinition();
        placed.position.set(100.5, 64.0, -2000.25);
        placed.scale.set(2f, 2f, 2f);
        ev.evaluate(placed, 0, p);
        Bounds3d pw = p.worldBounds();
        assertEquals(mb.minX() * 2.0 + 100.5, pw.minX(), 1e-5);
        assertEquals(mb.maxZ() * 2.0 - 2000.25, pw.maxZ(), 1e-5);
    }
}
