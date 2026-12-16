package com.iso.map.client.data;

import com.iso.map.IsoMapConfig;
import com.iso.map.client.render.IsoRenderer;
import com.iso.map.client.render.MiniTiles;
import com.iso.map.client.render.TileManager;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Records the blocks of every chunk the player loads, and keeps them saved.
 * The surface is always recorded (except in the Nether, where it's just the bedrock roof).
 * While you're underground, the caves around you are recorded too, one 16-block band at a time
 * (see CaveView), each band kept in its own storage.
 */
public final class ExploredMap {

    /** How long to wait for a chunk's neighbours before recording it anyway (20 ticks = 1 second). */
    private static final int MAX_WAIT_TICKS = 60;
    /** How many blocks below the lowest nearby ground are kept (cliff faces, cave mouths). */
    private static final int DEPTH_BELOW_FLOOR = 16;
    /** Never keep more than this many blocks below a column's top (deep water, tall cliffs). */
    private static final int MAX_BELOW_TOP = 48;
    /** Most time spent recording per tick, so the game never stutters. */
    private static final long RECORD_BUDGET_NANOS = 6_000_000L;

    /** Caves: how far below the cut height to look for open space. */
    private static final int CAVE_SEARCH = 24;
    /** Caves: how far below that open space to look for the floor. */
    private static final int CAVE_FALL = 20;
    /** Caves: how many blocks below a cave floor are kept (steps and ledges). */
    private static final int CAVE_BELOW_FLOOR = 8;

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    /** Chunks waiting to be recorded -> tick they were queued. */
    private static final Map<Long, Long> PENDING = new ConcurrentHashMap<>();
    /** Chunks recorded before all their neighbours had loaded (edges may be off). */
    private static final Set<Long> INCOMPLETE = ConcurrentHashMap.newKeySet();
    /** Loaded chunks whose caves still need recording for the current band (nearest first). */
    private static final Set<Long> CAVE_PENDING = Collections.synchronizedSet(new LinkedHashSet<>());
    /** Cave storages by band. */
    private static final Map<Integer, MapStorage> CAVES = new HashMap<>();
    /** Loaded chunks still to record for the cave level shown on the map (when it isn't your own). */
    private static final Set<Long> VIEW_PENDING = Collections.synchronizedSet(new LinkedHashSet<>());
    /** The cave level the map shows, when it's not the one being recorded anyway (else SURFACE). */
    private static int viewBand = CaveView.SURFACE;

    private static ResourceKey<Level> dimension;
    private static MapStorage storage;
    private static Path folder;
    private static HolderLookup<Block> blocks;
    private static long ticks = 0;
    /** The cave band being recorded, or CaveView.SURFACE when none. */
    private static int caveBand = CaveView.SURFACE;

    private ExploredMap() {}

    // ---------------------------------------------------------------- recording queue

    /** Called when a chunk loads. */
    public static void queue(ClientLevel level, LevelChunk chunk) {
        checkDimension(level);
        ChunkPos cp = chunk.getPos();
        PENDING.putIfAbsent(cp.toLong(), ticks);
        // Neighbours that were recorded too early can now be redone properly.
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long n = ChunkPos.asLong(cp.x + dx, cp.z + dz);
                if (INCOMPLETE.contains(n)) PENDING.putIfAbsent(n, ticks);
            }
        }
    }

    /** Called every tick. */
    public static void processPending(ClientLevel level) {
        checkDimension(level);
        ticks++;

        // Went underground, or into another band: record the caves of every loaded chunk around you.
        int band = CaveView.recordBand();
        if (band != caveBand) {
            caveBand = band;
            CAVE_PENDING.clear();
            if (band != CaveView.SURFACE) queueNearby(level, CAVE_PENDING);
        }
        // Looking at another cave level on the map: record that level around you too.
        int view = CaveView.mapLayer();
        if (view == caveBand) view = CaveView.SURFACE; // already being recorded
        if (view != viewBand) {
            viewBand = view;
            VIEW_PENDING.clear();
            if (view != CaveView.SURFACE) queueNearby(level, VIEW_PENDING);
        }

        int budget = IsoMapConfig.RECORDS_PER_TICK.get();
        long deadline = System.nanoTime() + RECORD_BUDGET_NANOS;
        Iterator<Map.Entry<Long, Long>> it = PENDING.entrySet().iterator();
        while (it.hasNext() && budget > 0 && System.nanoTime() < deadline) {
            Map.Entry<Long, Long> entry = it.next();
            long key = entry.getKey();
            int cx = ChunkPos.getX(key);
            int cz = ChunkPos.getZ(key);

            LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, false);
            if (chunk == null) {
                it.remove();
                continue;
            }

            boolean complete = neighboursLoaded(level, cx, cz);
            if (!complete && ticks - entry.getValue() < MAX_WAIT_TICKS) continue;

            record(level, chunk);
            if (complete) INCOMPLETE.remove(key);
            else INCOMPLETE.add(key);
            it.remove();
            budget--;
        }

        // Then caves only: chunks that were already loaded when the level changed.
        budget = recordQueued(level, CAVE_PENDING, caveBand, budget, deadline);
        recordQueued(level, VIEW_PENDING, viewBand, budget, deadline);
    }

    private static boolean neighboursLoaded(ClientLevel level, int cx, int cz) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) continue;
                if (level.getChunkSource().getChunk(cx + dx, cz + dz, false) == null) return false;
            }
        }
        return true;
    }

    /** Records the caves of queued chunks for one band, within what's left of this tick's budget. */
    private static int recordQueued(ClientLevel level, Set<Long> queue, int band, int budget, long deadline) {
        if (band == CaveView.SURFACE) return budget;
        synchronized (queue) {
            Iterator<Long> it = queue.iterator();
            while (it.hasNext() && budget > 0 && System.nanoTime() < deadline) {
                long key = it.next();
                it.remove();
                LevelChunk chunk = level.getChunkSource().getChunk(ChunkPos.getX(key), ChunkPos.getZ(key), false);
                if (chunk == null) continue;
                recordCave(level, chunk, band);
                budget--;
            }
        }
        return budget;
    }

    /** Queues every loaded chunk around the player, nearest first. */
    private static void queueNearby(ClientLevel level, Set<Long> into) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null) return;
        int r = mc.options.getEffectiveRenderDistance();
        int pcx = p.getBlockX() >> 4, pcz = p.getBlockZ() >> 4;
        List<long[]> found = new ArrayList<>(); // {chunk key, distance squared}
        for (int dz = -r; dz <= r; dz++) {
            for (int dx = -r; dx <= r; dx++) {
                if (level.getChunkSource().getChunk(pcx + dx, pcz + dz, false) == null) continue;
                found.add(new long[]{ChunkPos.asLong(pcx + dx, pcz + dz), (long) dx * dx + (long) dz * dz});
            }
        }
        found.sort(Comparator.comparingLong(a -> a[1]));
        for (long[] f : found) into.add(f[0]);
    }

    // ---------------------------------------------------------------- world / dimension / saving

    private static void checkDimension(ClientLevel level) {
        if (storage != null && level.dimension().equals(dimension)) return;
        close();
        dimension = level.dimension();
        folder = storageFolder(level);
        blocks = level.holderLookup(Registries.BLOCK);
        storage = new MapStorage(folder, blocks);
    }

    /** .minecraft/isomap/<world or server>/<dimension>/ */
    private static Path storageFolder(ClientLevel level) {
        Minecraft mc = Minecraft.getInstance();
        String world;
        if (mc.getSingleplayerServer() != null) {
            Path worldPath = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            world = "sp_" + worldPath.getFileName();
        } else if (mc.getCurrentServer() != null) {
            world = "mp_" + mc.getCurrentServer().ip;
        } else {
            world = "unknown";
        }
        String dim = level.dimension().location().toString();
        return mc.gameDirectory.toPath().resolve("isomap").resolve(safe(world)).resolve(safe(dim));
    }

    private static String safe(String name) {
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    /** The storage for a layer (CaveView.SURFACE or a cave band), or null if no world is open. */
    private static MapStorage store(int layer) {
        if (storage == null) return null;
        if (layer == CaveView.SURFACE) return storage;
        return CAVES.computeIfAbsent(layer,
                b -> new MapStorage(folder.resolve("caves").resolve("band_" + b), blocks));
    }

    /** Saves changed regions in the background. */
    public static void autosave() {
        if (storage != null) storage.saveDirty();
        for (MapStorage cave : CAVES.values()) cave.saveDirty();
    }

    /** Saves everything and forgets the current world (on logout or dimension change). */
    public static void close() {
        if (storage != null) {
            storage.saveDirty();
            storage.flush();
        }
        for (MapStorage cave : CAVES.values()) {
            cave.saveDirty();
            cave.flush();
        }
        CAVES.clear();
        storage = null;
        folder = null;
        dimension = null;
        blocks = null;
        caveBand = CaveView.SURFACE;
        PENDING.clear();
        INCOMPLETE.clear();
        CAVE_PENDING.clear();
        VIEW_PENDING.clear();
        viewBand = CaveView.SURFACE;
        TileManager.clear();
        MiniTiles.clear();
    }

    /** The folder this world's map is saved in, or null if no world is open. */
    public static Path mapFolder() {
        return folder;
    }

    // ---------------------------------------------------------------- recording a chunk

    /** Records a chunk: its surface, and its caves too while you're underground. */
    public static void record(ClientLevel level, LevelChunk chunk) {
        checkDimension(level);
        if (!level.dimensionType().hasCeiling()) recordSurface(level, chunk);
        if (caveBand != CaveView.SURFACE) recordCave(level, chunk, caveBand);
    }

    /**
     * Stores every block of each column from a little below the lowest nearby ground up to the
     * highest block, plus the biome colours, so the map can draw exactly what's there.
     */
    private static void recordSurface(ClientLevel level, LevelChunk chunk) {
        ChunkPos cp = chunk.getPos();
        int minY = level.getMinBuildHeight();
        int baseX = cp.getMinBlockX(), baseZ = cp.getMinBlockZ();
        BlockColors blockColors = Minecraft.getInstance().getBlockColors();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        // Ground height for this chunk's columns and the ring of columns around it.
        int[] floor = new int[18 * 18];
        for (int dz = -1; dz <= 16; dz++) {
            for (int dx = -1; dx <= 16; dx++) {
                floor[(dz + 1) * 18 + (dx + 1)] = floorAt(level, chunk, baseX + dx, baseZ + dz, pos);
            }
        }

        // First work out which heights each column keeps (NONE = empty column).
        int[] tops = new int[256];
        int[] bottoms = new int[256];
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int i = lz * 16 + lx;
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz);
                if (top < minY) { // empty column (void)
                    tops[i] = MapData.NONE;
                    continue;
                }

                // Keep blocks down to a little below the lowest ground here or next door,
                // so cliff faces and cave mouths beside lower ground are included.
                int f = floor[(lz + 1) * 18 + (lx + 1)];
                f = lowest(f, floor[(lz + 1) * 18 + lx]);
                f = lowest(f, floor[(lz + 1) * 18 + lx + 2]);
                f = lowest(f, floor[lz * 18 + lx + 1]);
                f = lowest(f, floor[(lz + 2) * 18 + lx + 1]);
                if (f == MapData.NONE) f = top;
                int bottom = Math.max(minY, Math.max(f - DEPTH_BELOW_FLOOR, top - MAX_BELOW_TOP));
                if (bottom > top) bottom = top;
                tops[i] = top;
                bottoms[i] = bottom;
            }
        }

        // Then the biome colours for the whole chunk in one go, and the blocks column by column.
        ColumnColours colours = columnColours(level, baseX, baseZ, tops);
        LevelChunkSection[] sections = chunk.getSections();
        ChunkSnapshot.Builder builder = new ChunkSnapshot.Builder();
        for (int i = 0; i < 256; i++) {
            if (tops[i] == MapData.NONE) {
                builder.beginColumn(i, MapData.NONE);
                continue;
            }
            int lx = i & 15, lz = i >> 4;
            addColumn(builder, level, chunk, sections, blockColors, pos, i,
                    baseX + lx, baseZ + lz, lx, lz, bottoms[i], tops[i], colours);
        }
        boolean firstTime = storage.get(cp.x, cp.z) == null; // never explored before?
        if (storage.put(cp.x, cp.z, builder.build())) {
            TileManager.markChunkDirty(cp.x, cp.z, firstTime, CaveView.SURFACE);
            MiniTiles.markChunkDirty(cp.x, cp.z, CaveView.SURFACE);
        }
    }

    /**
     * Records a chunk's caves for one band. Each column is looked at from the band's cut height
     * downwards: solid rock is skipped until the first open space (air, water, lava...), then the
     * floor below that space is found and kept. Columns with no open space are solid rock and
     * aren't drawn. Above-ground spots below the cut height simply show their surface.
     */
    private static void recordCave(ClientLevel level, LevelChunk chunk, int band) {
        MapStorage store = store(band);
        if (store == null) return;
        ChunkPos cp = chunk.getPos();
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        int cut = CaveView.cutHeight(band);
        int start = Math.min(cut, maxY);
        int searchEnd = Math.max(minY, cut - CAVE_SEARCH);
        int baseX = cp.getMinBlockX(), baseZ = cp.getMinBlockZ();
        BlockColors blockColors = Minecraft.getInstance().getBlockColors();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        LevelChunkSection[] sections = chunk.getSections();

        // First find each column's cave floor (NONE = solid rock, nothing to draw).
        int[] tops = new int[256];
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int i = lz * 16 + lx;

                // The first open space below the cut.
                int open = MapData.NONE;
                for (int y = start; y >= searchEnd; y--) {
                    if (isOpen(readState(chunk, sections, lx, y, lz))) {
                        open = y;
                        break;
                    }
                }
                // The floor of that space: the first thing that isn't air.
                int top = MapData.NONE;
                if (open != MapData.NONE) {
                    int floorEnd = Math.max(minY, open - CAVE_FALL);
                    for (int y = open; y >= floorEnd; y--) {
                        if (!readState(chunk, sections, lx, y, lz).isAir()) {
                            top = y;
                            break;
                        }
                    }
                }
                tops[i] = top; // NONE for solid rock (or a drop too deep to see the bottom)
            }
        }

        // Then the biome colours for the whole chunk in one go, and the blocks column by column.
        ColumnColours colours = columnColours(level, baseX, baseZ, tops);
        ChunkSnapshot.Builder builder = new ChunkSnapshot.Builder();
        for (int i = 0; i < 256; i++) {
            int top = tops[i];
            if (top == MapData.NONE) {
                builder.beginColumn(i, MapData.NONE);
                continue;
            }
            int lx = i & 15, lz = i >> 4;
            int bottom = Math.max(minY, top - CAVE_BELOW_FLOOR);
            addColumn(builder, level, chunk, sections, blockColors, pos, i,
                    baseX + lx, baseZ + lz, lx, lz, bottom, top, colours);
        }
        boolean firstTime = store.get(cp.x, cp.z) == null;
        if (store.put(cp.x, cp.z, builder.build())) {
            TileManager.markChunkDirty(cp.x, cp.z, firstTime, band);
            MiniTiles.markChunkDirty(cp.x, cp.z, band);
        }
    }

    /** Open space for cave view: air, liquids, and things you can see past (torches, plants, glass...). */
    private static boolean isOpen(BlockState s) {
        return s.isAir() || !s.canOcclude();
    }

    /** Adds the blocks of one column (bottom to top) and its biome colours. */
    private static void addColumn(ChunkSnapshot.Builder builder, ClientLevel level, LevelChunk chunk,
                                  LevelChunkSection[] sections, BlockColors blockColors,
                                  BlockPos.MutableBlockPos pos, int i, int x, int z, int lx, int lz,
                                  int bottom, int top, ColumnColours colours) {
        builder.beginColumn(i, bottom);
        for (int y = bottom; y <= top; y++) {
            BlockState s = readState(chunk, sections, lx, y, lz);
            int index = builder.stateIndex(s);
            if (builder.needsTint(index)) {
                pos.set(x, y, z);
                classifyTint(builder, index, s, level, pos, blockColors);
            }
            builder.add(index);
        }
        builder.columnTints(i, colours.grass()[i], colours.foliage()[i], colours.water()[i]);
        builder.columnBiome(i, colours.biome()[i]);
    }

    /** Grass, leaf and water colours and the biome id of each of a chunk's 256 columns. */
    private record ColumnColours(int[] grass, int[] foliage, int[] water, String[] biome) {}

    /**
     * Works out the biome colours of all 256 columns of a chunk at once, blended across biome
     * borders exactly the way the game does it (its "Biome Blend" video setting).
     *
     * The game's own way asks every column to look up all its neighbours' biomes, three times over
     * (grass, leaves, water): with the default blend that's 25 x 3 lookups per column, and it was
     * most of the time spent recording a chunk. Here each spot's biome is looked up only once,
     * then shared by every column around it.
     *
     * sampleY = the height each column's biome is read at (its top block), or NONE for empty columns.
     */
    private static ColumnColours columnColours(ClientLevel level, int baseX, int baseZ, int[] sampleY) {
        int r = Math.max(0, Minecraft.getInstance().options.biomeBlendRadius().get());
        int n = 16 + 2 * r; // the chunk plus a border of r blocks all round
        int fallbackY = level.getSeaLevel();
        int[] grassAt = new int[n * n], foliageAt = new int[n * n], waterAt = new int[n * n];
        String[] biome = new String[256];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        // 1. Each spot's own colours. Spots outside the chunk use the height of the nearest column inside it.
        for (int gz = 0; gz < n; gz++) {
            for (int gx = 0; gx < n; gx++) {
                int lx = Math.max(0, Math.min(15, gx - r));
                int lz = Math.max(0, Math.min(15, gz - r));
                int y = sampleY[lz * 16 + lx];
                if (y == MapData.NONE) y = fallbackY;
                int x = baseX + gx - r, z = baseZ + gz - r;
                pos.set(x, y, z);
                Holder<Biome> holder = level.getBiome(pos);
                Biome b = holder.value();
                int k = gz * n + gx;
                grassAt[k] = BiomeColors.GRASS_COLOR_RESOLVER.getColor(b, x, z);
                foliageAt[k] = BiomeColors.FOLIAGE_COLOR_RESOLVER.getColor(b, x, z);
                waterAt[k] = BiomeColors.WATER_COLOR_RESOLVER.getColor(b, x, z);
                // Inside the chunk: also remember which biome this column is in.
                if (gx - r == lx && gz - r == lz) {
                    biome[lz * 16 + lx] = holder.unwrapKey().map(key -> key.location().toString()).orElse(null);
                }
            }
        }

        // 2. Each column's colour = the average of the spots within r blocks of it (like the game).
        int[] grass = new int[256], foliage = new int[256], water = new int[256];
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int i = lz * 16 + lx;
                grass[i] = blend(grassAt, n, lx, lz, r);
                foliage[i] = blend(foliageAt, n, lx, lz, r);
                water[i] = blend(waterAt, n, lx, lz, r);
            }
        }
        return new ColumnColours(grass, foliage, water, biome);
    }

    /** Average colour of the (2r+1) x (2r+1) spots around a column, the same way the game rounds it. */
    private static int blend(int[] colours, int n, int lx, int lz, int r) {
        int red = 0, green = 0, blue = 0;
        for (int gz = lz; gz <= lz + 2 * r; gz++) {
            int row = gz * n;
            for (int gx = lx; gx <= lx + 2 * r; gx++) {
                int c = colours[row + gx];
                red += (c >> 16) & 0xFF;
                green += (c >> 8) & 0xFF;
                blue += c & 0xFF;
            }
        }
        int count = (2 * r + 1) * (2 * r + 1);
        return ((red / count) & 0xFF) << 16 | ((green / count) & 0xFF) << 8 | ((blue / count) & 0xFF);
    }

    private static int lowest(int a, int b) {
        if (a == MapData.NONE) return b;
        if (b == MapData.NONE) return a;
        return Math.min(a, b);
    }

    private static BlockState readState(LevelChunk chunk, LevelChunkSection[] sections, int lx, int y, int lz) {
        int si = chunk.getSectionIndex(y);
        if (si < 0 || si >= sections.length) return AIR;
        LevelChunkSection section = sections[si];
        if (section == null || section.hasOnlyAir()) return AIR;
        return section.getBlockState(lx, y & 15, lz);
    }

    /**
     * Height of the ground in a column: the first full block from the top, looking through air,
     * water, leaves, logs and plants. NONE if that chunk isn't loaded.
     */
    private static int floorAt(ClientLevel level, LevelChunk own, int x, int z, BlockPos.MutableBlockPos pos) {
        LevelChunk c = ((x >> 4) == own.getPos().x && (z >> 4) == own.getPos().z)
                ? own : level.getChunkSource().getChunk(x >> 4, z >> 4, false);
        if (c == null) return MapData.NONE;
        int top = c.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
        int min = level.getMinBuildHeight();
        if (top < min) return MapData.NONE;
        int limit = Math.max(min, top - 128);
        for (int y = top; y >= limit; y--) {
            pos.set(x, y, z);
            BlockState s = c.getBlockState(pos);
            if (s.isAir() || !s.getFluidState().isEmpty() || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS)) continue;
            if (IsoRenderer.kindOf(s) == MapData.KIND_FULL) return y;
        }
        return limit;
    }

    /**
     * Works out once per block type how it's tinted: like the biome's grass, leaves or water
     * (so each column can use its own biome colour), a fixed colour (birch leaves), or not at all.
     */
    private static void classifyTint(ChunkSnapshot.Builder builder, int index, BlockState s,
                                     ClientLevel level, BlockPos pos, BlockColors colors) {
        byte kind = ChunkSnapshot.TINT_NONE;
        int fixed = 0;
        try {
            int c = colors.getColor(s, level, pos, 0);
            if (c != -1) {
                c &= 0xFFFFFF;
                if (c == (BiomeColors.getAverageGrassColor(level, pos) & 0xFFFFFF)) {
                    kind = ChunkSnapshot.TINT_GRASS;
                } else if (c == (BiomeColors.getAverageFoliageColor(level, pos) & 0xFFFFFF)) {
                    kind = ChunkSnapshot.TINT_FOLIAGE;
                } else if (c == (BiomeColors.getAverageWaterColor(level, pos) & 0xFFFFFF)) {
                    kind = ChunkSnapshot.TINT_WATER;
                } else {
                    kind = ChunkSnapshot.TINT_FIXED;
                    fixed = c;
                }
            }
        } catch (Exception e) {
            // Some modded blocks can't work out their colour here: leave them untinted.
        }
        builder.setTint(index, kind, fixed);
    }

    // ---------------------------------------------------------------- reading for the map
    // Methods without a layer read whatever the world map is showing (the surface, or a cave band).

    private static final LongSet NO_CHUNKS = new LongOpenHashSet();

    /** All explored chunks in the regions loaded so far (render thread only). */
    public static LongSet exploredChunks() {
        return exploredChunks(CaveView.mapLayer());
    }

    public static LongSet exploredChunks(int layer) {
        MapStorage s = store(layer);
        return s != null ? s.explored() : NO_CHUNKS;
    }

    /** Which chunks in an area have been explored, row by row (used to tidy the map's outer edge). */
    public static boolean[] exploredMask(int minCx, int minCz, int w, int h) {
        boolean[] mask = new boolean[w * h];
        LongSet set = exploredChunks();
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                mask[z * w + x] = set.contains(ChunkPos.asLong(minCx + x, minCz + z));
            }
        }
        return mask;
    }

    /** True if this chunk has been explored. */
    public static boolean isExplored(int chunkX, int chunkZ) {
        return isExplored(chunkX, chunkZ, CaveView.mapLayer());
    }

    public static boolean isExplored(int chunkX, int chunkZ, int layer) {
        MapStorage s = store(layer);
        return s != null && s.get(chunkX, chunkZ) != null;
    }

    /** Typical ground height of an explored chunk (its middle column), or MapData.NONE. */
    public static int chunkGround(int chunkX, int chunkZ) {
        MapStorage s = store(CaveView.mapLayer());
        if (s == null) return MapData.NONE;
        ChunkSnapshot snap = s.get(chunkX, chunkZ);
        if (snap == null) return MapData.NONE;
        int middle = 8 * 16 + 8;
        if (snap.hasColumn(middle)) return snap.top(middle);
        for (int i = 0; i < 256; i++) {
            if (snap.hasColumn(i)) return snap.top(i);
        }
        return MapData.NONE;
    }

    /** Height of the highest block in a world column, or MapData.NONE if it isn't explored. */
    public static int columnTop(int x, int z) {
        MapStorage s = store(CaveView.mapLayer());
        if (s == null) return MapData.NONE;
        ChunkSnapshot snap = s.get(x >> 4, z >> 4);
        if (snap == null) return MapData.NONE;
        int i = (z & 15) * 16 + (x & 15);
        return snap.hasColumn(i) ? snap.top(i) : MapData.NONE;
    }


    /** The biome id (like "minecraft:plains") recorded at a world column, or null if it isn't known. */
    public static String biomeAt(int x, int z) {
        MapStorage s = store(CaveView.mapLayer());
        if (s == null) return null;
        ChunkSnapshot snap = s.get(x >> 4, z >> 4);
        if (snap == null) return null;
        int i = (z & 15) * 16 + (x & 15);
        return snap.hasColumn(i) ? snap.biome(i) : null;
    }

    /**
     * The recorded block at a world position, or null if that column isn't explored.
     * Below the recorded part counts as stone.
     */
    public static BlockState stateAt(int x, int y, int z) {
        MapStorage s = store(CaveView.mapLayer());
        if (s == null) return null;
        ChunkSnapshot snap = s.get(x >> 4, z >> 4);
        if (snap == null) return null;
        int i = (z & 15) * 16 + (x & 15);
        if (!snap.hasColumn(i)) return null;
        int index = snap.stateAt(i, y);
        return index == ChunkSnapshot.BELOW ? Blocks.STONE.defaultBlockState() : snap.state(index);
    }

    /** True if any chunk inside world tile (tx, tz) has been explored. */
    public static boolean hasTileData(int tx, int tz) {
        MapStorage s = store(CaveView.mapLayer());
        if (s == null) return false;
        int chunksPerTile = IsoRenderer.TILE / 16;
        for (int cz = 0; cz < chunksPerTile; cz++) {
            for (int cx = 0; cx < chunksPerTile; cx++) {
                if (s.get(tx * chunksPerTile + cx, tz * chunksPerTile + cz) != null) return true;
            }
        }
        return false;
    }

    /**
     * The explored chunks inside an area, for drawing a tile. originX/originZ must be chunk-aligned.
     * Recorded chunks never change once made, so they can be shared with the drawing threads safely.
     */
    public static MapData buildArea(int originX, int originZ, int size) {
        return buildArea(originX, originZ, size, CaveView.mapLayer());
    }

    public static MapData buildArea(int originX, int originZ, int size, int layer) {
        int across = size / 16;
        ChunkSnapshot[] chunks = new ChunkSnapshot[across * across];
        MapStorage s = store(layer);
        if (s != null) {
            int originChunkX = originX >> 4;
            int originChunkZ = originZ >> 4;
            for (int cz = 0; cz < across; cz++) {
                for (int cx = 0; cx < across; cx++) {
                    chunks[cz * across + cx] = s.get(originChunkX + cx, originChunkZ + cz);
                }
            }
        }
        return new MapData(originX, originZ, size, chunks);
    }
}