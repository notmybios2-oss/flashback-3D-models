package com.flashbackgltf.core.integration;

import static com.flashbackgltf.core.integration.IntegrationSupport.assertFiniteUnitNormals;
import static com.flashbackgltf.core.integration.IntegrationSupport.propWithRotation;
import static com.flashbackgltf.core.integration.IntegrationSupport.snapshot;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfNode;
import com.flashbackgltf.core.asset.GltfSkin;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import java.util.ArrayList;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * End-to-end: the Sketchfab re-export of the CCTV camera (scene.gltf + scene.bin + external PNGs).
 * Joints: GLTF_created_0_rootJoint, b_root_2, b_pitch_1, b_yaw_0. Nodes 0 (Sketchfab_model,
 * rotX -90) and 2 (GLTF_SceneRootNode, rotX +90) are matrix-authored and cancel out.
 */
class SketchfabCctvIT {

    private static GltfAsset asset;
    private static PoseEvaluator evaluator;

    @BeforeAll
    static void load() throws Exception {
        asset = IntegrationSupport.loadZip("weathered_cctv_security_camera_rigged.zip", "scene.gltf");
        evaluator = new PoseEvaluator(asset);
    }

    private static List<String> jointNames() {
        GltfSkin skin = asset.skins().get(0);
        List<String> names = new ArrayList<>();
        for (int j : skin.joints()) names.add(asset.nodes().get(j).name());
        return names;
    }

    private static float[] raw(Matrix4f m) {
        return m.get(new float[16]);
    }

    private static void assertMatrixRootsExact(PosedInstance p, String ctx) {
        for (GltfNode n : asset.nodes()) {
            if (!n.hasMatrix() || n.parent() >= 0) continue;
            float[] expected = raw(n.restMatrix());
            float[] actual = raw(p.nodeGlobalMatrices()[n.index()]);
            for (int i = 0; i < 16; i++) {
                assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]),
                        ctx + ": matrix root " + n.name() + " element " + i);
            }
        }
    }

    @Test
    void restPose() {
        assertEquals(List.of("GLTF_created_0_rootJoint", "b_root_2", "b_pitch_1", "b_yaw_0"), jointNames());
        GltfNode root = asset.nodes().get(asset.sceneRoots()[0]);
        assertEquals("Sketchfab_model", root.name());
        assertTrue(root.hasMatrix(), "Sketchfab root is matrix-authored");
        assertTrue(asset.findNode("GLTF_SceneRootNode").hasMatrix());

        PosedInstance rest = evaluator.newInstance();
        evaluator.evaluate(new PropDefinition(), 0, rest);
        assertFiniteUnitNormals(rest, 1e-3, "rest");
        assertMatrixRootsExact(rest, "rest");
        assertEquals(5, rest.posedPrimitives().length);
        for (PosedPrimitive pp : rest.posedPrimitives()) assertTrue(pp.skinned());
        Bounds3f b = rest.modelBounds();
        assertEquals(0.1606, b.maxX() - b.minX(), 1e-3);
        assertEquals(0.3202, b.maxY() - b.minY(), 1e-3);
        assertEquals(0.4819, b.maxZ() - b.minZ(), 1e-3);
    }

    @Test
    void yawJointRotationAndMatchWithBlenderGlb() throws Exception {
        PosedInstance rest = evaluator.newInstance();
        evaluator.evaluate(new PropDefinition(), 0, rest);
        long[] restSnap = snapshot(rest);

        PosedInstance yawed = evaluator.newInstance();
        evaluator.evaluate(propWithRotation("b_yaw_0", 0f, 0f, 45f), 0, yawed);
        assertFiniteUnitNormals(yawed, 1e-3, "b_yaw_0 45");
        assertMatrixRootsExact(yawed, "b_yaw_0 45");
        double maxMove = 0;
        for (int k = 0; k < rest.posedPrimitives().length; k++) {
            float[] a = rest.posedPrimitives()[k].posedPositions();
            float[] c = yawed.posedPrimitives()[k].posedPositions();
            for (int v = 0; v < a.length / 3; v++) maxMove = Math.max(maxMove, IntegrationSupport.dist(a, c, v));
        }
        assertTrue(maxMove > 0.01, "farthest vertex moved " + maxMove);
        assertFalse(java.util.Arrays.equals(restSnap, snapshot(yawed)));

        // Same rig as the Blender GLB: identical rest and rotated bounds within 1e-5.
        GltfAsset glb = IntegrationSupport.loadZip("weathered-cctv-security-camera-rigged.zip",
                "source/security_cam.glb");
        PoseEvaluator ge = new PoseEvaluator(glb);
        PosedInstance gRest = ge.newInstance();
        ge.evaluate(new PropDefinition(), 0, gRest);
        PosedInstance gYaw = ge.newInstance();
        ge.evaluate(propWithRotation("b_yaw", 0f, 0f, 45f), 0, gYaw);
        assertBoundsNear(gRest.modelBounds(), rest.modelBounds());
        assertBoundsNear(gYaw.modelBounds(), yawed.modelBounds());

        // Back to zero on the same instance == rest.
        evaluator.evaluate(propWithRotation("b_yaw_0", 0f, 0f, 0f), 0, yawed);
        assertArrayEquals(restSnap, snapshot(yawed));
    }

    @Test
    void everyJointIsRotatableWithoutNaN() {
        for (String joint : jointNames()) {
            for (int axis = 0; axis < 3; axis++) {
                float[] e = new float[3];
                e[axis] = 60f;
                PosedInstance p = evaluator.newInstance();
                evaluator.evaluate(propWithRotation(joint, e[0], e[1], e[2]), 0, p);
                assertFiniteUnitNormals(p, 1e-3, joint + " axis " + axis);
                assertMatrixRootsExact(p, joint + " axis " + axis);
            }
        }
    }

    private static void assertBoundsNear(Bounds3f e, Bounds3f a) {
        float[] ev = {e.minX(), e.minY(), e.minZ(), e.maxX(), e.maxY(), e.maxZ()};
        float[] av = {a.minX(), a.minY(), a.minZ(), a.maxX(), a.maxY(), a.maxZ()};
        for (int i = 0; i < 6; i++) assertEquals(ev[i], av[i], 1e-5, "bounds component " + i + ": " + e + " vs " + a);
    }
}
