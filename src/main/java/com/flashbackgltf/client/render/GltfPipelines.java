package com.flashbackgltf.client.render;

import com.flashbackgltf.client.FlashbackGltfClient;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.EnumMap;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * Custom {@code Mode.TRIANGLES} entity pipelines (vanilla {@code RenderTypes.entity*} are fixed to
 * QUADS). Built from {@code RenderPipelines.ENTITY_SNIPPET} with the vertex format overridden to
 * {@code ENTITY / TRIANGLES}, registered with {@code RenderPipelines.register}, then mapped onto the
 * vanilla entity programs in Iris (main + shadow shader maps) when Iris is loaded.
 */
public final class GltfPipelines {

    public static final String NAMESPACE = FlashbackGltfClient.MOD_ID;

    private static final Map<PipelineKind, RenderPipeline> PIPELINES = new EnumMap<>(PipelineKind.class);
    private static volatile boolean bootstrapped;

    private GltfPipelines() {
    }

    /** Builds + registers all custom TRIANGLES pipelines and, when Iris is loaded, maps them via IrisBridge. Idempotent. */
    public static synchronized void bootstrap() {
        if (bootstrapped) {
            return;
        }
        for (PipelineKind kind : PipelineKind.values()) {
            PIPELINES.put(kind, RenderPipelines.register(build(kind)));
        }
        bootstrapped = true;
        if (FabricLoader.getInstance().isModLoaded("iris")) {
            try {
                int mapped = IrisBridge.mapPipelines(PIPELINES);
                FlashbackGltfClient.LOGGER.info("Mapped {} glTF pipelines onto Iris entity programs", mapped);
            } catch (RuntimeException | LinkageError e) {
                FlashbackGltfClient.LOGGER.error("Iris pipeline mapping failed; glTF props may not render with shaders", e);
            }
        }
    }

    public static boolean isBootstrapped() {
        return bootstrapped;
    }

    /** The registered pipeline for {@code kind}; {@link #bootstrap()} must have run. */
    public static RenderPipeline get(PipelineKind kind) {
        RenderPipeline p = PIPELINES.get(kind);
        if (p == null) {
            throw new IllegalStateException("GltfPipelines.bootstrap() has not run");
        }
        return p;
    }

    public static Identifier location(PipelineKind kind) {
        return Identifier.fromNamespaceAndPath(NAMESPACE, "pipeline/" + kind.path());
    }

    private static RenderPipeline build(PipelineKind kind) {
        RenderPipeline.Builder b = RenderPipeline.builder(RenderPipelines.ENTITY_SNIPPET)
                .withLocation(location(kind))
                .withSampler("Sampler1")
                .withVertexFormat(DefaultVertexFormat.ENTITY, VertexFormat.Mode.TRIANGLES);
        switch (kind) {
            case SOLID -> b.withCull(true);
            case SOLID_DOUBLE_SIDED -> b.withCull(false);
            case CUTOUT -> b.withShaderDefine("ALPHA_CUTOUT", MaterialClassifier.PIPELINE_ALPHA_CUTOFF).withCull(false);
            case CUTOUT_CULL -> b.withShaderDefine("ALPHA_CUTOUT", MaterialClassifier.PIPELINE_ALPHA_CUTOFF).withCull(true);
            case TRANSLUCENT -> b.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT)).withCull(false);
            case TRANSLUCENT_CULL -> b.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT)).withCull(true);
            case EMISSIVE -> b.withColorTargetState(new ColorTargetState(BlendFunction.ADDITIVE))
                    .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
                    .withCull(false);
        }
        return b.build();
    }
}
