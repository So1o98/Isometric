package com.iso.map.neoforge;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.IsoMapServerConfig;
import com.iso.map.network.IsoMapNetwork;
import com.iso.map.network.PlayerPositionsPayload;
import com.iso.map.network.StructureFoundPayload;
import com.iso.map.network.ZoneEditPayload;
import com.iso.map.network.ZoneSyncPayload;
import com.iso.map.server.ServerHooks;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** NeoForge start-up: settings files, network messages and server events. Runs on the game and on servers. */
@Mod(IsoMap.MODID)
public final class IsoMapNeoForge {

    public IsoMapNeoForge(IEventBus modEventBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, IsoMapConfig.SPEC);
        container.registerConfig(ModConfig.Type.SERVER, IsoMapServerConfig.SPEC);
        modEventBus.addListener(IsoMapNeoForge::registerPayloads);

        NeoForge.EVENT_BUS.addListener(IsoMapNeoForge::onServerTick);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForge::onPlayerTick);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForge::onPlayerLogout);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForge::onServerStopped);
    }

    // ---------------------------------------------------------------- network

    /** "Optional": the mod still works when only one side (game or server) has it. */
    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(IsoMapNetwork.VERSION).optional();
        registrar.playToClient(StructureFoundPayload.TYPE, StructureFoundPayload.STREAM_CODEC,
                IsoMapNeoForge::onStructureFound);
        registrar.playToClient(PlayerPositionsPayload.TYPE, PlayerPositionsPayload.STREAM_CODEC,
                IsoMapNeoForge::onPlayerPositions);
        registrar.playToClient(ZoneSyncPayload.TYPE, ZoneSyncPayload.STREAM_CODEC,
                IsoMapNeoForge::onZoneSync);
        registrar.playToServer(ZoneEditPayload.TYPE, ZoneEditPayload.STREAM_CODEC,
                IsoMapNeoForge::onZoneEdit);
    }

    private static void onStructureFound(StructureFoundPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> IsoMapNetwork.onStructureFound(payload));
    }

    private static void onPlayerPositions(PlayerPositionsPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> IsoMapNetwork.onPlayerPositions(payload));
    }

    private static void onZoneSync(ZoneSyncPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> IsoMapNetwork.onZoneSync(payload));
    }

    /** On the server: a player shared, changed or unshared a zone. */
    private static void onZoneEdit(ZoneEditPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) ServerHooks.onZoneEdit(player, payload);
        });
    }

    // ---------------------------------------------------------------- server events

    private static void onServerTick(ServerTickEvent.Post event) {
        ServerHooks.onServerTick(event.getServer());
    }

    private static void onPlayerTick(PlayerTickEvent.Post event) {
        if (event.getEntity() instanceof ServerPlayer player) ServerHooks.onPlayerTick(player);
    }

    private static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        ServerHooks.onPlayerLogout(event.getEntity().getUUID());
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        ServerHooks.onServerStopped();
    }
}
