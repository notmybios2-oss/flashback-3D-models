package com.flashbackgltf.client.render;

/**
 * The custom {@code Mode.TRIANGLES} pipelines registered by {@link GltfPipelines}. Each maps to one
 * Iris shader program source ({@link #irisSource}) so main and shadow passes get a valid shader.
 */
public enum PipelineKind {
    /** OPAQUE, single-sided (back-face cull). */
    SOLID("gltf_solid", IrisSource.SOLID, false),
    /** OPAQUE, double-sided. */
    SOLID_DOUBLE_SIDED("gltf_solid_double_sided", IrisSource.SOLID, false),
    /** MASK, double-sided ({@code ALPHA_CUTOUT 0.1}). */
    CUTOUT("gltf_cutout", IrisSource.CUTOUT, false),
    /** MASK, single-sided. */
    CUTOUT_CULL("gltf_cutout_cull", IrisSource.CUTOUT, false),
    /** BLEND, double-sided (translucent blend, sorted on upload). */
    TRANSLUCENT("gltf_translucent", IrisSource.TRANSLUCENT, true),
    /** BLEND, single-sided. */
    TRANSLUCENT_CULL("gltf_translucent_cull", IrisSource.TRANSLUCENT, true),
    /** Emissive companion pass: additive, full-bright, no depth write. */
    EMISSIVE("gltf_emissive", IrisSource.TRANSLUCENT, true);

    /** Vanilla entity pipeline whose Iris shader mapping is copied. */
    public enum IrisSource { SOLID, CUTOUT, TRANSLUCENT }

    private final String path;
    private final IrisSource irisSource;
    private final boolean blended;

    PipelineKind(String path, IrisSource irisSource, boolean blended) {
        this.path = path;
        this.irisSource = irisSource;
        this.blended = blended;
    }

    /** Identifier path below {@code flashback_gltf:pipeline/}. */
    public String path() {
        return path;
    }

    public IrisSource irisSource() {
        return irisSource;
    }

    /** True if the pipeline blends (routed to the translucent feature pass, submitted back-to-front). */
    public boolean blended() {
        return blended;
    }
}
