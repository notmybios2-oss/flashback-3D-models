package com.flashbackgltf.core.asset;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.Locale;

/** URI helpers: data URIs, percent decoding and traversal-safe relative path normalization. */
final class UriUtil {

    private UriUtil() {
    }

    record DataUri(String mimeType, byte[] bytes) {
    }

    static boolean isDataUri(String uri) {
        return uri != null && uri.regionMatches(true, 0, "data:", 0, 5);
    }

    static DataUri decodeDataUri(String uri) throws GltfLoadException {
        int comma = uri.indexOf(',');
        if (comma < 0) {
            throw new GltfLoadException("malformed data URI (no comma)");
        }
        String meta = uri.substring(5, comma);
        String payload = uri.substring(comma + 1);
        String mime = null;
        boolean base64 = false;
        String[] parts = meta.split(";");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (i == 0 && p.contains("/")) {
                mime = p.toLowerCase(Locale.ROOT);
            } else if (p.equalsIgnoreCase("base64")) {
                base64 = true;
            }
        }
        try {
            byte[] bytes = base64 ? Base64.getMimeDecoder().decode(payload) : percentDecodeBytes(payload);
            return new DataUri(mime, bytes);
        } catch (IllegalArgumentException e) {
            throw new GltfLoadException("malformed base64 in data URI: " + e.getMessage(), e);
        }
    }

    static byte[] percentDecodeBytes(String s) throws GltfLoadException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < utf8.length; i++) {
            byte b = utf8[i];
            if (b == '%') {
                if (i + 2 >= utf8.length) {
                    throw new GltfLoadException("truncated percent escape in URI '" + s + "'");
                }
                int hi = Character.digit(utf8[i + 1], 16);
                int lo = Character.digit(utf8[i + 2], 16);
                if (hi < 0 || lo < 0) {
                    throw new GltfLoadException("invalid percent escape in URI '" + s + "'");
                }
                out.write(hi << 4 | lo);
                i += 2;
            } else {
                out.write(b);
            }
        }
        return out.toByteArray();
    }

    static String percentDecode(String s) throws GltfLoadException {
        return new String(percentDecodeBytes(s), StandardCharsets.UTF_8);
    }

    /** Strips any "?query" / "#fragment" part of a raw (still encoded) URI reference. */
    static String stripQueryAndFragment(String uri) {
        int cut = uri.length();
        int q = uri.indexOf('?');
        int h = uri.indexOf('#');
        if (q >= 0) cut = Math.min(cut, q);
        if (h >= 0) cut = Math.min(cut, h);
        return uri.substring(0, cut);
    }

    /**
     * Percent-decodes {@code rawUri} and resolves it against {@code baseDir} ('/'-separated, already
     * normalized, may be empty). Returns a normalized '/'-separated path relative to the asset root.
     * Rejects absolute paths, drive letters, schemes, NUL bytes and any ".." that escapes the root.
     */
    static String resolveRelative(String baseDir, String rawUri) throws GltfLoadException {
        if (rawUri == null || rawUri.isEmpty()) {
            throw new GltfLoadException("empty URI");
        }
        String uri = percentDecode(stripQueryAndFragment(rawUri)).replace('\\', '/');
        if (uri.isEmpty()) {
            throw new GltfLoadException("empty URI '" + rawUri + "'");
        }
        if (uri.indexOf('\0') >= 0) {
            throw new GltfLoadException("URI contains NUL: '" + rawUri + "'");
        }
        if (uri.startsWith("/")) {
            throw new GltfLoadException("absolute URI rejected: '" + rawUri + "'");
        }
        if (uri.indexOf(':') >= 0) {
            throw new GltfLoadException("URI with scheme or drive letter rejected: '" + rawUri + "'");
        }
        Deque<String> segs = new ArrayDeque<>();
        if (baseDir != null) {
            for (String s : baseDir.split("/")) {
                if (!s.isEmpty() && !s.equals(".")) {
                    segs.addLast(s);
                }
            }
        }
        for (String s : uri.split("/")) {
            if (s.isEmpty() || s.equals(".")) {
                continue;
            }
            if (s.equals("..")) {
                if (segs.isEmpty()) {
                    throw new GltfLoadException("URI escapes the asset root: '" + rawUri + "'");
                }
                segs.removeLast();
            } else {
                segs.addLast(s);
            }
        }
        if (segs.isEmpty()) {
            throw new GltfLoadException("URI resolves to the asset root itself: '" + rawUri + "'");
        }
        return String.join("/", segs);
    }

    /** Last path segment of a raw URI (for naming), or null. */
    static String fileNameOf(String rawUri) {
        if (rawUri == null || isDataUri(rawUri)) {
            return null;
        }
        String s = stripQueryAndFragment(rawUri).replace('\\', '/');
        int slash = s.lastIndexOf('/');
        String name = slash >= 0 ? s.substring(slash + 1) : s;
        try {
            name = percentDecode(name);
        } catch (GltfLoadException e) {
            // keep the raw name for display purposes
        }
        return name.isEmpty() ? null : name;
    }
}
