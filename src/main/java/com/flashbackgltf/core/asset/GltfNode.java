package com.flashbackgltf.core.asset;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Scene graph node. JOML objects are owned by the asset: never mutate them, copy instead.
 *
 * @param parent      parent node index or -1 for roots
 * @param mesh        mesh index or -1
 * @param skin        skin index or -1
 * @param restMatrix  exact local rest matrix (the original node.matrix when {@code hasMatrix},
 *                    else composed from TRS)
 * @param hasMatrix   true when the node was authored with a column-major matrix[16]; TRS is then the
 *                    JOML decomposition, and the exact restMatrix must be used while unanimated
 */
public record GltfNode(
        int index,
        String name,
        int parent,
        int[] children,
        int mesh,
        int skin,
        Vector3f translation,
        Quaternionf rotation,
        Vector3f scale,
        Matrix4f restMatrix,
        boolean hasMatrix) {
}
