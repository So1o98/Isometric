package com.iso.map.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import com.iso.map.platform.ClientServices;
import net.minecraft.world.level.material.FluidState;
import org.slf4j.Logger;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turns a block's real model into a small isometric picture (a "sprite"), using the
 * textures from the current resource packs. Results are cached. Safe on background threads.
 */
public final class BlockSprites {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** One block drawn isometrically: size x size pixels, ARGB. */
    public static final class Sprite {
        public final int size;
        public final int[] argb;
        public final boolean[] tinted;   // pixels that get the biome colour (grass, leaves, water)
        public final boolean empty;      // nothing could be drawn (e.g. chests, signs)
        public final boolean hasColour;  // whether colour() below is meaningful
        private final int plainR, plainG, plainB, tintR, tintG, tintB;

        Sprite(int size, int[] argb, boolean[] tinted, boolean empty, boolean hasColour, int[] parts) {
            this.size = size;
            this.argb = argb;
            this.tinted = tinted;
            this.empty = empty;
            this.hasColour = hasColour;
            this.plainR = parts[0];
            this.plainG = parts[1];
            this.plainB = parts[2];
            this.tintR = parts[3];
            this.tintG = parts[4];
            this.tintB = parts[5];
        }

        /** Average colour of the block seen from above, with the biome tint applied. */
        public int colour(int tint) {
            int r = Math.min(255, plainR + tintR * ((tint >> 16) & 0xFF) / 255);
            int g = Math.min(255, plainG + tintG * ((tint >> 8) & 0xFF) / 255);
            int b = Math.min(255, plainB + tintB * (tint & 0xFF) / 255);
            return (r << 16) | (g << 8) | b;
        }
    }

    /** covered = a fluid with the same fluid directly above it (falling water). */
    private record Key(BlockState state, int rot, int size, boolean fancyLeaves, boolean covered) {}

    /** First animation frame of a texture file, ARGB, plus its average colours. */
    private record Texture(int width, int height, int[] argb, int average, int darkAverage) {
        int sample(double u, double v) {
            int x = Math.min(width - 1, Math.max(0, (int) Math.floor(u * width)));
            int y = Math.min(height - 1, Math.max(0, (int) Math.floor(v * height)));
            return argb[y * width + x];
        }
    }

    private static final Texture MISSING = new Texture(1, 1, new int[]{0}, 0, 0);
    private static final Map<Key, Sprite> SPRITES = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, Texture> TEXTURES = new ConcurrentHashMap<>();
    private static volatile int packResolution = 0;

    private BlockSprites() {}

    public static Sprite get(BlockState state, int rot, int size, boolean fancyLeaves) {
        return SPRITES.computeIfAbsent(new Key(state, rot, size, fancyLeaves, false),
                k -> build(state, rot, size, fancyLeaves, false));
    }

    /**
     * A water or lava block. covered = the same fluid is directly above it: then it's drawn full
     * height with the flowing texture and no top, so falling water looks like one continuous stream.
     */
    public static Sprite getFluid(BlockState fluidBlock, int rot, int size, boolean covered) {
        return SPRITES.computeIfAbsent(new Key(fluidBlock, rot, size, false, covered),
                k -> build(fluidBlock, rot, size, false, covered));
    }

    /** Called when resource packs reload. */
    public static void clear() {
        SPRITES.clear();
        TEXTURES.clear();
        packResolution = 0;
    }

    /** Texture size of the active resource pack (16, 32 or 64), judged from the stone texture. */
    public static int packResolution() {
        if (packResolution == 0) {
            Texture stone = texture(ResourceLocation.withDefaultNamespace("block/stone"), 0, 0);
            int w = stone == MISSING ? 16 : stone.width();
            packResolution = w >= 64 ? 64 : w >= 32 ? 32 : 16;
        }
        return packResolution;
    }

    // ---------------------------------------------------------------- building a sprite

    private static Sprite build(BlockState state, int rot, int size, boolean fancyLeaves, boolean covered) {
        int ss = size >= 64 ? 1 : size >= 32 ? 2 : 4; // supersampling: draw bigger, then shrink smoothly
        Canvas canvas = new Canvas(size * ss, rot, !fancyLeaves && state.is(BlockTags.LEAVES));
        try {
            if (!state.getFluidState().isEmpty() && state.getRenderShape() != RenderShape.MODEL) {
                // Water, lava and modded fluids have no block model: draw a cube with their texture.
                FluidState fluid = state.getFluidState();
                if (covered) {
                    Texture tex = texture(ClientServices.CLIENT.fluidFlowingTexture(fluid), 0, 0);
                    if (tex == MISSING) tex = texture(ClientServices.CLIENT.fluidStillTexture(fluid), 0, 0);
                    // The flowing texture is drawn at half size in the game too.
                    if (tex != MISSING) canvas.fluidCube(tex, 1.0, false, 0.5);
                } else {
                    Texture tex = texture(ClientServices.CLIENT.fluidStillTexture(fluid), 0, 0);
                    if (tex != MISSING) canvas.fluidCube(tex, 0.875, true, 1.0);
                }
            } else if (state.getRenderShape() == RenderShape.MODEL) {
                BakedModel model = Minecraft.getInstance().getBlockRenderer().getBlockModel(state);
                RandomSource random = RandomSource.create();
                List<BakedQuad> quads = new ArrayList<>();
                random.setSeed(42L);
                quads.addAll(model.getQuads(state, null, random));
                for (Direction dir : Direction.values()) {
                    random.setSeed(42L);
                    quads.addAll(model.getQuads(state, dir, random));
                }
                for (BakedQuad quad : quads) canvas.quad(quad);
            }
        } catch (Throwable e) {
            LOGGER.warn("IsoMap: couldn't draw sprite for {}", state, e);
        }

        int[] parts = new int[6];
        boolean hasColour = canvas.colourParts(parts);
        if (ss == 1) {
            return new Sprite(size, canvas.argb, canvas.tinted, !canvas.drewAnything, hasColour, parts);
        }

        // Shrink by averaging each ss x ss block of pixels (alpha-weighted), for smooth, speckle-free results.
        int big = size * ss;
        int[] out = new int[size * size];
        boolean[] outTint = new boolean[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                long a = 0, r = 0, g = 0, b = 0;
                int covered2 = 0, tintedCount = 0;
                for (int sy = 0; sy < ss; sy++) {
                    for (int sx = 0; sx < ss; sx++) {
                        int idx = (y * ss + sy) * big + (x * ss + sx);
                        int p = canvas.argb[idx];
                        int pa = p >>> 24;
                        if (pa == 0) continue;
                        a += pa;
                        r += (long) ((p >> 16) & 0xFF) * pa;
                        g += (long) ((p >> 8) & 0xFF) * pa;
                        b += (long) (p & 0xFF) * pa;
                        covered2++;
                        if (canvas.tinted[idx]) tintedCount++;
                    }
                }
                if (a == 0) continue;
                int outA = (int) (a / (ss * ss));
                if (outA == 0) continue;
                out[y * size + x] = (outA << 24) | ((int) (r / a) << 16) | ((int) (g / a) << 8) | (int) (b / a);
                outTint[y * size + x] = tintedCount * 2 >= covered2;
            }
        }
        return new Sprite(size, out, outTint, !canvas.drewAnything, hasColour, parts);
    }

    private static Texture texture(ResourceLocation name, int frameWidth, int frameHeight) {
        return TEXTURES.computeIfAbsent(name, n -> load(n, frameWidth, frameHeight));
    }

    private static Texture load(ResourceLocation name, int frameWidth, int frameHeight) {
        ResourceLocation file = ResourceLocation.fromNamespaceAndPath(
                name.getNamespace(), "textures/" + name.getPath() + ".png");
        Optional<Resource> resource = Minecraft.getInstance().getResourceManager().getResource(file);
        if (resource.isEmpty()) return MISSING;
        try (InputStream in = resource.get().open(); NativeImage img = NativeImage.read(in)) {
            int w = frameWidth > 0 ? Math.min(frameWidth, img.getWidth()) : img.getWidth();
            int h = frameHeight > 0 ? Math.min(frameHeight, img.getHeight()) : Math.min(w, img.getHeight());
            int[] argb = new int[w * h];
            long sumR = 0, sumG = 0, sumB = 0, count = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int p = img.getPixelRGBA(x, y); // 1.21.1: actually ABGR
                    int a = p >>> 24, b = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, r = p & 0xFF;
                    argb[y * w + x] = (a << 24) | (r << 16) | (g << 8) | b;
                    if (a >= 16) {
                        sumR += r;
                        sumG += g;
                        sumB += b;
                        count++;
                    }
                }
            }
            int average = 0, darkAverage = 0xFF000000;
            if (count > 0) {
                int r = (int) (sumR / count), g = (int) (sumG / count), b = (int) (sumB / count);
                average = (r << 16) | (g << 8) | b;
                darkAverage = 0xFF000000 | ((r * 55 / 100) << 16) | ((g * 55 / 100) << 8) | (b * 55 / 100);
            }
            return new Texture(w, h, argb, average, darkAverage);
        } catch (Exception e) {
            return MISSING;
        }
    }

    private static double rotI(double x, double z, int rot) {
        return rot == 1 ? -z : rot == 2 ? -x : rot == 3 ? z : x;
    }

    private static double rotJ(double x, double z, int rot) {
        return rot == 1 ? x : rot == 2 ? -z : rot == 3 ? -x : z;
    }

    // ---------------------------------------------------------------- a tiny software renderer

    private static final class Canvas {
        final int size;
        final int rot;
        final boolean solidLeaves;   // fill see-through gaps (Fast-graphics style leaves)
        final int[] argb;
        final boolean[] tinted;
        final double[] depth;
        boolean drewAnything = false;

        // Average texture colours of visible faces: [plainR, plainG, plainB, tintR, tintG, tintB]
        final long[] topSums = new long[6];
        final long[] allSums = new long[6];
        int topFaces = 0;
        int allFaces = 0;

        Canvas(int size, int rot, boolean solidLeaves) {
            this.size = size;
            this.rot = rot;
            this.solidLeaves = solidLeaves;
            this.argb = new int[size * size];
            this.tinted = new boolean[size * size];
            this.depth = new double[size * size];
            Arrays.fill(depth, Double.NEGATIVE_INFINITY);
        }

        /** Fills parts with the block's average colour (top faces if any). Returns false if none. */
        boolean colourParts(int[] parts) {
            long[] sums = topFaces > 0 ? topSums : allSums;
            int n = topFaces > 0 ? topFaces : allFaces;
            if (n == 0) return false;
            for (int k = 0; k < 6; k++) parts[k] = (int) (sums[k] / n);
            return true;
        }

        private static void add(long[] sums, int rgb, boolean tint) {
            int o = tint ? 3 : 0;
            sums[o] += (rgb >> 16) & 0xFF;
            sums[o + 1] += (rgb >> 8) & 0xFF;
            sums[o + 2] += rgb & 0xFF;
        }

        /** One face of a block model. */
        void quad(BakedQuad quad) {
            TextureAtlasSprite sprite = quad.getSprite();
            Texture tex = texture(sprite.contents().name(), sprite.contents().width(), sprite.contents().height());
            if (tex == MISSING) return;

            int[] data = quad.getVertices();
            int stride = data.length / 4;
            float u0 = sprite.getU0(), u1 = sprite.getU1(), v0 = sprite.getV0(), v1 = sprite.getV1();
            double[] x = new double[4], y = new double[4], z = new double[4], u = new double[4], v = new double[4];
            for (int k = 0; k < 4; k++) {
                x[k] = Float.intBitsToFloat(data[k * stride]);
                y[k] = Float.intBitsToFloat(data[k * stride + 1]);
                z[k] = Float.intBitsToFloat(data[k * stride + 2]);
                u[k] = (Float.intBitsToFloat(data[k * stride + 4]) - u0) / (u1 - u0);
                v[k] = (Float.intBitsToFloat(data[k * stride + 5]) - v0) / (v1 - v0);
            }
            polygon(x, y, z, u, v, quad.getDirection(), tex, quad.isShade(), quad.isTinted(), false);
        }

        /**
         * A fluid block: sides (and the top surface if top is true), tinted and opaque.
         * h = height of the surface; uv = how much of the texture each face uses.
         */
        void fluidCube(Texture tex, double h, boolean top, double uv) {
            double[] u = {0, uv, uv, 0};
            double[] v = {0, 0, uv, uv};
            if (top) {
                polygon(new double[]{0, 1, 1, 0}, new double[]{h, h, h, h}, new double[]{0, 0, 1, 1}, u, v, Direction.UP, tex, true, true, true);
            }
            polygon(new double[]{0, 1, 1, 0}, new double[]{h, h, 0, 0}, new double[]{0, 0, 0, 0}, u, v, Direction.NORTH, tex, true, true, true);
            polygon(new double[]{0, 1, 1, 0}, new double[]{h, h, 0, 0}, new double[]{1, 1, 1, 1}, u, v, Direction.SOUTH, tex, true, true, true);
            polygon(new double[]{0, 0, 0, 0}, new double[]{h, h, 0, 0}, new double[]{0, 1, 1, 0}, u, v, Direction.WEST, tex, true, true, true);
            polygon(new double[]{1, 1, 1, 1}, new double[]{h, h, 0, 0}, new double[]{0, 1, 1, 0}, u, v, Direction.EAST, tex, true, true, true);
        }

        void polygon(double[] x, double[] y, double[] z, double[] u, double[] v, Direction dir,
                     Texture tex, boolean shadeOn, boolean tint, boolean opaque) {
            // Skip faces pointing away from the camera.
            double ni = rotI(dir.getStepX(), dir.getStepZ(), rot);
            double nj = rotJ(dir.getStepX(), dir.getStepZ(), rot);
            double ny = dir.getStepY();
            if (ni + ny + nj <= 0) return;

            // Remember texture colours for the flat colour view.
            add(allSums, tex.average(), tint);
            allFaces++;
            if (ny > 0) {
                add(topSums, tex.average(), tint);
                topFaces++;
            }

            double shade;
            if (!shadeOn || ny > 0) shade = 1.0;
            else if (ny < 0) shade = 0.5;
            else if (nj > 0) shade = 0.8;     // left face
            else if (ni > 0) shade = 0.62;    // right face
            else shade = 0.7;

            double[] sx = new double[4], sy = new double[4], dep = new double[4];
            for (int k = 0; k < 4; k++) {
                double cx = x[k] - 0.5, cz = z[k] - 0.5;
                double i = rotI(cx, cz, rot) + 0.5;
                double j = rotJ(cx, cz, rot) + 0.5;
                sx[k] = (i - j) * size / 2.0 + size / 2.0;
                sy[k] = (i + j) * size / 4.0 - y[k] * size / 2.0 + size / 2.0;
                dep[k] = i + j + y[k];   // bigger = closer to the camera
            }
            triangle(sx, sy, dep, u, v, 0, 1, 2, tex, shade, tint, opaque);
            triangle(sx, sy, dep, u, v, 0, 2, 3, tex, shade, tint, opaque);
        }

        void triangle(double[] sx, double[] sy, double[] dep, double[] u, double[] v,
                      int a, int b, int c, Texture tex, double shade, boolean tint, boolean opaque) {
            double area = (sx[b] - sx[a]) * (sy[c] - sy[a]) - (sy[b] - sy[a]) * (sx[c] - sx[a]);
            if (Math.abs(area) < 1e-9) return;

            int minX = Math.max(0, (int) Math.floor(Math.min(sx[a], Math.min(sx[b], sx[c]))));
            int maxX = Math.min(size - 1, (int) Math.ceil(Math.max(sx[a], Math.max(sx[b], sx[c]))));
            int minY = Math.max(0, (int) Math.floor(Math.min(sy[a], Math.min(sy[b], sy[c]))));
            int maxY = Math.min(size - 1, (int) Math.ceil(Math.max(sy[a], Math.max(sy[b], sy[c]))));

            for (int py = minY; py <= maxY; py++) {
                for (int px = minX; px <= maxX; px++) {
                    double cx = px + 0.5, cy = py + 0.5;
                    double wa = ((sx[c] - sx[b]) * (cy - sy[b]) - (sy[c] - sy[b]) * (cx - sx[b])) / area;
                    double wb = ((sx[a] - sx[c]) * (cy - sy[c]) - (sy[a] - sy[c]) * (cx - sx[c])) / area;
                    double wc = 1 - wa - wb;
                    if (wa < -1e-6 || wb < -1e-6 || wc < -1e-6) continue;

                    int idx = py * size + px;
                    double d = wa * dep[a] + wb * dep[b] + wc * dep[c];
                    if (d < depth[idx] - 1e-4) continue; // something closer is already here

                    int col = tex.sample(wa * u[a] + wb * u[b] + wc * u[c], wa * v[a] + wb * v[b] + wc * v[c]);
                    int alpha = col >>> 24;
                    if (alpha < 16) {
                        if (!solidLeaves) continue;   // see-through pixel (leaves, flowers)
                        col = tex.darkAverage();      // Fast-style leaves: fill the gap
                        alpha = 255;
                    }

                    int r = (int) (((col >> 16) & 0xFF) * shade);
                    int g = (int) (((col >> 8) & 0xFF) * shade);
                    int bl = (int) ((col & 0xFF) * shade);

                    int existing = argb[idx];
                    if (opaque || alpha >= 250) {
                        argb[idx] = 0xFF000000 | (r << 16) | (g << 8) | bl;
                    } else if ((existing >>> 24) == 0) {
                        argb[idx] = (alpha << 24) | (r << 16) | (g << 8) | bl;
                    } else {
                        int er = (existing >> 16) & 0xFF, eg = (existing >> 8) & 0xFF, eb = existing & 0xFF;
                        r = (r * alpha + er * (255 - alpha)) / 255;
                        g = (g * alpha + eg * (255 - alpha)) / 255;
                        bl = (bl * alpha + eb * (255 - alpha)) / 255;
                        argb[idx] = 0xFF000000 | (r << 16) | (g << 8) | bl;
                    }
                    tinted[idx] = tint;
                    depth[idx] = d;
                    drewAnything = true;
                }
            }
        }
    }
}