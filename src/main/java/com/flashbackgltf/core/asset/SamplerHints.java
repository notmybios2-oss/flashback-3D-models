package com.flashbackgltf.core.asset;

/**
 * glTF sampler values (GL enums). Defaults follow the spec: wrap 10497 (REPEAT); filters 0 = unspecified.
 */
public record SamplerHints(int magFilter, int minFilter, int wrapS, int wrapT) {
    public static final int REPEAT = 10497;
    public static final int CLAMP_TO_EDGE = 33071;
    public static final int MIRRORED_REPEAT = 33648;
    public static final int NEAREST = 9728;
    public static final int LINEAR = 9729;
    public static final SamplerHints DEFAULT = new SamplerHints(0, 0, REPEAT, REPEAT);
}
