package com.iso.map.client.data;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The recorded chunks around one map tile, read-only. Coordinates are local:
 * (0, 0) is the north-west corner of the area. Safe to use on background threads.
 */
public final class MapData {
    /** Marks "no value" (unexplored, empty). */
    public static final int NONE = Integer.MIN_VALUE;

    /** How a block is drawn in the colour view. */
    public static final byte KIND_NONE = 0;  // not drawn in colour (flowers, carpets, torches...)
    public static final byte KIND_FULL = 1;  // full cube
    public static final byte KIND_THIN = 2;  // narrow pole (bamboo, fences, panes...)

    private static final BlockState ROCK = Blocks.STONE.defaultBlockState();

    public final int originX;
    public final int originZ;
    public final int size;

    private final int chunksAcross;
    private final ChunkSnapshot[] chunks;
    private final int maxTop;

    /** originX/originZ must be chunk-aligned; chunks are row by row, null where unexplored. */
    public MapData(int originX, int originZ, int size, ChunkSnapshot[] chunks) {
        this.originX = originX;
        this.originZ = originZ;
        this.size = size;
        this.chunksAcross = size / 16;
        this.chunks = chunks;

        int top = NONE;
        for (ChunkSnapshot c : chunks) {
            if (c == null) continue;
            for (int i = 0; i < 256; i++) {
                if (c.hasColumn(i)) top = Math.max(top, c.top(i));
            }
        }
        this.maxTop = top;
    }

    private ChunkSnapshot chunk(int x, int z) {
        return chunks[(z >> 4) * chunksAcross + (x >> 4)];
    }

    private static int column(int x, int z) {
        return (z & 15) * 16 + (x & 15);
    }

    /** True if this column has been explored. */
    public boolean isKnown(int x, int z) {
        if (x < 0 || z < 0 || x >= size || z >= size) return false;
        ChunkSnapshot c = chunk(x, z);
        return c != null && c.hasColumn(column(x, z));
    }

    /** Lowest stored height of a known column (below it counts as solid rock). */
    public int bottom(int x, int z) {
        return chunk(x, z).bottom(column(x, z));
    }

    /** Highest block of a known column. */
    public int top(int x, int z) {
        return chunk(x, z).top(column(x, z));
    }

    /** The block at a height in a known column: air above the top, stone below the stored part. */
    public BlockState block(int x, int y, int z) {
        ChunkSnapshot c = chunk(x, z);
        int index = c.stateAt(column(x, z), y);
        return index == ChunkSnapshot.BELOW ? ROCK : c.state(index);
    }

    /** Biome tint for the block at a height in a known column, or -1 for none. */
    public int tint(int x, int y, int z) {
        ChunkSnapshot c = chunk(x, z);
        int index = c.stateAt(column(x, z), y);
        if (index < 0) return -1;
        return c.tint(column(x, z), index);
    }

    /** The water colour of a known column's biome. */
    public int waterTint(int x, int z) {
        return chunk(x, z).water[column(x, z)];
    }

    /** Highest block anywhere in this area. */
    public int maxTop() {
        return maxTop;
    }
}