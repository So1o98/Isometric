package com.iso.map.client.render;

import com.iso.map.client.data.MapData;
import com.mojang.blaze3d.platform.NativeImage;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Draws one map tile into an image from the recorded blocks. Every block with a face the
 * camera can see is painted, back to front, so whatever is in front covers what's behind.
 * Safe to run on background threads.
 */
public final class IsoRenderer {
    /** Every ore block (the shared "c:ores" tag both NeoForge and Fabric use). */
    private static final TagKey<Block> ORES =
            TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c", "ores"));

    /** Tile size in blocks. */
    public static final int TILE = 32;
    /** Extra columns drawn around each tile so neighbouring tiles overlap (no seams). */
    private static final int RING = 1;
    /** How far along the line of sight to look for something solid in front of a block. */
    private static final int MAX_RAY = 64;

    /** Blocks below open sky that stay fully lit before the shadow starts. */
    private static final int DEPTH_START = 2;
    /** Over how many blocks the shadow goes from full light to darkest. */
    private static final int DEPTH_FADE_BLOCKS = 28;
    /** Brightness at the very bottom of a deep cave (0 = black, 1 = full light). */
    private static final float DEPTH_DARKEST = 0.1f;
    /** How many pixels of colour are spread into the see-through area around the drawing. */
    private static final int BLEED = 2;
    private static final int FALLBACK_WATER = 0x3F76E4;

    /** Brightness of a block right next to a full-strength light source (torch light is level 14). */
    private static final float TORCH_BRIGHTEST = 0.95f;
    /** How much torch light warms the colour: green and blue are toned down a little. */
    private static final float WARM_GREEN = 0.08f;
    private static final float WARM_BLUE = 0.25f;
    /** Most block layers the light is worked out for (keeps memory use sensible). */
    private static final int MAX_LIGHT_HEIGHT = 512;
    /** Colour of the night glow (red is full strength; green and blue are this much of it, out of 255). */
    private static final int GLOW_GREEN = 200;
    private static final int GLOW_BLUE = 135;
    /** How many times the night glow is softened (each pass spreads it about one pixel). */
    private static final int GLOW_BLUR_PASSES = 2;

    private static final Map<BlockState, Byte> KINDS = new ConcurrentHashMap<>();
    private static final Map<BlockState, Boolean> SOLID = new ConcurrentHashMap<>();
    private static final Map<BlockState, Byte> LIGHT_COST = new ConcurrentHashMap<>();

    /**
     * A drawn tile, plus where its top-left pixel sits in the whole map (in this tile's own pixels).
     * glow = the night light layer (one pixel per colour-map pixel), or null if nothing glows here;
     * glowX/glowY = where its top-left pixel sits, in colour-map pixels.
     */
    public record BakedImage(NativeImage image, int originX, int originY,
                             NativeImage glow, int glowX, int glowY) {
        public BakedImage(NativeImage image, int originX, int originY) {
            this(image, originX, originY, null, 0, 0);
        }

        /** Frees both pictures. */
        public void close() {
            image.close();
            if (glow != null) glow.close();
        }
    }

    /** Which chunks around a tile are explored. Chunks outside the mask count as explored. */
    public record ChunkMask(int minCx, int minCz, int w, int h, boolean[] known) {
        boolean explored(int x, int z) {
            int cx = (x >> 4) - minCx, cz = (z >> 4) - minCz;
            if (cx < 0 || cz < 0 || cx >= w || cz >= h) return true;
            return known[cz * w + cx];
        }
    }

    /**
     * A plain block of pixels to paint into (ARGB, 0 = nothing drawn). Much faster than
     * painting a Minecraft image pixel by pixel; it's copied into one once at the end.
     */
    private static final class Canvas {
        final int w, h;
        final int[] px;

        Canvas(int w, int h) {
            this.w = w;
            this.h = h;
            this.px = new int[w * h];
        }
    }

    private IsoRenderer() {}

    // ---------------------------------------------------------------- projection

    /** World (x, z) -> rotated grid (i, j). Colour-map pixels: x = (i - j) * 2, y = (i + j) - height * 2. */
    public static int rotI(int x, int z, int rot) {
        return switch (rot) {
            case 1 -> -z;
            case 2 -> -x;
            case 3 -> z;
            default -> x;
        };
    }

    public static int rotJ(int x, int z, int rot) {
        return switch (rot) {
            case 1 -> x;
            case 2 -> -z;
            case 3 -> -x;
            default -> z;
        };
    }

    public static int screenX(int x, int z, int rot) {
        return (rotI(x, z, rot) - rotJ(x, z, rot)) * 2;
    }

    public static int screenY(int x, int z, int y, int rot) {
        return (rotI(x, z, rot) + rotJ(x, z, rot)) - y * 2;
    }

    /** Rotated tile (ti, tj) -> world tile x. */
    public static int worldTileX(int ti, int tj, int rot) {
        return switch (rot) {
            case 1 -> tj;
            case 2 -> -ti - 1;
            case 3 -> -tj - 1;
            default -> ti;
        };
    }

    public static int worldTileZ(int ti, int tj, int rot) {
        return switch (rot) {
            case 1 -> -ti - 1;
            case 2 -> -tj - 1;
            case 3 -> ti;
            default -> tj;
        };
    }

    /** Position (u, v) inside a tile in rotated order -> world x / z. u, v may be outside 0..TILE-1. */
    private static int worldX(int x0, int u, int v, int rot) {
        return switch (rot) {
            case 1 -> x0 + v;
            case 2 -> x0 + TILE - 1 - u;
            case 3 -> x0 + TILE - 1 - v;
            default -> x0 + u;
        };
    }

    private static int worldZ(int z0, int u, int v, int rot) {
        return switch (rot) {
            case 1 -> z0 + TILE - 1 - u;
            case 2 -> z0 + TILE - 1 - v;
            case 3 -> z0 + u;
            default -> z0 + v;
        };
    }

    // ---------------------------------------------------------------- baking

    /**
     * Draws the tile whose north-west corner is world (x0, z0).
     * res = 0 for the colour view, or pixels per block (16/32/64) for textures.
     * Returns null if nothing in the tile is explored.
     */
    public static BakedImage bake(MapData d, ChunkMask mask, int x0, int z0, int rot,
                                  boolean showShell, boolean shading, int res,
                                  boolean smallBlocks, boolean fancyLeaves) {
        return bake(d, mask, x0, z0, rot, showShell, shading, res, smallBlocks, fancyLeaves, MapData.NONE);
    }

    /**
     * Same, for cave view: focusY = the height shown brightest (caves further above or below fade
     * into the dark), or MapData.NONE for the normal surface view.
     */
    public static BakedImage bake(MapData d, ChunkMask mask, int x0, int z0, int rot,
                                  boolean showShell, boolean shading, int res,
                                  boolean smallBlocks, boolean fancyLeaves, int focusY) {
        return new Baker(d, mask, x0, z0, rot, showShell, shading, res, smallBlocks, fancyLeaves, focusY).run();
    }

    private static final class Baker {
        final MapData d;
        final ChunkMask mask;
        final int x0, z0, rot, res, f;
        final boolean showShell, shading, textured, smallBlocks, fancy;
        // World steps for the neighbours that matter on screen.
        final int leftDx, leftDz;   // in front, to the left
        final int rightDx, rightDz; // in front, to the right
        final int backDx, backDz;   // behind (for slope shading)
        final int diagDx, diagDz;   // straight towards the camera (along the line of sight)
        final int[] surfaceCache;
        /** Cave view: the height shown brightest (MapData.NONE = surface view). */
        final int focusY;

        // Light from torches, lava etc. (null when there are no light sources nearby).
        byte[] blockLight;
        int lightMinY, lightH, lightArea;

        // Night glow strength (0-255) per colour-map pixel (null when there are no light sources nearby).
        int[] glow;
        int glowW, glowH;

        Baker(MapData d, ChunkMask mask, int x0, int z0, int rot, boolean showShell, boolean shading,
              int res, boolean smallBlocks, boolean fancy, int focusY) {
            this.focusY = focusY;
            this.d = d;
            this.mask = mask;
            this.x0 = x0;
            this.z0 = z0;
            this.rot = rot;
            this.res = res;
            this.textured = res > 0;
            this.f = textured ? res / 4 : 1; // image pixels per colour-map pixel
            this.showShell = showShell;
            this.shading = shading;
            this.smallBlocks = smallBlocks;
            this.fancy = fancy;

            int bx = worldX(x0, 0, 0, rot), bz = worldZ(z0, 0, 0, rot);
            leftDx = worldX(x0, 0, 1, rot) - bx;
            leftDz = worldZ(z0, 0, 1, rot) - bz;
            rightDx = worldX(x0, 1, 0, rot) - bx;
            rightDz = worldZ(z0, 1, 0, rot) - bz;
            backDx = -rightDx;
            backDz = -rightDz;
            diagDx = leftDx + rightDx;
            diagDz = leftDz + rightDz;

            surfaceCache = new int[d.size * d.size];
            Arrays.fill(surfaceCache, MapData.NONE);
        }

        BakedImage run() {
            int lo = -RING, hi = TILE - 1 + RING;

            boolean anyOwn = false;
            for (int u = 0; u < TILE && !anyOwn; u++) {
                for (int v = 0; v < TILE && !anyOwn; v++) {
                    if (known(worldX(x0, u, v, rot), worldZ(z0, u, v, rot))) anyOwn = true;
                }
            }
            if (!anyOwn) return null;

            // Pass 1: find every block the camera can see, in drawing order (back to front, bottom to top).
            IntArrayList bx = new IntArrayList(), by = new IntArrayList(), bz = new IntArrayList();
            int minSX = Integer.MAX_VALUE, maxSX = Integer.MIN_VALUE;
            int minSY = Integer.MAX_VALUE, maxSY = Integer.MIN_VALUE;

            for (int diag = 2 * lo; diag <= 2 * hi; diag++) {
                for (int u = lo; u <= hi; u++) {
                    int v = diag - u;
                    if (v < lo || v > hi) continue;
                    int x = worldX(x0, u, v, rot), z = worldZ(z0, u, v, rot);
                    if (!known(x, z)) continue;
                    int lx = x - d.originX, lz = z - d.originZ;
                    int top = d.top(lx, lz);
                    int bottom = d.bottom(lx, lz);
                    // Start low enough to include rock showing beside lower ground in front, and the
                    // block just below what was recorded: where a cave or pit goes deeper than the
                    // recording, that block (counted as stone) is what you see, so it must be drawn.
                    int start = Math.min(bottom - 1, Math.min(
                            neighbourBottom(x + leftDx, z + leftDz, bottom),
                            neighbourBottom(x + rightDx, z + rightDz, bottom)));
                    start = Math.max(start, bottom - 64);
                    int g = surface(x, z);
                    int i = rotI(x, z, rot), j = rotJ(x, z, rot);

                    for (int y = start; y <= top; y++) {
                        BlockState s = d.block(lx, y, lz);
                        if (s.isAir()) continue;
                        boolean fluid = !s.getFluidState().isEmpty();
                        if (!showShell && !fluid && !isTerrain(s)) continue;
                        if (!fluid && kindOf(s) == MapData.KIND_NONE && (!textured || !smallBlocks)) continue;
                        if (!visible(s, x, y, z, g)) continue;

                        bx.add(x);
                        by.add(y);
                        bz.add(z);
                        int sx = (i - j) * 2, sy = i + j - 2 * y;
                        if (sx < minSX) minSX = sx;
                        if (sx > maxSX) maxSX = sx;
                        if (sy < minSY) minSY = sy;
                        if (sy > maxSY) maxSY = sy;
                    }
                }
            }
            if (bx.isEmpty()) return null;

            // Work out how far light from torches, lava etc. reaches.
            computeBlockLight();

            // Pass 2: paint them into a canvas just big enough.
            int originX = minSX - 2;
            int originY = minSY;
            if ((originY & 1) != 0) originY--;          // keep even so half zoom lines up exactly
            int width = maxSX + 2 - originX;
            int height = maxSY + 4 - originY;
            if ((height & 1) != 0) height++;
            Canvas img = new Canvas(width * f, height * f);
            if (blockLight != null) { // something glows here: also make the night light layer
                glowW = width;
                glowH = height;
                glow = new int[width * height];
            }
            for (int n = 0; n < bx.size(); n++) {
                draw(img, bx.getInt(n), by.getInt(n), bz.getInt(n), originX, originY);
            }

            BakedImage base = finish(img, originX * f, originY * f);
            if (base == null) return null;
            NativeImage glowImage = buildGlow();
            if (glowImage == null) return base;
            return new BakedImage(base.image(), base.originX(), base.originY(), glowImage, originX, originY);
        }

        // ------------------------------------------------------------ looking things up

        boolean inData(int x, int z) {
            int lx = x - d.originX, lz = z - d.originZ;
            return lx >= 0 && lz >= 0 && lx < d.size && lz < d.size;
        }

        boolean known(int x, int z) {
            return d.isKnown(x - d.originX, z - d.originZ);
        }

        BlockState at(int x, int y, int z) {
            return d.block(x - d.originX, y, z - d.originZ);
        }

        int neighbourBottom(int x, int z, int fallback) {
            return known(x, z) ? d.bottom(x - d.originX, z - d.originZ) : fallback;
        }

        /** True for blocks you can't see through (full opaque cubes; leaves too with Fancy leaves off). */
        boolean occludes(BlockState s) {
            if (s.isAir()) return false;
            if (!fancy && s.is(BlockTags.LEAVES)) return true;
            return SOLID.computeIfAbsent(s, st -> {
                try {
                    return st.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                } catch (Exception e) {
                    return false;
                }
            });
        }

        /** Height of the highest solid block or liquid in a known column (its "surface"). */
        int surface(int x, int z) {
            int lx = x - d.originX, lz = z - d.originZ;
            int k = lz * d.size + lx;
            if (surfaceCache[k] != MapData.NONE) return surfaceCache[k];
            int bottom = d.bottom(lx, lz);
            int g = bottom;
            for (int y = d.top(lx, lz); y >= bottom; y--) {
                BlockState s = d.block(lx, y, lz);
                if (occludes(s) || !s.getFluidState().isEmpty()) {
                    g = y;
                    break;
                }
            }
            surfaceCache[k] = g;
            return g;
        }

        /**
         * Does the space at (x, y, z) hide what's behind it? Unexplored ground is assumed to reach
         * about as high as the column we're looking from (gRef), so nothing pokes past the map's edge.
         */
        boolean hides(int x, int y, int z, int gRef) {
            if (known(x, z)) return occludes(at(x, y, z));
            if (!inData(x, z) && mask.explored(x, z)) return false; // explored, just not loaded here
            return y <= gRef;
        }

        /** Can a face of block s that looks into the space (x, y, z) be seen? */
        boolean faceOpen(BlockState s, int x, int y, int z, int gRef) {
            if (!known(x, z)) return y > gRef;
            BlockState n = at(x, y, z);
            return !occludes(n) && !sameFluid(s, n);
        }

        /** True if any part of the block can be seen by the camera. */
        boolean visible(BlockState s, int x, int y, int z, int g) {
            // The three faces the camera looks at: top, front-left and front-right.
            boolean open = faceOpen(s, x, y + 1, z, g)
                    || faceOpen(s, x + leftDx, y, z + leftDz, g)
                    || faceOpen(s, x + rightDx, y, z + rightDz, g);
            if (!open) return false;
            // A solid block straight in front along the line of sight covers this one completely.
            int maxTop = d.maxTop();
            for (int k = 1; k <= MAX_RAY; k++) {
                int cy = y + k;
                if (cy > maxTop && cy > g) return true; // only open sky from here on
                if (hides(x + k * diagDx, cy, z + k * diagDz, g)) return false;
            }
            return true;
        }

        /**
         * How far below open sky the most open visible face of a block is (0 = in daylight).
         * The top face looks up through its own column; a side face looks out into the column
         * beside it, so a cliff face above a valley counts as being in daylight.
         */
        int exposure(BlockState s, int x, int y, int z, int g) {
            int best = Integer.MAX_VALUE;
            if (faceOpen(s, x, y + 1, z, g)) best = Math.max(0, g - y);
            best = Math.min(best, sideExposure(s, x + leftDx, y, z + leftDz, g));
            best = Math.min(best, sideExposure(s, x + rightDx, y, z + rightDz, g));
            return best == Integer.MAX_VALUE ? Math.max(0, g - y) : best;
        }

        /** How far below the top of the neighbouring column a side face looks out (if it can be seen). */
        int sideExposure(BlockState s, int nx, int y, int nz, int g) {
            if (!faceOpen(s, nx, y, nz, g)) return Integer.MAX_VALUE;
            if (!known(nx, nz)) return 0;
            return Math.max(0, surface(nx, nz) - y);
        }

        // ------------------------------------------------------------ light from torches etc.

        /**
         * Spreads light out from every light source in the recorded area, the way the game does:
         * one level less per block, slowed by water and leaves, stopped by solid blocks.
         */
        void computeBlockLight() {
            int size = d.size;
            int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
            IntArrayList sources = new IntArrayList(); // lx, y, lz, level for each light source

            for (int lz = 0; lz < size; lz++) {
                for (int lx = 0; lx < size; lx++) {
                    if (!d.isKnown(lx, lz)) continue;
                    int bottom = d.bottom(lx, lz), top = d.top(lx, lz);
                    if (bottom - 1 < minY) minY = bottom - 1;
                    if (top + 1 > maxY) maxY = top + 1;
                    for (int y = bottom; y <= top; y++) {
                        int level = d.block(lx, y, lz).getLightEmission();
                        if (level > 0) {
                            sources.add(lx);
                            sources.add(y);
                            sources.add(lz);
                            sources.add(Math.min(15, level));
                        }
                    }
                }
            }
            if (sources.isEmpty()) return; // nothing glows here: skip the work entirely

            int h = maxY - minY + 1;
            if (h > MAX_LIGHT_HEIGHT) {
                minY = maxY - MAX_LIGHT_HEIGHT + 1;
                h = MAX_LIGHT_HEIGHT;
            }
            int area = size * size;
            byte[] vol = new byte[area * h];
            IntArrayList queue = new IntArrayList();

            for (int n = 0; n < sources.size(); n += 4) {
                int lx = sources.getInt(n), y = sources.getInt(n + 1), lz = sources.getInt(n + 2);
                int level = sources.getInt(n + 3);
                if (y < minY || y > maxY) continue;
                int idx = (y - minY) * area + lz * size + lx;
                if (level > vol[idx]) {
                    vol[idx] = (byte) level;
                    queue.add(idx);
                }
            }

            for (int head = 0; head < queue.size(); head++) {
                int idx = queue.getInt(head);
                int level = vol[idx];
                if (level <= 1) continue;
                int yy = idx / area;
                int rest = idx - yy * area;
                int lz = rest / size;
                int lx = rest - lz * size;
                spread(vol, queue, lx + 1, yy, lz, level, size, area, h, minY);
                spread(vol, queue, lx - 1, yy, lz, level, size, area, h, minY);
                spread(vol, queue, lx, yy + 1, lz, level, size, area, h, minY);
                spread(vol, queue, lx, yy - 1, lz, level, size, area, h, minY);
                spread(vol, queue, lx, yy, lz + 1, level, size, area, h, minY);
                spread(vol, queue, lx, yy, lz - 1, level, size, area, h, minY);
            }

            blockLight = vol;
            lightMinY = minY;
            lightH = h;
            lightArea = area;
        }

        /** Passes light on into one neighbouring block, if it gets brighter there. */
        void spread(byte[] vol, IntArrayList queue, int lx, int yy, int lz, int level,
                    int size, int area, int h, int minY) {
            if (lx < 0 || lz < 0 || lx >= size || lz >= size || yy < 0 || yy >= h) return;
            if (!d.isKnown(lx, lz)) return;
            int cost = lightCost(d.block(lx, yy + minY, lz));
            if (cost >= 15) return; // solid: light stops here
            int next = level - Math.max(1, cost);
            int idx = yy * area + lz * size + lx;
            if (next <= vol[idx]) return;
            vol[idx] = (byte) next;
            queue.add(idx);
        }

        /** Light level (0-15) from torches etc. in the space at world (x, y, z). */
        int blockLightAt(int x, int y, int z) {
            int lx = x - d.originX, lz = z - d.originZ, yy = y - lightMinY;
            if (lx < 0 || lz < 0 || lx >= d.size || lz >= d.size || yy < 0 || yy >= lightH) return 0;
            return blockLight[yy * lightArea + lz * d.size + lx];
        }

        /** The brightest torch light reaching any of the block's visible faces (0-15). */
        int faceBlockLight(BlockState s, int x, int y, int z, int g) {
            if (blockLight == null) return 0;
            int best = blockLightAt(x, y, z); // plants, rails etc. sit in the lit space themselves
            if (faceOpen(s, x, y + 1, z, g)) best = Math.max(best, blockLightAt(x, y + 1, z));
            if (faceOpen(s, x + leftDx, y, z + leftDz, g)) {
                best = Math.max(best, blockLightAt(x + leftDx, y, z + leftDz));
            }
            if (faceOpen(s, x + rightDx, y, z + rightDz, g)) {
                best = Math.max(best, blockLightAt(x + rightDx, y, z + rightDz));
            }
            return best;
        }

        // ------------------------------------------------------------ night glow layer

        /**
         * Paints one block's glow (0-255) into the glow layer, over the same shape the block covers.
         * Solid blocks replace what's behind them (so walls hide the glow behind); small ones only add.
         */
        void paintGlow(int sx, int sy, int value, boolean cover) {
            for (int row = 0; row < 4; row++) {
                int py = sy + row;
                if (py < 0 || py >= glowH) continue;
                int from = row == 0 ? sx - 1 : sx - 2; // the top point of the block is narrower
                int to = row == 0 ? sx : sx + 1;
                for (int px = from; px <= to; px++) {
                    if (px < 0 || px >= glowW) continue;
                    int k = py * glowW + px;
                    glow[k] = cover ? value : Math.max(glow[k], value);
                }
            }
        }

        /** Softens the glow layer and turns it into a warm-coloured picture, or null if nothing glows. */
        NativeImage buildGlow() {
            if (glow == null) return null;
            boolean any = false;
            for (int v : glow) {
                if (v > 0) {
                    any = true;
                    break;
                }
            }
            if (!any) return null;

            int[] tmp = new int[glow.length];
            for (int pass = 0; pass < GLOW_BLUR_PASSES; pass++) {
                blurRows(glow, tmp, glowW, glowH);
                blurColumns(tmp, glow, glowW, glowH);
            }

            NativeImage img = new NativeImage(glowW, glowH, true);
            for (int y = 0; y < glowH; y++) {
                for (int x = 0; x < glowW; x++) {
                    int v = Math.min(255, glow[y * glowW + x]);
                    if (v <= 0) continue;
                    int r = v;
                    int g = v * GLOW_GREEN / 255;
                    int b = v * GLOW_BLUE / 255;
                    img.setPixelRGBA(x, y, 0xFF000000 | (b << 16) | (g << 8) | r); // ABGR order
                }
            }
            return img;
        }

        // ------------------------------------------------------------ painting one block

        void draw(Canvas img, int x, int y, int z, int ox, int oy) {
            int lx = x - d.originX, lz = z - d.originZ;
            BlockState s = d.block(lx, y, lz);
            int i = rotI(x, z, rot), j = rotJ(x, z, rot);
            int sx = (i - j) * 2 - ox;
            int sy = i + j - 2 * y - oy;
            int g = surface(x, z);

            // Light: darker only where the block's visible faces are shut away from the sky
            // (caves, under overhangs). Cliff faces looking out over lower ground stay lit.
            float light = depthLight(exposure(s, x, y, z, g));

            // Torches, lanterns, lava...: wherever their light is brighter than the daylight, use it,
            // with a slightly warm colour.
            float warm = 0f;
            int blockLevel = faceBlockLight(s, x, y, z, g);
            if (blockLevel > 0) {
                float torch = blockBrightness(blockLevel);
                if (torch > light) {
                    warm = (torch - light) / torch;
                    light = torch;
                }
            }

            if (shading && y == g) {
                // Gentle slope shading on the surface: only reacts to one-block steps.
                int backX = x + backDx, backZ = z + backDz;
                if (known(backX, backZ)) {
                    light *= 1f + Math.max(-1, Math.min(1, g - surface(backX, backZ))) * 0.08f;
                }
            }
            // Cave view: floors near your height are bright; caves far above or below fade into the dark.
            if (focusY != MapData.NONE) light *= caveFade(Math.abs(y - focusY));
            FluidState fluid = s.getFluidState();
            boolean hasFluid = !fluid.isEmpty();
            boolean covered = hasFluid && sameFluid(s, d.block(lx, y + 1, lz));
            if (hasFluid && !covered && fluid.is(FluidTags.WATER)) light *= waterDepth(lx, y, lz);
            if (s.getLightEmission() > 0) { // lava, glowstone, torches... always fully bright
                light = Math.max(light, 1f);
                warm = 0f;
            }
            float lr = light;
            float lg = light * (1f - WARM_GREEN * warm);
            float lb = light * (1f - WARM_BLUE * warm);

            // The night glow: how strongly this block is lit by torches etc.
            if (glow != null) {
                int level = Math.max(s.getLightEmission(), blockLevel);
                int value = level > 0 ? Math.round(blockBrightness(level) / TORCH_BRIGHTEST * 255f) : 0;
                paintGlow(sx, sy, Math.min(255, value), hasFluid || kindOf(s) == MapData.KIND_FULL);
            }

            int tint = d.tint(lx, y, lz);
            if (tint < 0) tint = 0xFFFFFF;
            boolean model = s.getRenderShape() == RenderShape.MODEL;
            BlockState fluidBlock = hasFluid ? (model ? fluid.createLegacyBlock() : s) : null;
            int fluidTint = hasFluid && fluid.is(FluidTags.WATER) ? d.waterTint(lx, lz) : 0xFFFFFF;

            if (textured) {
                int left = sx * f - res / 2;
                int top = sy * f;
                if (hasFluid) {
                    // Water/lava itself, or the water around a waterlogged block (seagrass, kelp...).
                    BlockSprites.Sprite fs = BlockSprites.getFluid(fluidBlock, rot, res, covered);
                    if (!fs.empty) stamp(img, fs, left, top, fluidTint, lr, lg, lb);
                    if (!model) return;
                }
                BlockSprites.Sprite sp = BlockSprites.get(s, rot, res, fancy);
                if (!sp.empty) stamp(img, sp, left, top, tint, lr, lg, lb);
            } else {
                if (hasFluid) {
                    BlockSprites.Sprite fs = BlockSprites.getFluid(fluidBlock, 0, 16, false);
                    int c = fs.hasColour ? fs.colour(fluidTint) : FALLBACK_WATER;
                    drawColumn(img, sx, sy, shade3(c, lr, lg, lb), 1f, 2, 2, f);
                    return;
                }
                byte kind = kindOf(s);
                int c = shade3(colourOf(s, tint), lr, lg, lb);
                if (kind == MapData.KIND_FULL) drawColumn(img, sx, sy, c, 1f, 2, 2, f);
                else if (kind == MapData.KIND_THIN) drawPost(img, sx, sy, c, f);
            }
        }

        /** Water gets darker the deeper it is. */
        float waterDepth(int lx, int y, int lz) {
            int n = 0;
            while (n < 32 && d.block(lx, y - n - 1, lz).getFluidState().is(FluidTags.WATER)) n++;
            return Math.max(0.55f, 1f - n * 0.03f);
        }

        /** Flat colour for a block: the average of its real top texture with its tint. */
        int colourOf(BlockState s, int tint) {
            BlockSprites.Sprite sp = BlockSprites.get(s, 0, 16, fancy);
            if (sp.hasColour) return sp.colour(tint);
            try {
                return s.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
            } catch (Exception e) {
                return 0x808080;
            }
        }
    }

    // ---------------------------------------------------------------- block helpers

    private static boolean sameFluid(BlockState a, BlockState b) {
        FluidState fa = a.getFluidState(), fb = b.getFluidState();
        return !fa.isEmpty() && !fb.isEmpty() && fa.getType().isSame(fb.getType());
    }

    /**
     * How much a block dims light passing through it (0 = not at all, 15 = blocks it completely).
     * Air and glass 0, water and leaves 1, solid blocks 15.
     */
    private static int lightCost(BlockState s) {
        if (s.isAir()) return 0;
        Byte cached = LIGHT_COST.get(s);
        if (cached != null) return cached;
        int v;
        try {
            v = s.getLightBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        } catch (Exception e) {
            v = s.canOcclude() ? 15 : 0; // some modded blocks can't answer without a real world
        }
        v = Math.max(0, Math.min(15, v));
        LIGHT_COST.put(s, (byte) v);
        return v;
    }

    /** How bright a light level (1-15) from torches etc. looks: fades off quickly away from the source. */
    private static float blockBrightness(int level) {
        float t = level / 15f;
        return TORCH_BRIGHTEST * t * (float) Math.sqrt(t);
    }

    /** Cave view: full brightness within a few blocks of your height, then fading with distance. */
    private static float caveFade(int distance) {
        if (distance <= 5) return 1f;
        return Math.max(0.3f, 1f - (distance - 5) * 0.045f);
    }

    /**
     * How bright a block is when its visible faces are depthBlocks below open sky:
     * full light near the sky, easing into deep shadow further in.
     */
    private static float depthLight(int depthBlocks) {
        float t = Math.max(0, depthBlocks - DEPTH_START) / (float) DEPTH_FADE_BLOCKS;
        t = Math.min(1f, t);
        t = t * (2f - t); // eases out: darkens quickly at first, then settles into the dark
        return 1f - (1f - DEPTH_DARKEST) * t;
    }

    /**
     * True for natural ground (dirt, grass, sand, gravel, stone, ores, terracotta, Nether/End stone...).
     * Used by the "show blocks above ground" setting: when it's off, only these and liquids are drawn.
     */
    private static boolean isTerrain(BlockState s) {
        return s.is(BlockTags.MINEABLE_WITH_SHOVEL)
                || s.is(BlockTags.BASE_STONE_OVERWORLD)
                || s.is(BlockTags.BASE_STONE_NETHER)
                || s.is(BlockTags.TERRACOTTA)
                || s.is(ORES)
                || s.is(Blocks.END_STONE)
                || s.is(BlockTags.ICE)
                || s.is(Blocks.SANDSTONE)
                || s.is(Blocks.RED_SANDSTONE);
    }

    /** How a block is drawn in the colour view, based on its collision shape. */
    public static byte kindOf(BlockState state) {
        Byte cached = KINDS.get(state);
        if (cached != null) return cached;

        byte kind;
        if (state.is(BlockTags.LEAVES) || state.is(Blocks.SNOW)) {
            kind = MapData.KIND_FULL;
        } else {
            try {
                VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                if (shape.isEmpty()) {
                    kind = MapData.KIND_NONE;                     // flowers, grass, torches
                } else {
                    AABB box = shape.bounds();
                    double narrowest = Math.min(box.getXsize(), box.getZsize());
                    if (box.getYsize() < 0.375) kind = MapData.KIND_NONE;   // carpets, plates
                    else if (narrowest >= 0.75) kind = MapData.KIND_FULL;   // normal blocks
                    else kind = MapData.KIND_THIN;                           // bamboo, fences, panes
                }
            } catch (Exception e) {
                kind = MapData.KIND_FULL; // some modded blocks can't answer without a real world
            }
        }
        KINDS.put(state, kind);
        return kind;
    }

    // ---------------------------------------------------------------- canvas helpers

    /**
     * Trims the canvas to what was actually drawn, spreads colour into the see-through border
     * (so smooth scaling doesn't leave dark lines where tiles meet), then copies it into a
     * Minecraft image in one go.
     */
    private static BakedImage finish(Canvas c, int originX, int originY) {
        int w = c.w, h = c.h;
        int[] px = c.px;
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if (px[row + x] == 0) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (maxX < 0) return null; // nothing drawn at all

        int x0 = Math.max(0, minX - BLEED), y0 = Math.max(0, minY - BLEED);
        int x1 = Math.min(w - 1, maxX + BLEED), y1 = Math.min(h - 1, maxY + BLEED);
        int cw = x1 - x0 + 1, ch = y1 - y0 + 1;
        int[] out = new int[cw * ch];
        for (int y = 0; y < ch; y++) {
            System.arraycopy(px, (y + y0) * w + x0, out, y * cw, cw);
        }
        bleedEdges(out, cw, ch);

        NativeImage img = new NativeImage(cw, ch, true);
        for (int y = 0; y < ch; y++) {
            int row = y * cw;
            for (int x = 0; x < cw; x++) {
                int p = out[row + x];
                if (p == 0) continue;
                // ARGB -> the ABGR order NativeImage uses in 1.21.1.
                int abgr = (p & 0xFF00FF00) | ((p & 0xFF) << 16) | ((p >> 16) & 0xFF);
                img.setPixelRGBA(x, y, abgr);
            }
        }
        return new BakedImage(img, originX + x0, originY + y0);
    }

    /** Gives see-through pixels next to the drawing (up to BLEED pixels out) the nearest drawn colour. */
    private static void bleedEdges(int[] px, int w, int h) {
        boolean[] filled = new boolean[w * h];
        for (int k = 0; k < px.length; k++) filled[k] = (px[k] >>> 24) != 0;
        for (int pass = 0; pass < BLEED; pass++) {
            boolean[] next = filled.clone();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    if (filled[i]) continue;
                    int src = -1;
                    if (x > 0 && filled[i - 1]) src = i - 1;
                    else if (x < w - 1 && filled[i + 1]) src = i + 1;
                    else if (y > 0 && filled[i - w]) src = i - w;
                    else if (y < h - 1 && filled[i + w]) src = i + w;
                    if (src < 0) continue;
                    px[i] = px[src] & 0x00FFFFFF; // neighbour's colour, fully see-through
                    next[i] = true;
                }
            }
            filled = next;
        }
    }

    /** Averages each value with its left and right neighbours. */
    private static void blurRows(int[] src, int[] dst, int w, int h) {
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int k = row + x;
                int sum = src[k], n = 1;
                if (x > 0) {
                    sum += src[k - 1];
                    n++;
                }
                if (x < w - 1) {
                    sum += src[k + 1];
                    n++;
                }
                dst[k] = sum / n;
            }
        }
    }

    /** Averages each value with the ones above and below it. */
    private static void blurColumns(int[] src, int[] dst, int w, int h) {
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int k = row + x;
                int sum = src[k], n = 1;
                if (y > 0) {
                    sum += src[k - w];
                    n++;
                }
                if (y < h - 1) {
                    sum += src[k + w];
                    n++;
                }
                dst[k] = sum / n;
            }
        }
    }

    /** Pastes a block sprite. left/top are in canvas pixels; lr/lg/lb = brightness per colour channel. */
    private static void stamp(Canvas img, BlockSprites.Sprite s, int left, int top, int tint,
                              float lr, float lg, float lb) {
        int tr = (tint >> 16) & 0xFF, tg = (tint >> 8) & 0xFF, tb = tint & 0xFF;
        int n = s.size;
        int[] dst = img.px;
        int w = img.w, h = img.h;
        boolean lit = lr != 1f || lg != 1f || lb != 1f;
        for (int y = 0; y < n; y++) {
            int py = top + y;
            if (py < 0 || py >= h) continue;
            int srcRow = y * n;
            int dstRow = py * w;
            for (int x = 0; x < n; x++) {
                int px = left + x;
                if (px < 0 || px >= w) continue;
                int c = s.argb[srcRow + x];
                int a = c >>> 24;
                if (a == 0) continue;

                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                if (s.tinted[srcRow + x]) {
                    r = r * tr / 255;
                    g = g * tg / 255;
                    b = b * tb / 255;
                }
                if (lit) {
                    r = Math.min(255, (int) (r * lr + 0.5f));
                    g = Math.min(255, (int) (g * lg + 0.5f));
                    b = Math.min(255, (int) (b * lb + 0.5f));
                }
                int at = dstRow + px;
                if (a < 250) { // see-through or soft edge: mix with what's behind
                    int e = dst[at];
                    if ((e >>> 24) != 0) {
                        int er = (e >> 16) & 0xFF, eg = (e >> 8) & 0xFF, eb = e & 0xFF;
                        r = (r * a + er * (255 - a)) / 255;
                        g = (g * a + eg * (255 - a)) / 255;
                        b = (b * a + eb * (255 - a)) / 255;
                    }
                }
                dst[at] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
    }

    /** Coloured block cube. Coordinates in colour-map pixels; f = canvas pixels per colour pixel. */
    private static void drawColumn(Canvas img, int sx, int sy, int rgb, float light,
                                   int leftDepth, int rightDepth, int f) {
        int top = shade(rgb, light);
        put(img, sx - 1, sy, top, f);
        put(img, sx, sy, top, f);
        for (int x = sx - 2; x <= sx + 1; x++) put(img, x, sy + 1, top, f);
        drawSides(img, sx, sy, rgb, leftDepth, rightDepth, f);
    }

    /** Just the two side faces of a cube (no top), shaded left/right. */
    private static void drawSides(Canvas img, int sx, int sy, int rgb, int leftDepth, int rightDepth, int f) {
        int left = shade(rgb, 0.8f);
        int right = shade(rgb, 0.62f);
        for (int y = 0; y < leftDepth; y++) {
            put(img, sx - 2, sy + 2 + y, left, f);
            put(img, sx - 1, sy + 2 + y, left, f);
        }
        for (int y = 0; y < rightDepth; y++) {
            put(img, sx, sy + 2 + y, right, f);
            put(img, sx + 1, sy + 2 + y, right, f);
        }
    }

    /** A thin pole (bamboo, fence post...): 2 colour pixels wide instead of a full cube. */
    private static void drawPost(Canvas img, int sx, int sy, int rgb, int f) {
        int left = shade(rgb, 0.8f);
        int right = shade(rgb, 0.62f);
        put(img, sx - 1, sy + 1, rgb, f);
        put(img, sx, sy + 1, rgb, f);
        put(img, sx - 1, sy + 2, left, f);
        put(img, sx - 1, sy + 3, left, f);
        put(img, sx, sy + 2, right, f);
        put(img, sx, sy + 3, right, f);
    }

    /** Fills one colour-map pixel (an f x f square on the canvas). */
    private static void put(Canvas img, int x, int y, int rgb, int f) {
        int argb = 0xFF000000 | (rgb & 0xFFFFFF);
        int x0 = Math.max(0, x * f), y0 = Math.max(0, y * f);
        int x1 = Math.min(img.w, x * f + f), y1 = Math.min(img.h, y * f + f);
        for (int yy = y0; yy < y1; yy++) {
            Arrays.fill(img.px, yy * img.w + x0, yy * img.w + Math.max(x0, x1), argb);
        }
    }

    public static int shade(int rgb, float f) {
        int r = Math.min(255, Math.round(((rgb >> 16) & 0xFF) * f));
        int g = Math.min(255, Math.round(((rgb >> 8) & 0xFF) * f));
        int b = Math.min(255, Math.round((rgb & 0xFF) * f));
        return (r << 16) | (g << 8) | b;
    }

    /** Like shade, but with a separate brightness for red, green and blue (for warm torch light). */
    private static int shade3(int rgb, float fr, float fg, float fb) {
        int r = Math.min(255, Math.round(((rgb >> 16) & 0xFF) * fr));
        int g = Math.min(255, Math.round(((rgb >> 8) & 0xFF) * fg));
        int b = Math.min(255, Math.round((rgb & 0xFF) * fb));
        return (r << 16) | (g << 8) | b;
    }
}