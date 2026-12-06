package com.flashbackgltf.mixin;

import com.flashbackgltf.client.ui.FlashbackUndoTracker;
import com.flashbackgltf.client.ui.HistorySeq;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import java.util.function.Consumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stamps every native Flashback edit ({@code EditorScene.push}) and undo with the shared
 * {@link HistorySeq} so Ctrl+Z / Ctrl+Y can be routed to the most recent of the glTF and Flashback
 * histories. Stamps are kept per {@code EditorScene} (M9: per-scene undo). Read-only: Flashback's history
 * itself is never modified.
 */
@Mixin(value = EditorScene.class, remap = false)
public abstract class MixinEditorScene {

    @Inject(method = "push(Lcom/moulberry/flashback/state/EditorSceneHistoryEntry;)V", at = @At("TAIL"), require = 0)
    private void flashbackGltf$push(EditorSceneHistoryEntry entry, CallbackInfo ci) {
        try {
            FlashbackUndoTracker.recordFlashbackEdit(this, entry, HistorySeq.next());
        } catch (RuntimeException | LinkageError e) {
            // recency bookkeeping only; Flashback's own history is unaffected
        }
    }

    @Inject(method = "undo(Ljava/util/function/Consumer;)V", at = @At("HEAD"), require = 0)
    private void flashbackGltf$undo(Consumer<String> consumer, CallbackInfo ci) {
        try {
            EditorSceneHistoryAccessor h = (EditorSceneHistoryAccessor) (Object) ((EditorSceneAccessor) (Object) this)
                    .flashbackGltf$history();
            if (h != null && h.flashbackGltf$position() > 0) {
                FlashbackUndoTracker.recordFlashbackUndo(this, HistorySeq.next());
            }
        } catch (RuntimeException | LinkageError e) {
            // recency bookkeeping only
        }
    }
}
