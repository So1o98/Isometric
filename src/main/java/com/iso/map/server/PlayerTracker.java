package com.iso.map.server;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapServerConfig;
import com.iso.map.network.PlayerPositionsPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/** About twice a second, tells each player with the mod where the other players in their dimension are. */
@EventBusSubscriber(modid = IsoMap.MODID)
public final class PlayerTracker {
    private static final int SEND_EVERY_TICKS = 10;
    private static int ticks;

    private PlayerTracker() {}

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (++ticks % SEND_EVERY_TICKS != 0) return;
        if (!IsoMapServerConfig.SHARE_PLAYER_POSITIONS.get()) return;
        MinecraftServer server = event.getServer();
        List<ServerPlayer> all = server.getPlayerList().getPlayers();
        if (all.size() < 2) return; // nobody else to show

        int range = IsoMapServerConfig.PLAYER_RANGE.get();
        double rangeSq = (double) range * range;
        boolean hideSneaking = IsoMapServerConfig.HIDE_SNEAKING.get();

        for (ServerPlayer to : all) {
            if (!to.connection.hasChannel(PlayerPositionsPayload.TYPE)) continue; // their game hasn't got the mod
            List<PlayerPositionsPayload.Entry> list = new ArrayList<>();
            for (ServerPlayer p : all) {
                if (p == to || p.level() != to.level()) continue;
                if (p.isSpectator() || p.isInvisible()) continue;
                if (hideSneaking && p.isShiftKeyDown()) continue;
                if (range > 0 && p.distanceToSqr(to) > rangeSq) continue;
                list.add(new PlayerPositionsPayload.Entry(p.getUUID(), p.getGameProfile().getName(),
                        p.getX(), p.getY(), p.getZ(), p.getYRot()));
            }
            PacketDistributor.sendToPlayer(to, new PlayerPositionsPayload(list));
        }
    }
}