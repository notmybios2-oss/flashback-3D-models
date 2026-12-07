package com.flashbackgltf.client.ui;

import com.flashbackgltf.client.config.GltfClientConfig;
import com.flashbackgltf.client.config.KeybindCapture;
import com.flashbackgltf.core.persistence.GltfUserConfig;
import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultAddScope;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultPivot;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultSnap;
import com.flashbackgltf.core.timeline.InterpolationMode;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiCond;
import imgui.moulberry90.flag.ImGuiKey;
import imgui.moulberry90.type.ImBoolean;
import imgui.moulberry90.type.ImInt;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * In-replay "glTF Settings" window ({@code glTF > Settings...}, M10). Edits the global
 * {@link GltfClientConfig} (saved atomically on every committed change) in four sections: Keybinds
 * ({@code Alt + key}), Workflow Defaults, Snapping &amp; Placement, Assets &amp; Viewport.
 *
 * <p><b>Key capture.</b> While a keybind button waits for a key, {@link #isCapturingKey()} is published in
 * the {@link FrameInputSnapshot}: GLFW-time routing then fires no shortcut and hands every non-modifier key to
 * ImGui (never Minecraft chat / Iris reload); the layout-aware key arrives through
 * {@link EditorKeyRouter#pollCapture()}, with ImGui's own key state as a fallback.
 */
final class GltfSettingsPanel {

    static final String TITLE = "glTF Settings###flashback_gltf_settings";
    private static final int DEFAULT_OPEN = 32; // ImGuiTreeNodeFlags_DefaultOpen

    private final EditorUiController ctl;
    private final ImBoolean open = new ImBoolean(false);
    private final KeybindCapture capture = new KeybindCapture();
    private final Map<String, float[]> floatBuf = new HashMap<>();
    private final int[] intBuf = new int[1];
    private String editing;

    GltfSettingsPanel(EditorUiController ctl) {
        this.ctl = ctl;
    }

    /** Window open flag (the glTF menu's {@code Settings...} item toggles it). */
    ImBoolean open() {
        return open;
    }

    /** True while a keybind button waits for a key. */
    boolean isCapturingKey() {
        return open.get() && capture.isCapturing();
    }

    KeybindCapture capture() {
        return capture;
    }

    /** Renders the window when open (inside the ImGui frame). */
    void render(EditorKeyRouter keys) {
        int glfwCode = keys == null ? KeybindCapture.NONE : keys.pollCapture();
        if (!open.get()) {
            capture.cancel();
            return;
        }
        if (capture.isCapturing()) {
            int code = glfwCode != KeybindCapture.NONE ? glfwCode : imguiCaptureCode();
            if (code != KeybindCapture.NONE) {
                commit(capture.apply(GltfClientConfig.get(), code));
            }
        }
        ImGui.setNextWindowSize(500, 0, ImGuiCond.Appearing);
        boolean visible = ImGui.begin(TITLE, open);
        try {
            if (visible) {
                renderBody();
            }
        } finally {
            ImGui.end();
        }
        if (!open.get()) {
            capture.cancel();
        }
    }

    /** Fallback capture from ImGui key state (US positions) when no GLFW-time key was recorded. */
    private static int imguiCaptureCode() {
        if (ImGui.isKeyPressed(ImGuiKey.Escape, false)) {
            return KeybindCapture.CANCEL;
        }
        if (ImGui.isKeyPressed(ImGuiKey.Backspace, false) || ImGui.isKeyPressed(ImGuiKey.Delete, false)) {
            return KeybindCapture.UNBIND;
        }
        for (int i = 0; i < 26; i++) {
            if (ImGui.isKeyPressed(ImGuiKey.A + i, false)) {
                return 'A' + i;
            }
        }
        for (int i = 0; i < 10; i++) {
            if (ImGui.isKeyPressed(ImGuiKey._0 + i, false)) {
                return '0' + i;
            }
        }
        return KeybindCapture.NONE;
    }

    private void renderBody() {
        GltfUserConfig cfg = GltfClientConfig.get();
        ImGui.textDisabled("Saved to config/" + GltfClientConfig.FILE_NAME + " (applies to new edits only)");
        String err = GltfClientConfig.lastSaveError();
        if (err != null) {
            ImGui.textColored(1f, 0.45f, 0.45f, 1f, "Save failed: " + err);
        }
        if (ImGui.collapsingHeader("Keybinds (Alt + Key)###keys", DEFAULT_OPEN)) {
            for (ActionSlot s : ActionSlot.values()) {
                keybindRow(cfg, s);
            }
            if (!capture.status().isEmpty()) {
                ImGui.textColored(1f, 0.8f, 0.35f, 1f, capture.status());
            }
            ImGui.textDisabled("Ctrl+Z / Ctrl+Y / Ctrl+C / Ctrl+V / Delete / Escape are not rebindable.");
        }
        if (ImGui.collapsingHeader("Workflow Defaults###workflow", DEFAULT_OPEN)) {
            InterpolationMode im = enumCombo("New keyframe interpolation", InterpolationMode.values(),
                    cfg.defaultInterpolation(), InterpolationMode::displayName);
            if (im != null) {
                commit(with(cfg, b -> b.defaultInterpolation = im));
            }
            DefaultAddScope sc = enumCombo("Default add scope", DefaultAddScope.values(), cfg.defaultAddScope(),
                    DefaultAddScope::label);
            if (sc != null) {
                commit(with(cfg, b -> b.defaultAddScope = sc));
            }
            DefaultPivot pv = enumCombo("Default pivot", DefaultPivot.values(), cfg.defaultPivot(), DefaultPivot::label);
            if (pv != null) {
                commit(with(cfg, b -> b.defaultPivot = pv));
            }
            if (ImGui.checkbox("Default gizmo space: World", cfg.defaultWorldSpace())) {
                commit(with(cfg, b -> b.defaultWorldSpace = !cfg.defaultWorldSpace()));
            }
            if (ImGui.checkbox("Auto-Key on by default", cfg.defaultAutoKey())) {
                commit(with(cfg, b -> b.defaultAutoKey = !cfg.defaultAutoKey()));
            }
            if (ImGui.checkbox("New objects cast shadows (Iris)", cfg.defaultCastShadow())) {
                commit(with(cfg, b -> b.defaultCastShadow = !cfg.defaultCastShadow()));
            }
        }
        if (ImGui.collapsingHeader("Snapping & Placement###snap", DEFAULT_OPEN)) {
            DefaultSnap ds = enumCombo("Default snap", DefaultSnap.values(), cfg.defaultSnap(), DefaultSnap::label);
            if (ds != null) {
                commit(with(cfg, b -> b.defaultSnap = ds));
            }
            Double v;
            if ((v = number("Fine step (blocks)", "fine", cfg.snapFineStep(), 0.001f, GltfUserConfig.SNAP_FINE_MIN,
                    GltfUserConfig.SNAP_FINE_MAX)) != null) {
                double x = v;
                commit(with(cfg, b -> b.snapFineStep = x));
            }
            if ((v = number("Block step (blocks)", "block", cfg.snapBlockStep(), 0.01f, GltfUserConfig.SNAP_BLOCK_MIN,
                    GltfUserConfig.SNAP_BLOCK_MAX)) != null) {
                double x = v;
                commit(with(cfg, b -> b.snapBlockStep = x));
            }
            if ((v = number("Rotate step (degrees)", "rot", cfg.snapRotateDegrees(), 0.5f, GltfUserConfig.SNAP_ROTATE_MIN,
                    GltfUserConfig.SNAP_ROTATE_MAX)) != null) {
                double x = v;
                commit(with(cfg, b -> b.snapRotateDegrees = x));
            }
            if ((v = number("Scale step", "scale", cfg.snapScaleStep(), 0.001f, GltfUserConfig.SNAP_SCALE_MIN,
                    GltfUserConfig.SNAP_SCALE_MAX)) != null) {
                double x = v;
                commit(with(cfg, b -> b.snapScaleStep = x));
            }
            if ((v = number("Place in front distance", "front", cfg.frontPlaceDistance(), 0.1f,
                    GltfUserConfig.FRONT_DISTANCE_MIN, GltfUserConfig.FRONT_DISTANCE_MAX)) != null) {
                double x = v;
                commit(with(cfg, b -> b.frontPlaceDistance = x));
            }
        }
        if (ImGui.collapsingHeader("Assets & Viewport###assets", DEFAULT_OPEN)) {
            if (ImGui.checkbox("Hot-reload changed model files", cfg.hotReloadEnabled())) {
                commit(with(cfg, b -> b.hotReloadEnabled = !cfg.hotReloadEnabled()));
            }
            if (!"ticks".equals(editing)) {
                intBuf[0] = cfg.hotReloadIntervalTicks();
            }
            ImGui.dragInt("Hot-reload interval (ticks)", intBuf, 1f, GltfUserConfig.HOT_RELOAD_TICKS_MIN,
                    GltfUserConfig.HOT_RELOAD_TICKS_MAX);
            if (trackEdit("ticks")) {
                int t = intBuf[0];
                commit(with(cfg, b -> b.hotReloadIntervalTicks = t));
            }
            if (ImGui.checkbox("Show selection box", cfg.showSelectionBox())) {
                commit(with(cfg, b -> b.showSelectionBox = !cfg.showSelectionBox()));
            }
        }
        ImGui.separator();
        if (ImGui.button("Reset All to Defaults")) {
            capture.cancel();
            capture.clearStatus();
            commit(GltfUserConfig.DEFAULTS);
        }
    }

    private void keybindRow(GltfUserConfig cfg, ActionSlot s) {
        boolean waiting = capture.capturing() == s;
        String label = waiting ? "[ Alt + Press A-Z / 0-9 (Esc: Cancel, Del/Bksp: Unbind) ]"
                : "[ " + cfg.chord(s) + " ]";
        if (ImGui.button(label + "###bind" + s.name())) {
            if (waiting) {
                capture.cancel();
            } else {
                capture.begin(s);
            }
        }
        ImGui.sameLine();
        if (ImGui.smallButton("Reset###reset" + s.name())) {
            if (waiting) {
                capture.cancel();
            }
            commit(cfg.withActionKey(s, s.defaultKey()).config());
        }
        ImGui.sameLine();
        ImGui.text(s.label());
    }

    private static <E extends Enum<E>> E enumCombo(String label, E[] values, E current, Function<E, String> name) {
        String[] names = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            names[i] = name.apply(values[i]);
        }
        ImInt idx = new ImInt(current.ordinal());
        ImGui.setNextItemWidth(180);
        if (ImGui.combo(label, idx, names) && idx.get() != current.ordinal()) {
            return values[idx.get()];
        }
        return null;
    }

    /** Drag field committing once on release (not every drag frame); returns the new value or null. */
    private Double number(String label, String key, double value, float speed, double min, double max) {
        float[] b = floatBuf.computeIfAbsent(key, k -> new float[1]);
        if (!key.equals(editing)) {
            b[0] = (float) value;
        }
        ImGui.setNextItemWidth(180);
        ImGui.dragFloat(label + "##" + key, b, speed, (float) min, (float) max, "%.4f");
        return trackEdit(key) ? (double) b[0] : null;
    }

    /** Follows the last item's activation; true once when its edit was committed. */
    private boolean trackEdit(String key) {
        if (ImGui.isItemActive()) {
            editing = key;
        }
        if (ImGui.isItemDeactivatedAfterEdit()) {
            editing = null;
            return true;
        }
        if (key.equals(editing) && !ImGui.isItemActive()) {
            editing = null;
        }
        return false;
    }

    private static GltfUserConfig with(GltfUserConfig cfg, java.util.function.Consumer<GltfUserConfig.Builder> edit) {
        GltfUserConfig.Builder b = cfg.toBuilder();
        edit.accept(b);
        return b.build();
    }

    /** Stores and saves {@code next}; the open editor picks up changed session defaults on its next access. */
    private void commit(GltfUserConfig next) {
        if (next == null || next.equals(GltfClientConfig.get())) {
            return;
        }
        GltfClientConfig.update(next);
        ctl.scene(); // apply pivot / space / Auto-Key / snap defaults to the open session right away
    }
}
