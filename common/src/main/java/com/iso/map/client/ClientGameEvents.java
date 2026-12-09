package com.iso.map.client;

import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.screen.IsoMapScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.chunk.LevelChunk;

public final class ClientGameEvents {

    private static int rescanCounter = 0;
    private static int autosaveCounter = 0;

    public static void tick() {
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

    /** A chunk arrived from the server. */
    public static void onChunkLoad(ClientLevel level, LevelChunk chunk) {
        ExploredMap.queue(level, chunk);
    }

    public static void onLogout() {
        ExploredMap.close();
    }
}