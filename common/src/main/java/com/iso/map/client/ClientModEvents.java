package com.iso.map.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;

/** The key that opens the map. Registered by each loader through {@link ClientHooks#registerKeys}. */
public final class ClientModEvents {

    // Default key is I (M is usually taken by Xaero's World Map). Changeable in Controls.
    public static final KeyMapping OPEN_MAP = new KeyMapping(
            "key.isomap.open",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_I,
            "key.categories.isomap"
    );

    private ClientModEvents() {}
}
