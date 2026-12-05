package com.flashbackgltf.core.runtime;

import com.flashbackgltf.core.timeline.PlayMode;
import com.flashbackgltf.core.timeline.TimelineMath;

/**
 * Pure mapping from a replay tick to embedded-clip time in seconds.
 *
 * <p>Let {@code elapsed = (replayTick - clipStartTick) / 20} (seconds since the clip start). The
 * clip-local time is {@code t = elapsed * speed} for {@code speed >= 0}, and
 * {@code t = duration + elapsed * speed} for {@code speed < 0} (reverse playback starts at the end).
 * <ul>
 *   <li>NONE (or null): always inactive (rest pose).</li>
 *   <li>LOOP: {@code t} wrapped into [0, duration) with floor-mod semantics, so ticks before the
 *       start and negative speeds wrap correctly. Zero duration gives 0.</li>
 *   <li>ONCE: active only when {@code elapsed >= 0} and {@code 0 <= t <= duration}; otherwise
 *       inactive (rest pose before the start and after the end).</li>
 *   <li>HOLD_LAST: {@code t} clamped to [0, duration] (before the start of a forward clip shows
 *       frame 0, after the end holds the last frame).</li>
 * </ul>
 * Inactive is reported as {@link #INACTIVE} (NaN). Non-finite inputs are inactive. The function
 * has no state, so reverse scrubbing gives the same answer as forward playback.
 */
public final class ClipTime {

    /** Sentinel for "clip not active, show the rest pose". Test with {@link #isActive(double)}. */
    public static final double INACTIVE = Double.NaN;

    private ClipTime() {
    }

    public static boolean isActive(double clipSeconds) {
        return !Double.isNaN(clipSeconds);
    }

    public static double clipSeconds(double replayTick, PlayMode mode, double clipStartTick,
            double clipSpeed, double durationSeconds) {
        if (mode == null || mode == PlayMode.NONE) {
            return INACTIVE;
        }
        if (!Double.isFinite(replayTick) || !Double.isFinite(clipStartTick) || !Double.isFinite(clipSpeed)) {
            return INACTIVE;
        }
        double dur = Double.isFinite(durationSeconds) && durationSeconds > 0.0 ? durationSeconds : 0.0;
        double elapsed = (replayTick - clipStartTick) / TimelineMath.TICKS_PER_SECOND;
        double t = clipSpeed >= 0.0 ? elapsed * clipSpeed : dur + elapsed * clipSpeed;
        switch (mode) {
            case LOOP: {
                if (dur <= 0.0) {
                    return 0.0;
                }
                double w = t - Math.floor(t / dur) * dur;
                if (!(w >= 0.0) || w >= dur) {
                    w = 0.0;
                }
                return w + 0.0;
            }
            case ONCE: {
                if (elapsed < 0.0 || t < 0.0 || t > dur) {
                    return INACTIVE;
                }
                return t + 0.0;
            }
            case HOLD_LAST: {
                if (t < 0.0) return 0.0;
                if (t > dur) return dur;
                return t + 0.0;
            }
            default:
                return INACTIVE;
        }
    }
}
