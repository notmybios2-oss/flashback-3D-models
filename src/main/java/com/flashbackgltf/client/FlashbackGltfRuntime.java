package com.flashbackgltf.client;

import com.flashbackgltf.client.render.GltfPropRenderer;
import com.flashbackgltf.client.render.GltfTextureCache;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.LevelRenderState;

/**
 * Process-wide singletons created by {@link FlashbackGltfClient}. Mixins go through the static
 * {@code submit*} helpers, which no-op until {@link #install} ran and never let an exception escape
 * into the vanilla / Iris render loop (the first failure per pass is logged, later ones are counted).
 */
public final class FlashbackGltfRuntime {

    private static volatile FlashbackGltfRuntime instance;

    private static volatile boolean mainPassFailureLogged;
    private static volatile boolean shadowPassFailureLogged;

    private final GltfTextureCache textureCache;
    private final ClientSceneController controller;
    private final GltfPropRenderer renderer;

    FlashbackGltfRuntime(GltfTextureCache textureCache, ClientSceneController controller, GltfPropRenderer renderer) {
        this.textureCache = textureCache;
        this.controller = controller;
        this.renderer = renderer;
    }

    static void install(FlashbackGltfRuntime runtime) {
        instance = runtime;
    }

    /** The installed runtime, or {@code null} before client init (or if init failed). */
    public static FlashbackGltfRuntime get() {
        return instance;
    }

    public GltfTextureCache textureCache() {
        return textureCache;
    }

    public ClientSceneController controller() {
        return controller;
    }

    public GltfPropRenderer renderer() {
        return renderer;
    }

    /** Called by {@code MixinLevelRenderer} at TAIL of {@code LevelRenderer.submitEntities}. */
    public static void submitMainPass(PoseStack poseStack, LevelRenderState levelRenderState,
            SubmitNodeCollector collector) {
        FlashbackGltfRuntime rt = instance;
        if (rt == null || poseStack == null || levelRenderState == null || collector == null) {
            return;
        }
        try {
            rt.renderer.submitMainPass(poseStack, levelRenderState, collector);
        } catch (RuntimeException | LinkageError e) {
            if (!mainPassFailureLogged) {
                mainPassFailureLogged = true;
                FlashbackGltfClient.LOGGER.error("glTF main-pass submit failed (further failures suppressed)", e);
            }
        }
    }

    /** Called by {@code MixinShadowRenderer} at TAIL of Iris {@code ShadowRenderer.renderEntities}. */
    public static void submitShadowPass(PoseStack poseStack, Frustum frustum, double camX, double camY, double camZ,
            SubmitNodeCollector collector) {
        FlashbackGltfRuntime rt = instance;
        if (rt == null || poseStack == null || frustum == null || collector == null) {
            return;
        }
        try {
            rt.renderer.submitShadowPass(poseStack, frustum, camX, camY, camZ, collector);
        } catch (RuntimeException | LinkageError e) {
            if (!shadowPassFailureLogged) {
                shadowPassFailureLogged = true;
                FlashbackGltfClient.LOGGER.error("glTF shadow-pass submit failed (further failures suppressed)", e);
            }
        }
    }
}
