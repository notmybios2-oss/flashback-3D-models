package com.flashbackgltf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BootstrapSmokeTest {

    private static final List<String> EXPECTED_MODELS = List.of(
            "sony-camera-psx-lowpoly.zip",
            "weathered-cctv-security-camera-rigged.zip",
            "weathered_cctv_security_camera_rigged.zip");

    private static Path repoRoot() {
        String root = System.getProperty("flashbackgltf.repoRoot");
        if (root == null || root.isBlank()) {
            root = System.getProperty("user.dir");
        }
        return Path.of(root).toAbsolutePath().normalize();
    }

    @Test
    void runsOnJava25OrNewer() {
        assertTrue(Runtime.version().feature() >= 25, "Java " + Runtime.version());
    }

    @Test
    void jomlIdentityMath() {
        Matrix4f m = new Matrix4f().identity();
        Vector3f v = m.transformPosition(new Vector3f(1f, 2f, 3f));
        assertEquals(new Vector3f(1f, 2f, 3f), v);
        Matrix4f t = new Matrix4f().translation(1f, 0f, 0f);
        assertEquals(new Matrix4f(t), t.mul(new Matrix4f().identity(), new Matrix4f()));
    }

    record Sample(String name, int count, float[] values) {}

    @Test
    void gsonRoundTrip() {
        Gson gson = new Gson();
        Sample in = new Sample("camera", 3, new float[] {1f, 2.5f, -3f});
        Sample out = gson.fromJson(gson.toJson(in), Sample.class);
        assertEquals(in.name(), out.name());
        assertEquals(in.count(), out.count());
        assertEquals(3, out.values().length);
        assertEquals(2.5f, out.values()[1]);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "com.moulberry.flashback.Flashback",
            "imgui.moulberry90.ImGui",
            "imgui.moulberry90.extension.imguizmo.ImGuizmo"})
    void flashbackClassesOnClasspath(String className) throws ClassNotFoundException {
        Class<?> c = Class.forName(className, false, BootstrapSmokeTest.class.getClassLoader());
        assertEquals(className, c.getName());
    }

    private static boolean syntheticOnly() {
        return Boolean.getBoolean("flashbackgltf.syntheticOnly");
    }

    /** test_models/ is optional (gitignored, local-only): when present it must hold the expected archives. */
    @Test
    void testModelsDirectoryHoldsTheExpectedArchivesWhenPresent() throws IOException {
        Path dir = repoRoot().resolve("test_models");
        Assumptions.assumeTrue(!syntheticOnly() && Files.isDirectory(dir),
                "test_models/ absent: real-archive tests are skipped, synthetic fixtures still run");
        List<String> names;
        try (Stream<Path> s = Files.list(dir)) {
            names = s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".zip")).sorted().toList();
        }
        assertTrue(names.containsAll(EXPECTED_MODELS), "expected " + EXPECTED_MODELS + " in " + names);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "sony-camera-psx-lowpoly.zip",
            "weathered-cctv-security-camera-rigged.zip",
            "weathered_cctv_security_camera_rigged.zip"})
    void testModelIsReadableNonEmptyZip(String name) throws IOException {
        Path zip = repoRoot().resolve("test_models").resolve(name);
        Assumptions.assumeTrue(!syntheticOnly() && Files.isRegularFile(zip), "optional archive absent: " + zip);
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            assertTrue(zf.size() > 0, name + " has no entries");
        }
    }
}
