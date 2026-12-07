package com.flashbackgltf.client.config;

import com.flashbackgltf.client.ui.EditorKeyRouter;
import com.flashbackgltf.core.persistence.GltfUserConfig;
import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultAddScope;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultPivot;
import com.flashbackgltf.core.persistence.GltfUserConfig.DefaultSnap;
import com.flashbackgltf.core.timeline.InterpolationMode;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Pure-vanilla Minecraft 26.1.2 settings screen (ModMenu config button, M10). Edits a draft of
 * {@link GltfClientConfig} in a scrollable {@code OptionsList} ({@code ContainerObjectSelectionList}) inside
 * {@code OptionsSubScreen}'s {@code HeaderAndFooterLayout}; Done / Escape saves atomically.
 *
 * <p><b>No ImGui, no Flashback.</b> This screen opens from the title screen where no Dear ImGui context
 * exists and no replay is loaded: it references only Minecraft GUI classes, LWJGL's {@code glfwGetKeyName} and
 * our pure config classes (enforced by {@code FlashbackNonInterferenceTest.N13}). An open editor picks the new
 * session defaults up on its next access ({@code EditorUiController} polls {@link GltfClientConfig#get()}).
 *
 * <p><b>Key capture.</b> Click a keybind, then press {@code A-Z} / {@code 0-9} (with or without Alt; lone
 * modifiers are ignored); Escape cancels the capture (and does not close the screen), Backspace / Delete
 * unbinds. A key already used by another action moves here and the other action becomes Unbound.
 */
public final class GltfSettingsScreen extends OptionsSubScreen {

    private static final int OK_COLOUR = 0xFFE0E0E0;
    private static final int BAD_COLOUR = 0xFFFF5555;

    private GltfUserConfig draft;
    private final KeybindCapture capture = new KeybindCapture();
    private final Map<ActionSlot, Button> keyButtons = new EnumMap<>(ActionSlot.class);
    private final List<Runnable> refreshers = new ArrayList<>();
    private StringWidget status;

    public GltfSettingsScreen(Screen parent) {
        super(parent, Minecraft.getInstance().options, Component.literal("Flashback-glTF Settings"));
        this.draft = GltfClientConfig.get();
    }

    /** Pure key-capture helper (no Minecraft types), also driven by the tests with no replay / ImGui. */
    public static final class KeyInput {
        private KeyInput() {
        }

        /** Capture code of a GLFW key ({@link EditorKeyRouter#captureCode}). */
        public static int code(int glfwKey, String glfwKeyName) {
            return EditorKeyRouter.captureCode(glfwKey, glfwKeyName);
        }

        /** Applies one key press to a capture in progress; returns the resulting config. */
        public static GltfUserConfig apply(KeybindCapture capture, GltfUserConfig cfg, int glfwKey, String glfwKeyName) {
            return capture.apply(cfg, code(glfwKey, glfwKeyName));
        }
    }

    /** The edited (unsaved) settings. */
    public GltfUserConfig draft() {
        return draft;
    }

    @Override
    protected void addOptions() {
        refreshers.clear();
        keyButtons.clear();
        list.addHeader(Component.literal("Keybinds (Alt + Key)"));
        for (ActionSlot s : ActionSlot.values()) {
            Button bind = Button.builder(Component.empty(), b -> {
                if (capture.capturing() == s) {
                    capture.cancel();
                } else {
                    capture.begin(s);
                }
                refresh();
            }).build();
            bind.setTooltip(Tooltip.create(Component.literal("Click, then press A-Z / 0-9 (Esc: cancel, Del / Backspace: unbind)")));
            keyButtons.put(s, bind);
            Button reset = Button.builder(Component.literal("Reset " + s.label()), b -> {
                capture.cancel();
                draft = draft.withActionKey(s, s.defaultKey()).config();
                refresh();
            }).build();
            list.addSmall(bind, reset);
        }
        status = new StringWidget(Component.empty(), font);
        status.setMaxWidth(300);
        list.addSmall(List.<AbstractWidget>of(status));

        list.addHeader(Component.literal("Workflow Defaults"));
        list.addSmall(cycle("New keyframe interpolation", InterpolationMode.values(), GltfUserConfig::defaultInterpolation,
                InterpolationMode::displayName, (b, v) -> b.defaultInterpolation = v),
                cycle("Default add scope", DefaultAddScope.values(), GltfUserConfig::defaultAddScope,
                        DefaultAddScope::label, (b, v) -> b.defaultAddScope = v));
        list.addSmall(cycle("Default pivot", DefaultPivot.values(), GltfUserConfig::defaultPivot, DefaultPivot::label,
                (b, v) -> b.defaultPivot = v),
                toggle("World gizmo space", GltfUserConfig::defaultWorldSpace, (b, v) -> b.defaultWorldSpace = v));
        list.addSmall(toggle("Auto-Key", GltfUserConfig::defaultAutoKey, (b, v) -> b.defaultAutoKey = v),
                toggle("New objects cast shadows", GltfUserConfig::defaultCastShadow, (b, v) -> b.defaultCastShadow = v));

        list.addHeader(Component.literal("Snapping & Placement"));
        list.addSmall(cycle("Default snap", DefaultSnap.values(), GltfUserConfig::defaultSnap, DefaultSnap::label,
                (b, v) -> b.defaultSnap = v), label(""));
        numberRow("Fine step (blocks)", GltfUserConfig::snapFineStep, GltfUserConfig.SNAP_FINE_MIN,
                GltfUserConfig.SNAP_FINE_MAX, (b, v) -> b.snapFineStep = v);
        numberRow("Block step (blocks)", GltfUserConfig::snapBlockStep, GltfUserConfig.SNAP_BLOCK_MIN,
                GltfUserConfig.SNAP_BLOCK_MAX, (b, v) -> b.snapBlockStep = v);
        numberRow("Rotate step (degrees)", GltfUserConfig::snapRotateDegrees, GltfUserConfig.SNAP_ROTATE_MIN,
                GltfUserConfig.SNAP_ROTATE_MAX, (b, v) -> b.snapRotateDegrees = v);
        numberRow("Scale step", GltfUserConfig::snapScaleStep, GltfUserConfig.SNAP_SCALE_MIN,
                GltfUserConfig.SNAP_SCALE_MAX, (b, v) -> b.snapScaleStep = v);
        numberRow("Place in front distance", GltfUserConfig::frontPlaceDistance, GltfUserConfig.FRONT_DISTANCE_MIN,
                GltfUserConfig.FRONT_DISTANCE_MAX, (b, v) -> b.frontPlaceDistance = v);

        list.addHeader(Component.literal("Assets & Viewport"));
        list.addSmall(toggle("Hot-reload models", GltfUserConfig::hotReloadEnabled, (b, v) -> b.hotReloadEnabled = v),
                toggle("Selection box", GltfUserConfig::showSelectionBox, (b, v) -> b.showSelectionBox = v));
        numberRow("Hot-reload interval (ticks)", c -> (double) c.hotReloadIntervalTicks(), GltfUserConfig.HOT_RELOAD_TICKS_MIN,
                GltfUserConfig.HOT_RELOAD_TICKS_MAX, (b, v) -> b.hotReloadIntervalTicks = (int) Math.round(v));
        refresh();
    }

    @Override
    protected void addFooter() {
        LinearLayout row = layout.addToFooter(LinearLayout.horizontal().spacing(8));
        row.addChild(Button.builder(Component.literal("Reset All to Defaults"), b -> {
            capture.cancel();
            capture.clearStatus();
            draft = GltfUserConfig.DEFAULTS;
            refresh();
        }).build());
        row.addChild(Button.builder(Component.literal("Done"), b -> onClose()).build());
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (capture.isCapturing()) {
            int code = KeyInput.code(event.key(), keyName(event.key(), event.scancode()));
            if (code != KeybindCapture.NONE) {
                draft = capture.apply(draft, code);
                refresh();
            }
            return true; // Escape cancels the capture, never closes the screen
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        capture.cancel();
        GltfClientConfig.update(draft); // atomic save; works with no replay / no editor open
        super.onClose();
    }

    private static String keyName(int key, int scancode) {
        try {
            return GLFW.glfwGetKeyName(key, scancode);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ widgets

    private void edit(java.util.function.Consumer<GltfUserConfig.Builder> change) {
        GltfUserConfig.Builder b = draft.toBuilder();
        change.accept(b);
        draft = b.build();
    }

    private <E extends Enum<E>> CycleButton<E> cycle(String label, E[] values, Function<GltfUserConfig, E> get,
            Function<E, String> name, BiConsumer<GltfUserConfig.Builder, E> set) {
        CycleButton<E> w = CycleButton.<E>builder(v -> Component.literal(name.apply(v)), get.apply(draft))
                .withValues(values)
                .create(Component.literal(label), (btn, v) -> edit(b -> set.accept(b, v)));
        refreshers.add(() -> w.setValue(get.apply(draft)));
        return w;
    }

    private CycleButton<Boolean> toggle(String label, Function<GltfUserConfig, Boolean> get,
            BiConsumer<GltfUserConfig.Builder, Boolean> set) {
        CycleButton<Boolean> w = CycleButton.onOffBuilder(get.apply(draft))
                .create(Component.literal(label), (btn, v) -> edit(b -> set.accept(b, v)));
        refreshers.add(() -> w.setValue(get.apply(draft)));
        return w;
    }

    private StringWidget label(String text) {
        return new StringWidget(Component.literal(text), font);
    }

    private void numberRow(String label, Function<GltfUserConfig, Double> get, double min, double max,
            BiConsumer<GltfUserConfig.Builder, Double> set) {
        EditBox box = new EditBox(font, 150, 20, Component.literal(label));
        box.setMaxLength(12);
        box.setTooltip(Tooltip.create(Component.literal(label + ": " + format(min) + " .. " + format(max))));
        box.setValue(format(get.apply(draft)));
        box.setResponder(text -> {
            Double v = parse(text, min, max);
            box.setTextColor(v == null ? BAD_COLOUR : OK_COLOUR);
            if (v != null) {
                edit(b -> set.accept(b, v));
            }
        });
        refreshers.add(() -> {
            String want = format(get.apply(draft));
            Double cur = parse(box.getValue(), min, max);
            if (cur == null || cur.doubleValue() != get.apply(draft).doubleValue()) {
                box.setValue(want);
            }
        });
        list.addSmall(label(label), box);
    }

    /** A finite number within [min, max], else null (invalid input keeps the last valid value). */
    static Double parse(String text, double min, double max) {
        if (text == null) {
            return null;
        }
        try {
            double v = Double.parseDouble(text.trim().replace(',', '.'));
            return Double.isFinite(v) && v >= min && v <= max ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String format(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e9) {
            return Long.toString((long) v);
        }
        return String.format(Locale.ROOT, "%.4f", v).replaceAll("0+$", "");
    }

    private void refresh() {
        for (Map.Entry<ActionSlot, Button> e : keyButtons.entrySet()) {
            ActionSlot s = e.getKey();
            boolean waiting = capture.capturing() == s;
            e.getValue().setMessage(Component.literal(s.label() + ": "
                    + (waiting ? "> Alt + press A-Z / 0-9 <" : draft.chord(s))));
        }
        if (status != null) {
            status.setMessage(Component.literal(capture.status()));
        }
        for (Runnable r : refreshers) {
            r.run();
        }
    }
}
