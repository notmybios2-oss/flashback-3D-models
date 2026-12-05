package com.flashbackgltf.core.asset;

import java.util.Locale;

/** Infers image MIME types from magic bytes, declared type or file extension. */
final class ImageSniffer {

    static final String UNKNOWN = "application/octet-stream";

    private ImageSniffer() {
    }

    static String fromMagic(byte[] b) {
        if (b == null) {
            return null;
        }
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        if (b.length >= 12 && (b[0] & 0xFF) == 0xAB && b[1] == 'K' && b[2] == 'T' && b[3] == 'X'
                && b[5] == '2' && b[6] == '0') {
            return "image/ktx2";
        }
        if (b.length >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') {
            return "image/gif";
        }
        return null;
    }

    static String fromExtension(String name) {
        if (name == null) {
            return null;
        }
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".ktx2")) return "image/ktx2";
        if (n.endsWith(".gif")) return "image/gif";
        return null;
    }

    /** Magic bytes win; then the declared mimeType; then the data-URI type; then the extension. */
    static String infer(byte[] bytes, String declared, String dataUriMime, String fileName) {
        String m = fromMagic(bytes);
        if (m != null) return m;
        if (declared != null && !declared.isBlank()) return declared.toLowerCase(Locale.ROOT);
        if (dataUriMime != null && !dataUriMime.isBlank()) return dataUriMime;
        m = fromExtension(fileName);
        return m != null ? m : UNKNOWN;
    }
}
