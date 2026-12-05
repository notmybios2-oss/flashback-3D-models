package com.flashbackgltf.core.asset;

/**
 * Reference from a material slot to an image. {@code imageIndex} indexes {@link GltfAsset#images()}.
 * {@code scale} carries normalTexture.scale / occlusionTexture.strength (1.0 otherwise).
 */
public record TextureRef(int textureIndex, int imageIndex, int texCoord, float scale, SamplerHints sampler) {
}
