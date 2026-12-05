package com.flashbackgltf.client.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

class GizmoMathTest {

    private static final double CAM_X = 125_000.0, CAM_Y = 62.0, CAM_Z = -98_004.0;

    @Test
    void viewMatrixIsTheConjugateOfFlashbacksViewToWorldQuaternion() {
        // Camera yawed 90 deg left (+Y): view-space forward (0,0,-1) maps to world (-1,0,0).
        Quaternionf viewToWorld = new Quaternionf().rotateY((float) Math.toRadians(90));
        Vector3f fwdWorld = viewToWorld.transform(new Vector3f(0, 0, -1));
        assertEquals(-1f, fwdWorld.x, 1e-6f);
        Matrix4f view = GizmoMath.viewMatrix(viewToWorld, new Matrix4f());
        Vector3f back = view.transformDirection(new Vector3f(fwdWorld));
        assertEquals(0f, back.x, 1e-6f);
        assertEquals(0f, back.y, 1e-6f);
        assertEquals(-1f, back.z, 1e-6f, "world forward maps back to view -Z");
        // Camera-relative: the camera sits at the origin (no translation in the view matrix).
        Vector3f t = view.getTranslation(new Vector3f());
        assertEquals(0f, t.length(), 0f);
        // Pitched + yawed: view * viewToWorld == identity.
        Quaternionf q = new Quaternionf().rotateY(0.7f).rotateX(-0.4f);
        Matrix4f id = GizmoMath.viewMatrix(q, new Matrix4f()).rotate(q);
        assertTrue(id.equals(new Matrix4f(), 1e-6f));
    }

    @Test
    void modelMatrixRoundTripHasNoFloat32LossAtLargeCoordinates() {
        Vector3d pos = new Vector3d(125_000.5, 64.0, -98_000.25);
        Quaternionf rot = new Quaternionf().rotateXYZ(0.3f, -1.1f, 0.25f);
        Vector3f scale = new Vector3f(2f, 0.5f, 1.25f);
        float[] model = GizmoMath.modelMatrix(pos, rot, scale, CAM_X, CAM_Y, CAM_Z, new float[16]);
        assertEquals(0.5f, model[12], 0f);
        assertEquals(2.0f, model[13], 0f);
        assertEquals(3.75f, model[14], 0f);

        Vector3d p = new Vector3d();
        Quaternionf r = new Quaternionf();
        Vector3f s = new Vector3f();
        GizmoMath.decompose(model, CAM_X, CAM_Y, CAM_Z, p, r, s);
        assertEquals(pos.x, p.x, 0.0, "exact x");
        assertEquals(pos.y, p.y, 0.0, "exact y");
        assertEquals(pos.z, p.z, 0.0, "exact z");
        assertEquals(scale.x, s.x, 1e-5f);
        assertEquals(scale.y, s.y, 1e-5f);
        assertEquals(scale.z, s.z, 1e-5f);
        assertTrue(GizmoMath.sameRotation(rot, r, 1e-6f), "rotation " + r + " vs " + rot);

        // A 1/16 nudge far from the origin survives exactly (absolute float32 would round it away).
        model[12] += 0.0625f;
        GizmoMath.decompose(model, CAM_X, CAM_Y, CAM_Z, p, r, s);
        assertEquals(125_000.5625, p.x, 0.0);
        float naive = (float) 125_000.5 + 0.0001f;
        assertEquals(125_000.5f, naive, 0f, "absolute float32 loses sub-millimetre edits at 125k");
    }

    @Test
    void recomposeDecomposeAgreesWithJomlForImGuizmoColumnMajorLayout() {
        Matrix4f m = new Matrix4f().translationRotateScale(1, 2, 3, 0, 0, 0, 1, 1, 1, 1);
        float[] arr = GizmoMath.toArray(m);
        assertArrayEquals(new float[] {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 1, 2, 3, 1}, arr, 0f,
                "column-major: translation in elements 12..14");
    }

    @Test
    void snapRoundsToSixteenthBlockAndValues() {
        assertEquals(0.0625f, GizmoMath.SNAP_SIXTEENTH, 0f);
        assertEquals(1.0 / 16.0, GizmoMath.snap(0.07, 0.0625), 0.0);
        assertEquals(0.0, GizmoMath.snap(0.03, 0.0625), 0.0);
        assertEquals(125_000.5, GizmoMath.snap(125_000.52, 0.0625), 0.0);
        assertEquals(-98_000.25, GizmoMath.snap(-98_000.27, 0.0625), 0.0);
        assertEquals(3.0, GizmoMath.snap(2.6, 1.0), 0.0);
        assertEquals(0.123, GizmoMath.snap(0.123, 0), 0.0, "step 0 = no snap");
        assertArrayEquals(new float[] {0.0625f, 0.0625f, 0.0625f},
                GizmoMath.snapValues(EditorUiController.GizmoOp.TRANSLATE, 0.0625f), 0f);
        assertArrayEquals(new float[] {15f, 15f, 15f},
                GizmoMath.snapValues(EditorUiController.GizmoOp.ROTATE, 0.0625f), 0f);
        assertArrayEquals(new float[] {0.0625f, 0.0625f, 0.0625f},
                GizmoMath.snapValues(EditorUiController.GizmoOp.SCALE, 1f), 0f);
        assertEquals(1f, EditorUiController.SnapMode.BLOCK.step, 0f);
        assertEquals(0.0625f, EditorUiController.SnapMode.SIXTEENTH.step, 0f);
    }

    @Test
    void eulerQuaternionRoundTripForSecurityCamBones() {
        // b_pitch tilts around local X, b_yaw pans around local Z (see SecurityCamSkinningIT rig facts).
        Vector3f[] cases = {
            new Vector3f(-35f, 0f, 0f),   // b_pitch down
            new Vector3f(0f, 0f, 120f),   // b_yaw pan
            new Vector3f(20f, -45f, 75f),
            new Vector3f(0f, 0f, 0f),
        };
        for (Vector3f deg : cases) {
            Quaternionf q = GizmoMath.eulerDegreesToQuat(deg, new Quaternionf());
            Quaternionf expected = new Quaternionf().rotationXYZ((float) Math.toRadians(deg.x),
                    (float) Math.toRadians(deg.y), (float) Math.toRadians(deg.z));
            assertTrue(GizmoMath.sameRotation(expected, q, 1e-7f), "matches the evaluator's rotationXYZ");
            Vector3f back = GizmoMath.quatToEulerDegrees(q, new Vector3f());
            assertEquals(deg.x, back.x, 1e-3f, "x of " + deg);
            assertEquals(deg.y, back.y, 1e-3f, "y of " + deg);
            assertEquals(deg.z, back.z, 1e-3f, "z of " + deg);
        }
        // Pure pitch rotates +Y toward +Z/-Z; pure yaw keeps the Z axis fixed.
        Quaternionf pitch = GizmoMath.eulerDegreesToQuat(new Vector3f(90, 0, 0), new Quaternionf());
        Vector3f y = pitch.transform(new Vector3f(0, 1, 0));
        assertEquals(1f, y.z, 1e-6f);
        Quaternionf yaw = GizmoMath.eulerDegreesToQuat(new Vector3f(0, 0, 120), new Quaternionf());
        Vector3f z = yaw.transform(new Vector3f(0, 0, 1));
        assertEquals(1f, z.z, 1e-6f);
    }

    @Test
    void visibilityGateTruthTable() {
        int shown = 0;
        for (int bits = 0; bits < 16; bits++) {
            boolean inReplay = (bits & 1) != 0;
            boolean exporting = (bits & 2) != 0;
            boolean hideGui = (bits & 4) != 0;
            boolean active = (bits & 8) != 0;
            boolean v = GizmoMath.editorVisible(inReplay, exporting, hideGui, active);
            assertEquals(inReplay && !exporting && !hideGui && active, v, "bits " + bits);
            if (v) {
                shown++;
            }
        }
        assertEquals(1, shown, "exactly one of 16 combinations shows the editor");
        assertFalse(GizmoMath.editorVisible(true, true, false, true), "hidden while exporting");
        assertFalse(GizmoMath.editorVisible(true, false, true, true), "hidden with F1");
        assertFalse(GizmoMath.editorVisible(true, false, false, false), "hidden when ReplayUI inactive");
        assertFalse(GizmoMath.editorVisible(false, false, false, true), "hidden outside a replay");
    }

    @Test
    void outlineProjectionClipsNearPlaneAndViewport() {
        Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 1000f);
        Matrix4f view = GizmoMath.viewMatrix(new Quaternionf(), new Matrix4f());
        Matrix4f vp = proj.mul(view, new Matrix4f());
        GizmoMath.Rect rect = new GizmoMath.Rect(100, 50, 1600, 900);

        // Point straight ahead lands in the centre of the viewport.
        Vector4f clip = GizmoMath.toClip(vp, 0, 0, -10, new Vector4f());
        assertTrue(clip.w > GizmoMath.MIN_CLIP_W);
        float[] s = new float[2];
        GizmoMath.clipToScreen(clip, rect, s);
        assertEquals(900f, s[0], 1e-3f);
        assertEquals(500f, s[1], 1e-3f);

        float[] seg = new float[4];
        assertFalse(GizmoMath.projectSegment(vp, rect, 0, 0, 5, 1, 0, 5, seg), "fully behind the camera");
        assertTrue(GizmoMath.projectSegment(vp, rect, 0, 0, -5, 0, 0, 5, seg), "crosses the near plane");
        for (float f : seg) {
            assertTrue(Float.isFinite(f));
        }
        assertTrue(seg[0] >= rect.x() && seg[0] <= rect.x() + rect.w() && seg[1] >= rect.y()
                && seg[1] <= rect.y() + rect.h(), "clipped into the viewport");
        assertTrue(GizmoMath.projectSegment(vp, rect, -1000, 0, -10, 1000, 0, -10, seg), "wide segment clipped");
        assertEquals(rect.x(), Math.min(seg[0], seg[2]), 1e-2f);
        assertEquals(rect.x() + rect.w(), Math.max(seg[0], seg[2]), 1e-2f);

        float[] c = GizmoMath.boxCorners(0, 0, 0, 1, 2, 3);
        assertEquals(24, c.length);
        assertEquals(24, GizmoMath.BOX_EDGES.length);
        for (int i = 0; i < GizmoMath.BOX_EDGES.length; i += 2) {
            int a = GizmoMath.BOX_EDGES[i], b = GizmoMath.BOX_EDGES[i + 1];
            assertEquals(1, Integer.bitCount(a ^ b), "edge differs in one axis");
        }
        assertNotEquals(c[0], c[21]);
    }

    // ------------------------------------------------------------------ 3D prop picking (ray vs OBB)

    private static final com.flashbackgltf.core.math.Bounds3f UNIT =
            new com.flashbackgltf.core.math.Bounds3f(-0.5f, 0f, -0.5f, 0.5f, 1f, 0.5f);

    private static org.joml.Matrix4d world(double x, double y, double z, Quaternionf r, float s) {
        return new org.joml.Matrix4d().translationRotateScale(x, y, z, r.x, r.y, r.z, r.w, s, s, s);
    }

    @Test
    void rayObbHitsTranslatedRotatedAndScaledBounds() {
        Vector3d cam = new Vector3d(CAM_X, CAM_Y, CAM_Z);
        Vector3d fwd = new Vector3d(0, 0, -1);
        // translated far from the origin: front face (z = +0.5) at 10 blocks
        org.joml.Matrix4d t = world(CAM_X, CAM_Y - 0.5, CAM_Z - 10.5, new Quaternionf(), 1f);
        assertEquals(10.0, GizmoMath.rayObb(cam, fwd, t, UNIT), 1e-9);
        // scaled x4: half-depth 2 -> front face at 8.5
        org.joml.Matrix4d s = world(CAM_X, CAM_Y - 2, CAM_Z - 10.5, new Quaternionf(), 4f);
        assertEquals(8.5, GizmoMath.rayObb(cam, fwd, s, UNIT), 1e-9);
        // rotated 45 deg about Y: the corner points at the camera, at 10.5 - sqrt(0.5)
        org.joml.Matrix4d r = world(CAM_X, CAM_Y - 0.5, CAM_Z - 10.5, new Quaternionf().rotateY((float) Math.toRadians(45)), 1f);
        assertEquals(10.5 - Math.sqrt(0.5), GizmoMath.rayObb(cam, fwd, r, UNIT), 1e-6);
        // a ray passing beside the rotated box (x offset 0.6 > 0.5 but < corner 0.707) still hits the corner region
        Vector3d side = new Vector3d(CAM_X + 0.6, CAM_Y, CAM_Z);
        assertTrue(Double.isNaN(GizmoMath.rayObb(side, fwd, t, UNIT)), "axis-aligned box missed at x+0.6");
        assertFalse(Double.isNaN(GizmoMath.rayObb(side, fwd, r, UNIT)), "rotated box (diagonal 0.707) hit at x+0.6");
        // non-normalized direction keeps t in world units of that direction
        assertEquals(5.0, GizmoMath.rayObb(cam, new Vector3d(0, 0, -2), t, UNIT), 1e-9);
    }

    @Test
    void rayObbRejectsBoxesBehindTheCameraAndHandlesInsideAndDegenerateCases() {
        Vector3d cam = new Vector3d(0, 0.5, 0);
        Vector3d fwd = new Vector3d(0, 0, -1);
        org.joml.Matrix4d behind = world(0, 0, 5, new Quaternionf(), 1f);
        assertTrue(Double.isNaN(GizmoMath.rayObb(cam, fwd, behind, UNIT)), "box behind the camera");
        org.joml.Matrix4d around = world(0, 0, 0, new Quaternionf(), 1f);
        assertEquals(0.0, GizmoMath.rayObb(cam, fwd, around, UNIT), 0.0, "camera inside the box");
        org.joml.Matrix4d flat = new org.joml.Matrix4d().scaling(1, 0, 1);
        assertTrue(Double.isNaN(GizmoMath.rayObb(cam, fwd, flat, UNIT)), "zero scale cannot be inverted");
        assertTrue(Double.isNaN(GizmoMath.rayObb(cam, fwd, around, com.flashbackgltf.core.math.Bounds3f.EMPTY)));
        // parallel ray outside a slab
        assertTrue(Double.isNaN(GizmoMath.rayObb(new Vector3d(0, 3, 0), fwd, world(0, 0, -5, new Quaternionf(), 1f), UNIT)));
    }

    @Test
    void pickReturnsTheClosestHitAndBreaksTiesBySmallerVolume() {
        Vector3d cam = new Vector3d(CAM_X, CAM_Y + 0.5, CAM_Z);
        Vector3d fwd = new Vector3d(0, 0, -1);
        var near = new GizmoMath.PickCandidate("near", world(CAM_X, CAM_Y, CAM_Z - 5.5, new Quaternionf(), 1f), UNIT);
        var far = new GizmoMath.PickCandidate("far", world(CAM_X, CAM_Y, CAM_Z - 20.5, new Quaternionf(), 1f), UNIT);
        assertEquals("near", GizmoMath.pick(cam, fwd, List.of(far, near), Double.POSITIVE_INFINITY));
        assertEquals("near", GizmoMath.pick(cam, fwd, List.of(near, far), Double.POSITIVE_INFINITY));

        // same front face distance: a big box and a small box sharing the face plane -> smaller wins
        var big = new GizmoMath.PickCandidate("big", new org.joml.Matrix4d().translation(CAM_X, CAM_Y, CAM_Z - 5)
                .scale(1, 1, 1), new com.flashbackgltf.core.math.Bounds3f(-2f, -1f, -4f, 2f, 3f, 0f));
        var small = new GizmoMath.PickCandidate("small", new org.joml.Matrix4d().translation(CAM_X, CAM_Y, CAM_Z - 5),
                new com.flashbackgltf.core.math.Bounds3f(-0.25f, 0f, -0.5f, 0.25f, 1f, 0f));
        assertEquals("small", GizmoMath.pick(cam, fwd, List.of(big, small), Double.POSITIVE_INFINITY));
        assertEquals("small", GizmoMath.pick(cam, fwd, List.of(small, big), Double.POSITIVE_INFINITY));
    }

    @Test
    void pickIsCutOffByACloserBlockHitAndIgnoresMisses() {
        Vector3d cam = new Vector3d(10, 64.5, 10);
        Vector3d fwd = new Vector3d(0, 0, -1);
        var prop = new GizmoMath.PickCandidate("p", world(10, 64, 0 - 0.5 + 10 - 10, new Quaternionf(), 1f), UNIT);
        // front face at z = 0 -> t = 10
        assertEquals("p", GizmoMath.pick(cam, fwd, List.of(prop), 12.0), "block behind the prop");
        assertEquals(null, GizmoMath.pick(cam, fwd, List.of(prop), 6.0), "block wall in front of the prop");
        assertEquals(null, GizmoMath.pick(cam, fwd, List.of(prop), 10.0), "hit exactly at the block face loses");
        assertEquals(null, GizmoMath.pick(cam, new Vector3d(0, 0, 1), List.of(prop), Double.POSITIVE_INFINITY),
                "prop behind the camera");
        assertEquals(null, GizmoMath.pick(cam, fwd, List.of(), Double.POSITIVE_INFINITY));
    }

    // ------------------------------------------------------------------ M6: B5 / B6 / B7

    @Test
    void enclosingPropsNeverHideExteriorHitsInsideThem() {
        Vector3d cam = new Vector3d(CAM_X, CAM_Y + 0.5, CAM_Z);
        Vector3d fwd = new Vector3d(0, 0, -1);
        // a 40-block "room" around the camera and a small prop 5 blocks ahead inside it
        var room = new GizmoMath.PickCandidate("room", world(CAM_X, CAM_Y - 10, CAM_Z, new Quaternionf(), 40f), UNIT);
        var inner = new GizmoMath.PickCandidate("inner", world(CAM_X, CAM_Y, CAM_Z - 5.5, new Quaternionf(), 1f), UNIT);
        assertEquals("inner", GizmoMath.pick(cam, fwd, List.of(room, inner), Double.POSITIVE_INFINITY));
        assertEquals("inner", GizmoMath.pick(cam, fwd, List.of(inner, room), Double.POSITIVE_INFINITY));
        double[] in = new double[2];
        assertTrue(GizmoMath.rayObbInterval(cam, fwd, room.world(), room.bounds(), in));
        assertTrue(in[0] < 0 && in[1] > 0, "camera inside: tEntry < 0 < tExit");
        // only enclosing boxes: the one whose far wall is closest (the tighter one) wins
        var stage = new GizmoMath.PickCandidate("stage", world(CAM_X, CAM_Y - 2, CAM_Z, new Quaternionf(), 6f), UNIT);
        assertEquals("stage", GizmoMath.pick(cam, fwd, List.of(room, stage), Double.POSITIVE_INFINITY));
        assertEquals("room", GizmoMath.pick(cam, fwd, List.of(room), 3.0), "enclosing prop stays clickable");
        // an exterior hit behind a block wall is rejected, then the enclosing prop is picked
        assertEquals("room", GizmoMath.pick(cam, fwd, List.of(room, inner), 2.0));
    }

    @Test
    void scaleIsClampedAwayFromZeroKeepingItsSign() {
        Vector3f v = GizmoMath.clampScale(new Vector3f(0f, -0f, -1e-9f));
        assertEquals(GizmoMath.MIN_ABS_SCALE, v.x, 0f);
        assertEquals(GizmoMath.MIN_ABS_SCALE, v.y, 0f);
        assertEquals(-GizmoMath.MIN_ABS_SCALE, v.z, 0f);
        assertEquals(new Vector3f(2f, -0.5f, 1e-4f), GizmoMath.clampScale(new Vector3f(2f, -0.5f, 1e-4f)));
        assertEquals(GizmoMath.MIN_ABS_SCALE, GizmoMath.clampScale(new Vector3f(Float.NaN, 1, 1)).x, 0f);

        // ImGuizmo squashing Y to 0 never yields a degenerate (invisible, unpickable) prop
        float[] model = GizmoMath.modelMatrix(new Vector3d(CAM_X, CAM_Y, CAM_Z), new Quaternionf(),
                new Vector3f(1f, 0f, 1f), CAM_X, CAM_Y, CAM_Z, new float[16]);
        Vector3d p = new Vector3d();
        Quaternionf r = new Quaternionf();
        Vector3f s = new Vector3f();
        GizmoMath.decompose(model, CAM_X, CAM_Y, CAM_Z, p, r, s, new Vector3f(1f));
        assertEquals(GizmoMath.MIN_ABS_SCALE, s.y, 0f);
        assertTrue(Math.abs(s.x * s.y * s.z) > 0, "recoverable non-zero scale");
    }

    @Test
    void negativeScaleStaysOnItsAxisAcrossDecompose() {
        Quaternionf rot = new Quaternionf().rotateXYZ(0.2f, 0.7f, -0.3f);
        for (Vector3f scale : List.of(new Vector3f(1f, -2f, 1f), new Vector3f(1f, 1f, -0.5f),
                new Vector3f(-1f, -1f, -3f), new Vector3f(2f, -1f, -1f))) {
            float[] model = GizmoMath.modelMatrix(new Vector3d(CAM_X, CAM_Y, CAM_Z), rot, scale, CAM_X, CAM_Y, CAM_Z,
                    new float[16]);
            Vector3d p = new Vector3d();
            Quaternionf r = new Quaternionf();
            Vector3f s = new Vector3f();
            GizmoMath.decompose(model, CAM_X, CAM_Y, CAM_Z, p, r, s, scale);
            assertEquals(scale.x, s.x, 1e-5f, "x of " + scale);
            assertEquals(scale.y, s.y, 1e-5f, "y of " + scale);
            assertEquals(scale.z, s.z, 1e-5f, "z of " + scale);
            assertTrue(GizmoMath.sameRotation(rot, r, 1e-5f), "no 180 deg spin for " + scale + ": " + r);
        }
        // legacy (no reference): the reflection folds into X as before
        float[] model = GizmoMath.modelMatrix(new Vector3d(CAM_X, CAM_Y, CAM_Z), new Quaternionf(),
                new Vector3f(1f, -1f, 1f), CAM_X, CAM_Y, CAM_Z, new float[16]);
        Vector3f s = new Vector3f();
        GizmoMath.decompose(model, CAM_X, CAM_Y, CAM_Z, new Vector3d(), new Quaternionf(), s);
        assertEquals(-1f, s.x, 1e-6f);
        assertEquals(1f, s.y, 1e-6f);
        // reference parity disagreeing with the matrix (scaled back through zero): consistent fallback
        float[] positive = GizmoMath.modelMatrix(new Vector3d(CAM_X, CAM_Y, CAM_Z), new Quaternionf(),
                new Vector3f(1f, 1f, 1f), CAM_X, CAM_Y, CAM_Z, new float[16]);
        GizmoMath.decompose(positive, CAM_X, CAM_Y, CAM_Z, new Vector3d(), new Quaternionf(), s, new Vector3f(1f, -1f, 1f));
        assertEquals(new Vector3f(1f, 1f, 1f), s);
    }
}
