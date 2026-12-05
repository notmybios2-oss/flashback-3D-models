package com.flashbackgltf.core.timeline;

import org.joml.Quaternionf;

/**
 * Allocation-free scalar / quaternion helpers shared by the timeline and runtime evaluators.
 *
 * <p>All functions are pure: the same inputs always give bit-identical outputs within a JVM.
 * Transcendentals use {@link Math} (HotSpot intrinsics, identical in interpreter and JIT code);
 * {@link StrictMath} is avoided because its Java FdLibm port allocates during argument reduction.
 */
public final class TimelineMath {

    /** Replay ticks per second (Minecraft game ticks). */
    public static final double TICKS_PER_SECOND = 20.0;

    /** Above this |dot| two quaternions are interpolated with nlerp instead of slerp. */
    private static final double SLERP_NLERP_THRESHOLD = 0.9995;

    private TimelineMath() {
    }

    public static double ticksToSeconds(double ticks) {
        return ticks / TICKS_PER_SECOND;
    }

    public static double secondsToTicks(double seconds) {
        return seconds * TICKS_PER_SECOND;
    }

    /** Cubic smoothstep 3u^2 - 2u^3 for u in [0, 1] (clamped). */
    public static double smoothstep(double u) {
        if (u <= 0.0) return 0.0;
        if (u >= 1.0) return 1.0;
        return u * u * (3.0 - 2.0 * u);
    }

    public static double lerp(double a, double b, double u) {
        return a + (b - a) * u;
    }

    /**
     * Cubic Hermite segment. {@code m0}/{@code m1} are derivatives per unit of the outer time axis
     * (e.g. per tick), {@code h} is the segment length on that axis and {@code u} in [0, 1].
     */
    public static double hermite(double p0, double m0, double p1, double m1, double h, double u) {
        double u2 = u * u;
        double u3 = u2 * u;
        double h00 = 2.0 * u3 - 3.0 * u2 + 1.0;
        double h10 = u3 - 2.0 * u2 + u;
        double h01 = -2.0 * u3 + 3.0 * u2;
        double h11 = u3 - u2;
        return h00 * p0 + h10 * h * m0 + h01 * p1 + h11 * h * m1;
    }

    /**
     * Non-uniform Catmull-Rom (finite difference) tangent: (pNext - pPrev) / (tNext - tPrev).
     * Returns 0 for a non-positive time span.
     */
    public static double tangent(double pPrev, double tPrev, double pNext, double tNext) {
        double dt = tNext - tPrev;
        return dt > 0.0 ? (pNext - pPrev) / dt : 0.0;
    }

    /**
     * Shortest-path spherical interpolation from a to b, result normalized and written to dest.
     * Falls back to nlerp for nearly identical rotations. Degenerate input gives identity.
     */
    public static Quaternionf slerpShortest(float ax, float ay, float az, float aw,
            float bx, float by, float bz, float bw, double t, Quaternionf dest) {
        double dot = (double) ax * bx + (double) ay * by + (double) az * bz + (double) aw * bw;
        double sbx = bx, sby = by, sbz = bz, sbw = bw;
        if (dot < 0.0) {
            dot = -dot;
            sbx = -sbx;
            sby = -sby;
            sbz = -sbz;
            sbw = -sbw;
        }
        double w0;
        double w1;
        if (dot > SLERP_NLERP_THRESHOLD) {
            w0 = 1.0 - t;
            w1 = t;
        } else {
            double theta = Math.acos(dot > 1.0 ? 1.0 : dot);
            double sin = Math.sin(theta);
            w0 = Math.sin((1.0 - t) * theta) / sin;
            w1 = Math.sin(t * theta) / sin;
        }
        return setNormalized(w0 * ax + w1 * sbx, w0 * ay + w1 * sby, w0 * az + w1 * sbz,
                w0 * aw + w1 * sbw, dest);
    }

    /** Shortest-path normalized linear interpolation from a to b, written to dest. */
    public static Quaternionf nlerpShortest(float ax, float ay, float az, float aw,
            float bx, float by, float bz, float bw, double t, Quaternionf dest) {
        double dot = (double) ax * bx + (double) ay * by + (double) az * bz + (double) aw * bw;
        double s = dot < 0.0 ? -1.0 : 1.0;
        double w0 = 1.0 - t;
        double w1 = t * s;
        return setNormalized(w0 * ax + w1 * bx, w0 * ay + w1 * by, w0 * az + w1 * bz,
                w0 * aw + w1 * bw, dest);
    }

    /** Writes the normalized quaternion (x, y, z, w) to dest; identity when degenerate or non-finite. */
    public static Quaternionf setNormalized(double x, double y, double z, double w, Quaternionf dest) {
        double len2 = x * x + y * y + z * z + w * w;
        if (!(len2 > 1e-30) || !Double.isFinite(len2)) {
            return dest.identity();
        }
        double inv = 1.0 / Math.sqrt(len2);
        return dest.set((float) (x * inv), (float) (y * inv), (float) (z * inv), (float) (w * inv));
    }

    // ------------------------------------------------------------------ smooth quaternion splines

    private static final ThreadLocal<double[]> QUAT_SCRATCH = ThreadLocal.withInitial(() -> new double[32]);

    /**
     * C1-continuous smooth rotation between keys {@code a} (tick {@code ta}) and {@code b} (tick {@code tb})
     * with neighbours {@code p} (tick {@code tp}, == a at the start) and {@code n} (tick {@code tn}, == b at
     * the end): a cubic quaternion Bezier (De Casteljau slerps) whose control points come from
     * non-uniform Catmull-Rom angular velocities in log space. The angular velocity at an interior key
     * is the same on both sides, so motion flows through keys instead of stopping at each one.
     * Neighbours are hemisphere-aligned (shortest arc). Allocation-free after the first call per thread.
     */
    public static Quaternionf smoothRotation(Quaternionf p, double tp, Quaternionf a, double ta,
            Quaternionf b, double tb, Quaternionf n, double tn, double u, Quaternionf dest) {
        double h = tb - ta;
        if (!(h > 0.0)) {
            return dest.set(a);
        }
        double[] s = QUAT_SCRATCH.get();
        // s[0..3] = A, s[4..7] = B (aligned to A), s[8..11] = P, s[12..15] = N
        load(a, s, 0);
        normalize(s, 0);
        load(b, s, 4);
        normalize(s, 4);
        alignTo(s, 4, 0);
        load(p, s, 8);
        normalize(s, 8);
        load(n, s, 12);
        normalize(s, 12);
        // velocity at A (log units per tick, A's local frame): (log(A^-1 B) - log(A^-1 P)) / (tb - tp)
        double[] v = s; // reuse: s[16..18] vA, s[19..21] vB, s[22..25] tmp quat
        relLog(s, 0, 4, s, 16);
        relLog(s, 0, 8, s, 22);
        double dA = tb - tp;
        for (int i = 0; i < 3; i++) {
            v[16 + i] = dA > 0.0 ? (v[16 + i] - v[22 + i]) / dA : 0.0;
        }
        // velocity at B: (log(B^-1 N) - log(B^-1 A)) / (tn - ta)
        relLog(s, 4, 12, s, 19);
        relLog(s, 4, 0, s, 22);
        double dB = tn - ta;
        for (int i = 0; i < 3; i++) {
            v[19 + i] = dB > 0.0 ? (v[19 + i] - v[22 + i]) / dB : 0.0;
        }
        // control points C1 = A * exp(vA * h/3) -> s[8..11], C2 = B * exp(-vB * h/3) -> s[12..15]
        double k = h / 3.0;
        expMul(s, 0, v[16] * k, v[17] * k, v[18] * k, s, 8);
        expMul(s, 4, -v[19] * k, -v[20] * k, -v[21] * k, s, 12);
        alignTo(s, 8, 0);
        alignTo(s, 12, 4);
        double t = u <= 0.0 ? 0.0 : (u >= 1.0 ? 1.0 : u);
        // De Casteljau: level 1 -> s[16..19]=A-C1, s[20..23]=C1-C2, s[24..27]=C2-B
        slerp(s, 0, 8, t, s, 16);
        slerp(s, 8, 12, t, s, 20);
        slerp(s, 12, 4, t, s, 24);
        // level 2 -> s[0..3], s[4..7] (A/B no longer needed)
        slerp(s, 16, 20, t, s, 0);
        slerp(s, 20, 24, t, s, 4);
        // level 3
        slerp(s, 0, 4, t, s, 28);
        return setNormalized(s[28], s[29], s[30], s[31], dest);
    }

    private static void load(Quaternionf q, double[] s, int o) {
        s[o] = q.x;
        s[o + 1] = q.y;
        s[o + 2] = q.z;
        s[o + 3] = q.w;
    }

    private static void normalize(double[] s, int o) {
        double l = Math.sqrt(s[o] * s[o] + s[o + 1] * s[o + 1] + s[o + 2] * s[o + 2] + s[o + 3] * s[o + 3]);
        if (!(l > 1e-30) || !Double.isFinite(l)) {
            s[o] = 0;
            s[o + 1] = 0;
            s[o + 2] = 0;
            s[o + 3] = 1;
            return;
        }
        for (int i = 0; i < 4; i++) {
            s[o + i] /= l;
        }
    }

    /** Negates quaternion at {@code o} when it lies in the opposite hemisphere of {@code ref}. */
    private static void alignTo(double[] s, int o, int ref) {
        double d = s[o] * s[ref] + s[o + 1] * s[ref + 1] + s[o + 2] * s[ref + 2] + s[o + 3] * s[ref + 3];
        if (d < 0.0) {
            for (int i = 0; i < 4; i++) {
                s[o + i] = -s[o + i];
            }
        }
    }

    /** out[oo..oo+2] = log(Q[a]^-1 * Q[b]) (shortest arc, half-angle rotation vector). */
    private static void relLog(double[] s, int a, int b, double[] out, int oo) {
        double ax = -s[a], ay = -s[a + 1], az = -s[a + 2], aw = s[a + 3];
        double bx = s[b], by = s[b + 1], bz = s[b + 2], bw = s[b + 3];
        double x = aw * bx + ax * bw + ay * bz - az * by;
        double y = aw * by - ax * bz + ay * bw + az * bx;
        double z = aw * bz + ax * by - ay * bx + az * bw;
        double w = aw * bw - ax * bx - ay * by - az * bz;
        if (w < 0.0) {
            x = -x;
            y = -y;
            z = -z;
            w = -w;
        }
        double sn = Math.sqrt(x * x + y * y + z * z);
        double f = sn < 1e-12 ? 1.0 : Math.atan2(sn, w) / sn;
        out[oo] = x * f;
        out[oo + 1] = y * f;
        out[oo + 2] = z * f;
    }

    /** out[oo..oo+3] = Q[q] * exp((vx, vy, vz)). */
    private static void expMul(double[] s, int q, double vx, double vy, double vz, double[] out, int oo) {
        double th = Math.sqrt(vx * vx + vy * vy + vz * vz);
        double f = th < 1e-12 ? 1.0 : Math.sin(th) / th;
        double ex = vx * f, ey = vy * f, ez = vz * f, ew = Math.cos(th);
        double qx = s[q], qy = s[q + 1], qz = s[q + 2], qw = s[q + 3];
        out[oo] = qw * ex + qx * ew + qy * ez - qz * ey;
        out[oo + 1] = qw * ey - qx * ez + qy * ew + qz * ex;
        out[oo + 2] = qw * ez + qx * ey - qy * ex + qz * ew;
        out[oo + 3] = qw * ew - qx * ex - qy * ey - qz * ez;
        normalize(out, oo);
    }

    /** out = slerp(Q[a], Q[b], t) along the shortest arc (nlerp for nearly identical inputs). */
    private static void slerp(double[] s, int a, int b, double t, double[] out, int oo) {
        double dot = s[a] * s[b] + s[a + 1] * s[b + 1] + s[a + 2] * s[b + 2] + s[a + 3] * s[b + 3];
        double sign = 1.0;
        if (dot < 0.0) {
            dot = -dot;
            sign = -1.0;
        }
        double w0;
        double w1;
        if (dot > SLERP_NLERP_THRESHOLD) {
            w0 = 1.0 - t;
            w1 = t;
        } else {
            double theta = Math.acos(dot > 1.0 ? 1.0 : dot);
            double sin = Math.sin(theta);
            w0 = Math.sin((1.0 - t) * theta) / sin;
            w1 = Math.sin(t * theta) / sin;
        }
        w1 *= sign;
        double x = w0 * s[a] + w1 * s[b];
        double y = w0 * s[a + 1] + w1 * s[b + 1];
        double z = w0 * s[a + 2] + w1 * s[b + 2];
        double w = w0 * s[a + 3] + w1 * s[b + 3];
        out[oo] = x;
        out[oo + 1] = y;
        out[oo + 2] = z;
        out[oo + 3] = w;
        normalize(out, oo);
    }
}
