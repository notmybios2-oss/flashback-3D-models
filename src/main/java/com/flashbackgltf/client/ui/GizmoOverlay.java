package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.ClientSceneController.PropLocation;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.moulberry.flashback.editor.ui.ReplayUI;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.extension.imguizmo.ImGuizmo;
import imgui.moulberry90.extension.imguizmo.flag.Mode;
import imgui.moulberry90.extension.imguizmo.flag.Operation;
import imgui.moulberry90.flag.ImGuiKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Viewport side of the editor, split over three {@code ReplayUI.drawOverlayInternal()} hooks:
 * <ol>
 *   <li><b>Hook A</b> ({@link #beginFrame()}): {@code ImGuizmo.beginFrame()} right after
 *       {@code ImGui.newFrame()}, outside any window.</li>
 *   <li><b>Hook B</b> ({@link #renderInMain}): inside the {@code "Main"} window before
 *       {@code handleBasicInputs()}: selection outline, gizmo and placement preview on Main's own draw
 *       list (clipped to the game frame) so floating windows, menus and popups occlude them.</li>
 *   <li><b>Hook C</b> ({@link #handleViewportInput}): head of {@code handleBasicInputs()}; consumes
 *       gizmo clicks, click-to-place and 3D prop picks before Flashback grabs the camera.</li>
 * </ol>
 */
final class GizmoOverlay {

    private static final int OUTLINE_COLOUR = colour(255, 210, 60, 200);
    private static final int OUTLINE_HIDDEN_COLOUR = colour(160, 160, 160, 140);
    private static final int PREVIEW_COLOUR = colour(80, 220, 255, 230);
    private static final int AUTO_KEY_COLOUR = colour(255, 140, 90, 230);
    /** {@code ImGuiPopupFlags_AnyPopupId | ImGuiPopupFlags_AnyPopupLevel}. */
    static final int ANY_POPUP = 3072;

    private final EditorUiController ctl;
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f proj = new Matrix4f();
    private final Matrix4f viewProj = new Matrix4f();
    private final float[] viewArr = new float[16];
    private final float[] projArr = new float[16];
    private final float[] modelArr = new float[16];
    private final float[] before = new float[16];
    private final float[] delta = new float[16];

    /** True when the gizmo was submitted this frame (ImGuizmo.isOver/isUsing are meaningful). */
    private boolean gizmoActiveThisFrame;
    private boolean viewportHovered;
    /** Mouse over / dragging the gizmo this frame (published to the GLFW key routing snapshot). */
    private boolean mouseCaptured;
    private boolean openViewportPopup;

    GizmoOverlay(EditorUiController ctl) {
        this.ctl = ctl;
    }

    /** Dear ImGui IM_COL32 packing (ABGR). */
    static int colour(int r, int g, int b, int a) {
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    boolean viewportHovered() {
        return viewportHovered;
    }

    /** {@code ImGuizmo.isOver() || isUsing()} as sampled while the gizmo was submitted this frame. */
    boolean mouseCaptured() {
        return mouseCaptured;
    }

    /** Consumes the "open the viewport context popup" request raised by a right-click pick. */
    boolean takeOpenViewportPopup() {
        boolean b = openViewportPopup;
        openViewportPopup = false;
        return b;
    }

    // ------------------------------------------------------------------ Hook A

    void beginFrame() {
        gizmoActiveThisFrame = false;
        viewportHovered = false;
        mouseCaptured = false;
        ImGuizmo.setImGuiContext(ImGui.getCurrentContext());
        ImGuizmo.beginFrame();
    }

    // ------------------------------------------------------------------ Hook B

    void renderInMain(boolean popupOpenLastFrame) {
        gizmoActiveThisFrame = false;
        if (ReplayUI.lastViewQuaternion == null || ReplayUI.lastProjectionMatrix == null
                || ReplayUI.frameWidth <= 0 || ReplayUI.frameHeight <= 0) {
            return;
        }
        GizmoMath.Rect rect = LiveEditorContext.viewportRect();
        float mx = ImGui.getIO().getMousePosX();
        float my = ImGui.getIO().getMousePosY();
        Minecraft mc = Minecraft.getInstance();
        viewportHovered = ImGui.isWindowHovered() && my > ImGui.getWindowPosY() && rect.contains(mx, my)
                && mc.screen == null;
        boolean canInteract = viewportHovered && !ReplayUI.isMovingCamera() && !popupOpenLastFrame
                && !ImGui.isPopupOpen("", ANY_POPUP);

        Vec3 cam = LiveEditorContext.cameraPosition();
        GizmoMath.viewMatrix(ReplayUI.lastViewQuaternion, view);
        proj.set(ReplayUI.lastProjectionMatrix);
        proj.mul(view, viewProj);
        ImDrawList draw = ImGui.getWindowDrawList();
        draw.pushClipRect(rect.x(), rect.y(), rect.x() + rect.w(), rect.y() + rect.h(), true);
        try {
            if (ctl.placement() != null) {
                renderPlacement(draw, rect, cam, mx, my, canInteract);
                return;
            }
            ClientSceneController scene = ctl.scene();
            String id = ctl.selectedId();
            if (scene == null || id == null) {
                if (ctl.isDragging()) {
                    ctl.endDrag();
                }
                return;
            }
            if (ctl.showSelectionBox()) {
                renderOutline(scene, id, draw, rect, cam);
            }
            renderGizmo(id, draw, rect, cam, canInteract);
            // UX #11: make implicit keying visible right where the edit happens
            if (ctl.autoKeyActiveFor(id)) {
                draw.addText(rect.x() + 8, rect.y() + 8, AUTO_KEY_COLOUR,
                        "AUTO-KEY: edits key tick " + LiveEditorContext.cursorTick());
            }
        } finally {
            draw.popClipRect();
        }
    }

    private void renderOutline(ClientSceneController scene, String id, ImDrawList draw, GizmoMath.Rect rect, Vec3 cam) {
        PosedInstance posed = scene.getPosedProp(id);
        if (posed == null) {
            return;
        }
        Bounds3f b = posed.modelBounds();
        if (b.isEmpty()) {
            return;
        }
        Matrix4f model = posed.worldMatrixRelativeTo(cam.x, cam.y, cam.z, new Matrix4f());
        float[] corners = GizmoMath.boxCorners(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ());
        Vector3f v = new Vector3f();
        for (int i = 0; i < 8; i++) {
            model.transformPosition(v.set(corners[i * 3], corners[i * 3 + 1], corners[i * 3 + 2]));
            corners[i * 3] = v.x;
            corners[i * 3 + 1] = v.y;
            corners[i * 3 + 2] = v.z;
        }
        int col = posed.visible() ? OUTLINE_COLOUR : OUTLINE_HIDDEN_COLOUR;
        float[] seg = new float[4];
        int[] e = GizmoMath.BOX_EDGES;
        for (int i = 0; i < e.length; i += 2) {
            int a = e[i] * 3;
            int c = e[i + 1] * 3;
            if (GizmoMath.projectSegment(viewProj, rect, corners[a], corners[a + 1], corners[a + 2],
                    corners[c], corners[c + 1], corners[c + 2], seg)) {
                draw.addLine(seg[0], seg[1], seg[2], seg[3], col, 1.5f);
            }
        }
    }

    private void renderGizmo(String id, ImDrawList draw, GizmoMath.Rect rect, Vec3 cam, boolean canInteract) {
        Vector3d pos = new Vector3d();
        Quaternionf rot = new Quaternionf();
        Vector3f scale = new Vector3f();
        ctl.currentTransform(id, LiveEditorContext.cursorTick(), pos, rot, scale);
        // M7: the gizmo sits on the pivot (bounds center by default), latched for the whole drag
        Vector3f pivot = ctl.localPivot(id);
        GizmoMath.modelMatrixWithPivot(pos, rot, scale, pivot, cam.x, cam.y, cam.z, modelArr);
        System.arraycopy(modelArr, 0, before, 0, 16);
        view.get(viewArr);
        proj.get(projArr);

        ImGuizmo.setOrthographic(false);
        ImGuizmo.setDrawList(draw);
        ImGuizmo.setRect(rect.x(), rect.y(), rect.w(), rect.h());

        boolean wasDragging = ctl.isDragging() || ctl.isDragCancelled();
        // ImGuizmo itself only checks !isAnyItemHovered(): gate on Main being the hovered window so a
        // click on a floating window above the gizmo never starts a drag; an active drag continues.
        ImGuizmo.enable(canInteract || wasDragging);
        int op = switch (ctl.gizmoOp()) {
            case TRANSLATE -> Operation.TRANSLATE;
            case ROTATE -> Operation.ROTATE;
            case SCALE -> Operation.SCALE;
        };
        int mode = ctl.worldMode() && ctl.gizmoOp() != EditorUiController.GizmoOp.SCALE ? Mode.WORLD : Mode.LOCAL;
        if (ctl.snap() == EditorUiController.SnapMode.OFF) {
            ImGuizmo.manipulate(viewArr, projArr, op, mode, modelArr);
        } else {
            float[] snap = ctl.gizmoSnapValues();
            ImGuizmo.manipulate(viewArr, projArr, op, mode, modelArr, delta, snap);
        }
        gizmoActiveThisFrame = true;
        boolean using = ImGuizmo.isUsing();
        mouseCaptured = using || ImGuizmo.isOver();
        if (using && !wasDragging) {
            ctl.beginDrag();
        }
        if (using) {
            if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
                ctl.cancelDrag();
            } else if (!Arrays.equals(before, modelArr)) {
                Vector3d np = new Vector3d();
                Quaternionf nr = new Quaternionf();
                Vector3f ns = new Vector3f();
                // B7: the scale that built this frame's matrix is the sign reference (negative stays on its axis)
                GizmoMath.decomposeWithPivot(modelArr, cam.x, cam.y, cam.z, pivot, np, nr, ns, scale);
                ctl.applyTransform(id, np, nr, ns, LiveEditorContext.cursorTick());
            }
        } else if (wasDragging) {
            ctl.endDrag(); // single auto-save flush at release
        }
    }

    private String placementBadge(EditorUiController.Placement p) {
        return switch (p.scope()) {
            case THIS_SCENE -> "[Scene: " + ctl.activeSceneName() + "]";
            case ALL_SCENES -> "[All Scenes]";
            case WORLD_PRESET -> "[Preset: " + p.sceneName() + "]";
        };
    }

    private void renderPlacement(ImDrawList draw, GizmoMath.Rect rect, Vec3 cam, float mx, float my, boolean canInteract) {
        if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
            ctl.cancelPlacement();
            return;
        }
        if (canInteract) {
            Vec3 dir = LiveEditorContext.previewRay(mx, my);
            if (dir != null) {
                Vector3d hit = LiveEditorContext.raycastPlacement(dir);
                float rx = (float) (hit.x - cam.x);
                float ry = (float) (hit.y - cam.y);
                float rz = (float) (hit.z - cam.z);
                float[] seg = new float[4];
                float s = 0.5f;
                if (GizmoMath.projectSegment(viewProj, rect, rx - s, ry, rz, rx + s, ry, rz, seg)) {
                    draw.addLine(seg[0], seg[1], seg[2], seg[3], PREVIEW_COLOUR, 2f);
                }
                if (GizmoMath.projectSegment(viewProj, rect, rx, ry, rz - s, rx, ry, rz + s, seg)) {
                    draw.addLine(seg[0], seg[1], seg[2], seg[3], PREVIEW_COLOUR, 2f);
                }
                if (GizmoMath.projectSegment(viewProj, rect, rx, ry, rz, rx, ry + 2 * s, rz, seg)) {
                    draw.addLine(seg[0], seg[1], seg[2], seg[3], PREVIEW_COLOUR, 2f);
                }
                // M7: where the model will land (bottom-center of its bounds on the hit point)
                Bounds3f mb = ctl.placementBounds();
                if (mb != null && !mb.isEmpty()) {
                    Vector3d at = GizmoMath.bottomCenterPlacement(hit, new Quaternionf(), new Vector3f(1f, 1f, 1f), mb,
                            new Vector3d());
                    drawBox(draw, rect, mb, (float) (at.x - cam.x), (float) (at.y - cam.y), (float) (at.z - cam.z),
                            OUTLINE_COLOUR);
                }
            }
        }
        EditorUiController.Placement p = ctl.placement();
        draw.addText(rect.x() + 8, rect.y() + 8, PREVIEW_COLOUR,
                "Click to place " + p.modelPath() + " " + placementBadge(p)
                        + "  (Esc / right-click: cancel)");
    }

    /** Wireframe of model bounds translated by a camera-relative offset (identity rotation, scale 1). */
    private void drawBox(ImDrawList draw, GizmoMath.Rect rect, Bounds3f b, float ox, float oy, float oz, int col) {
        float[] c = GizmoMath.boxCorners(b.minX() + ox, b.minY() + oy, b.minZ() + oz,
                b.maxX() + ox, b.maxY() + oy, b.maxZ() + oz);
        float[] seg = new float[4];
        int[] e = GizmoMath.BOX_EDGES;
        for (int i = 0; i < e.length; i += 2) {
            int a = e[i] * 3;
            int d = e[i + 1] * 3;
            if (GizmoMath.projectSegment(viewProj, rect, c[a], c[a + 1], c[a + 2], c[d], c[d + 1], c[d + 2], seg)) {
                draw.addLine(seg[0], seg[1], seg[2], seg[3], col, 1.5f);
            }
        }
    }

    // ------------------------------------------------------------------ Hook C

    /**
     * Head of {@code ReplayUI.handleBasicInputs()}. Returns true to cancel Flashback's handling
     * (camera grab on button 0, entity popup on button 1).
     *
     * @param lookTarget Flashback's own block / entity look target for right-clicks, else null
     */
    boolean handleViewportInput(EditorPanels panels, HitResult lookTarget) {
        if (gizmoActiveThisFrame && (ImGuizmo.isOver() || ImGuizmo.isUsing())) {
            return true; // gizmo drag must never become a camera grab
        }
        boolean left = ImGui.isMouseClicked(0);
        boolean right = ImGui.isMouseClicked(1);
        if (ctl.placement() != null) {
            if (left) {
                Vec3 dir = ReplayUI.getMouseLookVector();
                ctl.completePlacement(dir == null ? LiveEditorContext.cameraFront() : LiveEditorContext.raycastPlacement(dir));
                return true;
            }
            if (right) {
                ctl.cancelPlacement();
                return true;
            }
            return false;
        }
        if (!left && !right) {
            return false;
        }
        ClientSceneController scene = ctl.scene();
        Vec3 dir = ReplayUI.getMouseLookVector();
        if (scene == null || dir == null || dir.lengthSqr() < 1e-12) {
            return false;
        }
        dir = dir.normalize();
        Vec3 cam = LiveEditorContext.cameraPosition();
        double occluder = LiveEditorContext.blockHitDistance(cam, dir);
        if (right) {
            occluder = Math.min(occluder, LiveEditorContext.hitDistance(lookTarget, cam));
        }
        String hit = GizmoMath.pick(new Vector3d(cam.x, cam.y, cam.z), new Vector3d(dir.x, dir.y, dir.z),
                candidates(scene), occluder);
        if (hit == null) {
            return false; // empty / entity / block click: Flashback's native camera + ###EntityPopup
        }
        ctl.select(hit);
        if (left) {
            if (ImGui.isMouseDoubleClicked(0)) {
                panels.openProperties();
            }
        } else {
            openViewportPopup = true;
        }
        return true;
    }

    /** Visible, evaluated props with their posed world matrices and model bounds. */
    static List<GizmoMath.PickCandidate> candidates(ClientSceneController scene) {
        List<GizmoMath.PickCandidate> out = new ArrayList<>();
        for (PropLocation loc : scene.listEditableProps()) {
            PosedInstance posed = scene.getPosedProp(loc.prop().id);
            if (posed == null || !posed.visible() || Double.isNaN(posed.tick())) {
                continue;
            }
            out.add(new GizmoMath.PickCandidate(loc.prop().id, posed.worldMatrix(new Matrix4d()), posed.modelBounds()));
        }
        return out;
    }
}
