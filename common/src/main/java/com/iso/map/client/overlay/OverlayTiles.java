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
import net.minecraft.tags.BlockTags;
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
        if (!Overlays.any(true) || mc.level == null || CaveView.mapLayer() != CaveView.SURFACE) return; // not in cave view
        int s = v.pxPerBlock() >= SHARP_FROM_PX_PER_BLOCK ? 2 : 1;
        Entry e = ENTRIES.computeIfAbsent(new Key(tx, tz, rot, s), Entry::new);
        e.lastUsed = frame;
        int per = TILE / 16;
        ResourceKey<Level> dim = mc.level.dimension();
        // The ring of extra blocks can reach into the next chunk over, so include those chunks too.
        int version = Overlays.version(true, dim, tx * per - 1, tz * per - 1, tx * per + per, tz * per + per);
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
        // Two kinds: areas that colour just the ground (like claims), and ones that colour everything (zones).
        int[] groundColours = Overlays.colours(true, false, dim, x0 - RING, z0 - RING, span, span);
        int[] coverColours = Overlays.colours(true, true, dim, x0 - RING, z0 - RING, span, span);
        if (groundColours == null && coverColours == null) {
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
                img = bake(d, groundColours != null ? groundColours : new int[span * span],
                        coverColours != null ? coverColours : new int[span * span], x0, z0, rot, s, origin);
            } catch (Throwable t) {
                LOGGER.error("IsoMap: failed to draw map overlay for tile {} {}", x0 / TILE, z0 / TILE, t);
            }
            RESULTS.add(new Result(e, img, origin[0], origin[1], version));
        });
    }

    /**
     * Paints the areas onto the map. colours: areas that colour just the ground, like paint on a flat map
     * (draping over small steps only). cover: areas that colour the whole land, slopes and cliffs too
     * (like zones). Both are drawn on the ground under trees and show through them, and get a thin outline
     * along the area's border. Back to front, so whatever
     * stands in front (a tree, a cliff, a wall) hides the paint behind it, over its top and down its sides.
     */
    private static NativeImage bake(MapData d, int[] colours, int[] cover, int x0, int z0, int rot, int s, int[] origin) {
        int span = TILE + 2 * RING;

        // 1. For every recorded column around here: the height of its ground, looking through trees
        //    (MIN_VALUE where nothing's recorded). Trees are left out completely: the colour is drawn on the
        //    ground under them and shows through them, so you can see an area's whole shape. Only the land
        //    itself (hills, cliffs) hides colour behind it.
        int area = d.size;
        int n = area * area;
        int[] grounds = new int[n];
        for (int lz = 0; lz < area; lz++) {
            for (int lx = 0; lx < area; lx++) {
                grounds[lz * area + lx] = d.isKnown(lx, lz) ? groundOf(d, lx, lz) : Integer.MIN_VALUE;
            }
        }
        int[] tops = grounds; // with trees left out, the top of each column is its ground
        Columns cols = new Columns(d, tops, grounds, colours, cover, span, x0, z0, rot);

        // 2. Each column: where it is on screen, whether its ground shows painted (coloured, and nothing
        //    like a tree on top of it), how far its two front sides show, and which sides are on a border.
        long[] order = new long[n];
        int[] gi = new int[n], gj = new int[n], col = new int[n], dropL = new int[n], dropR = new int[n];
        int[] border = new int[n];
        boolean[] covers = new boolean[n]; // coloured as an area that covers everything (trees, cliffs...)
        int count = 0;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        for (int lz = 0; lz < area; lz++) {
            for (int lx = 0; lx < area; lx++) {
                int y = tops[lz * area + lx];
                if (y == Integer.MIN_VALUE) continue;
                int x = d.originX + lx, z = d.originZ + lz;
                // Only this tile (and the ring of blocks round it). Columns further out belong to the next
                // tiles, which are drawn over this one anyway; rubbing out colour here for them left
                // see-through seams between tiles.
                int bx = x - (x0 - RING), bz = z - (z0 - RING);
                if (bx < 0 || bz < 0 || bx >= span || bz >= span) continue;
                int i = IsoRenderer.rotI(x, z, rot), j = IsoRenderer.rotJ(x, z, rot);
                // An area covering the land wins over one that colours just the ground.
                int cc = cols.cover(i, j);
                int c = cc != 0 ? cc : cols.paint(i, j);
                int left = cols.top(i, j + 1), right = cols.top(i + 1, j);
                covers[count] = cc != 0;
                gi[count] = i;
                gj[count] = j;
                col[count] = c;
                dropL[count] = left == Integer.MIN_VALUE ? 0 : Math.max(0, y - left);
                dropR[count] = right == Integer.MIN_VALUE ? 0 : Math.max(0, y - right);
                border[count] = c == 0 ? 0 : borderSides(cc != 0 ? cover : colours, span, x0, z0, i, j, rot, c);
                order[count] = ((long) (i + j) << 21) + count; // back to front, then by position
                if (c != 0) { // the picture covers every painted top, and the outline's steps down from it
                    int px = (i - j) * 2, py = i + j - 2 * y;
                    minX = Math.min(minX, px);
                    maxX = Math.max(maxX, px);
                    minY = Math.min(minY, py);
                    int lowest = Math.min(y - Math.max(dropL[count], dropR[count]),
                            cc != 0 ? cols.lowestCoverAround(i, j) : cols.lowestPaintedAround(i, j));
                    maxY = Math.max(maxY, py + 2 * Math.max(0, y - lowest));
                }
                count++;
            }
        }
        if (minX == Integer.MAX_VALUE) return null; // nothing painted here
        Arrays.sort(order, 0, count);

        // 3. Paint back to front.
        // One extra see-through pixel all round, so the edges can be softened without dark lines.
        int left = minX * s - 2 * s - 1, top = minY * s - 1;
        int w = (maxX - minX) * s + 4 * s + 2, h = (maxY - minY) * s + 2 * s + 2;
        int[] px = new int[w * h];
        int th = Math.max(1, Math.round(s / 8f)); // outline thickness in pixels
        for (int k = 0; k < count; k++) {
            int idx = (int) (order[k] & ((1L << 21) - 1));
            int i = gi[idx], j = gj[idx];
            int y = cols.top(i, j);
            int c = col[idx];
            int b = border[idx];
            // Too small for lines (zoomed right out): a block on the border is just painted stronger.
            if (s == 1 && b != 0) c = (EDGE_ALPHA << 24) | (c & 0xFFFFFF);

            double cx = (i - j) * 2 * s - left;     // the middle of the block, left to right
            double t0 = (i + j - 2 * y) * s - top;  // its top corner
            double mid = t0 + s, bot = t0 + 2.0 * s;
            double lx = cx - 2.0 * s, rx = cx + 2.0 * s;
            int hl = 2 * s * dropL[idx], hr = 2 * s * dropR[idx]; // side heights in pixels
            if (rx < 0 || lx >= w || t0 >= h || bot + Math.max(hl, hr) < 0) continue; // off the picture

            // A front side is painted only where the paint drapes over a small step down to more painted
            // ground (so gentle, bumpy land looks evenly painted). Cliffs, sides facing out of the area,
            // and anything over unpainted ground stay clear, and rub out what's behind them.
            // An area covering everything colours every side that doesn't face out of it, cliffs and all.
            boolean cov = covers[idx];
            int sideL = c != 0 && (b & 8) == 0 && (cov || dropL[idx] <= DRAPE && cols.paint(i, j + 1) != 0) ? c : 0;
            int sideR = c != 0 && (b & 2) == 0 && (cov || dropR[idx] <= DRAPE && cols.paint(i + 1, j) != 0) ? c : 0;

            // Its top (painted, or rubbing out what's behind), then its two front sides.
            paintTop(px, w, h, cx, t0, s, 0, c);
            for (int x = (int) Math.round(lx); x < (int) Math.round(cx); x++) {
                int e = (int) Math.round(mid + (x + 0.5 - lx) / 2.0);  // the top's lower-left edge at this x
                fillColumn(px, w, h, x, e, e + hl, sideL);
            }
            for (int x = (int) Math.round(cx); x < (int) Math.round(rx); x++) {
                int e = (int) Math.round(bot - (x + 0.5 - cx) / 2.0);  // the top's lower-right edge at this x
                fillColumn(px, w, h, x, e, e + hr, sideR);
            }
            paintTop(px, w, h, cx, t0, s, s, c); // its lower half again, over the sides' rounding

            // The outline along the border, on this top's edges...
            if (b == 0 || s == 1) continue;
            int line = (EDGE_ALPHA << 24) | (c & 0xFFFFFF);
            if ((b & 1) != 0) edgeLine(px, w, h, cx, t0, lx, mid, cx, mid, th, line);  // toward i-1: upper-left
            if ((b & 4) != 0) edgeLine(px, w, h, cx, t0, rx, mid, cx, mid, th, line);  // toward j-1: upper-right
            if ((b & 2) != 0) edgeLine(px, w, h, rx, mid, cx, bot, cx, mid, th, line); // toward i+1: lower-right
            if ((b & 8) != 0) edgeLine(px, w, h, lx, mid, cx, bot, cx, mid, th, line); // toward j+1: lower-left
            // ...and where the ground steps down a little along the border, a line down the step to the lower
            // ground, so the outline stays unbroken (not down cliffs). At the top's left, right and front corners.
            // (An area covering everything: down any height, cliffs too, since it colours them.)
            int maxStep = cov ? Integer.MAX_VALUE : DRAPE;
            if ((b & (1 | 8)) != 0) stepDown(px, w, h, lx, mid, y, cols.lowestAt(i, j + 1, cov), s, th, 1, line, maxStep);
            if ((b & (4 | 2)) != 0) stepDown(px, w, h, rx - 1, mid, y, cols.lowestAt(i + 1, j, cov), s, th, -1, line, maxStep);
            if ((b & (2 | 8)) != 0) stepDown(px, w, h, cx, bot, y, cols.lowestAt(i + 1, j + 1, cov), s, th, -1, line, maxStep);
        }

        boolean anyLeft = false;
        for (int p : px) {
            if (p != 0) {
                anyLeft = true;
                break;
            }
        }
        if (!anyLeft) return null; // everything coloured is hidden behind something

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

    /** The paint drapes over steps in the ground up to this many blocks high; bigger drops stay clear. */
    private static final int DRAPE = 2;

    /** How strong the outline along an area's border is (0-255). */
    private static final int EDGE_ALPHA = 0xE0;

    /**
     * Which sides of the block at rotated grid (i, j) are on its area's border: a neighbour with no colour
     * or a different colour. Neighbours outside the colour grid count as the same (the next tile draws them).
     */
    private static int borderSides(int[] colours, int span, int x0, int z0, int i, int j, int rot, int c) {
        int sides = 0;
        if (differs(colours, span, x0, z0, i - 1, j, rot, c)) sides |= 1;
        if (differs(colours, span, x0, z0, i + 1, j, rot, c)) sides |= 2;
        if (differs(colours, span, x0, z0, i, j - 1, rot, c)) sides |= 4;
        if (differs(colours, span, x0, z0, i, j + 1, rot, c)) sides |= 8;
        return sides;
    }

    private static boolean differs(int[] colours, int span, int x0, int z0, int i, int j, int rot, int c) {
        int x = rot == 1 ? j : rot == 2 ? -i : rot == 3 ? -j : i;
        int z = rot == 1 ? -i : rot == 2 ? -j : rot == 3 ? i : j;
        int bx = x - (x0 - RING), bz = z - (z0 - RING);
        if (bx < 0 || bz < 0 || bx >= span || bz >= span) return false;
        int o = colours[bz * span + bx];
        return (o >>> 24) == 0 || (o & 0xFFFFFF) != (c & 0xFFFFFF);
    }

    /**
     * A block's top (a diamond) from row fromRow down. At the smallest size it's exactly the shape used on
     * the colour map: 2 pixels, then 4 below.
     */
    private static void paintTop(int[] px, int w, int h, double cx, double t0, int s, int fromRow, int colour) {
        if (s == 1) {
            int x = (int) cx, y = (int) t0;
            if (fromRow <= 0) fillRow(px, w, h, y, x - 1, x + 1, colour);
            fillRow(px, w, h, y + 1, x - 2, x + 2, colour);
            return;
        }
        for (int r = fromRow; r < 2 * s; r++) {
            double dy = Math.abs(r + 0.5 - s) / s;
            double half = 2.0 * s * (1 - dy);
            fillRow(px, w, h, (int) t0 + r, (int) Math.round(cx - half), (int) Math.round(cx + half), colour);
        }
    }

    /** Colours pixels ya (included) to yb (not included) in one column. */
    private static void fillColumn(int[] px, int w, int h, int x, int ya, int yb, int colour) {
        if (x < 0 || x >= w) return;
        for (int y = Math.max(0, ya); y < Math.min(h, yb); y++) px[y * w + x] = colour;
    }

    /** Colours pixels xa (included) to xb (not included) on one row. */
    private static void fillRow(int[] px, int w, int h, int y, int xa, int xb, int colour) {
        if (y < 0 || y >= h) return;
        for (int x = Math.max(0, xa); x < Math.min(w, xb); x++) px[y * w + x] = colour;
    }

    /**
     * A line th pixels thick from (ax, ay) to (bx, by), thickened toward (inX, inY) (the middle of the
     * block's top), so it stays on the block.
     */
    private static void edgeLine(int[] px, int w, int h, double ax, double ay, double bx, double by,
                                 double inX, double inY, int th, int colour) {
        int steps = (int) Math.ceil(Math.max(Math.abs(bx - ax), Math.abs(by - ay))) + 1;
        for (int t = 0; t <= steps; t++) {
            double f = t / (double) steps;
            double x = ax + (bx - ax) * f, y = ay + (by - ay) * f;
            double dx = inX - x, dy = inY - y;
            double len = Math.sqrt(dx * dx + dy * dy);
            if (len > 0) {
                dx /= len;
                dy /= len;
            }
            for (int k = 0; k < th; k++) {
                int qx = (int) Math.floor(x + dx * (k + 0.5)), qy = (int) Math.floor(y + dy * (k + 0.5));
                if (qx >= 0 && qy >= 0 && qx < w && qy < h) px[qy * w + qx] = colour;
            }
        }
    }

    /**
     * A vertical line down a step in the ground, from a corner at height y down to the same corner at
     * height lower (nothing if lower isn't below y). side = which way (+1 right, -1 left) it's thickened.
     */
    private static void stepDown(int[] px, int w, int h, double x, double y0, int y, int lower, int s, int th,
                                 int side, int colour, int maxStep) {
        if (lower == Integer.MIN_VALUE || lower >= y) return;
        if (y - lower > maxStep) return; // a cliff the paint (and its outline) doesn't go down
        int from = (int) Math.round(y0), to = (int) Math.round(y0 + 2.0 * s * (y - lower));
        for (int k = 0; k < th; k++) fillColumn(px, w, h, (int) Math.round(x) + k * side, from, to + 1, colour);
    }

    /**
     * The columns around a tile by rotated grid position (i, j): their tops, their ground, and their paint.
     * Outside the recorded area: MIN_VALUE / no paint.
     */
    private static final class Columns {
        private final MapData d;
        private final int[] tops, grounds, colours, cover;
        private final int span, x0, z0, rot;

        Columns(MapData d, int[] tops, int[] grounds, int[] colours, int[] cover, int span, int x0, int z0, int rot) {
            this.d = d;
            this.tops = tops;
            this.grounds = grounds;
            this.colours = colours;
            this.cover = cover;
            this.span = span;
            this.x0 = x0;
            this.z0 = z0;
            this.rot = rot;
        }

        private int index(int i, int j) {
            int x = rot == 1 ? j : rot == 2 ? -i : rot == 3 ? -j : i;
            int z = rot == 1 ? -i : rot == 2 ? -j : rot == 3 ? i : j;
            int lx = x - d.originX, lz = z - d.originZ;
            if (lx < 0 || lz < 0 || lx >= d.size || lz >= d.size) return -1;
            return lz * d.size + lx;
        }

        /** The top you see from above, or MIN_VALUE. */
        int top(int i, int j) {
            int k = index(i, j);
            return k < 0 ? Integer.MIN_VALUE : tops[k];
        }

        /** The colour its ground is painted, or 0: not in an area, or covered by something like a tree. */
        int paint(int i, int j) {
            int k = index(i, j);
            if (k < 0 || tops[k] == Integer.MIN_VALUE || grounds[k] != tops[k]) return 0;
            int x = rot == 1 ? j : rot == 2 ? -i : rot == 3 ? -j : i;
            int z = rot == 1 ? -i : rot == 2 ? -j : rot == 3 ? i : j;
            int bx = x - (x0 - RING), bz = z - (z0 - RING);
            if (bx < 0 || bz < 0 || bx >= span || bz >= span) return 0;
            int c = colours[bz * span + bx];
            return (c >>> 24) == 0 ? 0 : c;
        }

        /**
         * The colour of an area covering the land (slopes and cliffs too) at this column, or 0. Not where a
         * tree stands: trees stand on top of the colour, like on the ground.
         */
        int cover(int i, int j) {
            int k = index(i, j);
            if (k < 0 || tops[k] == Integer.MIN_VALUE || grounds[k] != tops[k]) return 0;
            int x = rot == 1 ? j : rot == 2 ? -i : rot == 3 ? -j : i;
            int z = rot == 1 ? -i : rot == 2 ? -j : rot == 3 ? i : j;
            int bx = x - (x0 - RING), bz = z - (z0 - RING);
            if (bx < 0 || bz < 0 || bx >= span || bz >= span) return 0;
            int c = cover[bz * span + bx];
            return (c >>> 24) == 0 ? 0 : c;
        }

        /** lowestPaintedAt, or for an area covering everything (cover = true), the lowest covered top. */
        int lowestAt(int ci, int cj, boolean cover) {
            if (!cover) return lowestPaintedAt(ci, cj);
            int low = Integer.MAX_VALUE;
            for (int di = -1; di <= 0; di++) {
                for (int dj = -1; dj <= 0; dj++) {
                    if (cover(ci + di, cj + dj) != 0) low = Math.min(low, top(ci + di, cj + dj));
                }
            }
            return low == Integer.MAX_VALUE ? Integer.MIN_VALUE : low;
        }

        /** The lowest covered top at any of a block's corners (for sizing the picture). */
        int lowestCoverAround(int i, int j) {
            int low = top(i, j);
            for (int ci = i; ci <= i + 1; ci++) {
                for (int cj = j; cj <= j + 1; cj++) {
                    int l = lowestAt(ci, cj, true);
                    if (l != Integer.MIN_VALUE) low = Math.min(low, l);
                }
            }
            return low;
        }

        /**
         * The lowest painted ground among the four blocks meeting at grid corner (ci, cj), or MIN_VALUE.
         * Where an outline goes down a step, it goes down to here.
         */
        int lowestPaintedAt(int ci, int cj) {
            int low = Integer.MAX_VALUE;
            for (int di = -1; di <= 0; di++) {
                for (int dj = -1; dj <= 0; dj++) {
                    if (paint(ci + di, cj + dj) != 0) low = Math.min(low, top(ci + di, cj + dj));
                }
            }
            return low == Integer.MAX_VALUE ? Integer.MIN_VALUE : low;
        }

        /** The lowest painted ground at any of a block's corners (for sizing the picture). */
        int lowestPaintedAround(int i, int j) {
            int low = top(i, j);
            for (int ci = i; ci <= i + 1; ci++) {
                for (int cj = j; cj <= j + 1; cj++) {
                    int l = lowestPaintedAt(ci, cj);
                    if (l != Integer.MIN_VALUE) low = Math.min(low, l);
                }
            }
            return low;
        }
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

    /** The height of the ground: like topOf, but looks through trees (leaves and logs) to what's under them. */
    private static int groundOf(MapData d, int lx, int lz) {
        int bottom = d.bottom(lx, lz);
        for (int y = d.top(lx, lz); y >= bottom; y--) {
            BlockState st = d.block(lx, y, lz);
            if (st.isAir()) continue;
            if (!st.getFluidState().isEmpty()) return y;
            if (st.is(BlockTags.LEAVES) || st.is(BlockTags.LOGS)) continue;
            if (IsoRenderer.kindOf(st) != MapData.KIND_NONE) return y;
        }
        return topOf(d, lx, lz);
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