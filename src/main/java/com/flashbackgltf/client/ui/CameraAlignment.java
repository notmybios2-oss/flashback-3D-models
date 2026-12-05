package com.flashbackgltf.client.ui;

import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;

/**
 * Pure camera-alignment math (no Minecraft types). Conventions: Minecraft / glTF world is right-handed
 * +Y up, a model's "front" is +Z, the camera looks along view -Z, Minecraft yaw 0 looks toward +Z and
 * positive pitch looks down.
 */
public final class CameraAlignment {

    /** "Place in Front of Camera" distance in blocks. */
    public static final double FRONT_DISTANCE = 3.0;
    /** Minimum focus distance in blocks. */
    public static final double MIN_FOCUS_DISTANCE = 2.0;
    /** Focus distance per bounding-sphere radius. */
    public static final double FOCUS_RADIUS_FACTOR = 2.2;
    /** Duplicate offset along camera-right in blocks. */
    public static final double DUPLICATE_OFFSET = 0.75;

    private static final float EPS = 1e-6f;

    private CameraAlignment() {
    }

    /** Prop +Z looks where the camera looks (full pitch + roll): {@code q_view * rotY(PI)}. */
    public static Quaternionf lookWithCamera(CameraPose cam) {
        return new Quaternionf(cam.viewToWorld()).rotateY((float) Math.PI).normalize();
    }

    /** Prop +Z points back at the camera, billboard style (full 3D): {@code q_view}. */
    public static Quaternionf faceCamera(CameraPose cam) {
        return new Quaternionf(cam.viewToWorld()).normalize();
    }

    /**
     * Prop stays upright (rotation about +Y only) and its +Z faces the camera. The heading comes from
     * the flattened view direction; when looking straight up / down the Minecraft yaw is used.
     */
    public static Quaternionf faceCameraUpright(CameraPose cam) {
        Vector3f f = cam.forward();
        double fx = f.x;
        double fz = f.z;
        if (fx * fx + fz * fz < 1e-8) {
            double yaw = Math.toRadians(cam.yawDeg());
            fx = -Math.sin(yaw);
            fz = Math.cos(yaw);
        }
        // rotY(t) * (0,0,1) = (sin t, 0, cos t) must equal -f (toward the camera)
        return new Quaternionf().rotationY((float) Math.atan2(-fx, -fz));
    }

    /** Eye position {@code distance} blocks ahead of the camera. */
    public static Vector3d inFront(CameraPose cam, double distance) {
        Vector3f f = cam.forward();
        return new Vector3d(cam.eye()).add(f.x * distance, f.y * distance, f.z * distance);
    }

    /**
     * Look-at: prop at {@code from} turns its +Z toward {@code target} keeping +Y as up. Degenerate
     * cases: coincident points keep identity; a (near-)vertical direction uses +Z / -Z as the up hint.
     */
    public static Quaternionf aimAt(Vector3dc from, Vector3dc target) {
        Vector3f z = new Vector3f((float) (target.x() - from.x()), (float) (target.y() - from.y()),
                (float) (target.z() - from.z()));
        if (z.lengthSquared() < EPS * EPS) {
            return new Quaternionf();
        }
        z.normalize();
        Vector3f up = new Vector3f(0f, 1f, 0f);
        Vector3f x = up.cross(z, new Vector3f());
        if (x.lengthSquared() < 1e-8f) {
            // looking straight up / down: keep the prop's "up" pointing to -Z / +Z
            Vector3f hint = new Vector3f(0f, 0f, z.y > 0 ? -1f : 1f);
            x = hint.cross(z, new Vector3f());
        }
        x.normalize();
        Vector3f y = z.cross(x, new Vector3f()).normalize();
        Matrix3f basis = new Matrix3f(x, y, z); // columns: local X, Y, Z in world space
        return basis.getNormalizedRotation(new Quaternionf()).normalize();
    }

    /** Duplicate offset: {@link #DUPLICATE_OFFSET} blocks along the horizontal camera right (+X fallback). */
    public static Vector3d duplicateOffset(CameraPose cam) {
        if (cam == null) {
            return new Vector3d(1.0, 0, 0);
        }
        Vector3f r = cam.right();
        double len = Math.sqrt(r.x * r.x + r.z * r.z);
        if (len < 1e-4) {
            return new Vector3d(DUPLICATE_OFFSET, 0, 0);
        }
        return new Vector3d(r.x / len * DUPLICATE_OFFSET, 0, r.z / len * DUPLICATE_OFFSET);
    }

    /** Camera eye / yaw / pitch that frames a bounding sphere. */
    public record FocusTarget(Vector3d eye, double yawDeg, double pitchDeg) {
    }

    /** Focus distance for a bounding-sphere radius. */
    public static double focusDistance(double radius) {
        double r = Double.isFinite(radius) ? Math.max(0.0, radius) : 0.0;
        return Math.max(MIN_FOCUS_DISTANCE, r * FOCUS_RADIUS_FACTOR);
    }

    /**
     * Keeps the current viewing direction and backs the eye off the target center by
     * {@link #focusDistance}; yaw / pitch aim exactly at the center (Minecraft convention).
     */
    public static FocusTarget focus(CameraPose cam, Vector3dc center, double radius) {
        Vector3f f = cam.forward();
        double d = focusDistance(radius);
        Vector3d eye = new Vector3d(center).sub(f.x * d, f.y * d, f.z * d);
        double[] yp = yawPitchToward(eye, center);
        return new FocusTarget(eye, Double.isNaN(yp[0]) ? cam.yawDeg() : yp[0], Double.isNaN(yp[1]) ? cam.pitchDeg() : yp[1]);
    }

    /** Minecraft {yaw, pitch} in degrees looking from {@code eye} to {@code target}; NaN when coincident. */
    public static double[] yawPitchToward(Vector3dc eye, Vector3dc target) {
        double dx = target.x() - eye.x();
        double dy = target.y() - eye.y();
        double dz = target.z() - eye.z();
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-9) {
            return new double[] {Double.NaN, Double.NaN};
        }
        dx /= len;
        dy /= len;
        dz /= len;
        double yaw = Math.toDegrees(Math.atan2(-dx, dz));
        double pitch = Math.toDegrees(-Math.asin(Math.max(-1.0, Math.min(1.0, dy))));
        return new double[] {yaw, pitch};
    }

    /**
     * Roll (degrees) of a view-&gt;world quaternion: signed angle from the roll-free right vector
     * {@code normalize(f x +Y)} to the actual right vector, measured around view +Z. 0 when looking
     * straight up / down (undefined).
     */
    public static double rollDegrees(org.joml.Quaternionfc viewToWorld) {
        Vector3f f = viewToWorld.transform(new Vector3f(0f, 0f, -1f));
        Vector3f r = viewToWorld.transform(new Vector3f(1f, 0f, 0f));
        Vector3f r0 = f.cross(new Vector3f(0f, 1f, 0f), new Vector3f());
        if (r0.lengthSquared() < 1e-8f) {
            return 0.0;
        }
        r0.normalize();
        Vector3f axis = new Vector3f(f).negate(); // view +Z in world space
        double sin = r0.cross(r, new Vector3f()).dot(axis);
        double cos = r0.dot(r);
        return Math.toDegrees(Math.atan2(sin, cos));
    }

    /** Minecraft-style view direction for yaw / pitch (degrees). */
    public static Vector3d directionOf(double yawDeg, double pitchDeg) {
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double c = Math.cos(pitch);
        return new Vector3d(-Math.sin(yaw) * c, -Math.sin(pitch), Math.cos(yaw) * c);
    }

    /** New Y for "Drop to Ground": the bounds' bottom rests on {@code groundY}. */
    public static double dropY(double propY, double boundsMinY, double groundY) {
        if (!Double.isFinite(boundsMinY)) {
            return groundY;
        }
        return groundY + (propY - boundsMinY);
    }
}
