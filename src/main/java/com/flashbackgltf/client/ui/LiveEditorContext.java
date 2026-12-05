package com.flashbackgltf.client.ui;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.editor.ui.windows.TimelineWindow;
import com.moulberry.flashback.keyframe.handler.MinecraftKeyframeHandler;
import com.moulberry.flashback.playback.ReplayServer;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiViewport;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/** Reads live Minecraft / Flashback state for the editor (render thread, inside the ImGui frame). */
final class LiveEditorContext {

    /** Maximum click-to-place ray length in blocks. */
    static final double RAY_LENGTH = 512.0;

    private LiveEditorContext() {
    }

    /** {@link GizmoMath#editorVisible} fed with the live flags. */
    static boolean editorVisible() {
        Minecraft mc = Minecraft.getInstance();
        boolean hideGui = mc == null || mc.options == null || mc.options.hideGui;
        boolean inReplay = Flashback.isInReplay();
        boolean exporting = Flashback.isExporting() || Flashback.EXPORT_JOB != null;
        return GizmoMath.editorVisible(inReplay, exporting, hideGui, inReplay && ReplayUI.isActive());
    }

    /** World position of the render camera. */
    static Vec3 cameraPosition() {
        return Minecraft.getInstance().gameRenderer.getMainCamera().position();
    }

    /**
     * Virtual-screen rectangle of the game viewport: {@code ReplayUI.frameX/Y} are relative to the main
     * viewport (multi-viewport mode subtracts its position), so the main viewport origin is added back.
     */
    static GizmoMath.Rect viewportRect() {
        ImGuiViewport vp = ImGui.getMainViewport();
        return new GizmoMath.Rect(vp.getPosX() + ReplayUI.frameX, vp.getPosY() + ReplayUI.frameY,
                ReplayUI.frameWidth, ReplayUI.frameHeight);
    }

    /**
     * Mouse ray usable before {@code ReplayUI.isFrameHovered} is set (Hook B): built from the mouse
     * position via {@code getForwardsVector} / {@code getMouseLookVectorFromForwards}. Null when unknown.
     */
    static Vec3 previewRay(float mouseX, float mouseY) {
        Vec3 fwd = ReplayUI.getForwardsVector(mouseX, mouseY);
        return fwd == null ? null : ReplayUI.getMouseLookVectorFromForwards(fwd);
    }

    /** Distance from {@code cam} to the first block outline along {@code dir} (+inf when none). */
    static double blockHitDistance(Vec3 cam, Vec3 dir) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || dir == null || dir.lengthSqr() < 1e-12) {
            return Double.POSITIVE_INFINITY;
        }
        Vec3 d = dir.normalize();
        BlockHitResult hit = mc.level.clip(new ClipContext(cam, cam.add(d.scale(RAY_LENGTH)), ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, CollisionContext.empty()));
        if (hit == null || hit.getType() == HitResult.Type.MISS) {
            return Double.POSITIVE_INFINITY;
        }
        return hit.getLocation().distanceTo(cam);
    }

    /** Distance of a vanilla look target (block / entity), +inf for null / miss. */
    static double hitDistance(HitResult hit, Vec3 cam) {
        if (hit == null || hit.getType() == HitResult.Type.MISS) {
            return Double.POSITIVE_INFINITY;
        }
        return hit.getLocation().distanceTo(cam);
    }

    /** {@value GizmoMath#FALLBACK_PLACE_DISTANCE} blocks in front of the camera (view forward). */
    static Vector3d cameraFront() {
        Vec3 cam = cameraPosition();
        Vector3f fwd = new Vector3f(0f, 0f, -1f);
        if (ReplayUI.lastViewQuaternion != null) {
            ReplayUI.lastViewQuaternion.transform(fwd);
        }
        double d = GizmoMath.FALLBACK_PLACE_DISTANCE;
        return new Vector3d(cam.x + fwd.x * d, cam.y + fwd.y * d, cam.z + fwd.z * d);
    }

    /**
     * Live spectator camera pose: eye = {@code getMainCamera().position()}, orientation =
     * {@code ReplayUI.lastViewQuaternion} (a copy of {@code CameraRenderState.orientation}, written by
     * Flashback's {@code mixin.MixinLevelRenderer}; Flashback's {@code MixinCamera} wraps
     * {@code Camera.rotation()} with {@code CameraRotation.modifyViewQuaternion}, so roll override and
     * camera shake are included). Null before the first rendered frame.
     */
    static CameraPose cameraPose() {
        Quaternionf q = ReplayUI.lastViewQuaternion;
        if (q == null) {
            return null;
        }
        Vec3 eye = cameraPosition();
        return CameraPose.of(new Vector3d(eye.x, eye.y, eye.z), q);
    }

    /** Eye position of the spectator camera. */
    static Vector3d cameraEyePosition() {
        Vec3 eye = cameraPosition();
        return new Vector3d(eye.x, eye.y, eye.z);
    }

    /**
     * Teleports the spectator camera so its EYE ends at {@code eye} with the given Minecraft yaw / pitch /
     * roll (degrees), via Flashback's own {@code MinecraftKeyframeHandler.applyCameraPosition} (which takes
     * the player FEET position: {@code feet = eye - (camera.position() - player.position())}). No-op while
     * exporting or without a player. Camera keyframes on Flashback's camera track still win on playback.
     */
    static boolean focusCamera(Vector3d eye, double yawDeg, double pitchDeg, double rollDeg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || Flashback.isExporting() || Flashback.EXPORT_JOB != null) {
            return false;
        }
        Entity player = mc.player;
        Vec3 cam = cameraPosition();
        Vec3 feet = player.position();
        Vector3d target = new Vector3d(eye.x - (cam.x - feet.x), eye.y - (cam.y - feet.y), eye.z - (cam.z - feet.z));
        new MinecraftKeyframeHandler(mc).applyCameraPosition(target, yawDeg, pitchDeg, rollDeg);
        return true;
    }

    /**
     * "Drop to Ground": block raycast straight down from {@code pos + (0, 0.25, 0)} to
     * {@code pos - (0, 128, 0)} (collider shapes, no fluids). Returns the hit Y or NaN on a miss.
     */
    static double raycastGroundBelow(Vector3d pos) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || pos == null) {
            return Double.NaN;
        }
        Vec3 from = new Vec3(pos.x, pos.y + 0.25, pos.z);
        Vec3 to = new Vec3(pos.x, pos.y - 128.0, pos.z);
        BlockHitResult hit = mc.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, CollisionContext.empty()));
        if (hit == null || hit.getType() == HitResult.Type.MISS) {
            return Double.NaN;
        }
        return hit.getLocation().y;
    }

    static int cursorTick() {
        return TimelineWindow.getCursorTick();
    }

    /** Asks the replay server to jump to {@code tick} (same field Flashback's timeline click uses). */
    static void jumpToTick(int tick) {
        ReplayServer server = Flashback.getReplayServer();
        if (server != null) {
            server.jumpToTick = Math.max(0, tick);
        }
    }

    /**
     * Ray from the camera through the mouse ({@code ReplayUI.getMouseLookVector()}, viewport-aware)
     * against block outlines; falls back to {@value GizmoMath#FALLBACK_PLACE_DISTANCE} blocks ahead
     * when nothing is hit (sky).
     */
    static Vector3d raycastPlacement() {
        return raycastPlacement(ReplayUI.getMouseLookVector());
    }

    /** {@link #raycastPlacement()} along an explicit world ray direction. */
    static Vector3d raycastPlacement(Vec3 dir) {
        Minecraft mc = Minecraft.getInstance();
        Vec3 cam = cameraPosition();
        if (dir == null || dir.lengthSqr() < 1e-12) {
            return new Vector3d(cam.x, cam.y, cam.z);
        }
        dir = dir.normalize();
        if (mc.level != null) {
            Vec3 end = cam.add(dir.scale(RAY_LENGTH));
            BlockHitResult hit = mc.level.clip(new ClipContext(cam, end, ClipContext.Block.OUTLINE,
                    ClipContext.Fluid.NONE, CollisionContext.empty()));
            if (hit != null && hit.getType() != HitResult.Type.MISS) {
                Vec3 p = hit.getLocation();
                return new Vector3d(p.x, p.y, p.z);
            }
        }
        Vec3 p = cam.add(dir.scale(GizmoMath.FALLBACK_PLACE_DISTANCE));
        return new Vector3d(p.x, p.y, p.z);
    }
}
