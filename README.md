# Flashback-glTF

Client-side Fabric add-on for [Flashback](https://modrinth.com/mod/flashback) that lets you import and animate 3D models **after** recording a replay.

Drop in `.glb`, `.gltf`, or `.zip` models from Blockbench, Blender, or Sketchfab, place them in the world, and keyframe them directly on Flashback's timeline before exporting your video.

## Features

- Import `.glb`, `.gltf`, and `.zip` 3D models into any recorded replay
- Move, rotate, and scale objects in the 3D viewport
- Animate transforms, visibility, and embedded model animations with timeline keyframes (`Hold`, `Linear`, `Smooth`, `Ease In`, `Ease Out`, `Ease In-Out`)
- Works with **Flashback Scenes** (keep models in one scene, share across the whole replay, or save reusable world presets)
- World lighting and shadow casting with **Iris** shaders
- Rebindable `Alt + Key` shortcuts and workflow settings via **glTF > Settings...** or **Mod Menu**

## Requirements

| Dependency | Version | Required |
|---|---|---|
| Minecraft | `26.1.2` | Yes |
| Fabric Loader | `0.19.2+` | Yes |
| [Fabric API](https://modrinth.com/mod/fabric-api) | `0.152.1+26.1.2` | Yes |
| [Flashback](https://modrinth.com/mod/flashback) | `0.43.3+` | Yes |
| [Iris Shaders](https://modrinth.com/mod/iris) | `1.10.9+` | Optional *(shader lighting & shadows)* |
| [Mod Menu](https://modrinth.com/mod/modmenu) | `18.0.0-beta.1+` | Optional *(config button in Mods menu)* |

## Usage

1. Put your `.glb`, `.gltf`, or `.zip` models inside `.minecraft/flashback/gltf_models/`.
2. Open a replay in Flashback and click **Add Element > 3D Object** on the timeline.
3. Select the object in the viewport to position it, or right-click it for camera alignment, ground snap, and animation options.
4. Click **+** on its timeline row to add keyframes, then export your replay as usual.

## Default Shortcuts

All tool shortcuts use `Alt + Key` so they never interfere with your movement or Flashback binds, and can be changed in **glTF > Settings...** or **Mod Menu**.

| Shortcut | Action |
|---|---|
| `Alt + T` / `Alt + R` / `Alt + S` | Translate / Rotate / Scale gizmo |
| `Alt + G` | Toggle 3D Inspector panel |
| `Alt + W` | Toggle World / Local space |
| `Alt + P` | Toggle Bounds Center / Model Origin pivot |
| `Ctrl + Z` / `Ctrl + Y` | Undo / Redo |
| `Ctrl + C` / `Ctrl + V` | Copy / Paste selected keyframes |
| `Delete` / `Backspace` | Delete selected keyframes |
| `Esc` | Cancel active drag |

## Building from Source

Requires **JDK 25**:

```bash
./gradlew build
```

The built mod jar is written to `build/libs/`. See the [User Guide](docs/USER_GUIDE.md), [Architecture notes](docs/ARCHITECTURE.md), and [Contributing guide](CONTRIBUTING.md) for more details.

## License

[MIT](LICENSE)
