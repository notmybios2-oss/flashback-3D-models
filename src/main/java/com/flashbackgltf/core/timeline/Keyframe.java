package com.flashbackgltf.core.timeline;

/** Generic key; {@code interpolation} governs the segment from this key to the next one. */
public record Keyframe<T>(double tick, T value, InterpolationMode interpolation) {
}
