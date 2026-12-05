package com.flashbackgltf.core.asset;

import com.flashbackgltf.core.math.Bounds3f;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Decodes a glTF 2.0 JSON document (plus optional GLB BIN chunk) into a {@link GltfAsset}. */
final class GltfDocumentParser {

    /** Required extensions that change geometry/texture decoding in ways this loader cannot honour. */
    private static final Set<String> UNSUPPORTED_REQUIRED = Set.of(
            "KHR_draco_mesh_compression", "EXT_meshopt_compression", "KHR_meshopt_compression",
            "KHR_texture_basisu", "EXT_texture_webp", "EXT_texture_avif");

    private static final float[] ONE4 = {1f, 1f, 1f, 1f};
    private static final float[] ZERO3 = {0f, 0f, 0f};

    private record TextureInfo(int source, SamplerHints sampler) {
    }

    private final JsonObject root;
    private final ByteSlice glbBin;
    private final String sourceName;
    private final AssetResourceResolver resolver;

    private final List<ByteSlice> buffers = new ArrayList<>();
    private AccessorReader acc;
    private final List<SamplerHints> samplers = new ArrayList<>();
    private final List<TextureInfo> textures = new ArrayList<>();

    private GltfDocumentParser(JsonObject root, ByteSlice glbBin, String sourceName, AssetResourceResolver resolver) {
        this.root = root;
        this.glbBin = glbBin;
        this.sourceName = sourceName;
        this.resolver = resolver;
    }

    /** Parses JSON bytes; any runtime failure is translated into {@link GltfLoadException}. */
    static GltfAsset parse(byte[] jsonBytes, ByteSlice glbBin, String sourceName, AssetResourceResolver resolver)
            throws GltfLoadException {
        String name = sourceName == null ? "<memory>" : sourceName;
        try {
            if (jsonBytes == null) {
                throw new GltfLoadException("no JSON data");
            }
            int start = jsonBytes.length >= 3 && (jsonBytes[0] & 0xFF) == 0xEF && (jsonBytes[1] & 0xFF) == 0xBB
                    && (jsonBytes[2] & 0xFF) == 0xBF ? 3 : 0;
            String text = new String(jsonBytes, start, jsonBytes.length - start, StandardCharsets.UTF_8);
            JsonElement el = JsonParser.parseString(text);
            if (!el.isJsonObject()) {
                throw new GltfLoadException("glTF JSON root is not an object");
            }
            return new GltfDocumentParser(el.getAsJsonObject(), glbBin, name, resolver).run();
        } catch (GltfLoadException e) {
            throw new GltfLoadException(name + ": " + e.getMessage(), e);
        } catch (JsonParseException e) {
            throw new GltfLoadException(name + ": invalid JSON: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new GltfLoadException(name + ": malformed glTF (" + e + ")", e);
        }
    }

    private GltfAsset run() throws GltfLoadException {
        checkAsset();
        loadBuffers();
        acc = new AccessorReader(JsonUtil.optArray(root, "accessors"), JsonUtil.optArray(root, "bufferViews"),
                buffers);
        parseSamplersAndTextures();
        List<GltfImageData> images = parseImages();
        List<GltfMaterial> materials = parseMaterials();
        List<GltfMesh> meshes = parseMeshes(materials.size());
        List<GltfNode> nodes = parseNodes(meshes.size());
        List<GltfSkin> skins = parseSkins(nodes.size());
        validateSkinBindings(nodes, meshes, skins);
        List<GltfAnimation> animations = parseAnimations(nodes.size());
        int[] roots = sceneRoots(nodes);
        return new GltfAsset(sourceName, List.copyOf(meshes), List.copyOf(materials), List.copyOf(images),
                List.copyOf(nodes), List.copyOf(skins), List.copyOf(animations), roots);
    }

    // ---------------------------------------------------------------- asset / extensions

    private void checkAsset() throws GltfLoadException {
        JsonObject asset = JsonUtil.optObject(root, "asset");
        if (asset == null) {
            throw new GltfLoadException("missing 'asset' object");
        }
        String version = JsonUtil.optString(asset, "version", null);
        if (version == null || !version.startsWith("2")) {
            throw new GltfLoadException("unsupported glTF version " + version + " (need 2.x)");
        }
        String min = JsonUtil.optString(asset, "minVersion", null);
        if (min != null && !min.equals("2.0")) {
            throw new GltfLoadException("unsupported glTF minVersion " + min);
        }
        for (JsonElement e : JsonUtil.optArray(root, "extensionsRequired")) {
            String ext = e.isJsonPrimitive() ? e.getAsString() : String.valueOf(e);
            if (UNSUPPORTED_REQUIRED.contains(ext)) {
                throw new GltfLoadException("required extension not supported: " + ext);
            }
        }
    }

    // ---------------------------------------------------------------- buffers

    private byte[] readUri(String uri, String what) throws GltfLoadException {
        if (UriUtil.isDataUri(uri)) {
            return UriUtil.decodeDataUri(uri).bytes();
        }
        if (resolver == null) {
            throw new GltfLoadException(what + " references external URI '" + uri + "' but no resolver is available");
        }
        return resolver.read(uri);
    }

    private void loadBuffers() throws GltfLoadException {
        JsonArray arr = JsonUtil.optArray(root, "buffers");
        for (int i = 0; i < arr.size(); i++) {
            JsonObject b = JsonUtil.objectAt(arr, i, "buffer");
            int byteLength = JsonUtil.reqInt(b, "byteLength");
            if (byteLength < 0) {
                throw new GltfLoadException("buffer " + i + " has negative byteLength");
            }
            String uri = JsonUtil.optString(b, "uri", null);
            ByteSlice data;
            if (uri != null) {
                data = ByteSlice.of(readUri(uri, "buffer " + i));
            } else if (i == 0 && glbBin != null) {
                data = glbBin;
            } else {
                throw new GltfLoadException("buffer " + i + " has no uri and no GLB BIN chunk");
            }
            if (data.length() < byteLength) {
                throw new GltfLoadException("buffer " + i + " is truncated: " + data.length() + " < byteLength "
                        + byteLength);
            }
            buffers.add(new ByteSlice(data.array(), data.offset(), byteLength));
        }
    }

    // ---------------------------------------------------------------- textures / images

    private void parseSamplersAndTextures() throws GltfLoadException {
        JsonArray sArr = JsonUtil.optArray(root, "samplers");
        for (int i = 0; i < sArr.size(); i++) {
            JsonObject s = JsonUtil.objectAt(sArr, i, "sampler");
            samplers.add(new SamplerHints(JsonUtil.optInt(s, "magFilter", 0), JsonUtil.optInt(s, "minFilter", 0),
                    JsonUtil.optInt(s, "wrapS", SamplerHints.REPEAT), JsonUtil.optInt(s, "wrapT", SamplerHints.REPEAT)));
        }
        int imageCount = JsonUtil.optArray(root, "images").size();
        JsonArray tArr = JsonUtil.optArray(root, "textures");
        for (int i = 0; i < tArr.size(); i++) {
            JsonObject t = JsonUtil.objectAt(tArr, i, "texture");
            int source = JsonUtil.optInt(t, "source", -1);
            if (source >= imageCount || source < -1) {
                throw new GltfLoadException("texture " + i + " references missing image " + source);
            }
            int s = JsonUtil.optInt(t, "sampler", -1);
            if (s >= samplers.size() || s < -1) {
                throw new GltfLoadException("texture " + i + " references missing sampler " + s);
            }
            // Sources that only exist through KHR_texture_basisu / EXT_texture_webp etc. are ignored (source -1).
            textures.add(new TextureInfo(source, s < 0 ? SamplerHints.DEFAULT : samplers.get(s)));
        }
    }

    private List<GltfImageData> parseImages() throws GltfLoadException {
        JsonArray arr = JsonUtil.optArray(root, "images");
        List<GltfImageData> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonObject im = JsonUtil.objectAt(arr, i, "image");
            String uri = JsonUtil.optString(im, "uri", null);
            String declared = JsonUtil.optString(im, "mimeType", null);
            byte[] bytes;
            String dataMime = null;
            if (uri != null) {
                if (UriUtil.isDataUri(uri)) {
                    UriUtil.DataUri d = UriUtil.decodeDataUri(uri);
                    bytes = d.bytes();
                    dataMime = d.mimeType();
                } else {
                    bytes = readUri(uri, "image " + i);
                }
            } else if (JsonUtil.has(im, "bufferView")) {
                bytes = acc.bufferViewBytes(JsonUtil.reqInt(im, "bufferView"));
            } else {
                throw new GltfLoadException("image " + i + " has neither uri nor bufferView");
            }
            String fileName = UriUtil.fileNameOf(uri);
            String name = JsonUtil.optString(im, "name", null);
            if (name == null || name.isEmpty()) {
                name = fileName != null ? fileName : "image_" + i;
            }
            SamplerHints sampler = SamplerHints.DEFAULT;
            for (TextureInfo t : textures) {
                if (t.source() == i) {
                    sampler = t.sampler();
                    break;
                }
            }
            out.add(new GltfImageData(name, ImageSniffer.infer(bytes, declared, dataMime, fileName), bytes, sampler));
        }
        return out;
    }

    private TextureRef textureRef(JsonObject info, String scaleKey) throws GltfLoadException {
        if (info == null) {
            return null;
        }
        int ti = JsonUtil.reqInt(info, "index");
        if (ti < 0 || ti >= textures.size()) {
            throw new GltfLoadException("texture index " + ti + " out of range (count " + textures.size() + ")");
        }
        TextureInfo t = textures.get(ti);
        if (t.source() < 0) {
            return null;
        }
        float scale = scaleKey == null ? 1f : JsonUtil.optFloat(info, scaleKey, 1f);
        return new TextureRef(ti, t.source(), JsonUtil.optInt(info, "texCoord", 0), scale, t.sampler());
    }

    // ---------------------------------------------------------------- materials

    private List<GltfMaterial> parseMaterials() throws GltfLoadException {
        JsonArray arr = JsonUtil.optArray(root, "materials");
        List<GltfMaterial> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonObject m = JsonUtil.objectAt(arr, i, "material");
            String name = JsonUtil.optString(m, "name", null);
            if (name == null || name.isEmpty()) {
                name = "material_" + i;
            }
            JsonObject pbr = JsonUtil.optObject(m, "pbrMetallicRoughness");
            JsonObject pbrOrEmpty = pbr != null ? pbr : new JsonObject();
            float[] baseColor = JsonUtil.optFloats(pbrOrEmpty, "baseColorFactor", 4, ONE4);
            TextureRef baseTex = textureRef(JsonUtil.optObject(pbrOrEmpty, "baseColorTexture"), null);
            float metallic = JsonUtil.optFloat(pbrOrEmpty, "metallicFactor", 1f);
            float roughness = JsonUtil.optFloat(pbrOrEmpty, "roughnessFactor", 1f);
            TextureRef mrTex = textureRef(JsonUtil.optObject(pbrOrEmpty, "metallicRoughnessTexture"), null);
            boolean specGloss = false;

            JsonObject ext = JsonUtil.optObject(m, "extensions");
            JsonObject sg = ext == null ? null : JsonUtil.optObject(ext, "KHR_materials_pbrSpecularGlossiness");
            boolean baseColorDefault = Arrays.equals(baseColor, ONE4);
            if (sg != null && !JsonUtil.has(pbrOrEmpty, "baseColorTexture") && baseColorDefault) {
                baseColor = JsonUtil.optFloats(sg, "diffuseFactor", 4, ONE4);
                baseTex = textureRef(JsonUtil.optObject(sg, "diffuseTexture"), null);
                roughness = 1f - JsonUtil.optFloat(sg, "glossinessFactor", 1f);
                metallic = 0f;
                mrTex = null;
                specGloss = true;
            }

            String am = JsonUtil.optString(m, "alphaMode", "OPAQUE").toUpperCase(Locale.ROOT);
            AlphaMode alphaMode = switch (am) {
                case "MASK" -> AlphaMode.MASK;
                case "BLEND" -> AlphaMode.BLEND;
                default -> AlphaMode.OPAQUE;
            };
            out.add(new GltfMaterial(name, baseColor, baseTex, clamp01(metallic), clamp01(roughness), mrTex,
                    textureRef(JsonUtil.optObject(m, "normalTexture"), "scale"),
                    textureRef(JsonUtil.optObject(m, "occlusionTexture"), "strength"),
                    JsonUtil.optFloats(m, "emissiveFactor", 3, ZERO3),
                    textureRef(JsonUtil.optObject(m, "emissiveTexture"), null),
                    alphaMode, JsonUtil.optFloat(m, "alphaCutoff", 0.5f), JsonUtil.optBool(m, "doubleSided", false),
                    specGloss));
        }
        return out;
    }

    private static float clamp01(float f) {
        return Float.isNaN(f) ? 0f : Math.max(0f, Math.min(1f, f));
    }

    // ---------------------------------------------------------------- meshes

    private List<GltfMesh> parseMeshes(int materialCount) throws GltfLoadException {
        JsonArray arr = JsonUtil.optArray(root, "meshes");
        List<GltfMesh> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonObject m = JsonUtil.objectAt(arr, i, "mesh");
            String name = JsonUtil.optString(m, "name", null);
            if (name == null || name.isEmpty()) {
                name = "mesh_" + i;
            }
            JsonArray prims = JsonUtil.optArray(m, "primitives");
            List<GltfPrimitive> list = new ArrayList<>(prims.size());
            for (int p = 0; p < prims.size(); p++) {
                try {
                    GltfPrimitive prim = parsePrimitive(JsonUtil.objectAt(prims, p, "primitive"), materialCount);
                    if (prim != null) {
                        list.add(prim);
                    }
                } catch (GltfLoadException e) {
                    throw new GltfLoadException("mesh " + i + " primitive " + p + ": " + e.getMessage(), e);
                }
            }
            out.add(new GltfMesh(name, List.copyOf(list)));
        }
        return out;
    }

    private GltfPrimitive parsePrimitive(JsonObject p, int materialCount) throws GltfLoadException {
        int mode = JsonUtil.optInt(p, "mode", MeshUtil.MODE_TRIANGLES);
        if (mode != MeshUtil.MODE_TRIANGLES && mode != MeshUtil.MODE_TRIANGLE_STRIP
                && mode != MeshUtil.MODE_TRIANGLE_FAN) {
            return null; // points / lines / unknown: skipped
        }
        JsonObject attrs = JsonUtil.optObject(p, "attributes");
        if (attrs == null || !JsonUtil.has(attrs, "POSITION")) {
            throw new GltfLoadException("primitive has no POSITION attribute");
        }
        int posAcc = JsonUtil.reqInt(attrs, "POSITION");
        AccessorReader.Info posInfo = acc.info(posAcc);
        if (posInfo.components() != 3 || posInfo.cols() != 1) {
            throw new GltfLoadException("POSITION must be VEC3");
        }
        float[] positions = acc.readFloats(posAcc, false);
        int n = posInfo.count();

        int[] rawIdx;
        if (JsonUtil.has(p, "indices")) {
            int ia = JsonUtil.reqInt(p, "indices");
            AccessorReader.Info ii = acc.info(ia);
            if (ii.components() != 1) {
                throw new GltfLoadException("indices accessor must be SCALAR");
            }
            rawIdx = acc.readInts(ia);
        } else {
            rawIdx = MeshUtil.sequential(n);
        }
        for (int v : rawIdx) {
            if (v >= n) {
                throw new GltfLoadException("index " + v + " out of range (vertex count " + n + ")");
            }
        }
        int[] tris = MeshUtil.toTriangleList(mode, rawIdx);

        float[] normals = null;
        if (JsonUtil.has(attrs, "NORMAL")) {
            normals = readAttribute(attrs, "NORMAL", n, 3, false);
        }
        normals = MeshUtil.finalizeNormals(normals, positions, tris);

        float[] uv0 = JsonUtil.has(attrs, "TEXCOORD_0") ? readAttribute(attrs, "TEXCOORD_0", n, 2, false)
                : new float[n * 2];
        float[] tangents = null;
        if (JsonUtil.has(attrs, "TANGENT")) {
            AccessorReader.Info ti = acc.info(JsonUtil.reqInt(attrs, "TANGENT"));
            if (ti.components() == 4) {
                tangents = readAttribute(attrs, "TANGENT", n, 4, false);
            }
        }
        float[] colors = new float[n * 4];
        if (JsonUtil.has(attrs, "COLOR_0")) {
            AccessorReader.Info ci = acc.info(JsonUtil.reqInt(attrs, "COLOR_0"));
            int k = ci.components();
            if (k != 3 && k != 4) {
                throw new GltfLoadException("COLOR_0 must be VEC3 or VEC4");
            }
            float[] c = readAttribute(attrs, "COLOR_0", n, k, true);
            for (int v = 0; v < n; v++) {
                colors[v * 4] = c[v * k];
                colors[v * 4 + 1] = c[v * k + 1];
                colors[v * 4 + 2] = c[v * k + 2];
                colors[v * 4 + 3] = k == 4 ? c[v * k + 3] : 1f;
            }
        } else {
            Arrays.fill(colors, 1f);
        }

        int[] joints = null;
        float[] weights = null;
        if (JsonUtil.has(attrs, "JOINTS_0") && JsonUtil.has(attrs, "WEIGHTS_0")) {
            int ja = JsonUtil.reqInt(attrs, "JOINTS_0");
            AccessorReader.Info ji = acc.info(ja);
            if (ji.components() != 4 || ji.cols() != 1 || ji.count() != n) {
                throw new GltfLoadException("JOINTS_0 must be VEC4 with " + n + " elements");
            }
            joints = acc.readInts(ja);
            weights = readAttribute(attrs, "WEIGHTS_0", n, 4, true);
            for (int v = 0; v < n; v++) {
                int b = v * 4;
                double sum = 0;
                for (int k = 0; k < 4; k++) {
                    float w = weights[b + k];
                    if (!Float.isFinite(w) || w < 0f) {
                        weights[b + k] = 0f;
                        w = 0f;
                    }
                    sum += w;
                }
                if (sum > 0) {
                    for (int k = 0; k < 4; k++) {
                        weights[b + k] = (float) (weights[b + k] / sum);
                    }
                }
            }
        }

        int material = JsonUtil.optInt(p, "material", -1);
        if (material < -1 || material >= materialCount) {
            throw new GltfLoadException("material index " + material + " out of range (count " + materialCount + ")");
        }
        return new GltfPrimitive(material, positions, normals, uv0, tangents, colors, joints, weights, tris,
                Bounds3f.ofPositions(positions));
    }

    private float[] readAttribute(JsonObject attrs, String key, int count, int components, boolean forceNormalize)
            throws GltfLoadException {
        int a = JsonUtil.reqInt(attrs, key);
        AccessorReader.Info info = acc.info(a);
        if (info.components() != components || info.cols() != 1) {
            throw new GltfLoadException(key + " has type " + info.type() + ", expected " + components + " components");
        }
        if (info.count() != count) {
            throw new GltfLoadException(key + " count " + info.count() + " != POSITION count " + count);
        }
        return acc.readFloats(a, forceNormalize);
    }

    // ---------------------------------------------------------------- nodes

    private List<GltfNode> parseNodes(int meshCount) throws GltfLoadException {
        JsonArray arr = JsonUtil.optArray(root, "nodes");
        int count = arr.size();
        int skinCount = JsonUtil.optArray(root, "skins").size();
        int[] parent = new int[count];
        Arrays.fill(parent, -1);
        int[][] children = new int[count][];
        for (int i = 0; i < count; i++) {
            JsonObject nd = JsonUtil.objectAt(arr, i, "node");
            children[i] = JsonUtil.intArray(JsonUtil.optArray(nd, "children"), "children");
            for (int c : children[i]) {
                if (c < 0 || c >= count || c == i) {
                    throw new GltfLoadException("node " + i + " has invalid child " + c);
                }
                if (parent[c] != -1) {
                    throw new GltfLoadException("node " + c + " has more than one parent");
                }
                parent[c] = i;
            }
        }
        for (int i = 0; i < count; i++) {
            int steps = 0;
            for (int p = parent[i]; p != -1; p = parent[p]) {
                if (++steps > count) {
                    throw new GltfLoadException("node hierarchy contains a cycle at node " + i);
                }
            }
        }
        List<GltfNode> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            JsonObject nd = JsonUtil.objectAt(arr, i, "node");
            String name = JsonUtil.optString(nd, "name", null);
            if (name == null || name.isEmpty()) {
                name = "node_" + i;
            }
            int mesh = JsonUtil.optInt(nd, "mesh", -1);
            if (mesh < -1 || mesh >= meshCount) {
                throw new GltfLoadException("node " + i + " references missing mesh " + mesh);
            }
            int skin = JsonUtil.optInt(nd, "skin", -1);
            if (skin < -1 || skin >= skinCount) {
                throw new GltfLoadException("node " + i + " references missing skin " + skin);
            }
            Vector3f t;
            Quaternionf r;
            Vector3f s;
            Matrix4f rest;
            boolean hasMatrix = JsonUtil.has(nd, "matrix");
            if (hasMatrix) {
                float[] m = JsonUtil.optFloats(nd, "matrix", 16, null);
                rest = new Matrix4f().set(m);
                t = rest.getTranslation(new Vector3f());
                r = rest.getUnnormalizedRotation(new Quaternionf());
                if (isFinite(r) && r.lengthSquared() > 0f) {
                    r.normalize();
                } else {
                    r.identity();
                }
                s = rest.getScale(new Vector3f());
            } else {
                float[] tt = JsonUtil.optFloats(nd, "translation", 3, ZERO3);
                float[] rr = JsonUtil.optFloats(nd, "rotation", 4, new float[] {0f, 0f, 0f, 1f});
                float[] ss = JsonUtil.optFloats(nd, "scale", 3, new float[] {1f, 1f, 1f});
                t = new Vector3f(tt[0], tt[1], tt[2]);
                r = new Quaternionf(rr[0], rr[1], rr[2], rr[3]);
                if (isFinite(r) && r.lengthSquared() > 1e-12f) {
                    r.normalize();
                } else {
                    r.identity();
                }
                s = new Vector3f(ss[0], ss[1], ss[2]);
                rest = new Matrix4f().translationRotateScale(t, r, s);
            }
            out.add(new GltfNode(i, name, parent[i], children[i], mesh, skin, t, r, s, rest, hasMatrix));
        }
        return out;
    }

    private static boolean isFinite(Quaternionf q) {
        return Float.isFinite(q.x) && Float.isFinite(q.y) && Float.isFinite(q.z) && Float.isFinite(q.w);
    }

    private int[] sceneRoots(List<GltfNode> nodes) throws GltfLoadException {
        JsonArray scenes = JsonUtil.optArray(root, "scenes");
        if (scenes.size() > 0) {
            int si = JsonUtil.optInt(root, "scene", 0);
            JsonObject scene = JsonUtil.objectAt(scenes, si, "scene");
            int[] roots = JsonUtil.intArray(JsonUtil.optArray(scene, "nodes"), "scene.nodes");
            for (int r : roots) {
                if (r < 0 || r >= nodes.size()) {
                    throw new GltfLoadException("scene " + si + " references missing node " + r);
                }
            }
            return roots;
        }
        return nodes.stream().filter(nd -> nd.parent() < 0).mapToInt(GltfNode::index).toArray();
    }

    // ---------------------------------------------------------------- skins

    private List<GltfSkin> parseSkins(int nodeCount) throws GltfLoadException {
        JsonArray arr = JsonUtil.optArray(root, "skins");
        List<GltfSkin> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonObject s = JsonUtil.objectAt(arr, i, "skin");
            int[] joints = JsonUtil.intArray(JsonUtil.optArray(s, "joints"), "joints");
            for (int j : joints) {
                if (j < 0 || j >= nodeCount) {
                    throw new GltfLoadException("skin " + i + " references missing joint node " + j);
                }
            }
            Matrix4f[] ibm = new Matrix4f[joints.length];
            if (JsonUtil.has(s, "inverseBindMatrices")) {
                int a = JsonUtil.reqInt(s, "inverseBindMatrices");
                AccessorReader.Info info = acc.info(a);
                if (!"MAT4".equals(info.type()) || info.count() < joints.length) {
                    throw new GltfLoadException("skin " + i + " inverseBindMatrices must be MAT4 x " + joints.length);
                }
                float[] m = acc.readFloats(a, false);
                for (int j = 0; j < joints.length; j++) {
                    ibm[j] = new Matrix4f().set(Arrays.copyOfRange(m, j * 16, j * 16 + 16));
                }
            } else {
                for (int j = 0; j < joints.length; j++) {
                    ibm[j] = new Matrix4f();
                }
            }
            int skeleton = JsonUtil.optInt(s, "skeleton", -1);
            if (skeleton < -1 || skeleton >= nodeCount) {
                throw new GltfLoadException("skin " + i + " skeleton " + skeleton + " out of range");
            }
            String name = JsonUtil.optString(s, "name", null);
            out.add(new GltfSkin(name == null || name.isEmpty() ? "skin_" + i : name, joints, ibm, skeleton));
        }
        return out;
    }

    /** Joint indices must address the bound skin; zero-weight strays are clamped to 0, weighted ones fail. */
    private static void validateSkinBindings(List<GltfNode> nodes, List<GltfMesh> meshes, List<GltfSkin> skins)
            throws GltfLoadException {
        for (GltfNode nd : nodes) {
            if (nd.mesh() < 0 || nd.skin() < 0) {
                continue;
            }
            int jointCount = skins.get(nd.skin()).joints().length;
            for (GltfPrimitive p : meshes.get(nd.mesh()).primitives()) {
                if (!p.isSkinned()) {
                    continue;
                }
                int[] j = p.joints0();
                float[] w = p.weights0();
                for (int k = 0; k < j.length; k++) {
                    if (j[k] >= jointCount) {
                        if (w[k] > 0f) {
                            throw new GltfLoadException("node " + nd.index() + " uses joint " + j[k] + " but skin "
                                    + nd.skin() + " has " + jointCount + " joints");
                        }
                        j[k] = 0;
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- animations

    private List<GltfAnimation> parseAnimations(int nodeCount) throws GltfLoadException {
        JsonArray arr = JsonUtil.optArray(root, "animations");
        List<GltfAnimation> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonObject a = JsonUtil.objectAt(arr, i, "animation");
            String name = JsonUtil.optString(a, "name", null);
            if (name == null || name.isEmpty()) {
                name = "animation_" + i;
            }
            JsonArray samplerArr = JsonUtil.optArray(a, "samplers");
            JsonArray channelArr = JsonUtil.optArray(a, "channels");
            Map<Integer, GltfAnimation.Sampler> cache = new HashMap<>();
            List<GltfAnimation.Channel> channels = new ArrayList<>();
            float duration = 0f;
            for (int c = 0; c < channelArr.size(); c++) {
                JsonObject ch = JsonUtil.objectAt(channelArr, c, "channel");
                JsonObject target = JsonUtil.optObject(ch, "target");
                if (target == null) {
                    throw new GltfLoadException("animation " + i + " channel " + c + " has no target");
                }
                String pathName = JsonUtil.optString(target, "path", "");
                GltfAnimation.Path path = switch (pathName) {
                    case "translation" -> GltfAnimation.Path.TRANSLATION;
                    case "rotation" -> GltfAnimation.Path.ROTATION;
                    case "scale" -> GltfAnimation.Path.SCALE;
                    default -> null; // "weights" and unknown/extension paths are ignored
                };
                if (path == null || !JsonUtil.has(target, "node")) {
                    continue;
                }
                int node = JsonUtil.reqInt(target, "node");
                if (node < 0 || node >= nodeCount) {
                    throw new GltfLoadException("animation " + i + " channel " + c + " targets missing node " + node);
                }
                int si = JsonUtil.reqInt(ch, "sampler");
                int components = path == GltfAnimation.Path.ROTATION ? 4 : 3;
                int key = si * 8 + components;
                GltfAnimation.Sampler sampler = cache.get(key);
                if (sampler == null) {
                    sampler = parseSampler(JsonUtil.objectAt(samplerArr, si, "animation sampler"), components,
                            path == GltfAnimation.Path.ROTATION);
                    cache.put(key, sampler);
                }
                if (sampler.input().length > 0) {
                    duration = Math.max(duration, sampler.input()[sampler.input().length - 1]);
                }
                channels.add(new GltfAnimation.Channel(node, path, sampler));
            }
            out.add(new GltfAnimation(name, duration, List.copyOf(channels)));
        }
        return out;
    }

    private GltfAnimation.Sampler parseSampler(JsonObject s, int components, boolean rotation)
            throws GltfLoadException {
        String interp = JsonUtil.optString(s, "interpolation", "LINEAR");
        GltfAnimation.Interpolation mode = switch (interp) {
            case "STEP" -> GltfAnimation.Interpolation.STEP;
            case "CUBICSPLINE" -> GltfAnimation.Interpolation.CUBICSPLINE;
            case "LINEAR" -> GltfAnimation.Interpolation.LINEAR;
            default -> throw new GltfLoadException("unknown animation interpolation " + interp);
        };
        int inAcc = JsonUtil.reqInt(s, "input");
        AccessorReader.Info ii = acc.info(inAcc);
        if (ii.components() != 1) {
            throw new GltfLoadException("animation sampler input must be SCALAR");
        }
        float[] input = acc.readFloats(inAcc, false);
        for (int k = 0; k < input.length; k++) {
            if (!Float.isFinite(input[k]) || (k > 0 && input[k] < input[k - 1])) {
                throw new GltfLoadException("animation sampler input must be finite and ascending");
            }
        }
        int outAcc = JsonUtil.reqInt(s, "output");
        AccessorReader.Info oi = acc.info(outAcc);
        if (oi.components() != components || oi.cols() != 1) {
            throw new GltfLoadException("animation sampler output has type " + oi.type() + ", expected "
                    + components + " components");
        }
        int perKey = mode == GltfAnimation.Interpolation.CUBICSPLINE ? 3 : 1;
        if (oi.count() != input.length * perKey) {
            throw new GltfLoadException("animation sampler output count " + oi.count() + " != " + perKey + " x "
                    + input.length + " keys");
        }
        float[] output = acc.readFloats(outAcc, rotation);
        return new GltfAnimation.Sampler(mode, input, output, components);
    }
}
