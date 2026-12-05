package com.flashbackgltf.client.render;

import com.flashbackgltf.client.scene.RenderableProp;
import com.flashbackgltf.client.scene.RenderablePropSource;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfMaterial;
import com.flashbackgltf.core.asset.TextureRef;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Submits evaluated glTF props into a {@link SubmitNodeCollector} (render thread only).
 *
 * <p>Per pass: frustum-cull each prop by its world AABB (padded by {@value #SHADOW_FRUSTUM_PAD} blocks
 * in the shadow pass), skip degenerate scales, compute the camera-relative prop matrix in double,
 * then submit opaque / cutout primitives directly and every blended draw (BLEND primitives and the
 * emissive companion pass) back-to-front through {@code collector.order(rank)}.
 */
public final class GltfPropRenderer {

    public static final double SHADOW_FRUSTUM_PAD = 8.0;

    private record RenderTypeKey(PipelineKind kind, Identifier texture, int samplerBits) {
    }

    /** Pooled draws of one pass type; reset at the start of each submit of that pass. */
    private static final class DrawPool {
        private final List<GltfDraw> draws = new ArrayList<>();
        private int used;

        void reset() {
            used = 0;
        }

        GltfDraw next(VertexEmitter emitter) {
            if (used == draws.size()) {
                draws.add(new GltfDraw(emitter));
            }
            return draws.get(used++);
        }
    }

    /** Reusable world light sampler bound to the current level. */
    private static final class LevelLight implements PropLighting.WorldLightSampler {
        ClientLevel level;

        @Override
        public int sample(double x, double y, double z) {
            return LevelRenderer.getLightCoords(level, BlockPos.containing(x, y, z));
        }
    }

    private final RenderablePropSource source;
    private final GltfTextureCache textures;
    private final VertexEmitter emitter = new VertexEmitter();
    private final DrawPool mainPool = new DrawPool();
    private final DrawPool shadowPool = new DrawPool();
    private final List<GltfDraw> blended = new ArrayList<>();
    private final Map<RenderTypeKey, RenderType> renderTypes = new HashMap<>();
    private final Matrix4f propMatrix = new Matrix4f();
    private final double[] bounds = new double[6];
    private final LevelLight levelLight = new LevelLight();
    private int textureGeneration = Integer.MIN_VALUE;

    public GltfPropRenderer(RenderablePropSource source, GltfTextureCache textures) {
        this.source = source;
        this.textures = textures;
    }

    /** Main pass: called at TAIL of LevelRenderer.submitEntities. Camera/frustum from levelRenderState.cameraRenderState. */
    public void submitMainPass(PoseStack poseStack, LevelRenderState levelRenderState, SubmitNodeCollector collector) {
        var camera = levelRenderState.cameraRenderState;
        if (camera == null || camera.pos == null) {
            return;
        }
        Vec3 cam = camera.pos;
        submit(poseStack, collector, camera.cullFrustum, 0.0, cam.x, cam.y, cam.z, false, mainPool);
    }

    /**
     * Iris shadow pass: called at TAIL of ShadowRenderer.renderEntities. (camX, camY, camZ) = shadow camera world
     * position; only castShadow props, no emissive companion pass, frustum padded by 8 blocks.
     */
    public void submitShadowPass(PoseStack poseStack, Frustum frustum, double camX, double camY, double camZ,
            SubmitNodeCollector collector) {
        submit(poseStack, collector, frustum, SHADOW_FRUSTUM_PAD, camX, camY, camZ, true, shadowPool);
    }

    private void submit(PoseStack poseStack, SubmitNodeCollector collector, Frustum frustum, double pad,
            double camX, double camY, double camZ, boolean shadowPass, DrawPool pool) {
        if (!GltfPipelines.isBootstrapped()) {
            return;
        }
        List<RenderableProp> props = source.evaluateVisibleProps();
        if (props.isEmpty()) {
            return;
        }
        if (textureGeneration != textures.generation()) {
            renderTypes.clear();
            textureGeneration = textures.generation();
        }
        Minecraft mc = Minecraft.getInstance();
        levelLight.level = mc.level;
        PropLighting.WorldLightSampler light = mc.level == null ? null : levelLight;
        pool.reset();
        blended.clear();
        int overlay = OverlayTexture.NO_OVERLAY;

        for (int i = 0, n = props.size(); i < n; i++) {
            RenderableProp rp = props.get(i);
            PropDefinition prop = rp.prop();
            PosedInstance posed = rp.posed();
            if (shadowPass && !prop.castShadow) {
                continue;
            }
            if (VertexEmitter.degenerateScale(posed.worldScale())) {
                continue;
            }
            double[] b = posed.worldBounds(bounds);
            if (!(b[0] <= b[3]) || !(b[1] <= b[4]) || !(b[2] <= b[5])) {
                continue;
            }
            if (frustum != null && !frustum.isVisible(new AABB(b[0] - pad, b[1] - pad, b[2] - pad,
                    b[3] + pad, b[4] + pad, b[5] + pad))) {
                continue;
            }
            var wp = posed.worldPosition();
            int packedLight = PropLighting.lightFor(prop, wp.x, wp.y, wp.z, light);
            posed.worldMatrixRelativeTo(camX, camY, camZ, propMatrix);
            GltfAsset asset = rp.asset();
            float emissiveStrength = Float.isFinite(prop.emissiveStrength) ? prop.emissiveStrength : 0f;

            PosedPrimitive[] prims = posed.posedPrimitives();
            for (PosedPrimitive pp : prims) {
                GltfMaterial mat = MaterialClassifier.materialOf(asset, pp.materialIndex());
                PipelineKind kind = MaterialClassifier.baseKind(mat);
                boolean flip = VertexEmitter.flipWinding(posed.worldScale(),
                        pp.skinned() ? null : posed.nodeGlobalMatrices()[pp.nodeIndex()]);
                TextureRef baseRef = mat.baseColorTexture();
                int image = MaterialClassifier.imageIndex(asset, baseRef);
                Identifier tex = image < 0 ? textures.white()
                        : textures.texture(rp.assetKey(), asset, image, MaterialClassifier.bakedCutoff(mat));
                RenderType rt = renderType(kind, tex, SamplerChoice.of(baseRef == null ? null : baseRef.sampler(),
                        prop.textureFilter));
                float[] f = mat.baseColorFactor();
                GltfDraw d = pool.next(emitter).set(pp, rt, propMatrix, flip,
                        factor(f, 0), factor(f, 1), factor(f, 2), factor(f, 3), true, overlay, packedLight);
                if (kind.blended()) {
                    d.distanceSq = VertexEmitter.distanceSq(pp, propMatrix);
                    blended.add(d);
                } else {
                    collector.submitCustomGeometry(poseStack, rt, d);
                }

                if (!shadowPass && MaterialClassifier.isEmissive(mat, emissiveStrength)) {
                    TextureRef eRef = mat.emissiveTexture();
                    int eImage = MaterialClassifier.imageIndex(asset, eRef);
                    Identifier eTex = eImage < 0 ? textures.white()
                            : textures.texture(rp.assetKey(), asset, eImage, Float.NaN);
                    RenderType ert = renderType(PipelineKind.EMISSIVE, eTex,
                            SamplerChoice.of(eRef == null ? null : eRef.sampler(), prop.textureFilter));
                    float[] e = mat.emissiveFactor();
                    GltfDraw ed = pool.next(emitter).set(pp, ert, propMatrix, flip,
                            emissive(e, 0, emissiveStrength), emissive(e, 1, emissiveStrength),
                            emissive(e, 2, emissiveStrength), 1f, false, overlay, LightCoordsUtil.FULL_BRIGHT);
                    ed.distanceSq = kind.blended() ? d.distanceSq : VertexEmitter.distanceSq(pp, propMatrix);
                    blended.add(ed);
                }
            }
        }

        if (!blended.isEmpty()) {
            GltfDraw.sortFarToNear(blended);
            for (int i = 0, n = blended.size(); i < n; i++) {
                GltfDraw d = blended.get(i);
                collector.order(i + 1).submitCustomGeometry(poseStack, d.renderType, d);
            }
            blended.clear();
        }
    }

    private static float factor(float[] f, int i) {
        return f != null && f.length > i && Float.isFinite(f[i]) ? f[i] : 1f;
    }

    private static float emissive(float[] e, int i, float strength) {
        float v = e != null && e.length > i && Float.isFinite(e[i]) ? e[i] * strength : 0f;
        return Math.max(0f, Math.min(1f, v));
    }

    private RenderType renderType(PipelineKind kind, Identifier texture, SamplerChoice sampler) {
        RenderTypeKey key = new RenderTypeKey(kind, texture, sampler.bits());
        RenderType rt = renderTypes.get(key);
        if (rt == null) {
            rt = createRenderType(kind, texture, sampler);
            renderTypes.put(key, rt);
        }
        return rt;
    }

    private static RenderType createRenderType(PipelineKind kind, Identifier texture, SamplerChoice sampler) {
        FilterMode filter = sampler.nearest() ? FilterMode.NEAREST : FilterMode.LINEAR;
        AddressMode wrapS = sampler.clampS() ? AddressMode.CLAMP_TO_EDGE : AddressMode.REPEAT;
        AddressMode wrapT = sampler.clampT() ? AddressMode.CLAMP_TO_EDGE : AddressMode.REPEAT;
        RenderSetup.RenderSetupBuilder setup = RenderSetup.builder(GltfPipelines.get(kind))
                .withTexture("Sampler0", texture,
                        () -> RenderSystem.getSamplerCache().getSampler(wrapS, wrapT, filter, filter, false))
                .useLightmap()
                .useOverlay();
        if (kind.blended()) {
            setup.sortOnUpload();
        }
        return RenderType.create(GltfPipelines.NAMESPACE + "_" + kind.path() + "_" + texture.getPath()
                + "_s" + sampler.bits(), setup.createRenderSetup());
    }
}
