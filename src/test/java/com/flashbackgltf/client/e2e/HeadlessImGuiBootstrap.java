package com.flashbackgltf.client.e2e;

import imgui.moulberry90.ImDrawData;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiIO;
import imgui.moulberry90.assertion.ImAssertCallback;
import imgui.moulberry90.extension.imguizmo.ImGuizmo;
import imgui.moulberry90.internal.ImGuiContext;
import imgui.moulberry90.type.ImInt;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Real native Dear ImGui + ImGuizmo without a window, GLFW or OpenGL: extracts the OS native bundled in
 * Flashback's jar ({@code /com/moulberry/imgui-natives/}) to a temp directory, points the binding's
 * {@code imgui.library.path} at it (the binding then {@code System.load}s it, once per JVM), creates a
 * context with a 1920x1080 display, builds the font atlas on the CPU and runs real
 * {@code newFrame()} / {@code ImGuizmo.beginFrame()} / {@code render()} frames.
 *
 * <p><b>Lethal assertion trap (M8).</b> A throwing {@link ImAssertCallback} is installed: every native
 * {@code IM_ASSERT} becomes a Java {@link AssertionError} (the binding's {@code imAssert} only catches
 * {@code Exception} before calling {@code System.exit}, so the error escapes) and is counted.
 * {@link #withNullContext} reproduces the live {@code GLFW.glfwPollEvents()} state ({@code GImGui == NULL}).
 */
final class HeadlessImGuiBootstrap {

    static final float WIDTH = 1920f;
    static final float HEIGHT = 1080f;

    private static ImGuiContext context;
    private static final AtomicInteger ASSERTIONS = new AtomicInteger();
    private static String unavailable;

    private HeadlessImGuiBootstrap() {
    }

    /** Native file name for this OS, or null when the bundled natives do not cover it. */
    static String nativeName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
        if (os.contains("win")) {
            return x64 ? "imgui-moulberry90-java64.dll" : null;
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "libimgui-moulberry90-java64.dylib";
        }
        return x64 ? "libimgui-moulberry90-java64.so" : null;
    }

    /** Loads the native and creates the context (idempotent). Returns null on success, else the reason. */
    static synchronized String ensure() {
        if (context != null) {
            return null;
        }
        if (unavailable != null) {
            return unavailable;
        }
        try {
            String name = nativeName();
            if (name == null) {
                return unavailable = "no bundled ImGui native for " + System.getProperty("os.name") + "/"
                        + System.getProperty("os.arch");
            }
            try (InputStream in = HeadlessImGuiBootstrap.class.getResourceAsStream("/com/moulberry/imgui-natives/" + name)) {
                if (in == null) {
                    return unavailable = "native " + name + " not on the test classpath (Flashback jar)";
                }
                Path dir = Files.createTempDirectory("flashback-gltf-imgui");
                Files.copy(in, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                dir.toFile().deleteOnExit();
                dir.resolve(name).toFile().deleteOnExit();
                System.setProperty("imgui.library.path", dir.toAbsolutePath().toString());
            }
            context = ImGui.createContext();
            ImGuiIO io = ImGui.getIO();
            io.setIniFilename(null);
            io.setDisplaySize(WIDTH, HEIGHT);
            io.setDeltaTime(1f / 60f);
            io.getFonts().addFontDefault();
            ImInt w = new ImInt();
            ImInt h = new ImInt();
            ByteBuffer pixels = io.getFonts().getTexDataAsRGBA32(w, h);
            if (pixels == null || w.get() <= 0 || h.get() <= 0) {
                return unavailable = "font atlas build failed";
            }
            io.getFonts().setTexID(1L);
            ImGuizmo.setImGuiContext(context);
            ImGui.setAssertCallback(new ImAssertCallback() {
                @Override
                public void imAssertCallback(String assertion, int line, String file) {
                    ASSERTIONS.incrementAndGet();
                    throw new AssertionError("Dear ImGui native assertion: " + assertion + " at " + file + ":" + line);
                }
            });
            return null;
        } catch (IOException | RuntimeException | LinkageError e) {
            return unavailable = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    /** Frame body run between {@code newFrame()} and {@code render()}. */
    interface FrameBody {
        void run();
    }

    /** Draw data counts of one rendered frame. */
    record FrameStats(boolean valid, int cmdLists, int vertices, int indices) {
    }

    /** Runs one full CPU frame and returns its draw data counts. */
    static FrameStats frame(FrameBody body) {
        ImGuiIO io = ImGui.getIO();
        io.setDisplaySize(WIDTH, HEIGHT);
        io.setDeltaTime(1f / 60f);
        ImGui.newFrame();
        ImGuizmo.beginFrame();
        try {
            body.run();
        } finally {
            ImGui.render();
        }
        ImDrawData d = ImGui.getDrawData();
        return new FrameStats(d.getValid(), d.getCmdListsCount(), d.getTotalVtxCount(), d.getTotalIdxCount());
    }

    /** Native assertions trapped so far in this JVM. */
    static int assertionCount() {
        return ASSERTIONS.get();
    }

    /**
     * Runs {@code body} with no current Dear ImGui context ({@code GImGui == NULL}), exactly like Flashback's
     * GLFW callbacks inside {@code glfwPollEvents()}, then restores the previous context.
     */
    static synchronized void withNullContext(Runnable body) {
        ImGuiContext previous = ImGui.getCurrentContext();
        ImGui.setCurrentContext(new ImGuiContext(0L));
        try {
            body.run();
        } finally {
            ImGui.setCurrentContext(previous);
        }
    }

    /** Moves the virtual mouse (applied on the next frame). */
    static void mouse(float x, float y) {
        ImGui.getIO().addMousePosEvent(x, y);
    }
}
