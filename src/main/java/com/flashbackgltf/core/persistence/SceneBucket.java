package com.flashbackgltf.core.persistence;

import java.util.ArrayList;
import java.util.List;

/**
 * Props of one Flashback scene ({@code EditorState.scenes[index]}) inside {@code gltf_states/<uuid>.json}.
 * Flashback scenes have no stable id, so a bucket is matched by {@code (index, nameHint)} on load and
 * by object identity while the replay is open. Mutable POJO (de)serialized by {@link GltfJson}.
 */
public final class SceneBucket {
    /** Position of the Flashback scene in {@code EditorState.scenes}. */
    public int index;
    /** Last known Flashback scene name ("Scene 1"); never null after normalization. */
    public String nameHint = "";
    public List<PropDefinition> props = new ArrayList<>();
    /** World Preset prop ids hidden in this scene only. */
    public List<String> hiddenSharedPropIds = new ArrayList<>();

    public SceneBucket() {
    }

    public SceneBucket(int index, String nameHint) {
        this.index = index;
        this.nameHint = nameHint == null ? "" : nameHint;
    }

    /** True when the bucket holds nothing worth keeping (no props, no per-scene hides). */
    public boolean isEmpty() {
        return (props == null || props.isEmpty()) && (hiddenSharedPropIds == null || hiddenSharedPropIds.isEmpty());
    }

    @Override
    public String toString() {
        return "SceneBucket[" + index + " '" + nameHint + "', " + (props == null ? 0 : props.size()) + " props]";
    }
}
