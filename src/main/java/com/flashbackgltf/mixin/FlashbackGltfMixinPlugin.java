package com.flashbackgltf.mixin;

import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Applies {@link MixinShadowRenderer} only when Iris is loaded; every other mixin (including the
 * Flashback undo-history hooks {@link #EDITOR_SCENE_MIXINS}) is unconditional because Flashback is a hard
 * dependency.
 */
public final class FlashbackGltfMixinPlugin implements IMixinConfigPlugin {

    public static final String SHADOW_RENDERER_MIXIN = "com.flashbackgltf.mixin.MixinShadowRenderer";
    public static final String IRIS_MOD_ID = "iris";
    /** Flashback {@code EditorScene} / {@code EditorSceneHistory} undo-recency mixins (always applied). */
    public static final Set<String> EDITOR_SCENE_MIXINS = Set.of(
            "com.flashbackgltf.mixin.MixinEditorScene",
            "com.flashbackgltf.mixin.EditorSceneAccessor",
            "com.flashbackgltf.mixin.EditorSceneHistoryAccessor",
            "com.flashbackgltf.mixin.EditorStateAccessor");
    /** Flashback GLFW key routing hook (M7, always applied: editor shortcuts on every keyboard layout). */
    public static final String CUSTOM_IMGUI_GLFW_MIXIN = "com.flashbackgltf.mixin.MixinCustomImGuiImplGlfw";

    private final BooleanSupplier irisLoaded;

    public FlashbackGltfMixinPlugin() {
        this(() -> FabricLoader.getInstance().isModLoaded(IRIS_MOD_ID));
    }

    /** Test seam: {@code irisLoaded} replaces the {@code FabricLoader} mod check. */
    public FlashbackGltfMixinPlugin(BooleanSupplier irisLoaded) {
        this.irisLoaded = irisLoaded;
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (SHADOW_RENDERER_MIXIN.equals(mixinClassName)) {
            return irisLoaded.getAsBoolean();
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
