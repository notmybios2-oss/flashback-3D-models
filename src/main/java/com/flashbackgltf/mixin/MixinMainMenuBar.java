package com.flashbackgltf.mixin;

import com.flashbackgltf.client.ui.GltfEditorUi;
import com.moulberry.flashback.editor.ui.windows.MainMenuBar;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fallback "glTF" menu at the end of Flashback's main menu bar ({@code MainMenuBar.renderInner()}). */
@Mixin(MainMenuBar.class)
public abstract class MixinMainMenuBar {

    @Inject(method = "renderInner()V", at = @At("TAIL"), require = 0)
    private static void flashbackGltf$glTFMenu(CallbackInfo ci) {
        GltfEditorUi.renderMainMenu();
    }
}
