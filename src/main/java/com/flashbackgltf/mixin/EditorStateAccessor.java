package com.flashbackgltf.mixin;

import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Lock-free read access to {@code EditorState.scenes} (private final). {@code EditorState.getScenes(long)}
 * needs a {@code StampedLock} stamp and {@code acquireRead()} is NOT reentrant: calling it while
 * {@code TimelineWindow} holds the write stamp would deadlock the client. Only read on the render thread.
 */
@Mixin(value = EditorState.class, remap = false)
public interface EditorStateAccessor {

    @Accessor("scenes")
    List<EditorScene> flashbackGltf$getScenes();
}
