package com.flashbackgltf.core.timeline;

import java.util.Locale;

/**
 * Segment interpolation of a keyframe (applies from this key to the next one), mirroring
 * Flashback's native {@code InterpolationType} set (except HERMITE).
 * <ul>
 *   <li>{@link #STEP} ("Hold"): holds the left key. Serialized as {@code "STEP"}; {@code "HOLD"} is accepted.</li>
 *   <li>{@link #LINEAR}: lerp / shortest-path slerp.</li>
 *   <li>{@link #SMOOTH}: Catmull-Rom for vectors; C1 quaternion Bezier (Catmull-Rom tangents in log space)
 *       for rotations with &gt;= 3 keys, smoothstep slerp for a lone 2-key track.</li>
 *   <li>{@link #EASE_IN} ({@code u^2}), {@link #EASE_OUT} ({@code 1-(1-u)^2}),
 *       {@link #EASE_IN_OUT} (smoothstep {@code 3u^2-2u^3}): eased lerp / slerp between the two keys.</li>
 * </ul>
 */
public enum InterpolationMode {
    STEP("Hold"),
    LINEAR("Linear"),
    SMOOTH("Smooth"),
    EASE_IN("Ease In"),
    EASE_OUT("Ease Out"),
    EASE_IN_OUT("Ease In-Out");

    private final String displayName;

    InterpolationMode(String displayName) {
        this.displayName = displayName;
    }

    /** UI label matching Flashback's naming ("Hold" for {@link #STEP}). */
    public String displayName() {
        return displayName;
    }

    /** Eased segment parameter for the two-key modes (u clamped to [0, 1]); identity for the others. */
    public double ease(double u) {
        double t = u <= 0.0 ? 0.0 : (u >= 1.0 ? 1.0 : u);
        return switch (this) {
            case EASE_IN -> t * t;
            case EASE_OUT -> 1.0 - (1.0 - t) * (1.0 - t);
            case EASE_IN_OUT -> TimelineMath.smoothstep(t);
            default -> t;
        };
    }

    /**
     * Parses a serialized name: exact or case-insensitive constant name, plus the aliases
     * {@code HOLD} (= STEP), {@code EASE_IN_OUT}/{@code EASEINOUT}/{@code EASE-IN-OUT} spellings.
     * Returns null for unknown / blank input.
     */
    public static InterpolationMode fromName(String name) {
        if (name == null) {
            return null;
        }
        String s = name.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (s.isEmpty()) {
            return null;
        }
        if (s.equals("HOLD")) {
            return STEP;
        }
        for (InterpolationMode m : values()) {
            if (m.name().equals(s) || m.name().replace("_", "").equals(s)) {
                return m;
            }
        }
        return null;
    }
}
