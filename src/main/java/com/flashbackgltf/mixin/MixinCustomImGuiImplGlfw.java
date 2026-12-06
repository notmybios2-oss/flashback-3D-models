package com.flashbackgltf.mixin;

import com.flashbackgltf.client.ui.EditorKeyRouter;
import com.flashbackgltf.client.ui.GltfEditorUi;
import com.moulberry.flashback.editor.ui.CustomImGuiImplGlfw;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.ReplayUI;
import imgui.moulberry90.ImGuiIO;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.input.KeyEvent;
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
 * Editor shortcuts at the GLFW level (M7 / M8). Flashback's {@code keyCallback} gives a key either to
 * Minecraft or to ImGui ({@code shouldPassToMinecraft}): T (chat) and R (Iris reload shaders) never
 * reached ImGui, and AZERTY Ctrl+Z ({@code GLFW_KEY_W}, name "z") was taken by "walk forward".
 *
 * <p><b>GImGui == NULL.</b> Both hooks run inside {@code GLFW.glfwPollEvents()}, outside
 * {@code ReplayUI.drawOverlayInternal()}, where no Dear ImGui context is current: a single
 * {@code ImGui.*} / {@code ImGuizmo.*} call here is a native assertion and kills the game. The hooks read
 * only pure-Java state ({@link GltfEditorUi#frameSnapshot()}, {@code ReplayUI.isActive()} /
 * {@code isMovingCamera()} / {@code hasAnyPopupOpen}, {@code ImGuiHelper.getEditingKeybind()}, all plain
 * field reads verified with javap) and Minecraft's options. The {@code ImGuiIO} parameter is never used.
 *
 * <p><b>Spectator movement.</b> Keys bound to {@code keyUp / keyDown / keyLeft / keyRight / keyJump /
 * keyShift / keySprint} (matched exactly like Flashback: {@code KeyMapping.matches(new KeyEvent(key,
 * scancode, mods))}) are reported as movement keys, so {@link EditorKeyRouter} never steals them in the
 * open viewport. RELEASE events are never blocked (Flashback does not even route them through
 * {@code shouldPassToMinecraft}). Both hooks are {@code require = 0} and catch every {@code Throwable}.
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

    /** True when the key drives Flashback's spectator camera (move / fly up / fly down / sprint). */
    @Unique
    private static boolean flashbackGltf$isMovementKey(int key, int scancode, int mods) {
        try {
            Minecraft mc = Minecraft.getInstance();
            Options o = mc == null ? null : mc.options;
            if (o == null) {
                return false;
            }
            KeyEvent event = new KeyEvent(key, scancode, mods);
            for (KeyMapping k : new KeyMapping[] {o.keyUp, o.keyDown, o.keyLeft, o.keyRight, o.keyJump, o.keyShift,
                    o.keySprint}) {
                if (k != null && k.matches(event)) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException | LinkageError e) {
            return true; // unknown: treat as movement, never steal it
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
            if (GltfEditorUi.shouldInterceptGlfwKey(key, flashbackGltf$keyName(key, scancode),
                    flashbackGltf$isMovementKey(key, scancode, mods), shift, ctrl, alt)) {
                cir.setReturnValue(false);
            }
        } catch (Throwable t) {
            // fall through to Flashback's own routing
        }
    }

    @Inject(method = "keyCallback(JIIII)V", at = @At("HEAD"), require = 0)
    private void flashbackGltf$queueEditorKeys(long window, int key, int scancode, int action, int mods, CallbackInfo ci) {
        try {
            if (!ReplayUI.isActive() || Minecraft.getInstance().screen != null || ImGuiHelper.getEditingKeybind() != null) {
                GltfEditorUi.onGlfwInactive();
                return;
            }
            boolean shift = (mods & EditorKeyRouter.MOD_SHIFT) != 0;
            boolean ctrl = EditorKeyRouter.ctrlOrCmd(mods, IS_APPLE);
            boolean alt = (mods & EditorKeyRouter.MOD_ALT) != 0;
            GltfEditorUi.onGlfwKeyPress(key, action, flashbackGltf$keyName(key, scancode),
                    flashbackGltf$isMovementKey(key, scancode, mods), shift, ctrl, alt);
        } catch (Throwable t) {
            // never break Flashback's key callback
        }
    }
}
