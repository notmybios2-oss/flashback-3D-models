package com.flashbackgltf.client.config;

import com.flashbackgltf.core.persistence.GltfUserConfig;
import com.flashbackgltf.core.persistence.GltfUserConfig.ActionSlot;

/**
 * Click-to-rebind state shared by the ImGui "glTF Settings" window and the vanilla {@code GltfSettingsScreen}
 * (M10). Pure Java: no ImGui / Minecraft / GLFW types, so it runs on the title screen and in unit tests.
 *
 * <p>Capture codes follow {@code EditorKeyRouter.captureCode}: a bindable character {@code A..Z / 0..9}
 * binds it (both {@code K} and {@code Alt+K} bind {@code Alt+K}; lone modifiers never reach here),
 * {@link #CANCEL} (Escape) keeps the old key, {@link #UNBIND} (Backspace / Delete) unbinds. Binding a key
 * already used by another action unbinds that action and reports it in {@link #status()}.
 */
public final class KeybindCapture {

    /** No key (ignored). */
    public static final int NONE = 0;
    /** Escape: cancel capture. */
    public static final int CANCEL = -1;
    /** Backspace / Delete: unbind. */
    public static final int UNBIND = -2;

    private ActionSlot capturing;
    private String status = "";

    /** Starts waiting for a key for {@code slot}. */
    public void begin(ActionSlot slot) {
        capturing = slot;
        status = "Press A-Z / 0-9 for " + slot.label() + " (Esc: cancel, Del / Backspace: unbind)";
    }

    public boolean isCapturing() {
        return capturing != null;
    }

    /** The slot waiting for a key, else null. */
    public ActionSlot capturing() {
        return capturing;
    }

    /** Last status / conflict line ("" when none). */
    public String status() {
        return status;
    }

    /** Stops capturing without changes (window closed, focus lost). */
    public void cancel() {
        if (capturing != null) {
            status = "Capture cancelled";
        }
        capturing = null;
    }

    public void clearStatus() {
        status = "";
    }

    /**
     * Applies one capture code to {@code cfg}. Returns the config to store ({@code cfg} itself when nothing
     * changed or the code was ignored); capture ends on every non-{@link #NONE} code.
     */
    public GltfUserConfig apply(GltfUserConfig cfg, int code) {
        GltfUserConfig c = cfg == null ? GltfUserConfig.DEFAULTS : cfg;
        ActionSlot slot = capturing;
        if (slot == null || code == NONE) {
            return c;
        }
        capturing = null;
        if (code == CANCEL) {
            status = "Capture cancelled: " + slot.label() + " stays " + c.chord(slot);
            return c;
        }
        if (code == UNBIND) {
            status = slot.label() + ": Unbound";
            return c.withActionKey(slot, "").config();
        }
        if (code < 0 || code > Character.MAX_VALUE) {
            status = "Unsupported key";
            return c;
        }
        String key = GltfUserConfig.normalizeBindKey(String.valueOf((char) code));
        if (key.isEmpty()) {
            status = "Unsupported key: use A-Z or 0-9";
            return c;
        }
        GltfUserConfig.WithKeyResult r = c.withActionKey(slot, key);
        status = slot.label() + ": " + r.config().chord(slot)
                + (r.unbound() == null ? "" : " - Unbound conflicting shortcut: " + r.unbound().label());
        return r.config();
    }
}
