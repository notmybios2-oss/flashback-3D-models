# Flashback-glTF - User Guide

This guide covers everything flashback-gltf adds to Flashback: installing it, preparing models,
placing and animating 3D objects on Flashback's timeline, sharing objects between replays,
lighting with shader packs, and exporting videos.

Contents

1. [Installation](#1-installation)
2. [Preparing models (`gltf_models/`)](#2-preparing-models)
3. [Adding a 3D object](#3-adding-a-3d-object)
4. [The timeline rows](#4-the-timeline-rows)
5. [Viewport: picking and gizmos](#5-viewport-picking-and-gizmos)
6. [3D Object Properties window](#6-3d-object-properties-window)
7. [Embedded glTF animations vs timeline keyframes](#7-embedded-gltf-animations-vs-timeline-keyframes)
8. [Scopes: This Scene, All Scenes and World Presets (multi-POV)](#8-scopes-this-scene-all-scenes-and-world-presets)
9. [Lighting modes and Iris shaders](#9-lighting-modes-and-iris-shaders)
10. [Saving, hot-reload and Reload glTF Models](#10-saving-hot-reload-and-reload-gltf-models)
11. [Exporting videos (determinism)](#11-exporting-videos-determinism)
12. [Files on disk](#12-files-on-disk)
13. [Troubleshooting](#13-troubleshooting)
14. [Architecture](#architecture)

---

## 1. Installation

| Component     | Version                                    |
|---------------|--------------------------------------------|
| Minecraft     | 26.1.2                                     |
| Fabric Loader | 0.19.2 or newer                            |
| Fabric API    | 0.152.1+26.1.2                             |
| Flashback     | 0.43.3 (required)                          |
| Java          | 25                                         |
| Sodium, Iris  | optional (Iris 1.10.9 tested for shaders and shadows) |

1. Install Fabric Loader, Fabric API and Flashback.
2. Put `flashback-gltf-0.1.0.jar` in your `mods` folder.
3. Launch the game. flashback-gltf is client-only, so servers do not need it.

Everything flashback-gltf draws (windows, gizmos, outlines) is visible **only inside Flashback's
replay editor**. It is hidden while exporting, when the UI is hidden with `F1`, and outside
replays. Rendered props themselves always appear in replays.

## 2. Preparing models

Models live in **`<Flashback data folder>/gltf_models/`**, usually
`.minecraft/flashback/gltf_models/`. The **Add 3D Object** dialog shows the exact path. Create the
folder if it does not exist. Sub-folders are scanned up to 4 levels deep.

Supported files:

| File                | Notes |
|---------------------|-------|
| `model.glb`         | Binary glTF: everything in one file. Recommended. |
| `model.gltf`        | JSON glTF. Keep its `.bin` buffers and textures next to it, with the relative paths from the file. Data URIs (`data:`) also work. |
| `archive.zip`       | A zip that contains **one** model (`.glb` or `.gltf` plus its resources), e.g. a Sketchfab download. For a zip with several models, the stored path selects one entry: `archive.zip!/dir/model.glb`. |

Supported glTF features: meshes with any number of primitives, the node hierarchy, PBR
metallic-roughness materials (with a `KHR_materials_pbrSpecularGlossiness` fallback), base colour,
emissive and vertex colours, `OPAQUE` / `MASK` / `BLEND` alpha modes, double-sided materials,
texture samplers, skins (joints and inverse bind matrices, skinned on the CPU), and animations
(translation, rotation, scale; `STEP`, `LINEAR` and `CUBICSPLINE`).

Tips:

- Export from Blender with **glTF Binary (.glb)** and "+Y Up". One Minecraft block = 1 glTF unit (1 m).
- Keep texture sizes reasonable (2048 px or less). Textures are uploaded once per model and shared
  by every object that uses it.
- To use a texture filter per object (pixel-art `NEAREST` or smooth `LINEAR`), see the
  [3D Object Properties](#6-3d-object-properties-window) window.

## 3. Adding a 3D object

Open a replay in Flashback's editor, then use any of these:

- On the timeline, **Add Element** > **3D Object** (below Flashback's own element types)
- The **glTF** menu in the top menu bar > **Add 3D Object...**
- The **Add 3D Object...** button in the 3D Object Properties window

The **Add 3D Object** dialog has these fields:

| Field  | Meaning |
|--------|---------|
| Model  | A file from `gltf_models/`. Type in the **Filter models...** box to search the list. Zip archives with several models list one entry per model (`pack.zip!/model.glb`). Use **Refresh** after copying new files. |
| Name   | The display name on the timeline. It defaults to the file name. |
| Scope  | **This Scene ("<name>")** (default), **All Scenes (This Replay)**, or **World Preset (Cross-Replay)**, which stores the object in a named preset file that other replays can link. See [section 8](#8-scopes-this-scene-all-scenes-and-world-presets). |
| Place  | **Click in Viewport**: after **Create**, a crosshair preview follows the mouse over the world. Left-click places the object on the block surface under the cursor (or 4 blocks ahead in the sky). Right-click or `Esc` cancels. **At Camera Front**: the object is placed 4 blocks in front of the camera right away. |

The new object is selected and gets its own row on the timeline, right above **Add Element**.

## 4. The timeline rows

flashback-gltf adds **native rows** to Flashback's timeline (no separate window). Each 3D object
has one **parent row**:

```
 >  [cube] Lobby Cam [Preset: monde]        [tune] [eye] [+]
```

| Element | Action |
|---------|--------|
| Chevron `>` / `v` | Collapse or expand the object's sub-rows (remembered per object). |
| Cube icon + name | Click: select the object (gizmo and outline in the viewport). Double-click: rename inline (`Enter` to confirm, `Esc` to cancel). Right-click: the track menu. |
| `[Scene: <name>]` / `[All Scenes]` / `[Preset: <name>]` | Scope badge, see [section 8](#8-scopes-this-scene-all-scenes-and-world-presets). |
| Tune icon | Opens **3D Object Properties** for this object. |
| Eye icon | Shows or hides the object (for shared objects hidden in this replay, it unhides them). |
| `+` | Adds or updates a **Transform** keyframe at the playhead with the object's current transform. |

### Collapsed vs expanded

- **Collapsed** (default): the parent row shows **merged keyframes**, one marker per tick with any
  key (Transform, Visibility or Bone). Dragging a merged marker moves every key of the object at
  that tick together. `+` creates or updates the Transform key.
- **Expanded**: indented sub-rows appear, each with its own `+` button at the playhead:
  - `Transform`: position, rotation and scale keys
  - `Visibility`: on/off keys (step, no blending)
  - `Bone: <joint>`: additive rotation keys for one skeleton joint (Euler degrees XYZ)

  For models with **8 joints or fewer**, every joint is listed. For example, `security_cam.glb`
  shows `Bone: b_pitch` and `Bone: b_yaw`. Larger rigs list only the joints that already have
  keys, plus a **`+ Bone...`** picker row: choose a joint to create its first key at the playhead.

### Keyframe shapes

Shapes and colours match Flashback's own keyframes. White is unselected and red is selected; keys
are dimmed when the object is hidden.

| Shape   | Interpolation to the next key |
|---------|-------------------------------|
| Square  | `Hold` (`STEP`): hold the value until the next key |
| Diamond | `Linear` |
| Circle  | `Smooth`: Catmull-Rom for positions; rotations flow through interior keys without stopping (C1 quaternion spline), a lone 2-key segment is smoothstepped |
| Half diamond + half square | `Ease In` (`u^2`) / `Ease Out` (`1-(1-u)^2`) |
| Diamond with square core | `Ease In/Out` (smoothstep `3u^2-2u^3`) |

### Mouse and keyboard on keyframes

| Input | Action |
|-------|--------|
| Left-click | Select a keyframe (and its object). `Ctrl` + click adds or removes keys from the selection. |
| Left-drag | Move the selected keyframes in time. Hold `Shift` to snap to nearby Flashback or glTF keys. `Esc` cancels the drag. |
| Double-click | Jump the playhead to that keyframe. |
| Drag on empty lane space | Box selection, which also selects glTF keys inside the box. |
| Right-click a keyframe | **Keyframe popup**: `Tick`, `Interpolation`, a value editor (position / rotation / scale, visibility checkbox, or bone angles), **Jump** and **Delete**. |
| Right-click empty lane space | Context popup: add a keyframe on that row at the clicked tick. |
| `Delete` / `Backspace` | Delete the selected glTF keyframes. |
| `Ctrl+C` / `Ctrl+V` | Copy the selected glTF keyframes / paste them at the playhead (Flashback's rebindable keybinds are honoured). |
| `Up` / `Down` | Jump the playhead to the next / previous keyframe, matching Flashback (glTF and native keys are merged). |

Interpolation choices are `Hold`, `Linear`, `Smooth`, `Ease In`, `Ease Out` and `Ease In-Out`. `Smooth`
rotations flow continuously through interior keys. The empty-lane right-click popup adds a key on that row at
the clicked tick. Each replay remembers its own row collapse state and track colours, so editing a preset object
never rewrites the preset file.

### Track menu (right-click a name)

**Properties...**, **Rename**, **Set Track Colour** (tints the row and name; **Reset to default**),
**Move to This Scene (<name>)**, **Move to All Scenes (This Replay)**, **Promote to World Preset...**, **Duplicate**,
**Clear Keyframes**, **Hide in This Scene** / **Unhide** (preset objects), and **Delete**
(or **Delete from World Preset**).

flashback-gltf never registers custom keyframe types with Flashback. Your
`editor_states/<uuid>.json` stays exactly as Flashback wrote it, and the replay still opens
without the mod.

## 5. Viewport: picking and gizmos

### Picking objects

- **Left-click** an object in the viewport to select it. The gizmo and a yellow wireframe box
  appear (grey if the object is currently hidden).
- **Double-click** an object to also open **3D Object Properties**.
- **Right-click** an object to open its context menu (see [Viewport right-click menu](#viewport-right-click-menu)).

Picking uses each object's **posed** bounding box: the current animation frame, rotated and scaled
with the object. A block in front of the object blocks the click. For right-clicks, an entity
in front also blocks it. Clicks on empty space, blocks or entities go to Flashback as usual:
left-drag moves the camera, and right-clicking an entity opens Flashback's entity menu.

### Viewport right-click menu

The same menu is available from a timeline row name and the Properties window:

| Entry | Effect |
|-------|--------|
| Undo / Redo | Step through edits (with the action name), `Ctrl+Z` / `Ctrl+Y`. |
| Gizmo: Translate / Rotate / Scale, Space: Local / World | Gizmo mode and axes. |
| **Auto-Key** | Toggle: when on, every transform edit writes a keyframe at the playhead. |
| **Camera >** | Snap to Camera (Pos + Look), Place in Front of Camera, Face Camera, Face Camera (Upright), Aim at Camera, Focus Camera on Prop. |
| **Transform >** | Copy Transform, Paste Transform, **Drop to Ground**, Snap Position (1/16), Reset Rotation, Reset Scale. |
| **Clip** picker | Choose the embedded glTF animation clip. |
| **Keyframes (Tick N) >** | + Set Transform Keyframe, + Toggle Visibility Keyframe, Delete Keyframe at Playhead, Jump to Previous / Next Keyframe, Interpolation at Playhead. |
| Properties..., Hide / Show, Duplicate, Delete | Object management. |

### Camera tools

Available from the right-click menu and the Properties window:

- **Snap to Camera**: copy the camera position and look direction to the object.
- **Place in Front of Camera**: put it a few blocks ahead, facing the camera.
- **Face Camera** / **Face Camera (Upright)**: rotate towards the camera; the upright variant turns around +Y only.
- **Aim at Camera**: point the object's forward axis at the camera (e.g. a security camera or turret).
- **Focus Camera on Prop**: move Flashback's camera to look at the object.

All of them respect **Auto-Key** and are one undo step.

### Gizmos

| Key / setting | Effect |
|---------------|--------|
| `Alt+T` / `Alt+R` / `Alt+S` (object selected, camera not grabbed) | Translate, Rotate or Scale gizmo from anywhere (layout-aware across QWERTY & AZERTY; disabled while flying the camera) |
| `Alt+G` | Toggle the 3D Inspector panel (works even with no selected prop) |
| `Alt+W` | Toggle World / Local gizmo space |
| `Alt+P` | Toggle Bounds Center / Model Origin pivot |
| `Ctrl/Cmd+Z`, `Ctrl+Y` / `Ctrl/Cmd+Shift+Z` | Undo / Redo |
| `Ctrl/Cmd+C` / `Ctrl/Cmd+V`, `Delete` / `Backspace` | Copy / paste / delete selected keyframes |

There are **no bare tool keys**: all tool and panel shortcuts require `Alt`, so `T`, `R`, `S`, `W`, `P`, `G` never
collide with movement or Flashback binds. Each `Alt+<key>` is rebindable (see [Settings](#global-settings)); `Esc`
cancels a drag or a keybind capture.
| **Pivot: Bounds Center / Model Origin** | **Bounds Center** (default) centers the gizmo inside the yellow bounding box so off-origin CAD / Sketchfab models rotate and scale in place; **Model Origin** uses raw `(0, 0, 0)` for custom door/hinge pivots. |
| Local / World | Axis orientation. Scale always uses local axes. |
| Snap: Off / 1/16 block / 1 block | Translation step. When snapping is on, rotation snaps to **15 degrees** and scale to 1/16. |
| `Esc` during a drag | Cancel: the object returns to where it was before the drag. |

> **Spectator movement is never blocked.** Flashback flies the replay camera with Minecraft's movement keys even when
> the mouse is not grabbed: `W A S D` (QWERTY) / `Z Q S D` (AZERTY), `Space` (up), `Shift` (down) and `Ctrl` (sprint).
> The add-on never steals those keys in the open viewport, and while any movement key is held it ignores `Ctrl` and
> `Ctrl`/`Alt` shortcuts, so holding `Z` + `Ctrl` on AZERTY sprint-flies forward instead of undoing. Release the
> movement keys, then press `Ctrl+Z` to undo.

> **Automated Self-Test**: Use **glTF > Run Automated Self-Test** on the top menu bar at any time to run an isolated in-game verification suite (writing `gltf_selftest_report.json` inside Flashback's data folder without touching your open replay).

Floating windows, menus and popups cover the gizmo, so clicking a window above the object never
moves it. A drag that has already started continues even if the mouse leaves the viewport.

**Auto-keying:** when an object already has Transform keyframes, moving it with the gizmo (or the
Transform fields) creates or updates the key at the playhead, so the edit stays visible. Objects
without keys simply move their base transform.

## Global settings

Global user settings are stored in `<gameDir>/config/flashback_gltf.json` and can be edited three ways:

1. **In the replay**: **glTF > Settings...** (ImGui window, live edits).
2. **ModMenu** (optional, `>=18.0.0-beta.1`): the config button opens a pure-vanilla `GltfSettingsScreen`; it uses no
   ImGui, so it is safe from the Title Screen, and the mod works unchanged without ModMenu.
3. **Direct JSON editing** of `config/flashback_gltf.json` (21 fields):
   - *Keybinds*: the `Alt+` tool and panel keys (`A-Z`, `0-9` or `""` for unbound).
   - *Workflow Defaults*: `defaultInterpolation`, `defaultAddScope`, `defaultPivot`, `defaultWorldSpace`,
     `defaultAutoKey`, `defaultCastShadow`.
   - *Snapping & Placement*: `defaultSnap`, `snapFineStep`, `snapBlockStep`, `snapRotateDegrees`, `snapScaleStep`,
     `frontPlaceDistance`.
   - *Assets & Viewport*: `hotReloadEnabled`, `hotReloadIntervalTicks`, `showSelectionBox`.

`defaultInterpolation` applies **only to newly inserted keyframes**. Legacy or unspecified keys stay `LINEAR`
(`GltfJson`, `TrackEvaluator`), so existing sidecars render identically on every machine.

## 6. 3D Object Properties window

Open it with the tune icon on a row, by double-clicking the object, or from **glTF > 3D Object
Properties** (`Alt+G` by default, rebindable in Settings; the old `Ctrl+Shift+G` and
`-Dflashback_gltf.inspectorKey` option were removed). The window contains:

- **Object** selector, **Name**, the model path and scope badge (plus any load error)
- **Gizmo**: Translate / Rotate / Scale (`Alt+T` / `Alt+R` / `Alt+S`), Local / World, Snap
- **Transform @ tick N**: position (edited relative to a whole-block anchor so values stay exact
  far from 0,0), rotation in XYZ degrees, scale and uniform scale, plus **Snap position to 1/16**
  and **Reset rotation/scale**
- **Material & Lighting**: texture filter (`NEAREST` / `LINEAR`), light mode (see
  [section 9](#9-lighting-modes-and-iris-shaders)), **Cast shadow (Iris)**, emissive strength
- **Embedded glTF Animation**: see [section 7](#7-embedded-gltf-animations-vs-timeline-keyframes)
- **Scope**: Duplicate, Move to This Scene / All Scenes / World Preset, Hide in This Scene, Delete
- **Camera tools** (Snap to Camera, Focus Camera, Face Camera, Face Upright, Aim at Camera), **Drop to Ground**,
  **Copy / Paste Transform**, **Auto-Key**
- **Add 3D Object...**, **Reload glTF Models**, **Undo** / **Redo**

Keyframes are edited on the timeline rows, not in this window.

## 7. Embedded glTF animations vs timeline keyframes

There are two independent ways to animate an object.

| | Embedded glTF Animation | Flashback Timeline Keyframes |
|---|---|---|
| Created in | your 3D tool (e.g. Blender actions), baked into the `.glb` / `.gltf` | Flashback's timeline (`+`, gizmo auto-key, popups) |
| Stored in | the model file | flashback-gltf sidecar JSON files |
| Animates | any node or joint of the model, as authored | the whole object (Transform, Visibility) and individual joints (Bone keys) |
| Controlled by | **Clip**, **Play mode**, **Play rate** and **Start tick** in Properties | keyframes on the rows |

In **3D Object Properties > Embedded glTF Animation**, hover **(?)** for a short explanation. If
the model contains no clips, the section shows *"No embedded animations in this model"*.

- **Clip**: `None` (rest pose) or one of the model's animations.
- **Play mode**: `LOOP`, `ONCE` (rest pose before the start and after the end), or `HOLD_LAST`
  (holds the first frame before the start and the last frame after the end).
- **Play rate**: speed multiplier. Negative values play the clip backwards.
- **Start tick**: the replay tick where the clip starts (**At cursor** uses the playhead).

The two combine: **Bone keys are added on top of the clip pose**. For example, you can play a
"idle" clip and additionally aim a camera head with `Bone: b_yaw` keys.

## 8. Scopes: This Scene, All Scenes and World Presets

Every object lives in exactly one place. flashback-gltf follows Flashback's native **Scenes**.

| Scope | Badge | Behaviour |
|-------|-------|-----------|
| **This Scene ("<name>")** (default) | `[Scene: <name>]` | Visible only in that Flashback scene. Switches automatically with Flashback's scene switcher. |
| **All Scenes (This Replay)** | `[All Scenes]` | Visible in every scene of this replay. |
| **World Preset (Cross-Replay)** | `[Preset: <name>]` | Stored in `gltf_scenes/<name>.json`; every replay that links the preset shows its objects. **Hide in This Scene** hides a preset object in one scene only. |

**Moving between scopes** (track menu): **Move to This Scene (<name>)**, **Move to All Scenes (This Replay)**
and **Promote to World Preset...**.

**Copy 3D Objects from Scene** lists the other scenes as `<name> (N)` and copies their objects into the active scene.
It is also offered in **Add 3D Object** when the active scene is empty.

**Restore Deleted Scene Props**: when Flashback's **Delete forever** deletes a scene that has 0 vanilla tracks, its
3D objects are kept in a trash (up to 20 deleted scenes) and you get the notice
`Scene '<n>' deleted - N 3D object(s) saved in glTF -> Restore Deleted Scene Props`. The menu entry lists
`<name> (N objects)`.

**Undo**: `Ctrl+Z` / `Ctrl+Y` history is isolated per scene. **Export**: queued batch exports of different scenes each
render their own scene's objects.

**Multi-POV workflow** (the same event recorded from several players' points of view):

1. In replay A, add the set dressing (props, cameras, signs) and **Promote to World Preset...**, e.g. `monde`.
2. In replay B, add any object to preset `monde` (or move one there). The preset is linked
   automatically, and every `monde` object appears in replay B at the same world position, with
   the same keyframes.
3. Edits made from any linked replay update the preset file, so all POVs stay consistent.
4. If a preset object should not appear in one scene, use **Hide in This Scene**.

Preset names may contain letters, digits, `_`, `-` and `.`.

## 9. Lighting modes and Iris shaders

Per object, in **Material & Lighting**:

| Mode       | Light used for the whole object |
|------------|---------------------------------|
| `WORLD`    | Block and sky light sampled at the object's origin (default). |
| `OFFSET`   | Light sampled at origin + **Light offset**. Use this when the origin sits inside a block or the model hangs from a ceiling. |
| `OVERRIDE` | Fixed **Block light** and **Sky light** (0-15), e.g. 15/15 for an always-bright screen. |

**Emissive strength** scales the model's emissive texture and factor (0 turns it off). Emissive
parts are drawn full-bright.

**Iris / shader packs:** props are drawn through the same pipelines as entities, so shader packs
light them like other entities. With **Cast shadow (Iris)** enabled (the default), the object is
also submitted to Iris's shadow pass and casts shadows. Without Iris, props use vanilla entity
lighting.

## 10. Saving, hot-reload and Reload glTF Models

**Auto-save:** every change is written to disk immediately: adding, deleting, duplicating, moving
scope, hiding, renaming, colours, Properties edits, and keyframe add, edit or delete. Continuous
edits (dragging the gizmo, dragging keyframes, dragging a number field) are saved **once, when you
release the mouse**, with no disk writes during the drag. `Esc` during a drag restores the state
before the drag and saves it. Switching or closing the replay also saves. The glTF menu shows
*"Auto-save: all changes saved"*.

**Hot-reload:** about twice per second (never during export), flashback-gltf checks the sidecar
JSON files and the model files:

- A model file changed on disk (for example, re-exported from Blender) is re-loaded, with its
  textures re-uploaded.
- A sidecar or scene JSON edited by hand or by another tool is re-read.

**Reload glTF Models** (glTF menu or Properties window) re-parses **only the models and
textures**. It first saves everything, then reloads every `.glb` / `.gltf` / `.zip`, and keeps all
objects, keyframes, the selection and the undo history exactly as they are. Use it after replacing
textures or models when you want a full refresh.

**Undo / Redo** work with `Ctrl+Z`, `Ctrl+Y` and `Ctrl+Shift+Z` (also in the menus and the Properties
window): one step per gizmo drag, keyframe drag, field drag or menu action. The shortcuts are shared with
Flashback's own camera / keyframe / entity undo: the most recent edit, whichever side made it, is the one undone
or redone. Flashback's rebound undo / redo keys are honoured.

## 11. Exporting videos (determinism)

Props are evaluated purely from the **replay tick**:

- During export, the tick is Flashback's export tick (`start tick + exported frame time`),
  including sub-tick positions for high frame rates and motion blur.
- In the editor, the tick is the playhead (paused) or the live partial tick (playing).
- Embedded clips, keyframe interpolation, skinning and visibility use no wall clock, no random
  numbers and no frame-rate-dependent state. Rendering the same tick always gives the same pose,
  whether you scrub forwards or backwards.
- During export, all editor visuals (gizmos, outlines, windows, placement previews) are hidden and
  hot-reload is paused, so files changing mid-export cannot affect the video.

## 12. Files on disk

All paths are relative to Flashback's data folder (usually `.minecraft/flashback/`):

| Path | Content |
|------|---------|
| `gltf_models/` | Your model files (`.glb`, `.gltf`, `.zip`). |
| `gltf_states/<replay-uuid>.json` | Per-scene objects, all-scenes objects, linked presets, hidden preset objects, and deleted-scene trash. |
| `gltf_scenes/<name>.json` | World Preset objects. |

The JSON files are human-readable (`schemaVersion: 2` for replay state; v1 files are migrated automatically and backed up once as `<uuid>.json.v1.bak`). Each object stores its model path,
transform, material and lighting settings, embedded-clip settings, keyframes, and optional
timeline UI data (`trackColour`, `collapsed`). Older files without those UI fields still load with
defaults. Positions are stored in double precision.

## 13. Troubleshooting

| Symptom | Fix |
|---------|-----|
| The model list is empty | Check the folder shown in the Add dialog, then press **Refresh**. Only `.glb`, `.gltf` and `.zip` are listed. |
| The row says "(load error)" or Properties shows a load error | The model could not be parsed. Check the game log (`flashback_gltf`) for the reason (missing `.bin`, an unsupported extension, a zip with several models...). Fix the file; it reloads automatically. |
| The object is black or too dark | Use **Light mode** `OFFSET` (origin inside a block) or `OVERRIDE`. |
| The object is invisible | Check the eye icon, **Visibility** keys, and **Hide in This Replay**. |
| Clicking the object moves the camera | The click missed the object's box, or a block is in front of it. Click on the object itself. |
| The gizmo does not react | A popup or window covers the viewport. Close it first. |
| The editor UI disappeared | After an unexpected error, the editor disables itself for the session (see the log) so that it never breaks Flashback. Restart the game. Your files are unaffected. |

---

## Architecture

Full details: [ARCHITECTURE.md](ARCHITECTURE.md).

```
com.flashbackgltf.core      Pure Java 25 + Gson + JOML. No Minecraft dependency, unit-tested offline.
  asset/                    GLB / glTF / zip loader, accessors, images (embedded + external URIs)
  persistence/              PropDefinition, sidecars (gltf_states / gltf_scenes), SceneMerger, Gson
  runtime/                  PoseEvaluator, PosedInstance, CpuSkinner, ClipTime, AnimationSampler
  timeline/                 Keyframes, TrackEvaluator (Hold / Linear / Smooth / Ease In / Out / In-Out), deterministic math
com.flashbackgltf.client    Minecraft 26.1.2 + Flashback integration
  scene/                    ClientSceneController: replay open/close, auto-save, hot-reload,
                            reloadAssetsOnly(), per-prop posed instances
  render/                   Triangle pipelines, vertex emission, texture cache, lighting
  tick/                     Deterministic tick source (editor playhead / export tick)
  ui/                       EditorUiController (pure state machine), TimelineTrackModel (row model),
                            GltfTimelineUi, GizmoOverlay, EditorPanels, GizmoMath (ray-OBB picking)
com.flashbackgltf.mixin     Fail-safe hooks
  MixinLevelRenderer        main-pass prop submission
  MixinShadowRenderer       Iris shadow pass (applied only when Iris is loaded)
  MixinEditorScene          undo / redo arbitration with Flashback's history
  MixinReplayUI             A: ImGuizmo.beginFrame after ImGui.newFrame
                            B: gizmo / outline / preview inside "Main" before input handling
                            C: head of handleBasicInputs: gizmo clicks, placement, 3D picking
                            D: after TimelineWindow.render: windows, popups, hotkeys
  MixinTimelineWindow       row height, row headers, keyframes, click / drag / box-select /
                            delete, keyframe popup, "Add Element > 3D Object"
  MixinMainMenuBar          glTF menu
```

Design rules:

- `core` never imports Minecraft, Fabric, Flashback or ImGui (enforced by `ArchitectureGuardTest`).
- Each UI hook is `require = 0` and wrapped in `try/catch (RuntimeException | LinkageError)`. On
  failure, the editor disables itself and Flashback keeps working.
- `MixinBytecodeTargetTest` verifies, against the real Flashback 0.43.3 / Minecraft 26.1.2 / Iris
  class files, every target method, injection anchor (uniqueness, ordinals, slices), local-variable
  slot, and `@Shadow` field and method.
- Editor logic (`EditorUiController`, `TimelineTrackModel`, `GizmoMath`, `ClientSceneController`)
  has no ImGui dependency and is covered by JUnit tests: auto-save and drag deferral, asset-only
  reload, row flattening, keyframe drag, box selection, and ray-OBB picking.
