package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.FlashbackGltfClient;
import com.flashbackgltf.client.render.GltfPipelines;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;

/**
 * "glTF -&gt; Run Automated Self-Test": runs {@link SelfTestSuite} in a fresh
 * {@code flashback-gltf-selftest} temp directory (never the open replay's controller or sidecars) plus
 * live client checks (render pipelines, Iris, live camera). Logs {@code SELFTEST: N/N PASSED} and every
 * check to {@code logs/latest.log}, writes {@code <flashbackDir>/gltf_selftest_report.json} and shows a
 * PASS / FAIL info overlay. Synchronous and fast (synthetic assets only).
 */
public final class ClientSelfTestRunner {

    public static final String REPORT_FILE = "gltf_selftest_report.json";

    private ClientSelfTestRunner() {
    }

    /** Menu entry point; never throws. */
    static void runFromMenu(EditorUiController ctl) {
        try {
            long t0 = System.nanoTime();
            SelfTestSuite.Report report = run(LiveEditorContext.cameraPose());
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            for (SelfTestSuite.Check c : report.checks()) {
                FlashbackGltfClient.LOGGER.info("[flashback_gltf] SELFTEST {} {} - {}: {}", c.passed() ? "PASS" : "FAIL",
                        c.id(), c.name(), c.detail());
            }
            FlashbackGltfClient.LOGGER.info("[flashback_gltf] SELFTEST: {}/{} PASSED ({} ms)", report.passed(),
                    report.total(), ms);
            Path file = writeReport(Flashback.getDataDirectory(), report, ms);
            if (file != null) {
                FlashbackGltfClient.LOGGER.info("[flashback_gltf] SELFTEST report: {}", file);
            }
            if (report.allPassed()) {
                ReplayUI.setInfoOverlay("glTF Self-Test: PASS (" + report.passed() + "/" + report.total() + ")");
            } else {
                StringBuilder sb = new StringBuilder("glTF Self-Test: FAIL (" + report.passed() + "/" + report.total() + ")");
                for (SelfTestSuite.Check c : report.checks()) {
                    if (!c.passed()) {
                        sb.append("\n").append(c.id()).append(' ').append(c.name()).append(": ").append(c.detail());
                    }
                }
                ReplayUI.setInfoOverlay(sb.toString());
            }
        } catch (RuntimeException | LinkageError e) {
            FlashbackGltfClient.LOGGER.error("[flashback_gltf] SELFTEST crashed", e);
            try {
                ReplayUI.setInfoOverlay("glTF Self-Test: FAIL (" + e.getClass().getSimpleName() + ")");
            } catch (RuntimeException | LinkageError ignored) {
                // overlay unavailable
            }
        }
    }

    /** Pure suite in a temporary sandbox + live environment checks. */
    static SelfTestSuite.Report run(CameraPose liveCamera) {
        List<SelfTestSuite.Check> all = new ArrayList<>();
        Path sandbox = null;
        try {
            sandbox = Files.createTempDirectory("flashback-gltf-selftest");
            all.addAll(SelfTestSuite.run(sandbox, liveCamera).checks());
        } catch (IOException e) {
            all.add(new SelfTestSuite.Check("S00", "Create temp sandbox", false, e.toString()));
        } finally {
            deleteQuietly(sandbox);
        }
        all.add(SelfTestSuite.check("E01", "glTF render pipelines bootstrapped", () -> {
            SelfTestSuite.require(GltfPipelines.isBootstrapped(), "GltfPipelines.bootstrap() has not run");
            return "pipelines ready";
        }));
        all.add(SelfTestSuite.check("E02", "Iris shadow integration status", () -> {
            boolean iris = FabricLoader.getInstance().isModLoaded("iris");
            if (!iris) {
                return "Iris not installed (shadow hook skipped by design)";
            }
            boolean pack = net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse();
            return "Iris loaded, shader pack " + (pack ? "in use" : "off");
        }));
        all.add(SelfTestSuite.check("E03", "Editor key routing hook installed", () -> {
            Class.forName("com.moulberry.flashback.editor.ui.CustomImGuiImplGlfw");
            return liveCamera != null ? "replay open, live camera used" : "no replay open (synthetic camera)";
        }));
        return new SelfTestSuite.Report(all);
    }

    /** Writes the JSON report atomically; returns its path or null on failure (logged). */
    static Path writeReport(Path dir, SelfTestSuite.Report report, long millis) {
        if (dir == null) {
            return null;
        }
        try {
            JsonObject o = new JsonObject();
            o.addProperty("result", report.allPassed() ? "PASS" : "FAIL");
            o.addProperty("passed", report.passed());
            o.addProperty("total", report.total());
            o.addProperty("millis", millis);
            JsonArray arr = new JsonArray();
            for (SelfTestSuite.Check c : report.checks()) {
                JsonObject j = new JsonObject();
                j.addProperty("id", c.id());
                j.addProperty("name", c.name());
                j.addProperty("result", c.passed() ? "PASS" : "FAIL");
                j.addProperty("detail", c.detail());
                arr.add(j);
            }
            o.add("checks", arr);
            Files.createDirectories(dir);
            Path file = dir.resolve(REPORT_FILE);
            Path tmp = dir.resolve(REPORT_FILE + ".tmp");
            Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().create().toJson(o) + "\n", StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            return file;
        } catch (IOException | RuntimeException e) {
            FlashbackGltfClient.LOGGER.warn("[flashback_gltf] SELFTEST report not written: {}", e.toString());
            return null;
        }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    // temp leftovers are harmless
                }
            });
        } catch (IOException e) {
            // temp leftovers are harmless
        }
    }
}
