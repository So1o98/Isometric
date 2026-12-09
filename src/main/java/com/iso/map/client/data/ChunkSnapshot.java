package com.iso.map.client.data;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import net.minecraft.core.HolderGetter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One chunk of map data: for each of the 256 columns, every block from a little below the
 * ground up to the highest block, plus the biome colours needed to tint grass, leaves and water,
 * and which biome each column is in (missing in maps recorded before biomes were saved).
 */
public final class ChunkSnapshot {
    /** Bump this if the save format changes; old data is then ignored instead of crashing. */
    public static final int VERSION = 2;

    /** How a block is tinted: not at all, by the column's biome colours, or by one fixed colour. */
    public static final byte TINT_NONE = 0;
    public static final byte TINT_GRASS = 1;
    public static final byte TINT_FOLIAGE = 2;
    public static final byte TINT_WATER = 3;
    public static final byte TINT_FIXED = 4;
    private static final byte TINT_UNSET = -1;

    /** Returned by stateAt for heights below the stored blocks (treated as solid rock). */
    public static final int BELOW = -1;

    final List<BlockState> palette;   // index 0 is always air
    final byte[] tintKind;            // per palette entry
    final int[] tintFixed;            // per palette entry (for TINT_FIXED)
    final int[] colBottom;            // per column: lowest stored height, or MapData.NONE for an empty column
    final int[] colStart;             // 257 entries: column i's blocks are [colStart[i], colStart[i+1])
    final byte[] blocksSmall;         // palette indices when the palette has at most 256 entries
    final short[] blocksLarge;        // otherwise
    final int[] grass;                // per column biome colours
    final int[] foliage;
    final int[] water;
    final List<String> biomePalette;  // biome ids used in this chunk (null in older data)
    final byte[] biomes;              // per column: index into biomePalette (null in older data)

    private ChunkSnapshot(List<BlockState> palette, byte[] tintKind, int[] tintFixed, int[] colBottom,
                          int[] colStart, byte[] blocksSmall, short[] blocksLarge,
                          int[] grass, int[] foliage, int[] water,
                          List<String> biomePalette, byte[] biomes) {
        this.palette = palette;
        this.tintKind = tintKind;
        this.tintFixed = tintFixed;
        this.colBottom = colBottom;
        this.colStart = colStart;
        this.blocksSmall = blocksSmall;
        this.blocksLarge = blocksLarge;
        this.grass = grass;
        this.foliage = foliage;
        this.water = water;
        this.biomePalette = biomePalette;
        this.biomes = biomes;
    }

    BlockState state(int index) {
        return index >= 0 && index < palette.size() ? palette.get(index) : Blocks.AIR.defaultBlockState();
    }

    boolean hasColumn(int i) {
        return colBottom[i] != MapData.NONE;
    }

    int bottom(int i) {
        return colBottom[i];
    }

    /** Highest stored block in a column (only for columns that exist). */
    int top(int i) {
        return colBottom[i] + (colStart[i + 1] - colStart[i]) - 1;
    }

    /** The biome id of a column (like "minecraft:plains"), or null if it wasn't recorded. */
    String biome(int i) {
        if (biomePalette == null || biomes == null) return null;
        int index = biomes[i] & 0xFF;
        return index < biomePalette.size() ? biomePalette.get(index) : null;
    }

    /** Palette index of the block at height y in column i: 0 = air, BELOW = under the stored part. */
    int stateAt(int i, int y) {
        int b = colBottom[i];
        if (b == MapData.NONE) return 0;
        if (y < b) return BELOW;
        int k = y - b;
        if (k >= colStart[i + 1] - colStart[i]) return 0;
        int at = colStart[i] + k;
        return blocksSmall != null ? blocksSmall[at] & 0xFF : blocksLarge[at] & 0xFFFF;
    }

    /** Tint colour for a palette entry in column i, or -1 for no tint. */
    int tint(int i, int index) {
        if (index < 0 || index >= tintKind.length) return -1;
        return switch (tintKind[index]) {
            case TINT_GRASS -> grass[i];
            case TINT_FOLIAGE -> foliage[i];
            case TINT_WATER -> water[i];
            case TINT_FIXED -> tintFixed[index];
            default -> -1;
        };
    }

    CompoundTag toNbt(int chunkX, int chunkZ) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("v", VERSION);
        tag.putInt("x", chunkX);
        tag.putInt("z", chunkZ);

        ListTag paletteTag = new ListTag();
        for (BlockState s : palette) paletteTag.add(NbtUtils.writeBlockState(s));
        tag.put("palette", paletteTag);
        tag.putByteArray("tintKind", tintKind);
        tag.putIntArray("tintFixed", tintFixed);

        tag.putIntArray("colBottom", colBottom);
        tag.putIntArray("colStart", colStart);
        if (blocksSmall != null) {
            tag.putByteArray("blocks", blocksSmall);
        } else {
            int[] wide = new int[blocksLarge.length];
            for (int k = 0; k < wide.length; k++) wide[k] = blocksLarge[k] & 0xFFFF;
            tag.putIntArray("blocksWide", wide);
        }
        tag.putIntArray("grass", grass);
        tag.putIntArray("foliage", foliage);
        tag.putIntArray("water", water);

        if (biomePalette != null && biomes != null) {
            ListTag biomeTag = new ListTag();
            for (String b : biomePalette) biomeTag.add(StringTag.valueOf(b));
            tag.put("biomePalette", biomeTag);
            tag.putByteArray("biomes", biomes);
        }
        return tag;
    }

    /** Returns null if the data is from another version or damaged. */
    static ChunkSnapshot fromNbt(CompoundTag tag, HolderGetter<Block> blocks) {
        if (tag.getInt("v") != VERSION) return null;

        ListTag paletteTag = tag.getList("palette", Tag.TAG_COMPOUND);
        List<BlockState> palette = new ArrayList<>(paletteTag.size());
        for (int k = 0; k < paletteTag.size(); k++) {
            palette.add(NbtUtils.readBlockState(blocks, paletteTag.getCompound(k)));
        }
        byte[] tintKind = tag.getByteArray("tintKind");
        int[] tintFixed = tag.getIntArray("tintFixed");
        int[] colBottom = tag.getIntArray("colBottom");
        int[] colStart = tag.getIntArray("colStart");
        int[] grass = tag.getIntArray("grass");
        int[] foliage = tag.getIntArray("foliage");
        int[] water = tag.getIntArray("water");

        if (palette.isEmpty() || tintKind.length != palette.size() || tintFixed.length != palette.size()
                || colBottom.length != 256 || colStart.length != 257
                || grass.length != 256 || foliage.length != 256 || water.length != 256) return null;
        int n = colStart[256];

        byte[] small = null;
        short[] large = null;
        if (tag.contains("blocks", Tag.TAG_BYTE_ARRAY)) {
            small = tag.getByteArray("blocks");
            if (small.length != n) return null;
        } else {
            int[] wide = tag.getIntArray("blocksWide");
            if (wide.length != n) return null;
            large = new short[n];
            for (int k = 0; k < n; k++) large[k] = (short) wide[k];
        }

        // Biomes: only in data recorded since they were added; older data simply has none.
        List<String> biomePalette = null;
        byte[] biomes = null;
        if (tag.contains("biomes", Tag.TAG_BYTE_ARRAY) && tag.contains("biomePalette", Tag.TAG_LIST)) {
            ListTag biomeTag = tag.getList("biomePalette", Tag.TAG_STRING);
            byte[] b = tag.getByteArray("biomes");
            if (b.length == 256 && !biomeTag.isEmpty()) {
                biomePalette = new ArrayList<>(biomeTag.size());
                for (int k = 0; k < biomeTag.size(); k++) biomePalette.add(biomeTag.getString(k));
                biomes = b;
            }
        }
        return new ChunkSnapshot(palette, tintKind, tintFixed, colBottom, colStart, small, large,
                grass, foliage, water, biomePalette, biomes);
    }

    /** True if this chunk looks exactly the same as another snapshot (biomes included). */
    boolean sameAs(ChunkSnapshot o) {
        return palette.equals(o.palette)
                && Arrays.equals(tintKind, o.tintKind)
                && Arrays.equals(tintFixed, o.tintFixed)
                && Arrays.equals(colBottom, o.colBottom)
                && Arrays.equals(colStart, o.colStart)
                && Arrays.equals(blocksSmall, o.blocksSmall)
                && Arrays.equals(blocksLarge, o.blocksLarge)
                && Arrays.equals(grass, o.grass)
                && Arrays.equals(foliage, o.foliage)
                && Arrays.equals(water, o.water)
                && Objects.equals(biomePalette, o.biomePalette)
                && Arrays.equals(biomes, o.biomes);
    }

    /** Collects one chunk's data column by column, in order 0..255. */
    static final class Builder {
        private final List<BlockState> palette = new ArrayList<>();
        private final Map<BlockState, Integer> paletteIndex = new HashMap<>();
        private final ByteArrayList tintKind = new ByteArrayList();
        private final IntArrayList tintFixed = new IntArrayList();
        private final int[] colBottom = new int[256];
        private final int[] colStart = new int[257];
        private final ShortArrayList blocks = new ShortArrayList();
        private final int[] grass = new int[256];
        private final int[] foliage = new int[256];
        private final int[] water = new int[256];
        private final List<String> biomePalette = new ArrayList<>();
        private final Map<String, Integer> biomeIndex = new HashMap<>();
        private final byte[] biomes = new byte[256];

        Builder() {
            int air = stateIndex(Blocks.AIR.defaultBlockState());
            setTint(air, TINT_NONE, 0);
        }

        int stateIndex(BlockState state) {
            Integer existing = paletteIndex.get(state);
            if (existing != null) return existing;
            int index = palette.size();
            palette.add(state);
            paletteIndex.put(state, index);
            tintKind.add(TINT_UNSET);
            tintFixed.add(0);
            return index;
        }

        /** True the first time a block type is seen, so its tint can be worked out once. */
        boolean needsTint(int index) {
            return tintKind.getByte(index) == TINT_UNSET;
        }

        void setTint(int index, byte kind, int fixed) {
            tintKind.set(index, kind);
            tintFixed.set(index, fixed);
        }

        /** Must be called for every column, in order. bottom = MapData.NONE for an empty column. */
        void beginColumn(int i, int bottom) {
            colStart[i] = blocks.size();
            colBottom[i] = bottom;
        }

        void add(int index) {
            blocks.add((short) index);
        }

        void columnTints(int i, int grassColour, int foliageColour, int waterColour) {
            grass[i] = grassColour & 0xFFFFFF;
            foliage[i] = foliageColour & 0xFFFFFF;
            water[i] = waterColour & 0xFFFFFF;
        }

        /** Which biome a column is in (its id, like "minecraft:plains"). */
        void columnBiome(int i, String id) {
            if (id == null) return;
            Integer index = biomeIndex.get(id);
            if (index == null) {
                if (biomePalette.size() >= 256) return; // can't happen in practice: one chunk, a few biomes
                index = biomePalette.size();
                biomePalette.add(id);
                biomeIndex.put(id, index);
            }
            biomes[i] = (byte) (int) index;
        }

        ChunkSnapshot build() {
            colStart[256] = blocks.size();
            byte[] kinds = tintKind.toByteArray();
            for (int k = 0; k < kinds.length; k++) {
                if (kinds[k] == TINT_UNSET) kinds[k] = TINT_NONE;
            }
            byte[] small = null;
            short[] large = null;
            if (palette.size() <= 256) {
                small = new byte[blocks.size()];
                for (int k = 0; k < small.length; k++) small[k] = (byte) blocks.getShort(k);
            } else {
                large = blocks.toShortArray();
            }
            boolean anyBiome = !biomePalette.isEmpty();
            return new ChunkSnapshot(new ArrayList<>(palette), kinds, tintFixed.toIntArray(),
                    colBottom.clone(), colStart.clone(), small, large,
                    grass.clone(), foliage.clone(), water.clone(),
                    anyBiome ? new ArrayList<>(biomePalette) : null, anyBiome ? biomes.clone() : null);
        }
    }
}