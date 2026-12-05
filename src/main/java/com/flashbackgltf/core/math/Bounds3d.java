package com.flashbackgltf.core.math;

/** Immutable axis-aligned bounding box in double precision (world space). */
public record Bounds3d(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {

    public static final Bounds3d EMPTY = new Bounds3d(
            Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY);

    public boolean isEmpty() {
        return minX > maxX || minY > maxY || minZ > maxZ;
    }

    public double sizeX() { return isEmpty() ? 0d : maxX - minX; }
    public double sizeY() { return isEmpty() ? 0d : maxY - minY; }
    public double sizeZ() { return isEmpty() ? 0d : maxZ - minZ; }
}
