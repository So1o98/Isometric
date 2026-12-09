package com.iso.map.server;

import com.iso.map.platform.Services;
import com.iso.map.IsoMapServerConfig;
import com.iso.map.network.PlayerPositionsPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/** About twice a second, tells each player with the mod where the other players in their dimension are. */
public final class PlayerTracker {
    private static final int SEND_EVERY_TICKS = 10;
    private static int ticks;

    private PlayerTracker() {}

    /** End of every server tick. */
    public static void onServerTick(MinecraftServer server) {
        if (++ticks % SEND_EVERY_TICKS != 0) return;
        if (!IsoMapServerConfig.SHARE_PLAYER_POSITIONS.get()) return;
        List<ServerPlayer> all = server.getPlayerList().getPlayers();
        if (all.size() < 2) return; // nobody else to show

        int range = IsoMapServerConfig.PLAYER_RANGE.get();
        double rangeSq = (double) range * range;
        boolean hideSneaking = IsoMapServerConfig.HIDE_SNEAKING.get();

        for (ServerPlayer to : all) {
            if (!Services.PLATFORM.canSend(to, PlayerPositionsPayload.TYPE)) continue; // their game hasn't got the mod
            List<PlayerPositionsPayload.Entry> list = new ArrayList<>();
            for (ServerPlayer p : all) {
                if (p == to || p.level() != to.level()) continue;
                if (p.isSpectator() || p.isInvisible()) continue;
                if (hideSneaking && p.isShiftKeyDown()) continue;
                if (range > 0 && p.distanceToSqr(to) > rangeSq) continue;
                list.add(new PlayerPositionsPayload.Entry(p.getUUID(), p.getGameProfile().getName(),
                        p.getX(), p.getY(), p.getZ(), p.getYRot()));
            }
            Services.PLATFORM.send(to, new PlayerPositionsPayload(list));
        }
    }
}