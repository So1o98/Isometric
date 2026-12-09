package com.iso.map.platform;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;

/** Things that work differently on each loader. Safe to use on both the game and the server. */
public interface Platform {
    /** True when the mod with this id is installed. */
    boolean isModLoaded(String modId);

    /** The game's config folder. */
    Path configDir();

    /** True when this player's game has IsoMap installed and can receive this message. */
    boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> type);

    /** Sends a message to one player's game. */
    void send(ServerPlayer player, CustomPacketPayload payload);
}
