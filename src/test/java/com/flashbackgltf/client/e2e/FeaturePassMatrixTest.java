package com.flashbackgltf.client.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.client.config.GltfClientConfig;
import com.flashbackgltf.client.scene.AssetLifecycleListener;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.ReplayEnvironment;
import com.flashbackgltf.client.scene.SimulatedReplayEnvironment;
import com.flashbackgltf.client.ui.CameraAlignment;
import com.flashbackgltf.client.ui.CameraPose;
import com.flashbackgltf.client.ui.EditHistory;
import com.flashbackgltf.client.ui.EditorKeyRouter;
import com.flashbackgltf.client.ui.EditorKeyRouter.EditorShortcut;
import com.flashbackgltf.client.ui.EditorKeyRouter.KeyContext;
import com.flashbackgltf.client.ui.EditorKeyRouter.KeyPress;
import com.flashbackgltf.client.ui.EditorUiController;
import com.flashbackgltf.client.ui.FrameInputSnapshot;
import com.flashbackgltf.client.ui.EditorUiController.GizmoOp;
import com.flashbackgltf.client.ui.EditorUiController.PivotMode;
import com.flashbackgltf.client.ui.FlashbackUndoTracker;
import com.flashbackgltf.client.ui.FlashbackUndoTracker.Side;
import com.flashbackgltf.client.ui.GizmoMath;
import com.flashbackgltf.client.ui.HistorySeq;
import com.flashbackgltf.client.ui.SelfTestAssets;
import com.flashbackgltf.client.ui.SelfTestSuite;
import com.flashbackgltf.client.ui.UiHeadlessAccess;
import com.flashbackgltf.core.asset.AssetTestSupport;
import com.flashbackgltf.core.math.Bounds3d;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.persistence.GltfConfigIo;
import com.flashbackgltf.core.persistence.GltfUserConfig;
import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.PropScope;
import com.flashbackgltf.core.persistence.SceneTestSupport;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.flashbackgltf.core.runtime.TestAssets;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.TrackEvaluator;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.extension.imguizmo.ImGuizmo;
import imgui.moulberry90.extension.imguizmo.flag.Mode;
import imgui.moulberry90.extension.imguizmo.flag.Operation;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Automated end-to-end feature PASS matrix (M7). Drives the real {@link ClientSceneController} +
 * {@link EditorUiController} with synthetic GLBs (and the real {@code sony-camera-psx-lowpoly.zip} when
 * {@code test_models/} is present), plus real native Dear ImGui / ImGuizmo frames rendered headless on
 * the CPU ({@link HeadlessImGuiBootstrap}). Every feature writes one line to
 * {@code build/reports/feature-pass-matrix.txt} (contract 1; contract 2 lives in
 * {@link FlashbackNonInterferenceTest}).
 */
class FeaturePassMatrixTest {

    static final String UUID_A = "7d1e0c2a-1111-4b6e-9d7a-0000000000a7";
    static final String UUID_B = "7d1e0c2a-2222-4b6e-9d7a-0000000000b7";
    static final String BOX = "offorigin_box.glb";
    static final String RIG = "rig.glb";
    static final String SONY = "sony_camera_psx.glb";
    static final String SONY_ZIP = "sony-camera-psx-lowpoly.zip";
    static final double EPS = 1e-4;

    static void feature(String id, String name, PassMatrix.Body body) throws Exception {
        PassMatrix.record(id, name, body);
    }

    @AfterAll
    static void writeReport() throws IOException {
        PassMatrix.write();
    }

    // ------------------------------------------------------------------ fixture

    static final class FakeEnv implements ReplayEnvironment {
        final Path dir;
        String uuid;
        double tick;

        FakeEnv(Path dir) {
            this.dir = dir;
        }

        @Override public Path dataDirectory() { return dir; }
        @Override public String activeReplayUuid() { return uuid; }
        @Override public boolean exporting() { return false; }
        @Override public double currentTick() { return uuid == null ? Double.NaN : tick; }
    }

    @TempDir
    Path dir;
    FakeEnv env;
    ClientSceneController scene;
    EditorUiController ui;
    boolean sony;

    @BeforeEach
    void setUp() throws Exception {
        Path models = Files.createDirectories(dir.resolve(ClientSceneController.MODELS_DIR));
        Files.write(models.resolve(BOX), SelfTestAssets.offOriginBoxGlb());
        Files.write(models.resolve(RIG), TestAssets.riggedGlb());
        sony = AssetTestSupport.hasTestModel(SONY_ZIP);
        if (sony) {
            try (ZipFile zf = new ZipFile(AssetTestSupport.testModel(SONY_ZIP).toFile());
                    InputStream in = zf.getInputStream(zf.getEntry("source/sony camera psx.glb"))) {
                Files.copy(in, models.resolve(SONY));
            }
        }
        GltfClientConfig.setForTesting(GltfUserConfig.DEFAULTS);
        env = new FakeEnv(dir);
        scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
        ui = new EditorUiController(() -> scene);
        open(UUID_A);
    }

    @org.junit.jupiter.api.AfterEach
    void resetConfig() {
        GltfClientConfig.setForTesting(GltfUserConfig.DEFAULTS);
    }

    void open(String uuid) {
        env.uuid = uuid;
        scene.clientTick();
        assertEquals(uuid, scene.getActiveReplayUuid());
    }

    /** Off-origin models under test: synthetic box always, the real Sony PSX camera when present. */
    List<String> offOriginModels() {
        return sony ? List.of(BOX, SONY) : List.of(BOX);
    }

    PosedInstance evaluate(String id) {
        scene.evaluateVisibleProps();
        PosedInstance p = scene.getPosedProp(id);
        assertNotNull(p, id);
        assertFalse(Double.isNaN(p.tick()), "evaluated");
        return p;
    }

    static Vector3d center(Bounds3d b) {
        return SelfTestSuite.center(b);
    }

    static void near(Vector3d expected, Vector3d actual, double eps, String what) {
        assertTrue(expected.distance(actual) <= eps, what + ": expected " + expected + " got " + actual
                + " (|d| = " + expected.distance(actual) + ")");
    }

    String placeOffOrigin(String model, Vector3d pos) {
        String id = ui.addProp(model, null, pos);
        ui.edit(id, p -> {
            p.rotation = new Quaternionf().rotationXYZ(0.3f, 1.1f, -0.4f);
            p.scale = new Vector3f(1.5f, 0.75f, 2f);
        });
        return id;
    }

    /**
     * One gizmo drag through the real controller path (beginDrag / applyTransform / endDrag) with the
     * matrices {@code GizmoOverlay} builds: {@code op} is applied around the gizmo origin, like ImGuizmo.
     */
    void gizmoDrag(String id, Matrix4f op, Vector3d cam) {
        ui.select(id);
        Vector3d pos = new Vector3d();
        Quaternionf rot = new Quaternionf();
        Vector3f scale = new Vector3f();
        ui.currentTransform(id, 0, pos, rot, scale);
        ui.beginDrag();
        assertTrue(ui.isDragging());
        Vector3f pivot = ui.localPivot(id);
        float[] m = GizmoMath.modelMatrixWithPivot(pos, rot, scale, pivot, cam.x, cam.y, cam.z, new float[16]);
        float[] outArr;
        if ((op.properties() & org.joml.Matrix4fc.PROPERTY_IDENTITY) != 0) {
            outArr = m.clone();
        } else {
            Matrix4f model = new Matrix4f().set(m);
            Vector3f o = model.getTranslation(new Vector3f());
            Matrix4f out = new Matrix4f().translation(o).mul(op).translate(-o.x, -o.y, -o.z).mul(model);
            outArr = out.get(new float[16]);
        }
        if (!Arrays.equals(m, outArr)) {
            Vector3d np = new Vector3d();
            Quaternionf nr = new Quaternionf();
            Vector3f ns = new Vector3f();
            GizmoMath.decomposeWithPivot(outArr, cam.x, cam.y, cam.z, pivot, np, nr, ns, scale);
            assertTrue(ui.applyTransform(id, np, nr, ns, 0));
        }
        ui.endDrag();
    }

    // ------------------------------------------------------------------ F01 / F02 pivot + placement

    @Test
    void f01OffOriginGizmoCenterAlignment() throws Exception {
        feature("F01", "Off-origin gizmo centered on bounds; rotate/scale in place", () -> {
            StringBuilder d = new StringBuilder();
            for (String model : offOriginModels()) {
                String id = placeOffOrigin(model, new Vector3d(100.25, 64, -30.5));
                Vector3d cam = new Vector3d(96, 66, -26);
                PosedInstance posed = evaluate(id);
                Bounds3f mb = posed.modelBounds();
                Vector3d c0 = center(posed.worldBounds());
                // gizmo matrix exactly as GizmoOverlay.renderGizmo builds it
                Vector3d pos = new Vector3d();
                Quaternionf rot = new Quaternionf();
                Vector3f scale = new Vector3f();
                ui.currentTransform(id, 0, pos, rot, scale);
                float[] m = GizmoMath.modelMatrixWithPivot(pos, rot, scale, ui.localPivot(id), cam.x, cam.y, cam.z,
                        new float[16]);
                near(c0, new Vector3d(cam.x + m[12], cam.y + m[13], cam.z + m[14]), EPS, model + " gizmo vs bounds center");
                // legacy origin gizmo was |R*S*c| away (3.5+ blocks for the Sony camera)
                double legacyOffset = pos.distance(c0);

                int depth0 = ui.undoDepth();
                Vector3d before = new Vector3d(pos);
                gizmoDrag(id, new Matrix4f(), cam);
                Vector3d after = new Vector3d();
                ui.currentTransform(id, 0, after, new Quaternionf(), new Vector3f());
                near(before, after, EPS, model + " zero-drag drift");

                gizmoDrag(id, new Matrix4f().rotationY((float) Math.toRadians(90)), cam);
                near(c0, center(evaluate(id).worldBounds()), EPS, model + " center after 90 deg rotate");
                gizmoDrag(id, new Matrix4f().scaling(2f), cam);
                near(c0, center(evaluate(id).worldBounds()), EPS, model + " center after 2x scale");
                gizmoDrag(id, new Matrix4f().translation(1f, 2f, -3f), cam);
                near(new Vector3d(c0).add(1, 2, -3), center(evaluate(id).worldBounds()), EPS, model + " translate");
                assertEquals(depth0 + 3, ui.undoDepth(), "one undo step per real drag (zero drag adds none)");
                d.append(model).append(String.format(" modelCenter=(%.2f,%.2f,%.2f) legacyGizmoOffset=%.2f; ",
                        (mb.minX() + mb.maxX()) / 2, (mb.minY() + mb.maxY()) / 2, (mb.minZ() + mb.maxZ()) / 2, legacyOffset));
                ui.delete(id);
            }
            return d.toString().trim();
        });
    }

    @Test
    void f02BottomCenterPlacementAndDropToGround() throws Exception {
        feature("F02", "Click-to-place bottom-center + Drop to Ground", () -> {
            StringBuilder d = new StringBuilder();
            for (String model : offOriginModels()) {
                ui.armPlacement(model, null);
                String id = ui.completePlacement(new Vector3d(10, 64, -20));
                assertNotNull(id);
                Bounds3d wb = evaluate(id).worldBounds();
                assertEquals(64.0, wb.minY(), EPS, model + " minY");
                assertEquals(10.0, center(wb).x, EPS, model + " centerX");
                assertEquals(-20.0, center(wb).z, EPS, model + " centerZ");
                ui.edit(id, p -> {
                    p.position.y += 7.5;
                    p.rotation = new Quaternionf().rotationZ(0.7f);
                });
                evaluate(id);
                assertTrue(ui.dropToGround(id, 0, 60.0));
                assertEquals(60.0, evaluate(id).worldBounds().minY(), EPS, model + " dropped minY");
                d.append(model).append(" placed minY=64 center=(10,-20), dropped minY=60; ");
            }
            return d.toString().trim();
        });
    }

    // ------------------------------------------------------------------ F03 / F04 native ImGui

    static String requireImGui() {
        String why = HeadlessImGuiBootstrap.ensure();
        Assumptions.assumeTrue(why == null, "headless ImGui unavailable: " + why);
        return "native ImGui " + ImGui.getVersion();
    }

    static float[] project(Matrix4f viewProj, double x, double y, double z) {
        Vector4f clip = GizmoMath.toClip(viewProj, (float) x, (float) y, (float) z, new Vector4f());
        float[] s = new float[2];
        GizmoMath.clipToScreen(clip, new GizmoMath.Rect(0, 0, HeadlessImGuiBootstrap.WIDTH, HeadlessImGuiBootstrap.HEIGHT), s);
        return s;
    }

    @Test
    void f03RealNativeImGuizmoManipulate() throws Exception {
        feature("F03", "Real native ImGuizmo.manipulate on the pivot (T/R/S, LOCAL/WORLD)", () -> {
            String version = requireImGui();
            String id = placeOffOrigin(BOX, new Vector3d(20, 70, 5));
            PosedInstance posed = evaluate(id);
            Vector3d c = center(posed.worldBounds());
            Vector3d cam = new Vector3d(c.x, c.y, c.z + 8); // looking down -Z at the prop
            Matrix4f view = GizmoMath.viewMatrix(new Quaternionf(), new Matrix4f());
            Matrix4f proj = new Matrix4f().setPerspective((float) Math.toRadians(70), 16f / 9f, 0.05f, 1000f);
            Matrix4f viewProj = new Matrix4f(proj).mul(view);
            float[] viewArr = view.get(new float[16]);
            float[] projArr = proj.get(new float[16]);
            Vector3d pos = new Vector3d();
            Quaternionf rot = new Quaternionf();
            Vector3f scale = new Vector3f();
            ui.currentTransform(id, 0, pos, rot, scale);
            float[] model = GizmoMath.modelMatrixWithPivot(pos, rot, scale, ui.localPivot(id), cam.x, cam.y, cam.z,
                    new float[16]);
            float[] gizmoPx = project(viewProj, model[12], model[13], model[14]);
            float[] boundsPx = project(viewProj, c.x - cam.x, c.y - cam.y, c.z - cam.z);
            assertTrue(Math.hypot(gizmoPx[0] - boundsPx[0], gizmoPx[1] - boundsPx[1]) < 0.5, "gizmo projects onto bounds center");

            int[] ops = {Operation.TRANSLATE, Operation.ROTATE, Operation.SCALE};
            int[] modes = {Mode.LOCAL, Mode.WORLD};
            int frames = 0;
            for (int op : ops) {
                for (int mode : modes) {
                    float[] m = model.clone();
                    HeadlessImGuiBootstrap.mouse(5, 5); // far away from the gizmo
                    for (int f = 0; f < 2; f++) {
                        HeadlessImGuiBootstrap.FrameStats st = HeadlessImGuiBootstrap.frame(() -> gizmoWindow(viewArr, projArr, op, mode, m));
                        assertTrue(st.valid() && st.vertices() > 0, "gizmo drew vertices");
                        frames++;
                    }
                    assertTrue(Arrays.equals(model, m), "no input -> matrix untouched (op " + op + ", mode " + mode + ")");
                }
            }
            // hover test: the native gizmo's translate / uniform-scale center handle is at the bounds center
            boolean[] over = new boolean[2];
            int i = 0;
            for (int op : new int[] {Operation.TRANSLATE, Operation.SCALE}) {
                float[] m = model.clone();
                HeadlessImGuiBootstrap.mouse(gizmoPx[0], gizmoPx[1]);
                boolean[] o = new boolean[1];
                for (int f = 0; f < 3; f++) {
                    HeadlessImGuiBootstrap.frame(() -> {
                        gizmoWindow(viewArr, projArr, op, Mode.LOCAL, m);
                        o[0] = ImGuizmo.isOver();
                    });
                }
                over[i++] = o[0];
            }
            assertTrue(over[0] || over[1], "mouse at the projected bounds center hovers the native gizmo");
            HeadlessImGuiBootstrap.mouse(5, 5);
            boolean[] far = new boolean[1];
            float[] m2 = model.clone();
            for (int f = 0; f < 2; f++) {
                HeadlessImGuiBootstrap.frame(() -> {
                    gizmoWindow(viewArr, projArr, Operation.TRANSLATE, Mode.LOCAL, m2);
                    far[0] = ImGuizmo.isOver();
                });
            }
            assertFalse(far[0], "mouse in the corner does not hover the gizmo");
            return version + ", " + frames + " frames, gizmo px (" + Math.round(gizmoPx[0]) + "," + Math.round(gizmoPx[1])
                    + ") == bounds center, hover T=" + over[0] + " S=" + over[1];
        });
    }

    private static void gizmoWindow(float[] view, float[] proj, int op, int mode, float[] model) {
        ImGui.setNextWindowPos(0, 0);
        ImGui.setNextWindowSize(HeadlessImGuiBootstrap.WIDTH, HeadlessImGuiBootstrap.HEIGHT);
        int flags = imgui.moulberry90.flag.ImGuiWindowFlags.NoDecoration | imgui.moulberry90.flag.ImGuiWindowFlags.NoBackground;
        if (ImGui.begin("Main##headless", flags)) {
            ImGuizmo.setOrthographic(false);
            ImGuizmo.setDrawList();
            ImGuizmo.setRect(0, 0, HeadlessImGuiBootstrap.WIDTH, HeadlessImGuiBootstrap.HEIGHT);
            ImGuizmo.enable(true);
            ImGuizmo.manipulate(view, proj, op, mode, model);
        }
        ImGui.end();
    }

    @Test
    void f04RealNativeImGuiPanelsMenusAndKeyShapes() throws Exception {
        feature("F04", "Real ImGui render: Properties, Add dialog, PropMenus, key shapes", () -> {
            String version = requireImGui();
            String id = placeOffOrigin(BOX, new Vector3d(0, 64, 0));
            ui.select(id);
            UiHeadlessAccess access = new UiHeadlessAccess(ui);
            int[] shapes = new int[1];
            HeadlessImGuiBootstrap.FrameStats keys = HeadlessImGuiBootstrap.frame(() -> shapes[0] = access.drawAllKeyShapes());
            assertEquals(InterpolationMode.values().length, shapes[0]);
            assertTrue(keys.valid() && keys.vertices() > 0 && keys.indices() > 0, "key shapes drew geometry");
            HeadlessImGuiBootstrap.FrameStats menus = HeadlessImGuiBootstrap.frame(access::renderPropMenuItems);
            assertTrue(menus.vertices() > 0, "PropMenus gizmo / pivot items drew");
            HeadlessImGuiBootstrap.FrameStats props = null;
            String propsNote;
            try {
                for (int f = 0; f < 2; f++) {
                    props = HeadlessImGuiBootstrap.frame(() -> access.renderPanels(true));
                }
                assertTrue(props.vertices() > 0, "Properties window drew");
                propsNote = "properties vtx=" + props.vertices();
            } catch (RuntimeException | LinkageError e) {
                // the selected-prop body reads Flashback's live timeline cursor; without a client keep the shell
                ui.select(null);
                props = HeadlessImGuiBootstrap.frame(() -> access.renderPanels(true));
                assertTrue(props.vertices() > 0, "Properties window shell drew");
                propsNote = "properties shell vtx=" + props.vertices() + " (live cursor unavailable: "
                        + e.getClass().getSimpleName() + ")";
            }
            access.openAddDialog();
            HeadlessImGuiBootstrap.FrameStats add = null;
            for (int f = 0; f < 2; f++) {
                add = HeadlessImGuiBootstrap.frame(() -> access.renderPanels(false));
            }
            assertTrue(add.vertices() > 0, "Add 3D Object modal drew");
            return version + ", keys vtx=" + keys.vertices() + ", menus vtx=" + menus.vertices() + ", " + propsNote
                    + ", add-dialog vtx=" + add.vertices();
        });
    }

    // ------------------------------------------------------------------ F05 shortcuts

    static KeyContext ctx(boolean moving, boolean typing, boolean popup) {
        return new KeyContext(new FrameInputSnapshot(true, typing, popup, true, false, true, true), moving, false,
                GltfUserConfig.DEFAULTS);
    }

    /** Pure classification of a fresh press with nothing held (isMovementKey as given). */
    static EditorShortcut cls(KeyContext c, int key, String name, boolean movement, boolean shift, boolean ctrl, boolean alt) {
        return EditorKeyRouter.classify(c, key, name, movement, false, shift, ctrl, alt);
    }

    @Test
    void f05QwertyAzertyShortcutRouting() throws Exception {
        feature("F05", "QWERTY + AZERTY shortcuts (Ctrl+Z/Y/Shift+Z/C/V, Alt+T/R/S/G)", () -> {
            KeyContext edit = ctx(false, false, false);
            // intercepted (shouldPassToMinecraft -> false) while editing; AZERTY Z = GLFW 87 = keyUp
            assertEquals(EditorShortcut.UNDO, cls(edit, 90, "z", false, false, true, false), "QWERTY Ctrl+Z");
            assertEquals(EditorShortcut.UNDO, cls(edit, 87, "z", true, false, true, false), "AZERTY Ctrl+Z");
            assertEquals(EditorShortcut.REDO, cls(edit, 89, "y", false, false, true, false), "Ctrl+Y");
            assertEquals(EditorShortcut.REDO, cls(edit, 87, "z", true, true, true, false), "AZERTY Ctrl+Shift+Z");
            assertEquals(EditorShortcut.COPY, cls(edit, 67, "c", false, false, true, false), "Ctrl+C");
            assertEquals(EditorShortcut.PASTE, cls(edit, 86, "v", false, false, true, false), "Ctrl+V");
            assertEquals(EditorShortcut.GIZMO_TRANSLATE, cls(edit, 84, "t", false, false, false, true), "Alt+T");
            assertEquals(EditorShortcut.GIZMO_ROTATE, cls(edit, 82, "r", false, false, false, true), "Alt+R");
            assertEquals(EditorShortcut.GIZMO_SCALE, cls(edit, 83, "s", true, false, false, true), "Alt+S");
            assertEquals(EditorShortcut.TOGGLE_INSPECTOR, cls(edit, 71, "g", false, false, false, true), "Alt+G");
            assertNull(cls(edit, 71, "g", false, true, true, false), "Ctrl+Shift+G retired");
            assertNull(cls(edit, 84, "t", false, false, false, false), "bare T is never a glTF key");
            // pass through while flying (mouse grabbed) or typing
            for (KeyContext c : List.of(ctx(true, false, false), ctx(false, true, false))) {
                for (int[] k : new int[][] {{87, 'z'}, {83, 's'}, {65, 'q'}, {68, 'd'}, {84, 't'}, {82, 'r'}}) {
                    assertNull(cls(c, k[0], String.valueOf((char) k[1]), false, false, false, false));
                }
                assertNull(cls(c, 87, "z", true, false, true, false), "Ctrl+Z while flying / typing");
            }
            assertNull(cls(ctx(false, false, true), 84, "t", false, false, false, true), "popup open");
            assertEquals(EditorShortcut.REDO, cls(ctx(false, false, true), 87, "z", true, true, true, false));
            assertNull(cls(KeyContext.of(new FrameInputSnapshot(true, false, false, false, false, false, false), false),
                    84, "t", false, false, false, true), "Alt+T without a selection stays Minecraft's");
            assertTrue(EditorKeyRouter.layoutRemapped(87, "z"));
            assertFalse(EditorKeyRouter.layoutRemapped(90, "z"));
            assertTrue(EditorKeyRouter.ctrlOrCmd(EditorKeyRouter.MOD_SUPER, true));
            assertFalse(EditorKeyRouter.ctrlOrCmd(EditorKeyRouter.MOD_SUPER, false));

            // draining the queue against the real controller
            String a = ui.addProp(BOX, null, new Vector3d(0, 64, 0));
            String b = ui.addProp(BOX, null, new Vector3d(5, 64, 0));
            ui.select(a);
            EditorKeyRouter router = new EditorKeyRouter();
            int[] undos = new int[1];
            int[] redos = new int[1];
            EditorKeyRouter.Handler h = new EditorKeyRouter.Handler() {
                @Override public void undo() { undos[0]++; ui.undo(); }
                @Override public void redo() { redos[0]++; ui.redo(); }
                @Override public void copy() { }
                @Override public void paste() { }
                @Override public void gizmo(GizmoOp op) { ui.setGizmoOp(op); }
                @Override public void toggleInspector() { }
            };
            KeyContext live = KeyContext.of(new FrameInputSnapshot(true, false, false, ui.selectedId() != null, false, false,
                    false), false);
            List<GizmoOp> seen = new ArrayList<>();
            for (String k : List.of("r", "s", "t")) {
                boolean alt = true; // every glTF tool shortcut is Alt + key (M10)
                router.onPress(live, k.toUpperCase().charAt(0), k, k.equals("s"), false, false, alt);
                router.onKeyEvent(live, k.toUpperCase().charAt(0), k, EditorKeyRouter.RELEASE, k.equals("s"), false, false, alt);
                router.drain(1, h);
                seen.add(ui.gizmoOp());
            }
            assertEquals(List.of(GizmoOp.ROTATE, GizmoOp.SCALE, GizmoOp.TRANSLATE), seen);

            // QWERTY Ctrl+Z: Flashback's keybind path handles it (frame 10) -> queue skips it
            router.onPress(live, 90, "z", false, false, true, false);
            router.markHistoryHandled(10);
            ui.undo(); // native path: removes prop b
            router.drain(10, h);
            router.drain(10, h); // second drain point in the same frame (overlay)
            assertEquals(0, undos[0], "QWERTY undo ran once (native path only)");
            assertNull(scene.findProp(b));
            // AZERTY Ctrl+Z (key 87 "z"): only the queue sees it -> exactly one undo
            router.onPress(live, 87, "z", true, false, true, false);
            router.onKeyEvent(live, 87, "z", EditorKeyRouter.RELEASE, true, false, true, false);
            router.drain(11, h);
            router.drain(11, h);
            assertEquals(1, undos[0], "AZERTY undo ran exactly once");
            assertNull(scene.findProp(a));
            // AZERTY Ctrl+Shift+Z -> one redo
            router.onPress(live, 87, "z", true, true, true, false);
            router.drain(12, h);
            assertEquals(1, redos[0]);
            assertNotNull(scene.findProp(a));
            // two presses in one frame never double-undo; the queue is bounded
            router.offer(new KeyPress(EditorShortcut.UNDO, true));
            router.offer(new KeyPress(EditorShortcut.UNDO, true));
            router.drain(13, h);
            assertEquals(2, undos[0], "at most one undo per frame");
            for (int i = 0; i < 100; i++) {
                router.offer(new KeyPress(EditorShortcut.GIZMO_SCALE, false));
            }
            assertEquals(EditorKeyRouter.MAX_QUEUE, router.queued());
            router.onKeyEvent(live, 87, "z", EditorKeyRouter.RELEASE, true, true, true, false);
            assertFalse(router.hasHeldMovementKey(), "every movement key released");
            return "11 intercept routes, 15 pass-through routes, Alt+R/S/T drained, undo/redo exactly once per press";
        });
    }

    // ------------------------------------------------------------------ F06 .. F20

    @Test
    void f06UnifiedUndoRedoAndRecency() throws Exception {
        feature("F06", "Unified undo/redo (add/dup/scope/hide/delete/drag) + recency", () -> {
            String a = ui.addProp(BOX, null, new Vector3d(1, 64, 1));
            String dup = ui.duplicate(a);
            assertTrue(ui.moveToScene(dup, "street"));
            assertTrue(ui.setHiddenInReplay(dup, true));
            evaluate(a);
            gizmoDrag(a, new Matrix4f().translation(0, 3, 0), new Vector3d(0, 64, 0));
            assertTrue(ui.delete(a));
            assertEquals(6, ui.undoDepth());
            List<String> labels = new ArrayList<>();
            while (ui.canUndo()) {
                labels.add(ui.undoLabel());
                assertTrue(ui.undo());
            }
            assertEquals(List.of("Delete Prop", "Move Prop", "Hide in This Scene", "Promote to World Preset", "Duplicate Prop", "Add Prop"), labels);
            assertTrue(scene.listEditableProps().isEmpty());
            while (ui.canRedo()) {
                assertTrue(ui.redo());
            }
            assertNull(scene.findProp(a), "redo re-applied the delete");
            assertEquals("street", scene.findProp(dup).sceneName());
            assertTrue(scene.isSharedPropHidden(dup));
            long fb = HistorySeq.next(); // a Flashback edit after every glTF edit
            assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseUndo(ui.canUndo(), ui.peekUndoSeq(), true, fb));
            ui.addProp(BOX, null, new Vector3d());
            assertEquals(Side.GLTF, FlashbackUndoTracker.chooseUndo(ui.canUndo(), ui.peekUndoSeq(), true, fb));
            return "6 transactions undone/redone in order; recency picks the newest side";
        });
    }

    @Test
    void f07CameraToolsOnOffOriginProps() throws Exception {
        feature("F07", "Camera tools pivot-aware (Snap/Front/Face/Upright/Aim)", () -> {
            CameraPose cam = CameraPose.of(new Vector3d(3, 70, 8), new Quaternionf().rotationYXZ(0.6f, -0.3f, 0f));
            StringBuilder d = new StringBuilder();
            for (String model : offOriginModels()) {
                String id = placeOffOrigin(model, new Vector3d(-4, 64, 2));
                Vector3d c0 = center(evaluate(id).worldBounds());
                assertTrue(ui.faceCamera(id, cam, 0));
                near(c0, center(evaluate(id).worldBounds()), EPS, model + " face keeps center");
                assertTrue(ui.faceCameraUpright(id, cam, 0));
                near(c0, center(evaluate(id).worldBounds()), EPS, model + " upright keeps center");
                assertTrue(ui.aimAtCamera(id, cam, 0));
                near(c0, center(evaluate(id).worldBounds()), EPS, model + " aim keeps center");
                assertTrue(ui.resetRotation(id, 0));
                near(c0, center(evaluate(id).worldBounds()), EPS, model + " reset rotation keeps center");
                assertTrue(ui.placeInFrontOfCamera(id, cam, 0));
                near(CameraAlignment.inFront(cam, CameraAlignment.FRONT_DISTANCE), center(evaluate(id).worldBounds()), 1e-3,
                        model + " in front");
                assertTrue(ui.snapToCamera(id, cam, 0));
                near(new Vector3d(cam.eye()), center(evaluate(id).worldBounds()), 1e-3, model + " snap to camera");
                d.append(model).append(" ok; ");
                ui.delete(id);
            }
            return d.toString().trim();
        });
    }

    @Test
    void f08MultiModelZipEntries() throws Exception {
        feature("F08", "Multi-model .zip!/entry.glb listing + loading", () -> {
            TestAssets.multiModelZip(dir.resolve(ClientSceneController.MODELS_DIR).resolve("pack.zip"));
            open(UUID_B);
            List<String> files = scene.getAvailableModelFiles();
            assertTrue(files.containsAll(List.of("pack.zip!/a.glb", "pack.zip!/sub/b.glb")), files.toString());
            String a = ui.addProp("pack.zip!/a.glb", null, new Vector3d());
            String b = ui.addProp("pack.zip!/sub/b.glb", null, new Vector3d(2, 0, 0));
            evaluate(a);
            assertNull(scene.getPropLoadError(a));
            assertNull(scene.getPropLoadError(b));
            assertFalse(ui.restModelBounds("pack.zip!/sub/b.glb").isEmpty());
            return files.size() + " model entries, both zip entries load";
        });
    }

    static float sumX(PosedInstance p) {
        float s = 0;
        for (PosedPrimitive pp : p.posedPrimitives()) {
            float[] v = pp.posedPositions();
            for (int i = 0; i < v.length; i += 3) {
                s += v[i];
            }
        }
        return s;
    }

    @Test
    void f09SkinnedAnimationAndBoneOverride() throws Exception {
        feature("F09", "Skinned 2-bone animation + bone track override", () -> {
            String id = ui.addProp(RIG, null, new Vector3d());
            ui.edit(id, p -> {
                p.clipName = TestAssets.RIG_CLIP;
                p.playMode = com.flashbackgltf.core.timeline.PlayMode.LOOP;
            });
            env.tick = 0;
            float rest = sumX(evaluate(id));
            env.tick = 10; // 0.5 s into the 1 s clip
            float mid = sumX(evaluate(id));
            assertTrue(Math.abs(mid - rest) > 1e-3, "clip animates skinned vertices");
            assertTrue(ui.setBoneKeyframe(id, TestAssets.RIG_BONE_YAW, 10, new Vector3f(0, 45, 0), InterpolationMode.LINEAR));
            float overridden = sumX(evaluate(id));
            assertTrue(Math.abs(overridden - mid) > 1e-3, "bone override changes the pose");
            env.tick = 0;
            return String.format("sumX rest=%.3f clip=%.3f override=%.3f", rest, mid, overridden);
        });
    }

    @Test
    void f10SmoothThreeKeyRotationIsContinuous() throws Exception {
        feature("F10", "Smooth 3-key rotation is continuous (Squad)", () -> {
            List<TransformKeyframe> keys = List.of(
                    new TransformKeyframe(0, new Vector3d(), new Quaternionf(), new Vector3f(1), InterpolationMode.SMOOTH),
                    new TransformKeyframe(20, new Vector3d(), new Quaternionf().rotationY(1.5f), new Vector3f(1), InterpolationMode.SMOOTH),
                    new TransformKeyframe(40, new Vector3d(), new Quaternionf().rotationY(1.5f).rotateX(1.2f), new Vector3f(1),
                            InterpolationMode.SMOOTH));
            Quaternionf prev = null;
            double maxStep = 0;
            for (int i = 0; i <= 400; i++) {
                Quaternionf q = new Quaternionf();
                assertTrue(TrackEvaluator.evaluateTransform(keys, i * 0.1, new Vector3d(), q, new Vector3f()));
                if (prev != null) {
                    maxStep = Math.max(maxStep, prev.difference(q, new Quaternionf()).angle());
                }
                prev = q;
            }
            assertTrue(maxStep < 0.05, "no jump between 0.1-tick samples: " + maxStep);
            return String.format("max step %.4f rad over 400 samples", maxStep);
        });
    }

    @Test
    void f11PerReplayCollapseAndColourIsolation() throws Exception {
        feature("F11", "Per-replay collapse / colour isolation of shared props", () -> {
            String s = ui.addProp(BOX, "street", new Vector3d());
            boolean expandedA = !scene.isPropExpanded(s);
            assertTrue(ui.toggleCollapsed(s));
            assertEquals(expandedA, scene.isPropExpanded(s));
            assertTrue(ui.setTrackColour(s, 0x33AAFF));
            ReplayGltfState rb = new ReplayGltfState(UUID_B);
            rb.linkedScenes.add("street");
            new SidecarStore(dir).saveReplay(rb);
            open(UUID_B);
            assertNotNull(scene.findProp(s), "shared prop visible in B");
            assertEquals(!expandedA, scene.isPropExpanded(s), "B keeps its own expand state");
            assertNull(scene.trackColourOf(scene.findProp(s).prop()), "B has no colour override");
            open(UUID_A);
            assertEquals(expandedA, scene.isPropExpanded(s));
            assertEquals(0x33AAFF, scene.trackColourOf(scene.findProp(s).prop()));
            return "replay A expanded=" + expandedA + " colour=#33AAFF, replay B untouched";
        });
    }

    @Test
    void f12AtomicSidecarSave() throws Exception {
        feature("F12", "Atomic sidecar save (no temp leftovers, round trip)", () -> {
            String id = ui.addProp(BOX, null, new Vector3d(1.5, 2.5, 3.5));
            SidecarStore store = new SidecarStore(dir);
            ReplayGltfState back = store.loadReplay(UUID_A);
            assertEquals(1, SceneTestSupport.thisScene(back).size());
            assertEquals(id, SceneTestSupport.thisScene(back).get(0).id);
            try (var files = Files.list(store.statesDir())) {
                List<String> names = files.map(p -> p.getFileName().toString()).toList();
                assertTrue(names.stream().noneMatch(n -> n.endsWith(".tmp")), names.toString());
            }
            return "gltf_states/" + store.replayPath(UUID_A).getFileName();
        });
    }

    @Test
    void f13InsideRoomRayObbPicking() throws Exception {
        feature("F13", "Ray-OBB picking: props inside an enclosing room win", () -> {
            Bounds3f unit = new Bounds3f(-0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f);
            GizmoMath.PickCandidate room = new GizmoMath.PickCandidate("room",
                    new Matrix4d().translation(0, 0, 0).scale(20), unit);
            GizmoMath.PickCandidate chair = new GizmoMath.PickCandidate("chair", new Matrix4d().translation(0, 0, -4), unit);
            Vector3d eye = new Vector3d(0, 0, 0);
            assertEquals("chair", GizmoMath.pick(eye, new Vector3d(0, 0, -1), List.of(room, chair), Double.POSITIVE_INFINITY));
            assertEquals("room", GizmoMath.pick(eye, new Vector3d(0, 0, 1), List.of(room, chair), Double.POSITIVE_INFINITY));
            assertNull(GizmoMath.pick(eye, new Vector3d(0, 0, -1), List.of(chair), 2.0), "block occluder in front");
            return "chair picked through the room, room picked elsewhere, occluder respected";
        });
    }

    @Test
    void f14NegativeAndMinimumScaleGuards() throws Exception {
        feature("F14", "Negative scale kept on its axis + min |scale| clamp", () -> {
            Vector3f ref = new Vector3f(1, -1, 1);
            Vector3f lp = new Vector3f(2.5f, 4f, 5f);
            float[] m = GizmoMath.modelMatrixWithPivot(new Vector3d(1, 2, 3), new Quaternionf().rotationY(0.4f), ref, lp, 0, 0, 0,
                    new float[16]);
            Vector3d p = new Vector3d();
            Quaternionf r = new Quaternionf();
            Vector3f s = new Vector3f();
            GizmoMath.decomposeWithPivot(m, 0, 0, 0, lp, p, r, s, ref);
            assertTrue(s.distance(ref) < 1e-5, "sign stays on Y: " + s);
            near(new Vector3d(1, 2, 3), p, 1e-5, "position");
            Vector3f tiny = GizmoMath.clampScale(new Vector3f(0f, -1e-9f, Float.NaN));
            assertEquals(GizmoMath.MIN_ABS_SCALE, tiny.x);
            assertEquals(-GizmoMath.MIN_ABS_SCALE, tiny.y);
            assertEquals(GizmoMath.MIN_ABS_SCALE, tiny.z);
            String id = ui.addProp(BOX, null, new Vector3d());
            assertTrue(ui.applyTransform(id, new Vector3d(), new Quaternionf(), new Vector3f(0, 0, 0), 0));
            assertTrue(scene.findProp(id).prop().scale.x >= GizmoMath.MIN_ABS_SCALE);
            return "(1,-1,1) round trips through the pivot gizmo; zero scale clamps to 1e-4";
        });
    }

    @Test
    void f15MixinHooksPinnedToRealJars() throws Exception {
        feature("F15", "Mixin hooks incl. MixinCustomImGuiImplGlfw resolve in real jars", () -> {
            String json;
            try (InputStream in = getClass().getClassLoader().getResourceAsStream("flashback_gltf.mixins.json")) {
                assertNotNull(in);
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            assertTrue(json.contains("\"MixinCustomImGuiImplGlfw\""));
            Map<String, String> required = new LinkedHashMap<>();
            required.put("com/moulberry/flashback/editor/ui/CustomImGuiImplGlfw", "shouldPassToMinecraft(Limgui/moulberry90/ImGuiIO;JIII)Z");
            required.put("com/moulberry/flashback/editor/ui/CustomImGuiImplGlfw#", "keyCallback(JIIII)V");
            required.put("com/moulberry/flashback/editor/ui/windows/TimelineWindow",
                    "handleKeyPresses(Lcom/moulberry/flashback/playback/ReplayServer;II)V");
            required.put("com/moulberry/flashback/editor/ui/ReplayUI", "isActive()Z");
            for (Map.Entry<String, String> e : required.entrySet()) {
                String owner = e.getKey().replace("#", "");
                ClassModel cm;
                try (InputStream in = getClass().getClassLoader().getResourceAsStream(owner + ".class")) {
                    assertNotNull(in, owner);
                    cm = ClassFile.of().parse(in.readAllBytes());
                }
                String sel = e.getValue();
                String name = sel.substring(0, sel.indexOf('('));
                String desc = sel.substring(sel.indexOf('('));
                assertTrue(cm.methods().stream().anyMatch(m -> m.methodName().stringValue().equals(name)
                        && m.methodType().stringValue().equals(desc)), owner + "." + sel);
            }
            return required.size() + " hook targets verified (full check: MixinBytecodeTargetTest)";
        });
    }

    @Test
    void f16ModelOriginPivotModeKeepsLegacyGizmo() throws Exception {
        feature("F16", "Pivot toggle: Model Origin = legacy origin gizmo", () -> {
            String id = placeOffOrigin(BOX, new Vector3d(7, 64, 7));
            evaluate(id);
            assertEquals(PivotMode.BOUNDS_CENTER, ui.pivotMode(), "default");
            assertTrue(ui.localPivot(id).length() > 1f);
            ui.setPivotMode(PivotMode.MODEL_ORIGIN);
            assertEquals(0f, ui.localPivot(id).length());
            near(new Vector3d(7, 64, 7), ui.worldPivot(id, 0), 1e-9, "origin pivot");
            ui.setPivotMode(PivotMode.BOUNDS_CENTER);
            return "bounds pivot " + ui.localPivot(id) + ", origin pivot (0,0,0)";
        });
    }

    @Test
    void f17DragPivotLatch() throws Exception {
        feature("F17", "Pivot latched for the whole drag", () -> {
            String id = placeOffOrigin(BOX, new Vector3d(0, 64, 0));
            evaluate(id);
            ui.select(id);
            Vector3f before = ui.localPivot(id);
            ui.beginDrag();
            ui.setPivotMode(PivotMode.MODEL_ORIGIN); // pivot source changes mid-drag
            assertEquals(before, ui.localPivot(id), "latched");
            ui.endDrag();
            assertEquals(0f, ui.localPivot(id).length(), "released");
            ui.setPivotMode(PivotMode.BOUNDS_CENTER);
            return "latched " + before;
        });
    }

    @Test
    void f18EulerRoundTrip() throws Exception {
        feature("F18", "Inspector Euler <-> quaternion round trip", () -> {
            Vector3f deg = new Vector3f(30, -45, 60);
            Quaternionf q = GizmoMath.eulerDegreesToQuat(deg, new Quaternionf());
            Vector3f back = GizmoMath.quatToEulerDegrees(q, new Vector3f());
            assertTrue(GizmoMath.sameRotation(q, GizmoMath.eulerDegreesToQuat(back, new Quaternionf()), 1e-6f));
            return "XYZ " + deg + " -> " + back;
        });
    }

    @Test
    void f19InGameSelfTestSuitePasses() throws Exception {
        feature("F19", "In-game self-test suite (SelfTestSuite) all PASS", () -> {
            Path sandbox = Files.createTempDirectory(dir, "selftest");
            SelfTestSuite.Report r = SelfTestSuite.run(sandbox, null);
            List<String> failed = r.checks().stream().filter(c -> !c.passed()).map(c -> c.id() + " " + c.detail()).toList();
            assertTrue(r.allPassed(), failed.toString());
            return r.passed() + "/" + r.total() + " checks";
        });
    }

    @Test
    void f20DeterministicEvaluation() throws Exception {
        feature("F20", "Deterministic evaluation (same tick -> identical pose)", () -> {
            String id = ui.addProp(RIG, null, new Vector3d(1, 2, 3));
            ui.edit(id, p -> {
                p.clipName = TestAssets.RIG_CLIP;
                p.playMode = com.flashbackgltf.core.timeline.PlayMode.LOOP;
                p.nodeRotationTracks.put(TestAssets.RIG_BONE_PITCH, new KeyframeTrack<>(List.of(
                        new Keyframe<>(0.0, new Vector3f(0, 0, 10), InterpolationMode.SMOOTH),
                        new Keyframe<>(20.0, new Vector3f(0, 0, 40), InterpolationMode.SMOOTH))));
            });
            PropDefinition p = scene.findProp(id).prop();
            float[] a = SelfTestSuite.pose(ui.assetOf(id), p, 7.25).posedPrimitives()[0].posedPositions().clone();
            float[] b = SelfTestSuite.pose(ui.assetOf(id), p, 7.25).posedPrimitives()[0].posedPositions().clone();
            assertTrue(Arrays.equals(a, b));
            return a.length / 3 + " vertices bit-identical at tick 7.25";
        });
    }

    @Test
    void f21SelfTestAssetsRestBounds() throws Exception {
        feature("F21", "Self-test assets: off-origin box + rigged column", () -> {
            Bounds3f b = ui.restModelBounds(BOX);
            assertEquals(SelfTestAssets.BOX_MIN[1], b.minY(), 1e-6);
            assertEquals(SelfTestAssets.BOX_MAX[2], b.maxZ(), 1e-6);
            return "rest bounds " + b;
        });
    }

    @Test
    void f22SnapAndEditHistoryBounds() throws Exception {
        feature("F22", "Gizmo snapping values + bounded undo history", () -> {
            assertEquals(15f, GizmoMath.snapValues(GizmoOp.ROTATE, 1f)[0]);
            assertEquals(1f / 16f, GizmoMath.snapValues(GizmoOp.SCALE, 1f)[0]);
            assertEquals(2.0625, GizmoMath.snap(2.07, GizmoMath.SNAP_SIXTEENTH), 1e-12);
            String id = ui.addProp(BOX, null, new Vector3d());
            for (int i = 0; i < EditHistory.MAX + 20; i++) {
                ui.rename(id, "n" + i);
            }
            assertEquals(EditHistory.MAX, ui.undoDepth());
            return "snap 1/16, 15 deg, 1/16; history capped at " + EditHistory.MAX;
        });
    }

    // ------------------------------------------------------------------ F23..F30 native Flashback scenes (M9)

    /** Real controllers on a simulated Flashback replay with scenes (fresh data dir per check). */
    static final class SceneFixture {
        final SimulatedReplayEnvironment env;
        final ClientSceneController scene;
        final EditorUiController ui;

        SceneFixture(Path root) throws IOException {
            Path models = Files.createDirectories(root.resolve(ClientSceneController.MODELS_DIR));
            Files.write(models.resolve(BOX), SelfTestAssets.offOriginBoxGlb());
            env = new SimulatedReplayEnvironment(root, UUID_A);
            scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
            scene.setClock(() -> 42L);
            ui = new EditorUiController(() -> scene);
            scene.clientTick();
            assertNotNull(ui.scene());
        }

        void tick() {
            scene.clientTick();
        }

        String add(String name) {
            return ui.addProp(BOX, null, new Vector3d(2, 64, 2), name);
        }

        java.util.Set<String> visible() {
            java.util.Set<String> out = new java.util.TreeSet<>();
            scene.getResolvedProps().forEach(r -> out.add(r.prop().id));
            return out;
        }
    }

    SceneFixture sceneFixture(String name) throws IOException {
        return new SceneFixture(Files.createDirectories(dir.resolve("m9-" + name)));
    }

    @Test
    void f23DefaultPlacementTargetsThisScene() throws Exception {
        feature("F23", "Default add / click-to-place -> This Scene (\"Scene 1\")", () -> {
            SceneFixture f = sceneFixture("f23");
            f.ui.armPlacement(BOX, null);
            assertEquals(PropScope.THIS_SCENE, f.ui.placement().scope());
            String placed = f.ui.completePlacement(new Vector3d(0, 64, 0));
            String added = f.add("lamp");
            for (String id : List.of(placed, added)) {
                assertEquals(PropScope.THIS_SCENE, f.scene.findProp(id).scope());
                assertEquals("[Scene: Scene 1]", f.ui.badgeOf(f.scene.findProp(id)));
            }
            assertEquals(2, f.scene.getSceneBuckets().get(0).props.size());
            assertEquals("Scene 1", f.scene.getSceneBuckets().get(0).nameHint);
            return "place + add -> bucket 0 'Scene 1' (2 props)";
        });
    }

    @Test
    void f24SceneSwitchIsolatesThisSceneProps() throws Exception {
        feature("F24", "Scene 2 create + switch isolates This Scene; All Scenes stays", () -> {
            SceneFixture f = sceneFixture("f24");
            String a = f.add("A");
            String wide = f.ui.addProp(BOX, PropScope.ALL_SCENES, null, new Vector3d(), "set");
            f.env.createScene("Scene 2");
            f.tick();
            assertEquals(java.util.Set.of(wide), f.visible(), "Scene 1 prop hidden in Scene 2");
            String b = f.add("B");
            f.env.switchTo(0);
            f.tick();
            assertEquals(new java.util.TreeSet<>(List.of(a, wide)), f.visible(), "Scene 2 prop hidden in Scene 1");
            assertNull(f.scene.findProp(b));
            assertEquals(2, f.scene.evaluateVisibleProps().size());
            return "Scene 1 {A, set}, Scene 2 {B, set}";
        });
    }

    @Test
    void f25SceneRenamePreservesProps() throws Exception {
        feature("F25", "Rename Scene 2 -> Ending Cut keeps props", () -> {
            SceneFixture f = sceneFixture("f25");
            f.env.createScene("Scene 2");
            f.tick();
            String b = f.add("B");
            f.env.renameCurrent("Ending Cut");
            f.tick();
            assertEquals("Ending Cut", f.scene.activeSceneName());
            assertEquals("Ending Cut", f.scene.getSceneBuckets().get(1).nameHint);
            assertEquals(java.util.Set.of(b), f.visible());
            assertEquals("Ending Cut", new SidecarStore(f.env.dataDirectory()).loadReplay(UUID_A).sceneBuckets.get(1).nameHint);
            return "nameHint 'Ending Cut' saved, 1 prop kept";
        });
    }

    @Test
    void f26DeleteForeverTrashAndRestore() throws Exception {
        feature("F26", "Delete forever -> trashed; Restore Deleted Scene Props -> Scene 1", () -> {
            SceneFixture f = sceneFixture("f26");
            String a = f.add("A");
            f.env.createScene("Ending Cut");
            f.tick();
            String b = f.add("B");
            f.env.deleteCurrent();
            f.tick();
            assertEquals(1, f.scene.getTrashedSceneBuckets().size());
            String notice = f.scene.lastSceneNotice();
            assertTrue(notice.contains("Ending Cut") && notice.contains("Restore Deleted Scene Props"), notice);
            assertEquals(List.of(b), f.ui.restoreDeletedScene(f.scene.getTrashedSceneBuckets().get(0)));
            assertEquals("Scene 1", f.scene.activeSceneName());
            assertEquals(new java.util.TreeSet<>(List.of(a, b)), f.visible());
            assertTrue(f.ui.undo());
            assertEquals(1, f.scene.getTrashedSceneBuckets().size(), "undo puts the trash entry back");
            assertTrue(f.ui.redo());
            return "trash 1 entry, notice shown, restored into Scene 1, undo/redo ok";
        });
    }

    @Test
    void f27CopyObjectsFromScene() throws Exception {
        feature("F27", "Copy 3D Objects from Scene: new UUIDs + full keyframe tracks", () -> {
            SceneFixture f = sceneFixture("f27");
            String a = f.add("A");
            assertTrue(f.ui.setTransformKeyframe(a, 0, InterpolationMode.LINEAR));
            assertTrue(f.ui.setTransformKeyframe(a, 30, InterpolationMode.SMOOTH));
            assertTrue(f.ui.setVisibilityKeyframe(a, 10, false));
            f.env.createScene("Scene 2");
            f.tick();
            List<String> ids = f.ui.copyPropsFromScene(0);
            assertEquals(1, ids.size());
            assertFalse(ids.contains(a));
            PropDefinition src = f.scene.getSceneBuckets().get(0).props.get(0);
            PropDefinition copy = f.scene.findProp(ids.get(0)).prop();
            assertEquals(src.transformKeyframes.size(), copy.transformKeyframes.size());
            assertEquals(src.visibilityKeyframes.size(), copy.visibilityKeyframes.size());
            assertEquals(1, f.ui.undoDepth(), "one undo step");
            assertTrue(f.ui.undo());
            assertTrue(f.visible().isEmpty());
            return "1 prop copied, id " + ids.get(0).substring(0, 8) + "..., 2 transform + 1 visibility keys";
        });
    }

    @Test
    void f28PerSceneUndoAndFlashbackRecency() throws Exception {
        feature("F28", "Per-scene Ctrl+Z + per-EditorScene Flashback recency", () -> {
            SceneFixture f = sceneFixture("f28");
            Object scene1 = f.env.scenes().get(0);
            String a = f.add("A");
            f.env.createScene("Scene 2");
            f.tick();
            Object scene2 = f.env.scenes().get(1);
            String b = f.add("B");
            f.env.switchTo(0);
            f.tick();
            assertEquals("Add Prop", f.ui.undoLabel());
            assertTrue(f.ui.undo());
            assertNull(f.scene.findProp(a), "Scene 1 add undone");
            f.env.switchTo(1);
            f.tick();
            assertNotNull(f.scene.findProp(b), "Scene 2 edit survives Ctrl+Z in Scene 1");
            assertEquals(Side.GLTF, FlashbackUndoTracker.chooseUndo(f.ui.canUndo(), f.ui.peekUndoSeq(), false, EditHistory.NONE));
            FlashbackUndoTracker.recordFlashbackEdit(scene2, new Object(), HistorySeq.next());
            f.env.switchTo(0);
            f.tick();
            assertTrue(f.ui.canRedo(), "Scene 2 native edit leaves Scene 1 redo");
            long camera = HistorySeq.next();
            FlashbackUndoTracker.recordFlashbackEdit(scene1, new Object(), camera);
            assertFalse(f.ui.canRedo(), "Scene 1 native edit stales Scene 1 redo");
            assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseUndo(f.ui.canUndo(), f.ui.peekUndoSeq(), true, camera));
            return "independent histories; recency keyed by EditorScene";
        });
    }

    @Test
    void f29QueuedBatchExportPerScene() throws Exception {
        feature("F29", "Queued batch export: job scene 0 / 1 render their props, live untouched", () -> {
            SceneFixture f = sceneFixture("f29");
            String a = f.add("A");
            f.env.createScene("Scene 2");
            f.tick();
            String b = f.add("B");
            var live = f.scene.getSceneBuckets();
            int writes = f.scene.diskWrites();
            f.env.startExport(0);
            f.scene.evaluateVisibleProps();
            assertEquals(java.util.Set.of(a), f.visible());
            f.env.startExport(1);
            f.scene.evaluateVisibleProps();
            f.tick();
            assertEquals(java.util.Set.of(b), f.visible());
            assertEquals(live, f.scene.getSceneBuckets());
            assertTrue(f.scene.getTrashedSceneBuckets().isEmpty());
            assertEquals(writes, f.scene.diskWrites());
            f.env.endExport();
            f.tick();
            assertFalse(f.scene.isExportView());
            return "EditorState.copy() fresh scenes: 0 rebinds, 0 trash, 0 writes";
        });
    }

    /** Compiled main classes root ({@code build/classes/java/main}). */
    static Path mainClassesRoot() throws Exception {
        return Path.of(EditorUiController.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    /** Every String constant of every class under {@code pkgDir}. */
    static Map<String, List<String>> stringConstants(Path pkgDir) throws IOException {
        Map<String, List<String>> out = new LinkedHashMap<>();
        try (var files = Files.walk(pkgDir)) {
            for (Path p : files.filter(x -> x.toString().endsWith(".class")).sorted().toList()) {
                ClassModel cm = ClassFile.of().parse(Files.readAllBytes(p));
                List<String> strings = new ArrayList<>();
                for (var e : cm.constantPool()) {
                    if (e instanceof java.lang.classfile.constantpool.StringEntry se) {
                        strings.add(se.stringValue());
                    }
                }
                out.put(pkgDir.relativize(p).toString().replace('\\', '/'), strings);
            }
        }
        return out;
    }

    @Test
    void f30NoSharedSceneLabelsLeft() throws Exception {
        feature("F30", "UI strings: 0 'Shared Scene' labels, World Preset rendered", () -> {
            Map<String, List<String>> client = stringConstants(mainClassesRoot().resolve("com/flashbackgltf/client"));
            assertTrue(client.size() > 20, "scanned " + client.size() + " classes");
            List<String> offenders = new ArrayList<>();
            int worldPreset = 0;
            for (var e : client.entrySet()) {
                for (String str : e.getValue()) {
                    if (str.contains("Shared Scene") || str.contains("[Shared") || str.contains("Per-Replay")) {
                        offenders.add(e.getKey() + ": " + str);
                    }
                    worldPreset += str.contains("World Preset") ? 1 : 0;
                }
            }
            assertEquals(List.of(), offenders);
            assertTrue(worldPreset >= 4, "World Preset labels present: " + worldPreset);
            String note = "headless ImGui unavailable";
            if (HeadlessImGuiBootstrap.ensure() == null) {
                UiHeadlessAccess access = new UiHeadlessAccess(ui);
                access.openAddDialog();
                HeadlessImGuiBootstrap.FrameStats add = null;
                for (int i = 0; i < 2; i++) {
                    add = HeadlessImGuiBootstrap.frame(() -> access.renderPanels(false));
                }
                assertTrue(add.valid() && add.vertices() > 0, "Add dialog with scope radios drew");
                note = "Add dialog (This Scene / All Scenes / World Preset radios) vtx=" + add.vertices();
            }
            return client.size() + " client classes, 0 'Shared Scene', " + worldPreset + " 'World Preset' strings; " + note;
        });
    }

    // ------------------------------------------------------------------ F31..F35 settings, keybinds, ModMenu, icon (M10)

    @Test
    void f31SettingsWindowRendersAndRebindsLive() throws Exception {
        feature("F31", "glTF Settings window: 4 sections, key capture rebind, live labels", () -> {
            String version = requireImGui();
            UiHeadlessAccess access = new UiHeadlessAccess(ui);
            EditorKeyRouter keys = new EditorKeyRouter();
            HeadlessImGuiBootstrap.FrameStats f = null;
            for (int i = 0; i < 2; i++) {
                f = HeadlessImGuiBootstrap.frame(() -> access.renderSettingsPanel(keys));
            }
            assertTrue(f.valid() && f.vertices() > 0, "settings window drew");
            // rebind Rotate: a lone Alt is ignored, then AZERTY-aware K arrives from the GLFW-time router
            access.beginKeyCapture(ActionSlot.ROTATE);
            assertTrue(access.settingsCapturing());
            keys.recordCapture(342, null);
            HeadlessImGuiBootstrap.frame(() -> access.renderSettingsPanel(keys));
            assertTrue(access.settingsCapturing(), "lone Alt ignored");
            keys.recordCapture(75, "k");
            HeadlessImGuiBootstrap.frame(() -> access.renderSettingsPanel(keys));
            assertFalse(access.settingsCapturing());
            assertEquals("K", GltfClientConfig.get().keyRotate());
            assertEquals("Gizmo: Rotate (Alt+K)", EditorKeyRouter.gizmoOverlay(GizmoOp.ROTATE, GltfClientConfig.get()));
            // conflict: Pivot <- T unbinds Translate
            access.beginKeyCapture(ActionSlot.TOGGLE_PIVOT);
            keys.recordCapture(84, "t");
            HeadlessImGuiBootstrap.frame(() -> access.renderSettingsPanel(keys));
            assertEquals("T", GltfClientConfig.get().keyTogglePivot());
            assertEquals("", GltfClientConfig.get().keyTranslate());
            assertTrue(access.settingsStatus().contains("Unbound conflicting shortcut: Translate Gizmo"), access.settingsStatus());
            // Escape cancels without change
            access.beginKeyCapture(ActionSlot.SCALE);
            keys.recordCapture(256, null);
            HeadlessImGuiBootstrap.frame(() -> access.renderSettingsPanel(keys));
            assertEquals("S", GltfClientConfig.get().keyScale());
            // workflow + snap edits reach the open session immediately
            GltfUserConfig.Builder b = GltfClientConfig.get().toBuilder();
            b.defaultWorldSpace = true;
            b.defaultSnap = GltfUserConfig.DefaultSnap.BLOCK;
            b.snapBlockStep = 2.0;
            GltfClientConfig.update(b.build());
            assertNotNull(ui.scene());
            assertTrue(ui.worldMode(), "World space applied live");
            assertEquals(EditorUiController.SnapMode.BLOCK, ui.snap());
            assertEquals(2f, ui.gizmoSnapValues()[0]);
            ui.setWorldMode(false); // a user toggle survives until the defaults change again
            ui.scene();
            assertFalse(ui.worldMode());
            String id = ui.addProp(BOX, null, new Vector3d(0, 64, 0));
            ui.select(id);
            HeadlessImGuiBootstrap.FrameStats menus = HeadlessImGuiBootstrap.frame(access::renderPropMenuItems);
            assertTrue(menus.valid() && menus.vertices() > 0, "PropMenus with live chords drew");
            return version + ", settings vtx=" + f.vertices() + "; Rotate->Alt+K, Pivot->Alt+T (Translate unbound),"
                    + " Esc cancels; World/Block 2.0 live";
        });
    }

    @Test
    void f32NoLegacyBareKeyLabelsLeft() throws Exception {
        feature("F32", "UI strings: 0 'Alt+S / S' / 'Ctrl+Shift+G', Settings... entry present", () -> {
            Map<String, List<String>> client = stringConstants(mainClassesRoot().resolve("com/flashbackgltf/client"));
            List<String> offenders = new ArrayList<>();
            int settings = 0;
            for (var e : client.entrySet()) {
                for (String str : e.getValue()) {
                    if (str.contains("Alt+S / S") || str.contains("Ctrl+Shift+G") || str.contains("Ctrl+Shift+\u0001")
                            || str.equals("Gizmo: Translate (T)") || str.equals("Gizmo: Rotate (R)")) {
                        offenders.add(e.getKey() + ": " + str);
                    }
                    settings += str.equals("Settings...") || str.contains("glTF Settings") ? 1 : 0;
                }
            }
            assertEquals(List.of(), offenders);
            assertTrue(settings >= 2, "Settings... menu item + window title: " + settings);
            for (ActionSlot s : ActionSlot.values()) {
                assertTrue(GltfUserConfig.DEFAULTS.chord(s).startsWith("Alt+"), s.name());
            }
            return client.size() + " client classes: 0 legacy bare-key labels; " + settings + " Settings strings";
        });
    }

    static com.google.gson.JsonObject ourModJson() throws IOException {
        var urls = FeaturePassMatrixTest.class.getClassLoader().getResources("fabric.mod.json");
        while (urls.hasMoreElements()) {
            try (InputStream in = urls.nextElement().openStream()) {
                com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(
                        new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                if (o.has("id") && o.get("id").getAsString().equals("flashback_gltf")) {
                    return o;
                }
            }
        }
        throw new AssertionError("flashback_gltf fabric.mod.json not on the classpath");
    }

    @Test
    void f33OptionalModMenuEntrypoint() throws Exception {
        feature("F33", "ModMenu: optional entrypoint + suggests, ModMenuApi implemented", () -> {
            com.google.gson.JsonObject mod = ourModJson();
            var mm = mod.getAsJsonObject("entrypoints").getAsJsonArray("modmenu");
            assertEquals("com.flashbackgltf.client.compat.FlashbackGltfModMenuApi", mm.get(0).getAsString());
            assertEquals("*", mod.getAsJsonObject("suggests").get("modmenu").getAsString());
            assertFalse(mod.getAsJsonObject("depends").has("modmenu"), "never a hard dependency");
            Class<?> api = Class.forName("com.flashbackgltf.client.compat.FlashbackGltfModMenuApi", false,
                    FeaturePassMatrixTest.class.getClassLoader());
            assertTrue(com.terraformersmc.modmenu.api.ModMenuApi.class.isAssignableFrom(api));
            ClassModel cm = ClassFile.of().parse(Files.readAllBytes(mainClassesRoot()
                    .resolve("com/flashbackgltf/client/compat/FlashbackGltfModMenuApi.class")));
            assertTrue(cm.methods().stream().anyMatch(m -> m.methodName().stringValue().equals("getModConfigScreenFactory")));
            return "entrypoint modmenu -> FlashbackGltfModMenuApi (ModMenuApi), suggests modmenu *, not in depends";
        });
    }

    @Test
    void f34SquareModIcon() throws Exception {
        feature("F34", "Mod icon: assets/flashback_gltf/icon.png 256x256 PNG", () -> {
            com.google.gson.JsonObject mod = ourModJson();
            String path = mod.get("icon").getAsString();
            assertEquals("assets/flashback_gltf/icon.png", path);
            byte[] png;
            try (InputStream in = EditorUiController.class.getClassLoader().getResourceAsStream(path)) {
                assertNotNull(in, path + " on the classpath");
                png = in.readAllBytes();
            }
            byte[] sig = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
            assertTrue(Arrays.equals(sig, Arrays.copyOf(png, 8)), "PNG signature");
            java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
            assertNotNull(img, "decodes");
            assertEquals(256, img.getWidth());
            assertEquals(256, img.getHeight());
            return png.length + " bytes, " + img.getWidth() + "x" + img.getHeight() + " (square: ModMenu FabricIconHandler OK)";
        });
    }

    @Test
    void f35EveryUserSettingRoundTripsAndApplies() throws Exception {
        feature("F35", "All 21 user settings round-trip + apply (controller, router, hot-reload)", () -> {
            GltfUserConfig.Builder b = GltfUserConfig.DEFAULTS.toBuilder();
            b.keyTranslate = "1";
            b.keyRotate = "2";
            b.keyScale = "3";
            b.keyToggleInspector = "I";
            b.keyToggleSpace = "O";
            b.keyTogglePivot = "";
            b.defaultInterpolation = InterpolationMode.EASE_IN_OUT;
            b.defaultAddScope = GltfUserConfig.DefaultAddScope.ALL_SCENES;
            b.defaultPivot = GltfUserConfig.DefaultPivot.MODEL_ORIGIN;
            b.defaultWorldSpace = true;
            b.defaultAutoKey = false;
            b.defaultCastShadow = false;
            b.defaultSnap = GltfUserConfig.DefaultSnap.FINE;
            b.snapFineStep = 0.125;
            b.snapBlockStep = 4.0;
            b.snapRotateDegrees = 30.0;
            b.snapScaleStep = 0.25;
            b.frontPlaceDistance = 7.5;
            b.hotReloadEnabled = false;
            b.hotReloadIntervalTicks = 20;
            b.showSelectionBox = false;
            GltfUserConfig custom = b.build();
            var components = GltfUserConfig.class.getRecordComponents();
            assertEquals(21, components.length);
            for (var c : components) {
                assertFalse(java.util.Objects.equals(c.getAccessor().invoke(custom), c.getAccessor().invoke(GltfUserConfig.DEFAULTS)),
                        c.getName() + " differs from the default (round trip covers it)");
            }
            Path file = dir.resolve("config/" + GltfClientConfig.FILE_NAME);
            GltfConfigIo.save(file, custom);
            assertEquals(custom, GltfConfigIo.load(file));

            // controller
            EditorUiController c = new EditorUiController(() -> scene, () -> custom);
            assertNotNull(c.scene());
            assertEquals(PivotMode.MODEL_ORIGIN, c.pivotMode());
            assertTrue(c.worldMode());
            assertFalse(c.autoKey());
            assertEquals(EditorUiController.SnapMode.SIXTEENTH, c.snap());
            assertEquals(0.125f, c.snapTranslateStep());
            assertEquals(4f, c.snapTranslateStep(EditorUiController.SnapMode.BLOCK));
            c.setGizmoOp(GizmoOp.ROTATE);
            assertEquals(30f, c.gizmoSnapValues()[0]);
            c.setGizmoOp(GizmoOp.SCALE);
            assertEquals(0.25f, c.gizmoSnapValues()[0]);
            assertFalse(c.showSelectionBox());
            assertEquals(PropScope.ALL_SCENES, c.defaultAddScope());
            UiHeadlessAccess access = new UiHeadlessAccess(c);
            access.openAddDialog();
            assertEquals(PropScope.ALL_SCENES, access.addDialogScope(), "Add dialog starts in All Scenes");
            String id = c.addProp(BOX, null, new Vector3d(0, 64, 0));
            assertFalse(scene.findProp(id).prop().castShadow);
            assertTrue(c.setTransformKeyframe(id, 0, null));
            assertEquals(InterpolationMode.EASE_IN_OUT, scene.findProp(id).prop().transformKeyframes.get(0).interpolation());
            // front distance: same pivot, 3.0 vs 7.5 blocks -> 4.5 blocks apart along the view
            CameraPose cam = CameraPose.of(new Vector3d(0, 70, 0), new Quaternionf());
            GltfUserConfig.Builder near = custom.toBuilder();
            near.frontPlaceDistance = 3.0;
            GltfUserConfig nearCfg = near.build();
            EditorUiController c3 = new EditorUiController(() -> scene, () -> nearCfg);
            String other = c3.addProp(BOX, null, new Vector3d(0, 64, 0));
            assertTrue(c.placeInFrontOfCamera(id, cam, 0));
            assertTrue(c3.placeInFrontOfCamera(other, cam, 0));
            assertEquals(4.5, scene.findProp(id).prop().position.distance(scene.findProp(other).prop().position), 1e-6);
            // router
            KeyContext kc = KeyContext.of(new FrameInputSnapshot(true, false, false, true, false, false, false), false, custom);
            assertEquals(EditorShortcut.GIZMO_TRANSLATE, EditorKeyRouter.classify(kc, 49, "&", false, false, false, false, true));
            assertEquals(EditorShortcut.GIZMO_ROTATE, EditorKeyRouter.classify(kc, 50, "2", false, false, false, false, true));
            assertEquals(EditorShortcut.GIZMO_SCALE, EditorKeyRouter.classify(kc, 51, "3", false, false, false, false, true));
            assertEquals(EditorShortcut.TOGGLE_INSPECTOR, EditorKeyRouter.classify(kc, 73, "i", false, false, false, false, true));
            assertEquals(EditorShortcut.TOGGLE_SPACE, EditorKeyRouter.classify(kc, 79, "o", false, false, false, false, true));
            assertNull(EditorKeyRouter.classify(kc, 80, "p", false, false, false, false, true), "Pivot unbound");
            // hot-reload: disabled -> 0 polls; enabled every 20 ticks -> 5 polls in 100 ticks
            scene.setConfigSource(() -> custom);
            int before = scene.hotReloadPolls();
            for (int i = 0; i < 100; i++) {
                scene.clientTick();
            }
            assertEquals(before, scene.hotReloadPolls(), "hot-reload disabled");
            GltfUserConfig.Builder on = custom.toBuilder();
            on.hotReloadEnabled = true;
            GltfUserConfig onCfg = on.build();
            scene.setConfigSource(() -> onCfg);
            for (int i = 0; i < 100; i++) {
                scene.clientTick();
            }
            assertEquals(before + 5, scene.hotReloadPolls(), "every 20 ticks");
            scene.setConfigSource(null);
            return "21/21 fields round-trip; pivot/space/autokey/snap/steps/scope/shadow/interp/front 7.5/box applied;"
                    + " Alt+1/2/3/I/O routed, P unbound; hot-reload off -> 0, 20 ticks -> 5 polls / 100";
        });
    }
}
