package com.flashbackgltf.client.ui;

import java.util.Objects;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;

/**
 * Snapshot of the spectator camera: eye position, view-&gt;world orientation (Flashback's
 * {@code ReplayUI.lastViewQuaternion} = {@code CameraRenderState.orientation}, which already contains
 * Flashback's roll override and camera shake) and Minecraft yaw / pitch / roll in degrees.
 * Pure value type (defensive copies) so camera tools stay unit-testable without Minecraft.
 */
public record CameraPose(Vector3dc eye, Quaternionfc viewToWorld, float yawDeg, float pitchDeg, float rollDeg) {

    public CameraPose {
        eye = new Vector3d(Objects.requireNonNull(eye, "eye"));
        viewToWorld = new Quaternionf(Objects.requireNonNull(viewToWorld, "viewToWorld")).normalize();
    }

    /**
     * Pose from eye + view-&gt;world quaternion only: yaw / pitch from the view direction (Minecraft
     * convention) and roll as the signed angle of the camera right vector around the view axis
     * (Flashback applies roll as {@code q.rotateZ(toRadians(roll))}).
     */
    public static CameraPose of(Vector3dc eye, Quaternionfc viewToWorld) {
        Quaternionf q = new Quaternionf(viewToWorld).normalize();
        Vector3f f = q.transform(new Vector3f(0f, 0f, -1f));
        double[] yp = CameraAlignment.yawPitchToward(new Vector3d(), new Vector3d(f.x, f.y, f.z));
        float yaw = Double.isNaN(yp[0]) ? 0f : (float) yp[0];
        float pitch = Double.isNaN(yp[1]) ? 0f : (float) yp[1];
        return new CameraPose(eye, q, yaw, pitch, (float) CameraAlignment.rollDegrees(q));
    }

    /** World-space view direction (camera looks along view -Z). */
    public Vector3f forward() {
        return viewToWorld.transform(new Vector3f(0f, 0f, -1f)).normalize();
    }

    /** World-space camera right (+X in view space). */
    public Vector3f right() {
        return viewToWorld.transform(new Vector3f(1f, 0f, 0f)).normalize();
    }

    /** World-space camera up (+Y in view space). */
    public Vector3f up() {
        return viewToWorld.transform(new Vector3f(0f, 1f, 0f)).normalize();
    }
}
