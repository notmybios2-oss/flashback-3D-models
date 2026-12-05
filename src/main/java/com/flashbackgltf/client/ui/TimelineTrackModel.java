package com.flashbackgltf.client.ui;

import com.flashbackgltf.core.persistence.PropDefinition;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.joml.Vector3f;

/**
 * Pure model of the glTF rows appended to Flashback's {@code TimelineWindow} (Option A: native
 * collapsible rows, no {@code editor_states} entries). Flattens props into rows, lists the keys shown
 * on each row and resolves box selections. No Minecraft / ImGui types.
 *
 * <p>Row layout per prop: one parent row (merged keys of every channel); when expanded, indented
 * {@code Transform}, {@code Visibility} and {@code Bone: <joint>} sub-rows. Models with at most
 * {@value #MAX_AUTO_BONES} joints list every joint; larger rigs list only joints that have keys plus a
 * trailing {@code + Bone...} picker row.
 */
public final class TimelineTrackModel {

    /** Joint count up to which every joint gets its own sub-row automatically. */
    public static final int MAX_AUTO_BONES = 8;

    public enum RowKind { PROP, TRANSFORM, VISIBILITY, BONE, ADD_BONE }

    public enum Channel { TRANSFORM, VISIBILITY, BONE }

    /** One timeline row; {@code bone} is set for {@link RowKind#BONE} only. */
    public record Row(RowKind kind, String propId, String bone) {
        public int depth() {
            return kind == RowKind.PROP ? 0 : 1;
        }

        public boolean hasKeys() {
            return kind != RowKind.ADD_BONE;
        }
    }

    /** One concrete stored key: prop, channel, bone (BONE only) and integer replay tick. */
    public record KeyRef(String propId, Channel channel, String bone, int tick) {
        public KeyRef {
            Objects.requireNonNull(propId, "propId");
            Objects.requireNonNull(channel, "channel");
            if (channel != Channel.BONE) {
                bone = null;
            }
        }

        public KeyRef withTick(int t) {
            return new KeyRef(propId, channel, bone, t);
        }
    }

    /** A key drawn on a row: merged rows group every concrete key of the prop at that tick. */
    public record RowKey(int tick, InterpolationMode interpolation, List<KeyRef> refs) {
    }

    private TimelineTrackModel() {
    }

    /** Rounds a stored (double) tick to the timeline's integer tick. */
    public static int tickOf(double tick) {
        return (int) Math.round(tick);
    }

    // ------------------------------------------------------------------ rows

    /** Joints shown as sub-rows: all when {@code <= MAX_AUTO_BONES}, else keyed ones (model order first). */
    public static List<String> boneRows(PropDefinition p, List<String> modelBones) {
        List<String> bones = modelBones == null ? List.of() : modelBones;
        if (bones.size() <= MAX_AUTO_BONES) {
            Set<String> out = new LinkedHashSet<>(bones);
            out.addAll(keyedBones(p)); // keys on joints the model no longer has stay reachable
            return List.copyOf(out);
        }
        Set<String> keyed = keyedBones(p);
        Set<String> out = new LinkedHashSet<>();
        for (String b : bones) {
            if (keyed.contains(b)) {
                out.add(b);
            }
        }
        out.addAll(keyed);
        return List.copyOf(out);
    }

    /** True when the model has more joints than are auto-listed (a "+ Bone..." picker row is shown). */
    public static boolean needsBonePicker(List<String> modelBones) {
        return modelBones != null && modelBones.size() > MAX_AUTO_BONES;
    }

    private static Set<String> keyedBones(PropDefinition p) {
        Set<String> out = new LinkedHashSet<>();
        if (p.nodeRotationTracks != null) {
            for (Map.Entry<String, KeyframeTrack<Vector3f>> e : p.nodeRotationTracks.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue().keyframes() != null
                        && !e.getValue().keyframes().isEmpty()) {
                    out.add(e.getKey());
                }
            }
        }
        return out;
    }

    /** Flattened rows of the given props in order; {@code bonesOf} maps a prop to its model joints. */
    public static List<Row> flatten(List<PropDefinition> props, Function<PropDefinition, List<String>> bonesOf) {
        List<Row> rows = new ArrayList<>();
        for (PropDefinition p : props) {
            if (p == null || p.id == null) {
                continue;
            }
            rows.add(new Row(RowKind.PROP, p.id, null));
            if (p.collapsed) {
                continue;
            }
            rows.add(new Row(RowKind.TRANSFORM, p.id, null));
            rows.add(new Row(RowKind.VISIBILITY, p.id, null));
            List<String> model = bonesOf == null ? List.of() : bonesOf.apply(p);
            for (String b : boneRows(p, model)) {
                rows.add(new Row(RowKind.BONE, p.id, b));
            }
            if (needsBonePicker(model)) {
                rows.add(new Row(RowKind.ADD_BONE, p.id, null));
            }
        }
        return rows;
    }

    // ------------------------------------------------------------------ keys

    /** Every concrete key of a prop. */
    public static List<KeyRef> allKeys(PropDefinition p) {
        List<KeyRef> out = new ArrayList<>();
        for (TransformKeyframe k : p.transformKeyframes) {
            out.add(new KeyRef(p.id, Channel.TRANSFORM, null, tickOf(k.tick())));
        }
        for (Keyframe<Boolean> k : p.visibilityKeyframes) {
            out.add(new KeyRef(p.id, Channel.VISIBILITY, null, tickOf(k.tick())));
        }
        for (Map.Entry<String, KeyframeTrack<Vector3f>> e : p.nodeRotationTracks.entrySet()) {
            if (e.getValue() == null || e.getValue().keyframes() == null) {
                continue;
            }
            for (Keyframe<Vector3f> k : e.getValue().keyframes()) {
                out.add(new KeyRef(p.id, Channel.BONE, e.getKey(), tickOf(k.tick())));
            }
        }
        return out;
    }

    /** Keys drawn on a row, sorted by tick; the parent row merges every channel per tick. */
    public static List<RowKey> keysOf(Row row, PropDefinition p) {
        if (p == null || !row.hasKeys()) {
            return List.of();
        }
        List<RowKey> out = new ArrayList<>();
        switch (row.kind()) {
            case TRANSFORM -> {
                for (TransformKeyframe k : p.transformKeyframes) {
                    int t = tickOf(k.tick());
                    out.add(new RowKey(t, k.interpolation(), List.of(new KeyRef(p.id, Channel.TRANSFORM, null, t))));
                }
            }
            case VISIBILITY -> {
                for (Keyframe<Boolean> k : p.visibilityKeyframes) {
                    int t = tickOf(k.tick());
                    out.add(new RowKey(t, InterpolationMode.STEP, List.of(new KeyRef(p.id, Channel.VISIBILITY, null, t))));
                }
            }
            case BONE -> {
                KeyframeTrack<Vector3f> track = p.nodeRotationTracks.get(row.bone());
                if (track != null && track.keyframes() != null) {
                    for (Keyframe<Vector3f> k : track.keyframes()) {
                        int t = tickOf(k.tick());
                        out.add(new RowKey(t, k.interpolation(),
                                List.of(new KeyRef(p.id, Channel.BONE, row.bone(), t))));
                    }
                }
            }
            case PROP -> {
                TreeMap<Integer, List<KeyRef>> byTick = new TreeMap<>();
                for (KeyRef r : allKeys(p)) {
                    byTick.computeIfAbsent(r.tick(), x -> new ArrayList<>()).add(r);
                }
                for (Map.Entry<Integer, List<KeyRef>> e : byTick.entrySet()) {
                    out.add(new RowKey(e.getKey(), mergedInterpolation(p, e.getKey()), List.copyOf(e.getValue())));
                }
            }
            default -> {
            }
        }
        out.sort((a, b) -> Integer.compare(a.tick(), b.tick()));
        return out;
    }

    /** Shape of a merged key: the Transform key's interpolation, else the first bone key's, else STEP. */
    private static InterpolationMode mergedInterpolation(PropDefinition p, int tick) {
        for (TransformKeyframe k : p.transformKeyframes) {
            if (tickOf(k.tick()) == tick && k.interpolation() != null) {
                return k.interpolation();
            }
        }
        for (KeyframeTrack<Vector3f> t : p.nodeRotationTracks.values()) {
            if (t == null || t.keyframes() == null) {
                continue;
            }
            for (Keyframe<Vector3f> k : t.keyframes()) {
                if (tickOf(k.tick()) == tick && k.interpolation() != null) {
                    return k.interpolation();
                }
            }
        }
        return InterpolationMode.STEP;
    }

    /** Interpolation of one concrete key (STEP for visibility; null when the key does not exist). */
    public static InterpolationMode interpolationOf(PropDefinition p, KeyRef ref) {
        switch (ref.channel()) {
            case TRANSFORM -> {
                for (TransformKeyframe k : p.transformKeyframes) {
                    if (tickOf(k.tick()) == ref.tick()) {
                        return k.interpolation() == null ? InterpolationMode.LINEAR : k.interpolation();
                    }
                }
            }
            case VISIBILITY -> {
                for (Keyframe<Boolean> k : p.visibilityKeyframes) {
                    if (tickOf(k.tick()) == ref.tick()) {
                        return InterpolationMode.STEP;
                    }
                }
            }
            case BONE -> {
                KeyframeTrack<Vector3f> t = p.nodeRotationTracks.get(ref.bone());
                if (t != null && t.keyframes() != null) {
                    for (Keyframe<Vector3f> k : t.keyframes()) {
                        if (tickOf(k.tick()) == ref.tick()) {
                            return k.interpolation() == null ? InterpolationMode.LINEAR : k.interpolation();
                        }
                    }
                }
            }
            default -> {
            }
        }
        return null;
    }

    /** True when any of the row key's concrete keys is in {@code selected}. */
    public static boolean isSelected(RowKey key, Collection<KeyRef> selected) {
        for (KeyRef r : key.refs()) {
            if (selected.contains(r)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Concrete keys inside a box: rows {@code [rowMin, rowMax]} (indices into {@code rows}) and ticks
     * {@code [tickMin, tickMax]} (both inclusive, any order).
     */
    public static List<KeyRef> keysInBox(List<Row> rows, Function<String, PropDefinition> propById,
            int rowMin, int rowMax, int tickMin, int tickMax) {
        int r0 = Math.max(0, Math.min(rowMin, rowMax));
        int r1 = Math.min(rows.size() - 1, Math.max(rowMin, rowMax));
        int t0 = Math.min(tickMin, tickMax);
        int t1 = Math.max(tickMin, tickMax);
        Set<KeyRef> out = new LinkedHashSet<>();
        for (int i = r0; i <= r1; i++) {
            Row row = rows.get(i);
            PropDefinition p = propById.apply(row.propId());
            for (RowKey k : keysOf(row, p)) {
                if (k.tick() >= t0 && k.tick() <= t1) {
                    out.addAll(k.refs());
                }
            }
        }
        return List.copyOf(out);
    }

    /** Distinct row labels for display (used by the header renderer and tests). */
    public static String label(Row row, String propName) {
        return switch (row.kind()) {
            case PROP -> propName;
            case TRANSFORM -> "Transform";
            case VISIBILITY -> "Visibility";
            case BONE -> "Bone: " + row.bone();
            case ADD_BONE -> "+ Bone...";
        };
    }
}
