package com.iso.map.client;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.screen.IsoMapScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;

@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public class ClientGameEvents {

    private static int rescanCounter = 0;
    private static int autosaveCounter = 0;

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();

        while (ClientModEvents.OPEN_MAP.consumeClick()) {
            if (mc.player != null && mc.screen == null) {
                mc.setScreen(new IsoMapScreen());
            }
        }

        if (mc.level == null || mc.player == null) return;

        // Record chunks whose neighbours have loaded.
        ExploredMap.processPending(mc.level);

        // Once a second, re-record the 3x3 chunks around the player so changes show up.
        if (++rescanCounter >= 20) {
            rescanCounter = 0;
            int pcx = mc.player.chunkPosition().x;
            int pcz = mc.player.chunkPosition().z;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    LevelChunk chunk = mc.level.getChunkSource().getChunk(pcx + dx, pcz + dz, false);
                    if (chunk != null) ExploredMap.record(mc.level, chunk);
                }
            }
        }

        // Save changes regularly.
        if (++autosaveCounter >= IsoMapConfig.AUTOSAVE_SECONDS.get() * 20) {
            autosaveCounter = 0;
            ExploredMap.autosave();
        }
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ClientLevel level && event.getChunk() instanceof LevelChunk chunk) {
            ExploredMap.queue(level, chunk);
        }
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ExploredMap.close();
    }
}