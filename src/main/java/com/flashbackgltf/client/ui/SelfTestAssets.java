package com.flashbackgltf.client.ui;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Tiny in-memory GLB documents for the in-game self-test and the E2E feature matrix (pure Java + Gson):
 * an off-origin box (CAD-style: geometry far from the root origin, like {@code sony camera psx.glb})
 * and a rigged two-bone column.
 */
public final class SelfTestAssets {

    /** Off-origin box min / max corner in model root space. */
    public static final float[] BOX_MIN = {2f, 3f, 4f};
    public static final float[] BOX_MAX = {3f, 5f, 6f};
    /** Bone names of {@link #riggedColumnGlb()}. */
    public static final String BONE_ROOT = "b_root";
    public static final String BONE_TIP = "b_tip";

    private static final int FLOAT = 5126;
    private static final int UNSIGNED_BYTE = 5121;
    private static final int UNSIGNED_SHORT = 5123;

    private SelfTestAssets() {
    }

    /** One box mesh whose bounds are {@link #BOX_MIN}..{@link #BOX_MAX} (center (2.5, 4, 5)). */
    public static byte[] offOriginBoxGlb() {
        Doc d = new Doc();
        float[] pos = new float[24];
        for (int i = 0; i < 8; i++) {
            pos[i * 3] = (i & 1) == 0 ? BOX_MIN[0] : BOX_MAX[0];
            pos[i * 3 + 1] = (i & 2) == 0 ? BOX_MIN[1] : BOX_MAX[1];
            pos[i * 3 + 2] = (i & 4) == 0 ? BOX_MIN[2] : BOX_MAX[2];
        }
        int p = d.floatAccessor("VEC3", pos, true);
        int idx = d.indexAccessor(0, 2, 1, 1, 2, 3, 4, 5, 6, 5, 7, 6, 0, 1, 4, 1, 5, 4,
                2, 6, 3, 3, 6, 7, 0, 4, 2, 2, 4, 6, 1, 3, 5, 3, 7, 5);
        JsonObject attrs = new JsonObject();
        attrs.addProperty("POSITION", p);
        d.mesh("OffOriginBox", attrs, idx);
        JsonObject node = new JsonObject();
        node.addProperty("name", "OffOriginBox");
        node.addProperty("mesh", 0);
        d.array("nodes").add(node);
        return d.build(new int[] {0});
    }

    /**
     * Two-bone skinned column: {@link #BONE_ROOT} at the origin, {@link #BONE_TIP} one block up; the
     * bottom vertices follow the root, the top vertices the tip (weights 1).
     */
    public static byte[] riggedColumnGlb() {
        Doc d = new Doc();
        float[] pos = {0, 0, 0, 1, 0, 0, 0, 2, 0, 1, 2, 0};
        int p = d.floatAccessor("VEC3", pos, true);
        int j = d.byteAccessor("VEC4", new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0});
        int w = d.floatAccessor("VEC4", new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0}, false);
        int idx = d.indexAccessor(0, 1, 3, 0, 3, 2);
        JsonObject attrs = new JsonObject();
        attrs.addProperty("POSITION", p);
        attrs.addProperty("JOINTS_0", j);
        attrs.addProperty("WEIGHTS_0", w);
        d.mesh("Column", attrs, idx);
        float[] ibm = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1,
            1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, -1, 0, 1};
        int ibmAcc = d.floatAccessor("MAT4", ibm, false);
        JsonArray nodes = d.array("nodes");
        JsonObject root = new JsonObject();
        root.addProperty("name", BONE_ROOT);
        JsonArray rc = new JsonArray();
        rc.add(1);
        root.add("children", rc);
        nodes.add(root);
        JsonObject tip = new JsonObject();
        tip.addProperty("name", BONE_TIP);
        JsonArray t = new JsonArray();
        t.add(0);
        t.add(1);
        t.add(0);
        tip.add("translation", t);
        nodes.add(tip);
        JsonObject mesh = new JsonObject();
        mesh.addProperty("name", "Column");
        mesh.addProperty("mesh", 0);
        mesh.addProperty("skin", 0);
        nodes.add(mesh);
        JsonObject skin = new JsonObject();
        JsonArray joints = new JsonArray();
        joints.add(0);
        joints.add(1);
        skin.add("joints", joints);
        skin.addProperty("inverseBindMatrices", ibmAcc);
        skin.addProperty("skeleton", 0);
        d.array("skins").add(skin);
        return d.build(new int[] {0, 2});
    }

    /** Minimal single-buffer GLB writer. */
    private static final class Doc {
        final JsonObject root = new JsonObject();
        final ByteArrayOutputStream bin = new ByteArrayOutputStream();

        Doc() {
            JsonObject asset = new JsonObject();
            asset.addProperty("version", "2.0");
            asset.addProperty("generator", "flashback-gltf self-test");
            root.add("asset", asset);
        }

        JsonArray array(String key) {
            if (!root.has(key)) {
                root.add(key, new JsonArray());
            }
            return root.getAsJsonArray(key);
        }

        int view(byte[] data) {
            while (bin.size() % 4 != 0) {
                bin.write(0);
            }
            JsonObject v = new JsonObject();
            v.addProperty("buffer", 0);
            v.addProperty("byteOffset", bin.size());
            v.addProperty("byteLength", data.length);
            bin.writeBytes(data);
            JsonArray a = array("bufferViews");
            a.add(v);
            return a.size() - 1;
        }

        int accessor(int view, int componentType, int count, String type) {
            JsonObject acc = new JsonObject();
            acc.addProperty("bufferView", view);
            acc.addProperty("componentType", componentType);
            acc.addProperty("count", count);
            acc.addProperty("type", type);
            JsonArray a = array("accessors");
            a.add(acc);
            return a.size() - 1;
        }

        static int width(String type) {
            return switch (type) {
                case "SCALAR" -> 1;
                case "VEC3" -> 3;
                case "VEC4" -> 4;
                case "MAT4" -> 16;
                default -> throw new IllegalArgumentException(type);
            };
        }

        int floatAccessor(String type, float[] v, boolean minMax) {
            ByteBuffer bb = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (float f : v) {
                bb.putFloat(f);
            }
            int n = width(type);
            int a = accessor(view(bb.array()), FLOAT, v.length / n, type);
            if (minMax) {
                JsonArray mn = new JsonArray();
                JsonArray mx = new JsonArray();
                for (int c = 0; c < n; c++) {
                    float lo = Float.POSITIVE_INFINITY;
                    float hi = Float.NEGATIVE_INFINITY;
                    for (int i = c; i < v.length; i += n) {
                        lo = Math.min(lo, v[i]);
                        hi = Math.max(hi, v[i]);
                    }
                    mn.add(lo);
                    mx.add(hi);
                }
                JsonObject acc = array("accessors").get(a).getAsJsonObject();
                acc.add("min", mn);
                acc.add("max", mx);
            }
            return a;
        }

        int byteAccessor(String type, byte[] v) {
            return accessor(view(v), UNSIGNED_BYTE, v.length / width(type), type);
        }

        int indexAccessor(int... idx) {
            ByteBuffer bb = ByteBuffer.allocate(idx.length * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int i : idx) {
                bb.putShort((short) i);
            }
            return accessor(view(bb.array()), UNSIGNED_SHORT, idx.length, "SCALAR");
        }

        void mesh(String name, JsonObject attrs, int indices) {
            JsonObject prim = new JsonObject();
            prim.add("attributes", attrs);
            prim.addProperty("indices", indices);
            JsonArray prims = new JsonArray();
            prims.add(prim);
            JsonObject m = new JsonObject();
            m.addProperty("name", name);
            m.add("primitives", prims);
            array("meshes").add(m);
        }

        byte[] build(int[] sceneRoots) {
            JsonObject scene = new JsonObject();
            JsonArray nodes = new JsonArray();
            for (int r : sceneRoots) {
                nodes.add(r);
            }
            scene.add("nodes", nodes);
            array("scenes").add(scene);
            root.addProperty("scene", 0);
            while (bin.size() % 4 != 0) {
                bin.write(0);
            }
            JsonObject buf = new JsonObject();
            buf.addProperty("byteLength", bin.size());
            array("buffers").add(buf);
            byte[] json = new Gson().toJson(root).getBytes(StandardCharsets.UTF_8);
            int jsonLen = (json.length + 3) & ~3;
            byte[] binBytes = bin.toByteArray();
            int total = 12 + 8 + jsonLen + 8 + binBytes.length;
            ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
            out.putInt(0x46546C67).putInt(2).putInt(total);
            out.putInt(jsonLen).putInt(0x4E4F534A).put(json);
            for (int i = json.length; i < jsonLen; i++) {
                out.put((byte) ' ');
            }
            out.putInt(binBytes.length).putInt(0x004E4942).put(binBytes);
            return out.array();
        }
    }
}
