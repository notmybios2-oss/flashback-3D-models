package com.flashbackgltf.core.asset;

import com.flashbackgltf.core.math.Bounds3f;

/**
 * One triangle-list primitive, always indexed (strips/fans converted, missing indices generated).
 * Arrays are owned by the asset and must be treated as read-only.
 *
 * @param positions   float[N*3]
 * @param normals     float[N*3], never zero-length (generated if absent)
 * @param texCoords0  float[N*2], zeros if absent
 * @param tangents    float[N*4] or null
 * @param colors0     float[N*4], 1,1,1,1 if absent
 * @param joints0     int[N*4] or null when unskinned
 * @param weights0    float[N*4] or null when unskinned; each vertex sums to 1 when its total was > 0
 * @param indices     int[T*3]
 */
public record GltfPrimitive(
        int materialIndex,
        float[] positions,
        float[] normals,
        float[] texCoords0,
        float[] tangents,
        float[] colors0,
        int[] joints0,
        float[] weights0,
        int[] indices,
        Bounds3f localBounds) {

    public int vertexCount() { return positions.length / 3; }

    public int triangleCount() { return indices.length / 3; }

    public boolean isSkinned() { return joints0 != null && weights0 != null; }
}
