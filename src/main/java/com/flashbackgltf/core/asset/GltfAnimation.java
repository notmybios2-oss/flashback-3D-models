package com.flashbackgltf.core.asset;

import java.util.List;

/** Embedded clip. Only translation/rotation/scale channels are kept (morph "weights" are ignored). */
public record GltfAnimation(String name, float durationSeconds, List<Channel> channels) {

    public enum Path { TRANSLATION, ROTATION, SCALE }

    public enum Interpolation { STEP, LINEAR, CUBICSPLINE }

    /**
     * @param input      keyframe times in seconds, ascending
     * @param output     packed values; for CUBICSPLINE each key stores (inTangent, value, outTangent)
     * @param components 3 for translation/scale, 4 for rotation (xyzw)
     */
    public record Sampler(Interpolation interpolation, float[] input, float[] output, int components) {
    }

    public record Channel(int node, Path path, Sampler sampler) {
    }
}
