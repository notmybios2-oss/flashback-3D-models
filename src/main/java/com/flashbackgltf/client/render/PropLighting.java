package com.flashbackgltf.client.render;

import com.flashbackgltf.core.persistence.LightingMode;
import com.flashbackgltf.core.persistence.PropDefinition;
import net.minecraft.util.LightCoordsUtil;

/** Per-prop packed light selection ({@code LightCoordsUtil} layout). */
public final class PropLighting {

    /** Samples packed world light at a world position (live: {@code LevelRenderer.getLightCoords}). */
    @FunctionalInterface
    public interface WorldLightSampler {
        int sample(double x, double y, double z);
    }

    private PropLighting() {
    }

    /** {@code LightCoordsUtil.pack(block, sky)} with both values clamped to {@code 0..15}. */
    public static int packOverride(int block, int sky) {
        return LightCoordsUtil.pack(clamp15(block), clamp15(sky));
    }

    /**
     * WORLD: light at the prop origin; OFFSET: light at origin + lightOffset; OVERRIDE: fixed
     * block/sky. A null sampler (no level) yields full bright for WORLD / OFFSET.
     */
    public static int lightFor(PropDefinition prop, double x, double y, double z, WorldLightSampler sampler) {
        LightingMode mode = prop.lightingMode == null ? LightingMode.WORLD : prop.lightingMode;
        if (mode == LightingMode.OVERRIDE) {
            return packOverride(prop.blockLightOverride, prop.skyLightOverride);
        }
        if (sampler == null) {
            return LightCoordsUtil.FULL_BRIGHT;
        }
        if (mode == LightingMode.OFFSET && prop.lightOffset != null && prop.lightOffset.length >= 3) {
            float[] o = prop.lightOffset;
            return sampler.sample(x + finite(o[0]), y + finite(o[1]), z + finite(o[2]));
        }
        return sampler.sample(x, y, z);
    }

    private static double finite(float f) {
        return Float.isFinite(f) ? f : 0.0;
    }

    private static int clamp15(int v) {
        return v < 0 ? 0 : Math.min(v, 15);
    }
}
