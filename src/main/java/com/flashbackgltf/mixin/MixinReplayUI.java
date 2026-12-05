package com.flashbackgltf.mixin;

import com.flashbackgltf.client.ui.GltfEditorUi;
import com.moulberry.flashback.editor.ui.ReplayUI;
import imgui.moulberry90.ImGui;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Viewport editor hooks in {@code ReplayUI.drawOverlayInternal()} (frame order, see
 * {@code m5-bytecode-facts.md} section 1.3):
 * <ol>
 *   <li><b>A</b> after {@code ImGui.newFrame()}: {@code ImGuizmo.beginFrame()} outside any window.</li>
 *   <li><b>B</b> before the unique {@code ImGui.isWindowHovered()} inside {@code "Main"}: gizmo, outline
 *       and placement preview on Main's draw list (frame rect final, camera not grabbed yet).</li>
 *   <li><b>C</b> head of {@code handleBasicInputs()}: gizmo / placement / 3D prop-pick clicks are
 *       consumed before Flashback grabs the camera (button 0) or opens {@code ###EntityPopup} (button 1).</li>
 *   <li><b>D</b> after {@code TimelineWindow.render()}: floating windows, popups and hotkeys.</li>
 * </ol>
 * Every hook is {@code require = 0} and every call is fail-safe inside {@link GltfEditorUi}.
 */
@Mixin(ReplayUI.class)
public abstract class MixinReplayUI {

    @Shadow
    private static boolean popupOpenLastFrame;

    @Shadow
    private static HitResult getLookTarget() {
        throw new AssertionError("shadowed");
    }

    @Inject(method = "drawOverlayInternal()V",
            at = @At(value = "INVOKE", target = "Limgui/moulberry90/ImGui;newFrame()V", shift = At.Shift.AFTER),
            require = 0)
    private static void flashbackGltf$beginGizmoFrame(CallbackInfo ci) {
        GltfEditorUi.beginGizmoFrame();
    }

    @Inject(method = "drawOverlayInternal()V",
            at = @At(value = "INVOKE", target = "Limgui/moulberry90/ImGui;isWindowHovered()Z", ordinal = 0),
            require = 0)
    private static void flashbackGltf$renderViewport(CallbackInfo ci) {
        GltfEditorUi.renderViewport(popupOpenLastFrame);
    }

    @Inject(method = "handleBasicInputs()V", at = @At("HEAD"), cancellable = true, require = 0)
    private static void flashbackGltf$viewportInput(CallbackInfo ci) {
        HitResult look = null;
        try {
            if (ImGui.isMouseClicked(1)) {
                look = getLookTarget(); // right-click picks must beat Flashback's entity / block target
            }
        } catch (RuntimeException | LinkageError e) {
            look = null;
        }
        if (GltfEditorUi.handleViewportInput(look)) {
            ci.cancel();
        }
    }

    @Inject(method = "drawOverlayInternal()V",
            at = @At(value = "INVOKE",
                    target = "Lcom/moulberry/flashback/editor/ui/windows/TimelineWindow;render()V",
                    shift = At.Shift.AFTER),
            require = 0)
    private static void flashbackGltf$afterTimeline(CallbackInfo ci) {
        GltfEditorUi.renderOverlay();
    }
}
