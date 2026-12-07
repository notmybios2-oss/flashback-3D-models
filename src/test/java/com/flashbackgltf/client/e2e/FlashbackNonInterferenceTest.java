package com.flashbackgltf.client.e2e;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.client.config.GltfClientConfig;
import com.flashbackgltf.client.config.GltfSettingsScreen;
import com.flashbackgltf.client.config.KeybindCapture;
import com.flashbackgltf.client.scene.AssetLifecycleListener;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.SimulatedReplayEnvironment;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.client.ui.EditHistory;
import com.flashbackgltf.client.ui.EditorKeyRouter;
import com.flashbackgltf.client.ui.EditorKeyRouter.EditorShortcut;
import com.flashbackgltf.client.ui.EditorKeyRouter.KeyContext;
import com.flashbackgltf.client.ui.EditorUiController;
import com.flashbackgltf.client.ui.EditorUiController.GizmoOp;
import com.flashbackgltf.client.ui.FlashbackUndoTracker;
import com.flashbackgltf.client.ui.FlashbackUndoTracker.Side;
import com.flashbackgltf.client.ui.FrameInputSnapshot;
import com.flashbackgltf.client.ui.GizmoMath;
import com.flashbackgltf.client.ui.GltfEditorUi;
import com.flashbackgltf.client.ui.HistorySeq;
import com.flashbackgltf.client.ui.SelfTestAssets;
import com.flashbackgltf.client.ui.SelfTestSuite;
import com.flashbackgltf.client.ui.UiHeadlessAccess;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.persistence.GltfConfigIo;
import com.flashbackgltf.core.persistence.GltfUserConfig;
import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;
import com.flashbackgltf.core.timeline.InterpolationMode;
import imgui.moulberry90.ImGui;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.DirectMethodHandleDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Contract 2: the add-on never interferes with Flashback's expected behaviour ({@code N01..N13}).
 * Drives the REAL GLFW-time entry points of {@link GltfEditorUi} (the ones {@code MixinCustomImGuiImplGlfw}
 * calls from {@code glfwPollEvents()}), the pure {@link EditorKeyRouter}, and real native Dear ImGui with
 * no current context ({@code GImGui == NULL}) and a lethal assertion trap.
 */
class FlashbackNonInterferenceTest {

    // GLFW key codes
    static final int W = 87, A = 65, S = 83, D = 68, Z = 90, Q = 81, T = 84, R = 82, C = 67, V = 86, Y = 89, G = 71;
    static final int P = 80, K = 75, KEY_4 = 52;
    static final int SPACE = 32, ESCAPE = 256, RIGHT = 262, LEFT = 263, DOWN = 264, UP = 265, F1 = 290, F12 = 301;
    static final int LSHIFT = 340, LCTRL = 341;
    static final int PRESS = EditorKeyRouter.PRESS, REPEAT = EditorKeyRouter.REPEAT, RELEASE = EditorKeyRouter.RELEASE;

    /** Editor open, prop selected, mouse in the open viewport (no gizmo / panel capture). */
    static final FrameInputSnapshot SELECTED = new FrameInputSnapshot(true, false, false, true, false, false, false);
    /** Same, mouse over the gizmo / Properties window, keys selected, glTF clipboard active. */
    static final FrameInputSnapshot CAPTURE = new FrameInputSnapshot(true, false, false, true, true, true, true);
    static final FrameInputSnapshot POPUP = new FrameInputSnapshot(true, false, true, true, true, true, true);

    /** {shift, ctrl, alt} combinations. */
    static final boolean[][] MODS = {
        {false, false, false}, {true, false, false}, {false, true, false}, {false, false, true},
        {true, true, false}, {true, false, true}, {false, true, true}, {true, true, true}};

    static void check(String id, String name, PassMatrix.Body body) throws Exception {
        PassMatrix.record(id, name, body);
    }

    @AfterAll
    static void writeReport() throws IOException {
        PassMatrix.write();
    }

    @BeforeEach
    @AfterEach
    void resetEditorInput() {
        GltfEditorUi.onGlfwInactive();
        GltfClientConfig.setForTesting(GltfUserConfig.DEFAULTS);
    }

    // ------------------------------------------------------------------ GLFW event helpers

    /** One GLFW event exactly as Flashback delivers it: keyCallback head, then shouldPassToMinecraft. */
    static boolean event(int key, String name, int action, boolean movement, boolean shift, boolean ctrl, boolean alt) {
        GltfEditorUi.onGlfwKeyPress(key, action, name, movement, shift, ctrl, alt);
        if (action == RELEASE) {
            return false; // Flashback never routes RELEASE through shouldPassToMinecraft
        }
        return GltfEditorUi.shouldInterceptGlfwKey(key, name, movement, shift, ctrl, alt);
    }

    static boolean press(int key, String name, boolean movement, boolean shift, boolean ctrl, boolean alt) {
        return event(key, name, PRESS, movement, shift, ctrl, alt);
    }

    static void release(int key, String name, boolean movement) {
        event(key, name, RELEASE, movement, false, false, false);
    }

    static EditorKeyRouter router() {
        return UiHeadlessAccess.editorKeyRouter();
    }

    /** Drains the live router into a recording handler. */
    static List<String> drain(int frame) {
        List<String> out = new ArrayList<>();
        router().drain(frame, new EditorKeyRouter.Handler() {
            @Override public void undo() { out.add("UNDO"); }
            @Override public void redo() { out.add("REDO"); }
            @Override public void copy() { out.add("COPY"); }
            @Override public void paste() { out.add("PASTE"); }
            @Override public void gizmo(GizmoOp op) { out.add(op.name()); }
            @Override public void toggleInspector() { out.add("INSPECTOR"); }
            @Override public void toggleSpace() { out.add("SPACE"); }
            @Override public void togglePivot() { out.add("PIVOT"); }
        });
        return out;
    }

    static void selectSnapshot(FrameInputSnapshot snap) {
        UiHeadlessAccess.setFrameSnapshot(snap);
    }

    static String requireImGui() {
        String why = HeadlessImGuiBootstrap.ensure();
        Assumptions.assumeTrue(why == null, "headless ImGui unavailable: " + why);
        return "native ImGui " + ImGui.getVersion();
    }

    // ------------------------------------------------------------------ static "no ImGui at GLFW time" proof

    static ClassModel classModel(String internalName) throws IOException {
        try (InputStream in = FlashbackNonInterferenceTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
            assertNotNull(in, internalName);
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    /**
     * Walks every method reachable from the GLFW-time entry points inside our own classes and returns
     * each referenced owner outside them ("owner.name"). Lambda bodies are followed through invokedynamic.
     */
    static Set<String> reachableExternalRefs(Map<String, ClassModel> classes, Map<String, Set<String>> entries,
            Set<String> visited) {
        Set<String> external = new TreeSet<>();
        ArrayDeque<String[]> work = new ArrayDeque<>();
        entries.forEach((owner, names) -> names.forEach(n -> work.add(new String[] {owner, n, null})));
        while (!work.isEmpty()) {
            String[] m = work.poll();
            ClassModel cm = classes.get(m[0]);
            for (MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals(m[1])
                        || (m[2] != null && !mm.methodType().stringValue().equals(m[2]))) {
                    continue;
                }
                if (!visited.add(m[0] + "." + m[1] + mm.methodType().stringValue())) {
                    continue;
                }
                if (mm.code().isEmpty()) {
                    continue;
                }
                for (CodeElement e : mm.code().get()) {
                    String owner = null;
                    String name = null;
                    String desc = null;
                    if (e instanceof InvokeInstruction inv) {
                        owner = inv.owner().asInternalName();
                        name = inv.name().stringValue();
                        desc = inv.type().stringValue();
                    } else if (e instanceof FieldInstruction f) {
                        owner = f.owner().asInternalName();
                        name = f.name().stringValue();
                    } else if (e instanceof InvokeDynamicInstruction indy) {
                        for (var arg : indy.bootstrapArgs()) {
                            if (arg instanceof DirectMethodHandleDesc h) {
                                String o = h.owner().descriptorString();
                                o = o.substring(1, o.length() - 1);
                                if (classes.containsKey(o)) {
                                    work.add(new String[] {o, h.methodName(), h.lookupDescriptor()});
                                } else {
                                    external.add(o + "." + h.methodName());
                                }
                            }
                        }
                        continue;
                    }
                    if (owner == null) {
                        continue;
                    }
                    if (classes.containsKey(owner)) {
                        if (e instanceof InvokeInstruction) {
                            work.add(new String[] {owner, name, desc});
                        }
                    } else {
                        external.add(owner + "." + name);
                    }
                }
            }
        }
        return external;
    }

    /** Direct invocations of a library method (owner.name + descriptor). */
    static List<String> invocations(ClassModel cm, String method) {
        List<String> out = new ArrayList<>();
        for (MethodModel mm : cm.methods()) {
            if (!mm.methodName().stringValue().equals(method) || mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement e : mm.code().get()) {
                if (e instanceof InvokeInstruction inv) {
                    out.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ N01

    @Test
    void n01NullContextGlfwPollEventsTorture() throws Exception {
        check("N01", "GImGui == NULL glfwPollEvents torture (0 asserts, 0 ImGui refs)", () -> {
            String version = requireImGui();
            // (a) the trap is live and lethal: ImGui.getIO() with GImGui == NULL -> AssertionError
            int trapped = HeadlessImGuiBootstrap.assertionCount();
            AssertionError err = assertThrows(AssertionError.class,
                    () -> HeadlessImGuiBootstrap.withNullContext(() -> ImGui.getIO()));
            assertTrue(err.getMessage().contains("GImGui"), err.getMessage());
            assertEquals(trapped + 1, HeadlessImGuiBootstrap.assertionCount(), "trap counted the assertion");
            assertTrue(HeadlessImGuiBootstrap.frame(() -> ImGui.text("context restored")).valid(), "context restored");

            // (b) static proof: nothing reachable from the GLFW-time entry points references imgui.*
            String ui = "com/flashbackgltf/client/ui/GltfEditorUi";
            String router = "com/flashbackgltf/client/ui/EditorKeyRouter";
            String mixin = "com/flashbackgltf/mixin/MixinCustomImGuiImplGlfw";
            Map<String, ClassModel> classes = new HashMap<>();
            for (String c : List.of(ui, router, router + "$KeyContext", "com/flashbackgltf/client/ui/FrameInputSnapshot", mixin,
                    "com/flashbackgltf/client/config/GltfClientConfig")) {
                classes.put(c, classModel(c));
            }
            Set<String> visited = new HashSet<>();
            Set<String> ext = reachableExternalRefs(classes, Map.of(
                    ui, Set.of("shouldInterceptGlfwKey", "onGlfwKeyPress", "onGlfwInactive"),
                    mixin, Set.of("flashbackGltf$keepEditorKeys", "flashbackGltf$queueEditorKeys")), visited);
            List<String> imgui = ext.stream().filter(r -> r.startsWith("imgui/")).toList();
            assertTrue(imgui.isEmpty(), "ImGui / ImGuizmo referenced at GLFW time: " + imgui);
            assertTrue(visited.size() >= 10, "walked " + visited);
            // the Flashback callees are plain field reads (javap facts, pinned jar)
            ClassModel replayUi = classModel("com/moulberry/flashback/editor/ui/ReplayUI");
            assertEquals(List.of("com/moulberry/flashback/editor/ui/CustomImGuiImplGlfw.isGrabbed",
                    "com/moulberry/flashback/editor/ui/CustomImGuiImplGlfw.getMouseHandledBy"),
                    invocations(replayUi, "isMovingCamera"));
            assertEquals(List.of(), invocations(replayUi, "isActive"));
            assertEquals(List.of(), invocations(classModel("com/moulberry/flashback/editor/ui/ImGuiHelper"), "getEditingKeybind"));
            assertEquals(List.of(), invocations(classModel("com/moulberry/flashback/editor/ui/CustomImGuiImplGlfw"), "isGrabbed"));
            for (String r : ext) {
                if (r.startsWith("com/moulberry/")) {
                    assertTrue(Set.of("com/moulberry/flashback/editor/ui/ReplayUI.isMovingCamera",
                            "com/moulberry/flashback/editor/ui/ReplayUI.hasAnyPopupOpen",
                            "com/moulberry/flashback/editor/ui/ReplayUI.isActive",
                            "com/moulberry/flashback/editor/ui/ImGuiHelper.getEditingKeybind",
                            "com/moulberry/flashback/editor/ui/CustomImGuiImplGlfw.IS_APPLE").contains(r),
                            "unexpected Flashback call at GLFW time: " + r);
                }
            }

            // (c) runtime torture with GImGui == NULL
            int[] keys = {W, A, S, D, Z, Q, T, R, C, V, Y, G, SPACE, LSHIFT, LCTRL, ESCAPE, UP, DOWN, LEFT, RIGHT,
                290, 291, 292, 293, 294, 295, 296, 297, 298, 299, 300, F12};
            int before = HeadlessImGuiBootstrap.assertionCount();
            int[] calls = new int[1];
            HeadlessImGuiBootstrap.withNullContext(() -> {
                for (FrameInputSnapshot snap : new FrameInputSnapshot[] {FrameInputSnapshot.INACTIVE, SELECTED, CAPTURE, POPUP}) {
                    selectSnapshot(snap);
                    for (int key : keys) {
                        String us = key >= 'A' && key <= 'Z' ? String.valueOf((char) Character.toLowerCase(key)) : null;
                        String fr = key == W ? "z" : key == A ? "q" : key == Z ? "w" : key == Q ? "a" : us;
                        for (String name : new String[] {us, fr}) {
                            for (boolean[] m : MODS) {
                                for (boolean movement : new boolean[] {false, true}) {
                                    for (int action : new int[] {PRESS, REPEAT, RELEASE}) {
                                        event(key, name, action, movement, m[0], m[1], m[2]);
                                        calls[0]++;
                                    }
                                }
                            }
                        }
                    }
                    GltfEditorUi.onGlfwInactive();
                }
                // "no replay open": the mixin reports the inactive state, every key passes through
                for (int key : keys) {
                    assertFalse(press(key, null, false, false, true, false));
                    calls[0]++;
                }
            });
            assertEquals(before, HeadlessImGuiBootstrap.assertionCount(), "native ImGui assertions at GLFW time");
            assertFalse(UiHeadlessAccess.editorFailed(), "editor never disabled itself");
            assertEquals(FrameInputSnapshot.INACTIVE, GltfEditorUi.frameSnapshot());
            return version + ", trap fired on getIO(); " + calls[0] + " GLFW events with GImGui == NULL -> 0 assertions,"
                    + " 0 exceptions; " + visited.size() + " reachable methods, 0 imgui refs";
        });
    }

    // ------------------------------------------------------------------ N02

    @Test
    void n02SpectatorMovementNeverIntercepted() throws Exception {
        check("N02", "Spectator movement WASD / ZQSD / Space / Shift / Ctrl pass through", () -> {
            selectSnapshot(SELECTED);
            // {GLFW key, layout name}: QWERTY W A S D, AZERTY Z Q S D (= GLFW W A S D), Space, LShift, LCtrl
            Object[][] qwerty = {{W, "w"}, {A, "a"}, {S, "s"}, {D, "d"}, {SPACE, null}, {LSHIFT, null}, {LCTRL, null}};
            Object[][] azerty = {{W, "z"}, {A, "q"}, {S, "s"}, {D, "d"}, {SPACE, null}, {LSHIFT, null}, {LCTRL, null}};
            int routes = 0;
            for (Object[][] layout : new Object[][][] {qwerty, azerty}) {
                for (Object[] k : layout) {
                    int key = (Integer) k[0];
                    String name = (String) k[1];
                    for (boolean shift : new boolean[] {false, true}) { // Shift = fly down while moving
                        assertFalse(press(key, name, true, shift, false, false), "press " + key + "/" + name);
                        assertFalse(event(key, name, REPEAT, true, shift, false, false), "repeat " + key + "/" + name);
                        release(key, name, true);
                        routes += 2;
                    }
                }
                // diagonal flight: every movement key held at once, repeats included
                for (Object[] k : layout) {
                    assertFalse(press((Integer) k[0], (String) k[1], true, false, false, false));
                }
                assertTrue(router().hasHeldMovementKey());
                for (Object[] k : layout) {
                    assertFalse(event((Integer) k[0], (String) k[1], REPEAT, true, false, false, false));
                }
                for (Object[] k : layout) {
                    release((Integer) k[0], (String) k[1], true);
                }
                assertFalse(router().hasHeldMovementKey(), "every release observed");
            }
            assertEquals(0, router().queued(), "no editor shortcut queued");
            return routes + " movement press/repeat routes on QWERTY + AZERTY with a prop selected -> passToMinecraft";
        });
    }

    // ------------------------------------------------------------------ N03

    @Test
    void n03AzertySprintFlyNeverUndoes() throws Exception {
        check("N03", "AZERTY sprint-fly Z + LeftCtrl never triggers Undo", () -> {
            selectSnapshot(SELECTED);
            // hold Z (AZERTY forward = GLFW W, keyUp), then LeftCtrl (keySprint)
            assertFalse(press(W, "z", true, false, false, false));
            assertFalse(press(LCTRL, null, true, false, true, false));
            for (int i = 0; i < 5; i++) {
                assertFalse(event(W, "z", REPEAT, true, false, true, false), "Z repeat while sprinting");
            }
            assertFalse(press(D, "d", true, false, true, false), "sprint-strafe");
            release(W, "z", true);
            assertFalse(press(W, "z", true, false, true, false), "Ctrl+Z while D is still held");
            assertFalse(press(W, "z", true, true, true, false), "Ctrl+Shift+Z while D is still held");
            release(W, "z", true);
            release(D, "d", true);
            // LeftCtrl held first, then a movement key: sprint start, not an undo (Space is not a letter)
            assertFalse(press(SPACE, null, true, false, true, false));
            assertFalse(press(W, "z", true, false, true, false), "Ctrl+Z while Space is held");
            release(W, "z", true);
            release(SPACE, null, true);
            release(LCTRL, null, true);
            assertEquals(0, router().queued(), "no undo queued while flying");
            assertEquals(List.of(), drain(100));
            // mouse grabbed (isMovingCamera): never an editor key
            KeyContext grabbed = new KeyContext(CAPTURE, true, false, GltfUserConfig.DEFAULTS);
            for (boolean held : new boolean[] {false, true}) {
                assertNull(EditorKeyRouter.classify(grabbed, W, "z", true, held, false, true, false));
                assertNull(EditorKeyRouter.classify(grabbed, S, "s", true, held, false, false, false));
                assertNull(EditorKeyRouter.classify(grabbed, S, "s", true, held, false, false, true));
            }
            // landed: every movement key released -> Ctrl+Z is an undo again (exactly one)
            assertFalse(router().hasHeldMovementKey());
            assertTrue(press(W, "z", true, false, true, false), "AZERTY Ctrl+Z intercepted for the editor");
            release(W, "z", true);
            assertEquals(List.of("UNDO"), drain(101));
            return "sprint-fly Z+Ctrl, strafe, Space+Ctrl+Z, grabbed camera: 0 undos; after landing Ctrl+Z -> 1 UNDO";
        });
    }

    // ------------------------------------------------------------------ N04

    static String lower(int key) {
        return key >= 'A' && key <= 'Z' ? String.valueOf((char) Character.toLowerCase(key)) : null;
    }

    @Test
    void n04GizmoShortcutsCoexistWithMovement() throws Exception {
        check("N04", "Bare T/R/S/W/P/G never glTF keys; only Alt+<bound> (rebindable) fires", () -> {
            int[] tools = {T, R, S, W, P, G};
            // (a) bare keys: null under every selection / capture / movement / held combination (+ Shift)
            int bare = 0;
            for (boolean selected : new boolean[] {false, true}) {
                for (boolean capture : new boolean[] {false, true}) {
                    FrameInputSnapshot snap = new FrameInputSnapshot(true, false, false, selected, capture, true, true);
                    for (int k : tools) {
                        for (String name : new String[] {lower(k), null}) {
                            for (boolean movement : new boolean[] {false, true}) {
                                for (boolean held : new boolean[] {false, true}) {
                                    for (boolean shift : new boolean[] {false, true}) {
                                        assertNull(EditorKeyRouter.classify(KeyContext.of(snap, false), k, name, movement,
                                                held, shift, false, false), "bare " + (char) k);
                                        bare++;
                                    }
                                }
                            }
                        }
                    }
                    selectSnapshot(snap);
                    for (int k : tools) {
                        assertFalse(press(k, lower(k), k == S || k == W, false, false, false), "live bare " + (char) k);
                        release(k, lower(k), k == S || k == W);
                    }
                }
            }
            assertEquals(0, router().queued(), "no bare key queued");
            // (b) defaults: Alt+T / R / S / W / P with a selection, Alt+G even without one
            selectSnapshot(SELECTED);
            for (int k : tools) {
                assertTrue(press(k, lower(k), k == S || k == W, false, false, true), "Alt+" + (char) k);
                release(k, lower(k), k == S || k == W);
            }
            assertEquals(List.of("TRANSLATE", "ROTATE", "SCALE", "SPACE", "PIVOT", "INSPECTOR"), drain(200));
            selectSnapshot(new FrameInputSnapshot(true, false, false, false, false, false, false));
            assertTrue(press(G, "g", false, false, false, true), "Alt+G without a selection");
            release(G, "g", false);
            for (int k : new int[] {T, R, S, W, P}) {
                assertFalse(press(k, lower(k), false, false, false, true), "Alt+" + (char) k + " without a selection");
                release(k, lower(k), false);
            }
            assertEquals(List.of("INSPECTOR"), drain(201));
            // unmatched Alt chords pass through (Alt+Q, Alt+F4, Alt+1, bare Alt)
            selectSnapshot(SELECTED);
            for (int k : new int[] {Q, F1 + 3, 49, 342}) {
                assertFalse(press(k, lower(k), false, false, false, true), "unmatched Alt+" + k);
                release(k, lower(k), false);
            }
            // (c) custom rebinds through the live config: Translate -> K, Scale -> 4, Rotate unbound
            GltfUserConfig custom = GltfUserConfig.DEFAULTS.withActionKey(ActionSlot.TRANSLATE, "K").config()
                    .withActionKey(ActionSlot.SCALE, "4").config().withActionKey(ActionSlot.ROTATE, "").config();
            GltfClientConfig.setForTesting(custom);
            assertTrue(press(K, "k", false, false, false, true), "Alt+K");
            release(K, "k", false);
            assertTrue(press(KEY_4, "4", false, false, false, true), "Alt+4 (QWERTY)");
            release(KEY_4, "4", false);
            assertTrue(press(KEY_4, "'", false, false, false, true), "Alt+4 (AZERTY prints ')");
            release(KEY_4, "'", false);
            for (int k : new int[] {T, R, S}) {
                assertFalse(press(k, lower(k), false, false, false, true), "old Alt+" + (char) k + " after rebind");
                release(k, lower(k), false);
            }
            assertEquals(List.of("TRANSLATE", "SCALE", "SCALE"), drain(202));
            assertEquals("Gizmo: Translate (Alt+K)", EditorKeyRouter.gizmoOverlay(GizmoOp.TRANSLATE, custom));
            assertEquals("Gizmo: Rotate (Unbound)", EditorKeyRouter.gizmoOverlay(GizmoOp.ROTATE, custom));
            assertEquals("Gizmo: Scale (Alt+S)", EditorKeyRouter.gizmoOverlay(GizmoOp.SCALE, GltfUserConfig.DEFAULTS));
            // (d) AZERTY: Translate bound to Z fires on the physical AZERTY Z (GLFW 87, name "z"), not on GLFW 90 ("w")
            GltfUserConfig azerty = GltfUserConfig.DEFAULTS.withActionKey(ActionSlot.TRANSLATE, "Z").config();
            KeyContext az = KeyContext.of(SELECTED, false, azerty);
            assertEquals(EditorShortcut.GIZMO_TRANSLATE, EditorKeyRouter.classify(az, W, "z", true, false, false, false, true));
            assertEquals(EditorShortcut.TOGGLE_SPACE, EditorKeyRouter.classify(az, Z, "w", false, false, false, false, true));
            // (e) AltGr (Ctrl+Alt) and Alt+Shift never match, for every letter and digit
            int altGr = 0;
            for (int k = 48; k <= 90; k++) {
                for (boolean[] m : new boolean[][] {{false, true}, {true, false}, {true, true}}) {
                    assertNull(EditorKeyRouter.classify(KeyContext.of(CAPTURE, false), k, lower(k), false, false, m[0], m[1],
                            true), "AltGr/Alt+Shift " + k);
                    altGr++;
                }
            }
            // (f) text input or an active keybind capture suppresses every Alt+<bound>
            for (FrameInputSnapshot snap : new FrameInputSnapshot[] {
                    new FrameInputSnapshot(true, true, false, true, false, false, false),
                    new FrameInputSnapshot(true, false, false, true, false, false, false, true)}) {
                for (int k : tools) {
                    assertNull(EditorKeyRouter.classify(KeyContext.of(snap, false), k, lower(k), false, false, false, false, true));
                }
            }
            GltfClientConfig.setForTesting(GltfUserConfig.DEFAULTS);
            selectSnapshot(new FrameInputSnapshot(true, false, false, true, false, false, false, true));
            assertTrue(press(K, "k", false, false, false, false), "capture: the key goes to ImGui, not Minecraft");
            assertFalse(press(342, null, false, false, false, true), "capture: lone Alt still passes");
            assertEquals(0, router().queued(), "capture: no shortcut queued");
            assertEquals('K', router().pollCapture(), "capture: layout-aware key recorded");
            return bare + " bare routes null; Alt+T/R/S/W/P/G drained; rebind K/4/unbound, AZERTY Z, " + altGr
                    + " AltGr/Alt+Shift null; text input + capture suppress";
        });
    }

    // ------------------------------------------------------------------ N05

    @Test
    void n05PlaybackAndTimelineKeysNeverIntercepted() throws Exception {
        check("N05", "Space / arrows / Escape / F1..F12 never intercepted", () -> {
            int[] keys = {SPACE, LEFT, RIGHT, UP, DOWN, ESCAPE, F1, 291, 292, 293, 294, 295, 296, 297, 298, 299, 300, F12};
            int routes = 0;
            for (FrameInputSnapshot snap : new FrameInputSnapshot[] {SELECTED, CAPTURE, POPUP}) {
                selectSnapshot(snap);
                for (int key : keys) {
                    for (boolean[] m : MODS) {
                        for (boolean movement : new boolean[] {false, true}) {
                            assertFalse(press(key, null, movement, m[0], m[1], m[2]), "key " + key);
                            assertFalse(event(key, null, REPEAT, movement, m[0], m[1], m[2]), "repeat " + key);
                            release(key, null, movement);
                            for (boolean held : new boolean[] {false, true}) {
                                assertNull(EditorKeyRouter.classify(KeyContext.of(snap, false), key, null, movement, held,
                                        m[0], m[1], m[2]));
                            }
                            routes += 2;
                        }
                    }
                }
            }
            assertEquals(0, router().queued());
            return routes + " playback / timeline / F-key routes, 0 intercepted";
        });
    }

    // ------------------------------------------------------------------ N06

    @Test
    void n06ViewportClicksLeftToFlashback() throws Exception {
        check("N06", "Sky / closer block / closer entity clicks stay Flashback's", () -> {
            Bounds3f unit = new Bounds3f(-0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f);
            List<GizmoMath.PickCandidate> props = List.of(
                    new GizmoMath.PickCandidate("prop", new Matrix4d().translation(0, 0, -10), unit));
            Vector3d eye = new Vector3d();
            assertNull(GizmoMath.pick(eye, new Vector3d(0, 1, 0), props, Double.POSITIVE_INFINITY), "sky");
            assertNull(GizmoMath.pick(eye, new Vector3d(0, 0, -1), props, 4.0), "closer block");
            assertNull(GizmoMath.pick(eye, new Vector3d(0, 0, -1), props, 9.4), "closer entity (look target)");
            assertEquals("prop", GizmoMath.pick(eye, new Vector3d(0, 0, -1), props, 30.0), "positive control");
            // editor inactive: handleBasicInputs is never cancelled, no track height / timeline click stolen
            assertFalse(GltfEditorUi.handleViewportInput(null), "camera grab / ###EntityPopup untouched");
            assertFalse(GltfEditorUi.timelineClick(null, 100, 0f));
            assertEquals(0f, GltfEditorUi.extraTrackHeight());
            assertEquals(42, GltfEditorUi.adjustKeyJump(10, 42, true), "Up/Down key jump untouched");
            return "sky / block / entity -> unconsumed; prop in front -> picked; inactive editor consumes nothing";
        });
    }

    // ------------------------------------------------------------------ N07

    @TempDir
    Path dir;

    @Test
    void n07FlashbackNativeUndoRedoUntouched() throws Exception {
        check("N07", "Flashback native undo/redo runs when glTF history is empty/older", () -> {
            assertFalse(GltfEditorUi.timelineUndo(), "inactive editor -> EditorScene.undo runs natively");
            assertFalse(GltfEditorUi.timelineRedo(), "inactive editor -> EditorScene.redo runs natively");
            assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseUndo(false, EditHistory.NONE, true, HistorySeq.next()),
                    "empty glTF history");
            assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseRedo(false, EditHistory.NONE, false, true,
                    HistorySeq.next(), false), "empty glTF redo");
            Fixture f = new Fixture(dir);
            f.ui.addProp(FeaturePassMatrixTest.BOX, null, new Vector3d());
            long gltf = f.ui.peekUndoSeq();
            long newerFlashback = HistorySeq.next();
            assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseUndo(f.ui.canUndo(), gltf, true, newerFlashback),
                    "glTF edit older than Flashback's");
            assertEquals(Side.NONE, FlashbackUndoTracker.chooseUndo(false, EditHistory.NONE, false, EditHistory.NONE));
            return "inactive -> native; empty / older glTF history -> FLASHBACK side";
        });
    }

    // ------------------------------------------------------------------ N08

    static final class Fixture {
        final FeaturePassMatrixTest.FakeEnv env;
        final ClientSceneController scene;
        final EditorUiController ui;

        Fixture(Path dir) throws IOException {
            Path models = Files.createDirectories(dir.resolve(ClientSceneController.MODELS_DIR));
            Files.write(models.resolve(FeaturePassMatrixTest.BOX), SelfTestAssets.offOriginBoxGlb());
            env = new FeaturePassMatrixTest.FakeEnv(dir);
            scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
            ui = new EditorUiController(() -> scene);
            open(FeaturePassMatrixTest.UUID_A);
        }

        void open(String uuid) {
            env.uuid = uuid;
            scene.clientTick();
            assertEquals(uuid, scene.getActiveReplayUuid());
        }
    }

    static Map<String, String> tree(Path root) throws IOException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                out.put(root.relativize(p).toString().replace('\\', '/'),
                        Files.size(p) + "@" + Files.getLastModifiedTime(p).toMillis());
            }
        }
        return out;
    }

    @Test
    void n08EditorStatesNeverTouched() throws Exception {
        check("N08", "Flashback editor_states/<uuid>.json never written", () -> {
            Path states = Files.createDirectories(dir.resolve("editor_states"));
            byte[] a = "{\"flashback\":\"A\"}".getBytes(StandardCharsets.UTF_8);
            byte[] b = "{\"flashback\":\"B\"}".getBytes(StandardCharsets.UTF_8);
            Files.write(states.resolve(FeaturePassMatrixTest.UUID_A + ".json"), a);
            Files.write(states.resolve(FeaturePassMatrixTest.UUID_B + ".json"), b);
            Map<String, String> before = tree(states);
            Fixture f = new Fixture(dir);
            EditorUiController ui = f.ui;
            String id = ui.addProp(FeaturePassMatrixTest.BOX, null, new Vector3d(1, 64, 1));
            String shared = ui.addProp(FeaturePassMatrixTest.BOX, "street", new Vector3d(4, 64, 1));
            assertTrue(ui.rename(id, "lamp"));
            assertTrue(ui.setTransformKeyframe(id, 0, InterpolationMode.SMOOTH));
            assertTrue(ui.setTransformKeyframe(id, 20, InterpolationMode.LINEAR));
            assertTrue(ui.setVisibilityKeyframe(shared, 10, false));
            assertTrue(ui.undo());
            assertTrue(ui.redo());
            assertTrue(ui.delete(id));
            f.open(FeaturePassMatrixTest.UUID_B);
            f.open(FeaturePassMatrixTest.UUID_A);
            assertTrue(ui.delete(shared));
            Map<String, String> after = tree(states);
            assertEquals(before, after, "editor_states listing / sizes / mtimes");
            assertArrayEquals(a, Files.readAllBytes(states.resolve(FeaturePassMatrixTest.UUID_A + ".json")));
            assertArrayEquals(b, Files.readAllBytes(states.resolve(FeaturePassMatrixTest.UUID_B + ".json")));
            Map<String, String> all = tree(dir);
            List<String> ours = all.keySet().stream().filter(p -> !p.startsWith("editor_states/")).toList();
            assertTrue(ours.stream().allMatch(p -> p.startsWith("gltf_states/") || p.startsWith("gltf_scenes/")
                    || p.startsWith(ClientSceneController.MODELS_DIR + "/")), ours.toString());
            assertTrue(ours.stream().anyMatch(p -> p.startsWith("gltf_states/")), "positive control: sidecar written");
            return "add/shared/rename/keyframes/undo/redo/delete/replay switch: editor_states byte-identical; writes only "
                    + ours.stream().filter(p -> !p.startsWith(ClientSceneController.MODELS_DIR)).toList();
        });
    }

    // ------------------------------------------------------------------ N09

    @Test
    void n09ExportF1OutsideReplayZeroInterference() throws Exception {
        check("N09", "Export / F1 / outside replay: hidden, INACTIVE, 100% pass-through", () -> {
            assertFalse(GizmoMath.editorVisible(true, true, false, true), "exporting");
            assertFalse(GizmoMath.editorVisible(true, false, true, true), "F1 hideGui");
            assertFalse(GizmoMath.editorVisible(false, false, false, true), "outside replay");
            assertFalse(GizmoMath.editorVisible(true, false, false, false), "replay UI inactive");
            assertTrue(GizmoMath.editorVisible(true, false, false, true), "positive control");
            // a stale active snapshot is reset by the frame hook when the editor is not active
            selectSnapshot(CAPTURE);
            GltfEditorUi.renderOverlay();
            assertEquals(FrameInputSnapshot.INACTIVE, GltfEditorUi.frameSnapshot(), "hook D resets when inactive");
            selectSnapshot(CAPTURE);
            GltfEditorUi.onGlfwInactive();
            assertEquals(FrameInputSnapshot.INACTIVE, GltfEditorUi.frameSnapshot(), "GLFW hook resets when inactive");
            int routes = 0;
            for (int key = 32; key <= EditorKeyRouter.LAST_KEY; key++) {
                String name = key >= 'A' && key <= 'Z' ? String.valueOf((char) Character.toLowerCase(key)) : null;
                for (boolean[] m : MODS) {
                    for (boolean movement : new boolean[] {false, true}) {
                        assertFalse(press(key, name, movement, m[0], m[1], m[2]), "key " + key);
                        release(key, name, movement);
                        routes++;
                    }
                }
            }
            assertEquals(0, router().queued());
            assertEquals(List.of(), drain(300));
            return routes + " key routes while INACTIVE -> 0 intercepted, 0 queued; editorVisible false for export/F1/outside";
        });
    }

    // ------------------------------------------------------------------ N10

    @Test
    void n10SelfTestSuiteCoversNonInterference() throws Exception {
        check("N10", "In-game self-test includes movement + sprint-fly checks", () -> {
            SelfTestSuite.Report r = SelfTestSuite.run(Files.createTempDirectory(dir, "selftest"), null);
            for (String id : List.of("S10", "S12")) {
                SelfTestSuite.Check c = r.checks().stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
                assertNotNull(c, id + " present");
                assertTrue(c.passed(), id + ": " + c.detail());
            }
            assertTrue(r.allPassed(), r.checks().stream().filter(c -> !c.passed()).map(SelfTestSuite.Check::id).toList().toString());
            return r.passed() + "/" + r.total() + " self-test checks incl. S10 routing + S12 movement / sprint-fly";
        });
    }

    // ------------------------------------------------------------------ N11 / N12 Flashback scenes (M9)

    static final String EDITOR_STATE = "com/moulberry/flashback/state/EditorState";
    static final Set<String> STAMPED_LOCK_API = Set.of("acquireRead", "acquireWrite", "getScenes", "getCurrentScene");

    @Test
    void n11NoStampedLockCallsAnywhere() throws Exception {
        check("N11", "0 refs to EditorState.acquireRead/acquireWrite/getScenes/getCurrentScene", () -> {
            Path root = FeaturePassMatrixTest.mainClassesRoot().resolve("com/flashbackgltf");
            List<String> offenders = new ArrayList<>();
            int classes = 0;
            int invokes = 0;
            boolean sceneIndexRead = false;
            try (Stream<Path> files = Files.walk(root)) {
                for (Path p : files.filter(x -> x.toString().endsWith(".class")).sorted().toList()) {
                    ClassModel cm = ClassFile.of().parse(Files.readAllBytes(p));
                    classes++;
                    for (MethodModel mm : cm.methods()) {
                        if (mm.code().isEmpty()) {
                            continue;
                        }
                        for (CodeElement e : mm.code().get()) {
                            String owner = null;
                            String name = null;
                            if (e instanceof InvokeInstruction inv) {
                                invokes++;
                                owner = inv.owner().asInternalName();
                                name = inv.name().stringValue();
                            } else if (e instanceof InvokeDynamicInstruction indy) {
                                for (var arg : indy.bootstrapArgs()) {
                                    if (arg instanceof DirectMethodHandleDesc h) {
                                        String o = h.owner().descriptorString();
                                        if (o.equals("L" + EDITOR_STATE + ";") && STAMPED_LOCK_API.contains(h.methodName())) {
                                            offenders.add(cm.thisClass().asInternalName() + " (method ref) " + h.methodName());
                                        }
                                    }
                                }
                                continue;
                            }
                            if (EDITOR_STATE.equals(owner)) {
                                if (STAMPED_LOCK_API.contains(name)) {
                                    offenders.add(cm.thisClass().asInternalName() + "." + mm.methodName().stringValue()
                                            + " -> " + name);
                                }
                                sceneIndexRead |= name.equals("getSceneIndex");
                            }
                        }
                    }
                }
            }
            assertEquals(List.of(), offenders, "StampedLock is not reentrant: these calls could deadlock the client");
            assertTrue(classes > 50, "scanned " + classes + " classes");
            assertTrue(sceneIndexRead, "positive control: the lock-free getSceneIndex() read is found");
            ClassModel accessor = classModel("com/flashbackgltf/mixin/EditorStateAccessor");
            assertTrue(accessor.methods().stream().anyMatch(m -> m.methodName().stringValue().equals("flashbackGltf$getScenes")),
                    "EditorStateAccessor present");
            return classes + " classes / " + invokes + " invokes scanned: 0 StampedLock refs; EditorStateAccessor + getSceneIndex() used";
        });
    }

    @Test
    void n12SceneLifecycleNeverTouchesEditorStates() throws Exception {
        check("N12", "Scene create/switch/rename/delete/restore + v1 migration: editor_states untouched", () -> {
            String uuid = FeaturePassMatrixTest.UUID_A;
            Path root = Files.createDirectories(dir.resolve("n12"));
            Path models = Files.createDirectories(root.resolve(ClientSceneController.MODELS_DIR));
            Files.write(models.resolve(FeaturePassMatrixTest.BOX), SelfTestAssets.offOriginBoxGlb());
            // (a) editor_states absent: must never be created
            SimulatedReplayEnvironment env = new SimulatedReplayEnvironment(root, uuid);
            ClientSceneController scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
            EditorUiController ui = new EditorUiController(() -> scene);
            scene.clientTick();
            String a = ui.addProp(FeaturePassMatrixTest.BOX, null, new Vector3d(0, 64, 0));
            env.createScene("Scene 2");
            scene.clientTick();
            ui.addProp(FeaturePassMatrixTest.BOX, null, new Vector3d(1, 64, 0));
            env.renameCurrent("Ending Cut");
            scene.clientTick();
            env.deleteCurrent();
            scene.clientTick();
            ui.restoreDeletedScene(scene.getTrashedSceneBuckets().get(0));
            env.startExport(0);
            scene.evaluateVisibleProps();
            env.endExport();
            scene.clientTick();
            scene.close();
            assertFalse(Files.exists(root.resolve("editor_states")), "editor_states never created");

            // (b) editor_states pre-existing + a v1 sidecar: byte-identical after migration (.v1.bak) + lifecycle
            Path states = Files.createDirectories(root.resolve("editor_states"));
            byte[] fb = "{\"scenes\":[{\"name\":\"Scene 1\"}],\"sceneIndex\":0}".getBytes(StandardCharsets.UTF_8);
            Files.write(states.resolve(uuid + ".json"), fb);
            SidecarStore store = new SidecarStore(root);
            Files.writeString(store.replayPath(uuid), "{\"schemaVersion\": 1, \"props\": [{\"id\": \"old\", \"assetPath\": \""
                    + FeaturePassMatrixTest.BOX + "\"}]}");
            Files.deleteIfExists(store.replayBackupPath(uuid));
            Map<String, String> before = tree(states);
            SimulatedReplayEnvironment env2 = new SimulatedReplayEnvironment(root, uuid);
            ClientSceneController scene2 = new ClientSceneController(env2, AssetLifecycleListener.NONE);
            EditorUiController ui2 = new EditorUiController(() -> scene2);
            scene2.clientTick();
            assertNotNull(scene2.findProp("old"), "v1 prop migrated into Scene 1");
            ui2.rename("old", "migrated");
            assertTrue(Files.exists(store.replayBackupPath(uuid)), ".v1.bak written on first save");
            env2.createScene("Scene 2");
            scene2.clientTick();
            env2.switchTo(0);
            scene2.clientTick();
            scene2.close();
            assertEquals(before, tree(states));
            assertArrayEquals(fb, Files.readAllBytes(states.resolve(uuid + ".json")));
            List<String> ours = tree(root).keySet().stream()
                    .filter(x -> !x.startsWith("editor_states/") && !x.startsWith(ClientSceneController.MODELS_DIR + "/")).toList();
            assertTrue(ours.stream().allMatch(x -> x.startsWith("gltf_states/") || x.startsWith("gltf_scenes/")), ours.toString());

            // (c) GLFW-time + movement guarantees unchanged with a multi-scene replay open
            selectSnapshot(SELECTED);
            int asserts = HeadlessImGuiBootstrap.assertionCount();
            boolean[] intercepted = {false};
            Runnable movement = () -> {
                for (int key : new int[] {W, A, S, D, SPACE, LSHIFT, LCTRL}) {
                    intercepted[0] |= press(key, null, true, false, false, false);
                    release(key, null, true);
                }
            };
            if (HeadlessImGuiBootstrap.ensure() == null) {
                HeadlessImGuiBootstrap.withNullContext(movement);
            } else {
                movement.run();
            }
            assertFalse(intercepted[0], "spectator movement passes through");
            assertEquals(asserts, HeadlessImGuiBootstrap.assertionCount(), "0 GImGui == NULL assertions");
            return "editor_states never created (absent) / byte-identical (present); writes only " + ours
                    + "; movement + null-context clean";
        });
    }

    // ------------------------------------------------------------------ N13 settings UI isolation (M10)

    static final String MODMENU_API = "com/flashbackgltf/client/compat/FlashbackGltfModMenuApi";

    /** Every UTF-8 constant of a class (class names, descriptors, strings). */
    static List<String> utf8(ClassModel cm) {
        List<String> out = new ArrayList<>();
        for (var e : cm.constantPool()) {
            if (e instanceof java.lang.classfile.constantpool.Utf8Entry u) {
                out.add(u.stringValue());
            }
        }
        return out;
    }

    @Test
    void n13SettingsUiIsolatedFromImGuiAndModMenu() throws Exception {
        check("N13", "Settings screen / ModMenu: 0 ImGui/Flashback refs, ModMenu isolated", () -> {
            Path root = FeaturePassMatrixTest.mainClassesRoot();
            List<String> imguiOffenders = new ArrayList<>();
            List<String> modmenuOffenders = new ArrayList<>();
            int isolated = 0;
            int scanned = 0;
            boolean apiRefsModMenu = false;
            try (Stream<Path> files = Files.walk(root.resolve("com/flashbackgltf"))) {
                for (Path p : files.filter(x -> x.toString().endsWith(".class")).sorted().toList()) {
                    ClassModel cm = ClassFile.of().parse(Files.readAllBytes(p));
                    String name = cm.thisClass().asInternalName();
                    List<String> pool = utf8(cm);
                    scanned++;
                    boolean settingsUi = name.startsWith("com/flashbackgltf/client/config/") || name.equals(MODMENU_API)
                            || name.startsWith(MODMENU_API + "$");
                    if (settingsUi) {
                        isolated++;
                        for (String u : pool) {
                            if (u.contains("imgui/") || u.contains("com/moulberry/flashback/")) {
                                imguiOffenders.add(name + ": " + u);
                            }
                        }
                    }
                    boolean mm = pool.stream().anyMatch(u -> u.contains("com/terraformersmc/modmenu/"));
                    if (name.equals(MODMENU_API)) {
                        apiRefsModMenu = mm;
                    } else if (mm) {
                        modmenuOffenders.add(name);
                    }
                }
            }
            assertEquals(List.of(), imguiOffenders, "settings UI must load with GImGui == NULL / no Flashback");
            assertEquals(List.of(), modmenuOffenders, "only FlashbackGltfModMenuApi may reference ModMenu");
            assertTrue(apiRefsModMenu, "positive control: FlashbackGltfModMenuApi implements ModMenuApi");
            assertTrue(isolated >= 4, "settings classes scanned: " + isolated);
            ClassModel screen = classModel("com/flashbackgltf/client/config/GltfSettingsScreen");
            assertEquals("net/minecraft/client/gui/screens/options/OptionsSubScreen", screen.superclass().get().asInternalName());

            // (c) no replay, no editor, GImGui == NULL: load / edit / capture / save the settings
            Path cfgFile = dir.resolve("config").resolve(GltfClientConfig.FILE_NAME);
            int asserts = HeadlessImGuiBootstrap.assertionCount();
            List<String> log = new ArrayList<>();
            Runnable titleScreen = () -> {
                GltfClientConfig.init(cfgFile);
                KeybindCapture cap = new KeybindCapture();
                cap.begin(ActionSlot.ROTATE);
                GltfUserConfig c = GltfSettingsScreen.KeyInput.apply(cap, GltfClientConfig.get(), 342, null); // lone Alt
                c = GltfSettingsScreen.KeyInput.apply(cap, c, T, "t"); // T taken by Translate -> moves
                log.add(cap.status());
                cap.begin(ActionSlot.SCALE);
                c = GltfSettingsScreen.KeyInput.apply(cap, c, 256, null); // Escape cancels
                cap.begin(ActionSlot.TOGGLE_PIVOT);
                c = GltfSettingsScreen.KeyInput.apply(cap, c, 261, null); // Delete unbinds
                GltfClientConfig.update(c);
                GltfClientConfig.resetToDefaults();
                GltfClientConfig.update(c);
            };
            if (HeadlessImGuiBootstrap.ensure() == null) {
                HeadlessImGuiBootstrap.withNullContext(titleScreen);
            } else {
                titleScreen.run();
            }
            assertEquals(asserts, HeadlessImGuiBootstrap.assertionCount(), "0 GImGui == NULL assertions");
            GltfUserConfig saved = GltfConfigIo.load(cfgFile);
            assertEquals("T", saved.keyRotate());
            assertEquals("", saved.keyTranslate(), "conflicting Translate unbound");
            assertEquals("S", saved.keyScale(), "Escape kept Scale");
            assertEquals("", saved.keyTogglePivot(), "Delete unbound Pivot");
            assertEquals(saved, GltfClientConfig.get());
            assertTrue(log.get(0).contains("Unbound conflicting shortcut: Translate Gizmo"), log.get(0));
            assertNull(GltfClientConfig.lastSaveError());
            return scanned + " classes: " + isolated + " settings/ModMenu classes with 0 imgui/flashback refs, ModMenu only in"
                    + " FlashbackGltfModMenuApi; title-screen edit+save with GImGui == NULL OK";
        });
    }
}
