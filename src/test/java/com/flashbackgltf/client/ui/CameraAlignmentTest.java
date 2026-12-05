package com.flashbackgltf.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class CameraAlignmentTest {

    private static final float EPS = 1e-4f;

    /** Minecraft {@code Camera.setRotation}: {@code rotationYXZ(PI - yaw, -pitch, 0)}, then Flashback roll {@code rotateZ}. */
    static Quaternionf mcView(double yawDeg, double pitchDeg, double rollDeg) {
        return new Quaternionf().rotationYXZ((float) (Math.PI - Math.toRadians(yawDeg)), (float) -Math.toRadians(pitchDeg), 0f)
                .rotateZ((float) Math.toRadians(rollDeg));
    }

    static CameraPose pose(double yaw, double pitch, double roll) {
        return CameraPose.of(new Vector3d(100.5, 70, -20.25), mcView(yaw, pitch, roll));
    }

    static void assertVec(Vector3f expected, Vector3f actual) {
        assertEquals(expected.x, actual.x, EPS, "x of " + actual);
        assertEquals(expected.y, actual.y, EPS, "y of " + actual);
        assertEquals(expected.z, actual.z, EPS, "z of " + actual);
    }

    @Test
    void poseRecoversMinecraftYawPitchAndFlashbackRoll() {
        CameraPose p = pose(37, -21, 15);
        assertEquals(37, p.yawDeg(), 1e-3);
        assertEquals(-21, p.pitchDeg(), 1e-3);
        assertEquals(15, p.rollDeg(), 1e-3);
        Vector3d dir = CameraAlignment.directionOf(37, -21);
        assertVec(new Vector3f((float) dir.x, (float) dir.y, (float) dir.z), p.forward());
        CameraPose straight = pose(0, 0, 0);
        assertVec(new Vector3f(0, 0, 1), straight.forward()); // MC yaw 0 looks toward +Z
        assertEquals(0, straight.rollDeg(), 1e-4);
    }

    @Test
    void lookWithAndFaceCameraUseTheFullViewOrientation() {
        CameraPose p = pose(120, 30, 10);
        Vector3f f = p.forward();
        assertVec(f, CameraAlignment.lookWithCamera(p).transform(new Vector3f(0, 0, 1)));
        assertVec(new Vector3f(f).negate(), CameraAlignment.faceCamera(p).transform(new Vector3f(0, 0, 1)));
        // roll is kept: the prop's +Y is the camera up
        assertVec(p.up(), CameraAlignment.faceCamera(p).transform(new Vector3f(0, 1, 0)));
    }

    @Test
    void uprightFaceRotatesAroundYOnly() {
        CameraPose p = pose(-65, 50, 20);
        Quaternionf q = CameraAlignment.faceCameraUpright(p);
        assertVec(new Vector3f(0, 1, 0), q.transform(new Vector3f(0, 1, 0)));
        Vector3f f = p.forward();
        Vector3f flat = new Vector3f(-f.x, 0, -f.z).normalize();
        assertVec(flat, q.transform(new Vector3f(0, 0, 1)));
        // straight down: heading falls back to the Minecraft yaw
        CameraPose down = pose(90, 90, 0);
        Vector3f z = CameraAlignment.faceCameraUpright(down).transform(new Vector3f(0, 0, 1));
        assertEquals(0f, z.y, EPS);
        assertEquals(1f, z.length(), EPS);
    }

    @Test
    void aimAtPointsPlusZAtTheTargetWithoutRollAndHandlesDegenerateCases() {
        Vector3d from = new Vector3d(10, 64, 10);
        Vector3d to = new Vector3d(13, 68, 15);
        Quaternionf q = CameraAlignment.aimAt(from, to);
        Vector3f dir = new Vector3f(3, 4, 5).normalize();
        assertVec(dir, q.transform(new Vector3f(0, 0, 1)));
        assertEquals(0f, q.transform(new Vector3f(1, 0, 0)).y, EPS, "local X stays horizontal (no roll)");
        assertTrue(q.transform(new Vector3f(0, 1, 0)).y > 0, "local +Y points up");

        Quaternionf up = CameraAlignment.aimAt(from, new Vector3d(10, 80, 10));
        assertVec(new Vector3f(0, 1, 0), up.transform(new Vector3f(0, 0, 1)));
        assertTrue(Float.isFinite(up.w));
        Quaternionf same = CameraAlignment.aimAt(from, from);
        assertEquals(new Quaternionf(), same);
    }

    @Test
    void focusBacksOffAlongTheViewDirectionAndAimsAtTheCenter() {
        CameraPose p = pose(45, 20, 0);
        Vector3d center = new Vector3d(5, 65, -7);
        CameraAlignment.FocusTarget t = CameraAlignment.focus(p, center, 3.0);
        assertEquals(6.6, t.eye().distance(center), 1e-5);
        Vector3d d = CameraAlignment.directionOf(t.yawDeg(), t.pitchDeg());
        assertVec(p.forward(), new Vector3f((float) d.x, (float) d.y, (float) d.z));
        assertEquals(CameraAlignment.MIN_FOCUS_DISTANCE, CameraAlignment.focusDistance(0.1), 0.0);
        assertEquals(CameraAlignment.MIN_FOCUS_DISTANCE, CameraAlignment.focusDistance(Double.NaN), 0.0);
        double[] yp = CameraAlignment.yawPitchToward(new Vector3d(), new Vector3d(-1, 0, 0));
        assertEquals(90, yp[0], 1e-9);
        assertEquals(0, yp[1], 1e-9);
        assertEquals(90, CameraAlignment.yawPitchToward(new Vector3d(), new Vector3d(0, -1, 0))[1], 1e-9);
    }

    @Test
    void frontDuplicateAndDropHelpers() {
        CameraPose p = pose(0, 0, 0); // looking +Z, camera right = -X
        Vector3d front = CameraAlignment.inFront(p, CameraAlignment.FRONT_DISTANCE);
        assertEquals(new Vector3d(100.5, 70, -17.25).distance(front), 0, 1e-5);
        Vector3d off = CameraAlignment.duplicateOffset(p);
        assertEquals(-CameraAlignment.DUPLICATE_OFFSET, off.x, 1e-5);
        assertEquals(0, off.y, 0);
        assertEquals(0, off.z, 1e-5);
        assertEquals(new Vector3d(1, 0, 0), CameraAlignment.duplicateOffset(null));
        assertEquals(64.5, CameraAlignment.dropY(70, 69.5, 64), 1e-12, "bounds bottom rests on the ground");
        assertEquals(64, CameraAlignment.dropY(70, Double.NaN, 64), 0, "no bounds: origin on the ground");
    }
}
