package com.flashbackgltf.core.math;

/** Immutable axis-aligned bounding box in single precision (model / local space). */
public record Bounds3f(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {

    /** An "inverted" empty box; {@link #isEmpty()} is true until a point is included. */
    public static final Bounds3f EMPTY = new Bounds3f(
            Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);

    public boolean isEmpty() {
        return minX > maxX || minY > maxY || minZ > maxZ;
    }

    public float sizeX() { return isEmpty() ? 0f : maxX - minX; }
    public float sizeY() { return isEmpty() ? 0f : maxY - minY; }
    public float sizeZ() { return isEmpty() ? 0f : maxZ - minZ; }

    /** Bounds of a packed xyz array. */
    public static Bounds3f ofPositions(float[] xyz) {
        if (xyz == null || xyz.length < 3) {
            return EMPTY;
        }
        float x0 = Float.POSITIVE_INFINITY, y0 = x0, z0 = x0;
        float x1 = Float.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
        for (int i = 0; i + 2 < xyz.length; i += 3) {
            float x = xyz[i], y = xyz[i + 1], z = xyz[i + 2];
            if (x < x0) x0 = x; if (x > x1) x1 = x;
            if (y < y0) y0 = y; if (y > y1) y1 = y;
            if (z < z0) z0 = z; if (z > z1) z1 = z;
        }
        return new Bounds3f(x0, y0, z0, x1, y1, z1);
    }

    public Bounds3f union(Bounds3f o) {
        if (o == null || o.isEmpty()) return this;
        if (isEmpty()) return o;
        return new Bounds3f(Math.min(minX, o.minX), Math.min(minY, o.minY), Math.min(minZ, o.minZ),
                Math.max(maxX, o.maxX), Math.max(maxY, o.maxY), Math.max(maxZ, o.maxZ));
    }
}
