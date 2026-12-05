package com.flashbackgltf.core.integration;

import static com.flashbackgltf.core.integration.IntegrationSupport.assertFiniteUnitNormals;
import static com.flashbackgltf.core.integration.IntegrationSupport.dist;
import static com.flashbackgltf.core.integration.IntegrationSupport.propWithRotation;
import static com.flashbackgltf.core.integration.IntegrationSupport.snapshot;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfNode;
import com.flashbackgltf.core.asset.GltfPrimitive;
import com.flashbackgltf.core.asset.GltfSkin;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.PlayMode;
import java.util.List;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * End-to-end: real Blender-exported rigged CCTV camera (source/security_cam.glb) through the loader,
 * pose evaluator and CPU skinner.
 *
 * <p>Rig facts (measured, asserted below): hierarchy Armature -> b_root -> b_pitch -> b_yaw; skin
 * joints [b_root, b_pitch, b_yaw]. Rest globals: b_root at origin (local Y = model +Z),
 * b_pitch at (-0.0024, 0.1098, 0.2294) with identity global rotation (local X = model +X, the
 * horizontal pitch axis), b_yaw at (-0.0024, 0.2184, 0.2311) with local Z = model +Y (vertical yaw
 * axis). Every vertex has exactly one influence: 88 vertices b_root (wall mount), 83 b_pitch
 * (arm), 796 b_yaw (housing, glass, ring, lens interior). The wall plate sits at model z = 0
 * (glTF Y-up frame; Blender's Z-up frame maps to glTF Y, where min is -0.039).
 */
class SecurityCamSkinningIT {

    private static final String ZIP = "weathered-cctv-security-camera-rigged.zip";
    private static final String ENTRY = "source/security_cam.glb";
    private static final double MOVE_MIN = 0.01;
    private static final double FIXED_TOL = 1e-5;

    private static GltfAsset asset;
    private static PoseEvaluator evaluator;
    private static int jRoot;
    private static int jPitch;
    private static int jYaw;

    @BeforeAll
    static void load() throws Exception {
        asset = IntegrationSupport.loadZip(ZIP, ENTRY);
        evaluator = new PoseEvaluator(asset);
        GltfSkin skin = asset.skins().get(0);
        jRoot = jointIndex(skin, "b_root");
        jPitch = jointIndex(skin, "b_pitch");
        jYaw = jointIndex(skin, "b_yaw");
    }

    private static int jointIndex(GltfSkin skin, String name) {
        GltfNode n = asset.findNode(name);
        assertNotNull(n, name);
        for (int j = 0; j < skin.joints().length; j++) {
            if (skin.joints()[j] == n.index()) return j;
        }
        throw new AssertionError(name + " is not a joint");
    }

    /** Joint index of the single non-zero influence of a vertex, or -1 if it is blended. */
    private static int soleJoint(GltfPrimitive src, int v) {
        int joint = -1;
        for (int k = 0; k < 4; k++) {
            if (src.weights0()[v * 4 + k] != 0f) {
                if (joint >= 0) return -1;
                if (src.weights0()[v * 4 + k] != 1f) return -1;
                joint = src.joints0()[v * 4 + k];
            }
        }
        return joint;
    }

    private static PosedInstance pose(PropDefinition d, double tick) {
        PosedInstance p = evaluator.newInstance();
        evaluator.evaluate(d, tick, p);
        return p;
    }

    @Test
    void restPoseBoundsAndRigLayout() {
        assertEquals(1, asset.skins().size());
        assertEquals(List.of(0, 1, 2), List.of(jRoot, jPitch, jYaw), "joint order b_root, b_pitch, b_yaw");
        GltfNode root = asset.findNode("b_root");
        GltfNode pitch = asset.findNode("b_pitch");
        GltfNode yaw = asset.findNode("b_yaw");
        assertEquals(root.index(), pitch.parent(), "b_pitch is a child of b_root");
        assertEquals(pitch.index(), yaw.parent(), "b_yaw is a child of b_pitch");

        PosedInstance rest = pose(new PropDefinition(), 0);
        assertFiniteUnitNormals(rest, 1e-3, "rest");
        Bounds3f b = rest.modelBounds();
        assertNear(0.16, b.maxX() - b.minX(), 0.15, "x extent");
        assertNear(0.32, b.maxY() - b.minY(), 0.15, "y extent");
        assertNear(0.48, b.maxZ() - b.minZ(), 0.15, "z extent");
        assertEquals(0.0, b.minZ(), 1e-6, "wall plate at model z = 0");

        Matrix4f[] g = rest.nodeGlobalMatrices();
        Vector3f pitchX = g[pitch.index()].transformDirection(new Vector3f(1, 0, 0));
        assertTrue(pitchX.distance(1, 0, 0) < 1e-5, "b_pitch local X = model +X: " + pitchX);
        Vector3f yawZ = g[yaw.index()].transformDirection(new Vector3f(0, 0, 1));
        assertTrue(yawZ.distance(0, 1, 0) < 1e-5, "b_yaw local Z = model +Y (vertical): " + yawZ);
        Vector3f yawPos = g[yaw.index()].getTranslation(new Vector3f());
        assertTrue(yawPos.distance(-0.0024f, 0.2184f, 0.2311f) < 1e-3, "b_yaw head " + yawPos);

        // Influence census and the "mount near z = 0" claim.
        int[] counts = new int[3];
        double minNonRootZ = Double.POSITIVE_INFINITY;
        for (PosedPrimitive pp : rest.posedPrimitives()) {
            assertTrue(pp.skinned());
            GltfPrimitive src = pp.source();
            float[] pos = pp.posedPositions();
            for (int v = 0; v < src.vertexCount(); v++) {
                int j = soleJoint(src, v);
                assertTrue(j >= 0, "vertex " + v + " is blended");
                counts[j]++;
                if (j != jRoot) minNonRootZ = Math.min(minNonRootZ, pos[v * 3 + 2]);
                // Bind pose == rest pose: skinning at rest reproduces the authored positions.
                for (int c = 0; c < 3; c++) {
                    assertEquals(src.positions()[v * 3 + c], pos[v * 3 + c], 1e-5, "rest skin vertex " + v);
                }
            }
        }
        assertArrayEquals(new int[] {88, 83, 796}, counts, "single-influence counts per joint");
        assertTrue(minNonRootZ > 0.045, "every vertex with z < 0.045 belongs to b_root; min other z " + minNonRootZ);
    }

    @Test
    void yawAboutVerticalMovesHousingOnly() {
        PosedInstance rest = pose(new PropDefinition(), 0);
        PosedInstance yawed = pose(propWithRotation("b_yaw", 0f, 0f, 45f), 0);
        assertFiniteUnitNormals(yawed, 1e-3, "yaw 45");
        double maxMove = 0;
        for (int k = 0; k < rest.posedPrimitives().length; k++) {
            PosedPrimitive a = rest.posedPrimitives()[k];
            float[] pa = a.posedPositions();
            float[] pb = yawed.posedPrimitives()[k].posedPositions();
            for (int v = 0; v < a.vertexCount(); v++) {
                int j = soleJoint(a.source(), v);
                double d = dist(pa, pb, v);
                if (j == jYaw) {
                    maxMove = Math.max(maxMove, d);
                    assertEquals(pa[v * 3 + 1], pb[v * 3 + 1], FIXED_TOL, "yaw keeps height (vertical axis)");
                } else {
                    assertTrue(d <= FIXED_TOL, "joint " + j + " vertex " + v + " moved " + d + " under yaw");
                }
            }
        }
        assertTrue(maxMove > MOVE_MIN, "farthest b_yaw vertex moved " + maxMove);
    }

    @Test
    void pitchAboutHorizontalMovesArmAndHousing() {
        PosedInstance rest = pose(new PropDefinition(), 0);
        PosedInstance pitched = pose(propWithRotation("b_pitch", 30f, 0f, 0f), 0);
        assertFiniteUnitNormals(pitched, 1e-3, "pitch 30");
        double maxMove = 0;
        for (int k = 0; k < rest.posedPrimitives().length; k++) {
            PosedPrimitive a = rest.posedPrimitives()[k];
            float[] pa = a.posedPositions();
            float[] pb = pitched.posedPrimitives()[k].posedPositions();
            for (int v = 0; v < a.vertexCount(); v++) {
                int j = soleJoint(a.source(), v);
                double d = dist(pa, pb, v);
                if (j == jRoot) {
                    assertTrue(d <= FIXED_TOL, "b_root vertex " + v + " moved " + d + " under pitch");
                } else {
                    maxMove = Math.max(maxMove, d);
                    assertEquals(pa[v * 3], pb[v * 3], FIXED_TOL, "pitch about model X keeps x");
                }
            }
        }
        assertTrue(maxMove > MOVE_MIN, "farthest b_pitch/b_yaw vertex moved " + maxMove);
    }

    @Test
    void returningToZeroReproducesRestBitIdentically() {
        long[] rest = snapshot(pose(new PropDefinition(), 0));

        PosedInstance reused = evaluator.newInstance();
        PropDefinition both = new PropDefinition();
        both.nodeRotationTracks.put("b_yaw", IntegrationSupport.constantEuler(0f, 0f, 45f));
        both.nodeRotationTracks.put("b_pitch", IntegrationSupport.constantEuler(30f, 0f, 0f));
        evaluator.evaluate(both, 0, reused);
        assertFiniteUnitNormals(reused, 1e-3, "yaw+pitch");
        evaluator.evaluate(propWithRotation("b_yaw", 0f, 0f, 0f), 0, reused);
        assertArrayEquals(rest, snapshot(reused), "explicit 0 deg override == rest");

        // Animated round trip 0 -> 45 -> 0 deg on both bones.
        PropDefinition anim = new PropDefinition();
        for (String bone : new String[] {"b_yaw", "b_pitch"}) {
            anim.nodeRotationTracks.put(bone, new KeyframeTrack<>(List.of(
                    new Keyframe<>(0.0, new Vector3f(), InterpolationMode.SMOOTH),
                    new Keyframe<>(20.0, new Vector3f(30f, 0f, 45f), InterpolationMode.LINEAR),
                    new Keyframe<>(40.0, new Vector3f(), InterpolationMode.LINEAR))));
        }
        for (double t = 0; t <= 40; t += 2.5) {
            evaluator.evaluate(anim, t, reused);
            assertFiniteUnitNormals(reused, 1e-3, "anim tick " + t);
        }
        evaluator.evaluate(anim, 40.0, reused);
        assertArrayEquals(rest, snapshot(reused), "tick 40 (back at 0 deg) == rest");
        evaluator.evaluate(anim, 0.0, reused);
        assertArrayEquals(rest, snapshot(reused), "tick 0 == rest");
    }

    @Test
    void embeddedAnimationsIfAny() {
        // The Blender export has no animations; if a future asset revision adds some, sweep them.
        for (int a = 0; a < asset.animations().size(); a++) {
            PropDefinition d = new PropDefinition();
            d.clipName = asset.animations().get(a).name();
            d.playMode = PlayMode.LOOP;
            PosedInstance p = evaluator.newInstance();
            for (double t = 0; t <= 200; t += 0.5) {
                evaluator.evaluate(d, t, p);
                assertFiniteUnitNormals(p, 1e-3, d.clipName + " tick " + t);
            }
        }
        assertEquals(0, asset.animations().size(), "security_cam.glb ships without animations");
    }

    private static void assertNear(double expected, double actual, double relTol, String what) {
        assertTrue(Math.abs(actual - expected) <= expected * relTol, what + ": " + actual + " vs ~" + expected);
    }
}
