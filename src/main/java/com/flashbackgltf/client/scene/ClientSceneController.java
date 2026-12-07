package com.flashbackgltf.client.scene;

import com.flashbackgltf.client.config.GltfClientConfig;
import com.flashbackgltf.core.persistence.GltfUserConfig;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfLoadException;
import com.flashbackgltf.core.asset.GltfLoader;
import com.flashbackgltf.core.persistence.FileStampTracker;
import com.flashbackgltf.client.scene.ReplayEnvironment.SceneEntry;
import com.flashbackgltf.client.scene.ReplayEnvironment.SceneSnapshot;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.PropScope;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.ResolvedProp;
import com.flashbackgltf.core.persistence.SceneBucket;
import com.flashbackgltf.core.persistence.SceneBuckets;
import com.flashbackgltf.core.persistence.SceneGltfState;
import com.flashbackgltf.core.persistence.SceneMerger;
import com.flashbackgltf.core.persistence.SidecarStore;
import com.flashbackgltf.core.persistence.TrashedSceneBucket;
import com.flashbackgltf.core.runtime.PoseEvaluator;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-side owner of the glTF scene of the open replay (client / render thread only).
 *
 * <p><b>Lifecycle.</b> {@link #clientTick()} polls {@link ReplayEnvironment#activeReplayUuid()};
 * on open / switch it loads {@code gltf_states/<uuid>.json} plus every linked
 * {@code gltf_scenes/<scene>.json} ({@link SidecarStore} + {@link SceneMerger}); on close / switch it
 * saves dirty state and releases every asset ({@link AssetLifecycleListener#onAllAssetsUnloaded()}).
 *
 * <p><b>Models.</b> {@code PropDefinition.assetPath} is resolved against
 * {@code <dataDir>/gltf_models/} (or used as-is when absolute): {@code .glb}, {@code .gltf} and
 * {@code .zip} (single model entry, or {@code archive.zip!/inner/path.glb}; multi-model archives are
 * listed entry by entry). Assets are shared per path; every prop owns a dedicated {@link PosedInstance}.
 *
 * <p><b>Asset retention.</b> A loaded (or failed) asset stays cached while any editable prop of the open
 * replay references its path - including shared props hidden in this replay or with
 * {@code visible == false} (which get no render slot) - or while it was loaded for UI inspection.
 * Edits therefore never evict and re-parse models; failures are memoized (no re-parse per UI frame).
 * Assets are released only on replay close / switch, {@link #reloadAssetsOnly()}, {@link #reloadNow()},
 * a file-stamp change (hot-reload) or when no prop references the path any more.
 *
 * <p><b>Hot-reload.</b> Every {@code hotReloadIntervalTicks} client ticks (user setting, default {@value #HOT_RELOAD_INTERVAL_TICKS}; never while exporting or when disabled)
 * the sidecar and model files are polled with a {@link FileStampTracker}; changed sidecars are re-read
 * (unless they hold unsaved edits), changed models are reloaded and their textures released.
 *
 * <p><b>Auto-save.</b> Every mutation ({@link #addProp}, {@link #updateProp}, {@link #deleteProp},
 * {@link #moveProp}, {@link #setSharedPropHidden}) writes the dirty sidecars immediately, unless a
 * deferred-save section is open ({@link #beginDeferredSave()} during gizmo / keyframe / field drags):
 * then nothing touches the disk until the outermost {@link #endDeferredSave()} flushes once.
 *
 * <p><b>Flashback scenes (M9).</b> Props live in three scopes ({@link PropScope}): the active Flashback
 * scene's {@link SceneBucket} ("This Scene", the default), {@code replayWideProps} ("All Scenes") and
 * linked World Presets. {@link #syncScenes()} (every client tick and render frame) reconciles the
 * buckets with {@link ReplayEnvironment#sceneSnapshot()} by scene object identity: switch, create,
 * rename and delete ("Delete forever" moves the scene's props into {@code trashedSceneBuckets}). While
 * exporting nothing is rebound or mutated: Flashback's {@code EditorState.copy()} hands out fresh scene
 * objects, so the export view is resolved read-only by {@code (index, name)}
 * ({@link SceneBuckets#resolveBucket}).
 */
public final class ClientSceneController implements RenderablePropSource {

    public static final String MODELS_DIR = "gltf_models";
    public static final int HOT_RELOAD_INTERVAL_TICKS = 10;
    /** Separator selecting an entry inside a zip: {@code models.zip!/dir/model.glb}. */
    public static final String ZIP_ENTRY_SEPARATOR = "!/";

    private static final Logger LOGGER = LoggerFactory.getLogger("flashback_gltf/scene");
    private static final int MODEL_SCAN_DEPTH = 4;

    /** A loaded (or failed) asset shared by all props referencing the same path. */
    private static final class LoadedAsset {
        final String assetPath;
        final Path file;
        final String key;
        final GltfAsset asset;
        final PoseEvaluator evaluator;
        final String error;

        LoadedAsset(String assetPath, Path file, String key, GltfAsset asset, String error) {
            this.assetPath = assetPath;
            this.file = file;
            this.key = key;
            this.asset = asset;
            this.evaluator = asset == null ? null : new PoseEvaluator(asset);
            this.error = error;
        }
    }

    /** Per-prop runtime: dedicated posed instance and the reusable renderable record. */
    private static final class PropSlot {
        final ResolvedProp resolved;
        final LoadedAsset asset;
        final PosedInstance posed;
        final RenderableProp renderable;

        PropSlot(ResolvedProp resolved, LoadedAsset asset) {
            this.resolved = resolved;
            this.asset = asset;
            this.posed = asset.evaluator == null ? null : asset.evaluator.newInstance();
            this.renderable = posed == null ? null
                    : new RenderableProp(resolved.prop().id, resolved.prop(), asset.key, asset.asset, posed);
        }
    }

    private final ReplayEnvironment env;
    private final AssetLifecycleListener assetListener;

    private String activeUuid;
    private SidecarStore store;
    private ReplayGltfState replayState;
    private final Map<String, SceneGltfState> scenes = new LinkedHashMap<>();
    private List<ResolvedProp> resolved = List.of();
    private final Map<String, LoadedAsset> assets = new HashMap<>();
    /** Paths loaded through {@link #loadAssetForInspection} (kept until the next full unload). */
    private final Set<String> inspectionPaths = new HashSet<>();
    private String lastSaveError;
    private final Map<String, PropSlot> slots = new LinkedHashMap<>();
    private final List<RenderableProp> visible = new ArrayList<>();
    private final FileStampTracker tracker = new FileStampTracker();
    private boolean replayDirty;
    private final Set<String> dirtyScenes = new LinkedHashSet<>();
    private int ticksSincePoll;
    /** Hot-reload polls run so far (diagnostics / tests of the user's hot-reload settings). */
    private int hotReloadPolls;
    private long assetGeneration;
    private double lastEvaluatedTick = Double.NaN;
    private boolean evaluationStale = true;
    private boolean autoSave = true;
    private int deferDepth;
    private int diskWrites;

    // Flashback scenes (M9)
    /** Live Flashback scene object -&gt; its bucket (empty until the first non-export snapshot). */
    private final Map<Object, SceneBucket> sceneBindings = new IdentityHashMap<>();
    /** Bucket of the active live scene ("This Scene" mutations), attached to {@link #replayState}. */
    private SceneBucket activeBucket;
    private Object activeSceneToken = ReplayEnvironment.DefaultSceneToken.INSTANCE;
    private int activeSceneIndex;
    private String activeSceneName = SceneBuckets.DEFAULT_SCENE_NAME;
    /** Scene view used by the last {@link #rebuild()} (live active scene, or the export job's scene). */
    private int viewIndex;
    private String viewName = SceneBuckets.DEFAULT_SCENE_NAME;
    private boolean viewExporting;
    private final List<SceneListener> sceneListeners = new ArrayList<>();
    private final List<String> sceneNotices = new ArrayList<>();
    private String lastSceneNotice;
    private java.util.function.LongSupplier clock = System::currentTimeMillis;

    /** Observer of Flashback scene changes (UI: per-scene undo history, selection). */
    public interface SceneListener {
        /** Before the active scene changes (old scene still active: pending edits can be committed). */
        default void beforeActiveSceneChange(Object oldToken, Object newToken) {
        }

        /** After the active scene changed or scenes were created / renamed / deleted. */
        default void afterScenesChanged() {
        }
    }

    /** User settings source for hot-reload on/off and interval (M10). */
    private java.util.function.Supplier<GltfUserConfig> configSource = GltfClientConfig::get;

    /** Overrides the settings source (tests); null restores the global {@link GltfClientConfig}. */
    public void setConfigSource(java.util.function.Supplier<GltfUserConfig> source) {
        configSource = source == null ? GltfClientConfig::get : source;
    }

    public ClientSceneController(ReplayEnvironment env, AssetLifecycleListener assetListener) {
        this.env = Objects.requireNonNull(env, "env");
        this.assetListener = assetListener == null ? AssetLifecycleListener.NONE : assetListener;
    }

    // ------------------------------------------------------------------ lifecycle

    /** Call once per client tick (END_CLIENT_TICK): replay open/change/close detection + hot-reload. */
    public void clientTick() {
        if (syncActiveReplay()) {
            return;
        }
        if (activeUuid == null) {
            return;
        }
        syncScenes();
        GltfUserConfig cfg = configSource.get();
        if (cfg == null) {
            cfg = GltfUserConfig.DEFAULTS;
        }
        if (++ticksSincePoll >= cfg.hotReloadIntervalTicks()) {
            ticksSincePoll = 0;
            if (cfg.hotReloadEnabled() && !env.exporting()) {
                pollHotReload();
            }
        }
    }

    /**
     * Opens / switches / closes the scene when Flashback's active replay changed.
     * Returns true when a transition happened.
     */
    private boolean syncActiveReplay() {
        String uuid;
        try {
            uuid = env.activeReplayUuid();
        } catch (RuntimeException e) {
            LOGGER.warn("Could not read the active replay identifier", e);
            uuid = null;
        }
        if (Objects.equals(uuid, activeUuid)) {
            return false;
        }
        closeReplay();
        if (uuid != null) {
            openReplay(uuid);
        }
        ticksSincePoll = 0;
        return true;
    }

    /** Client shutdown: save dirty state, release all assets. */
    public void close() {
        closeReplay();
    }

    private void openReplay(String uuid) {
        SidecarStore newStore;
        try {
            newStore = new SidecarStore(env.dataDirectory());
            newStore.replayPath(uuid); // validates the UUID before any state changes
        } catch (RuntimeException e) {
            LOGGER.error("Cannot open glTF scene for replay {}", uuid, e);
            return; // retried next tick (activeUuid stays null)
        }
        activeUuid = uuid;
        store = newStore;
        loadAllFromDisk();
        LOGGER.info("glTF scene opened for replay {} ({} props)", uuid, slots.size());
    }

    private void closeReplay() {
        if (activeUuid == null) {
            return;
        }
        try {
            saveAllDirty();
        } catch (RuntimeException e) {
            LOGGER.error("Saving glTF state of replay {} failed", activeUuid, e);
        }
        unloadAllAssets();
        activeUuid = null;
        store = null;
        replayState = null;
        scenes.clear();
        resolved = List.of();
        slots.clear();
        visible.clear();
        replayDirty = false;
        dirtyScenes.clear();
        deferDepth = 0;
        lastSaveError = null;
        sceneBindings.clear();
        activeBucket = null;
        activeSceneToken = ReplayEnvironment.DefaultSceneToken.INSTANCE;
        activeSceneIndex = 0;
        activeSceneName = SceneBuckets.DEFAULT_SCENE_NAME;
        viewIndex = 0;
        viewName = SceneBuckets.DEFAULT_SCENE_NAME;
        viewExporting = false;
        sceneNotices.clear();
        for (Path p : tracker.trackedPaths()) {
            tracker.untrack(p);
        }
        evaluationStale = true;
    }

    private void unloadAllAssets() {
        assets.clear();
        inspectionPaths.clear();
        try {
            assetListener.onAllAssetsUnloaded();
        } catch (RuntimeException e) {
            LOGGER.error("Releasing glTF assets failed", e);
        }
    }

    /** (Re)reads the replay sidecar and its linked scenes, discarding in-memory edits. */
    private void loadAllFromDisk() {
        ReplayGltfState state;
        try {
            state = store.loadReplay(activeUuid);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Could not read glTF state of replay {}; starting empty", activeUuid, e);
            state = new ReplayGltfState(activeUuid);
        }
        normalizeReplay(state);
        replayState = state;
        replayDirty = false;
        scenes.clear();
        dirtyScenes.clear();
        for (String name : state.linkedScenes) {
            loadSceneIntoCache(name);
        }
        sceneBindings.clear();
        activeBucket = null;
        SceneSnapshot snap = snapshot();
        if (snap.exporting()) {
            // export copy: read-only view; buckets are bound once the live editor state is back
            viewIndex = snap.activeIndex();
            viewName = snap.active().name();
            viewExporting = true;
        } else {
            initialBind(snap);
        }
        if (state.legacyUiState) {
            migrateLegacyUiState();
        }
        tracker.track(store.replayPath(activeUuid));
        rebuild();
    }

    private SceneGltfState loadSceneIntoCache(String name) {
        if (name == null || !SidecarStore.isValidSceneName(name)) {
            return null;
        }
        SceneGltfState scene = null;
        try {
            scene = store.findScene(name).orElse(null);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not read glTF scene '{}'", name, e);
        }
        if (scene != null) {
            normalizeScene(scene);
            scenes.put(name, scene);
        } else {
            scenes.remove(name);
        }
        tracker.track(store.scenePath(name));
        return scene;
    }

    // ------------------------------------------------------------------ resolution

    /** Re-merges scenes + replay props and re-binds slots (keeping posed instances of unchanged props). */
    private void rebuild() {
        List<String> warnings = new ArrayList<>();
        resolved = SceneMerger.resolve(replayState, viewIndex, viewName, name -> scenes.get(name), warnings);
        for (String w : warnings) {
            LOGGER.warn("glTF scene merge: {}", w);
        }
        Map<String, PropSlot> old = new HashMap<>(slots);
        slots.clear();
        Set<String> usedPaths = new HashSet<>();
        for (ResolvedProp rp : resolved) {
            PropDefinition p = rp.prop();
            ensureId(p);
            if (slots.containsKey(p.id)) {
                continue;
            }
            String path = p.assetPath;
            if (path == null || path.isBlank()) {
                continue;
            }
            usedPaths.add(path);
            LoadedAsset la = assetFor(path);
            PropSlot prev = old.get(p.id);
            PropSlot slot = prev != null && prev.asset == la && prev.resolved.prop() == p
                    && prev.resolved.equals(rp) ? prev : new PropSlot(rp, la);
            slots.put(p.id, slot);
        }
        // Retain assets of every editable prop (hidden / invisible shared props included, so UI
        // inspection never thrashes) and of inspected paths; drop only truly unreferenced ones.
        for (PropLocation loc : listEditableProps()) {
            if (loc.prop().assetPath != null) {
                usedPaths.add(loc.prop().assetPath);
            }
        }
        usedPaths.addAll(inspectionPaths);
        for (var it = assets.entrySet().iterator(); it.hasNext();) {
            var e = it.next();
            if (!usedPaths.contains(e.getKey())) {
                it.remove();
                unloadAsset(e.getValue());
            }
        }
        syncUiState();
        evaluationStale = true;
    }

    private LoadedAsset assetFor(String assetPath) {
        LoadedAsset la = assets.get(assetPath);
        if (la == null) {
            la = loadAsset(assetPath);
            assets.put(assetPath, la);
        }
        return la;
    }

    private LoadedAsset loadAsset(String assetPath) {
        String key = assetKey(assetPath, ++assetGeneration);
        Path file;
        String entry;
        try {
            int sep = assetPath.indexOf(ZIP_ENTRY_SEPARATOR);
            file = resolveModelPath(sep >= 0 ? assetPath.substring(0, sep) : assetPath);
            entry = sep >= 0 ? assetPath.substring(sep + ZIP_ENTRY_SEPARATOR.length()) : null;
        } catch (RuntimeException e) {
            LOGGER.warn("Invalid glTF model path '{}': {}", assetPath, e.toString());
            return new LoadedAsset(assetPath, null, key, null, e.toString());
        }
        tracker.track(file);
        try {
            GltfAsset asset = loadModel(file, entry);
            LOGGER.info("Loaded glTF model {} ({} vertices, {} triangles)", file, asset.totalVertexCount(),
                    asset.totalTriangleCount());
            return new LoadedAsset(assetPath, file, key, asset, null);
        } catch (GltfLoadException | RuntimeException e) {
            LOGGER.warn("Could not load glTF model {}: {}", file, e.getMessage());
            return new LoadedAsset(assetPath, file, key, null, String.valueOf(e.getMessage()));
        }
    }

    /** Loads a .glb / .gltf file or a model inside a .zip ({@code entry} null = the single model entry). */
    public static GltfAsset loadModel(Path file, String entry) throws GltfLoadException {
        String lower = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) {
            return GltfLoader.loadFromZip(file, entry);
        }
        if (entry != null) {
            throw new GltfLoadException("entry '" + entry + "' given for non-zip model " + file);
        }
        if (lower.endsWith(".glb") || lower.endsWith(".gltf")) {
            return GltfLoader.load(file);
        }
        throw new GltfLoadException("unsupported model file type: " + file);
    }

    /** Absolute paths are used as-is; relative ones resolve against {@code <dataDir>/gltf_models/}. */
    public Path resolveModelPath(String path) {
        Path p = Path.of(path.replace('\\', '/'));
        if (p.isAbsolute()) {
            return p.normalize();
        }
        return modelsDir().resolve(p).normalize();
    }

    private Path modelsDir() {
        Path data = store != null ? store.dataDir() : env.dataDirectory().toAbsolutePath().normalize();
        return data.resolve(MODELS_DIR);
    }

    private void unloadAsset(LoadedAsset la) {
        try {
            assetListener.onAssetUnloaded(la.key);
        } catch (RuntimeException e) {
            LOGGER.error("Releasing glTF asset {} failed", la.key, e);
        }
        if (la.file != null && assets.values().stream().noneMatch(o -> la.file.equals(o.file))) {
            tracker.untrack(la.file);
        }
    }

    /** Lower-case {@code [a-z0-9_]} key, unique per load (generation suffix). */
    static String assetKey(String assetPath, long generation) {
        String name = assetPath.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 40; i++) {
            char c = Character.toLowerCase(name.charAt(i));
            sb.append((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ? c : '_');
        }
        return sb + "_" + Integer.toHexString(assetPath.hashCode()) + "_g" + generation;
    }

    // ------------------------------------------------------------------ evaluation

    @Override
    public List<RenderableProp> evaluateVisibleProps() {
        if (isExporting()) {
            // Export pre-flight: Flashback may open the next queued replay and render before our
            // END_CLIENT_TICK runs; sync now so the very first export frame shows the right scene.
            syncActiveReplay();
        }
        if (activeUuid == null) {
            return List.of();
        }
        syncScenes();
        double tick;
        try {
            tick = env.currentTick();
        } catch (RuntimeException e) {
            return List.of();
        }
        if (!Double.isFinite(tick)) {
            return List.of();
        }
        if (!evaluationStale && Double.compare(tick, lastEvaluatedTick) == 0) {
            return visible;
        }
        visible.clear();
        for (PropSlot slot : slots.values()) {
            if (slot.posed == null) {
                continue;
            }
            slot.asset.evaluator.evaluate(slot.resolved.prop(), tick, slot.posed);
            if (slot.posed.visible()) {
                visible.add(slot.renderable);
            }
        }
        lastEvaluatedTick = tick;
        evaluationStale = false;
        return visible;
    }

    private boolean isExporting() {
        try {
            return env.exporting();
        } catch (RuntimeException e) {
            return false;
        }
    }


    // ------------------------------------------------------------------ Flashback scenes (M9)

    private SceneSnapshot snapshot() {
        try {
            SceneSnapshot snap = env.sceneSnapshot();
            return snap != null ? snap : SceneSnapshot.single(isExporting());
        } catch (RuntimeException e) {
            return SceneSnapshot.single(isExporting());
        }
    }

    /**
     * Reconciles the scene buckets with Flashback's scenes (called every client tick and render frame;
     * cheap when nothing changed). While exporting only the read-only render view follows the export
     * job's scene; nothing is rebound, trashed or written. Returns true when the visible props changed.
     */
    public boolean syncScenes() {
        if (activeUuid == null || replayState == null) {
            return false;
        }
        SceneSnapshot snap = snapshot();
        if (snap.exporting()) {
            return setExportView(snap.activeIndex(), snap.active().name());
        }
        if (sceneBindings.isEmpty() || noneBound(snap)) {
            // first live snapshot (or Flashback replaced every scene object, e.g. editor state reloaded)
            Object old = activeSceneToken;
            boolean switching = old != snap.active().identityToken();
            if (switching) {
                fireBefore(old, snap.active().identityToken());
            }
            initialBind(snap);
            rebuild();
            fireAfter();
            return true;
        }
        return reconcile(snap);
    }

    private boolean noneBound(SceneSnapshot snap) {
        for (SceneEntry e : snap.scenes()) {
            if (sceneBindings.containsKey(e.identityToken())) {
                return false;
            }
        }
        return true;
    }

    private boolean setExportView(int index, String name) {
        if (viewExporting && viewIndex == index && viewName.equals(name)) {
            return false;
        }
        viewIndex = index;
        viewName = name;
        viewExporting = true;
        rebuild();
        return true;
    }

    /**
     * Binds every live scene to a bucket: exact {@code (index, nameHint)}, then the only bucket with that
     * name, then the bucket at that index, else a new empty bucket. Unmatched buckets are kept (after the
     * live ones) so nothing is lost. Migrates schema 1 props into the active scene first. Never writes.
     */
    private void initialBind(SceneSnapshot snap) {
        SceneEntry active = snap.active();
        SceneBuckets.migrateIfNeeded(replayState, active.index(), active.name());
        sceneBindings.clear();
        List<SceneBucket> pool = new ArrayList<>(replayState.sceneBuckets);
        List<SceneEntry> entries = snap.scenes();
        SceneBucket[] bound = new SceneBucket[entries.size()];
        for (int i = 0; i < bound.length; i++) {
            SceneEntry e = entries.get(i);
            for (SceneBucket b : pool) {
                if (b.index == e.index() && b.nameHint.equals(e.name())) {
                    bound[i] = b;
                    break;
                }
            }
            if (bound[i] != null) {
                removeIdentity(pool, bound[i]);
            }
        }
        for (int i = 0; i < bound.length; i++) {
            if (bound[i] != null) {
                continue;
            }
            SceneBucket unique = null;
            int matches = 0;
            for (SceneBucket b : pool) {
                if (!entries.get(i).name().isEmpty() && b.nameHint.equals(entries.get(i).name())) {
                    unique = b;
                    matches++;
                }
            }
            if (matches == 1) {
                bound[i] = unique;
                removeIdentity(pool, unique);
            }
        }
        for (int i = 0; i < bound.length; i++) {
            if (bound[i] != null) {
                continue;
            }
            for (SceneBucket b : pool) {
                if (b.index == entries.get(i).index()) {
                    bound[i] = b;
                    break;
                }
            }
            if (bound[i] != null) {
                removeIdentity(pool, bound[i]);
            }
        }
        List<SceneBucket> ordered = new ArrayList<>(bound.length + pool.size());
        for (int i = 0; i < bound.length; i++) {
            SceneEntry e = entries.get(i);
            SceneBucket b = bound[i] != null ? bound[i] : new SceneBucket(i, e.name());
            b.index = i;
            b.nameHint = e.name();
            sceneBindings.put(e.identityToken(), b);
            ordered.add(b);
        }
        for (SceneBucket orphan : pool) {
            LOGGER.warn("glTF scene bucket '{}' (index {}) matches no Flashback scene; kept", orphan.nameHint, orphan.index);
            ordered.add(orphan);
        }
        SceneBuckets.reindex(ordered);
        replayState.sceneBuckets = ordered;
        setActive(snap);
    }

    private static void removeIdentity(List<SceneBucket> list, SceneBucket b) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == b) {
                list.remove(i);
                return;
            }
        }
    }

    private boolean reconcile(SceneSnapshot snap) {
        Set<Object> live = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean created = false;
        boolean renamed = false;
        boolean moved = false;
        for (SceneEntry e : snap.scenes()) {
            live.add(e.identityToken());
            SceneBucket b = sceneBindings.get(e.identityToken());
            if (b == null) {
                created = true;
            } else {
                renamed |= !b.nameHint.equals(e.name());
                moved |= b.index != e.index();
            }
        }
        List<Object> gone = new ArrayList<>();
        for (Object token : sceneBindings.keySet()) {
            if (!live.contains(token)) {
                gone.add(token);
            }
        }
        Object newActive = snap.active().identityToken();
        boolean switching = newActive != activeSceneToken;
        if (!created && !renamed && !moved && gone.isEmpty() && !switching) {
            if (viewExporting || viewIndex != activeSceneIndex || !viewName.equals(activeSceneName)) {
                setActive(snap); // export finished: back to the live scene
                rebuild();
                return true;
            }
            return false;
        }
        if (switching) {
            fireBefore(activeSceneToken, newActive);
        }
        boolean save = false;
        for (Object token : gone) {
            SceneBucket b = sceneBindings.remove(token);
            removeIdentity(replayState.sceneBuckets, b);
            int n = b.props.size();
            TrashedSceneBucket t = SceneBuckets.trash(replayState, b, clock.getAsLong());
            if (t != null) {
                notice("Scene '" + b.nameHint + "' deleted - " + n + " 3D object(s) saved in glTF -> Restore Deleted Scene Props");
            }
            save = true;
        }
        List<SceneBucket> ordered = new ArrayList<>();
        for (SceneEntry e : snap.scenes()) {
            SceneBucket b = sceneBindings.get(e.identityToken());
            if (b == null) {
                b = new SceneBucket(e.index(), e.name());
                sceneBindings.put(e.identityToken(), b);
            } else if (!b.nameHint.equals(e.name())) {
                LOGGER.info("Flashback scene '{}' renamed to '{}'", b.nameHint, e.name());
                b.nameHint = e.name();
                save = true;
            }
            b.index = e.index();
            ordered.add(b);
        }
        for (SceneBucket b : replayState.sceneBuckets) {
            boolean isLive = false;
            for (SceneBucket o : ordered) {
                isLive |= o == b;
            }
            if (!isLive) {
                ordered.add(b); // unmatched bucket from disk: keep it after the live scenes
            }
        }
        SceneBuckets.reindex(ordered);
        replayState.sceneBuckets = ordered;
        setActive(snap);
        if (created || moved || save) {
            replayDirty = true;
        }
        rebuild();
        if (save) {
            afterMutation();
        }
        fireAfter();
        return true;
    }

    private void setActive(SceneSnapshot snap) {
        SceneEntry a = snap.active();
        activeSceneToken = a.identityToken();
        activeSceneIndex = a.index();
        activeSceneName = a.name();
        activeBucket = sceneBindings.get(activeSceneToken);
        viewIndex = activeSceneIndex;
        viewName = activeSceneName;
        viewExporting = false;
    }

    /** The active scene's bucket, created (attached) when the replay was opened during an export. */
    private SceneBucket editableBucket() {
        if (activeBucket == null || !SceneBuckets.isAttached(replayState, activeBucket)) {
            activeBucket = SceneBuckets.ensureBucket(replayState, activeSceneIndex, activeSceneName);
        }
        return activeBucket;
    }

    private void fireBefore(Object oldToken, Object newToken) {
        for (SceneListener l : List.copyOf(sceneListeners)) {
            try {
                l.beforeActiveSceneChange(oldToken, newToken);
            } catch (RuntimeException e) {
                LOGGER.error("glTF scene listener failed", e);
            }
        }
    }

    private void fireAfter() {
        for (SceneListener l : List.copyOf(sceneListeners)) {
            try {
                l.afterScenesChanged();
            } catch (RuntimeException e) {
                LOGGER.error("glTF scene listener failed", e);
            }
        }
    }

    private void notice(String text) {
        LOGGER.info("{}", text);
        sceneNotices.add(text);
        lastSceneNotice = text;
    }

    public void addSceneListener(SceneListener listener) {
        if (listener != null && !sceneListeners.contains(listener)) {
            sceneListeners.add(listener);
        }
    }

    public void removeSceneListener(SceneListener listener) {
        sceneListeners.remove(listener);
    }

    /** Test seam for the deleted-scene timestamp. */
    public void setClock(java.util.function.LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Identity of the active Flashback scene (per-scene undo history key); a constant without scenes. */
    public Object activeSceneKey() {
        return activeSceneToken;
    }

    /** Index of the active Flashback scene (0 without scenes). */
    public int activeSceneIndex() {
        return activeSceneIndex;
    }

    /** Name of the active Flashback scene ("Scene 1" without scenes). */
    public String activeSceneName() {
        return activeSceneName;
    }

    /** True while the render view follows an export job's scene (read-only). */
    public boolean isExportView() {
        return viewExporting;
    }

    /** Identity set of the bound live Flashback scene objects. */
    public Set<Object> liveSceneTokens() {
        Set<Object> out = Collections.newSetFromMap(new IdentityHashMap<>());
        out.addAll(sceneBindings.keySet());
        return out;
    }

    /** Scene buckets of the open replay, ordered like Flashback's scenes (live objects, read-only use). */
    public List<SceneBucket> getSceneBuckets() {
        return replayState == null ? List.of() : List.copyOf(replayState.sceneBuckets);
    }

    /** Deleted-scene entries, oldest first (live objects, read-only use). */
    public List<TrashedSceneBucket> getTrashedSceneBuckets() {
        return replayState == null ? List.of() : List.copyOf(replayState.trashedSceneBuckets);
    }

    /** Removes a trash entry (identity); returns its former position or -1. Saved like any mutation. */
    public int removeTrashedSceneBucket(TrashedSceneBucket t) {
        requireOpen();
        List<TrashedSceneBucket> list = replayState.trashedSceneBuckets;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == t) {
                list.remove(i);
                replayDirty = true;
                afterMutation();
                return i;
            }
        }
        return -1;
    }

    /** Re-inserts a trash entry (undo of a restore) at {@code index} (clamped). */
    public void insertTrashedSceneBucket(int index, TrashedSceneBucket t) {
        requireOpen();
        List<TrashedSceneBucket> list = replayState.trashedSceneBuckets;
        if (t == null || list.stream().anyMatch(x -> x == t)) {
            return;
        }
        list.add(Math.max(0, Math.min(list.size(), index)), t);
        while (list.size() > SceneBuckets.MAX_TRASHED) {
            list.remove(0);
        }
        replayDirty = true;
        afterMutation();
    }

    /** Status texts produced since the last call ("Scene 'X' deleted - ..."), oldest first. */
    public List<String> pollSceneNotices() {
        List<String> out = List.copyOf(sceneNotices);
        sceneNotices.clear();
        return out;
    }

    /** Most recent scene status text (kept after polling), or null. */
    public String lastSceneNotice() {
        return lastSceneNotice;
    }

    /** True when {@code id} is used by any prop of the replay sidecar (every scene, trash) or a cached preset. */
    public boolean isPropIdTaken(String id) {
        if (id == null || replayState == null) {
            return false;
        }
        if (findOwner(id) != null || SceneBuckets.allPropIds(replayState).contains(id)) {
            return true;
        }
        for (SceneGltfState sc : scenes.values()) {
            for (PropDefinition p : sc.props) {
                if (p != null && id.equals(p.id)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ hot reload

    /** Number of hot-reload polls run so far (honours {@code hotReloadEnabled} / {@code hotReloadIntervalTicks}). */
    public int hotReloadPolls() {
        return hotReloadPolls;
    }

    private void pollHotReload() {
        hotReloadPolls++;
        List<Path> changed = tracker.poll();
        if (changed.isEmpty()) {
            return;
        }
        boolean rebuildNeeded = false;
        // 1. models: drop changed assets (textures released); rebuild() reloads them.
        for (var it = assets.entrySet().iterator(); it.hasNext();) {
            LoadedAsset la = it.next().getValue();
            if (la.file != null && changed.contains(la.file)) {
                LOGGER.info("Hot-reloading glTF model {}", la.file);
                it.remove();
                unloadAsset(la);
                rebuildNeeded = true;
            }
        }
        // 2. replay sidecar: full re-read (includes linked scenes and a rebuild).
        Path replayPath = store.replayPath(activeUuid);
        if (changed.contains(replayPath)) {
            if (replayDirty) {
                LOGGER.warn("glTF state {} changed on disk but has unsaved edits; keeping in-memory state", replayPath);
            } else {
                LOGGER.info("Hot-reloading glTF state {}", replayPath);
                loadAllFromDisk();
                return;
            }
        }
        // 3. scenes
        for (String name : linkedNames()) {
            if (!changed.contains(store.scenePath(name))) {
                continue;
            }
            if (dirtyScenes.contains(name)) {
                LOGGER.warn("glTF scene {} changed on disk but has unsaved edits; keeping it", name);
                continue;
            }
            LOGGER.info("Hot-reloading glTF scene {}", name);
            loadSceneIntoCache(name);
            rebuildNeeded = true;
        }
        if (rebuildNeeded) {
            rebuild();
        }
    }

    /** Linked scenes plus any other cached (edited / looked-up) scenes. */
    private List<String> linkedNames() {
        List<String> names = new ArrayList<>(replayState.linkedScenes);
        for (String s : scenes.keySet()) {
            if (!names.contains(s)) {
                names.add(s);
            }
        }
        return names;
    }

    // ------------------------------------------------------------------ M4 API (read)

    /** Canonical UUID of the open replay, or null. */
    public String getActiveReplayUuid() {
        return activeUuid;
    }

    /** Live, mutable per-replay state (null when no replay is open). Call {@link #updateProp} / mark edits. */
    public ReplayGltfState getReplayState() {
        return replayState;
    }

    /**
     * Live scene state: the cached copy for linked / edited scenes, otherwise read from disk (a fresh
     * empty scene when the file does not exist). Null for invalid names or when no replay is open.
     */
    public SceneGltfState getSceneState(String name) {
        if (store == null || name == null || !SidecarStore.isValidSceneName(name)) {
            return null;
        }
        SceneGltfState s = scenes.get(name);
        if (s != null) {
            return s;
        }
        try {
            s = store.loadScene(name);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not read glTF scene '{}'", name, e);
            s = new SceneGltfState(name);
        }
        normalizeScene(s);
        scenes.put(name, s);
        tracker.track(store.scenePath(name));
        return s;
    }

    /** Model files under {@code gltf_models/} (.glb / .gltf / .zip), relative with '/', sorted. */
    public List<String> getAvailableModelFiles() {
        Path dir = modelsDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir, MODEL_SCAN_DEPTH)) {
            s.filter(Files::isRegularFile).forEach(p -> {
                String lower = p.getFileName().toString().toLowerCase(Locale.ROOT);
                String rel = dir.relativize(p).toString().replace('\\', '/');
                if (lower.endsWith(".glb") || lower.endsWith(".gltf")) {
                    out.add(rel);
                } else if (lower.endsWith(".zip")) {
                    out.addAll(zipListing(p, rel));
                }
            });
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not list {}", dir, e);
        }
        Collections.sort(out);
        return out;
    }

    /**
     * A zip with one selectable model is listed as {@code rel}; a multi-model zip is expanded into
     * {@code rel!/<entry>} items (one per .glb / .gltf entry); unreadable zips are listed as-is so the
     * load error surfaces when the user picks it.
     */
    private static List<String> zipListing(Path zip, String rel) {
        List<String> entries;
        try {
            entries = GltfLoader.listModelEntries(zip);
        } catch (GltfLoadException | RuntimeException e) {
            return List.of(rel);
        }
        if (entries.size() <= 1 || GltfLoader.isUnambiguous(entries)) {
            return List.of(rel);
        }
        List<String> out = new ArrayList<>(entries.size());
        for (String e : entries) {
            out.add(rel + ZIP_ENTRY_SEPARATOR + e);
        }
        return out;
    }

    /** Scene names with a file in {@code gltf_scenes/}, sorted. */
    public List<String> getAvailableSceneNames() {
        SidecarStore s = store != null ? store : new SidecarStore(env.dataDirectory());
        try {
            return s.listScenes();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not list glTF scenes", e);
            return List.of();
        }
    }

    /** Props active in the replay after merging (immutable). */
    public List<ResolvedProp> getResolvedProps() {
        return resolved;
    }

    /** The dedicated posed instance of a prop (last evaluation), or null if unknown / model failed. */
    public PosedInstance getPosedProp(String id) {
        PropSlot slot = id == null ? null : slots.get(id);
        return slot == null ? null : slot.posed;
    }

    /** Load error of the prop's model, or null when it loaded (or the prop is unknown). */
    public String getPropLoadError(String id) {
        PropSlot slot = id == null ? null : slots.get(id);
        return slot == null ? null : slot.asset.error;
    }

    public boolean isDirty() {
        return replayDirty || !dirtyScenes.isEmpty();
    }

    /**
     * Where an editable prop lives: {@code scope} routes mutations to the backing list;
     * {@code sceneName} is the World Preset name for {@link PropScope#WORLD_PRESET}, null otherwise.
     */
    public record PropLocation(PropDefinition prop, PropScope scope, String sceneName) {
        public PropLocation {
            Objects.requireNonNull(scope, "scope");
        }

        /** Legacy shape: {@code sceneName == null} = This Scene, otherwise a World Preset. */
        public PropLocation(PropDefinition prop, String sceneName) {
            this(prop, sceneName == null ? PropScope.THIS_SCENE : PropScope.WORLD_PRESET, sceneName);
        }

        public boolean isWorldPreset() {
            return scope == PropScope.WORLD_PRESET;
        }
    }

    /** Finds a prop by id in the replay sidecar or any cached scene (hidden / invisible props included). */
    public PropLocation findProp(String id) {
        if (id == null || replayState == null) {
            return null;
        }
        Owner o = findOwner(id);
        return o == null ? null : new PropLocation(o.list.get(o.index), o.scope, o.sceneName);
    }

    /**
     * Every editable prop of the active Flashback scene in display order: World Presets (in link order),
     * All Scenes, then This Scene, including preset props hidden here and props with {@code visible == false}.
     */
    public List<PropLocation> listEditableProps() {
        if (replayState == null) {
            return List.of();
        }
        List<PropLocation> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String name : replayState.linkedScenes) {
            SceneGltfState scene = name == null ? null : scenes.get(name);
            if (scene == null) {
                continue;
            }
            for (PropDefinition p : scene.props) {
                if (p != null && p.id != null && seen.add(p.id)) {
                    out.add(new PropLocation(p, PropScope.WORLD_PRESET, name));
                }
            }
        }
        for (PropDefinition p : replayState.replayWideProps) {
            if (p != null && p.id != null && seen.add(p.id)) {
                out.add(new PropLocation(p, PropScope.ALL_SCENES, null));
            }
        }
        SceneBucket bucket = viewBucket();
        if (bucket != null) {
            for (PropDefinition p : bucket.props) {
                if (p != null && p.id != null && seen.add(p.id)) {
                    out.add(new PropLocation(p, PropScope.THIS_SCENE, null));
                }
            }
        }
        for (PropDefinition p : replayState.props) {
            if (p != null && p.id != null && seen.add(p.id)) {
                out.add(new PropLocation(p, PropScope.THIS_SCENE, null));
            }
        }
        return out;
    }

    /** The bucket of the current view (live active scene; export: read-only resolution), or null. */
    private SceneBucket viewBucket() {
        if (!viewExporting && activeBucket != null) {
            return activeBucket;
        }
        SceneBucket b = SceneBuckets.resolveBucket(replayState, viewIndex, viewName, null);
        return SceneBuckets.isAttached(replayState, b) ? b : null;
    }

    /**
     * True if the World Preset prop is hidden in the active Flashback scene (its bucket's
     * {@code hiddenSharedPropIds}, or the legacy replay-wide list).
     */
    public boolean isSharedPropHidden(String id) {
        if (replayState == null || id == null) {
            return false;
        }
        if (replayState.hiddenSharedPropIds.contains(id)) {
            return true;
        }
        SceneBucket b = viewBucket();
        return b != null && b.hiddenSharedPropIds.contains(id);
    }

    /** Hides / un-hides a World Preset prop in the active scene only. Returns false when nothing changed. */
    public boolean setSharedPropHidden(String id, boolean hidden) {
        requireOpen();
        if (id == null) {
            return false;
        }
        boolean changed;
        if (hidden) {
            changed = !isSharedPropHidden(id) && editableBucket().hiddenSharedPropIds.add(id);
        } else {
            changed = replayState.hiddenSharedPropIds.remove(id) | editableBucket().hiddenSharedPropIds.remove(id);
        }
        if (changed) {
            replayDirty = true;
            rebuild();
            afterMutation();
        }
        return changed;
    }

    /** Legacy form: {@code targetScene == null} = This Scene, otherwise the World Preset of that name. */
    public boolean moveProp(String id, String targetScene) {
        return moveProp(id, targetScene == null ? PropScope.THIS_SCENE : PropScope.WORLD_PRESET, targetScene);
    }

    /**
     * Moves a prop to another scope (a World Preset is created and linked when needed). The prop keeps
     * its id; moving out of a preset drops the id from every hidden list. Returns false when the id is
     * unknown or already there.
     */
    public boolean moveProp(String id, PropScope scope, String presetName) {
        requireOpen();
        Objects.requireNonNull(scope, "scope");
        Owner owner = id == null ? null : findOwner(id);
        String preset = scope == PropScope.WORLD_PRESET ? SidecarStore.validateSceneName(presetName) : null;
        if (owner == null || (owner.scope == scope && Objects.equals(owner.sceneName, preset))) {
            return false;
        }
        SceneGltfState target = null;
        if (preset != null) {
            target = getSceneState(preset);
            if (target == null) {
                return false;
            }
        }
        PropDefinition p = owner.list.remove(owner.index);
        markDirty(owner);
        insert(scope, preset, target, p);
        rebuild();
        afterMutation();
        return true;
    }

    private void insert(PropScope scope, String preset, SceneGltfState target, PropDefinition p) {
        switch (scope) {
            case WORLD_PRESET -> {
                target.props.add(p);
                dirtyScenes.add(preset);
                if (!replayState.linkedScenes.contains(preset)) {
                    replayState.linkedScenes.add(preset);
                    replayDirty = true;
                }
            }
            case ALL_SCENES -> {
                replayState.replayWideProps.add(p);
                clearHidden(p.id);
                replayDirty = true;
            }
            case THIS_SCENE -> {
                editableBucket().props.add(p);
                clearHidden(p.id);
                replayDirty = true;
            }
        }
    }

    private void clearHidden(String id) {
        replayState.hiddenSharedPropIds.remove(id);
        for (SceneBucket b : replayState.sceneBuckets) {
            b.hiddenSharedPropIds.remove(id);
        }
    }

    /** The loaded model referenced by {@code assetPath} (null when not loaded / failed / unused). */
    public GltfAsset getLoadedAsset(String assetPath) {
        LoadedAsset la = assetPath == null ? null : assets.get(assetPath);
        return la == null ? null : la.asset;
    }

    /** Loads (or returns the cached) model of a path without binding it to a prop; null on failure. */
    public GltfAsset loadAssetForInspection(String assetPath) {
        if (assetPath == null || assetPath.isBlank() || activeUuid == null) {
            return null;
        }
        LoadedAsset la = assets.get(assetPath);
        if (la == null) {
            la = assetFor(assetPath);
        }
        inspectionPaths.add(assetPath); // retained (and failures memoized) until the next full unload
        return la.asset;
    }

    /** Load error of a model path that was loaded / inspected before (memoized), or null. */
    public String getAssetLoadError(String assetPath) {
        LoadedAsset la = assetPath == null ? null : assets.get(assetPath);
        return la == null ? null : la.error;
    }

    /** True when the path is currently cached (loaded or failed). Test / telemetry hook. */
    public boolean isAssetCached(String assetPath) {
        return assetPath != null && assets.containsKey(assetPath);
    }

    /** Number of model parse attempts since construction (test / telemetry counter). */
    public long modelLoadCount() {
        return assetGeneration;
    }

    /** Absolute {@code <dataDir>/gltf_models} folder (may not exist yet). */
    public Path getModelsDirectory() {
        return modelsDir();
    }

    // ------------------------------------------------------------------ M4 API (write)

    /** Adds a prop to the active Flashback scene. Assigns a UUID id when missing, sorts keyframes. Returns the id. */
    public String addProp(PropDefinition prop) {
        return addProp(PropScope.THIS_SCENE, null, prop);
    }

    /** Legacy form: {@code sceneName == null} = This Scene, otherwise that World Preset. */
    public String addProp(String sceneName, PropDefinition prop) {
        return addProp(sceneName == null ? PropScope.THIS_SCENE : PropScope.WORLD_PRESET, sceneName, prop);
    }

    /**
     * Adds a prop to a scope: the active Flashback scene, every scene of the replay, or a World Preset
     * (created if absent and linked into the replay). Returns the prop id.
     */
    public String addProp(PropScope scope, String presetName, PropDefinition prop) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(prop, "prop");
        requireOpen();
        ensureId(prop);
        if (isPropIdTaken(prop.id)) {
            throw new IllegalArgumentException("prop id already exists: " + prop.id);
        }
        normalizeProp(prop);
        String preset = scope == PropScope.WORLD_PRESET ? SidecarStore.validateSceneName(presetName) : null;
        SceneGltfState target = preset == null ? null : getSceneState(preset);
        insert(scope, preset, target, prop);
        rebuild();
        afterMutation();
        return prop.id;
    }

    /**
     * Commits an edit of a prop (the instance returned by {@link #getResolvedProps()} edited in place,
     * or a replacement with the same id). Re-sorts keyframes, marks the owning file dirty, rebinds the
     * model when {@code assetPath} changed. Returns false when the id is unknown.
     */
    public boolean updateProp(PropDefinition prop) {
        Objects.requireNonNull(prop, "prop");
        requireOpen();
        if (prop.id == null) {
            return false;
        }
        Owner owner = findOwner(prop.id);
        if (owner == null) {
            return false;
        }
        normalizeProp(prop);
        owner.list.set(owner.index, prop);
        markDirty(owner);
        rebuild();
        afterMutation();
        return true;
    }

    /** Removes a prop from the file that owns it (replay or scene). Returns false when unknown. */
    public boolean deleteProp(String id) {
        requireOpen();
        Owner owner = id == null ? null : findOwner(id);
        if (owner == null) {
            return false;
        }
        owner.list.remove(owner.index);
        markDirty(owner);
        if (replayState.expandedPropIds.remove(id) | replayState.trackColourOverrides.remove(id) != null) {
            replayDirty = true;
        }
        rebuild();
        afterMutation();
        return true;
    }

    /** Writes the replay sidecar and every dirty scene; returns the number of files written. */
    public int saveAllDirty() {
        if (store == null) {
            return 0;
        }
        int written = 0;
        String error = null;
        if (replayDirty) {
            try {
                store.saveReplay(replayState);
                diskWrites++;
                replayDirty = false;
                tracker.track(store.replayPath(activeUuid));
                written++;
            } catch (IOException | RuntimeException e) {
                LOGGER.error("Could not save glTF state of replay {}", activeUuid, e);
                error = "replay state: " + describe(e);
            }
        }
        for (var it = dirtyScenes.iterator(); it.hasNext();) {
            String name = it.next();
            SceneGltfState scene = scenes.get(name);
            if (scene == null) {
                it.remove();
                continue;
            }
            try {
                store.saveScene(scene);
                diskWrites++;
                it.remove();
                tracker.track(store.scenePath(name));
                written++;
            } catch (IOException | RuntimeException e) {
                LOGGER.error("Could not save glTF scene {}", name, e);
                if (error == null) {
                    error = "scene '" + name + "': " + describe(e);
                }
            }
        }
        lastSaveError = error; // cleared once every dirty file was written
        return written;
    }

    /**
     * Last sidecar save failure ("replay state: AccessDeniedException ..."), or null when the most
     * recent save wrote every dirty file. Dirty state stays in memory and is retried on the next save.
     */
    public String lastSaveError() {
        return lastSaveError;
    }

    private static String describe(Exception e) {
        String m = e.getMessage();
        return e.getClass().getSimpleName() + (m == null || m.isBlank() ? "" : ": " + m);
    }

    // ------------------------------------------------------------------ auto-save

    /** Enables / disables immediate auto-save (default on). Re-enabling does not flush by itself. */
    public void setAutoSave(boolean enabled) {
        autoSave = enabled;
    }

    public boolean isAutoSave() {
        return autoSave;
    }

    /** Opens a deferred-save section (nestable): mutations stay in memory until the outermost end. */
    public void beginDeferredSave() {
        deferDepth++;
    }

    /**
     * Closes a deferred-save section; the outermost close flushes every dirty sidecar once (when
     * auto-save is on). Returns the number of files written.
     */
    public int endDeferredSave() {
        if (deferDepth > 0) {
            deferDepth--;
        }
        return deferDepth == 0 && autoSave && activeUuid != null ? saveAllDirty() : 0;
    }

    public boolean isSaveDeferred() {
        return deferDepth > 0;
    }

    /** Total sidecar files written by this controller (test / telemetry counter). */
    public int diskWrites() {
        return diskWrites;
    }

    private void afterMutation() {
        if (autoSave && deferDepth == 0) {
            saveAllDirty();
        }
    }

    /**
     * "Reload glTF Models": flushes dirty sidecars, then drops and re-parses only the model files
     * ({@code .glb / .gltf / .zip}) and their GPU textures. Every in-memory replay / scene state, prop,
     * keyframe and id is kept as is (the sidecars are NOT re-read).
     */
    public void reloadAssetsOnly() {
        if (activeUuid == null) {
            return;
        }
        saveAllDirty();
        for (LoadedAsset la : assets.values()) {
            if (la.file != null) {
                tracker.untrack(la.file);
            }
        }
        unloadAllAssets();
        slots.clear();
        rebuild();
        LOGGER.info("Reloaded glTF models of replay {} ({} props kept)", activeUuid, slots.size());
    }

    /** Discards unsaved edits and reloads sidecars and every model from disk. */
    public void reloadNow() {
        if (activeUuid == null) {
            return;
        }
        unloadAllAssets();
        slots.clear();
        loadAllFromDisk();
    }

    // ------------------------------------------------------------------ per-replay UI state

    /** Timeline row expanded in this replay (per-replay UI state, shared props included). */
    public boolean isPropExpanded(String id) {
        return replayState != null && id != null && replayState.expandedPropIds.contains(id);
    }

    /**
     * Expands / collapses a timeline row. Only the per-replay sidecar is touched (saved like any other
     * mutation): shared scene files are never rewritten and the scene is NOT re-merged / rebuilt.
     * Returns false when nothing changed.
     */
    public boolean setPropExpanded(String id, boolean expanded) {
        requireOpen();
        PropLocation loc = findProp(id);
        if (loc == null) {
            return false;
        }
        boolean changed = expanded ? replayState.expandedPropIds.add(id) : replayState.expandedPropIds.remove(id);
        loc.prop().collapsed = !expanded;
        if (changed) {
            replayDirty = true;
            afterMutation();
        }
        return changed;
    }

    /** Effective timeline colour (0xRRGGBB): per-replay override, else the prop's own colour, else null. */
    public Integer trackColourOf(PropDefinition p) {
        if (p == null) {
            return null;
        }
        Integer o = replayState == null || p.id == null ? null : replayState.trackColourOverrides.get(p.id);
        return o != null ? o : p.trackColour;
    }

    /**
     * Sets the per-replay timeline colour override (null removes it). Writes only the replay sidecar,
     * no rebuild. Returns false when the id is unknown or nothing changed.
     */
    public boolean setTrackColourOverride(String id, Integer rgb) {
        requireOpen();
        if (findProp(id) == null) {
            return false;
        }
        Integer v = rgb == null ? null : rgb & 0xFFFFFF;
        Integer old = v == null ? replayState.trackColourOverrides.remove(id) : replayState.trackColourOverrides.put(id, v);
        if (Objects.equals(old, v)) {
            return false;
        }
        replayDirty = true;
        afterMutation();
        return true;
    }

    /** Legacy files: prop-level {@code collapsed == false} becomes a per-replay expanded id (once). */
    private void migrateLegacyUiState() {
        for (PropLocation loc : listEditableProps()) {
            if (!loc.prop().collapsed) {
                replayState.expandedPropIds.add(loc.prop().id);
            }
        }
        replayState.legacyUiState = false;
    }

    /** Mirrors the per-replay expanded set onto the runtime {@code collapsed} flag of every prop. */
    private void syncUiState() {
        if (replayState == null) {
            return;
        }
        for (PropLocation loc : listEditableProps()) {
            loc.prop().collapsed = !replayState.expandedPropIds.contains(loc.prop().id);
        }
    }

    // ------------------------------------------------------------------ helpers

    private record Owner(List<PropDefinition> list, int index, PropScope scope, String sceneName) {
    }

    /** Owner among the editable lists of the active scene: All Scenes, This Scene, legacy, cached presets. */
    private Owner findOwner(String id) {
        Owner o = indexIn(replayState.replayWideProps, id, PropScope.ALL_SCENES, null);
        if (o != null) {
            return o;
        }
        SceneBucket bucket = viewBucket();
        if (bucket != null && (o = indexIn(bucket.props, id, PropScope.THIS_SCENE, null)) != null) {
            return o;
        }
        if ((o = indexIn(replayState.props, id, PropScope.THIS_SCENE, null)) != null) {
            return o;
        }
        for (Map.Entry<String, SceneGltfState> e : scenes.entrySet()) {
            if ((o = indexIn(e.getValue().props, id, PropScope.WORLD_PRESET, e.getKey())) != null) {
                return o;
            }
        }
        return null;
    }

    private static Owner indexIn(List<PropDefinition> list, String id, PropScope scope, String sceneName) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) != null && id.equals(list.get(i).id)) {
                return new Owner(list, i, scope, sceneName);
            }
        }
        return null;
    }

    private void markDirty(Owner owner) {
        if (owner.scope != PropScope.WORLD_PRESET) {
            replayDirty = true;
        } else {
            dirtyScenes.add(owner.sceneName);
        }
    }

    private void requireOpen() {
        if (activeUuid == null || replayState == null) {
            throw new IllegalStateException("no replay is open");
        }
    }

    private static void ensureId(PropDefinition p) {
        if (p.id == null || p.id.isBlank()) {
            p.id = UUID.randomUUID().toString();
        }
    }

    private static void normalizeReplay(ReplayGltfState s) {
        if (s.linkedScenes == null) {
            s.linkedScenes = new ArrayList<>();
        }
        if (s.props == null) {
            s.props = new ArrayList<>();
        }
        if (s.hiddenSharedPropIds == null) {
            s.hiddenSharedPropIds = new ArrayList<>();
        }
        if (s.expandedPropIds == null) {
            s.expandedPropIds = new LinkedHashSet<>();
        }
        if (s.trackColourOverrides == null) {
            s.trackColourOverrides = new LinkedHashMap<>();
        }
        SceneBuckets.normalizeLists(s);
        List<List<PropDefinition>> lists = new ArrayList<>();
        lists.add(s.props);
        lists.add(s.replayWideProps);
        for (SceneBucket b : s.sceneBuckets) {
            lists.add(b.props);
        }
        for (TrashedSceneBucket t : s.trashedSceneBuckets) {
            lists.add(t.props);
        }
        for (List<PropDefinition> list : lists) {
            list.removeIf(Objects::isNull);
            for (PropDefinition p : list) {
                ensureId(p);
                normalizeProp(p);
            }
        }
    }

    private static void normalizeScene(SceneGltfState s) {
        if (s.props == null) {
            s.props = new ArrayList<>();
        }
        s.props.removeIf(Objects::isNull);
        for (PropDefinition p : s.props) {
            ensureId(p);
            normalizeProp(p);
        }
    }

    private static final Comparator<TransformKeyframe> BY_TICK = Comparator.comparingDouble(TransformKeyframe::tick);

    /** Sorts keyframe lists by tick (stable) into mutable lists. */
    static void normalizeProp(PropDefinition p) {
        List<TransformKeyframe> kfs = p.transformKeyframes == null ? new ArrayList<>()
                : new ArrayList<>(p.transformKeyframes);
        kfs.removeIf(Objects::isNull);
        kfs.sort(BY_TICK);
        p.transformKeyframes = kfs;
        Map<String, KeyframeTrack<Vector3f>> tracks = new LinkedHashMap<>();
        if (p.nodeRotationTracks != null) {
            for (Map.Entry<String, KeyframeTrack<Vector3f>> e : p.nodeRotationTracks.entrySet()) {
                KeyframeTrack<Vector3f> t = e.getValue();
                if (e.getKey() == null || t == null) {
                    continue;
                }
                List<Keyframe<Vector3f>> keys = t.keyframes() == null ? new ArrayList<>()
                        : new ArrayList<>(t.keyframes());
                keys.removeIf(Objects::isNull);
                keys.sort(Comparator.comparingDouble(Keyframe::tick));
                tracks.put(e.getKey(), new KeyframeTrack<>(keys));
            }
        }
        p.nodeRotationTracks = tracks;
        List<Keyframe<Boolean>> vis = p.visibilityKeyframes == null ? new ArrayList<>()
                : new ArrayList<>(p.visibilityKeyframes);
        vis.removeIf(k -> k == null || k.value() == null);
        vis.sort(Comparator.comparingDouble(Keyframe::tick));
        p.visibilityKeyframes = vis;
    }
}
