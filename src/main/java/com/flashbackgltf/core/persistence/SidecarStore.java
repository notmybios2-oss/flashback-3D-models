package com.flashbackgltf.core.persistence;

import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Dual-scope sidecar persistence rooted at Flashback's data directory.
 *
 * <ul>
 *   <li>per-replay: {@code <dir>/gltf_states/<replayUuid>.json}</li>
 *   <li>reusable scenes: {@code <dir>/gltf_scenes/<sceneName>.json}</li>
 * </ul>
 *
 * <p>This store never reads or writes Flashback's own files ({@code editor_states/}, replay zips):
 * every write target is checked to be a direct child of one of the two managed directories (the only
 * non-{@code .json} file it writes is {@code gltf_states/<uuid>.json.v1.bak}, a copy kept once when a
 * schema 1 sidecar is first overwritten with schema 2).
 * Writes are atomic (temp file in the same directory + fsync + atomic rename). On Windows the rename
 * can fail transiently with {@code AccessDeniedException} / {@code FileSystemException} while an
 * antivirus, sync client or editor holds the target: it is retried {@link #MOVE_RETRY_BACKOFF_MS}
 * times with a short backoff before the error is thrown; file systems without atomic rename fall back
 * to a plain {@code REPLACE_EXISTING} move.
 */
public final class SidecarStore {

    public static final String STATES_DIR = "gltf_states";
    public static final String SCENES_DIR = "gltf_scenes";
    public static final String EXTENSION = ".json";
    /** Suffix of the one-time copy of a schema 1 replay sidecar: {@code <uuid>.json.v1.bak}. */
    public static final String V1_BACKUP_SUFFIX = ".json.v1.bak";
    private static final String TEMP_SUFFIX = ".tmp";

    private static final Pattern SCENE_NAME = Pattern.compile("[a-zA-Z0-9._-]{1,64}");
    private static final Set<String> WINDOWS_RESERVED = Set.of(
            "con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    /** Backoff before each retry of a failed rename (ms): 3 retries after the first attempt. */
    static final long[] MOVE_RETRY_BACKOFF_MS = {15, 50, 120};

    /** {@link Files#move} seam (tests inject transient failures). */
    @FunctionalInterface
    interface Mover {
        void move(Path source, Path target, CopyOption... options) throws IOException;
    }

    /** Sleep seam (tests record backoffs instead of sleeping). */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final Path dataDir;
    private final Path statesDir;
    private final Path scenesDir;
    private final Mover mover;
    private final Sleeper sleeper;

    public SidecarStore(Path flashbackDataDir) {
        this(flashbackDataDir, (a, b, o) -> Files.move(a, b, o), Thread::sleep);
    }

    SidecarStore(Path flashbackDataDir, Mover mover, Sleeper sleeper) {
        Objects.requireNonNull(flashbackDataDir, "flashbackDataDir");
        this.mover = Objects.requireNonNull(mover, "mover");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        this.dataDir = flashbackDataDir.toAbsolutePath().normalize();
        this.statesDir = dataDir.resolve(STATES_DIR);
        this.scenesDir = dataDir.resolve(SCENES_DIR);
    }

    public Path dataDir() {
        return dataDir;
    }

    public Path statesDir() {
        return statesDir;
    }

    public Path scenesDir() {
        return scenesDir;
    }

    // ------------------------------------------------------------------ validation / paths

    /** Parses and canonicalizes a replay UUID (lower-case, hyphenated); rejects anything else. */
    public static String canonicalReplayUuid(String replayUuid) {
        if (replayUuid == null) {
            throw new IllegalArgumentException("replayUuid is null");
        }
        UUID parsed;
        try {
            parsed = UUID.fromString(replayUuid);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Not a valid replay UUID: '" + replayUuid + "'", e);
        }
        String canonical = parsed.toString();
        if (!canonical.equalsIgnoreCase(replayUuid)) {
            throw new IllegalArgumentException("Replay UUID is not in canonical form: '" + replayUuid + "'");
        }
        return canonical;
    }

    /** True if {@code name} is a safe scene name (see {@link #validateSceneName}). */
    public static boolean isValidSceneName(String name) {
        try {
            validateSceneName(name);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Scene names must match {@code [a-zA-Z0-9._-]{1,64}}, must not start or end with a dot and must
     * not be a Windows reserved device name (CON, NUL, COM1, ...).
     */
    public static String validateSceneName(String name) {
        if (name == null || !SCENE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid scene name '" + name
                    + "': use 1-64 chars of [a-zA-Z0-9._-]");
        }
        if (name.startsWith(".") || name.endsWith(".")) {
            throw new IllegalArgumentException("Invalid scene name '" + name + "': must not start or end with '.'");
        }
        int dot = name.indexOf('.');
        String base = (dot < 0 ? name : name.substring(0, dot)).toLowerCase(Locale.ROOT);
        if (WINDOWS_RESERVED.contains(base)) {
            throw new IllegalArgumentException("Invalid scene name '" + name + "': reserved device name");
        }
        return name;
    }

    public Path replayPath(String replayUuid) {
        return checkedChild(statesDir, canonicalReplayUuid(replayUuid) + EXTENSION);
    }

    /** {@code gltf_states/<uuid>.json.v1.bak}: backup of a schema 1 sidecar before its first schema 2 save. */
    public Path replayBackupPath(String replayUuid) {
        return checkedChild(statesDir, canonicalReplayUuid(replayUuid) + V1_BACKUP_SUFFIX);
    }

    public Path scenePath(String sceneName) {
        return checkedChild(scenesDir, validateSceneName(sceneName) + EXTENSION);
    }

    private static Path checkedChild(Path dir, String fileName) {
        Path p = dir.resolve(fileName).normalize();
        if (!dir.equals(p.getParent())) {
            throw new IllegalArgumentException("Resolved path escapes " + dir + ": " + p);
        }
        return p;
    }

    /**
     * Write guard: the target must be a direct child of gltf_states/ or gltf_scenes/ and carry the
     * .json (or temp) extension. Anything else (editor_states/, replay zips, ...) is refused.
     */
    void checkWritable(Path target) {
        Path p = target.toAbsolutePath().normalize();
        Path parent = p.getParent();
        String fileName = p.getFileName() == null ? "" : p.getFileName().toString();
        boolean managedDir = statesDir.equals(parent) || scenesDir.equals(parent);
        boolean managedName = fileName.endsWith(EXTENSION) || fileName.endsWith(TEMP_SUFFIX)
                || (statesDir.equals(parent) && isReplayBackupName(fileName));
        if (!managedDir || !managedName) {
            throw new IllegalStateException("Refusing to write outside " + STATES_DIR + "/ and "
                    + SCENES_DIR + "/: " + p);
        }
    }

    /** {@code <canonical uuid>.json.v1.bak} (the only backup name the write guard accepts). */
    static boolean isReplayBackupName(String fileName) {
        if (!fileName.endsWith(V1_BACKUP_SUFFIX)) {
            return false;
        }
        String uuid = fileName.substring(0, fileName.length() - V1_BACKUP_SUFFIX.length());
        try {
            return canonicalReplayUuid(uuid).equals(uuid);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ replay scope

    /** Loads the replay sidecar; a missing file yields a fresh empty state for that UUID. */
    public ReplayGltfState loadReplay(String replayUuid) throws IOException {
        String uuid = canonicalReplayUuid(replayUuid);
        Path path = replayPath(uuid);
        Optional<String> json = readIfExists(path);
        if (json.isEmpty()) {
            return new ReplayGltfState(uuid);
        }
        ReplayGltfState state = GltfJson.readReplay(json.get());
        state.replayUuid = uuid; // the file name is authoritative
        return state;
    }

    /**
     * Writes the replay sidecar (schema 2). When this overwrites a schema 1 file (on-disk version 1, or
     * the state was migrated from schema 1) and no {@code <uuid>.json.v1.bak} exists yet, the old file is
     * first copied there. Checked once per UUID and store instance.
     */
    public void saveReplay(ReplayGltfState state) throws IOException {
        Objects.requireNonNull(state, "state");
        String uuid = canonicalReplayUuid(state.replayUuid);
        state.replayUuid = uuid;
        String json = GltfJson.toJson(state);
        Path target = replayPath(uuid);
        if (state.migratedFromV1 || !backupChecked.contains(uuid)) {
            backupV1IfNeeded(uuid, target, state.migratedFromV1);
            backupChecked.add(uuid);
            state.migratedFromV1 = false;
        }
        atomicWrite(target, json);
    }

    private final Set<String> backupChecked = new java.util.HashSet<>();

    private void backupV1IfNeeded(String uuid, Path target, boolean migrated) throws IOException {
        Path backup = replayBackupPath(uuid);
        if (Files.exists(backup)) {
            return;
        }
        Optional<String> existing = readIfExists(target);
        if (existing.isEmpty()) {
            return;
        }
        if (!migrated && onDiskSchemaVersion(existing.get()) >= 2) {
            return;
        }
        atomicWrite(backup, existing.get());
    }

    /** schemaVersion of a sidecar document (1 when missing or unreadable as a number). */
    static int onDiskSchemaVersion(String json) {
        try {
            com.google.gson.JsonElement root = com.google.gson.JsonParser.parseString(json);
            if (root != null && root.isJsonObject()) {
                com.google.gson.JsonElement v = root.getAsJsonObject().get("schemaVersion");
                if (v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) {
                    return v.getAsInt();
                }
            }
        } catch (RuntimeException e) {
            // malformed: treat as legacy so the original bytes are preserved
        }
        return GltfJson.LEGACY_SCHEMA_VERSION;
    }

    // ------------------------------------------------------------------ scene scope

    /** Loads a scene; a missing file yields a fresh empty scene with that name. */
    public SceneGltfState loadScene(String sceneName) throws IOException {
        return findScene(sceneName).orElseGet(() -> new SceneGltfState(sceneName));
    }

    /** Loads a scene if its file exists. */
    public Optional<SceneGltfState> findScene(String sceneName) throws IOException {
        Path path = scenePath(sceneName);
        Optional<String> json = readIfExists(path);
        if (json.isEmpty()) {
            return Optional.empty();
        }
        SceneGltfState state = GltfJson.readScene(json.get());
        state.sceneName = sceneName;
        return Optional.of(state);
    }

    public void saveScene(SceneGltfState state) throws IOException {
        Objects.requireNonNull(state, "state");
        atomicWrite(scenePath(state.sceneName), GltfJson.toJson(state));
    }

    /** Valid scene names that have a file in gltf_scenes/, sorted. */
    public List<String> listScenes() throws IOException {
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(scenesDir)) {
            return names;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(scenesDir, "*" + EXTENSION)) {
            for (Path p : stream) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                String file = p.getFileName().toString();
                String name = file.substring(0, file.length() - EXTENSION.length());
                if (isValidSceneName(name)) {
                    names.add(name);
                }
            }
        }
        names.sort(null);
        return names;
    }

    /** Deletes a scene file; returns whether it existed. */
    public boolean deleteScene(String sceneName) throws IOException {
        Path path = scenePath(sceneName);
        checkWritable(path);
        return Files.deleteIfExists(path);
    }

    // ------------------------------------------------------------------ IO

    private static Optional<String> readIfExists(Path path) throws IOException {
        try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) >= 0) {
                sb.append(buf, 0, n);
            }
            String s = sb.toString();
            if (!s.isEmpty() && s.charAt(0) == '﻿') {
                s = s.substring(1); // tolerate a BOM written by external editors
            }
            return Optional.of(s);
        } catch (NoSuchFileException e) {
            return Optional.empty();
        }
    }

    private void atomicWrite(Path target, String content) throws IOException {
        checkWritable(target);
        Path dir = target.getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, target.getFileName().toString() + ".", TEMP_SUFFIX);
        boolean moved = false;
        try {
            checkWritable(tmp);
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer bb = ByteBuffer.wrap(bytes);
                while (bb.hasRemaining()) {
                    ch.write(bb);
                }
                try {
                    ch.force(true);
                } catch (IOException ignored) {
                    // best effort: some file systems do not support fsync
                }
            }
            moveWithRetry(tmp, target);
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // nothing more we can do; the stray temp file is ignored by listScenes()
                }
            }
        }
    }

    /**
     * Atomic rename with retries: {@code AtomicMoveNotSupportedException} switches to a plain
     * {@code REPLACE_EXISTING} move; other {@link FileSystemException}s (AccessDenied, sharing
     * violations) are retried after {@link #MOVE_RETRY_BACKOFF_MS}; the last failure is rethrown.
     */
    private void moveWithRetry(Path tmp, Path target) throws IOException {
        boolean atomic = true;
        for (int attempt = 0; ; attempt++) {
            try {
                if (atomic) {
                    mover.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    mover.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (AtomicMoveNotSupportedException e) {
                if (!atomic) {
                    throw e;
                }
                atomic = false;
                attempt--; // the fallback is not a retry
            } catch (NoSuchFileException e) {
                throw e; // temp file vanished: retrying cannot help
            } catch (FileSystemException e) {
                if (attempt >= MOVE_RETRY_BACKOFF_MS.length) {
                    throw e;
                }
                try {
                    sleeper.sleep(MOVE_RETRY_BACKOFF_MS[attempt]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }
}
