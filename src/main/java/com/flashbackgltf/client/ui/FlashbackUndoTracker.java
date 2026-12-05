package com.flashbackgltf.client.ui;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Recency bookkeeping for Flashback's native {@code EditorScene} history (fed by
 * {@code MixinEditorScene}) and the pure arbitration rules that route Ctrl+Z / Ctrl+Y either to the
 * glTF {@link EditHistory} or to Flashback. Both histories behave like one linear stack: undo picks the
 * most recent edit, redo the oldest undone one, and a forward edit on one side invalidates the redo of
 * the other side.
 */
public final class FlashbackUndoTracker {

    /** Which history handles an undo / redo key press. */
    public enum Side { GLTF, FLASHBACK, NONE }

    /** Flashback history entry (a value record) -> {@link HistorySeq} stamp of its push. */
    private static final Map<Object, Long> ENTRY_SEQ = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile long lastFlashbackSeq;
    private static volatile long lastFlashbackUndoStamp;

    private FlashbackUndoTracker() {
    }

    /** {@code EditorScene.push} TAIL: a new native Flashback edit happened. */
    public static void recordFlashbackEdit(Object entry, long seq) {
        lastFlashbackSeq = seq;
        if (entry != null) {
            ENTRY_SEQ.put(entry, seq);
        }
    }

    /** Legacy overload without an entry (recency only). */
    public static void recordFlashbackEdit(long seq) {
        recordFlashbackEdit(null, seq);
    }

    /** A native Flashback undo ran (stamped with {@link HistorySeq#next()}). */
    public static void recordFlashbackUndo(long stamp) {
        lastFlashbackUndoStamp = stamp;
    }

    public static long lastFlashbackSeq() {
        return lastFlashbackSeq;
    }

    public static long lastFlashbackUndoStamp() {
        return lastFlashbackUndoStamp;
    }

    /** Push stamp of a Flashback history entry; 0 (= older than any glTF edit) when unknown. */
    public static long seqOf(Object entry) {
        Long s = entry == null ? null : ENTRY_SEQ.get(entry);
        return s == null ? 0L : s;
    }

    /** Test hook. */
    static void reset() {
        ENTRY_SEQ.clear();
        lastFlashbackSeq = 0L;
        lastFlashbackUndoStamp = 0L;
    }

    /**
     * Undo routing: the side whose next undoable edit is the most recent. A side with nothing to undo
     * never wins; NONE when neither can undo.
     */
    public static Side chooseUndo(boolean gltfCan, long gltfSeq, boolean flashbackCan, long flashbackSeq) {
        if (gltfCan && (!flashbackCan || gltfSeq > flashbackSeq)) {
            return Side.GLTF;
        }
        return flashbackCan ? Side.FLASHBACK : Side.NONE;
    }

    /**
     * Redo routing: the side whose next redoable edit is the OLDEST (it was undone last). A side whose
     * redo is stale (the other side made a forward edit after that side's last undo) is ignored.
     */
    public static Side chooseRedo(boolean gltfCan, long gltfSeq, boolean gltfStale, boolean flashbackCan,
            long flashbackSeq, boolean flashbackStale) {
        boolean g = gltfCan && !gltfStale;
        boolean f = flashbackCan && !flashbackStale;
        if (g && (!f || gltfSeq < flashbackSeq)) {
            return Side.GLTF;
        }
        return f ? Side.FLASHBACK : Side.NONE;
    }

    /** glTF redo is stale when Flashback pushed a forward edit after our last undo. */
    public static boolean gltfRedoStale(EditHistory h) {
        return h.canRedo() && lastFlashbackSeq > h.lastUndoStamp();
    }

    /** Flashback redo is stale when the glTF history pushed a forward edit after Flashback's last undo. */
    public static boolean flashbackRedoStale(EditHistory h) {
        // 0 = no Flashback undo observed (hook absent / never undone): never suppress native redo
        return lastFlashbackUndoStamp != 0L && h.lastPushStamp() > lastFlashbackUndoStamp;
    }
}
