package com.iso.map.neoforge;

import com.iso.map.IsoMap;
import com.iso.map.platform.ClientPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.network.PacketDistributor;

/** The NeoForge way of doing the things in {@link ClientPlatform}. Found through META-INF/services. */
public final class NeoForgeClientPlatform implements ClientPlatform {
    @Override
    public ResourceLocation fluidStillTexture(FluidState state) {
        return IClientFluidTypeExtensions.of(state).getStillTexture();
    }

    @Override
    public ResourceLocation fluidFlowingTexture(FluidState state) {
        return IClientFluidTypeExtensions.of(state).getFlowingTexture();
    }

    @Override
    public Screen settingsScreen(Screen parent) {
        return ModList.get().getModContainerById(IsoMap.MODID)
                .map(container -> IsoMapSettings.create(container, parent))
                .orElse(parent);
    }

    @Override
    public boolean canSendToServer(CustomPacketPayload.Type<?> type) {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(type);
    }

    @Override
    public void sendToServer(CustomPacketPayload payload) {
        PacketDistributor.sendToServer(payload);
    }
}
