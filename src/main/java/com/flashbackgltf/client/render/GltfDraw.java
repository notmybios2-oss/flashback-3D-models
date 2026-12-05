package com.flashbackgltf.client.render;

import com.flashbackgltf.client.FlashbackGltfClient;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import java.util.Comparator;
import java.util.List;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * One deferred primitive draw. Pooled per pass by {@link GltfPropRenderer}: the feature dispatcher
 * calls {@link #render} after the submit phase of the same pass, so the object (and the posed arrays
 * it references) stay valid until the pass is flushed.
 */
final class GltfDraw implements SubmitNodeCollector.CustomGeometryRenderer {

    private static volatile boolean renderFailureLogged;

    /** Back-to-front: larger camera distance first (stable for equal distances). */
    static final Comparator<GltfDraw> FAR_TO_NEAR = (x, y) -> Double.compare(y.distanceSq, x.distanceSq);

    /** Sorts blended draws back-to-front; rank {@code i + 1} is then passed to {@code collector.order}. */
    static void sortFarToNear(List<GltfDraw> draws) {
        draws.sort(FAR_TO_NEAR);
    }

    private final VertexEmitter emitter;
    final Matrix4f propMatrix = new Matrix4f();
    PosedPrimitive primitive;
    RenderType renderType;
    boolean flip;
    float r;
    float g;
    float b;
    float a;
    boolean vertexColors;
    int overlay;
    int light;
    double distanceSq;

    GltfDraw(VertexEmitter emitter) {
        this.emitter = emitter;
    }

    GltfDraw set(PosedPrimitive primitive, RenderType renderType, Matrix4fc propMatrix, boolean flip,
            float r, float g, float b, float a, boolean vertexColors, int overlay, int light) {
        this.primitive = primitive;
        this.renderType = renderType;
        this.propMatrix.set(propMatrix);
        this.flip = flip;
        this.r = r;
        this.g = g;
        this.b = b;
        this.a = a;
        this.vertexColors = vertexColors;
        this.overlay = overlay;
        this.light = light;
        this.distanceSq = 0.0;
        return this;
    }

    @Override
    public void render(PoseStack.Pose pose, VertexConsumer consumer) {
        try {
            emitter.emit(pose.pose(), pose.normal(), propMatrix, primitive, flip, r, g, b, a, vertexColors,
                    overlay, light, consumer);
        } catch (RuntimeException e) {
            if (!renderFailureLogged) {
                renderFailureLogged = true;
                FlashbackGltfClient.LOGGER.error("glTF primitive emit failed (further failures suppressed)", e);
            }
        }
    }
}
