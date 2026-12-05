package com.flashbackgltf.core.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Polling hot-reload tracker: remembers a {@link FileStamp} (mtime, size, existence) per path and
 * reports which paths changed since the previous poll. No threads, no WatchService; the caller
 * decides when to poll (e.g. once per N client ticks). IO errors count as "missing".
 * Not thread-safe.
 */
public final class FileStampTracker {

    private final Map<Path, FileStamp> stamps = new LinkedHashMap<>();

    private static Path key(Path path) {
        return Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
    }

    /** Reads the current stamp of a path from the file system. */
    public static FileStamp stampOf(Path path) {
        try {
            if (!Files.exists(path)) {
                return FileStamp.MISSING;
            }
            long mtime = Files.getLastModifiedTime(path).toMillis();
            long size = Files.size(path);
            return new FileStamp(mtime, size, true);
        } catch (IOException | SecurityException e) {
            return FileStamp.MISSING;
        }
    }

    /** Starts tracking (or re-baselines) a path; returns its current stamp. */
    public FileStamp track(Path path) {
        Path k = key(path);
        FileStamp s = stampOf(k);
        stamps.put(k, s);
        return s;
    }

    /** Stops tracking; returns whether the path was tracked. */
    public boolean untrack(Path path) {
        return stamps.remove(key(path)) != null;
    }

    public boolean isTracked(Path path) {
        return stamps.containsKey(key(path));
    }

    public Set<Path> trackedPaths() {
        return Set.copyOf(stamps.keySet());
    }

    /** Last recorded stamp, or null if untracked. */
    public FileStamp lastStamp(Path path) {
        return stamps.get(key(path));
    }

    /** True if the file differs from the last recorded stamp (does not update the baseline). */
    public boolean hasChanged(Path path) {
        Path k = key(path);
        FileStamp prev = stamps.get(k);
        return prev != null && !prev.equals(stampOf(k));
    }

    /**
     * Re-stats every tracked path and returns those whose stamp changed (created, modified, resized
     * or deleted) since the previous poll, in tracking order. Baselines are updated.
     */
    public List<Path> poll() {
        List<Path> changed = new ArrayList<>();
        for (Map.Entry<Path, FileStamp> e : stamps.entrySet()) {
            FileStamp now = stampOf(e.getKey());
            if (!now.equals(e.getValue())) {
                e.setValue(now);
                changed.add(e.getKey());
            }
        }
        return changed;
    }
}
