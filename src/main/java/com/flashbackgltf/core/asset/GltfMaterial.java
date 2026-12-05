package com.flashbackgltf.core.asset;

/**
 * Normalized metallic-roughness material. Texture refs are nullable.
 * {@code specularGlossinessFallback} is true when values were mapped from
 * KHR_materials_pbrSpecularGlossiness (diffuse -> baseColor, 1 - glossiness -> roughness).
 */
public record GltfMaterial(
        String name,
        float[] baseColorFactor,
        TextureRef baseColorTexture,
        float metallicFactor,
        float roughnessFactor,
        TextureRef metallicRoughnessTexture,
        TextureRef normalTexture,
        TextureRef occlusionTexture,
        float[] emissiveFactor,
        TextureRef emissiveTexture,
        AlphaMode alphaMode,
        float alphaCutoff,
        boolean doubleSided,
        boolean specularGlossinessFallback) {

    /** Spec default material used for primitives without a material index. */
    public static GltfMaterial defaultMaterial() {
        return new GltfMaterial("default", new float[] {1f, 1f, 1f, 1f}, null, 1f, 1f, null, null, null,
                new float[] {0f, 0f, 0f}, null, AlphaMode.OPAQUE, 0.5f, false, false);
    }
}
