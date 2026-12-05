package com.flashbackgltf.mixin;

import com.flashbackgltf.client.ui.EditHistory;
import com.flashbackgltf.client.ui.FlashbackUndoTracker;
import com.flashbackgltf.client.ui.GltfEditorUi;
import com.flashbackgltf.client.ui.TimelineLayout;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.editor.ui.windows.TimelineWindow;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import java.util.List;
import java.util.function.Consumer;
import org.joml.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Native collapsible glTF rows in Flashback's timeline (Option A, {@code m5-bytecode-facts.md}
 * section 2): scroll height, row headers above "Add Element", keyframe shapes, click / drag /
 * box-select / delete / copy / paste input and {@code ##GltfKeyframePopup}. Also appends "3D Object" to
 * the "Add Element" popup, arbitrates Ctrl+Z / Ctrl+Y (+ Ctrl+Shift+Z) between the glTF history and
 * Flashback's {@code EditorScene} history by recency, and lets Up / Down jump to glTF keyframes too.
 * Every hook is {@code require = 0}; all work is fail-safe in {@link GltfEditorUi}.
 */
@Mixin(TimelineWindow.class)
public abstract class MixinTimelineWindow {

    @Shadow private static float x;
    @Shadow private static float y;
    @Shadow private static float width;
    @Shadow private static float height;
    @Shadow private static float mouseX;
    @Shadow private static float mouseY;
    @Shadow private static float timelineWidth;
    @Shadow private static float availableTicks;
    @Shadow private static int middleX;
    @Shadow private static int middleY;
    @Shadow private static int zoomBarHeight;
    @Shadow private static int keyframeSize;
    @Shadow private static int timelineOffset;
    @Shadow private static int minTicks;
    @Shadow private static int cursorTicks;
    @Shadow private static boolean zoomBarHovered;
    @Shadow private static boolean zoomBarExpanded;
    @Shadow private static boolean hoveredControls;
    @Shadow private static EditorScene editorScene;
    @Shadow private static EditorState editorState;
    @Shadow private static List<?> selectedKeyframesList;
    @Shadow private static Vector2f dragSelectOrigin;

    @Shadow
    private static int findClosestKeyframeForSnap(int tick) {
        throw new AssertionError("shadowed");
    }

    @Shadow
    private static void upgradeToSceneWrite() {
        throw new AssertionError("shadowed");
    }

    /** Copies the timeline's private layout statics into {@link GltfEditorUi#timelineLayout()}. */
    @Unique
    private static void flashbackGltf$sync() {
        try {
            TimelineLayout l = GltfEditorUi.timelineLayout();
            l.x = x;
            l.y = y;
            l.width = width;
            l.height = height;
            l.mouseX = mouseX;
            l.mouseY = mouseY;
            l.timelineWidth = timelineWidth;
            l.availableTicks = availableTicks;
            l.middleX = middleX;
            l.middleY = middleY;
            l.zoomBarHeight = zoomBarHeight;
            l.keyframeSize = keyframeSize;
            l.timelineOffset = timelineOffset;
            l.minTicks = minTicks;
            l.cursorTicks = cursorTicks;
            l.zoomBarHovered = zoomBarHovered;
            l.zoomBarExpanded = zoomBarExpanded;
            l.hoveredControls = hoveredControls;
            l.vanillaTracks = editorScene == null || editorScene.keyframeTracks == null ? 0 : editorScene.keyframeTracks.size();
            Vector2f origin = dragSelectOrigin;
            l.dragSelectX = origin == null ? Float.NaN : origin.x;
            l.dragSelectY = origin == null ? Float.NaN : origin.y;
        } catch (RuntimeException | LinkageError e) {
            // layout stays as last frame; every consumer is fail-safe
        }
    }

    // ------------------------------------------------------------------ renderInner

    @ModifyVariable(method = "renderInner(Lcom/moulberry/flashback/playback/ReplayServer;Lcom/moulberry/flashback/record/FlashbackMeta;)V", at = @At(value = "STORE", ordinal = 0), index = 7, require = 0)
    private static float flashbackGltf$totalTrackHeight(float totalTrackHeight) {
        flashbackGltf$sync();
        return totalTrackHeight + GltfEditorUi.extraTrackHeight();
    }

    @Inject(method = "renderInner(Lcom/moulberry/flashback/playback/ReplayServer;Lcom/moulberry/flashback/record/FlashbackMeta;)V",
            at = @At(value = "INVOKE", target = "Limgui/moulberry90/ImGui;isPopupOpen(Ljava/lang/String;I)Z"),
            require = 0)
    private static void flashbackGltf$popups(ReplayServer replayServer, FlashbackMeta metadata, CallbackInfo ci) {
        flashbackGltf$sync();
        GltfEditorUi.renderTimelinePopups(replayServer);
    }

    // ------------------------------------------------------------------ rows / keyframes

    @Inject(method = "renderKeyframeElements(FFII)V",
            at = @At(value = "INVOKE", target = "Limgui/moulberry90/ImGui;smallButton(Ljava/lang/String;)Z"),
            require = 0)
    private static void flashbackGltf$rows(float rowX, float contentY, int cursor, int middle, CallbackInfo ci) {
        flashbackGltf$sync();
        GltfEditorUi.renderTimelineRows(rowX, contentY, cursor, middle);
    }

    @Inject(method = "renderKeyframes(FFFIFI)V", at = @At("TAIL"), require = 0)
    private static void flashbackGltf$keyframes(float keysX, float contentY, float mouse, int min, float available,
            int totalTicks, CallbackInfo ci) {
        flashbackGltf$sync();
        int snap = -1;
        int candidate = GltfEditorUi.timelineSnapCandidate();
        if (candidate >= 0) {
            try {
                snap = findClosestKeyframeForSnap(candidate);
            } catch (RuntimeException | LinkageError e) {
                snap = -1;
            }
        }
        GltfEditorUi.renderTimelineKeys(keysX, contentY, totalTicks, snap);
    }

    // ------------------------------------------------------------------ input

    @Inject(method = "handleClick(Lcom/moulberry/flashback/playback/ReplayServer;IF)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void flashbackGltf$click(ReplayServer replayServer, int totalTicks, float contentY, CallbackInfo ci) {
        flashbackGltf$sync();
        if (GltfEditorUi.timelineClick(replayServer, totalTicks, contentY)) {
            ci.cancel();
        }
    }

    @Inject(method = "releaseGrabbed(Lcom/moulberry/flashback/playback/ReplayServer;IF)V",
            at = @At("HEAD"), require = 0)
    private static void flashbackGltf$release(ReplayServer replayServer, int totalTicks, float contentY, CallbackInfo ci) {
        flashbackGltf$sync();
        GltfEditorUi.timelineRelease(totalTicks, contentY);
    }

    @Unique
    private static int flashbackGltf$cursor;

    /** Flashback's native undo (same calls as {@code handleKeyPresses}), for layout-remapped Ctrl+Z (M7). */
    @Unique
    private static void flashbackGltf$nativeUndo() {
        try {
            if (editorScene != null) {
                upgradeToSceneWrite();
                editorScene.undo(ReplayUI::setInfoOverlayShort);
                if (editorState != null) {
                    editorState.markDirty();
                }
            }
        } catch (RuntimeException | LinkageError e) {
            // native undo unavailable; nothing else to do
        }
    }

    @Unique
    private static void flashbackGltf$nativeRedo() {
        try {
            if (editorScene != null) {
                upgradeToSceneWrite();
                editorScene.redo(ReplayUI::setInfoOverlayShort);
                if (editorState != null) {
                    editorState.markDirty();
                }
            }
        } catch (RuntimeException | LinkageError e) {
            // native redo unavailable; nothing else to do
        }
    }

    /** Publishes Flashback's undo / redo cursor (position + entry stamps) to {@link GltfEditorUi}. */
    @Unique
    private static void flashbackGltf$probe(EditorScene scene) {
        try {
            Object raw = scene == null ? null : ((EditorSceneAccessor) (Object) scene).flashbackGltf$history();
            if (raw == null) {
                GltfEditorUi.setFlashbackProbe(false, EditHistory.NONE, false, EditHistory.NONE);
                return;
            }
            EditorSceneHistoryAccessor h = (EditorSceneHistoryAccessor) raw;
            List<?> entries = h.flashbackGltf$entries();
            int pos = h.flashbackGltf$position();
            int size = entries == null ? 0 : entries.size();
            boolean canUndo = pos > 0 && pos <= size;
            boolean canRedo = pos >= 0 && pos < size;
            GltfEditorUi.setFlashbackProbe(canUndo,
                    canUndo ? FlashbackUndoTracker.seqOf(entries.get(pos - 1)) : EditHistory.NONE,
                    canRedo, canRedo ? FlashbackUndoTracker.seqOf(entries.get(pos)) : EditHistory.NONE);
        } catch (RuntimeException | LinkageError e) {
            GltfEditorUi.setFlashbackProbe(false, EditHistory.NONE, false, EditHistory.NONE);
        }
    }

    @Inject(method = "handleKeyPresses(Lcom/moulberry/flashback/playback/ReplayServer;II)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void flashbackGltf$keys(ReplayServer replayServer, int cursor, int totalTicks, CallbackInfo ci) {
        flashbackGltf$cursor = cursor;
        flashbackGltf$probe(editorScene);
        // M7: GLFW-level shortcuts (AZERTY Ctrl+Z, T / R / S) with Flashback's native history at hand
        // lambdas (not anonymous classes): mixin merges their synthetic methods into TimelineWindow
        GltfEditorUi.setNativeHistory(() -> flashbackGltf$nativeUndo(), () -> flashbackGltf$nativeRedo());
        GltfEditorUi.drainKeyQueue();
        // Ctrl+Shift+Z: extra redo shortcut (Flashback's REDO keybind needs exact modifiers, so it never matches)
        if (GltfEditorUi.timelineAltRedoNeedsNative() && editorScene != null) {
            try {
                upgradeToSceneWrite();
                editorScene.redo(ReplayUI::setInfoOverlayShort);
                if (editorState != null) {
                    editorState.markDirty();
                }
            } catch (RuntimeException | LinkageError e) {
                // native redo unavailable; nothing else to do
            }
        }
        boolean vanillaEmpty;
        try {
            vanillaEmpty = selectedKeyframesList == null || selectedKeyframesList.isEmpty();
        } catch (RuntimeException | LinkageError e) {
            vanillaEmpty = false;
        }
        if (GltfEditorUi.timelineKeyPresses(vanillaEmpty, cursor, totalTicks)) {
            ci.cancel();
        }
    }

    /** Ctrl+Z: run the glTF undo instead when the newest undoable edit is a glTF one. */
    @Redirect(method = "handleKeyPresses(Lcom/moulberry/flashback/playback/ReplayServer;II)V",
            at = @At(value = "INVOKE", target = "Lcom/moulberry/flashback/state/EditorScene;undo(Ljava/util/function/Consumer;)V"),
            require = 0)
    private static void flashbackGltf$undo(EditorScene scene, Consumer<String> consumer) {
        flashbackGltf$probe(scene);
        if (!GltfEditorUi.timelineUndo()) {
            scene.undo(consumer);
        }
    }

    /** Ctrl+Y / Ctrl+Shift+Z: run the glTF redo instead when its next redo is the older undone step. */
    @Redirect(method = "handleKeyPresses(Lcom/moulberry/flashback/playback/ReplayServer;II)V",
            at = @At(value = "INVOKE", target = "Lcom/moulberry/flashback/state/EditorScene;redo(Ljava/util/function/Consumer;)V"),
            require = 0)
    private static void flashbackGltf$redo(EditorScene scene, Consumer<String> consumer) {
        flashbackGltf$probe(scene);
        if (!GltfEditorUi.timelineRedo()) {
            scene.redo(consumer);
        }
    }

    /** Up arrow (next keyframe, {@code goToReplayTick} #2): also stop at the nearest later glTF key. */
    @ModifyArg(method = "handleKeyPresses(Lcom/moulberry/flashback/playback/ReplayServer;II)V",
            at = @At(value = "INVOKE", target = "Lcom/moulberry/flashback/playback/ReplayServer;goToReplayTick(I)V", ordinal = 2),
            index = 0, require = 0)
    private static int flashbackGltf$nextKey(int target) {
        return GltfEditorUi.adjustKeyJump(flashbackGltf$cursor, target, true);
    }

    /** Down arrow (previous keyframe, {@code goToReplayTick} #3): also stop at the nearest earlier glTF key. */
    @ModifyArg(method = "handleKeyPresses(Lcom/moulberry/flashback/playback/ReplayServer;II)V",
            at = @At(value = "INVOKE", target = "Lcom/moulberry/flashback/playback/ReplayServer;goToReplayTick(I)V", ordinal = 3),
            index = 0, require = 0)
    private static int flashbackGltf$prevKey(int target) {
        return GltfEditorUi.adjustKeyJump(flashbackGltf$cursor, target, false);
    }

    // ------------------------------------------------------------------ Add Element entry

    /**
     * "3D Object" in the "Add Element" popup ({@code ##AddKeyframeElement}): the first
     * {@code ImGui.endPopup()} after the {@code KeyframeRegistry.getTypes()} loop.
     */
    @Inject(method = "renderKeyframeElements(FFII)V",
            slice = @Slice(from = @At(value = "INVOKE",
                    target = "Lcom/moulberry/flashback/keyframe/KeyframeRegistry;getTypes()Ljava/util/List;")),
            at = @At(value = "INVOKE", target = "Limgui/moulberry90/ImGui;endPopup()V", ordinal = 0),
            require = 0)
    private static void flashbackGltf$onAddElementPopup(float x, float y, int width, int height, CallbackInfo ci) {
        GltfEditorUi.renderAddElementEntry();
    }
}
