package com.flashbackgltf.mixin;

import com.moulberry.flashback.state.EditorSceneHistory;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Read access to Flashback's undo stack ({@code m6-audit-facts.md} 1.1, javap-verified): {@code entries}
 * with a cursor {@code position}; entries {@code [0, position)} are undoable, {@code [position, size)} redoable.
 */
@Mixin(value = EditorSceneHistory.class, remap = false)
public interface EditorSceneHistoryAccessor {

    @Accessor("entries")
    List<EditorSceneHistoryEntry> flashbackGltf$entries();

    @Accessor("position")
    int flashbackGltf$position();
}
