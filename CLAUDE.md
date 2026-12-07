# CLAUDE.md - Flashback-glTF (`flashback-3D-models`)

Guide for Claude Code and other AI coding agents working on this repository, a fork or a PR.
Humans: see [CONTRIBUTING.md](CONTRIBUTING.md). Deep dive: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

Flashback-glTF is a client-only Fabric add-on that imports glTF 2.0 models (`.glb` / `.gltf` / `.zip`)
into [Flashback](https://modrinth.com/mod/flashback) replays and renders them deterministically for export.
Mod id `flashback_gltf`, Maven group `com.flashbackgltf`, archive `flashback-gltf`.

## Target stack (pinned)
| Component     | Version                                       | Notes                                |
|---------------|-----------------------------------------------|--------------------------------------|
| Minecraft     | `26.1.2`                                      | Unobfuscated: no mappings line       |
| Fabric Loader | `0.19.2`                                      |                                      |
| Fabric API    | `0.152.1+26.1.2`                              |                                      |
| Fabric Loom   | `1.15.5` (`net.fabricmc.fabric-loom`)         | Non-remapping id                     |
| Flashback     | `0.43.3`                                      | `compileOnly`, ships ImGui           |
| Iris          | `1.10.9` (`mc26.1.1`)                         | `compileOnly`, shadow pass           |
| ModMenu       | `maven.modrinth:modmenu:p7gjPPpV` (`>=18.0.0-beta.1`) | `compileOnly`, optional; `-Pprism_mods_dir` override |
| Java / Gradle | 25 (toolchain + `--release 25`) / `9.2.1` wrapper |                                 |

Flashback and Iris resolve automatically from Modrinth Maven (`maven.modrinth:*`, version ids in
`gradle.properties`); nothing needs to be downloaded by hand. Optional offline override:
`./gradlew build -Pprism_mods_dir=<instance>/.minecraft/mods` (a folder holding the Flashback and Iris jars).
`com.moulberry.flashback.*` and `imgui.moulberry90.*` (incl. ImGuizmo) live in the Flashback jar;
`net.irisshaders.iris.api.v0.IrisApi` lives in the Iris jar.

## Commands
- `./gradlew test` - JUnit 5 unit tests (core, controllers, mixin bytecode targets).
- `./gradlew build test --warning-mode all` - full build (jar in `build/libs/`); must give 0 failures, 0 warnings.
- `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/Test-Harness.ps1` - dev-harness self-test (Windows).
- Loom `run*` tasks are disabled unless `-PallowRunClient=true`. Agents must never start the game client.
- Never use `/tmp` in shell commands; always use `.claude/scratch/` inside the repo root.
- Tests (354 JUnit; matrix 48/48 = F01..F35 + N01..N13; in-game self-test 16/16) use synthetic fixtures (`core.runtime.TestAssets`). Optional real-model archives in `test_models/`
  are local-only and gitignored; their tests skip via `Assumptions` when absent (`-PtestSyntheticOnly` simulates this).

## Architecture rules
- `com.flashbackgltf.core.*`: **zero Minecraft dependency**. Pure Java 25 + Gson + JOML. Never import
  `net.minecraft.*`, `com.mojang.*`, `net.fabricmc.*`, `com.moulberry.*`, `imgui.*`, `org.lwjgl.*`
  or `client` / `mixin` packages. No wall clock or randomness (only `FileStampTracker` may poll mtimes).
  Enforced by `ArchitectureGuardTest`.
- `com.flashbackgltf.client.*`: rendering, texture upload, Iris, ImGui/ImGuizmo UI, scene controller.
  Editor logic classes (`EditorUiController`, `TimelineTrackModel`, `GizmoMath`) stay free of ImGui so they are unit-testable.
- `com.flashbackgltf.mixin.*`: fail-safe hooks (`require = 0`, `try/catch (RuntimeException | LinkageError)`).
  After any mixin change `MixinBytecodeTargetTest` must pass against the real Flashback / Minecraft / Iris classes.
- Prop data lives in our own sidecars (`gltf_states/`, `gltf_scenes/`); never write into Flashback's `editor_states`.
- Sidecars: `ReplayGltfState` schema v2 (`sceneBuckets`, `replayWideProps`, `trashedSceneBuckets`; v1 migrated at read time,
  `.v1.bak` on first save); World Presets in `gltf_scenes/` keep `PRESET_SCHEMA_VERSION = 1`.
- Flashback scene access is lock-free (`EditorStateAccessor` + `getSceneIndex()`). NEVER call the non-reentrant
  `StampedLock` methods `acquireRead` / `acquireWrite` / `getScenes` / `getCurrentScene` (bytecode scan N11).
- Shortcuts: every tool/panel hotkey is `Alt + <bindable key>` (`Alt+T/R/S/G/W/P`); never add bare tool keys.
  Global settings live in `<gameDir>/config/flashback_gltf.json` (`GltfUserConfig`); `GltfSettingsScreen` and
  `FlashbackGltfModMenuApi` must stay free of `imgui.*` (ModMenu is optional; bytecode scan N13).
  `defaultInterpolation` only affects newly inserted keys; evaluation of legacy keys stays `LINEAR`.
- Rendering is deterministic: everything is a function of `tick + partialTick`.

## Conventions
- All code, comments, UI strings, commits and docs in English. Java / JSON / Markdown: UTF-8, no BOM, LF.
- Every `.ps1` under `scripts/` must be pure 7-bit ASCII (no BOM, no em-dashes or curly quotes); `Test-Harness.ps1` checks it.
- Do not change a mixin target, descriptor or injection point without verifying it with `javap` on the pinned jar.
- Keep changes small and tested; add a unit test for every behaviour change in `core` or the controllers.
- Keep `README.md`, `docs/USER_GUIDE.md` and `docs/ARCHITECTURE.md` in sync with user-visible changes.

## Git and safety
- Work on a branch / fork and open a PR; keep commits focused with conventional prefixes (`feat:`, `fix:`, `docs:`, `test:`, `chore:`).
- Do not launch or kill Minecraft, launchers or recorders from an agent, and do not commit secrets or machine-specific paths.
- Optional local agent tooling (`scripts/Invoke-Claude.ps1`, `scripts/Claude-SafetyHook.ps1`, `.claude/`) is for the maintainer's
  workflow; scratch output goes to the gitignored `.claude/scratch/`.

## Final-answer format for agents
A short summary with: Findings, Files and commits, Verification (exact commands, exit codes, test counts), Open risks / next step.
Put long logs in `.claude/scratch/` rather than inline.
