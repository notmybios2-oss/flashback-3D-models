# AGENTS.md

Instructions for AI coding agents (Codex, Cursor, Copilot, Antigravity, Claude Code, ...).

1. Read [CLAUDE.md](CLAUDE.md) first: pinned stack, commands, architecture rules and conventions.
2. Read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) before touching code: package map, the `core` purity rule,
   sidecar schema, and the V2 async-loading blueprint.
3. Verify every change with `./gradlew build test --warning-mode all` (must be 0 failures, 0 warnings).
4. Never import Minecraft, Fabric, Flashback, ImGui or LWJGL classes from `com.flashbackgltf.core.*`.
5. Human contributor guide: [CONTRIBUTING.md](CONTRIBUTING.md).
