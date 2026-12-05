package com.flashbackgltf.mixin;

import com.flashbackgltf.client.FlashbackGltfRuntime;
import com.mojang.blaze3d.vertex.PoseStack;
import net.irisshaders.iris.mixin.LevelRendererAccessor;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Iris shadow-pass hook. Iris' {@code ShadowRenderer} neither runs {@code LevelRenderer.submitEntities}
 * nor Fabric's {@code COLLECT_SUBMITS}, so shadow-casting props are submitted here, into the same
 * {@code submitNodeStorage} that Iris flushes with {@code FeatureRenderDispatcher.renderAllFeatures()}.
 * The three doubles are the shadow camera world position (Iris submits entities at {@code world - cam}).
 *
 * <p>Only applied when Iris is loaded ({@link FlashbackGltfMixinPlugin}); Mixin reads this class as
 * bytes, so the Iris types in the handler signature are never resolved without Iris. {@code require = 0}
 * keeps an Iris update that renames the method from crashing the client (the hook just goes dead).
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shadows.ShadowRenderer")
public abstract class MixinShadowRenderer {

    @Shadow
    @Final
    private SubmitNodeStorage submitNodeStorage;

    @Inject(method = "renderEntities(Lnet/irisshaders/iris/mixin/LevelRendererAccessor;"
            + "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;F"
            + "Lnet/minecraft/client/renderer/culling/Frustum;DDD)I",
            at = @At("TAIL"), require = 0)
    private void flashbackGltf$submitShadowProps(LevelRendererAccessor levelRenderer,
            EntityRenderDispatcher dispatcher, MultiBufferSource.BufferSource bufferSource, PoseStack poseStack,
            float partialTick, Frustum frustum, double camX, double camY, double camZ,
            CallbackInfoReturnable<Integer> cir) {
        FlashbackGltfRuntime.submitShadowPass(poseStack, frustum, camX, camY, camZ, this.submitNodeStorage);
    }
}
