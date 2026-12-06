package com.flashbackgltf.core.persistence;

import com.flashbackgltf.core.timeline.InterpolationMode;
import com.flashbackgltf.core.timeline.Keyframe;
import com.flashbackgltf.core.timeline.KeyframeTrack;
import com.flashbackgltf.core.timeline.PlayMode;
import com.flashbackgltf.core.timeline.TransformKeyframe;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.TypeAdapterFactory;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Single configured Gson instance plus read/write helpers for the sidecar formats.
 *
 * <p>Write side: pretty printed, no HTML escaping, non-finite numbers rejected with
 * {@link GltfJsonException}. Read side: missing fields keep POJO defaults, unknown enum names fall
 * back to defaults, light overrides are clamped to 0..15, lists are de-nulled and keyframes sorted
 * by tick. Documents with {@code schemaVersion > 2} (or {@code < 1}) are rejected; a missing version
 * means 1. Replay sidecars are written as schema 2 (per-Flashback-scene buckets, see
 * {@link SceneBuckets}); World Preset files ({@code gltf_scenes/}) did not change and are still written
 * as schema {@value #PRESET_SCHEMA_VERSION} so older builds keep reading them.
 */
public final class GltfJson {

    public static final int CURRENT_SCHEMA_VERSION = 2;
    /** Version written into World Preset ({@code gltf_scenes/}) files; their format is unchanged. */
    public static final int PRESET_SCHEMA_VERSION = 1;
    /** Schema 1: flat {@code props} per replay. */
    public static final int LEGACY_SCHEMA_VERSION = 1;

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .setStrictness(Strictness.LEGACY_STRICT)
            .registerTypeAdapter(Vector3d.class, new Vector3dAdapter().nullSafe())
            .registerTypeAdapter(Vector3f.class, new Vector3fAdapter().nullSafe())
            .registerTypeAdapter(Quaternionf.class, new QuaternionfAdapter().nullSafe())
            // PropDefinition.collapsed is per-replay UI state (ReplayGltfState.expandedPropIds): read for
            // migration, never written (keeps shared scene files free of UI noise).
            .addSerializationExclusionStrategy(new com.google.gson.ExclusionStrategy() {
                @Override
                public boolean shouldSkipField(com.google.gson.FieldAttributes f) {
                    return f.getDeclaringClass() == PropDefinition.class && f.getName().equals("collapsed");
                }

                @Override
                public boolean shouldSkipClass(Class<?> clazz) {
                    return false;
                }
            })
            .registerTypeAdapterFactory(new LenientEnumFactory())
            .registerTypeAdapterFactory(new KeyframeFactory())
            .registerTypeAdapterFactory(new KeyframeTrackFactory())
            .registerTypeAdapterFactory(new TransformKeyframeFactory())
            .create();

    private GltfJson() {
    }

    /** The shared, thread-safe Gson configured with all sidecar adapters. */
    public static Gson gson() {
        return GSON;
    }

    // ------------------------------------------------------------------ write

    public static String toJson(ReplayGltfState state) {
        Objects.requireNonNull(state, "state");
        forEachProp(state, GltfJson::validateFinite);
        int version = state.schemaVersion;
        state.schemaVersion = CURRENT_SCHEMA_VERSION;
        try {
            JsonObject tree = GSON.toJsonTree(state).getAsJsonObject();
            JsonElement legacy = tree.get("props");
            if (legacy != null && legacy.isJsonArray() && legacy.getAsJsonArray().isEmpty()) {
                tree.remove("props"); // schema 2 keeps props in sceneBuckets; never duplicate them
            }
            return GSON.toJson(tree) + "\n";
        } catch (IllegalArgumentException e) {
            throw new GltfJsonException("Cannot serialize sidecar state: " + e.getMessage(), e);
        } finally {
            state.schemaVersion = version;
        }
    }

    /** Visits every prop stored in a replay sidecar (legacy, buckets, replay-wide, trash). */
    static void forEachProp(ReplayGltfState state, java.util.function.Consumer<PropDefinition> action) {
        visit(state.props, action);
        visit(state.replayWideProps, action);
        if (state.sceneBuckets != null) {
            for (SceneBucket b : state.sceneBuckets) {
                if (b != null) {
                    visit(b.props, action);
                }
            }
        }
        if (state.trashedSceneBuckets != null) {
            for (TrashedSceneBucket t : state.trashedSceneBuckets) {
                if (t != null) {
                    visit(t.props, action);
                }
            }
        }
    }

    private static void visit(List<PropDefinition> props, java.util.function.Consumer<PropDefinition> action) {
        if (props != null) {
            for (PropDefinition p : props) {
                action.accept(p);
            }
        }
    }

    public static String toJson(SceneGltfState state) {
        Objects.requireNonNull(state, "state");
        List<PropDefinition> props = state.props == null ? List.of() : state.props;
        for (PropDefinition p : props) {
            validateFinite(p);
        }
        return write(state);
    }

    private static String write(Object state) {
        try {
            return GSON.toJson(state) + "\n";
        } catch (IllegalArgumentException e) {
            throw new GltfJsonException("Cannot serialize sidecar state: " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ read

    public static ReplayGltfState readReplay(String json) {
        return readReplay(new StringReader(json));
    }

    public static ReplayGltfState readReplay(Reader reader) {
        JsonObject root = parseRoot(reader);
        int version = root.get("schemaVersion").getAsInt();
        ReplayGltfState state = bind(root, ReplayGltfState.class);
        state.legacyUiState = !root.has("expandedPropIds");
        state.loadedSchemaVersion = version;
        normalize(state);
        return state;
    }

    public static SceneGltfState readScene(String json) {
        return readScene(new StringReader(json));
    }

    public static SceneGltfState readScene(Reader reader) {
        JsonObject root = parseRoot(reader);
        SceneGltfState state = bind(root, SceneGltfState.class);
        normalize(state);
        return state;
    }

    private static JsonObject parseRoot(Reader reader) {
        JsonElement root;
        try {
            root = GSON.fromJson(reader, JsonElement.class);
        } catch (JsonParseException e) {
            throw new GltfJsonException("Malformed sidecar JSON: " + e.getMessage(), e);
        }
        if (root == null || !root.isJsonObject()) {
            throw new GltfJsonException("Sidecar JSON root must be an object");
        }
        JsonObject obj = root.getAsJsonObject();
        JsonElement version = obj.get("schemaVersion");
        if (version == null || version.isJsonNull()) {
            obj.addProperty("schemaVersion", LEGACY_SCHEMA_VERSION); // documented: missing means 1
            return obj;
        }
        int v;
        try {
            JsonPrimitive prim = version.getAsJsonPrimitive();
            if (!prim.isNumber()) {
                throw new NumberFormatException("not a number");
            }
            double d = prim.getAsDouble();
            if (d != Math.rint(d)) {
                throw new NumberFormatException("not an integer");
            }
            v = prim.getAsInt();
        } catch (RuntimeException e) {
            throw new GltfJsonException("Invalid schemaVersion: " + version, e);
        }
        if (v > CURRENT_SCHEMA_VERSION) {
            throw new GltfJsonException("Unsupported sidecar schemaVersion " + v
                    + " (this build supports up to " + CURRENT_SCHEMA_VERSION
                    + "); the file was written by a newer flashback-gltf");
        }
        if (v < 1) {
            throw new GltfJsonException("Invalid schemaVersion " + v + " (must be >= 1)");
        }
        return obj;
    }

    private static <T> T bind(JsonObject root, Class<T> type) {
        try {
            T value = GSON.fromJson(root, type);
            if (value == null) {
                throw new GltfJsonException("Empty sidecar document");
            }
            return value;
        } catch (JsonParseException | IllegalStateException | NumberFormatException e) {
            throw new GltfJsonException("Invalid sidecar JSON for " + type.getSimpleName() + ": " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ normalization

    static void normalize(ReplayGltfState s) {
        s.schemaVersion = CURRENT_SCHEMA_VERSION;
        s.linkedScenes = cleanStrings(s.linkedScenes);
        s.hiddenSharedPropIds = cleanStrings(s.hiddenSharedPropIds);
        s.props = cleanProps(s.props);
        s.replayWideProps = cleanProps(s.replayWideProps);
        List<SceneBucket> buckets = new ArrayList<>();
        if (s.sceneBuckets != null) {
            for (SceneBucket b : s.sceneBuckets) {
                if (b == null) {
                    continue;
                }
                b.index = Math.max(0, b.index);
                b.nameHint = b.nameHint == null ? "" : b.nameHint;
                b.props = cleanProps(b.props);
                b.hiddenSharedPropIds = cleanStrings(b.hiddenSharedPropIds);
                buckets.add(b);
            }
        }
        buckets.sort(Comparator.comparingInt(b -> b.index)); // stable: duplicates keep file order
        s.sceneBuckets = buckets;
        List<TrashedSceneBucket> trash = new ArrayList<>();
        if (s.trashedSceneBuckets != null) {
            for (TrashedSceneBucket t : s.trashedSceneBuckets) {
                if (t == null) {
                    continue;
                }
                t.nameHint = t.nameHint == null ? "" : t.nameHint;
                t.props = cleanProps(t.props);
                t.hiddenSharedPropIds = cleanStrings(t.hiddenSharedPropIds);
                trash.add(t);
            }
        }
        while (trash.size() > SceneBuckets.MAX_TRASHED) {
            trash.remove(0);
        }
        s.trashedSceneBuckets = trash;
        java.util.Set<String> expanded = new java.util.LinkedHashSet<>();
        if (s.expandedPropIds != null) {
            for (String id : s.expandedPropIds) {
                if (id != null) {
                    expanded.add(id);
                }
            }
        }
        s.expandedPropIds = expanded;
        Map<String, Integer> colours = new LinkedHashMap<>();
        if (s.trackColourOverrides != null) {
            for (Map.Entry<String, Integer> e : s.trackColourOverrides.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    colours.put(e.getKey(), e.getValue() & 0xFFFFFF);
                }
            }
        }
        s.trackColourOverrides = colours;
    }

    static void normalize(SceneGltfState s) {
        s.schemaVersion = PRESET_SCHEMA_VERSION;
        s.props = cleanProps(s.props);
    }

    private static List<String> cleanStrings(List<String> in) {
        List<String> out = new ArrayList<>();
        if (in != null) {
            for (String s : in) {
                if (s != null) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private static List<PropDefinition> cleanProps(List<PropDefinition> in) {
        List<PropDefinition> out = new ArrayList<>();
        if (in != null) {
            for (PropDefinition p : in) {
                if (p != null) {
                    normalize(p);
                    out.add(p);
                }
            }
        }
        return out;
    }

    /** Applies read-side defaults/clamping to a prop in place. */
    public static void normalize(PropDefinition p) {
        if (p.position == null) {
            p.position = new Vector3d();
        }
        if (p.rotation == null) {
            p.rotation = new Quaternionf();
        }
        if (p.scale == null) {
            p.scale = new Vector3f(1f, 1f, 1f);
        }
        if (p.textureFilter == null) {
            p.textureFilter = TextureFilter.LINEAR;
        }
        if (p.lightingMode == null) {
            p.lightingMode = LightingMode.WORLD;
        }
        if (p.playMode == null) {
            p.playMode = PlayMode.NONE;
        }
        float[] offset = new float[3];
        if (p.lightOffset != null) {
            System.arraycopy(p.lightOffset, 0, offset, 0, Math.min(3, p.lightOffset.length));
        }
        p.lightOffset = offset;
        p.blockLightOverride = clampLight(p.blockLightOverride);
        p.skyLightOverride = clampLight(p.skyLightOverride);

        List<TransformKeyframe> keys = new ArrayList<>();
        if (p.transformKeyframes != null) {
            for (TransformKeyframe k : p.transformKeyframes) {
                if (k != null) {
                    keys.add(k);
                }
            }
        }
        keys.sort(Comparator.comparingDouble(TransformKeyframe::tick));
        p.transformKeyframes = keys;

        Map<String, KeyframeTrack<Vector3f>> tracks = new LinkedHashMap<>();
        if (p.nodeRotationTracks != null) {
            for (Map.Entry<String, KeyframeTrack<Vector3f>> e : p.nodeRotationTracks.entrySet()) {
                if (e.getKey() == null || e.getValue() == null) {
                    continue;
                }
                List<Keyframe<Vector3f>> list = new ArrayList<>();
                if (e.getValue().keyframes() != null) {
                    for (Keyframe<Vector3f> k : e.getValue().keyframes()) {
                        if (k != null && k.value() != null) {
                            list.add(k);
                        }
                    }
                }
                list.sort(Comparator.comparingDouble(Keyframe::tick));
                tracks.put(e.getKey(), new KeyframeTrack<>(list));
            }
        }
        p.nodeRotationTracks = tracks;

        List<Keyframe<Boolean>> vis = new ArrayList<>();
        if (p.visibilityKeyframes != null) {
            for (Keyframe<Boolean> k : p.visibilityKeyframes) {
                if (k != null && k.value() != null) {
                    vis.add(k);
                }
            }
        }
        vis.sort(Comparator.comparingDouble(Keyframe::tick));
        p.visibilityKeyframes = vis;
    }

    /** Deep copy of a prop through the sidecar Gson representation (normalized). */
    public static PropDefinition copyProp(PropDefinition p) {
        Objects.requireNonNull(p, "prop");
        validateFinite(p);
        PropDefinition copy;
        try {
            copy = GSON.fromJson(GSON.toJsonTree(p), PropDefinition.class);
        } catch (JsonParseException | IllegalArgumentException e) {
            throw new GltfJsonException("Cannot copy prop '" + p.id + "': " + e.getMessage(), e);
        }
        normalize(copy);
        return copy;
    }

    static int clampLight(int v) {
        return Math.max(0, Math.min(15, v));
    }

    // ------------------------------------------------------------------ finite validation

    static void validateFinite(PropDefinition p) {
        if (p == null) {
            return;
        }
        String who = "prop '" + p.id + "'";
        if (p.position != null) {
            finite(who, "position", p.position.x, p.position.y, p.position.z);
        }
        if (p.rotation != null) {
            finite(who, "rotation", p.rotation.x, p.rotation.y, p.rotation.z, p.rotation.w);
        }
        if (p.scale != null) {
            finite(who, "scale", p.scale.x, p.scale.y, p.scale.z);
        }
        if (p.lightOffset != null) {
            for (float f : p.lightOffset) {
                finite(who, "lightOffset", f);
            }
        }
        finite(who, "emissiveStrength", p.emissiveStrength);
        finite(who, "clipStartTick", p.clipStartTick);
        finite(who, "clipSpeed", p.clipSpeed);
        if (p.visibleStartTick != null) {
            finite(who, "visibleStartTick", p.visibleStartTick);
        }
        if (p.visibleEndTick != null) {
            finite(who, "visibleEndTick", p.visibleEndTick);
        }
        if (p.transformKeyframes != null) {
            for (TransformKeyframe k : p.transformKeyframes) {
                if (k == null) {
                    continue;
                }
                finite(who, "transformKeyframes.tick", k.tick());
                if (k.position() != null) {
                    finite(who, "transformKeyframes.position", k.position().x, k.position().y, k.position().z);
                }
                if (k.rotation() != null) {
                    finite(who, "transformKeyframes.rotation",
                            k.rotation().x, k.rotation().y, k.rotation().z, k.rotation().w);
                }
                if (k.scale() != null) {
                    finite(who, "transformKeyframes.scale", k.scale().x, k.scale().y, k.scale().z);
                }
            }
        }
        if (p.visibilityKeyframes != null) {
            for (Keyframe<Boolean> k : p.visibilityKeyframes) {
                if (k != null) {
                    finite(who, "visibilityKeyframes.tick", k.tick());
                }
            }
        }
        if (p.nodeRotationTracks != null) {
            for (Map.Entry<String, KeyframeTrack<Vector3f>> e : p.nodeRotationTracks.entrySet()) {
                if (e.getValue() == null || e.getValue().keyframes() == null) {
                    continue;
                }
                String field = "nodeRotationTracks[" + e.getKey() + "]";
                for (Keyframe<Vector3f> k : e.getValue().keyframes()) {
                    if (k == null) {
                        continue;
                    }
                    finite(who, field + ".tick", k.tick());
                    if (k.value() != null) {
                        finite(who, field + ".value", k.value().x, k.value().y, k.value().z);
                    }
                }
            }
        }
    }

    private static void finite(String who, String field, double... values) {
        for (double v : values) {
            if (!Double.isFinite(v)) {
                throw new GltfJsonException("Cannot serialize " + who + ": field " + field
                        + " is not finite (" + v + "); JSON forbids NaN/Infinity");
            }
        }
    }

    private static void writeFinite(JsonWriter out, double v) throws IOException {
        if (!Double.isFinite(v)) {
            throw new GltfJsonException("JSON forbids non-finite value " + v);
        }
        out.value(v);
    }

    private static void writeFinite(JsonWriter out, float v) throws IOException {
        if (!Float.isFinite(v)) {
            throw new GltfJsonException("JSON forbids non-finite value " + v);
        }
        out.value(v);
    }

    // ------------------------------------------------------------------ JOML adapters

    private static double[] readNumbers(JsonReader in, int count, String what) throws IOException {
        double[] out = new double[count];
        in.beginArray();
        int i = 0;
        while (in.hasNext()) {
            double v = in.nextDouble();
            if (i < count) {
                out[i] = v;
            }
            i++;
        }
        in.endArray();
        if (i != count) {
            throw new JsonParseException(what + " must be an array of " + count + " numbers, got " + i);
        }
        return out;
    }

    private static final class Vector3dAdapter extends TypeAdapter<Vector3d> {
        @Override
        public void write(JsonWriter out, Vector3d v) throws IOException {
            out.beginArray();
            writeFinite(out, v.x);
            writeFinite(out, v.y);
            writeFinite(out, v.z);
            out.endArray();
        }

        @Override
        public Vector3d read(JsonReader in) throws IOException {
            double[] d = readNumbers(in, 3, "Vector3d");
            return new Vector3d(d[0], d[1], d[2]);
        }
    }

    private static final class Vector3fAdapter extends TypeAdapter<Vector3f> {
        @Override
        public void write(JsonWriter out, Vector3f v) throws IOException {
            out.beginArray();
            writeFinite(out, v.x);
            writeFinite(out, v.y);
            writeFinite(out, v.z);
            out.endArray();
        }

        @Override
        public Vector3f read(JsonReader in) throws IOException {
            double[] d = readNumbers(in, 3, "Vector3f");
            return new Vector3f((float) d[0], (float) d[1], (float) d[2]);
        }
    }

    private static final class QuaternionfAdapter extends TypeAdapter<Quaternionf> {
        @Override
        public void write(JsonWriter out, Quaternionf q) throws IOException {
            out.beginArray();
            writeFinite(out, q.x);
            writeFinite(out, q.y);
            writeFinite(out, q.z);
            writeFinite(out, q.w);
            out.endArray();
        }

        @Override
        public Quaternionf read(JsonReader in) throws IOException {
            double[] d = readNumbers(in, 4, "Quaternionf");
            return new Quaternionf((float) d[0], (float) d[1], (float) d[2], (float) d[3]);
        }
    }

    // ------------------------------------------------------------------ enums

    /** Enums by name; unknown / malformed names read as null (normalization substitutes defaults). */
    private static final class LenientEnumFactory implements TypeAdapterFactory {
        @Override
        public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
            Class<? super T> raw = type.getRawType();
            if (!Enum.class.isAssignableFrom(raw) || raw == Enum.class) {
                return null;
            }
            if (!raw.isEnum()) {
                raw = raw.getSuperclass(); // constant-specific class body
            }
            @SuppressWarnings({"unchecked", "rawtypes"})
            TypeAdapter<T> adapter = (TypeAdapter<T>) new LenientEnumAdapter(raw);
            return adapter;
        }
    }

    private static final class LenientEnumAdapter<E extends Enum<E>> extends TypeAdapter<E> {
        private final E[] constants;

        LenientEnumAdapter(Class<E> type) {
            this.constants = type.getEnumConstants();
        }

        @Override
        public void write(JsonWriter out, E value) throws IOException {
            if (value == null) {
                out.nullValue();
            } else {
                out.value(value.name());
            }
        }

        @Override
        public E read(JsonReader in) throws IOException {
            if (in.peek() != JsonToken.STRING) {
                in.skipValue();
                return null;
            }
            String s = in.nextString().trim();
            if (constants.length > 0 && constants[0] instanceof InterpolationMode) {
                // STEP is written as "STEP" (older builds read it); Flashback's "HOLD" and spelling
                // variants of the ease modes are accepted on read.
                @SuppressWarnings("unchecked")
                E mode = (E) InterpolationMode.fromName(s);
                return mode;
            }
            for (E c : constants) {
                if (c.name().equals(s)) {
                    return c;
                }
            }
            for (E c : constants) {
                if (c.name().equalsIgnoreCase(s)) {
                    return c;
                }
            }
            return null;
        }
    }

    // ------------------------------------------------------------------ timeline records

    private static final class TransformKeyframeFactory implements TypeAdapterFactory {
        @Override
        @SuppressWarnings("unchecked")
        public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
            if (type.getRawType() != TransformKeyframe.class) {
                return null;
            }
            TypeAdapter<Vector3d> vec3d = gson.getAdapter(Vector3d.class);
            TypeAdapter<Vector3f> vec3f = gson.getAdapter(Vector3f.class);
            TypeAdapter<Quaternionf> quat = gson.getAdapter(Quaternionf.class);
            TypeAdapter<InterpolationMode> interp = gson.getAdapter(InterpolationMode.class);
            TypeAdapter<TransformKeyframe> adapter = new TypeAdapter<>() {
                @Override
                public void write(JsonWriter out, TransformKeyframe k) throws IOException {
                    if (k == null) {
                        out.nullValue();
                        return;
                    }
                    out.beginObject();
                    out.name("tick");
                    writeFinite(out, k.tick());
                    out.name("position");
                    vec3d.write(out, k.position() == null ? new Vector3d() : k.position());
                    out.name("rotation");
                    quat.write(out, k.rotation() == null ? new Quaternionf() : k.rotation());
                    out.name("scale");
                    vec3f.write(out, k.scale() == null ? new Vector3f(1f) : k.scale());
                    out.name("interpolation");
                    interp.write(out, k.interpolation() == null ? InterpolationMode.LINEAR : k.interpolation());
                    out.endObject();
                }

                @Override
                public TransformKeyframe read(JsonReader in) throws IOException {
                    if (in.peek() == JsonToken.NULL) {
                        in.nextNull();
                        return null;
                    }
                    double tick = 0;
                    Vector3d pos = null;
                    Quaternionf rot = null;
                    Vector3f scale = null;
                    InterpolationMode mode = null;
                    in.beginObject();
                    while (in.hasNext()) {
                        switch (in.nextName()) {
                            case "tick" -> tick = in.nextDouble();
                            case "position" -> pos = vec3d.read(in);
                            case "rotation" -> rot = quat.read(in);
                            case "scale" -> scale = vec3f.read(in);
                            case "interpolation" -> mode = interp.read(in);
                            default -> in.skipValue();
                        }
                    }
                    in.endObject();
                    return new TransformKeyframe(tick,
                            pos == null ? new Vector3d() : pos,
                            rot == null ? new Quaternionf() : rot,
                            scale == null ? new Vector3f(1f, 1f, 1f) : scale,
                            mode == null ? InterpolationMode.LINEAR : mode);
                }
            };
            return (TypeAdapter<T>) adapter;
        }
    }

    private static Type typeArgument(TypeToken<?> type) {
        Type t = type.getType();
        if (t instanceof ParameterizedType pt) {
            return pt.getActualTypeArguments()[0];
        }
        return Object.class;
    }

    /** Keyframe&lt;T&gt; as {"tick":..,"value":..,"interpolation":".."}; value adapter resolved from T. */
    private static final class KeyframeFactory implements TypeAdapterFactory {
        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
            if (type.getRawType() != Keyframe.class) {
                return null;
            }
            TypeAdapter<Object> valueAdapter = (TypeAdapter<Object>) gson.getAdapter(TypeToken.get(typeArgument(type)));
            TypeAdapter<InterpolationMode> interp = gson.getAdapter(InterpolationMode.class);
            TypeAdapter<Keyframe<Object>> adapter = new TypeAdapter<>() {
                @Override
                public void write(JsonWriter out, Keyframe<Object> k) throws IOException {
                    if (k == null) {
                        out.nullValue();
                        return;
                    }
                    out.beginObject();
                    out.name("tick");
                    writeFinite(out, k.tick());
                    out.name("value");
                    valueAdapter.write(out, k.value());
                    out.name("interpolation");
                    interp.write(out, k.interpolation() == null ? InterpolationMode.LINEAR : k.interpolation());
                    out.endObject();
                }

                @Override
                public Keyframe<Object> read(JsonReader in) throws IOException {
                    if (in.peek() == JsonToken.NULL) {
                        in.nextNull();
                        return null;
                    }
                    double tick = 0;
                    Object value = null;
                    InterpolationMode mode = null;
                    in.beginObject();
                    while (in.hasNext()) {
                        switch (in.nextName()) {
                            case "tick" -> tick = in.nextDouble();
                            case "value" -> value = valueAdapter.read(in);
                            case "interpolation" -> mode = interp.read(in);
                            default -> in.skipValue();
                        }
                    }
                    in.endObject();
                    return new Keyframe<>(tick, value, mode == null ? InterpolationMode.LINEAR : mode);
                }
            };
            return (TypeAdapter) adapter;
        }
    }

    /** KeyframeTrack&lt;T&gt; as {"keyframes":[...]}; element adapter is Keyframe&lt;T&gt;. */
    private static final class KeyframeTrackFactory implements TypeAdapterFactory {
        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        public <T> TypeAdapter<T> create(Gson gson, TypeToken<T> type) {
            if (type.getRawType() != KeyframeTrack.class) {
                return null;
            }
            Type keyType = TypeToken.getParameterized(Keyframe.class, typeArgument(type)).getType();
            TypeAdapter<Keyframe<Object>> keyAdapter = (TypeAdapter<Keyframe<Object>>) gson.getAdapter(TypeToken.get(keyType));
            TypeAdapter<KeyframeTrack<Object>> adapter = new TypeAdapter<>() {
                @Override
                public void write(JsonWriter out, KeyframeTrack<Object> track) throws IOException {
                    if (track == null) {
                        out.nullValue();
                        return;
                    }
                    out.beginObject();
                    out.name("keyframes");
                    out.beginArray();
                    if (track.keyframes() != null) {
                        for (Keyframe<Object> k : track.keyframes()) {
                            keyAdapter.write(out, k);
                        }
                    }
                    out.endArray();
                    out.endObject();
                }

                @Override
                public KeyframeTrack<Object> read(JsonReader in) throws IOException {
                    if (in.peek() == JsonToken.NULL) {
                        in.nextNull();
                        return null;
                    }
                    List<Keyframe<Object>> keys = new ArrayList<>();
                    in.beginObject();
                    while (in.hasNext()) {
                        if (in.nextName().equals("keyframes") && in.peek() == JsonToken.BEGIN_ARRAY) {
                            in.beginArray();
                            while (in.hasNext()) {
                                keys.add(keyAdapter.read(in));
                            }
                            in.endArray();
                        } else {
                            in.skipValue();
                        }
                    }
                    in.endObject();
                    for (Iterator<Keyframe<Object>> it = keys.iterator(); it.hasNext();) {
                        if (it.next() == null) {
                            it.remove();
                        }
                    }
                    return new KeyframeTrack<>(keys);
                }
            };
            return (TypeAdapter) adapter;
        }
    }
}
