package com.iso.map.client.render;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.CaveView;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.data.MapData;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Top-down tiles for the minimap: one pixel per block, the colour of the block seen from above,
 * shaded by slope, with deeper water darker. Drawn in the background, like the big map's tiles.
 * There's a separate set for the surface and for each cave band (see CaveView).
 */
public final class MiniTiles {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** Tile size in blocks (and pixels). */
    public static final int SIZE = 64;
    /** Extra blocks of data around a tile, for the slope shading at its edges. */
    private static final int MARGIN = 16;
    private static final int MAX_TILES = 768;
    private static final int MAX_IN_FLIGHT = 6;
    private static final int MAX_UPLOADS_PER_FRAME = 6;
    private static final int RECHECK_EMPTY_FRAMES = 30;
    private static final int MAX_EMPTY_RETRIES = 3;
    private static final int FALLBACK_WATER = 0x3F76E4;

    /** Which tile: position, and which layer (CaveView.SURFACE or a cave band). */
    private record Key(int tx, int tz, int layer) {}

    private static final class Tile {
        final Key key;
        final int tx, tz, layer;
        final ResourceLocation id;
        DynamicTexture texture;
        boolean dirty, baking, empty;
        int retries;
        long lastUsed;

        Tile(Key key) {
            this.key = key;
            this.tx = key.tx();
            this.tz = key.tz();
            this.layer = key.layer();
            String l = layer == CaveView.SURFACE ? "s" : "c" + layer;
            this.id = ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "mini_" + l + "_" + tx + "_" + tz);
        }
    }

    private record Result(Tile tile, NativeImage image) {}

    private static final Map<Key, Tile> TILES = new HashMap<>();
    private static final Queue<Result> RESULTS = new ConcurrentLinkedQueue<>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "IsoMap-Minimap");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private static int inFlight = 0;
    private static long frame = 0;

    private MiniTiles() {}

    // ---------------------------------------------------------------- per frame (render thread)

    /** Call before drawing: puts finished tiles on the graphics card. */
    public static void beginFrame() {
        frame++;
        int uploads = 0;
        Result r;
        while (uploads < MAX_UPLOADS_PER_FRAME && (r = RESULTS.poll()) != null) {
            inFlight--;
            Tile t = r.tile();
            t.baking = false;
            if (TILES.get(t.key) != t) { // forgotten while drawing
                if (r.image() != null) r.image().close();
                continue;
            }
            if (r.image() == null) {
                // Only trust "nothing here" if nothing changed while it was being drawn.
                if (!t.dirty) {
                    t.empty = true;
                    release(t);
                }
                continue;
            }
            DynamicTexture tex = new DynamicTexture(r.image());
            Minecraft.getInstance().getTextureManager().register(t.id, tex); // also frees the old one
            // Smooth, so the map glides when it turns and moves instead of shimmering;
            // and no wrapping, so a tile's edge never blends with its opposite edge.
            tex.setFilter(true, false);
            RenderSystem.bindTexture(tex.getId());
            RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            t.texture = tex;
            uploads++;
        }
    }

    /** Call after drawing: forgets old tiles when there are too many. */
    public static void endFrame() {
        if (TILES.size() <= MAX_TILES) return;
        List<Tile> old = new ArrayList<>();
        for (Tile t : TILES.values()) {
            if (!t.baking && t.lastUsed < frame) old.add(t);
        }
        old.sort(Comparator.comparingLong(t -> t.lastUsed));
        for (Tile t : old) {
            if (TILES.size() <= MAX_TILES * 3 / 4) break;
            release(t);
            TILES.remove(t.key);
        }
    }

    /**
     * The picture for tile (tx, tz) of whatever the minimap shows right now (surface or caves),
     * if it's ready, else null. Starts drawing it if needed.
     */
    public static ResourceLocation texture(int tx, int tz) {
        Key key = new Key(tx, tz, CaveView.minimapLayer());
        Tile t = TILES.get(key);
        if (t == null) {
            t = new Tile(key);
            t.empty = !hasData(tx, tz, key.layer());
            t.dirty = !t.empty;
            TILES.put(key, t);
        }
        t.lastUsed = frame;
        if (t.empty) {
            // Checked again every so often, in case explored data turned up for it since.
            if (t.baking || t.retries >= MAX_EMPTY_RETRIES || frame % RECHECK_EMPTY_FRAMES != 0
                    || !hasData(tx, tz, t.layer)) return null;
            t.retries++;
            t.empty = false;
            t.dirty = true;
        }
        if (t.dirty && !t.baking) schedule(t);
        return t.texture != null ? t.id : null;
    }

    /** A surface chunk changed. */
    public static void markChunkDirty(int chunkX, int chunkZ) {
        markChunkDirty(chunkX, chunkZ, CaveView.SURFACE);
    }

    /** A chunk of one layer changed: redraw the tiles it (and its edge shading) touches. Render/main thread. */
    public static void markChunkDirty(int chunkX, int chunkZ, int layer) {
        int x0 = chunkX * 16 - 1, x1 = chunkX * 16 + 16;
        int z0 = chunkZ * 16 - 1, z1 = chunkZ * 16 + 16;
        for (int tx = Math.floorDiv(x0, SIZE); tx <= Math.floorDiv(x1, SIZE); tx++) {
            for (int tz = Math.floorDiv(z0, SIZE); tz <= Math.floorDiv(z1, SIZE); tz++) {
                Tile t = TILES.get(new Key(tx, tz, layer));
                if (t != null) {
                    t.empty = false;
                    t.dirty = true;
                    t.retries = 0;
                }
            }
        }
    }

    /** Forgets every tile (world or dimension change). */
    public static void clear() {
        for (Tile t : TILES.values()) release(t);
        TILES.clear();
        com.iso.map.client.overlay.MiniOverlays.clear();
    }

    private static void release(Tile t) {
        if (t.texture == null) return;
        Minecraft.getInstance().getTextureManager().release(t.id);
        t.texture = null;
    }

    private static boolean hasData(int tx, int tz, int layer) {
        int per = SIZE / 16;
        for (int cz = 0; cz < per; cz++) {
            for (int cx = 0; cx < per; cx++) {
                if (ExploredMap.isExplored(tx * per + cx, tz * per + cz, layer)) return true;
            }
        }
        return false;
    }

    private static void schedule(Tile t) {
        if (inFlight >= MAX_IN_FLIGHT) return;
        // Collect the data here (storage isn't thread-safe); draw on a background thread.
        MapData d = ExploredMap.buildArea(t.tx * SIZE - MARGIN, t.tz * SIZE - MARGIN, SIZE + 2 * MARGIN, t.layer);
        boolean fancy = IsoMapConfig.FANCY_LEAVES.get();
        t.dirty = false;
        t.baking = true;
        inFlight++;
        POOL.execute(() -> {
            NativeImage img = null;
            try {
                img = bake(d, fancy);
            } catch (Throwable e) {
                LOGGER.error("IsoMap: failed to draw minimap tile {} {}", t.tx, t.tz, e);
            }
            RESULTS.add(new Result(t, img));
        });
    }

    // ---------------------------------------------------------------- drawing a tile (background threads)

    /** One pixel per block, seen from above. Null if nothing in the tile is explored. */
    private static NativeImage bake(MapData d, boolean fancy) {
        // Surface heights for the tile plus one row/column to the north and west (for slope shading).
        int n = SIZE + 1;
        int[] hs = new int[n * n];
        for (int z = 0; z < n; z++) {
            for (int x = 0; x < n; x++) {
                int lx = MARGIN - 1 + x, lz = MARGIN - 1 + z;
                hs[z * n + x] = d.isKnown(lx, lz) ? surfaceY(d, lx, lz) : MapData.NONE;
            }
        }

        NativeImage img = null;
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                int h = hs[(z + 1) * n + (x + 1)];
                if (h == MapData.NONE) continue;
                int lx = MARGIN + x, lz = MARGIN + z;
                BlockState s = d.block(lx, h, lz);
                int rgb = colourAt(d, s, lx, h, lz, fancy);
                if (s.getFluidState().isEmpty()) {
                    rgb = IsoRenderer.shade(rgb, reliefShade(hs, n, x, z, h));
                }
                if (img == null) img = new NativeImage(SIZE, SIZE, true);
                int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
                img.setPixelRGBA(x, z, 0xFF000000 | (b << 16) | (g << 8) | r); // ABGR order
            }
        }
        return img;
    }

    /**
     * Hill-shading, with light from the north-west: ground rising towards the light is brighter,
     * ground falling away is darker, steep drops cast a shadow, and higher ground is a touch lighter.
     */
    private static float reliefShade(int[] hs, int n, int x, int z, int h) {
        int hn = hs[z * n + (x + 1)];   // north
        int hw = hs[(z + 1) * n + x];   // west
        int hnw = hs[z * n + x];        // north-west
        int slope = 0;
        int highest = h;
        if (hn != MapData.NONE) {
            slope += h - hn;
            highest = Math.max(highest, hn);
        }
        if (hw != MapData.NONE) {
            slope += h - hw;
            highest = Math.max(highest, hw);
        }
        if (hnw != MapData.NONE) {
            slope += h - hnw;
            highest = Math.max(highest, hnw);
        }
        float shade = 1f + Mth.clamp(slope, -6, 6) * 0.045f;
        if (highest - h >= 3) shade *= 0.82f;                         // in the shadow of a drop
        shade *= Mth.clamp(1f + (h - 64) * 0.0012f, 0.92f, 1.12f);    // higher ground a touch lighter
        return Mth.clamp(shade, 0.6f, 1.35f);
    }

    /** The height of what you see from above: skips air and small things like flowers and torches. */
    private static int surfaceY(MapData d, int lx, int lz) {
        int bottom = d.bottom(lx, lz);
        for (int y = d.top(lx, lz); y >= bottom; y--) {
            BlockState s = d.block(lx, y, lz);
            if (s.isAir()) continue;
            if (!s.getFluidState().isEmpty()) return y;
            if (IsoRenderer.kindOf(s) != MapData.KIND_NONE) return y;
        }
        return bottom;
    }

    private static int colourAt(MapData d, BlockState s, int lx, int y, int lz, boolean fancy) {
        FluidState fluid = s.getFluidState();
        if (!fluid.isEmpty()) {
            boolean water = fluid.is(FluidTags.WATER);
            BlockSprites.Sprite fs = BlockSprites.getFluid(fluid.createLegacyBlock(), 0, 16, false);
            int c = fs.hasColour ? fs.colour(water ? d.waterTint(lx, lz) : 0xFFFFFF) & 0xFFFFFF : FALLBACK_WATER;
            if (water) {
                int depth = 0;
                while (depth < 24 && d.block(lx, y - depth - 1, lz).getFluidState().is(FluidTags.WATER)) depth++;
                c = IsoRenderer.shade(c, Math.max(0.5f, 1f - depth * 0.035f));
            }
            return c;
        }
        int tint = d.tint(lx, y, lz);
        if (tint < 0) tint = 0xFFFFFF;
        BlockSprites.Sprite sp = BlockSprites.get(s, 0, 16, fancy);
        if (sp.hasColour) return sp.colour(tint) & 0xFFFFFF;
        try {
            return s.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        } catch (Exception e) {
            return 0x808080;
        }
    }
}