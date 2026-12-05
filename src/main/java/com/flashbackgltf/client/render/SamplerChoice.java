package com.flashbackgltf.client.render;

import com.flashbackgltf.core.asset.SamplerHints;
import com.flashbackgltf.core.persistence.TextureFilter;

/**
 * Resolved sampler state (no mipmaps). {@code nearest} applies to min and mag filter alike.
 * Pure policy: a NEAREST prop filter forces NEAREST; a LINEAR prop filter honours an explicit glTF
 * NEAREST mag filter (pixel-art assets) and is LINEAR otherwise. MIRRORED_REPEAT maps to REPEAT
 * (Minecraft samplers expose REPEAT / CLAMP_TO_EDGE only).
 */
public record SamplerChoice(boolean nearest, boolean clampS, boolean clampT) {

    public static SamplerChoice of(SamplerHints hints, TextureFilter propFilter) {
        SamplerHints h = hints == null ? SamplerHints.DEFAULT : hints;
        boolean nearest = propFilter == TextureFilter.NEAREST || h.magFilter() == SamplerHints.NEAREST;
        return new SamplerChoice(nearest, h.wrapS() == SamplerHints.CLAMP_TO_EDGE,
                h.wrapT() == SamplerHints.CLAMP_TO_EDGE);
    }

    /** Small stable integer for cache keys (3 bits). */
    public int bits() {
        return (nearest ? 1 : 0) | (clampS ? 2 : 0) | (clampT ? 4 : 0);
    }
}
