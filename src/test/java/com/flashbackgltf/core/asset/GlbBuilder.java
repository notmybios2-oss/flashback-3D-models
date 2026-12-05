package com.flashbackgltf.core.asset;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * Test-only builder for small in-memory glTF/GLB documents. Reusable by integration tests to build
 * skinned and animated assets. All binary data goes into a single buffer (GLB BIN chunk, or a base64
 * data URI via {@link #buildGltfJsonWithDataUri()}).
 */
public final class GlbBuilder {

    public static final int BYTE = 5120;
    public static final int UNSIGNED_BYTE = 5121;
    public static final int SHORT = 5122;
    public static final int UNSIGNED_SHORT = 5123;
    public static final int UNSIGNED_INT = 5125;
    public static final int FLOAT = 5126;

    private final JsonObject root = new JsonObject();
    private final ByteArrayOutputStream bin = new ByteArrayOutputStream();

    public GlbBuilder() {
        JsonObject asset = new JsonObject();
        asset.addProperty("version", "2.0");
        asset.addProperty("generator", "GlbBuilder (test)");
        root.add("asset", asset);
    }

    /** Direct access to the JSON root for arbitrary tweaks. */
    public JsonObject json() {
        return root;
    }

    /** Get-or-create a top-level array such as "nodes" or "materials". */
    public JsonArray array(String key) {
        if (!root.has(key)) {
            root.add(key, new JsonArray());
        }
        return root.getAsJsonArray(key);
    }

    private int append(String key, JsonObject obj) {
        JsonArray a = array(key);
        a.add(obj);
        return a.size() - 1;
    }

    // ------------------------------------------------------------------ raw data helpers

    public static byte[] floats(float... v) {
        ByteBuffer bb = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : v) bb.putFloat(f);
        return bb.array();
    }

    public static byte[] ushorts(int... v) {
        ByteBuffer bb = ByteBuffer.allocate(v.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int s : v) bb.putShort((short) s);
        return bb.array();
    }

    public static byte[] uints(int... v) {
        ByteBuffer bb = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int s : v) bb.putInt(s);
        return bb.array();
    }

    public static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    // ------------------------------------------------------------------ buffer views / accessors

    /** Appends {@code data} (4-byte aligned) as a new bufferView. {@code byteStride} 0 = tightly packed. */
    public int addBufferView(byte[] data, int byteStride) {
        while (bin.size() % 4 != 0) bin.write(0);
        JsonObject bv = new JsonObject();
        bv.addProperty("buffer", 0);
        bv.addProperty("byteOffset", bin.size());
        bv.addProperty("byteLength", data.length);
        if (byteStride > 0) bv.addProperty("byteStride", byteStride);
        bin.writeBytes(data);
        return append("bufferViews", bv);
    }

    public int addAccessor(int bufferView, int byteOffset, int componentType, int count, String type,
            boolean normalized) {
        JsonObject a = new JsonObject();
        if (bufferView >= 0) {
            a.addProperty("bufferView", bufferView);
            if (byteOffset != 0) a.addProperty("byteOffset", byteOffset);
        }
        a.addProperty("componentType", componentType);
        a.addProperty("count", count);
        a.addProperty("type", type);
        if (normalized) a.addProperty("normalized", true);
        return append("accessors", a);
    }

    public JsonObject accessor(int index) {
        return array("accessors").get(index).getAsJsonObject();
    }

    /** Tightly packed float accessor in its own bufferView. */
    public int addFloatAccessor(String type, float... data) {
        int n = componentsOf(type);
        return addAccessor(addBufferView(floats(data), 0), 0, FLOAT, data.length / n, type, false);
    }

    /** Integer accessor (BYTE/UBYTE/SHORT/USHORT/UINT) in its own bufferView. */
    public int addIntAccessor(int componentType, String type, boolean normalized, int... data) {
        byte[] raw = switch (componentType) {
            case BYTE, UNSIGNED_BYTE -> bytes(data);
            case SHORT, UNSIGNED_SHORT -> ushorts(data);
            default -> uints(data);
        };
        int n = componentsOf(type);
        return addAccessor(addBufferView(raw, 0), 0, componentType, data.length / n, type, normalized);
    }

    public int addIndices(int... idx) {
        int max = 0;
        for (int i : idx) max = Math.max(max, i);
        return max < 65536 ? addIntAccessor(UNSIGNED_SHORT, "SCALAR", false, idx)
                : addIntAccessor(UNSIGNED_INT, "SCALAR", false, idx);
    }

    public static int componentsOf(String type) {
        return switch (type) {
            case "SCALAR" -> 1;
            case "VEC2" -> 2;
            case "VEC3" -> 3;
            case "VEC4", "MAT2" -> 4;
            case "MAT3" -> 9;
            case "MAT4" -> 16;
            default -> throw new IllegalArgumentException(type);
        };
    }

    // ------------------------------------------------------------------ scene objects

    /** Adds a mesh with one primitive. {@code indices}/{@code material} may be -1, {@code mode} -1 = default. */
    public int addMesh(String name, Map<String, Integer> attributes, int indices, int material, int mode) {
        JsonObject prim = new JsonObject();
        JsonObject attrs = new JsonObject();
        attributes.forEach(attrs::addProperty);
        prim.add("attributes", attrs);
        if (indices >= 0) prim.addProperty("indices", indices);
        if (material >= 0) prim.addProperty("material", material);
        if (mode >= 0) prim.addProperty("mode", mode);
        JsonObject mesh = new JsonObject();
        if (name != null) mesh.addProperty("name", name);
        JsonArray prims = new JsonArray();
        prims.add(prim);
        mesh.add("primitives", prims);
        return append("meshes", mesh);
    }

    public int addMaterial(JsonObject material) {
        return append("materials", material);
    }

    public int addNode(JsonObject node) {
        return append("nodes", node);
    }

    /** Convenience node: name, optional mesh (-1), optional skin (-1), children. */
    public int addNode(String name, int mesh, int skin, int... children) {
        JsonObject n = new JsonObject();
        if (name != null) n.addProperty("name", name);
        if (mesh >= 0) n.addProperty("mesh", mesh);
        if (skin >= 0) n.addProperty("skin", skin);
        if (children.length > 0) n.add("children", intArray(children));
        return addNode(n);
    }

    public JsonObject node(int index) {
        return array("nodes").get(index).getAsJsonObject();
    }

    public int addSkin(String name, int[] joints, int inverseBindMatrices, int skeleton) {
        JsonObject s = new JsonObject();
        if (name != null) s.addProperty("name", name);
        s.add("joints", intArray(joints));
        if (inverseBindMatrices >= 0) s.addProperty("inverseBindMatrices", inverseBindMatrices);
        if (skeleton >= 0) s.addProperty("skeleton", skeleton);
        return append("skins", s);
    }

    /** Starts an animation; add samplers/channels with {@link #addAnimationSampler}/{@link #addAnimationChannel}. */
    public int addAnimation(String name) {
        JsonObject a = new JsonObject();
        if (name != null) a.addProperty("name", name);
        a.add("samplers", new JsonArray());
        a.add("channels", new JsonArray());
        return append("animations", a);
    }

    public int addAnimationSampler(int animation, int input, int output, String interpolation) {
        JsonObject s = new JsonObject();
        s.addProperty("input", input);
        s.addProperty("output", output);
        if (interpolation != null) s.addProperty("interpolation", interpolation);
        JsonArray arr = array("animations").get(animation).getAsJsonObject().getAsJsonArray("samplers");
        arr.add(s);
        return arr.size() - 1;
    }

    public void addAnimationChannel(int animation, int sampler, int node, String path) {
        JsonObject c = new JsonObject();
        c.addProperty("sampler", sampler);
        JsonObject t = new JsonObject();
        t.addProperty("node", node);
        t.addProperty("path", path);
        c.add("target", t);
        array("animations").get(animation).getAsJsonObject().getAsJsonArray("channels").add(c);
    }

    /** Sets scenes[0].nodes = roots and scene = 0. */
    public void setScene(int... roots) {
        JsonObject s = new JsonObject();
        s.add("nodes", intArray(roots));
        JsonArray scenes = new JsonArray();
        scenes.add(s);
        root.add("scenes", scenes);
        root.addProperty("scene", 0);
    }

    public static JsonArray intArray(int... v) {
        JsonArray a = new JsonArray();
        for (int i : v) a.add(i);
        return a;
    }

    public static JsonArray floatArray(float... v) {
        JsonArray a = new JsonArray();
        for (float f : v) a.add(f);
        return a;
    }

    // ------------------------------------------------------------------ output

    private byte[] binPadded() {
        byte[] b = bin.toByteArray();
        int padded = (b.length + 3) & ~3;
        return java.util.Arrays.copyOf(b, padded);
    }

    private void setBuffer(String uri) {
        JsonArray buffers = new JsonArray();
        if (bin.size() > 0) {
            JsonObject b = new JsonObject();
            b.addProperty("byteLength", bin.size());
            if (uri != null) b.addProperty("uri", uri);
            buffers.add(b);
        }
        root.add("buffers", buffers);
    }

    /** Serializes a valid GLB (JSON chunk padded with spaces, BIN chunk with zeros). */
    public byte[] build() {
        setBuffer(null);
        byte[] json = new Gson().toJson(root).getBytes(StandardCharsets.UTF_8);
        int jsonPadded = (json.length + 3) & ~3;
        byte[] binData = binPadded();
        int total = 12 + 8 + jsonPadded + (binData.length > 0 ? 8 + binData.length : 0);
        ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0x46546C67).putInt(2).putInt(total);
        bb.putInt(jsonPadded).putInt(0x4E4F534A).put(json);
        for (int i = json.length; i < jsonPadded; i++) bb.put((byte) ' ');
        if (binData.length > 0) {
            bb.putInt(binData.length).putInt(0x004E4942).put(binData);
        }
        return bb.array();
    }

    /** Serializes .gltf JSON whose single buffer is a base64 data URI. */
    public byte[] buildGltfJsonWithDataUri() {
        setBuffer("data:application/octet-stream;base64," + Base64.getEncoder().encodeToString(bin.toByteArray()));
        return new Gson().toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    /** Serializes .gltf JSON referencing an external buffer {@code uri}; returns JSON, use {@link #binary()}. */
    public byte[] buildGltfJson(String bufferUri) {
        setBuffer(bufferUri);
        return new Gson().toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    /** Current binary buffer contents (unpadded). */
    public byte[] binary() {
        return bin.toByteArray();
    }
}
