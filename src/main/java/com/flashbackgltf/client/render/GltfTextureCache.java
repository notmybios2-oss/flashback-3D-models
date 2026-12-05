package com.flashbackgltf.client.render;

import com.flashbackgltf.client.FlashbackGltfClient;
import com.flashbackgltf.client.scene.AssetLifecycleListener;
import com.flashbackgltf.core.asset.GltfAsset;
import com.flashbackgltf.core.asset.GltfImageData;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

/**
 * Lazily decodes and uploads glTF images as {@link DynamicTexture}s (render thread only).
 *
 * <p>Decode: {@code NativeImage.read(bytes)} first, then the {@code javax.imageio} fallback
 * ({@link ImageDecoding}) for images STB rejects (e.g. progressive JPEG). Undecodable images map to
 * the built-in 1x1 white texture. MASK materials whose {@code alphaCutoff != 0.1} get a separate
 * texture variant with the cutoff baked into the alpha channel. Textures are released with
 * {@code TextureManager.release} (which closes the registered texture itself) when their asset is unloaded
 * (hot-reload) or everything is unloaded (replay close / shutdown). Every upload gets a unique
 * identifier, so a reloaded asset never aliases a stale texture.
 */
public final class GltfTextureCache implements AssetLifecycleListener {

    private record Entry(Identifier id, DynamicTexture texture) {
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private final Map<String, List<String>> keysByAsset = new HashMap<>();
    private Entry white;
    private long serial;
    private int generation;

    public GltfTextureCache() {
    }

    /** Incremented whenever textures are released; render-type caches keyed on identifiers must be dropped. */
    public int generation() {
        return generation;
    }

    /** Built-in 1x1 opaque white texture (uploaded on first use). */
    public Identifier white() {
        Entry w = white;
        if (w == null) {
            NativeImage img = new NativeImage(1, 1, false);
            try {
                img.setPixelABGR(0, 0, 0xFFFFFFFF);
            } catch (RuntimeException ex) {
                img.close();
                throw ex;
            }
            w = upload("builtin/white", img);
            white = w;
        }
        return w.id();
    }

    /**
     * Texture for image {@code imageIndex} of {@code asset}; {@code bakedCutoff} is NaN for the plain
     * image or the MASK cutoff to bake. Returns {@link #white()} when the image is missing or fails to decode.
     */
    public Identifier texture(String assetKey, GltfAsset asset, int imageIndex, float bakedCutoff) {
        if (asset == null || asset.images() == null || imageIndex < 0 || imageIndex >= asset.images().size()) {
            return white();
        }
        boolean bake = !Float.isNaN(bakedCutoff);
        String key = assetKey + "|" + imageIndex + (bake ? "|c" + Float.floatToIntBits(bakedCutoff) : "");
        Entry e = entries.get(key);
        if (e != null) {
            return e.id();
        }
        GltfImageData data = asset.images().get(imageIndex);
        Identifier id;
        try {
            NativeImage img = decode(data == null ? null : data.bytes());
            if (bake) {
                try {
                    bakeCutoff(img, bakedCutoff);
                } catch (RuntimeException ex) {
                    img.close(); // never leak native pixels before DynamicTexture takes ownership
                    throw ex;
                }
            }
            e = upload(sanitize(assetKey) + "/img" + imageIndex + (bake ? "_cutoff" : ""), img);
            id = e.id();
        } catch (IOException | RuntimeException ex) {
            FlashbackGltfClient.LOGGER.warn("glTF image {} of {} could not be decoded ({}); using white",
                    imageIndex, assetKey, ex.toString());
            e = new Entry(white(), null);
            id = e.id();
        }
        entries.put(key, e);
        keysByAsset.computeIfAbsent(assetKey, k -> new ArrayList<>()).add(key);
        return id;
    }

    static NativeImage decode(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) {
            throw new IOException("image has no bytes");
        }
        try {
            return NativeImage.read(bytes);
        } catch (IOException | RuntimeException stbFailure) {
            ImageDecoding.Decoded d = ImageDecoding.decodeWithImageIo(bytes);
            NativeImage img = new NativeImage(d.width(), d.height(), false);
            try {
                int[] px = d.abgr();
                for (int y = 0, i = 0; y < d.height(); y++) {
                    for (int x = 0; x < d.width(); x++, i++) {
                        img.setPixelABGR(x, y, px[i]);
                    }
                }
            } catch (RuntimeException copyFailure) {
                img.close(); // native memory is not GC-managed
                throw copyFailure;
            }
            return img;
        }
    }

    private static void bakeCutoff(NativeImage img, float cutoff) {
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                img.setPixel(x, y, ImageDecoding.bakeCutoff(img.getPixel(x, y), cutoff));
            }
        }
    }

    /** Takes ownership of {@code img}: on any failure before registration the image / texture is closed. */
    private Entry upload(String path, NativeImage img) {
        Identifier id;
        DynamicTexture tex;
        try {
            id = Identifier.fromNamespaceAndPath(GltfPipelines.NAMESPACE, "gltf/" + path + "_" + (serial++));
            tex = new DynamicTexture(id::toString, img);
        } catch (RuntimeException ex) {
            img.close();
            throw ex;
        }
        try {
            tex.upload();
            Minecraft.getInstance().getTextureManager().register(id, tex);
        } catch (RuntimeException ex) {
            tex.close(); // not registered: TextureManager will never close it (closes the NativeImage too)
            throw ex;
        }
        return new Entry(id, tex);
    }

    /** Lower-case {@code [a-z0-9_/.-]} identifier path segment. */
    static String sanitize(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            sb.append((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' ? c : '_');
        }
        return sb.isEmpty() ? "asset" : sb.toString();
    }

    private static void release(Entry e) {
        if (e == null || e.texture() == null) {
            return;
        }
        // TextureManager.release(id) removes the registration and closes the texture itself
        // (safeClose -> AbstractTexture.close, javap-verified): closing again would double-free.
        try {
            TextureManager tm = Minecraft.getInstance().getTextureManager();
            tm.release(e.id());
        } catch (RuntimeException ex) {
            FlashbackGltfClient.LOGGER.warn("glTF texture release failed for {}; closing directly", e.id(), ex);
            try {
                e.texture().close();
            } catch (RuntimeException closeEx) {
                FlashbackGltfClient.LOGGER.debug("glTF texture close failed for {}", e.id(), closeEx);
            }
        }
    }

    @Override
    public void onAssetUnloaded(String assetKey) {
        List<String> keys = keysByAsset.remove(assetKey);
        if (keys == null) {
            return;
        }
        for (String k : keys) {
            release(entries.remove(k));
        }
        generation++;
    }

    @Override
    public void onAllAssetsUnloaded() {
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext();) {
            release(it.next());
            it.remove();
        }
        keysByAsset.clear();
        release(white);
        white = null;
        generation++;
    }
}
