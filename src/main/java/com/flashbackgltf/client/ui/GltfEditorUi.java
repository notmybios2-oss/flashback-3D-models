package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.FlashbackGltfClient;
import com.flashbackgltf.client.FlashbackGltfRuntime;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.ui.FlashbackUndoTracker.Side;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.playback.ReplayServer;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiIO;
import imgui.moulberry90.flag.ImGuiKey;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.phys.HitResult;

/**
 * Static entry points called by the UI mixins (always inside Flashback's active ImGui frame).
 * Every entry point is fail-safe: exceptions / linkage errors are caught, logged once, and the editor
 * disables itself for the session instead of breaking Flashback's UI. Everything is hidden (and every
 * input passes through untouched) while {@link LiveEditorContext#editorVisible()} is false.
 */
public final class GltfEditorUi {

    /** Inspector toggle hotkey letter (Ctrl/Cmd + Shift + letter); {@code -Dflashback_gltf.inspectorKey=G}. */
    static final char HOTKEY_LETTER = hotkeyLetter(System.getProperty("flashback_gltf.inspectorKey", "G"));

    private static final EditorUiController CONTROLLER = new EditorUiController(GltfEditorUi::liveController);
    private static final EditorPanels PANELS = new EditorPanels(CONTROLLER);
    private static final GizmoOverlay GIZMO = new GizmoOverlay(CONTROLLER);
    private static final GltfTimelineUi TIMELINE = new GltfTimelineUi(CONTROLLER, PANELS);
    private static final TimelineLayout LAYOUT = new TimelineLayout();

    /** {@code ImGuiPopupFlags_AnyPopupId | ImGuiPopupFlags_AnyPopupLevel} (Flashback's popup gate). */
    static final int ANY_POPUP = 3072;

    private static volatile boolean failed;

    /** ImGui frame in which an undo / redo key press was already handled (never double-fire). */
    private static int lastHandledFrame = -1;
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

    static char hotkeyLetter(String s) {
        char c = s == null || s.isEmpty() ? 'G' : Character.toUpperCase(s.charAt(0));
        return c >= 'A' && c <= 'Z' ? c : 'G';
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
                    ImGui.menuItem("3D Object Properties", "Ctrl+Shift+" + HOTKEY_LETTER, PANELS.inspectorOpen());
                    if (ImGui.menuItem("Reload glTF Models")) {
                        CONTROLLER.reloadModels();
                    }
                    if (CONTROLLER.scene() != null) {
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

    // ------------------------------------------------------------------ ReplayUI hooks

    /** Hook A: right after {@code ImGui.newFrame()}, outside any window. */
    public static void beginGizmoFrame() {
        if (failed) {
            return;
        }
        try {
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
            return;
        }
        try {
            handleHotkeys();
            announceLoadErrors();
            PANELS.render(GIZMO);
            CONTROLLER.endFieldEditIfIdle(ImGui.isAnyItemActive());
        } catch (RuntimeException | LinkageError e) {
            fail("renderOverlay", e);
        }
    }

    private static void handleHotkeys() {
        ImGuiIO io = ImGui.getIO();
        if (io.getWantTextInput()) {
            return;
        }
        boolean shift = ImGui.isKeyDown(ImGuiKey.LeftShift) || ImGui.isKeyDown(ImGuiKey.RightShift);
        boolean ctrl = ReplayUI.isCtrlOrCmdDown();
        if (shift && ctrl && ImGui.isKeyPressed(ImGuiKey.A + (HOTKEY_LETTER - 'A'))) {
            PANELS.inspectorOpen().set(!PANELS.inspectorOpen().get());
        }
        // B2: never treat WASD / T / R / S as editor shortcuts while Flashback flies the camera
        boolean moving = ReplayUI.isMovingCamera();
        if (moving || ImGui.isPopupOpen("", ANY_POPUP)) {
            return;
        }
        if (!shift && !ctrl && GIZMO.viewportHovered() && CONTROLLER.selectedId() != null) {
            if (ImGui.isKeyPressed(ImGuiKey.T)) {
                CONTROLLER.setGizmoOp(EditorUiController.GizmoOp.TRANSLATE);
            } else if (ImGui.isKeyPressed(ImGuiKey.R)) {
                CONTROLLER.setGizmoOp(EditorUiController.GizmoOp.ROTATE);
            } else if (ImGui.isKeyPressed(ImGuiKey.S)) {
                CONTROLLER.setGizmoOp(EditorUiController.GizmoOp.SCALE);
            }
        }
        // Undo / redo fallback when TimelineWindow did not route the key press this frame.
        if (lastHandledFrame == ImGui.getFrameCount() || CONTROLLER.isDragging() || CONTROLLER.isKeyDragging()) {
            return;
        }
        if (FlashbackKeybinds.pressed("UNDO")) {
            lastHandledFrame = ImGui.getFrameCount();
            if (chooseUndo() == Side.GLTF) {
                runUndo();
            }
        } else if (FlashbackKeybinds.pressed("REDO") || altRedoPressed()) {
            lastHandledFrame = ImGui.getFrameCount();
            if (chooseRedo() == Side.GLTF) {
                runRedo();
            }
        }
    }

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
                FlashbackUndoTracker.flashbackRedoStale(CONTROLLER.history()));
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
            lastHandledFrame = ImGui.getFrameCount();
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
            lastHandledFrame = ImGui.getFrameCount();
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
