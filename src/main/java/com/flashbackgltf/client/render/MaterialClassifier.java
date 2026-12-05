package com.flashbackgltf.client.render;

import com.flashbackgltf.core.asset.AlphaMode;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfMaterial;
import com.flashbackgltf.core.asset.TextureRef;
import java.util.List;

/** Pure glTF material to pipeline / texture decisions. No Minecraft dependency. */
public final class MaterialClassifier {

    /** Cutoff baked into the {@code ALPHA_CUTOUT} define of the cutout pipelines. */
    public static final float PIPELINE_ALPHA_CUTOFF = 0.1f;

    private static final GltfMaterial DEFAULT = GltfMaterial.defaultMaterial();

    private MaterialClassifier() {
    }

    /** The primitive's material, or the spec default when {@code materialIndex < 0} or out of range. */
    public static GltfMaterial materialOf(GltfAsset asset, int materialIndex) {
        List<GltfMaterial> mats = asset == null ? null : asset.materials();
        if (materialIndex < 0 || mats == null || materialIndex >= mats.size() || mats.get(materialIndex) == null) {
            return DEFAULT;
        }
        return mats.get(materialIndex);
    }

    public static PipelineKind baseKind(GltfMaterial m) {
        AlphaMode mode = m.alphaMode() == null ? AlphaMode.OPAQUE : m.alphaMode();
        boolean ds = m.doubleSided();
        return switch (mode) {
            case OPAQUE -> ds ? PipelineKind.SOLID_DOUBLE_SIDED : PipelineKind.SOLID;
            case MASK -> ds ? PipelineKind.CUTOUT : PipelineKind.CUTOUT_CULL;
            case BLEND -> ds ? PipelineKind.TRANSLUCENT : PipelineKind.TRANSLUCENT_CULL;
        };
    }

    /**
     * Cutoff to bake into a texture variant ({@code alpha < cutoff -> 0}), or NaN when the pipeline's
     * built-in {@code 0.1} cutoff already matches (or the material is not MASK).
     */
    public static float bakedCutoff(GltfMaterial m) {
        if (m.alphaMode() != AlphaMode.MASK) {
            return Float.NaN;
        }
        float c = m.alphaCutoff();
        if (!Float.isFinite(c) || c == PIPELINE_ALPHA_CUTOFF) {
            return Float.NaN;
        }
        return Math.max(0f, Math.min(1f, c));
    }

    /** True when the material needs the emissive companion pass at the given prop strength. */
    public static boolean isEmissive(GltfMaterial m, float emissiveStrength) {
        if (!(emissiveStrength > 0f)) {
            return false;
        }
        float[] e = m.emissiveFactor();
        if (e == null) {
            return false;
        }
        for (int i = 0; i < Math.min(3, e.length); i++) {
            if (e[i] > 0f) {
                return true;
            }
        }
        return false;
    }

    /** Image index of a texture ref, or -1 when absent / out of range. */
    public static int imageIndex(GltfAsset asset, TextureRef ref) {
        if (ref == null || asset == null || asset.images() == null) {
            return -1;
        }
        int i = ref.imageIndex();
        return i >= 0 && i < asset.images().size() && asset.images().get(i) != null ? i : -1;
    }
}
