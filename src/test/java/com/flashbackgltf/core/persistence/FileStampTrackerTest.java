package com.flashbackgltf.core.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileStampTrackerTest {

    @TempDir
    Path dir;

    @Test
    void detectsCreateModifyDelete() throws IOException {
        Path f = dir.resolve("model.glb").toAbsolutePath().normalize();
        FileStampTracker t = new FileStampTracker();
        assertFalse(t.track(f).exists());
        assertEquals(List.of(), t.poll());

        Files.writeString(f, "abc");
        assertTrue(t.hasChanged(f));
        assertTrue(t.hasChanged(f), "hasChanged does not consume");
        assertEquals(List.of(f), t.poll());
        assertEquals(List.of(), t.poll(), "no change -> empty poll");
        assertFalse(t.hasChanged(f));

        // size change (keep mtime identical to isolate the size signal)
        FileTime mtime = Files.getLastModifiedTime(f);
        Files.writeString(f, "abcdef");
        Files.setLastModifiedTime(f, mtime);
        assertEquals(List.of(f), t.poll());
        assertEquals(6, t.lastStamp(f).size());

        // same size, newer explicit mtime
        Files.writeString(f, "ABCDEF");
        Files.setLastModifiedTime(f, FileTime.fromMillis(mtime.toMillis() + 5_000));
        assertEquals(List.of(f), t.poll());
        assertEquals(List.of(), t.poll());

        Files.delete(f);
        assertEquals(List.of(f), t.poll());
        assertFalse(t.lastStamp(f).exists());
        assertEquals(List.of(), t.poll());
    }

    @Test
    void sameSizeSameMtimeIsNotAChange() throws IOException {
        Path f = dir.resolve("a.json");
        Files.writeString(f, "1234");
        FileTime mtime = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(f, mtime);
        FileStampTracker t = new FileStampTracker();
        t.track(f);
        Files.writeString(f, "5678");
        Files.setLastModifiedTime(f, mtime);
        assertEquals(List.of(), t.poll(), "stamp-based tracking cannot see same-size same-mtime edits");
    }

    @Test
    void multiplePathsUntrackAndOrder() throws IOException {
        Path a = dir.resolve("a").toAbsolutePath();
        Path b = dir.resolve("b").toAbsolutePath();
        FileStampTracker t = new FileStampTracker();
        t.track(b);
        t.track(a);
        Files.writeString(a, "x");
        Files.writeString(b, "y");
        assertEquals(List.of(b, a), t.poll(), "tracking order");
        assertTrue(t.untrack(a));
        assertFalse(t.untrack(a));
        assertFalse(t.isTracked(a));
        Files.writeString(a, "xx");
        assertEquals(List.of(), t.poll());
        assertFalse(t.hasChanged(a), "untracked paths never report changes");
        assertEquals(1, t.trackedPaths().size());
    }
}
