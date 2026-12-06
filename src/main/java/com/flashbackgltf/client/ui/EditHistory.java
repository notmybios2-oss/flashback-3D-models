package com.flashbackgltf.client.ui;

import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.persistence.PropScope;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * Unified transaction-based undo / redo history of the glTF editor (pure Java). Every transaction is
 * one user action ("Move Prop", "Delete Keyframes", ...) holding the complete before / after state of
 * every prop it touched, so add / delete / duplicate / scope moves / per-replay hide and multi-prop
 * keyframe edits undo and redo in a single atomic step. A new forward transaction clears the redo
 * stack; at most {@link #MAX} transactions are kept (oldest dropped first).
 *
 * <p>One instance per Flashback scene (M9, keyed by the scene object in {@code EditorUiController}),
 * mirroring Flashback's per-{@code EditorScene} history: Ctrl+Z in one scene never undoes another
 * scene's edits.
 */
public final class EditHistory {

    public static final int MAX = 100;
    /** Sequence value reported when a stack is empty. */
    public static final long NONE = Long.MIN_VALUE;

    /**
     * Full editor-visible state of one prop id. {@code prop == null} means "does not exist".
     * {@code prop} is a private deep copy and must never be handed out for mutation.
     */
    public record PropState(PropDefinition prop, PropScope scope, String sceneName, boolean hiddenInReplay,
            boolean expanded, Integer trackColourOverride) {
        public static final PropState ABSENT = new PropState(null, PropScope.THIS_SCENE, null, false, false, null);

        public PropState {
            scope = scope == null ? (sceneName == null ? PropScope.THIS_SCENE : PropScope.WORLD_PRESET) : scope;
        }

        /** Legacy shape: {@code sceneName == null} = This Scene, otherwise a World Preset. */
        public PropState(PropDefinition prop, String sceneName, boolean hiddenInReplay, boolean expanded,
                Integer trackColourOverride) {
            this(prop, null, sceneName, hiddenInReplay, expanded, trackColourOverride);
        }

        public boolean exists() {
            return prop != null;
        }
    }

    /**
     * Non-prop part of a transaction (e.g. a deleted-scene trash entry consumed by a restore). Undo runs
     * it after the prop changes were reverted; redo runs it before they are re-applied.
     */
    public interface Effect {
        void undo();

        void redo();
    }

    /** Before / after state of one prop id inside a transaction. */
    public record PropChange(String id, PropState before, PropState after) {
        public PropChange {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(before, "before");
            Objects.requireNonNull(after, "after");
        }
    }

    /** One atomic, labelled step. {@code seq} comes from {@link HistorySeq}. */
    public record Transaction(long seq, String label, List<PropChange> changes, String selectionBefore,
            String selectionAfter, Effect effect) {
        public Transaction {
            Objects.requireNonNull(label, "label");
            changes = List.copyOf(changes);
        }

        public Transaction(long seq, String label, List<PropChange> changes, String selectionBefore,
                String selectionAfter) {
            this(seq, label, changes, selectionBefore, selectionAfter, null);
        }
    }

    private final Deque<Transaction> undo = new ArrayDeque<>();
    private final Deque<Transaction> redo = new ArrayDeque<>();
    /** {@link HistorySeq} stamp of the last undo performed on this history (0 = never). */
    private long lastUndoStamp;
    /** {@link HistorySeq} stamp of the last forward push (0 = never). */
    private long lastPushStamp;

    /** Pushes a forward transaction (clears redo). Empty transactions are ignored; returns it or null. */
    public Transaction push(Transaction t) {
        Objects.requireNonNull(t, "transaction");
        if (t.changes().isEmpty()) {
            return null;
        }
        undo.push(t);
        redo.clear();
        while (undo.size() > MAX) {
            undo.removeLast();
        }
        lastPushStamp = HistorySeq.next();
        return t;
    }

    public boolean canUndo() {
        return !undo.isEmpty();
    }

    public boolean canRedo() {
        return !redo.isEmpty();
    }

    public Transaction peekUndo() {
        return undo.peek();
    }

    public Transaction peekRedo() {
        return redo.peek();
    }

    public long peekUndoSeq() {
        Transaction t = undo.peek();
        return t == null ? NONE : t.seq();
    }

    public long peekRedoSeq() {
        Transaction t = redo.peek();
        return t == null ? NONE : t.seq();
    }

    /** Moves the newest transaction to the redo stack and returns it (null when empty). Caller applies "before". */
    public Transaction popUndo() {
        Transaction t = undo.poll();
        if (t != null) {
            redo.push(t);
            lastUndoStamp = HistorySeq.next();
        }
        return t;
    }

    /** Moves the newest undone transaction back to the undo stack (null when empty). Caller applies "after". */
    public Transaction popRedo() {
        Transaction t = redo.poll();
        if (t != null) {
            undo.push(t);
        }
        return t;
    }

    public void clearRedo() {
        redo.clear();
    }

    public void clear() {
        undo.clear();
        redo.clear();
    }

    public int undoSize() {
        return undo.size();
    }

    public int redoSize() {
        return redo.size();
    }

    public long lastUndoStamp() {
        return lastUndoStamp;
    }

    public long lastPushStamp() {
        return lastPushStamp;
    }
}
