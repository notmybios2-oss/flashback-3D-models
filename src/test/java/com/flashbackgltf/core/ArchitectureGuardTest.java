package com.flashbackgltf.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Enforces the core package rules from CLAUDE.md: {@code com.flashbackgltf.core.**} main code may
 * only depend on the JDK ({@code java.*}), Gson, JOML and itself, and must stay deterministic
 * (no wall clock, no randomness) except for file mtime polling in persistence/FileStampTracker.
 */
class ArchitectureGuardTest {

    static final List<String> FORBIDDEN_ROOTS = List.of(
            "net.minecraft.", "com.mojang.", "net.fabricmc.", "com.moulberry.", "imgui.",
            "net.irisshaders.", "net.caffeinemc.", "org.lwjgl.", "com.terraformersmc.",
            "com.flashbackgltf.client.", "com.flashbackgltf.mixin.");

    static final List<String> ALLOWED_IMPORT_ROOTS = List.of(
            "java.", "com.google.gson.", "org.joml.", "com.flashbackgltf.core.");

    static final List<Pattern> WALL_CLOCK = List.of(
            Pattern.compile("\\bSystem\\s*\\.\\s*currentTimeMillis\\b"),
            Pattern.compile("\\bSystem\\s*\\.\\s*nanoTime\\b"),
            Pattern.compile("\\bInstant\\s*\\.\\s*now\\b"),
            Pattern.compile("\\bLocalDateTime\\s*\\.\\s*now\\b"),
            Pattern.compile("\\bLocalDate\\s*\\.\\s*now\\b"),
            Pattern.compile("\\bLocalTime\\s*\\.\\s*now\\b"),
            Pattern.compile("\\bZonedDateTime\\s*\\.\\s*now\\b"),
            Pattern.compile("\\bOffsetDateTime\\s*\\.\\s*now\\b"),
            Pattern.compile("\\bClock\\s*\\."),
            Pattern.compile("\\bnew\\s+(?:java\\s*\\.\\s*util\\s*\\.\\s*)?Random\\s*\\("),
            Pattern.compile("\\bMath\\s*\\.\\s*random\\b"),
            Pattern.compile("\\bThreadLocalRandom\\b"));

    /** Only file exempt from the wall-clock rules (it polls file mtimes for hot reload). */
    static final String WALL_CLOCK_EXEMPT = "persistence/FileStampTracker.java";

    private static final Pattern IMPORT = Pattern.compile(
            "^\\s*import\\s+(?:static\\s+)?([A-Za-z_$][\\w$]*(?:\\s*\\.\\s*[A-Za-z_$*][\\w$]*)*)\\s*;",
            Pattern.MULTILINE);

    static Path repoRoot() {
        String root = System.getProperty("flashbackgltf.repoRoot");
        if (root == null || root.isBlank()) {
            root = System.getProperty("user.dir");
        }
        return Path.of(root).toAbsolutePath().normalize();
    }

    // ------------------------------------------------------------------ scanner

    /**
     * Replaces comments, string/char literals and text blocks with spaces (newlines kept) so that
     * scanning only sees real code.
     */
    static String stripCommentsAndStrings(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            char next = i + 1 < n ? src.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && next == '*') {
                out.append("  ");
                i += 2;
                while (i < n && !(src.charAt(i) == '*' && i + 1 < n && src.charAt(i + 1) == '/')) {
                    out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    out.append("  ");
                    i += 2;
                }
            } else if (c == '"' && src.startsWith("\"\"\"", i)) {
                out.append("   ");
                i += 3;
                while (i < n && !src.startsWith("\"\"\"", i)) {
                    if (src.charAt(i) == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                        continue;
                    }
                    out.append(src.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    out.append("   ");
                    i += 3;
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(' ');
                i++;
                while (i < n && src.charAt(i) != quote && src.charAt(i) != '\n') {
                    if (src.charAt(i) == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                        continue;
                    }
                    out.append(' ');
                    i++;
                }
                if (i < n && src.charAt(i) == quote) {
                    out.append(' ');
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /** Returns human-readable violations for one source file. */
    static List<String> scan(String fileLabel, String source, boolean wallClockExempt) {
        List<String> violations = new ArrayList<>();
        String code = stripCommentsAndStrings(source);

        Matcher im = IMPORT.matcher(code);
        while (im.find()) {
            String imported = im.group(1).replaceAll("\\s+", "");
            if (ALLOWED_IMPORT_ROOTS.stream().noneMatch(imported::startsWith)) {
                violations.add(fileLabel + ": import of disallowed package '" + imported + "'");
            }
        }

        String flat = code.replaceAll("\\s*\\.\\s*", ".");
        for (String root : FORBIDDEN_ROOTS) {
            Pattern p = Pattern.compile("(?<![\\w$.])" + Pattern.quote(root));
            Matcher m = p.matcher(flat);
            if (m.find()) {
                violations.add(fileLabel + ": reference to forbidden package '" + root + "'");
            }
        }

        if (!wallClockExempt) {
            for (Pattern p : WALL_CLOCK) {
                Matcher m = p.matcher(code);
                if (m.find()) {
                    violations.add(fileLabel + ": non-deterministic call '" + m.group().replaceAll("\\s+", "")
                            + "' (core must be keyed on tick + partialTick)");
                }
            }
        }
        return violations;
    }

    // ------------------------------------------------------------------ real tree

    @Test
    void coreMainCodeObeysDependencyAndDeterminismRules() throws IOException {
        Path coreDir = repoRoot().resolve("src/main/java/com/flashbackgltf/core");
        assertTrue(Files.isDirectory(coreDir), "core source dir not found: " + coreDir);
        List<Path> files;
        try (Stream<Path> s = Files.walk(coreDir)) {
            files = s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        assertFalse(files.isEmpty(), "no core sources found under " + coreDir);

        List<String> violations = new ArrayList<>();
        for (Path f : files) {
            String rel = coreDir.relativize(f).toString().replace('\\', '/');
            String src = Files.readString(f, StandardCharsets.UTF_8);
            violations.addAll(scan(rel, src, rel.equals(WALL_CLOCK_EXEMPT)));
        }
        assertTrue(violations.isEmpty(), "core architecture violations:\n  " + String.join("\n  ", violations));
    }

    // ------------------------------------------------------------------ scanner self-tests

    @Test
    void scannerCatchesPlantedOffenders() {
        String planted = """
                package com.flashbackgltf.core.bad;

                import net.minecraft.client.Minecraft;
                import static com.mojang.blaze3d.systems.RenderSystem.assertOnRenderThread;
                import javax.imageio.ImageIO;
                import com.flashbackgltf.client.FlashbackGltfClient;

                class Bad {
                    Object a = new imgui.moulberry90.ImGui();
                    Object b = net.irisshaders.iris.api.v0.IrisApi.getInstance();
                    Object c = com.moulberry . flashback.Flashback.class;
                    long t = System.currentTimeMillis() + System . nanoTime();
                    Object r = new java.util.Random(1);
                    double d = Math.random();
                    Object i = java.time.Instant.now();
                }
                """;
        List<String> v = scan("Bad.java", planted, false);
        String all = String.join("\n", v);
        for (String expected : List.of("'net.minecraft.client.Minecraft'", "'com.mojang.blaze3d",
                "'javax.imageio.ImageIO'", "'com.flashbackgltf.client.FlashbackGltfClient'",
                "'imgui.'", "'net.irisshaders.'", "'com.moulberry.'", "'net.minecraft.'", "'com.mojang.'",
                "'com.flashbackgltf.client.'", "System.currentTimeMillis", "System.nanoTime",
                "newjava.util.Random(", "Math.random", "Instant.now")) {
            assertTrue(all.contains(expected), "expected violation containing " + expected + " in:\n" + all);
        }
        assertTrue(scan("Bad.java", planted, true).stream().noneMatch(s -> s.contains("non-deterministic")));
    }

    @Test
    void scannerIgnoresCommentsAndStrings() {
        String clean = """
                package com.flashbackgltf.core.ok;

                import java.util.List;
                import org.joml.Vector3f;
                import com.google.gson.Gson;
                import com.flashbackgltf.core.timeline.PlayMode;

                /** Unlike net.minecraft.client.Minecraft we never call System.currentTimeMillis(). */
                class Ok {
                    // import net.fabricmc.api.ClientModInitializer;
                    String s = "net.minecraft.world.Level Math.random() new Random(";
                    char q = '"';
                    String after = "imgui.ImGui";
                    String block = \"""
                        com.mojang.blaze3d Instant.now()
                        \""";
                    /* org.lwjgl.opengl.GL11 */
                    Object myClock = null; // TickClock.now is fine
                    Object x = mynet.minecraft.Thing.class;
                }
                """;
        assertEquals(List.of(), scan("Ok.java", clean, false));
    }
}
