package com.flashbackgltf.client.e2e;

import com.flashbackgltf.core.asset.AssetTestSupport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

/**
 * Shared PASS matrix of {@link FeaturePassMatrixTest} (contract 1, {@code F01..F30}) and
 * {@link FlashbackNonInterferenceTest} (contract 2, {@code N01..N12}). Both classes run in the same test
 * JVM; each {@code @AfterAll} rewrites {@code build/reports/feature-pass-matrix.txt} with everything
 * recorded so far, so the last writer holds both contracts.
 */
final class PassMatrix {

    static final int CONTRACT_1_SIZE = 30;
    static final int CONTRACT_2_SIZE = 12;

    /** id -> {name, status, detail}. */
    private static final Map<String, String[]> RESULTS = new TreeMap<>();

    private PassMatrix() {
    }

    @FunctionalInterface
    interface Body {
        String run() throws Exception;
    }

    static void record(String id, String name, Body body) throws Exception {
        try {
            String detail = body.run();
            put(id, name, "PASS", detail == null ? "" : detail);
        } catch (org.opentest4j.TestAbortedException e) {
            put(id, name, "SKIP", String.valueOf(e.getMessage()));
            throw e;
        } catch (Exception | AssertionError e) {
            put(id, name, "FAIL", e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        }
    }

    private static void put(String id, String name, String status, String detail) {
        synchronized (RESULTS) {
            RESULTS.put(id, new String[] {name, status, detail});
        }
    }

    private static long section(StringBuilder sb, String title, String prefix, int expected) {
        sb.append(title).append('\n');
        sb.append(String.format("%-4s %-6s %-62s %s%n", "ID", "RESULT", "CHECK", "DETAIL"));
        long pass = 0;
        int n = 0;
        for (Map.Entry<String, String[]> e : RESULTS.entrySet()) {
            if (!e.getKey().startsWith(prefix)) {
                continue;
            }
            String[] r = e.getValue();
            n++;
            if (r[1].equals("PASS")) {
                pass++;
            }
            sb.append(String.format("%-4s %-6s %-62s %s%n", e.getKey(), r[1], r[0], r[2].replace('\n', ' ')));
        }
        sb.append(String.format("-> %d/%d PASS (%d recorded)%n%n", pass, expected, n));
        return pass;
    }

    static void write() throws IOException {
        Path root = Path.of(System.getProperty("flashbackgltf.repoRoot", "."));
        Path file = root.resolve("build/reports/feature-pass-matrix.txt");
        Files.createDirectories(file.getParent());
        StringBuilder sb = new StringBuilder();
        sb.append("Flashback-glTF PASS matrix (FeaturePassMatrixTest + FlashbackNonInterferenceTest)\n");
        sb.append("real test_models: ")
                .append(AssetTestSupport.hasTestModel(FeaturePassMatrixTest.SONY_ZIP) ? "present" : "absent (synthetic only)")
                .append("\n\n");
        synchronized (RESULTS) {
            long c1 = section(sb, "CONTRACT 1: ADD-ON FEATURES [F01..F30]", "F", CONTRACT_1_SIZE);
            long c2 = section(sb, "CONTRACT 2: FLASHBACK NON-INTERFERENCE [N01..N12]", "N", CONTRACT_2_SIZE);
            sb.append("SUMMARY: ").append(c1 + c2).append('/').append(CONTRACT_1_SIZE + CONTRACT_2_SIZE).append(" PASS")
                    .append(" (contract 1: ").append(c1).append('/').append(CONTRACT_1_SIZE)
                    .append(", contract 2: ").append(c2).append('/').append(CONTRACT_2_SIZE).append(")\n");
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }
}
