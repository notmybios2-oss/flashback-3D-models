package com.flashbackgltf.core.asset;

import org.joml.Matrix4f;

/** @param skeleton skeleton root node index or -1. inverseBindMatrices are identity if absent. */
public record GltfSkin(String name, int[] joints, Matrix4f[] inverseBindMatrices, int skeleton) {
}
