package com.iso.map.client.render;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.data.MapData;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Sea-of-clouds background and soft cloud edges that wrap the land shown on the map.
 * All the puffs of a layer are sent to the graphics card together in one batch (each with its own
 * colour and fade), which is far quicker than drawing them one at a time.
 */
public final class CloudRenderer {

    private static final ResourceLocation PUFF_ID = ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "cloud_puff");
    private static final int PUFF_W = 192, PUFF_H = 96;
    /** Background puffs are never closer than this many GUI units (keeps them soft and big when zoomed out). */
    private static final double MIN_PUFF_SPACING_GUI = 56;
    /** Edge puffs are never smaller than this many GUI units wide. */
    private static final double MIN_EDGE_PUFF_GUI = 44;
    /** How fast the background clouds drift (colour-map pixels per second). */
    private static final double DRIFT_SPEED = 6.0;
    private static boolean texturesMade = false;

    /** Cached list of hidden chunks bordering shown ones: {chunkX, chunkZ, groundHeight}. */
    private static final List<int[]> BORDER = new ArrayList<>();
    private static int borderRot = -1;
    private static int borderVersion = -1;

    /** Colours for this moment: sky gradient, cloud colour, and the tint to multiply the map by. */
    public record Sky(int top, int bottom, int cloud, float tintR, float tintG, float tintB) {}

    private CloudRenderer() {}

    // ---------------------------------------------------------------- sky colours

    public static Sky sky(ClientLevel level, float partialTick) {
        DimensionSpecialEffects.SkyType type = level.effects().skyType();
        if (type == DimensionSpecialEffects.SkyType.NONE) {          // Nether: dark red haze
            return new Sky(0x3A1010, 0x160505, 0x6A2A22, 1f, 1f, 1f);
        }
        if (type == DimensionSpecialEffects.SkyType.END) {           // End: purple void
            return new Sky(0x1E1630, 0x08060E, 0x3C3058, 1f, 1f, 1f);
        }

        Vec3 cameraPos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        Vec3 skyColour = level.getSkyColor(cameraPos, partialTick);
        Vec3 cloudColour = level.getCloudColor(partialTick);

        int top = rgb(skyColour.x, skyColour.y, skyColour.z);
        int bottom = rgb(skyColour.x * 0.75 + 0.05, skyColour.y * 0.8 + 0.05, skyColour.z * 0.9 + 0.05);

        // Sunrise / sunset glow along the bottom.
        float[] sunrise = level.effects().getSunriseColor(level.getTimeOfDay(partialTick), partialTick);
        if (sunrise != null) {
            bottom = mix(bottom, rgb(sunrise[0], sunrise[1], sunrise[2]), sunrise[3]);
        }

        // Night tint for the map itself.
        float night = Math.max(0f, Math.min(1f, (1f - level.getSkyDarken(partialTick)) / 0.8f));
        IsoMapConfig.DayNightTint mode = IsoMapConfig.DAY_NIGHT.get();
        float strength = mode == IsoMapConfig.DayNightTint.OFF ? 0f
                : mode == IsoMapConfig.DayNightTint.SUBTLE ? 0.5f : 1f;
        float k = night * strength;
        return new Sky(top, bottom, rgb(cloudColour.x, cloudColour.y, cloudColour.z),
                1f - 0.55f * k, 1f - 0.5f * k, 1f - 0.3f * k);
    }

    private static int rgb(double r, double g, double b) {
        int ir = (int) Math.round(Math.max(0, Math.min(1, r)) * 255);
        int ig = (int) Math.round(Math.max(0, Math.min(1, g)) * 255);
        int ib = (int) Math.round(Math.max(0, Math.min(1, b)) * 255);
        return (ir << 16) | (ig << 8) | ib;
    }

    private static int mix(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return (r << 16) | (g << 8) | bl;
    }

    /** Colour (0-1 each) plus see-through amount -> one ARGB number for a corner of a puff. */
    private static int argb(float r, float g, float b, float a) {
        int ia = Math.max(0, Math.min(255, Math.round(a * 255)));
        int ir = Math.max(0, Math.min(255, Math.round(r * 255)));
        int ig = Math.max(0, Math.min(255, Math.round(g * 255)));
        int ib = Math.max(0, Math.min(255, Math.round(b * 255)));
        return (ia << 24) | (ir << 16) | (ig << 8) | ib;
    }

    // ---------------------------------------------------------------- batching

    /** Starts a batch of puffs. */
    private static BufferBuilder beginBatch() {
        return Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
    }

    /** Adds one puff picture to a batch, stretched over a rectangle (GUI units), in a colour. */
    private static void addQuad(BufferBuilder bb, Matrix4f m, float x, float y, float w, float h, int argb) {
        bb.addVertex(m, x, y, 0).setUv(0f, 0f).setColor(argb);
        bb.addVertex(m, x, y + h, 0).setUv(0f, 1f).setColor(argb);
        bb.addVertex(m, x + w, y + h, 0).setUv(1f, 1f).setColor(argb);
        bb.addVertex(m, x + w, y, 0).setUv(1f, 0f).setColor(argb);
    }

    /** Sends a whole batch of puffs to the graphics card in one go. */
    private static void drawBatch(BufferBuilder bb) {
        MeshData mesh = bb.build();
        if (mesh == null) return; // nothing was added
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        RenderSystem.setShaderTexture(0, PUFF_ID);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        BufferUploader.drawWithShader(mesh);
        RenderSystem.disableBlend();
    }

    // ---------------------------------------------------------------- drawing

    /**
     * Background behind the whole map area (GUI coordinates).
     * With clouds on: a soft cloud-coloured base, tinted by sunsets and night.
     * With clouds off: a plain sky gradient.
     */
    public static void drawBackground(GuiGraphics graphics, Sky sky, int x1, int y1, int x2, int y2) {
        int top, bottom;
        if (IsoMapConfig.CLOUDS.get()) {
            top = IsoRenderer.shade(sky.cloud(), 0.94f);
            bottom = IsoRenderer.shade(mix(sky.cloud(), sky.bottom(), 0.12f), 0.88f);
        } else {
            top = sky.top();
            bottom = sky.bottom();
        }
        graphics.fillGradient(x1, y1, x2, y2, 0xFF000000 | top, 0xFF000000 | bottom);
    }

    /**
     * Big, soft, overlapping cloud puffs covering the whole map area, behind the land.
     * Anchored to the map so they move when you drag, drifting slowly.
     */
    public static void drawLayer(GuiGraphics graphics, Sky sky, int x1, int y1, int x2, int y2,
                                 double camX, double camY, double zoomGui, double time) {
        ensureTextures();
        double cx = (x1 + x2) / 2.0;
        double cy = (y1 + y2) / 2.0;

        double spacing = Math.max(64 * 1.2, MIN_PUFF_SPACING_GUI / zoomGui); // colour-map pixels
        double rowSpacing = spacing * 0.55;
        double drift = time * DRIFT_SPEED;

        double gLeft = camX + (x1 - cx) / zoomGui - spacing * 2 - drift;
        double gRight = camX + (x2 - cx) / zoomGui + spacing * 2 - drift;
        double gTop = camY + (y1 - cy) / zoomGui - rowSpacing * 3;
        double gBottom = camY + (y2 - cy) / zoomGui + rowSpacing * 3;

        int ixMin = (int) Math.floor(gLeft / spacing), ixMax = (int) Math.ceil(gRight / spacing);
        int iyMin = (int) Math.floor(gTop / rowSpacing), iyMax = (int) Math.ceil(gBottom / rowSpacing);
        if ((long) (ixMax - ixMin + 1) * (iyMax - iyMin + 1) > 4000) return; // safety

        float r = ((sky.cloud() >> 16) & 0xFF) / 255f;
        float g = ((sky.cloud() >> 8) & 0xFF) / 255f;
        float b = (sky.cloud() & 0xFF) / 255f;

        graphics.flush(); // what's already drawn goes underneath
        Matrix4f m = graphics.pose().last().pose();
        BufferBuilder bb = beginBatch();
        for (int iy = iyMin; iy <= iyMax; iy++) {
            for (int ix = ixMin; ix <= ixMax; ix++) {
                double seed = hash(ix, iy, 11);
                double offset = (iy & 1) == 0 ? 0 : 0.5;
                double mapX = (ix + offset + (hash(ix, iy, 12) - 0.5) * 0.6) * spacing + drift;
                double mapY = (iy + (hash(ix, iy, 13) - 0.5) * 0.6) * rowSpacing;

                double sx = cx + (mapX - camX) * zoomGui;
                double sy = cy + (mapY - camY) * zoomGui;
                double w = spacing * zoomGui * (2.4 + seed * 0.8);
                double h = w * 0.5;
                int px = (int) Math.round(sx - w / 2), py = (int) Math.round(sy - h / 2);
                int pw = (int) Math.round(w), ph = (int) Math.round(h);
                if (px > x2 || py > y2 || px + pw < x1 || py + ph < y1) continue;

                float shade = (float) (0.97 + hash(ix, iy, 14) * 0.03);
                addQuad(bb, m, px, py, pw, ph, argb(r * shade, g * shade, b * shade, 0.9f));
            }
        }
        drawBatch(bb);
    }

    /**
     * Soft clouds on the chunks right next to the land shown on the map, with a gentle shadow
     * falling onto the land, so the map looks wrapped in clouds rather than cut off. When new land
     * appears, the cloud that was over it swells, lifts and fades away while the land rises.
     */
    public static void drawEdgePuffs(GuiGraphics graphics, Sky sky, int rot, double camX, double camY,
                                     double zoomGui, double cx, double cy,
                                     int left, int top, int right, int bottom, int minY, int maxY, double time) {
        ensureTextures();
        updateBorder(rot);

        double w = Math.max(64 * 2.6 * zoomGui, MIN_EDGE_PUFF_GUI);
        double hgt = w * 0.5;

        // Project the border chunks onto the screen and keep the visible ones.
        // Each puff: {screenX, screenY, seed, alpha (0..1), grow (0..1)}
        List<double[]> puffs = new ArrayList<>();
        for (int[] cell : BORDER) {
            addPuff(puffs, cell[0], cell[1], cell[2], rot, camX, camY, zoomGui, cx, cy,
                    left, top, right, bottom, w, hgt, 1.0, 0.0);
        }

        // Clouds rolling back off land that has just appeared.
        long now = System.currentTimeMillis();
        double rise = TileManager.riseMs();
        for (long[] recent : TileManager.recentReveals()) {
            if (recent[1] != rot) continue;
            double p = Math.min(1.0, (now - recent[2]) / rise);
            double alpha = (1 - p) * (1 - p); // clears quickly as the land comes up
            if (alpha <= 0.01) continue;
            int chx = ChunkPos.getX(recent[0]), chz = ChunkPos.getZ(recent[0]);
            int h = ExploredMap.chunkGround(chx, chz);
            if (h == MapData.NONE) continue;
            addPuff(puffs, chx, chz, h, rot, camX, camY, zoomGui, cx, cy,
                    left, top, right, bottom, w, hgt, alpha, p);
        }
        if (puffs.isEmpty()) return;
        puffs.sort(Comparator.comparingDouble(p -> p[1])); // back to front

        float r = ((sky.cloud() >> 16) & 0xFF) / 255f;
        float g = ((sky.cloud() >> 8) & 0xFF) / 255f;
        float b = (sky.cloud() & 0xFF) / 255f;

        graphics.flush(); // what's already drawn goes underneath
        Matrix4f m = graphics.pose().last().pose();

        // 1. Soft shadow cast by the clouds onto the land (one batch).
        BufferBuilder shadows = beginBatch();
        for (double[] p : puffs) {
            addPuffQuad(shadows, m, p, w, hgt, time, hgt * 0.3,
                    argb(r * 0.35f, g * 0.38f, b * 0.45f, (float) (0.16 * p[3])));
        }
        drawBatch(shadows);

        // 2. The clouds themselves (one batch).
        BufferBuilder clouds = beginBatch();
        for (double[] p : puffs) {
            addPuffQuad(clouds, m, p, w, hgt, time, 0, argb(r, g, b, (float) (0.95 * p[3])));
        }
        drawBatch(clouds);
    }

    /** Adds one puff over a chunk if it would be on screen. */
    private static void addPuff(List<double[]> puffs, int chx, int chz, int height, int rot,
                                double camX, double camY, double zoomGui, double cx, double cy,
                                int left, int top, int right, int bottom, double w, double hgt,
                                double alpha, double grow) {
        int wx = chx * 16 + 8, wz = chz * 16 + 8;
        double sx = cx + (IsoRenderer.screenX(wx, wz, rot) - camX) * zoomGui;
        double sy = cy + (IsoRenderer.screenY(wx, wz, height, rot) - camY) * zoomGui;
        if (sx < left - w * 1.5 || sx > right + w * 1.5 || sy < top - hgt * 3 || sy > bottom + hgt * 3) return;
        puffs.add(new double[]{sx, sy, hash(chx, chz, 7), alpha, grow});
    }

    /** One edge puff (gently swaying, swelling and lifting if it's rolling back) added to a batch. */
    private static void addPuffQuad(BufferBuilder bb, Matrix4f m, double[] p, double w, double hgt,
                                    double time, double dropY, int argb) {
        double sway = Math.sin(time * 0.4 + p[2] * 20) * w * 0.04;
        double size = (0.85 + p[2] * 0.35) * (1 + p[4] * 0.35); // rolling-back clouds swell a little
        double lift = p[4] * hgt * 0.6;                           // ...and drift upwards
        int pw = (int) Math.round(w * size), ph = (int) Math.round(hgt * size);
        int px = (int) Math.round(p[0] + sway - pw / 2.0);
        int py = (int) Math.round(p[1] - ph * 0.55 + dropY - lift);
        addQuad(bb, m, px, py, pw, ph, argb);
    }

    /** Rebuilds the list of border chunks when the land shown on the map has changed. */
    private static void updateBorder(int rot) {
        int version = TileManager.revealVersion();
        if (rot == borderRot && version == borderVersion) return;
        borderRot = rot;
        borderVersion = version;
        BORDER.clear();

        LongSet shown = TileManager.revealedChunks(rot);
        LongOpenHashSet done = new LongOpenHashSet();
        LongIterator it = shown.iterator();
        while (it.hasNext()) {
            long key = it.nextLong();
            int chx = ChunkPos.getX(key), chz = ChunkPos.getZ(key);
            int ownGround = Integer.MIN_VALUE + 1; // not looked up yet
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    long n = ChunkPos.asLong(chx + dx, chz + dz);
                    if (shown.contains(n) || !done.add(n)) continue;
                    // Height of the cloud: the hidden chunk's own ground if it's explored, else this one's.
                    int h = ExploredMap.chunkGround(chx + dx, chz + dz);
                    if (h == MapData.NONE) {
                        if (ownGround == Integer.MIN_VALUE + 1) ownGround = ExploredMap.chunkGround(chx, chz);
                        h = ownGround;
                    }
                    if (h == MapData.NONE) continue;
                    BORDER.add(new int[]{chx + dx, chz + dz, h});
                }
            }
        }
    }

    // ---------------------------------------------------------------- making the cloud picture

    private static void ensureTextures() {
        if (texturesMade) return;
        texturesMade = true;
        DynamicTexture puff = new DynamicTexture(makePuff());
        puff.setFilter(true, false); // smooth when stretched
        Minecraft.getInstance().getTextureManager().register(PUFF_ID, puff);
    }

    /** One very soft cloud puff: a blurry oval with gently lumpy edges, a touch lighter on top. */
    private static NativeImage makePuff() {
        NativeImage img = new NativeImage(PUFF_W, PUFF_H, true);
        for (int y = 0; y < PUFF_H; y++) {
            for (int x = 0; x < PUFF_W; x++) {
                double dx = (x - PUFF_W / 2.0) / (PUFF_W / 2.0);
                double dy = (y - PUFF_H / 2.0) / (PUFF_H / 2.0);
                double d = Math.sqrt(dx * dx + dy * dy);
                double n = valueNoise(x / 16.0, y / 16.0, 3) * 0.65 + valueNoise(x / 8.0, y / 8.0, 4) * 0.35;
                double edge = 1 - smoothstep((d + (n - 0.5) * 0.3 - 0.35) / 0.65);
                int alpha = (int) (Math.max(0, Math.min(1, edge)) * 235);
                int shade = 255 - (int) (Math.max(0, dy) * 25);
                img.setPixelRGBA(x, y, (alpha << 24) | (shade << 16) | (shade << 8) | shade);
            }
        }
        return img;
    }

    private static double smoothstep(double t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    private static double hash(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed * 1442695041;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= h >>> 16;
        return (h & 0x7FFFFFFF) / (double) 0x7FFFFFFF;
    }

    /** Smooth random noise. */
    private static double valueNoise(double u, double v, int seed) {
        int x0 = (int) Math.floor(u), y0 = (int) Math.floor(v);
        double fx = u - x0, fy = v - y0;
        fx = fx * fx * (3 - 2 * fx);
        fy = fy * fy * (3 - 2 * fy);
        double a = hash(x0, y0, seed);
        double b = hash(x0 + 1, y0, seed);
        double c = hash(x0, y0 + 1, seed);
        double d = hash(x0 + 1, y0 + 1, seed);
        return a + (b - a) * fx + (c - a) * fy + (a - b - c + d) * fx * fy;
    }
}