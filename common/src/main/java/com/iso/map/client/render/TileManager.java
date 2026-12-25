package com.iso.map.client.render;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.data.MapData;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import com.iso.map.client.data.CaveView;
import com.iso.map.client.overlay.OverlayTiles;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Keeps track of map tiles: which exist, which need drawing, and which are loaded on the GPU. */
public final class TileManager {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int TILE = IsoRenderer.TILE;
    /** Extra blocks of data around each tile, so edge side-faces can see their neighbours. */
    private static final int MARGIN = 16;
    private static final int MAX_DATA_BUILDS_PER_FRAME = 24;
    private static final int MAX_UPLOADS_PER_FRAME = 16;
    /** Most time spent sending finished tiles to the graphics card per frame (4 ms). */
    private static final long UPLOAD_BUDGET_NANOS = 4_000_000L;
    /** How many tiles may be drawing in the background per baking thread. */
    private static final int IN_FLIGHT_PER_THREAD = 6;
    /** All tile resolutions that may exist (0 = colour). */
    private static final int[] ALL_RES = {0, 16, 32, 64};
    /** Textured resolutions, smallest first. */
    private static final int[] TEXTURE_RES = {16, 32, 64};
    /** How long a sharper version takes to fade in over the old one (milliseconds). */
    private static final long FADE_MS = 250;
    /** How long a newly appearing tile takes to rise into place (milliseconds). */
    private static final long RISE_MS = 1100;
    /** How far below its place a newly appearing tile starts, in blocks of height. */
    private static final double RISE_BLOCKS = 10;
    /** Background preparation only looks for work every few frames. */
    private static final int PREFETCH_EVERY_FRAMES = 3;
    /**
     * When a chunk is explored for the first time, tiles this far away (blocks) are redrawn too:
     * until then they assumed solid ground there, which can hide parts of caves and cliffs
     * well beyond the normal margin.
     */
    private static final int NEW_CHUNK_REACH = 48;
    /** Rough ground height used to find a tile's middle on screen (only for ordering). */
    private static final int TYPICAL_HEIGHT = 64;
    /** How often (frames) tiles marked "nothing here" are checked again, in case that was wrong. */
    private static final int RECHECK_EMPTY_FRAMES = 30;
    /** Most times a tile is checked again before we believe it really is empty. */
    private static final int MAX_EMPTY_RETRIES = 3;
    /** Map brightness (0-1) at or above which there's no night glow at all. */
    private static final float GLOW_DAY_BRIGHTNESS = 0.92f;
    /** How much darker than that it must get for the glow to be at full strength. */
    private static final float GLOW_FADE_RANGE = 0.42f;
    /** Strength of the soft warm haze drawn over lit areas at night. */
    private static final float GLOW_HAZE = 0.18f;

    /** How important a drawing job is: lower goes first. */
    private static final int JOB_MISSING = 0;  // on screen with nothing to show yet
    private static final int JOB_UPGRADE = 1;  // on screen, a sharper or redrawn version
    private static final int JOB_PREFETCH = 2; // getting ready for later

    /** Where a view is looking: rotation, camera (colour-map pixels), zoom and screen area (real pixels). */
    public record View(int rot, double camX, double camY, double pxPerBlock, int cx, int cy,
                       int left, int top, int right, int bottom, int minY, int maxY) {
        /** Screen pixels per colour-map pixel. */
        public double zoom() {
            return pxPerBlock / 4.0;
        }
    }

    /** drawn = tiles shown; missing = explored tiles with nothing ready to show yet. */
    public record DrawStats(int drawn, int missing) {}

    /** res = 0 for colour tiles, 16/32/64 for textured tiles. */
    private record TileKey(int tx, int tz, int rot, int res) {}

    private static final class Tile {
        final TileKey key;
        final ResourceLocation id;
        final ResourceLocation glowId;
        final int scale; // image pixels per colour-map pixel
        DynamicTexture texture;
        int originX, originY, width, height;
        // The night light layer (null if nothing glows in this tile). Position and size in colour-map pixels.
        DynamicTexture glow;
        int glowX, glowY, glowW, glowH;
        boolean empty;
        boolean dirty;
        boolean baking;
        boolean linear; // texture currently uses smooth filtering
        long lastUsed;
        long appearAt;  // when this tile first got an image (ms) - redraws don't change it
        boolean rises;  // true only if this tile brought new land onto the map (plays the rise animation)
        int retries;    // times an "empty" mark has been checked again (see stillEmpty)

        Tile(TileKey key) {
            this.key = key;
            this.scale = key.res() == 0 ? 1 : key.res() / 4;
            String name = "tile_" + key.res() + "_" + key.rot() + "_" + key.tx() + "_" + key.tz();
            this.id = ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, name);
            this.glowId = ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, name + "_glow");
        }

        long bytes() {
            long b = (long) width * height * 4;
            if (glow != null) b += (long) glowW * glowH * 4;
            return b;
        }
    }

    /** failed = drawing went wrong (e.g. out of memory): try the tile again later instead of treating it as empty. */
    private record Result(Tile tile, IsoRenderer.BakedImage image, boolean failed) {}

    // ---------------------------------------------------------------- running low on memory

    /**
     * When the game runs out of memory for map pictures, the map backs off instead of making it worse:
     * it uses less memory for a while (unloading tiles you can't see) and waits a few seconds before
     * drawing more. memoryScale recovers slowly once things are fine again.
     */
    private static volatile double memoryScale = 1.0;
    private static volatile long pauseUntil = 0;
    private static volatile long lastMemoryWarning = 0;
    private static long lastRecovery = 0;

    private static boolean isOutOfMemory(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof OutOfMemoryError) return true;
            String msg = t.getMessage();
            if (msg != null && msg.startsWith("Unable to allocate")) return true;
        }
        return false;
    }

    private static void onOutOfMemory() {
        long now = System.currentTimeMillis();
        memoryScale = Math.max(0.25, memoryScale * 0.5);
        pauseUntil = now + 5000;
        if (now - lastMemoryWarning > 30000) {
            lastMemoryWarning = now;
            LOGGER.warn("IsoMap: the game is out of memory for map pictures; using less for now ("
                    + "try a lower 'Map memory limit' or performance preset, or give Minecraft less RAM if your PC is short)");
        }
    }

    /** A tile waiting to be drawn: the work itself, and how important it is. */
    private record Job(Tile tile, Runnable work, int kind) {}

    private static final Map<TileKey, Tile> TILES = new HashMap<>();
    private static final Queue<Result> RESULTS = new ConcurrentLinkedQueue<>();
    /** Tiles waiting for a drawing thread. Each free thread takes the most important one right then. */
    private static final List<Job> JOBS = new ArrayList<>();
    /** Where you're looking right now, so waiting jobs nearest the middle of the view go first. */
    private static volatile View focus;

    /** Per rotation: chunks whose land has appeared on the map (the cloud edges wrap these). */
    private static final LongOpenHashSet[] REVEALED = {
            new LongOpenHashSet(), new LongOpenHashSet(), new LongOpenHashSet(), new LongOpenHashSet()};
    /** Chunks that appeared a moment ago: {chunk key, rotation, time ms}, for the clouds rolling back. */
    private static final List<long[]> RECENT = new ArrayList<>();
    /** Goes up whenever the revealed chunks change, so the clouds know to update. */
    private static int revealVersion = 0;

    private static ExecutorService pool;
    private static int poolThreads;
    private static long frame = 0;
    private static long memoryBytes = 0;
    private static int inFlight = 0;
    private static int buildsThisFrame = 0;
    /** Most tiles that may be started this frame (smaller for background work). */
    private static int buildLimit = MAX_DATA_BUILDS_PER_FRAME;
    private static boolean lastShell = true;
    private static boolean lastShading = true;
    private static boolean lastSmall = true;
    private static boolean lastFancy = true;
    private static volatile boolean clearRequested = false;
    private static float tintR = 1f, tintG = 1f, tintB = 1f;
    /** How strongly lights glow right now: 0 in daylight, 1 at night. */
    private static float glowStrength = 0f;
    /** Which layer the map is showing: CaveView.SURFACE or a cave band. */
    private static int layer = CaveView.SURFACE;

    private TileManager() {}

    private static ExecutorService pool() {
        int threads = IsoMapConfig.BAKE_THREADS.get();
        if (pool == null || threads != poolThreads) {
            if (pool != null) pool.shutdown(); // lets running and waiting jobs finish
            poolThreads = threads;
            pool = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "IsoMap-Baker");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
        }
        return pool;
    }

    /** Safe to call from any thread: everything is redrawn on the next frame. */
    public static void requestClear() {
        clearRequested = true;
    }

    /**
     * Colour the map is multiplied by when drawn (night tint). 1,1,1 = unchanged.
     * The darker it is, the more torches and other lights glow.
     */
    public static void setTint(float r, float g, float b) {
        tintR = r;
        tintG = g;
        tintB = b;
        float brightness = (r + g + b) / 3f;
        glowStrength = Math.max(0f, Math.min(1f, (GLOW_DAY_BRIGHTNESS - brightness) / GLOW_FADE_RANGE));
    }

    /** Tells the drawing threads where you're looking, so the nearest waiting tiles go first. */
    public static void setFocus(View v) {
        focus = v;
    }

    // ---------------------------------------------------------------- revealed chunks (for the clouds)

    /** Chunks whose land has appeared on the map in this rotation. Render thread only. */
    public static LongSet revealedChunks(int rot) {
        return REVEALED[rot & 3];
    }

    /** Changes whenever the revealed chunks change. */
    public static int revealVersion() {
        return revealVersion;
    }

    /** Chunks that appeared within the last rise time: {chunk key, rotation, time ms}. */
    public static List<long[]> recentReveals() {
        long now = System.currentTimeMillis();
        RECENT.removeIf(r -> now - r[2] > RISE_MS);
        return RECENT;
    }

    /** How long land takes to rise into place (milliseconds). */
    public static long riseMs() {
        return RISE_MS;
    }

    /**
     * A tile got an image: its explored chunks now count as shown, so the clouds can roll back.
     * Returns true if any of that land had never been shown before (in this rotation, at any detail).
     */
    private static boolean reveal(Tile tile, long now) {
        int rot = tile.key.rot();
        int per = TILE / 16;
        int cx0 = tile.key.tx() * per, cz0 = tile.key.tz() * per;
        boolean newLand = false;
        for (int dz = 0; dz < per; dz++) {
            for (int dx = 0; dx < per; dx++) {
                int cx = cx0 + dx, cz = cz0 + dz;
                if (!ExploredMap.isExplored(cx, cz)) continue;
                long key = ChunkPos.asLong(cx, cz);
                if (REVEALED[rot].add(key)) {
                    RECENT.add(new long[]{key, rot, now});
                    revealVersion++;
                    newLand = true;
                }
            }
        }
        return newLand;
    }

    // ---------------------------------------------------------------- frames

    /** Call once per frame before any draw(): applies finished tiles and reacts to setting changes. */
    public static void beginFrame() {
        beginFrame(MAX_UPLOADS_PER_FRAME, MAX_DATA_BUILDS_PER_FRAME);
    }

    /** Same, with limits on how many finished tiles are uploaded and new ones started (background work). */
    public static void beginFrame(int maxUploads, int maxBuilds) {
        frame++;
        buildsThisFrame = 0;
        OverlayTiles.beginFrame();
        buildLimit = maxBuilds;

        boolean shell = true; // trees, buildings and everything above the ground are always drawn
        boolean shading = IsoMapConfig.SLOPE_SHADING.get();
        boolean small = IsoMapConfig.SHOW_SMALL_BLOCKS.get();
        boolean fancy = IsoMapConfig.FANCY_LEAVES.get();
        int wantedLayer = CaveView.mapLayer();
        if (clearRequested || shell != lastShell || shading != lastShading || small != lastSmall
                || fancy != lastFancy || wantedLayer != layer) {
            clearRequested = false;
            layer = wantedLayer;
            lastShell = shell;
            lastShading = shading;
            lastSmall = small;
            lastFancy = fancy;
            clear();
        }

        long now = System.currentTimeMillis();
        long uploadStart = System.nanoTime();
        int uploads = 0;
        Result result;
        // Stop early if uploading takes too long this frame (big textured tiles), so frames stay smooth.
        while (uploads < maxUploads
                && (uploads == 0 || System.nanoTime() - uploadStart < UPLOAD_BUDGET_NANOS)
                && (result = RESULTS.poll()) != null) {
            inFlight--;
            Tile tile = result.tile();
            tile.baking = false;

            if (TILES.get(tile.key) != tile) { // tile was cleared while drawing
                if (result.image() != null) result.image().close();
                continue;
            }
            if (result.failed()) {
                tile.dirty = true; // try again later
                continue;
            }
            if (result.image() == null) {
                // Only trust "nothing here" if nothing changed while it was being drawn. If new chunks
                // were recorded in the meantime, the tile is already waiting to be redrawn with them.
                if (!tile.dirty) {
                    tile.empty = true;
                    releaseTexture(tile);
                }
                continue;
            }

            uploads++;
            IsoRenderer.BakedImage img = result.image();
            boolean appearing = tile.texture == null; // first image (not a redraw of one already shown)
            if (tile.texture != null) memoryBytes -= tile.bytes();
            DynamicTexture texture = new DynamicTexture(img.image());
            Minecraft.getInstance().getTextureManager().register(tile.id, texture); // also closes the old one
            tile.texture = texture;
            tile.linear = false; // new textures start with sharp filtering
            tile.originX = img.originX();
            tile.originY = img.originY();
            tile.width = img.image().getWidth();
            tile.height = img.image().getHeight();

            // The night light layer: always smooth, so it looks like soft light.
            if (img.glow() != null) {
                DynamicTexture glow = new DynamicTexture(img.glow());
                Minecraft.getInstance().getTextureManager().register(tile.glowId, glow);
                glow.setFilter(true, false);
                tile.glow = glow;
                tile.glowX = img.glowX();
                tile.glowY = img.glowY();
                tile.glowW = img.glow().getWidth();
                tile.glowH = img.glow().getHeight();
            } else if (tile.glow != null) {
                Minecraft.getInstance().getTextureManager().release(tile.glowId);
                tile.glow = null;
            }

            boolean newLand = reveal(tile, now);
            if (appearing) {
                tile.appearAt = now;
                tile.rises = newLand; // only brand-new land rises; sharper or redrawn versions don't
            }
            memoryBytes += tile.bytes();
        }

        // About once a second, check tiles already on screen for land that isn't marked as shown yet.
        // A tile can get its picture (e.g. from disk, right after joining) before its chunks' map data
        // is ready; without this the clouds would stay over that land in that rotation for good.
        // Slowly use more memory again after running out, once it's been fine for a while.
        if (memoryScale < 1.0 && now - lastMemoryWarning > 60000 && now - lastRecovery > 30000) {
            lastRecovery = now;
            memoryScale = Math.min(1.0, memoryScale * 1.5);
        }

        if (now - lastRevealSweep >= 1000) {
            lastRevealSweep = now;
            for (Tile t : TILES.values()) {
                if (t.texture != null) reveal(t, now);
            }
        }
    }

    /** Last time the shown-land check ran (milliseconds). */
    private static long lastRevealSweep = 0;

    /** Call once per frame after all drawing: unloads old tiles when over the memory limit. */
    public static void endFrame() {
        evict();
    }

    /** Draws a view at full strength. See the full version below. */
    public static DrawStats draw(GuiGraphics graphics, View v, double targetPx, boolean allowBaking) {
        return draw(graphics, v, targetPx, allowBaking, 1f);
    }

    /**
     * Draws all visible tiles of a view, in REAL screen pixels (the caller scales the GUI so 1 unit = 1 pixel).
     * graphics may be null to only get tiles ready without drawing them.
     * targetPx = the zoom being moved to, which decides the level of detail.
     * allowBaking = false draws only what's already ready.
     * layerAlpha = how solid the whole view is drawn.
     */
    public static DrawStats draw(GuiGraphics graphics, View v, double targetPx, boolean allowBaking, float layerAlpha) {
        if (allowBaking) setFocus(v); // this is where you're looking: its tiles go first
        int wantedRes = wantsTextures(targetPx) ? resolutionFor(targetPx) : 0;
        long now = System.currentTimeMillis();
        double riseDistance = Math.max(10, RISE_BLOCKS * v.pxPerBlock() / 2); // screen pixels
        boolean nightLights = graphics != null && glowStrength > 0f && IsoMapConfig.NIGHT_LIGHTS.get();
        int drawn = 0;
        int missing = 0;
        List<Tile> urgent = allowBaking ? new ArrayList<>() : null;   // nothing to show yet
        List<Tile> upgrades = allowBaking ? new ArrayList<>() : null; // sharper versions

        for (int[] t : visibleTiles(v)) {
            int tx = t[0], tz = t[1];

            // The colour tile also tells us whether anything here has been explored at all.
            Tile colour = tile(tx, tz, v.rot(), 0);
            colour.lastUsed = frame;
            if (stillEmpty(colour)) continue;

            // The version we actually want at this zoom.
            Tile wanted = wantedRes == 0 ? colour : tile(tx, tz, v.rot(), wantedRes);
            wanted.lastUsed = frame;
            if (wanted != colour) stillEmpty(wanted);

            Tile show;
            Tile under = null;
            float alpha = 1f;
            if (wanted.texture != null) {
                show = wanted;
                // A sharper version that just got its first picture: fade it in over the version that was
                // showing before. Only when this tile first appears: a redraw of a tile already on screen
                // (new chunks explored nearby) just swaps in, since it looks almost the same anyway.
                // And only over an up-to-date version: an out-of-date one is missing the newly explored
                // land, so that part would fade in from the white sky behind it (a white flash).
                long age = now - wanted.appearAt;
                if (age < FADE_MS) {
                    under = closestReady(tx, tz, v.rot(), wantedRes, wantedRes);
                    if (under != null && (under.dirty || under.baking)) under = null;
                    if (under != null) alpha = Math.max(0.05f, age / (float) FADE_MS);
                }
            } else {
                // Not drawn yet: keep showing the closest version we already have.
                show = closestReady(tx, tz, v.rot(), wantedRes, -1);
            }

            if (allowBaking) {
                if (show == null) {
                    missing++;
                    // Quick colour version first, then the one we really want.
                    if (colour.dirty && !colour.baking) urgent.add(colour);
                    if (wanted != colour && wanted.dirty && !wanted.baking) upgrades.add(wanted);
                } else if (wanted.dirty && !wanted.baking) {
                    upgrades.add(wanted);
                }
            } else if (show == null) {
                missing++;
            }

            if (graphics == null) continue;
            if (under != null) {
                under.lastUsed = frame;
                blitTile(graphics, under, v, layerAlpha, 0, nightLights);
            }
            if (show != null) {
                show.lastUsed = frame;
                // A spot appearing for the first time rises up into place.
                double offset = 0;
                if (under == null && show.rises) {
                    long sinceAppear = now - show.appearAt;
                    if (sinceAppear >= 0 && sinceAppear < RISE_MS) {
                        double p = sinceAppear / (double) RISE_MS;
                        double eased = 1 - Math.pow(1 - p, 3); // fast start, gentle landing
                        offset = (1 - eased) * riseDistance;
                        alpha *= (float) Math.min(1.0, p * 6.0); // solid almost straight away, then rises
                    }
                }
                blitTile(graphics, show, v, alpha * layerAlpha, offset, nightLights);
                drawn++;
            }
        }

        if (allowBaking) {
            if (startJobs(urgent, v, JOB_MISSING)) startJobs(upgrades, v, JOB_UPGRADE);
        }
        return new DrawStats(drawn, missing);
    }

    /**
     * Quietly gets tiles ready for a view that isn't fully on screen yet (around the edges, zoomed
     * further out, or another rotation). Only uses spare time and memory, so it never slows down
     * what's on screen.
     */
    public static void prefetch(View v, int res) {
        if (frame % PREFETCH_EVERY_FRAMES != 0) return;
        if (memoryBytes > memoryLimit() * 3 / 4) return;
        pool();
        List<Tile> toBake = new ArrayList<>();
        for (int[] t : visibleTiles(v)) {
            Tile colour = tile(t[0], t[1], v.rot(), 0);
            if (stillEmpty(colour)) continue;
            Tile tile = res == 0 ? colour : tile(t[0], t[1], v.rot(), res);
            tile.lastUsed = frame; // keep it loaded
            if (tile.dirty && !tile.baking) toBake.add(tile);
        }
        if (inFlight >= poolThreads * IN_FLIGHT_PER_THREAD / 2) return; // leave room for what's on screen
        startJobs(toBake, v, JOB_PREFETCH);
    }

    /** Starts tiles (nearest the middle of the view first). Returns false once this frame's budget is used up. */
    private static boolean startJobs(List<Tile> tiles, View v, int kind) {
        if (tiles.isEmpty()) return true;
        tiles.sort(Comparator.comparingDouble(t -> centreDistance(v, t.key.tx(), t.key.tz())));
        for (Tile t : tiles) {
            if (!t.dirty || t.baking) continue;
            if (!schedule(t, kind)) return false;
        }
        return true;
    }

    /** Rough squared distance (colour-map pixels) from a tile's middle to the middle of the view. */
    private static double centreDistance(View v, int tx, int tz) {
        int wx = tx * TILE + TILE / 2, wz = tz * TILE + TILE / 2;
        double dx = IsoRenderer.screenX(wx, wz, v.rot()) - v.camX();
        double dy = IsoRenderer.screenY(wx, wz, TYPICAL_HEIGHT, v.rot()) - v.camY();
        return dx * dx + dy * dy * 4; // screen is wider than tall in these units
    }

    /** Explored-or-not tiles whose area could be on screen in this view, back to front. */
    public static List<int[]> visibleTiles(View v) {
        List<int[]> visible = new ArrayList<>();
        double zoom = v.zoom();
        if (zoom <= 0) return visible;

        // Visible area in colour-map pixels.
        double gLeft = v.camX() + (v.left() - v.cx()) / zoom;
        double gRight = v.camX() + (v.right() - v.cx()) / zoom;
        double gTop = v.camY() + (v.top() - v.cy()) / zoom;
        double gBottom = v.camY() + (v.bottom() - v.cy()) / zoom;

        // Range of (i - j) and (i + j), allowing for any block height.
        double dMin = gLeft / 2 - 2, dMax = gRight / 2 + 2;
        double sMin = gTop + 2.0 * v.minY() - 2, sMax = gBottom + 2.0 * v.maxY() + 2;

        int tiMin = Math.floorDiv((int) Math.floor((sMin + dMin) / 2), TILE);
        int tiMax = Math.floorDiv((int) Math.ceil((sMax + dMax) / 2), TILE);
        int tjMin = Math.floorDiv((int) Math.floor((sMin - dMax) / 2), TILE);
        int tjMax = Math.floorDiv((int) Math.ceil((sMax - dMin) / 2), TILE);

        for (int ti = tiMin; ti <= tiMax; ti++) {
            for (int tj = tjMin; tj <= tjMax; tj++) {
                double tdMin = TILE * ti - (TILE * tj + TILE - 1);
                double tdMax = TILE * ti + TILE - 1 - TILE * tj;
                if (tdMax < dMin || tdMin > dMax) continue;
                double tsMin = TILE * (ti + tj);
                double tsMax = tsMin + 2 * (TILE - 1);
                if (tsMax < sMin || tsMin > sMax) continue;
                visible.add(new int[]{
                        IsoRenderer.worldTileX(ti, tj, v.rot()),
                        IsoRenderer.worldTileZ(ti, tj, v.rot()),
                        ti + tj});
            }
        }
        visible.sort(Comparator.comparingInt(a -> a[2])); // back to front
        return visible;
    }

    /**
     * Draws one tile at the right place and size, with the night tint, optional fade, and a downward
     * offset. At night its light layer is drawn straight after, so tiles in front still cover it.
     */
    private static void blitTile(GuiGraphics graphics, Tile t, View v, float alpha, double offsetY,
                                 boolean nightLights) {
        double zoom = v.zoom();
        double s = t.scale;
        int x = (int) Math.round(v.cx() + (t.originX / s - v.camX()) * zoom);
        int y = (int) Math.round(v.cy() + (t.originY / s - v.camY()) * zoom + offsetY);
        int x2 = (int) Math.round(v.cx() + ((t.originX + t.width) / s - v.camX()) * zoom);
        int y2 = (int) Math.round(v.cy() + ((t.originY + t.height) / s - v.camY()) * zoom + offsetY);
        if (x2 <= x || y2 <= y) return;

        // Sharp pixels at whole-number sizes; smooth when shrinking or at in-between sizes,
        // so in-between zoom levels don't speckle.
        double pixelScale = zoom / s;
        boolean wholeNumber = pixelScale >= 1 && Math.abs(pixelScale - Math.rint(pixelScale)) < 0.001;
        boolean linear = !wholeNumber;
        if (linear != t.linear) {
            t.texture.setFilter(linear, false);
            t.linear = linear;
        }

        boolean tinted = tintR != 1f || tintG != 1f || tintB != 1f;
        // Always blend: smoothed tile edges are partly see-through and must mix with what's behind.
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        if (alpha < 1f || tinted) graphics.setColor(tintR, tintG, tintB, alpha);
        graphics.blit(t.id, x, y, x2 - x, y2 - y, 0, 0, t.width, t.height, t.width, t.height);
        if (alpha < 1f || tinted) graphics.setColor(1f, 1f, 1f, 1f);
        RenderSystem.disableBlend();

        if (nightLights && t.glow != null) drawGlow(graphics, t, v, alpha, offsetY);
        OverlayTiles.draw(graphics, t.key.tx(), t.key.tz(), t.key.rot(), v, alpha, offsetY); // other mods' areas
    }

    /**
     * The night light layer over a tile. First it brightens what's already there (so the real block
     * colours show through, like real light), then adds a soft warm haze.
     */
    private static void drawGlow(GuiGraphics graphics, Tile t, View v, float alpha, double offsetY) {
        double zoom = v.zoom();
        int x = (int) Math.round(v.cx() + (t.glowX - v.camX()) * zoom);
        int y = (int) Math.round(v.cy() + (t.glowY - v.camY()) * zoom + offsetY);
        int x2 = (int) Math.round(v.cx() + (t.glowX + t.glowW - v.camX()) * zoom);
        int y2 = (int) Math.round(v.cy() + (t.glowY + t.glowH - v.camY()) * zoom + offsetY);
        if (x2 <= x || y2 <= y) return;
        float k = glowStrength * alpha;
        if (k <= 0f) return;

        RenderSystem.enableBlend();
        // 1. Brighten: colour on screen x (1 + glow), twice, so lit spots come back out of the dark.
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.DST_COLOR, GlStateManager.DestFactor.ONE,
                GlStateManager.SourceFactor.ZERO, GlStateManager.DestFactor.ONE);
        graphics.setColor(k, k, k, 1f);
        graphics.blit(t.glowId, x, y, x2 - x, y2 - y, 0, 0, t.glowW, t.glowH, t.glowW, t.glowH);
        graphics.blit(t.glowId, x, y, x2 - x, y2 - y, 0, 0, t.glowW, t.glowH, t.glowW, t.glowH);

        // 2. A soft warm haze added on top.
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE,
                GlStateManager.SourceFactor.ZERO, GlStateManager.DestFactor.ONE);
        float haze = k * GLOW_HAZE;
        graphics.setColor(haze, haze, haze, 1f);
        graphics.blit(t.glowId, x, y, x2 - x, y2 - y, 0, 0, t.glowW, t.glowH, t.glowW, t.glowH);

        graphics.setColor(1f, 1f, 1f, 1f);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
    }

    /** The already-drawn version of a tile whose resolution is closest to the one we want. */
    private static Tile closestReady(int tx, int tz, int rot, int wantedRes, int excludeRes) {
        Tile best = null;
        int bestDiff = Integer.MAX_VALUE;
        for (int r : ALL_RES) {
            if (r == excludeRes) continue;
            Tile t = TILES.get(new TileKey(tx, tz, rot, r));
            if (t == null || t.texture == null) continue;
            int diff = Math.abs(r - wantedRes);
            if (diff < bestDiff) {
                best = t;
                bestDiff = diff;
            }
        }
        return best;
    }

    /** True if block textures are shown at this many screen pixels per block. */
    public static boolean wantsTextures(double pxPerBlock) {
        IsoMapConfig.TextureMode mode = IsoMapConfig.TEXTURES.get();
        return (mode == IsoMapConfig.TextureMode.ALWAYS && pxPerBlock >= 6)
                || (mode == IsoMapConfig.TextureMode.ZOOMED_IN && pxPerBlock >= 12);
    }

    /**
     * Sharpest tile detail used: the setting, but never more than the resource pack can use.
     * A block's faces are squashed on the map (the top is a diamond half as tall as it is wide),
     * so to show every pixel of a texture the map needs about twice the pack's resolution:
     * a 16x pack needs 32, a 32x pack needs 64. 64 is the most the map goes to (memory).
     */
    public static int maxResolution() {
        int pack = BlockSprites.packResolution();
        int useful = pack * 2;
        int max = IsoMapConfig.MAX_TEXTURE_RESOLUTION.get().pixels;
        if (max == 0 || max > useful) max = useful;
        return Math.max(16, Math.min(64, max));
    }

    /** Texture resolution for a zoom: the smallest one at least as sharp as the screen, so it's only ever shrunk. */
    public static int resolutionFor(double pxPerBlock) {
        int max = maxResolution();
        for (int r : TEXTURE_RES) {
            if (r <= max && r >= pxPerBlock - 1e-6) return r;
        }
        return max;
    }

    public static boolean isBusy() {
        return inFlight > 0;
    }

    private static long memoryLimit() {
        return (long) (IsoMapConfig.TILE_MEMORY_MB.get() * 1024L * 1024L * memoryScale);
    }

    private static Tile tile(int tx, int tz, int rot, int res) {
        TileKey key = new TileKey(tx, tz, rot, res);
        Tile tile = TILES.get(key);
        if (tile == null) {
            tile = new Tile(key);
            tile.empty = !ExploredMap.hasTileData(tx, tz);
            tile.dirty = !tile.empty;
            TILES.put(key, tile);
        }
        return tile;
    }

    /**
     * Gets a tile ready to draw in the background (or to load from disk). Returns false if this
     * frame's budget is used up. The job waits in JOBS until a drawing thread is free; that thread
     * then picks whichever waiting job matters most at that moment.
     */
    private static boolean schedule(Tile tile, int kind) {
        if (buildsThisFrame >= buildLimit) return false;
        if (System.currentTimeMillis() < pauseUntil) return false; // just ran out of memory: wait a moment
        ExecutorService executor = pool();
        if (inFlight >= poolThreads * IN_FLIGHT_PER_THREAD) return false;
        buildsThisFrame++;

        int tx = tile.key.tx(), tz = tile.key.tz(), rot = tile.key.rot(), res = tile.key.res();
        // Collect the data on this thread (storage isn't thread-safe), draw on a background thread.
        MapData data = ExploredMap.buildArea(tx * TILE - MARGIN, tz * TILE - MARGIN, TILE + 2 * MARGIN);
        boolean shell = lastShell;
        boolean shading = lastShading;
        boolean small = lastSmall;
        boolean fancy = lastFancy;
        int focus = layer == CaveView.SURFACE ? MapData.NONE : CaveView.focusY(layer);
        // Which chunks around the tile are explored, so nothing hangs past the edge of the map.
        int chunkMargin = 7;
        int minCx = tx * (TILE / 16) - chunkMargin;
        int minCz = tz * (TILE / 16) - chunkMargin;
        int span = TILE / 16 + 2 * chunkMargin;
        IsoRenderer.ChunkMask mask = new IsoRenderer.ChunkMask(minCx, minCz, span, span,
                ExploredMap.exploredMask(minCx, minCz, span, span));
        // Saved copy on disk (if that setting is on and the tile hasn't changed since).
        Path folder = layer == CaveView.SURFACE ? TileDisk.styleFolder(shell, shading, small, fancy) : null; // cave tiles aren't saved
        Path file = folder != null ? TileDisk.tileFile(folder, tx, tz, rot, res) : null;
        boolean tryDisk = file != null && !TileDisk.isStale(tx, tz, rot, res);
        tile.dirty = false;
        tile.baking = true;
        inFlight++;

        Runnable work = () -> {
            IsoRenderer.BakedImage image = null;
            try {
                if (tryDisk) image = TileDisk.load(file);
                if (image == null) {
                    image = IsoRenderer.bake(data, mask, tx * TILE, tz * TILE, rot, shell, shading, res, small, fancy, focus);
                    if (file != null && image != null) {
                        TileDisk.save(file, image);
                        TileDisk.clearStale(tx, tz, rot, res);
                    }
                }
                RESULTS.add(new Result(tile, image, false));
            } catch (Throwable e) {
                boolean outOfMemory = isOutOfMemory(e);
                if (outOfMemory) {
                    onOutOfMemory();
                } else {
                    LOGGER.error("IsoMap: failed to draw tile {} {}", tx, tz, e);
                }
                if (image != null) image.close();
                // Out of memory: try again later. Anything else: leave it, so it doesn't fail over and over.
                RESULTS.add(new Result(tile, null, outOfMemory));
            }
        };
        synchronized (JOBS) {
            JOBS.add(new Job(tile, work, kind));
        }
        // One "go and do the most important waiting job" per job added, so every job gets done.
        executor.execute(TileManager::runMostImportantJob);
        return true;
    }

    /** Runs on a drawing thread: takes whichever waiting job matters most right now, and does it. */
    private static void runMostImportantJob() {
        Job best = null;
        synchronized (JOBS) {
            if (JOBS.isEmpty()) return;
            View f = focus;
            int bestIndex = 0;
            double bestScore = Double.MAX_VALUE;
            for (int k = 0; k < JOBS.size(); k++) {
                double s = jobScore(JOBS.get(k), f);
                if (s < bestScore) {
                    bestScore = s;
                    bestIndex = k;
                }
            }
            best = JOBS.remove(bestIndex);
        }
        best.work().run();
    }

    /** Lower = more important: what kind of job it is first, then how near the middle of your view. */
    private static double jobScore(Job job, View f) {
        double kindPart = job.kind() * 1e12;
        if (f == null) return kindPart;
        TileKey k = job.tile().key;
        if (k.rot() != f.rot()) return kindPart + 1e11; // another rotation: after this one's tiles
        return kindPart + centreDistance(f, k.tx(), k.tz());
    }

    /**
     * True if a tile really has nothing to show. A tile marked "nothing here" is checked again every
     * so often: if explored data has turned up for it since (for example loaded from disk after the
     * tile was first looked at), it's drawn after all. Only a few times, so truly empty tiles stay quiet.
     */
    private static boolean stillEmpty(Tile t) {
        if (!t.empty) return false;
        if (t.baking || t.retries >= MAX_EMPTY_RETRIES || frame % RECHECK_EMPTY_FRAMES != 0) return true;
        if (!ExploredMap.hasTileData(t.key.tx(), t.key.tz())) return true;
        t.retries++;
        t.empty = false;
        t.dirty = true;
        return false;
    }

    /** A chunk changed: redraw every tile whose area (including margin) touches it, and forget saved copies. */
    public static void markChunkDirty(int chunkX, int chunkZ) {
        markChunkDirty(chunkX, chunkZ, false);
    }

    /**
     * Same, but a chunk explored for the first time also redraws tiles further away
     * (see NEW_CHUNK_REACH), since they were drawn assuming solid ground there.
     */
    public static void markChunkDirty(int chunkX, int chunkZ, boolean newlyExplored) {
        markChunkDirty(chunkX, chunkZ, newlyExplored, CaveView.SURFACE);
    }

    /**
     * A chunk of one layer (the surface, or a cave band) changed. When the surface changes, saved
     * copies of its tiles are forgotten; when it's the layer the map is showing, its tiles are redrawn.
     */
    public static void markChunkDirty(int chunkX, int chunkZ, boolean newlyExplored, int changedLayer) {
        boolean surface = changedLayer == CaveView.SURFACE;
        boolean shown = changedLayer == layer;
        if (!surface && !shown) return;
        int reach = MARGIN + (newlyExplored ? NEW_CHUNK_REACH : 0);
        int x0 = chunkX * 16, x1 = x0 + 15;
        int z0 = chunkZ * 16, z1 = z0 + 15;
        int txMin = -Math.floorDiv(-(x0 - TILE + 1 - reach), TILE);
        int txMax = Math.floorDiv(x1 + reach, TILE);
        int tzMin = -Math.floorDiv(-(z0 - TILE + 1 - reach), TILE);
        int tzMax = Math.floorDiv(z1 + reach, TILE);
        for (int tx = txMin; tx <= txMax; tx++) {
            for (int tz = tzMin; tz <= tzMax; tz++) {
                if (surface) TileDisk.markStale(tx, tz);
                if (!shown) continue;
                OverlayTiles.markDirty(tx, tz);
                for (int rot = 0; rot < 4; rot++) {
                    for (int res : ALL_RES) {
                        Tile tile = TILES.get(new TileKey(tx, tz, rot, res));
                        if (tile != null) {
                            tile.empty = false;
                            tile.dirty = true;
                            tile.retries = 0;
                        }
                    }
                }
            }
        }
    }

    /** Unloads a tile's pictures (and its light layer) from video memory. */
    private static void releaseTexture(Tile tile) {
        if (tile.texture == null) return;
        memoryBytes -= tile.bytes();
        Minecraft.getInstance().getTextureManager().release(tile.id);
        tile.texture = null;
        if (tile.glow != null) {
            Minecraft.getInstance().getTextureManager().release(tile.glowId);
            tile.glow = null;
        }
    }

    /** Unloads the least recently seen tiles when over the memory limit. */
    private static void evict() {
        long limit = memoryLimit();
        if (memoryBytes > limit) {
            List<Tile> candidates = new ArrayList<>();
            for (Tile t : TILES.values()) {
                if (t.texture != null && t.lastUsed < frame) candidates.add(t);
            }
            candidates.sort(Comparator.comparingLong(t -> t.lastUsed));
            for (Tile t : candidates) {
                if (memoryBytes <= limit * 9 / 10) break;
                releaseTexture(t);
                t.dirty = true; // redraw if it comes back into view
            }
        }
        if (TILES.size() > 20000) {
            TILES.values().removeIf(t -> t.texture == null && !t.baking && t.lastUsed < frame - 600);
        }
    }

    /** Forgets all tiles (world change, settings change, resource reload). */
    public static void clear() {
        for (Tile t : TILES.values()) releaseTexture(t);
        OverlayTiles.clear();
        TILES.clear();
        memoryBytes = 0;
        for (LongOpenHashSet set : REVEALED) set.clear();
        RECENT.clear();
        revealVersion++;
    }
}