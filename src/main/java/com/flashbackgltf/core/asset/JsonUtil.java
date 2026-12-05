package com.flashbackgltf.core.asset;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Strict, exception-translating accessors for glTF JSON. */
final class JsonUtil {

    private JsonUtil() {
    }

    static boolean has(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && !e.isJsonNull();
    }

    static JsonObject optObject(JsonObject o, String key) throws GltfLoadException {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) {
            return null;
        }
        if (!e.isJsonObject()) {
            throw new GltfLoadException("'" + key + "' must be an object");
        }
        return e.getAsJsonObject();
    }

    static JsonArray optArray(JsonObject o, String key) throws GltfLoadException {
        JsonElement e = o.get(key);
        if (e == null || e.isJsonNull()) {
            return new JsonArray();
        }
        if (!e.isJsonArray()) {
            throw new GltfLoadException("'" + key + "' must be an array");
        }
        return e.getAsJsonArray();
    }

    static JsonObject objectAt(JsonArray a, int index, String what) throws GltfLoadException {
        if (index < 0 || index >= a.size()) {
            throw new GltfLoadException(what + " index " + index + " out of range (count " + a.size() + ")");
        }
        JsonElement e = a.get(index);
        if (!e.isJsonObject()) {
            throw new GltfLoadException(what + " " + index + " must be an object");
        }
        return e.getAsJsonObject();
    }

    static double asNumber(JsonElement e, String what) throws GltfLoadException {
        if (e == null || !e.isJsonPrimitive() || !((JsonPrimitive) e).isNumber()) {
            throw new GltfLoadException("'" + what + "' must be a number");
        }
        return e.getAsDouble();
    }

    static int asInt(JsonElement e, String what) throws GltfLoadException {
        double d = asNumber(e, what);
        if (d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
            throw new GltfLoadException("'" + what + "' must be an integer, got " + d);
        }
        return (int) d;
    }

    static int optInt(JsonObject o, String key, int def) throws GltfLoadException {
        return has(o, key) ? asInt(o.get(key), key) : def;
    }

    static int reqInt(JsonObject o, String key) throws GltfLoadException {
        if (!has(o, key)) {
            throw new GltfLoadException("missing required '" + key + "'");
        }
        return asInt(o.get(key), key);
    }

    static float optFloat(JsonObject o, String key, float def) throws GltfLoadException {
        return has(o, key) ? (float) asNumber(o.get(key), key) : def;
    }

    static boolean optBool(JsonObject o, String key, boolean def) throws GltfLoadException {
        if (!has(o, key)) {
            return def;
        }
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive() || !((JsonPrimitive) e).isBoolean()) {
            throw new GltfLoadException("'" + key + "' must be a boolean");
        }
        return e.getAsBoolean();
    }

    static String optString(JsonObject o, String key, String def) throws GltfLoadException {
        if (!has(o, key)) {
            return def;
        }
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive() || !((JsonPrimitive) e).isString()) {
            throw new GltfLoadException("'" + key + "' must be a string");
        }
        return e.getAsString();
    }

    /** Fixed-length float array or a copy of {@code def} when absent. */
    static float[] optFloats(JsonObject o, String key, int length, float[] def) throws GltfLoadException {
        if (!has(o, key)) {
            return def == null ? null : def.clone();
        }
        JsonArray a = optArray(o, key);
        if (a.size() != length) {
            throw new GltfLoadException("'" + key + "' must have " + length + " elements, got " + a.size());
        }
        float[] out = new float[length];
        for (int i = 0; i < length; i++) {
            out[i] = (float) asNumber(a.get(i), key);
        }
        return out;
    }

    static int[] intArray(JsonArray a, String what) throws GltfLoadException {
        int[] out = new int[a.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = asInt(a.get(i), what);
        }
        return out;
    }
}
