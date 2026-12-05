package com.flashbackgltf.core.runtime;

import com.flashbackgltf.core.asset.GltfAnimation;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfMesh;
import com.flashbackgltf.core.asset.GltfNode;
import com.flashbackgltf.core.asset.GltfPrimitive;
import com.flashbackgltf.core.asset.GltfSkin;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.PlayMode;
import com.flashbackgltf.core.timeline.TrackEvaluator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Deterministic pose evaluator for one {@link GltfAsset}. Immutable after construction and safe to
 * share between props / threads; all mutable state lives in the {@link PosedInstance} passed in.
 *
 * <p>{@link #evaluate(PropDefinition, double, PosedInstance)} is a pure function of
 * (asset, prop, replayTick): evaluating ticks in any order gives bit-identical results, and it
 * performs no heap allocation in steady state. Pipeline:
 * <ol>
 *   <li>visibility = visible && (start == null || tick >= start) && (end == null || tick <= end)</li>
 *   <li>world transform from {@code transformKeyframes} (if non-empty) else the prop base TRS</li>
 *   <li>node locals reset to rest TRS; active clip applied (clipName looked up by name; a null
 *       clipName with a non-NONE play mode uses the first animation; an unknown name applies no
 *       clip); then additive Euler overrides from {@code nodeRotationTracks} matched by node name:
 *       {@code localRot = restOrAnimatedRot * qXYZ(deg)} where {@code qXYZ = qX * qY * qZ}
 *       (JOML {@code rotationXYZ}); every node with that name is affected</li>
 *   <li>local matrix = exact {@code restMatrix} for matrix-authored nodes that are neither animated
 *       nor overridden this frame, else translationRotateScale; globals composed parent-first</li>
 *   <li>CPU skinning / rigid transform of every primitive into model root space</li>
 *   <li>model bounds of posed vertices and world bounds of the 8 transformed corners</li>
 * </ol>
 */
public final class PoseEvaluator {

    private final GltfAsset asset;
    private final GltfNode[] nodes;
    private final int[] parents;
    private final int[] topoOrder;
    private final GltfAnimation[] animations;
    private final GltfSkin[] skins;
    private final int[] skinJointCounts;
    private final boolean[] skinUsed;
    /** Per binding: node, mesh, primitive index, skin index (-1 = rigid). */
    private final int[] bindNode;
    private final int[] bindMesh;
    private final int[] bindPrim;
    private final int[] bindSkin;
    private final GltfPrimitive[] bindSource;

    public PoseEvaluator(GltfAsset asset) {
        this.asset = asset;
        List<GltfNode> nodeList = asset.nodes() == null ? List.of() : asset.nodes();
        int n = nodeList.size();
        this.nodes = nodeList.toArray(new GltfNode[0]);
        this.parents = new int[n];
        for (int i = 0; i < n; i++) {
            int p = nodes[i].parent();
            parents[i] = p >= 0 && p < n && p != i ? p : -1;
        }
        this.topoOrder = computeTopologicalOrder(parents);
        this.animations = asset.animations() == null ? new GltfAnimation[0]
                : asset.animations().toArray(new GltfAnimation[0]);
        this.skins = asset.skins() == null ? new GltfSkin[0] : asset.skins().toArray(new GltfSkin[0]);
        this.skinJointCounts = new int[skins.length];
        for (int s = 0; s < skins.length; s++) {
            skinJointCounts[s] = skins[s].joints() == null ? 0 : skins[s].joints().length;
        }
        this.skinUsed = new boolean[skins.length];

        boolean[] reachable = computeReachable(asset, nodes, parents);
        List<GltfMesh> meshes = asset.meshes() == null ? List.of() : asset.meshes();
        List<int[]> binds = new ArrayList<>();
        List<GltfPrimitive> sources = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            GltfNode node = nodes[i];
            if (!reachable[i] || node.mesh() < 0 || node.mesh() >= meshes.size()) continue;
            List<GltfPrimitive> prims = meshes.get(node.mesh()).primitives();
            if (prims == null) continue;
            for (int p = 0; p < prims.size(); p++) {
                GltfPrimitive prim = prims.get(p);
                if (prim == null || prim.positions() == null) continue;
                int skin = -1;
                if (node.skin() >= 0 && node.skin() < skins.length && prim.isSkinned()
                        && skins[node.skin()].joints() != null) {
                    skin = node.skin();
                    skinUsed[skin] = true;
                }
                binds.add(new int[] {i, node.mesh(), p, skin});
                sources.add(prim);
            }
        }
        int b = binds.size();
        bindNode = new int[b];
        bindMesh = new int[b];
        bindPrim = new int[b];
        bindSkin = new int[b];
        bindSource = sources.toArray(new GltfPrimitive[0]);
        for (int k = 0; k < b; k++) {
            int[] e = binds.get(k);
            bindNode[k] = e[0];
            bindMesh[k] = e[1];
            bindPrim[k] = e[2];
            bindSkin[k] = e[3];
        }
    }

    public GltfAsset asset() { return asset; }

    /** Node indices in parent-before-child order. Returned array is a copy. */
    public int[] topologicalOrder() { return topoOrder.clone(); }

    /** Creates a reusable instance sized for this asset (the only allocating call). */
    public PosedInstance newInstance() {
        PosedPrimitive[] prims = new PosedPrimitive[bindSource.length];
        for (int k = 0; k < prims.length; k++) {
            prims[k] = new PosedPrimitive(bindSource[k], bindNode[k], bindMesh[k], bindPrim[k], bindSkin[k]);
        }
        return new PosedInstance(this, nodes.length, skinJointCounts, prims);
    }

    /**
     * Resolves the clip for a prop: -1 when playMode is NONE/null, when there are no animations, or
     * when clipName is not found; the first animation when clipName is null.
     */
    public int resolveClipIndex(PropDefinition prop) {
        if (prop.playMode == null || prop.playMode == PlayMode.NONE || animations.length == 0) {
            return -1;
        }
        String name = prop.clipName;
        if (name == null) {
            return 0;
        }
        for (int i = 0; i < animations.length; i++) {
            if (name.equals(animations[i].name())) return i;
        }
        return -1;
    }

    /** Evaluates {@code prop} at {@code replayTick} into {@code out}. Allocation-free. */
    public void evaluate(PropDefinition prop, double replayTick, PosedInstance out) {
        if (out.owner != this) {
            throw new IllegalArgumentException("PosedInstance was created by a different PoseEvaluator");
        }
        out.tick = replayTick;
        out.invalidateBoundsCache();

        // 1. visibility
        boolean vis = prop.visible;
        Double start = prop.visibleStartTick;
        Double end = prop.visibleEndTick;
        if (start != null && !(replayTick >= start.doubleValue())) vis = false;
        if (end != null && !(replayTick <= end.doubleValue())) vis = false;
        if (vis && !TrackEvaluator.evaluateStepBoolean(prop.visibilityKeyframes, replayTick, true)) vis = false;
        out.visible = vis;

        // 2. world transform
        if (!TrackEvaluator.evaluateTransform(prop.transformKeyframes, replayTick,
                out.worldPosition, out.worldRotation, out.worldScale)) {
            if (prop.position != null) out.worldPosition.set(prop.position); else out.worldPosition.zero();
            if (prop.rotation != null) out.worldRotation.set(prop.rotation); else out.worldRotation.identity();
            if (prop.scale != null) out.worldScale.set(prop.scale); else out.worldScale.set(1f, 1f, 1f);
        }
        normalizeRotation(out.worldRotation);

        // 3. local poses
        int n = nodes.length;
        for (int i = 0; i < n; i++) {
            GltfNode node = nodes[i];
            if (node.translation() != null) out.localT[i].set(node.translation()); else out.localT[i].zero();
            if (node.rotation() != null) out.localR[i].set(node.rotation()); else out.localR[i].identity();
            if (node.scale() != null) out.localS[i].set(node.scale()); else out.localS[i].set(1f, 1f, 1f);
            out.nodeAnimated[i] = false;
            out.nodeOverridden[i] = false;
        }
        applyClip(prop, replayTick, out);
        applyOverrides(prop, replayTick, out);

        // 4. global matrices
        Matrix4f[] globals = out.nodeGlobalMatrices;
        for (int k = 0; k < topoOrder.length; k++) {
            int i = topoOrder[k];
            GltfNode node = nodes[i];
            Matrix4f g = globals[i];
            int p = parents[i];
            boolean useRest = node.hasMatrix() && node.restMatrix() != null
                    && !out.nodeAnimated[i] && !out.nodeOverridden[i];
            Matrix4f local;
            if (useRest) {
                local = node.restMatrix();
            } else {
                Vector3f t = out.localT[i];
                Quaternionf r = out.localR[i];
                Vector3f s = out.localS[i];
                local = out.scratchLocal.translationRotateScale(t.x, t.y, t.z, r.x, r.y, r.z, r.w, s.x, s.y, s.z);
            }
            if (p < 0) {
                g.set(local);
            } else {
                globals[p].mul(local, g);
            }
        }

        // 5. joint matrices + skinning / rigid transform
        for (int s = 0; s < skins.length; s++) {
            if (skinUsed[s]) CpuSkinner.computeJointMatrices(skins[s], globals, out.jointMatrices[s]);
        }
        PosedPrimitive[] prims = out.posedPrimitives;
        for (int k = 0; k < prims.length; k++) {
            PosedPrimitive pp = prims[k];
            int node = bindNode[k];
            int skin = bindSkin[k];
            if (skin >= 0) {
                CpuSkinner.skin(pp.source(), out.jointMatrices[skin], skinJointCounts[skin], globals[node],
                        pp.posedPositions(), pp.posedNormals());
            } else {
                globals[node].normal(out.scratchNormal);
                CpuSkinner.transformRigid(pp.source(), globals[node], out.scratchNormal, out.scratchVec,
                        pp.posedPositions(), pp.posedNormals());
            }
        }

        // 6. bounds
        computeBounds(out);
    }

    // ------------------------------------------------------------------ steps

    private void applyClip(PropDefinition prop, double replayTick, PosedInstance out) {
        out.activeClip = -1;
        out.clipSeconds = ClipTime.INACTIVE;
        int clip = resolveClipIndex(prop);
        if (clip < 0) return;
        GltfAnimation anim = animations[clip];
        double t = ClipTime.clipSeconds(replayTick, prop.playMode, prop.clipStartTick, prop.clipSpeed,
                anim.durationSeconds());
        if (!ClipTime.isActive(t)) return;
        out.activeClip = clip;
        out.clipSeconds = t;
        List<GltfAnimation.Channel> channels = anim.channels();
        if (channels == null) return;
        int n = nodes.length;
        for (int c = 0, cn = channels.size(); c < cn; c++) {
            GltfAnimation.Channel ch = channels.get(c);
            int node = ch.node();
            if (node < 0 || node >= n || ch.path() == null) continue;
            boolean applied;
            switch (ch.path()) {
                case TRANSLATION:
                    applied = AnimationSampler.sampleVec3(ch.sampler(), t, out.localT[node]);
                    break;
                case ROTATION:
                    applied = AnimationSampler.sampleRotation(ch.sampler(), t, out.localR[node]);
                    break;
                case SCALE:
                    applied = AnimationSampler.sampleVec3(ch.sampler(), t, out.localS[node]);
                    break;
                default:
                    applied = false;
                    break;
            }
            if (applied) out.nodeAnimated[node] = true;
        }
    }

    private void applyOverrides(PropDefinition prop, double replayTick, PosedInstance out) {
        Map<String, KeyframeTrack<Vector3f>> tracks = prop.nodeRotationTracks;
        if (tracks == null || tracks.isEmpty()) return;
        Vector3f euler = out.scratchEuler;
        Quaternionf q = out.scratchQuat;
        for (int i = 0; i < nodes.length; i++) {
            String name = nodes[i].name();
            if (name == null) continue;
            KeyframeTrack<Vector3f> track = tracks.get(name);
            if (track == null || !TrackEvaluator.evaluateEuler(track, replayTick, euler)) continue;
            q.rotationXYZ((float) Math.toRadians(euler.x), (float) Math.toRadians(euler.y),
                    (float) Math.toRadians(euler.z));
            Quaternionf r = out.localR[i].mul(q);
            normalizeRotation(r);
            out.nodeOverridden[i] = true;
        }
    }

    private static void computeBounds(PosedInstance out) {
        out.setModelBoundsEmpty();
        float x0 = Float.POSITIVE_INFINITY, y0 = x0, z0 = x0;
        float x1 = Float.NEGATIVE_INFINITY, y1 = x1, z1 = x1;
        PosedPrimitive[] prims = out.posedPrimitives;
        for (int k = 0; k < prims.length; k++) {
            float[] p = prims[k].posedPositions();
            for (int i = 0; i + 2 < p.length; i += 3) {
                float x = p[i], y = p[i + 1], z = p[i + 2];
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
                if (z < z0) z0 = z;
                if (z > z1) z1 = z;
            }
        }
        out.setWorldBoundsEmpty();
        if (x0 > x1) return;
        out.modelMinX = x0; out.modelMinY = y0; out.modelMinZ = z0;
        out.modelMaxX = x1; out.modelMaxY = y1; out.modelMaxZ = z1;

        Quaterniond qd = out.scratchQuatD.set(out.worldRotation.x, out.worldRotation.y,
                out.worldRotation.z, out.worldRotation.w);
        Vector3d v = out.scratchVecD;
        Vector3d wp = out.worldPosition;
        double sx = out.worldScale.x, sy = out.worldScale.y, sz = out.worldScale.z;
        double wx0 = Double.POSITIVE_INFINITY, wy0 = wx0, wz0 = wx0;
        double wx1 = Double.NEGATIVE_INFINITY, wy1 = wx1, wz1 = wx1;
        for (int c = 0; c < 8; c++) {
            double cx = (c & 1) == 0 ? x0 : x1;
            double cy = (c & 2) == 0 ? y0 : y1;
            double cz = (c & 4) == 0 ? z0 : z1;
            v.set(cx * sx, cy * sy, cz * sz);
            qd.transform(v);
            double wx = v.x + wp.x, wy = v.y + wp.y, wz = v.z + wp.z;
            if (wx < wx0) wx0 = wx;
            if (wx > wx1) wx1 = wx;
            if (wy < wy0) wy0 = wy;
            if (wy > wy1) wy1 = wy;
            if (wz < wz0) wz0 = wz;
            if (wz > wz1) wz1 = wz;
        }
        out.worldMinX = wx0; out.worldMinY = wy0; out.worldMinZ = wz0;
        out.worldMaxX = wx1; out.worldMaxY = wy1; out.worldMaxZ = wz1;
    }

    private static void normalizeRotation(Quaternionf q) {
        float l2 = q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w;
        if (!(l2 > 0f) || !Float.isFinite(l2)) {
            q.identity();
        } else if (Math.abs(l2 - 1f) > 1e-6f) {
            q.normalize();
        }
    }

    // ------------------------------------------------------------------ precomputation

    private static int[] computeTopologicalOrder(int[] parents) {
        int n = parents.length;
        int[] depth = new int[n];
        for (int i = 0; i < n; i++) {
            int d = 0;
            int p = parents[i];
            while (p >= 0 && d <= n) {
                d++;
                p = parents[p];
            }
            if (d > n) {
                // Cycle: detach this node so evaluation stays well defined.
                parents[i] = -1;
                d = 0;
            }
            depth[i] = d;
        }
        // Recompute depths after any cycle breaking (cheap; n is small).
        for (int i = 0; i < n; i++) {
            int d = 0;
            int p = parents[i];
            while (p >= 0 && d <= n) {
                d++;
                p = parents[p];
            }
            depth[i] = d;
        }
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> depth[a] != depth[b] ? Integer.compare(depth[a], depth[b])
                : Integer.compare(a, b));
        int[] order = new int[n];
        for (int i = 0; i < n; i++) order[i] = idx[i];
        return order;
    }

    private static boolean[] computeReachable(GltfAsset asset, GltfNode[] nodes, int[] parents) {
        int n = nodes.length;
        boolean[] reach = new boolean[n];
        int[] roots = asset.sceneRoots();
        if (roots == null || roots.length == 0) {
            java.util.Arrays.fill(reach, true);
            return reach;
        }
        int[] stack = new int[n + 1];
        for (int root : roots) {
            if (root < 0 || root >= n || reach[root]) continue;
            int sp = 0;
            stack[sp++] = root;
            reach[root] = true;
            while (sp > 0) {
                int cur = stack[--sp];
                int[] children = nodes[cur].children();
                if (children == null) continue;
                for (int c : children) {
                    if (c >= 0 && c < n && !reach[c] && parents[c] == cur) {
                        reach[c] = true;
                        stack[sp++] = c;
                    }
                }
            }
        }
        return reach;
    }
}
