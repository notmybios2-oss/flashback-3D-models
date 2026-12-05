# Contributing to Flashback-glTF

Thanks for helping! This project is MIT licensed. Please read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
for the design and [CLAUDE.md](CLAUDE.md) / [AGENTS.md](AGENTS.md) if you use an AI coding agent.

## Prerequisites
- **JDK 25** (set `JAVA_HOME`, or let Gradle's toolchain detection find it).
- Nothing else: the Gradle wrapper (`9.2.1`) downloads Gradle, and Minecraft `26.1.2`, Fabric, Flashback `0.43.3`
  and Iris `1.10.9` resolve from Fabric maven and Modrinth Maven.

## Build and test
```
./gradlew test                                  # unit tests
./gradlew build test --warning-mode all         # full build, jar in build/libs/
./gradlew build -Pprism_mods_dir=<instance>/.minecraft/mods   # optional: use local Flashback / Iris jars
```
Use `gradlew.bat` on Windows. Do not run the game from automation: Loom `run*` tasks are disabled unless
`-PallowRunClient=true`. Real-model tests that need local files in `test_models/` skip themselves when absent;
`-PtestSyntheticOnly` simulates a fresh clone.

## The `core` rule
`com.flashbackgltf.core.*` must stay pure Java 25 + Gson + JOML. `ArchitectureGuardTest` fails the build if core
imports `net.minecraft`, `com.mojang`, `net.fabricmc`, `com.moulberry`, `imgui`, `org.lwjgl`, Iris/Sodium, or the
`client` / `mixin` packages, or uses a wall clock or randomness (`FileStampTracker` is the only mtime exception).
If you need Minecraft in a feature, put the logic in `core` behind a plain interface and implement it in `client`.

## Mixin safety checklist
- Target classes and descriptors are checked against the **unobfuscated Minecraft 26.1.2**, **Flashback 0.43.3** and
  Iris jars. Run `javap -p -c -cp <jar> <class>` to confirm names, descriptors, ordinals and local slots.
- Keep injections `require = 0`, wrapped in `try/catch (RuntimeException | LinkageError)`; the editor must disable
  itself rather than break Flashback.
- Prefer `@Shadow` / accessors over copying code; keep `FlashbackGltfMixinPlugin` conditions (Iris present) correct.
- Update `MixinBytecodeTargetTest` for every new or changed target, and make it pass.

## Coding style
- English only (code, comments, UI text, docs, commits). UTF-8 without BOM, LF endings.
- 4-space indentation, no wildcard imports, small focused classes, no steady-state allocation in per-frame core paths.
- Determinism: derive everything from `tick + partialTick`; no wall clock, no randomness.
- PowerShell scripts in `scripts/` must be pure 7-bit ASCII (`scripts/Test-Harness.ps1` checks it).

## Pull request checklist
- [ ] `./gradlew build test --warning-mode all` passes with 0 failures and 0 warnings
- [ ] New behaviour has unit tests; mixin changes are covered by `MixinBytecodeTargetTest`
- [ ] `core` still has no Minecraft / Fabric / ImGui imports
- [ ] README, `docs/USER_GUIDE.md` or `docs/ARCHITECTURE.md` updated for user-visible or structural changes
- [ ] No personal paths, secrets or generated files committed
- [ ] Conventional commit messages (`feat:`, `fix:`, `docs:`, ...)
