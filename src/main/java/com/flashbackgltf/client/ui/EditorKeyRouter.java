package com.flashbackgltf.client.ui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Layout-aware editor shortcut routing (pure Java, no GLFW / ImGui / Minecraft types).
 *
 * <p><b>Why.</b> Flashback's {@code CustomImGuiImplGlfw.keyCallback} hands every key either to Minecraft
 * or to ImGui ({@code shouldPassToMinecraft}): T (chat), S (walk back) and R (Iris "Reload Shaders")
 * never reach ImGui, and on AZERTY physical Ctrl+Z arrives as {@code GLFW_KEY_W} (87, key name "z"),
 * which neither Flashback's {@code Keybinds.UNDO} (hard-wired to 90) nor {@code ImGuiKey.Z} match.
 * {@code MixinCustomImGuiImplGlfw} asks {@link #classify} whether a GLFW key is an editor shortcut
 * (then it is not passed to Minecraft) and queues presses here; {@code GltfEditorUi} drains the queue
 * once per frame.
 *
 * <p><b>Letters</b> come from {@code glfwGetKeyName} (the layout's character) when it is a single
 * A-Z letter, else from the US-position GLFW key code; so Ctrl+Z means "the key labelled Z" on QWERTY,
 * QWERTZ and AZERTY alike.
 *
 * <p><b>Exactly once.</b> A press whose layout letter equals its GLFW key code is also seen by
 * Flashback's native keybinds / ImGui ({@link KeyPress#remapped()} false): undo / redo / copy / paste /
 * inspector toggles are then left to those paths, and only remapped presses run from the queue. Undo /
 * redo additionally share a per-frame "already handled" stamp ({@link #markHistoryHandled(int)}) with
 * the native path, so a single key press can never undo twice.
 */
public final class EditorKeyRouter {

    /** Editor shortcuts recognised from raw GLFW key events. */
    public enum EditorShortcut {
        UNDO, REDO, COPY, PASTE, GIZMO_TRANSLATE, GIZMO_ROTATE, GIZMO_SCALE, TOGGLE_INSPECTOR
    }

    /** GLFW modifier bits. */
    public static final int MOD_SHIFT = 1;
    public static final int MOD_CONTROL = 2;
    public static final int MOD_ALT = 4;
    public static final int MOD_SUPER = 8;
    /** Bounded queue: a stuck frame never accumulates key presses without limit. */
    public static final int MAX_QUEUE = 32;
    /** No frame handled yet. */
    public static final int NO_FRAME = Integer.MIN_VALUE;

    /**
     * Editor state for one classification.
     *
     * @param editorActive   replay open, editor visible, no Minecraft screen, not editing a keybind
     * @param wantTextInput  ImGui text field focused (never steal letters while typing)
     * @param anyPopupOpen   any ImGui popup / modal open (only Ctrl+Shift shortcuts pass)
     * @param movingCamera   Flashback flies the camera (mouse grabbed): WASD / ZQSD stay Minecraft's
     * @param propSelected   a glTF prop is selected (T / R / S)
     * @param keysSelected   glTF timeline keyframes are selected (Ctrl+C)
     * @param keyClipboard   the glTF keyframe clipboard is the active one (Ctrl+V)
     * @param hotkeyLetter   inspector toggle letter (Ctrl+Shift+letter)
     */
    public record KeyContext(boolean editorActive, boolean wantTextInput, boolean anyPopupOpen, boolean movingCamera,
            boolean propSelected, boolean keysSelected, boolean keyClipboard, char hotkeyLetter) {
    }

    /** One queued press: the shortcut and whether the layout moved its letter off the GLFW key code. */
    public record KeyPress(EditorShortcut shortcut, boolean remapped) {
    }

    /** Executes drained shortcuts (implemented by {@code GltfEditorUi}; fakes in tests). */
    public interface Handler {
        void undo();

        void redo();

        void copy();

        void paste();

        void gizmo(EditorUiController.GizmoOp op);

        void toggleInspector();
    }

    private final ArrayDeque<KeyPress> queue = new ArrayDeque<>();
    private int historyFrame = NO_FRAME;

    // ------------------------------------------------------------------ pure classification

    /** True when Ctrl (or Cmd on macOS) is held. */
    public static boolean ctrlOrCmd(int mods, boolean apple) {
        return (mods & MOD_CONTROL) != 0 || (apple && (mods & MOD_SUPER) != 0);
    }

    /**
     * The layout letter of a key: {@code glfwKeyName} when it is one A-Z letter (any case), else the
     * GLFW key code when it is in {@code GLFW_KEY_A..GLFW_KEY_Z}, else 0.
     */
    public static char layoutLetter(int glfwKey, String glfwKeyName) {
        if (glfwKeyName != null && glfwKeyName.length() == 1) {
            char ch = Character.toUpperCase(glfwKeyName.charAt(0));
            if (ch >= 'A' && ch <= 'Z') {
                return ch;
            }
        }
        return glfwKey >= 'A' && glfwKey <= 'Z' ? (char) glfwKey : 0;
    }

    /** True when the layout letter differs from the US-position GLFW key code (e.g. AZERTY Z = key 87). */
    public static boolean layoutRemapped(int glfwKey, String glfwKeyName) {
        char letter = layoutLetter(glfwKey, glfwKeyName);
        return letter != 0 && letter != glfwKey;
    }

    /** The editor shortcut of a key press, or null when the key belongs to Flashback / Minecraft. */
    public static EditorShortcut classify(KeyContext ctx, int glfwKey, String glfwKeyName, boolean shift,
            boolean ctrlOrCmd, boolean alt) {
        if (ctx == null || !ctx.editorActive() || ctx.wantTextInput() || ctx.movingCamera()) {
            return null;
        }
        char letter = layoutLetter(glfwKey, glfwKeyName);
        if (letter == 0) {
            return null;
        }
        if (ctrlOrCmd && shift && !alt) {
            if (letter == 'Z') {
                return EditorShortcut.REDO;
            }
            if (letter == ctx.hotkeyLetter()) {
                return EditorShortcut.TOGGLE_INSPECTOR;
            }
            return null;
        }
        if (ctx.anyPopupOpen() || alt) {
            return null;
        }
        if (ctrlOrCmd && !shift) {
            return switch (letter) {
                case 'Z' -> EditorShortcut.UNDO;
                case 'Y' -> EditorShortcut.REDO;
                case 'C' -> ctx.keysSelected() ? EditorShortcut.COPY : null;
                case 'V' -> ctx.keyClipboard() ? EditorShortcut.PASTE : null;
                default -> null;
            };
        }
        if (!ctrlOrCmd && !shift && ctx.propSelected()) {
            return switch (letter) {
                case 'T' -> EditorShortcut.GIZMO_TRANSLATE;
                case 'R' -> EditorShortcut.GIZMO_ROTATE;
                case 'S' -> EditorShortcut.GIZMO_SCALE;
                default -> null;
            };
        }
        return null;
    }

    /** Gizmo operation of a gizmo shortcut, else null. */
    public static EditorUiController.GizmoOp gizmoOp(EditorShortcut s) {
        if (s == null) {
            return null;
        }
        return switch (s) {
            case GIZMO_TRANSLATE -> EditorUiController.GizmoOp.TRANSLATE;
            case GIZMO_ROTATE -> EditorUiController.GizmoOp.ROTATE;
            case GIZMO_SCALE -> EditorUiController.GizmoOp.SCALE;
            default -> null;
        };
    }

    /** Overlay text for a gizmo operation ("Gizmo: Rotate (R)"). */
    public static String gizmoOverlay(EditorUiController.GizmoOp op) {
        return switch (op) {
            case TRANSLATE -> "Gizmo: Translate (T)";
            case ROTATE -> "Gizmo: Rotate (R)";
            case SCALE -> "Gizmo: Scale (S)";
        };
    }

    // ------------------------------------------------------------------ queue

    /** Classifies a GLFW press and queues it; returns the shortcut (null = not an editor key). */
    public synchronized EditorShortcut onPress(KeyContext ctx, int glfwKey, String glfwKeyName, boolean shift,
            boolean ctrlOrCmd, boolean alt) {
        EditorShortcut s = classify(ctx, glfwKey, glfwKeyName, shift, ctrlOrCmd, alt);
        if (s != null) {
            offer(new KeyPress(s, layoutRemapped(glfwKey, glfwKeyName)));
        }
        return s;
    }

    /** Queues a press (oldest dropped beyond {@link #MAX_QUEUE}). */
    public synchronized void offer(KeyPress press) {
        while (queue.size() >= MAX_QUEUE) {
            queue.pollFirst();
        }
        queue.addLast(press);
    }

    public synchronized int queued() {
        return queue.size();
    }

    public synchronized void clear() {
        queue.clear();
    }

    /** The native undo / redo path handled a press in {@code frame}. */
    public synchronized void markHistoryHandled(int frame) {
        historyFrame = frame;
    }

    /** True when an undo / redo already ran in {@code frame}. */
    public synchronized boolean historyHandled(int frame) {
        return historyFrame == frame;
    }

    /**
     * Runs every queued press for {@code frame} and empties the queue. Returns the executed shortcuts.
     * Non-remapped undo / redo / copy / paste / inspector presses are skipped (Flashback's keybinds and
     * ImGui see those keys themselves); at most one undo / redo runs per frame.
     */
    public List<EditorShortcut> drain(int frame, Handler handler) {
        List<KeyPress> batch;
        synchronized (this) {
            if (queue.isEmpty()) {
                return List.of();
            }
            batch = new ArrayList<>(queue);
            queue.clear();
        }
        List<EditorShortcut> done = new ArrayList<>();
        for (KeyPress k : batch) {
            EditorUiController.GizmoOp op = gizmoOp(k.shortcut());
            if (op != null) {
                handler.gizmo(op);
                done.add(k.shortcut());
                continue;
            }
            if (!k.remapped()) {
                continue; // the native keybind / ImGui path owns this press
            }
            switch (k.shortcut()) {
                case UNDO, REDO -> {
                    synchronized (this) {
                        if (historyFrame == frame) {
                            continue;
                        }
                        historyFrame = frame;
                    }
                    if (k.shortcut() == EditorShortcut.UNDO) {
                        handler.undo();
                    } else {
                        handler.redo();
                    }
                }
                case COPY -> handler.copy();
                case PASTE -> handler.paste();
                case TOGGLE_INSPECTOR -> handler.toggleInspector();
                default -> {
                    continue;
                }
            }
            done.add(k.shortcut());
        }
        return done;
    }
}
