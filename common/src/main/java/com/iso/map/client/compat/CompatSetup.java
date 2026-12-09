package com.iso.map.client.compat;

import com.iso.map.platform.Services;

/** Turns on support for other mods, only when they're installed (so nothing breaks without them). */
public final class CompatSetup {
    /** True once Waystones support is running. Its classes are never touched without Waystones installed. */
    private static boolean waystones = false;

    private CompatSetup() {}

    /** Called once when the game has finished starting up, on the main thread. */
    public static void setup() {
        if (Services.PLATFORM.isModLoaded("waystones")) {
            WaystonesCompat.register();
            waystones = true;
        }
    }

    public static void tick() {
        if (waystones) WaystonesCompat.tick();
        OpacHook.tick();
    }

    public static void onLogout() {
        if (waystones) WaystonesCompat.onLogout();
    }
}
