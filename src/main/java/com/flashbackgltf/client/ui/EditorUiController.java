package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.config.GltfClientConfig;
import com.flashbackgltf.client.scene.ClientSceneController;
import com.flashbackgltf.client.scene.ClientSceneController.PropLocation;
import com.flashbackgltf.client.ui.EditHistory.PropChange;
import com.flashbackgltf.client.ui.EditHistory.PropState;
import com.flashbackgltf.client.ui.EditHistory.Transaction;
import com.flashbackgltf.client.ui.TimelineTrackModel.Channel;
import com.flashbackgltf.client.ui.TimelineTrackModel.KeyRef;
import com.flashbackgltf.client.ui.TimelineTrackModel.Row;
import com.flashbackgltf.core.asset.GltfAnimation;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfNode;
import com.flashbackgltf.core.asset.GltfSkin;
import com.flashbackgltf.core.math.Bounds3d;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.persistence.GltfJson;
import com.flashbackgltf.core.persistence.GltfUserConfig;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.PropScope;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.SceneBucket;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.persistence.TrashedSceneBucket;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.TrackEvaluator;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Editor state machine behind the ImGui panels (pure Java, no Minecraft / ImGui types): selection,
 * gizmo settings, click-to-place, drag snapshots with cancel, a unified transaction-based undo / redo
 * {@link EditHistory}, cached inspector Euler angles, scope moves, replay-tick keyframes, timeline
 * keyframe selection / drag / box-select / copy / paste and camera alignment tools. All writes go
 * through {@link ClientSceneController}, which auto-saves every mutation; continuous edits (gizmo drag,
 * keyframe tick-drag, inspector field drags) open a deferred-save section so the disk is written
 * exactly once when the drag ends (or is cancelled with Escape).
 *
 * <p>History model: every user action is one {@link Transaction} holding the complete before / after
 * {@link PropState} of every prop it touched. Discrete actions run through {@code transact};
 * inspector widgets call {@link #recordUndo(String, String)} when they become active, which opens a
 * pending transaction that is committed when the widget is released (or before the next action).
 *
 * <p>M9: one {@link EditHistory} per Flashback scene (keyed by {@link ClientSceneController#activeSceneKey()}).
 * Before the active scene changes, open drags / field sessions are committed into the old scene's
 * history; afterwards a selection that does not exist in the new scene is dropped.
 */
public final class EditorUiController {

    public enum GizmoOp { TRANSLATE, ROTATE, SCALE }

    /**
     * Where the gizmo sits and what rotate / scale / camera tools pivot around (M7):
     * {@code BOUNDS_CENTER} = center of the posed model bounds (the yellow selection box; default, so
     * off-origin Sketchfab / CAD models rotate in place), {@code MODEL_ORIGIN} = the glTF root origin.
     */
    public enum PivotMode {
        BOUNDS_CENTER("Bounds Center"), MODEL_ORIGIN("Model Origin");

        public final String label;

        PivotMode(String label) {
            this.label = label;
        }
    }

    /**
     * Translation snap. {@link #step} is the built-in default only: live snapping reads the configured
     * {@link EditorUiController#snapTranslateStep(SnapMode)} ({@code snapFineStep} / {@code snapBlockStep}, M10).
     */
    public enum SnapMode {
        OFF(0f), SIXTEENTH(GizmoMath.SNAP_SIXTEENTH), BLOCK(GizmoMath.SNAP_BLOCK);

        public final float step;

        SnapMode(float step) {
            this.step = step;
        }
    }

    /**
     * Pending click-to-place request: model path and target scope ({@code sceneName} = World Preset name
     * for {@link PropScope#WORLD_PRESET}, null otherwise).
     */
    public record Placement(String modelPath, PropScope scope, String sceneName, String name) {
        public Placement {
            scope = scope == null ? (sceneName == null ? PropScope.THIS_SCENE : PropScope.WORLD_PRESET) : scope;
        }

        public Placement(String modelPath, String sceneName, String name) {
            this(modelPath, null, sceneName, name);
        }

        public Placement(String modelPath, String sceneName) {
            this(modelPath, null, sceneName, null);
        }
    }

    /** Copied transform ("Copy Transform" / "Paste Transform"). */
    public record CopiedTransform(Vector3d position, Quaternionf rotation, Vector3f scale) {
        public CopiedTransform {
            position = new Vector3d(position);
            rotation = new Quaternionf(rotation);
            scale = new Vector3f(scale);
        }
    }

    /**
     * One copied keyframe, relative to the earliest copied tick. {@code value} is a
     * {@link TransformKeyframe} (TRANSFORM), {@link Boolean} (VISIBILITY) or {@link Vector3f} Euler
     * degrees (BONE); never mutated after creation.
     */
    public record CopiedKey(String propId, Channel channel, String bone, int relTick, Object value,
            InterpolationMode interpolation) {
    }

    private static final class Pending {
        final long seq;
        final String label;
        final Map<String, PropState> before = new LinkedHashMap<>();
        final String selectionBefore;
        final boolean explicit;
        /** Non-prop side effect of this step (restore of a deleted scene), or null. */
        EditHistory.Effect effect;

        Pending(long seq, String label, String selectionBefore, boolean explicit) {
            this.seq = seq;
            this.label = label;
            this.selectionBefore = selectionBefore;
            this.explicit = explicit;
        }
    }

    private record EulerEntry(float[] degrees, Quaternionf source) {
    }

    private record RestBounds(GltfAsset asset, Bounds3f bounds) {
    }

    public static final int MAX_UNDO = EditHistory.MAX;
    /** Upper bound of cached inspector / key-popup Euler entries (LRU, B9). */
    public static final int EULER_CACHE_MAX = 256;
    /** Ticks within this distance address the same keyframe. */
    public static final double TICK_EPSILON = 1e-6;

    private final Supplier<ClientSceneController> controller;
    /** Global user settings (M10): read live, session defaults re-applied when they change. */
    private final Supplier<GltfUserConfig> config;
    /** Config whose session defaults (pivot, space, Auto-Key, snap) were last applied. */
    private GltfUserConfig appliedSessionConfig;

    private String replayUuid;
    private String selectedId;
    private GizmoOp gizmoOp = GizmoOp.TRANSLATE;
    private PivotMode pivotMode = PivotMode.BOUNDS_CENTER;
    /** Model-space pivot latched at {@link #beginDrag()} (rock-steady during a drag), else null. */
    private Vector3f dragPivot;
    /** Rest-pose model bounds per model path for click-to-place (asset identity checked on use). */
    private final Map<String, RestBounds> restBounds = new LinkedHashMap<>();
    private boolean worldMode;
    private SnapMode snap = SnapMode.OFF;
    private boolean autoKey = true;
    private Placement placement;
    private PropDefinition dragSnapshot;
    private PropState dragBefore;
    private long dragSeq;
    private String dragId;
    private boolean dragCancelled;
    /** One history per Flashback scene (identity of the scene object). */
    private final Map<Object, EditHistory> histories = new java.util.IdentityHashMap<>();
    /** Controller this editor listens to for scene switches. */
    private ClientSceneController listeningTo;
    private final ClientSceneController.SceneListener sceneListener = new ClientSceneController.SceneListener() {
        @Override
        public void beforeActiveSceneChange(Object oldToken, Object newToken) {
            onBeforeSceneChange();
        }

        @Override
        public void afterScenesChanged() {
            onAfterScenesChanged();
        }
    };
    private Pending pending;
    private String lastHistoryLabel;
    private final Map<String, EulerEntry> eulerCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, EulerEntry> eldest) {
            return size() > EULER_CACHE_MAX;
        }
    };
    private int reloadRequests;

    // deferred-save sections owned by this controller (each maps to one begin/end pair)
    private boolean gizmoDeferred;
    private boolean fieldDeferred;

    // timeline keyframes
    private final Set<KeyRef> selectedKeys = new LinkedHashSet<>();
    private Map<String, PropDefinition> keyDragSnapshots;
    private Map<String, PropState> keyDragBefore;
    private long keyDragSeq;
    private List<KeyRef> keyDragRefs;
    private int keyDragDelta;

    // clipboards (survive replay switches on purpose: copy in one replay, paste in another)
    private CopiedTransform copiedTransform;
    private List<CopiedKey> keyClipboard = List.of();
    private boolean keyClipboardActive;

    public EditorUiController(Supplier<ClientSceneController> controller) {
        this(controller, GltfClientConfig::get);
    }

    /** With an explicit settings source (tests). */
    public EditorUiController(Supplier<ClientSceneController> controller, Supplier<GltfUserConfig> config) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.config = Objects.requireNonNull(config, "config");
        applyConfigDefaults(config());
    }

    // ------------------------------------------------------------------ user settings (M10)

    /** The current user settings snapshot (never null). */
    public GltfUserConfig config() {
        GltfUserConfig c = config.get();
        return c == null ? GltfUserConfig.DEFAULTS : c;
    }

    /** Seeds the session toggles (pivot, World / Local, Auto-Key, snap) from {@code cfg}. */
    public void applyConfigDefaults(GltfUserConfig cfg) {
        GltfUserConfig c = cfg == null ? GltfUserConfig.DEFAULTS : cfg;
        pivotMode = c.defaultPivot() == GltfUserConfig.DefaultPivot.MODEL_ORIGIN ? PivotMode.MODEL_ORIGIN
                : PivotMode.BOUNDS_CENTER;
        worldMode = c.defaultWorldSpace();
        autoKey = c.defaultAutoKey();
        snap = switch (c.defaultSnap()) {
            case FINE -> SnapMode.SIXTEENTH;
            case BLOCK -> SnapMode.BLOCK;
            default -> SnapMode.OFF;
        };
        appliedSessionConfig = c;
    }

    /** Re-applies the session defaults when the settings changed them since the last application. */
    private void syncConfigDefaults() {
        GltfUserConfig c = config();
        if (c != appliedSessionConfig && c.sessionDefaultsDiffer(appliedSessionConfig)) {
            applyConfigDefaults(c);
        } else {
            appliedSessionConfig = c;
        }
    }

    /** Configured translation step of a snap mode (0 for OFF). */
    public float snapTranslateStep(SnapMode mode) {
        GltfUserConfig c = config();
        return switch (mode) {
            case OFF -> 0f;
            case SIXTEENTH -> (float) c.snapFineStep();
            case BLOCK -> (float) c.snapBlockStep();
        };
    }

    /** Configured translation step of the active snap mode (0 when snapping is off). */
    public float snapTranslateStep() {
        return snapTranslateStep(snap);
    }

    public float snapFineStep() {
        return (float) config().snapFineStep();
    }

    public float snapRotateDegrees() {
        return (float) config().snapRotateDegrees();
    }

    public float snapScaleStep() {
        return (float) config().snapScaleStep();
    }

    /** ImGuizmo snap values of the current gizmo operation from the configured steps. */
    public float[] gizmoSnapValues() {
        return GizmoMath.snapValues(gizmoOp, snapTranslateStep(), snapRotateDegrees(), snapScaleStep());
    }

    public double frontPlaceDistance() {
        return config().frontPlaceDistance();
    }

    /** Interpolation of a brand-new keyframe when no existing key supplies one (never for existing keys). */
    public InterpolationMode defaultInterpolation() {
        return config().defaultInterpolation();
    }

    public boolean defaultCastShadow() {
        return config().defaultCastShadow();
    }

    public boolean showSelectionBox() {
        return config().showSelectionBox();
    }

    /** Initial scope of the "Add 3D Object" dialog. */
    public PropScope defaultAddScope() {
        return config().defaultAddScope() == GltfUserConfig.DefaultAddScope.ALL_SCENES ? PropScope.ALL_SCENES
                : PropScope.THIS_SCENE;
    }

    /** The live controller with an open replay, or null. Resets editor state when the replay changed. */
    public ClientSceneController scene() {
        ClientSceneController c = controller.get();
        String uuid = c == null ? null : c.getActiveReplayUuid();
        if (c != null && c != listeningTo) {
            if (listeningTo != null) {
                listeningTo.removeSceneListener(sceneListener);
            }
            c.addSceneListener(sceneListener);
            listeningTo = c;
        }
        if (!Objects.equals(uuid, replayUuid)) {
            replayUuid = uuid;
            resetTransientState();
            if (uuid != null) {
                applyConfigDefaults(config()); // replay opened: session toggles start from the user's defaults
            }
        } else {
            syncConfigDefaults();
        }
        return uuid == null ? null : c;
    }

    private void resetTransientState() {
        gizmoDeferred = false;
        fieldDeferred = false;
        selectedKeys.clear();
        keyDragSnapshots = null;
        keyDragBefore = null;
        keyDragRefs = null;
        keyDragDelta = 0;
        selectedId = null;
        placement = null;
        dragSnapshot = null;
        dragBefore = null;
        dragId = null;
        dragPivot = null;
        dragCancelled = false;
        pending = null;
        restBounds.clear();
        histories.clear();
        eulerCache.clear();
    }

    // ------------------------------------------------------------------ settings

    public GizmoOp gizmoOp() { return gizmoOp; }
    public void setGizmoOp(GizmoOp op) { gizmoOp = Objects.requireNonNull(op); }
    public boolean worldMode() { return worldMode; }
    public void setWorldMode(boolean world) { worldMode = world; }
    public PivotMode pivotMode() { return pivotMode; }
    public void setPivotMode(PivotMode mode) { pivotMode = Objects.requireNonNull(mode); }
    public SnapMode snap() { return snap; }
    public void setSnap(SnapMode mode) { snap = Objects.requireNonNull(mode); }

    /**
     * Auto-Key (default on): when a prop already has Transform keyframes, gizmo / inspector / camera
     * edits create or update the Transform key at the playhead. Off: only the base transform changes.
     */
    public boolean autoKey() { return autoKey; }
    public void setAutoKey(boolean on) { autoKey = on; }

    /** True when an edit of this prop at the playhead will write a Transform keyframe (UI indicator). */
    public boolean autoKeyActiveFor(String id) {
        PropDefinition p = prop(id);
        return autoKey && p != null && !p.transformKeyframes.isEmpty();
    }

    // ------------------------------------------------------------------ selection / listing

    public String selectedId() {
        ClientSceneController c = scene();
        if (c != null && selectedId != null && c.findProp(selectedId) == null) {
            selectedId = null;
        }
        return c == null ? null : selectedId;
    }

    public void select(String id) {
        if (!Objects.equals(id, selectedId)) {
            finishDragIfAny();
        }
        selectedId = id;
    }

    public PropLocation selected() {
        ClientSceneController c = scene();
        String id = selectedId();
        return c == null || id == null ? null : c.findProp(id);
    }

    public List<PropLocation> entries() {
        ClientSceneController c = scene();
        return c == null ? List.of() : c.listEditableProps();
    }

    /** "[This Scene]", "[All Scenes]" or "[Preset: name]". */
    public static String scopeBadge(PropLocation loc) {
        return scopeBadge(loc, null);
    }

    /** "[Scene: active name]", "[All Scenes]" or "[Preset: name]". */
    public static String scopeBadge(PropLocation loc, String activeSceneName) {
        return switch (loc.scope()) {
            case THIS_SCENE -> activeSceneName == null ? "[This Scene]" : "[Scene: " + activeSceneName + "]";
            case ALL_SCENES -> "[All Scenes]";
            case WORLD_PRESET -> "[Preset: " + loc.sceneName() + "]";
        };
    }

    /** Badge with the active Flashback scene name. */
    public String badgeOf(PropLocation loc) {
        return scopeBadge(loc, activeSceneName());
    }

    /** Long scope description for tooltips ("Scope: This Scene (Scene 1)"). */
    public String scopeLabel(PropLocation loc) {
        return switch (loc.scope()) {
            case THIS_SCENE -> "This Scene (" + activeSceneName() + ")";
            case ALL_SCENES -> PropScope.ALL_SCENES.label();
            case WORLD_PRESET -> "World Preset '" + loc.sceneName() + "' (Cross-Replay)";
        };
    }

    // ------------------------------------------------------------------ Flashback scenes (M9)

    /** Name of the active Flashback scene ("Scene 1" when unknown). */
    public String activeSceneName() {
        ClientSceneController c = scene();
        return c == null ? "Scene 1" : c.activeSceneName();
    }

    /** Key of the active scene's history (Flashback scene object identity). */
    public Object historySceneKey() {
        ClientSceneController c = controller.get();
        return c == null || c.getActiveReplayUuid() == null ? NO_SCENE : c.activeSceneKey();
    }

    private static final Object NO_SCENE = new Object();

    private void onBeforeSceneChange() {
        try {
            settleHistory(); // commit drags / field sessions into the OLD scene's history
        } catch (RuntimeException e) {
            pending = null;
        }
        placement = null;
    }

    private void onAfterScenesChanged() {
        ClientSceneController c = controller.get();
        if (c == null) {
            return;
        }
        if (selectedId != null && c.findProp(selectedId) == null) {
            selectedId = null; // a This Scene prop of the previous scene
            dragPivot = null;
        }
        reconcileKeySelection();
        java.util.Set<Object> live = c.liveSceneTokens();
        histories.keySet().removeIf(k -> k != c.activeSceneKey() && !live.contains(k)); // deleted scenes
    }

    /** Buckets of OTHER Flashback scenes that hold props ("Copy 3D Objects from Scene"). */
    public List<SceneBucket> copySources() {
        ClientSceneController c = scene();
        if (c == null) {
            return List.of();
        }
        List<SceneBucket> out = new ArrayList<>();
        for (SceneBucket b : c.getSceneBuckets()) {
            if (b.index != c.activeSceneIndex() && !b.props.isEmpty()) {
                out.add(b);
            }
        }
        return out;
    }

    /** Deleted-scene entries that can be restored, oldest first. */
    public List<TrashedSceneBucket> trashedScenes() {
        ClientSceneController c = scene();
        return c == null ? List.of() : c.getTrashedSceneBuckets();
    }

    /** Number of This Scene props of the active Flashback scene. */
    public int thisSceneCount() {
        ClientSceneController c = scene();
        if (c == null) {
            return 0;
        }
        int n = 0;
        for (PropLocation loc : c.listEditableProps()) {
            n += loc.scope() == PropScope.THIS_SCENE ? 1 : 0;
        }
        return n;
    }

    /**
     * Deep-copies every prop (keyframes included) of the scene bucket at {@code sourceIndex} into the
     * active scene with brand-new ids. One undo step. Returns the new ids.
     */
    public List<String> copyPropsFromScene(int sourceIndex) {
        ClientSceneController c = requireScene();
        SceneBucket src = null;
        for (SceneBucket b : c.getSceneBuckets()) {
            if (b.index == sourceIndex) {
                src = b;
            }
        }
        if (src == null || sourceIndex == c.activeSceneIndex() || src.props.isEmpty()) {
            return List.of();
        }
        List<PropDefinition> copies = new ArrayList<>();
        for (PropDefinition p : src.props) {
            PropDefinition copy = GltfJson.copyProp(p);
            copy.id = freshId(c);
            copies.add(copy);
        }
        return addCopies(c, "Copy 3D Objects from " + src.nameHint, copies, null);
    }

    /**
     * Restores the props of a deleted Flashback scene into the active scene (fresh ids on collision)
     * and removes the trash entry. One undo step (the entry comes back on undo).
     */
    public List<String> restoreDeletedScene(TrashedSceneBucket entry) {
        ClientSceneController c = requireScene();
        if (entry == null || c.getTrashedSceneBuckets().stream().noneMatch(t -> t == entry)) {
            return List.of();
        }
        List<PropDefinition> copies = new ArrayList<>();
        for (PropDefinition p : entry.props) {
            copies.add(GltfJson.copyProp(p));
        }
        int[] pos = {-1};
        EditHistory.Effect effect = new EditHistory.Effect() {
            @Override
            public void undo() {
                c.insertTrashedSceneBucket(pos[0], entry);
            }

            @Override
            public void redo() {
                c.removeTrashedSceneBucket(entry);
            }
        };
        return addCopies(c, "Restore Deleted Scene Props", copies, () -> {
            pos[0] = c.removeTrashedSceneBucket(entry);
            for (PropDefinition copy : copies) {
                if (copy.id == null || c.isPropIdTaken(copy.id)) {
                    copy.id = freshId(c);
                }
            }
            return effect;
        });
    }

    private static String freshId(ClientSceneController c) {
        String id;
        do {
            id = java.util.UUID.randomUUID().toString();
        } while (c.isPropIdTaken(id));
        return id;
    }

    private List<String> addCopies(ClientSceneController c, String label, List<PropDefinition> copies,
            Supplier<EditHistory.Effect> before) {
        if (copies.isEmpty()) {
            return List.of();
        }
        return transact(label, List.of(), () -> {
            if (before != null && pending != null) {
                pending.effect = before.get();
            } else if (before != null) {
                before.get();
            }
            List<String> ids = new ArrayList<>();
            for (PropDefinition copy : copies) {
                trackAbsent(copy.id);
                ids.add(c.addProp(PropScope.THIS_SCENE, null, copy));
            }
            select(ids.get(0));
            return ids;
        });
    }

    // ------------------------------------------------------------------ history core

    private PropState capture(String id) {
        ClientSceneController c = scene();
        PropLocation loc = c == null || id == null ? null : c.findProp(id);
        if (loc == null) {
            return PropState.ABSENT;
        }
        ReplayGltfState rs = c.getReplayState();
        Integer colour = rs == null ? null : rs.trackColourOverrides.get(id);
        return new PropState(GltfJson.copyProp(loc.prop()), loc.scope(), loc.sceneName(), c.isSharedPropHidden(id),
                c.isPropExpanded(id), colour);
    }

    static boolean sameState(PropState a, PropState b) {
        if (a.exists() != b.exists()) {
            return false;
        }
        if (!a.exists()) {
            return true;
        }
        return a.scope() == b.scope() && Objects.equals(a.sceneName(), b.sceneName())
                && a.hiddenInReplay() == b.hiddenInReplay()
                && a.expanded() == b.expanded() && Objects.equals(a.trackColourOverride(), b.trackColourOverride())
                && GltfJson.gson().toJson(a.prop()).equals(GltfJson.gson().toJson(b.prop()));
    }

    private void openPending(String label, boolean explicit) {
        pending = new Pending(HistorySeq.next(), label, selectedId, explicit);
    }

    private void track(String id) {
        if (pending != null && id != null) {
            pending.before.computeIfAbsent(id, this::capture);
        }
    }

    private void trackAbsent(String id) {
        if (pending != null && id != null) {
            pending.before.putIfAbsent(id, PropState.ABSENT);
        }
    }

    /** Commits the pending transaction (after-states captured now); no-op when nothing changed. */
    private void flushPending() {
        Pending p = pending;
        if (p == null) {
            return;
        }
        pending = null;
        if (scene() == null) {
            return;
        }
        List<PropChange> changes = new ArrayList<>();
        for (Map.Entry<String, PropState> e : p.before.entrySet()) {
            PropState after = capture(e.getKey());
            if (!sameState(e.getValue(), after)) {
                changes.add(new PropChange(e.getKey(), e.getValue(), after));
            }
        }
        history().push(new Transaction(p.seq, p.label, changes, p.selectionBefore, selectedId, p.effect));
    }

    /**
     * Runs {@code body} as ONE atomic history transaction (single disk flush). Nested calls inside an
     * open explicit transaction or an inspector field session merge into it.
     */
    private <T> T transact(String label, Collection<String> ids, Supplier<T> body) {
        ClientSceneController c = requireScene();
        boolean nested = pending != null && (pending.explicit || fieldDeferred);
        if (!nested) {
            flushPending();
            openPending(label, true);
        }
        for (String id : ids) {
            track(id);
        }
        c.beginDeferredSave();
        try {
            return body.get();
        } finally {
            c.endDeferredSave();
            if (!nested) {
                flushPending();
            }
        }
    }

    /** Pushes a deep copy of the prop for undo (call once when an inspector edit starts). */
    public void recordUndo(String id) {
        recordUndo(id, "Edit Prop");
    }

    /**
     * Captures the prop's state into the pending transaction. During an inspector field session
     * (or inside an explicit transaction) every prop joins the same step; otherwise any previous pending
     * step is committed first and a new one named {@code label} is opened.
     */
    public void recordUndo(String id, String label) {
        ClientSceneController c = scene();
        if (c == null || id == null || c.findProp(id) == null) {
            return;
        }
        if (pending != null && (fieldDeferred || pending.explicit)) {
            track(id);
            return;
        }
        flushPending();
        openPending(label == null ? "Edit Prop" : label, false);
        track(id);
    }

    /** Applies {@code edit} to the live prop and commits it (no undo record). */
    public boolean edit(String id, Consumer<PropDefinition> edit) {
        ClientSceneController c = requireScene();
        PropLocation loc = c.findProp(id);
        if (loc == null) {
            return false;
        }
        edit.accept(loc.prop());
        return c.updateProp(loc.prop());
    }

    /** Commits every open drag / field session / pending step so the history is consistent. */
    public void settleHistory() {
        if (scene() == null) {
            return;
        }
        finishDragIfAny();
        if (isKeyDragging()) {
            endKeyDrag();
        }
        if (fieldDeferred) {
            fieldDeferred = false;
            flushPending();
            requireScene().endDeferredSave();
        }
        flushPending();
    }

    private void dropStaleRedo() {
        if (FlashbackUndoTracker.gltfRedoStale(history(), historySceneKey())) {
            history().clearRedo();
        }
    }

    public boolean canUndo() {
        return history().canUndo() || pending != null;
    }

    public boolean canRedo() {
        dropStaleRedo();
        return history().canRedo() && pending == null;
    }

    public int undoDepth() {
        if (pending != null && !fieldDeferred) {
            flushPending();
        }
        return history().undoSize();
    }

    public int redoDepth() {
        return history().redoSize();
    }

    /** Label of the step Undo would revert, or null. */
    public String undoLabel() {
        if (pending != null) {
            return pending.label;
        }
        Transaction t = history().peekUndo();
        return t == null ? null : t.label();
    }

    /** Label of the step Redo would re-apply, or null. */
    public String redoLabel() {
        if (!canRedo()) {
            return null;
        }
        Transaction t = history().peekRedo();
        return t == null ? null : t.label();
    }

    /** {@link HistorySeq} stamp of the step Undo would revert ({@link EditHistory#NONE} when empty). */
    public long peekUndoSeq() {
        return pending != null ? pending.seq : history().peekUndoSeq();
    }

    public long peekRedoSeq() {
        return canRedo() ? history().peekRedoSeq() : EditHistory.NONE;
    }

    /** Label of the last undone / redone step (toast text). */
    public String lastHistoryLabel() {
        return lastHistoryLabel;
    }

    /** History of the active Flashback scene (created on first use). Direct access for tests / arbitration. */
    EditHistory history() {
        return histories.computeIfAbsent(historySceneKey(), k -> new EditHistory());
    }

    /** Number of per-scene histories currently kept (test hook). */
    int historyCount() {
        return histories.size();
    }

    /** Reverts the most recent transaction (one atomic step). */
    public boolean undo() {
        ClientSceneController c = requireScene();
        settleHistory();
        Transaction t = history().popUndo();
        if (t == null) {
            return false;
        }
        applyTransaction(c, t, true);
        lastHistoryLabel = t.label();
        return true;
    }

    /** Re-applies the most recently undone transaction. */
    public boolean redo() {
        ClientSceneController c = requireScene();
        settleHistory();
        dropStaleRedo();
        Transaction t = history().popRedo();
        if (t == null) {
            return false;
        }
        applyTransaction(c, t, false);
        lastHistoryLabel = t.label();
        return true;
    }

    private void applyTransaction(ClientSceneController c, Transaction t, boolean undo) {
        c.beginDeferredSave();
        try {
            List<PropChange> ch = t.changes();
            if (undo) {
                for (int i = ch.size() - 1; i >= 0; i--) {
                    applyState(c, ch.get(i).id(), ch.get(i).before());
                }
                if (t.effect() != null) {
                    t.effect().undo();
                }
            } else {
                if (t.effect() != null) {
                    t.effect().redo();
                }
                for (PropChange pc : ch) {
                    applyState(c, pc.id(), pc.after());
                }
            }
        } finally {
            c.endDeferredSave();
        }
        String target = undo ? t.selectionBefore() : t.selectionAfter();
        if (target != null && c.findProp(target) != null) {
            selectedId = target;
        } else if (selectedId != null && c.findProp(selectedId) == null) {
            selectedId = null;
        }
        reconcileKeySelection();
    }

    private void applyState(ClientSceneController c, String id, PropState s) {
        removeEuler(id);
        PropLocation cur = c.findProp(id);
        if (!s.exists()) {
            if (cur != null) {
                c.deleteProp(id);
            }
            return;
        }
        PropDefinition copy = GltfJson.copyProp(s.prop());
        copy.id = id;
        if (cur == null) {
            c.addProp(s.scope(), s.sceneName(), copy);
        } else {
            if (cur.scope() != s.scope() || !Objects.equals(cur.sceneName(), s.sceneName())) {
                c.moveProp(id, s.scope(), s.sceneName());
            }
            c.updateProp(copy);
        }
        if (c.isSharedPropHidden(id) != s.hiddenInReplay()) {
            c.setSharedPropHidden(id, s.hiddenInReplay());
        }
        if (c.isPropExpanded(id) != s.expanded()) {
            c.setPropExpanded(id, s.expanded());
        }
        ReplayGltfState rs = c.getReplayState();
        Integer colour = rs == null ? null : rs.trackColourOverrides.get(id);
        if (!Objects.equals(colour, s.trackColourOverride())) {
            c.setTrackColourOverride(id, s.trackColourOverride());
        }
    }

    /** Drops selected keys (and a pending key popup) that no longer exist. */
    private void reconcileKeySelection() {
        selectedKeys.removeIf(r -> {
            PropDefinition p = prop(r.propId());
            return p == null || TimelineTrackModel.interpolationOf(p, r) == null;
        });
    }

    /** True when every key ref still exists. */
    public boolean keyExists(KeyRef r) {
        PropDefinition p = prop(r.propId());
        return p != null && TimelineTrackModel.interpolationOf(p, r) != null;
    }

    // ------------------------------------------------------------------ creation / placement

    /** Display name from a model path ({@code dir/cam.glb} -&gt; {@code cam}). */
    public static String defaultName(String modelPath) {
        String n = modelPath.replace('\\', '/');
        int bang = n.indexOf(ClientSceneController.ZIP_ENTRY_SEPARATOR);
        if (bang >= 0) {
            n = n.substring(bang + ClientSceneController.ZIP_ENTRY_SEPARATOR.length());
        }
        n = n.substring(n.lastIndexOf('/') + 1);
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /**
     * Creates a prop at {@code position} and selects it (undoable). {@code sceneName == null} = This
     * Scene (the active Flashback scene, default), otherwise that World Preset.
     */
    public String addProp(String modelPath, String sceneName, Vector3d position) {
        return addProp(modelPath, sceneName, position, null);
    }

    public void armPlacement(String modelPath, String sceneName) {
        armPlacement(modelPath, sceneName, null);
    }

    /** Arms click-to-place with an optional display name (null / blank = derived from the model). */
    public void armPlacement(String modelPath, String sceneName, String name) {
        armPlacement(modelPath, null, sceneName, name);
    }

    /** Arms click-to-place into {@code scope} ({@code presetName} for World Presets). */
    public void armPlacement(String modelPath, PropScope scope, String presetName, String name) {
        scene(); // sync active replay UUID first so the next scene() check does not reset placement
        placement = new Placement(Objects.requireNonNull(modelPath, "modelPath"), scope, presetName, name);
    }

    /** {@link #addProp(String, String, Vector3d)} with an explicit display name (single save). */
    public String addProp(String modelPath, String sceneName, Vector3d position, String name) {
        return addPropAs("Add Prop", modelPath, null, sceneName, position, name);
    }

    /** Creates a prop in {@code scope} ({@code presetName} for World Presets); selects it; undoable. */
    public String addProp(String modelPath, PropScope scope, String presetName, Vector3d position, String name) {
        return addPropAs("Add Prop", modelPath, scope, presetName, position, name);
    }

    private String addPropAs(String label, String modelPath, PropScope scopeOrNull, String sceneName,
            Vector3d position, String name) {
        ClientSceneController c = requireScene();
        Objects.requireNonNull(modelPath, "modelPath");
        PropScope scope = scopeOrNull != null ? scopeOrNull
                : sceneName == null ? PropScope.THIS_SCENE : PropScope.WORLD_PRESET;
        if (scope == PropScope.WORLD_PRESET) {
            SidecarStore.validateSceneName(sceneName);
        }
        String preset = scope == PropScope.WORLD_PRESET ? sceneName : null;
        PropDefinition p = new PropDefinition();
        p.assetPath = modelPath;
        p.name = name == null || name.isBlank() ? defaultName(modelPath) : name.trim();
        p.position = new Vector3d(position);
        p.castShadow = defaultCastShadow();
        return transact(label, List.of(), () -> {
            String id = c.addProp(scope, preset, p);
            trackAbsent(id);
            select(id);
            return id;
        });
    }

    public Placement placement() {
        return scene() == null ? null : placement;
    }

    public void cancelPlacement() {
        placement = null;
    }

    /** Completes click-to-place at the ray hit (or fallback) point; returns the new id or null. */
    public String completePlacement(Vector3d hit) {
        Placement p = placement();
        if (p == null) {
            return null;
        }
        placement = null;
        // M7: the bottom-center of the model bounds lands on the clicked point (off-origin models)
        return addPropAs("Place Prop", p.modelPath(), p.scope(), p.sceneName(), placementPosition(p.modelPath(), hit),
                p.name());
    }

    /** Copies a prop (new id, " copy" suffix, +1 X) into the same scope; selects and returns it. */
    public String duplicate(String id) {
        return duplicate(id, new Vector3d(1.0, 0, 0));
    }

    /** Duplicate offset {@link CameraAlignment#DUPLICATE_OFFSET} blocks along the camera right (UX #16). */
    public String duplicate(String id, CameraPose camera) {
        return duplicate(id, CameraAlignment.duplicateOffset(camera));
    }

    /** Copies a prop (new id, " copy" suffix) shifted by {@code offset}; one undo step. */
    public String duplicate(String id, Vector3d offset) {
        ClientSceneController c = requireScene();
        PropLocation loc = c.findProp(id);
        if (loc == null) {
            return null;
        }
        PropDefinition copy = GltfJson.copyProp(loc.prop());
        copy.id = null;
        copy.name = (loc.prop().name == null ? defaultName(String.valueOf(loc.prop().assetPath)) : loc.prop().name)
                + " copy";
        copy.position.add(offset);
        for (int i = 0; i < copy.transformKeyframes.size(); i++) {
            TransformKeyframe k = copy.transformKeyframes.get(i);
            copy.transformKeyframes.set(i, new TransformKeyframe(k.tick(),
                    new Vector3d(k.position()).add(offset), k.rotation(), k.scale(), k.interpolation()));
        }
        return transact("Duplicate Prop", List.of(), () -> {
            String newId = c.addProp(loc.scope(), loc.sceneName(), copy);
            trackAbsent(newId);
            select(newId);
            return newId;
        });
    }

    // ------------------------------------------------------------------ scope

    /** "Promote to World Preset": moves the prop into {@code gltf_scenes/<sceneName>.json} (undoable). */
    public boolean moveToScene(String id, String sceneName) {
        ClientSceneController c = requireScene();
        String target = SidecarStore.validateSceneName(sceneName);
        return transact("Promote to World Preset", List.of(id), () -> c.moveProp(id, PropScope.WORLD_PRESET, target));
    }

    /** "Move to This Scene (active)" (legacy name: the old per-replay scope). */
    public boolean moveToReplay(String id) {
        return moveToThisScene(id);
    }

    public boolean moveToThisScene(String id) {
        ClientSceneController c = requireScene();
        return transact("Move to This Scene", List.of(id), () -> c.moveProp(id, PropScope.THIS_SCENE, null));
    }

    /** "Move to All Scenes (This Replay)". */
    public boolean moveToAllScenes(String id) {
        ClientSceneController c = requireScene();
        return transact("Move to All Scenes", List.of(id), () -> c.moveProp(id, PropScope.ALL_SCENES, null));
    }

    /** Hides / un-hides a World Preset prop in the active Flashback scene (undoable). */
    public boolean setHiddenInReplay(String id, boolean hidden) {
        ClientSceneController c = requireScene();
        return transact(hidden ? "Hide in This Scene" : "Unhide in This Scene", List.of(id),
                () -> c.setSharedPropHidden(id, hidden));
    }

    /**
     * Deletes a replay prop, or a shared prop from its scene file (affects every linked replay). One
     * undo step: Undo restores the prop, its keyframes, per-replay UI state and the selection.
     */
    public boolean delete(String id) {
        ClientSceneController c = requireScene();
        if (c.findProp(id) == null) {
            return false;
        }
        if (Objects.equals(id, dragId)) {
            dragSnapshot = null;
            dragBefore = null;
            dragId = null;
        }
        boolean ok = transact("Delete Prop", List.of(id), () -> {
            boolean r = c.deleteProp(id);
            if (r && Objects.equals(id, selectedId)) {
                selectedId = null;
            }
            return r;
        });
        selectedKeys.removeIf(k -> k.propId().equals(id));
        removeEuler(id);
        return ok;
    }

    // ------------------------------------------------------------------ gizmo drag

    /**
     * Editable transform of a prop at {@code tick}: its transform keys evaluated at that tick
     * (deterministic, independent of the last render), else the base transform.
     */
    public void currentTransform(String id, double tick, Vector3d pos, Quaternionf rot, Vector3f scale) {
        ClientSceneController c = requireScene();
        PropLocation loc = c.findProp(id);
        if (loc == null) {
            throw new IllegalArgumentException("unknown prop " + id);
        }
        PropDefinition p = loc.prop();
        if (!TrackEvaluator.evaluateTransform(p.transformKeyframes, tick, pos, rot, scale)) {
            pos.set(p.position);
            rot.set(p.rotation);
            scale.set(p.scale);
        }
        rot.normalize();
    }

    public boolean isDragging() {
        return dragSnapshot != null;
    }

    /** True after {@link #cancelDrag()} until ImGuizmo releases the mouse ({@link #endDrag()}). */
    public boolean isDragCancelled() {
        return dragCancelled;
    }

    /** Takes the deep-copy snapshot when ImGuizmo starts using the selected prop. */
    public void beginDrag() {
        ClientSceneController c = requireScene();
        PropLocation loc = selectedId == null ? null : c.findProp(selectedId);
        if (loc == null || dragSnapshot != null) {
            return;
        }
        flushPending();
        dragSnapshot = GltfJson.copyProp(loc.prop());
        dragBefore = capture(selectedId);
        dragSeq = HistorySeq.next();
        dragId = selectedId;
        dragPivot = livePivot(selectedId);
        dragCancelled = false;
        if (!gizmoDeferred) {
            gizmoDeferred = true;
            c.beginDeferredSave();
        }
    }

    private void endGizmoDeferral() {
        if (gizmoDeferred) {
            gizmoDeferred = false;
            ClientSceneController c = scene();
            if (c != null) {
                c.endDeferredSave();
            }
        }
    }

    /**
     * Applies a gizmo / inspector transform. With Auto-Key on and transform keyframes present, the key
     * at {@code cursorTick} is created or updated so the edit is visible; the base transform always follows.
     */
    public boolean applyTransform(String id, Vector3d pos, Quaternionf rot, Vector3f scale, int cursorTick) {
        if (dragCancelled && Objects.equals(id, dragId)) {
            return false;
        }
        boolean key = autoKey;
        InterpolationMode newKeyMode = defaultInterpolation();
        return edit(id, p -> {
            p.position = new Vector3d(pos);
            p.rotation = new Quaternionf(rot).normalize();
            p.scale = GizmoMath.clampScale(new Vector3f(scale)); // B6: never collapse to zero scale
            if (key && !p.transformKeyframes.isEmpty()) {
                upsertTransformKey(p, cursorTick, null, newKeyMode);
            }
        });
    }

    private String gizmoLabel() {
        return switch (gizmoOp) {
            case TRANSLATE -> "Move Prop";
            case ROTATE -> "Rotate Prop";
            case SCALE -> "Scale Prop";
        };
    }

    /** ImGuizmo released: the whole drag becomes one undo step. */
    public void endDrag() {
        if (dragSnapshot != null && !dragCancelled && dragBefore != null) {
            PropState after = capture(dragId);
            if (!sameState(dragBefore, after)) {
                history().push(new Transaction(dragSeq, gizmoLabel(), List.of(new PropChange(dragId, dragBefore, after)),
                        dragId, dragId));
            }
        }
        dragSnapshot = null;
        dragBefore = null;
        dragId = null;
        dragPivot = null;
        dragCancelled = false;
        endGizmoDeferral(); // single flush at drag release
    }

    /** Escape / Cancel during a drag: restores the snapshot; further gizmo output is ignored until release. */
    public boolean cancelDrag() {
        if (dragSnapshot == null) {
            return false;
        }
        ClientSceneController c = requireScene();
        PropDefinition restored = GltfJson.copyProp(dragSnapshot);
        restored.id = dragId;
        removeEuler(dragId);
        boolean ok = c.findProp(dragId) != null && c.updateProp(restored);
        dragSnapshot = null;
        dragBefore = null;
        dragCancelled = true;
        endGizmoDeferral(); // the restored pre-drag state is saved right away
        return ok;
    }

    private void finishDragIfAny() {
        if (dragSnapshot != null) {
            endDrag();
        }
        dragCancelled = false;
        dragPivot = null;
    }

    // ------------------------------------------------------------------ pivot (M7)

    /**
     * Model-space pivot of a prop for the gizmo and the pivot-aware tools: the pivot latched at
     * {@link #beginDrag()} while that prop is being dragged, else {@link #livePivot(String)}.
     */
    public Vector3f localPivot(String id) {
        if (dragPivot != null && Objects.equals(id, dragId)) {
            return new Vector3f(dragPivot);
        }
        return livePivot(id);
    }

    /**
     * Pivot from the last evaluation: center of {@code PosedInstance.modelBounds()} (model root space,
     * independent of the prop transform) with {@link PivotMode#BOUNDS_CENTER}, else (0, 0, 0). Props
     * that were never evaluated (or have no geometry) fall back to the origin.
     */
    public Vector3f livePivot(String id) {
        if (pivotMode == PivotMode.MODEL_ORIGIN || id == null) {
            return new Vector3f();
        }
        ClientSceneController c = scene();
        PosedInstance posed = c == null ? null : c.getPosedProp(id);
        Bounds3f b = posed == null || Double.isNaN(posed.tick()) ? null : posed.modelBounds();
        return GizmoMath.localPivot(b, true, new Vector3f());
    }

    /** World-space gizmo pivot of a prop at {@code tick} (double precision). */
    public Vector3d worldPivot(String id, double tick) {
        Vector3d p = new Vector3d();
        Quaternionf r = new Quaternionf();
        Vector3f s = new Vector3f();
        currentTransform(id, tick, p, r, s);
        return GizmoMath.worldPivot(p, r, s, localPivot(id), new Vector3d());
    }

    /**
     * Rest-pose model bounds of a model path (evaluated once at tick 0 with a default prop and cached
     * per loaded asset), or {@link Bounds3f#EMPTY} when the model cannot be loaded.
     */
    public Bounds3f restModelBounds(String modelPath) {
        ClientSceneController c = scene();
        if (c == null || modelPath == null) {
            return Bounds3f.EMPTY;
        }
        GltfAsset asset = c.getLoadedAsset(modelPath);
        if (asset == null) {
            asset = c.loadAssetForInspection(modelPath);
        }
        if (asset == null) {
            return Bounds3f.EMPTY;
        }
        RestBounds cached = restBounds.get(modelPath);
        if (cached != null && cached.asset() == asset) {
            return cached.bounds();
        }
        PoseEvaluator ev = new PoseEvaluator(asset);
        PosedInstance inst = ev.newInstance();
        PropDefinition def = new PropDefinition();
        def.assetPath = modelPath;
        ev.evaluate(def, 0.0, inst);
        Bounds3f b = inst.modelBounds();
        restBounds.put(modelPath, new RestBounds(asset, b));
        return b;
    }

    /** Rest bounds of the armed click-to-place model (placement preview box), or null. */
    public Bounds3f placementBounds() {
        Placement p = placement();
        return p == null ? null : restModelBounds(p.modelPath());
    }

    /** Prop position for click-to-place: bottom-center of the rest bounds on {@code hit} (identity, scale 1). */
    public Vector3d placementPosition(String modelPath, Vector3d hit) {
        return GizmoMath.bottomCenterPlacement(hit, new Quaternionf(), new Vector3f(1f, 1f, 1f),
                restModelBounds(modelPath), new Vector3d());
    }

    // ------------------------------------------------------------------ Euler cache

    private void removeEuler(String id) {
        if (id == null) {
            return;
        }
        String keyPrefix = "key:" + id + "@";
        eulerCache.keySet().removeIf(k -> k.equals(id) || k.startsWith(keyPrefix));
    }

    /** Number of cached Euler entries (bounded by {@link #EULER_CACHE_MAX}). */
    public int eulerCacheSize() {
        return eulerCache.size();
    }

    /**
     * Inspector Euler angles (degrees XYZ) for a rotation. The last values typed by the user are kept
     * while they still produce the same quaternion, so dragging past +-90 deg does not jump
     * (gimbal re-decomposition only happens after an external rotation change).
     */
    public float[] eulerDegrees(String id, Quaternionf rotation) {
        EulerEntry cached = eulerCache.get(id);
        if (cached != null && GizmoMath.sameRotation(cached.source(), rotation, 1e-6f)) {
            return cached.degrees();
        }
        Vector3f e = GizmoMath.quatToEulerDegrees(rotation, new Vector3f());
        float[] out = {e.x, e.y, e.z};
        eulerCache.put(id, new EulerEntry(out, new Quaternionf(rotation)));
        return out;
    }

    /** Stores user-typed Euler degrees and returns the matching quaternion. */
    public Quaternionf setEulerDegrees(String id, float[] deg) {
        Quaternionf q = GizmoMath.eulerDegreesToQuat(new Vector3f(deg[0], deg[1], deg[2]), new Quaternionf());
        eulerCache.put(id, new EulerEntry(deg.clone(), new Quaternionf(q)));
        return q;
    }

    // ------------------------------------------------------------------ transform keyframes

    private static int indexAt(List<? extends Object> keys, java.util.function.ToDoubleFunction<Object> tick, double t) {
        for (int i = 0; i < keys.size(); i++) {
            if (Math.abs(tick.applyAsDouble(keys.get(i)) - t) <= TICK_EPSILON) {
                return i;
            }
        }
        return -1;
    }

    private static int transformIndex(PropDefinition p, double tick) {
        return indexAt(p.transformKeyframes, k -> ((TransformKeyframe) k).tick(), tick);
    }

    /**
     * Key from the prop's base transform; keeps the old interpolation when {@code mode} is null (an existing
     * key without a mode stays LINEAR, like the evaluator); a brand-new key gets {@code newKeyMode}.
     */
    private static void upsertTransformKey(PropDefinition p, double tick, InterpolationMode mode,
            InterpolationMode newKeyMode) {
        int i = transformIndex(p, tick);
        InterpolationMode m = mode != null ? mode
                : i >= 0 ? orLinear(p.transformKeyframes.get(i).interpolation()) : orLinear(newKeyMode);
        TransformKeyframe k = new TransformKeyframe(tick, new Vector3d(p.position), new Quaternionf(p.rotation),
                new Vector3f(p.scale), m);
        if (i >= 0) {
            p.transformKeyframes.set(i, k);
        } else {
            p.transformKeyframes.add(k);
        }
    }

    /** Adds / replaces the transform key at {@code tick} with the prop's current editable transform. */
    public boolean setTransformKeyframe(String id, int tick, InterpolationMode mode) {
        ClientSceneController c = requireScene();
        if (c.findProp(id) == null) {
            return false;
        }
        Vector3d pos = new Vector3d();
        Quaternionf rot = new Quaternionf();
        Vector3f scale = new Vector3f();
        currentTransform(id, tick, pos, rot, scale);
        InterpolationMode newKeyMode = defaultInterpolation();
        return transact("Set Transform Keyframe", List.of(id), () -> edit(id, p -> {
            p.position = pos;
            p.rotation = rot;
            p.scale = scale;
            upsertTransformKey(p, tick, mode == null ? newKeyMode : mode, newKeyMode);
        }));
    }

    public boolean deleteTransformKeyframe(String id, int tick) {
        PropLocation loc = requireScene().findProp(id);
        if (loc == null || transformIndex(loc.prop(), tick) < 0) {
            return false;
        }
        return transact("Delete Keyframe", List.of(id), () -> edit(id, p -> p.transformKeyframes.remove(transformIndex(p, tick))));
    }

    // ------------------------------------------------------------------ visibility keyframes

    public boolean setVisibilityKeyframe(String id, int tick, boolean visible) {
        if (requireScene().findProp(id) == null) {
            return false;
        }
        return transact("Set Visibility Keyframe", List.of(id), () -> edit(id, p -> {
            Keyframe<Boolean> k = new Keyframe<>(tick, visible, InterpolationMode.STEP);
            int i = indexAt(p.visibilityKeyframes, o -> ((Keyframe<?>) o).tick(), tick);
            if (i >= 0) {
                p.visibilityKeyframes.set(i, k);
            } else {
                p.visibilityKeyframes.add(k);
            }
        }));
    }

    /** Keys the inverse of the evaluated visibility at {@code tick} ("+ Toggle Visibility Keyframe"). */
    public boolean toggleVisibilityKeyframe(String id, int tick) {
        return setVisibilityKeyframe(id, tick, !visibilityAt(id, tick));
    }

    public boolean deleteVisibilityKeyframe(String id, int tick) {
        PropLocation loc = requireScene().findProp(id);
        if (loc == null || indexAt(loc.prop().visibilityKeyframes, o -> ((Keyframe<?>) o).tick(), tick) < 0) {
            return false;
        }
        return transact("Delete Keyframe", List.of(id), () -> edit(id, p -> p.visibilityKeyframes.remove(
                indexAt(p.visibilityKeyframes, o -> ((Keyframe<?>) o).tick(), tick))));
    }

    // ------------------------------------------------------------------ bone keyframes

    /** Adds / replaces a bone rotation key (Euler degrees XYZ, additive to the rest / clip pose). */
    public boolean setBoneKeyframe(String id, String nodeName, int tick, Vector3f eulerDegrees, InterpolationMode mode) {
        Objects.requireNonNull(nodeName, "nodeName");
        if (requireScene().findProp(id) == null) {
            return false;
        }
        InterpolationMode newKeyMode = defaultInterpolation();
        return transact("Set Bone Keyframe", List.of(id), () -> edit(id, p -> upsertBoneKey(p, nodeName, tick,
                new Vector3f(eulerDegrees), mode, newKeyMode)));
    }

    private static InterpolationMode orLinear(InterpolationMode m) {
        return m == null ? InterpolationMode.LINEAR : m;
    }

    private static void upsertBoneKey(PropDefinition p, String nodeName, int tick, Vector3f value, InterpolationMode mode,
            InterpolationMode newKeyMode) {
        KeyframeTrack<Vector3f> track = p.nodeRotationTracks.get(nodeName);
        List<Keyframe<Vector3f>> keys = track == null || track.keyframes() == null ? new ArrayList<>()
                : new ArrayList<>(track.keyframes());
        int i = indexAt(keys, o -> ((Keyframe<?>) o).tick(), tick);
        InterpolationMode m = mode != null ? mode
                : i >= 0 ? orLinear(keys.get(i).interpolation()) : orLinear(newKeyMode);
        Keyframe<Vector3f> k = new Keyframe<>(tick, new Vector3f(value), m);
        if (i >= 0) {
            keys.set(i, k);
        } else {
            keys.add(k);
        }
        p.nodeRotationTracks.put(nodeName, new KeyframeTrack<>(keys));
    }

    public boolean deleteBoneKeyframe(String id, String nodeName, int tick) {
        PropLocation loc = requireScene().findProp(id);
        KeyframeTrack<Vector3f> t = loc == null ? null : loc.prop().nodeRotationTracks.get(nodeName);
        if (t == null || indexAt(t.keyframes(), o -> ((Keyframe<?>) o).tick(), tick) < 0) {
            return false;
        }
        return transact("Delete Keyframe", List.of(id), () -> edit(id, p -> {
            List<Keyframe<Vector3f>> keys = new ArrayList<>(p.nodeRotationTracks.get(nodeName).keyframes());
            keys.remove(indexAt(keys, o -> ((Keyframe<?>) o).tick(), tick));
            if (keys.isEmpty()) {
                p.nodeRotationTracks.remove(nodeName);
            } else {
                p.nodeRotationTracks.put(nodeName, new KeyframeTrack<>(keys));
            }
        }));
    }

    /** Evaluated bone Euler degrees at {@code tick} (zero when the bone has no track). */
    public Vector3f boneEulerAt(String id, String nodeName, double tick) {
        PropLocation loc = requireScene().findProp(id);
        Vector3f out = new Vector3f();
        KeyframeTrack<Vector3f> t = loc == null ? null : loc.prop().nodeRotationTracks.get(nodeName);
        if (t != null) {
            TrackEvaluator.evaluateEuler(t, tick, out);
        }
        return out;
    }

    /** Sorted, de-duplicated ticks of every key of a prop (transform, visibility, bones). */
    public List<Integer> keyframeTicks(String id) {
        PropLocation loc = requireScene().findProp(id);
        if (loc == null) {
            return List.of();
        }
        Set<Integer> ticks = new TreeSet<>();
        for (KeyRef r : TimelineTrackModel.allKeys(loc.prop())) {
            ticks.add(r.tick());
        }
        return List.copyOf(ticks);
    }

    /** Every concrete key of a prop at {@code tick}. */
    public List<KeyRef> keysAt(String id, int tick) {
        PropDefinition p = prop(id);
        if (p == null) {
            return List.of();
        }
        List<KeyRef> out = new ArrayList<>();
        for (KeyRef r : TimelineTrackModel.allKeys(p)) {
            if (r.tick() == tick) {
                out.add(r);
            }
        }
        return out;
    }

    /** "Delete Keyframe at Playhead": every channel of the prop at {@code tick}, one step. */
    public boolean deleteKeysAt(String id, int tick) {
        return deleteKeys(keysAt(id, tick));
    }

    /** "Interpolation at Playhead": every interpolable key of the prop at {@code tick}. */
    public boolean setInterpolationAt(String id, int tick, InterpolationMode mode) {
        List<KeyRef> refs = new ArrayList<>(keysAt(id, tick));
        refs.removeIf(r -> r.channel() == Channel.VISIBILITY);
        return !refs.isEmpty() && setKeysInterpolation(refs, mode);
    }

    // ------------------------------------------------------------------ prev / next keyframe

    /** Smallest key tick strictly greater than {@code from} across every listed prop, or -1. */
    public int nextKeyframeTick(int from) {
        return neighbourTick(null, from, true);
    }

    /** Largest key tick strictly smaller than {@code from} across every listed prop, or -1. */
    public int prevKeyframeTick(int from) {
        return neighbourTick(null, from, false);
    }

    /** {@link #nextKeyframeTick(int)} restricted to one prop. */
    public int nextKeyframeTick(String id, int from) {
        return neighbourTick(id, from, true);
    }

    public int prevKeyframeTick(String id, int from) {
        return neighbourTick(id, from, false);
    }

    private int neighbourTick(String onlyId, int from, boolean next) {
        ClientSceneController c = scene();
        if (c == null) {
            return -1;
        }
        int best = -1;
        for (PropLocation loc : c.listEditableProps()) {
            if (onlyId != null && !onlyId.equals(loc.prop().id)) {
                continue;
            }
            for (KeyRef r : TimelineTrackModel.allKeys(loc.prop())) {
                best = closer(best, r.tick(), from, next);
            }
        }
        return best;
    }

    /** Pure helper: keeps the candidate tick nearest to {@code from} on the requested side. */
    static int closer(int best, int tick, int from, boolean next) {
        if (next ? tick <= from : tick >= from) {
            return best;
        }
        if (best < 0) {
            return tick;
        }
        return next ? Math.min(best, tick) : Math.max(best, tick);
    }

    // ------------------------------------------------------------------ field-edit save deferral

    /** An inspector / popup field drag started: defer auto-save until {@link #endFieldEditIfIdle}. */
    public void beginFieldEdit() {
        ClientSceneController c = scene();
        if (c != null && !fieldDeferred) {
            flushPending();
            fieldDeferred = true;
            c.beginDeferredSave();
        }
    }

    /**
     * Once per frame: when no ImGui item is active any more, commits the field session as one history
     * step (and flushes the deferred save) or commits a pending button / combo step.
     */
    public void endFieldEditIfIdle(boolean anyItemActive) {
        if (anyItemActive) {
            return;
        }
        if (fieldDeferred) {
            fieldDeferred = false;
            flushPending();
            ClientSceneController c = scene();
            if (c != null) {
                c.endDeferredSave();
            }
        } else if (pending != null && !pending.explicit) {
            flushPending();
        }
    }

    public boolean isFieldEditing() {
        return fieldDeferred;
    }

    // ------------------------------------------------------------------ track UI metadata

    /**
     * Expands / collapses a timeline row. Per-replay UI state only: never rewrites a shared scene file,
     * never re-merges the scene and is not an undo step.
     */
    public boolean toggleCollapsed(String id) {
        ClientSceneController c = requireScene();
        return c.findProp(id) != null && c.setPropExpanded(id, !c.isPropExpanded(id));
    }

    /** Effective timeline row colour (0xRRGGBB) of a prop in this replay, or null for the default. */
    public Integer trackColour(PropDefinition p) {
        ClientSceneController c = scene();
        return c == null ? (p == null ? null : p.trackColour) : c.trackColourOf(p);
    }

    public boolean rename(String id, String name) {
        if (requireScene().findProp(id) == null) {
            return false;
        }
        String n = name == null || name.isBlank() ? null : name.trim();
        return transact("Rename Prop", List.of(id), () -> edit(id, p -> p.name = n));
    }

    /**
     * Sets the timeline row colour (0xRRGGBB) or null for the default. Replay props store it on the prop;
     * shared props store a per-replay override so the scene file is never rewritten. Undoable either way.
     */
    public boolean setTrackColour(String id, Integer rgb) {
        PropLocation loc = requireScene().findProp(id);
        if (loc == null) {
            return false;
        }
        return transact("Change Track Colour", List.of(id), () -> applyTrackColour(id, rgb));
    }

    /** Like {@link #setTrackColour} without an undo record (live colour-picker drags). */
    public boolean applyTrackColour(String id, Integer rgb) {
        ClientSceneController c = requireScene();
        PropLocation loc = c.findProp(id);
        if (loc == null) {
            return false;
        }
        Integer v = rgb == null ? null : rgb & 0xFFFFFF;
        if (loc.isWorldPreset()) {
            return c.setTrackColourOverride(id, v);
        }
        c.setTrackColourOverride(id, null); // a stale override would hide the prop's own colour
        return edit(id, p -> p.trackColour = v);
    }

    public boolean toggleVisible(String id) {
        PropLocation loc = requireScene().findProp(id);
        if (loc == null) {
            return false;
        }
        return transact(loc.prop().visible ? "Hide Prop" : "Show Prop", List.of(id), () -> edit(id, p -> p.visible = !p.visible));
    }

    public boolean clearKeyframes(String id) {
        if (requireScene().findProp(id) == null) {
            return false;
        }
        selectedKeys.removeIf(k -> k.propId().equals(id));
        return transact("Clear Keyframes", List.of(id), () -> edit(id, p -> {
            p.transformKeyframes.clear();
            p.visibilityKeyframes.clear();
            p.nodeRotationTracks.clear();
        }));
    }

    /** Display name of a prop (name, else derived from the model file). */
    public static String displayName(PropDefinition p) {
        return p.name == null || p.name.isBlank() ? defaultName(String.valueOf(p.assetPath)) : p.name;
    }

    // ------------------------------------------------------------------ camera tools

    /** "Snap to Camera (Pos + Look)": prop at the eye, +Z looking where the camera looks. */
    public boolean snapToCamera(String id, CameraPose cam, int tick) {
        return alignTransform("Snap to Camera", id, tick, p -> new Vector3d(cam.eye()),
                p -> CameraAlignment.lookWithCamera(cam));
    }

    /** "Place in Front of Camera": {@link #frontPlaceDistance()} blocks ahead (default 3), facing the camera. */
    public boolean placeInFrontOfCamera(String id, CameraPose cam, int tick) {
        return alignTransform("Place in Front of Camera", id, tick,
                p -> CameraAlignment.inFront(cam, frontPlaceDistance()), p -> CameraAlignment.faceCamera(cam));
    }

    /** "Face Camera (Full 3D)": keeps the position, rotation = view orientation. */
    public boolean faceCamera(String id, CameraPose cam, int tick) {
        return alignTransform("Face Camera", id, tick, p -> p, p -> CameraAlignment.faceCamera(cam));
    }

    /** "Face Camera (Upright Yaw)": keeps the position, rotates about +Y only. */
    public boolean faceCameraUpright(String id, CameraPose cam, int tick) {
        return alignTransform("Face Camera (Upright)", id, tick, p -> p, p -> CameraAlignment.faceCameraUpright(cam));
    }

    /** "Aim at Camera (Look-At)": keeps the position, +Z toward the eye with +Y up. */
    public boolean aimAtCamera(String id, CameraPose cam, int tick) {
        return alignTransform("Aim at Camera", id, tick, p -> p, p -> CameraAlignment.aimAt(p, cam.eye()));
    }

    /** Camera eye / yaw / pitch framing the prop (world bounds center + radius), or null. */
    public CameraAlignment.FocusTarget focusTarget(String id, CameraPose cam, int tick) {
        if (prop(id) == null) {
            return null;
        }
        Bounds3d b = worldBounds(id);
        Vector3d center;
        double radius;
        if (b != null && !b.isEmpty()) {
            center = new Vector3d((b.minX() + b.maxX()) * 0.5, (b.minY() + b.maxY()) * 0.5, (b.minZ() + b.maxZ()) * 0.5);
            radius = 0.5 * Math.sqrt(b.sizeX() * b.sizeX() + b.sizeY() * b.sizeY() + b.sizeZ() * b.sizeZ());
        } else {
            center = new Vector3d();
            currentTransform(id, tick, center, new Quaternionf(), new Vector3f());
            radius = 1.0;
        }
        return CameraAlignment.focus(cam, center, radius);
    }

    /** Last evaluated world AABB of a prop (null when not rendered / failed). */
    public Bounds3d worldBounds(String id) {
        ClientSceneController c = scene();
        PosedInstance posed = c == null ? null : c.getPosedProp(id);
        return posed == null ? null : posed.worldBounds();
    }

    private interface PosFn {
        Vector3d apply(Vector3d current);
    }

    private interface RotFn {
        Quaternionf apply(Vector3d newPos);
    }

    /**
     * Pivot-aware alignment (M7): {@code pos} maps the current world pivot to the desired one and
     * {@code rot} gets that new pivot; the stored position is then
     * {@code newPivot - newR * (S * localPivot)}, so off-origin models stay centered where the tool
     * puts them. With {@link PivotMode#MODEL_ORIGIN} (or no bounds) the pivot is the position itself.
     */
    private boolean alignTransform(String label, String id, int tick, PosFn pos, RotFn rot) {
        return alignTransform(label, id, tick, pos, rot, true);
    }

    private boolean alignTransform(String label, String id, int tick, PosFn pos, RotFn rot, boolean aroundPivot) {
        if (prop(id) == null) {
            return false;
        }
        Vector3d p = new Vector3d();
        Quaternionf r = new Quaternionf();
        Vector3f s = new Vector3f();
        currentTransform(id, tick, p, r, s);
        Vector3f lp = aroundPivot ? localPivot(id) : new Vector3f();
        Vector3d wp = GizmoMath.worldPivot(p, r, s, lp, new Vector3d());
        Vector3d nwp = pos.apply(new Vector3d(wp));
        Quaternionf computed = rot.apply(nwp);
        Quaternionf nr = computed == null ? r : computed; // null = keep the current rotation
        Vector3d np = GizmoMath.positionForPivot(nwp, nr, s, lp, new Vector3d());
        removeEuler(id);
        return transact(label, List.of(id), () -> applyTransform(id, np, nr, s, tick));
    }

    // ------------------------------------------------------------------ transform tools

    public CopiedTransform copiedTransform() {
        return copiedTransform;
    }

    /** "Copy Transform": the editable transform at {@code tick}. */
    public boolean copyTransform(String id, int tick) {
        if (prop(id) == null) {
            return false;
        }
        Vector3d p = new Vector3d();
        Quaternionf r = new Quaternionf();
        Vector3f s = new Vector3f();
        currentTransform(id, tick, p, r, s);
        copiedTransform = new CopiedTransform(p, r, s);
        return true;
    }

    public boolean pasteTransform(String id, int tick) {
        CopiedTransform t = copiedTransform;
        if (t == null || prop(id) == null) {
            return false;
        }
        removeEuler(id);
        return transact("Paste Transform", List.of(id), () -> applyTransform(id, new Vector3d(t.position()),
                new Quaternionf(t.rotation()), new Vector3f(t.scale()), tick));
    }

    /** "Drop to Ground": rests the prop's world-bounds bottom (or its origin) on {@code groundY}. */
    public boolean dropToGround(String id, int tick, double groundY) {
        if (prop(id) == null || !Double.isFinite(groundY)) {
            return false;
        }
        Bounds3d b = worldBounds(id);
        return alignTransform("Drop to Ground", id, tick, p -> new Vector3d(p.x,
                CameraAlignment.dropY(p.y, b == null || b.isEmpty() ? Double.NaN : b.minY(), groundY), p.z), p -> null);
    }

    public boolean snapPosition(String id, int tick, float step) {
        // the stored position (what the inspector shows) snaps to the grid, not the pivot
        return alignTransform("Snap Position", id, tick, p -> new Vector3d(GizmoMath.snap(p.x, step),
                GizmoMath.snap(p.y, step), GizmoMath.snap(p.z, step)), p -> null, false);
    }

    public boolean resetRotation(String id, int tick) {
        return alignTransform("Reset Rotation", id, tick, p -> p, p -> new Quaternionf());
    }

    public boolean resetScale(String id, int tick) {
        if (prop(id) == null) {
            return false;
        }
        Vector3d p = new Vector3d();
        Quaternionf r = new Quaternionf();
        Vector3f s = new Vector3f();
        currentTransform(id, tick, p, r, s);
        // M7: scale back to 1 around the pivot (the bounds center stays put)
        Vector3f lp = localPivot(id);
        Vector3f one = new Vector3f(1f, 1f, 1f);
        Vector3d np = GizmoMath.positionForPivot(GizmoMath.worldPivot(p, r, s, lp, new Vector3d()), r, one, lp,
                new Vector3d());
        return transact("Reset Scale", List.of(id), () -> applyTransform(id, np, r, one, tick));
    }

    // ------------------------------------------------------------------ timeline rows

    /** Flattened glTF timeline rows of the open replay (empty without a replay). */
    public List<Row> timelineRows() {
        ClientSceneController c = scene();
        if (c == null) {
            return List.of();
        }
        List<PropDefinition> props = new ArrayList<>();
        for (PropLocation loc : c.listEditableProps()) {
            props.add(loc.prop());
        }
        return TimelineTrackModel.flatten(props, p -> boneNames(assetOf(p.id)));
    }

    /** The live prop of an id, or null. */
    public PropDefinition prop(String id) {
        ClientSceneController c = scene();
        PropLocation loc = c == null || id == null ? null : c.findProp(id);
        return loc == null ? null : loc.prop();
    }

    /** Evaluated visibility keys at {@code tick} (true without keys). */
    public boolean visibilityAt(String id, double tick) {
        PropDefinition p = prop(id);
        return p == null || TrackEvaluator.evaluateStepBoolean(p.visibilityKeyframes, tick, true);
    }

    /**
     * The row's {@code +} button / collapsed-row click: Transform key for parent and Transform rows,
     * a Visibility key holding the current state, or a Bone key holding the evaluated bone rotation.
     */
    public boolean addKeyAtRow(Row row, int tick) {
        String id = row.propId();
        PropDefinition p = prop(id);
        if (p == null) {
            return false;
        }
        return switch (row.kind()) {
            case PROP, TRANSFORM -> setTransformKeyframe(id, tick, keepInterpolation(p, tick, defaultInterpolation()));
            case VISIBILITY -> setVisibilityKeyframe(id, tick, visibilityAt(id, tick));
            case BONE -> setBoneKeyframe(id, row.bone(), tick, boneEulerAt(id, row.bone(), tick), null);
            case ADD_BONE -> false;
        };
    }

    private static InterpolationMode keepInterpolation(PropDefinition p, int tick, InterpolationMode newKeyMode) {
        int i = transformIndex(p, tick);
        return i >= 0 ? orLinear(p.transformKeyframes.get(i).interpolation()) : orLinear(newKeyMode);
    }

    // ------------------------------------------------------------------ keyframe selection

    public Set<KeyRef> selectedKeys() {
        return java.util.Collections.unmodifiableSet(selectedKeys);
    }

    public boolean hasSelectedKeys() {
        return !selectedKeys.isEmpty();
    }

    public void clearKeySelection() {
        selectedKeys.clear();
    }

    /** Click on a key: replaces the selection, or toggles it with Ctrl ({@code toggle}). Selects the prop. */
    public void clickKeys(Collection<KeyRef> refs, boolean toggle) {
        if (refs.isEmpty()) {
            return;
        }
        if (toggle) {
            boolean allSelected = selectedKeys.containsAll(refs);
            if (allSelected) {
                selectedKeys.removeAll(refs);
            } else {
                selectedKeys.addAll(refs);
            }
        } else if (!selectedKeys.containsAll(refs)) {
            selectedKeys.clear();
            selectedKeys.addAll(refs);
        }
        select(refs.iterator().next().propId());
    }

    /** Box selection result: adds every key (selection was cleared on mouse-down unless Ctrl). */
    public void boxSelect(Collection<KeyRef> refs) {
        selectedKeys.addAll(refs);
    }

    // ------------------------------------------------------------------ keyframe edits

    private Map<String, List<KeyRef>> byProp(Collection<KeyRef> refs) {
        Map<String, List<KeyRef>> out = new LinkedHashMap<>();
        for (KeyRef r : refs) {
            out.computeIfAbsent(r.propId(), x -> new ArrayList<>()).add(r);
        }
        return out;
    }

    private interface Retick<K> {
        K apply(K key, int tick);
    }

    /** Moves the keys whose tick is in {@code moved} by delta (clamped); moved keys replace colliding ones. */
    private static <K> List<K> moveList(List<K> keys, java.util.function.ToIntFunction<K> tickOf,
            Set<Integer> moved, int delta, int maxTick, Retick<K> retick) {
        Map<Integer, K> movedOut = new LinkedHashMap<>();
        List<K> rest = new ArrayList<>();
        for (K k : keys) {
            int t = tickOf.applyAsInt(k);
            if (moved.contains(t)) {
                int nt = Math.max(0, Math.min(maxTick, t + delta));
                movedOut.put(nt, retick.apply(k, nt));
            } else {
                rest.add(k);
            }
        }
        List<K> out = new ArrayList<>();
        for (K k : rest) {
            if (!movedOut.containsKey(tickOf.applyAsInt(k))) {
                out.add(k);
            }
        }
        out.addAll(movedOut.values());
        return out;
    }

    private static Set<Integer> ticksOf(List<KeyRef> refs, Channel ch, String bone) {
        Set<Integer> out = new java.util.HashSet<>();
        for (KeyRef r : refs) {
            if (r.channel() == ch && (ch != Channel.BONE || Objects.equals(r.bone(), bone))) {
                out.add(r.tick());
            }
        }
        return out;
    }

    /** Applies a tick move of {@code refs} (all of prop {@code p}) in place. */
    static void moveInProp(PropDefinition p, List<KeyRef> refs, int delta, int maxTick) {
        p.transformKeyframes = moveList(p.transformKeyframes, k -> TimelineTrackModel.tickOf(k.tick()),
                ticksOf(refs, Channel.TRANSFORM, null), delta, maxTick,
                (k, t) -> new TransformKeyframe(t, k.position(), k.rotation(), k.scale(), k.interpolation()));
        p.visibilityKeyframes = moveList(p.visibilityKeyframes, k -> TimelineTrackModel.tickOf(k.tick()),
                ticksOf(refs, Channel.VISIBILITY, null), delta, maxTick,
                (k, t) -> new Keyframe<>(t, k.value(), k.interpolation()));
        for (Map.Entry<String, KeyframeTrack<Vector3f>> e : p.nodeRotationTracks.entrySet()) {
            Set<Integer> ticks = ticksOf(refs, Channel.BONE, e.getKey());
            if (!ticks.isEmpty()) {
                e.setValue(new KeyframeTrack<>(moveList(e.getValue().keyframes(),
                        k -> TimelineTrackModel.tickOf(k.tick()), ticks, delta, maxTick,
                        (k, t) -> new Keyframe<>(t, k.value(), k.interpolation()))));
            }
        }
    }

    private static int clampTick(int t, int maxTick) {
        return Math.max(0, Math.min(maxTick, t));
    }

    static String keyCountLabel(String verb, int n) {
        return verb + " " + (n == 1 ? "Keyframe" : n + " Keyframes");
    }

    /** Moves keys by {@code delta} ticks (ONE undo step for every prop, one flush); updates the selection. */
    public boolean moveKeys(Collection<KeyRef> refs, int delta, int maxTick) {
        if (refs.isEmpty() || delta == 0) {
            return false;
        }
        Map<String, List<KeyRef>> groups = byProp(refs);
        boolean ok = transact(keyCountLabel("Move", refs.size()), groups.keySet(), () -> {
            boolean any = false;
            for (Map.Entry<String, List<KeyRef>> e : groups.entrySet()) {
                if (prop(e.getKey()) != null) {
                    any |= edit(e.getKey(), p -> moveInProp(p, e.getValue(), delta, maxTick));
                }
            }
            return any;
        });
        retickSelection(refs, delta, maxTick);
        return ok;
    }

    private void retickSelection(Collection<KeyRef> refs, int delta, int maxTick) {
        List<KeyRef> moved = new ArrayList<>();
        for (KeyRef r : refs) {
            if (selectedKeys.remove(r)) {
                moved.add(r.withTick(clampTick(r.tick() + delta, maxTick)));
            }
        }
        selectedKeys.addAll(moved);
    }

    /** Sets the tick of keys (popup "Tick" field): a move by {@code newTick - key tick}. */
    public boolean setKeysTick(Collection<KeyRef> refs, int newTick, int maxTick) {
        if (refs.isEmpty()) {
            return false;
        }
        int delta = clampTick(newTick, maxTick) - refs.iterator().next().tick();
        return moveKeys(refs, delta, maxTick);
    }

    /** Sets the interpolation of keys (visibility keys stay STEP); one undo step. */
    public boolean setKeysInterpolation(Collection<KeyRef> refs, InterpolationMode mode) {
        Objects.requireNonNull(mode, "mode");
        Map<String, List<KeyRef>> groups = byProp(refs);
        if (groups.isEmpty()) {
            return false;
        }
        return transact("Change Interpolation", groups.keySet(), () -> {
            boolean any = false;
            for (Map.Entry<String, List<KeyRef>> e : groups.entrySet()) {
                if (prop(e.getKey()) == null) {
                    continue;
                }
                List<KeyRef> rs = e.getValue();
                any |= edit(e.getKey(), p -> {
                    Set<Integer> tt = ticksOf(rs, Channel.TRANSFORM, null);
                    p.transformKeyframes.replaceAll(k -> tt.contains(TimelineTrackModel.tickOf(k.tick()))
                            ? new TransformKeyframe(k.tick(), k.position(), k.rotation(), k.scale(), mode) : k);
                    for (Map.Entry<String, KeyframeTrack<Vector3f>> b : p.nodeRotationTracks.entrySet()) {
                        Set<Integer> bt = ticksOf(rs, Channel.BONE, b.getKey());
                        if (bt.isEmpty()) {
                            continue;
                        }
                        List<Keyframe<Vector3f>> keys = new ArrayList<>(b.getValue().keyframes());
                        keys.replaceAll(k -> bt.contains(TimelineTrackModel.tickOf(k.tick()))
                                ? new Keyframe<>(k.tick(), k.value(), mode) : k);
                        b.setValue(new KeyframeTrack<>(keys));
                    }
                });
            }
            return any;
        });
    }

    /** Deletes keys (ONE undo step for every prop, one flush) and drops them from the selection. */
    public boolean deleteKeys(Collection<KeyRef> refs) {
        if (refs.isEmpty()) {
            return false;
        }
        List<KeyRef> copy = List.copyOf(refs);
        Map<String, List<KeyRef>> groups = byProp(copy);
        boolean ok = transact(copy.size() == 1 ? "Delete Keyframe" : "Delete Keyframes", groups.keySet(), () -> {
            boolean any = false;
            for (Map.Entry<String, List<KeyRef>> e : groups.entrySet()) {
                if (prop(e.getKey()) == null) {
                    continue;
                }
                List<KeyRef> rs = e.getValue();
                any |= edit(e.getKey(), p -> {
                    Set<Integer> tt = ticksOf(rs, Channel.TRANSFORM, null);
                    p.transformKeyframes.removeIf(k -> tt.contains(TimelineTrackModel.tickOf(k.tick())));
                    Set<Integer> vt = ticksOf(rs, Channel.VISIBILITY, null);
                    p.visibilityKeyframes.removeIf(k -> vt.contains(TimelineTrackModel.tickOf(k.tick())));
                    for (var it = p.nodeRotationTracks.entrySet().iterator(); it.hasNext();) {
                        var b = it.next();
                        Set<Integer> bt = ticksOf(rs, Channel.BONE, b.getKey());
                        if (bt.isEmpty()) {
                            continue;
                        }
                        List<Keyframe<Vector3f>> keys = new ArrayList<>(b.getValue().keyframes());
                        keys.removeIf(k -> bt.contains(TimelineTrackModel.tickOf(k.tick())));
                        if (keys.isEmpty()) {
                            it.remove();
                        } else {
                            b.setValue(new KeyframeTrack<>(keys));
                        }
                    }
                });
            }
            return any;
        });
        selectedKeys.removeAll(copy);
        return ok;
    }

    public boolean deleteSelectedKeys() {
        return deleteKeys(List.copyOf(selectedKeys));
    }

    /** The stored transform key at a tick, or null. */
    public TransformKeyframe transformKeyAt(String id, int tick) {
        PropDefinition p = prop(id);
        if (p == null) {
            return null;
        }
        int i = transformIndex(p, tick);
        return i < 0 ? null : p.transformKeyframes.get(i);
    }

    /** Replaces the value of an existing transform key (interpolation kept). */
    public boolean setTransformKeyValue(String id, int tick, Vector3d pos, Quaternionf rot, Vector3f scale) {
        PropDefinition p = prop(id);
        if (p == null || transformIndex(p, tick) < 0) {
            return false;
        }
        return edit(id, x -> {
            int i = transformIndex(x, tick);
            TransformKeyframe k = x.transformKeyframes.get(i);
            x.transformKeyframes.set(i, new TransformKeyframe(k.tick(), new Vector3d(pos),
                    new Quaternionf(rot).normalize(), GizmoMath.clampScale(new Vector3f(scale)), k.interpolation()));
        });
    }

    /** Stored value of a visibility key, or null. */
    public Boolean visibilityKeyAt(String id, int tick) {
        PropDefinition p = prop(id);
        if (p == null) {
            return null;
        }
        for (Keyframe<Boolean> k : p.visibilityKeyframes) {
            if (TimelineTrackModel.tickOf(k.tick()) == tick) {
                return k.value();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ keyframe copy / paste (UX #7)

    /** Copies keys relative to the earliest copied tick; returns the number copied. */
    public int copyKeys(Collection<KeyRef> refs) {
        List<CopiedKey> out = new ArrayList<>();
        int base = Integer.MAX_VALUE;
        for (KeyRef r : refs) {
            if (keyExists(r)) {
                base = Math.min(base, r.tick());
            }
        }
        for (KeyRef r : refs) {
            PropDefinition p = prop(r.propId());
            if (p == null || TimelineTrackModel.interpolationOf(p, r) == null) {
                continue;
            }
            CopiedKey ck = copyOf(p, r, r.tick() - base);
            if (ck != null) {
                out.add(ck);
            }
        }
        if (out.isEmpty()) {
            return 0;
        }
        keyClipboard = List.copyOf(out);
        keyClipboardActive = true;
        return out.size();
    }

    public int copySelectedKeys() {
        return copyKeys(List.copyOf(selectedKeys));
    }

    private static CopiedKey copyOf(PropDefinition p, KeyRef r, int rel) {
        switch (r.channel()) {
            case TRANSFORM -> {
                for (TransformKeyframe k : p.transformKeyframes) {
                    if (TimelineTrackModel.tickOf(k.tick()) == r.tick()) {
                        TransformKeyframe v = new TransformKeyframe(0, new Vector3d(k.position()),
                                new Quaternionf(k.rotation()), new Vector3f(k.scale()), k.interpolation());
                        return new CopiedKey(p.id, r.channel(), null, rel, v, k.interpolation());
                    }
                }
            }
            case VISIBILITY -> {
                for (Keyframe<Boolean> k : p.visibilityKeyframes) {
                    if (TimelineTrackModel.tickOf(k.tick()) == r.tick()) {
                        return new CopiedKey(p.id, r.channel(), null, rel, Boolean.TRUE.equals(k.value()),
                                InterpolationMode.STEP);
                    }
                }
            }
            case BONE -> {
                KeyframeTrack<Vector3f> t = p.nodeRotationTracks.get(r.bone());
                if (t != null && t.keyframes() != null) {
                    for (Keyframe<Vector3f> k : t.keyframes()) {
                        if (TimelineTrackModel.tickOf(k.tick()) == r.tick()) {
                            return new CopiedKey(p.id, r.channel(), r.bone(), rel, new Vector3f(k.value()),
                                    k.interpolation());
                        }
                    }
                }
            }
            default -> {
            }
        }
        return null;
    }

    public boolean hasKeyClipboard() {
        return !keyClipboard.isEmpty();
    }

    public int keyClipboardSize() {
        return keyClipboard.size();
    }

    /** True while our clipboard is the most recent copy (a Flashback Ctrl+C clears it). */
    public boolean isKeyClipboardActive() {
        return keyClipboardActive && !keyClipboard.isEmpty();
    }

    /** Flashback copied its own keyframes: Ctrl+V belongs to Flashback again. */
    public void markFlashbackClipboard() {
        keyClipboardActive = false;
    }

    /**
     * Pastes the clipboard at {@code atTick} (relative offsets kept, clamped to [0, maxTick]) as ONE undo
     * step. A clipboard copied from a single prop pastes into {@code targetId} when given (else the
     * selected prop, else the source prop); multi-prop clipboards paste into their source props.
     * The pasted keys become the key selection. Returns the number of keys written.
     */
    public int pasteKeys(int atTick, int maxTick, String targetId) {
        if (keyClipboard.isEmpty() || scene() == null) {
            return 0;
        }
        Set<String> sources = new LinkedHashSet<>();
        for (CopiedKey k : keyClipboard) {
            sources.add(k.propId());
        }
        String single = sources.size() == 1 ? (targetId != null && prop(targetId) != null ? targetId
                : selectedId() != null ? selectedId() : sources.iterator().next()) : null;
        Map<String, List<CopiedKey>> byTarget = new LinkedHashMap<>();
        for (CopiedKey k : keyClipboard) {
            String target = single != null ? single : k.propId();
            if (prop(target) != null) {
                byTarget.computeIfAbsent(target, x -> new ArrayList<>()).add(k);
            }
        }
        if (byTarget.isEmpty()) {
            return 0;
        }
        int n = byTarget.values().stream().mapToInt(List::size).sum();
        List<KeyRef> pasted = new ArrayList<>();
        transact(keyCountLabel("Paste", n), byTarget.keySet(), () -> {
            for (Map.Entry<String, List<CopiedKey>> e : byTarget.entrySet()) {
                edit(e.getKey(), p -> {
                    for (CopiedKey k : e.getValue()) {
                        int t = clampTick(atTick + k.relTick(), Math.max(0, maxTick));
                        pasteInto(p, k, t);
                        pasted.add(new KeyRef(p.id, k.channel(), k.bone(), t));
                    }
                });
            }
            return null;
        });
        selectedKeys.clear();
        selectedKeys.addAll(pasted);
        if (single != null) {
            select(single);
        }
        return pasted.size();
    }

    private static void pasteInto(PropDefinition p, CopiedKey k, int t) {
        switch (k.channel()) {
            case TRANSFORM -> {
                TransformKeyframe v = (TransformKeyframe) k.value();
                TransformKeyframe nk = new TransformKeyframe(t, new Vector3d(v.position()), new Quaternionf(v.rotation()),
                        new Vector3f(v.scale()), k.interpolation());
                int i = transformIndex(p, t);
                if (i >= 0) {
                    p.transformKeyframes.set(i, nk);
                } else {
                    p.transformKeyframes.add(nk);
                }
            }
            case VISIBILITY -> {
                Keyframe<Boolean> nk = new Keyframe<>(t, (Boolean) k.value(), InterpolationMode.STEP);
                int i = indexAt(p.visibilityKeyframes, o -> ((Keyframe<?>) o).tick(), t);
                if (i >= 0) {
                    p.visibilityKeyframes.set(i, nk);
                } else {
                    p.visibilityKeyframes.add(nk);
                }
            }
            case BONE -> upsertBoneKey(p, k.bone(), t, (Vector3f) k.value(), orLinear(k.interpolation()),
                    InterpolationMode.LINEAR);
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ keyframe tick-drag

    public boolean isKeyDragging() {
        return keyDragSnapshots != null;
    }

    /** Starts dragging the selected keys horizontally (snapshots their props, defers saving). */
    public boolean beginKeyDrag() {
        ClientSceneController c = scene();
        if (c == null || selectedKeys.isEmpty() || keyDragSnapshots != null) {
            return false;
        }
        flushPending();
        keyDragRefs = List.copyOf(selectedKeys);
        keyDragSnapshots = new LinkedHashMap<>();
        keyDragBefore = new LinkedHashMap<>();
        for (String id : byProp(keyDragRefs).keySet()) {
            PropDefinition p = prop(id);
            if (p != null) {
                keyDragSnapshots.put(id, GltfJson.copyProp(p));
                keyDragBefore.put(id, capture(id));
            }
        }
        keyDragSeq = HistorySeq.next();
        keyDragDelta = 0;
        c.beginDeferredSave();
        return true;
    }

    /** Live preview: re-applies the move by {@code delta} from the snapshot (no disk I/O). */
    public void updateKeyDrag(int delta, int maxTick) {
        if (keyDragSnapshots == null || delta == keyDragDelta) {
            return;
        }
        ClientSceneController c = requireScene();
        Map<String, List<KeyRef>> groups = byProp(keyDragRefs);
        for (Map.Entry<String, PropDefinition> e : keyDragSnapshots.entrySet()) {
            if (c.findProp(e.getKey()) == null) {
                continue;
            }
            PropDefinition copy = GltfJson.copyProp(e.getValue());
            copy.id = e.getKey();
            moveInProp(copy, groups.getOrDefault(e.getKey(), List.of()), delta, maxTick);
            c.updateProp(copy);
        }
        selectedKeys.clear();
        for (KeyRef r : keyDragRefs) {
            selectedKeys.add(r.withTick(clampTick(r.tick() + delta, maxTick)));
        }
        keyDragDelta = delta;
    }

    public int keyDragDelta() {
        return keyDragDelta;
    }

    /** Mouse released: ONE undo step for every moved prop, single flush. */
    public void endKeyDrag() {
        if (keyDragSnapshots == null) {
            return;
        }
        if (keyDragDelta != 0) {
            List<PropChange> changes = new ArrayList<>();
            for (Map.Entry<String, PropState> e : keyDragBefore.entrySet()) {
                PropState after = capture(e.getKey());
                if (!sameState(e.getValue(), after)) {
                    changes.add(new PropChange(e.getKey(), e.getValue(), after));
                }
            }
            history().push(new Transaction(keyDragSeq, keyCountLabel("Move", keyDragRefs.size()), changes,
                    selectedId, selectedId));
        }
        finishKeyDrag();
    }

    /** Escape: restores the pre-drag keys and selection, then saves. */
    public void cancelKeyDrag() {
        if (keyDragSnapshots == null) {
            return;
        }
        ClientSceneController c = requireScene();
        for (Map.Entry<String, PropDefinition> e : keyDragSnapshots.entrySet()) {
            if (c.findProp(e.getKey()) != null) {
                PropDefinition restored = GltfJson.copyProp(e.getValue());
                restored.id = e.getKey();
                c.updateProp(restored);
            }
        }
        selectedKeys.clear();
        selectedKeys.addAll(keyDragRefs);
        finishKeyDrag();
    }

    private void finishKeyDrag() {
        keyDragSnapshots = null;
        keyDragBefore = null;
        keyDragRefs = null;
        keyDragDelta = 0;
        ClientSceneController c = scene();
        if (c != null) {
            c.endDeferredSave();
        }
    }

    // ------------------------------------------------------------------ asset info

    public GltfAsset assetOf(String id) {
        ClientSceneController c = requireScene();
        PropLocation loc = c.findProp(id);
        if (loc == null) {
            return null;
        }
        GltfAsset a = c.getLoadedAsset(loc.prop().assetPath);
        return a != null ? a : c.loadAssetForInspection(loc.prop().assetPath);
    }

    /** Skin joint names (all skins, declaration order); all named nodes when the model has no skin. */
    public static List<String> boneNames(GltfAsset asset) {
        if (asset == null) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (GltfSkin skin : asset.skins()) {
            for (int j : skin.joints()) {
                if (j >= 0 && j < asset.nodes().size()) {
                    String n = asset.nodes().get(j).name();
                    if (n != null && !n.isBlank()) {
                        names.add(n);
                    }
                }
            }
        }
        if (names.isEmpty()) {
            for (GltfNode node : asset.nodes()) {
                if (node.name() != null && !node.name().isBlank()) {
                    names.add(node.name());
                }
            }
        }
        return List.copyOf(names);
    }

    public static List<String> clipNames(GltfAsset asset) {
        if (asset == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < asset.animations().size(); i++) {
            GltfAnimation a = asset.animations().get(i);
            out.add(a.name() == null || a.name().isBlank() ? "clip " + i : a.name());
        }
        return out;
    }

    /**
     * Model load errors of every listed prop, keyed by model path (insertion order). Used for the
     * "Errors (N)" menu, the row badges and the one-shot toast.
     */
    public Map<String, String> loadErrors() {
        ClientSceneController c = scene();
        if (c == null) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (PropLocation loc : c.listEditableProps()) {
            String err = c.getPropLoadError(loc.prop().id);
            if (err == null) {
                err = c.getAssetLoadError(loc.prop().assetPath);
            }
            if (err != null) {
                out.putIfAbsent(String.valueOf(loc.prop().assetPath), err);
            }
        }
        return out;
    }

    /** Case-insensitive substring filter of model paths (UX #13); blank filter keeps everything. */
    public static List<String> filterModels(List<String> models, String filter) {
        String f = filter == null ? "" : filter.trim().toLowerCase(java.util.Locale.ROOT);
        if (f.isEmpty()) {
            return models;
        }
        List<String> out = new ArrayList<>();
        for (String m : models) {
            if (m.toLowerCase(java.util.Locale.ROOT).contains(f)) {
                out.add(m);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ persistence

    public int save() {
        ClientSceneController c = scene();
        return c == null ? 0 : c.saveAllDirty();
    }

    /**
     * "Reload glTF Models": flushes dirty sidecars, then re-parses only the model files and textures
     * ({@link ClientSceneController#reloadAssetsOnly()}). Props, keyframes, selection and undo history
     * are kept; an in-progress gizmo / keyframe drag is committed first.
     */
    public void reloadModels() {
        ClientSceneController c = scene();
        if (c == null) {
            return;
        }
        reloadRequests++;
        finishDragIfAny();
        if (isKeyDragging()) {
            endKeyDrag();
        }
        c.reloadAssetsOnly();
    }

    public int reloadRequests() {
        return reloadRequests;
    }

    public boolean isDirty() {
        ClientSceneController c = scene();
        return c != null && c.isDirty();
    }

    /** Last sidecar save failure of the open replay (null when every dirty file was written). */
    public String lastSaveError() {
        ClientSceneController c = scene();
        return c == null ? null : c.lastSaveError();
    }

    /** Status line for the save indicator: error, pending or saved. */
    public String saveStatus() {
        String err = lastSaveError();
        if (err != null) {
            return "Save failed (will retry on next edit): " + err;
        }
        return isDirty() ? "Saving..." : "All changes saved automatically.";
    }

    private ClientSceneController requireScene() {
        ClientSceneController c = scene();
        if (c == null) {
            throw new IllegalStateException("no replay is open");
        }
        return c;
    }
}
