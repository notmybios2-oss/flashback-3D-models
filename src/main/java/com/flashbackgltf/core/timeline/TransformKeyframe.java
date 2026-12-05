package com.flashbackgltf.core.timeline;

import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Prop transform key at a replay tick (20 ticks/second). {@code interpolation} governs the segment
 * from this key to the next one.
 */
public record TransformKeyframe(double tick, Vector3d position, Quaternionf rotation, Vector3f scale,
        InterpolationMode interpolation) {
}
