package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.ClientSceneController.PropLocation;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.persistence.LightingMode;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.PropScope;
import com.flashbackgltf.core.persistence.SceneBucket;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.persistence.TextureFilter;
import com.flashbackgltf.core.timeline.PlayMode;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiCond;
import imgui.moulberry90.flag.ImGuiFocusedFlags;
import imgui.moulberry90.flag.ImGuiHoveredFlags;
import imgui.moulberry90.type.ImBoolean;
import imgui.moulberry90.type.ImInt;
import imgui.moulberry90.type.ImString;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Floating editor UI rendered after {@code TimelineWindow.render()} (Hook D): the "Add 3D Object"
 * modal, the "3D Object Properties" window and the viewport right-click popup.
 */
final class EditorPanels {

    static final String ADD_POPUP = "Add 3D Object###flashback_gltf_add";
    static final String VIEWPORT_POPUP = "###GltfPropViewportPopup";
    static final String PROPERTIES_TITLE = "3D Object Properties###flashback_gltf_inspector";
    /** {@code ImGuiTreeNodeFlags_DefaultOpen}. */
    private static final int DEFAULT_OPEN = 32;
    /** {@code ImGuiHoveredFlags_AllowWhenDisabled}. */
    private static final int ALLOW_WHEN_DISABLED = 1 << 10;

    private static final String[] SNAPS = {"Off", "1/16 block", "1 block"};
    private static final String[] FILTERS = {"NEAREST", "LINEAR"};
    private static final String[] LIGHTS = {"WORLD", "OFFSET", "OVERRIDE"};
    private static final String[] PLAY_MODES = {"LOOP", "ONCE", "HOLD_LAST"};
    static final String ANIMATION_HELP = "Embedded glTF animations are clips baked into the .glb / .gltf file by the"
            + " modelling tool (e.g. Blender actions). Pick one here to play it in sync with the replay tick.\n\n"
            + "Flashback Timeline Keyframes are different: they are the keys you add on this object's timeline"
            + " rows (Transform, Visibility, Bone) and are stored in the flashback-gltf sidecar files. Both"
            + " combine: bone keys are applied on top of the embedded clip pose.";

    private final EditorUiController ctl;
    private final PropMenus menus;

    private final ImBoolean inspectorOpen = new ImBoolean(false);
    private boolean propertiesCapture;
    private boolean focusProperties;

    // add modal
    private boolean openAddRequested;
    private final ImBoolean addModalOpen = new ImBoolean(false);
    private List<String> models = List.of();
    private List<String> scenes = List.of();
    private int modelIndex = -1;
    private final ImString addName = new ImString(128);
    private final ImString modelFilter = new ImString(128);
    /** Target scope of the Add 3D Object dialog (default: This Scene). */
    private PropScope addScope = PropScope.THIS_SCENE;

    /** Initial scope of the next "Add 3D Object" dialog (tests / diagnostics). */
    PropScope addScope() {
        return addScope;
    }
    private final ImString sceneName = new ImString("world", 64);
    private boolean placeAtCameraFront;

    // properties
    private final ImString moveScene = new ImString("world", 64);
    private final ImString nameEdit = new ImString(128);
    private String nameEditFor;
    private String confirmDeleteFor;
    private String anchorFor;
    private final Vector3d anchor = new Vector3d();

    EditorPanels(EditorUiController ctl) {
        this.ctl = ctl;
        this.menus = new PropMenus(ctl, this);
    }

    /** Shared categorised prop menus (viewport + timeline track popups). */
    PropMenus menus() {
        return menus;
    }

    /** "3D Object Properties" focused or hovered this frame (GLFW key routing snapshot). */
    boolean propertiesFocusedOrHovered() {
        return propertiesCapture;
    }

    void resetFrameCapture() {
        propertiesCapture = false;
    }

    ImBoolean inspectorOpen() {
        return inspectorOpen;
    }

    void openAddDialog() {
        openAddRequested = true;
        addScope = ctl.defaultAddScope(); // M10: Settings > Default add scope (World Preset stays explicit)
        refreshLists();
    }

    /** Opens and focuses the 3D Object Properties window. */
    void openProperties() {
        inspectorOpen.set(true);
        focusProperties = true;
    }

    private void refreshLists() {
        ClientSceneController c = ctl.scene();
        models = c == null ? List.of() : c.getAvailableModelFiles();
        scenes = c == null ? List.of() : c.getAvailableSceneNames();
        if (modelIndex >= models.size()) {
            modelIndex = -1;
        }
    }

    void render(GizmoOverlay gizmo) {
        renderAddModal();
        renderViewportPopup(gizmo);
        if (inspectorOpen.get()) {
            renderProperties();
        }
    }

    /** Records undo and opens a deferred-save field edit when the last widget became active. */
    private void activate(String id, String label) {
        if (ImGui.isItemActivated()) {
            ctl.beginFieldEdit();
            ctl.recordUndo(id, label);
        }
    }

    // ------------------------------------------------------------------ add modal

    private String chosenScene() {
        if (addScope != PropScope.WORLD_PRESET) {
            return null;
        }
        String s = sceneName.get().trim();
        return SidecarStore.isValidSceneName(s) ? s : null;
    }

    private void renderAddModal() {
        if (openAddRequested) {
            openAddRequested = false;
            addModalOpen.set(true);
            ImGui.openPopup(ADD_POPUP);
        }
        ImGui.setNextWindowSize(480, 0, ImGuiCond.Appearing);
        if (!ImGui.beginPopupModal(ADD_POPUP, addModalOpen)) {
            return;
        }
        try {
            ClientSceneController c = ctl.scene();
            if (c == null) {
                ImGui.text("No replay open.");
                if (ImGui.button("Close")) {
                    ImGui.closeCurrentPopup();
                }
                return;
            }
            ImGui.textWrapped("Models folder: " + c.getModelsDirectory());
            String preview = modelIndex >= 0 && modelIndex < models.size() ? models.get(modelIndex) : "(choose a model)";
            ImGui.setNextItemWidth(-80);
            if (ImGui.beginCombo("Model", preview)) {
                try {
                    if (models.isEmpty()) {
                        ImGui.textWrapped("No .glb / .gltf / .zip files found. Drop models into the folder above, then Refresh.");
                    } else {
                        if (ImGui.isWindowAppearing()) {
                            ImGui.setKeyboardFocusHere();
                        }
                        ImGui.setNextItemWidth(-1);
                        ImGui.inputTextWithHint("##modelFilter", "Filter models...", modelFilter);
                    }
                    List<String> shown = EditorUiController.filterModels(models, modelFilter.get());
                    if (!models.isEmpty() && shown.isEmpty()) {
                        ImGui.textDisabled("No model matches '" + modelFilter.get() + "'");
                    }
                    for (String m : shown) {
                        int i = models.indexOf(m);
                        if (ImGui.selectable(m + "##m" + i, i == modelIndex)) {
                            modelIndex = i;
                            addName.set(EditorUiController.defaultName(m));
                        }
                    }
                } finally {
                    ImGui.endCombo();
                }
            }
            ImGui.sameLine();
            if (ImGui.button("Refresh")) {
                refreshLists();
            }
            ImGui.inputText("Name", addName);

            ImGui.text("Add to:");
            if (ImGui.radioButton("This Scene (\"" + c.activeSceneName() + "\")", addScope == PropScope.THIS_SCENE)) {
                addScope = PropScope.THIS_SCENE;
            }
            ImGui.sameLine();
            ImGui.textDisabled("[Default]");
            if (ImGui.radioButton(PropScope.ALL_SCENES.label(), addScope == PropScope.ALL_SCENES)) {
                addScope = PropScope.ALL_SCENES;
            }
            if (ImGui.radioButton(PropScope.WORLD_PRESET.label(), addScope == PropScope.WORLD_PRESET)) {
                addScope = PropScope.WORLD_PRESET;
            }
            if (addScope == PropScope.THIS_SCENE) {
                ImGui.textWrapped("Only Flashback scene '" + c.activeSceneName()
                        + "' shows this object (switch scenes in the timeline's scene selector).");
                renderCopyFromSceneShortcut();
            } else if (addScope == PropScope.ALL_SCENES) {
                ImGui.textWrapped("Every Flashback scene of this replay shows this object (static set dressing).");
            }
            if (addScope == PropScope.WORLD_PRESET) {
                ImGui.inputText("Preset name", sceneName);
                if (!scenes.isEmpty() && ImGui.beginCombo("Existing presets", sceneName.get())) {
                    try {
                        for (String s : scenes) {
                            if (ImGui.selectable(s, s.equals(sceneName.get()))) {
                                sceneName.set(s);
                            }
                        }
                    } finally {
                        ImGui.endCombo();
                    }
                }
                if (chosenScene() == null) {
                    ImGui.textWrapped("Invalid preset name (letters, digits, '_', '-', '.').");
                } else if (!scenes.contains(chosenScene())) {
                    ImGui.textWrapped("A new World Preset file gltf_scenes/" + chosenScene()
                            + ".json will be created and linked to this replay.");
                } else {
                    ImGui.textWrapped("Every replay linked to '" + chosenScene() + "' shows this object.");
                }
            }

            ImGui.text("Place:");
            ImGui.sameLine();
            if (ImGui.radioButton("Click in Viewport", !placeAtCameraFront)) {
                placeAtCameraFront = false;
            }
            ImGui.sameLine();
            if (ImGui.radioButton("At Camera Front", placeAtCameraFront)) {
                placeAtCameraFront = true;
            }
            ImGui.separator();
            boolean ready = modelIndex >= 0 && modelIndex < models.size()
                    && (addScope != PropScope.WORLD_PRESET || chosenScene() != null);
            ImGui.beginDisabled(!ready);
            try {
                if (ImGui.button("Create")) {
                    String model = models.get(modelIndex);
                    if (placeAtCameraFront) {
                        ctl.addProp(model, addScope, chosenScene(), LiveEditorContext.cameraFront(), addName.get());
                    } else {
                        ctl.armPlacement(model, addScope, chosenScene(), addName.get());
                    }
                    ImGui.closeCurrentPopup();
                }
            } finally {
                ImGui.endDisabled();
            }
            ImGui.sameLine();
            if (ImGui.button("Cancel")) {
                ImGui.closeCurrentPopup();
            }
        } finally {
            ImGui.endPopup();
        }
    }

    // ------------------------------------------------------------------ viewport popup

    private void renderViewportPopup(GizmoOverlay gizmo) {
        if (gizmo.takeOpenViewportPopup()) {
            ImGui.openPopup(VIEWPORT_POPUP);
        }
        if (!ImGui.beginPopup(VIEWPORT_POPUP)) {
            return;
        }
        try {
            PropLocation loc = ctl.selected();
            if (loc == null) {
                ImGui.closeCurrentPopup();
                return;
            }
            menus.renderFull(loc);
        } finally {
            ImGui.endPopup();
        }
    }

    // ------------------------------------------------------------------ properties window

    private void renderProperties() {
        ImGui.setNextWindowSize(440, 600, ImGuiCond.FirstUseEver);
        if (focusProperties) {
            focusProperties = false;
            ImGui.setNextWindowFocus();
        }
        boolean visible = ImGui.begin(PROPERTIES_TITLE, inspectorOpen);
        try {
            if (!visible) {
                return;
            }
            propertiesCapture = ImGui.isWindowFocused(ImGuiFocusedFlags.RootAndChildWindows)
                    || ImGui.isWindowHovered(ImGuiHoveredFlags.RootAndChildWindows);
            ClientSceneController c = ctl.scene();
            if (c == null) {
                ImGui.text("No replay open.");
                return;
            }
            renderObjectSelector();
            PropLocation sel = ctl.selected();
            if (sel == null) {
                ImGui.textWrapped("Select a 3D object: click it in the viewport or its row in the timeline,"
                        + " or add one with Add Element > 3D Object.");
                renderToolbar();
                return;
            }
            renderSelected(c, sel);
            ImGui.separator();
            renderToolbar();
        } finally {
            ImGui.end();
        }
    }

    /** Empty active scene + props in other scenes: offer "Copy 3D Objects from Scene" right here. */
    private void renderCopyFromSceneShortcut() {
        if (ctl.thisSceneCount() > 0) {
            return;
        }
        List<SceneBucket> sources = ctl.copySources();
        if (sources.isEmpty()) {
            return;
        }
        ImGui.textDisabled("This scene has no 3D objects yet. Copy 3D Objects from Scene:");
        for (SceneBucket b : sources) {
            ImGui.sameLine();
            if (ImGui.smallButton(b.nameHint + " (" + b.props.size() + ")##copyFrom" + b.index)) {
                ctl.copyPropsFromScene(b.index);
            }
        }
    }

    private void renderObjectSelector() {
        List<PropLocation> entries = ctl.entries();
        PropLocation sel = ctl.selected();
        String preview = sel == null ? "(none)" : EditorUiController.displayName(sel.prop()) + " "
                + ctl.badgeOf(sel);
        if (ImGui.beginCombo("Object", preview)) {
            try {
                for (PropLocation loc : entries) {
                    PropDefinition p = loc.prop();
                    if (ImGui.selectable(EditorUiController.displayName(p) + " " + ctl.badgeOf(loc)
                            + "##" + p.id, sel != null && p.id.equals(sel.prop().id))) {
                        ctl.select(p.id);
                    }
                }
            } finally {
                ImGui.endCombo();
            }
        }
    }

    private void renderToolbar() {
        if (ImGui.button("Add 3D Object...")) {
            openAddDialog();
        }
        ImGui.sameLine();
        if (ImGui.button("Reload glTF Models")) {
            ctl.reloadModels();
        }
        ImGui.sameLine();
        String u = ctl.undoLabel();
        ImGui.beginDisabled(u == null);
        try {
            if (ImGui.button("Undo")) {
                GltfEditorUi.runUndo();
            }
        } finally {
            ImGui.endDisabled();
        }
        hoverTip(u == null ? "Nothing to undo" : "Undo: " + u + " (Ctrl+Z)");
        ImGui.sameLine();
        String r = ctl.redoLabel();
        ImGui.beginDisabled(r == null);
        try {
            if (ImGui.button("Redo")) {
                GltfEditorUi.runRedo();
            }
        } finally {
            ImGui.endDisabled();
        }
        hoverTip(r == null ? "Nothing to redo" : "Redo: " + r + " (Ctrl+Y / Ctrl+Shift+Z)");
        if (ctl.placement() != null) {
            ImGui.text("Placing " + ctl.placement().modelPath() + " - click in the viewport");
            ImGui.sameLine();
            if (ImGui.button("Cancel placement")) {
                ctl.cancelPlacement();
            }
        }
        String saveError = ctl.lastSaveError();
        if (saveError != null) {
            ImGui.textColored(1f, 0.4f, 0.4f, 1f, ctl.saveStatus());
            ImGui.sameLine();
            if (ImGui.smallButton("Retry save")) {
                ctl.save();
            }
        } else {
            ImGui.textDisabled(ctl.saveStatus());
        }
    }

    /** Tooltip that also shows on disabled items. */
    private static void hoverTip(String text) {
        if (ImGui.isItemHovered(ALLOW_WHEN_DISABLED)) {
            ImGui.setTooltip(text);
        }
    }

    private void renderSelected(ClientSceneController c, PropLocation loc) {
        PropDefinition p = loc.prop();
        String id = p.id;
        int tick = LiveEditorContext.cursorTick();

        if (!id.equals(nameEditFor)) {
            nameEditFor = id;
            nameEdit.set(p.name == null ? "" : p.name);
            confirmDeleteFor = null;
        }
        boolean nameChanged = ImGui.inputText("Name", nameEdit);
        activate(id, "Rename Prop");
        if (nameChanged) {
            String n = nameEdit.get();
            ctl.edit(id, x -> x.name = n);
        }
        ImGui.textWrapped("Model: " + p.assetPath + "  " + ctl.badgeOf(loc));
        String err = c.getPropLoadError(id);
        if (err != null) {
            ImGui.textColored(1f, 0.45f, 0.45f, 1f, "[!] Load error: " + err);
        }

        renderGizmoSettings(id, tick);
        if (ImGui.collapsingHeader("Transform @ tick " + tick + "###transform", DEFAULT_OPEN)) {
            renderTransform(id, tick);
        }
        if (ImGui.collapsingHeader("Align / Camera###align", DEFAULT_OPEN)) {
            renderAlign(id, tick);
        }
        if (ImGui.collapsingHeader("Material & Lighting")) {
            renderMaterial(id, p);
        }
        if (ImGui.collapsingHeader("Embedded glTF Animation", DEFAULT_OPEN)) {
            renderClip(id, p);
        }
        if (ImGui.collapsingHeader("Scope")) {
            renderScopeActions(c, loc);
        }
    }

    private void renderAlign(String id, int tick) {
        CameraPose cam = LiveEditorContext.cameraPose();
        ImGui.beginDisabled(cam == null);
        try {
            if (ImGui.button("Snap to Camera")) {
                ctl.snapToCamera(id, cam, tick);
            }
            hoverTip("Snap to Camera (Pos + Look): object at the camera eye, front (+Z) looking where the camera looks");
            ImGui.sameLine();
            if (ImGui.button("In Front")) {
                ctl.placeInFrontOfCamera(id, cam, tick);
            }
            hoverTip("Place " + GizmoMath.formatStep((float) ctl.frontPlaceDistance())
                    + " blocks in front of the camera, facing it");
            ImGui.sameLine();
            if (ImGui.button("Focus Camera")) {
                menus.focusCamera(id, cam, tick);
            }
            hoverTip("Move the spectator camera so this object fills the view");
            if (ImGui.button("Face Camera")) {
                ctl.faceCamera(id, cam, tick);
            }
            hoverTip("Face Camera (Full 3D): billboard rotation including pitch and roll");
            ImGui.sameLine();
            if (ImGui.button("Face (Upright)")) {
                ctl.faceCameraUpright(id, cam, tick);
            }
            hoverTip("Face Camera (Upright Yaw): rotate around +Y only");
            ImGui.sameLine();
            if (ImGui.button("Aim at Camera")) {
                ctl.aimAtCamera(id, cam, tick);
            }
            hoverTip("Aim at Camera (Look-At): keep position, point +Z at the camera, +Y up");
        } finally {
            ImGui.endDisabled();
        }
        if (ImGui.button("Drop to Ground")) {
            menus.dropToGround(id, tick);
        }
        ImGui.sameLine();
        if (ImGui.button("Copy Transform")) {
            ctl.copyTransform(id, tick);
        }
        ImGui.sameLine();
        ImGui.beginDisabled(ctl.copiedTransform() == null);
        try {
            if (ImGui.button("Paste Transform")) {
                ctl.pasteTransform(id, tick);
            }
        } finally {
            ImGui.endDisabled();
        }
    }

    private void renderGizmoSettings(String id, int tick) {
        ImGui.text("Gizmo:");
        ImGui.sameLine();
        for (EditorUiController.GizmoOp op : EditorUiController.GizmoOp.values()) {
            String label = switch (op) {
                case TRANSLATE -> "T##op";
                case ROTATE -> "R##op";
                case SCALE -> "S##op";
            };
            if (ImGui.radioButton(label, ctl.gizmoOp() == op)) {
                ctl.setGizmoOp(op);
            }
            ImGui.sameLine();
        }
        if (ImGui.radioButton("Local", !ctl.worldMode())) {
            ctl.setWorldMode(false);
        }
        ImGui.sameLine();
        if (ImGui.radioButton("World", ctl.worldMode())) {
            ctl.setWorldMode(true);
        }
        ImGui.sameLine();
        ImGui.textDisabled("|");
        ImGui.sameLine();
        ImGui.text("Pivot:");
        for (EditorUiController.PivotMode m : EditorUiController.PivotMode.values()) {
            ImGui.sameLine();
            if (ImGui.radioButton(m.label + "##pivot", ctl.pivotMode() == m)) {
                ctl.setPivotMode(m);
            }
        }
        hoverTip("Bounds Center: the gizmo sits in the middle of the yellow box and rotate / scale / camera tools "
                + "pivot there (off-origin models turn in place). Model Origin: the glTF root origin.");
        ImInt snap = new ImInt(ctl.snap().ordinal());
        ImGui.setNextItemWidth(120);
        String[] snaps = {SNAPS[0], GizmoMath.formatStep(ctl.snapFineStep()) + " block",
                GizmoMath.formatStep(ctl.snapTranslateStep(EditorUiController.SnapMode.BLOCK)) + " block"};
        if (ImGui.combo("Snap", snap, snaps)) {
            ctl.setSnap(EditorUiController.SnapMode.values()[snap.get()]);
        }
        ImGui.sameLine();
        ImGui.textDisabled(ctl.snap() == EditorUiController.SnapMode.OFF ? "(free)"
                : "(move " + GizmoMath.formatStep(ctl.snapTranslateStep()) + ", rotate "
                        + GizmoMath.formatStep(ctl.snapRotateDegrees()) + " deg, scale "
                        + GizmoMath.formatStep(ctl.snapScaleStep()) + ")");
        if (ImGui.checkbox("Auto-Key", ctl.autoKey())) {
            ctl.setAutoKey(!ctl.autoKey());
        }
        hoverTip("When the object has Transform keyframes, gizmo / inspector / camera edits write a key at the playhead.");
        ImGui.sameLine();
        if (ctl.autoKeyActiveFor(id)) {
            ImGui.textColored(1f, 0.55f, 0.35f, 1f, "[AUTO-KEY] edits key tick " + tick);
        } else if (ctl.autoKey()) {
            ImGui.textDisabled("(no Transform keys yet: edits move the base transform)");
        } else {
            ImGui.textDisabled("(off: edits move the base transform only)");
        }
        ImGui.textDisabled("Hotkeys: T / R / Alt+S (S over the gizmo or this window); ZQSD/WASD always fly. Esc cancels a drag.");
    }

    private void renderTransform(String id, int tick) {
        Vector3d pos = new Vector3d();
        Quaternionf rot = new Quaternionf();
        Vector3f scale = new Vector3f();
        ctl.currentTransform(id, tick, pos, rot, scale);
        // Positions are edited relative to an integer block anchor: floats stay exact far from 0.
        if (!id.equals(anchorFor) || Math.abs(pos.x - anchor.x) > 4096 || Math.abs(pos.y - anchor.y) > 4096
                || Math.abs(pos.z - anchor.z) > 4096) {
            anchorFor = id;
            anchor.set(Math.floor(pos.x), Math.floor(pos.y), Math.floor(pos.z));
        }
        ImGui.text(String.format(java.util.Locale.ROOT, "World: %.4f %.4f %.4f", pos.x, pos.y, pos.z));
        float[] rel = {(float) (pos.x - anchor.x), (float) (pos.y - anchor.y), (float) (pos.z - anchor.z)};
        boolean changed = ImGui.dragFloat3("Position (rel. block " + (long) anchor.x + " " + (long) anchor.y + " "
                + (long) anchor.z + ")", rel, 0.01f);
        activate(id, "Move Prop");
        if (changed) {
            pos.set(anchor.x + rel[0], anchor.y + rel[1], anchor.z + rel[2]);
        }
        float[] euler = ctl.eulerDegrees(id, rot);
        float[] eulerEdit = euler.clone();
        boolean rotChanged = ImGui.dragFloat3("Rotation XYZ (deg)", eulerEdit, 0.5f);
        activate(id, "Rotate Prop");
        if (rotChanged) {
            rot.set(ctl.setEulerDegrees(id, eulerEdit));
            changed = true;
        }
        float[] sc = {scale.x, scale.y, scale.z};
        boolean scChanged = ImGui.dragFloat3("Scale", sc, 0.01f);
        activate(id, "Scale Prop");
        float[] uniform = {scale.x};
        boolean uniChanged = ImGui.dragFloat("Uniform scale", uniform, 0.01f);
        activate(id, "Scale Prop");
        if (uniChanged && Math.abs(scale.x) > 1e-6f) {
            float f = uniform[0] / scale.x;
            sc[0] = scale.x * f;
            sc[1] = scale.y * f;
            sc[2] = scale.z * f;
            scChanged = true;
        }
        if (scChanged) {
            scale.set(sc[0], sc[1], sc[2]);
            changed = true;
        }
        if (changed) {
            ctl.applyTransform(id, pos, rot, scale, tick);
        }
        if (ImGui.button("Snap position to " + GizmoMath.formatStep(ctl.snapFineStep()))) {
            ctl.snapPosition(id, tick, ctl.snapFineStep());
        }
        ImGui.sameLine();
        if (ImGui.button("Reset rotation")) {
            ctl.resetRotation(id, tick);
        }
        ImGui.sameLine();
        if (ImGui.button("Reset scale")) {
            ctl.resetScale(id, tick);
        }
        ImGui.textDisabled("Keyframes live on this object's timeline rows (+ adds one at the cursor).");
    }

    private void renderMaterial(String id, PropDefinition p) {
        ImInt filter = new ImInt(p.textureFilter.ordinal());
        if (ImGui.combo("Texture filter", filter, FILTERS)) {
            ctl.recordUndo(id, "Edit Material");
            ctl.edit(id, x -> x.textureFilter = TextureFilter.values()[filter.get()]);
        }
        ImInt light = new ImInt(p.lightingMode.ordinal());
        if (ImGui.combo("Light mode", light, LIGHTS)) {
            ctl.recordUndo(id, "Edit Material");
            ctl.edit(id, x -> x.lightingMode = LightingMode.values()[light.get()]);
        }
        if (p.lightingMode == LightingMode.OFFSET) {
            float[] off = p.lightOffset.clone();
            boolean ch = ImGui.dragFloat3("Light offset", off, 0.05f);
            activate(id, "Edit Material");
            if (ch) {
                ctl.edit(id, x -> x.lightOffset = off);
            }
        } else if (p.lightingMode == LightingMode.OVERRIDE) {
            int[] block = {p.blockLightOverride};
            boolean ch = ImGui.sliderInt("Block light", block, 0, 15);
            activate(id, "Edit Material");
            if (ch) {
                ctl.edit(id, x -> x.blockLightOverride = block[0]);
            }
            int[] sky = {p.skyLightOverride};
            ch = ImGui.sliderInt("Sky light", sky, 0, 15);
            activate(id, "Edit Material");
            if (ch) {
                ctl.edit(id, x -> x.skyLightOverride = sky[0]);
            }
        }
        if (ImGui.checkbox("Cast shadow (Iris)", p.castShadow)) {
            ctl.recordUndo(id, "Edit Material");
            ctl.edit(id, x -> x.castShadow = !x.castShadow);
        }
        float[] em = {p.emissiveStrength};
        boolean ch = ImGui.sliderFloat("Emissive strength", em, 0f, 4f);
        activate(id, "Edit Material");
        if (ch) {
            ctl.edit(id, x -> x.emissiveStrength = em[0]);
        }
    }

    private void renderClip(String id, PropDefinition p) {
        ImGui.textDisabled("(?)");
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ANIMATION_HELP);
        }
        ImGui.sameLine();
        ImGui.textDisabled("Embedded clips vs Timeline Keyframes");
        GltfAsset asset = ctl.assetOf(id);
        if (asset == null || asset.animations().isEmpty()) {
            ImGui.textDisabled("No embedded animations in this model");
            return;
        }
        List<String> clips = EditorUiController.clipNames(asset);
        List<String> items = new ArrayList<>();
        items.add("None");
        items.addAll(clips);
        int current = 0;
        if (p.playMode != PlayMode.NONE) {
            if (p.clipName == null) {
                current = 1;
            } else {
                for (int i = 0; i < asset.animations().size(); i++) {
                    if (p.clipName.equals(asset.animations().get(i).name())) {
                        current = i + 1;
                    }
                }
            }
        }
        ImInt sel = new ImInt(current);
        if (ImGui.combo("Clip", sel, items.toArray(new String[0]))) {
            ctl.recordUndo(id, "Change Animation");
            int s = sel.get();
            ctl.edit(id, x -> {
                if (s == 0) {
                    x.playMode = PlayMode.NONE;
                } else {
                    x.clipName = asset.animations().get(s - 1).name();
                    if (x.playMode == PlayMode.NONE) {
                        x.playMode = PlayMode.LOOP;
                    }
                }
            });
        }
        if (p.playMode == PlayMode.NONE) {
            return;
        }
        ImInt mode = new ImInt(Math.max(0, p.playMode.ordinal() - 1));
        if (ImGui.combo("Play mode", mode, PLAY_MODES)) {
            ctl.recordUndo(id, "Change Animation");
            ctl.edit(id, x -> x.playMode = PlayMode.values()[mode.get() + 1]);
        }
        float[] rate = {(float) p.clipSpeed};
        boolean ch = ImGui.dragFloat("Play rate", rate, 0.01f);
        activate(id, "Change Animation");
        if (ch) {
            ctl.edit(id, x -> x.clipSpeed = rate[0]);
        }
        int[] start = {(int) Math.round(p.clipStartTick)};
        ch = ImGui.dragInt("Start tick", start, 1f, Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2);
        activate(id, "Change Animation");
        if (ch) {
            ctl.edit(id, x -> x.clipStartTick = start[0]);
        }
        ImGui.sameLine();
        if (ImGui.button("At cursor")) {
            ctl.recordUndo(id, "Change Animation");
            int t = LiveEditorContext.cursorTick();
            ctl.edit(id, x -> x.clipStartTick = t);
        }
    }

    private void renderScopeActions(ClientSceneController c, PropLocation loc) {
        String id = loc.prop().id;
        String active = c.activeSceneName();
        ImGui.textWrapped(switch (loc.scope()) {
            case THIS_SCENE -> "This Scene (" + active + "): stored in gltf_states/<replay>.json, visible only in"
                    + " Flashback scene '" + active + "'.";
            case ALL_SCENES -> "All Scenes (This Replay): stored in gltf_states/<replay>.json, visible in every"
                    + " Flashback scene of this replay.";
            case WORLD_PRESET -> "World Preset '" + loc.sceneName() + "' (Cross-Replay): stored in gltf_scenes/"
                    + loc.sceneName() + ".json, visible in every replay linked to it (multi-POV).";
        });
        if (ImGui.button("Duplicate")) {
            ctl.duplicate(id, LiveEditorContext.cameraPose());
            return;
        }
        if (loc.scope() != PropScope.THIS_SCENE) {
            ImGui.sameLine();
            if (ImGui.button("Move to This Scene (" + active + ")")) {
                ctl.moveToThisScene(id);
                return;
            }
        }
        if (loc.scope() != PropScope.ALL_SCENES) {
            ImGui.sameLine();
            if (ImGui.button("Move to All Scenes (This Replay)")) {
                ctl.moveToAllScenes(id);
                return;
            }
        }
        if (loc.scope() != PropScope.WORLD_PRESET) {
            ImGui.setNextItemWidth(140);
            ImGui.inputText("##moveScene", moveScene);
            ImGui.sameLine();
            boolean valid = SidecarStore.isValidSceneName(moveScene.get().trim());
            ImGui.beginDisabled(!valid);
            try {
                if (ImGui.button("Promote to World Preset")) {
                    ctl.moveToScene(id, moveScene.get().trim());
                    return;
                }
            } finally {
                ImGui.endDisabled();
            }
            deleteButton(id, "Delete");
        } else {
            boolean hidden = c.isSharedPropHidden(id);
            if (ImGui.button(hidden ? "Unhide in This Scene" : "Hide in This Scene")) {
                ctl.setHiddenInReplay(id, !hidden);
            }
            deleteButton(id, "Delete from World Preset");
        }
    }

    private void deleteButton(String id, String label) {
        if (Objects.equals(confirmDeleteFor, id)) {
            if (ImGui.button("Confirm: " + label)) {
                confirmDeleteFor = null;
                ctl.delete(id);
                return;
            }
            ImGui.sameLine();
            if (ImGui.button("Keep")) {
                confirmDeleteFor = null;
            }
        } else if (ImGui.button(label)) {
            confirmDeleteFor = id;
        }
    }
}
