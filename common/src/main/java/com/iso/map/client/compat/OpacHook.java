package com.iso.map.client.compat;

import com.iso.map.platform.Services;
import net.minecraft.client.Minecraft;

/** Starts the Open Parties and Claims support, only if that mod is installed. */
public final class OpacHook {
    private static Boolean loaded;

    private OpacHook() {}

    public static void tick() {
        if (loaded == null) loaded = Services.PLATFORM.isModLoaded("openpartiesandclaims");
        if (loaded) OpacCompat.tick(Minecraft.getInstance());
    }
}
