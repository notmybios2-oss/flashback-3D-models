package com.flashbackgltf.client.ui;

import com.flashbackgltf.core.math.Bounds3f;
import java.util.List;
import org.joml.Matrix3f;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/**
 * Pure JOML math for the editor gizmo, selection outline and Euler inspector (no Minecraft / ImGui).
 *
 * <p><b>Camera-relative space.</b> Flashback's {@code ReplayUI.lastViewQuaternion} rotates view space
 * into world space, so the world -&gt; view matrix is its conjugate with the camera at the origin.
 * Prop translations are {@code worldPos - cameraPos} computed in double before narrowing to float,
 * and decomposed translations are added back to the camera position in double: no float32 jitter at
 * large world coordinates.
 *
 * <p><b>Matrices</b> handed to ImGuizmo are column-major {@code float[16]} (JOML {@code get(float[])}).
 */
public final class GizmoMath {

    /** 1/16 block. */
    public static final float SNAP_SIXTEENTH = 0.0625f;
    public static final float SNAP_BLOCK = 1.0f;
    public static final float SNAP_ROTATE_DEGREES = 15.0f;
    public static final float SNAP_SCALE = 0.0625f;
    /** Near-plane guard for clip-space w. */
    public static final float MIN_CLIP_W = 1e-4f;
    /** Distance (blocks) used when a placement ray hits nothing. */
    public static final double FALLBACK_PLACE_DISTANCE = 4.0;

    private GizmoMath() {
    }

    // ------------------------------------------------------------------ view / model

    /** World -&gt; view (camera-relative) from Flashback's view -&gt; world quaternion. */
    public static Matrix4f viewMatrix(Quaternionfc viewToWorld, Matrix4f dest) {
        return dest.identity().rotate(new Quaternionf(viewToWorld).conjugate());
    }

    /** Column-major camera-relative model matrix T(pos - cam) * R * S. */
    public static float[] modelMatrix(Vector3dc pos, Quaternionfc rot, Vector3fc scale,
            double camX, double camY, double camZ, float[] dest) {
        new Matrix4f().translationRotateScale(
                (float) (pos.x() - camX), (float) (pos.y() - camY), (float) (pos.z() - camZ),
                rot.x(), rot.y(), rot.z(), rot.w(),
                scale.x(), scale.y(), scale.z()).get(dest);
        return dest;
    }

    // ------------------------------------------------------------------ pivot (M7)

    /**
     * Model-space pivot of a prop: the center of its posed model-root-space bounds (independent of the
     * prop's position / rotation / scale) when {@code boundsCenter} and the bounds are non-empty, else
     * the model origin (0, 0, 0).
     */
    public static Vector3f localPivot(Bounds3f modelBounds, boolean boundsCenter, Vector3f dest) {
        if (!boundsCenter || modelBounds == null || modelBounds.isEmpty()) {
            return dest.zero();
        }
        return dest.set((modelBounds.minX() + modelBounds.maxX()) * 0.5f,
                (modelBounds.minY() + modelBounds.maxY()) * 0.5f,
                (modelBounds.minZ() + modelBounds.maxZ()) * 0.5f);
    }

    /** {@code R(rot) * (S(scale) * localPivot)} in double precision. */
    public static Vector3d pivotOffset(Quaternionfc rot, Vector3fc scale, Vector3fc localPivot, Vector3d dest) {
        dest.set((double) scale.x() * localPivot.x(), (double) scale.y() * localPivot.y(),
                (double) scale.z() * localPivot.z());
        return new Quaterniond(rot.x(), rot.y(), rot.z(), rot.w()).normalize().transform(dest);
    }

    /** World position of the pivot: {@code pos + R * (S * localPivot)} (double). */
    public static Vector3d worldPivot(Vector3dc pos, Quaternionfc rot, Vector3fc scale, Vector3fc localPivot, Vector3d dest) {
        Vector3d off = pivotOffset(rot, scale, localPivot, new Vector3d());
        return dest.set(pos.x() + off.x, pos.y() + off.y, pos.z() + off.z);
    }

    /** Inverse of {@link #worldPivot}: the prop position that puts the pivot at {@code worldPivot}. */
    public static Vector3d positionForPivot(Vector3dc worldPivot, Quaternionfc rot, Vector3fc scale, Vector3fc localPivot,
            Vector3d dest) {
        Vector3d off = pivotOffset(rot, scale, localPivot, new Vector3d());
        return dest.set(worldPivot.x() - off.x, worldPivot.y() - off.y, worldPivot.z() - off.z);
    }

    /**
     * Camera-relative gizmo matrix {@code T(worldPivot - cam) * R * S}: the gizmo sits on the pivot
     * (bounds center) instead of the model origin. {@code localPivot = 0} equals {@link #modelMatrix}.
     */
    public static float[] modelMatrixWithPivot(Vector3dc pos, Quaternionfc rot, Vector3fc scale, Vector3fc localPivot,
            double camX, double camY, double camZ, float[] dest) {
        Vector3d wp = worldPivot(pos, rot, scale, localPivot, new Vector3d());
        return modelMatrix(wp, rot, scale, camX, camY, camZ, dest);
    }

    /**
     * Inverse of {@link #modelMatrixWithPivot}: decomposes the manipulated matrix into (world pivot,
     * rotation, scale) with the B6 / B7 rules of {@link #decompose(float[], double, double, double,
     * Vector3d, Quaternionf, Vector3f, Vector3fc)} and recovers the prop position
     * {@code newWorldPivot - newR * (newS * localPivot)}. Rotating / scaling therefore keeps the pivot
     * stationary, translating moves the position by the same delta, and a zero drag has zero drift.
     */
    public static void decomposeWithPivot(float[] model, double camX, double camY, double camZ, Vector3fc localPivot,
            Vector3d posOut, Quaternionf rotOut, Vector3f scaleOut, Vector3fc refScale) {
        Vector3d wp = new Vector3d();
        decompose(model, camX, camY, camZ, wp, rotOut, scaleOut, refScale);
        positionForPivot(wp, rotOut, scaleOut, localPivot, posOut);
    }

    /**
     * Click-to-place: the prop position that puts the bottom-center of its model bounds
     * {@code (centerX, minY, centerZ)} exactly on {@code hit}. Empty bounds place the origin on the hit.
     */
    public static Vector3d bottomCenterPlacement(Vector3dc hit, Quaternionfc rot, Vector3fc scale, Bounds3f modelBounds,
            Vector3d dest) {
        if (modelBounds == null || modelBounds.isEmpty()) {
            return dest.set(hit);
        }
        Vector3f bottom = new Vector3f((modelBounds.minX() + modelBounds.maxX()) * 0.5f, modelBounds.minY(),
                (modelBounds.minZ() + modelBounds.maxZ()) * 0.5f);
        return positionForPivot(hit, rot, scale, bottom, dest);
    }

    /** Smallest |scale| per axis a prop can get from the gizmo / inspector (B6: never vanishes). */
    public static final float MIN_ABS_SCALE = 1e-4f;

    /**
     * Inverse of {@link #modelMatrix}: world position (camera added back in double), unit rotation and
     * per-axis scale (rotation normalized out of the basis vectors). A mirrored basis folds the
     * reflection into X; use {@link #decompose(float[], double, double, double, Vector3d, Quaternionf,
     * Vector3f, Vector3fc)} to keep the signs of a reference scale.
     */
    public static void decompose(float[] model, double camX, double camY, double camZ,
            Vector3d posOut, Quaternionf rotOut, Vector3f scaleOut) {
        decompose(model, camX, camY, camZ, posOut, rotOut, scaleOut, null);
    }

    /**
     * Like {@link #decompose(float[], double, double, double, Vector3d, Quaternionf, Vector3f)}, but
     * negative scale stays on the axes where {@code refScale} (the prop's scale before the edit) is
     * negative whenever that is consistent with the matrix handedness (B7): a prop with scale
     * (1, -1, 1) decomposes back to (1, -1, 1) and its rotation, instead of (-1, 1, 1) plus a 180 deg
     * spin. Inconsistent / null references fall back to folding the reflection into X. Every |scale|
     * is clamped to {@link #MIN_ABS_SCALE} (sign kept) so a prop can never collapse to zero (B6).
     */
    public static void decompose(float[] model, double camX, double camY, double camZ,
            Vector3d posOut, Quaternionf rotOut, Vector3f scaleOut, Vector3fc refScale) {
        posOut.set(camX + model[12], camY + model[13], camZ + model[14]);
        Vector3f cx = new Vector3f(model[0], model[1], model[2]);
        Vector3f cy = new Vector3f(model[4], model[5], model[6]);
        Vector3f cz = new Vector3f(model[8], model[9], model[10]);
        float lx = cx.length(), ly = cy.length(), lz = cz.length();
        boolean mirrored = cx.dot(new Vector3f(cy).cross(cz)) < 0f;
        float gx = 1f, gy = 1f, gz = 1f;
        if (refScale != null) {
            gx = refScale.x() < 0f ? -1f : 1f;
            gy = refScale.y() < 0f ? -1f : 1f;
            gz = refScale.z() < 0f ? -1f : 1f;
        }
        boolean refMirrored = gx * gy * gz < 0f;
        if (refMirrored != mirrored) {
            // reference signs disagree with the matrix handedness: X-fold (mirrored) or all positive
            gx = mirrored ? -1f : 1f;
            gy = 1f;
            gz = 1f;
        }
        boolean degenerate = lx < 1e-12f || ly < 1e-12f || lz < 1e-12f;
        scaleOut.set(gx * lx, gy * ly, gz * lz);
        clampScale(scaleOut);
        if (degenerate) {
            rotOut.identity();
            return;
        }
        cx.div(gx * lx);
        cy.div(gy * ly);
        cz.div(gz * lz);
        rotOut.setFromNormalized(new Matrix3f(cx, cy, cz)).normalize();
    }

    /**
     * Clamps every component to {@code |v| >= MIN_ABS_SCALE}, keeping its sign (+0 / -0 / NaN become
     * +MIN_ABS_SCALE, infinities the largest float). Returns {@code scale}.
     */
    public static Vector3f clampScale(Vector3f scale) {
        scale.x = clampScaleComponent(scale.x);
        scale.y = clampScaleComponent(scale.y);
        scale.z = clampScaleComponent(scale.z);
        return scale;
    }

    static float clampScaleComponent(float v) {
        if (Float.isNaN(v)) {
            return MIN_ABS_SCALE;
        }
        if (Float.isInfinite(v)) {
            return Math.copySign(Float.MAX_VALUE, v);
        }
        if (Math.abs(v) < MIN_ABS_SCALE) {
            return v < 0f ? -MIN_ABS_SCALE : MIN_ABS_SCALE;
        }
        return v;
    }

    /** Column-major float[16] of a JOML matrix. */
    public static float[] toArray(Matrix4fc m) {
        return m.get(new float[16]);
    }

    // ------------------------------------------------------------------ snapping

    /** Rounds {@code value} to the nearest multiple of {@code step} (step &lt;= 0 = no snapping). */
    public static double snap(double value, double step) {
        if (!(step > 0) || !Double.isFinite(value)) {
            return value;
        }
        return Math.round(value / step) * step;
    }

    /** ImGuizmo snap array for an operation: translate = step, rotate = 15 deg, scale = 1/16. */
    public static float[] snapValues(EditorUiController.GizmoOp op, float translateStep) {
        return snapValues(op, translateStep, SNAP_ROTATE_DEGREES, SNAP_SCALE);
    }

    /** ImGuizmo snap array for an operation with explicit (user-configured) steps. */
    public static float[] snapValues(EditorUiController.GizmoOp op, float translateStep, float rotateDegrees,
            float scaleStep) {
        float v = switch (op) {
            case TRANSLATE -> translateStep;
            case ROTATE -> rotateDegrees;
            case SCALE -> scaleStep;
        };
        return new float[] {v, v, v};
    }

    /** Compact step label: {@code 1/16} for 0.0625, else a plain number without trailing zeros. */
    public static String formatStep(float step) {
        if (step == 0.0625f) {
            return "1/16";
        }
        java.math.BigDecimal d = new java.math.BigDecimal(Float.toString(step)).stripTrailingZeros();
        return d.scale() < 0 ? d.setScale(0).toPlainString() : d.toPlainString();
    }

    // ------------------------------------------------------------------ Euler

    /** XYZ Euler degrees -&gt; quaternion, identical to the evaluator's {@code rotationXYZ}. */
    public static Quaternionf eulerDegreesToQuat(Vector3fc deg, Quaternionf dest) {
        return dest.rotationXYZ((float) Math.toRadians(deg.x()), (float) Math.toRadians(deg.y()),
                (float) Math.toRadians(deg.z()));
    }

    /** Quaternion -&gt; XYZ Euler degrees (inverse of {@link #eulerDegreesToQuat}). */
    public static Vector3f quatToEulerDegrees(Quaternionfc q, Vector3f dest) {
        new Quaternionf(q).normalize().getEulerAnglesXYZ(dest);
        return dest.set((float) Math.toDegrees(dest.x), (float) Math.toDegrees(dest.y), (float) Math.toDegrees(dest.z));
    }

    /** True when two unit quaternions represent the same rotation within {@code eps} (q and -q equal). */
    public static boolean sameRotation(Quaternionfc a, Quaternionfc b, float eps) {
        float dot = Math.abs(a.x() * b.x() + a.y() * b.y() + a.z() * b.z() + a.w() * b.w());
        return dot >= 1f - eps;
    }

    // ------------------------------------------------------------------ projection / outline

    /** The 8 corners of a box (x-fastest, then y, then z), packed xyz. */
    public static float[] boxCorners(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        float[] c = new float[24];
        for (int i = 0; i < 8; i++) {
            c[i * 3] = (i & 1) == 0 ? minX : maxX;
            c[i * 3 + 1] = (i & 2) == 0 ? minY : maxY;
            c[i * 3 + 2] = (i & 4) == 0 ? minZ : maxZ;
        }
        return c;
    }

    /** The 12 edges of {@link #boxCorners} as corner index pairs. */
    public static final int[] BOX_EDGES = {
        0, 1, 2, 3, 4, 5, 6, 7, // x edges
        0, 2, 1, 3, 4, 6, 5, 7, // y edges
        0, 4, 1, 5, 2, 6, 3, 7, // z edges
    };

    /** Screen rectangle of the game viewport. */
    public record Rect(float x, float y, float w, float h) {
        public boolean contains(float px, float py) {
            return px >= x && py >= y && px <= x + w && py <= y + h;
        }
    }

    /** Clip-space position of a camera-relative point. */
    public static Vector4f toClip(Matrix4fc viewProj, float x, float y, float z, Vector4f dest) {
        return viewProj.transform(dest.set(x, y, z, 1f));
    }

    /** Clip -&gt; screen pixel (y down); requires {@code clip.w > 0}. */
    public static void clipToScreen(Vector4f clip, Rect rect, float[] out2) {
        float nx = clip.x / clip.w;
        float ny = clip.y / clip.w;
        out2[0] = rect.x() + (nx * 0.5f + 0.5f) * rect.w();
        out2[1] = rect.y() + (0.5f - ny * 0.5f) * rect.h();
    }

    /**
     * Projects a camera-relative segment to a screen segment clipped against the near plane
     * ({@code w > MIN_CLIP_W}) and the viewport rectangle. {@code out4} = x0,y0,x1,y1.
     *
     * @return false when nothing of the segment is visible
     */
    public static boolean projectSegment(Matrix4fc viewProj, Rect rect, float ax, float ay, float az,
            float bx, float by, float bz, float[] out4) {
        Vector4f a = toClip(viewProj, ax, ay, az, new Vector4f());
        Vector4f b = toClip(viewProj, bx, by, bz, new Vector4f());
        boolean aIn = a.w > MIN_CLIP_W;
        boolean bIn = b.w > MIN_CLIP_W;
        if (!aIn && !bIn) {
            return false;
        }
        if (!aIn || !bIn) {
            float t = (MIN_CLIP_W * 2f - a.w) / (b.w - a.w);
            Vector4f cut = new Vector4f(a).lerp(b, t);
            if (!aIn) {
                a = cut;
            } else {
                b = cut;
            }
        }
        float[] s = new float[2];
        clipToScreen(a, rect, s);
        out4[0] = s[0];
        out4[1] = s[1];
        clipToScreen(b, rect, s);
        out4[2] = s[0];
        out4[3] = s[1];
        return clipToRect(out4, rect);
    }

    /** Liang-Barsky clip of a 2D segment (in place) against {@code rect}; false when fully outside. */
    public static boolean clipToRect(float[] seg, Rect rect) {
        float x0 = seg[0], y0 = seg[1];
        float dx = seg[2] - x0, dy = seg[3] - y0;
        float t0 = 0f, t1 = 1f;
        float[] p = {-dx, dx, -dy, dy};
        float[] q = {x0 - rect.x(), rect.x() + rect.w() - x0, y0 - rect.y(), rect.y() + rect.h() - y0};
        for (int i = 0; i < 4; i++) {
            if (p[i] == 0f) {
                if (q[i] < 0f) {
                    return false;
                }
                continue;
            }
            float r = q[i] / p[i];
            if (p[i] < 0f) {
                if (r > t1) {
                    return false;
                }
                if (r > t0) {
                    t0 = r;
                }
            } else {
                if (r < t0) {
                    return false;
                }
                if (r < t1) {
                    t1 = r;
                }
            }
        }
        seg[0] = x0 + t0 * dx;
        seg[1] = y0 + t0 * dy;
        seg[2] = x0 + t1 * dx;
        seg[3] = y0 + t1 * dy;
        return true;
    }

    // ------------------------------------------------------------------ 3D prop picking

    /** A pickable prop: double-precision posed world matrix T*R*S and model-space bounds. */
    public record PickCandidate(String id, Matrix4dc world, Bounds3f bounds) {
    }

    /** Two hits closer than this (blocks) are a tie, resolved by the smaller world volume. */
    public static final double PICK_TIE_EPSILON = 1e-6;

    /**
     * Ray parameter {@code t >= 0} (world units along {@code dir}) of the first hit of a world ray with
     * the oriented box {@code world * bounds}, {@code 0} when the origin is inside, NaN on a miss (box
     * behind the camera, degenerate scale, empty bounds). The ray is transformed into model space
     * (inverse world matrix) and slab-tested against the axis-aligned model bounds; the direction is
     * not re-normalized there, so {@code t} stays in world units.
     */
    public static double rayObb(Vector3dc origin, Vector3dc dir, Matrix4dc world, Bounds3f b) {
        double[] in = new double[2];
        return rayObbInterval(origin, dir, world, b, in) ? Math.max(in[0], 0) : Double.NaN;
    }

    /**
     * Entry / exit ray parameters of the oriented box (world units): {@code out[0] = tEntry} (negative
     * when the origin is inside), {@code out[1] = tExit}. Returns false on a miss (box behind the
     * camera, degenerate scale, empty bounds); {@code out} is then untouched.
     */
    public static boolean rayObbInterval(Vector3dc origin, Vector3dc dir, Matrix4dc world, Bounds3f b, double[] out) {
        if (b == null || b.isEmpty() || Math.abs(world.determinant()) < 1e-18) {
            return false;
        }
        Matrix4d inv = world.invert(new Matrix4d());
        Vector3d o = inv.transformPosition(new Vector3d(origin));
        Vector3d d = inv.transformDirection(new Vector3d(dir));
        double[] os = {o.x, o.y, o.z};
        double[] ds = {d.x, d.y, d.z};
        double[] mins = {b.minX(), b.minY(), b.minZ()};
        double[] maxs = {b.maxX(), b.maxY(), b.maxZ()};
        double tMin = Double.NEGATIVE_INFINITY;
        double tMax = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 3; i++) {
            if (Math.abs(ds[i]) < 1e-15) {
                if (os[i] < mins[i] || os[i] > maxs[i]) {
                    return false;
                }
                continue;
            }
            double t1 = (mins[i] - os[i]) / ds[i];
            double t2 = (maxs[i] - os[i]) / ds[i];
            tMin = Math.max(tMin, Math.min(t1, t2));
            tMax = Math.min(tMax, Math.max(t1, t2));
        }
        if (tMax < tMin || tMax < 0) {
            return false;
        }
        out[0] = tMin;
        out[1] = tMax;
        return true;
    }

    /**
     * Prop picked by a world ray (B5-aware).
     * <ol>
     *   <li><b>Exterior hits</b> ({@code tEntry > 0}, strictly in front of {@code occluderDistance} - the
     *       block / entity hit distance, {@code +inf} when nothing was hit) always win: closest entry
     *       first, ties broken by the smaller world-space box volume, then list order.</li>
     *   <li><b>Enclosing hits</b> (camera inside the box: {@code tEntry <= 0 < tExit}) only when no
     *       exterior hit exists: the box whose far wall is closest ({@code tExit}), then the smaller
     *       volume. So a room / stage prop never hides the props placed inside it.</li>
     * </ol>
     * Null when nothing is hit.
     */
    public static String pick(Vector3dc origin, Vector3dc dir, List<PickCandidate> candidates, double occluderDistance) {
        String best = null;
        double bestT = Double.POSITIVE_INFINITY;
        double bestVolume = Double.POSITIVE_INFINITY;
        String enclosing = null;
        double enclosingExit = Double.POSITIVE_INFINITY;
        double enclosingVolume = Double.POSITIVE_INFINITY;
        double[] in = new double[2];
        for (PickCandidate c : candidates) {
            if (!rayObbInterval(origin, dir, c.world(), c.bounds(), in)) {
                continue;
            }
            double volume = Math.abs(c.world().determinant())
                    * c.bounds().sizeX() * c.bounds().sizeY() * c.bounds().sizeZ();
            double tEntry = in[0];
            double tExit = in[1];
            if (tEntry > 0) {
                if (!(tEntry < occluderDistance)) {
                    continue;
                }
                if (tEntry < bestT - PICK_TIE_EPSILON
                        || (Math.abs(tEntry - bestT) <= PICK_TIE_EPSILON && volume < bestVolume)) {
                    best = c.id();
                    bestT = tEntry;
                    bestVolume = volume;
                }
            } else if (tExit < enclosingExit - PICK_TIE_EPSILON
                    || (Math.abs(tExit - enclosingExit) <= PICK_TIE_EPSILON && volume < enclosingVolume)) {
                enclosing = c.id();
                enclosingExit = tExit;
                enclosingVolume = volume;
            }
        }
        return best != null ? best : enclosing;
    }

    // ------------------------------------------------------------------ visibility gate

    /**
     * Editor overlay gate: every editor window, gizmo, placement preview and outline is drawn only
     * while a replay is open, nothing is exporting, F1 (hideGui) is off and Flashback's UI is active.
     */
    public static boolean editorVisible(boolean inReplay, boolean exporting, boolean hideGui, boolean replayUiActive) {
        return inReplay && !exporting && !hideGui && replayUiActive;
    }
}
