package com.flashbackgltf.client.ui;

/**
 * Immutable, pure-Java copy of the editor input state, captured once per frame inside Flashback's
 * {@code ReplayUI.drawOverlayInternal()} (where a Dear ImGui context is guaranteed to be current).
 *
 * <p><b>Why.</b> {@code GLFW.glfwPollEvents()} runs Flashback's {@code CustomImGuiImplGlfw.keyCallback}
 * and {@code shouldPassToMinecraft} <i>outside</i> the ImGui frame, while {@code GImGui == NULL}. Any
 * {@code ImGui.*} / {@code ImGuizmo.*} call there trips a native {@code IM_ASSERT} that Java cannot catch
 * (the binding calls {@code System.exit}). The GLFW-time key routing therefore reads only this snapshot.
 *
 * @param editorActive        replay open, editor visible, no Minecraft screen (frame-time {@code active()})
 * @param wantTextInput       an ImGui text field had keyboard focus ({@code io.getWantTextInput()})
 * @param anyPopupOpen        any ImGui popup / modal was open ({@code ReplayUI.hasAnyPopupOpen || isPopupOpen})
 * @param propSelected        a glTF prop is selected
 * @param gizmoOrPanelCapture the mouse is over / dragging the gizmo, or the "3D Object Properties" window is
 *                            focused / hovered, or the glTF timeline rows are hovered (diagnostics; since
 *                            M10 every tool shortcut needs Alt, so bare keys are never editor keys)
 * @param hasSelectedKeys     glTF timeline keyframes are selected (Ctrl+C)
 * @param hasClipboardKeys    the glTF keyframe clipboard is the active one (Ctrl+V)
 * @param keyCapture          the "glTF Settings" window waits for a new {@code Alt + key} binding (M10): no
 *                            shortcut fires, and non-modifier keys go to ImGui (never Minecraft chat / Iris)
 */
public record FrameInputSnapshot(boolean editorActive, boolean wantTextInput, boolean anyPopupOpen,
        boolean propSelected, boolean gizmoOrPanelCapture, boolean hasSelectedKeys, boolean hasClipboardKeys,
        boolean keyCapture) {

    /** No replay / editor hidden / exporting / failed: every key passes through untouched. */
    public static final FrameInputSnapshot INACTIVE =
            new FrameInputSnapshot(false, false, false, false, false, false, false, false);

    /** Snapshot without an active keybind capture. */
    public FrameInputSnapshot(boolean editorActive, boolean wantTextInput, boolean anyPopupOpen, boolean propSelected,
            boolean gizmoOrPanelCapture, boolean hasSelectedKeys, boolean hasClipboardKeys) {
        this(editorActive, wantTextInput, anyPopupOpen, propSelected, gizmoOrPanelCapture, hasSelectedKeys,
                hasClipboardKeys, false);
    }
}
