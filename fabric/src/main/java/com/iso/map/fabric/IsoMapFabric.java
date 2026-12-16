package com.iso.map.fabric;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.IsoMapServerConfig;
import com.iso.map.network.PlayerPositionsPayload;
import com.iso.map.network.StructureFoundPayload;
import com.iso.map.network.ZoneEditPayload;
import com.iso.map.network.ZoneSyncPayload;
import com.iso.map.server.ServerHooks;
import fuzs.forgeconfigapiport.fabric.api.neoforge.v4.NeoForgeConfigRegistry;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.config.ModConfig;

/** Fabric start-up: settings files, network messages and server events. Runs on the game and on servers. */
public final class IsoMapFabric implements ModInitializer {

    @Override
    public void onInitialize() {
        NeoForgeConfigRegistry.INSTANCE.register(IsoMap.MODID, ModConfig.Type.CLIENT, IsoMapConfig.SPEC);
        NeoForgeConfigRegistry.INSTANCE.register(IsoMap.MODID, ModConfig.Type.SERVER, IsoMapServerConfig.SPEC);

        // Messages from the server to the game. Without the mod on one side they're simply never sent.
        PayloadTypeRegistry.playS2C().register(StructureFoundPayload.TYPE, StructureFoundPayload.STREAM_CODEC);
        PayloadTypeRegistry.playS2C().register(PlayerPositionsPayload.TYPE, PlayerPositionsPayload.STREAM_CODEC);
        PayloadTypeRegistry.playS2C().register(ZoneSyncPayload.TYPE, ZoneSyncPayload.STREAM_CODEC);

        // Messages from the game to the server: sharing zones (handled on the main server thread).
        PayloadTypeRegistry.playC2S().register(ZoneEditPayload.TYPE, ZoneEditPayload.STREAM_CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ZoneEditPayload.TYPE,
                (payload, context) -> ServerHooks.onZoneEdit(context.player(), payload));

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ServerHooks.onServerTick(server);
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                ServerHooks.onPlayerTick(player);
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
                ServerHooks.onPlayerLogout(handler.getPlayer().getUUID()));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ServerHooks.onServerStopped());
    }
}
