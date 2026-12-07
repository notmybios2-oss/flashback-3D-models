package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.ClientSceneController.PropLocation;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.math.Bounds3d;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.GltfUserConfig;
import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;
import com.flashbackgltf.core.persistence.PropScope;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.PlayMode;
import com.moulberry.flashback.editor.ui.ReplayUI;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiInputTextFlags;
import imgui.moulberry90.type.ImString;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Categorised prop context menu shared by the viewport right-click popup ({@code ###GltfPropViewportPopup}),
 * the timeline track-header popup and the Properties "Align / Camera" row: Undo / Redo, gizmo + Auto-Key,
 * Camera, Transform, Keyframes, Embedded Animation, Scope &amp; Visibility and bottom actions. Must be
 * called inside an open popup / menu.
 */
final class PropMenus {

    static final InterpolationMode[] MENU_MODES = {InterpolationMode.STEP, InterpolationMode.LINEAR,
            InterpolationMode.SMOOTH, InterpolationMode.EASE_IN, InterpolationMode.EASE_OUT, InterpolationMode.EASE_IN_OUT};
    private static final String[] PLAY_MODE_LABELS = {"Loop", "Once", "Hold"};
    private static final PlayMode[] PLAY_MODES = {PlayMode.LOOP, PlayMode.ONCE, PlayMode.HOLD_LAST};

    private final EditorUiController ctl;
    private final EditorPanels panels;
    private final ImString moveScene = new ImString("world", 64);
    private final ImString renameBuf = new ImString(128);
    private String renameFor;

    PropMenus(EditorUiController ctl, EditorPanels panels) {
        this.ctl = ctl;
        this.panels = panels;
    }

    /** Every category (viewport popup). */
    void renderFull(PropLocation loc) {
        String id = loc.prop().id;
        renderHeader(loc);
        renderUndoRedo();
        ImGui.separator();
        renderGizmoItems();
        ImGui.separator();
        renderCameraMenu(id);
        renderTransformMenu(id);
        renderKeyframesMenu(id);
        renderAnimationMenu(id);
        renderScopeMenu(loc);
        ImGui.separator();
        renderBottom(loc);
    }

    void renderHeader(PropLocation loc) {
        ImGui.text(EditorUiController.displayName(loc.prop()));
        ImGui.sameLine();
        ImGui.textDisabled(ctl.badgeOf(loc));
        ImGui.separator();
    }

    void renderUndoRedo() {
        String u = ctl.undoLabel();
        if (ImGui.menuItem(u == null ? "Undo" : "Undo: " + u, "Ctrl+Z", false, u != null)) {
            GltfEditorUi.runUndo();
        }
        String r = ctl.redoLabel();
        if (ImGui.menuItem(r == null ? "Redo" : "Redo: " + r, "Ctrl+Y", false, r != null)) {
            GltfEditorUi.runRedo();
        }
    }

    void renderGizmoItems() {
        GltfUserConfig cfg = ctl.config();
        gizmoItem("Translate", cfg.chord(ActionSlot.TRANSLATE), EditorUiController.GizmoOp.TRANSLATE);
        gizmoItem("Rotate", cfg.chord(ActionSlot.ROTATE), EditorUiController.GizmoOp.ROTATE);
        gizmoItem("Scale", cfg.chord(ActionSlot.SCALE), EditorUiController.GizmoOp.SCALE);
        tooltip("glTF tool shortcuts always use Alt (rebind them in glTF > Settings...): plain keys such as"
                + " Z/Q/S/D, W/A/S/D, Space, Shift or Ctrl always stay Flashback's / Minecraft's.");
        if (ImGui.menuItem(ctl.worldMode() ? "Space: World" : "Space: Local", cfg.chord(ActionSlot.TOGGLE_SPACE), false,
                true)) {
            ctl.setWorldMode(!ctl.worldMode());
        }
        if (ImGui.menuItem("Pivot: " + ctl.pivotMode().label, cfg.chord(ActionSlot.TOGGLE_PIVOT), false, true)) {
            ctl.setPivotMode(ctl.pivotMode() == EditorUiController.PivotMode.BOUNDS_CENTER
                    ? EditorUiController.PivotMode.MODEL_ORIGIN : EditorUiController.PivotMode.BOUNDS_CENTER);
        }
        if (ImGui.menuItem("Auto-Key", "", ctl.autoKey(), true)) {
            ctl.setAutoKey(!ctl.autoKey());
        }
        tooltip("Auto-Key: when this object has Transform keyframes, moving it writes a key at the playhead.");
    }

    /** "Gizmo Pivot: Bounds Center / Model Origin" radio items (M7). */
    void renderPivotItems() {
        for (EditorUiController.PivotMode m : EditorUiController.PivotMode.values()) {
            if (ImGui.menuItem("Gizmo Pivot: " + m.label, "", ctl.pivotMode() == m, true)) {
                ctl.setPivotMode(m);
            }
        }
    }

    private void gizmoItem(String label, String key, EditorUiController.GizmoOp op) {
        if (ImGui.menuItem(label, key, ctl.gizmoOp() == op, true)) {
            ctl.setGizmoOp(op);
        }
    }

    // ------------------------------------------------------------------ camera

    void renderCameraMenu(String id) {
        if (!ImGui.beginMenu("Camera")) {
            return;
        }
        try {
            renderCameraItems(id);
        } finally {
            ImGui.endMenu();
        }
    }

    void renderCameraItems(String id) {
        CameraPose cam = LiveEditorContext.cameraPose();
        int tick = LiveEditorContext.cursorTick();
        boolean ok = cam != null;
        if (ImGui.menuItem("Snap to Camera (Pos + Look)", "", false, ok)) {
            ctl.snapToCamera(id, cam, tick);
        }
        tooltip("Moves the object to the camera eye; its front (+Z) looks where the camera looks.");
        if (ImGui.menuItem("Place in Front of Camera", "", false, ok)) {
            ctl.placeInFrontOfCamera(id, cam, tick);
        }
        if (ImGui.menuItem("Face Camera", "", false, ok)) {
            ctl.faceCamera(id, cam, tick);
        }
        tooltip("Full 3D billboard rotation (pitch and roll included).");
        if (ImGui.menuItem("Face Camera (Upright)", "", false, ok)) {
            ctl.faceCameraUpright(id, cam, tick);
        }
        tooltip("Rotates around +Y only, so buildings and characters stay upright.");
        if (ImGui.menuItem("Aim at Camera", "", false, ok)) {
            ctl.aimAtCamera(id, cam, tick);
        }
        ImGui.separator();
        if (ImGui.menuItem("Focus Camera on Prop", "", false, ok)) {
            focusCamera(id, cam, tick);
        }
    }

    void focusCamera(String id, CameraPose cam, int tick) {
        CameraAlignment.FocusTarget f = cam == null ? null : ctl.focusTarget(id, cam, tick);
        PropDefinition p = ctl.prop(id);
        if (f != null && p != null && LiveEditorContext.focusCamera(f.eye(), f.yawDeg(), f.pitchDeg(), cam.rollDeg())) {
            ReplayUI.setInfoOverlayShort("Focused camera on " + EditorUiController.displayName(p));
        }
    }

    // ------------------------------------------------------------------ transform

    void renderTransformMenu(String id) {
        if (!ImGui.beginMenu("Transform")) {
            return;
        }
        try {
            int tick = LiveEditorContext.cursorTick();
            if (ImGui.menuItem("Copy Transform")) {
                ctl.copyTransform(id, tick);
            }
            if (ImGui.menuItem("Paste Transform", "", false, ctl.copiedTransform() != null)) {
                ctl.pasteTransform(id, tick);
            }
            ImGui.separator();
            if (ImGui.menuItem("Drop to Ground")) {
                dropToGround(id, tick);
            }
            if (ImGui.menuItem("Snap Position (" + GizmoMath.formatStep(ctl.snapFineStep()) + ")")) {
                ctl.snapPosition(id, tick, ctl.snapFineStep());
            }
            if (ImGui.menuItem("Snap Position (" + GizmoMath.formatStep(ctl.snapTranslateStep(EditorUiController.SnapMode.BLOCK))
                    + ")")) {
                ctl.snapPosition(id, tick, ctl.snapTranslateStep(EditorUiController.SnapMode.BLOCK));
            }
            if (ImGui.menuItem("Reset Rotation")) {
                ctl.resetRotation(id, tick);
            }
            if (ImGui.menuItem("Reset Scale")) {
                ctl.resetScale(id, tick);
            }
            ImGui.separator();
            renderPivotItems();
        } finally {
            ImGui.endMenu();
        }
    }

    void dropToGround(String id, int tick) {
        Vector3d pos = new Vector3d();
        ctl.currentTransform(id, tick, pos, new Quaternionf(), new Vector3f());
        Bounds3d b = ctl.worldBounds(id);
        Vector3d start = new Vector3d(pos.x, b == null || b.isEmpty() ? pos.y : Math.min(pos.y, b.minY()), pos.z);
        double ground = LiveEditorContext.raycastGroundBelow(start);
        if (Double.isNaN(ground)) {
            ReplayUI.setInfoOverlayShort("Drop to Ground: no block below within 128 blocks");
        } else {
            ctl.dropToGround(id, tick, ground);
        }
    }

    // ------------------------------------------------------------------ keyframes

    void renderKeyframesMenu(String id) {
        int tick = LiveEditorContext.cursorTick();
        if (!ImGui.beginMenu("Keyframes (Tick " + tick + ")")) {
            return;
        }
        try {
            if (ImGui.menuItem("+ Set Transform Keyframe")) {
                ctl.addKeyAtRow(new TimelineTrackModel.Row(TimelineTrackModel.RowKind.PROP, id, null), tick);
            }
            if (ImGui.menuItem("+ Toggle Visibility Keyframe")) {
                ctl.toggleVisibilityKeyframe(id, tick);
            }
            boolean hasKey = !ctl.keysAt(id, tick).isEmpty();
            if (ImGui.menuItem("Delete Keyframe at Playhead", "", false, hasKey)) {
                ctl.deleteKeysAt(id, tick);
            }
            ImGui.separator();
            int prev = ctl.prevKeyframeTick(id, tick);
            if (ImGui.menuItem(prev < 0 ? "Jump to Previous Keyframe" : "Jump to Previous Keyframe (" + prev + ")",
                    "", false, prev >= 0)) {
                LiveEditorContext.jumpToTick(prev);
            }
            int next = ctl.nextKeyframeTick(id, tick);
            if (ImGui.menuItem(next < 0 ? "Jump to Next Keyframe" : "Jump to Next Keyframe (" + next + ")",
                    "", false, next >= 0)) {
                LiveEditorContext.jumpToTick(next);
            }
            boolean interp = ctl.keysAt(id, tick).stream()
                    .anyMatch(r -> r.channel() != TimelineTrackModel.Channel.VISIBILITY);
            if (ImGui.beginMenu("Interpolation at Playhead", interp)) {
                try {
                    InterpolationMode cur = currentInterpolation(id, tick);
                    for (InterpolationMode m : MENU_MODES) {
                        if (ImGui.menuItem(m.displayName(), "", m == cur, true)) {
                            ctl.setInterpolationAt(id, tick, m);
                        }
                    }
                } finally {
                    ImGui.endMenu();
                }
            }
        } finally {
            ImGui.endMenu();
        }
    }

    private InterpolationMode currentInterpolation(String id, int tick) {
        PropDefinition p = ctl.prop(id);
        if (p == null) {
            return null;
        }
        for (TimelineTrackModel.KeyRef r : ctl.keysAt(id, tick)) {
            if (r.channel() != TimelineTrackModel.Channel.VISIBILITY) {
                return TimelineTrackModel.interpolationOf(p, r);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ embedded animation

    void renderAnimationMenu(String id) {
        GltfAsset asset = ctl.assetOf(id);
        PropDefinition p = ctl.prop(id);
        if (asset == null || p == null || asset.animations().isEmpty()) {
            return;
        }
        if (!ImGui.beginMenu("Embedded Animation")) {
            return;
        }
        try {
            List<String> clips = EditorUiController.clipNames(asset);
            if (ImGui.menuItem("None", "", p.playMode == PlayMode.NONE, true)) {
                ctl.recordUndo(id, "Change Animation");
                ctl.edit(id, x -> x.playMode = PlayMode.NONE);
            }
            for (int i = 0; i < clips.size(); i++) {
                String raw = asset.animations().get(i).name();
                boolean sel = p.playMode != PlayMode.NONE && (raw == null ? p.clipName == null && i == 0 : raw.equals(p.clipName));
                if (ImGui.menuItem(clips.get(i) + "##clip" + i, "", sel, true)) {
                    ctl.recordUndo(id, "Change Animation");
                    ctl.edit(id, x -> {
                        x.clipName = raw;
                        if (x.playMode == PlayMode.NONE) {
                            x.playMode = PlayMode.LOOP;
                        }
                    });
                }
            }
            if (p.playMode != PlayMode.NONE) {
                ImGui.separator();
                for (int i = 0; i < PLAY_MODES.length; i++) {
                    PlayMode m = PLAY_MODES[i];
                    if (ImGui.menuItem(PLAY_MODE_LABELS[i], "", p.playMode == m, true)) {
                        ctl.recordUndo(id, "Change Animation");
                        ctl.edit(id, x -> x.playMode = m);
                    }
                }
                float[] speed = {(float) p.clipSpeed};
                ImGui.setNextItemWidth(140);
                boolean ch = ImGui.sliderFloat("Speed", speed, 0f, 4f);
                if (ImGui.isItemActivated()) {
                    ctl.beginFieldEdit();
                    ctl.recordUndo(id, "Change Animation Speed");
                }
                if (ch) {
                    ctl.edit(id, x -> x.clipSpeed = speed[0]);
                }
            }
        } finally {
            ImGui.endMenu();
        }
    }

    // ------------------------------------------------------------------ scope & visibility

    void renderScopeMenu(PropLocation loc) {
        if (!ImGui.beginMenu("Scope & Visibility")) {
            return;
        }
        try {
            String id = loc.prop().id;
            ClientSceneController scene = ctl.scene();
            if (ImGui.menuItem("Visible", "", loc.prop().visible, true)) {
                ctl.toggleVisible(id);
            }
            if (loc.isWorldPreset() && scene != null) {
                boolean hidden = scene.isSharedPropHidden(id);
                if (ImGui.menuItem("Hide in This Scene", "", hidden, true)) {
                    ctl.setHiddenInReplay(id, !hidden);
                }
            }
            ImGui.separator();
            if (loc.scope() != PropScope.THIS_SCENE
                    && ImGui.menuItem("Move to This Scene (" + ctl.activeSceneName() + ")")) {
                ctl.moveToThisScene(id);
            }
            if (loc.scope() != PropScope.ALL_SCENES && ImGui.menuItem("Move to All Scenes (This Replay)")) {
                ctl.moveToAllScenes(id);
            }
            renderMoveScope(loc, scene);
            ImGui.separator();
            renderRename(loc);
            if (ImGui.menuItem("Open Properties...")) {
                ctl.select(id);
                panels.openProperties();
            }
        } finally {
            ImGui.endMenu();
        }
    }

    void renderMoveScope(PropLocation loc, ClientSceneController scene) {
        if (!ImGui.beginMenu("Promote to World Preset...")) {
            return;
        }
        try {
            String id = loc.prop().id;
            if (scene != null) {
                for (String s : scene.getAvailableSceneNames()) {
                    if (!s.equals(loc.sceneName()) && ImGui.menuItem("Preset: " + s)) {
                        ctl.moveToScene(id, s);
                    }
                }
            }
            ImGui.setNextItemWidth(120);
            ImGui.inputText("##NewScene", moveScene);
            ImGui.sameLine();
            String name = moveScene.get().trim();
            ImGui.beginDisabled(!SidecarStore.isValidSceneName(name) || name.equals(loc.sceneName()));
            try {
                if (ImGui.button("Move")) {
                    ctl.moveToScene(id, name);
                    ImGui.closeCurrentPopup();
                }
            } finally {
                ImGui.endDisabled();
            }
        } finally {
            ImGui.endMenu();
        }
    }

    void renderRename(PropLocation loc) {
        if (!ImGui.beginMenu("Rename...")) {
            renameFor = null;
            return;
        }
        try {
            String id = loc.prop().id;
            if (!id.equals(renameFor)) {
                renameFor = id;
                renameBuf.set(EditorUiController.displayName(loc.prop()));
            }
            ImGui.setNextItemWidth(180);
            boolean enter = ImGui.inputText("##RenameProp", renameBuf, ImGuiInputTextFlags.EnterReturnsTrue);
            ImGui.sameLine();
            if (enter || ImGui.button("OK")) {
                ctl.rename(id, renameBuf.get());
                renameFor = null;
                ImGui.closeCurrentPopup();
            }
        } finally {
            ImGui.endMenu();
        }
    }

    // ------------------------------------------------------------------ bottom actions

    void renderBottom(PropLocation loc) {
        String id = loc.prop().id;
        if (ImGui.menuItem("Duplicate")) {
            ctl.duplicate(id, LiveEditorContext.cameraPose());
        }
        tooltip("Copy offset " + CameraAlignment.DUPLICATE_OFFSET + " blocks to the camera's right.");
        if (ImGui.menuItem("Properties...")) {
            ctl.select(id);
            panels.openProperties();
        }
        if (ImGui.menuItem(loc.isWorldPreset() ? "Delete Prop (World Preset)" : "Delete Prop", "", false, true)) {
            ctl.delete(id);
            ImGui.closeCurrentPopup();
        }
        tooltip("Undoable with Ctrl+Z.");
    }

    static void tooltip(String text) {
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(text);
        }
    }
}
