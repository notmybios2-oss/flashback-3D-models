package com.flashbackgltf.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.flashbackgltf.core.asset.AssetTestSupport;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfLoadException;
import com.flashbackgltf.core.math.Bounds3d;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.runtime.PosedInstance;
import com.flashbackgltf.core.runtime.PosedPrimitive;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import java.util.ArrayList;
import java.util.List;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Shared helpers for the end-to-end integration tests (bit-exact pose snapshots, sanity checks). */
final class IntegrationSupport {

    private IntegrationSupport() {
    }

    static GltfAsset loadZip(String zipName, String entry) throws GltfLoadException {
        return com.flashbackgltf.core.asset.GltfLoader.loadFromZip(AssetTestSupport.testModel(zipName), entry);
    }

    /**
     * Raw-bit snapshot of everything observable on a {@link PosedInstance}: visibility, clip state,
     * world TRS, node globals, posed positions / normals, model and world bounds. Two snapshots are
     * equal iff the poses are bit-identical.
     */
    static long[] snapshot(PosedInstance p) {
        List<Long> out = new ArrayList<>();
        out.add(p.visible() ? 1L : 0L);
        out.add((long) p.activeClipIndex());
        out.add(Double.doubleToRawLongBits(p.clipSeconds()));
        out.add(Double.doubleToRawLongBits(p.worldPosition().x));
        out.add(Double.doubleToRawLongBits(p.worldPosition().y));
        out.add(Double.doubleToRawLongBits(p.worldPosition().z));
        addFloats(out, p.worldRotation().x, p.worldRotation().y, p.worldRotation().z, p.worldRotation().w);
        addFloats(out, p.worldScale().x, p.worldScale().y, p.worldScale().z);
        float[] m = new float[16];
        for (Matrix4f g : p.nodeGlobalMatrices()) {
            g.get(m);
            addFloats(out, m);
        }
        for (PosedPrimitive pp : p.posedPrimitives()) {
            addFloats(out, pp.posedPositions());
            addFloats(out, pp.posedNormals());
        }
        Bounds3f mb = p.modelBounds();
        addFloats(out, mb.minX(), mb.minY(), mb.minZ(), mb.maxX(), mb.maxY(), mb.maxZ());
        double[] wb = p.worldBounds(new double[6]);
        for (double d : wb) out.add(Double.doubleToRawLongBits(d));
        long[] r = new long[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    private static void addFloats(List<Long> out, float... v) {
        for (float f : v) out.add((long) Float.floatToRawIntBits(f));
    }

    /** All posed positions / normals / node globals finite and every normal unit length within tol. */
    static void assertFiniteUnitNormals(PosedInstance p, double tol, String ctx) {
        for (Matrix4f g : p.nodeGlobalMatrices()) {
            assertTrue(g.isFinite(), ctx + ": non-finite node global " + g);
        }
        for (PosedPrimitive pp : p.posedPrimitives()) {
            float[] pos = pp.posedPositions();
            float[] nrm = pp.posedNormals();
            assertEquals(pos.length, nrm.length);
            for (int i = 0; i < pos.length; i++) {
                if (!Float.isFinite(pos[i])) fail(ctx + ": non-finite position at node " + pp.nodeIndex() + " idx " + i);
                if (!Float.isFinite(nrm[i])) fail(ctx + ": non-finite normal at node " + pp.nodeIndex() + " idx " + i);
            }
            for (int i = 0; i < nrm.length; i += 3) {
                double len = Math.sqrt((double) nrm[i] * nrm[i] + (double) nrm[i + 1] * nrm[i + 1]
                        + (double) nrm[i + 2] * nrm[i + 2]);
                if (Math.abs(len - 1.0) > tol) {
                    fail(ctx + ": normal " + i / 3 + " of node " + pp.nodeIndex() + " has length " + len);
                }
            }
        }
        Bounds3f mb = p.modelBounds();
        Bounds3d wb = p.worldBounds();
        assertTrue(Float.isFinite(mb.minX()) && Float.isFinite(mb.maxZ()), ctx + ": model bounds " + mb);
        assertTrue(Double.isFinite(wb.minX()) && Double.isFinite(wb.maxZ()), ctx + ": world bounds " + wb);
    }

    /** Single-key (constant) Euler-degree track. */
    static KeyframeTrack<Vector3f> constantEuler(float x, float y, float z) {
        return new KeyframeTrack<>(List.of(new Keyframe<>(0.0, new Vector3f(x, y, z), InterpolationMode.LINEAR)));
    }

    static PropDefinition propWithRotation(String node, float x, float y, float z) {
        PropDefinition d = new PropDefinition();
        d.nodeRotationTracks.put(node, constantEuler(x, y, z));
        return d;
    }

    static float[] copyPositions(PosedPrimitive pp) {
        return pp.posedPositions().clone();
    }

    static double dist(float[] a, float[] b, int v) {
        double dx = a[v * 3] - b[v * 3], dy = a[v * 3 + 1] - b[v * 3 + 1], dz = a[v * 3 + 2] - b[v * 3 + 2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
