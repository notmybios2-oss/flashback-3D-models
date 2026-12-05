package com.flashbackgltf.core.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.math.Bounds3d;
import com.flashbackgltf.core.math.Bounds3f;
import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.PlayMode;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class PoseEvaluatorTest {

    private static final float EPS = 1e-5f;

    private static PropDefinition clipProp(String clip, PlayMode mode) {
        PropDefinition p = new PropDefinition();
        p.clipName = clip;
        p.playMode = mode;
        return p;
    }

    private static void assertVertex(float[] arr, int v, float x, float y, float z) {
        assertEquals(x, arr[v * 3], EPS, "v" + v + ".x");
        assertEquals(y, arr[v * 3 + 1], EPS, "v" + v + ".y");
        assertEquals(z, arr[v * 3 + 2], EPS, "v" + v + ".z");
    }

    private static void assertSane(PosedInstance inst) {
        for (PosedPrimitive pp : inst.posedPrimitives()) {
            float[] p = pp.posedPositions();
            float[] n = pp.posedNormals();
            for (int i = 0; i < p.length; i++) {
                assertTrue(Float.isFinite(p[i]) && Float.isFinite(n[i]), "finite");
            }
            for (int i = 0; i < n.length; i += 3) {
                assertEquals(1f, (float) Math.sqrt(n[i] * n[i] + n[i + 1] * n[i + 1] + n[i + 2] * n[i + 2]), 1e-5f);
            }
        }
    }

    @Test
    void restPoseSkinningIgnoresMeshNodeTransform() {
        PoseEvaluator ev = new PoseEvaluator(TestAssets.twoBoneSkinned());
        PosedInstance inst = ev.newInstance();
        ev.evaluate(new PropDefinition(), 0, inst);
        assertEquals(1, inst.posedPrimitives().length);
        PosedPrimitive pp = inst.posedPrimitives()[0];
        assertTrue(pp.skinned());
        assertEquals(3, pp.nodeIndex());
        float[] src = pp.source().positions();
        for (int i = 0; i < src.length; i++) assertEquals(src[i], pp.posedPositions()[i], EPS);
        assertEquals(-1, inst.activeClipIndex());
        assertSane(inst);
    }

    @Test
    void rotatingBoneMovesOnlyWeightedVertices() {
        PoseEvaluator ev = new PoseEvaluator(TestAssets.twoBoneSkinned());
        PosedInstance inst = ev.newInstance();
        PropDefinition prop = clipProp("Bend", PlayMode.HOLD_LAST);
        ev.evaluate(prop, 1000, inst); // clamped to t = 2 s -> Bone1 at 90 deg about Z
        assertEquals(0, inst.activeClipIndex());
        assertEquals(2.0, inst.clipSeconds(), 0);
        float[] p = inst.posedPrimitives()[0].posedPositions();
        float[] n = inst.posedPrimitives()[0].posedNormals();
        assertVertex(p, 0, 0, 0, 0);          // 100% Bone0: fixed
        assertVertex(p, 1, 1, 0, 0);
        assertVertex(n, 0, 1, 0, 0);
        assertVertex(p, 4, -1, 1, 0);         // 100% Bone1: rotated about (0,1,0)
        assertVertex(p, 5, -1, 2, 0);
        assertVertex(n, 4, 0, 1, 0);
        assertVertex(p, 2, 0, 1, 0);          // 50/50 at the pivot
        assertVertex(p, 3, 0.5f, 1.5f, 0);    // linear blend of (1,1,0) and (0,2,0)
        assertSane(inst);

        // same pose via an additive Euler override instead of the clip
        PropDefinition ov = new PropDefinition();
        ov.nodeRotationTracks.put("Bone1", new KeyframeTrack<>(List.of(
                new Keyframe<>(0, new Vector3f(0, 0, 90), InterpolationMode.LINEAR))));
        PosedInstance inst2 = ev.newInstance();
        ev.evaluate(ov, 5, inst2);
        float[] p2 = inst2.posedPrimitives()[0].posedPositions();
        for (int i = 0; i < p.length; i++) assertEquals(p[i], p2[i], EPS);
    }

    @Test
    void overrideIsAppliedAfterClipRotation() {
        PoseEvaluator ev = new PoseEvaluator(TestAssets.twoBoneSkinned());
        PosedInstance inst = ev.newInstance();
        PropDefinition prop = clipProp("Bend", PlayMode.HOLD_LAST); // Bone1 = 90 deg Z
        prop.nodeRotationTracks.put("Bone1", new KeyframeTrack<>(List.of(
                new Keyframe<>(0, new Vector3f(0, 0, 90), InterpolationMode.LINEAR))));
        ev.evaluate(prop, 1000, inst);
        float[] p = inst.posedPrimitives()[0].posedPositions();
        assertVertex(p, 4, 0, 0, 0); // 180 deg total about (0,1,0)
        assertVertex(p, 5, -1, 0, 0);
    }

    @Test
    void clipResolution() {
        PoseEvaluator ev = new PoseEvaluator(TestAssets.twoBoneSkinned());
        assertEquals(0, ev.resolveClipIndex(clipProp(null, PlayMode.LOOP)));
        assertEquals(1, ev.resolveClipIndex(clipProp("Lift", PlayMode.ONCE)));
        assertEquals(-1, ev.resolveClipIndex(clipProp("Missing", PlayMode.LOOP)));
        assertEquals(-1, ev.resolveClipIndex(clipProp("Lift", PlayMode.NONE)));
        PosedInstance inst = ev.newInstance();
        PropDefinition lift = clipProp("Lift", PlayMode.ONCE);
        ev.evaluate(lift, 10, inst); // 0.5 s -> Bone0 at y=0.5, everything moves up
        assertVertex(inst.posedPrimitives()[0].posedPositions(), 0, 0, 0.5f, 0);
        ev.evaluate(lift, 21, inst); // after end -> rest
        assertEquals(-1, inst.activeClipIndex());
        assertVertex(inst.posedPrimitives()[0].posedPositions(), 0, 0, 0, 0);
        assertThrows(IllegalArgumentException.class,
                () -> new PoseEvaluator(TestAssets.twoBoneSkinned()).evaluate(lift, 0, inst));
    }

    @Test
    void matrixNodeReproducesRestMatrixExactly() {
        GltfAsset asset = TestAssets.matrixNodeAsset();
        PoseEvaluator ev = new PoseEvaluator(asset);
        PosedInstance inst = ev.newInstance();
        ev.evaluate(new PropDefinition(), 3.25, inst);
        Matrix4f rest = asset.nodes().get(0).restMatrix();
        float[] expected = rest.get(new float[16]);
        float[] actual = inst.nodeGlobalMatrices()[0].get(new float[16]);
        for (int i = 0; i < 16; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]), "m[" + i + "]");
        }
        assertEquals(2, inst.posedPrimitives().length);
        PosedPrimitive root = inst.posedPrimitives()[0];
        assertEquals(0, root.nodeIndex());
        assertFalse(root.skinned());
        float[] src = root.source().positions();
        Vector3f v = new Vector3f();
        for (int i = 0; i < src.length; i += 3) {
            rest.transformPosition(src[i], src[i + 1], src[i + 2], v);
            assertEquals(Float.floatToRawIntBits(v.x), Float.floatToRawIntBits(root.posedPositions()[i]));
            assertEquals(Float.floatToRawIntBits(v.y), Float.floatToRawIntBits(root.posedPositions()[i + 1]));
            assertEquals(Float.floatToRawIntBits(v.z), Float.floatToRawIntBits(root.posedPositions()[i + 2]));
        }
        // +Z normal under rotateX(-90) -> +Y
        assertVertex(root.posedNormals(), 0, 0, 1, 0);
        // child = rest * childLocal
        Matrix4f childExpected = new Matrix4f(rest).mul(asset.nodes().get(1).restMatrix());
        assertTrue(childExpected.equals(inst.nodeGlobalMatrices()[1], 1e-6f));
        assertSane(inst);
    }

    @Test
    void visibilityWindow() {
        PoseEvaluator ev = new PoseEvaluator(TestAssets.twoBoneSkinned());
        PosedInstance inst = ev.newInstance();
        PropDefinition p = new PropDefinition();
        p.visibleStartTick = 10.0;
        p.visibleEndTick = 20.0;
        ev.evaluate(p, 9.99, inst);
        assertFalse(inst.visible());
        ev.evaluate(p, 10, inst);
        assertTrue(inst.visible());
        ev.evaluate(p, 20, inst);
        assertTrue(inst.visible());
        ev.evaluate(p, 20.01, inst);
        assertFalse(inst.visible());
        p.visibleEndTick = null;
        ev.evaluate(p, 1e6, inst);
        assertTrue(inst.visible());
        p.visible = false;
        ev.evaluate(p, 15, inst);
        assertFalse(inst.visible());
    }

    @Test
    void worldBoundsOfTranslatedRotatedScaledProp() {
        PoseEvaluator ev = new PoseEvaluator(TestAssets.twoBoneSkinned());
        PosedInstance inst = ev.newInstance();
        PropDefinition p = new PropDefinition();
        p.position.set(100.5, 64, -2000000.25);
        p.rotation.rotationY((float) Math.toRadians(90));
        p.scale.set(2, 2, 2);
        ev.evaluate(p, 0, inst);
        Bounds3f mb = inst.modelBounds();
        assertEquals(new Bounds3f(0, 0, 0, 1, 2, 0), mb);
        assertSame(mb, inst.modelBounds());
        Bounds3d wb = inst.worldBounds();
        double e = 1e-5;
        assertEquals(100.5, wb.minX(), e);
        assertEquals(100.5, wb.maxX(), e);
        assertEquals(64, wb.minY(), e);
        assertEquals(68, wb.maxY(), e);
        assertEquals(-2000002.25, wb.minZ(), e);
        assertEquals(-2000000.25, wb.maxZ(), e);

        Matrix4f rel = inst.worldMatrixRelativeTo(100, 60, -2000000, new Matrix4f());
        Vector3f c = rel.transformPosition(new Vector3f(1, 2, 0));
        assertEquals(0.5f, c.x, EPS);
        assertEquals(8f, c.y, EPS);
        assertEquals(-2.25f, c.z, EPS);
        assertEquals(100.5, inst.worldMatrix(new org.joml.Matrix4d()).m30(), 0);
    }

    @Test
    void transformKeyframesDriveWorldTransform() {
        PoseEvaluator ev = new PoseEvaluator(TestAssets.twoBoneSkinned());
        PosedInstance inst = ev.newInstance();
        PropDefinition p = new PropDefinition();
        p.position.set(999, 999, 999);
        p.transformKeyframes.add(new TransformKeyframe(0, new Vector3d(0, 0, 0), new Quaternionf(),
                new Vector3f(1), InterpolationMode.LINEAR));
        p.transformKeyframes.add(new TransformKeyframe(20, new Vector3d(10, 0, 0), new Quaternionf(),
                new Vector3f(3), InterpolationMode.LINEAR));
        ev.evaluate(p, 14.625, inst);
        assertEquals(7.3125, inst.worldPosition().x, 1e-12);
        assertEquals(2.4625f, inst.worldScale().x, 1e-6f);
    }

    // ------------------------------------------------------------------ determinism

    static PropDefinition complexProp() {
        PropDefinition p = new PropDefinition();
        p.clipName = "Bend";
        p.playMode = PlayMode.LOOP;
        p.clipStartTick = 7.5;
        p.clipSpeed = 1.3;
        p.transformKeyframes.add(new TransformKeyframe(-10, new Vector3d(1e6, 70, -3), new Quaternionf(),
                new Vector3f(1), InterpolationMode.SMOOTH));
        p.transformKeyframes.add(new TransformKeyframe(40, new Vector3d(1e6 + 5, 72, 4),
                new Quaternionf().rotationYXZ(1f, 0.2f, -0.3f), new Vector3f(2), InterpolationMode.LINEAR));
        p.transformKeyframes.add(new TransformKeyframe(90, new Vector3d(1e6 - 2, 69, 0),
                new Quaternionf().rotationYXZ(-2f, 0.5f, 0.1f), new Vector3f(0.5f), InterpolationMode.STEP));
        p.transformKeyframes.add(new TransformKeyframe(120, new Vector3d(1e6, 70, 9),
                new Quaternionf().rotationX(0.7f), new Vector3f(1), InterpolationMode.SMOOTH));
        List<Keyframe<Vector3f>> b0 = new ArrayList<>();
        b0.add(new Keyframe<>(0, new Vector3f(0, 0, 0), InterpolationMode.SMOOTH));
        b0.add(new Keyframe<>(33.3, new Vector3f(20, -15, 40), InterpolationMode.SMOOTH));
        b0.add(new Keyframe<>(80, new Vector3f(-30, 10, 5), InterpolationMode.LINEAR));
        b0.add(new Keyframe<>(140, new Vector3f(0, 90, 0), InterpolationMode.STEP));
        p.nodeRotationTracks.put("Bone0", new KeyframeTrack<>(b0));
        p.nodeRotationTracks.put("Bone1", new KeyframeTrack<>(List.of(
                new Keyframe<>(10, new Vector3f(15, 0, 0), InterpolationMode.LINEAR),
                new Keyframe<>(60, new Vector3f(-45, 30, 0), InterpolationMode.SMOOTH))));
        p.nodeRotationTracks.put("NoSuchNode", new KeyframeTrack<>(List.of(
                new Keyframe<>(0, new Vector3f(1, 2, 3), InterpolationMode.LINEAR))));
        return p;
    }

    private static int[] snapshot(PosedInstance inst) {
        List<Integer> bits = new ArrayList<>();
        for (PosedPrimitive pp : inst.posedPrimitives()) {
            for (float f : pp.posedPositions()) bits.add(Float.floatToRawIntBits(f));
            for (float f : pp.posedNormals()) bits.add(Float.floatToRawIntBits(f));
        }
        float[] m = new float[16];
        for (Matrix4f g : inst.nodeGlobalMatrices()) {
            g.get(m);
            for (float f : m) bits.add(Float.floatToRawIntBits(f));
        }
        long[] w = {Double.doubleToRawLongBits(inst.worldPosition().x), Double.doubleToRawLongBits(inst.worldPosition().y),
            Double.doubleToRawLongBits(inst.worldPosition().z)};
        for (long l : w) {
            bits.add((int) l);
            bits.add((int) (l >>> 32));
        }
        Quaternionf q = inst.worldRotation();
        for (float f : new float[] {q.x, q.y, q.z, q.w, inst.worldScale().x, inst.worldScale().y, inst.worldScale().z}) {
            bits.add(Float.floatToRawIntBits(f));
        }
        bits.add(inst.visible() ? 1 : 0);
        int[] out = new int[bits.size()];
        for (int i = 0; i < out.length; i++) out[i] = bits.get(i);
        return out;
    }

    @Test
    void evaluationOrderDoesNotChangeResults() {
        PoseEvaluator ev = new PoseEvaluator(TestAssets.twoBoneSkinned());
        PosedInstance inst = ev.newInstance();
        PropDefinition prop = complexProp();
        int count = 500;
        double[] ticks = new double[count];
        for (int i = 0; i < count; i++) ticks[i] = -20 + i * 0.37;
        int[][] ascending = new int[count][];
        for (int i = 0; i < count; i++) {
            ev.evaluate(prop, ticks[i], inst);
            ascending[i] = snapshot(inst);
            assertSane(inst);
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < count; i++) order.add(i);
        Collections.shuffle(order, new Random(1234567L));
        for (int i : order) {
            ev.evaluate(prop, ticks[i], inst);
            assertArrayEquals(ascending[i], snapshot(inst), "shuffled tick " + ticks[i]);
        }
        PosedInstance fresh = ev.newInstance();
        for (int i = count - 1; i >= 0; i--) {
            ev.evaluate(prop, ticks[i], fresh);
            assertArrayEquals(ascending[i], snapshot(fresh), "descending tick " + ticks[i]);
        }
    }

    // ------------------------------------------------------------------ allocation

    @Test
    void steadyStateEvaluationDoesNotAllocate() {
        java.lang.management.ThreadMXBean raw = ManagementFactory.getThreadMXBean();
        Assumptions.assumeTrue(raw instanceof com.sun.management.ThreadMXBean, "HotSpot ThreadMXBean required");
        com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) raw;
        Assumptions.assumeTrue(bean.isThreadAllocatedMemorySupported(), "allocation tracking unsupported");
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);

        PoseEvaluator skinned = new PoseEvaluator(TestAssets.twoBoneSkinned());
        PoseEvaluator matrix = new PoseEvaluator(TestAssets.matrixNodeAsset());
        PosedInstance a = skinned.newInstance();
        PosedInstance b = matrix.newInstance();
        PropDefinition prop = complexProp();
        PropDefinition plain = new PropDefinition();
        plain.visibleStartTick = 5.0;
        for (int i = 0; i < 2000; i++) {
            double t = i * 0.731 - 50;
            skinned.evaluate(prop, t, a);
            matrix.evaluate(plain, t, b);
        }
        long before = bean.getCurrentThreadAllocatedBytes();
        before = bean.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < 1000; i++) {
            double t = i * 0.913 - 30;
            skinned.evaluate(prop, t, a);
            matrix.evaluate(plain, t, b);
        }
        long after = bean.getCurrentThreadAllocatedBytes();
        long allocated = after - before;
        System.out.println("[alloc] bytes over 1000 evaluations x2 props: " + allocated);
        assertTrue(allocated < 1024, "allocated " + allocated + " bytes");
    }
}
