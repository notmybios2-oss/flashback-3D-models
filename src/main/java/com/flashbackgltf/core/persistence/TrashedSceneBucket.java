package com.flashbackgltf.core.persistence;

import java.util.ArrayList;
import java.util.List;

/**
 * Props of a Flashback scene that was deleted ("Delete forever") while it still held glTF props.
 * Kept in {@link ReplayGltfState#trashedSceneBuckets} (at most {@link SceneBuckets#MAX_TRASHED}) so
 * "Restore Deleted Scene Props" can bring them back.
 */
public final class TrashedSceneBucket {
    public String nameHint = "";
    /** Deletion time (epoch ms) supplied by the client; informational only. */
    public long deletedAtEpochMs;
    public List<PropDefinition> props = new ArrayList<>();
    public List<String> hiddenSharedPropIds = new ArrayList<>();

    public TrashedSceneBucket() {
    }

    public TrashedSceneBucket(String nameHint, long deletedAtEpochMs, List<PropDefinition> props,
            List<String> hiddenSharedPropIds) {
        this.nameHint = nameHint == null ? "" : nameHint;
        this.deletedAtEpochMs = deletedAtEpochMs;
        this.props = props == null ? new ArrayList<>() : new ArrayList<>(props);
        this.hiddenSharedPropIds = hiddenSharedPropIds == null ? new ArrayList<>() : new ArrayList<>(hiddenSharedPropIds);
    }
}
