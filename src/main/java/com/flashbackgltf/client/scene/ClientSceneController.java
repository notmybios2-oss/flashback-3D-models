package com.flashbackgltf.client.scene;

import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfLoadException;
import com.flashbackgltf.core.asset.GltfLoader;
import com.flashbackgltf.core.persistence.FileStampTracker;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.ReplayGltfState;
import com.flashbackgltf.core.persistence.ResolvedProp;
import com.flashbackgltf.core.persistence.SceneGltfState;
import com.flashbackgltf.core.persistence.SceneMerger;
import com.flashbackgltf.core.persistence.SidecarStore;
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
 * <p><b>Hot-reload.</b> Every {@value #HOT_RELOAD_INTERVAL_TICKS} client ticks (never while exporting)
 * the sidecar and model files are polled with a {@link FileStampTracker}; changed sidecars are re-read
 * (unless they hold unsaved edits), changed models are reloaded and their textures released.
 *
 * <p><b>Auto-save.</b> Every mutation ({@link #addProp}, {@link #updateProp}, {@link #deleteProp},
 * {@link #moveProp}, {@link #setSharedPropHidden}) writes the dirty sidecars immediately, unless a
 * deferred-save section is open ({@link #beginDeferredSave()} during gizmo / keyframe / field drags):
 * then nothing touches the disk until the outermost {@link #endDeferredSave()} flushes once.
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
    private long assetGeneration;
    private double lastEvaluatedTick = Double.NaN;
    private boolean evaluationStale = true;
    private boolean autoSave = true;
    private int deferDepth;
    private int diskWrites;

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
        if (++ticksSincePoll >= HOT_RELOAD_INTERVAL_TICKS) {
            ticksSincePoll = 0;
            if (!env.exporting()) {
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
        resolved = SceneMerger.resolve(replayState, name -> scenes.get(name), warnings);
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

    // ------------------------------------------------------------------ hot reload

    private void pollHotReload() {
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

    /** Where an editable prop lives: {@code sceneName == null} means the replay sidecar. */
    public record PropLocation(PropDefinition prop, String sceneName) {
    }

    /** Finds a prop by id in the replay sidecar or any cached scene (hidden / invisible props included). */
    public PropLocation findProp(String id) {
        if (id == null || replayState == null) {
            return null;
        }
        Owner o = findOwner(id);
        return o == null ? null : new PropLocation(o.list.get(o.index), o.sceneName);
    }

    /**
     * Every editable prop in display order: linked scenes (in link order) then replay props,
     * including shared props hidden in this replay and props with {@code visible == false}.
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
                    out.add(new PropLocation(p, name));
                }
            }
        }
        for (PropDefinition p : replayState.props) {
            if (p != null && p.id != null && seen.add(p.id)) {
                out.add(new PropLocation(p, null));
            }
        }
        return out;
    }

    /** True if the shared prop is listed in {@code hiddenSharedPropIds} of the open replay. */
    public boolean isSharedPropHidden(String id) {
        return replayState != null && id != null && replayState.hiddenSharedPropIds.contains(id);
    }

    /** Hides / un-hides a shared (scene) prop in this replay only. Returns false when nothing changed. */
    public boolean setSharedPropHidden(String id, boolean hidden) {
        requireOpen();
        if (id == null) {
            return false;
        }
        boolean changed = hidden ? !replayState.hiddenSharedPropIds.contains(id) && replayState.hiddenSharedPropIds.add(id)
                : replayState.hiddenSharedPropIds.remove(id);
        if (changed) {
            replayDirty = true;
            rebuild();
            afterMutation();
        }
        return changed;
    }

    /**
     * Moves a prop between the replay ({@code targetScene == null}) and a scene (created and linked
     * when needed). The prop keeps its id; moving to the replay also drops it from
     * {@code hiddenSharedPropIds}. Returns false when the id is unknown or already there.
     */
    public boolean moveProp(String id, String targetScene) {
        requireOpen();
        Owner owner = id == null ? null : findOwner(id);
        if (owner == null || Objects.equals(owner.sceneName, targetScene)) {
            return false;
        }
        SceneGltfState target = null;
        if (targetScene != null) {
            target = getSceneState(SidecarStore.validateSceneName(targetScene));
            if (target == null) {
                return false;
            }
        }
        PropDefinition p = owner.list.remove(owner.index);
        markDirty(owner);
        if (target == null) {
            replayState.props.add(p);
            replayState.hiddenSharedPropIds.remove(p.id);
            replayDirty = true;
        } else {
            target.props.add(p);
            dirtyScenes.add(targetScene);
            if (!replayState.linkedScenes.contains(targetScene)) {
                replayState.linkedScenes.add(targetScene);
                replayDirty = true;
            }
        }
        rebuild();
        afterMutation();
        return true;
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

    /** Adds a per-replay prop. Assigns a UUID id when missing, sorts its keyframes. Returns the id. */
    public String addProp(PropDefinition prop) {
        return addProp(null, prop);
    }

    /**
     * Adds a prop to the replay ({@code sceneName == null}) or to a scene (created if absent; it is
     * linked into the replay when not linked yet). Returns the prop id.
     */
    public String addProp(String sceneName, PropDefinition prop) {
        Objects.requireNonNull(prop, "prop");
        requireOpen();
        ensureId(prop);
        if (findOwner(prop.id) != null) {
            throw new IllegalArgumentException("prop id already exists: " + prop.id);
        }
        normalizeProp(prop);
        if (sceneName == null) {
            replayState.props.add(prop);
            replayDirty = true;
        } else {
            SceneGltfState scene = getSceneState(SidecarStore.validateSceneName(sceneName));
            scene.props.add(prop);
            dirtyScenes.add(sceneName);
            if (!replayState.linkedScenes.contains(sceneName)) {
                replayState.linkedScenes.add(sceneName);
                replayDirty = true;
            }
        }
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

    private record Owner(List<PropDefinition> list, int index, String sceneName) {
    }

    private Owner findOwner(String id) {
        List<PropDefinition> rp = replayState.props;
        for (int i = 0; i < rp.size(); i++) {
            if (rp.get(i) != null && id.equals(rp.get(i).id)) {
                return new Owner(rp, i, null);
            }
        }
        for (Map.Entry<String, SceneGltfState> e : scenes.entrySet()) {
            List<PropDefinition> sp = e.getValue().props;
            for (int i = 0; i < sp.size(); i++) {
                if (sp.get(i) != null && id.equals(sp.get(i).id)) {
                    return new Owner(sp, i, e.getKey());
                }
            }
        }
        return null;
    }

    private void markDirty(Owner owner) {
        if (owner.sceneName == null) {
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
        s.props.removeIf(Objects::isNull);
        for (PropDefinition p : s.props) {
            ensureId(p);
            normalizeProp(p);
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
