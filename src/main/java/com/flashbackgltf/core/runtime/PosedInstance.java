package com.flashbackgltf.core.runtime;

import com.flashbackgltf.core.math.Bounds3d;
import com.flashbackgltf.core.math.Bounds3f;
import org.joml.Matrix3f;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Reusable, preallocated result of {@link PoseEvaluator#evaluate}. Create one per prop via
 * {@link PoseEvaluator#newInstance()} and reuse it every frame; evaluation does not allocate.
 *
 * <p><b>Coordinate spaces.</b> {@link #nodeGlobalMatrices()} and every
 * {@link PosedPrimitive#posedPositions()} / {@link PosedPrimitive#posedNormals()} are in MODEL ROOT
 * space (skinned primitives included). The prop world transform (position / rotation / scale) is
 * NOT baked in: the renderer submits all posed primitives with the single per-prop matrix from
 * {@link #worldMatrixRelativeTo(double, double, double, Matrix4f)} (camera-relative, float-safe) or
 * {@link #worldMatrix(Matrix4d)}.
 *
 * <p>All returned objects are owned by this instance, are overwritten by the next evaluation and
 * must be treated as read-only. Not thread-safe.
 */
public final class PosedInstance {

    final PoseEvaluator owner;

    // ---- results
    boolean visible;
    double tick = Double.NaN;
    int activeClip = -1;
    double clipSeconds = ClipTime.INACTIVE;
    final Vector3d worldPosition = new Vector3d();
    final Quaternionf worldRotation = new Quaternionf();
    final Vector3f worldScale = new Vector3f(1f, 1f, 1f);
    final Matrix4f[] nodeGlobalMatrices;
    final PosedPrimitive[] posedPrimitives;

    float modelMinX, modelMinY, modelMinZ, modelMaxX, modelMaxY, modelMaxZ;
    double worldMinX, worldMinY, worldMinZ, worldMaxX, worldMaxY, worldMaxZ;
    private Bounds3f modelBoundsCache;
    private Bounds3d worldBoundsCache;

    // ---- per-node scratch
    final Vector3f[] localT;
    final Quaternionf[] localR;
    final Vector3f[] localS;
    final boolean[] nodeAnimated;
    final boolean[] nodeOverridden;
    final Matrix4f[][] jointMatrices;

    // ---- misc scratch
    final Matrix4f scratchLocal = new Matrix4f();
    final Matrix3f scratchNormal = new Matrix3f();
    final Vector3f scratchVec = new Vector3f();
    final Vector3f scratchEuler = new Vector3f();
    final Quaternionf scratchQuat = new Quaternionf();
    final Quaterniond scratchQuatD = new Quaterniond();
    final Vector3d scratchVecD = new Vector3d();

    PosedInstance(PoseEvaluator owner, int nodeCount, int[] skinJointCounts, PosedPrimitive[] primitives) {
        this.owner = owner;
        this.nodeGlobalMatrices = new Matrix4f[nodeCount];
        this.localT = new Vector3f[nodeCount];
        this.localR = new Quaternionf[nodeCount];
        this.localS = new Vector3f[nodeCount];
        this.nodeAnimated = new boolean[nodeCount];
        this.nodeOverridden = new boolean[nodeCount];
        for (int i = 0; i < nodeCount; i++) {
            nodeGlobalMatrices[i] = new Matrix4f();
            localT[i] = new Vector3f();
            localR[i] = new Quaternionf();
            localS[i] = new Vector3f(1f, 1f, 1f);
        }
        this.jointMatrices = new Matrix4f[skinJointCounts.length][];
        for (int s = 0; s < skinJointCounts.length; s++) {
            Matrix4f[] arr = new Matrix4f[skinJointCounts[s]];
            for (int j = 0; j < arr.length; j++) arr[j] = new Matrix4f();
            jointMatrices[s] = arr;
        }
        this.posedPrimitives = primitives;
        setModelBoundsEmpty();
        setWorldBoundsEmpty();
    }

    // ------------------------------------------------------------------ getters

    public PoseEvaluator evaluator() { return owner; }

    /** Replay tick of the last evaluation (NaN before the first). */
    public double tick() { return tick; }

    /** visible && within [visibleStartTick, visibleEndTick]. */
    public boolean visible() { return visible; }

    /** Index into asset.animations() of the clip applied in the last evaluation, or -1 (rest pose). */
    public int activeClipIndex() { return activeClip; }

    /** Clip time in seconds of the last evaluation, or NaN when no clip was active. */
    public double clipSeconds() { return clipSeconds; }

    public Vector3d worldPosition() { return worldPosition; }

    /** Unit quaternion. */
    public Quaternionf worldRotation() { return worldRotation; }

    public Vector3f worldScale() { return worldScale; }

    /** Per-node global matrices in model root space (index = glTF node index). */
    public Matrix4f[] nodeGlobalMatrices() { return nodeGlobalMatrices; }

    /** One entry per (scene-reachable mesh node, primitive), in node-index then primitive order. */
    public PosedPrimitive[] posedPrimitives() { return posedPrimitives; }

    /** Bounds of all posed vertices in model root space (EMPTY if there are none). Lazily boxed. */
    public Bounds3f modelBounds() {
        Bounds3f b = modelBoundsCache;
        if (b == null) {
            b = modelMinX > modelMaxX ? Bounds3f.EMPTY
                    : new Bounds3f(modelMinX, modelMinY, modelMinZ, modelMaxX, modelMaxY, modelMaxZ);
            modelBoundsCache = b;
        }
        return b;
    }

    /** World-space AABB of the 8 transformed model-bound corners (double precision). Lazily boxed. */
    public Bounds3d worldBounds() {
        Bounds3d b = worldBoundsCache;
        if (b == null) {
            b = worldMinX > worldMaxX ? Bounds3d.EMPTY
                    : new Bounds3d(worldMinX, worldMinY, worldMinZ, worldMaxX, worldMaxY, worldMaxZ);
            worldBoundsCache = b;
        }
        return b;
    }

    /** Allocation-free access to world bounds: dest = {minX, minY, minZ, maxX, maxY, maxZ}. */
    public double[] worldBounds(double[] dest) {
        dest[0] = worldMinX; dest[1] = worldMinY; dest[2] = worldMinZ;
        dest[3] = worldMaxX; dest[4] = worldMaxY; dest[5] = worldMaxZ;
        return dest;
    }

    /** Full world matrix in double precision: T(worldPosition) * R(worldRotation) * S(worldScale). */
    public Matrix4d worldMatrix(Matrix4d dest) {
        Quaternionf q = worldRotation;
        return dest.translationRotateScale(worldPosition.x, worldPosition.y, worldPosition.z,
                q.x, q.y, q.z, q.w, worldScale.x, worldScale.y, worldScale.z);
    }

    /**
     * Camera-relative world matrix: T(worldPosition - cam) * R * S, with the subtraction done in
     * double before narrowing to float (avoids precision loss far from the origin).
     */
    public Matrix4f worldMatrixRelativeTo(double camX, double camY, double camZ, Matrix4f dest) {
        Quaternionf q = worldRotation;
        return dest.translationRotateScale(
                (float) (worldPosition.x - camX), (float) (worldPosition.y - camY), (float) (worldPosition.z - camZ),
                q.x, q.y, q.z, q.w, worldScale.x, worldScale.y, worldScale.z);
    }

    // ------------------------------------------------------------------ evaluator hooks

    void invalidateBoundsCache() {
        modelBoundsCache = null;
        worldBoundsCache = null;
    }

    void setModelBoundsEmpty() {
        modelMinX = modelMinY = modelMinZ = Float.POSITIVE_INFINITY;
        modelMaxX = modelMaxY = modelMaxZ = Float.NEGATIVE_INFINITY;
    }

    void setWorldBoundsEmpty() {
        worldMinX = worldMinY = worldMinZ = Double.POSITIVE_INFINITY;
        worldMaxX = worldMaxY = worldMaxZ = Double.NEGATIVE_INFINITY;
    }
}
