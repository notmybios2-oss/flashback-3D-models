package com.flashbackgltf.core.persistence;

import com.flashbackgltf.core.timeline.InterpolationMode;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Immutable global user settings ({@code <gameDir>/config/flashback_gltf.json}, M10). Pure Java: no
 * Minecraft / ImGui / ModMenu types, so both settings UIs and every unit test share one value object.
 *
 * <p><b>Scope.</b> These values drive editor UI behaviour and <i>newly created</i> props / keyframes only.
 * They never change how an existing sidecar is deserialized or evaluated ({@code GltfJson} and
 * {@code TrackEvaluator} keep {@link InterpolationMode#LINEAR} for keys without a mode), so a replay renders
 * identically on every machine regardless of its local config.
 *
 * <p><b>Keybinds.</b> Every glTF tool shortcut is {@code Alt + key}; a key is one of {@code A..Z},
 * {@code 0..9}, or {@code ""} (unbound). {@link #sanitize()} normalizes hand-edited values ({@code "t"} becomes
 * {@code "T"}, {@code "Alt+T"} / {@code "F1"} become unbound) and gives a duplicated key to the earliest
 * slot in {@link ActionSlot} order only.
 */
public record GltfUserConfig(
        String keyTranslate,
        String keyRotate,
        String keyScale,
        String keyToggleInspector,
        String keyToggleSpace,
        String keyTogglePivot,
        InterpolationMode defaultInterpolation,
        DefaultAddScope defaultAddScope,
        DefaultPivot defaultPivot,
        boolean defaultWorldSpace,
        boolean defaultAutoKey,
        boolean defaultCastShadow,
        DefaultSnap defaultSnap,
        double snapFineStep,
        double snapBlockStep,
        double snapRotateDegrees,
        double snapScaleStep,
        double frontPlaceDistance,
        boolean hotReloadEnabled,
        int hotReloadIntervalTicks,
        boolean showSelectionBox) {

    public static final int SCHEMA_VERSION = 1;

    public static final double SNAP_FINE_MIN = 0.001;
    public static final double SNAP_FINE_MAX = 16.0;
    public static final double SNAP_BLOCK_MIN = 0.01;
    public static final double SNAP_BLOCK_MAX = 64.0;
    public static final double SNAP_ROTATE_MIN = 0.5;
    public static final double SNAP_ROTATE_MAX = 180.0;
    public static final double SNAP_SCALE_MIN = 0.001;
    public static final double SNAP_SCALE_MAX = 10.0;
    public static final double FRONT_DISTANCE_MIN = 0.5;
    public static final double FRONT_DISTANCE_MAX = 64.0;
    public static final int HOT_RELOAD_TICKS_MIN = 5;
    public static final int HOT_RELOAD_TICKS_MAX = 200;

    /** Initial scope of the "Add 3D Object" dialog (World Preset always needs an explicit name). */
    public enum DefaultAddScope {
        THIS_SCENE("This Scene"), ALL_SCENES("All Scenes");

        private final String label;

        DefaultAddScope(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Initial gizmo pivot (mirrors {@code EditorUiController.PivotMode}). */
    public enum DefaultPivot {
        BOUNDS_CENTER("Bounds Center"), MODEL_ORIGIN("Model Origin");

        private final String label;

        DefaultPivot(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Initial translation snap (mirrors {@code EditorUiController.SnapMode} OFF / SIXTEENTH / BLOCK). */
    public enum DefaultSnap {
        OFF("Off"), FINE("Fine"), BLOCK("Block");

        private final String label;

        DefaultSnap(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Rebindable {@code Alt + key} actions, in duplicate-resolution priority order. */
    public enum ActionSlot {
        TRANSLATE("Translate Gizmo", "T"),
        ROTATE("Rotate Gizmo", "R"),
        SCALE("Scale Gizmo", "S"),
        TOGGLE_INSPECTOR("Toggle 3D Object Properties", "G"),
        TOGGLE_SPACE("Toggle World / Local Space", "W"),
        TOGGLE_PIVOT("Toggle Pivot (Bounds / Origin)", "P");

        private final String label;
        private final String defaultKey;

        ActionSlot(String label, String defaultKey) {
            this.label = label;
            this.defaultKey = defaultKey;
        }

        public String label() {
            return label;
        }

        public String defaultKey() {
            return defaultKey;
        }
    }

    /** Result of {@link #withActionKey}: the new config and the slot that lost its key (or null). */
    public record WithKeyResult(GltfUserConfig config, ActionSlot unbound) {
    }

    public static final GltfUserConfig DEFAULTS = new GltfUserConfig("T", "R", "S", "G", "W", "P",
            InterpolationMode.LINEAR, DefaultAddScope.THIS_SCENE, DefaultPivot.BOUNDS_CENTER, false, true, true,
            DefaultSnap.OFF, 0.0625, 1.0, 15.0, 0.0625, 3.0, true, 10, true);

    // ------------------------------------------------------------------ keys

    /**
     * One bindable key ({@code "A".."Z"}, {@code "0".."9"}) upper-cased, else {@code ""} (unbound):
     * null, blank, multi-character ({@code "Alt+T"}, {@code "F1"}) and symbols are all unbound.
     */
    public static String normalizeBindKey(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.length() != 1) {
            return "";
        }
        char c = Character.toUpperCase(s.charAt(0));
        return (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ? String.valueOf(c) : "";
    }

    /** {@code "Alt+T"}, or {@code "Unbound"} for an empty key. */
    public static String formatAltChord(String key) {
        String k = normalizeBindKey(key);
        return k.isEmpty() ? "Unbound" : "Alt+" + k;
    }

    /** The key bound to {@code slot} ({@code ""} = unbound). */
    public String key(ActionSlot slot) {
        return switch (slot) {
            case TRANSLATE -> keyTranslate;
            case ROTATE -> keyRotate;
            case SCALE -> keyScale;
            case TOGGLE_INSPECTOR -> keyToggleInspector;
            case TOGGLE_SPACE -> keyToggleSpace;
            case TOGGLE_PIVOT -> keyTogglePivot;
        };
    }

    /** The configured chord label of {@code slot} ({@code "Alt+T"} / {@code "Unbound"}). */
    public String chord(ActionSlot slot) {
        return formatAltChord(key(slot));
    }

    /** The slot bound to {@code key} (one normalized character), else null. */
    public ActionSlot slotForKey(char key) {
        if (key == 0) {
            return null;
        }
        String k = String.valueOf(Character.toUpperCase(key));
        for (ActionSlot s : ActionSlot.values()) {
            if (k.equals(key(s))) {
                return s;
            }
        }
        return null;
    }

    /**
     * Binds {@code rawKey} (normalized; invalid = unbind) to {@code slot}; any other slot holding the same
     * key is unbound and reported in {@link WithKeyResult#unbound()}.
     */
    public WithKeyResult withActionKey(ActionSlot slot, String rawKey) {
        String k = normalizeBindKey(rawKey);
        Builder b = toBuilder().key(slot, k);
        ActionSlot lost = null;
        if (!k.isEmpty()) {
            for (ActionSlot s : ActionSlot.values()) {
                if (s != slot && k.equals(key(s))) {
                    b.key(s, "");
                    lost = s;
                }
            }
        }
        return new WithKeyResult(b.build(), lost);
    }

    // ------------------------------------------------------------------ sanitize

    /**
     * A copy safe to use: keys normalized and de-duplicated (earliest {@link ActionSlot} keeps a shared key),
     * null enums replaced by their default, numbers clamped to their ranges (non-finite = default).
     */
    public GltfUserConfig sanitize() {
        Builder b = toBuilder();
        Set<String> taken = new java.util.HashSet<>();
        for (ActionSlot s : ActionSlot.values()) {
            String k = normalizeBindKey(key(s));
            if (!k.isEmpty() && !taken.add(k)) {
                k = "";
            }
            b.key(s, k);
        }
        b.defaultInterpolation = defaultInterpolation == null ? DEFAULTS.defaultInterpolation : defaultInterpolation;
        b.defaultAddScope = defaultAddScope == null ? DEFAULTS.defaultAddScope : defaultAddScope;
        b.defaultPivot = defaultPivot == null ? DEFAULTS.defaultPivot : defaultPivot;
        b.defaultSnap = defaultSnap == null ? DEFAULTS.defaultSnap : defaultSnap;
        b.snapFineStep = clamp(snapFineStep, SNAP_FINE_MIN, SNAP_FINE_MAX, DEFAULTS.snapFineStep);
        b.snapBlockStep = clamp(snapBlockStep, SNAP_BLOCK_MIN, SNAP_BLOCK_MAX, DEFAULTS.snapBlockStep);
        b.snapRotateDegrees = clamp(snapRotateDegrees, SNAP_ROTATE_MIN, SNAP_ROTATE_MAX, DEFAULTS.snapRotateDegrees);
        b.snapScaleStep = clamp(snapScaleStep, SNAP_SCALE_MIN, SNAP_SCALE_MAX, DEFAULTS.snapScaleStep);
        b.frontPlaceDistance = clamp(frontPlaceDistance, FRONT_DISTANCE_MIN, FRONT_DISTANCE_MAX,
                DEFAULTS.frontPlaceDistance);
        b.hotReloadIntervalTicks = Math.max(HOT_RELOAD_TICKS_MIN, Math.min(HOT_RELOAD_TICKS_MAX, hotReloadIntervalTicks));
        return b.build();
    }

    static double clamp(double v, double min, double max, double fallback) {
        if (!Double.isFinite(v)) {
            return fallback;
        }
        return v < min ? min : v > max ? max : v;
    }

    /** True when every value equals {@link #sanitize()}'s output. */
    public boolean isSanitized() {
        return equals(sanitize());
    }

    /** Fields that, when changed, also update the open editor session (pivot, space, Auto-Key, snap). */
    public boolean sessionDefaultsDiffer(GltfUserConfig other) {
        return other == null || defaultPivot != other.defaultPivot || defaultWorldSpace != other.defaultWorldSpace
                || defaultAutoKey != other.defaultAutoKey || defaultSnap != other.defaultSnap;
    }

    /** Enum lookup tolerant to case / dashes / spaces; null when unknown. */
    static <E extends Enum<E>> E parseEnum(Class<E> type, String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (E e : EnumSet.allOf(type)) {
            if (e.name().equals(s)) {
                return e;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ builder

    public Builder toBuilder() {
        return new Builder(this);
    }

    /** Mutable copy used by the UIs and the reader. */
    public static final class Builder {
        public String keyTranslate;
        public String keyRotate;
        public String keyScale;
        public String keyToggleInspector;
        public String keyToggleSpace;
        public String keyTogglePivot;
        public InterpolationMode defaultInterpolation;
        public DefaultAddScope defaultAddScope;
        public DefaultPivot defaultPivot;
        public boolean defaultWorldSpace;
        public boolean defaultAutoKey;
        public boolean defaultCastShadow;
        public DefaultSnap defaultSnap;
        public double snapFineStep;
        public double snapBlockStep;
        public double snapRotateDegrees;
        public double snapScaleStep;
        public double frontPlaceDistance;
        public boolean hotReloadEnabled;
        public int hotReloadIntervalTicks;
        public boolean showSelectionBox;

        Builder(GltfUserConfig c) {
            keyTranslate = c.keyTranslate;
            keyRotate = c.keyRotate;
            keyScale = c.keyScale;
            keyToggleInspector = c.keyToggleInspector;
            keyToggleSpace = c.keyToggleSpace;
            keyTogglePivot = c.keyTogglePivot;
            defaultInterpolation = c.defaultInterpolation;
            defaultAddScope = c.defaultAddScope;
            defaultPivot = c.defaultPivot;
            defaultWorldSpace = c.defaultWorldSpace;
            defaultAutoKey = c.defaultAutoKey;
            defaultCastShadow = c.defaultCastShadow;
            defaultSnap = c.defaultSnap;
            snapFineStep = c.snapFineStep;
            snapBlockStep = c.snapBlockStep;
            snapRotateDegrees = c.snapRotateDegrees;
            snapScaleStep = c.snapScaleStep;
            frontPlaceDistance = c.frontPlaceDistance;
            hotReloadEnabled = c.hotReloadEnabled;
            hotReloadIntervalTicks = c.hotReloadIntervalTicks;
            showSelectionBox = c.showSelectionBox;
        }

        public Builder key(ActionSlot slot, String key) {
            switch (slot) {
                case TRANSLATE -> keyTranslate = key;
                case ROTATE -> keyRotate = key;
                case SCALE -> keyScale = key;
                case TOGGLE_INSPECTOR -> keyToggleInspector = key;
                case TOGGLE_SPACE -> keyToggleSpace = key;
                case TOGGLE_PIVOT -> keyTogglePivot = key;
            }
            return this;
        }

        public GltfUserConfig build() {
            return new GltfUserConfig(keyTranslate, keyRotate, keyScale, keyToggleInspector, keyToggleSpace,
                    keyTogglePivot, defaultInterpolation, defaultAddScope, defaultPivot, defaultWorldSpace,
                    defaultAutoKey, defaultCastShadow, defaultSnap, snapFineStep, snapBlockStep, snapRotateDegrees,
                    snapScaleStep, frontPlaceDistance, hotReloadEnabled, hotReloadIntervalTicks, showSelectionBox);
        }
    }
}
