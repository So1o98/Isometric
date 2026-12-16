package com.iso.map.fabric;

import com.iso.map.platform.ClientPlatform;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderHandler;
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderHandlerRegistry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.FluidState;

/** The Fabric way of doing the things in {@link ClientPlatform}. Found through META-INF/services. */
public final class FabricClientPlatform implements ClientPlatform {
    @Override
    public ResourceLocation fluidStillTexture(FluidState state) {
        return sprite(state, 0);
    }

    @Override
    public ResourceLocation fluidFlowingTexture(FluidState state) {
        return sprite(state, 1);
    }

    /** Fabric gives each fluid's textures as [still, flowing]. Missing texture if there isn't one. */
    private static ResourceLocation sprite(FluidState state, int index) {
        try {
            FluidRenderHandler handler = FluidRenderHandlerRegistry.INSTANCE.get(state.getType());
            if (handler != null) {
                TextureAtlasSprite[] sprites = handler.getFluidSprites(null, null, state);
                if (sprites != null && sprites.length > index && sprites[index] != null) {
                    return sprites[index].contents().name();
                }
            }
        } catch (Throwable ignored) {
            // A modded fluid that needs a real world position: fall through to the missing texture.
        }
        return MissingTextureAtlasSprite.getLocation();
    }

    @Override
    public Screen settingsScreen(Screen parent) {
        return IsoMapSettings.create(parent);
    }

    @Override
    public boolean canSendToServer(CustomPacketPayload.Type<?> type) {
        return ClientPlayNetworking.canSend(type);
    }

    @Override
    public void sendToServer(CustomPacketPayload payload) {
        ClientPlayNetworking.send(payload);
    }
}
