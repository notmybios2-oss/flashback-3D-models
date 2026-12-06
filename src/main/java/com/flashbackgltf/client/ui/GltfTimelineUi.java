package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.ClientSceneController.PropLocation;
import com.flashbackgltf.client.ui.TimelineTrackModel.Channel;
import com.flashbackgltf.client.ui.TimelineTrackModel.KeyRef;
import com.flashbackgltf.client.ui.TimelineTrackModel.Row;
import com.flashbackgltf.client.ui.TimelineTrackModel.RowKey;
import com.flashbackgltf.client.ui.TimelineTrackModel.RowKind;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.playback.ReplayServer;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiCol;
import imgui.moulberry90.flag.ImGuiInputTextFlags;
import imgui.moulberry90.flag.ImGuiKey;
import imgui.moulberry90.type.ImInt;
import imgui.moulberry90.type.ImString;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Native collapsible glTF rows inside Flashback's {@code TimelineWindow} (Option A). Row headers are
 * drawn in {@code renderKeyframeElements} right above "Add Element", keyframes in
 * {@code renderKeyframes}, input through {@code handleClick} / {@code releaseGrabbed} /
 * {@code handleKeyPresses}, and {@code ##GltfKeyframePopup} right before {@code renderInner}'s
 * popup gate so an open glTF popup also blocks Flashback's timeline input. Nothing is registered in
 * Flashback's {@code KeyframeRegistry}: {@code editor_states/<uuid>.json} stays untouched.
 */
final class GltfTimelineUi {

    static final String TRACK_POPUP = "##GltfTrackPopup";
    static final String KEY_POPUP = "##GltfKeyframePopup";
    static final String LANE_POPUP = "##GltfLaneContextPopup";

    // Material icons baked into Flashback's font (ReplayUI.buildMaterialIconRanges).
    static final String ICON_CUBE = "";
    static final String ICON_TUNE = "";
    static final String ICON_EYE = "";
    static final String ICON_EYE_OFF = "";
    static final String ICON_ADD = "";

    /** ABGR keyframe colours of Flashback's {@code Keyframe.drawOnTimeline}. */
    static final int KEY_COLOUR = 0xFFFFFFFF;
    static final int KEY_SELECTED = 0xFF0000FF;
    static final int KEY_COLOUR_DISABLED = 0x80FFFFFF;
    static final int KEY_SELECTED_DISABLED = 0x800000FF;

    /** Combo labels in {@link InterpolationMode} ordinal order, Flashback naming ("Hold" = STEP). */
    private static final String[] INTERPS = interpolationLabels();

    private static String[] interpolationLabels() {
        InterpolationMode[] modes = InterpolationMode.values();
        String[] out = new String[modes.length];
        for (int i = 0; i < modes.length; i++) {
            out[i] = modes[i].displayName();
        }
        return out;
    }

    private final EditorUiController ctl;
    private final EditorPanels panels;

    private List<Row> rows = List.of();
    private int rowsFrame = -1;

    private String renamingId;
    private boolean renameFocus;
    /** Mouse over the glTF timeline rows this frame (GLFW key routing snapshot). */
    private boolean rowsHovered;
    private final ImString renameBuf = new ImString(128);

    private String trackPopupId;
    private boolean openTrackPopup;
    private final ImString moveScene = new ImString("world", 64);

    private List<KeyRef> keyPopupRefs = List.of();
    private boolean openKeyPopup;
    private final ImInt keyPopupTick = new ImInt();
    private String keyPopupAnchorFor;
    private final Vector3d keyPopupAnchor = new Vector3d();

    private Row lanePopupRow;
    private int lanePopupTick;
    private boolean openLanePopup;

    private float grabStartMouseX;
    private int grabAnchorTick;

    GltfTimelineUi(EditorUiController ctl, EditorPanels panels) {
        this.ctl = ctl;
        this.panels = panels;
    }

    static float lineHeight() {
        return ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY();
    }

    /** Flattened rows, recomputed once per ImGui frame. */
    List<Row> rows() {
        int frame = ImGui.getFrameCount();
        if (frame != rowsFrame) {
            rowsFrame = frame;
            rows = ctl.timelineRows();
        }
        return rows;
    }

    /** {@code renderInner} {@code @ModifyVariable}: extra height so {@code showTrackScroll} sees our rows. */
    float extraTrackHeight() {
        return rows().size() * lineHeight();
    }

    private void activate(String id, String label) {
        if (ImGui.isItemActivated()) {
            ctl.beginFieldEdit();
            ctl.recordUndo(id, label);
        }
    }

    /** 0xRRGGBB -> Dear ImGui ABGR with alpha. */
    static int abgr(int rgb, int alpha) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return (alpha << 24) | (b << 16) | (g << 8) | r;
    }

    // ------------------------------------------------------------------ row headers

    boolean rowsHovered() {
        return rowsHovered;
    }

    void resetFrameCapture() {
        rowsHovered = false;
    }

    void renderRows(TimelineLayout l, float x, float contentY, int cursorTicks, int middleX) {
        List<Row> rs = rows();
        float lh = lineHeight();
        float buttonSize = ImGui.getTextLineHeight();
        float spacingX = ImGui.getStyle().getItemSpacingX();
        ImDrawList dl = ImGui.getWindowDrawList();
        int sepColour = ImGui.getColorU32(ImGuiCol.Separator);
        ClientSceneController scene = ctl.scene();
        String selected = ctl.selectedId();
        if (!rs.isEmpty()) {
            float rowsTop = contentY + 2f + l.vanillaTracks * lh;
            rowsHovered = ImGui.isWindowHovered() && ImGui.isMouseHoveringRect(x, rowsTop,
                    x + Math.max(middleX, ImGui.getWindowWidth()), rowsTop + rs.size() * lh, false);
        }
        for (int i = 0; i < rs.size(); i++) {
            Row row = rs.get(i);
            PropLocation loc = scene == null ? null : scene.findProp(row.propId());
            if (loc == null) {
                continue;
            }
            int global = l.vanillaTracks + i;
            float rowTop = contentY + 2f + global * lh;
            float top = contentY + 6f + global * lh;
            ImGui.pushID("gltf/" + row.propId() + "/" + row.kind() + "/" + Objects.toString(row.bone(), ""));
            try {
                if (row.propId().equals(selected) && row.kind() == RowKind.PROP) {
                    dl.addRectFilled(x, rowTop, x + middleX, rowTop + lh, 0x28FFFFFF);
                }
                if (row.kind() == RowKind.PROP) {
                    renderPropHeader(l, loc, row, x, top, middleX, buttonSize, spacingX, cursorTicks, dl);
                } else {
                    renderSubHeader(loc, row, x, top, middleX, buttonSize, spacingX, cursorTicks, dl);
                }
                dl.addLine(x, rowTop + lh - 1f, x + middleX, rowTop + lh - 1f, sepColour);
            } finally {
                ImGui.popID();
            }
        }
        renderTrackPopup(l);
        // Native "Add Element" follows right below our rows.
        ImGui.setCursorScreenPos(x + 8f, contentY + 6f + (l.vanillaTracks + rs.size()) * lh);
        ImGui.setCursorPosX(8.0f);
    }

    private void renderPropHeader(TimelineLayout l, PropLocation loc, Row row, float x, float top, int middleX,
            float buttonSize, float spacingX, int cursorTicks, ImDrawList dl) {
        PropDefinition p = loc.prop();
        ClientSceneController scene = ctl.scene();
        boolean hiddenHere = scene != null && scene.isSharedPropHidden(p.id);
        Integer colour = ctl.trackColour(p);
        String loadError = scene == null ? null : scene.getPropLoadError(p.id);
        // UX #15: the track colour is a crisp swatch bar next to the chevron, never the name colour
        dl.addRectFilled(x + 1f, top - 3f, x + 5f, top + buttonSize + 3f,
                colour != null ? abgr(colour, 0xFF) : 0x50FFFFFF);
        // chevron: vector triangle (the font has no U+25B8 / U+25BE glyphs)
        float cx0 = x + 8f;
        ImGui.setCursorScreenPos(cx0, top);
        if (ImGui.invisibleButton("##Collapse", buttonSize, buttonSize)) {
            ctl.toggleCollapsed(p.id);
        }
        drawChevron(dl, cx0 + buttonSize * 0.5f, top + buttonSize * 0.5f, buttonSize * 0.3f, p.collapsed,
                ImGui.isItemHovered() ? 0xFFFFFFFF : 0xFFC0C0C0);

        float bx = x + middleX - (buttonSize + spacingX) * 3f;
        float nameX = cx0 + buttonSize + spacingX * 0.5f;
        float nameW = Math.max(1f, bx - spacingX - nameX);
        ImGui.setCursorScreenPos(nameX, top);
        if (p.id.equals(renamingId)) {
            renderRenameField(p, nameW);
        } else {
            ImGui.invisibleButton("##Name", nameW, buttonSize);
            boolean hovered = ImGui.isItemHovered();
            if (ImGui.isItemClicked(0)) {
                ctl.select(p.id);
                if (ImGui.isMouseDoubleClicked(0)) {
                    startRename(p);
                }
            }
            if (ImGui.isItemClicked(1)) {
                ctl.select(p.id);
                trackPopupId = p.id;
                openTrackPopup = true;
            }
            if (hovered) {
                ImGui.setTooltip((loadError != null ? "[!] Model failed to load:\n" + loadError + "\n\n" : "")
                        + p.assetPath + (loc.sceneName() == null ? "\nScope: Per-Replay"
                        : "\nScope: Shared Scene '" + loc.sceneName() + "' (cross-replay)")
                        + "\nClick: select + gizmo, double-click: rename, right-click: options");
            }
            String label = (loadError != null ? "[!] " : ICON_CUBE + " ") + EditorUiController.displayName(p)
                    + (loc.sceneName() == null ? "" : " [Shared: " + loc.sceneName() + "]")
                    + (hiddenHere ? " (hidden here)" : "");
            int textCol = loadError != null ? 0xFF5A5AFF : 0xFFF0F0F0; // ABGR red / light grey
            dl.pushClipRect(nameX, top - 2f, nameX + nameW, top + buttonSize + 2f, true);
            dl.addText(nameX, top, textCol, label);
            dl.popClipRect();
        }

        // right-aligned native-style icon buttons
        ImGui.setCursorScreenPos(bx, top);
        if (ImGui.invisibleButton("##OpenProps", buttonSize, buttonSize)) {
            ctl.select(p.id);
            panels.openProperties();
        }
        iconTooltip("3D Object Properties");
        dl.addText(bx - 2f, top, -1, ICON_TUNE);
        bx += buttonSize + spacingX;
        ImGui.setCursorScreenPos(bx, top);
        boolean shown = p.visible && !hiddenHere;
        if (ImGui.invisibleButton("##ToggleEnabled", buttonSize, buttonSize)) {
            if (hiddenHere) {
                ctl.setHiddenInReplay(p.id, false);
            } else {
                ctl.toggleVisible(p.id);
            }
        }
        iconTooltip(shown ? "Hide object" : "Show object");
        dl.addText(bx - 2f, top, -1, shown ? ICON_EYE : ICON_EYE_OFF);
        bx += buttonSize + spacingX;
        ImGui.setCursorScreenPos(bx, top);
        if (ImGui.invisibleButton("##Add", buttonSize, buttonSize)) {
            ctl.select(p.id);
            ctl.addKeyAtRow(row, cursorTicks);
        }
        iconTooltip("Add Transform keyframe at the cursor (tick " + cursorTicks + ")");
        dl.addText(bx - 2f, top, -1, ICON_ADD);
    }

    private void renderSubHeader(PropLocation loc, Row row, float x, float top, int middleX, float buttonSize,
            float spacingX, int cursorTicks, ImDrawList dl) {
        PropDefinition p = loc.prop();
        float indent = x + 8f + buttonSize + spacingX * 0.5f + 8f;
        float bx = x + middleX - (buttonSize + spacingX);
        if (row.kind() == RowKind.ADD_BONE) {
            ImGui.setCursorScreenPos(indent, top - 2f);
            ImGui.setNextItemWidth(Math.max(40f, bx - indent + buttonSize));
            if (ImGui.beginCombo("##AddBone", "+ Bone...")) {
                try {
                    List<String> shown = TimelineTrackModel.boneRows(p, EditorUiController.boneNames(ctl.assetOf(p.id)));
                    for (String b : EditorUiController.boneNames(ctl.assetOf(p.id))) {
                        if (!shown.contains(b) && ImGui.selectable(b)) {
                            ctl.setBoneKeyframe(p.id, b, cursorTicks, ctl.boneEulerAt(p.id, b, cursorTicks),
                                    InterpolationMode.LINEAR);
                        }
                    }
                } finally {
                    ImGui.endCombo();
                }
            }
            return;
        }
        float w = Math.max(1f, bx - spacingX - indent);
        ImGui.setCursorScreenPos(indent, top);
        ImGui.invisibleButton("##Label", w, buttonSize);
        if (ImGui.isItemClicked(0) || ImGui.isItemClicked(1)) {
            ctl.select(p.id);
        }
        dl.pushClipRect(indent, top - 2f, indent + w, top + buttonSize + 2f, true);
        dl.addText(indent, top, 0xFFD8D8D8, TimelineTrackModel.label(row, null));
        dl.popClipRect();
        ImGui.setCursorScreenPos(bx, top);
        if (ImGui.invisibleButton("##Add", buttonSize, buttonSize)) {
            ctl.select(p.id);
            ctl.addKeyAtRow(row, cursorTicks);
        }
        iconTooltip("Add " + TimelineTrackModel.label(row, null) + " keyframe at the cursor (tick " + cursorTicks + ")");
        dl.addText(bx - 2f, top, -1, ICON_ADD);
    }

    private static void iconTooltip(String text) {
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(text);
        }
    }

    static void drawChevron(ImDrawList dl, float cx, float cy, float s, boolean collapsed, int col) {
        if (collapsed) { // pointing right
            dl.addTriangleFilled(cx - s * 0.6f, cy - s, cx - s * 0.6f, cy + s, cx + s, cy, col);
        } else { // pointing down
            dl.addTriangleFilled(cx - s, cy - s * 0.6f, cx + s, cy - s * 0.6f, cx, cy + s, col);
        }
    }

    private void startRename(PropDefinition p) {
        renamingId = p.id;
        renameFocus = true;
        renameBuf.set(EditorUiController.displayName(p));
    }

    private void renderRenameField(PropDefinition p, float width) {
        if (renameFocus) {
            ImGui.setKeyboardFocusHere();
            renameFocus = false;
        }
        ImGui.setNextItemWidth(width);
        boolean enter = ImGui.inputText("##Rename", renameBuf,
                ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.AutoSelectAll);
        if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
            renamingId = null;
            return;
        }
        if (enter || ImGui.isItemDeactivated()) {
            ctl.rename(p.id, renameBuf.get());
            renamingId = null;
        }
    }

    // ------------------------------------------------------------------ track popup

    private void renderTrackPopup(TimelineLayout l) {
        if (openTrackPopup) {
            openTrackPopup = false;
            ImGui.openPopup(TRACK_POPUP);
        }
        if (!ImGui.beginPopup(TRACK_POPUP)) {
            return;
        }
        try {
            ClientSceneController scene = ctl.scene();
            PropLocation loc = scene == null || trackPopupId == null ? null : scene.findProp(trackPopupId);
            if (loc == null) {
                ImGui.closeCurrentPopup();
                return;
            }
            PropDefinition p = loc.prop();
            PropMenus menus = panels.menus();
            menus.renderHeader(loc);
            menus.renderUndoRedo();
            ImGui.separator();
            menus.renderCameraMenu(p.id);
            menus.renderTransformMenu(p.id);
            menus.renderKeyframesMenu(p.id);
            menus.renderAnimationMenu(p.id);
            menus.renderScopeMenu(loc);
            ImGui.separator();
            if (ImGui.menuItem("Rename (inline)")) {
                startRename(p);
            }
            if (ImGui.beginMenu("Set Track Colour")) {
                try {
                    Integer current = ctl.trackColour(p);
                    int rgb = current == null ? 0xFFFFFF : current;
                    float[] c = {((rgb >> 16) & 0xFF) / 255f, ((rgb >> 8) & 0xFF) / 255f, (rgb & 0xFF) / 255f};
                    boolean changed = ImGui.colorPicker3("##TrackColour", c);
                    activate(p.id, "Change Track Colour"); // replay: on the prop; shared: per-replay override
                    if (changed) {
                        int v = (Math.round(c[0] * 255f) << 16) | (Math.round(c[1] * 255f) << 8) | Math.round(c[2] * 255f);
                        ctl.applyTrackColour(p.id, v);
                    }
                    if (ImGui.menuItem("Reset to default")) {
                        ctl.setTrackColour(p.id, null);
                    }
                } finally {
                    ImGui.endMenu();
                }
            }
            if (ImGui.menuItem("Clear Keyframes", "", false, !p.transformKeyframes.isEmpty()
                    || !p.visibilityKeyframes.isEmpty() || !p.nodeRotationTracks.isEmpty())) {
                ctl.clearKeyframes(p.id);
            }
            ImGui.separator();
            menus.renderBottom(loc);
        } finally {
            ImGui.endPopup();
        }
    }

    // ------------------------------------------------------------------ keyframes

    /** Shift-drag snap candidate (anchor tick + raw delta), or -1 when not dragging with Shift. */
    int snapCandidate(TimelineLayout l) {
        if (!ctl.isKeyDragging() || !(ImGui.isKeyDown(ImGuiKey.LeftShift) || ImGui.isKeyDown(ImGuiKey.RightShift))) {
            return -1;
        }
        return Math.max(0, grabAnchorTick + l.deltaXToTicks(l.mouseX - grabStartMouseX));
    }

    void renderKeys(TimelineLayout l, float x, float contentY, int totalTicks, int vanillaSnap) {
        l.totalTicks = totalTicks;
        updateDrag(l, totalTicks, vanillaSnap);
        List<Row> rs = rows();
        if (rs.isEmpty()) {
            return;
        }
        float lh = lineHeight();
        float s = l.keyframeSize;
        ImDrawList dl = ImGui.getWindowDrawList();
        ClientSceneController scene = ctl.scene();
        Set<KeyRef> sel = ctl.selectedKeys();
        for (int i = 0; i < rs.size(); i++) {
            Row row = rs.get(i);
            PropLocation loc = scene == null ? null : scene.findProp(row.propId());
            if (loc == null) {
                continue;
            }
            PropDefinition p = loc.prop();
            int global = l.vanillaTracks + i;
            float rowTop = contentY + 2f + global * lh;
            Integer rowColour = row.kind() == RowKind.PROP ? ctl.trackColour(p) : null;
            if (rowColour != null) {
                dl.addRectFilled(x + l.middleX + 1f, rowTop, x + l.width, rowTop + lh, abgr(rowColour, 0x28));
            }
            boolean enabled = p.visible && !scene.isSharedPropHidden(p.id);
            float midY = TimelineLayout.rowMidY(global, contentY, lh);
            for (RowKey k : TimelineTrackModel.keysOf(row, p)) {
                float midX = x + l.tickToX(k.tick());
                boolean selected = TimelineTrackModel.isSelected(k, sel);
                int col = selected ? (enabled ? KEY_SELECTED : KEY_SELECTED_DISABLED)
                        : (enabled ? KEY_COLOUR : KEY_COLOUR_DISABLED);
                drawKey(dl, midX, midY, s, k.interpolation(), col);
            }
        }
    }

    /**
     * Exact geometry of Flashback 0.43.3 {@code Keyframe.drawOnTimeline} ({@code javap -c}, size {@code s},
     * {@code h = (int) s / 5}): SMOOTH circle, LINEAR diamond, HOLD square, EASE_IN = left notch + square
     * core + right point, EASE_OUT = left point + square core + right notch, EASE_IN_OUT = notches on both sides.
     */
    static void drawKey(ImDrawList dl, float midX, float midY, float s, InterpolationMode mode, int col) {
        InterpolationMode m = mode == null ? InterpolationMode.LINEAR : mode;
        float h = ((int) s) / 5;
        switch (m) {
            case SMOOTH -> dl.addCircleFilled(midX, midY, s, col);
            case LINEAR -> {
                dl.addTriangleFilled(midX - s, midY, midX, midY - s, midX, midY + s, col);
                dl.addTriangleFilled(midX + s, midY, midX, midY + s, midX, midY - s, col);
            }
            case EASE_IN -> {
                dl.addTriangleFilled(midX - s, midY - s, midX - h, midY - s, midX - h, midY, col);
                dl.addTriangleFilled(midX - s, midY + s, midX - h, midY, midX - h, midY + s, col);
                dl.addTriangleFilled(midX + s, midY, midX + h, midY + s, midX + h, midY - s, col);
                dl.addRectFilled(midX - h, midY - s, midX + h, midY + s, col);
            }
            case EASE_OUT -> {
                dl.addTriangleFilled(midX - s, midY, midX - h, midY - s, midX - h, midY + s, col);
                dl.addTriangleFilled(midX + s, midY - s, midX + h, midY, midX + h, midY - s, col);
                dl.addTriangleFilled(midX + s, midY + s, midX + h, midY + s, midX + h, midY, col);
                dl.addRectFilled(midX - h, midY - s, midX + h, midY + s, col);
            }
            case EASE_IN_OUT -> {
                dl.addTriangleFilled(midX - s, midY - s, midX - h, midY - s, midX - h, midY, col);
                dl.addTriangleFilled(midX - s, midY + s, midX - h, midY, midX - h, midY + s, col);
                dl.addTriangleFilled(midX + s, midY - s, midX + h, midY, midX + h, midY - s, col);
                dl.addTriangleFilled(midX + s, midY + s, midX + h, midY + s, midX + h, midY, col);
                dl.addRectFilled(midX - h, midY - s, midX + h, midY + s, col);
            }
            case STEP -> dl.addRectFilled(midX - s, midY - s, midX + s, midY + s, col);
        }
    }

    private void updateDrag(TimelineLayout l, int totalTicks, int vanillaSnap) {
        if (!ctl.isKeyDragging()) {
            return;
        }
        if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
            ctl.cancelKeyDrag();
            return;
        }
        if (!ImGui.isMouseDown(0)) {
            ctl.endKeyDrag(); // single auto-save flush on release
            return;
        }
        int delta = l.deltaXToTicks(l.mouseX - grabStartMouseX);
        int candidate = snapCandidate(l);
        if (candidate >= 0) {
            int snapped = snapTick(l, candidate, vanillaSnap);
            if (snapped >= 0) {
                delta = snapped - grabAnchorTick;
            }
        }
        ctl.updateKeyDrag(delta, Math.max(0, totalTicks));
    }

    /** Closest of Flashback's snap tick and our own (non-dragged) key ticks within ~2 keyframe widths. */
    private int snapTick(TimelineLayout l, int candidate, int vanillaSnap) {
        int range = Math.max(1, l.deltaXToTicks(l.keyframeSize * 2f));
        int best = vanillaSnap;
        int bestDist = vanillaSnap >= 0 ? Math.abs(vanillaSnap - candidate) : Integer.MAX_VALUE;
        Set<KeyRef> dragged = ctl.selectedKeys();
        ClientSceneController scene = ctl.scene();
        if (scene == null) {
            return best;
        }
        for (PropLocation loc : scene.listEditableProps()) {
            for (KeyRef r : TimelineTrackModel.allKeys(loc.prop())) {
                if (dragged.contains(r)) {
                    continue;
                }
                int d = Math.abs(r.tick() - candidate);
                if (d <= range && d < bestDist) {
                    best = r.tick();
                    bestDist = d;
                }
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ input

    /** {@code handleClick} head: true cancels Flashback's handling. */
    boolean click(TimelineLayout l, ReplayServer server, int totalTicks, float contentY) {
        l.totalTicks = totalTicks;
        boolean left = ImGui.isMouseClicked(0);
        boolean right = ImGui.isMouseClicked(1);
        if ((!left && !right) || !l.mouseInLanes()) {
            return false;
        }
        boolean ctrl = ReplayUI.isCtrlOrCmdDown();
        float lh = lineHeight();
        int global = Math.max(0, TimelineLayout.rowAt(l.mouseY, contentY, lh));
        List<Row> rs = rows();
        int gi = global - l.vanillaTracks;
        if (gi < 0 || gi >= rs.size()) {
            if (!ctrl) {
                ctl.clearKeySelection();
            }
            return false;
        }
        Row row = rs.get(gi);
        PropDefinition p = ctl.prop(row.propId());
        if (p == null) {
            return false;
        }
        RowKey hit = null;
        float bestDx = Float.MAX_VALUE;
        for (RowKey k : TimelineTrackModel.keysOf(row, p)) {
            float dx = Math.abs(l.mouseX - (l.x + l.tickToX(k.tick())));
            if (dx <= l.keyframeSize && dx < bestDx) {
                hit = k;
                bestDx = dx;
            }
        }
        if (left) {
            if (hit == null) {
                if (!ctrl) {
                    ctl.clearKeySelection();
                }
                ctl.select(row.propId());
                return false; // Flashback starts its native box selection (dragSelectOrigin)
            }
            ctl.clickKeys(hit.refs(), ctrl);
            if (ImGui.isMouseDoubleClicked(0)) {
                if (server != null) {
                    server.jumpToTick = Math.max(0, hit.tick());
                }
            } else if (!ctrl && TimelineTrackModel.isSelected(hit, ctl.selectedKeys())) {
                grabStartMouseX = l.mouseX;
                grabAnchorTick = hit.tick();
                ctl.beginKeyDrag();
            }
            return true;
        }
        // right button
        if (hit != null) {
            if (!TimelineTrackModel.isSelected(hit, ctl.selectedKeys())) {
                ctl.clickKeys(hit.refs(), false);
            }
            openKeyPopup(hit.refs());
            return true;
        }
        if (row.hasKeys()) {
            // UX #9: no silent key insertion on a stray right-click; offer a small native popup instead
            ctl.select(row.propId());
            lanePopupRow = row;
            lanePopupTick = Math.min(Math.max(0, l.screenXToTick(l.mouseX)), Math.max(0, totalTicks));
            openLanePopup = true;
            return true;
        }
        return false;
    }

    private void openKeyPopup(List<KeyRef> refs) {
        keyPopupRefs = List.copyOf(refs);
        keyPopupTick.set(refs.get(0).tick());
        keyPopupAnchorFor = null;
        openKeyPopup = true;
    }

    /** {@code releaseGrabbed} head (before Flashback clears {@code dragSelectOrigin}). */
    void release(TimelineLayout l, int totalTicks, float contentY) {
        l.totalTicks = totalTicks;
        if (ctl.isKeyDragging()) {
            ctl.endKeyDrag();
        }
        if (Float.isNaN(l.dragSelectX) || Float.isNaN(l.dragSelectY)) {
            return;
        }
        List<Row> rs = rows();
        if (rs.isEmpty()) {
            return;
        }
        float lh = lineHeight();
        float y0 = Math.min(l.dragSelectY, l.mouseY);
        float y1 = Math.max(l.dragSelectY, l.mouseY);
        float x0 = Math.min(l.dragSelectX, l.mouseX);
        float x1 = Math.max(l.dragSelectX, l.mouseX);
        int r0 = TimelineLayout.rowAt(y0, contentY, lh) - l.vanillaTracks;
        int r1 = TimelineLayout.rowAt(y1, contentY, lh) - l.vanillaTracks;
        if (r1 < 0 || r0 >= rs.size()) {
            return;
        }
        int t0 = (int) Math.ceil(l.screenXToTickF(x0));
        int t1 = (int) Math.floor(l.screenXToTickF(x1));
        if (t1 < t0) {
            return;
        }
        List<KeyRef> boxed = TimelineTrackModel.keysInBox(rs, ctl::prop, r0, r1, t0, t1);
        ctl.boxSelect(boxed);
    }

    /**
     * {@code handleKeyPresses} head (only runs when Flashback processes input: no popup, no text field).
     * Delete / Backspace removes selected glTF keys; Ctrl+C copies them; Ctrl+V pastes our clipboard at
     * the playhead when it is the most recent copy. True cancels Flashback's key handling this frame.
     */
    boolean keyPresses(boolean vanillaSelectionEmpty, int cursorTick, int totalTicks) {
        if (ImGui.getIO().getWantTextInput()) {
            return false;
        }
        if (FlashbackKeybinds.pressed("COPY")) {
            if (ctl.hasSelectedKeys()) {
                int n = ctl.copySelectedKeys();
                if (n > 0) {
                    ReplayUI.setInfoOverlayShort("Copied " + n + " glTF keyframe(s)");
                }
                return vanillaSelectionEmpty;
            }
            ctl.markFlashbackClipboard(); // Flashback copies its own keys: Ctrl+V is Flashback's again
            return false;
        }
        if (FlashbackKeybinds.pressed("PASTE") && ctl.isKeyClipboardActive()) {
            int n = ctl.pasteKeys(Math.max(0, cursorTick), Math.max(0, totalTicks), null);
            if (n > 0) {
                ReplayUI.setInfoOverlayShort("Pasted " + n + " glTF keyframe(s) at tick " + cursorTick);
            }
            return true;
        }
        if (!ctl.hasSelectedKeys()) {
            return false;
        }
        if (ImGui.isKeyPressed(ImGuiKey.Delete) || ImGui.isKeyPressed(ImGuiKey.Backspace)) {
            ctl.deleteSelectedKeys();
            return vanillaSelectionEmpty;
        }
        return false;
    }

    // ------------------------------------------------------------------ keyframe popup

    void renderPopups(TimelineLayout l, ReplayServer server) {
        renderLanePopup(l);
        if (openKeyPopup) {
            openKeyPopup = false;
            ImGui.openPopup(KEY_POPUP);
        }
        if (!ImGui.beginPopup(KEY_POPUP)) {
            return;
        }
        try {
            renderKeyPopup(l, server);
        } finally {
            ImGui.endPopup();
        }
    }

    private void renderLanePopup(TimelineLayout l) {
        if (openLanePopup) {
            openLanePopup = false;
            ImGui.openPopup(LANE_POPUP);
        }
        if (!ImGui.beginPopup(LANE_POPUP)) {
            return;
        }
        try {
            Row row = lanePopupRow;
            if (row == null || ctl.prop(row.propId()) == null) {
                ImGui.closeCurrentPopup();
                return;
            }
            int tick = lanePopupTick;
            ImGui.textDisabled(TimelineTrackModel.label(row, EditorUiController.displayName(ctl.prop(row.propId()))));
            ImGui.separator();
            String what = row.kind() == RowKind.PROP ? "Keyframe" : TimelineTrackModel.label(row, null) + " Keyframe";
            if (ImGui.menuItem("+ Add " + what + " at Tick " + tick)) {
                ctl.addKeyAtRow(row, tick);
            }
            int n = ctl.keyClipboardSize();
            if (ImGui.menuItem("Paste Keyframe(s) at Tick " + tick, "Ctrl+V", false, n > 0)) {
                ctl.pasteKeys(tick, Math.max(0, l.totalTicks), row.propId());
            }
            if (n > 0) {
                PropMenus.tooltip(n + " copied glTF keyframe(s)");
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private void renderKeyPopup(TimelineLayout l, ReplayServer server) {
        List<KeyRef> refs = new ArrayList<>();
        for (KeyRef r : keyPopupRefs) {
            PropDefinition p = ctl.prop(r.propId());
            if (p != null && TimelineTrackModel.interpolationOf(p, r) != null) {
                refs.add(r);
            }
        }
        if (refs.isEmpty()) {
            ImGui.closeCurrentPopup();
            return;
        }
        KeyRef first = refs.get(0);
        PropDefinition p = ctl.prop(first.propId());
        int tick = first.tick();
        ImGui.textDisabled(refs.size() == 1 ? describe(first) + " @ tick " + tick
                : refs.size() + " keyframes of " + EditorUiController.displayName(p) + " @ tick " + tick);
        ImGui.separator();

        ImGui.setNextItemWidth(120);
        ImGui.inputInt("Tick", keyPopupTick, 0, 0);
        if (ImGui.isItemDeactivatedAfterEdit() && keyPopupTick.get() != tick) {
            int total = Math.max(0, l.totalTicks);
            int target = Math.max(0, Math.min(total, keyPopupTick.get()));
            ctl.setKeysTick(refs, target, total);
            List<KeyRef> moved = new ArrayList<>();
            for (KeyRef r : refs) {
                moved.add(r.withTick(target));
            }
            keyPopupRefs = moved;
            keyPopupAnchorFor = null;
            return;
        }
        ImGui.sameLine();
        if (ImGui.button("Jump") && server != null) {
            server.jumpToTick = tick;
        }

        boolean interpolable = refs.stream().anyMatch(r -> r.channel() != Channel.VISIBILITY);
        if (interpolable) {
            InterpolationMode cur = TimelineTrackModel.interpolationOf(p,
                    refs.stream().filter(r -> r.channel() != Channel.VISIBILITY).findFirst().orElse(first));
            ImInt sel = new ImInt(cur == null ? 1 : cur.ordinal());
            ImGui.setNextItemWidth(160);
            if (ImGui.combo("Interpolation", sel, INTERPS)) {
                ctl.setKeysInterpolation(refs, InterpolationMode.values()[sel.get()]);
            }
        }
        if (refs.size() == 1) {
            renderValueEditor(first);
        }
        ImGui.separator();
        if (ImGui.button("Copy")) {
            int n = ctl.copyKeys(refs);
            ReplayUI.setInfoOverlayShort("Copied " + n + " glTF keyframe(s)");
            ImGui.closeCurrentPopup();
        }
        ImGui.sameLine();
        ImGui.beginDisabled(!ctl.hasKeyClipboard());
        try {
            if (ImGui.button("Paste at Playhead")) {
                ctl.pasteKeys(LiveEditorContext.cursorTick(), Math.max(0, l.totalTicks), first.propId());
                ImGui.closeCurrentPopup();
            }
        } finally {
            ImGui.endDisabled();
        }
        ImGui.sameLine();
        if (ImGui.button(refs.size() == 1 ? "Delete" : "Delete " + refs.size() + " keyframes")) {
            ctl.deleteKeys(refs);
            ImGui.closeCurrentPopup();
        }
    }

    private static String describe(KeyRef r) {
        return switch (r.channel()) {
            case TRANSFORM -> "Transform keyframe";
            case VISIBILITY -> "Visibility keyframe";
            case BONE -> "Bone '" + r.bone() + "' keyframe";
        };
    }

    private void renderValueEditor(KeyRef r) {
        String id = r.propId();
        switch (r.channel()) {
            case TRANSFORM -> {
                TransformKeyframe k = ctl.transformKeyAt(id, r.tick());
                if (k == null) {
                    return;
                }
                String key = id + "@" + r.tick();
                if (!key.equals(keyPopupAnchorFor)) {
                    keyPopupAnchorFor = key;
                    keyPopupAnchor.set(Math.floor(k.position().x), Math.floor(k.position().y), Math.floor(k.position().z));
                }
                float[] rel = {(float) (k.position().x - keyPopupAnchor.x), (float) (k.position().y - keyPopupAnchor.y),
                        (float) (k.position().z - keyPopupAnchor.z)};
                boolean changed = ImGui.dragFloat3("Position (rel. " + (long) keyPopupAnchor.x + " "
                        + (long) keyPopupAnchor.y + " " + (long) keyPopupAnchor.z + ")", rel, 0.01f);
                activate(id, "Edit Keyframe");
                Vector3d pos = new Vector3d(keyPopupAnchor.x + rel[0], keyPopupAnchor.y + rel[1], keyPopupAnchor.z + rel[2]);
                Quaternionf rot = new Quaternionf(k.rotation());
                float[] euler = ctl.eulerDegrees("key:" + key, rot).clone();
                boolean rotChanged = ImGui.dragFloat3("Rotation XYZ (deg)", euler, 0.5f);
                activate(id, "Edit Keyframe");
                if (rotChanged) {
                    rot.set(ctl.setEulerDegrees("key:" + key, euler));
                }
                float[] sc = {k.scale().x, k.scale().y, k.scale().z};
                boolean scChanged = ImGui.dragFloat3("Scale", sc, 0.01f);
                activate(id, "Edit Keyframe");
                if (changed || rotChanged || scChanged) {
                    ctl.setTransformKeyValue(id, r.tick(), pos, rot, new Vector3f(sc[0], sc[1], sc[2]));
                }
            }
            case VISIBILITY -> {
                Boolean v = ctl.visibilityKeyAt(id, r.tick());
                if (v != null && ImGui.checkbox("Visible", v)) {
                    ctl.setVisibilityKeyframe(id, r.tick(), !v);
                }
            }
            case BONE -> {
                Vector3f e = ctl.boneEulerAt(id, r.bone(), r.tick());
                float[] v = {e.x, e.y, e.z};
                boolean changed = ImGui.dragFloat3("Bone rotation (deg)", v, 0.5f);
                activate(id, "Edit Keyframe");
                if (changed) {
                    ctl.setBoneKeyframe(id, r.bone(), r.tick(), new Vector3f(v[0], v[1], v[2]), null);
                }
            }
        }
    }

    /** Ids of rows currently shown (diagnostics). */
    Set<String> visiblePropIds() {
        Set<String> out = new LinkedHashSet<>();
        for (Row r : rows()) {
            out.add(r.propId());
        }
        return out;
    }
}
