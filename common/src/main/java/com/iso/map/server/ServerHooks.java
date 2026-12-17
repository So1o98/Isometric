package com.iso.map.server;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/** Server-side events. Each loader passes its own events on to these. */
public final class ServerHooks {
    private ServerHooks() {}

    public static void onServerTick(MinecraftServer server) {
        PlayerTracker.onServerTick(server);
    }

    public static void onPlayerTick(ServerPlayer player) {
        StructureWatcher.onPlayerTick(player);
    }

    public static void onPlayerLogout(UUID player) {
        StructureWatcher.onLogout(player);
    }

    public static void onServerStopped() {
        StructureWatcher.onServerStopped();
    }
}
