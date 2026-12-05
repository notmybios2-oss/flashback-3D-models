package com.flashbackgltf.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import java.util.Map;
import net.irisshaders.iris.pipeline.IrisPipelines;
import net.minecraft.client.renderer.RenderPipelines;

/**
 * The only class referencing Iris internals. Loaded exclusively when {@code isModLoaded("iris")}
 * (see {@link GltfPipelines#bootstrap()}), so the client runs without Iris.
 */
final class IrisBridge {

    private IrisBridge() {
    }

    /**
     * Copies the Iris shader mapping (main AND shadow maps) of the matching vanilla entity pipeline
     * onto every custom pipeline. Returns the number of mapped pipelines.
     */
    static int mapPipelines(Map<PipelineKind, RenderPipeline> pipelines) {
        int n = 0;
        for (Map.Entry<PipelineKind, RenderPipeline> e : pipelines.entrySet()) {
            RenderPipeline source = switch (e.getKey().irisSource()) {
                case SOLID -> RenderPipelines.ENTITY_SOLID;
                case CUTOUT -> RenderPipelines.ENTITY_CUTOUT;
                case TRANSLUCENT -> RenderPipelines.ENTITY_TRANSLUCENT;
            };
            IrisPipelines.copyPipeline(source, e.getValue());
            n++;
        }
        return n;
    }
}
