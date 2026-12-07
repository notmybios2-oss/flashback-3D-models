package com.flashbackgltf.client.config;

import com.flashbackgltf.core.persistence.GltfConfigIo;
import com.flashbackgltf.core.persistence.GltfUserConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Process-wide holder of the active {@link GltfUserConfig} ({@code <configDir>/flashback_gltf.json}, M10).
 *
 * <p><b>Threading.</b> {@link #get()} is a lock-free {@code volatile} read, safe from the GLFW key callback
 * ({@code glfwPollEvents()}, {@code GImGui == NULL}) and the render thread. Writers ({@link #update},
 * {@link #resetToDefaults}) swap the whole immutable snapshot, then save it atomically.
 *
 * <p><b>No ImGui / Flashback / ModMenu.</b> This class is shared by the in-replay ImGui settings window and the
 * vanilla {@code GltfSettingsScreen} (ModMenu, title screen): it must work with no replay open and no ImGui
 * context. Editors pick up session-default changes by polling {@link #get()} (no listener registry, no leaks).
 */
public final class GltfClientConfig {

    public static final String FILE_NAME = "flashback_gltf.json";

    private static volatile GltfUserConfig current = GltfUserConfig.DEFAULTS;
    private static volatile Path file;
    private static volatile String lastSaveError;

    private GltfClientConfig() {
    }

    /** The current immutable settings snapshot (never null). */
    public static GltfUserConfig get() {
        return current;
    }

    /** The backing file, or null before {@link #init} (tests). */
    public static Path file() {
        return file;
    }

    /** Message of the last failed save, else null. */
    public static String lastSaveError() {
        return lastSaveError;
    }

    /**
     * Loads {@code configFile} (defaults when missing / corrupt) and remembers it for saves. A missing or
     * non-canonical file is (re)written so users find every option on disk.
     */
    public static synchronized void init(Path configFile) {
        file = configFile;
        GltfUserConfig loaded = GltfConfigIo.load(configFile);
        current = loaded;
        if (configFile != null) {
            try {
                if (!Files.isRegularFile(configFile)
                        || !GltfConfigIo.toJson(loaded).equals(Files.readString(configFile))) {
                    save(loaded);
                }
            } catch (IOException | RuntimeException e) {
                lastSaveError = e.getMessage();
            }
        }
    }

    /**
     * Replaces the settings with {@code next} (sanitized) and saves them. Returns the stored snapshot.
     * Saving failures are kept in {@link #lastSaveError()}; the in-memory value is updated regardless.
     */
    public static synchronized GltfUserConfig update(GltfUserConfig next) {
        GltfUserConfig n = (next == null ? GltfUserConfig.DEFAULTS : next).sanitize();
        current = n;
        save(n);
        return n;
    }

    /** {@link #update} with {@link GltfUserConfig#DEFAULTS}. */
    public static GltfUserConfig resetToDefaults() {
        return update(GltfUserConfig.DEFAULTS);
    }

    /** Test hook: swaps the snapshot without touching disk and forgets the backing file. */
    public static synchronized void setForTesting(GltfUserConfig cfg) {
        file = null;
        lastSaveError = null;
        current = (cfg == null ? GltfUserConfig.DEFAULTS : cfg).sanitize();
    }

    private static void save(GltfUserConfig cfg) {
        Path f = file;
        if (f == null) {
            return;
        }
        try {
            GltfConfigIo.save(f, cfg);
            lastSaveError = null;
        } catch (IOException | RuntimeException e) {
            lastSaveError = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }
}
