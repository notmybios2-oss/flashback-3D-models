package com.flashbackgltf.core.persistence;

import java.util.Objects;

/**
 * A prop that is active in a replay scene after merging World Presets, replay-wide props and the
 * active scene's props.
 *
 * @param prop      the (shared, mutable) definition; not copied
 * @param scope     where the prop comes from (routes UI badges and mutations to the backing list)
 * @param sceneName World Preset name for {@link PropScope#WORLD_PRESET}, {@code null} otherwise
 */
public record ResolvedProp(PropDefinition prop, PropScope scope, String sceneName) {

    public ResolvedProp {
        Objects.requireNonNull(prop, "prop");
        Objects.requireNonNull(scope, "scope");
        if (scope != PropScope.WORLD_PRESET && sceneName != null) {
            throw new IllegalArgumentException(scope + " props have no preset name");
        }
        if (scope == PropScope.WORLD_PRESET && sceneName == null) {
            throw new IllegalArgumentException("WORLD_PRESET props need a preset name");
        }
    }
}
