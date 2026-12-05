package com.flashbackgltf.client.ui;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Process-wide monotonic sequence shared by glTF {@link EditHistory} transactions and Flashback's
 * native {@code EditorScene} history pushes ({@link FlashbackUndoTracker}). Comparing two stamps tells
 * which edit happened last, so Ctrl+Z / Ctrl+Y can be routed to the most recent history.
 */
public final class HistorySeq {

    private static final AtomicLong SEQ = new AtomicLong();

    private HistorySeq() {
    }

    /** Next stamp (strictly greater than every stamp handed out before). */
    public static long next() {
        return SEQ.incrementAndGet();
    }

    /** Last stamp handed out (0 before the first call). */
    public static long current() {
        return SEQ.get();
    }
}
