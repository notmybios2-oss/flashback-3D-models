package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.ui.EditHistory.PropChange;
import com.flashbackgltf.client.ui.EditHistory.PropState;
import com.flashbackgltf.client.ui.EditHistory.Transaction;
import com.flashbackgltf.client.ui.EditorKeyRouter.EditorShortcut;
import com.flashbackgltf.client.ui.EditorKeyRouter.KeyContext;
import com.flashbackgltf.client.ui.FlashbackUndoTracker.Side;
import com.flashbackgltf.core.asset.AssetResourceResolver;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfLoadException;
import com.flashbackgltf.core.asset.GltfLoader;
import com.flashbackgltf.core.math.Bounds3d;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.client.scene.AssetLifecycleListener;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.SimulatedReplayEnvironment;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.PropScope;
import com.flashbackgltf.core.persistence.ResolvedProp;
import com.flashbackgltf.core.persistence.TrashedSceneBucket;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * The editor self-test checks (pure Java: no Minecraft / ImGui / GLFW). Run in-game by
 * {@code ClientSelfTestRunner} ("glTF -&gt; Run Automated Self-Test") against a temporary sandbox and by
 * the unit tests. Every check is isolated: an exception fails that check only.
 */
public final class SelfTestSuite {

    /** Tolerance (blocks) of the pivot / placement checks. */
    public static final double EPS = 1e-4;

    /** One check result. */
    public record Check(String id, String name, boolean passed, String detail) {
    }

    /** All results in run order. */
    public record Report(List<Check> checks) {
        public Report {
            checks = List.copyOf(checks);
        }

        public int passed() {
            return (int) checks.stream().filter(Check::passed).count();
        }

        public int total() {
            return checks.size();
        }

        public boolean allPassed() {
            return passed() == total();
        }
    }

    @FunctionalInterface
    interface Body {
        String run() throws Exception;
    }

    private SelfTestSuite() {
    }

    /** Runs a check: a returned string is the PASS detail; a thrown exception / AssertionError is a FAIL. */
    static Check check(String id, String name, Body body) {
        try {
            return new Check(id, name, true, body.run());
        } catch (Exception | AssertionError e) {
            return new Check(id, name, false, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    static void require(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    static void near(double expected, double actual, String what) {
        require(Math.abs(expected - actual) <= EPS, what + ": expected " + expected + " got " + actual);
    }

    static final AssetResourceResolver NO_EXTERNAL = new AssetResourceResolver() {
        @Override
        public String describe() {
            return "self-test (embedded)";
        }

        @Override
        public byte[] read(String relativeUri) throws GltfLoadException {
            throw new GltfLoadException("self-test assets have no external resources: " + relativeUri);
        }
    };

    /** Loads a GLB from memory. */
    public static GltfAsset load(byte[] glb, String name) throws GltfLoadException {
        return GltfLoader.loadGlb(glb, name, NO_EXTERNAL);
    }

    /** Evaluates a prop on a fresh posed instance at {@code tick}. */
    public static PosedInstance pose(GltfAsset asset, PropDefinition prop, double tick) {
        PoseEvaluator ev = new PoseEvaluator(asset);
        PosedInstance inst = ev.newInstance();
        ev.evaluate(prop, tick, inst);
        return inst;
    }

    public static Vector3d center(Bounds3d b) {
        return new Vector3d((b.minX() + b.maxX()) * 0.5, (b.minY() + b.maxY()) * 0.5, (b.minZ() + b.maxZ()) * 0.5);
    }

    static PropDefinition prop(Vector3d pos, Quaternionf rot, Vector3f scale) {
        PropDefinition p = new PropDefinition();
        p.assetPath = "selftest.glb";
        p.position = new Vector3d(pos);
        p.rotation = new Quaternionf(rot);
        p.scale = new Vector3f(scale);
        return p;
    }

    /**
     * Simulates one gizmo drag: builds the pivot gizmo matrix, applies {@code dragWorld} (a world-space
     * operation around the gizmo, like ImGuizmo does) and decomposes back into the prop.
     */
    static PropDefinition drag(PropDefinition p, Vector3f localPivot, org.joml.Matrix4f dragWorld) {
        float[] m = GizmoMath.modelMatrixWithPivot(p.position, p.rotation, p.scale, localPivot, 0, 0, 0, new float[16]);
        org.joml.Matrix4f model = new org.joml.Matrix4f().set(m);
        // ImGuizmo rotates / scales around the gizmo origin: T(o) * op * T(-o) * model
        Vector3f o = model.getTranslation(new Vector3f());
        org.joml.Matrix4f out = new org.joml.Matrix4f().translation(o).mul(dragWorld).translate(-o.x, -o.y, -o.z).mul(model);
        Vector3d np = new Vector3d();
        Quaternionf nr = new Quaternionf();
        Vector3f ns = new Vector3f();
        GizmoMath.decomposeWithPivot(out.get(new float[16]), 0, 0, 0, localPivot, np, nr, ns, p.scale);
        return prop(np, nr, ns);
    }

    /**
     * Runs every pure check.
     *
     * @param sandbox    empty temporary directory for the sidecar round trip (never the live replay)
     * @param liveCamera the live spectator camera, or null for a synthetic pose
     */
    public static Report run(Path sandbox, CameraPose liveCamera) {
        List<Check> out = new ArrayList<>();
        GltfAsset[] box = new GltfAsset[1];
        out.add(check("S01", "Synthetic off-origin GLB loads", () -> {
            box[0] = load(SelfTestAssets.offOriginBoxGlb(), "selftest_box.glb");
            Bounds3f b = pose(box[0], prop(new Vector3d(), new Quaternionf(), new Vector3f(1f)), 0).modelBounds();
            near(2.5, (b.minX() + b.maxX()) * 0.5, "center x");
            near(4.0, (b.minY() + b.maxY()) * 0.5, "center y");
            near(5.0, (b.minZ() + b.maxZ()) * 0.5, "center z");
            return "bounds " + b;
        }));
        out.add(check("S02", "Rigged GLB loads + CPU skinning follows a bone override", () -> {
            GltfAsset rig = load(SelfTestAssets.riggedColumnGlb(), "selftest_rig.glb");
            require(rig.skins().size() == 1, "expected one skin");
            PropDefinition p = prop(new Vector3d(), new Quaternionf(), new Vector3f(1f));
            float restX = sumX(pose(rig, p, 0));
            p.nodeRotationTracks.put(SelfTestAssets.BONE_TIP, new KeyframeTrack<>(List.of(
                    new Keyframe<>(0.0, new Vector3f(0f, 0f, 90f), InterpolationMode.LINEAR))));
            float bentX = sumX(pose(rig, p, 0));
            require(Math.abs(bentX - restX) > 0.5f, "tip override did not move skinned vertices");
            return "sum x " + restX + " -> " + bentX;
        }));
        Vector3d pos = new Vector3d(100.25, 64, -30.5);
        Quaternionf rot = new Quaternionf().rotationXYZ(0.3f, 1.1f, -0.4f);
        Vector3f scale = new Vector3f(1.5f, 0.75f, 2f);
        out.add(check("S03", "Gizmo sits on the bounds center (off-origin)", () -> {
            requireLoaded(box[0]);
            PropDefinition p = prop(pos, rot, scale);
            PosedInstance posed = pose(box[0], p, 0);
            Vector3f lp = GizmoMath.localPivot(posed.modelBounds(), true, new Vector3f());
            float[] m = GizmoMath.modelMatrixWithPivot(p.position, p.rotation, p.scale, lp, 0, 0, 0, new float[16]);
            Vector3d c = center(posed.worldBounds());
            near(c.x, m[12], "gizmo x");
            near(c.y, m[13], "gizmo y");
            near(c.z, m[14], "gizmo z");
            return "gizmo at bounds center " + c;
        }));
        out.add(check("S04", "Rotate 90 deg around pivot keeps the visual center", () -> {
            requireLoaded(box[0]);
            return stationary(box[0], prop(pos, rot, scale),
                    new org.joml.Matrix4f().rotationY((float) Math.toRadians(90)), "rotate");
        }));
        out.add(check("S05", "Scale 2x around pivot keeps the visual center", () -> {
            requireLoaded(box[0]);
            return stationary(box[0], prop(pos, rot, scale), new org.joml.Matrix4f().scaling(2f), "scale");
        }));
        out.add(check("S06", "Zero drag has zero drift; translate moves by delta", () -> {
            requireLoaded(box[0]);
            PropDefinition p = prop(pos, rot, scale);
            Vector3f lp = GizmoMath.localPivot(pose(box[0], p, 0).modelBounds(), true, new Vector3f());
            PropDefinition same = drag(p, lp, new org.joml.Matrix4f());
            require(same.position.distance(p.position) <= EPS, "drift " + same.position.distance(p.position));
            PropDefinition moved = drag(p, lp, new org.joml.Matrix4f().translation(1f, -2f, 0.5f));
            near(p.position.x + 1, moved.position.x, "dx");
            near(p.position.y - 2, moved.position.y, "dy");
            near(p.position.z + 0.5, moved.position.z, "dz");
            return "drift " + same.position.distance(p.position);
        }));
        out.add(check("S07", "Click-to-place puts the bounds bottom-center on the hit", () -> {
            requireLoaded(box[0]);
            Bounds3f rest = pose(box[0], prop(new Vector3d(), new Quaternionf(), new Vector3f(1f)), 0).modelBounds();
            Vector3d hit = new Vector3d(10, 64, -20);
            Vector3d at = GizmoMath.bottomCenterPlacement(hit, new Quaternionf(), new Vector3f(1f), rest, new Vector3d());
            Bounds3d wb = pose(box[0], prop(at, new Quaternionf(), new Vector3f(1f)), 0).worldBounds();
            near(64.0, wb.minY(), "minY");
            near(10.0, center(wb).x, "center x");
            near(-20.0, center(wb).z, "center z");
            return "placed at " + at;
        }));
        out.add(check("S08", "EditHistory + Flashback recency arbitration", () -> {
            EditHistory h = new EditHistory();
            PropState a = new PropState(new PropDefinition(), null, false, false, null);
            h.push(new Transaction(10, "Move Prop", List.of(new PropChange("x", PropState.ABSENT, a)), null, "x"));
            require(h.canUndo() && h.peekUndoSeq() == 10, "push");
            require(FlashbackUndoTracker.chooseUndo(true, 10, true, 5) == Side.GLTF, "newer glTF edit must win");
            require(FlashbackUndoTracker.chooseUndo(true, 10, true, 20) == Side.FLASHBACK, "newer Flashback edit must win");
            require(FlashbackUndoTracker.chooseUndo(false, EditHistory.NONE, false, EditHistory.NONE) == Side.NONE, "none");
            h.popUndo();
            require(h.canRedo() && !h.canUndo(), "undo moves to redo");
            return "undo / redo / recency ok";
        }));
        out.add(check("S09", "Place in Front of Camera centers the pivot (off-origin)", () -> {
            requireLoaded(box[0]);
            CameraPose cam = liveCamera != null ? liveCamera
                    : CameraPose.of(new Vector3d(0, 70, 0), new Quaternionf().rotationY((float) Math.toRadians(30)));
            PropDefinition p = prop(pos, rot, new Vector3f(1f));
            Vector3f lp = GizmoMath.localPivot(pose(box[0], p, 0).modelBounds(), true, new Vector3f());
            Vector3d want = CameraAlignment.inFront(cam, CameraAlignment.FRONT_DISTANCE);
            Quaternionf face = CameraAlignment.faceCamera(cam);
            Vector3d np = GizmoMath.positionForPivot(want, face, p.scale, lp, new Vector3d());
            Vector3d c = center(pose(box[0], prop(np, face, p.scale), 0).worldBounds());
            require(c.distance(want) <= 1e-3, "center " + c + " != " + want);
            return (liveCamera != null ? "live camera, " : "synthetic camera, ") + "center " + c;
        }));
        out.add(check("S10", "Shortcut routing QWERTY + AZERTY (Ctrl+Z, Alt + key tools, custom rebind, bare keys pass)", () -> {
            FrameInputSnapshot sel = new FrameInputSnapshot(true, false, false, true, false, false, false);
            KeyContext ctx = KeyContext.of(sel, false);
            require(EditorKeyRouter.classify(ctx, 90, "z", false, false, false, true, false) == EditorShortcut.UNDO, "QWERTY Ctrl+Z");
            require(EditorKeyRouter.classify(ctx, 87, "z", true, false, false, true, false) == EditorShortcut.UNDO, "AZERTY Ctrl+Z");
            require(EditorKeyRouter.classify(ctx, 87, "z", true, false, true, true, false) == EditorShortcut.REDO, "AZERTY Ctrl+Shift+Z");
            require(EditorKeyRouter.classify(ctx, 84, "t", false, false, false, false, true) == EditorShortcut.GIZMO_TRANSLATE, "Alt+T");
            require(EditorKeyRouter.classify(ctx, 82, "r", false, false, false, false, true) == EditorShortcut.GIZMO_ROTATE, "Alt+R");
            require(EditorKeyRouter.classify(ctx, 83, "s", true, false, false, false, true) == EditorShortcut.GIZMO_SCALE, "Alt+S");
            require(EditorKeyRouter.classify(ctx, 87, "w", false, false, false, false, true) == EditorShortcut.TOGGLE_SPACE, "Alt+W");
            require(EditorKeyRouter.classify(ctx, 80, "p", false, false, false, false, true) == EditorShortcut.TOGGLE_PIVOT, "Alt+P");
            require(EditorKeyRouter.classify(ctx, 71, "g", false, false, false, false, true) == EditorShortcut.TOGGLE_INSPECTOR, "Alt+G");
            int bare = 0;
            for (int k : new int[] {84, 82, 83, 87, 80, 71}) {
                for (boolean capture : new boolean[] {false, true}) {
                    KeyContext c = KeyContext.of(new FrameInputSnapshot(true, false, false, true, capture, false, false), false);
                    require(EditorKeyRouter.classify(c, k, null, false, false, false, false, false) == null, "bare " + (char) k);
                    bare++;
                }
            }
            require(EditorKeyRouter.classify(ctx, 84, "t", false, false, false, true, true) == null, "AltGr (Ctrl+Alt)+T");
            com.flashbackgltf.core.persistence.GltfUserConfig custom = com.flashbackgltf.core.persistence.GltfUserConfig.DEFAULTS
                    .withActionKey(com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot.TRANSLATE, "K").config();
            KeyContext rebound = KeyContext.of(sel, false, custom);
            require(EditorKeyRouter.classify(rebound, 75, "k", false, false, false, false, true) == EditorShortcut.GIZMO_TRANSLATE, "Alt+K");
            require(EditorKeyRouter.classify(rebound, 84, "t", false, false, false, false, true) == null, "Alt+T after rebind");
            KeyContext flying = KeyContext.of(sel, true);
            require(EditorKeyRouter.classify(flying, 84, "t", false, false, false, false, true) == null, "Alt+T while flying");
            KeyContext typing = KeyContext.of(new FrameInputSnapshot(true, true, false, true, false, false, false), false);
            require(EditorKeyRouter.classify(typing, 84, "t", false, false, false, false, true) == null, "Alt+T while typing");
            return (13 + bare) + " routes: Alt + key tools, custom Alt+K, " + bare + " bare keys pass through";
        }));
        out.add(check("S11", "Sidecar save + reload in an isolated sandbox", () -> {
            SidecarStore store = new SidecarStore(sandbox);
            ReplayGltfState s = new ReplayGltfState();
            s.replayUuid = "00000000-0000-4000-8000-00000000c0de";
            PropDefinition p = prop(pos, rot, scale);
            p.id = "selftest";
            s.props.add(p);
            store.saveReplay(s);
            ReplayGltfState back = store.loadReplay(s.replayUuid);
            require(back.props.size() == 1, "prop count " + back.props.size());
            require(back.props.get(0).position.distance(pos) < 1e-9, "position round trip");
            return store.replayPath(s.replayUuid).getFileName().toString();
        }));
        out.add(check("S12", "Flashback spectator movement never intercepted (ZQSD/WASD, sprint-fly)", () -> {
            KeyContext ctx = KeyContext.of(new FrameInputSnapshot(true, false, false, true, false, false, false), false);
            // QWERTY W A S D and AZERTY Z Q S D (GLFW keys W=87 A=65 S=83 D=68), Space, LeftShift, LeftCtrl
            int[] keys = {87, 65, 83, 68, 32, 340, 341};
            String[][] names = {{"w", "a", "s", "d", null, null, null}, {"z", "q", "s", "d", null, null, null}};
            int routes = 0;
            for (String[] layout : names) {
                for (int i = 0; i < keys.length; i++) {
                    require(EditorKeyRouter.classify(ctx, keys[i], layout[i], true, false, false, false, false) == null,
                            "movement key " + keys[i] + " (" + layout[i] + ") passes to Flashback");
                    routes++;
                }
            }
            KeyContext overGizmo = KeyContext.of(new FrameInputSnapshot(true, false, false, true, true, false, false), false);
            require(EditorKeyRouter.classify(overGizmo, 83, "s", true, false, false, false, false) == null,
                    "plain S over the gizmo still flies (bare keys are never glTF shortcuts)");
            require(EditorKeyRouter.classify(overGizmo, 83, "s", true, false, false, false, true) == EditorShortcut.GIZMO_SCALE,
                    "Alt+S over the gizmo = Scale");
            // AZERTY sprint-fly: hold Z (forward), then LeftCtrl, then Z repeats with Ctrl: never an undo
            EditorKeyRouter r = new EditorKeyRouter();
            r.onKeyEvent(ctx, 87, "z", EditorKeyRouter.PRESS, true, false, false, false);
            r.onKeyEvent(ctx, 341, null, EditorKeyRouter.PRESS, true, false, true, false);
            require(r.onKeyEvent(ctx, 87, "z", EditorKeyRouter.REPEAT, true, false, true, false) == null, "Z repeat + Ctrl");
            r.onKeyEvent(ctx, 68, "d", EditorKeyRouter.PRESS, true, false, true, false);
            require(r.onKeyEvent(ctx, 87, "z", EditorKeyRouter.RELEASE, true, false, true, false) == null, "release");
            require(r.onKeyEvent(ctx, 87, "z", EditorKeyRouter.PRESS, true, false, true, false) == null,
                    "Ctrl+Z while D is held");
            require(r.queued() == 0, "nothing queued while flying");
            r.onKeyEvent(ctx, 87, "z", EditorKeyRouter.RELEASE, true, false, true, false);
            r.onKeyEvent(ctx, 68, "d", EditorKeyRouter.RELEASE, true, false, true, false);
            require(!r.hasHeldMovementKey(), "all movement keys released");
            require(r.onKeyEvent(ctx, 87, "z", EditorKeyRouter.PRESS, true, false, true, false) == EditorShortcut.UNDO,
                    "Ctrl+Z after landing");
            return routes + " movement routes pass through, sprint-fly safe, undo after release";
        }));
        out.add(check("S13", "Flashback scenes: This Scene default, isolation, All Scenes, rename, delete/restore, copy",
                () -> sceneIsolation(sandbox.resolve("m9_scenes"))));
        out.add(check("S14", "Queued batch export: each job renders its own scene, live buckets untouched",
                () -> batchExport(sandbox.resolve("m9_export"))));
        out.add(check("S15", "Per-scene Ctrl+Z (glTF + Flashback recency isolated per scene)",
                () -> perSceneUndo(sandbox.resolve("m9_undo"))));
        out.add(check("S16", "User settings: disk round trip, new-key interpolation, cast shadow, snap steps",
                () -> userSettings(sandbox.resolve("m10_settings"))));
        return new Report(Collections.unmodifiableList(out));
    }

    // ------------------------------------------------------------------ M10 user settings

    /**
     * Custom {@link com.flashbackgltf.core.persistence.GltfUserConfig} written to / read back from the sandbox,
     * applied through a real controller pair (never the player's global config).
     */
    static String userSettings(Path dir) throws Exception {
        com.flashbackgltf.core.persistence.GltfUserConfig.Builder b =
                com.flashbackgltf.core.persistence.GltfUserConfig.DEFAULTS.toBuilder();
        b.defaultInterpolation = InterpolationMode.SMOOTH;
        b.defaultCastShadow = false;
        b.snapFineStep = 0.25;
        b.defaultSnap = com.flashbackgltf.core.persistence.GltfUserConfig.DefaultSnap.FINE;
        Path file = dir.resolve("config/flashback_gltf.json");
        com.flashbackgltf.core.persistence.GltfConfigIo.save(file, b.build());
        com.flashbackgltf.core.persistence.GltfUserConfig cfg = com.flashbackgltf.core.persistence.GltfConfigIo.load(file);
        require(cfg.equals(b.build()), "disk round trip");
        Path models = java.nio.file.Files.createDirectories(dir.resolve(ClientSceneController.MODELS_DIR));
        java.nio.file.Files.write(models.resolve(SCENE_BOX), SelfTestAssets.offOriginBoxGlb());
        SimulatedReplayEnvironment env = new SimulatedReplayEnvironment(dir, SCENE_UUID);
        ClientSceneController scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
        scene.setClock(() -> 0L);
        EditorUiController ui = new EditorUiController(() -> scene, () -> cfg);
        scene.clientTick();
        require(ui.scene() != null, "simulated replay opened");
        try {
            require(ui.snap() == EditorUiController.SnapMode.SIXTEENTH, "default snap FINE seeded");
            String id = ui.addProp(SCENE_BOX, null, new Vector3d(1.1, 64.37, -2.6), "S16");
            require(!scene.findProp(id).prop().castShadow, "new prop castShadow = false");
            require(ui.setTransformKeyframe(id, 0, null), "new key");
            require(scene.findProp(id).prop().transformKeyframes.get(0).interpolation() == InterpolationMode.SMOOTH,
                    "new key uses SMOOTH");
            // an existing key without a mode (old sidecar) stays LINEAR when re-keyed
            ui.edit(id, p -> p.transformKeyframes.add(new com.flashbackgltf.core.timeline.TransformKeyframe(20,
                    new Vector3d(p.position), new Quaternionf(p.rotation), new Vector3f(p.scale), null)));
            require(ui.addKeyAtRow(new TimelineTrackModel.Row(TimelineTrackModel.RowKind.TRANSFORM, id, null), 20),
                    "re-key existing null-mode key");
            InterpolationMode kept = null;
            for (var k : scene.findProp(id).prop().transformKeyframes) {
                if (Math.abs(k.tick() - 20) < 1e-9) {
                    kept = k.interpolation();
                }
            }
            require(kept == InterpolationMode.LINEAR, "existing null-mode key stays LINEAR, got " + kept);
            require(ui.snapPosition(id, 0, ui.snapFineStep()), "snap position");
            Vector3d p = scene.findProp(id).prop().position;
            for (double v : new double[] {p.x, p.y, p.z}) {
                require(Math.abs(v / 0.25 - Math.rint(v / 0.25)) < 1e-9, "0.25 grid: " + p);
            }
            require(ui.gizmoSnapValues()[0] == 0.25f, "gizmo translate snap 0.25");
            return "round trip OK; new key SMOOTH, legacy key LINEAR, castShadow off, snapped to " + p;
        } finally {
            scene.close();
        }
    }

    // ------------------------------------------------------------------ M9 Flashback scenes

    static final String SCENE_UUID = "00000000-0000-4000-8000-0000000005c9";
    static final String SCENE_BOX = "selftest_box.glb";

    /** Real controllers on a simulated Flashback replay (scenes) inside {@code dir}. */
    record SceneRig(SimulatedReplayEnvironment env, ClientSceneController scene, EditorUiController ui) {
        java.util.Set<String> visible() {
            java.util.Set<String> ids = new java.util.TreeSet<>();
            for (ResolvedProp r : scene.getResolvedProps()) {
                ids.add(r.prop().id);
            }
            return ids;
        }

        String add(String name) {
            return ui.addProp(SCENE_BOX, null, new Vector3d(0, 64, 0), name);
        }

        void tick() {
            scene.clientTick();
        }
    }

    static SceneRig sceneRig(Path dir) throws java.io.IOException {
        Path models = java.nio.file.Files.createDirectories(dir.resolve(ClientSceneController.MODELS_DIR));
        java.nio.file.Files.write(models.resolve(SCENE_BOX), SelfTestAssets.offOriginBoxGlb());
        SimulatedReplayEnvironment env = new SimulatedReplayEnvironment(dir, SCENE_UUID);
        ClientSceneController scene = new ClientSceneController(env, AssetLifecycleListener.NONE);
        scene.setClock(() -> 0L);
        EditorUiController ui = new EditorUiController(() -> scene);
        scene.clientTick();
        require(ui.scene() != null, "simulated replay opened");
        return new SceneRig(env, scene, ui);
    }

    static String sceneIsolation(Path dir) throws Exception {
        SceneRig r = sceneRig(dir);
        String a = r.add("A");
        require(r.scene.findProp(a).scope() == PropScope.THIS_SCENE, "default scope This Scene");
        require("Scene 1".equals(r.scene.activeSceneName()), "active Scene 1");
        String wide = r.ui.addProp(SCENE_BOX, PropScope.ALL_SCENES, null, new Vector3d(), "set");
        r.env.createScene("Scene 2");
        r.tick();
        require(r.visible().equals(java.util.Set.of(wide)), "Scene 1 prop hidden in Scene 2: " + r.visible());
        String b = r.add("B");
        r.env.switchTo(0);
        r.tick();
        require(r.visible().equals(new java.util.TreeSet<>(List.of(a, wide))), "Scene 2 prop hidden in Scene 1");
        r.env.switchTo(1);
        r.tick();
        r.env.renameCurrent("Ending Cut");
        r.tick();
        require("Ending Cut".equals(r.scene.getSceneBuckets().get(1).nameHint), "rename -> nameHint");
        require(r.visible().contains(b), "rename keeps props");
        r.env.deleteCurrent();
        r.tick();
        List<TrashedSceneBucket> trash = r.scene.getTrashedSceneBuckets();
        require(trash.size() == 1 && trash.get(0).props.size() == 1, "delete forever -> trash");
        require(r.ui.restoreDeletedScene(trash.get(0)).equals(List.of(b)), "restore into Scene 1");
        require(r.visible().contains(b) && r.visible().contains(a), "restored props visible in Scene 1");
        r.env.createScene("Scene 2");
        r.tick();
        List<String> copies = r.ui.copyPropsFromScene(0);
        require(copies.size() == 2 && !copies.contains(a) && !copies.contains(b), "copy with new ids");
        r.scene.close();
        return "isolation, All Scenes, rename, delete -> trash -> restore, copy " + copies.size() + " props";
    }

    static String batchExport(Path dir) throws Exception {
        SceneRig r = sceneRig(dir);
        String a = r.add("A");
        r.env.createScene("Scene 2");
        r.tick();
        String b = r.add("B");
        List<com.flashbackgltf.core.persistence.SceneBucket> live = r.scene.getSceneBuckets();
        int writes = r.scene.diskWrites();
        r.env.startExport(0);
        r.scene.evaluateVisibleProps();
        require(r.visible().equals(java.util.Set.of(a)), "job 1 (Scene 1) renders Scene 1 props: " + r.visible());
        r.env.startExport(1);
        r.scene.evaluateVisibleProps();
        require(r.visible().equals(java.util.Set.of(b)), "job 2 (Scene 2) renders Scene 2 props: " + r.visible());
        r.tick();
        require(r.scene.getSceneBuckets().equals(live), "live buckets not rebound");
        require(r.scene.getTrashedSceneBuckets().isEmpty(), "nothing trashed during export");
        require(r.scene.diskWrites() == writes, "nothing written during export");
        r.env.endExport();
        r.tick();
        require(r.visible().equals(java.util.Set.of(b)), "live scene restored after export");
        r.scene.close();
        return "2 queued jobs -> Scene 1 / Scene 2 props; 0 rebinds, 0 trash, 0 writes";
    }

    static String perSceneUndo(Path dir) throws Exception {
        SceneRig r = sceneRig(dir);
        Object scene1 = r.env.scenes().get(0);
        String a = r.add("A");
        require(r.ui.rename(a, "A2"), "rename");
        r.env.createScene("Scene 2");
        r.tick();
        require(!r.ui.canUndo(), "Scene 2 history starts empty");
        String b = r.add("B");
        r.env.switchTo(0);
        r.tick();
        require("Rename Prop".equals(r.ui.undoLabel()), "Scene 1 history restored: " + r.ui.undoLabel());
        require(r.ui.undo(), "undo in Scene 1");
        r.env.switchTo(1);
        r.tick();
        require(r.scene.findProp(b) != null, "Scene 2 add not undone by Scene 1 Ctrl+Z");
        long camera = HistorySeq.next();
        FlashbackUndoTracker.recordFlashbackEdit(scene1, null, camera);
        require(FlashbackUndoTracker.chooseUndo(r.ui.canUndo(), r.ui.peekUndoSeq(), false, EditHistory.NONE) == Side.GLTF,
                "Scene 2 Ctrl+Z -> its own glTF add");
        r.env.switchTo(0);
        r.tick();
        require(FlashbackUndoTracker.chooseUndo(r.ui.canUndo(), r.ui.peekUndoSeq(), true, camera) == Side.FLASHBACK,
                "Scene 1 Ctrl+Z -> Scene 1 camera edit");
        r.scene.close();
        return "independent glTF histories; Flashback recency per scene";
    }

    private static void requireLoaded(GltfAsset a) {
        require(a != null, "synthetic GLB did not load (S01)");
    }

    private static String stationary(GltfAsset asset, PropDefinition p, org.joml.Matrix4f op, String what) {
        PosedInstance before = pose(asset, p, 0);
        Vector3d c0 = center(before.worldBounds());
        Vector3f lp = GizmoMath.localPivot(before.modelBounds(), true, new Vector3f());
        PropDefinition after = drag(p, lp, op);
        Vector3d c1 = worldPivotOf(asset, after);
        require(c0.distance(c1) <= EPS, what + " moved the pivot by " + c0.distance(c1));
        return what + " pivot drift " + c0.distance(c1);
    }

    /** World position of the bounds-center pivot (exact under rotation, unlike the world AABB center). */
    static Vector3d worldPivotOf(GltfAsset asset, PropDefinition p) {
        PosedInstance posed = pose(asset, p, 0);
        Vector3f lp = GizmoMath.localPivot(posed.modelBounds(), true, new Vector3f());
        return GizmoMath.worldPivot(p.position, p.rotation, p.scale, lp, new Vector3d());
    }

    /** Sum of the posed X coordinates of every vertex (changes when a bone bends the mesh). */
    private static float sumX(PosedInstance posed) {
        float sum = 0;
        for (PosedPrimitive pp : posed.posedPrimitives()) {
            float[] v = pp.posedPositions();
            for (int i = 0; i < v.length; i += 3) {
                sum += v[i];
            }
        }
        return sum;
    }
}
