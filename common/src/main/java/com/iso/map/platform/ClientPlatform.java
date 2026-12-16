package com.iso.map.platform;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.FluidState;

/** Game-side (client only) things that work differently on each loader. */
public interface ClientPlatform {
    /** The texture of a still fluid (water, lava, modded fluids). */
    ResourceLocation fluidStillTexture(FluidState state);

    /** The texture of a flowing fluid. */
    ResourceLocation fluidFlowingTexture(FluidState state);

    /** The IsoMap settings screen; going back returns to {@code parent}. */
    Screen settingsScreen(Screen parent);

    /** True when the server you're on has IsoMap and can receive this message. */
    boolean canSendToServer(CustomPacketPayload.Type<?> type);

    /** Sends a message to the server. */
    void sendToServer(CustomPacketPayload payload);
}
