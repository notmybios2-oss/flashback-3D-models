package com.flashbackgltf.mixin;

import com.flashbackgltf.client.FlashbackGltfRuntime;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Main-pass hook: after vanilla has submitted every entity (and Flashback's WrapOperation on
 * {@code EntityRenderDispatcher.submit} inside the same method has run), submit glTF props to the
 * same collector so they are drawn by {@code FeatureRenderDispatcher.renderSolidFeatures()} /
 * {@code renderTranslucentFeatures()} of the main pass.
 */
@Mixin(LevelRenderer.class)
public abstract class MixinLevelRenderer {

    @Inject(method = "submitEntities(Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;"
            + "Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",
            at = @At("TAIL"))
    private void flashbackGltf$submitProps(PoseStack poseStack, LevelRenderState levelRenderState,
            SubmitNodeCollector collector, CallbackInfo ci) {
        FlashbackGltfRuntime.submitMainPass(poseStack, levelRenderState, collector);
    }
}
