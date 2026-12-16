package com.iso.map.network;

import com.iso.map.client.multiplayer.RemotePlayers;
import com.iso.map.client.waypoint.AutoWaypoints;
import com.iso.map.client.zone.Zones;

/**
 * The messages between the server and your game. Each loader registers them as "optional", so the
 * mod still works when only one side has it: on a server without the mod you simply don't get
 * structure waypoints or other players' positions.
 *
 * These are what happens when a message arrives in your game. Each loader calls them on the main
 * thread (never on the server, so the game-only classes they use are never loaded there).
 */
public final class IsoMapNetwork {
    /** Bump when a message's layout changes. */
    public static final String VERSION = "1";

    private IsoMapNetwork() {}

    public static void onStructureFound(StructureFoundPayload payload) {
        AutoWaypoints.onStructureFound(payload);
    }

    public static void onPlayerPositions(PlayerPositionsPayload payload) {
        RemotePlayers.update(payload);
    }

    public static void onZoneSync(ZoneSyncPayload payload) {
        Zones.onSync(payload);
    }
}
