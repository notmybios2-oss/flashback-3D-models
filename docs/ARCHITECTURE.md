# Architecture - Flashback-glTF

Blueprint for human and AI contributors. Stack: Minecraft `26.1.2` (unobfuscated), Fabric Loader `0.19.2`,
Flashback `0.43.3`, Iris `1.10.9`, Java 25. See [CONTRIBUTING.md](../CONTRIBUTING.md) for build instructions.

## 1. High-level overview

Flashback-glTF is a client-only Fabric add-on. It loads glTF models, stores props in sidecar JSON files, evaluates
poses and keyframes as a pure function of `tick + partialTick`, and submits triangles to Minecraft (and Iris'
shadow pass). The editor UI is injected into Flashback's ImGui replay editor.

```mermaid
flowchart LR
  subgraph core["core (pure Java 25 + Gson + JOML, no Minecraft)"]
    asset[asset: GltfLoader]
    runtime[runtime: PoseEvaluator / CpuSkinner / AnimationSampler]
    timeline[timeline: TrackEvaluator]
    persist[persistence: SidecarStore / SceneMerger]
  end
  subgraph client["client (Minecraft, ImGui, OpenGL, Iris)"]
    scene[scene: ClientSceneController]
    tick[tick: FlashbackTickProvider]
    render[render: GltfPropRenderer / GltfPipelines / IrisBridge]
    ui[ui: EditorUiController / GizmoOverlay / GltfTimelineUi]
  end
  subgraph mixin["mixin (fail-safe hooks)"]
    mlr[MixinLevelRenderer]
    msr[MixinShadowRenderer]
    mui[MixinReplayUI / MixinTimelineWindow / MixinMainMenuBar / MixinEditorScene]
  end
  asset --> runtime --> scene
  timeline --> scene
  persist --> scene
  tick --> scene
  scene --> render
  scene --> ui
  mlr --> render
  msr --> render
  mui --> ui
  Flashback[(Flashback 0.43.3)] --- mui
  Flashback --- tick
  Iris[(Iris 1.10.9)] --- msr
```

Dependency direction: `mixin -> client -> core`. `core` never depends on the other two.

## 2. Strict module boundary (`ArchitectureGuardTest`)

`com.flashbackgltf.core.*` may only import `java.*`, Gson, JOML and itself. The test scans main sources and fails on
`net.minecraft`, `com.mojang`, `net.fabricmc`, `com.moulberry`, `imgui`, `org.lwjgl`, Iris / Sodium and on the `client` /
`mixin` packages, and on wall-clock / randomness APIs (`System.currentTimeMillis`, `nanoTime`, `Instant.now`,
`new Random`, `Math.random`, ...). `persistence/FileStampTracker` is the single exemption (file mtime polling).

Why: loading, skinning, keyframe math and persistence run in plain JUnit 5 without a game, so the whole `core` suite
finishes in well under a second, and determinism (identical export frames) is guaranteed by construction.

## 3. Package map

### `core.asset`
`GltfLoader` reads `.glb` (`GlbContainer`), `.gltf` (JSON + external `.bin` / images), embedded `data:` URIs, `.zip`
files containing one model, and `archive.zip!/entry.glb` paths for multi-model archives (`ZipResourceResolver`,
`DirectoryResourceResolver` behind `AssetResourceResolver`). `GltfDocumentParser` + `AccessorReader` decode meshes,
materials (`GltfMaterial`, metallic-roughness with spec-gloss fallback), skins, animations and image bytes
(`GltfImageData`, `ImageSniffer`). The result is an immutable `GltfAsset`.

### `core.runtime`
`PoseEvaluator` builds a `PosedInstance` per prop from a `GltfAsset`. `AnimationSampler` samples `STEP` / `LINEAR` /
`CUBICSPLINE` channels, `ClipTime` maps ticks to clip time (`LOOP` / `ONCE` / `HOLD_LAST`, rate, start tick),
`CpuSkinner` skins `PosedPrimitive` vertices. Steady-state evaluation allocates no heap: buffers are preallocated per
instance and reused each frame.

### `core.timeline`
`KeyframeTrack`, `Keyframe`, `TransformKeyframe`, `TrackEvaluator`, `TimelineMath`. `InterpolationMode`:
`Hold` (`STEP`), `Linear`, `Smooth` (Catmull-Rom vectors; C1 quaternion spline using Squad-style tangents for rotations,
smoothstep slerp for a lone pair), `Ease In` (`u^2`), `Ease Out`, `Ease In-Out` (smoothstep). Interpolation applies from
a key to the next one.

### `core.persistence`
- `SidecarStore`: atomic writes (temp file + `ATOMIC_MOVE`) with 3 retry backoffs (15/50/120 ms) for AV / sync locks.
- `ReplayGltfState` (`gltf_states/<replay-uuid>.json`, schema v2): `sceneBuckets` (per Flashback scene: `index`, `nameHint`,
  `props`, `hiddenSharedPropIds`), `replayWideProps` (All Scenes), `trashedSceneBuckets` (deleted scenes, cap 20), linked
  presets, and per-replay UI state (`expandedPropIds`, `trackColourOverrides`). v1 files are migrated losslessly at read
  time; a one-time `<uuid>.json.v1.bak` backup is written on first save.
- `SceneGltfState` (`gltf_scenes/<name>.json`): World Preset props linked into any number of replays. Keeps
  `PRESET_SCHEMA_VERSION = 1` and the JSON key `linkedScenes` for backward compatibility.
- `SceneBuckets`: read-only `resolveBucket` of the bucket for a scene index / name.
- `SceneMerger` resolves scene bucket + replay-wide + linked preset props into `ResolvedProp`s (drops hidden / invisible preset props).
- `FileStampTracker` + `FileStamp`: mtime/size polling used for hot-reload (client polls every
  `HOT_RELOAD_INTERVAL_TICKS = 10`, never while exporting).
- `GltfJson` is the single Gson configuration (`CURRENT_SCHEMA_VERSION = 2`, `PRESET_SCHEMA_VERSION = 1`); `PropDefinition` is the prop POJO.

### `client.render`
- `GltfPipelines` / `PipelineKind`: 7 custom `Mode.TRIANGLES` pipelines (`solid`, `solid_double_sided`, `cutout`,
  `cutout_cull`, `translucent`, `translucent_cull`, `emissive`) whose Iris shader mapping is copied from vanilla entity
  pipelines.
- `IrisBridge`: main-pass and shadow-pass integration through the Iris API; absent Iris degrades to vanilla lighting.
- `GltfTextureCache`: decodes images to `DynamicTexture` (lazy on first use, released on unload; generation counter
  invalidates cached render types). `MaterialClassifier`, `SamplerChoice`, `PropLighting` choose pipeline and light.
- `VertexEmitter`: submits vertices camera-relative, converting `double -> float` only after subtracting the camera
  position, so precision holds far from the origin.
- `GltfPropRenderer`: asks the scene source for `evaluateVisibleProps()` and draws each primitive (main and shadow).

### `client.scene` and `client.tick`
- `ClientSceneController`: replay open / close, loading assets and sidecars, auto-save, hot-reload,
  `reloadAssetsOnly()`, per-prop `PosedInstance`s; implements `RenderablePropSource`. `syncScenes()` is live and bound to
  `EditorScene` identity (scene add / delete / reorder). During `Flashback.isExporting()` it is not used: only the read-only
  `SceneBuckets.resolveBucket` runs, because `EditorState.copy()` creates fresh `EditorScene` instances per queued export job.
- `FlashbackTickProvider` + `FlashbackReplayEnvironment` / `LiveFlashbackStateView`: deterministic replay tick +
  partialTick (editor playhead, live playback, or Flashback's export tick incl. sub-tick positions).

### `client.ui`
- `EditorUiController`: ImGui-free state machine (selection, edits, auto-key, transactions, camera tools).
- `EditHistory` (+ `HistorySeq`, `FlashbackUndoTracker`): our undo/redo stack, kept per scene. Flashback's `EditorScene` history is
  a closed set of serialisable actions and cannot hold ours, so `Ctrl+Z` / `Ctrl+Y` are arbitrated by recency: whichever
  history (ours or Flashback's) had the most recent entry is undone / redone. `MixinEditorScene` feeds the sequence.
- `GizmoOverlay` + `GizmoMath`: ImGuizmo gizmos (anchored at `Bounds Center` by default so off-origin CAD/Sketchfab
  models rotate and scale in place, with optional `Model Origin` pivot mode), outlines, bottom-center placement preview,
  and ray-OBB picking.
- `GltfTimelineUi` + `TimelineTrackModel` + `TimelineLayout`: "Option A", native rows inside Flashback's
  `TimelineWindow`; we never register custom keyframe types with Flashback.
- `EditorPanels`, `PropMenus`, `GltfEditorUi`, `EditorKeyRouter`, `CameraAlignment`, `CameraPose`, `FlashbackKeybinds`,
  `ClientSelfTestRunner` / `SelfTestSuite`: windows, shared menus, layout-aware (QWERTY + AZERTY) shortcut routing,
  camera maths, rebindable Flashback keybinds, and 1-click in-game automated self-test.

### `mixin`
All optional (`require = 0`), `try/catch` wrapped, verified by `MixinBytecodeTargetTest` and `FeaturePassMatrixTest`
(which also boots Flashback's bundled native Dear ImGui + ImGuizmo JNI headless in JUnit).
- `MixinLevelRenderer`: main-pass prop submission.
- `MixinShadowRenderer`: Iris shadow pass (applied only if Iris is loaded, via `FlashbackGltfMixinPlugin`).
- `MixinMainMenuBar`: the glTF menu (including `Run Automated Self-Test`).
- `MixinReplayUI`, 4 stages in order: (A) `ImGuizmo.beginFrame` after `ImGui.newFrame`; (B) gizmo / outline / preview
  inside the "Main" window before input handling; (C) head of `handleBasicInputs`: gizmo clicks, placement, picking;
  (D) after `TimelineWindow.render`: windows, popups, hotkeys.
- `MixinTimelineWindow`: row height, headers, keyframes, drag / box select, popups, `Add Element > 3D Object`.
- `MixinEditorScene` (+ `EditorSceneAccessor`, `EditorSceneHistoryAccessor`): undo arbitration with Flashback.
- `EditorStateAccessor` (`@Accessor("scenes")`) + `getSceneIndex()`: **lock-free** access to Flashback's scenes. **Hard rule:**
  NEVER call the non-reentrant `StampedLock` methods `acquireRead` / `acquireWrite` / `getScenes` / `getCurrentScene`
  (deadlock risk); enforced by the static bytecode scan N11.
- `MixinCustomImGuiImplGlfw`: intercepts `shouldPassToMinecraft` and `keyCallback` so editor shortcuts (`Alt+T`/`R`/`S`/`G`/`W`/`P`,
  `Ctrl+Z`/`Y`/`Shift+Z`, `Ctrl+C`/`V`) work across QWERTY and AZERTY layouts without triggering Minecraft chat or Iris
  shader reload. **Hard rule:** both hooks run inside `GLFW.glfwPollEvents()`, outside `drawOverlayInternal()`, where
  `GImGui == NULL`; any `ImGui.*` / `ImGuizmo.*` call there is a native assertion that kills the game. They read only
  the pure-Java `FrameInputSnapshot` (captured by `GltfEditorUi` at the end of hook D, reset to `INACTIVE` in hook A /
  D whenever the editor is not active) plus plain field reads (`ReplayUI.isActive / isMovingCamera / hasAnyPopupOpen`).
  Keys matching Minecraft's `keyUp/Down/Left/Right/Jump/Shift/Sprint` (`KeyMapping.matches(new KeyEvent(...))`, as
  Flashback does) are movement keys: never taken in the open viewport, and `EditorKeyRouter` tracks held movement keys
  (reconciled with `glfwGetKey` each frame) so no `Ctrl` / single-letter shortcut fires mid-flight.
  `FlashbackNonInterferenceTest` (N01) walks the bytecode reachable from these entry points (0 `imgui/*` refs) and
  replays ~12k key events under a real null ImGui context with a throwing `ImAssertCallback`.

### Settings and ModMenu (M10)
- `GltfUserConfig` (core, `<gameDir>/config/flashback_gltf.json`, 21 fields: Keybinds, Workflow Defaults, Snapping &
  Placement, Assets & Viewport). Edited via the ImGui `glTF > Settings...` window, the vanilla `GltfSettingsScreen`, or JSON.
- All tool/panel hotkeys are `Alt + <bindable key>` (`A-Z`, `0-9`, or `""` unbound); no bare tool keys, and
  `Ctrl+Shift+G` / `-Dflashback_gltf.inspectorKey` are removed.
- `FlashbackGltfModMenuApi` is an isolated entrypoint (`suggests: modmenu` in `fabric.mod.json`, `compileOnly`
  `maven.modrinth:modmenu:p7gjPPpV`, optional `-Pprism_mods_dir` `modmenu_jar` override). `GltfSettingsScreen` and the
  entrypoint contain zero `imgui.*` references (`GImGui == NULL` on the Title Screen) and nothing breaks without ModMenu;
  `N13` scans their bytecode.
- Determinism: `defaultInterpolation` only affects newly inserted keyframes; `GltfJson` / `TrackEvaluator` keep `LINEAR`
  for legacy keys.
- Mod icon: 256x256 `assets/flashback_gltf/icon.png` (`fabric.mod.json` `"icon"`).

### Test contracts (`build/reports/feature-pass-matrix.txt`)
- **Contract 1, add-on features (F01..F35)**: `FeaturePassMatrixTest` (scenes, scopes, presets, trash, per-scene undo, batch export).
  `SimulatedReplayEnvironment` simulates Flashback scenes / queued exports headless.
- **Contract 2, Flashback non-interference (N01..N13)**: `FlashbackNonInterferenceTest`: null-context GLFW torture,
  WASD / ZQSD / Space / Shift / Ctrl pass-through, AZERTY sprint-fly vs `Ctrl+Z`, gizmo-key coexistence, playback keys,
  viewport clicks, native undo / redo, `editor_states/` purity, export / F1 / outside-replay, in-game self-test, N11 (no non-reentrant lock calls), N12, N13 (bytecode isolation of `GltfSettingsScreen` / `FlashbackGltfModMenuApi`).
- In-game self-test suite S01..S16 (`SelfTestSuite`).
- Totals: 354 JUnit tests; matrix 48/48 (35 + 13); self-test 16/16.

## 4. Sidecar JSON reference (replay state `schemaVersion: 2`, presets `schemaVersion: 1`)

Located under Flashback's data folder (usually `.minecraft/flashback/`). Hand-editable; hot-reloaded.

`gltf_states/<replay_uuid>.json`
```json
{
  "schemaVersion": 2,
  "replayUuid": "…",
  "linkedScenes": ["monde"],
  "sceneBuckets": [
    { "index": 0, "nameHint": "Scene 1", "props": [ /* PropDefinition */ ], "hiddenSharedPropIds": ["<prop id>"] }
  ],
  "replayWideProps": [ /* PropDefinition */ ],
  "trashedSceneBuckets": [ /* up to 20 deleted scene buckets */ ],
  "expandedPropIds": ["<prop id>"],
  "trackColourOverrides": { "<prop id>": 16711680 }
}
```
`gltf_scenes/<name>.json` (World Preset)
```json
{ "schemaVersion": 1, "sceneName": "monde", "props": [ /* PropDefinition */ ] }
```
`PropDefinition` fields: `id`, `name`, `assetPath` (`model.glb` or `pack.zip!/dir/model.glb`), `visible`,
`visibleStartTick`, `visibleEndTick`, `position` (double xyz), `rotation` (quaternion), `scale`, `textureFilter`
(`NEAREST`/`LINEAR`), `lightingMode` (`WORLD`/`OFFSET`/`OVERRIDE`), `lightOffset`, `blockLightOverride`,
`skyLightOverride`, `castShadow`, `emissiveStrength`, `clipName`, `playMode`, `clipStartTick`, `clipSpeed`,
`transformKeyframes`, `visibilityKeyframes`, `nodeRotationTracks` (joint name -> Euler-degree keys), optional UI data
`trackColour`, `collapsed` (legacy; migrated into `expandedPropIds`). Keyframes carry a tick, a value and an
`InterpolationMode` name (`STEP`, `LINEAR`, `SMOOTH`, `EASE_IN`, `EASE_OUT`, `EASE_IN_OUT`). Per-replay UI state
(expansion, colour override) never touches preset files. Always go through `GltfJson`; unknown fields are tolerated.

## 5. Roadmap - V2: async background asset streaming

Status: designed, not implemented (v0.1 loads synchronously on the render thread). Main cost today: model parse and
image decode block the first frame (a 45 MB rigged zip is one visible hitch). Estimated ~450-600 LOC, medium risk.

**Design**
1. `client/scene/AssetLoadService`: one daemon worker (injected `Executor`; tests use a direct executor so existing
   synchronous semantics hold). Off-thread work: resolve path, `GltfLoader` parse (pure `core`), `new PoseEvaluator`,
   and optionally RGBA image pre-decode (pure Java `ImageIO` or `NativeImage.read`) incl. cutout bake.
2. Render thread only: `DynamicTexture` construction + `upload()`, `TextureManager.register/release`, `RenderType`
   creation, mutation of `assets` / `slots`, `AssetLifecycleListener` callbacks, `FileStampTracker.track/untrack`.
3. Handoff: `LoadedAsset` gets state `PENDING / READY / FAILED` and a `long epoch`. `assetFor` submits a
   `CompletableFuture<LoadResult>` and installs a PENDING placeholder (not rendered, not pickable). `clientTick` drains
   finished futures and installs only if `epoch == currentEpoch(path)` and the replay UUID is unchanged, then `rebuild()`.
   Dedupe in-flight loads by path. Texture uploads are drained with a per-frame budget (e.g. 2 images) when not exporting.
4. Cancellation: global `sceneEpoch++` on `closeReplay`, `reloadAssetsOnly`, `reloadNow`; per-path epoch++ on hot-reload
   change or asset drop. Stale completions are discarded and any pre-decoded `NativeImage` is `close()`d. Best-effort
   `future.cancel(false)`; `shutdownNow()` on client stop. Catch `Throwable` on the worker -> `FAILED`.
5. **Mandatory export barrier** in `ClientSceneController.evaluateVisibleProps()` (called by the main and Iris shadow
   submit) when `Flashback.isExporting()` is true: (a) if the active replay UUID changed, run open / switch logic
   synchronously; (b) `join()` every pending model future (no timeout; failure -> `FAILED`, deterministic), drain,
   rebuild; (c) upload all pending textures before the first submit. Never render an export frame with a PENDING asset;
   hot-reload stays disabled during export.
6. UI: `assetOf` must return null / "Loading..." and never load synchronously; show a "Loading model..." badge in the
   row header and Properties; bone rows appear when READY.

**Pitfalls**
- Preserve the **no-reload-thrash invariant**: `ClientSceneController` retains assets referenced by hidden or unmerged
  World Preset props across `rebuild()` passes so expanded UI rows never trigger eviction/reload loops during drags. Keep
  the same retention set when moving loads to `AssetLoadService`, and never trigger synchronous disk loads from UI paths.
- `GltfAsset` / `PoseEvaluator` must be effectively immutable after construction (futures give happens-before).
- Native memory: `DynamicTexture` keeps its CPU `NativeImage` (64 MB per 4K RGBA); close on every discard path.
- Replay switch mid-load, partially copied files on hot-reload, export started while loading (barrier), and
  `ClientSceneControllerTest` assuming synchronous loads (direct executor preserves it).
- Suggested staging: (1) off-thread model parse only, textures stay lazy + synchronous (~250 LOC); (2) pre-decoded
  textures with budgeted upload; (3) UI badges.
