package com.flashbackgltf.mixin;

import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read access to {@code EditorScene.history} (private final) for undo / redo recency arbitration. */
@Mixin(value = EditorScene.class, remap = false)
public interface EditorSceneAccessor {

    @Accessor("history")
    EditorSceneHistory flashbackGltf$history();
}
