package com.iso.map.server;

import com.iso.map.IsoMap;
import com.iso.map.network.StructureFoundPayload;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * About once a second, checks whether each player is inside a structure. The first time they're in
 * one, their game is told its name and where it is, so it can make a waypoint.
 * Works in singleplayer, and on servers that have the mod.
 */
@EventBusSubscriber(modid = IsoMap.MODID)
public final class StructureWatcher {
    private static final int CHECK_EVERY_TICKS = 20;
    /** Below the surface by more than this (blocks), a structure counts as buried. */
    private static final int BURIED_DEPTH = 8;

    /** Structures already sent to each player this session, so they're only sent once. */
    private static final Map<UUID, Set<String>> SENT = new HashMap<>();

    private StructureWatcher() {}

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (player.tickCount % CHECK_EVERY_TICKS != 0) return;
        if (!player.connection.hasChannel(StructureFoundPayload.TYPE)) return; // their game hasn't got the mod

        ServerLevel level = player.serverLevel();
        BlockPos pos = player.blockPosition();
        StructureManager structures = level.structureManager();
        Map<Structure, LongSet> here = structures.getAllStructuresAt(pos);
        if (here.isEmpty()) return;

        Registry<Structure> registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        Set<String> sent = SENT.computeIfAbsent(player.getUUID(), u -> new HashSet<>());
        for (Structure structure : here.keySet()) {
            StructureStart start = structures.getStructureAt(pos, structure);
            if (start == null || !start.isValid()) continue; // nearby, but not actually inside it
            ResourceLocation id = registry.getKey(structure);
            if (id == null) continue;

            ChunkPos startChunk = start.getChunkPos();
            String key = level.dimension().location() + "|" + id + "@" + startChunk.x + "," + startChunk.z;
            if (!sent.add(key)) continue;

            BoundingBox box = start.getBoundingBox();
            BlockPos centre = box.getCenter();
            int y = standingHeight(level, box, centre.getX(), centre.getZ());
            PacketDistributor.sendToPlayer(player,
                    new StructureFoundPayload(id, centre.getX(), y, centre.getZ(), startChunk.toLong()));
        }
    }

    /**
     * Where to put the waypoint's height: on the ground at the structure's centre, or at its floor if
     * it's buried well underground (ancient cities, strongholds, trial chambers...).
     */
    private static int standingHeight(ServerLevel level, BoundingBox box, int x, int z) {
        BlockPos column = new BlockPos(x, box.minY(), z);
        if (!level.isLoaded(column)) return box.minY() + 1;
        int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        if (box.maxY() < surface - BURIED_DEPTH) return box.minY() + 1;
        return surface;
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        SENT.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        SENT.clear();
    }
}