package com.iso.map.network;

import com.iso.map.client.multiplayer.RemotePlayers;
import com.iso.map.client.waypoint.AutoWaypoints;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * The messages between the server and your game. "Optional" means the mod still works when only
 * one side has it: on a server without the mod you simply don't get structure waypoints or other players' positions.
 */
public final class IsoMapNetwork {
    private IsoMapNetwork() {}

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1").optional();
        registrar.playToClient(StructureFoundPayload.TYPE, StructureFoundPayload.STREAM_CODEC,
                IsoMapNetwork::onStructureFound);
        registrar.playToClient(PlayerPositionsPayload.TYPE, PlayerPositionsPayload.STREAM_CODEC,
                IsoMapNetwork::onPlayerPositions);
    }

    private static void onStructureFound(StructureFoundPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> AutoWaypoints.onStructureFound(payload));
    }

    private static void onPlayerPositions(PlayerPositionsPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> RemotePlayers.update(payload));
    }
}