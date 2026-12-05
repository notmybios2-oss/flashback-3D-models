package com.flashbackgltf.client.ui;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads Flashback's user-rebindable editor keybinds ({@code editor.keybinds.Keybinds.UNDO / REDO / COPY /
 * PASTE}, {@code Keybind.isPressed(boolean)}) reflectively: {@code Keybind} implements an interface from
 * Flashback's nested {@code lattice} jar, which is not on this project's compile classpath. Fail-safe:
 * any linkage problem reports "not pressed".
 */
final class FlashbackKeybinds {

    static final String KEYBINDS = "com.moulberry.flashback.editor.keybinds.Keybinds";
    static final String KEYBIND = "com.moulberry.flashback.editor.keybinds.Keybind";

    private static final Map<String, Object> BINDS = new ConcurrentHashMap<>();
    private static volatile MethodHandle isPressed;
    private static volatile boolean broken;

    private FlashbackKeybinds() {
    }

    /** {@code Keybinds.<name>.isPressed(false)} (exact modifiers, ImGui key press this frame). */
    static boolean pressed(String name) {
        if (broken) {
            return false;
        }
        try {
            Object bind = BINDS.computeIfAbsent(name, FlashbackKeybinds::lookup);
            MethodHandle h = isPressed;
            if (h == null) {
                h = MethodHandles.publicLookup().findVirtual(Class.forName(KEYBIND),
                        "isPressed", MethodType.methodType(boolean.class, boolean.class));
                isPressed = h;
            }
            return (boolean) h.invoke(bind, false);
        } catch (Throwable t) {
            broken = true;
            return false;
        }
    }

    private static Object lookup(String name) {
        try {
            return Class.forName(KEYBINDS).getField(name).get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Flashback keybind " + name + " not found", e);
        }
    }
}
