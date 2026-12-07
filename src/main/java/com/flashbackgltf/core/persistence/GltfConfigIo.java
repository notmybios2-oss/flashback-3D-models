package com.flashbackgltf.core.persistence;

import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultAddScope;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultPivot;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultSnap;
import com.flashbackgltf.core.timeline.InterpolationMode;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Reads / writes {@link GltfUserConfig} as pretty UTF-8 JSON (M10).
 *
 * <p><b>Lenient read.</b> A missing, unreadable or non-object file yields {@link GltfUserConfig#DEFAULTS};
 * inside a valid object every field is read on its own, so a wrong type or unknown enum value only resets
 * that field. The result is always {@link GltfUserConfig#sanitize() sanitized}.
 *
 * <p><b>Atomic write.</b> Sibling {@code <name>.tmp} then {@code Files.move(ATOMIC_MOVE)}, falling back to
 * {@code REPLACE_EXISTING} on file systems without atomic rename; the old file is never truncated in place.
 */
public final class GltfConfigIo {

    public static final String KEY_SCHEMA_VERSION = "schemaVersion";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private GltfConfigIo() {
    }

    /** The config in {@code file}, or {@link GltfUserConfig#DEFAULTS} when absent / corrupt. */
    public static GltfUserConfig load(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return GltfUserConfig.DEFAULTS;
        }
        try {
            return fromJson(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return GltfUserConfig.DEFAULTS;
        }
    }

    /** Parses JSON text (lenient per field, see class doc). */
    public static GltfUserConfig fromJson(String json) {
        JsonElement root;
        try {
            root = json == null ? null : JsonParser.parseString(json);
        } catch (JsonParseException e) {
            return GltfUserConfig.DEFAULTS;
        }
        if (root == null || !root.isJsonObject()) {
            return GltfUserConfig.DEFAULTS;
        }
        JsonObject o = root.getAsJsonObject();
        GltfUserConfig d = GltfUserConfig.DEFAULTS;
        GltfUserConfig.Builder b = d.toBuilder();
        for (ActionSlot s : ActionSlot.values()) {
            String k = str(o, keyField(s));
            if (k != null) {
                b.key(s, GltfUserConfig.normalizeBindKey(k));
            }
        }
        InterpolationMode im = InterpolationMode.fromName(str(o, "defaultInterpolation"));
        b.defaultInterpolation = im == null ? d.defaultInterpolation() : im;
        b.defaultAddScope = orDefault(GltfUserConfig.parseEnum(DefaultAddScope.class, str(o, "defaultAddScope")),
                d.defaultAddScope());
        b.defaultPivot = orDefault(GltfUserConfig.parseEnum(DefaultPivot.class,
                firstNonNull(str(o, "defaultPivot"), str(o, "defaultPivotBase"))), d.defaultPivot());
        b.defaultSnap = orDefault(GltfUserConfig.parseEnum(DefaultSnap.class,
                firstNonNull(str(o, "defaultSnap"), str(o, "defaultSnapMode"))), d.defaultSnap());
        b.defaultWorldSpace = bool(o, "defaultWorldSpace", d.defaultWorldSpace());
        b.defaultAutoKey = bool(o, "defaultAutoKey", d.defaultAutoKey());
        b.defaultCastShadow = bool(o, "defaultCastShadow", d.defaultCastShadow());
        b.snapFineStep = num(o, "snapFineStep", d.snapFineStep());
        b.snapBlockStep = num(o, "snapBlockStep", d.snapBlockStep());
        b.snapRotateDegrees = num(o, "snapRotateDegrees", d.snapRotateDegrees());
        b.snapScaleStep = num(o, "snapScaleStep", d.snapScaleStep());
        b.frontPlaceDistance = num(o, "frontPlaceDistance", d.frontPlaceDistance());
        b.hotReloadEnabled = bool(o, "hotReloadEnabled", d.hotReloadEnabled());
        double ticks = num(o, "hotReloadIntervalTicks", d.hotReloadIntervalTicks());
        b.hotReloadIntervalTicks = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, Math.round(ticks)));
        b.showSelectionBox = bool(o, "showSelectionBox", d.showSelectionBox());
        return b.build().sanitize();
    }

    /** Pretty JSON of the sanitized config (stable field order, schema version first). */
    public static String toJson(GltfUserConfig cfg) {
        GltfUserConfig c = (cfg == null ? GltfUserConfig.DEFAULTS : cfg).sanitize();
        JsonObject o = new JsonObject();
        o.addProperty(KEY_SCHEMA_VERSION, GltfUserConfig.SCHEMA_VERSION);
        for (ActionSlot s : ActionSlot.values()) {
            o.addProperty(keyField(s), c.key(s));
        }
        o.addProperty("defaultInterpolation", c.defaultInterpolation().name());
        o.addProperty("defaultAddScope", c.defaultAddScope().name());
        o.addProperty("defaultPivot", c.defaultPivot().name());
        o.addProperty("defaultWorldSpace", c.defaultWorldSpace());
        o.addProperty("defaultAutoKey", c.defaultAutoKey());
        o.addProperty("defaultCastShadow", c.defaultCastShadow());
        o.addProperty("defaultSnap", c.defaultSnap().name());
        o.addProperty("snapFineStep", c.snapFineStep());
        o.addProperty("snapBlockStep", c.snapBlockStep());
        o.addProperty("snapRotateDegrees", c.snapRotateDegrees());
        o.addProperty("snapScaleStep", c.snapScaleStep());
        o.addProperty("frontPlaceDistance", c.frontPlaceDistance());
        o.addProperty("hotReloadEnabled", c.hotReloadEnabled());
        o.addProperty("hotReloadIntervalTicks", c.hotReloadIntervalTicks());
        o.addProperty("showSelectionBox", c.showSelectionBox());
        return GSON.toJson(o) + "\n";
    }

    /** Writes {@code cfg} to {@code file} atomically (sibling {@code .tmp} + move). */
    public static void save(Path file, GltfUserConfig cfg) throws IOException {
        Path abs = file.toAbsolutePath();
        Path dir = abs.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        Path tmp = abs.resolveSibling(abs.getFileName().toString() + ".tmp");
        Files.writeString(tmp, toJson(cfg), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, abs, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** JSON field name of a keybind slot. */
    public static String keyField(ActionSlot s) {
        return switch (s) {
            case TRANSLATE -> "keyTranslate";
            case ROTATE -> "keyRotate";
            case SCALE -> "keyScale";
            case TOGGLE_INSPECTOR -> "keyToggleInspector";
            case TOGGLE_SPACE -> "keyToggleSpace";
            case TOGGLE_PIVOT -> "keyTogglePivot";
        };
    }

    private static <T> T orDefault(T v, T d) {
        return v == null ? d : v;
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static JsonPrimitive prim(JsonObject o, String name) {
        JsonElement e = o.get(name);
        return e != null && e.isJsonPrimitive() ? e.getAsJsonPrimitive() : null;
    }

    private static String str(JsonObject o, String name) {
        JsonPrimitive p = prim(o, name);
        return p != null && p.isString() ? p.getAsString() : null;
    }

    private static boolean bool(JsonObject o, String name, boolean d) {
        JsonPrimitive p = prim(o, name);
        return p != null && p.isBoolean() ? p.getAsBoolean() : d;
    }

    private static double num(JsonObject o, String name, double d) {
        JsonPrimitive p = prim(o, name);
        if (p == null) {
            return d;
        }
        if (p.isNumber()) {
            return p.getAsDouble();
        }
        if (p.isString()) {
            try {
                return Double.parseDouble(p.getAsString().trim());
            } catch (NumberFormatException e) {
                return d;
            }
        }
        return d;
    }
}
