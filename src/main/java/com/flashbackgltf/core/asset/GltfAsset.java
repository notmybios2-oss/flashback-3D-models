package com.flashbackgltf.core.asset;

import com.flashbackgltf.core.math.Bounds3f;
import java.util.List;

/**
 * Fully decoded, immutable-by-convention glTF asset.
 *
 * @param sceneRoots root node indices of the default scene (or all parentless nodes if no scene)
 */
public record GltfAsset(
        String sourceName,
        List<GltfMesh> meshes,
        List<GltfMaterial> materials,
        List<GltfImageData> images,
        List<GltfNode> nodes,
        List<GltfSkin> skins,
        List<GltfAnimation> animations,
        int[] sceneRoots) {

    public int totalVertexCount() {
        int n = 0;
        for (GltfMesh m : meshes) for (GltfPrimitive p : m.primitives()) n += p.vertexCount();
        return n;
    }

    public int totalTriangleCount() {
        int n = 0;
        for (GltfMesh m : meshes) for (GltfPrimitive p : m.primitives()) n += p.triangleCount();
        return n;
    }

    public GltfNode findNode(String name) {
        for (GltfNode node : nodes) if (name.equals(node.name())) return node;
        return null;
    }

    public GltfAnimation findAnimation(String name) {
        for (GltfAnimation a : animations) if (name.equals(a.name())) return a;
        return null;
    }

    /** Union of primitive-local bounds (ignores node transforms). */
    public Bounds3f rawMeshBounds() {
        Bounds3f b = Bounds3f.EMPTY;
        for (GltfMesh m : meshes) for (GltfPrimitive p : m.primitives()) b = b.union(p.localBounds());
        return b;
    }
}
