package com.flashbackgltf.core.runtime;

import com.flashbackgltf.core.asset.GltfPrimitive;

/**
 * Posed copy of one primitive instance (one primitive of one mesh-bearing node).
 *
 * <p>{@link #posedPositions()} / {@link #posedNormals()} are preallocated once and overwritten on
 * every evaluation. They are always in MODEL ROOT space (skinned and rigid alike), so the renderer
 * applies only the per-prop world matrix. Index buffer, UVs, colors and material come from
 * {@link #source()}. Treat the arrays as read-only outside the evaluator.
 */
public final class PosedPrimitive {

    private final GltfPrimitive source;
    private final int nodeIndex;
    private final int meshIndex;
    private final int primitiveIndex;
    private final int skinIndex;
    private final float[] posedPositions;
    private final float[] posedNormals;

    PosedPrimitive(GltfPrimitive source, int nodeIndex, int meshIndex, int primitiveIndex, int skinIndex) {
        this.source = source;
        this.nodeIndex = nodeIndex;
        this.meshIndex = meshIndex;
        this.primitiveIndex = primitiveIndex;
        this.skinIndex = skinIndex;
        int n = source.positions().length;
        this.posedPositions = new float[n];
        this.posedNormals = new float[n];
    }

    public GltfPrimitive source() { return source; }

    public int nodeIndex() { return nodeIndex; }

    public int meshIndex() { return meshIndex; }

    public int primitiveIndex() { return primitiveIndex; }

    public int materialIndex() { return source.materialIndex(); }

    /** Skin index used for CPU skinning, or -1 when the primitive is transformed rigidly. */
    public int skinIndex() { return skinIndex; }

    public boolean skinned() { return skinIndex >= 0; }

    public int vertexCount() { return posedPositions.length / 3; }

    /** float[N*3] in model root space. */
    public float[] posedPositions() { return posedPositions; }

    /** float[N*3] unit normals in model root space. */
    public float[] posedNormals() { return posedNormals; }
}
