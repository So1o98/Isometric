package com.iso.map.client.overlay;

import com.iso.map.IsoMap;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.data.MapData;
import com.iso.map.client.render.IsoRenderer;
import com.iso.map.client.render.TileManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import com.iso.map.client.data.CaveView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Other mods' coloured areas on the isometric map. For each map tile, the colours are painted onto the top
 * of whatever is highest in each block (ground, water, treetops), so they follow the terrain. Drawn straight
 * after their tile, so tiles in front still cover them.
 */
public final class OverlayTiles {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int TILE = IsoRenderer.TILE;
    /** Map tiles also draw one extra row of blocks all round (so they join without gaps): cover those too. */
    private static final int RING = 1;
    /** Below this many screen pixels per block, overlays use half detail (saves memory when zoomed out). */
    private static final double SHARP_FROM_PX_PER_BLOCK = 8;
    private static final int MAX_STARTS_PER_FRAME = 10;
    private static final int MAX_UPLOADS_PER_FRAME = 16;
    private static final int MAX_IN_FLIGHT = 16;
    /** Most overlay pictures kept; only ones off screen for a few frames are ever thrown away. */
    private static final int MAX_ENTRIES = 3000;

    /** s = overlay pixels per colour-map pixel (1 = half detail, 2 = sharp). */
    private record Key(int tx, int tz, int rot, int s) {}

    private static final class Entry {
        final Key key;
        final ResourceLocation id;
        DynamicTexture texture;
        int originX, originY, width, height;
        int version;
        boolean hasVersion, dirty, baking, linear;
        long lastUsed;

        Entry(Key key) {
            this.key = key;
            this.id = ResourceLocation.fromNamespaceAndPath(IsoMap.MODID,
                    "overlay_" + key.s() + "_" + key.rot() + "_" + key.tx() + "_" + key.tz());
        }
    }

    private record Result(Entry entry, NativeImage image, int originX, int originY, int version) {}

    private static final Map<Key, Entry> ENTRIES = new HashMap<>();
    private static final Queue<Result> RESULTS = new ConcurrentLinkedQueue<>();
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "IsoMap-Overlays");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private static long frame;
    private static int startsThisFrame;
    private static int inFlight;

    private OverlayTiles() {}

    /** Once per frame (from TileManager.beginFrame): puts finished overlays on the graphics card. */
    public static void beginFrame() {
        frame++;
        startsThisFrame = 0;
        int uploads = 0;
        Result r;
        while (uploads < MAX_UPLOADS_PER_FRAME && (r = RESULTS.poll()) != null) {
            inFlight--;
            Entry e = r.entry();
            e.baking = false;
            if (ENTRIES.get(e.key) != e) { // forgotten while drawing
                if (r.image() != null) r.image().close();
                continue;
            }
            e.version = r.version();
            e.hasVersion = true;
            if (r.image() == null) {
                release(e);
                continue;
            }
            uploads++;
            DynamicTexture tex = new DynamicTexture(r.image());
            Minecraft.getInstance().getTextureManager().register(e.id, tex); // also frees the old one
            e.texture = tex;
            e.linear = false;
            e.originX = r.originX();
            e.originY = r.originY();
            e.width = r.image().getWidth();
            e.height = r.image().getHeight();
        }
        if (ENTRIES.size() > MAX_ENTRIES) evict();
    }

    /** Draws a tile's overlay (called by TileManager right after the tile itself). */
    public static void draw(GuiGraphics graphics, int tx, int tz, int rot, TileManager.View v,
                            float alpha, double offsetY) {
        Minecraft mc = Minecraft.getInstance();
        if (!Overlays.any() || mc.level == null || CaveView.mapLayer() != CaveView.SURFACE) return; // not in cave view
        int s = v.pxPerBlock() >= SHARP_FROM_PX_PER_BLOCK ? 2 : 1;
        Entry e = ENTRIES.computeIfAbsent(new Key(tx, tz, rot, s), Entry::new);
        e.lastUsed = frame;
        int per = TILE / 16;
        ResourceKey<Level> dim = mc.level.dimension();
        // The ring of extra blocks can reach into the next chunk over, so include those chunks too.
        int version = Overlays.version(dim, tx * per - 1, tz * per - 1, tx * per + per, tz * per + per);
        if (!e.baking && (e.dirty || !e.hasVersion || e.version != version)) start(e, dim, version);
        if (e.texture == null) return;

        double zoom = v.zoom();
        int x = (int) Math.round(v.cx() + (e.originX / (double) s - v.camX()) * zoom);
        int y = (int) Math.round(v.cy() + (e.originY / (double) s - v.camY()) * zoom + offsetY);
        int x2 = (int) Math.round(v.cx() + ((e.originX + e.width) / (double) s - v.camX()) * zoom);
        int y2 = (int) Math.round(v.cy() + ((e.originY + e.height) / (double) s - v.camY()) * zoom + offsetY);
        if (x2 <= x || y2 <= y) return;

        // Sharp at whole-number sizes, smooth when shrinking or in between (like the tiles).
        double pixelScale = zoom / s;
        boolean wholeNumber = pixelScale >= 1 && Math.abs(pixelScale - Math.rint(pixelScale)) < 0.001;
        boolean linear = !wholeNumber;
        if (linear != e.linear) {
            e.texture.setFilter(linear, false);
            e.linear = linear;
        }

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        if (alpha < 1f) graphics.setColor(1f, 1f, 1f, alpha);
        graphics.blit(e.id, x, y, x2 - x, y2 - y, 0, 0, e.width, e.height, e.width, e.height);
        if (alpha < 1f) graphics.setColor(1f, 1f, 1f, 1f);
        RenderSystem.disableBlend();
    }

    /** A tile's land changed: redraw its overlay in every rotation and detail. */
    public static void markDirty(int tx, int tz) {
        for (int rot = 0; rot < 4; rot++) {
            for (int s = 1; s <= 2; s++) {
                Entry e = ENTRIES.get(new Key(tx, tz, rot, s));
                if (e != null) e.dirty = true;
            }
        }
    }

    /** Forgets everything (world, dimension or layer change). */
    public static void clear() {
        for (Entry e : ENTRIES.values()) release(e);
        ENTRIES.clear();
    }

    // ---------------------------------------------------------------- making an overlay

    private static void start(Entry e, ResourceKey<Level> dim, int version) {
        if (startsThisFrame >= MAX_STARTS_PER_FRAME || inFlight >= MAX_IN_FLIGHT) return;
        startsThisFrame++;
        int x0 = e.key.tx() * TILE, z0 = e.key.tz() * TILE, rot = e.key.rot(), s = e.key.s();
        e.dirty = false;
        // Ask the other mods for their colours here (on the render thread), draw in the background.
        int span = TILE + 2 * RING;
        int[] colours = Overlays.colours(dim, x0 - RING, z0 - RING, span, span);
        if (colours == null) {
            release(e);
            e.version = version;
            e.hasVersion = true;
            return;
        }
        MapData d = ExploredMap.buildArea(x0 - 16, z0 - 16, TILE + 32); // chunk-aligned, covers the ring
        e.baking = true;
        inFlight++;
        POOL.execute(() -> {
            NativeImage img = null;
            int[] origin = new int[2];
            try {
                img = bake(d, colours, x0, z0, rot, s, origin);
            } catch (Throwable t) {
                LOGGER.error("IsoMap: failed to draw map overlay for tile {} {}", x0 / TILE, z0 / TILE, t);
            }
            RESULTS.add(new Result(e, img, origin[0], origin[1], version));
        });
    }

    /** Paints each coloured block's top (a flat diamond), back to front, so nearer ones cover further ones. */
    private static NativeImage bake(MapData d, int[] colours, int x0, int z0, int rot, int s, int[] origin) {
        int span = TILE + 2 * RING;
        int n = span * span;
        long[] order = new long[n];
        int[] sx = new int[n], sy = new int[n], col = new int[n];
        int count = 0;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (int bz = 0; bz < span; bz++) {
            for (int bx = 0; bx < span; bx++) {
                int c = colours[bz * span + bx];
                if ((c >>> 24) == 0) continue;
                int x = x0 - RING + bx, z = z0 - RING + bz;
                int lx = x - d.originX, lz = z - d.originZ;
                if (!d.isKnown(lx, lz)) continue;
                int y = topOf(d, lx, lz);
                int i = IsoRenderer.rotI(x, z, rot), j = IsoRenderer.rotJ(x, z, rot);
                sx[count] = (i - j) * 2;
                sy[count] = i + j - 2 * y;
                col[count] = c;
                order[count] = ((long) (i + j) << 21) + count; // back to front, then by position
                minX = Math.min(minX, sx[count]);
                maxX = Math.max(maxX, sx[count]);
                minY = Math.min(minY, sy[count]);
                maxY = Math.max(maxY, sy[count]);
                count++;
            }
        }
        if (count == 0) return null;
        Arrays.sort(order, 0, count);

        // One extra see-through pixel all round, so the edges can be softened without dark lines.
        int left = minX * s - 2 * s - 1, top = minY * s - 1;
        int w = (maxX - minX) * s + 4 * s + 2, h = (maxY - minY) * s + 2 * s + 2;
        int[] px = new int[w * h];
        for (int k = 0; k < count; k++) {
            int idx = (int) (order[k] & ((1L << 21) - 1));
            int c = col[idx];
            if (s == 1) {
                // Exactly the shape of a block's top on the colour map: 2 pixels, then 4 below.
                int cx = sx[idx] - left, ry = sy[idx] - top;
                fillRow(px, w, h, ry, cx - 1, cx + 1, c);
                fillRow(px, w, h, ry + 1, cx - 2, cx + 2, c);
            } else {
                double cx = sx[idx] * s - left;
                int rowTop = sy[idx] * s - top;
                for (int r = 0; r < 2 * s; r++) {
                    double dy = Math.abs(r + 0.5 - s) / s;
                    double half = 2.0 * s * (1 - dy);
                    fillRow(px, w, h, rowTop + r, (int) Math.round(cx - half), (int) Math.round(cx + half), c);
                }
            }
        }

        bleed(px, w, h);
        NativeImage img = new NativeImage(w, h, true);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = px[y * w + x];
                if (p == 0) continue;
                img.setPixelRGBA(x, y, (p & 0xFF00FF00) | ((p & 0xFF) << 16) | ((p >> 16) & 0xFF)); // ARGB -> ABGR
            }
        }
        origin[0] = left;
        origin[1] = top;
        return img;
    }

    /** Colours pixels xa (included) to xb (not included) on one row. */
    private static void fillRow(int[] px, int w, int h, int y, int xa, int xb, int colour) {
        if (y < 0 || y >= h) return;
        for (int x = Math.max(0, xa); x < Math.min(w, xb); x++) px[y * w + x] = colour;
    }

    /**
     * Gives see-through pixels next to coloured ones that colour (still fully see-through), so smoothing
     * when zoomed out doesn't mix in black and draw dark lines along tile and zone edges.
     */
    static void bleed(int[] px, int w, int h) {
        int[] src = px.clone();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int k = y * w + x;
                if ((src[k] >>> 24) != 0) continue;
                int n = 0;
                if (x > 0 && (src[k - 1] >>> 24) != 0) n = src[k - 1];
                else if (x < w - 1 && (src[k + 1] >>> 24) != 0) n = src[k + 1];
                else if (y > 0 && (src[k - w] >>> 24) != 0) n = src[k - w];
                else if (y < h - 1 && (src[k + w] >>> 24) != 0) n = src[k + w];
                if (n != 0) px[k] = n & 0x00FFFFFF;
            }
        }
    }

    /** The height of what you see from above: skips air and small things like flowers and torches. */
    private static int topOf(MapData d, int lx, int lz) {
        int bottom = d.bottom(lx, lz);
        for (int y = d.top(lx, lz); y >= bottom; y--) {
            BlockState st = d.block(lx, y, lz);
            if (st.isAir()) continue;
            if (!st.getFluidState().isEmpty()) return y;
            if (IsoRenderer.kindOf(st) != MapData.KIND_NONE) return y;
        }
        return d.top(lx, lz);
    }

    private static void release(Entry e) {
        if (e.texture == null) return;
        Minecraft.getInstance().getTextureManager().release(e.id);
        e.texture = null;
    }

    /** Throws away the longest-unused overlays, but never ones seen in the last few frames. */
    private static void evict() {
        List<Entry> old = new ArrayList<>();
        for (Entry e : ENTRIES.values()) {
            if (!e.baking && e.lastUsed < frame - 3) old.add(e);
        }
        old.sort(Comparator.comparingLong(e -> e.lastUsed));
        for (Entry e : old) {
            if (ENTRIES.size() <= MAX_ENTRIES * 3 / 4) break;
            release(e);
            ENTRIES.remove(e.key);
        }
    }
}