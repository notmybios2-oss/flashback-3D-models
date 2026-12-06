package com.flashbackgltf.client.ui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.IntPredicate;

/**
 * Layout-aware editor shortcut routing (pure Java, no GLFW / ImGui / Minecraft types).
 *
 * <p><b>Why.</b> Flashback's {@code CustomImGuiImplGlfw.keyCallback} hands every key either to Minecraft
 * or to ImGui ({@code shouldPassToMinecraft}): T (chat) and R (Iris "Reload Shaders") never reach ImGui,
 * and on AZERTY physical Ctrl+Z arrives as {@code GLFW_KEY_W} (87, key name "z"), which neither
 * Flashback's {@code Keybinds.UNDO} (hard-wired to 90) nor {@code ImGuiKey.Z} match.
 * {@code MixinCustomImGuiImplGlfw} reports every key event here ({@link #onKeyEvent}); the decision tells
 * Flashback whether the key is an editor shortcut (then it is not passed to Minecraft), and presses are
 * queued; {@code GltfEditorUi} drains the queue once per frame.
 *
 * <p><b>GLFW time.</b> Key events arrive from {@code glfwPollEvents()} outside the ImGui frame
 * ({@code GImGui == NULL}), so classification reads only a {@link FrameInputSnapshot} captured during the
 * previous frame plus pure-Java state: never an ImGui call.
 *
 * <p><b>Spectator movement always wins.</b> Flashback flies the replay camera with Minecraft's
 * {@code keyUp / keyDown / keyLeft / keyRight / keyJump / keyShift / keySprint} even when the mouse is not
 * grabbed. A key bound to one of those ({@code isMovementKey}) is never stolen in the open viewport:
 * plain S is Scale only while the gizmo / properties window / glTF timeline rows capture the mouse, and
 * Alt+T / Alt+R / Alt+S work everywhere. While a (non-modifier) movement key is held, no Ctrl or
 * single-letter shortcut fires at all, so AZERTY Z + LeftCtrl sprint-flies instead of undoing.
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
    /** GLFW key actions. */
    public static final int RELEASE = 0;
    public static final int PRESS = 1;
    public static final int REPEAT = 2;
    /** {@code GLFW_KEY_LEFT_SHIFT .. GLFW_KEY_RIGHT_SUPER}: reported through mods, never "held movement". */
    public static final int FIRST_MODIFIER_KEY = 340;
    public static final int LAST_MODIFIER_KEY = 347;
    /** {@code GLFW_KEY_LAST}. */
    public static final int LAST_KEY = 348;
    /** Bounded queue: a stuck frame never accumulates key presses without limit. */
    public static final int MAX_QUEUE = 32;
    /** No frame handled yet. */
    public static final int NO_FRAME = Integer.MIN_VALUE;

    /**
     * Everything one classification needs.
     *
     * @param snapshot       editor state captured during the last ImGui frame
     * @param movingCamera   Flashback flies the camera (mouse grabbed): every key stays Minecraft's
     * @param liveAnyPopup   {@code ReplayUI.hasAnyPopupOpen} (plain static field, read at GLFW time)
     * @param hotkeyLetter   inspector toggle letter (Ctrl+Shift+letter)
     */
    public record KeyContext(FrameInputSnapshot snapshot, boolean movingCamera, boolean liveAnyPopup, char hotkeyLetter) {

        public KeyContext {
            snapshot = snapshot == null ? FrameInputSnapshot.INACTIVE : snapshot;
        }

        public static KeyContext of(FrameInputSnapshot snapshot, boolean movingCamera, char hotkeyLetter) {
            return new KeyContext(snapshot, movingCamera, false, hotkeyLetter);
        }

        boolean anyPopupOpen() {
            return liveAnyPopup || snapshot.anyPopupOpen();
        }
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
    /** Non-modifier movement keys currently held down (GLFW key codes). */
    private final BitSet heldMovement = new BitSet(LAST_KEY + 1);
    /** Decision of the key event in flight (keyCallback head), reused by shouldPassToMinecraft. */
    private int inFlightKey = Integer.MIN_VALUE;
    private EditorShortcut inFlightDecision;

    // ------------------------------------------------------------------ pure classification

    /** True when Ctrl (or Cmd on macOS) is held. */
    public static boolean ctrlOrCmd(int mods, boolean apple) {
        return (mods & MOD_CONTROL) != 0 || (apple && (mods & MOD_SUPER) != 0);
    }

    /** True for Shift / Ctrl / Alt / Super keys (left and right). */
    public static boolean isModifierKey(int glfwKey) {
        return glfwKey >= FIRST_MODIFIER_KEY && glfwKey <= LAST_MODIFIER_KEY;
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

    private static EditorShortcut gizmoLetter(char letter) {
        return switch (letter) {
            case 'T' -> EditorShortcut.GIZMO_TRANSLATE;
            case 'R' -> EditorShortcut.GIZMO_ROTATE;
            case 'S' -> EditorShortcut.GIZMO_SCALE;
            default -> null;
        };
    }

    /**
     * The editor shortcut of a key press, or null when the key belongs to Flashback / Minecraft.
     *
     * @param isMovementKey  the key matches one of Minecraft's movement / jump / sneak / sprint bindings
     * @param heldMovement   another movement key is currently held (the player is flying)
     */
    public static EditorShortcut classify(KeyContext ctx, int glfwKey, String glfwKeyName, boolean isMovementKey,
            boolean heldMovement, boolean shift, boolean ctrlOrCmd, boolean alt) {
        if (ctx == null) {
            return null;
        }
        FrameInputSnapshot snap = ctx.snapshot();
        if (!snap.editorActive() || snap.wantTextInput() || ctx.movingCamera()) {
            return null;
        }
        char letter = layoutLetter(glfwKey, glfwKeyName);
        if (letter == 0) {
            return null;
        }
        if (ctrlOrCmd && shift && !alt) {
            if (heldMovement) {
                return null; // sprint / sneak while flying, never a redo
            }
            if (letter == 'Z') {
                return EditorShortcut.REDO;
            }
            if (letter == ctx.hotkeyLetter()) {
                return EditorShortcut.TOGGLE_INSPECTOR;
            }
            return null;
        }
        if (ctx.anyPopupOpen()) {
            return null;
        }
        if (ctrlOrCmd && !shift && !alt) {
            if (heldMovement) {
                return null; // AZERTY Z + LeftCtrl = sprint-fly forward
            }
            return switch (letter) {
                case 'Z' -> EditorShortcut.UNDO;
                case 'Y' -> EditorShortcut.REDO;
                case 'C' -> snap.hasSelectedKeys() ? EditorShortcut.COPY : null;
                case 'V' -> snap.hasClipboardKeys() ? EditorShortcut.PASTE : null;
                default -> null;
            };
        }
        if (alt && !ctrlOrCmd && !shift) {
            return snap.propSelected() ? gizmoLetter(letter) : null;
        }
        if (!ctrlOrCmd && !shift && !alt && snap.propSelected()) {
            if (heldMovement) {
                return null;
            }
            if (isMovementKey && !snap.gizmoOrPanelCapture()) {
                return null; // ZQSD / WASD / Space always fly the Flashback camera in the open viewport
            }
            return gizmoLetter(letter);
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
            case SCALE -> "Gizmo: Scale (Alt+S / S)";
        };
    }

    // ------------------------------------------------------------------ queue

    /**
     * One GLFW key event ({@code keyCallback} head, any action). Classifies PRESS / REPEAT against the
     * held-movement state <i>before</i> this event, remembers the decision for
     * {@link #interceptDecision}, queues PRESS shortcuts, then updates the held-movement set. RELEASE is
     * never classified (and Flashback never blocks it). Returns the decision (null = not an editor key).
     */
    public synchronized EditorShortcut onKeyEvent(KeyContext ctx, int glfwKey, String glfwKeyName, int action,
            boolean isMovementKey, boolean shift, boolean ctrlOrCmd, boolean alt) {
        EditorShortcut s = null;
        if (action == PRESS || action == REPEAT) {
            s = classify(ctx, glfwKey, glfwKeyName, isMovementKey, hasHeldMovementKey(), shift, ctrlOrCmd, alt);
            if (s != null && action == PRESS) {
                offer(new KeyPress(s, layoutRemapped(glfwKey, glfwKeyName)));
            }
        }
        inFlightKey = action == RELEASE ? Integer.MIN_VALUE : glfwKey;
        inFlightDecision = s;
        trackHeld(glfwKey, action, isMovementKey);
        return s;
    }

    /** Convenience for a PRESS event ({@link #onKeyEvent} with {@link #PRESS}). */
    public EditorShortcut onPress(KeyContext ctx, int glfwKey, String glfwKeyName, boolean isMovementKey,
            boolean shift, boolean ctrlOrCmd, boolean alt) {
        return onKeyEvent(ctx, glfwKey, glfwKeyName, PRESS, isMovementKey, shift, ctrlOrCmd, alt);
    }

    /**
     * {@code shouldPassToMinecraft} head: the decision of the event in flight when it is this key (one-shot),
     * else a fresh classification that ignores this key's own held state.
     */
    public synchronized EditorShortcut interceptDecision(KeyContext ctx, int glfwKey, String glfwKeyName,
            boolean isMovementKey, boolean shift, boolean ctrlOrCmd, boolean alt) {
        if (inFlightKey == glfwKey) {
            inFlightKey = Integer.MIN_VALUE;
            return inFlightDecision;
        }
        return classify(ctx, glfwKey, glfwKeyName, isMovementKey, hasHeldMovementKeyOtherThan(glfwKey), shift,
                ctrlOrCmd, alt);
    }

    private void trackHeld(int glfwKey, int action, boolean isMovementKey) {
        if (glfwKey < 0 || glfwKey > LAST_KEY) {
            return;
        }
        if (action == RELEASE) {
            heldMovement.clear(glfwKey);
        } else if (isMovementKey && !isModifierKey(glfwKey)) {
            heldMovement.set(glfwKey);
        }
    }

    /** True while any non-modifier movement key (W / A / S / D, Z / Q / S / D, Space, ...) is held. */
    public synchronized boolean hasHeldMovementKey() {
        return !heldMovement.isEmpty();
    }

    synchronized boolean hasHeldMovementKeyOtherThan(int glfwKey) {
        int n = heldMovement.cardinality();
        return glfwKey >= 0 && glfwKey <= LAST_KEY && heldMovement.get(glfwKey) ? n > 1 : n > 0;
    }

    /** Forgets every held key (focus loss, replay switch / close). */
    public synchronized void clearHeld() {
        heldMovement.clear();
        inFlightKey = Integer.MIN_VALUE;
        inFlightDecision = null;
    }

    /** Drops held keys that are no longer physically down (lost RELEASE events on focus loss / grab change). */
    public synchronized void retainHeld(IntPredicate stillDown) {
        for (int k = heldMovement.nextSetBit(0); k >= 0; k = heldMovement.nextSetBit(k + 1)) {
            if (!stillDown.test(k)) {
                heldMovement.clear(k);
            }
        }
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
