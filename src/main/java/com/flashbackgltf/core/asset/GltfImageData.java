package com.flashbackgltf.core.asset;

/**
 * Raw encoded image (PNG/JPEG bytes, not decoded) ready for upload by the client layer.
 * {@code sampler} is the sampler of the first texture referencing this image (DEFAULT if none).
 */
public record GltfImageData(String name, String mimeType, byte[] bytes, SamplerHints sampler) {

    public boolean isPng() {
        return bytes != null && bytes.length >= 8 && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P'
                && bytes[2] == 'N' && bytes[3] == 'G';
    }

    public boolean isJpeg() {
        return bytes != null && bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8;
    }
}
