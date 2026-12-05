package com.flashbackgltf.mixin;

import com.flashbackgltf.client.ui.EditorKeyRouter;
import com.flashbackgltf.client.ui.GltfEditorUi;
import com.moulberry.flashback.editor.ui.CustomImGuiImplGlfw;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.ReplayUI;
import imgui.moulberry90.ImGuiIO;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Editor shortcuts at the GLFW level (M7). Flashback's {@code keyCallback} gives a key either to
 * Minecraft or to ImGui ({@code shouldPassToMinecraft}): T (chat), S (walk back) and R (Iris reload
 * shaders, main frame active) never reached ImGui, and AZERTY Ctrl+Z ({@code GLFW_KEY_W}, name "z")
 * was taken by "walk forward". Hook 1 keeps editor shortcuts away from Minecraft / Iris; hook 2 queues
 * every editor shortcut press for {@link GltfEditorUi} (drained once per frame, deduplicated against
 * Flashback's own keybinds). Classification lives in the pure {@link EditorKeyRouter}; both hooks are
 * {@code require = 0} and fail-safe.
 */
@Mixin(value = CustomImGuiImplGlfw.class, remap = false)
public abstract class MixinCustomImGuiImplGlfw {

    @Shadow @Final protected static boolean IS_APPLE;

    @Unique
    private static String flashbackGltf$keyName(int key, int scancode) {
        try {
            return GLFW.glfwGetKeyName(key, scancode);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    @Inject(method = "shouldPassToMinecraft(Limgui/moulberry90/ImGuiIO;JIII)Z", at = @At("HEAD"),
            cancellable = true, require = 0)
    private void flashbackGltf$keepEditorKeys(ImGuiIO io, long window, int key, int scancode, int mods,
            CallbackInfoReturnable<Boolean> cir) {
        try {
            boolean shift = (mods & EditorKeyRouter.MOD_SHIFT) != 0;
            boolean ctrl = EditorKeyRouter.ctrlOrCmd(mods, IS_APPLE);
            boolean alt = (mods & EditorKeyRouter.MOD_ALT) != 0;
            if (GltfEditorUi.shouldInterceptGlfwKey(io, key, flashbackGltf$keyName(key, scancode), shift, ctrl, alt)) {
                cir.setReturnValue(false);
            }
        } catch (RuntimeException | LinkageError e) {
            // fall through to Flashback's own routing
        }
    }

    @Inject(method = "keyCallback(JIIII)V", at = @At("HEAD"), require = 0)
    private void flashbackGltf$queueEditorKeys(long window, int key, int scancode, int action, int mods, CallbackInfo ci) {
        try {
            if (action != GLFW.GLFW_PRESS || !ReplayUI.isActive() || Minecraft.getInstance().screen != null
                    || ImGuiHelper.getEditingKeybind() != null) {
                return;
            }
            boolean shift = (mods & EditorKeyRouter.MOD_SHIFT) != 0;
            boolean ctrl = EditorKeyRouter.ctrlOrCmd(mods, IS_APPLE);
            boolean alt = (mods & EditorKeyRouter.MOD_ALT) != 0;
            GltfEditorUi.onGlfwKeyPress(key, flashbackGltf$keyName(key, scancode), shift, ctrl, alt);
        } catch (RuntimeException | LinkageError e) {
            // never break Flashback's key callback
        }
    }
}
