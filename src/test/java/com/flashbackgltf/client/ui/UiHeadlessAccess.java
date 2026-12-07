package com.flashbackgltf.client.ui;

import com.flashbackgltf.core.timeline.InterpolationMode;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;

/**
 * Test-only bridge (same package) that lets the headless E2E suite drive the real package-private
 * editor UI: {@link EditorPanels} (Add dialog, properties window), {@link PropMenus} gizmo / pivot items
 * and {@link GltfTimelineUi#drawKey} keyframe shapes. Call only inside a headless ImGui frame.
 */
public final class UiHeadlessAccess {

    private final EditorUiController ctl;
    private final EditorPanels panels;
    private final GizmoOverlay gizmo;

    /** Publishes a frame snapshot as if hook D had captured it (GLFW routing tests). */
    public static void setFrameSnapshot(FrameInputSnapshot snap) {
        GltfEditorUi.setFrameSnapshotForTest(snap);
    }

    /** The live editor's GLFW key router (held movement keys + shortcut queue). */
    public static EditorKeyRouter editorKeyRouter() {
        return GltfEditorUi.keyRouter();
    }

    /** True when the live editor disabled itself after an exception. */
    public static boolean editorFailed() {
        return GltfEditorUi.isFailed();
    }

    public UiHeadlessAccess(EditorUiController ctl) {
        this.ctl = ctl;
        this.panels = new EditorPanels(ctl);
        this.gizmo = new GizmoOverlay(ctl);
    }

    /** Real "3D Object Properties" window (+ Add modal / viewport popup plumbing). */
    public void renderPanels(boolean inspectorOpen) {
        panels.inspectorOpen().set(inspectorOpen);
        panels.render(gizmo);
    }

    /** Opens the real "Add 3D Object" modal (rendered on the next {@link #renderPanels} call). */
    public void openAddDialog() {
        panels.openAddDialog();
    }

    /** Real {@link PropMenus} gizmo + pivot items inside a plain window. */
    public void renderPropMenuItems() {
        ImGui.setNextWindowPos(20, 160);
        ImGui.setNextWindowSize(320, 260);
        if (ImGui.begin("PropMenus##headless")) {
            panels.menus().renderGizmoItems();
            ImGui.separator();
            panels.menus().renderPivotItems();
        }
        ImGui.end();
    }

    // ------------------------------------------------------------------ glTF Settings window (M10)

    private GltfSettingsPanel settings;

    private GltfSettingsPanel settings() {
        if (settings == null) {
            settings = new GltfSettingsPanel(ctl);
        }
        return settings;
    }

    /** Real "glTF Settings" window (opened), consuming capture presses from {@code keys}. */
    public void renderSettingsPanel(EditorKeyRouter keys) {
        settings().open().set(true);
        settings().render(keys);
    }

    /** Clicks a keybind button (starts waiting for a key). */
    public void beginKeyCapture(com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot slot) {
        settings().capture().begin(slot);
    }

    public boolean settingsCapturing() {
        return settings().isCapturingKey();
    }

    public String settingsStatus() {
        return settings().capture().status();
    }

    /** Scope the "Add 3D Object" dialog starts with after {@link #openAddDialog()}. */
    public com.flashbackgltf.core.persistence.PropScope addDialogScope() {
        return panels.addScope();
    }

    /** Every interpolation shape of the glTF timeline in one window; returns the shapes drawn. */
    public int drawAllKeyShapes() {
        int n = 0;
        ImGui.setNextWindowPos(20, 20);
        ImGui.setNextWindowSize(320, 120);
        if (ImGui.begin("Keys##headless")) {
            ImDrawList dl = ImGui.getWindowDrawList();
            float x = ImGui.getCursorScreenPosX() + 20;
            float y = ImGui.getCursorScreenPosY() + 20;
            for (InterpolationMode m : InterpolationMode.values()) {
                GltfTimelineUi.drawKey(dl, x + 30 * n, y, 8f, m, 0xFF40C0FF);
                n++;
            }
            GltfTimelineUi.drawChevron(dl, x, y + 40, 6f, true, 0xFFFFFFFF);
            ImGui.dummy(280, 80);
        }
        ImGui.end();
        return n;
    }

    public EditorUiController controller() {
        return ctl;
    }
}
