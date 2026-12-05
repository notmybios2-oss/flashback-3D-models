package com.flashbackgltf.client.render;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;

/**
 * Pure-Java image helpers: {@code javax.imageio} fallback decoding (progressive JPEG etc. that STB
 * rejects) to packed ABGR pixels, and alpha-cutoff baking. No Minecraft dependency.
 */
public final class ImageDecoding {

    /** Decoded image; {@code abgr} is row-major {@code width * height} in NativeImage ABGR layout. */
    public record Decoded(int width, int height, int[] abgr) {
    }

    private ImageDecoding() {
    }

    /** Decodes with ImageIO. Throws IOException when no reader accepts the bytes. */
    public static Decoded decodeWithImageIo(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) {
            throw new IOException("empty image");
        }
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
        if (img == null) {
            throw new IOException("no ImageIO reader for image");
        }
        int w = img.getWidth();
        int h = img.getHeight();
        int[] argb = img.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < argb.length; i++) {
            argb[i] = argbToAbgr(argb[i]);
        }
        return new Decoded(w, h, argb);
    }

    /** Swaps the red and blue channels (ARGB <-> ABGR; alpha and green stay). */
    public static int argbToAbgr(int argb) {
        return (argb & 0xFF00FF00) | ((argb >>> 16) & 0xFF) | ((argb & 0xFF) << 16);
    }

    /**
     * Bakes a glTF MASK cutoff into a pixel (alpha in bits 24-31 in both ARGB and ABGR): alpha below
     * {@code cutoff * 255} becomes 0, alpha at or above it becomes 255.
     */
    public static int bakeCutoff(int pixel, float cutoff) {
        int alpha = pixel >>> 24;
        return alpha < cutoff * 255f ? pixel & 0x00FFFFFF : pixel | 0xFF000000;
    }
}
