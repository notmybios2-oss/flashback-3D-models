package com.flashbackgltf.client.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.client.ui.EditHistory.PropChange;
import com.flashbackgltf.client.ui.EditHistory.PropState;
import com.flashbackgltf.client.ui.EditHistory.Transaction;
import com.flashbackgltf.client.ui.FlashbackUndoTracker.Side;
import com.flashbackgltf.core.persistence.PropDefinition;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class EditHistoryTest {

    @AfterEach
    void resetTracker() {
        FlashbackUndoTracker.reset();
    }

    private static Transaction tx(String label) {
        PropDefinition p = new PropDefinition();
        p.id = "a";
        PropState after = new PropState(p, null, false, false, null);
        return new Transaction(HistorySeq.next(), label, List.of(new PropChange("a", PropState.ABSENT, after)), null, "a");
    }

    @Test
    void undoRedoMoveTransactionsBetweenStacksAndNewEditsClearRedo() {
        EditHistory h = new EditHistory();
        assertFalse(h.canUndo());
        assertEquals(EditHistory.NONE, h.peekUndoSeq());
        Transaction a = h.push(tx("Add Prop"));
        Transaction b = h.push(tx("Move Prop"));
        assertEquals(2, h.undoSize());
        assertTrue(a.seq() < b.seq(), "monotonic shared sequence");
        assertEquals(b.seq(), h.peekUndoSeq());

        assertSame(b, h.popUndo());
        assertTrue(h.canRedo());
        assertEquals("Move Prop", h.peekRedo().label());
        assertEquals(b.seq(), h.peekRedoSeq());
        assertSame(b, h.popRedo(), "redo keeps the original transaction and seq");
        assertEquals(2, h.undoSize());

        h.popUndo();
        h.push(tx("Delete Prop"));
        assertFalse(h.canRedo(), "a new forward transaction clears redo");
        assertNull(h.popRedo());
    }

    @Test
    void emptyTransactionsAreIgnoredAndTheStackIsBounded() {
        EditHistory h = new EditHistory();
        assertNull(h.push(new Transaction(HistorySeq.next(), "noop", List.of(), null, null)));
        assertEquals(0, h.undoSize());
        for (int i = 0; i < EditHistory.MAX + 7; i++) {
            h.push(tx("Edit " + i));
        }
        assertEquals(EditHistory.MAX, h.undoSize());
        assertEquals("Edit " + (EditHistory.MAX + 6), h.peekUndo().label(), "oldest dropped first");
        h.clear();
        assertFalse(h.canUndo());
    }

    @Test
    void undoRoutesToTheMostRecentHistory() {
        assertEquals(Side.GLTF, FlashbackUndoTracker.chooseUndo(true, 10, true, 5));
        assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseUndo(true, 5, true, 10));
        assertEquals(Side.GLTF, FlashbackUndoTracker.chooseUndo(true, 5, false, EditHistory.NONE),
                "empty Flashback stack falls back to glTF");
        assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseUndo(false, EditHistory.NONE, true, 0),
                "empty glTF stack falls back to Flashback (unknown entries are stamp 0)");
        assertEquals(Side.NONE, FlashbackUndoTracker.chooseUndo(false, EditHistory.NONE, false, EditHistory.NONE));
    }

    @Test
    void redoRoutesToTheOldestUndoneStepAndIgnoresStaleSides() {
        assertEquals(Side.GLTF, FlashbackUndoTracker.chooseRedo(true, 5, false, true, 10, false));
        assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseRedo(true, 10, false, true, 5, false));
        assertEquals(Side.FLASHBACK, FlashbackUndoTracker.chooseRedo(true, 5, true, true, 10, false), "stale glTF redo");
        assertEquals(Side.GLTF, FlashbackUndoTracker.chooseRedo(true, 10, false, true, 5, true), "stale Flashback redo");
        assertEquals(Side.NONE, FlashbackUndoTracker.chooseRedo(false, EditHistory.NONE, false, true, 5, true));
    }

    @Test
    void trackerStampsFlashbackEntriesAndDetectsStaleRedo() {
        EditHistory h = new EditHistory();
        Object entry = new Object();
        assertEquals(0L, FlashbackUndoTracker.seqOf(entry), "unknown entries are older than any glTF edit");
        long s = HistorySeq.next();
        FlashbackUndoTracker.recordFlashbackEdit(entry, s);
        assertEquals(s, FlashbackUndoTracker.seqOf(entry));
        assertEquals(s, FlashbackUndoTracker.lastFlashbackSeq());

        h.push(tx("Add Prop"));
        h.popUndo(); // glTF undo after the Flashback edit
        assertFalse(FlashbackUndoTracker.gltfRedoStale(h));
        FlashbackUndoTracker.recordFlashbackEdit(new Object(), HistorySeq.next());
        assertTrue(FlashbackUndoTracker.gltfRedoStale(h), "a newer Flashback edit invalidates our redo");

        assertFalse(FlashbackUndoTracker.flashbackRedoStale(h), "no Flashback undo observed yet: never suppress");
        FlashbackUndoTracker.recordFlashbackUndo(HistorySeq.next());
        assertFalse(FlashbackUndoTracker.flashbackRedoStale(h));
        h.push(tx("Move Prop"));
        assertTrue(FlashbackUndoTracker.flashbackRedoStale(h), "a newer glTF edit invalidates Flashback's redo");
    }
}
