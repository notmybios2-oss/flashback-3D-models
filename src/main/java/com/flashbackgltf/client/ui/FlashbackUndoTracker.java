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
 *
 * <p>M9: Flashback keeps one history per {@code EditorScene}, and so does the glTF editor. Recency
 * stamps are therefore also kept per scene object ({@link #recordFlashbackEdit(Object, Object, long)}):
 * a Flashback edit in Scene 2 never makes Scene 1's glTF redo stale. Events recorded without a scene
 * (legacy overloads) apply to every scene.
 */
public final class FlashbackUndoTracker {

    /** Which history handles an undo / redo key press. */
    public enum Side { GLTF, FLASHBACK, NONE }

    /** Flashback history entry (a value record) -> {@link HistorySeq} stamp of its push. */
    private static final Map<Object, Long> ENTRY_SEQ = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile long lastFlashbackSeq;
    private static volatile long lastFlashbackUndoStamp;
    /** Unscoped events (no scene known): apply to every scene. */
    private static volatile long unscopedSeq;
    private static volatile long unscopedUndoStamp;
    /** {@code EditorScene} (identity: it does not override equals) -&gt; last push / undo stamp. */
    private static final Map<Object, Long> SCENE_SEQ = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Long> SCENE_UNDO = Collections.synchronizedMap(new WeakHashMap<>());

    private FlashbackUndoTracker() {
    }

    /** {@code EditorScene.push} TAIL in {@code scene}: a new native Flashback edit happened there. */
    public static void recordFlashbackEdit(Object scene, Object entry, long seq) {
        lastFlashbackSeq = seq;
        if (entry != null) {
            ENTRY_SEQ.put(entry, seq);
        }
        if (scene != null) {
            SCENE_SEQ.put(scene, seq);
        } else {
            unscopedSeq = seq;
        }
    }

    /** Edit of an unknown scene (applies to every scene). */
    public static void recordFlashbackEdit(Object entry, long seq) {
        recordFlashbackEdit(null, entry, seq);
    }

    /** Legacy overload without an entry (recency only). */
    public static void recordFlashbackEdit(long seq) {
        recordFlashbackEdit(null, null, seq);
    }

    /** A native Flashback undo ran in {@code scene} (stamped with {@link HistorySeq#next()}). */
    public static void recordFlashbackUndo(Object scene, long stamp) {
        lastFlashbackUndoStamp = stamp;
        if (scene != null) {
            SCENE_UNDO.put(scene, stamp);
        } else {
            unscopedUndoStamp = stamp;
        }
    }

    /** Undo of an unknown scene (applies to every scene). */
    public static void recordFlashbackUndo(long stamp) {
        recordFlashbackUndo(null, stamp);
    }

    /** Last Flashback push stamp relevant to {@code scene} (its own pushes and unscoped ones). */
    public static long lastFlashbackSeq(Object scene) {
        Long s = scene == null ? null : SCENE_SEQ.get(scene);
        return Math.max(s == null ? 0L : s, scene == null ? lastFlashbackSeq : unscopedSeq);
    }

    /** Last Flashback undo stamp relevant to {@code scene} (0 = none observed). */
    public static long lastFlashbackUndoStamp(Object scene) {
        Long s = scene == null ? null : SCENE_UNDO.get(scene);
        return Math.max(s == null ? 0L : s, scene == null ? lastFlashbackUndoStamp : unscopedUndoStamp);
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
        SCENE_SEQ.clear();
        SCENE_UNDO.clear();
        lastFlashbackSeq = 0L;
        lastFlashbackUndoStamp = 0L;
        unscopedSeq = 0L;
        unscopedUndoStamp = 0L;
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

    /** glTF redo is stale when Flashback pushed a forward edit (any scene) after our last undo. */
    public static boolean gltfRedoStale(EditHistory h) {
        return gltfRedoStale(h, null);
    }

    /** Per-scene form: only Flashback edits of {@code scene} (or unscoped ones) invalidate the redo. */
    public static boolean gltfRedoStale(EditHistory h, Object scene) {
        return h.canRedo() && lastFlashbackSeq(scene) > h.lastUndoStamp();
    }

    /** Flashback redo is stale when the glTF history pushed a forward edit after Flashback's last undo. */
    public static boolean flashbackRedoStale(EditHistory h) {
        return flashbackRedoStale(h, null);
    }

    /** Per-scene form: {@code h} is that scene's glTF history, compared with that scene's last native undo. */
    public static boolean flashbackRedoStale(EditHistory h, Object scene) {
        long undo = lastFlashbackUndoStamp(scene);
        // 0 = no Flashback undo observed (hook absent / never undone): never suppress native redo
        return undo != 0L && h.lastPushStamp() > undo;
    }
}
