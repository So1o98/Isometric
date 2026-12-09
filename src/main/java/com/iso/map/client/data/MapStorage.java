package com.iso.map.client.data;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.HolderGetter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Saves map data in region files of 32x32 chunks, one folder per world + dimension. */
public final class MapStorage {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** One background thread, so files are written one at a time in order. */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "IsoMap-IO");
        t.setDaemon(true);
        return t;
    });

    private static final class Region {
        final Map<Long, ChunkSnapshot> chunks = new HashMap<>();
        boolean dirty = false;
    }

    private final Path folder;
    private final HolderGetter<Block> blocks;
    private final Map<Long, Region> regions = new HashMap<>();
    /** Every explored chunk in the regions loaded so far (for the cloud edges). */
    private final LongOpenHashSet explored = new LongOpenHashSet();

    MapStorage(Path folder, HolderGetter<Block> blocks) {
        this.folder = folder;
        this.blocks = blocks;
    }

    public ChunkSnapshot get(int chunkX, int chunkZ) {
        return region(chunkX >> 5, chunkZ >> 5).chunks.get(ChunkPos.asLong(chunkX, chunkZ));
    }

    /** Stores a chunk. Returns true if anything actually changed. */
    public boolean put(int chunkX, int chunkZ, ChunkSnapshot snapshot) {
        Region region = region(chunkX >> 5, chunkZ >> 5);
        long key = ChunkPos.asLong(chunkX, chunkZ);
        ChunkSnapshot old = region.chunks.get(key);
        if (old != null && old.sameAs(snapshot)) return false;
        region.chunks.put(key, snapshot);
        region.dirty = true;
        explored.add(key);
        return true;
    }

    /** Explored chunks in all regions loaded so far. Read-only use, render thread only. */
    public LongSet explored() {
        return explored;
    }

    /** Gets a region, loading it from disk the first time it's needed. */
    private Region region(int rx, int rz) {
        return regions.computeIfAbsent(ChunkPos.asLong(rx, rz), key -> load(rx, rz));
    }

    private Path file(int rx, int rz) {
        return folder.resolve("r." + rx + "." + rz + ".dat");
    }

    private Region load(int rx, int rz) {
        Region region = new Region();
        Path file = file(rx, rz);
        if (!Files.exists(file)) return region;
        try {
            CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            ListTag list = root.getList("chunks", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag c = list.getCompound(i);
                ChunkSnapshot snapshot = ChunkSnapshot.fromNbt(c, blocks);
                if (snapshot != null) {
                    long key = ChunkPos.asLong(c.getInt("x"), c.getInt("z"));
                    region.chunks.put(key, snapshot);
                    explored.add(key);
                }
            }
        } catch (Exception e) {
            LOGGER.warn("IsoMap: couldn't read map file {}", file, e);
        }
        return region;
    }

    /** Writes every changed region to disk in the background. */
    public void saveDirty() {
        for (Map.Entry<Long, Region> entry : regions.entrySet()) {
            Region region = entry.getValue();
            if (!region.dirty) continue;
            region.dirty = false;

            ListTag list = new ListTag();
            for (Map.Entry<Long, ChunkSnapshot> c : region.chunks.entrySet()) {
                list.add(c.getValue().toNbt(ChunkPos.getX(c.getKey()), ChunkPos.getZ(c.getKey())));
            }
            CompoundTag root = new CompoundTag();
            root.put("chunks", list);

            Path file = file(ChunkPos.getX(entry.getKey()), ChunkPos.getZ(entry.getKey()));
            IO.execute(() -> write(root, file));
        }
    }

    private void write(CompoundTag root, Path file) {
        try {
            Files.createDirectories(folder);
            // Write to a temporary file first so a crash mid-save can't corrupt the real one.
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            NbtIo.writeCompressed(root, tmp);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOGGER.warn("IsoMap: couldn't save map file {}", file, e);
        }
    }

    /** Waits until everything queued has been written. */
    public void flush() {
        try {
            IO.submit(() -> {}).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            LOGGER.warn("IsoMap: waiting for map saving failed", e);
        }
    }
}