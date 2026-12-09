package com.iso.map.client.compat;

/**
 * Turns on support for other mods, only when they're installed (so nothing breaks without them).
 * Waystones support lives in each loader's module, because the Waystones jar differs per loader.
 */
public final class CompatSetup {
    private CompatSetup() {}

    /** Called once when the game has finished starting up, on the main thread. */
    public static void setup() {
    }

    public static void tick() {
        OpacHook.tick();
    }

    public static void onLogout() {
    }
}
