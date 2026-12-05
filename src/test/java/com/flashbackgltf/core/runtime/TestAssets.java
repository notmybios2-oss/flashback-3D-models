package com.flashbackgltf.core.runtime;

import com.flashbackgltf.core.asset.GlbBuilder;
import com.flashbackgltf.core.asset.GltfAnimation;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfMesh;
import com.flashbackgltf.core.asset.GltfNode;
import com.flashbackgltf.core.asset.GltfPrimitive;
import com.flashbackgltf.core.asset.GltfSkin;
import com.flashbackgltf.core.math.Bounds3f;
import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Reusable builders for hand-made {@link GltfAsset}s (no loader involved) and synthetic, fully
 * deterministic binary fixtures (GLB bytes, embedded PNG / JPEG, multi-model zips) so every loader /
 * scene feature is covered without the optional third-party archives in {@code test_models/}.
 */
public final class TestAssets {

    private TestAssets() {
    }

    public static GltfNode trsNode(int index, String name, int parent, int[] children, int mesh, int skin,
            Vector3f t, Quaternionf r, Vector3f s) {
        Matrix4f m = new Matrix4f().translationRotateScale(t, r, s);
        return new GltfNode(index, name, parent, children, mesh, skin, new Vector3f(t), new Quaternionf(r),
                new Vector3f(s), m, false);
    }

    /** Node authored with a matrix: TRS is the JOML decomposition, restMatrix the exact original. */
    public static GltfNode matrixNode(int index, String name, int parent, int[] children, int mesh, int skin,
            Matrix4f matrix) {
        Vector3f t = matrix.getTranslation(new Vector3f());
        Vector3f s = matrix.getScale(new Vector3f());
        Quaternionf r = matrix.getNormalizedRotation(new Quaternionf());
        return new GltfNode(index, name, parent, children, mesh, skin, t, r, s, new Matrix4f(matrix), true);
    }

    public static GltfPrimitive primitive(int material, float[] positions, float[] normals, int[] joints,
            float[] weights, int[] indices) {
        int n = positions.length / 3;
        float[] uv = new float[n * 2];
        float[] colors = new float[n * 4];
        java.util.Arrays.fill(colors, 1f);
        return new GltfPrimitive(material, positions, normals, uv, null, colors, joints, weights, indices,
                Bounds3f.ofPositions(positions));
    }

    public static GltfAnimation.Sampler sampler(GltfAnimation.Interpolation interp, float[] input, float[] output,
            int components) {
        return new GltfAnimation.Sampler(interp, input, output, components);
    }

    public static float[] quatZDeg(float... degrees) {
        float[] out = new float[degrees.length * 4];
        Quaternionf q = new Quaternionf();
        for (int i = 0; i < degrees.length; i++) {
            q.rotationZ((float) Math.toRadians(degrees[i]));
            out[i * 4] = q.x;
            out[i * 4 + 1] = q.y;
            out[i * 4 + 2] = q.z;
            out[i * 4 + 3] = q.w;
        }
        return out;
    }

    /**
     * Two-bone skinned column of 6 vertices.
     * <pre>
     * 0 "Armature"    root, children [1, 3]
     * 1 "Bone0"       joint 0 at origin, child 2
     * 2 "Bone1"       joint 1 at (0,1,0)
     * 3 "SkinnedMesh" mesh 0 skin 0, translated (5,5,5) - must be ignored by skinning
     * vertices: y=0 -> 100% Bone0, y=1 -> 50/50, y=2 -> 100% Bone1; normals +X
     * clip "Bend" (2 s): Bone1 rotation LINEAR about Z 0/45/90 deg at t=0/1/2
     * clip "Lift" (1 s): Bone0 translation LINEAR (0,0,0)->(0,1,0)
     * </pre>
     */
    public static GltfAsset twoBoneSkinned() {
        float[] pos = {
            0, 0, 0, 1, 0, 0,
            0, 1, 0, 1, 1, 0,
            0, 2, 0, 1, 2, 0,
        };
        float[] nrm = {
            1, 0, 0, 1, 0, 0,
            1, 0, 0, 1, 0, 0,
            1, 0, 0, 1, 0, 0,
        };
        int[] joints = {
            0, 0, 0, 0, 0, 0, 0, 0,
            0, 1, 0, 0, 0, 1, 0, 0,
            1, 0, 0, 0, 1, 0, 0, 0,
        };
        float[] weights = {
            1, 0, 0, 0, 1, 0, 0, 0,
            0.5f, 0.5f, 0, 0, 0.5f, 0.5f, 0, 0,
            1, 0, 0, 0, 1, 0, 0, 0,
        };
        int[] indices = {0, 1, 3, 0, 3, 2, 2, 3, 5, 2, 5, 4};
        GltfPrimitive prim = primitive(0, pos, nrm, joints, weights, indices);
        GltfMesh mesh = new GltfMesh("Column", List.of(prim));

        Quaternionf id = new Quaternionf();
        Vector3f one = new Vector3f(1, 1, 1);
        List<GltfNode> nodes = List.of(
                trsNode(0, "Armature", -1, new int[] {1, 3}, -1, -1, new Vector3f(), id, one),
                trsNode(1, "Bone0", 0, new int[] {2}, -1, -1, new Vector3f(), id, one),
                trsNode(2, "Bone1", 1, new int[0], -1, -1, new Vector3f(0, 1, 0), id, one),
                trsNode(3, "SkinnedMesh", 0, new int[0], 0, 0, new Vector3f(5, 5, 5), id, one));
        GltfSkin skin = new GltfSkin("Skin", new int[] {1, 2},
                new Matrix4f[] {new Matrix4f(), new Matrix4f().translation(0, -1, 0)}, 1);

        GltfAnimation bend = new GltfAnimation("Bend", 2f, List.of(new GltfAnimation.Channel(2,
                GltfAnimation.Path.ROTATION, sampler(GltfAnimation.Interpolation.LINEAR,
                        new float[] {0, 1, 2}, quatZDeg(0, 45, 90), 4))));
        GltfAnimation lift = new GltfAnimation("Lift", 1f, List.of(new GltfAnimation.Channel(1,
                GltfAnimation.Path.TRANSLATION, sampler(GltfAnimation.Interpolation.LINEAR,
                        new float[] {0, 1}, new float[] {0, 0, 0, 0, 1, 0}, 3))));
        return new GltfAsset("twoBone", List.of(mesh), List.of(), List.of(), nodes, List.of(skin),
                List.of(bend, lift), new int[] {0});
    }

    /** The matrix used by {@link #matrixNodeAsset()}: rotateX(-90 deg) * scale(0.025). */
    public static Matrix4f sketchfabRootMatrix() {
        return new Matrix4f().rotationX((float) Math.toRadians(-90.0)).scale(0.025f);
    }

    /**
     * 0 "MatrixRoot" (matrix node, mesh 0, children [1]); 1 "Child" (TRS, translation (0,10,0),
     * rotation 30 deg about Y, mesh 0). Mesh 0 = one unskinned triangle with +Z normals.
     */
    public static GltfAsset matrixNodeAsset() {
        float[] pos = {0, 0, 0, 40, 0, 0, 0, 40, 3};
        float[] nrm = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        GltfPrimitive prim = primitive(0, pos, nrm, null, null, new int[] {0, 1, 2});
        GltfMesh mesh = new GltfMesh("Tri", List.of(prim));
        List<GltfNode> nodes = List.of(
                matrixNode(0, "MatrixRoot", -1, new int[] {1}, 0, -1, sketchfabRootMatrix()),
                trsNode(1, "Child", 0, new int[0], 0, -1, new Vector3f(0, 10, 0),
                        new Quaternionf().rotationY((float) Math.toRadians(30)), new Vector3f(1, 1, 1)));
        return new GltfAsset("matrixNode", List.of(mesh), List.of(), List.of(), nodes, List.of(), List.of(),
                new int[] {0});
    }

    // ------------------------------------------------------------------ synthetic binary fixtures

    /** Joint / clip names of {@link #riggedGlb()} (named like the real CCTV rig). */
    public static final String RIG_BONE_YAW = "b_yaw";
    public static final String RIG_BONE_PITCH = "b_pitch";
    public static final String RIG_CLIP = "Pan";
    /** Triangles in {@link #riggedGlb()} and {@link #texturedGlb(boolean)}. */
    public static final int RIGGED_TRIANGLES = 4;
    public static final int TEXTURED_TRIANGLES = 2;

    /**
     * Binary GLB: 2-bone skinned column with a 1 s LINEAR animation.
     * <pre>
     * 0 "Armature"   root, children [1, 3]
     * 1 "b_yaw"      joint 0 at origin, child 2          (clip "Pan": rotation about Y 0 -> 90 deg)
     * 2 "b_pitch"    joint 1, rest translation (0,1,0)    (clip "Pan": rotation about X 0 -> -45 deg)
     * 3 "Column"     mesh 0, skin 0
     * vertices y=0 -> 100% b_yaw, y=1 -> 50/50, y=2 -> 100% b_pitch; 4 triangles, normals +Z
     * </pre>
     */
    public static byte[] riggedGlb() {
        GlbBuilder b = new GlbBuilder();
        float[] pos = {0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0, 0, 2, 0, 1, 2, 0};
        int p = b.addFloatAccessor("VEC3", pos);
        int n = b.addFloatAccessor("VEC3", 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1);
        int j = b.addIntAccessor(GlbBuilder.UNSIGNED_BYTE, "VEC4", false,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0);
        int w = b.addFloatAccessor("VEC4",
                1, 0, 0, 0, 1, 0, 0, 0, 0.5f, 0.5f, 0, 0, 0.5f, 0.5f, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0);
        Map<String, Integer> attrs = new LinkedHashMap<>();
        attrs.put("POSITION", p);
        attrs.put("NORMAL", n);
        attrs.put("JOINTS_0", j);
        attrs.put("WEIGHTS_0", w);
        b.addMesh("Column", attrs, b.addIndices(0, 1, 3, 0, 3, 2, 2, 3, 5, 2, 5, 4), -1, -1);
        b.addNode("Armature", -1, -1, 1, 3);
        b.addNode(RIG_BONE_YAW, -1, -1, 2);
        int pitch = b.addNode(RIG_BONE_PITCH, -1, -1);
        b.node(pitch).add("translation", GlbBuilder.floatArray(0, 1, 0));
        b.addNode("Column", 0, 0);
        float[] ibm = new float[32];
        new Matrix4f().get(ibm, 0);
        new Matrix4f().translation(0, -1, 0).get(ibm, 16);
        b.addSkin("Rig", new int[] {1, 2}, b.addFloatAccessor("MAT4", ibm), 1);
        int anim = b.addAnimation(RIG_CLIP);
        Quaternionf q = new Quaternionf().rotationY((float) Math.toRadians(90));
        Quaternionf q2 = new Quaternionf().rotationX((float) Math.toRadians(-45));
        int times = b.addFloatAccessor("SCALAR", 0f, 1f);
        int yaw = b.addAnimationSampler(anim, times, b.addFloatAccessor("VEC4", 0, 0, 0, 1, q.x, q.y, q.z, q.w), "LINEAR");
        int pit = b.addAnimationSampler(anim, times,
                b.addFloatAccessor("VEC4", 0, 0, 0, 1, q2.x, q2.y, q2.z, q2.w), "LINEAR");
        b.addAnimationChannel(anim, yaw, 1, "rotation");
        b.addAnimationChannel(anim, pit, 2, "rotation");
        b.setScene(0);
        return b.build();
    }

    /**
     * Binary GLB: one textured quad (2 triangles, UVs) whose material's baseColorTexture is an image
     * embedded in a bufferView: a 4x2 PNG ({@code jpeg == false}) or JPEG.
     */
    public static byte[] texturedGlb(boolean jpeg) {
        GlbBuilder b = new GlbBuilder();
        int p = b.addFloatAccessor("VEC3", 0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0);
        int n = b.addFloatAccessor("VEC3", 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1);
        int uv = b.addFloatAccessor("VEC2", 0, 1, 1, 1, 1, 0, 0, 0);
        byte[] img = jpeg ? jpegBytes(4, 2) : pngBytes(4, 2);
        JsonObject image = new JsonObject();
        image.addProperty("bufferView", b.addBufferView(img, 0));
        image.addProperty("mimeType", jpeg ? "image/jpeg" : "image/png");
        image.addProperty("name", jpeg ? "checker_jpg" : "checker_png");
        b.array("images").add(image);
        JsonObject tex = new JsonObject();
        tex.addProperty("source", 0);
        b.array("textures").add(tex);
        JsonObject mat = new JsonObject();
        mat.addProperty("name", "Checker");
        JsonObject pbr = new JsonObject();
        JsonObject base = new JsonObject();
        base.addProperty("index", 0);
        pbr.add("baseColorTexture", base);
        mat.add("pbrMetallicRoughness", pbr);
        int m = b.addMaterial(mat);
        Map<String, Integer> attrs = new LinkedHashMap<>();
        attrs.put("POSITION", p);
        attrs.put("NORMAL", n);
        attrs.put("TEXCOORD_0", uv);
        b.addMesh("Quad", attrs, b.addIndices(0, 1, 2, 0, 2, 3), m, -1);
        b.addNode("Quad", 0, -1);
        b.setScene(0);
        return b.build();
    }

    /** Deterministic RGB checker image encoded with javax.imageio ("png" / "jpg"). */
    private static byte[] encode(int w, int h, String format) {
        BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                bi.setRGB(x, y, ((x + y) & 1) == 0 ? 0xFF2040 : 0x20C0FF);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(bi, format, out)) {
                throw new IllegalStateException("no ImageIO writer for " + format);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    public static byte[] pngBytes(int w, int h) {
        return encode(w, h, "png");
    }

    public static byte[] jpegBytes(int w, int h) {
        return encode(w, h, "jpg");
    }

    /** Writes a zip with the given entries (insertion order, fixed timestamps). Returns {@code zip}. */
    public static Path writeZip(Path zip, Map<String, byte[]> entries) {
        try {
            if (zip.getParent() != null) {
                Files.createDirectories(zip.getParent());
            }
            try (OutputStream os = Files.newOutputStream(zip); ZipOutputStream zos = new ZipOutputStream(os)) {
                for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                    ZipEntry ze = new ZipEntry(e.getKey());
                    ze.setTime(0L);
                    zos.putNextEntry(ze);
                    zos.write(e.getValue());
                    zos.closeEntry();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return zip;
    }

    /** Multi-model pack: {@code a.glb} ({@link #riggedGlb()}) + {@code sub/b.glb} (textured PNG quad) + a readme. */
    public static Path multiModelZip(Path zip) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("a.glb", riggedGlb());
        entries.put("sub/b.glb", texturedGlb(false));
        entries.put("readme.txt", "two models".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return writeZip(zip, entries);
    }
}
