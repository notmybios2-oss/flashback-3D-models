# Flashback-glTF (Add 3D models in a Flashback AFTER recording)

**Flashback-glTF** (repository `flashback-3D-models`) is a client-side Fabric add-on for
[Flashback](https://modrinth.com/mod/flashback). Record first, add 3D props and VFX later: import
**glTF 2.0** models (`.glb`, `.gltf`, or `.zip` model packs from Blockbench, Blender or Sketchfab) into a
recorded replay, place them with 3D viewport gizmos, animate them on Flashback's native timeline, and render
them deterministically in your exported video.

Keywords: glTF 2.0, GLB, glTF, ZIP model packs, Blockbench, Blender, Sketchfab, post-recording 3D VFX and props,
Minecraft Flashback replays, timeline keyframes, ImGuizmo gizmos, skeletal / rigged animation, Iris shader shadows.

## Features

- Native **Add Element > 3D Object** entry with collapsible timeline rows (`Transform`, `Visibility`, `Bone: <joint>`)
- **Native timeline keyframes** with `Hold`, `Linear`, `Smooth`, `Ease In`, `Ease Out` and `Ease In-Out` interpolation
- **3D viewport gizmos** (**ImGuizmo**): click to pick, translate / rotate / scale, Local or World space, snapping,
  `Esc` cancels a drag
- **Skeletal / rigged animation**: plays embedded glTF clips and skinned meshes, plus per-bone timeline keys
- **Camera alignment**: Snap to Camera, Place in Front, Face Camera, Aim at Camera, Focus Camera on Prop
- **Unified undo / redo** that cooperates with Flashback's own undo
- **Native Flashback Scenes**: props default to **This Scene ("<active scene>")** and follow Flashback's scene switcher;
  optionally **All Scenes (This Replay)**, or reusable cross-replay **World Presets** (backed by `gltf_scenes/<name>.json`)
  for multi-POV edits
- **Iris** shader packs: props are lit by the world and cast shadows
- PBR metallic-roughness materials (spec-gloss fallback), alpha mask / blend, emissive
- Auto-save, hot-reload of edited models, and **deterministic export** (no wall clock, no randomness)

## Requirements

| Component     | Version                       |
|---------------|-------------------------------|
| Minecraft     | 26.1.2                        |
| Fabric Loader | 0.19.2 or newer               |
| Fabric API    | 0.152.1+26.1.2                |
| Flashback     | 0.43.3 (required)             |
| Java          | 25                            |
| Iris          | optional (1.10.9 tested)      |

## Installation

1. Install Fabric Loader for Minecraft 26.1.2, then add Fabric API and Flashback to your `mods` folder.
2. Copy `flashback-gltf-<version>.jar` into the same `mods` folder.
3. Create `<Flashback data folder>/gltf_models/` (usually `.minecraft/flashback/gltf_models/`). The
   **Add 3D Object** dialog shows the exact path.
4. Drop `.glb`, `.gltf` (with its `.bin` and textures) or `.zip` files into that folder.

## Quick start

1. Open a replay in Flashback's editor.
2. On the timeline click **Add Element > 3D Object**, pick a model (use the search filter), name it, choose a scope
   (**This Scene**, **All Scenes (This Replay)** or **World Preset**) and a placement (**Click in Viewport** or **At Camera Front**).
3. Click the object in the viewport to select it; **right-click** it for the full context menu (Auto-Key, Camera tools,
   Drop to Ground, Copy / Paste Transform, clip picker, keyframes).
4. Use the gizmo: `T` translate, `R` rotate, `Alt+S` scale (plain `S` also scales while the mouse is over the gizmo
   or the **3D Object Properties** window; in the open viewport `S` keeps flying the camera backwards).
5. Press **+** on its timeline row to add a keyframe at the playhead; expand the row to key `Transform`, `Visibility`
   or bones.
6. Export as usual: props render from the exact export tick.

| Shortcut | Action |
|----------|--------|
| `Ctrl+Z` | Undo |
| `Ctrl+Y` / `Ctrl+Shift+Z` | Redo |
| `T` / `R` / `Alt+S` | Translate / Rotate / Scale gizmo (object selected) |
| `S` | Scale only over the gizmo / Properties window / glTF timeline rows; otherwise Flashback's fly-backwards |
| `Ctrl+C` / `Ctrl+V` | Copy / paste selected glTF keyframes on the timeline |
| `Up` / `Down` | Next / previous keyframe |
| `Esc` | Cancel the current drag |

Flashback's spectator movement always wins: `W A S D` / `Z Q S D`, `Space`, `Shift` and `Ctrl` (sprint) are never
taken by the add-on in the open viewport, and while any movement key is held no `Ctrl` or single-letter shortcut
fires (so AZERTY `Z` + `Ctrl` sprint-flies instead of undoing).

## Building from source

```
./gradlew build test --warning-mode all     # jar in build/libs/
```

Requires JDK 25. Everything else (Gradle 9.2.1 via the wrapper, Minecraft, Fabric, Flashback and Iris from Modrinth
Maven) resolves automatically. To compile against local jars instead, add `-Pprism_mods_dir=<instance>/.minecraft/mods`.

## Automated verification

- 340 JUnit tests
- 42/42 dual-contract matrix: 30 feature checks (F01..F30) + 12 non-interference checks (N01..N12)
- 15/15 in-game self-test (`glTF > Run Automated Self-Test`)

## Documentation

- [User guide](docs/USER_GUIDE.md)
- [Architecture](docs/ARCHITECTURE.md) (for contributors and AI agents; see also [AGENTS.md](AGENTS.md) and [CLAUDE.md](CLAUDE.md))
- [Contributing](CONTRIBUTING.md)

## License

[MIT](LICENSE) (c) 2026 notmybios2-oss and contributors.
