package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.FlashbackGltfClient;
import com.flashbackgltf.client.FlashbackGltfRuntime;
import com.flashbackgltf.client.config.GltfClientConfig;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.ui.FlashbackUndoTracker.Side;
import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;
import com.flashbackgltf.core.persistence.SceneBucket;
import com.flashbackgltf.core.persistence.TrashedSceneBucket;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.playback.ReplayServer;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiIO;
import imgui.moulberry90.flag.ImGuiKey;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

/**
 * Static entry points called by the UI mixins. Every entry point runs inside Flashback's active ImGui
 * frame EXCEPT the GLFW-time key routing ({@link #shouldInterceptGlfwKey}, {@link #onGlfwKeyPress},
 * {@link #onGlfwInactive}): {@code glfwPollEvents()} calls those while {@code GImGui == NULL}, so they read
 * only the pure-Java {@link FrameInputSnapshot} and must never call {@code ImGui.*} / {@code ImGuizmo.*}
 * (enforced by {@code FlashbackNonInterferenceTest}).
 * Every entry point is fail-safe: exceptions / linkage errors are caught, logged once, and the editor
 * disables itself for the session instead of breaking Flashback's UI. Everything is hidden (and every
 * input passes through untouched) while {@link LiveEditorContext#editorVisible()} is false.
 */
public final class GltfEditorUi {

    private static final EditorUiController CONTROLLER = new EditorUiController(GltfEditorUi::liveController);
    private static final EditorPanels PANELS = new EditorPanels(CONTROLLER);
    private static final GizmoOverlay GIZMO = new GizmoOverlay(CONTROLLER);
    private static final GltfTimelineUi TIMELINE = new GltfTimelineUi(CONTROLLER, PANELS);
    private static final TimelineLayout LAYOUT = new TimelineLayout();
    /** "glTF Settings" window (M10). */
    private static final GltfSettingsPanel SETTINGS = new GltfSettingsPanel(CONTROLLER);

    /** {@code ImGuiPopupFlags_AnyPopupId | ImGuiPopupFlags_AnyPopupLevel} (Flashback's popup gate). */
    static final int ANY_POPUP = 3072;

    private static volatile boolean failed;

    /** Layout-aware GLFW shortcut queue + per-frame undo / redo dedup (M7). */
    private static final EditorKeyRouter KEYS = new EditorKeyRouter();
    /** Flashback's native timeline undo / redo, registered by {@code MixinTimelineWindow}. */
    private static volatile NativeHistory nativeHistory;
    /**
     * Editor input state for the GLFW callback, written only inside {@code drawOverlayInternal()} (hooks A
     * and D) and reset to {@link FrameInputSnapshot#INACTIVE} whenever the editor is not active.
     */
    private static volatile FrameInputSnapshot frameSnapshot = FrameInputSnapshot.INACTIVE;
    /** Flashback undo cursor as seen by {@code MixinTimelineWindow} this frame. */
    private static int probeFrame = -1;
    private static boolean fbCanUndo;
    private static long fbUndoSeq = EditHistory.NONE;
    private static boolean fbCanRedo;
    private static long fbRedoSeq = EditHistory.NONE;
    /** Load failures already announced with a toast ("model\nerror"). */
    private static final Set<String> announcedErrors = new HashSet<>();

    private GltfEditorUi() {
    }

    /** Flashback's {@code EditorScene} undo / redo with its own overlay + dirty marking. */
    private record NativeHistory(Runnable undo, Runnable redo) {
    }

    private static ClientSceneController liveController() {
        FlashbackGltfRuntime rt = FlashbackGltfRuntime.get();
        return rt == null ? null : rt.controller();
    }

    public static EditorUiController controller() {
        return CONTROLLER;
    }

    /** Mutable layout snapshot the timeline mixin fills from its {@code @Shadow} fields. */
    public static TimelineLayout timelineLayout() {
        return LAYOUT;
    }

    private static void fail(String where, Throwable t) {
        if (!failed) {
            failed = true;
            FlashbackGltfClient.LOGGER.error("glTF editor UI failed in {}; editor disabled for this session", where, t);
        }
    }

    private static boolean usable() {
        try {
            return !failed && FlashbackGltfRuntime.get() != null && LiveEditorContext.editorVisible();
        } catch (RuntimeException | LinkageError e) {
            fail("usable", e);
            return false;
        }
    }

    /** Usable and a replay scene is open. */
    private static boolean active() {
        return usable() && CONTROLLER.scene() != null;
    }

    /** Opens the "Add 3D Object" modal (from "Add Element", the glTF menu or the properties window). */
    public static void openAddObjectDialog() {
        try {
            PANELS.openAddDialog();
        } catch (RuntimeException | LinkageError e) {
            fail("openAddObjectDialog", e);
        }
    }

    // ------------------------------------------------------------------ menus

    /** {@code MixinTimelineWindow}: extra entry at the end of the "Add Element" popup. */
    public static void renderAddElementEntry() {
        if (!usable()) {
            return;
        }
        try {
            ImGui.separator();
            if (ImGui.selectable("3D Object")) {
                PANELS.openAddDialog();
                ImGui.closeCurrentPopup();
            }
        } catch (RuntimeException | LinkageError e) {
            fail("renderAddElementEntry", e);
        }
    }

    /** {@code MixinMainMenuBar}: top-level "glTF" menu. */
    public static void renderMainMenu() {
        if (!usable()) {
            return;
        }
        try {
            if (ImGui.beginMenu("glTF")) {
                try {
                    if (ImGui.menuItem("Add 3D Object...")) {
                        PANELS.openAddDialog();
                    }
                    // The ImBoolean overload toggles the window flag itself.
                    ImGui.menuItem("3D Object Properties", GltfClientConfig.get().chord(ActionSlot.TOGGLE_INSPECTOR),
                            PANELS.inspectorOpen());
                    ImGui.menuItem("Settings...", "", SETTINGS.open());
                    if (ImGui.menuItem("Reload glTF Models")) {
                        CONTROLLER.reloadModels();
                    }
                    if (ImGui.menuItem("Run Automated Self-Test")) {
                        ClientSelfTestRunner.runFromMenu(CONTROLLER);
                    }
                    if (CONTROLLER.scene() != null) {
                        ImGui.separator();
                        renderSceneMenuItems();
                        ImGui.separator();
                        String u = CONTROLLER.undoLabel();
                        if (ImGui.menuItem(u == null ? "Undo" : "Undo: " + u, "Ctrl+Z", false, u != null)) {
                            runUndo();
                        }
                        String r = CONTROLLER.redoLabel();
                        if (ImGui.menuItem(r == null ? "Redo" : "Redo: " + r, "Ctrl+Y", false, r != null)) {
                            runRedo();
                        }
                        Map<String, String> errors = CONTROLLER.loadErrors();
                        if (!errors.isEmpty() && ImGui.beginMenu("Errors (" + errors.size() + ")")) {
                            try {
                                for (Map.Entry<String, String> e : errors.entrySet()) {
                                    ImGui.textColored(1f, 0.45f, 0.45f, 1f, e.getKey());
                                    ImGui.textWrapped(e.getValue());
                                    ImGui.separator();
                                }
                            } finally {
                                ImGui.endMenu();
                            }
                        }
                    }
                    ImGui.textDisabled(CONTROLLER.lastSaveError() != null ? "Save failed: " + CONTROLLER.lastSaveError()
                            : CONTROLLER.isDirty() ? "Unsaved changes pending" : "Auto-save: all changes saved");
                } finally {
                    ImGui.endMenu();
                }
            }
        } catch (RuntimeException | LinkageError e) {
            fail("renderMainMenu", e);
        }
    }

    /** Active Flashback scene, "Copy 3D Objects from Scene" and "Restore Deleted Scene Props" (M9). */
    private static void renderSceneMenuItems() {
        ImGui.textDisabled("Target: This Scene (" + CONTROLLER.activeSceneName() + ")");
        List<SceneBucket> sources = CONTROLLER.copySources();
        if (ImGui.beginMenu("Copy 3D Objects from Scene", !sources.isEmpty())) {
            try {
                for (SceneBucket b : sources) {
                    if (ImGui.menuItem(b.nameHint + " (" + b.props.size() + ")##copy" + b.index)) {
                        List<String> ids = CONTROLLER.copyPropsFromScene(b.index);
                        ReplayUI.setInfoOverlayShort("Copied " + ids.size() + " 3D object(s) from " + b.nameHint);
                    }
                }
            } finally {
                ImGui.endMenu();
            }
        }
        List<TrashedSceneBucket> trash = CONTROLLER.trashedScenes();
        if (!trash.isEmpty() && ImGui.beginMenu("Restore Deleted Scene Props")) {
            try {
                for (int i = trash.size() - 1; i >= 0; i--) { // newest first
                    TrashedSceneBucket t = trash.get(i);
                    if (ImGui.menuItem(t.nameHint + " (" + t.props.size() + " objects)##trash" + i)) {
                        List<String> ids = CONTROLLER.restoreDeletedScene(t);
                        ReplayUI.setInfoOverlayShort("Restored " + ids.size() + " 3D object(s) into "
                                + CONTROLLER.activeSceneName());
                    }
                }
            } finally {
                ImGui.endMenu();
            }
        }
    }

    // ------------------------------------------------------------------ ReplayUI hooks

    /** Hook A: right after {@code ImGui.newFrame()}, outside any window. */
    public static void beginGizmoFrame() {
        if (failed) {
            resetInput();
            return;
        }
        try {
            if (!active()) {
                resetInput();
            } else {
                reconcileHeldKeys();
            }
            PANELS.resetFrameCapture();
            TIMELINE.resetFrameCapture();
            GIZMO.beginFrame();
        } catch (RuntimeException | LinkageError e) {
            fail("beginGizmoFrame", e);
        }
    }

    /** Hook B: inside "Main" before {@code ImGui.isWindowHovered()} / {@code handleBasicInputs()}. */
    public static void renderViewport(boolean popupOpenLastFrame) {
        if (!active()) {
            return;
        }
        try {
            GIZMO.renderInMain(popupOpenLastFrame);
        } catch (RuntimeException | LinkageError e) {
            fail("renderViewport", e);
        }
    }

    /**
     * Hook C: head of {@code handleBasicInputs()}. Returns true when the click was consumed (gizmo,
     * placement, prop pick) and Flashback must not grab the camera / open its entity popup.
     */
    public static boolean handleViewportInput(HitResult lookTarget) {
        if (!active()) {
            return false;
        }
        try {
            return GIZMO.handleViewportInput(PANELS, lookTarget);
        } catch (RuntimeException | LinkageError e) {
            fail("handleViewportInput", e);
            return false;
        }
    }

    /** Hook D: after {@code TimelineWindow.render()}: floating windows, popups and hotkeys. */
    public static void renderOverlay() {
        if (!active()) {
            resetInput();
            return;
        }
        try {
            handleHotkeys();
            announceLoadErrors();
            announceSceneNotices();
            PANELS.render(GIZMO);
            SETTINGS.render(KEYS);
            CONTROLLER.endFieldEditIfIdle(ImGui.isAnyItemActive());
            captureFrameSnapshot();
        } catch (RuntimeException | LinkageError e) {
            resetInput();
            fail("renderOverlay", e);
        }
    }

    /** End of hook D (ImGui context current): publishes this frame's {@link FrameInputSnapshot}. */
    private static void captureFrameSnapshot() {
        Minecraft mc = Minecraft.getInstance();
        boolean popup = ReplayUI.hasAnyPopupOpen || ImGui.isPopupOpen("", ANY_POPUP);
        boolean capture = GIZMO.mouseCaptured() || PANELS.propertiesFocusedOrHovered() || TIMELINE.rowsHovered();
        frameSnapshot = new FrameInputSnapshot(mc != null && mc.screen == null, ImGui.getIO().getWantTextInput(), popup,
                CONTROLLER.selectedId() != null, capture, CONTROLLER.hasSelectedKeys(), CONTROLLER.isKeyClipboardActive(),
                SETTINGS.isCapturingKey());
    }

    /** Editor inactive: every GLFW key passes through, queued / held keys are forgotten. */
    private static void resetInput() {
        frameSnapshot = FrameInputSnapshot.INACTIVE;
        KEYS.clear();
        KEYS.clearHeld();
    }

    /** Hook A: drops held movement keys whose RELEASE was lost (focus loss, camera grab change). */
    private static void reconcileHeldKeys() {
        try {
            long window = Minecraft.getInstance().getWindow().handle();
            if (window != 0L) {
                KEYS.retainHeld(k -> GLFW.glfwGetKey(window, k) == GLFW.GLFW_PRESS);
            }
        } catch (RuntimeException | LinkageError e) {
            KEYS.clearHeld();
        }
    }

    /** The snapshot the GLFW callback reads (tests / diagnostics). */
    public static FrameInputSnapshot frameSnapshot() {
        return frameSnapshot;
    }

    private static void handleHotkeys() {
        // GLFW-level shortcuts (Alt + key tools, AZERTY Ctrl+Z, ...) that no timeline hook drained this frame
        drainKeyQueue();
        ImGuiIO io = ImGui.getIO();
        if (io.getWantTextInput() || SETTINGS.isCapturingKey()) {
            return;
        }
        // B2: never treat WASD as editor shortcuts while Flashback flies the camera
        boolean moving = ReplayUI.isMovingCamera();
        if (moving || ImGui.isPopupOpen("", ANY_POPUP)) {
            return;
        }
        // Alt + key tools arrive through MixinCustomImGuiImplGlfw + EditorKeyRouter (any window, any layout).
        // Undo / redo fallback when TimelineWindow did not route the key press this frame.
        int frame = ImGui.getFrameCount();
        if (KEYS.historyHandled(frame) || CONTROLLER.isDragging() || CONTROLLER.isKeyDragging()) {
            return;
        }
        if (FlashbackKeybinds.pressed("UNDO")) {
            KEYS.markHistoryHandled(frame);
            if (chooseUndo() == Side.GLTF) {
                runUndo();
            }
        } else if (FlashbackKeybinds.pressed("REDO") || altRedoPressed()) {
            KEYS.markHistoryHandled(frame);
            if (chooseRedo() == Side.GLTF) {
                runRedo();
            }
        }
    }

    // ------------------------------------------------------------------ GLFW key routing (M7 / M8)
    // Runs inside glfwPollEvents() with GImGui == NULL: pure Java only, never ImGui / ImGuizmo.

    /** {@code ReplayUI.isMovingCamera()}: {@code isGrabbed()} + {@code getMouseHandledBy()} field reads. */
    private static boolean movingCamera() {
        try {
            return ReplayUI.isMovingCamera();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private static boolean livePopupOpen() {
        try {
            return ReplayUI.hasAnyPopupOpen;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private static EditorKeyRouter.KeyContext keyContext() {
        return new EditorKeyRouter.KeyContext(frameSnapshot, movingCamera(), livePopupOpen(), GltfClientConfig.get());
    }

    /**
     * {@code MixinCustomImGuiImplGlfw} ({@code shouldPassToMinecraft} head, GLFW time): true when the key
     * is an editor shortcut, so Flashback hands it to ImGui instead of Minecraft / Iris (chat, reload).
     * Movement keys in the open viewport always return false.
     */
    public static boolean shouldInterceptGlfwKey(int key, String keyName, boolean isMovementKey, boolean shift,
            boolean ctrl, boolean alt) {
        if (failed) {
            return false;
        }
        try {
            FrameInputSnapshot snap = frameSnapshot;
            if (snap.editorActive() && snap.keyCapture()) {
                // the settings window waits for a key: it goes to ImGui, never to Minecraft (chat, Iris reload)
                return !EditorKeyRouter.isModifierKey(key);
            }
            return KEYS.interceptDecision(keyContext(), key, keyName, isMovementKey, shift, ctrl, alt) != null;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * {@code MixinCustomImGuiImplGlfw} ({@code keyCallback} head, GLFW time, any action): tracks held
     * movement keys and queues editor shortcut presses.
     */
    public static void onGlfwKeyPress(int key, int action, String keyName, boolean isMovementKey, boolean shift,
            boolean ctrl, boolean alt) {
        if (failed) {
            return;
        }
        try {
            FrameInputSnapshot snap = frameSnapshot;
            if (snap.editorActive() && snap.keyCapture() && action == EditorKeyRouter.PRESS) {
                KEYS.recordCapture(key, keyName);
            }
            KEYS.onKeyEvent(keyContext(), key, keyName, action, isMovementKey, shift, ctrl, alt);
        } catch (RuntimeException | LinkageError e) {
            // never break Flashback's key callback; the key passes through
        }
    }

    /** {@code MixinCustomImGuiImplGlfw}: replay UI inactive / Minecraft screen open: forget editor input. */
    public static void onGlfwInactive() {
        resetInput();
    }

    // test hooks (package-private, used through UiHeadlessAccess)

    static void setFrameSnapshotForTest(FrameInputSnapshot snap) {
        frameSnapshot = snap == null ? FrameInputSnapshot.INACTIVE : snap;
    }

    static EditorKeyRouter keyRouter() {
        return KEYS;
    }

    static boolean isFailed() {
        return failed;
    }

    /** {@code MixinTimelineWindow}: Flashback's native undo / redo for layout-remapped Ctrl+Z / Ctrl+Y. */
    public static void setNativeHistory(Runnable undo, Runnable redo) {
        NativeHistory n = nativeHistory;
        if (n == null || n.undo() != undo || n.redo() != redo) {
            nativeHistory = undo == null || redo == null ? null : new NativeHistory(undo, redo);
        }
    }

    /** Drains queued GLFW shortcuts (timeline {@code handleKeyPresses} head, else {@link #renderOverlay()}). */
    public static void drainKeyQueue() {
        if (!active()) {
            KEYS.clear();
            return;
        }
        try {
            KEYS.drain(ImGui.getFrameCount(), KEY_HANDLER);
        } catch (RuntimeException | LinkageError e) {
            fail("drainKeyQueue", e);
        }
    }

    private static final EditorKeyRouter.Handler KEY_HANDLER = new EditorKeyRouter.Handler() {
        @Override
        public void undo() {
            if (CONTROLLER.isDragging() || CONTROLLER.isKeyDragging()) {
                return;
            }
            Side side = chooseUndo();
            NativeHistory n = nativeHistory;
            if (side == Side.GLTF) {
                runUndo();
            } else if (side == Side.FLASHBACK && n != null) {
                n.undo().run();
            }
        }

        @Override
        public void redo() {
            if (CONTROLLER.isDragging() || CONTROLLER.isKeyDragging()) {
                return;
            }
            Side side = chooseRedo();
            NativeHistory n = nativeHistory;
            if (side == Side.GLTF) {
                runRedo();
            } else if (side == Side.FLASHBACK && n != null) {
                n.redo().run();
            }
        }

        @Override
        public void copy() {
            int n = CONTROLLER.copySelectedKeys();
            if (n > 0) {
                ReplayUI.setInfoOverlayShort("Copied " + n + " glTF keyframe(s)");
            }
        }

        @Override
        public void paste() {
            int tick = Math.max(0, LiveEditorContext.cursorTick());
            int n = CONTROLLER.pasteKeys(tick, Math.max(tick, LAYOUT.totalTicks), null);
            if (n > 0) {
                ReplayUI.setInfoOverlayShort("Pasted " + n + " glTF keyframe(s) at tick " + tick);
            }
        }

        @Override
        public void gizmo(EditorUiController.GizmoOp op) {
            if (CONTROLLER.selectedId() == null) {
                return;
            }
            CONTROLLER.setGizmoOp(op);
            ReplayUI.setInfoOverlayShort(EditorKeyRouter.gizmoOverlay(op, GltfClientConfig.get()));
        }

        @Override
        public void toggleInspector() {
            PANELS.inspectorOpen().set(!PANELS.inspectorOpen().get());
        }

        @Override
        public void toggleSpace() {
            if (CONTROLLER.selectedId() == null) {
                return;
            }
            CONTROLLER.setWorldMode(!CONTROLLER.worldMode());
            ReplayUI.setInfoOverlayShort("Gizmo Space: " + (CONTROLLER.worldMode() ? "World" : "Local") + " ("
                    + GltfClientConfig.get().chord(ActionSlot.TOGGLE_SPACE) + ")");
        }

        @Override
        public void togglePivot() {
            if (CONTROLLER.selectedId() == null) {
                return;
            }
            CONTROLLER.setPivotMode(CONTROLLER.pivotMode() == EditorUiController.PivotMode.BOUNDS_CENTER
                    ? EditorUiController.PivotMode.MODEL_ORIGIN : EditorUiController.PivotMode.BOUNDS_CENTER);
            ReplayUI.setInfoOverlayShort("Pivot: " + CONTROLLER.pivotMode().label + " ("
                    + GltfClientConfig.get().chord(ActionSlot.TOGGLE_PIVOT) + ")");
        }
    };

    /**
     * {@code handleKeyPresses} head: Ctrl+Shift+Z (exact modifiers, not also Flashback's REDO keybind).
     * Returns true when the caller must run Flashback's native redo (Flashback's step is the one to redo).
     */
    public static boolean timelineAltRedoNeedsNative() {
        if (!altRedoPressed() || FlashbackKeybinds.pressed("REDO")) {
            return false;
        }
        return !timelineRedo() && active();
    }

    /** Ctrl+Shift+Z (exact modifiers): an extra Redo shortcut that never matches Flashback's UNDO keybind. */
    public static boolean altRedoPressed() {
        try {
            ImGuiIO io = ImGui.getIO();
            return io.getKeyCtrl() && io.getKeyShift() && !io.getKeyAlt() && ImGui.isKeyPressed(ImGuiKey.Z, false);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private static boolean probeFresh() {
        return probeFrame == ImGui.getFrameCount();
    }

    private static Side chooseUndo() {
        CONTROLLER.settleHistory();
        boolean fresh = probeFresh();
        return FlashbackUndoTracker.chooseUndo(CONTROLLER.canUndo(), CONTROLLER.peekUndoSeq(),
                fresh && fbCanUndo, fresh ? fbUndoSeq : EditHistory.NONE);
    }

    private static Side chooseRedo() {
        CONTROLLER.settleHistory();
        boolean fresh = probeFresh();
        return FlashbackUndoTracker.chooseRedo(CONTROLLER.canRedo(), CONTROLLER.peekRedoSeq(), false,
                fresh && fbCanRedo, fresh ? fbRedoSeq : EditHistory.NONE,
                FlashbackUndoTracker.flashbackRedoStale(CONTROLLER.history(), CONTROLLER.historySceneKey()));
    }

    static void runUndo() {
        if (CONTROLLER.undo()) {
            ReplayUI.setInfoOverlayShort("Undo: " + CONTROLLER.lastHistoryLabel());
        }
    }

    static void runRedo() {
        if (CONTROLLER.redo()) {
            ReplayUI.setInfoOverlayShort("Redo: " + CONTROLLER.lastHistoryLabel());
        }
    }

    /** Deleted-scene notices of the scene reconciler ("Scene 'X' deleted - N 3D object(s) saved ..."). */
    private static void announceSceneNotices() {
        ClientSceneController c = CONTROLLER.scene();
        if (c == null) {
            return;
        }
        for (String n : c.pollSceneNotices()) {
            ReplayUI.setInfoOverlay(n);
        }
    }

    /** One {@code setInfoOverlay} per distinct model load failure (no per-frame spam). */
    private static void announceLoadErrors() {
        for (Map.Entry<String, String> e : CONTROLLER.loadErrors().entrySet()) {
            if (announcedErrors.add(e.getKey() + "\n" + e.getValue())) {
                ReplayUI.setInfoOverlay("glTF load failed (" + e.getKey() + "): " + e.getValue());
            }
        }
    }

    /** Live camera pose for the camera tools (null when unavailable). */
    static CameraPose cameraPose() {
        return LiveEditorContext.cameraPose();
    }

    // ------------------------------------------------------------------ undo / redo arbitration

    /** {@code MixinTimelineWindow}: Flashback's undo cursor for this frame. */
    public static void setFlashbackProbe(boolean canUndo, long undoSeq, boolean canRedo, long redoSeq) {
        try {
            probeFrame = ImGui.getFrameCount();
        } catch (RuntimeException | LinkageError e) {
            probeFrame = -1;
        }
        fbCanUndo = canUndo;
        fbUndoSeq = undoSeq;
        fbCanRedo = canRedo;
        fbRedoSeq = redoSeq;
    }

    /**
     * {@code EditorScene.undo} redirect: true when the glTF history handled (or deliberately swallowed)
     * this Ctrl+Z, false to run Flashback's native undo.
     */
    public static boolean timelineUndo() {
        if (!active()) {
            return false;
        }
        try {
            KEYS.markHistoryHandled(ImGui.getFrameCount());
            if (CONTROLLER.isDragging() || CONTROLLER.isKeyDragging()) {
                return true; // finish the drag first; never undo under the mouse
            }
            if (chooseUndo() == Side.GLTF) {
                runUndo();
                return true;
            }
            return false;
        } catch (RuntimeException | LinkageError e) {
            fail("timelineUndo", e);
            return false;
        }
    }

    /** {@code EditorScene.redo} redirect: true when the glTF history handled this Ctrl+Y. */
    public static boolean timelineRedo() {
        if (!active()) {
            return false;
        }
        try {
            KEYS.markHistoryHandled(ImGui.getFrameCount());
            if (CONTROLLER.isDragging() || CONTROLLER.isKeyDragging()) {
                return true;
            }
            Side side = chooseRedo();
            if (side == Side.GLTF) {
                runRedo();
                return true;
            }
            // NONE with a Flashback redo available = stale native redo after a newer glTF edit: swallow
            return side == Side.NONE && fbCanRedo;
        } catch (RuntimeException | LinkageError e) {
            fail("timelineRedo", e);
            return false;
        }
    }

    /** Up / Down keyframe jump: the nearest of Flashback's target and the next / previous glTF key. */
    public static int adjustKeyJump(int cursor, int target, boolean next) {
        if (!active()) {
            return target;
        }
        try {
            if (next) {
                int t = CONTROLLER.nextKeyframeTick(cursor);
                return t > cursor && t < target ? t : target;
            }
            int t = CONTROLLER.prevKeyframeTick(cursor);
            return t >= 0 && t < cursor && t > target ? t : target;
        } catch (RuntimeException | LinkageError e) {
            fail("adjustKeyJump", e);
            return target;
        }
    }

    // ------------------------------------------------------------------ TimelineWindow hooks

    /** {@code renderInner} {@code @ModifyVariable}: added to {@code totalTrackHeight}. */
    public static float extraTrackHeight() {
        if (!active()) {
            return 0f;
        }
        try {
            return TIMELINE.extraTrackHeight();
        } catch (RuntimeException | LinkageError e) {
            fail("extraTrackHeight", e);
            return 0f;
        }
    }

    /** {@code renderKeyframeElements}: glTF row headers right above "Add Element". */
    public static void renderTimelineRows(float x, float contentY, int cursorTicks, int middleX) {
        if (!active()) {
            return;
        }
        try {
            TIMELINE.renderRows(LAYOUT, x, contentY, cursorTicks, middleX);
        } catch (RuntimeException | LinkageError e) {
            fail("renderTimelineRows", e);
        }
    }

    /** Shift-drag snap candidate for {@code findClosestKeyframeForSnap}, or -1. */
    public static int timelineSnapCandidate() {
        if (!active()) {
            return -1;
        }
        try {
            return TIMELINE.snapCandidate(LAYOUT);
        } catch (RuntimeException | LinkageError e) {
            fail("timelineSnapCandidate", e);
            return -1;
        }
    }

    /** {@code renderKeyframes} tail: glTF keyframe shapes + live tick-drag. */
    public static void renderTimelineKeys(float x, float contentY, int totalTicks, int vanillaSnap) {
        if (!active()) {
            return;
        }
        try {
            TIMELINE.renderKeys(LAYOUT, x, contentY, totalTicks, vanillaSnap);
        } catch (RuntimeException | LinkageError e) {
            fail("renderTimelineKeys", e);
        }
    }

    /** {@code handleClick} head: true cancels Flashback's click handling. */
    public static boolean timelineClick(ReplayServer server, int totalTicks, float contentY) {
        if (!active()) {
            return false;
        }
        try {
            return TIMELINE.click(LAYOUT, server, totalTicks, contentY);
        } catch (RuntimeException | LinkageError e) {
            fail("timelineClick", e);
            return false;
        }
    }

    /** {@code releaseGrabbed} head: box selection + drag release. */
    public static void timelineRelease(int totalTicks, float contentY) {
        if (!active()) {
            return;
        }
        try {
            TIMELINE.release(LAYOUT, totalTicks, contentY);
        } catch (RuntimeException | LinkageError e) {
            fail("timelineRelease", e);
        }
    }

    /** {@code handleKeyPresses} head: true cancels Flashback's key handling for this frame. */
    public static boolean timelineKeyPresses(boolean vanillaSelectionEmpty, int cursorTick, int totalTicks) {
        if (!active()) {
            return false;
        }
        try {
            return TIMELINE.keyPresses(vanillaSelectionEmpty, cursorTick, totalTicks);
        } catch (RuntimeException | LinkageError e) {
            fail("timelineKeyPresses", e);
            return false;
        }
    }

    /** {@code renderInner} before its popup gate: {@code ##GltfKeyframePopup}. */
    public static void renderTimelinePopups(ReplayServer server) {
        if (!active()) {
            return;
        }
        try {
            TIMELINE.renderPopups(LAYOUT, server);
        } catch (RuntimeException | LinkageError e) {
            fail("renderTimelinePopups", e);
        }
    }
}
