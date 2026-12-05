package com.flashbackgltf.core.timeline;

import java.util.List;

/**
 * Ordered list of keys. For node rotation tracks T = org.joml.Vector3f holding Euler degrees XYZ.
 * Evaluation lives in the timeline track (e.g. TrackEvaluator); keep this a plain data holder.
 */
public record KeyframeTrack<T>(List<Keyframe<T>> keyframes) {
}
