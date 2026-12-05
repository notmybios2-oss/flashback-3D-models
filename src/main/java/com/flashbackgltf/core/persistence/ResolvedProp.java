package com.flashbackgltf.core.persistence;

import java.util.Objects;

/**
 * A prop that is active in a replay after merging linked scenes with per-replay props.
 *
 * @param prop      the (shared, mutable) definition; not copied
 * @param scope     where the prop comes from
 * @param sceneName source scene for {@link Scope#SHARED}, {@code null} for {@link Scope#REPLAY}
 */
public record ResolvedProp(PropDefinition prop, Scope scope, String sceneName) {

    public enum Scope { SHARED, REPLAY }

    public ResolvedProp {
        Objects.requireNonNull(prop, "prop");
        Objects.requireNonNull(scope, "scope");
        if (scope == Scope.REPLAY && sceneName != null) {
            throw new IllegalArgumentException("REPLAY props have no sceneName");
        }
        if (scope == Scope.SHARED && sceneName == null) {
            throw new IllegalArgumentException("SHARED props need a sceneName");
        }
    }
}
